-- Každá služba má vlastní databázi i uživatele, do cizí se nedostane. Hesla jsou jen pro lokální vývoj.
create user customer password 'customer';
create user orders password 'orders';
create user usage password 'usage';
create database customer owner customer;
create database orders owner orders;
create database usage owner usage;
revoke connect on database customer from public;
revoke connect on database orders from public;
revoke connect on database usage from public;
