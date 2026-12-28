create table customer (
    id         uuid         primary key,
    first_name varchar(100) not null,
    last_name  varchar(100) not null,
    email      varchar(254) not null,
    status     varchar(20)  not null,
    version    bigint       not null,
    created_at timestamptz  not null,
    constraint customer_status_check check (status in ('ACTIVE', 'SUSPENDED', 'TERMINATED'))
);

create unique index customer_email_uq on customer (lower(email));
