# Od zadání po schválení

Člověk rozhoduje, co se má udělat a jestli je to dobře. Agent dělá všechno mezi tím.

```
zadání ──► schválení ──► plán ──► kód a testy ──► kontroly ──► review ──► schválení
agent       ČLOVĚK       agent       agent          stroj     jiný agent    ČLOVĚK
                                       ▲                │          │
                                       └──── oprava ────┴──────────┘
```

## Stav úkolu

Úkol je soubor v `.scratch/<téma>/issues/`. Stav je na řádku `Status:`.

| Stav | Kdo ho nastaví | Co znamená |
|---|---|---|
| `needs-triage` | kdokoli | napsané, čeká na schválení |
| `needs-info` | agent | chybí rozhodnutí člověka, otázka je v `## Comments` |
| `ready-for-agent` | **člověk** | schválené, agent smí začít |
| `in-progress` | agent | pracuje se na něm |
| `in-review` | agent | kontroly i review prošly, čeká na člověka |
| `done` | **člověk** | sloučeno do `main` |

## Kroky

1. **Zadání.** Podle `ticket-template.md`. Kritéria jsou chování, které jde ověřit testem, ne popis kódu.
2. **Plán.** Agent přečte úkol a dotčený kód a do `## Comments` napíše nejvýš deset řádků: co změní, jaký test to dokáže, co je riskantní. Když narazí na rozhodnutí, které v zadání není a špatná volba by byla drahá, nastaví `needs-info` a skončí.
3. **Kód.** Vlastní větev `<číslo>-<název>`. Nejdřív test, který selže, potom změna. Nic navíc mimo zadání, jiné nálezy zapíše jako nový úkol s `needs-triage`.
4. **Kontroly.** `./dev.sh check`, při změně toku mezi službami i `up` a `smoke`.
5. **Review.** Jiný agent v čistém kontextu, který dostane jen úkol a rozdíl proti `main`. Autor svou práci neschvaluje.
6. **Předání.** Agent vyplní `## Výsledek`, nastaví `in-review` a skončí.

**Kdy přestat:** když stejná kontrola selže třikrát po sobě, nebo review vrátí změnu podruhé. Další pokusy většinou jen přidávají kód. Zapiš, co nefunguje, a předej to člověku.

## Na co se dívá review

Stroj už ověřil testy a pravidla. Review hledá to, co stroj nevidí:

- Splňuje změna každé kritérium? Který test to dokazuje?
- Co se stane, když zpráva přijde dvakrát, pozdě nebo ve špatném pořadí?
- Co se stane při pádu mezi dvěma kroky? Co je ve stejné transakci?
- Dvě instance služby naráz: může něco proběhnout dvakrát?
- Dostane se uživatel k cizím datům přes nový dotaz, mutaci nebo `_entities`?
- Funguje změna, když ještě běží stará verze jiné služby?
- Je tu něco, co zadání nechtělo?

Každý nález má mít soubor, řádek a konkrétní situaci, kdy se chyba projeví.

## Když agent selže

Neopravuj jen výsledek. Zeptej se, co mu chybělo, a doplň to sem:

| Příčina | Kam s tím |
|---|---|
| nevěděl | dokumentace, rozcestník v `CLAUDE.md` |
| věděl a porušil | nové pravidlo v `tools/check-rules.mjs` |
| neviděl, že to nefunguje | test nebo krok ve `smoke` |
| zadání bylo nejasné | šablona úkolu |

Kontrola je lepší než věta v dokumentaci: funguje pokaždé a chybová hláška agentovi rovnou řekne, co s tím.

## Měření

Do `## Výsledek` patří: prošlo napoprvé (ano/ne), počet vrácení z review, čas, cena, co musel udělat člověk. Z toho se později porovná práce s pravidly a bez nich.
