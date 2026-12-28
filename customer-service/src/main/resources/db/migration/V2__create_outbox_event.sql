create table outbox_event (
    seq         bigint       generated always as identity primary key,
    topic       varchar(200) not null,
    message_key varchar(100) not null,
    payload     text         not null,
    created_at  timestamptz  not null default now()
);

create index outbox_event_key_seq_ix on outbox_event (message_key, seq);
