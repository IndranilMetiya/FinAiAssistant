#!/bin/sh
# Copies your PostgreSQL data into the Docker database. Your own database is only read.
set -eu
cd "$(dirname "$0")"
[ -f .env ] || { echo "Run ./setup.sh first"; exit 1; }
tables=$(docker compose exec -T db psql -U postgres -d finAIAgent -tAc "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'public'")
if [ "$tables" != "0" ]; then
    echo "The Docker database already has tables, so nothing was copied."
    echo "To start again with a fresh copy, see docker/README.md."
    exit 1
fi
# Runs inside the database container, so both sides use the same PostgreSQL version.
docker compose exec -T db sh -c '
    set -eu
    trap "rm -f /tmp/copy.sql" EXIT
    PGPASSWORD="$POSTGRES_PASSWORD" pg_dump -h host.docker.internal -U postgres --no-owner --no-privileges finAIAgent > /tmp/copy.sql
    psql -q -v ON_ERROR_STOP=1 --single-transaction -U postgres -d finAIAgent -f /tmp/copy.sql > /dev/null'
docker compose exec -T db psql -U postgres -d finAIAgent -tAc "SELECT 'Copied ' || COUNT(*) || ' transactions' FROM transactions"
