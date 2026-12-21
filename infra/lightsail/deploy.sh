#!/usr/bin/env bash
# Deploys the current commit to the Lightsail instance (infra/lightsail/README.md).
#
#   LIGHTSAIL_HOST=<static ip or domain> ./infra/lightsail/deploy.sh
#
# Builds the image for linux/amd64 (what the instance runs), ships it over SSH with docker save/load
# (no registry, no AWS credentials on the instance), copies the compose file and Caddyfile, pulls
# newer Postgres and Caddy images, and restarts the stack. If a pull fails nothing restarts; if the
# restart fails or the new release doesn't report healthy within 5 minutes, the previous image is
# put back. Keeps the 3 newest app images. Failure paths: tests/deploy_test.sh.
# Refuses a working tree with uncommitted changes unless ALLOW_DIRTY=1.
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
# The public site name, for the IndexNow ping after a deploy (the instance is addressed by IP).
LIGHTSAIL_SITE="${LIGHTSAIL_SITE:-workspaceradar.com}"

if [[ -n "$(git -C "$ROOT" status --porcelain)" && "${ALLOW_DIRTY:-}" != 1 ]]; then
  echo "The working tree has uncommitted changes -- commit them, then deploy again (ALLOW_DIRTY=1 overrides)." >&2
  exit 1
fi
TAG="$(git -C "$ROOT" rev-parse --short=12 HEAD)"
[[ -n "$(git -C "$ROOT" status --porcelain)" ]] && TAG="$TAG-dirty"
IMAGE="workspaceradar:$TAG"

echo "==> Building $IMAGE (linux/amd64)"
# Retried, each attempt from a different mirror of the Docker official images: anonymous pulls
# from public.ecr.aws are throttled per address and the shared runners exhaust it (2026-10-31, the
# deploy of 84986d6 failed twice on the node image's manifest). The Dockerfile keeps its literal
# public.ecr.aws images so Dependabot can read them; the fallback registries are substituted here.
# Same official images, different host.
REGISTRIES=(public.ecr.aws/docker/library mirror.gcr.io/library docker.io/library)
for attempt in 1 2 3; do
  registry="${REGISTRIES[$((attempt - 1))]}"
  echo "==> Build attempt $attempt, base images from $registry"
  sed "s#public.ecr.aws/docker/library#$registry#g" "$ROOT/Dockerfile" \
    | docker build --platform linux/amd64 --provenance=false -t "$IMAGE" -f - "$ROOT" && break
  [[ "$attempt" == 3 ]] && exit 1
  echo "Build attempt $attempt failed; retrying from the next registry"; sleep 20
done

echo "==> Shipping the image to $LIGHTSAIL_HOST"
docker save "$IMAGE" | gzip | "${SSH[@]}" 'gunzip | docker load'

echo "==> Copying the compose file and Caddyfile"
scp "${SSH_OPTS[@]}" -q "$HERE/docker-compose.yml" "$HERE/Caddyfile" "ubuntu@$LIGHTSAIL_HOST:$DIR/"

# No `|| true`: if this can't be read, stop now, while nothing has restarted. Going on would leave a
# failed release with nothing to roll back to. A first deploy reads empty, and that's not a failure.
PREVIOUS="$("${SSH[@]}" "grep -m1 '^APP_IMAGE=' $DIR/.env | cut -d= -f2-")"
# Tells the search engines that share IndexNow (Bing, Yandex, Naver, Seznam) which public URLs may
# have changed: every URL in the live sitemap, keyed by frontend/public/indexnow-key.txt, which the
# site serves at /indexnow-key.txt (audit 2026-10-16, C1: Bing had indexed nothing). Best effort:
# a failure here is reported and never fails the deploy.
index_now() {
  local key urls
  key="$(tr -d '[:space:]' < "$ROOT/frontend/public/indexnow-key.txt" 2>/dev/null || true)"
  [[ -n "$key" ]] || { echo "IndexNow: no key file, skipped" >&2; return 0; }
  urls="$(curl -sSf --max-time 20 "https://$LIGHTSAIL_SITE/sitemap.xml" | grep -o '<loc>[^<]*</loc>' | sed 's/<[^>]*>//g; s/.*/"&"/' | paste -sd, -)" || true
  [[ -n "$urls" ]] || { echo "IndexNow: could not read the live sitemap, skipped" >&2; return 0; }
  curl -sS --max-time 20 -o /dev/null -w "IndexNow: HTTP %{http_code}\n" -X POST https://api.indexnow.org/indexnow \
    -H 'Content-Type: application/json; charset=utf-8' \
    -d "{\"host\":\"$LIGHTSAIL_SITE\",\"key\":\"$key\",\"keyLocation\":\"https://$LIGHTSAIL_SITE/indexnow-key.txt\",\"urlList\":[$urls]}" \
    || echo "IndexNow: ping failed, the deploy is unaffected" >&2
}

# Before .env changes, so a throttled registry leaves .env naming the image that is running; the next
# `up -d`, by anyone, must never start an image no health check has seen. APP_IMAGE on the command
# line only because compose reads the whole file, and on a first deploy .env doesn't name one yet.
pull_base_images() { # <image>
  "${SSH[@]}" "cd $DIR && APP_IMAGE='$1' docker compose pull --quiet db caddy"
}
# No pull in here: a rollback must not depend on the registry that may just have failed.
start() { # <image>
  "${SSH[@]}" "cd $DIR && sed -i '/^APP_IMAGE=/d' .env && echo 'APP_IMAGE=$1' >> .env && docker compose up -d --remove-orphans"
}
healthy() {
  echo "==> Waiting for the app to report healthy"
  for _ in $(seq 1 60); do
    if grep -q '"UP"' < <("${SSH[@]}" "cd $DIR && docker compose exec -T caddy wget -qO- http://app:8080/actuator/health/liveness" 2>/dev/null); then
      return 0
    fi
    sleep 5
  done
  return 1
}

echo "==> Pulling newer Postgres and Caddy images"
if ! pull_base_images "$IMAGE"; then
  echo "Could not pull the Postgres and Caddy images. Nothing restarted, and .env still names ${PREVIOUS:-no image}." >&2
  exit 1
fi

echo "==> Starting $IMAGE (previous: ${PREVIOUS:-none})"
# Both inside this `if`, so set -e can't end the script on a failed `up` before the rollback below.
if start "$IMAGE" && healthy; then
  echo "UP"
  # The Caddyfile is a bind mount, so `up` doesn't restart Caddy when only that file changed. A
  # reload applies it. Done after the health check, so a failure here never skips the rollback
  # above: an invalid Caddyfile is refused, the running config keeps serving, and this fails.
  if ! "${SSH[@]}" "cd $DIR && docker compose exec -T caddy caddy reload --config /etc/caddy/Caddyfile"; then
    echo "$IMAGE is live, but Caddy refused the new Caddyfile and kept the old config." >&2
    exit 1
  fi
  # Keep the 3 newest app images: the live one and two to roll back to.
  "${SSH[@]}" "docker images workspaceradar --format '{{.Repository}}:{{.Tag}}' | tail -n +4 | xargs -r docker rmi >/dev/null; docker image prune -f >/dev/null"
  echo "Deployed $IMAGE"
  index_now
  exit 0
fi

echo "$IMAGE did not start, or did not become healthy within 5 minutes." >&2
if [[ -n "$PREVIOUS" && "$PREVIOUS" != "$IMAGE" ]]; then
  echo "==> Rolling back to $PREVIOUS" >&2
  # Ruling 660: a build older than V47 (scheduled approved actions) runs every waiting schedule within a minute. The script
  # cannot tell the two images' migrations apart, so it says so every time; the steps are in the README.
  echo "If $PREVIOUS is older than V47 (scheduled actions), stop the app and run infra/lightsail/rollback-past-v47.sql now (infra/lightsail/README.md, \"Rolling back past V47\")." >&2
  echo "If $PREVIOUS is older than V48 (Drive sharing) and Drive sharing was ever on, also run infra/lightsail/rollback-drive-sharing.sql." >&2
  echo "If $PREVIOUS is older than V50 (daily admin-log read) and a same-day alert was ever switched on, also run infra/lightsail/rollback-admin-log-poll.sql." >&2
  echo "If $PREVIOUS is older than V51 (Google's alerts) and the alert read was ever on, also run infra/lightsail/rollback-alert-center.sql." >&2
  echo "If $PREVIOUS is older than V52 (groups audit) and the groups audit was ever on, also run infra/lightsail/rollback-groups-audit.sql." >&2
  echo "If $PREVIOUS is older than V53 (phones and tablets) and the device read was ever on, also run infra/lightsail/rollback-mobile-devices.sql." >&2
  echo "If $PREVIOUS is older than V54 (data transfers) and a transfer was ever approved, also run infra/lightsail/rollback-data-transfer.sql (it keeps each transfer's record first)." >&2
  if ! start "$PREVIOUS"; then
    echo "The rollback failed: docker compose up failed for $PREVIOUS." >&2
  elif healthy; then
    echo "Rolled back: $PREVIOUS is live again." >&2
  else
    echo "The rollback is not healthy either." >&2
  fi
else
  echo "No earlier image to roll back to; .env still names $IMAGE." >&2
fi
echo "Logs: ssh ubuntu@$LIGHTSAIL_HOST 'cd $DIR && docker compose logs app --tail 100'" >&2
exit 1
