#!/usr/bin/env bash
# Copies GOOGLE_CLIENT_ID and GOOGLE_CLIENT_SECRET from the Secrets Manager secret
# `licence-reclamation/app` into the instance's .env, then restarts the app. No value is printed or
# written to a local file: the two lines travel over SSH stdin only. Secrets Manager stays the
# source of truth (README, "Common tasks"), so run check-secret-sync.sh afterwards.
#
#   LIGHTSAIL_HOST=203.0.113.10 ./infra/lightsail/sync-google-client.sh
set -euo pipefail

: "${LIGHTSAIL_HOST:?set LIGHTSAIL_HOST}"
SSH_KEY="${SSH_KEY:-$HOME/.ssh/workspaceradar-lightsail}"
SSH=(ssh -i "$SSH_KEY" -o BatchMode=yes "ubuntu@$LIGHTSAIL_HOST")

# Fetch and validate first; only a complete pair is ever sent to the instance.
lines="$(aws secretsmanager get-secret-value --region eu-west-1 --secret-id licence-reclamation/app \
  --query SecretString --output text \
| python3 -c '
import json, sys
s = json.load(sys.stdin)
cid, sec = s.get("GOOGLE_CLIENT_ID") or str(), s.get("GOOGLE_CLIENT_SECRET") or str()
if not cid.endswith(".apps.googleusercontent.com") or not sec:
    sys.exit("Secrets Manager has no valid GOOGLE_CLIENT_ID (…apps.googleusercontent.com) and GOOGLE_CLIENT_SECRET yet")
print("GOOGLE_CLIENT_ID=" + cid)
print("GOOGLE_CLIENT_SECRET=" + sec)
')"

# The remote script is single-quoted on purpose: it expands on the instance, not here.
# shellcheck disable=SC2016
printf '%s\n' "$lines" | "${SSH[@]}" 'set -e; cd /opt/workspaceradar
umask 077
new="$(cat)"
[ "$(printf "%s\n" "$new" | grep -c -e "^GOOGLE_CLIENT_ID=." -e "^GOOGLE_CLIENT_SECRET=.")" = 2 ] || { echo "incomplete input; .env unchanged" >&2; exit 1; }
grep -v -e "^GOOGLE_CLIENT_ID=" -e "^GOOGLE_CLIENT_SECRET=" .env > .env.tmp
printf "%s\n" "$new" >> .env.tmp
mv .env.tmp .env
docker compose up -d app >/dev/null 2>&1
echo "Google client updated in .env; app restarting"'
