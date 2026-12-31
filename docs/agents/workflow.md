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
3. **Kód.** Vlastní větev a kopie projektu, viz níže. Nejdřív test, který selže, potom změna. Nic navíc mimo zadání, jiné nálezy zapíše jako nový úkol s `needs-triage`.
4. **Kontroly.** `./dev.sh check`, při změně toku mezi službami i `up` a `smoke`.
5. **Review.** Autor uloží změnu do Gitu, spustí `./dev.sh review` a zavolá agenta `reviewer`. Předá mu jen cestu k úkolu, ne vlastní shrnutí, aby ho neovlivnil. Kontrolor umí jen číst. Verdikt autor zapíše do `## Comments` celý, i s nálezy, se kterými nesouhlasí.
6. **Předání.** Agent vyplní `## Výsledek`, nastaví `in-review` a skončí.

**Kdy přestat:** když stejná kontrola selže třikrát po sobě, nebo review vrátí změnu podruhé. Další pokusy většinou jen přidávají kód. Zapiš, co nefunguje, a předej to člověku.

## Vlastní kopie pro každý úkol

```bash
git worktree add ../o2-<název> -b <název>
```

Agent pak pracuje v nové složce. Při prvním příkazu `./dev.sh` dostane číslo a s ním vlastní kontejnery, data a porty, takže víc agentů si nepřekáží. Jeden běžící systém zabere několik GB paměti, zároveň jich proto pouštěj jen pár. Testy a `check` běžící systém nepotřebují.

Po sloučení kopii ukliď. Nejdřív vypni kontejnery, potom odstraň složku:

```bash
(cd ../o2-<název> && ./dev.sh down)
```

```bash
git worktree remove ../o2-<název>
```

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
