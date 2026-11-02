#!/usr/bin/env bash
# Billing settings for the Lightsail instance (docs/superpowers/specs/2026-10-10-billing-design.md §6).
# Copies whichever of STRIPE_SECRET_KEY + STRIPE_WEBHOOK_SECRET (as a pair), BILLING_COMP_CUSTOMER_IDS
# and BILLING_PREVIEW_CUSTOMER_IDS the Secrets Manager secret `licence-reclamation/app` holds into the
# instance's .env, then restarts the app. A setting Secrets Manager doesn't hold yet is left as .env
# has it, so this also runs before any Stripe key exists (to set the charges date early). Optionally
# also sets the two non-secret switches, when given in this script's environment:
#   BILLING_CHARGES_FROM=YYYY-MM-DD   the day charges may start (at least 30 days after the new terms)
#   BILLING_ENABLED=true|false
# No secret is printed or written to a local file: the lines travel over SSH stdin only, as in
# sync-analytics.sh. Change a secret in Secrets Manager first (put-secret.sh), then run this. It does
# not finish until the app has come back and answered, and exits non-zero if it doesn't.
#
#   LIGHTSAIL_HOST=203.0.113.10 ./infra/lightsail/sync-billing.sh
#   BILLING_CHARGES_FROM=2026-11-15 LIGHTSAIL_HOST=203.0.113.10 ./infra/lightsail/sync-billing.sh
set -euo pipefail

: "${LIGHTSAIL_HOST:?set LIGHTSAIL_HOST}"
SSH_KEY="${SSH_KEY:-$HOME/.ssh/workspaceradar-lightsail}"
SSH=(ssh -i "$SSH_KEY" -o BatchMode=yes "ubuntu@$LIGHTSAIL_HOST")
SITE="${SITE:-https://workspaceradar.com}"

extra=""
if [[ -n "${BILLING_CHARGES_FROM:-}" ]]; then
  # The shape first, then a real calendar day (no 2026-02-30): the app refuses to start on a bad one.
  if ! [[ "$BILLING_CHARGES_FROM" =~ ^20[0-9]{2}-[01][0-9]-[0-3][0-9]$ ]] \
    || ! python3 -c 'import datetime, sys; datetime.date.fromisoformat(sys.argv[1])' "$BILLING_CHARGES_FROM" 2>/dev/null; then
    echo "BILLING_CHARGES_FROM must be a calendar date, YYYY-MM-DD" >&2; exit 1
  fi
  extra+=$'\n'"BILLING_CHARGES_FROM=$BILLING_CHARGES_FROM"
fi
if [[ -n "${BILLING_ENABLED:-}" ]]; then
  [[ "$BILLING_ENABLED" == true || "$BILLING_ENABLED" == false ]] || { echo "BILLING_ENABLED must be true or false" >&2; exit 1; }
  extra+=$'\n'"BILLING_ENABLED=$BILLING_ENABLED"
fi

# Fetch and validate first; only valid settings are ever sent to the instance, and only those present.
lines="$(aws secretsmanager get-secret-value --region eu-west-1 --secret-id licence-reclamation/app \
  --query SecretString --output text \
| python3 -c '
import json, re, sys
s = json.load(sys.stdin)
key, hook = s.get("STRIPE_SECRET_KEY") or str(), s.get("STRIPE_WEBHOOK_SECRET") or str()
if key or hook:
    if not re.fullmatch(r"(sk|rk)_(test|live)_[A-Za-z0-9]{10,}", key) or not re.fullmatch(r"whsec_[A-Za-z0-9]{10,}", hook):
        sys.exit("Secrets Manager must hold a valid STRIPE_SECRET_KEY (sk_/rk_) and STRIPE_WEBHOOK_SECRET (whsec_) together, or neither")
    sys.stderr.write("Stripe mode: " + ("live" if "_live_" in key else "test") + "\n")
    print("STRIPE_SECRET_KEY=" + key)
    print("STRIPE_WEBHOOK_SECRET=" + hook)
else:
    sys.stderr.write("No Stripe keys in Secrets Manager yet; the instance keeps what it has\n")
for name in ("BILLING_COMP_CUSTOMER_IDS", "BILLING_PREVIEW_CUSTOMER_IDS"):
    if name in s:
        ids = s[name] or str()
        if ids and not re.fullmatch(r"[A-Za-z0-9]+(,[A-Za-z0-9]+)*", ids):
            sys.exit(name + " must be comma-separated Google customer ids")
        print(name + "=" + ids)
')$extra"
[[ -n "${lines//$'\n'/}" ]] || { echo "nothing to set: no billing setting in Secrets Manager or in this environment" >&2; exit 1; }

# The remote script is single-quoted on purpose: it expands on the instance, not here.
# shellcheck disable=SC2016
printf '%s\n' "$lines" | "${SSH[@]}" 'set -e; cd /opt/workspaceradar
umask 077
trap "rm -f .env.tmp .env.names" EXIT
new="$(grep -E "^[A-Z][A-Z0-9_]*=" || true)"
[ -n "$new" ] || { echo "no settings received; .env unchanged" >&2; exit 1; }
printf "%s\n" "$new" | cut -d= -f1 | grep . | sed "s/^/^/; s/$/=/" > .env.names
touch .env; { grep -v -f .env.names .env || true; } > .env.tmp
printf "%s\n" "$new" >> .env.tmp
mv .env.tmp .env
docker compose up -d app >/dev/null 2>&1
echo "billing settings updated in .env; app restarting"'

# A bad setting stops the app starting, so the restart is not done until the app answers. A webhook
# POST with a bad signature reaches the app and changes nothing. 400: the webhook is configured and
# refused the signature. 404: the app is up with no webhook secret, which is only right if this run
# had no keys to send and the instance holds none. Anything else is the app not there yet.
expect_webhook=""
[[ "$lines" == *STRIPE_WEBHOOK_SECRET=* ]] && expect_webhook=1
echo "Waiting for the app to come back..."
for _ in $(seq 1 40); do
  code="$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 -X POST "$SITE/stripe/webhook" -H 'Stripe-Signature: t=1,v1=0' -d '{}' || true)"
  if [[ "$code" == 400 || ( "$code" == 404 && -z "$expect_webhook" ) ]]; then
    echo "The app is back and answering (webhook: $code)."
    exit 0
  fi
  sleep 5
done
echo "The app did not answer as expected (last status: ${code:-none}). Check it: ssh in and run 'docker compose logs app' in /opt/workspaceradar." >&2
exit 1
