#!/usr/bin/env bash
# Deploys the current commit to the Lightsail instance (infra/lightsail/README.md).
#
#   LIGHTSAIL_HOST=<static ip or domain> ./infra/lightsail/deploy.sh
#
# Builds the image for linux/amd64 (what the instance runs), ships it over SSH with docker save/load
# (no registry, no AWS credentials on the instance), copies the compose file and Caddyfile, and
# restarts the stack. Refuses a working tree with uncommitted changes unless ALLOW_DIRTY=1.
# Needs /opt/workspaceradar/.env on the instance first (init-env.sh).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
: "${LIGHTSAIL_HOST:?set LIGHTSAIL_HOST to the static IP or domain of the instance}"
SSH_KEY="${SSH_KEY:-$HOME/.ssh/workspaceradar-lightsail}"
# CI sets SSH_STRICT=yes with a pinned known_hosts; by hand, the first connection records the key.
SSH_OPTS=(-i "$SSH_KEY" -o BatchMode=yes -o StrictHostKeyChecking="${SSH_STRICT:-accept-new}")
SSH=(ssh "${SSH_OPTS[@]}" "ubuntu@$LIGHTSAIL_HOST")
DIR=/opt/workspaceradar

if [[ -n "$(git -C "$ROOT" status --porcelain)" && "${ALLOW_DIRTY:-}" != 1 ]]; then
  echo "The working tree has uncommitted changes -- commit them, then deploy again (ALLOW_DIRTY=1 overrides)." >&2
  exit 1
fi
TAG="$(git -C "$ROOT" rev-parse --short=12 HEAD)"
[[ -n "$(git -C "$ROOT" status --porcelain)" ]] && TAG="$TAG-dirty"
IMAGE="workspaceradar:$TAG"

echo "==> Building $IMAGE (linux/amd64)"
docker build --platform linux/amd64 --provenance=false -t "$IMAGE" "$ROOT"

echo "==> Shipping the image to $LIGHTSAIL_HOST"
docker save "$IMAGE" | gzip | "${SSH[@]}" 'gunzip | docker load'

echo "==> Copying the compose file and Caddyfile"
scp "${SSH_OPTS[@]}" -q "$HERE/docker-compose.yml" "$HERE/Caddyfile" "ubuntu@$LIGHTSAIL_HOST:$DIR/"

echo "==> Starting $IMAGE"
"${SSH[@]}" "cd $DIR && sed -i '/^APP_IMAGE=/d' .env && echo 'APP_IMAGE=$IMAGE' >> .env && docker compose up -d --remove-orphans"

echo "==> Waiting for the app to report healthy"
for _ in $(seq 1 60); do
  if "${SSH[@]}" "cd $DIR && docker compose exec -T caddy wget -qO- http://app:8080/actuator/health/liveness" 2>/dev/null | grep -q '"UP"'; then
    echo "UP"
    "${SSH[@]}" "docker image prune -f >/dev/null"
    echo "Deployed $IMAGE"
    exit 0
  fi
  sleep 5
done
echo "The app did not become healthy within 5 minutes. Logs: ssh ... 'cd $DIR && docker compose logs app --tail 100'" >&2
exit 1
