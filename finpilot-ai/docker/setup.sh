#!/bin/sh
# Creates docker/.env from the settings Spring Boot already uses. Prints no secret.
set -eu
cd "$(dirname "$0")"
source=../backend_springboot/backend/src/main/resources/application-local.properties
[ -f "$source" ] || { echo "Missing $source"; exit 1; }
[ ! -e .env ] || { echo "docker/.env already exists. Nothing changed."; exit 0; }

value() {
    found=$(grep -E "^$1[[:space:]]*=" "$source" | tail -1 | cut -d= -f2- | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')
    [ -n "$found" ] || { echo "$1 is empty in application-local.properties" >&2; exit 1; }
    # Single quotes keep characters such as $ and # unchanged.
    case $found in *\'*) echo "$1 contains a single quote; add it to docker/.env yourself" >&2; exit 1;; esac
    printf "%s='%s'\n" "$2" "$found"
}

umask 077
trap 'rm -f .env.tmp' EXIT
{
    value spring.datasource.password FINPILOT_DB_PASSWORD
    value spring.security.oauth2.client.registration.google.client-id GOOGLE_CLIENT_ID
    value spring.security.oauth2.client.registration.google.client-secret GOOGLE_CLIENT_SECRET
    value finpilot.security.token-encryption-key FINPILOT_TOKEN_ENCRYPTION_KEY
} > .env.tmp
mv .env.tmp .env
echo "Created docker/.env. Never commit or share it."
