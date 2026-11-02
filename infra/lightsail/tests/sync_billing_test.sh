#!/usr/bin/env bash
# Tests sync-billing.sh against stub `aws`, `ssh`, `curl` and `sleep` (nothing leaves this machine):
# on launch day it must not say the job is done until the app has come back and answered.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
fail=0
ok() { echo "ok   - $1"; }
bad() { echo "not ok - $1"; fail=1; }

cat > "$WORK/aws" <<'STUB'
#!/usr/bin/env bash
printf '%s\n' "$SECRET_JSON"
STUB
cat > "$WORK/ssh" <<'STUB'
#!/usr/bin/env bash
cat > "$SENT"
echo "billing settings updated in .env; app restarting"
STUB
# Answers the codes listed in $CODES, one per call, then repeats the last.
cat > "$WORK/curl" <<'STUB'
#!/usr/bin/env bash
n="$(cat "$COUNT")"; echo $((n + 1)) > "$COUNT"
read -r -a codes <<< "$CODES"
if (( n >= ${#codes[@]} )); then n=$((${#codes[@]} - 1)); fi
printf '%s' "${codes[$n]}"
STUB
cat > "$WORK/sleep" <<'STUB'
#!/usr/bin/env bash
exit 0
STUB
chmod +x "$WORK/aws" "$WORK/ssh" "$WORK/curl" "$WORK/sleep"
export PATH="$WORK:$PATH" SENT="$WORK/sent" COUNT="$WORK/count" LIGHTSAIL_HOST=203.0.113.9 SSH_KEY=/dev/null

WITH_KEYS='{"STRIPE_SECRET_KEY":"rk_test_abcdefghij","STRIPE_WEBHOOK_SECRET":"whsec_abcdefghij"}'
NO_KEYS='{"BILLING_COMP_CUSTOMER_IDS":"C01"}'

run() { # secret json, curl codes; sets rc and out
  export SECRET_JSON="$1" CODES="$2"
  echo 0 > "$COUNT"
  rc=0
  out="$("$HERE/../sync-billing.sh" 2>&1)" || rc=$?
}

run "$WITH_KEYS" "502 502 400"
if [[ $rc == 0 && "$out" == *"app is back"* && "$(cat "$COUNT")" == 3 ]]; then ok "waits through the restart until the webhook answers"; else bad "waits through the restart until the webhook answers (rc=$rc, polls=$(cat "$COUNT")): $out"; fi

run "$WITH_KEYS" "502"
if [[ $rc != 0 && "$out" == *"docker compose logs app"* && "$out" != *"app is back"* ]]; then ok "an app that never comes back is an error, and says where to look"; else bad "an app that never comes back is an error (rc=$rc): $out"; fi

run "$WITH_KEYS" "404"
if [[ $rc != 0 && "$out" == *"404"* ]]; then ok "keys sent but no webhook configured is an error"; else bad "keys sent but no webhook configured is an error (rc=$rc): $out"; fi

run "$NO_KEYS" "502 404"
if [[ $rc == 0 && "$out" == *"app is back"* ]]; then ok "with no Stripe keys yet, the app answering 404 on the webhook is up"; else bad "with no Stripe keys yet, the app answering 404 on the webhook is up (rc=$rc): $out"; fi

export BILLING_ENABLED=maybe
run "$WITH_KEYS" "400"
if [[ $rc != 0 && "$(cat "$COUNT")" == 0 ]]; then ok "a bad switch stops before anything is sent or polled"; else bad "a bad switch stops before anything is sent or polled (rc=$rc)"; fi
unset BILLING_ENABLED

exit "$fail"
