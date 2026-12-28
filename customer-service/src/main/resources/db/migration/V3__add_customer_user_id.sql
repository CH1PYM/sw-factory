-- Služba ještě nikde neběží s daty, proto smí být sloupec rovnou povinný.
-- S daty by to byly tři kroky: přidat nepovinný, doplnit hodnoty, zpovinnit.
alter table customer add column user_id varchar(255) not null;

create unique index customer_user_id_uq on customer (user_id);
