-- Vlastní kopie údajů o službě. Plní ji subscription.events.v1.
create table known_subscription (
    subscription_id uuid         primary key,
    owner_user_id   varchar(255) not null,
    data_limit_mb   integer      not null
);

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
