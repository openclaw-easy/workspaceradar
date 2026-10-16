#!/bin/bash
# Puts everything with data in it on the attached Lightsail disk, encrypted at rest (the system disk
# isn't guaranteed to be): the app directory /opt/workspaceradar (database, .env, Caddy's keys),
# Docker's and containerd's data (images, and every container's config and spec, which hold the
# resolved secrets), and the swap file (paged-out memory). After this, no secret is on the system
# disk: checked 2026-10-05 by grepping /var/lib, /etc, /var/log, /home and /root for LR_TOKEN_KEY.
#
#   ssh … 'sudo DEVICE=/dev/nvme1n1 bash -s' < setup-data-disk.sh
#
# DEVICE must be the attached, EMPTY disk: it is formatted. For a disk made from a snapshot (restore),
# use RESTORED=1 to skip formatting; the filesystem UUID is kept by the snapshot.
set -euxo pipefail
: "${DEVICE:?set DEVICE, e.g. /dev/nvme1n1 (see lsblk)}"
MNT=/opt/workspaceradar

if [[ "${RESTORED:-}" != 1 ]]; then
  if blkid "$DEVICE" >/dev/null 2>&1; then echo "$DEVICE already has a filesystem; refusing to format" >&2; exit 1; fi
  mkfs.ext4 -q -L wsrdata "$DEVICE"
fi
UUID="$(blkid -s UUID -o value "$DEVICE")"
grep -q "$UUID" /etc/fstab || echo "UUID=$UUID $MNT ext4 defaults,nofail 0 2" >> /etc/fstab
systemctl daemon-reload
mkdir -p "$MNT"
if ! mountpoint -q "$MNT"; then mount "$MNT"; fi
chown ubuntu:ubuntu "$MNT" && chmod 750 "$MNT"
install -d -m 0755 "$MNT/docker"
[[ -e "$MNT/data" ]] || install -d -m 0755 "$MNT/data" "$MNT/data/postgres" "$MNT/data/caddy-data" "$MNT/data/caddy-config"
# Sessions the app (uid 999) keeps across restarts (docker-compose.yml); deploy.sh also ensures it.
install -d -o 999 -g 999 -m 0700 "$MNT/data/sessions"

# Swap on the encrypted disk.
if [[ ! -e "$MNT/swapfile" ]]; then fallocate -l 1G "$MNT/swapfile" && chmod 600 "$MNT/swapfile" && mkswap -q "$MNT/swapfile"; fi
grep -q "^$MNT/swapfile " /etc/fstab || echo "$MNT/swapfile none swap sw,nofail 0 0" >> /etc/fstab
swapon "$MNT/swapfile" 2>/dev/null || true

# containerd and Docker start only with the disk mounted, so they can never fall back to the
# system disk (an empty database there, or secrets written unencrypted).
for unit in containerd docker; do
  mkdir -p "/etc/systemd/system/$unit.service.d"
  cat > "/etc/systemd/system/$unit.service.d/10-data-disk.conf" <<CONF
[Unit]
# The encrypted data disk holds the database, secrets, certificate keys and container data.
RequiresMountsFor=$MNT
After=opt-workspaceradar.mount

[Service]
ExecStartPre=/usr/bin/mountpoint -q $MNT
CONF
done
systemctl daemon-reload
systemctl stop docker.socket docker containerd
install -d -m 0711 "$MNT/containerd"
[[ -d /var/lib/containerd && ! -e "$MNT/containerd/io.containerd.metadata.v1.bolt" ]] && rsync -aHAX /var/lib/containerd/ "$MNT/containerd/"
[[ -d /var/lib/docker && ! -e "$MNT/docker/containers" ]] && rsync -aHAX /var/lib/docker/ "$MNT/docker/"
touch /etc/containerd/config.toml
sed -i '/^root *=/d' /etc/containerd/config.toml
sed -i "1i root = \"$MNT/containerd\"" /etc/containerd/config.toml
printf '{\n  "data-root": "%s/docker"\n}\n' "$MNT" > /etc/docker/daemon.json
systemctl start containerd docker
rm -rf /var/lib/docker /var/lib/containerd
docker info --format '{{.DockerRootDir}}'
