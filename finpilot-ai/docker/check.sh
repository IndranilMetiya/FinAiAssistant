#!/bin/sh
# Checks that an online address is ready for the website and the phone apps:
#   ./check.sh https://your-address
set -eu
site=${1:?Usage: ./check.sh https://your-address}
site=${site%/}
case $site in https://*) ;; *) echo "The address must start with https://"; exit 1;; esac

curl -fsS -m 20 "$site/" | grep -q FinPilot || { echo "The website does not answer at $site"; exit 1; }
echo "OK  The website opens"

code=$(curl -sS -m 20 -o /dev/null -w '%{http_code}' "$site/api/v1/auth/me")
case $code in
    302|401|403) echo "OK  Private data needs sign-in";;
    *) echo "The backend answered $code. Look at: docker compose logs backend"; exit 1;;
esac

want="$site/login/oauth2/code/google"
sent=$(curl -sS -m 20 -o /dev/null -w '%{redirect_url}' "$site/oauth2/authorization/google" \
    | tr '?&' '\n\n' | sed -n 's/^redirect_uri=//p' | sed 's/%3A/:/g; s/%2F/\//g')
[ "$sent" = "$want" ] || { echo "Google would be asked to return to: $sent"; echo "It should be: $want"; exit 1; }
echo "OK  Google sign-in uses https"
echo
echo "Google Cloud must list this redirect address:"
echo "  $want"
