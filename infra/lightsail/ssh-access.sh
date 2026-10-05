#!/usr/bin/env bash
# Adds or removes one address on the instance's SSH (port 22) firewall rule, leaving every other
# rule and address as it was. The Deploy workflow opens SSH to its runner for the length of a
# deploy and closes it again, so port 22 otherwise stays open only to the owner's address.
#
#   ./infra/lightsail/ssh-access.sh open  203.0.113.7
#   ./infra/lightsail/ssh-access.sh close 203.0.113.7
#
# Lightsail has no "add one address" call: PutInstancePublicPorts replaces the whole firewall, so
# this reads the current rules, edits the port-22 rule's addresses, and writes them all back.
set -euo pipefail

ACTION="${1:?open or close}"
IP="${2:?the IPv4 address}"
INSTANCE="${LIGHTSAIL_INSTANCE:-workspaceradar-web}"
REGION="${AWS_REGION:-eu-west-1}"
[[ "$ACTION" == open || "$ACTION" == close ]] || { echo "open or close, not $ACTION" >&2; exit 2; }
[[ "$IP" =~ ^[0-9]{1,3}(\.[0-9]{1,3}){3}$ ]] || { echo "not an IPv4 address: $IP" >&2; exit 2; }

current="$(aws lightsail get-instance-port-states --region "$REGION" --instance-name "$INSTANCE" --output json)"
TRANSFORM="$(cat <<'EOF'
import json, sys
action, cidr = sys.argv[1], sys.argv[2]
rules = []
for p in json.load(sys.stdin)["portStates"]:
    rule = {k: p[k] for k in ("fromPort", "toPort", "protocol") }
    for key in ("cidrs", "ipv6Cidrs", "cidrListAliases"):
        if p.get(key):
            rule[key] = list(p[key])
    rules.append(rule)
ssh = next((r for r in rules if r["fromPort"] <= 22 <= r["toPort"] and r["protocol"] in ("tcp", "all")), None)
if ssh is None:
    ssh = {"fromPort": 22, "toPort": 22, "protocol": "tcp", "cidrs": []}
    rules.append(ssh)
cidrs = ssh.setdefault("cidrs", [])
if action == "open" and cidr not in cidrs:
    cidrs.append(cidr)
if action == "close" and cidr in cidrs:
    cidrs.remove(cidr)
# Never leave port 22 open to the world, whatever the starting state was.
if "0.0.0.0/0" in cidrs:
    sys.exit("refusing: port 22 is open to 0.0.0.0/0; fix the firewall by hand first")
if not cidrs and not ssh.get("ipv6Cidrs") and not ssh.get("cidrListAliases"):
    rules.remove(ssh)
print(json.dumps(rules))
EOF
)"
updated="$(python3 -c "$TRANSFORM" "$ACTION" "$IP/32" <<<"$current")"

aws lightsail put-instance-public-ports --region "$REGION" --instance-name "$INSTANCE" --port-infos "$updated" --output text --query operation.status >/dev/null
echo "SSH $ACTION for $IP on $INSTANCE"
