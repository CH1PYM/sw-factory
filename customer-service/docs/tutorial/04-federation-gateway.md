# Lekce 4: Federation a gateway

Jeden dotaz teď vrátí data ze tří služeb. Aplikace o tom, že jsou tři, vůbec neví.

## Jaký problém řešíme

Hlavní obrazovka potřebuje jméno, tarif a spotřebu. Každý údaj má jiná služba. Bez gateway by aplikace musela:

1. zavolat `customer-service` a získat ID zákazníka,
2. s ním zavolat `order-service` a získat ID služeb,
3. s nimi zavolat `usage-service` a výsledky složit.

Tři pomalé cesty přes mobilní síť, a navíc by aplikace znala vnitřní rozdělení backendu. Každé přesunutí dat by ji rozbilo.

**GraphQL Federation** nechá každé službě její schéma (**subgraph**) a složí z nich jedno (**supergraph**). Gateway podle něj dotaz rozdělí a odpověď složí.

## Co kde je

| Soubor | K čemu je |
|---|---|
| `*/src/main/resources/graphql/schema.graphqls` | schéma jednotlivých služeb |
| `*/FederationConfig.kt` | přidá `_entities`, přes které se ptá gateway |
| `gateway/compose-supergraph.mjs` | složí schémata a hlídá kompatibilitu |
| `gateway/supergraph.graphql` | výsledek skládání, needituj ho ručně |
| `gateway/router.yaml` | nastavení Apollo Routeru |

Gateway je hotový program **Apollo Router**, žádný její kód nepíšeme. Jen ji nastavujeme a dodáváme jí složené schéma.

## Krok 1: stejný typ ve více službách

`order-service`, `schema.graphqls`:

```graphql
"Zákazníka vlastní customer-service, tady k němu jen přidáváme služby."
type Customer @key(fields: "id") {
    id: ID!
    subscriptions: [MobileSubscription!]!
}

type MobileSubscription @key(fields: "id") {
    id: ID!
    phoneNumber: String!
    tariff: Tariff!
}
```

`usage-service`, `schema.graphqls`:

```graphql
"Službu vlastní order-service, tady k ní jen přidáváme spotřebu."
type MobileSubscription @key(fields: "id") {
    id: ID!
    "Může chybět. Výpadek spotřeby nesmí shodit celý přehled."
    usage: Usage
}
```

- **`@key(fields: "id")`** říká: tenhle objekt poznáš podle `id`. Typu s klíčem se říká **entita**.
- **`Customer` vlastní `customer-service`**, kde má jméno a e-mail. `order-service` k němu jen přidává `subscriptions`. Ani jedna o druhé neví.
- **`usage` nemá vykřičník**, takže smí chybět. Proč na tom záleží, uvidíš v pokusu s výpadkem.

## Krok 2: vstup pro gateway

`FederationConfig.kt` je ve všech službách stejný:

```kotlin
@Configuration
class FederationConfig {

	@Bean
	fun federationSchemaFactory() = FederationSchemaFactory()

	/** Doplní do schématu `_entities` a `_service`, přes které se gateway ptá služby. */
	@Bean
	fun federationCustomizer(factory: FederationSchemaFactory) =
		GraphQlSourceBuilderCustomizer { it.schemaFactory(factory::createGraphQLSchema) }
}
```

Do schématu tím přibude dotaz `_entities`. Gateway do něj pošle typ a klíč a služba vrátí objekt.

## Krok 3: odpověď na dotaz gateway

`order-service`, `subscription/SubscriptionController.kt`

```kotlin
@EntityMapping
fun customer(@Argument id: UUID) = Customer(id)

@EntityMapping
fun mobileSubscription(@Argument idList: List<UUID>): List<MobileSubscription?> {
	val found = subscriptions.findByIdInAndOwnerUserId(idList, currentUserId()).associateBy { it.id }
	return idList.map { found[it] }
}

/** Vlastníka ověřuje dotaz, protože ID zákazníka může přijít od kohokoli. */
@SchemaMapping
fun subscriptions(customer: Customer, @AuthenticationPrincipal user: Jwt): List<MobileSubscription> =
	subscriptions.findByCustomerIdAndOwnerUserIdOrderByActivatedAt(customer.id, user.userId)

/** Jeden dotaz pro všechny služby najednou, místo jednoho dotazu na každou (problém N+1). */
@BatchMapping
fun tariff(subscriptions: List<MobileSubscription>): Map<MobileSubscription, Tariff> {
	val byCode = tariffs.findAllById(subscriptions.map { it.tariffCode }.toSet()).associateBy { it.code }
	return subscriptions.associateWith { byCode.getValue(it.tariffCode) }
}
```

- **`@EntityMapping`** obsluhuje `_entities`. První metoda do databáze nesahá: k načtení služeb stačí samotné ID zákazníka.
- **Seznam v parametru** (`idList`) znamená, že Spring předá všechny požadované objekty najednou. Výsledek musí mít **stejné pořadí a délku**, chybějící je `null`. Proto to závěrečné `idList.map { found[it] }`.
- **`@SchemaMapping`** plní jedno pole typu, tady `Customer.subscriptions`.
- **`@BatchMapping`** plní pole pro víc objektů naráz.

### Problém N+1

Zákazník má 5 služeb a každá svůj tarif. Naivní kód udělá 1 dotaz na služby a pak 5 dotazů na tarify. Se 100 řádky je to 101 dotazů. `@BatchMapping` dostane všechny služby najednou a tarify načte jedním.

Stejný problém hrozí mezi službami. Gateway proto posílá všechny entity jedním voláním a `usage-service` je načte jedním SQL:

```kotlin
/** Gateway pošle všechny služby najednou, takže stačí jeden dotaz do databáze. */
@EntityMapping
fun mobileSubscription(@Argument idList: List<UUID>): List<MobileSubscription?> {
	val found = store.currentMonth(idList, currentUserId()).associateBy { it.subscriptionId }
	return idList.map { id -> found[id]?.let { MobileSubscription(id, Usage((it.usedKb / 1024).toInt(), it.limitMb)) } }
}
```

## Krok 4: složení schémat

`gateway/compose-supergraph.mjs` umí tři věci:

| Příkaz v `gateway/` | Co udělá |
|---|---|
| `npm run compose` | složí schémata a zapíše `supergraph.graphql` |
| `npm run check` | ověří, že zapsaný soubor odpovídá schématům |
| `node compose-supergraph.mjs --breaking <soubor>` | porovná se starší verzí a odmítne změnu, která rozbije klienty |

Skládání odhalí chybu dřív než provoz. Když jsem v `usage-service` zkusmo přidal `phoneNumber: Int!`, které má `order-service` jako `String!`, skládání skončilo chybou:

```
Type of field "MobileSubscription.phoneNumber" is incompatible across subgraphs:
it has type "String!" in subgraph "order" but type "Int!" in subgraph "usage"
```

`supergraph.graphql` patří do Gitu, aby bylo v pull requestu vidět, co se v API mění.

## Krok 5: nastavení gateway

`gateway/router.yaml`

```yaml
headers:
  all:
    request:
      operations:
        # Token ověřuje každá služba sama, gateway ho jen předává.
        - propagate:
            named: authorization

# Služby interní chyby samy skrývají, propouští jen vlastní kódy.
include_subgraph_errors:
  all: true

traffic_shaping:
  router:
    timeout: 5s
  all:
    timeout: 2s
```

- **Token se předává** službám. Bez toho by každý požadavek skončil jako nepřihlášený.
- **Dva časové limity:** 2 sekundy na jednu službu, 5 na celý dotaz.

## Vyzkoušej

Spusť systém podle [README](../../../README.md), zaregistruj zákazníka a objednej tarif. Potom otevři `http://localhost:4000`, přidej hlavičku `Authorization: Bearer <token>` a pošli:

```graphql
{ me { firstName subscriptions { phoneNumber tariff { name } usage { usedMb remainingMb } } } }
```

**1. Najdi plán.** U odpovědi přepni na Query Plan. Uvidíš tři kroky za sebou: customer, order, usage. Pak z dotazu odeber `usage` a sleduj, že třetí krok zmizí.

**2. Vypni spotřebu** a pošli dotaz znovu:

```bash
docker compose -f infra/compose.yaml stop usage-service
```

Asi po 2 sekundách přijde jméno i číslo, `usage` je `null` a v `errors` najdeš `GATEWAY_TIMEOUT`. Službu zase zapni:

```bash
docker compose -f infra/compose.yaml start usage-service
```

**3. Vypni objednávky** a porovnej:

```bash
docker compose -f infra/compose.yaml stop order-service
```

Tentokrát je `null` **celé `me`**, i když `customer-service` jméno vrátila. Pole `subscriptions` má vykřičník, takže nesmí chybět, a `null` proto vystoupal k nejbližšímu nepovinnému poli nad ním. Vykřičník je tedy i rozhodnutí o tom, co všechno zmizí při výpadku.

```bash
docker compose -f infra/compose.yaml start order-service
```

**4. Rozbij kontrakt.** V `order-service` smaž ze `schema.graphqls` řádek `phoneNumber: String!`, soubor ulož a spusť ve složce `gateway/`:

```bash
node compose-supergraph.mjs --breaking supergraph.graphql
```

```
Změna rozbije klienty:
  - MobileSubscription.phoneNumber was removed.
```

Řádek pak vrať zpátky.

## Testy

Služby se testují samostatně, bez gateway: test pošle `_entities` stejně, jako by to udělala ona. V `order-service` je to v `OrderFlowTests`, v `usage-service` v `UsageFlowTests`. Že schémata pasují k sobě, hlídá `npm run check`.

Celou cestu přes skutečnou gateway žádný automatický test neprochází. Ověřená je jen ručně.

## Rozhodnutí a jejich cena

- **Skládání vlastním skriptem.** Stačí pro jeden repozitář. Ve firmě s více týmy to dělá **schema registry**, který navíc ví, která pole klienti opravdu používají.
- **Gateway bez vlastní logiky.** Pravidla patří do služeb. V gateway by o nich rozhodoval jiný tým, než kterému patří data.
- **Každý skok navíc něco stojí.** Kroky na sobě závisí, takže se jejich časy sčítají.

## Kontrolní otázky

- Proč musí služba vrátit entity ve stejném pořadí, v jakém přišla ID?
- Co by se stalo, kdyby `usage` mělo vykřičník a `usage-service` nejela?
- Přidáváš nové pole. Nasadíš dřív službu, nebo supergraph? A když pole mažeš?
- Proč `customer(id)` v `order-service` nemusí ověřit, že zákazník existuje?

Víc: [GraphQL Federation a gateway](../technicky/graphql-federation.md)
