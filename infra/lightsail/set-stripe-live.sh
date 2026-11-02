#!/usr/bin/env bash
# Stores the live Stripe key and webhook secret, plus the billing preview list, then applies them to
# the instance. Asks for both secrets with hidden input: nothing is printed, passed as an argument or
# written to a file. Run by a person: `read` needs a terminal.
#
# The key is checked against Stripe before anything is stored. With a Stripe key on the instance the
# app resolves the four prices at startup and refuses to start on a wrong answer, so a bad key must
# never reach it. Charges stay off: only the domains in BILLING_PREVIEW_CUSTOMER_IDS can buy until
# BILLING_ENABLED=true (on or after BILLING_CHARGES_FROM).
#
#   ./infra/lightsail/set-stripe-live.sh
set -euo pipefail

export LIGHTSAIL_HOST="${LIGHTSAIL_HOST:-203.0.113.10}"
PREVIEW_CUSTOMER_IDS="${PREVIEW_CUSTOMER_IDS:-C0example}" # the owner's own domain
SITE="https://workspaceradar.com"
here="$(cd "$(dirname "$0")" && pwd)"

# Terminals can add spaces, line breaks or bracketed-paste markers around a paste: remove them.
clean() { printf '%s' "$1" | LC_ALL=C sed -e $'s/\x1b\\[20[01]~//g' | LC_ALL=C tr -d '[:space:][:cntrl:]'; }
# Says what kind of value arrived, never the value.
describe() {
  case "$1" in
    "") echo "nothing arrived" ;;
    rk_live_*) echo "a live restricted key of ${#1} characters, with an unexpected character" ;;
    whsec_*) echo "a webhook signing secret" ;;
    rk_test_*|sk_test_*) echo "a test-mode key" ;;
    sk_live_*) echo "a full-access secret key, not the restricted key" ;;
    pk_*) echo "a publishable key" ;;
    *) echo "something else, ${#1} characters long" ;;
  esac
}
ask() { # prompt, pattern, variable name
  local value tries=0
  while (( tries < 3 )); do
    printf '%s Nothing will show as you paste: ' "$1" >&2
    IFS= read -rs value; echo >&2
    value="$(clean "$value")"
    if [[ "$value" =~ $2 ]]; then printf -v "$3" '%s' "$value"; return 0; fi
    echo "Not that one: $(describe "$value"). Copy it again and retry." >&2
    tries=$((tries + 1))
  done
  echo "Stopping. Nothing was stored." >&2
  exit 1
}

key="" hook="" # set by ask(), through printf -v
ask 'Paste the Stripe key (rk_live_...), then Enter.' '^rk_live_[A-Za-z0-9]{10,}$' key
echo "Key received." >&2
ask 'Paste the webhook signing secret (whsec_...), then Enter.' '^whsec_[A-Za-z0-9]{10,}$' hook
echo "Webhook secret received." >&2

# The key reaches curl on stdin, never as an argument.
echo "Checking the key against Stripe..."
prices="$(printf 'user = "%s:"\n' "$key" | curl -sS --max-time 30 -K - -G https://api.stripe.com/v1/prices \
  -d 'lookup_keys[]=wr_small_month' -d 'lookup_keys[]=wr_small_year' \
  -d 'lookup_keys[]=wr_business_month' -d 'lookup_keys[]=wr_business_year' -d active=true)"
printf '%s' "$prices" | python3 -c '
import json, sys
d = json.load(sys.stdin)
if "error" in d:
    sys.exit("Stripe refused the key: " + d["error"].get("message", "unknown error") + ". Nothing was stored.")
want = {"wr_small_month": 500, "wr_small_year": 5000, "wr_business_month": 1500, "wr_business_year": 15000}
got = {p["lookup_key"]: p["unit_amount"] for p in d["data"] if p["currency"] == "eur" and p["tax_behavior"] == "inclusive"}
if got != want:
    sys.exit("The live prices are not the published ones: " + repr(got) + ". Nothing was stored.")
print("Key works; all four live prices are correct.")
'

printf '%s' "$key" | "$here/put-secret.sh" STRIPE_SECRET_KEY
printf '%s' "$hook" | "$here/put-secret.sh" STRIPE_WEBHOOK_SECRET
printf '%s' "$PREVIEW_CUSTOMER_IDS" | "$here/put-secret.sh" BILLING_PREVIEW_CUSTOMER_IDS
unset key hook

"$here/sync-billing.sh"

echo "Waiting for the app to come back..."
for _ in $(seq 1 40); do
  code="$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 -X POST "$SITE/stripe/webhook" -H 'Stripe-Signature: t=1,v1=0' -d '{}' || true)"
  # 400: the webhook is configured and refused the bad signature. 404 would mean it is not configured.
  if [[ "$code" == 400 ]]; then
    echo "Done: the site is up and the live webhook answers. Charges are still off for everyone but the preview domain."
    exit 0
  fi
  sleep 5
done
echo "The webhook did not answer as expected (last status: ${code:-none}). Check the app: ssh in and run 'docker compose logs app' in /opt/workspaceradar." >&2
exit 1
