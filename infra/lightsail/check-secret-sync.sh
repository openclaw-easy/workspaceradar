#!/usr/bin/env bash
# Checks that the instance's .env and the Secrets Manager copy (licence-reclamation/app) hold the
# same LR_TOKEN_KEY, GOOGLE_CLIENT_ID, GOOGLE_CLIENT_SECRET, STRIPE_SECRET_KEY,
# STRIPE_WEBHOOK_SECRET, AGENT_LINK_KEY, AWS_ACCESS_KEY_ID and AWS_SECRET_ACCESS_KEY. Compares SHA-256 fingerprints only: no value is printed,
# copied or written to disk. Before billing or the agent has keys, both sides are empty and match.
#
#   LIGHTSAIL_HOST=203.0.113.10 ./infra/lightsail/check-secret-sync.sh
#
# Why it matters: every customer's Google refresh token is encrypted with LR_TOKEN_KEY. If the copy
# in Secrets Manager drifts from the live key, moving back to the ECS stack (or rebuilding the
# instance from it) would make every customer reconnect. AGENT_LINK_KEY signs the agent's email
# links (unsubscribe, proposals): a drifted copy would break every link already sent. The AWS key is
# what sends the agent's email from the instance: a drifted copy means no email after a rebuild. Rule: change a
# secret in Secrets Manager first, then in .env, then run this.
set -euo pipefail

: "${LIGHTSAIL_HOST:?set LIGHTSAIL_HOST}"
SSH_KEY="${SSH_KEY:-$HOME/.ssh/workspaceradar-lightsail}"
KEYS=(LR_TOKEN_KEY GOOGLE_CLIENT_ID GOOGLE_CLIENT_SECRET STRIPE_SECRET_KEY STRIPE_WEBHOOK_SECRET AGENT_LINK_KEY AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY)

remote="$(ssh -i "$SSH_KEY" -o BatchMode=yes "ubuntu@$LIGHTSAIL_HOST" \
  "for k in ${KEYS[*]}; do v=\$(grep -m1 \"^\$k=\" /opt/workspaceradar/.env | cut -d= -f2-); printf '%s %s\n' \"\$k\" \"\$(printf '%s' \"\$v\" | sha256sum | cut -c1-16)\"; done")"

local_fp="$(aws secretsmanager get-secret-value --region eu-west-1 --secret-id licence-reclamation/app \
  --query SecretString --output text \
  | python3 -c '
import hashlib, json, sys
s = json.load(sys.stdin)
for k in sys.argv[1:]:
    print(k, hashlib.sha256((s.get(k) or str()).encode()).hexdigest()[:16])
' "${KEYS[@]}")"

status=0
for k in "${KEYS[@]}"; do
  a="$(grep "^$k " <<<"$remote" | cut -d' ' -f2)"
  b="$(grep "^$k " <<<"$local_fp" | cut -d' ' -f2)"
  if [[ -n "$a" && "$a" == "$b" ]]; then echo "ok   - $k matches"; else echo "not ok - $k differs between the instance and Secrets Manager"; status=1; fi
done
# Matching empty values would pass the comparison above, so the key that matters must be set.
EMPTY_FP="$(printf '' | shasum -a 256 | cut -c1-16)"
if [[ "$(grep "^LR_TOKEN_KEY " <<<"$remote" | cut -d' ' -f2)" == "$EMPTY_FP" ]]; then
  echo "not ok - LR_TOKEN_KEY is empty"; status=1
fi
exit "$status"
