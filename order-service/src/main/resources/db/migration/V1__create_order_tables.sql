create table tariff (
    code              varchar(30)   primary key,
    name              varchar(100)  not null,
    monthly_price_czk numeric(10,2) not null,
    data_limit_mb     integer       not null
);

insert into tariff (code, name, monthly_price_czk, data_limit_mb) values
    ('START', 'Start 5 GB', 299, 5120),
    ('PLUS', 'Plus 20 GB', 499, 20480),
    ('MAX', 'Max 100 GB', 899, 102400);

-- Vlastní kopie toho mála, co služba o zákaznících potřebuje. Plní ji customer.events.v1.
create table known_customer (
    customer_id uuid         primary key,
    user_id     varchar(255) not null unique
);

create sequence phone_number_seq start 601000000;

create table subscription (
    id            uuid         primary key,
    customer_id   uuid         not null,
    owner_user_id varchar(255) not null,
    phone_number  varchar(20)  not null unique,
    tariff_code   varchar(30)  not null references tariff,
    version       bigint       not null,
    activated_at  timestamptz  not null
);

create index subscription_customer_ix on subscription (customer_id);

create table customer_order (
    id               uuid         primary key,
    request_id       uuid         not null,
    customer_id      uuid         not null,
    owner_user_id    varchar(255) not null,
    type             varchar(30)  not null check (type in ('NEW_SUBSCRIPTION', 'CHANGE_TARIFF')),
    subscription_id  uuid         not null,
    tariff_code      varchar(30)  not null references tariff,
    status           varchar(20)  not null check (status in ('PENDING', 'COMPLETED', 'REJECTED')),
    rejection_reason varchar(200),
    version          bigint       not null,
    created_at       timestamptz  not null,
    -- Opakované odeslání stejného požadavku nesmí založit druhou objednávku.
    constraint customer_order_request_uq unique (owner_user_id, request_id)
);

-- Nejvýš jedna rozpracovaná objednávka na službu.
create unique index customer_order_pending_uq on customer_order (subscription_id) where status = 'PENDING';
