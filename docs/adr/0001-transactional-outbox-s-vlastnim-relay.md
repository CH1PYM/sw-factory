# Události odesíláme přes transactional outbox s vlastním relay

Změna v PostgreSQL a zpráva v Kafce se nedají uložit jednou transakcí. Událost proto ukládáme do tabulky `outbox_event` spolu se změnou a do Kafky ji posílá plánovaná úloha uvnitř služby. Vlastní úlohu jsme zvolili kvůli učení a menšímu provozu.

## Considered Options

- **Debezium (čtení databázového logu):** menší zpoždění a žádné dotazování tabulky, ale navíc Kafka Connect a logika skrytá v hotovém nástroji. Dává smysl při větším počtu služeb nebo událostí.
- **Odeslání do Kafky přímo z požadavku:** pád mezi commitem a odesláním událost ztratí.

## Consequences

- Doručení je alespoň jednou. Každý příjemce musí zvládnout duplicitu podle `eventId`.
- Pořadí platí jen v rámci klíče zprávy, tedy jednoho zákazníka.
- Události neobsahují jméno ani e-mail, protože z Kafky se osobní údaje těžko mažou.
