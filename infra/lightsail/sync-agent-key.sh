#!/usr/bin/env bash
# Copies AGENT_LINK_KEY (the key that signs the agent's email links) from the Secrets Manager secret
# `licence-reclamation/app` into the instance's .env, then restarts the app. No value is printed or
# written to a local file: the line travels over SSH stdin only. Put the key into Secrets Manager
# first (put-secret.sh), and run check-secret-sync.sh afterwards.
#
#   LIGHTSAIL_HOST=203.0.113.10 ./infra/lightsail/sync-agent-key.sh
set -euo pipefail

: "${LIGHTSAIL_HOST:?set LIGHTSAIL_HOST}"
SSH_KEY="${SSH_KEY:-$HOME/.ssh/workspaceradar-lightsail}"
SSH=(ssh -i "$SSH_KEY" -o BatchMode=yes "ubuntu@$LIGHTSAIL_HOST")

# Fetch and validate first: AgentProperties refuses a key that is not base64 of at least 32 bytes.
line="$(aws secretsmanager get-secret-value --region eu-west-1 --secret-id licence-reclamation/app \
  --query SecretString --output text \
| python3 -c '
import base64, binascii, json, sys
key = json.load(sys.stdin).get("AGENT_LINK_KEY") or str()
try:
    ok = len(base64.b64decode(key, validate=True)) >= 32
except (binascii.Error, ValueError):
    ok = False
if not ok:
    sys.exit("Secrets Manager has no valid AGENT_LINK_KEY (base64, at least 32 bytes) yet")
print("AGENT_LINK_KEY=" + key)
')"

# The remote script is single-quoted on purpose: it expands on the instance, not here.
# shellcheck disable=SC2016
printf '%s\n' "$line" | "${SSH[@]}" 'set -e; cd /opt/workspaceradar
umask 077
new="$(cat)"
[ "$(printf "%s\n" "$new" | grep -c "^AGENT_LINK_KEY=.")" = 1 ] || { echo "incomplete input; .env unchanged" >&2; exit 1; }
grep -v "^AGENT_LINK_KEY=" .env > .env.tmp || true
printf "%s\n" "$new" >> .env.tmp
mv .env.tmp .env
docker compose up -d app >/dev/null 2>&1
echo "AGENT_LINK_KEY updated in .env; app restarting"'
