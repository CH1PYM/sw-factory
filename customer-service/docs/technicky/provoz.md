# Provoz: sledování, zátěž, nasazení

## Tři druhy signálů

- **Metriky** odpoví, *jestli* je problém: čísla v čase, levná.
- **Stopy (traces)** ukážou, *kde* je: cesta jednoho požadavku přes služby.
- **Logy** řeknou, *proč*. V každém řádku je ID stopy, takže se dají spojit.

Služby posílají metriky a stopy protokolem **OpenTelemetry** do jednoho kontejneru s Grafanou (`http://localhost:3000`, přihlášení `admin`/`admin`). Logy zatím zůstávají v kontejnerech.

## Stopa přes Kafku

Každý požadavek nese hlavičku `traceparent` s ID stopy. Přes HTTP ji předají knihovny samy. S outboxem to nestačí, protože zprávu odesílá jiné vlákno o chvíli později. Proto:

1. `Outbox` uloží `traceparent` do řádku s událostí.
2. `OutboxRelay` ho přidá do hlaviček zprávy.
3. Příjemce na stopu naváže (`spring.kafka.listener.observation-enabled`).

Stopu najdeš v Grafaně: **Explore → Tempo → Search**.

**Vzorkování:** lokálně se ukládá každá stopa. V produkci stačí jednotky procent. Rozhodne gateway a ostatní se přidají, aby stopy nebyly děravé.

## Co sledovat

| Metrika | Co znamená |
|---|---|
| `http_server_requests_milliseconds` | rychlost odpovědí; sleduj 95. a 99. percentil, ne průměr |
| `kafka_consumer_fetch_manager_records_lag_max` | příjemce nestíhá |
| `outbox_oldest_age_seconds` | události neodcházejí do Kafky |
| `hikaricp_connections_pending` | požadavky čekají na databázové spojení |

GraphQL chyby mají HTTP 200, takže je metrika HTTP kódů neukáže. Měř i `graphql_request_*` podle výsledku.

## Zátěžový test

`load/prehled.js` posílá stálý počet dotazů za sekundu. Je to důležité: kdyby čekal na odpovědi, zpomalená služba by dostala méně práce a test by problém zakryl.

Naměřeno na tvém notebooku: po jedné instanci od každé služby, milion zákazníků v databázi a souběžně 500 záznamů o spotřebě za sekundu. Všechny dotazy šly od jednoho přihlášeného zákazníka, takže jeho data byla v paměti. Skutečný provoz bude pomalejší.

| Zátěž | Stav služeb | 95 % odpovědí do | Chyby |
|---|---|---|---|
| 120/s | hned po startu | 411 ms | 0 % |
| 120/s | zahřáté | 25 ms | 0 % |
| 200/s | hned po startu | 2,3 s | 90 % |
| 200/s | zahřáté | 63 ms | 0 % |
| 300/s | zahřáté | 48 ms | 0 % |
| 600/s | zahřáté | 1,4 s | 12 % |

**Co z toho plyne:**

- **Cíl 95 % do 200 ms** platí do 300/s, ale jen na zahřátých službách.
- **Špička 600/s** na jeden notebook neprošla. Došel procesor (load 27 na 16 vláknech), kde spolu soutěžilo všech devět kontejnerů i generátor zátěže. Databáze ani spojení limit nebyly. Víc instancí by pomoct mělo, ale to jsem **neověřil**.
- **Studený start je skutečný problém.** Java kód nejdřív interpretuje a teprve potom překládá do strojového. Nová instance tak nezvládne plnou zátěž hned.
- **Přetížení se samo zhoršuje.** Gateway po 2 sekundách vzdá čekání, ale služba na dotazu pracuje dál.

Jak se studený start řeší: víc menších instancí, zahřívací dotazy před zapojením do provozu, postupné přidávání provozu nebo AOT cache v novějších verzích Javy.

## Odolnost, kterou jsem vyzkoušel

| Zásah | Výsledek |
|---|---|
| `kill -9` na `usage-service` při zpracování | po restartu 75 871 záznamů, součty sedí na kilobajt |
| zastavená Kafka | registrace prošla, událost počkala v outboxu a po startu odešla |
| nedostupná `usage-service` | přehled přišel bez spotřeby |

## Timeouty

Každé volání po síti musí mít limit a vnější musí být delší než vnitřní:

```
gateway celkem 5 s  >  volání služby 2 s
databáze: spojení 2 s, příkaz 5 s
```

Všimni si nedostatku: příkaz v databázi smí běžet 5 sekund, i když gateway čeká jen 2. Limit je tu jako pojistka proti zaseknutí, pro rychlé služby by měl být kratší.

## Image

`infra/Dockerfile` rozdělí aplikaci na vrstvy. Knihovny se mění málo, takže se při nasazení přenáší jen tvůj kód. Proces neběží jako root.

## Kubernetes

Soubory v `k8s/` jsou zkontrolované proti schématu Kubernetes, ale **na žádném clusteru neběžely**. Chybí v nich gateway, databáze a Kafka, ty obvykle dodává platforma.

- **`livenessProbe`** selže → restart. Nesmí záviset na databázi, jinak její výpadek restartuje všechny služby naráz.
- **`readinessProbe`** selže → instance nedostává provoz.
- **`startupProbe`** dá aplikaci čas nastartovat.
- **Paměť:** `requests` a `limits` jsou stejné, aby aplikaci nezabil nedostatek paměti na uzlu.
- **Postupné nasazení:** `maxUnavailable: 0` nejdřív spustí novou instanci a až pak vypne starou.
- **HPA** přidává instance podle procesoru. U příjemců Kafky je strop počet partitions a vhodnější metrikou je lag (umí to KEDA).

## CI

`.github/workflows/ci.yaml` při každém pull requestu otestuje služby, sestaví image, ověří skládání schémat a kompatibilitu. Prošel kontrolou nástrojem actionlint, na GitHubu ale ještě neběžel, protože repozitář nemá remote.

## Zkontroluj se

- Proč liveness nesmí kontrolovat databázi?
- Proč test posílá stálý počet dotazů, místo aby čekal na odpověď?
- Lag roste, procesor je na 20 %. Co zkontroluješ?
