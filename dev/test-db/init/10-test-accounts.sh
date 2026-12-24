#!/bin/sh
# Run once by the postgres image when it makes a new (empty) data directory: the two accounts and the database of the module
# tests, as the CI workflow makes them. The owner may create databases (the tests copy a template database per test class).
set -eu

# the first line of each file, without its line end (CRLF or LF), as the test support reads it
owner_password=$(head -n 1 /run/secrets/ledger_owner | tr -d '\r')
app_password=$(head -n 1 /run/secrets/ledger_app | tr -d '\r')

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres \
    -v owner_password="$owner_password" -v app_password="$app_password" <<'SQL'
CREATE ROLE ledger_test LOGIN CREATEDB PASSWORD :'owner_password';
CREATE ROLE ledger_test_app LOGIN PASSWORD :'app_password';
-- a member that gets no right of the owner: the tests check that such an account is not taken for the owner
GRANT ledger_test TO ledger_test_app WITH INHERIT FALSE, SET FALSE;
-- a role without login that owns a database of a test, and whose rights ledger_test inherits
CREATE ROLE ledger_test_owner NOLOGIN;
GRANT ledger_test_owner TO ledger_test;
CREATE DATABASE ledger_test OWNER ledger_test ENCODING 'UTF8' TEMPLATE template0 LC_COLLATE 'C' LC_CTYPE 'C';
ALTER ROLE ledger_test SET timezone = 'UTC';
ALTER ROLE ledger_test_app SET timezone = 'UTC';
SQL
