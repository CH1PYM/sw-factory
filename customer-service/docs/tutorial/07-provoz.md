# Lekce 7: Sledování a zátěž

Systém funguje. Teď potřebujeme vidět, co dělá, a změřit, kolik vydrží.

## Jaký problém řešíme

Jedna objednávka projde gateway, třemi službami a několika topicy. Když trvá dlouho, potřebuješ odpověď na tři otázky a na každou je jiný nástroj:

| Otázka | Nástroj |
|---|---|
| Je něco špatně? | **metriky**: čísla v čase |
| Kde to vázne? | **stopy** (traces): cesta jednoho požadavku |
| Proč? | **logy** |

Služby posílají metriky a stopy standardem **OpenTelemetry**. Kdo je přijímá, je jim jedno, takže výměna Grafany za jiný nástroj znamená jen jiné nastavení. Logy zatím zůstávají v kontejnerech.

## Co kde je

| Soubor | K čemu je |
|---|---|
| `*/outbox/Outbox.kt`, `V4__add_outbox_traceparent.sql` | stopa pokračuje i přes outbox |
| `*/outbox/OutboxMetrics.kt` | stáří nejstarší neodeslané události |
| `infra/compose.yaml` (`observability`) | Grafana, Prometheus (metriky) a Tempo (stopy) v jednom |
| `load/prehled.js` | zátěžový test hlavní obrazovky |
| `load/seed.sh` | milion zákazníků do databází |

## Krok 1: stopa přes Kafku

Každý požadavek nese hlavičku `traceparent` s číslem stopy. Přes HTTP si ji služby předají samy. Outbox ale řetěz přeruší: zprávu odesílá jiné vlákno o chvíli později a o původním požadavku nic neví.

Číslo stopy proto uložíme k události. `Outbox.kt`:

```kotlin
/** Odesílá jiné vlákno v jiném čase, proto se stopa požadavku ukládá vedle události (formát W3C). */
private fun currentTraceparent(): String? =
	tracer.currentSpan()?.context()?.let { "00-${it.traceId()}-${it.spanId()}-${if (it.sampled() == true) "01" else "00"}" }
```

A při odesílání ho vrátíme do hlavičky. `OutboxRelay.kt`:

```kotlin
private fun PendingEvent.toRecord() = ProducerRecord<String, String>(topic, messageKey, payload).also { record ->
	traceparent?.let { record.headers().add("traceparent", it.toByteArray()) }
}
```

Příjemce naváže díky `spring.kafka.listener.observation-enabled: true`. Simulátor hlavičku ze žádosti kopíruje do odpovědi, jinak by stopa skončila u něj.

Takhle vypadá skutečná stopa jedné objednávky, časy jsou v milisekundách od začátku:

```
   0  gateway             mutation
   7  order-service       graphql mutation
 547  network-simulator   activation.requests.v1 process
 625  order-service       activation.results.v1 process
1074  network-simulator   subscription.events.v1 process
2676  usage-service       subscription.events.v1 process
```

Mezery kolem 500 ms před první a třetí zprávou jsou čekání na další běh outboxu, který se spouští každých 500 ms. Přesně tohle z logů jednotlivých služeb nevyčteš.

## Krok 2: vlastní metrika

Spring sám měří HTTP, databázová spojení, Kafku i JVM. O našem outboxu ale nic neví:

```kotlin
/** Stáří nejstarší čekající události. Roste-li, Kafka neběží nebo relay nestíhá. */
@Component
class OutboxMetrics(private val jdbc: JdbcClient) : MeterBinder {

	override fun bindTo(registry: MeterRegistry) {
		Gauge.builder("outbox.oldest.age", this) { it.oldestAgeSeconds() }.baseUnit("seconds").register(registry)
	}

	private fun oldestAgeSeconds(): Double =
		jdbc.sql("select coalesce(extract(epoch from now() - (select created_at from outbox_event order by seq limit 1)), 0)")
			.query(Double::class.java).single()
}
```

**Gauge** je hodnota, která roste i klesá. Při každém odečtu se spustí dotaz. Měříme **stáří**, ne počet: sto událostí starých vteřinu je v pořádku, jedna stará hodinu je problém.

Co stojí za to sledovat:

| Metrika | Roste, když |
|---|---|
| `outbox_oldest_age_seconds` | události neodcházejí do Kafky |
| `kafka_consumer_fetch_manager_records_lag_max` | příjemce nestíhá |
| `hikaricp_connections_pending` | požadavky čekají na spojení do databáze |
| `http_server_requests_milliseconds` | odpovědi se zpomalují |

GraphQL chyby mají většinou HTTP 200, takže k nim patří ještě `graphql_request_*`.

## Krok 3: zátěžový test

`load/prehled.js`

```javascript
export const options = {
  scenarios: {
    prehled: {
      // Posílá stálý počet dotazů za sekundu bez ohledu na rychlost odpovědí, jako skuteční uživatelé.
      executor: "constant-arrival-rate",
      rate: Number(__ENV.RATE || 120),
      timeUnit: "1s",
      duration: __ENV.DURATION || "30s",
      preAllocatedVUs: 50,
      maxVUs: 500,
    },
  },
  thresholds: {
    http_req_duration: ["p(95)<200"],
    checks: ["rate>0.999"],
    dropped_iterations: ["count==0"],
  },
};
```

- **`constant-arrival-rate`** posílá stálý počet dotazů za sekundu bez ohledu na rychlost odpovědí. Kdyby test čekal na odpověď a teprve pak poslal další, zpomalená služba by dostala méně práce a problém by se schoval.
- **`p(95)<200`**: 95 % odpovědí musí přijít do 200 ms. Průměr nestačí, protože v něm se pomalé odpovědi ztratí.
- **`dropped_iterations`** hlídá, že k6 opravdu stihl poslat, co měl.
- Test kontroluje i **obsah** odpovědi. Podle HTTP kódu by chyby nepoznal.

## Vyzkoušej

Příkazy spouštěj ve složce `o2/` při běžícím systému. Potřebuješ nástroj `k6`.

**1. Najdi stopu objednávky.** Pošli objednávku podle lekce 3. Pak otevři `http://localhost:3000` (`admin`/`admin`), **Explore → Tempo → TraceQL** a zadej:

```
{ name = "activation.requests.v1 process" }
```

Bez filtru bys viděl hlavně opakované úlohy na pozadí, třeba pravidelné spouštění outboxu.

**2. Naplň databáze** milionem zákazníků. Trvá to asi 2 minuty:

```bash
./load/seed.sh
```

**3. Spusť zátěž dvakrát za sebou** a porovnej `p(95)`:

```bash
k6 run -e RATE=120 load/prehled.js
```

Po čerstvém startu první běh limit 200 ms nejspíš nesplní, další už ano. Java kód nejdřív interpretuje a často používané části překládá až za běhu.

**4. Zvyšuj `RATE`**, dokud test neselže. To je limit tvého počítače.

**5. Zastav Kafku** a sleduj `outbox_oldest_age_seconds` v Grafaně (**Explore → Prometheus**). Aby bylo co měřit, pošli mezitím objednávku s novým `requestId`:

```bash
docker compose -f infra/compose.yaml stop kafka
```

```bash
docker compose -f infra/compose.yaml start kafka
```

## Co je změřené

Po jedné instanci od každé služby, vše na jednom notebooku, zahřáté:

| Zátěž | 95 % odpovědí do | Chyby |
|---|---|---|
| 120/s | 25 ms | 0 % |
| 300/s | 48 ms | 0 % |
| 600/s | 1,4 s | 12 % |

Cíl 200 ms platí do 300 dotazů za sekundu. **Plánovaná špička 600/s neprošla**, došel procesor. Jestli pomůže víc instancí, jsem nezkoušel. Celá tabulka i se studeným startem je v [Provozu](../technicky/provoz.md).

## Rozhodnutí a jejich cena

- **Lokálně se ukládá každá stopa.** V produkci by to bylo drahé, v `k8s/config.yaml` je proto 5 %. Rozhoduje gateway a ostatní se přidají, aby stopy nebyly děravé.
- **Všechny dotazy v testu jsou od jednoho zákazníka.** Jeho data jsou v paměti databáze, takže skutečný provoz bude pomalejší.

## Kontrolní otázky

- Proč měříme stáří nejstarší události, a ne jejich počet?
- Průměr je 50 ms a zákazníci si stěžují. Jak je to možné?
- Proč by stopa bez sloupce `traceparent` skončila v `order-service`?
- Lag roste a procesor je na 20 %. Kde budeš hledat?

Víc: [Provoz](../technicky/provoz.md)
