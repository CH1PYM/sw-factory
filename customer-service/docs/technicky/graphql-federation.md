# GraphQL Federation a gateway

## GraphQL v kostce

Klient pošle dotaz s přesným výčtem polí a dostane odpověď ve stejném tvaru. Schéma popisuje typy a serverové funkce (**resolvery**) plní jednotlivá pole.

- `Query` čte, `Mutation` mění, `Subscription` posílá změny průběžně. Tahle tři jména jsou vyhrazená, a proto se náš typ jmenuje `MobileSubscription`.
- `!` znamená, že pole nesmí být null. Když takové pole selže, null se šíří nahoru k nejbližšímu nepovinnému. Zbytečné vykřičníky tak umí shodit celou odpověď.
- Odpověď s chybou má často HTTP 200. Chyby jsou v poli `errors`, a mohou přijít spolu s daty.

## Proč federation

Bez ní by mobilní aplikace volala tři služby a skládala data sama, nebo by vznikla jedna velká služba. Ve federation má každý tým svoje schéma (**subgraph**) a klient vidí jedno API (**supergraph**).

## Entita: typ sdílený mezi službami

`@key` říká, podle čeho se dá objekt najít:

```graphql
# customer-service: vlastník
type Customer @key(fields: "id") { id: ID!  firstName: String!  ... }

# order-service: jen přidává pole
type Customer @key(fields: "id") { id: ID!  subscriptions: [MobileSubscription!]! }

type MobileSubscription @key(fields: "id") { id: ID!  phoneNumber: String!  tariff: Tariff! }

# usage-service: jen přidává pole
type MobileSubscription @key(fields: "id") { id: ID!  usage: Usage }
```

`customer-service` o službách neví. Nová služba může typ rozšířit bez zásahu do ostatních.

## Jak gateway dotaz rozloží

```graphql
{ me { firstName subscriptions { phoneNumber usage { remainingMb } } } }
```

Router z něj udělá **plán dotazu**:

```
1. customer:  { me { __typename id firstName } }
2. order:     _entities([{__typename: "Customer", id}])            { subscriptions { __typename id phoneNumber } }
3. usage:     _entities([{__typename: "MobileSubscription", id}…]) { usage { remainingMb } }
```

Kroky jdou po sobě, protože každý potřebuje ID z předchozího. Co na sobě nezávisí, běží souběžně. K dotazu si router přidal `id` a `__typename`, i když o ně klient nežádal.

`_entities` přidává `FederationConfig.kt`. Obsluhují ho metody s `@EntityMapping`.

Plán uvidíš v Sandboxu na `http://localhost:4000`: u odpovědi přepni na **Query Plan**.

## Problém N+1

Zákazník má 5 služeb a každá svůj tarif. Naivně je to 1 dotaz na služby a 5 na tarify. Řešíme to na dvou místech:

- **Uvnitř služby** `@BatchMapping`: dostane všechny služby naráz a tarify načte jedním dotazem.
- **Mezi službami** gateway pošle všechny entity jedním voláním a `@EntityMapping` se seznamem je načte jedním SQL.

Vrácený seznam musí mít **stejné pořadí a délku** jako vstup. Pro nenalezené se vrací `null`.

## Skládání schémat

`gateway/compose-supergraph.mjs` ze tří schémat složí `supergraph.graphql`. Router při startu čte jen ten.

- Když se schémata neshodnou (stejné pole s jiným typem), skládání selže už v CI.
- CI hlídá, že uložený soubor odpovídá schématům, a porovná ho s hlavní větví. Odebrané pole neprojde.
- Ve větší firmě tohle dělá **schema registry** (Apollo GraphOS, Hive, Cosmo). Navíc ví, která pole klienti skutečně používají.

**Nasazení má pořadí:** nejdřív služba s novým polem, pak supergraph. Při mazání opačně.

## Částečný výpadek

`usage` je schválně nepovinné. Když jsem `usage-service` zabil, gateway po 2 sekundách vrátila jméno i číslo a `usage: null` s chybou `GATEWAY_TIMEOUT`. Kdyby pole mělo vykřičník, zmizela by celá služba.

## Na co jsem narazil

- **`@EntityMapping` neumí `@AuthenticationPrincipal`.** Chyba se navenek ukáže jen jako `INTERNAL_ERROR`. Uživatele proto čteme přes `currentUserId()`.
- **`_entities` je veřejný vstup.** Kdokoli může poslat libovolné ID, takže vlastníka musí ověřit každá taková metoda.

## Co je potřeba v produkci navíc

- **Persisted queries:** gateway přijme jen předem známé dotazy.
- Omezení hloubky a ceny dotazu. Jeden GraphQL dotaz může být velmi drahý.
- Vypnout introspection a Sandbox.
- Subgraphy nesmí být dostupné zvenku.

## Zkontroluj se

- Proč musí order-service vrátit entity ve stejném pořadí?
- Proč je `usage` nepovinné a `tariff` povinné?
- Co se stane, když nasadíš supergraph dřív než službu s novým polem?
