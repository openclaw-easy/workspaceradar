#!/usr/bin/env bash
# Runs deploy.sh against stubs (no Docker, no SSH, nothing leaves this machine): the "instance" is a
# temp directory, and each remote command runs there. It walks every failure path of a release:
# the pull, `up`, the health check, the rollback, and an unreadable previous image.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
fail=0
ok() { echo "ok   - $1"; }
bad() { echo "not ok - $1"; fail=1; }
REAL_SED="$(command -v sed)"
export REAL_SED

BIN="$WORK/bin"; mkdir -p "$BIN"

# ssh: the last argument is the remote command; it runs in the fake instance directory.
cat > "$BIN/ssh" <<'STUB'
#!/usr/bin/env bash
if [[ -e "$REMOTE/ssh-down" ]]; then exit 255; fi
for last; do :; done
exec bash -c "${last//\/opt\/workspaceradar/$REMOTE}"
STUB

cat > "$BIN/scp" <<'STUB'
#!/usr/bin/env bash
exit 0
STUB

# GNU `sed -i` on the instance; a Mac's sed reads the same words differently. Everything else is the real sed.
cat > "$BIN/sed" <<'STUB'
#!/usr/bin/env bash
if [[ "$1" != -i ]]; then exec "$REAL_SED" "$@"; fi
grep -v '^APP_IMAGE=' "$3" > "$3.new" || true
mv "$3.new" "$3"
STUB

# docker: `pull` and `up` fail on demand, `up` records the image .env names, and the health check
# answers UP only for an image listed in $REMOTE/healthy.
cat > "$BIN/docker" <<'STUB'
#!/usr/bin/env bash
image() { grep -m1 '^APP_IMAGE=' .env | cut -d= -f2-; }
log() { echo "$*" >> "$REMOTE/docker.log"; }
case "$1 ${2:-}" in
  "build "*) cat >/dev/null; exit 0 ;;
  "save "*) echo image-bytes; exit 0 ;;
  "load "*) cat >/dev/null; exit 0 ;;
  "images "*) exit 0 ;;
  "image prune") exit 0 ;;
  "rmi "*) exit 0 ;;
  "compose pull")
    # Compose reads the whole file, so APP_IMAGE must resolve even before .env names one.
    if [[ -z "${APP_IMAGE:-$(image)}" ]]; then log "pull refused: no APP_IMAGE"; exit 1; fi
    log "pull env=$(image)"
    [[ -e "$REMOTE/pull-fails" ]] && exit 1
    exit 0 ;;
  "compose up")
    log "up $(image)"
    if [[ -e "$REMOTE/up-fails" ]] && grep -qx "$(image)" "$REMOTE/up-fails"; then exit 1; fi
    image > "$REMOTE/running"
    exit 0 ;;
  "compose exec")
    if [[ "$*" == *"caddy reload"* ]]; then log "reload"; exit 0; fi
    if grep -qx "$(cat "$REMOTE/running" 2>/dev/null)" "$REMOTE/healthy" 2>/dev/null; then echo '{"status":"UP"}'; fi
    exit 0 ;;
esac
echo "unexpected docker call: $*" >&2; exit 1
STUB

printf '#!/usr/bin/env bash\nexit 0\n' > "$BIN/sleep"
printf '#!/usr/bin/env bash\nexit 1\n' > "$BIN/curl"
chmod +x "$BIN"/*

# A fresh instance running workspaceradar:old. Sets REMOTE; the scenario adds its failures after.
setup() {
  export REMOTE="$WORK/instance-$1"
  mkdir -p "$REMOTE"
  printf 'DB_USER=u\nAPP_IMAGE=workspaceradar:old\nDOMAIN_NAME=d\n' > "$REMOTE/.env"
  echo workspaceradar:old > "$REMOTE/running"
  echo workspaceradar:old > "$REMOTE/healthy"
  : > "$REMOTE/docker.log"
}
deploy() {
  PATH="${FIRST_BIN:+$FIRST_BIN:}$BIN:$PATH" ALLOW_DIRTY=1 LIGHTSAIL_HOST=test SSH_KEY=/dev/null \
    "$HERE/../deploy.sh" > "$REMOTE/out.txt" 2>&1
}
named() { grep -m1 '^APP_IMAGE=' "$REMOTE/.env" | cut -d= -f2-; }
ups() { grep -c '^up ' "$REMOTE/docker.log" || true; }

# The tag deploy.sh gives this tree: dirty or not changes it.
new_image() {
  local tag; tag="$(git -C "$HERE" rev-parse --short=12 HEAD)"
  if [[ -n "$(git -C "$HERE" status --porcelain)" ]]; then tag="$tag-dirty"; fi
  echo "workspaceradar:$tag"
}
mark_new_healthy() { new_image > "$REMOTE/healthy"; }

# 1. Nothing fails: the new image is live and named, and Caddy reloads.
setup happy; mark_new_healthy
if deploy && [[ "$(named)" == "$(cat "$REMOTE/healthy")" ]] && grep -q '^reload' "$REMOTE/docker.log"; then
  ok "a good release ends live, named in .env, and Caddy reloaded"
else bad "happy path"; cat "$REMOTE/out.txt"; fi

# 2. The pull fails: .env still names the running image, and nothing was restarted.
setup pull; mark_new_healthy; touch "$REMOTE/pull-fails"
if deploy; then bad "a failed pull fails the deploy"; else ok "a failed pull fails the deploy"; fi
if [[ "$(named)" == workspaceradar:old ]]; then ok "a failed pull leaves .env on the running image"; else bad "a failed pull left .env naming $(named)"; fi
if [[ "$(ups)" == 0 ]]; then ok "a failed pull restarts nothing"; else bad "a failed pull still ran up $(ups) time(s)"; fi

# 3. `up` fails on the new image: back to the previous one, not abandoned by set -e.
setup up; new_image > "$REMOTE/up-fails"
if deploy; then bad "a failed up fails the deploy"; else ok "a failed up fails the deploy"; fi
if [[ "$(named)" == workspaceradar:old && "$(cat "$REMOTE/running")" == workspaceradar:old && "$(ups)" == 2 ]]; then
  ok "a failed up rolls back to the previous image"
else bad "a failed up did not roll back: .env $(named), up ran $(ups) time(s)"; fi
if grep -q 'Rolled back' "$REMOTE/out.txt"; then ok "a failed up reports the rollback"; else bad "no rollback report after a failed up"; fi
if grep -q 'infra/lightsail/rollback-past-v47.sql' "$REMOTE/out.txt"; then ok "a rollback points at the V47 rollback file"; else bad "a rollback does not mention rollback-past-v47.sql"; fi
if grep -q 'infra/lightsail/rollback-admin-log-poll.sql' "$REMOTE/out.txt"; then ok "a rollback points at the V50 rollback file"; else bad "a rollback does not mention rollback-admin-log-poll.sql"; fi
if grep -q 'infra/lightsail/rollback-alert-center.sql' "$REMOTE/out.txt"; then ok "a rollback points at the V51 rollback file"; else bad "a rollback does not mention rollback-alert-center.sql"; fi
if grep -q 'infra/lightsail/rollback-groups-audit.sql' "$REMOTE/out.txt"; then ok "a rollback points at the V52 rollback file"; else bad "a rollback does not mention rollback-groups-audit.sql"; fi
if grep -q 'infra/lightsail/rollback-mobile-devices.sql' "$REMOTE/out.txt"; then ok "a rollback points at the V53 rollback file"; else bad "a rollback does not mention rollback-mobile-devices.sql"; fi
if grep -q 'infra/lightsail/rollback-data-transfer.sql' "$REMOTE/out.txt"; then ok "a rollback points at the V54 rollback file"; else bad "a rollback does not mention rollback-data-transfer.sql"; fi

# 4. The new image never reports healthy: back to the previous one, without touching the registry again.
setup health
if deploy; then bad "an unhealthy release fails the deploy"; else ok "an unhealthy release fails the deploy"; fi
if [[ "$(named)" == workspaceradar:old && "$(cat "$REMOTE/running")" == workspaceradar:old ]]; then
  ok "an unhealthy release rolls back"
else bad "an unhealthy release did not roll back: .env $(named)"; fi
if [[ "$(grep -c '^pull' "$REMOTE/docker.log")" == 1 ]]; then ok "the rollback does not depend on the registry"; else bad "the rollback pulled again"; fi
if grep -q '^reload' "$REMOTE/docker.log"; then bad "Caddy reloaded after an unhealthy release"; else ok "Caddy keeps its config after an unhealthy release"; fi

# 5. The rollback's own `up` fails: reported, not cut off, and .env names the verified image.
setup rollback; echo workspaceradar:old > "$REMOTE/up-fails"; : > "$REMOTE/healthy"
if deploy; then bad "a failed rollback fails the deploy"; else ok "a failed rollback fails the deploy"; fi
if grep -q 'rollback' "$REMOTE/out.txt" && grep -q 'Logs:' "$REMOTE/out.txt"; then ok "a failed rollback is reported, with where to look"; else bad "a failed rollback went unreported"; cat "$REMOTE/out.txt"; fi
if [[ "$(named)" == workspaceradar:old ]]; then ok "a failed rollback leaves .env on the previous image"; else bad "a failed rollback left .env naming $(named)"; fi

# 6. The first release: no previous image, so the pull must not need one and nothing can roll back.
setup first; printf 'DB_USER=u\nDOMAIN_NAME=d\n' > "$REMOTE/.env"; : > "$REMOTE/healthy"
if deploy; then bad "an unhealthy first release fails the deploy"; else ok "an unhealthy first release fails the deploy"; fi
if grep -q 'pull refused' "$REMOTE/docker.log"; then bad "the first release's pull had no APP_IMAGE to resolve"; else ok "the first release's pull resolves APP_IMAGE"; fi
if [[ "$(ups)" == 1 ]]; then ok "a first release has nothing to roll back to"; else bad "a first release ran up $(ups) time(s)"; fi

# 7. The previous image can't be read (SSH dropped at that moment): stop while nothing has changed,
# rather than go on with no way back.
setup blind
mkdir -p "$WORK/bin2"
cat > "$WORK/bin2/ssh" <<'STUB'
#!/usr/bin/env bash
for last; do :; done
if [[ "$last" == *"grep -m1 '^APP_IMAGE='"* ]]; then exit 255; fi
exec "$BIN/ssh" "$@"
STUB
chmod +x "$WORK/bin2/ssh"
export BIN
if FIRST_BIN="$WORK/bin2" deploy; then bad "an unreadable previous image stops the deploy"; else ok "an unreadable previous image stops the deploy"; fi
if [[ "$(ups)" == 0 && "$(named)" == workspaceradar:old ]]; then ok "an unreadable previous image changes nothing"; else bad "went on with no way back: up ran $(ups) time(s)"; fi

exit "$fail"
