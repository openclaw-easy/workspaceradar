#!/usr/bin/env bash
# Copies GA4_MEASUREMENT_ID and GA4_API_SECRET (the Measurement Protocol secret for the server-side
# funnel events, backend analytics/Ga4FunnelAnalytics.kt) from the Secrets Manager secret
# `licence-reclamation/app` into the instance's .env, then restarts the app. No value is printed or
# written to a local file: the two lines travel over SSH stdin only, as in sync-google-client.sh.
#
#   LIGHTSAIL_HOST=203.0.113.10 ./infra/lightsail/sync-analytics.sh
set -euo pipefail

: "${LIGHTSAIL_HOST:?set LIGHTSAIL_HOST}"
SSH_KEY="${SSH_KEY:-$HOME/.ssh/workspaceradar-lightsail}"
SSH=(ssh -i "$SSH_KEY" -o BatchMode=yes "ubuntu@$LIGHTSAIL_HOST")

# Fetch and validate first; only a complete pair is ever sent to the instance.
lines="$(aws secretsmanager get-secret-value --region eu-west-1 --secret-id licence-reclamation/app \
  --query SecretString --output text \
| python3 -c '
import json, re, sys
s = json.load(sys.stdin)
mid, sec = s.get("GA4_MEASUREMENT_ID") or str(), s.get("GA4_API_SECRET") or str()
if not re.fullmatch(r"G-[A-Z0-9]{4,16}", mid) or not sec:
    sys.exit("Secrets Manager has no valid GA4_MEASUREMENT_ID (G-…) and GA4_API_SECRET yet")
print("GA4_MEASUREMENT_ID=" + mid)
print("GA4_API_SECRET=" + sec)
')"

# The remote script is single-quoted on purpose: it expands on the instance, not here.
# shellcheck disable=SC2016
printf '%s\n' "$lines" | "${SSH[@]}" 'set -e; cd /opt/workspaceradar
umask 077
new="$(cat)"
[ "$(printf "%s\n" "$new" | grep -c -e "^GA4_MEASUREMENT_ID=." -e "^GA4_API_SECRET=.")" = 2 ] || { echo "incomplete input; .env unchanged" >&2; exit 1; }
touch .env; { grep -v -e "^GA4_MEASUREMENT_ID=" -e "^GA4_API_SECRET=" .env || true; } > .env.tmp
printf "%s\n" "$new" >> .env.tmp
mv .env.tmp .env
docker compose up -d app >/dev/null 2>&1
echo "GA4 settings updated in .env; app restarting"'
