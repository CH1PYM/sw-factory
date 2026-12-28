create table outbox_event (
    seq         bigint       generated always as identity primary key,
    topic       varchar(200) not null,
    message_key varchar(100) not null,
    payload     text         not null,
    created_at  timestamptz  not null default now(),
    traceparent varchar(55)
);

create index outbox_event_key_seq_ix on outbox_event (message_key, seq);

-- Už zpracované události. Kafka může stejnou zprávu doručit víckrát.
create table processed_event (
    event_id     uuid        primary key,
    processed_at timestamptz not null default now()
);

create index processed_event_processed_at_ix on processed_event (processed_at);
