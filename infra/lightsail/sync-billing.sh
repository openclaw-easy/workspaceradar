#!/usr/bin/env bash
# Billing settings for the Lightsail instance (docs/superpowers/specs/2026-10-10-billing-design.md §6).
# Copies STRIPE_SECRET_KEY, STRIPE_WEBHOOK_SECRET, BILLING_COMP_CUSTOMER_IDS and
# BILLING_PREVIEW_CUSTOMER_IDS from the Secrets Manager secret `licence-reclamation/app` into the
# instance's .env, then restarts the app. Optionally also sets the two non-secret switches, when
# given in this script's environment:
#   BILLING_CHARGES_FROM=YYYY-MM-DD   the day charges may start (at least 30 days after the new terms)
#   BILLING_ENABLED=true|false
# No secret is printed or written to a local file: the lines travel over SSH stdin only, as in
# sync-analytics.sh. Change a secret in Secrets Manager first (put-secret.sh), then run this.
#
#   LIGHTSAIL_HOST=203.0.113.10 ./infra/lightsail/sync-billing.sh
#   BILLING_CHARGES_FROM=2026-11-15 LIGHTSAIL_HOST=203.0.113.10 ./infra/lightsail/sync-billing.sh
set -euo pipefail

: "${LIGHTSAIL_HOST:?set LIGHTSAIL_HOST}"
SSH_KEY="${SSH_KEY:-$HOME/.ssh/workspaceradar-lightsail}"
SSH=(ssh -i "$SSH_KEY" -o BatchMode=yes "ubuntu@$LIGHTSAIL_HOST")

extra=""
if [[ -n "${BILLING_CHARGES_FROM:-}" ]]; then
  [[ "$BILLING_CHARGES_FROM" =~ ^20[0-9]{2}-[01][0-9]-[0-3][0-9]$ ]] || { echo "BILLING_CHARGES_FROM must be YYYY-MM-DD" >&2; exit 1; }
  extra+=$'\n'"BILLING_CHARGES_FROM=$BILLING_CHARGES_FROM"
fi
if [[ -n "${BILLING_ENABLED:-}" ]]; then
  [[ "$BILLING_ENABLED" == true || "$BILLING_ENABLED" == false ]] || { echo "BILLING_ENABLED must be true or false" >&2; exit 1; }
  extra+=$'\n'"BILLING_ENABLED=$BILLING_ENABLED"
fi

# Fetch and validate first; only a complete set is ever sent to the instance.
lines="$(aws secretsmanager get-secret-value --region eu-west-1 --secret-id licence-reclamation/app \
  --query SecretString --output text \
| python3 -c '
import json, re, sys
s = json.load(sys.stdin)
key, hook = s.get("STRIPE_SECRET_KEY") or str(), s.get("STRIPE_WEBHOOK_SECRET") or str()
comp, preview = s.get("BILLING_COMP_CUSTOMER_IDS") or str(), s.get("BILLING_PREVIEW_CUSTOMER_IDS") or str()
if not re.fullmatch(r"(sk|rk)_(test|live)_[A-Za-z0-9]{10,}", key) or not re.fullmatch(r"whsec_[A-Za-z0-9]{10,}", hook):
    sys.exit("Secrets Manager has no valid STRIPE_SECRET_KEY (sk_/rk_) and STRIPE_WEBHOOK_SECRET (whsec_) yet")
for ids in (comp, preview):
    if ids and not re.fullmatch(r"[A-Za-z0-9]+(,[A-Za-z0-9]+)*", ids):
        sys.exit("BILLING_COMP_CUSTOMER_IDS and BILLING_PREVIEW_CUSTOMER_IDS must be comma-separated Google customer ids")
sys.stderr.write("Stripe mode: " + ("live" if "_live_" in key else "test") + "\n")
print("STRIPE_SECRET_KEY=" + key)
print("STRIPE_WEBHOOK_SECRET=" + hook)
print("BILLING_COMP_CUSTOMER_IDS=" + comp)
print("BILLING_PREVIEW_CUSTOMER_IDS=" + preview)
')$extra"

# The remote script is single-quoted on purpose: it expands on the instance, not here.
# shellcheck disable=SC2016
printf '%s\n' "$lines" | "${SSH[@]}" 'set -e; cd /opt/workspaceradar
umask 077
new="$(cat)"
[ "$(printf "%s\n" "$new" | grep -c -e "^STRIPE_SECRET_KEY=." -e "^STRIPE_WEBHOOK_SECRET=.")" = 2 ] || { echo "incomplete input; .env unchanged" >&2; exit 1; }
names="$(printf "%s\n" "$new" | cut -d= -f1 | sed "s/^/^/; s/$/=/")"
touch .env; { printf "%s\n" "$names" > .env.names; grep -v -f .env.names .env || true; } > .env.tmp
rm -f .env.names
printf "%s\n" "$new" >> .env.tmp
mv .env.tmp .env
docker compose up -d app >/dev/null 2>&1
echo "billing settings updated in .env; app restarting"'
