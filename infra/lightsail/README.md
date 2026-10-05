# WorkspaceRadar on Lightsail (the live setup since 2026-10-05)

**https://workspaceradar.com** runs on one Amazon Lightsail instance in `eu-west-1` (Ireland).
It replaced the ECS + RDS + load balancer stack (`infra/aws/template.yaml`, ~€45–50 a month) on
2026-10-05, at the owner's request to cut cost. That stack was deleted the same day. Its template
stays in the repo for a future scale-up.

## What runs where

| Resource | What | Cost / month |
|---|---|---|
| Instance `workspaceradar-web` | `small_3_0`: 2 GB RAM, 2 vCPU, 60 GB SSD, 3 TB transfer, Ubuntu 24.04, zone eu-west-1a | $12 |
| Static IP `workspaceradar-ip` | `203.0.113.10`; both domains' A records point here | free while attached |
| Disk `workspaceradar-data` | 8 GB attached disk, **encrypted at rest** (the system disk isn't guaranteed to be), mounted at `/opt/workspaceradar` | ~$0.80 |
| Automatic snapshots | Instance and disk, daily at 03:00 UTC; Lightsail keeps the last **7** | a few cents |
| Route 53 zones | `workspaceradar.com`, `workspace-radar.com` | $1 |
| Secrets Manager `licence-reclamation/app` | The off-instance copy of `LR_TOKEN_KEY` and the Google client values | $0.40 |

Total: roughly **€12–13 a month**.

On the instance, `docker compose` (`docker-compose.yml`) runs:
- **`app`:** the same image as before, unchanged.
- **`db`:** Postgres 16.
- **`caddy`:** HTTPS with Let's Encrypt certificates, renewed automatically; HTTP → HTTPS;
  `workspace-radar.com` → 301 to `workspaceradar.com`; no access log.

Everything with data in it lives on the encrypted disk under `/opt/workspaceradar`:
- `data/postgres`
- `data/caddy-*` (certificate keys)
- `.env`: the secrets, `chmod 600`.

Container logs go to the system journal, kept **30 days** (`/etc/systemd/journald.conf.d/retention.conf`).

**Firewall:**
- 80 and 443 are open to everyone.
- **22 (SSH) is open only to the owner's IP** (198.51.100.77 on 2026-10-05). If that changes,
  update it in the Lightsail console (instance → Networking), or with
  `aws lightsail put-instance-public-ports`.

SSH key: `~/.ssh/workspaceradar-lightsail` on the owner's Mac (key pair `workspaceradar`).

## Deploying a new version

```sh
LIGHTSAIL_HOST=203.0.113.10 ./infra/lightsail/deploy.sh
```

1. Builds the committed tree for `linux/amd64` and ships the image over SSH (`docker save | docker load`).
   There's no registry, and no AWS credentials on the instance.
2. Copies `docker-compose.yml` and the `Caddyfile`, restarts, and waits for the health check.

It refuses uncommitted changes (`ALLOW_DIRTY=1` overrides).

> The GitHub **Deploy workflow (`v*` tags) targets the deleted ECS stack**, so don't tag a release
> until it's adapted to this setup. CI on `master` is unaffected.

## Common tasks

- **Logs:**
  ```sh
  ssh -i ~/.ssh/workspaceradar-lightsail ubuntu@203.0.113.10 'cd /opt/workspaceradar && docker compose logs app --tail 200'
  ```
- **Add the Google OAuth client:**
  1. Update the values in Secrets Manager, so the off-instance copy stays current.
  2. Edit `GOOGLE_CLIENT_ID` and `GOOGLE_CLIENT_SECRET` in `/opt/workspaceradar/.env`.
  3. Run `docker compose up -d app`.
- **Contact form:**
  1. Verify the domain in SES (`infra/aws/README.md`, "Contact form", step 1).
  2. Set `CONTACT_ENABLED=true` and `CONTACT_FORWARD_TO=<mailbox>` in `.env`.
  3. The instance needs AWS credentials to call SES. Give it an IAM user limited to
     `ses:SendEmail` on the domain, with keys in `.env` as `AWS_ACCESS_KEY_ID` /
     `AWS_SECRET_ACCESS_KEY` (Lightsail instances have no IAM role). **Not set up yet.**
- **Restore:**
  1. Create a new instance from a snapshot, and a new disk from the disk snapshot.
  2. Attach the disk, move the static IP, then `docker compose up -d`.
  3. Deleted tenants inside the restored data must be deleted again (privacy policy §5).

## Set-up notes (how it was built, 2026-10-05)

1. Create the instance with `user-data.sh` as its launch script.
   **Gotcha:** Lightsail prepends its own lines to a launch script, so it runs under `sh` and
   `set -o pipefail` fails. It was run by hand instead:
   `ssh … 'sudo bash -s' < user-data.sh`.
2. `init-env.sh` writes `.env` from Secrets Manager. The database password is generated on the
   instance.
3. `deploy.sh`.
4. Switch DNS.
5. Caddy gets its certificates once DNS points at the instance. A `docker compose restart caddy`
   retries at once.
6. Attach the 8 GB disk, format it, move `/opt/workspaceradar` onto it (fstab, by UUID, `nofail`),
   and delete the system-disk copies.
