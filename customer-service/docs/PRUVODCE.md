# Průvodce: celý projekt na jednom příkladu

Jana si v aplikaci operátora založí účet, objedná tarif, chvíli surfuje a podívá se, kolik dat jí zbývá. Na téhle cestě uvidíš všechny technologie i to, proč v projektu jsou. Podrobnosti ke každé z nich jsou v `technicky/`.

## Mapa

```
                    aplikace Jany
                         │ GraphQL + token z Keycloaku
                    ┌────▼────┐
                    │ gateway │
                    └┬───┬───┬┘
         ┌───────────┘   │   └───────────┐
   customer-service  order-service  usage-service
     kdo je Jana      tarify,         kolik dat
                      objednávky      spotřebovala
         │               │               │
     vlastní DB      vlastní DB      vlastní DB

   ═══════════════ Kafka ═══════════════
         služby a simulátor mobilní sítě
         si přes ni posílají události
```

| Technologie | Co tu dělá |
|---|---|
| **Kotlin a Spring Boot** | v nich jsou napsané všechny tři služby i simulátor |
| **PostgreSQL** | trvalá data, každá služba má vlastní databázi |
| **Kafka** | předává události mezi službami, i když příjemce zrovna neběží |
| **GraphQL Federation a gateway** | z tří služeb dělá navenek jedno API |
| **Keycloak** | ověří heslo a vydá token |
| **Grafana a OpenTelemetry** | ukážou, kudy požadavek šel a kde se zdržel |

Služby spolu mluví dvěma způsoby:

- **Dotaz přes gateway**, když Jana čeká na odpověď.
- **Událost přes Kafku**, když se něco stalo a ostatní se to mají dozvědět.

Přímo se služby nevolají a do cizí databáze nesahají.

## 1. Jana se přihlásí

Keycloak ověří heslo a vydá **JWT**: podepsaný text, ve kterém je ID uživatele. Aplikace ho posílá s každým požadavkem a gateway ho předává službám.

Podpis si kontroluje **každá služba sama** veřejným klíčem Keycloaku. Token se nedá upravit, aniž by podpis přestal platit.

Kód: [SecurityConfig.kt](../src/main/kotlin/cz/example/customer_service/SecurityConfig.kt)

## 2. Založí si účet

```graphql
mutation { registerCustomer(input: {firstName: "Jana", ...}) { id } }
```

`customer-service` musí udělat dvě věci: uložit Janu do databáze a oznámit to ostatním přes Kafku. Jenže databáze a Kafka nemají společnou transakci. Kdyby služba mezi oběma kroky spadla, Jana by existovala a nikdo by o ní nevěděl.

Proto **transactional outbox**. Událost se nejdřív uloží do tabulky ve stejné databázi:

```
jedna transakce:   insert do customer  +  insert do outbox_event
                              │
každých 500 ms:    OutboxRelay přečte outbox_event → pošle do Kafky → řádek smaže
```

Buď se uloží obojí, nebo nic. Když Kafka neběží, registrace projde a událost počká.

Událost `CustomerRegistered` přečte `order-service` a uloží si ID Jany do vlastní tabulky `known_customer`. Při objednávce se pak nemusí nikoho ptát. Cena za to: chvilku po registraci o Janě ještě neví a objednávku odmítne s kódem `CUSTOMER_NOT_READY`. Tomu se říká **eventual consistency**: data se srovnají, ale ne okamžitě.

Kód: [CustomerService.kt](../src/main/kotlin/cz/example/customer_service/customer/CustomerService.kt), [OutboxRelay.kt](../src/main/kotlin/cz/example/customer_service/outbox/OutboxRelay.kt), [KnownCustomers.kt](../../order-service/src/main/kotlin/cz/example/order/customer/KnownCustomers.kt)

## 3. Objedná tarif START

Aktivace v mobilní síti může trvat. Služba proto nečeká, uloží objednávku jako `PENDING` a hned odpoví. Zbytek proběhne přes Kafku:

```
order-service                                simulátor sítě
objednávka PENDING ── activation.requests.v1 ──►  aktivuje
                                                     │
objednávka COMPLETED ◄── activation.results.v1 ──────┘
vznikne služba s číslem
      │
      └── subscription.events.v1 ──► usage-service si uloží limit 5 GB
```

Proces přes víc služeb, který se po krocích dokončí nebo zamítne, se jmenuje **saga**. Kdyby síť aktivaci odmítla, objednávka skončí jako `REJECTED`.

Dvě pojistky proti dvojímu provedení:

- **Jana klikne dvakrát.** Aplikace pošle stejné `requestId` a databáze druhou objednávku nedovolí. Jana dostane tu první.
- **Kafka doručí odpověď dvakrát.** `order-service` si ID zpracované události ukládá do `processed_event`. Podruhé ji přeskočí.

Schopnost zpracovat totéž dvakrát se stejným výsledkem je **idempotence**.

Kód: [OrderService.kt](../../order-service/src/main/kotlin/cz/example/order/order/OrderService.kt), [ActivationResultListener.kt](../../order-service/src/main/kotlin/cz/example/order/order/ActivationResultListener.kt)

## 4. Surfuje

Síť posílá do `usage.recorded.v1` záznamy o spotřebě. Těch je řádově víc než objednávek, takže se zpracovávají jinak:

- **Po dávkách:** až 1 000 záznamů jde do databáze jedním příkazem.
- **Souběžně:** topic má 12 partitions a jedna instance `usage-service` je čte třemi vlákny.
- **S průběžným součtem:** v `usage_monthly` je jeden řádek na službu a měsíc. Přehled čte jen ten, ne miliony záznamů.
- **S mazáním po dnech:** tabulka záznamů je rozdělená na denní oddíly a starý den se zahodí celý.

Kód: [UsageListener.kt](../../usage-service/src/main/kotlin/cz/example/usage/UsageListener.kt), [UsageStore.kt](../../usage-service/src/main/kotlin/cz/example/usage/UsageStore.kt), [UsagePartitions.kt](../../usage-service/src/main/kotlin/cz/example/usage/UsagePartitions.kt)

## 5. Otevře přehled

```graphql
{ me { firstName subscriptions { phoneNumber tariff { name } usage { remainingMb } } } }
```

Aplikace pošle jeden dotaz. Gateway zná složené schéma všech služeb a rozloží ho:

```
1. customer-service:  kdo je „me“?                     → jméno a ID zákazníka
2. order-service:     jaké služby má tento zákazník?   → číslo, tarif a ID služby
3. usage-service:     kolik dat zbývá těmto službám?   → remainingMb
```

Kroky jdou za sebou, protože každý potřebuje ID z předchozího. Spojení umožňuje `@key(fields: "id")`: říká, podle čeho se dá stejný objekt najít v jiné službě.

Každá služba znovu ověří, že data patří Janě. Když `usage-service` neběží, přehled přijde bez spotřeby, protože pole `usage` smí být prázdné.

Kód: [SubscriptionController.kt](../../order-service/src/main/kotlin/cz/example/order/subscription/SubscriptionController.kt), [UsageController.kt](../../usage-service/src/main/kotlin/cz/example/usage/UsageController.kt), [router.yaml](../../gateway/router.yaml)

## Kafka na změně tarifu

Jana přejde ze START na PLUS a po dokončení na MAX. `order-service` pošle dvě události `SubscriptionChanged`, obě s klíčem ID služby:

```
hash(ID služby) % 6 = 2

partition 2:   [PLUS, 20 GB] [MAX, 100 GB]
                offset 7      offset 8
```

- **Partition** je samostatný log. Pořadí platí jen uvnitř ní.
- **Klíč** určuje partition. Díky stejnému klíči přijde MAX po PLUS.
- **Offset** je pozice zprávy. Skupina příjemců si pamatuje, kam dočetla, a po výpadku pokračuje odtamtud.
- **Consumer group** jsou instance jedné služby, které si partitions rozdělí.

`usage-service` si uloží limit z události, která přijde poslední. Kdyby se pořadí otočilo, Jana by měla tarif MAX, ale data by se jí počítala z 20 GB.

### Co se stane, když přidáš partitions

Ze 6 partitions uděláš 12. Klíč se teď počítá `% 12`, takže zprávy jedné služby buď zůstanou v partition 2, nebo začnou chodit do 8 (2 + 6). Zhruba polovina klíčů se přesune. **Staré zprávy zůstanou, kde byly:**

```
partition 2:   [PLUS, 20 GB]     ← stará, ještě nepřečtená
partition 8:   [MAX, 100 GB]     ← nová
```

Partitions 2 a 8 mohou číst různí příjemci nezávisle na sobě. Když je v partition 2 zpoždění, zpracuje se MAX dřív než PLUS a zůstane špatný limit. Riziko trvá, dokud se nedočtou staré zprávy. Potom je pořadí zase v pořádku, protože nové chodí jen do partition 8.

Jak to udělat bezpečně:

1. **Zastavit odesílání, dočíst, zvětšit, pustit.** S outboxem se žádná událost neztratí, jen počká v databázi.
2. **Nový topic** `subscription.events.v2` s 12 partitions a řízený přechod příjemců.
3. **Číslo verze v události.** Příjemce zahodí starší verzi, než jakou už má. Pak na pořadí tolik nezáleží. Tohle v projektu zatím není.

Nejlepší je zvolit počet s rezervou hned. Snížit ho nejde vůbec. A pozor: Spring při startu chybějící partitions sám přidá, takže stačí přepsat `6` na `12` v kódu a nasadit.

## Co se stane, když něco spadne

| Výpadek | Co uvidí Jana | Co se děje uvnitř |
|---|---|---|
| Kafka | registrace i objednávka projdou, aktivace čeká | události zůstanou v outboxu |
| `usage-service` | přehled bez spotřeby | záznamy čekají v Kafce, po startu se dočtou |
| simulátor sítě | objednávka zůstane `PENDING` | žádost čeká v Kafce |
| jedna nečitelná zpráva | nic | jde stranou do `….dlt`, ostatní pokračují |

## Slovníček

| Pojem | Jednou větou |
|---|---|
| topic | pojmenovaný proud zpráv |
| partition | jeden log uvnitř topicu |
| offset | pozice zprávy v partition |
| lag | kolik zpráv příjemci zbývá dočíst |
| outbox | tabulka, kde událost čeká na odeslání do Kafky |
| idempotence | dvojí zpracování má stejný výsledek jako jedno |
| saga | proces přes víc služeb, dokončený po krocích |
| dead-letter topic | odkladiště zpráv, které nešly zpracovat |
| subgraph / supergraph | schéma jedné služby / složené schéma všech |

## Kam dál

[Kafka](technicky/kafka.md) · [GraphQL Federation](technicky/graphql-federation.md) · [Kotlin a Spring](technicky/kotlin-spring.md) · [PostgreSQL](technicky/postgresql.md) · [Bezpečnost](technicky/bezpecnost.md) · [Provoz](technicky/provoz.md)
