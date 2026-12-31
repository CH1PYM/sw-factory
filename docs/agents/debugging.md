# Hledání chyby v běžícím systému

Příkazy spouštěj v kořeni repozitáře po `./dev.sh up`. Začni u `./dev.sh smoke`, řekne ti, který krok selhal. Příkazy `docker compose -f infra/compose.yaml` se v každém worktree týkají jeho vlastní kopie.

## Logy

```bash
docker compose -f infra/compose.yaml logs --since 5m order-service
```

V hranatých závorkách je ID stopy, stejné ve všech službách.

## Kde požadavek skončil

Najdi stopu objednávky v Tempu. Bez filtru uvidíš hlavně úlohy na pozadí:

```bash
docker compose -f infra/compose.yaml exec observability curl -sG localhost:3200/api/search --data-urlencode 'q={ name = "activation.requests.v1 process" }' --data-urlencode limit=5
```

Celá stopa podle ID:

```bash
docker compose -f infra/compose.yaml exec observability curl -s localhost:3200/api/traces/<traceID>
```

## Metriky

```bash
docker compose -f infra/compose.yaml exec observability curl -sG localhost:9090/api/v1/query --data-urlencode 'query=outbox_oldest_age_seconds'
```

| Metrika | Co ukazuje |
|---|---|
| `outbox_oldest_age_seconds` | události neodcházejí do Kafky |
| `kafka_consumer_fetch_manager_records_lag_max` | příjemce nestíhá |
| `hikaricp_connections_pending` | čeká se na spojení do databáze |

## Kafka

Kam skupina dočetla:

```bash
docker compose -f infra/compose.yaml exec kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --describe --group order-service
```

Obsah topicu. Odložené zprávy jsou v `order-service.dlt` a `usage-service.dlt`, důvod je v hlavičkách:

```bash
docker compose -f infra/compose.yaml exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic order-service.dlt --from-beginning --timeout-ms 5000 --property print.key=true --property print.headers=true
```

## Databáze

Uživatel a databáze mají stejné jméno: `customer`, `orders`, `usage`.

```bash
docker compose -f infra/compose.yaml exec postgres psql -U orders orders -c 'select id, status, created_at from customer_order order by created_at desc limit 5'
```

## Časté příčiny

| Příznak | Příčina |
|---|---|
| GraphQL vrátí jen `INTERNAL_ERROR` | skutečná chyba je v logu služby |
| `CUSTOMER_NOT_READY` hned po registraci | událost ještě nedorazila, chvíli počkej |
| 401 na všechno | token platí 5 minut, nebo nesedí adresa Keycloaku |
| `null` místo celého objektu | selhalo povinné pole (`!`) uvnitř něj |
| po `kill -9` příjemce minutu nečte | Kafka čeká, až původní příjemce vyprší |
