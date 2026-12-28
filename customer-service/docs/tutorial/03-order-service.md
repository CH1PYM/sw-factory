# Lekce 3: order-service a aktivace tarifu

Zákazník si objedná mobilní službu. Aktivace v síti chvíli trvá a může selhat, takže API hned vrátí `PENDING` a zbytek proběhne přes Kafku.

V lekci 2 jsme události jen odesílali. Tady je poprvé čteme, a hlavní téma je proto **co dělat, když stejná zpráva přijde dvakrát, je vadná, nebo ji nejde zpracovat**.

## Jaký problém řešíme

Objednávka se týká dvou systémů: naší databáze a mobilní sítě. Společnou transakci nemají. Kdyby služba na síť čekala uvnitř požadavku, zákazník by se díval na točící se kolečko a výpadek sítě by shodil i objednávání.

Řešením je **sága**: každý krok má vlastní transakci a jeho výsledek se oznámí zprávou.

```
orderSubscription ─► order-service ─ activation.requests.v1 ─► simulátor sítě
      PENDING              ▲                                        │
                           └──────── activation.results.v1 ◄────────┘
                           │
              COMPLETED / REJECTED
                           │
                           └─ subscription.events.v1 ─► usage-service
```

Sága nemá společný rollback. Když krok selže, další krok to musí napravit. U nás je náprava jednoduchá: objednávka se označí jako zamítnutá a služba vůbec nevznikne.

## Co kde je

| Soubor v `order-service` | K čemu je |
|---|---|
| `order/OrderService.kt` | přijme objednávku, hlídá pravidla a souběh |
| `order/ActivationResultListener.kt` | podle odpovědi sítě objednávku dokončí, nebo zamítne |
| `order/Order.kt` | stav objednávky a povolené přechody |
| `order/OrderController.kt` | GraphQL API objednávek |
| `customer/KnownCustomers.kt` | vlastní kopie zákazníků z událostí |
| `subscription/` | služby, tarify a jejich GraphQL |
| `messaging/IncomingEvent.kt` | obálka přijaté události |
| `messaging/ProcessedEvents.kt` | evidence zpracovaných událostí |
| `messaging/KafkaConfig.kt` | topicy, opakování, dead-letter topic |
| `outbox/` | kopie z lekce 2 |

Mobilní síť hraje `network-simulator`.

## Krok 1: tabulky

`src/main/resources/db/migration/V1__create_order_tables.sql`, tabulka objednávek:

```sql
create table customer_order (
    id               uuid         primary key,
    request_id       uuid         not null,
    customer_id      uuid         not null,
    owner_user_id    varchar(255) not null,
    type             varchar(30)  not null check (type in ('NEW_SUBSCRIPTION', 'CHANGE_TARIFF')),
    subscription_id  uuid         not null,
    tariff_code      varchar(30)  not null references tariff,
    status           varchar(20)  not null check (status in ('PENDING', 'COMPLETED', 'REJECTED')),
    rejection_reason varchar(200),
    version          bigint       not null,
    created_at       timestamptz  not null,
    -- Opakované odeslání stejného požadavku nesmí založit druhou objednávku.
    constraint customer_order_request_uq unique (owner_user_id, request_id)
);

-- Nejvýš jedna rozpracovaná objednávka na službu.
create unique index customer_order_pending_uq on customer_order (subscription_id) where status = 'PENDING';
```

Dvě pravidla hlídá přímo databáze:

- **`customer_order_request_uq`**: stejný požadavek od stejného uživatele založí jen jednu objednávku.
- **`customer_order_pending_uq`**: **částečný unikátní index**. Platí jen pro řádky se stavem `PENDING`, takže služba může mít hotových objednávek kolik chce, ale rozpracovanou nejvýš jednu.

Proč nestačí kontrola v Kotlinu? Dva souběžné požadavky by se oba zeptaly „existuje už?“, oba by dostaly „ne“ a oba by zapsaly. Unikátní index tohle okno nemá.

## Krok 2: vlastní kopie zákazníků

`order-service` potřebuje vědět, který zákazník patří k přihlášenému uživateli. Neptá se `customer-service`, ale poslouchá události z lekce 2.

`customer/KnownCustomers.kt`

```kotlin
/** Druhé doručení nic nezmění, proto tu není potřeba evidence zpracovaných událostí. */
@KafkaListener(topics = ["customer.events.v1"])
fun onCustomerEvent(message: String) {
	val event = json.readValue(message, IncomingEvent::class.java)
	if (event.type != "CustomerRegistered") return

	val customer = json.treeToValue(event.data, CustomerRegistered::class.java)
	jdbc.sql("insert into known_customer (customer_id, user_id) values (:id, :userId) on conflict do nothing")
		.param("id", customer.customerId).param("userId", customer.userId).update()
}
```

- **`@KafkaListener`**: Spring na pozadí drží spojení s Kafkou a metodu volá pro každou zprávu.
- **Skupina** je v `application.yaml`: `group-id: order-service`. Instance se stejnou skupinou si partitions rozdělí.
- **`auto-offset-reset: earliest`**: skupina, která ještě nemá uloženou pozici, začne od začátku topicu. Výchozí `latest` by dřívější zákazníky přeskočilo.
- **Neznámý typ události se přeskočí.** Odesílatel tak může do topicu přidat další události a nic se nerozbije.
- **`on conflict do nothing`**: druhé doručení nic nezmění. Operaci, která podruhé dopadne stejně, se říká **idempotentní**.

Výhoda: objednávat jde i při výpadku `customer-service`. Cena: těsně po registraci zákazníka ještě neznáme a vrátíme `CUSTOMER_NOT_READY`. Data se srovnají, ale ne okamžitě. To je **eventual consistency**.

## Krok 3: přijetí objednávky

`order/OrderService.kt`

```kotlin
private fun place(userId: String, requestId: UUID, type: OrderType, subscriptionId: UUID, tariffCode: String): Order {
	orders.findByOwnerUserIdAndRequestId(userId, requestId)?.let { return it }
	return try {
		transaction.execute { create(userId, requestId, type, subscriptionId, tariffCode) }
	} catch (e: DataIntegrityViolationException) {
		val message = e.mostSpecificCause.message.orEmpty()
		when {
			// Souběžně prošel stejný požadavek, platí ten první.
			"customer_order_request_uq" in message -> checkNotNull(orders.findByOwnerUserIdAndRequestId(userId, requestId))
			"customer_order_pending_uq" in message ->
				throw OrderRefusedException("ORDER_ALREADY_PENDING", "Předchozí objednávka se ještě zpracovává")
			else -> throw e
		}
	}
}

private fun create(userId: String, requestId: UUID, type: OrderType, subscriptionId: UUID, tariffCode: String): Order {
	val customerId = customers.findIdByUser(userId)
		?: throw OrderRefusedException("CUSTOMER_NOT_READY", "Zákazník není registrovaný, nebo se registrace ještě zpracovává")
	if (!tariffs.existsById(tariffCode)) throw OrderRefusedException("UNKNOWN_TARIFF", "Tarif neexistuje")
	if (type == OrderType.CHANGE_TARIFF) {
		val subscription = subscriptions.findByIdOrNull(subscriptionId)?.takeIf { it.ownerUserId == userId }
			?: throw OrderRefusedException("UNKNOWN_SUBSCRIPTION", "Služba neexistuje")
		if (subscription.tariffCode == tariffCode) throw OrderRefusedException("SAME_TARIFF", "Tarif už je aktivní")
	}

	val order = orders.saveAndFlush(Order(requestId, customerId, userId, type, subscriptionId, tariffCode, Instant.now()))
	outbox.append(
		topic = ACTIVATION_REQUESTS_TOPIC,
		key = subscriptionId.toString(),
		type = "ActivationRequested",
		version = 1,
		data = ActivationRequested(checkNotNull(order.id), type, tariffCode),
	)
	return order
}
```

- **`requestId` vygeneruje klient.** Když mu vypadne signál a neví, jestli objednávka prošla, pošle stejné ID znovu a dostane tu původní.
- **Objednávka i žádost pro síť jsou v jedné transakci** díky outboxu. Nemůže vzniknout objednávka, o které se síť nedozví.
- **Klíč zprávy je ID služby**, takže všechny aktivace jedné služby jdou popořadě.
- **`transaction.execute { }` místo `@Transactional`.** Když unikátní index zápis odmítne, PostgreSQL celou transakci zneplatní a další dotaz v ní už neprojde. Původní objednávku proto hledáme až po jejím konci. S `TransactionTemplate` je v kódu přesně vidět, kde transakce začíná a končí.
- **`?.let { return it }`** znamená: když výsledek není null, rovnou ho vrať.

## Krok 4: stav objednávky

`order/Order.kt`

```kotlin
fun complete() = finish(OrderStatus.COMPLETED)

fun reject(reason: String) {
	finish(OrderStatus.REJECTED)
	rejectionReason = reason.take(200)
}

private fun finish(result: OrderStatus) {
	check(status == OrderStatus.PENDING) { "Objednávka $id už je $status" }
	status = result
}
```

Stav nejde změnit zvenku (`protected set`), jen metodami `complete` a `reject`. Obě projdou přes `finish`, které nedovolí uzavřít objednávku dvakrát. `check` při nesplněné podmínce vyhodí `IllegalStateException`.

## Krok 5: odpověď sítě

`order/ActivationResultListener.kt`

```kotlin
@KafkaListener(topics = [ACTIVATION_RESULTS_TOPIC])
@Transactional
fun onActivationResult(message: String) {
	val event = json.readValue(message, IncomingEvent::class.java)
	if (event.type != "ActivationFinished" || !processed.markProcessed(event.eventId)) return

	val result = json.treeToValue(event.data, ActivationFinished::class.java)
	val order = orders.findById(result.orderId).orElseThrow { IllegalArgumentException("Neznámá objednávka ${result.orderId}") }
	// Síť mohla odpovědět podruhé s jiným eventId.
	if (order.status != OrderStatus.PENDING) return

	if (result.confirmed) {
		order.complete()
		publishChange(applyTo(order))
	} else {
		order.reject(result.reason ?: "Síť aktivaci odmítla")
	}
}

private fun applyTo(order: Order): MobileSubscription = when (order.type) {
	OrderType.NEW_SUBSCRIPTION -> subscriptions.save(
		MobileSubscription(
			order.subscriptionId, order.customerId, order.ownerUserId,
			subscriptions.nextPhoneNumber(), order.tariffCode, Instant.now(),
		),
	)
	OrderType.CHANGE_TARIFF -> subscriptions.getReferenceById(order.subscriptionId).apply { tariffCode = order.tariffCode }
}
```

`messaging/ProcessedEvents.kt`

```kotlin
/** Vrátí false, když už událost byla zpracovaná. Záznam vzniká ve stejné transakci jako její účinek. */
@Transactional(propagation = Propagation.MANDATORY)
fun markProcessed(eventId: UUID): Boolean =
	jdbc.sql("insert into processed_event (event_id) values (:id) on conflict do nothing").param("id", eventId).update() == 1
```

Všechno je v **jedné transakci**: záznam o zpracování, stav objednávky, nová služba i událost v outboxu. Teprve po jejím potvrzení se Kafce nahlásí offset. Podívej se, co se stane při pádu:

| Kdy služba spadne | Co bude po startu |
|---|---|
| před potvrzením transakce | nic se neuložilo, zpráva přijde znovu a zpracuje se |
| po transakci, před offsetem | vše je uložené, zpráva přijde znovu a `markProcessed` ji přeskočí |

Duplicitu zastaví dvě ochrany a každá na něco jiného:

- **`markProcessed`** pozná stejnou zprávu doručenou dvakrát (stejné `eventId`).
- **Kontrola `PENDING`** pozná druhou odpověď na stejnou objednávku, i když má jiné `eventId`.

Na konci odejde `SubscriptionChanged`. Nese **celý stav** služby, ne jen změnu, takže příjemci stačí poslední zpráva.

## Krok 6: vadné zprávy

Kafka čte partition popořadě. Zpráva, která pokaždé skončí chybou, by zastavila všechny za sebou. Říká se jí **poison pill**.

`messaging/KafkaConfig.kt`

```kotlin
@Bean
fun kafkaErrorHandler(
	kafka: KafkaTemplate<String, String>,
	@Value("\${kafka.retry-max-elapsed}") maxElapsed: Duration,
): DefaultErrorHandler {
	val deadLetters = DeadLetterPublishingRecoverer(kafka) { _, _ -> TopicPartition(DEAD_LETTER_TOPIC, -1) }
	val backOff = ExponentialBackOff(500, 2.0).apply {
		maxInterval = 10_000
		maxElapsedTime = maxElapsed.toMillis()
	}
	return DefaultErrorHandler(deadLetters, backOff).apply {
		addNotRetryableExceptions(JacksonException::class.java, IllegalArgumentException::class.java)
	}
}
```

- **Dočasná chyba**, třeba výpadek databáze: zkouší znovu po 0,5 s, 1 s, 2 s… nejvýš 2 minuty.
- **Trvalá chyba**, třeba nečitelný JSON: opakování nepomůže, a proto se přeskočí.
- V obou případech zpráva nakonec skončí v **dead-letter topicu** `order-service.dlt`. Kafka k ní do hlaviček přidá, odkud přišla a proč selhala.

Během opakování partition stojí. To je záměr: kdyby se šlo dál, rozbilo by se pořadí.

## Krok 7: simulátor sítě

`network-simulator`, `ActivationSimulator.kt`

```kotlin
@KafkaListener(topics = ["activation.requests.v1"])
fun onRequest(record: ConsumerRecord<String, String>) {
	val event = json.readValue(record.value(), IncomingEvent::class.java)
	if (event.type != "ActivationRequested") return

	val orderId = UUID.fromString(event.data["orderId"].asString())
	val confirmed = Math.floorMod(orderId.hashCode(), 100) >= properties.rejectPercent
	val result = OutgoingEvent(
		// Odvozené z objednávky: opakované zpracování vytvoří stejné ID a příjemce duplicitu pozná.
		eventId = UUID.nameUUIDFromBytes("activation-$orderId".toByteArray()),
		type = "ActivationFinished",
		version = 1,
		occurredAt = Instant.now(),
		data = ActivationFinished(orderId, confirmed, if (confirmed) null else "V místě není dostupný signál"),
	)
	// get(): požadavek se smí označit za přečtený, až když Kafka odpověď přijala.
	val response = ProducerRecord<String, String>(ACTIVATION_RESULTS_TOPIC, record.key(), json.writeValueAsString(result))
	// Odpověď patří do stejné stopy jako požadavek.
	record.headers().lastHeader("traceparent")?.let(response.headers()::add)
	kafka.send(response).get()
}
```

- **`eventId` je odvozené z objednávky.** Simulátor nemá databázi, takže si nepamatuje, co už vyřídil. Stejnou žádost zpracuje klidně dvakrát, ale odpověď bude mít stejné ID a `order-service` ji pozná.
- **`.get()`** čeká na potvrzení z Kafky. Bez něj by se žádost mohla označit za vyřízenou, i když odpověď neodešla.

## Vyzkoušej

Příkazy spouštěj ve složce `o2/`. Spusť systém:

```bash
./dev.sh up
```

Podle [README](../../../README.md) získej token, otevři `http://localhost:4000` a zaregistruj se. Pak objednej:

```graphql
mutation { orderSubscription(input: {requestId: "11111111-1111-4111-8111-111111111111", tariffCode: "START"}) { id status subscriptionId } }
```

Dostaneš `PENDING`. **Pošli totéž znovu:** vrátí se stejné `id`, tentokrát už `COMPLETED`.

**Podívej se na zprávy.** Uvidíš žádost i odpověď se stejným klíčem:

```bash
docker compose -f infra/compose.yaml exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --include 'activation.*' --from-beginning --timeout-ms 5000 --property print.key=true
```

**Pošli vadnou zprávu:**

```bash
echo 'tohle neni JSON' | docker compose -f infra/compose.yaml exec -T kafka /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server localhost:9092 --topic activation.results.v1
```

Najdeš ji odloženou i s důvodem v hlavičkách:

```bash
docker compose -f infra/compose.yaml exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic order-service.dlt --from-beginning --timeout-ms 5000 --property print.headers=true
```

**Vypni síť** a objednej znovu s jiným `requestId`. Objednávka zůstane `PENDING`:

```bash
docker compose -f infra/compose.yaml stop network-simulator
```

Po zapnutí se sama dokončí, protože žádost čekala v Kafce:

```bash
docker compose -f infra/compose.yaml start network-simulator
```

**Zkus zamítnutí.** Od téhle chvíle síť odmítne vše:

```bash
REJECT_PERCENT=100 docker compose -f infra/compose.yaml up -d network-simulator
```

Zpět do normálu:

```bash
docker compose -f infra/compose.yaml up -d network-simulator
```

## Testy

Ve složce `order-service`:

```bash
./gradlew test
```

| Test v `OrderFlowTests` | Co ověřuje |
|---|---|
| potvrzená aktivace | stejná odpověď dvakrát a třetí s jiným `eventId` vytvoří jednu službu; změna tarifu pak projde |
| odmítnutá aktivace | objednávka je `REJECTED` a služba nevznikne |
| souběžné opakování | 8 stejných požadavků naráz vrátí jednu objednávku |
| cizí služba | jiný uživatel ji nevidí ani nezmění |
| vadná zpráva | skončí v DLT a následující se zpracuje |

Test nemá simulátor, odpovědi sítě posílá do Kafky sám. Díky tomu může poslat duplicitu přesně ve chvíli, kdy ji potřebuje.

## Rozhodnutí a jejich cena

- **Outbox je zkopírovaný**, není to sdílená knihovna. Dvě kopie jsou levnější než závislost, kvůli které se služby musí vydávat společně. S třetí kopií bych knihovnu udělal.
- **Sága bez řídicí služby.** Kroky na sebe reagují přes události (**choreografie**). Se dvěma účastníky je to přehledné. U delšího procesu se vyplatí **orchestrace**, kde jedna služba řídí postup.

## Co chybí

- Když síť nikdy neodpoví, objednávka zůstane `PENDING` napořád. Produkční sága potřebuje časový limit.
- Dead-letter topic nikdo nehlídá a neumí zprávy vrátit ke zpracování.

Obojí je připravené jako práce pro fázi 2.

## Kontrolní otázky

- Která ze dvou ochran zabere, když síť odpoví podruhé s jiným `eventId`?
- Proč musí být `markProcessed` ve stejné transakci jako změna objednávky?
- Co by se stalo, kdyby `order-service` spadla hned po uložení objednávky?
- Databáze nejede 10 minut. Co se stane se zprávami, které mezitím přijdou?

Víc: [Jak funguje Kafka](../technicky/kafka.md)
