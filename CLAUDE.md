# Samoobsluha operátora

Backend mobilního operátora: zákazník si objedná tarif a vidí spotřebu. Kotlin 2.4, Spring Boot 4.2, JDK 25, PostgreSQL 18, Kafka 4.1, GraphQL Federation.

Tenhle soubor je rozcestník. Podrobnosti čti až ve chvíli, kdy je potřebuješ.

## Kde co je

| Složka | Vlastní |
|---|---|
| `customer-service/` | zákazníka a jeho vazbu na přihlášení |
| `order-service/` | tarify, objednávky, mobilní služby |
| `usage-service/` | záznamy a součty spotřeby |
| `network-simulator/` | hraje mobilní síť, není součást produktu |
| `gateway/` | složené GraphQL schéma a nastavení routeru |
| `infra/`, `k8s/`, `load/` | lokální běh, nasazení, zátěžový test |

| Potřebuješ | Čti |
|---|---|
| celek na jednom příkladu | `customer-service/docs/PRUVODCE.md` |
| jak funguje technologie u nás | `customer-service/docs/technicky/` |
| proč je služba postavená takhle | `customer-service/docs/tutorial/` |
| pojmy a názvy | `GLOSSARY.md` |
| důvody rozhodnutí | `docs/adr/` |
| postup od zadání po schválení | `docs/agents/workflow.md` |
| hledání chyby v běžícím systému | `docs/agents/debugging.md` |

## Příkazy

Spouštěj v kořeni repozitáře.

| Příkaz | K čemu |
|---|---|
| `./dev.sh rules` | pravidla projektu, asi vteřina |
| `(cd order-service && ./gradlew test --tests '*OrderFlowTests')` | jedna třída testů |
| `./dev.sh format` | srovná styl Kotlinu |
| `./dev.sh check` | všechny kontroly |
| `./dev.sh review` | připraví změnu pro agenta `reviewer` |
| `./dev.sh up`, `./dev.sh smoke` | spustí systém a projde ho přes gateway |
| `npm --prefix gateway run compose` | po každé změně `schema.graphqls` |

`./dev.sh down` smaže i data této kopie. Každý git worktree má vlastní kopii systému s jinými porty, vypíše je `./dev.sh up`. Porty v dokumentaci platí pro hlavní složku.

## Pravidla

Hvězdička znamená, že pravidlo hlídá `./dev.sh rules` nebo `check`.

- Služba nesahá do databáze jiné služby a přímo ji nevolá.* Data dostane událostí.
- Balíčky se používají jen jedním směrem a controller nesahá na databázi.* Povolené směry jsou v `tools/check-rules.mjs`.
- Událost jde přes `Outbox` ve stejné transakci jako změna.*
- Příjemce z Kafky zvládne stejnou zprávu dvakrát.
- Hotová migrace se nemění, přidá se nová.* Změna s daty jde po krocích: nepovinný sloupec, doplnit, zpovinnit.
- Z GraphQL ani z událostí se pole nemažou a nemění typ.* (události hlídá jen review)
- Každé čtení i změna ověří vlastníka, i v metodách `@EntityMapping`. Cizí objekt odpoví stejně jako neexistující.
- Jméno, e-mail ani telefon nepatří do událostí ani logů.
- Testy běží proti skutečnému PostgreSQL a Kafce a nevypínají se.*
- Balíček `outbox` je v `customer-service` a `order-service` shodný.*
- Nová závislost nebo služba potřebuje souhlas člověka.

Když pravidlo překáží, neobcházej ho ani neupravuj kontrolu. Napiš proč a zeptej se.

## Hotovo znamená

1. Nové chování má test, který bez změny selže.
2. `./dev.sh check` prošel. Když ne, napiš to i s výpisem.
3. Při změně toku mezi službami prošel i `./dev.sh smoke`.
4. Agent `reviewer` vrátil `V POŘÁDKU`. Předej mu jen cestu k úkolu.
5. Dotčená dokumentace odpovídá kódu, včetně ukázek v `docs/tutorial/`.
6. Změna je na vlastní větvi. Do `main` slučuje člověk.

## Agent skills

### Issue tracker

Issues and specs live as local markdown files under `.scratch/` at the repo root (`o2/`). See `docs/agents/issue-tracker.md`.

### Triage labels

The five default labels: `needs-triage`, `needs-info`, `ready-for-agent`, `ready-for-human`, `wontfix`. See `docs/agents/triage-labels.md`.

### Domain docs

Single-context: one `GLOSSARY.md` and `docs/adr/` at the repo root (`o2/`). See `docs/agents/domain.md`.
