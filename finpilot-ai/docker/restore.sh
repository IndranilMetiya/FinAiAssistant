#!/bin/sh
# Loads a backup into an empty FinPilot database: ./restore.sh finpilot.dump
set -eu
file=${1:?Usage: ./restore.sh finpilot.dump}
[ -f "$file" ] || { echo "Cannot find $file"; exit 1; }
file=$(cd "$(dirname "$file")" && pwd)/$(basename "$file")
cd "$(dirname "$0")"
tables=$(docker compose exec -T db psql -U postgres -d finAIAgent -tAc "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'public'")
if [ "$tables" != "0" ]; then
    echo "This database already has tables, so nothing was changed."
    exit 1
fi
docker compose exec -T db pg_restore -U postgres -d finAIAgent --no-owner --no-privileges --exit-on-error --single-transaction < "$file"
docker compose exec -T db psql -U postgres -d finAIAgent -tAc "SELECT 'Restored ' || COUNT(*) || ' transactions' FROM transactions"
