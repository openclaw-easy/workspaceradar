#!/usr/bin/env bash
# One-time: writes /opt/workspaceradar/.env on the instance (chmod 600). Secrets never touch the
# terminal or a local file: LR_TOKEN_KEY, the Google client and AGENT_LINK_KEY (empty until the agent
# is set up) come from the Secrets Manager secret
# `licence-reclamation/app` (kept as the off-instance copy of the key), and the database password is
# generated on the instance itself.
#
#   LIGHTSAIL_HOST=<static ip> DOMAIN_NAME=workspaceradar.com REDIRECT_DOMAIN_NAME=workspace-radar.com \
#     ./infra/lightsail/init-env.sh
set -euo pipefail

: "${LIGHTSAIL_HOST:?set LIGHTSAIL_HOST}"
: "${DOMAIN_NAME:?set DOMAIN_NAME}"
: "${REDIRECT_DOMAIN_NAME:?set REDIRECT_DOMAIN_NAME}"
SSH_KEY="${SSH_KEY:-$HOME/.ssh/workspaceradar-lightsail}"
SSH=(ssh -i "$SSH_KEY" -o StrictHostKeyChecking=accept-new "ubuntu@$LIGHTSAIL_HOST")

if "${SSH[@]}" 'test -e /opt/workspaceradar/.env'; then
  echo "/opt/workspaceradar/.env already exists; not overwriting it." >&2
  exit 1
fi

aws secretsmanager get-secret-value --region eu-west-1 --secret-id licence-reclamation/app \
  --query SecretString --output text \
| python3 -c '
import json, sys
s = json.load(sys.stdin)
for k in ("LR_TOKEN_KEY", "GOOGLE_CLIENT_ID", "GOOGLE_CLIENT_SECRET", "AGENT_LINK_KEY"):
    print(k + "=" + (s.get(k) or str()))
' \
| "${SSH[@]}" "umask 077 && cat > /opt/workspaceradar/.env.tmp && cat >> /opt/workspaceradar/.env.tmp <<EOF
DB_USER=licencereclaim
DB_PASSWORD=\$(openssl rand -hex 24)
DOMAIN_NAME=$DOMAIN_NAME
REDIRECT_DOMAIN_NAME=$REDIRECT_DOMAIN_NAME
CONTACT_ENABLED=false
EOF
# Only a complete file becomes .env, so a failed run can simply be repeated.
for k in LR_TOKEN_KEY DB_PASSWORD DOMAIN_NAME; do grep -q \"^\$k=.\" /opt/workspaceradar/.env.tmp || { echo \"missing \$k\" >&2; rm -f /opt/workspaceradar/.env.tmp; exit 1; }; done
mv /opt/workspaceradar/.env.tmp /opt/workspaceradar/.env
ls -l /opt/workspaceradar/.env | cut -c1-10"
