# Samoobsluha operátora

Výukový projekt: backend, přes který si zákazník prohlíží své mobilní služby a objednává tarify. Kotlin, Spring Boot, Kafka, PostgreSQL a GraphQL Federation.

```
klient ─► gateway :4000 ─┬─► customer-service :8084 ─┐
                         ├─► order-service    :8082 ─┼─► každá vlastní PostgreSQL databáze
                         └─► usage-service    :8083 ─┘
                                  ▲
        network-simulator :8090 ──┴── služby si posílají události přes Kafku
```

## Spuštění

Potřebuješ Docker, JDK 25 a Node.js 18 nebo novější.

```bash
./dev.sh up
```

Po startu dej službám asi půl minuty. Získej token uživatele `jana` (nebo `petr`):

```bash
./dev.sh token jana
```

Otevři `http://localhost:4000`, vlož hlavičku `Authorization: Bearer <token>` a posílej postupně:

```graphql
mutation { registerCustomer(input: {firstName: "Jana", lastName: "Nová", email: "jana@example.com"}) { id } }

mutation { orderSubscription(input: {requestId: "11111111-1111-4111-8111-111111111111", tariffCode: "START"}) { id status } }

{ me { firstName subscriptions { id phoneNumber tariff { name } usage { usedMb remainingMb } } } }
```

Token platí 5 minut. Pro další objednávku změň `requestId`.

| Co | Kde |
|---|---|
| GraphQL Sandbox | `http://localhost:4000` |
| Grafana (metriky, stopy) | `http://localhost:3000`, `admin`/`admin` |
| Keycloak | `http://localhost:8180`, `admin`/`admin` |

Všechny kontroly jako v CI:

```bash
./dev.sh check
```

Průchod běžícího systému od přihlášení po přehled:

```bash
./dev.sh smoke
```

Druhá kopie systému vedle téhle vznikne v novém `git worktree`, porty dostane sama. Víc v [postupu](docs/agents/workflow.md).

Vypnutí, smaže i data:

```bash
./dev.sh down
```

## Dokumentace

- **Začni tady:** [průvodce celým projektem na jednom příkladu](customer-service/docs/PRUVODCE.md)
- **[Plán](customer-service/docs/PLAN.md)** a **[slovník pojmů](GLOSSARY.md)**
- **Práce s agenty:** [pravidla](CLAUDE.md), [postup od zadání po schválení](docs/agents/workflow.md), [hledání chyb](docs/agents/debugging.md), úkoly jsou v `.scratch/`
- **Lekce**, co vzniklo a proč: [1 základ](customer-service/docs/tutorial/01-customer-service.md), [2 outbox](customer-service/docs/tutorial/02-kafka-outbox.md), [3 objednávky](customer-service/docs/tutorial/03-order-service.md), [4 gateway](customer-service/docs/tutorial/04-federation-gateway.md), [5 přihlášení](customer-service/docs/tutorial/05-prihlaseni.md), [6 spotřeba](customer-service/docs/tutorial/06-usage-service.md), [7 provoz](customer-service/docs/tutorial/07-provoz.md), [8 CI](customer-service/docs/tutorial/08-ci-nasazeni.md)
- **Jak to funguje:** [Kafka](customer-service/docs/technicky/kafka.md), [PostgreSQL](customer-service/docs/technicky/postgresql.md), [Kotlin a Spring](customer-service/docs/technicky/kotlin-spring.md), [GraphQL Federation](customer-service/docs/technicky/graphql-federation.md), [bezpečnost](customer-service/docs/technicky/bezpecnost.md), [provoz](customer-service/docs/technicky/provoz.md)
