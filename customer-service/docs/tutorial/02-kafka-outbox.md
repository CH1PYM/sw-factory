# Lekce 2: Kafka a transactional outbox

Po registraci zákazníka teď odejde do Kafky událost `CustomerRegistered`. Další služby se díky ní o zákazníkovi dozví, aniž by volaly `customer-service`. Událost se neztratí, ani když Kafka zrovna neběží.

Ukázky kódu odpovídají současnému stavu projektu. Sloupec `traceparent` a `userId` v události přidaly až lekce 7 a 5.

## Jaký problém řešíme

Nejjednodušší by bylo uložit zákazníka a hned zavolat `kafka.send()`. Databáze a Kafka ale nemají společnou transakci:

- **Aplikace spadne mezi commitem a odesláním:** zákazník existuje, událost ne.
- **Událost odejde a databáze pak udělá rollback:** ostatní služby znají zákazníka, který neexistuje.

Outbox to obchází tím, že oba zápisy jdou do stejné databáze:

```
registerCustomer
   │  jedna transakce
   ├── insert customer
   └── insert outbox_event
                │
                │  každých 500 ms
          OutboxRelay ──► Kafka: customer.events.v1
                │
                └── po potvrzení řádek smaže
```

## Co kde je

| Soubor | K čemu je |
|---|---|
| `customer/Customer.kt`, `CustomerRepository.kt` | entita a přístup k tabulce (lekce 1) |
| `customer/CustomerController.kt` | GraphQL API (lekce 1) |
| `customer/CustomerService.kt` | registrace, nově zapíše i událost |
| `customer/CustomerEvents.kt` | tvar události a vytvoření topicu |
| `outbox/Outbox.kt` | zápis události do tabulky |
| `outbox/OutboxRelay.kt` | odesílání z tabulky do Kafky |
| `db/migration/V2__create_outbox_event.sql` | tabulka `outbox_event` |

Balíčky jsou podle funkce (`customer`, `outbox`), ne podle vrstev (`controller`, `service`). Co se mění společně, leží u sebe. Balíček `outbox` o zákaznících nic neví, takže ho v lekci 3 půjde použít i v `order-service`.

Rozhodnutí o vlastním odesílání místo Debezia je v `o2/docs/adr/0001-transactional-outbox-s-vlastnim-relay.md`.

## Krok 1: tabulka

`src/main/resources/db/migration/V2__create_outbox_event.sql`

```sql
create table outbox_event (
    seq         bigint       generated always as identity primary key,
    topic       varchar(200) not null,
    message_key varchar(100) not null,
    payload     text         not null,
    created_at  timestamptz  not null default now()
);

create index outbox_event_key_seq_ix on outbox_event (message_key, seq);
```

`seq` určuje pořadí. Index podle klíče a pořadí potřebuje dotaz v kroku 4.

## Krok 2: zápis události

`src/main/kotlin/cz/example/customer_service/outbox/Outbox.kt`

```kotlin
package cz.example.customer_service.outbox

import io.micrometer.tracing.Tracer
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID

data class EventEnvelope(
	val eventId: UUID,
	val type: String,
	val version: Int,
	val occurredAt: Instant,
	val data: Any,
)

@Component
class Outbox(private val jdbc: JdbcClient, private val json: JsonMapper, private val tracer: Tracer) {

	/** MANDATORY: bez transakce volajícího by událost mohla existovat bez změny, kterou popisuje. */
	@Transactional(propagation = Propagation.MANDATORY)
	fun append(topic: String, key: String, type: String, version: Int, data: Any) {
		val envelope = EventEnvelope(UUID.randomUUID(), type, version, Instant.now(), data)
		jdbc.sql("insert into outbox_event (topic, message_key, payload, traceparent) values (:topic, :key, :payload, :traceparent)")
			.param("topic", topic)
			.param("key", key)
			.param("payload", json.writeValueAsString(envelope))
			.param("traceparent", currentTraceparent())
			.update()
	}

	/** Odesílá jiné vlákno v jiném čase, proto se stopa požadavku ukládá vedle události (formát W3C). */
	private fun currentTraceparent(): String? =
		tracer.currentSpan()?.context()?.let { "00-${it.traceId()}-${it.spanId()}-${if (it.sampled() == true) "01" else "00"}" }
}
```

- **`Propagation.MANDATORY`**: volání mimo transakci skončí chybou. Obyčejné `@Transactional` by si potichu otevřelo vlastní transakci a celý smysl outboxu by zmizel.
- **`JdbcClient` vedle JPA**: oba používají stejnou transakci. JPA se hodí na zákazníka, pro frontu je čitelnější přímé SQL.
- **`eventId`**: zůstává stejné i při opakovaném odeslání, takže příjemce pozná duplicitu.
- **`version`**: když se tvar události změní, příjemce pozná, co čte.

## Krok 3: událost zákazníka

`src/main/kotlin/cz/example/customer_service/customer/CustomerEvents.kt`

```kotlin
package cz.example.customer_service.customer

import org.apache.kafka.clients.admin.NewTopic
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.kafka.config.TopicBuilder
import java.util.UUID

const val CUSTOMER_EVENTS_TOPIC = "customer.events.v1"

/** Bez jména a e-mailu: z Kafky se osobní údaje těžko mažou. */
data class CustomerRegistered(val customerId: UUID, val userId: String, val status: CustomerStatus)

@Configuration
class CustomerEventsConfig {

	@Bean
	fun customerEventsTopic(@Value("\${kafka.topic-replicas}") replicas: Int): NewTopic =
		TopicBuilder.name(CUSTOMER_EVENTS_TOPIC).partitions(6).replicas(replicas).build()
}
```

- **Klíč zprávy je ID zákazníka.** Kafka zaručuje pořadí jen uvnitř partition a stejný klíč míří vždy do stejné.
- **6 partitions** znamená nejvýš 6 souběžných příjemců v jedné skupině. Přidat partitions později jde, ale klíče se tím přesunou jinam a naruší se pořadí.
- **Replikace** je lokálně 1. V produkci nastav `KAFKA_TOPIC_REPLICAS=3` a na clusteru `min.insync.replicas=2`.

V `CustomerService.register` přibyl zápis do outboxu:

`src/main/kotlin/cz/example/customer_service/customer/CustomerService.kt`

```kotlin
package cz.example.customer_service.customer

import cz.example.customer_service.outbox.Outbox
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

class EmailAlreadyUsedException : RuntimeException("E-mail je už registrovaný")

class CustomerAlreadyExistsException : RuntimeException("Uživatel už zákazníka má")

@Service
class CustomerService(private val customers: CustomerRepository, private val outbox: Outbox) {

	@Transactional(readOnly = true)
	fun find(id: UUID): Customer? = customers.findByIdOrNull(id)

	@Transactional(readOnly = true)
	fun findByUser(userId: String): Customer? = customers.findByUserId(userId)

	@Transactional
	fun register(userId: String, firstName: String, lastName: String, email: String): Customer {
		val customer = save(Customer(userId, firstName, lastName, email.trim(), Instant.now()))
		val id = checkNotNull(customer.id)
		outbox.append(
			topic = CUSTOMER_EVENTS_TOPIC,
			key = id.toString(),
			type = "CustomerRegistered",
			version = 1,
			data = CustomerRegistered(id, userId, customer.status),
		)
		return customer
	}

	private fun save(customer: Customer): Customer =
		try {
			customers.saveAndFlush(customer)
		} catch (e: DataIntegrityViolationException) {
			val message = e.mostSpecificCause.message.orEmpty()
			throw when {
				"customer_email_uq" in message -> EmailAlreadyUsedException()
				"customer_user_id_uq" in message -> CustomerAlreadyExistsException()
				else -> e
			}
		}
}
```

## Krok 4: odesílání

`src/main/kotlin/cz/example/customer_service/outbox/OutboxRelay.kt`

```kotlin
package cz.example.customer_service.outbox

import org.apache.kafka.clients.producer.ProducerRecord
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.kafka.support.SendResult
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.util.concurrent.CompletableFuture

@Configuration
@EnableScheduling
class OutboxConfig

private data class PendingEvent(val seq: Long, val topic: String, val messageKey: String, val payload: String, val traceparent: String?)

private fun PendingEvent.toRecord() = ProducerRecord<String, String>(topic, messageKey, payload).also { record ->
	traceparent?.let { record.headers().add("traceparent", it.toByteArray()) }
}

@Component
class OutboxRelay(
	private val jdbc: JdbcClient,
	private val kafka: KafkaTemplate<String, String>,
	private val transaction: TransactionTemplate,
) {
	private val log = LoggerFactory.getLogger(javaClass)

	@Scheduled(fixedDelayString = "\${outbox.poll-interval}")
	fun publishPending() {
		while (transaction.execute { publishBatch() } == true) {
			// další dávka, dokud je co posílat a Kafka odpovídá
		}
	}

	private fun publishBatch(): Boolean {
		val batch = lockBatch()
		if (batch.isEmpty()) return false

		val inFlight = mutableListOf<Pair<PendingEvent, CompletableFuture<SendResult<String, String>>>>()
		var failure: Exception? = null
		for (event in batch) {
			try {
				inFlight += event to kafka.send(event.toRecord())
			} catch (e: Exception) {
				failure = e
				break
			}
		}

		val delivered = inFlight.mapNotNull { (event, result) ->
			try {
				result.get()
				event.seq
			} catch (e: Exception) {
				failure = e
				null
			}
		}
		if (delivered.isNotEmpty()) {
			jdbc.sql("delete from outbox_event where seq in (:seqs)").param("seqs", delivered).update()
		}

		failure?.let { log.warn("Odesláno {} z {} událostí, zbytek se zkusí znovu: {}", delivered.size, batch.size, it.message) }
		return failure == null
	}

	/**
	 * Z každého klíče bere jen nejstarší událost, takže se pořadí v rámci klíče zachová
	 * i při více instancích a při částečném selhání dávky.
	 */
	private fun lockBatch(): List<PendingEvent> =
		jdbc.sql(
			"""
			select e.seq, e.topic, e.message_key, e.payload, e.traceparent
			from outbox_event e
			where not exists (
			    select 1 from outbox_event older
			    where older.message_key = e.message_key and older.seq < e.seq
			)
			order by e.seq
			limit 100
			for update of e skip locked
			""",
		).query { rs, _ ->
			PendingEvent(
				rs.getLong("seq"),
				rs.getString("topic"),
				rs.getString("message_key"),
				rs.getString("payload"),
				rs.getString("traceparent"),
			)
		}.list()
}
```

- **`for update skip locked`**: běží-li víc instancí služby, každá si zamkne jiné řádky a nečekají na sebe.
- **`not exists (...)`**: samotné `skip locked` by pořadí rozbilo. Instance A by vzala první událost zákazníka, instance B druhou a ta by mohla odejít dřív. Proto se z každého klíče bere jen nejstarší. Když jsem podmínku zkusmo odebral, test pořadí spadl.
- **Mazání až po potvrzení**: spadne-li aplikace mezi odesláním a smazáním, zpráva odejde znovu. To je doručení **alespoň jednou**.
- **`{ (event, result) -> ... }`** je destructuring, Kotlin rozloží dvojici rovnou do proměnných.

## Krok 5: konfigurace

`src/main/resources/application.yaml`

```yaml
spring:
  application:
    name: customer-service
  threads:
    virtual:
      enabled: true
  jpa:
    open-in-view: false
    hibernate:
      ddl-auto: validate
    properties:
      hibernate.jdbc.time_zone: UTC
  datasource:
    hikari:
      data-source-properties:
        options: "-c statement_timeout=5000"
      maximum-pool-size: 10
      connection-timeout: 2000
  kafka:
    producer:
      acks: all
      properties:
        max.block.ms: 3000
        request.timeout.ms: 5000
        delivery.timeout.ms: 10000
outbox:
  poll-interval: 500ms
kafka:
  topic-replicas: 1
server:
  port: 8084
  shutdown: graceful
management:
  otlp:
    metrics:
      export:
        enabled: false
  endpoint:
    health:
      probes:
        enabled: true
```

- **`acks: all`**: Kafka potvrdí zprávu, až ji mají všechny synchronní repliky.
- **Krátké timeouty**: odesílání drží databázovou transakci a jedno spojení. Výchozí 2 minuty by při výpadku Kafky byly příliš.
- **`statement_timeout`** a **`otlp`** patří k lekci 7.
- Když Kafka neběží, registrace fungují dál a události čekají v tabulce.

## Jak to spustit

Potřebuješ běžící Docker. Všechny příkazy spouštěj ve složce `customer-service`.

```bash
./gradlew bootTestRun
```

V tomto režimu je tokenem přímo jméno uživatele. V druhém terminálu založ zákazníka:

```bash
curl -H 'Authorization: Bearer jana' -H 'Content-Type: application/json' -d '{"query":"mutation { registerCustomer(input: {firstName: \"Jana\", lastName: \"Nová\", email: \"jana@example.com\"}) { id status } }"}' localhost:8084/graphql
```

Zjisti port Kafky. Je to číslo před `->9092`:

```bash
docker ps --filter ancestor=apache/kafka-native:4.1.0 --format '{{.Ports}}'
```

Přečti zprávy (doplň port):

```bash
docker run --rm --network host apache/kafka:4.1.0 /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:PORT --topic customer.events.v1 --from-beginning --timeout-ms 6000 --property print.key=true --property print.partition=true
```

Uvidíš číslo partition, ID zákazníka a JSON události. Po šesti sekundách bez nové zprávy se čtení samo ukončí chybou `TimeoutException`, to je v pořádku.

## Testy

```bash
./gradlew test
```

Jen jedna třída:

```bash
./gradlew test --tests '*OutboxTests'
```

Podrobný výsledek je v `build/reports/tests/test/index.html`. Testů je 11:

| Třída | Co ověřuje |
|---|---|
| `CustomerServiceApplicationTests` (1) | aplikace nastartuje a entity odpovídají tabulkám |
| `CustomerApiTests` (5) | registrace a `me`, cizí zákazník, duplicitní e-mail, druhá registrace, neplatný e-mail |
| `OutboxTests` (4) | událost dorazí bez osobních údajů; rollback zahodí zákazníka i událost; zápis mimo transakci selže; čtyři souběžná odesílání zachovají pořadí a nic nezdvojí |
| `KafkaOutageTests` (1) | Kafka je pozastavená, registrace projde, událost počká a po obnovení odejde |

`KafkaTestReader.kt` je pomocná funkce pro čtení topicu. Je napsaná jako **extension function**: přidává metodu `readByKeys` ke třídě `ConsumerFactory`, aniž by ji měnila.

## Výkon a limity

Změřeno na tvém počítači, čas výběru jedné dávky:

| Stav tabulky | Vybráno | Čas |
|---|---|---|
| 100 000 čekajících událostí, každá od jiného zákazníka | 100 | 1 ms |
| 20 000 čekajících událostí jen od 10 zákazníků | 10 | 500 ms |

První případ odpovídá registracím po delším výpadku Kafky. Druhý ukazuje slabinu: hodně událostí na jeden klíč se odesílá pomalu. Zákazník se mění zřídka, tady to tedy nevadí. Pro záznamy o spotřebě by se tohle řešení nehodilo a v lekci 6 půjdou do Kafky přímo.

Jak dlouho čeká nejstarší událost, sleduje metrika `outbox.oldest.age` z lekce 7.

## Kontrolní otázky

- Proč nestačí `kafka.send()` na konci metody s `@Transactional`?
- Kdy může stejná událost přijít dvakrát a podle čeho to příjemce pozná?
- Proč je klíčem ID zákazníka, a ne náhodné ID události?
- Co by se stalo s pořadím, kdybys topicu přidal partitions?

Na druhou otázku naváže lekce 3, kde `order-service` bude události číst a duplicity musí zvládnout.
