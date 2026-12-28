# Lekce 6: usage-service

Mobilní síť nepřetržitě posílá záznamy o spotřebě dat. Služba je sčítá a gateway z nich ukáže, kolik zbývá.

V lekci 3 šlo o to, aby se neztratila jediná objednávka. Tady se přidává **objem**: navrhovaná špička je 5 000 záznamů za sekundu, 100 milionů denně.

## Jaký problém řešíme

Postup z lekce 3, tedy jedna zpráva, jedna transakce a jeden řádek v `processed_event`, by tu nestačil:

- 5 000 transakcí za sekundu zbytečně zatíží databázi.
- Tabulka by za 90 dní měla 9 miliard řádků. Sečíst z ní spotřebu při každém otevření aplikace nejde.
- Smazat z ní staré řádky přes `delete` by trvalo hodiny.

Řešení má tři části: **dávky**, **průběžný součet** a **tabulku rozdělenou po dnech**.

```
usage.recorded.v1 ──► dávka až 1 000 záznamů
(12 partitions)              │  jeden SQL příkaz
                             ├──► usage_record    surové záznamy, oddíl na každý den
                             └──► usage_monthly   součet, jeden řádek na službu a měsíc
                                       │
                                       └──► gateway čte jen tohle
```

## Co kde je

| Soubor v `usage-service` | K čemu je |
|---|---|
| `UsageListener.kt` | čte z Kafky po dávkách, vadné záznamy oddělí |
| `UsageStore.kt` | uloží dávku a přičte součty jedním SQL |
| `UsagePartitions.kt` | zakládá denní oddíly tabulky a maže staré |
| `KnownSubscriptions.kt` | vlastní kopie služeb a limitů |
| `UsageController.kt` | pole `usage` pro gateway |
| `KafkaConfig.kt` | opakování a dead-letter topic jako v lekci 3 |

Záznamy vyrábí `UsageSimulator.kt` v `network-simulator`.

## Krok 1: tabulky

`V1__create_usage_tables.sql`

```sql
-- Surové záznamy, jeden oddíl na den (UTC). Oddíly zakládá a maže UsagePartitions.
-- Klíč musí obsahovat sloupec, podle kterého se dělí.
create table usage_record (
    record_id       uuid        not null,
    subscription_id uuid        not null,
    used_kb         bigint      not null check (used_kb >= 0),
    occurred_at     timestamptz not null,
    primary key (record_id, occurred_at)
) partition by range (occurred_at);

-- Průběžný součet, ze kterého se čte. Dotaz tak nesahá na miliony surových záznamů.
create table usage_monthly (
    subscription_id uuid   not null,
    month           date   not null,
    used_kb         bigint not null,
    primary key (subscription_id, month)
);
```

- **`partition by range (occurred_at)`**: aplikace vidí jednu tabulku, PostgreSQL ji uvnitř drží jako menší tabulky po dnech.
- **Klíč obsahuje i `occurred_at`**, protože PostgreSQL vyžaduje, aby unikátní klíč obsahoval sloupec, podle kterého se dělí.

Pozor na slovo **partition**. V Kafce je to část topicu, v PostgreSQL část tabulky. Nesouvisí spolu.

## Krok 2: čtení po dávkách

`UsageListener.kt`

```kotlin
@KafkaListener(topics = ["usage.recorded.v1"], batch = "true", concurrency = "\${usage.concurrency}")
fun onUsage(batch: List<ConsumerRecord<String, String>>) {
	val valid = mutableListOf<UsageRecorded>()
	for ((index, record) in batch.withIndex()) {
		try {
			valid += parse(record.value())
		} catch (e: Exception) {
			// Záznamy před vadným se uloží, vadný půjde stranou a zbytek dávky přijde znovu.
			store.add(valid)
			throw BatchListenerFailedException("Vadný záznam o spotřebě", e, index)
		}
	}
	store.add(valid)
}
```

- **`batch = "true"`**: metoda dostane celý seznam místo jedné zprávy. Nejvyšší počet určuje `max-poll-records: 1000`.
- **`concurrency`** je 3, takže jedna instance čte třemi vlákny. Topic má 12 partitions, a proto pomohou nejvýš 4 instance. Pátá by neměla co číst.
- **Vadný záznam v dávce:** vše před ním se uloží a výjimka Springu řekne, na které pozici je problém. Spring ho odloží do `usage-service.dlt` a zbytek dávky doručí znovu.

Za vadný se počítá i záznam starší než 3 dny. Pro takový den nemusí existovat oddíl a zápis by selhal.

## Krok 3: uložení a součet jedním příkazem

`UsageStore.kt`

```sql
with inserted as (
    insert into usage_record (record_id, subscription_id, used_kb, occurred_at)
    select * from unnest(?::uuid[], ?::uuid[], ?::bigint[], ?::timestamptz[])
    on conflict do nothing
    returning subscription_id, used_kb, occurred_at
)
insert into usage_monthly (subscription_id, month, used_kb)
select subscription_id, date_trunc('month', occurred_at at time zone 'Europe/Prague')::date, sum(used_kb)
from inserted
group by 1, 2
order by 1, 2
on conflict (subscription_id, month) do update set used_kb = usage_monthly.used_kb + excluded.used_kb
```

Čti ho po částech:

1. **`unnest(…)`** udělá ze čtyř polí tabulku. Celá dávka tak jde do databáze jedním příkazem místo tisíce.
2. **`on conflict do nothing`** přeskočí záznam, který už v tabulce je.
3. **`returning`** vrátí jen řádky, které se **opravdu vložily**.
4. **Druhý `insert`** z nich spočítá součty a přičte je k měsíčnímu řádku.

Celé je to jeden příkaz, takže se provede buď celý, nebo vůbec. Když Kafka dávku doručí podruhé, krok 3 vrátí prázdno a nic se nepřičte. Evidence `processed_event` tu není potřeba, tuhle roli hraje klíč tabulky.

**`order by 1, 2`** vypadá zbytečně, ale brání zablokování. Kdyby dvě vlákna zamykala stejné řádky v opačném pořadí, čekala by na sebe navzájem (**deadlock**).

Měsíc se počítá v pražském čase, protože zákazníkovi se limit obnovuje o místní půlnoci.

## Krok 4: denní oddíly

`UsagePartitions.kt`

```kotlin
@PostConstruct
@Scheduled(cron = "0 0 * * * *")
fun maintain() = maintain(LocalDate.now(UTC))

fun maintain(today: LocalDate) = transaction.executeWithoutResult {
	// Víc instancí služby se nesmí potkat při zakládání stejného oddílu.
	jdbc.sql("select pg_advisory_xact_lock(hashtext('usage_record_partitions'))").query { _, _ -> 0 }.list()
	for (offset in -lateDays..DAYS_AHEAD) {
		val day = today.plusDays(offset)
		jdbc.sql(
			"""
			create table if not exists ${partitionName(day)} partition of usage_record
			for values from ('$day 00:00+00') to ('${day.plusDays(1)} 00:00+00')
			""",
		).update()
	}
	val oldest = partitionName(today.minusDays(retentionDays))
	existing().filter { it < oldest }.forEach { jdbc.sql("drop table $it").update() }
}
```

- Spustí se při startu a pak každou hodinu. Oddíly zakládá 7 dní dopředu, takže výpadek úlohy hned nevadí.
- **`drop table`** celého dne je skoro okamžitý. `delete` by musel projít každý řádek a nechal by po sobě práci pro úklid databáze.
- **`pg_advisory_xact_lock`** je zámek na domluvené číslo. Když se spustí víc instancí naráz, oddíly zakládá jen jedna a ostatní počkají.

## Krok 5: limit dat

Kolik dat má zákazník v tarifu, ví `order-service`. `KnownSubscriptions.kt` si limit ukládá z události `SubscriptionChanged`:

```kotlin
jdbc.sql(
	"""
	insert into known_subscription (subscription_id, owner_user_id, data_limit_mb)
	values (:id, :owner, :limit)
	on conflict (subscription_id) do update set data_limit_mb = excluded.data_limit_mb
	""",
).param("id", subscription.subscriptionId)
	.param("owner", subscription.ownerUserId)
	.param("limit", subscription.dataLimitMb)
	.update()
```

Událost nese celý stav, takže stačí uložit poslední. Platí to ale jen tehdy, když přijdou ve správném pořadí. Proto je klíčem zprávy ID služby.

## Vyzkoušej

Příkazy spouštěj ve složce `o2/` při běžícím systému.

**1. Zvyš provoz** na 500 záznamů za sekundu z tisíce vymyšlených služeb:

```bash
USAGE_PER_SECOND=500 SYNTHETIC_SUBSCRIPTIONS=1000 docker compose -f infra/compose.yaml up -d network-simulator
```

**2. Podívej se na lag:**

```bash
docker compose -f infra/compose.yaml exec kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --describe --group usage-service
```

U `usage.recorded.v1` uvidíš 12 řádků, jeden na partition. `LAG` má být v jednotkách. Podle `CONSUMER-ID` poznáš, že partitions mají rozdělené tři vlákna, každé čtyři.

**3. Zabij službu natvrdo:**

```bash
docker compose -f infra/compose.yaml kill usage-service
```

Spusť znovu příkaz z bodu 2. Lag roste, protože záznamy čekají v Kafce. Službu zapni:

```bash
docker compose -f infra/compose.yaml start usage-service
```

**Lag začne klesat až po chvíli, klidně za půl minuty.** Kafka po tvrdém pádu ještě neví, že původní příjemci zmizeli, a jejich partitions přidělí novým až po vypršení `session.timeout.ms` (výchozí je 45 s). Při běžném vypnutí se příjemce odhlásí a předání je rychlé.

**4. Zkontroluj součty.** Obě čísla musí být stejná:

```bash
docker compose -f infra/compose.yaml exec postgres psql -U usage usage -c "select (select sum(used_kb) from usage_record) as zaznamy, (select sum(used_kb) from usage_monthly) as soucty"
```

**5. Prohlédni si oddíly:**

```bash
docker compose -f infra/compose.yaml exec postgres psql -U usage usage -c '\dt usage_record*'
```

**6. Vrať provoz do normálu:**

```bash
docker compose -f infra/compose.yaml up -d network-simulator
```

Jedna zajímavost: bez vymyšlených služeb posílá simulátor spotřebu jen za skutečné. Když máš dvě, zaplní se nejvýš dvě partitions z dvanácti. Málo různých klíčů znamená, že další příjemci nepomohou.

## Testy

| Test v `UsageFlowTests` | Co ověřuje |
|---|---|
| součet a duplicity | stejný záznam třikrát se započítá jednou |
| dvakrát uložená dávka | součet se nezmění, ani když je duplicita uvnitř dávky |
| vadné záznamy | nečitelný a příliš starý jdou do DLT, ostatní se započítají |
| vlastník a limit | cizí spotřeba není vidět, změna tarifu změní limit |
| oddíly | vznikají dopředu a staré zmizí |

## Co je změřené

- 500 záznamů za sekundu: lag se držel mezi 0 a 50.
- Po `kill -9` uprostřed zpracování seděly součty na kilobajt.
- **5 000 za sekundu jsem nezkoušel**, to je zatím jen návrh.

## Rozhodnutí a jejich cena

- **Bez JPA.** Nejsou tu objekty s pravidly, jen hromadné zápisy. JPA by z dávky udělala mnoho příkazů.
- **Surové záznamy se nechávají 90 dní**, i když se čtou jen součty. Poznají se podle nich duplicity a dá se z nich součet přepočítat nebo vyřešit reklamace.
- **Bez outboxu.** Simulátor posílá spotřebu do Kafky přímo a ztrátu ojedinělého záznamu při pádu připouštíme. U objednávek by to nešlo.

## Kontrolní otázky

- Co by se se součty stalo, kdyby přičtení nebylo ve stejném příkazu jako vložení?
- Proč by páté instanci služby nezbyla žádná práce?
- Proč `usage_monthly` nestačí samotná?
- Co by se stalo, kdyby klíčem zprávy bylo náhodné ID?

Víc: [PostgreSQL v projektu](../technicky/postgresql.md)
