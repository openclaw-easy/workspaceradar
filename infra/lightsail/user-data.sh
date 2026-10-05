#!/bin/bash
# Lightsail base setup (Ubuntu 24.04): Docker, swap, log retention, SSH and update policy.
# Run it as `ssh … 'sudo bash -s' < user-data.sh`: as a Lightsail launch script it runs under sh,
# because Lightsail prepends lines, and `set -o pipefail` then fails. Idempotent.
# The data disk is set up separately, once it's attached (setup-data-disk.sh).
set -euxo pipefail
apt-get update
apt-get install -y ca-certificates curl
install -m 0755 -d /etc/apt/keyrings
curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
# shellcheck source=/dev/null  # /etc/os-release exists on the instance, not where this is linted
echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu $(. /etc/os-release && echo "$VERSION_CODENAME") stable" > /etc/apt/sources.list.d/docker.list
apt-get update
apt-get install -y docker-ce docker-ce-cli containerd.io docker-compose-plugin
usermod -aG docker ubuntu

# Swap is created on the encrypted data disk, not here (setup-data-disk.sh): paged-out memory can
# hold secrets and customer data.

# Technical logs (the containers log to the journal) are kept 30 days, as the privacy policy says.
# MaxFileSec rotates daily: retention only deletes whole archived files, and with the default one-
# month files an entry could otherwise survive about 60 days.
mkdir -p /etc/systemd/journald.conf.d
printf '[Journal]\nMaxRetentionSec=30day\nMaxFileSec=1day\nSystemMaxUse=500M\n' > /etc/systemd/journald.conf.d/retention.conf
systemctl restart systemd-journald

# SSH: keys only (Ubuntu's default), and no forwarding, which nothing here uses.
printf 'PermitRootLogin no\nX11Forwarding no\nAllowTcpForwarding no\nAllowAgentForwarding no\n' > /etc/ssh/sshd_config.d/60-workspaceradar.conf
systemctl reload ssh

# Security updates install themselves (unattended-upgrades, on by default), including Docker's own
# packages, and reboot at 04:30 UTC when a kernel or library update needs it (after the 03:00 UTC
# snapshots). Safe only because docker.service waits for the data disk (setup-data-disk.sh).
cat > /etc/apt/apt.conf.d/52workspaceradar-upgrades <<'CONF'
Unattended-Upgrade::Origins-Pattern { "origin=Docker,label=Docker CE"; };
Unattended-Upgrade::Automatic-Reboot "true";
Unattended-Upgrade::Automatic-Reboot-Time "04:30";
CONF

install -d -m 0750 -o ubuntu -g ubuntu /opt/workspaceradar
