# Plán: samoobsluha telekomunikačního operátora

Zákazník se v mobilní aplikaci přihlásí, vidí svůj profil, tarif a spotřebu dat a může si objednat jiný tarif. Aplikaci samotnou nestavíme, stavíme backend pod ní.

Téma navazuje na tvoji `customer-service` a každá doporučená technologie v něm má skutečný důvod:

| Technologie | Kde ji potřebuješ |
|---|---|
| Kotlin + Spring Boot | všechny služby |
| PostgreSQL | miliony zákazníků, objednávky, velká tabulka spotřeby |
| Kafka | aktivace tarifu běží mimo požadavek; záznamy o spotřebě tečou nepřetržitě |
| GraphQL Federation | jedna obrazovka aplikace skládá data ze tří služeb |

## Architektura

```
              mobilní aplikace / web
                       │ GraphQL
                 ┌─────▼─────┐        ┌──────────┐
                 │  gateway  │        │ Keycloak │ vydává JWT
                 └─┬───┬───┬─┘        └──────────┘
         ┌─────────┘   │   └──────────┐
  ┌──────▼─────┐ ┌─────▼─────┐ ┌──────▼─────┐
  │  customer  │ │   order   │ │   usage    │
  │  profil    │ │ tarify,   │ │ spotřeba   │
  │            │ │ objednávky│ │            │
  └──┬─────┬───┘ └──┬─────┬──┘ └──┬─────┬───┘
   vlastní │      vlastní │     vlastní │
     DB    │        DB    │       DB    │
           └──────► Kafka ◄─────────────┘ ◄── simulátor sítě
```

- **customer** vlastní zákazníka a jeho stav.
- **order** vlastní katalog tarifů, objednávky a služby zákazníka (`Subscription`). Zákazník jich může mít víc, každá má jedno číslo a jeden tarif.
- **usage** čte z Kafky záznamy o spotřebě a počítá zbývající data.
- **simulátor sítě** posílá spotřebu a potvrzuje (nebo odmítá) aktivaci tarifu.

Služby si nesahají do databází. Cílem je, aby gateway zvládla jediný dotaz přes všechny tři:

```graphql
query Prehled {
  me {
    firstName                     # customer
    subscriptions {
      tariff { name dataLimitMb } # order
      usage { remainingMb }       # usage
    }
  }
}
```

**Mimo rozsah:** firemní zákazníci, předplacené karty, fakturace a platby, roaming, volání a SMS, přenos čísla, datové balíčky a rušení služby. Objednat jde jen nová služba a změna tarifu. Pojmy vysvětluje `o2/GLOSSARY.md`.

## Očekávaná zátěž

Jsou to moje odhady pro návrh, ne interní čísla O2. Vycházím z přibližně 5 milionů mobilních zákazníků: [ČT24 uvádí](https://ct24.ceskatelevize.cz/clanek/ekonomika/o2-zvysila-v-pololeti-zisk-na-2-6-miliardy-hlavne-diky-mobilnimu-internetu-93697) zhruba 4,9 milionu, jde ale o starší údaj. Skutečné hodnoty se zeptej kolegy.

| Veličina | Výpočet | Výsledek |
|---|---|---|
| Aktivní uživatelé za den | 10 % z 5 mil. | 500 tisíc |
| Dotazy na API | 500 tis. × 4 otevření × 5 dotazů | 10 mil. za den, průměr 116/s |
| Špička API | 5× průměr, při kampani ještě 2× | 600/s, resp. 1 200/s |
| Záznamy o spotřebě | 5 mil. × 20 denně | 100 mil. za den, průměr 1 160/s |
| Špička spotřeby | zhruba 4× průměr | 5 000/s |
| Objednávky | odhad | 20 tisíc za den |

Co z toho plyne:

- **API hlavně čte.** Rozhodují indexy, malý počet dotazů do DB a krátké transakce.
- **Spotřeba je jiný svět než objednávky.** Zapisuje se po dávkách a tabulka se dělí podle času. 100 mil. řádků denně je za 90 dní 9 miliard, takže surová data je nutné mazat a držet jen součty.
- **Objednávek je málo, ale žádná se nesmí ztratit** ani provést dvakrát.
- **Kafka topic pro spotřebu dostane 12 partitions**, klíč je ID služby. Kdyby jedna instance zvládla 1 000 záznamů/s, stačí na špičku 5 instancí a zbývá rezerva.

**Cíle:** 95 % čtení do 200 ms, dostupnost 99,9 % (asi 43 minut výpadku měsíčně).

**Na notebooku** poběží 1 milion zákazníků a zhruba desetina špičky: 120 dotazů/s a 500 záznamů/s. Limity pak hledáš postupným zvyšováním.

## Fáze 1: jádro

Všech osm lekcí je naprogramovaných. Jak systém spustit, je v `o2/README.md`, jak technologie fungují, v `docs/technicky/`.

| # | Lekce | Co se naučíš | Hotovo, když |
|---|---|---|---|
| 1 | [Základ customer-service](tutorial/01-customer-service.md) | Kotlin, Flyway, JPA, GraphQL, Testcontainers | testy projdou a zákazník jde založit přes API |
| 2 | [Kafka a transactional outbox](tutorial/02-kafka-outbox.md) | producent, klíče, partitions, proč nejde zapsat do DB a Kafky naráz | po pádu Kafky se žádná událost neztratí |
| 3 | [order-service a aktivace tarifu](tutorial/03-order-service.md) | consumer groups, idempotence, retry a dead-letter topic, saga | dvakrát doručená zpráva neaktivuje tarif dvakrát |
| 4 | [Federation a gateway](tutorial/04-federation-gateway.md) | `@key`, `_entities`, skládání schémat, query plan, problém N+1 | jeden dotaz vrátí data ze dvou služeb a umíš vysvětlit jeho plán |
| 5 | [Přihlášení](tutorial/05-prihlaseni.md) | OAuth2, OIDC, JWT, Keycloak, oprávnění na úrovni zákazníka | zákazník nepřečte cizí data |
| 6 | [usage-service](tutorial/06-usage-service.md) | dávkové čtení, partitioning v PostgreSQL, agregace | 500 záznamů/s bez rostoucího lagu |
| 7 | [Provoz](tutorial/07-provoz.md) | metriky, trasování přes HTTP i Kafku, k6, timeouty | splněné cíle doložené měřením |
| 8 | [CI a nasazení](tutorial/08-ci-nasazeni.md) | kontrola kompatibility schémat, image, Kubernetes | rozbitá změna schématu neprojde pull requestem |

Při studiu začni **lekcemi 1 až 4**. Pokrývají vše, co kolega jmenoval.

**Zatím neověřené:** špička 600 dotazů/s (jedna instance na notebooku zvládla 300/s), běh CI na GitHubu a nasazení do Kubernetes.

Lekce jsou podrobně popsané a pokusy z nich vyzkoušené. Známé nedostatky se teď neopravují, poslouží jako skutečné úkoly pro fázi 2.

### Pravidla od prvního dne

- Schéma DB mění jen Flyway, Hibernate ho pouze kontroluje.
- Testy běží proti skutečnému PostgreSQL a Kafce, ne proti H2.
- Verze image jsou připnuté, žádné `latest`.
- Události a GraphQL schéma jsou veřejný kontrakt: pole se přidávají, nemažou.
- Do logů nepatří osobní údaje.
- Důležitá rozhodnutí zapisuj jako krátké ADR do `o2/docs/adr/`.

## Fáze 2: agentic software factory

Jde o dvě vrstvy. **Harness** je projekt připravený tak, aby v něm agent pracoval spolehlivě: pravidla, kontroly, viditelné chyby. **Dispečer** je program, který agentům rozdává úkoly. Nejdřív harness, protože bez něj by dispečer jen rychleji vyráběl špatné změny.

| # | Krok | Stav |
|---|---|---|
| 1 | **Kontext:** krátký rozcestník `CLAUDE.md`, podrobnosti v dokumentaci | hotovo |
| 2 | **Životní cyklus:** `docs/agents/workflow.md`, člověk schvaluje zadání a sloučení | sepsáno, nevyzkoušeno |
| 3 | **Kontroly:** `./dev.sh check` a `smoke`, styl a stavba kódu, agent `reviewer` | hotovo, jen v místním Gitu |
| 3b | **Oddělené kopie:** každý git worktree má vlastní běžící systém | hotovo |
| 3c | **Průběžný úklid** a vynucení kontrol přes GitHub | odloženo |
| 4 | **První skutečné úkoly** podle postupu, s měřením | úkoly čekají na schválení v `.scratch/` |
| 5 | **Dispečer:** vlastní malá obdoba [Symphony](https://github.com/openai/symphony) v Kotlinu | potom |
| 6 | **Pokus pro kolegu:** 5 až 10 stejných úkolů s pravidly a bez nich | potom |

Právě bod 6 je dobrá věc, kterou můžeš přinést: naměřený podklad pro firemní standard.

### Úkoly pro agenty

Až bude software factory stát, opraví se v ní to, co ve fázi 1 chybí:

- časový limit pro objednávku, na kterou síť neodpověděla
- hlídání dead-letter topiců a vracení zpráv ke zpracování
- číslo verze v událostech, aby starší nepřepsala novější
- zátěž 600 dotazů/s s více instancemi a pomalý start služeb
- průchod přes gateway (`./dev.sh smoke`) spouštět i v CI
- první běh CI na GitHubu a nasazení do Kubernetes

## Na co se zeptat kolegy

- Jakou GraphQL gateway používáte? Do té doby počítám s Apollo Routerem; principy jsou u ostatních stejné.
- V jakém formátu posíláte události (JSON, Avro, Protobuf) a máte schema registry?
- Spring MVC, nebo WebFlux a korutiny?
