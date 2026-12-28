# Jak funguje Kafka

Vysvětlení na našem projektu. Nejdřív základ, pak to, co se v praxi nejčastěji pokazí.

## Kafka je log, ne fronta

Kafka ukládá zprávy na konec souboru a **nechává je tam**. Přečtením zpráva nezmizí, smaže se až po uplynutí retence (výchozí je 7 dní). Každý příjemce si jen pamatuje, kam dočetl.

Z toho plyne to hlavní:

- Stejnou událost může číst víc služeb nezávisle na sobě. `subscription.events.v1` čte `usage-service` i simulátor.
- Nová služba si může přečíst historii od začátku.
- Po opravě chyby se dá číst znovu od staršího místa.

## Topic, partition, offset

```
topic subscription.events.v1

partition 0:  [0][1][2][3][4]      ← nové zprávy se přidávají vpravo
partition 1:  [0][1][2]
partition 2:  [0][1][2][3]
                     ▲
                     offset = pořadové číslo v partition
```

- **Topic** je pojmenovaný proud zpráv.
- **Partition** je jeden log. Topic jich má víc, aby šlo číst souběžně a data rozložit na víc serverů.
- **Offset** je pozice zprávy v partition.

**Pořadí platí jen uvnitř partition.** Mezi partitions žádné není.

## Klíč rozhoduje o partition

Partition se vybere podle otisku klíče: `hash(klíč) % počet partitions`. Stejný klíč tedy končí ve stejné partition a jeho zprávy zůstanou seřazené.

| Topic | Klíč | Partitions | Proč |
|---|---|---|---|
| `customer.events.v1` | ID zákazníka | 6 | události jednoho zákazníka popořadě |
| `activation.requests.v1`, `activation.results.v1` | ID služby | 6 | aktivace jedné služby popořadě |
| `subscription.events.v1` | ID služby | 6 | poslední změna tarifu musí přijít poslední |
| `usage.recorded.v1` | ID služby | 12 | velký objem, jednu služby sčítá jen jeden příjemce |

Dvě pasti:

- **Zvýšení počtu partitions přesune klíče jinam.** Pořadí se v tu chvíli rozbije, proto se počet volí s rezervou předem.
- **Horký klíč.** Kdyby půlka provozu měla stejný klíč, půjde do jediné partition a další příjemci nepomohou.

## Consumer group

Příjemci se stejným `group.id` si partitions rozdělí. Každou partition čte v dané skupině právě jeden.

```
usage.recorded.v1 (12 partitions)

usage-service, instance A (3 vlákna) → partitions 0–5
usage-service, instance B (3 vlákna) → partitions 6–11
```

- Víc příjemců než partitions nemá smysl, přebyteční jen čekají. Proto má `usage-service` v Kubernetes nejvýš 4 instance po 3 vláknech.
- Různé skupiny se neovlivňují, každá má vlastní offsety.
- Když se instance přidá nebo spadne, partitions se rozdělí znovu. Říká se tomu **rebalance** a může při něm přijít zpráva podruhé.

**Lag** je rozdíl mezi koncem logu a místem, kam skupina dočetla. Je to nejdůležitější metrika příjemce: stálý lag nevadí, rostoucí znamená, že nestíhá.

## Commit offsetu a záruky doručení

Příjemce po zpracování nahlásí offset. Záleží na pořadí kroků:

| Postup | Když spadne mezi kroky | Záruka |
|---|---|---|
| nejdřív offset, pak zpracování | zpráva se ztratí | nejvýš jednou |
| nejdřív zpracování, pak offset | zpráva přijde znovu | **alespoň jednou** |

Používáme alespoň jednou, a proto **každý příjemce musí zvládnout duplicitu**. V projektu jsou na to tři způsoby:

1. **Evidence zpracovaných událostí** v `order-service`: `eventId` se uloží do `processed_event` ve stejné transakci jako změna. Podruhé se vložení nepovede a zpráva se přeskočí.
2. **Přirozená idempotence** v `KnownSubscriptions`: událost nese celý stav, takže druhý zápis dopadne stejně.
3. **Vložení s podmínkou** v `UsageStore`: do součtu jdou jen záznamy, které se opravdu vložily.

### A co „exactly once“?

Kafka má transakce, které spojí čtení, zápis do Kafky a posun offsetu. Platí ale **jen uvnitř Kafky**. Jakmile zapisuješ do PostgreSQL, potřebuješ idempotenci stejně.

## Odesílání

```yaml
acks: all
```

- **Replikace:** každá partition má jednoho vůdce a několik kopií na jiných serverech. Kopie, které stíhají, tvoří **ISR**.
- **`acks=all`:** vůdce potvrdí zápis, až ho mají všechny kopie v ISR.
- **`min.insync.replicas=2`** (nastavení topicu): když by v ISR zbyl jen vůdce, zápis se odmítne. Bez toho může `acks=all` znamenat jediný server.
- **Idempotentní producent** (výchozí): opakované odeslání při síťové chybě nevytvoří duplicitu uvnitř partition.
- **`linger.ms`:** kolik milisekund producent počká, aby poslal víc zpráv naráz. U spotřeby máme 20 ms, protože tam rozhoduje objem.
- **`delivery.timeout.ms`:** po jaké době producent odesílání vzdá.

Běžná produkční kombinace jsou 3 kopie, `min.insync.replicas=2` a `acks=all`. Výpadek jednoho serveru pak nic neztratí ani nezastaví zápis. Lokálně běží jeden server, takže tam replikace není.

## Chyby při čtení

Kafka čte popořadě, takže vadná zpráva zablokuje vše za sebou. `DefaultErrorHandler` v `KafkaConfig.kt` proto rozlišuje:

- **Dočasná chyba** (nejde databáze): zkouší znovu s rostoucí pauzou až 2 minuty.
- **Trvalá chyba** (nečitelný JSON): neopakuje.
- V obou případech zpráva nakonec skončí v **dead-letter topicu** (`order-service.dlt`, `usage-service.dlt`) i s hlavičkami, odkud přišla a proč selhala.

Nevýhoda: odložená zpráva přeskočí pořadí. A pokud databáze nejede déle než 2 minuty, začnou se odkládat i dobré zprávy. Obsah DLT proto musí někdo hlídat a umět ho poslat znovu. To v projektu zatím není.

### Dva časové limity příjemce

- **`session.timeout.ms`:** příjemce musí posílat signál, že žije. Jinak ho skupina vyřadí.
- **`max.poll.interval.ms`** (výchozí 5 minut): do této doby musí zpracovat dávku a říct si o další. Když ve zpracování voláš pomalou službu, tady to nejčastěji spadne.

## Dávkové čtení

`UsageListener` dostane až 1 000 záznamů naráz a uloží je jedním SQL příkazem. Místo tisíce cest do databáze je jedna. Když je v dávce vadný záznam, vyhodí se `BatchListenerFailedException` s jeho pozicí: předchozí se potvrdí, vadný jde do DLT a zbytek přijde znovu.

## Jak navrhnout událost

- **Pojmenuj ji minulým časem:** `CustomerRegistered` oznamuje, co se stalo. `ActivationRequested` je naopak žádost a čeká odpověď.
- **Celý stav, nebo jen změna?** `SubscriptionChanged` nese celý stav. Příjemci stačí poslední zpráva a nemusí se doptávat.
- **Vyvíjej ji přidáváním polí.** Příjemce neznámá pole ignoruje. Rozbíjející změna znamená nový topic `...v2` a nějakou dobu posílat obojí.
- **Osobní údaje vynech.** Z logu se jednotlivá zpráva nedá jednoduše smazat.

JSON nikdo při odesílání nekontroluje. **Schema registry** s Avro nebo Protobuf odmítne nekompatibilní změnu už při odeslání. Zeptej se, co používají v O2.

## Bez ZooKeeperu

Starší návody spouštějí Kafku se ZooKeeperem. Od verze 4 neexistuje, metadata si spravují samy servery protokolem **KRaft**. V `infra/compose.yaml` proto jeden kontejner hraje obě role: `broker,controller`.

## Užitečné příkazy

Spouštěj v `o2/`, když systém běží.

Seznam topiců:

```bash
docker compose -f infra/compose.yaml exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list
```

Lag příjemce:

```bash
docker compose -f infra/compose.yaml exec kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --describe --group usage-service
```

Obsah topicu:

```bash
docker compose -f infra/compose.yaml exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic subscription.events.v1 --from-beginning --timeout-ms 5000
```

## Zkontroluj se

- Proč Kafka nezaručí pořadí v celém topicu?
- Máš 6 partitions a 8 instancí. Kolik jich pracuje?
- Příjemce uloží data a spadne před potvrzením offsetu. Co se stane po startu?
- Proč `acks=all` samo nestačí?
- Lag roste. Co zkontroluješ, než přidáš partitions?
