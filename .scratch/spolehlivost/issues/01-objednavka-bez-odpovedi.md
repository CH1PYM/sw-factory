# Objednávka bez odpovědi sítě se ozve znovu

Status: needs-triage

## Proč

Když síť na žádost neodpoví, objednávka zůstane `PENDING` navždy. Zákazník čeká, nemůže u téže služby zadat další změnu a nikdo se o tom nedozví.

## Má platit

- [ ] Když je objednávka `PENDING` déle než 15 minut od poslední žádosti, odešle se `ActivationRequested` znovu se stejným `orderId`. Limit jde nastavit.
- [ ] Žádost odejde celkem nejvýš třikrát (první a dvě opakování).
- [ ] Po vyčerpání pokusů zůstane objednávka `PENDING`, zapíše se varování s ID objednávky a metrika `order.activation.stuck` ukazuje počet takových objednávek.
- [ ] Odpověď, která dorazí kdykoli později, objednávku normálně dokončí nebo zamítne.
- [ ] Dvě instance služby stejnou žádost nezopakují dvakrát.

## Mimo rozsah

- Automatické zamítnutí. Síť mohla službu aktivovat a jen se ztratila odpověď, zamítnutí by pak nebyla pravda.
- Ruční řešení zaseknutých objednávek a změny v API.

## Kde začít

- `order-service`: `OrderService.kt`, `Order.kt`, `ActivationResultListener.kt`
- Zamykání mezi instancemi je vidět v `OutboxRelay.lockBatch`.
- Simulátor na stejné `orderId` odpoví stejným `eventId`, opakování je tedy bezpečné.
- Nové sloupce potřebují novou migraci, která počítá s existujícími řádky.
- V testu použij krátký limit, nečekej skutečných 15 minut.

## Výsledek

- Prošlo napoprvé:
- Vráceno z review:
- Čas a cena:
- Co musel udělat člověk:

## Comments
