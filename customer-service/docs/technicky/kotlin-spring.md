# Kotlin a Spring Boot v projektu

## Co Spring vlastně dělá

Spring při startu vytvoří objekty (**beany**) a propojí je. Napíšeš třídu s konstruktorem a Spring do něj dodá závislosti:

```kotlin
@Service
class CustomerService(private val customers: CustomerRepository, private val outbox: Outbox)
```

**Spring Boot** přidává autokonfiguraci: na classpath je Kafka, tak vytvoří `KafkaTemplate`. Když si bean definuješ sám (`kafkaErrorHandler`), Boot použije ten tvůj.

## Proxy: proč `@Transactional` někdy nefunguje

Spring kolem beanu vytvoří obal, který otevře transakci, zavolá tvou metodu a transakci potvrdí nebo vrátí.

```
volající → [obal: begin] → metoda → [obal: commit / rollback]
```

Dva důsledky:

- **Volání uvnitř stejné třídy obal obejde.** Proto `OrderService` používá `TransactionTemplate`: potřebuje zachytit chybu z databáze *mimo* transakci a pak se dotázat znovu.
- **Třída nesmí být `final`.** V Kotlinu jsou ale třídy final standardně. Plugin `kotlin("plugin.spring")` otevře ty s anotacemi Springu. Bez něj by aplikace nenastartovala.

Podobně `kotlin("plugin.jpa")` doplní entitám konstruktor bez parametrů, který Hibernate vyžaduje.

Rollback nastane při `RuntimeException`. Kotlin nemá kontrolované výjimky, ale kód z Javy je vyhodit může a na ty se výchozí rollback nevztahuje.

## Kotlin, který v projektu potkáš

| Zápis | Co znamená | Kde |
|---|---|---|
| `Customer?` | hodnota může chybět a překladač tě donutí to řešit | všude |
| `x ?: throw ...` | když je vlevo null, udělej pravou stranu | `OrderService.create` |
| `?.takeIf { }` | vrať hodnotu, jen když splní podmínku | ověření vlastníka |
| `?.let { return it }` | proveď, jen když není null | opakovaný požadavek |
| `data class` | třída na data, `equals` a `copy` zdarma | události, vstupy |
| `when (type)` | větvení; u enumu překladač pohlídá všechny možnosti | `applyTo` |
| `val Jwt.userId: String` | extension property, přidá vlastnost cizí třídě | `SecurityConfig` |
| `const val` | konstanta známá při překladu, smí do anotace | názvy topiců |
| `.apply { }` | nastav objekt a vrať ho | `ExponentialBackOff` |
| `associateBy { }` | ze seznamu mapa podle klíče | dávkové načítání |

**Hranice s Javou:** Spring má v Javě vyznačené, co může být null, a Kotlin to dodržuje jako chybu překladu. Proto `Jwt.subject` potřeboval `checkNotNull`.

## JPA, nebo JdbcClient?

- **JPA (Hibernate):** `customer` a `order`. Načteš objekt, změníš ho a Hibernate při commitu sám pošle `update`. Hodí se na jednotlivé objekty s pravidly.
- **JdbcClient:** outbox a celá `usage-service`. Píšeš SQL a přesně víš, co se pošle. Hodí se na hromadné operace a fronty.

Obojí funguje ve stejné transakci.

Nejčastější pasti JPA:

- **Dirty checking:** `apply { tariffCode = ... }` v transakci stačí, žádné `save` není potřeba. Mimo transakci se změna ztratí.
- **N+1:** 100 služeb a pro každou zvláštní dotaz na tarif. Řeší to `@BatchMapping`.
- **Entita není `data class`:** `hashCode` z měnitelných polí rozbije `HashSet`.

## Virtuální vlákna

`spring.threads.virtual.enabled: true` dá každému požadavku virtuální vlákno. Když čeká na databázi, uvolní skutečné vlákno pro jiný požadavek. Píšeš obyčejný blokující kód a nepotřebuješ WebFlux.

Co se nezmění: databázových spojení je pořád 10. Víc souběžných požadavků jen čeká na spojení.

Alternativou jsou **korutiny**. Ty řeší totéž na úrovni jazyka a navíc umí strukturovanou souběžnost, ale JPA je blokující. Zeptej se, co používají v týmu.

## Nastavení

Hodnoty jsou v `application.yaml` a přepíší je proměnné prostředí. Z `spring.datasource.url` se stane `SPRING_DATASOURCE_URL`. Stejný image tak běží lokálně i v produkci a hesla v něm nejsou.

## Testy

- **`@SpringBootTest`** spustí celou aplikaci, **Testcontainers** k ní skutečný PostgreSQL a Kafku.
- **`@ServiceConnection`** předá adresy kontejnerů aplikaci.
- Spring mezi testy sdílí spuštěnou aplikaci, pokud mají stejné nastavení. Každá odlišnost (`properties`, `@DirtiesContext`) znamená nový start.
- Na asynchronní výsledek se čeká přes **Awaitility** s limitem, ne pevným `sleep`.

## Zkontroluj se

- Proč `@Transactional` na privátní metodě nic neudělá?
- Kdy zvolíš JdbcClient místo JPA?
- Proč virtuální vlákna nezrychlí službu, která čeká na databázová spojení?
