#!/usr/bin/env bash
# Sets one key of the Secrets Manager secret `licence-reclamation/app` from stdin, keeping every
# other key. The value is never printed, passed as an argument or written to a file; only the key's
# name is echoed. Rule (check-secret-sync.sh): a secret changes in Secrets Manager first, then in
# the instance's .env (sync-billing.sh, sync-analytics.sh, sync-google-client.sh).
#
#   read -rs V && printf '%s' "$V" | ./infra/lightsail/put-secret.sh STRIPE_SECRET_KEY; unset V
#   head -c 32 /dev/urandom | base64 | ./infra/lightsail/put-secret.sh AGENT_LINK_KEY   # then sync-agent-key.sh
set -euo pipefail

name="${1:?usage: put-secret.sh NAME < value}"
[[ "$name" =~ ^[A-Z][A-Z0-9_]*$ ]] || { echo "not a setting name: $name" >&2; exit 1; }

value="$(cat)"
current="$(aws secretsmanager get-secret-value --region eu-west-1 --secret-id licence-reclamation/app \
  --query SecretString --output text)"

# The value reaches python on stdin, never through the environment or an argument. It goes first:
# a secret value never holds a newline, while the stored JSON may.
printf '%s\n%s' "$value" "$current" | python3 -c '
import json, sys
value, _, current = sys.stdin.read().partition("\n")
s = json.loads(current)
s[sys.argv[1]] = value.strip()
sys.stdout.write(json.dumps(s))
' "$name" \
| aws secretsmanager put-secret-value --region eu-west-1 --secret-id licence-reclamation/app \
    --secret-string file:///dev/stdin >/dev/null

echo "$name updated in licence-reclamation/app"
