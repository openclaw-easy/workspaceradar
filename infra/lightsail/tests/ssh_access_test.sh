#!/usr/bin/env bash
# Tests ssh-access.sh against a stub `aws` (no AWS call is made): it adds and removes exactly one
# address on port 22, keeps every other rule, and refuses a world-open SSH rule.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
fail=0
ok() { echo "ok   - $1"; }
bad() { echo "not ok - $1"; fail=1; }

cat > "$WORK/aws" <<'STUB'
#!/usr/bin/env bash
if [[ "$*" == *get-instance-port-states* ]]; then cat "$STATE"; exit 0; fi
if [[ "$*" == *put-instance-public-ports* ]]; then
  while [[ $# -gt 0 ]]; do [[ "$1" == --port-infos ]] && { printf '%s' "$2" > "$PUT"; }; shift; done
  echo Succeeded; exit 0
fi
echo "unexpected aws call: $*" >&2; exit 1
STUB
chmod +x "$WORK/aws"
export PATH="$WORK:$PATH" STATE="$WORK/state.json" PUT="$WORK/put.json"

cat > "$STATE" <<'JSON'
{"portStates":[
 {"fromPort":80,"toPort":80,"protocol":"tcp","state":"open","cidrs":["0.0.0.0/0"],"ipv6Cidrs":["::/0"]},
 {"fromPort":443,"toPort":443,"protocol":"tcp","state":"open","cidrs":["0.0.0.0/0"],"ipv6Cidrs":["::/0"]},
 {"fromPort":22,"toPort":22,"protocol":"tcp","state":"open","cidrs":["198.51.100.77/32"]}]}
JSON

"$HERE/../ssh-access.sh" open 203.0.113.7 >/dev/null
if python3 - "$PUT" <<'PY'; then ok "open adds the runner and keeps the owner and the web ports"; else bad "open"; fi
import json, sys
rules = {r["fromPort"]: r for r in json.load(open(sys.argv[1]))}
assert rules[22]["cidrs"] == ["198.51.100.77/32", "203.0.113.7/32"], rules[22]
assert rules[80]["cidrs"] == ["0.0.0.0/0"] and rules[443]["ipv6Cidrs"] == ["::/0"]
PY

python3 -c "import json;s=json.load(open('$STATE'));s['portStates'][2]['cidrs'].append('203.0.113.7/32');json.dump(s,open('$STATE','w'))"
"$HERE/../ssh-access.sh" close 203.0.113.7 >/dev/null
if python3 - "$PUT" <<'PY'; then ok "close removes only the runner"; else bad "close"; fi
import json, sys
rules = {r["fromPort"]: r for r in json.load(open(sys.argv[1]))}
assert rules[22]["cidrs"] == ["198.51.100.77/32"], rules[22]
assert len(rules) == 3
PY

python3 -c "import json;s=json.load(open('$STATE'));s['portStates'][2]['cidrs']=['0.0.0.0/0'];json.dump(s,open('$STATE','w'))"
rm -f "$PUT"
if "$HERE/../ssh-access.sh" open 203.0.113.7 >/dev/null 2>&1; then bad "a world-open SSH rule is refused"; else
  if [[ ! -e "$PUT" ]]; then ok "a world-open SSH rule is refused, and nothing is written"; else bad "wrote despite refusing"; fi; fi

cat > "$STATE" <<'JSON'
{"portStates":[
 {"fromPort":443,"toPort":443,"protocol":"tcp","state":"open","cidrs":["0.0.0.0/0"]},
 {"fromPort":22,"toPort":22,"protocol":"tcp","state":"open","cidrs":["198.51.100.77/32","198.51.100.9/32"]}]}
JSON
SSH_KEEP_CIDRS=198.51.100.77/32 "$HERE/../ssh-access.sh" prune >/dev/null
if python3 - "$PUT" <<'PY'; then ok "prune drops a stale runner and keeps the owner"; else bad "prune"; fi
import json, sys
rules = {r["fromPort"]: r for r in json.load(open(sys.argv[1]))}
assert rules[22]["cidrs"] == ["198.51.100.77/32"], rules[22]
assert rules[443]["cidrs"] == ["0.0.0.0/0"]
PY
if "$HERE/../ssh-access.sh" prune >/dev/null 2>&1; then bad "prune without a keep list is refused"; else ok "prune without a keep list is refused"; fi

if "$HERE/../ssh-access.sh" open not-an-ip >/dev/null 2>&1; then bad "a non-address is refused"; else ok "a non-address is refused"; fi
exit "$fail"
