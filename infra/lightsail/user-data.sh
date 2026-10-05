#!/bin/bash
# Lightsail launch script (Ubuntu 24.04): Docker and a 1 GB swap file, nothing else.
# Security updates install themselves (Ubuntu's unattended-upgrades is on by default).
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
# Headroom for the JVM and Postgres on a 2 GB instance.
fallocate -l 1G /swapfile && chmod 600 /swapfile && mkswap /swapfile && swapon /swapfile
echo '/swapfile none swap sw 0 0' >> /etc/fstab
# Technical logs (the containers log to the journal) are kept 30 days, as the privacy policy says.
mkdir -p /etc/systemd/journald.conf.d
printf '[Journal]\nMaxRetentionSec=30day\nSystemMaxUse=500M\n' > /etc/systemd/journald.conf.d/retention.conf
systemctl restart systemd-journald
install -d -m 0750 -o ubuntu -g ubuntu /opt/workspaceradar
touch /opt/workspaceradar/.ready
