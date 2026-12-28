# PostgreSQL v projektu

Každá služba má vlastní databázi a uživatele (`infra/postgres-init.sql`). Do cizí se nedostane, takže nikdo nemůže vytvořit skrytou závislost dotazem přes dvě služby.

## Transakce a izolace

Výchozí úroveň je **Read Committed**: každý příkaz vidí to, co bylo potvrzené v okamžiku, kdy začal. Dva příkazy v jedné transakci tedy mohou vidět různá data.

Vzorec „zkontroluj a pak zapiš“ proto není bezpečný. Souběh řešíme čtyřmi způsoby:

| Způsob | Kde | Kdy ho použít |
|---|---|---|
| Unikátní index | e-mail, `request_id` | pravidlo „nejvýš jednou“ |
| Částečný unikátní index | `customer_order_pending_uq` | „nejvýš jedna rozpracovaná objednávka na službu“ |
| Optimistický zámek (`@Version`) | zákazník, objednávka, služba | konflikty jsou vzácné |
| Pesimistický zámek (`for update skip locked`) | outbox | víc pracovníků si dělí frontu |

Částečný index si zapamatuj, vyjádří pravidlo, na které bys jinak potřeboval zamykání:

```sql
create unique index customer_order_pending_uq
    on customer_order (subscription_id) where status = 'PENDING';
```

## MVCC a úklid

`update` řádek nepřepíše, ale vytvoří novou verzi a stará zůstane, dokud ji někdo může vidět. Čtení díky tomu neblokuje zápis. Staré verze uklízí **autovacuum**.

Co mu brání: dlouhé transakce. Jedna zapomenutá otevřená transakce zadrží úklid v celé databázi a tabulky rostou. I proto máme `open-in-view: false` a limit na příkaz.

## Indexy

- Index pomůže, jen když dotaz odpovídá jeho výrazu. `lower(email) = ?` použije index nad `lower(email)`, `email = ?` ne.
- U složeného indexu záleží na pořadí sloupců. `(message_key, seq)` slouží dotazu na klíč a rozsah pořadí, dotazu jen na `seq` ne.
- Každý index zpomaluje zápis. `usage_record` má proto jen primární klíč.

Vždy ověřuj plánem:

```sql
explain (analyze, buffers) select ...;
```

Hledej `Seq Scan` nad velkou tabulkou a velký rozdíl mezi odhadem a skutečným počtem řádků.

## Partitioning

`usage_record` je rozdělená na oddíly po dnech. Aplikace vidí jednu tabulku, PostgreSQL uvnitř vybere správný oddíl.

- **Mazání:** `drop table` celého dne je okamžitý. `delete` sto milionů řádků by trval dlouho a nechal po sobě stejný objem k úklidu.
- **Zápis:** index aktuálního dne je malý a vejde se do paměti.
- **Cena:** primární klíč musí obsahovat sloupec, podle kterého se dělí. Unikátnost `record_id` proto platí jen spolu s `occurred_at`.

Pozor na název: partition v Kafce a v PostgreSQL jsou dvě různé věci.

## Součet místo surových dat

Aplikace chce spotřebu za měsíc. Sčítat ji při každém dotazu by bylo drahé, takže `usage_monthly` drží průběžný součet. Vložení i přičtení je jeden příkaz, a proto se nemohou rozejít:

```sql
with inserted as (
    insert into usage_record ... on conflict do nothing
    returning subscription_id, used_kb, occurred_at
)
insert into usage_monthly ...
select ... sum(used_kb) from inserted group by 1, 2
on conflict (subscription_id, month) do update
    set used_kb = usage_monthly.used_kb + excluded.used_kb
```

`returning` vrátí jen řádky, které se skutečně vložily. Duplicita se tak do součtu nedostane.

## Spojení

Každé spojení je proces na serveru, proto se jimi šetří. Spočítej si to: 10 instancí × 10 spojení je už 100, tedy celý výchozí limit PostgreSQL. Při větším počtu instancí se před databázi dává **PgBouncer**.

`statement_timeout=5000` ukončí každý příkaz po 5 sekundách. Platí i pro migrace. Dlouhá migrace si ho musí na začátku souboru vypnout: `set local statement_timeout = 0;`

## Migrace bez výpadku

Při nasazení běží chvíli stará i nová verze aplikace. Schéma musí vyhovovat oběma, takže se mění po krocích:

1. **Rozšířit:** přidat nepovinný sloupec. Nová aplikace píše do starého i nového.
2. **Doplnit** hodnoty po dávkách.
3. **Zúžit:** až stará verze neběží, zpovinnit a starý sloupec smazat.

Na velké tabulce index vytvářej přes `create index concurrently`, jinak zablokuje zápis.

## Zkontroluj se

- Proč unikátní index ochrání před souběhem, a `if (exists)` ne?
- Co způsobí transakce otevřená několik hodin?
- Proč se stará spotřeba maže přes `drop table`?
