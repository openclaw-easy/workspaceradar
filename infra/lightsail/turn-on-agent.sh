#!/usr/bin/env bash
# Turns the agent on, end to end, in one run (README.md "Deploying the agent"; STATUS §1 items 5–6):
#   1. AGENT_LINK_KEY: generated into Secrets Manager (put-secret.sh) unless a valid one is there.
#   2. The instance's AWS keys: an access key for the IAM user `workspaceradar-agent` (scoped to
#      ses:SendEmail on the workspaceradar.com identity), stored in Secrets Manager as
#      AWS_ACCESS_KEY_ID / AWS_SECRET_ACCESS_KEY unless already there.
#   3. The instance's .env: those three secrets plus AGENT_ENABLED=true, AGENT_FROM, AGENT_NAME
#      (and AGENT_ACTIONS_ENABLED=true with --actions), then `docker compose up -d app`.
#   4. check-secret-sync.sh, the app's health, and the first lines the agent logs.
# No secret value is printed, passed as an argument or written to a local file: each one goes from
# the AWS CLI through a pipe into Secrets Manager, and from Secrets Manager over SSH stdin into .env.
# Re-running is safe: every step is skipped when its result already exists. But the flag is always
# written: a run without --actions sets AGENT_ACTIONS_ENABLED=false, so it also switches approved
# actions off (which is also how to switch them off on purpose).
#
#   LIGHTSAIL_HOST=203.0.113.10 ./infra/lightsail/turn-on-agent.sh              # the agent (step 1)
#   LIGHTSAIL_HOST=203.0.113.10 ./infra/lightsail/turn-on-agent.sh --actions    # later: approved actions (step 2)
#   AGENT_NAME="Radar" AGENT_FROM="radar@workspaceradar.com" are the defaults; override in the environment.
set -euo pipefail

: "${LIGHTSAIL_HOST:?set LIGHTSAIL_HOST}"
HERE="$(cd "$(dirname "$0")" && pwd)"
REGION=eu-west-1
SECRET=licence-reclamation/app
IAM_USER=workspaceradar-agent
DOMAIN=workspaceradar.com
AGENT_FROM="${AGENT_FROM:-radar@$DOMAIN}"
AGENT_NAME="${AGENT_NAME:-Radar}"
ACTIONS=false
[[ "${1:-}" == "--actions" ]] && ACTIONS=true
SSH_KEY="${SSH_KEY:-$HOME/.ssh/workspaceradar-lightsail}"
SSH=(ssh -i "$SSH_KEY" -o BatchMode=yes "ubuntu@$LIGHTSAIL_HOST")

secret_json() { aws secretsmanager get-secret-value --region "$REGION" --secret-id "$SECRET" --query SecretString --output text; }
has_key() { secret_json | python3 -c 'import json,sys; d=json.load(sys.stdin); sys.exit(0 if (d.get(sys.argv[1]) or "") else 1)' "$1"; }

echo "==> Preconditions"
aws sts get-caller-identity --query Arn --output text
[[ "$(aws sesv2 get-email-identity --region "$REGION" --email-identity "$DOMAIN" --query VerifiedForSendingStatus --output text)" == "True" ]] \
  || { echo "SES has not verified $DOMAIN yet" >&2; exit 1; }
[[ "$(aws sesv2 get-account --region "$REGION" --query ProductionAccessEnabled --output text)" == "True" ]] \
  || echo "WARNING: SES is still in the sandbox; the briefing reaches verified addresses only" >&2
aws iam get-user --user-name "$IAM_USER" --query User.Arn --output text
"${SSH[@]}" true || { echo "SSH to $LIGHTSAIL_HOST failed (is your address allowed, and is the key at $SSH_KEY?)" >&2; exit 1; }

echo "==> 1. AGENT_LINK_KEY in Secrets Manager"
if secret_json | python3 -c '
import base64, binascii, json, sys
key = json.load(sys.stdin).get("AGENT_LINK_KEY") or ""
try: ok = len(base64.b64decode(key, validate=True)) >= 32
except (binascii.Error, ValueError): ok = False
sys.exit(0 if ok else 1)'; then
  echo "present; kept (rotating it would break links already sent)"
else
  head -c 32 /dev/urandom | base64 | "$HERE/put-secret.sh" AGENT_LINK_KEY
fi

echo "==> 2. The instance's AWS keys in Secrets Manager (IAM user $IAM_USER)"
if has_key AWS_ACCESS_KEY_ID && has_key AWS_SECRET_ACCESS_KEY; then
  echo "present; kept"
else
  n="$(aws iam list-access-keys --user-name "$IAM_USER" --query 'length(AccessKeyMetadata)' --output text)"
  [[ "$n" -lt 2 ]] || { echo "$IAM_USER already has two access keys and Secrets Manager holds neither; delete one in IAM first" >&2; exit 1; }
  # The JSON goes to python on stdin; each value leaves python only through a pipe into put-secret.sh.
  aws iam create-access-key --user-name "$IAM_USER" --output json \
    | python3 -c '
import json, subprocess, sys
k = json.load(sys.stdin)["AccessKey"]
here = sys.argv[1]
for name, value in (("AWS_ACCESS_KEY_ID", k["AccessKeyId"]), ("AWS_SECRET_ACCESS_KEY", k["SecretAccessKey"])):
    subprocess.run([here + "/put-secret.sh", name], input=value.encode(), check=True)
' "$HERE"
fi

echo "==> 3. The instance's .env, then restart"
# The secret lines come out of Secrets Manager straight into the SSH pipe; the settings are appended here.
lines="$(secret_json | python3 -c '
import json, sys
d = json.load(sys.stdin)
for k in ("AGENT_LINK_KEY", "AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY"):
    v = d.get(k) or ""
    if not v: sys.exit(k + " missing in Secrets Manager")
    print(k + "=" + v)
')
AGENT_ENABLED=true
AGENT_FROM=$AGENT_FROM
AGENT_NAME=$AGENT_NAME
AGENT_ACTIONS_ENABLED=$ACTIONS"
# The remote script is single-quoted on purpose: it expands on the instance, not here.
# shellcheck disable=SC2016
printf '%s\n' "$lines" | "${SSH[@]}" 'set -e; cd /opt/workspaceradar
umask 077
new="$(cat)"
[ "$(printf "%s\n" "$new" | grep -c "^AGENT_LINK_KEY=.")" = 1 ] || { echo "incomplete input; .env unchanged" >&2; exit 1; }
grep -v -E "^(AGENT_LINK_KEY|AWS_ACCESS_KEY_ID|AWS_SECRET_ACCESS_KEY|AGENT_ENABLED|AGENT_FROM|AGENT_NAME|AGENT_ACTIONS_ENABLED)=" .env > .env.tmp || true
printf "%s\n" "$new" >> .env.tmp
mv .env.tmp .env
docker compose up -d app >/dev/null 2>&1
echo "agent settings updated in .env; app restarting"'

echo "==> 4. Checks"
LIGHTSAIL_HOST="$LIGHTSAIL_HOST" "$HERE/check-secret-sync.sh"
for _ in $(seq 1 24); do
  grep -q '"UP"' < <(curl -fsS "https://$DOMAIN/actuator/health/liveness" 2>/dev/null) && { echo "https://$DOMAIN is UP"; break; }
  sleep 5
done
"${SSH[@]}" 'cd /opt/workspaceradar && docker compose logs app --tail 300 2>/dev/null | grep -i -E "agent|ERROR|refus" | tail -15' || true
echo "Done. Settings: AGENT_ENABLED=true AGENT_FROM=$AGENT_FROM AGENT_NAME=$AGENT_NAME AGENT_ACTIONS_ENABLED=$ACTIONS"
echo "Next: sign in at https://$DOMAIN, open Settings, switch the weekly briefing on, and send yourself the sample briefing."
