# Odložené zprávy jsou vidět a jdou vrátit

Status: needs-triage

## Proč

Zpráva, kterou se nepovedlo zpracovat, skončí v `order-service.dlt` nebo `usage-service.dlt`. Nikdo se to nedozví. Když databáze nejede déle než 2 minuty, skončí tam i dobré zprávy a není jak je vrátit.

## Má platit

- [ ] Metrika `dead.letters.waiting` ukazuje pro každou službu počet odložených zpráv, které ještě nikdo nevrátil.
- [ ] Příkaz `./dev.sh dlt-replay <služba>` vrátí čekající zprávy do původního topicu se stejným klíčem i obsahem.
- [ ] Příkaz spuštěný dvakrát po sobě vrátí každou zprávu jen jednou.
- [ ] Zpráva, která selže znovu, skončí zase mezi odloženými a neopakuje se sama donekonečna.

## Mimo rozsah

- Úprava obsahu zpráv a webové rozhraní.
- Upozornění e-mailem nebo do chatu.

## Kde začít

- `KafkaConfig.kt` v obou službách, hlavičky `kafka_dlt-original-*`
- Vrácenou zprávu dostanou i ostatní skupiny, které topic čtou. Všichni příjemci proto musí zvládnout duplicitu.
- Vrácená zpráva přijde pozdě a mimo pořadí. Nejdřív proto dokonči úkol 02.

## Výsledek

- Prošlo napoprvé:
- Vráceno z review:
- Čas a cena:
- Co musel udělat člověk:

## Comments
