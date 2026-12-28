#!/usr/bin/env bash
# Milion zákazníků a služeb, aby tabulky a indexy měly realistickou velikost.
set -euo pipefail
cd "$(dirname "$0")/.."
sql() { docker compose -f infra/compose.yaml exec -T postgres psql -q -v ON_ERROR_STOP=1 -U "$1" "$1"; }

sql customer <<'SQL' &
insert into customer (id, user_id, first_name, last_name, email, status, version, created_at)
select md5('customer-' || i)::uuid, 'seed-' || i, 'Jan', 'Novák' || i, 'seed' || i || '@example.com', 'ACTIVE', 0, now()
from generate_series(1, 1000000) i on conflict do nothing;
analyze customer;
SQL
sql orders <<'SQL' &
insert into known_customer (customer_id, user_id)
select md5('customer-' || i)::uuid, 'seed-' || i from generate_series(1, 1000000) i on conflict do nothing;
insert into subscription (id, customer_id, owner_user_id, phone_number, tariff_code, version, activated_at)
select md5('subscription-' || i)::uuid, md5('customer-' || i)::uuid, 'seed-' || i, '+420' || (700000000 + i), 'START', 0, now()
from generate_series(1, 1000000) i on conflict do nothing;
analyze known_customer, subscription;
SQL
sql usage <<'SQL' &
insert into known_subscription (subscription_id, owner_user_id, data_limit_mb)
select md5('subscription-' || i)::uuid, 'seed-' || i, 5120 from generate_series(1, 1000000) i on conflict do nothing;
insert into usage_monthly (subscription_id, month, used_kb)
select md5('subscription-' || i)::uuid, date_trunc('month', now())::date, i % 5000000 from generate_series(1, 1000000) i on conflict do nothing;
analyze known_subscription, usage_monthly;
SQL
wait
