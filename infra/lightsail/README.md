# WorkspaceRadar on Lightsail (the live setup since 2026-10-05)

**https://workspaceradar.com** runs on one Amazon Lightsail instance in `eu-west-1` (Ireland).
It replaced the ECS + RDS + load balancer stack (`infra/aws/template.yaml`, ~€45–50 a month) on
2026-10-05, at the owner's request to cut cost. That stack was deleted the same day. Its template
stays in the repo for a move back (below).

## What runs where

| Resource | What | Cost / month |
|---|---|---|
| Instance `workspaceradar-web` | `small_3_0`: 2 GB RAM, 2 vCPU, 60 GB SSD, 3 TB transfer, Ubuntu 24.04, eu-west-1a | $12 |
| Static IP `workspaceradar-ip` | `203.0.113.10`; both domains' A records point here | free while attached |
| Disk `workspaceradar-data` | 8 GB attached disk, **encrypted at rest**, mounted at `/opt/workspaceradar` | ~$0.80 |
| Automatic snapshots | Instance and disk, daily at 03:00 UTC; Lightsail keeps the last **7** | ~$0.30–0.80 |
| Route 53 zones | `workspaceradar.com`, `workspace-radar.com` | $1 |
| Domains | Both, $16/year each, auto-renew | ~$2.70 |
| Secrets Manager `licence-reclamation/app` | The off-instance copy of `LR_TOKEN_KEY`, the Google client values, the two GA4 values, the four billing values and, since 2026-10-31, `AGENT_LINK_KEY` and the IAM user `workspaceradar-agent`'s access key (`AWS_ACCESS_KEY_ID` / `AWS_SECRET_ACCESS_KEY`) | $0.40 |

Total: roughly **€15 a month**, domains included.

### Where the data is

**The system disk holds no customer data and no secret.** Lightsail guarantees encryption at rest
only for attached disks, so everything with data in it is on `workspaceradar-data`:
- **`/opt/workspaceradar`** (owner `ubuntu`, mode 750):
  - `data/postgres` (the database, which also holds the signed-in sessions, so a deploy keeps admins signed in);
  - `data/caddy-*` (certificate keys);
  - `.env` (secrets, `chmod 600`);
  - `swapfile` (paged-out memory).
- **`docker/` and `containerd/`**, Docker's `data-root` and containerd's `root`: images, and every
  container's config and spec, which hold the resolved secrets.

This was checked on 2026-10-05: no file under `/var/lib`, `/etc`, `/var/log`, `/home` or `/root`
contains `LR_TOKEN_KEY`.

**Boot order:**
- `containerd` and `docker` start only once the disk is mounted
  (`/etc/systemd/system/{containerd,docker}.service.d/10-data-disk.conf`: `RequiresMountsFor` plus a
  `mountpoint` check).
- Every compose bind refuses to create a missing source (`create_host_path: false`).
- So a missing disk means a stopped site, never an empty database on the system disk.

**The containers** (`docker-compose.yml`):
- **`app`:** the unchanged image; 90 s to stop cleanly; 1100 MB limit.
- **`db`:** Postgres 16, on an internal network only the app joins.
- **`caddy`:** HTTPS from Let's Encrypt, renewed automatically. HTTP → HTTPS, and
  `workspace-radar.com` 301-redirects to `workspaceradar.com`. No access log; IPs and headers are
  filtered out of its error log.

**Logs** go to the system journal, kept **30 days**: `MaxRetentionSec=30day` with daily files
(`MaxFileSec=1day`). The application logs contain no personal data by design.

### Who can get in

- **Firewall:**
  - 80 and 443 are open to everyone.
  - **22 (SSH) is open only to the owner's address**, 198.51.100.77 on 2026-10-05, also kept in
    the GitHub variable `LIGHTSAIL_SSH_OWNER_CIDRS`.
  - The Deploy workflow adds its runner's address for the length of a deploy and removes it at the
    end, even on failure. It also removes any leftover address first.
  - If the owner's address changes: update both the variable and the rule
    (`SSH_KEEP_CIDRS=<new>/32 ./ssh-access.sh prune`, then `./ssh-access.sh open <new>`). Run that
    from the Lightsail console's browser SSH, or open 22 in the console first.
- **SSH:** keys only, no root login, no forwarding (`/etc/ssh/sshd_config.d/60-workspaceradar.conf`).
  `~ubuntu/.ssh/authorized_keys` holds exactly two keys:
  - the owner's (`~/.ssh/workspaceradar-lightsail` on the owner's Mac, key pair `workspaceradar`);
  - **the GitHub deploy key** (`github-actions-deploy@workspaceradar`), stored only as the secret
    `LIGHTSAIL_SSH_KEY` in the GitHub **`production` environment**, which only `master` and `v*`
    tags can use.

  Either key is effectively root on the box (`ubuntu` has sudo and Docker), so it can read the
  database and `.env`.
- **Updates:** Ubuntu security updates and Docker CE install themselves (unattended-upgrades),
  rebooting at 04:30 UTC when one needs it. That's safe because of the boot order above.

## Deploying a new version

**Normally: push a `v*` tag** (e.g. `git tag v0.2.0 && git push origin v0.2.0`), or run
*Actions → Deploy → Run workflow* on `master`. Running it on an older tag is the rollback.

**Rolling back past V47 (scheduled actions, 2026-11-21):** stop the app and run `rollback-past-v47.sql` first, or the older
build releases every waiting scheduled approval within a minute. The steps, and why `deploy.sh`'s automatic rollback is only
safe on that release's first deploy, are in `docs/superpowers/specs/2026-11-21-scheduled-actions-design.md`, "Rolling back past
this release".

**Rolling back past V48 to V54 (2026-11-21 and 22).** For each feature below, turning its flag off (and emptying its preview
list) is the first rollback and needs no SQL. Only to start a build older than the feature's migration, once the feature was ever on,
stop the app and run its file first, newest first if several, each with `psql -v ON_ERROR_STOP=1 -1` (one transaction, safe to run
again). `deploy.sh` prints the same list after an automatic rollback (final review N-4).

| Older than | Feature (flag) | Run first | Why the older build needs it |
|---|---|---|---|
| V54 | Data transfers (`DATA_TRANSFER_ENABLED`) | `rollback-data-transfer.sql` | it cannot read a `TRANSFER_DATA` proposal or action, the `TRANSFER_UNFINISHED` hold or a `DATA_TRANSFER` grant mark; each transfer's record is kept first in `rollback_data_transfer_evidence` |
| V53 | Phones and tablets (`MOBILE_DEVICES_ENABLED`) | `rollback-mobile-devices.sql` | it cannot read the two device finding kinds or a `DEVICES_READ` grant mark |
| V52 | Groups audit (`GROUPS_AUDIT_ENABLED`) | `rollback-groups-audit.sql` | it cannot read the three groups finding kinds or a `GROUPS_READ` grant mark |
| V51 | Google's alerts (`ALERT_CENTER_ENABLED`) | `rollback-alert-center.sql` | it cannot read a briefing with an `ALERT_CENTER` lead or an `ALERT_CENTER` grant mark |
| V50 | Daily admin-log read (`ADMIN_LOG_POLL_ENABLED`), once a same-day alert was switched on | `rollback-admin-log-poll.sql` | it cannot read the `ADMIN_ALERT` routine and its messages |
| V48 | Drive sharing (`DRIVE_SHARING_ENABLED`) | `rollback-drive-sharing.sql` | it cannot read the `DRIVE_FILES_PUBLIC` kind or a `DRIVE_SHARING` briefing lead |

A grant mark is the session's record of a permission screen that never came back; deleting it only drops that unfinished grant.

The workflow (`.github/workflows/deploy.yml`):
1. runs CI;
2. gets AWS credentials through OIDC (no stored keys);
3. opens SSH to its runner;
4. runs `deploy.sh` with the pinned host key (`LIGHTSAIL_KNOWN_HOSTS`);
5. smoke-tests `https://workspaceradar.com`;
6. closes SSH.

**By hand** (fallback): `LIGHTSAIL_HOST=203.0.113.10 ./infra/lightsail/deploy.sh`

`deploy.sh` does the following:
1. builds the committed tree for `linux/amd64`, and ships it over SSH (`docker save | docker load`);
2. copies `docker-compose.yml` and the `Caddyfile`;
3. **pulls newer Postgres and Caddy images**. If that fails, the deploy stops here: nothing restarted,
   and `.env` still names the running image (the new compose file and Caddyfile are already copied,
   and take effect on the next `up` or reload);
4. names the new image in `.env`, restarts, and waits up to 5 minutes for the health check. **If the
   restart fails or the new release isn't healthy, the previous image is put back**, without a pull,
   so a throttled registry can't block the way back;
5. once healthy, reloads Caddy so a changed `Caddyfile` takes effect (`up` alone doesn't: it's a
   bind mount). An invalid one is refused, the running config keeps serving, and the deploy fails.

It keeps the 3 newest app images, and refuses uncommitted changes (`ALLOW_DIRTY=1` overrides).
Each deploy means about a minute of 502s while the app starts.

## Common tasks

- **Logs:**
  ```sh
  ssh -i ~/.ssh/workspaceradar-lightsail ubuntu@203.0.113.10 'cd /opt/workspaceradar && docker compose logs app --tail 200'
  ```
- **Add the Google OAuth client:**
  1. Put `GOOGLE_CLIENT_ID` and `GOOGLE_CLIENT_SECRET` into the Secrets Manager secret
     `licence-reclamation/app`.
  2. Run `LIGHTSAIL_HOST=203.0.113.10 ./sync-google-client.sh`. It copies them into `.env` without
     printing them, and restarts the app.
  3. Run `./check-secret-sync.sh`.
- **Funnel analytics (GA4, server-side):**
  1. Put `GA4_MEASUREMENT_ID` (`G-…`) and `GA4_API_SECRET` (GA4 → Admin → Data streams → the web
     stream → Measurement Protocol API secrets) into the Secrets Manager secret `licence-reclamation/app`.
  2. Run `LIGHTSAIL_HOST=203.0.113.10 ./sync-analytics.sh`. Without both values the app sends nothing.
- **Billing (Stripe):** see `README.md`, "Deploying billing". To set or replace the live key and
  webhook secret, run `./set-stripe-live.sh` (hidden prompts; checks the key before storing it). In
  short: `put-secret.sh NAME` puts
  one value into Secrets Manager (from stdin, never printed), then `sync-billing.sh` copies
  `STRIPE_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET`, `BILLING_COMP_CUSTOMER_IDS` and
  `BILLING_PREVIEW_CUSTOMER_IDS` into `.env` (whichever Secrets Manager holds; the two Stripe keys
  only as a pair) and restarts the app. `BILLING_CHARGES_FROM=…` and `BILLING_ENABLED=…` in its
  environment set those two switches too, so the charges date can be set before any key exists.
  Then `./check-secret-sync.sh`.
- **Turn on the contact form.** SES and the send-only key are in place since 2026-10-31, so this is
  the whole job. Put the operator's mailbox in `MAILBOX` (a deploy setting, so never written in this
  repository), and run from this machine. It restarts the app, about a minute of 502s:
  ```sh
  MAILBOX='<the mailbox messages go to>'
  ssh -i ~/.ssh/workspaceradar-lightsail ubuntu@203.0.113.10 "cd /opt/workspaceradar && sed -i '/^CONTACT_ENABLED=/d;/^CONTACT_FORWARD_TO=/d' .env && printf 'CONTACT_ENABLED=true\nCONTACT_FORWARD_TO=%s\n' '$MAILBOX' >> .env && docker compose up -d app"
  ```
  Then wait for `https://workspaceradar.com/actuator/health/liveness` to say `UP`, send one message
  through https://workspaceradar.com/contact, and check it reaches the mailbox. A startup failure
  naming `contact.forward-to` means the value has no `@`. To turn it off, run the same line with
  `CONTACT_ENABLED=false`. Then remove "not live" from `docs/legal/README.md` and
  `docs/DATA-INVENTORY.md` §4: the legal pages already describe the form.
- **Contact form, the agent or AI from scratch:** a Lightsail instance has no IAM role.
  1. Create an IAM user limited to `ses:SendEmail` on the verified domain, or the Bedrock action
     for AI. (The account is out of the SES sandbox since 2026-10-31, so the forwarding address
     needs no grant of its own.)
  2. Put its keys in `.env` as `AWS_ACCESS_KEY_ID` / `AWS_SECRET_ACCESS_KEY`. The compose file
     passes them through.
  3. Then set `CONTACT_ENABLED=true` and `CONTACT_FORWARD_TO`, and run `docker compose up -d app`.
     For the agent, follow `README.md`, "Deploying the agent": the compose file passes `AGENT_*`,
     `AI_ENABLED` and `AI_MODEL` through from `.env` (all off by default), and `AGENT_LINK_KEY` goes
     into Secrets Manager with `put-secret.sh` before `sync-agent-key.sh` copies it into `.env`.
  4. Verify the domain in SES first (`infra/aws/README.md`, "Contact form", step 1).

  **The agent: set up 2026-10-31.** `workspaceradar.com` is verified in SES `eu-west-1` and the
  account is out of the sandbox; the IAM user `workspaceradar-agent` holds `ses:SendEmail` on that
  identity only. `LIGHTSAIL_HOST=203.0.113.10 ./turn-on-agent.sh` did steps 1–3 for the agent in
  one run (the link key and the user's access key into Secrets Manager, then `.env`,
  `AGENT_ENABLED=true` and a restart), and `--actions` added `AGENT_ACTIONS_ENABLED=true` the same
  evening. **The contact form and AI are not set up:** `CONTACT_ENABLED` is still false (the script
  does not set it), and the agent user has no Bedrock action.
- **Alerts** (Lightsail, since 2026-10-05): they email the owner's alarm address (the Lightsail
  email contact, which must be verified once) when they fire and again when they clear.
  - `workspaceradar-status-check-failed`: the instance's status check fails for 10 minutes. A
    missing metric counts as failing.
  - `workspaceradar-cpu-credits-low`: CPU burst credits at or below 10% for 15 minutes. With the
    credits gone, the instance is throttled to its baseline and the site becomes very slow.
  - **`workspaceradar-site-down`** (CloudWatch, **us-east-1**, where Route 53 publishes its
    metrics): the Route 53 HTTPS health check `HEALTH_CHECK_ID` calls
    `https://workspaceradar.com/actuator/health/liveness` every 30 s from ~16 locations. It fires
    after 3 minutes of failure and emails via the SNS topic `workspaceradar-uptime`, which has its
    own subscription confirmation. It catches the app or Caddy down while the instance is fine.
    About $1.50–2.75 a month.
  - **Not covered:** certificate expiry as such (Route 53 doesn't validate certificates), though
    Caddy renews automatically and a broken certificate usually also fails the request.
  - **First-day note (2026-10-05):** the CPU-credit alarm fired on day one. A new instance starts
    with almost no credits, and setting it up used what it earned. The instance was idle (~1%
    CPU) and the credits were climbing about 3% an hour, so it was expected, and it clears by
    itself.
  - Test one with `aws lightsail test-alarm --region eu-west-1 --alarm-name <name> --state ALARM`.

## Restoring

The snapshots are crash-consistent. Postgres recovers from that, because all of its data is on
one volume. A disk made from a snapshot **keeps its filesystem UUID**, so the fstab line still
matches.

1. **Before deleting or rebuilding anything,** copy the latest automatic snapshots to manual ones:
   Lightsail deletes a resource's automatic snapshots along with the resource.
2. **New instance:**
   1. Create it from the instance snapshot.
   2. Run `user-data.sh` on it (`ssh … 'sudo bash -s' < user-data.sh`).
   3. **Re-apply the firewall:** a new instance gets Lightsail's defaults. Allow 80 and 443 to
      everyone, and 22 only from the owner.
   4. Re-enable automatic snapshots.
3. **New disk:**
   1. Create it from the disk snapshot, in **eu-west-1a**.
   2. Attach it, check `lsblk`, then run
      `ssh … 'sudo DEVICE=/dev/nvme1n1 RESTORED=1 bash -s' < setup-data-disk.sh`. Docker starts
      only once the disk is mounted.
   3. Re-enable its automatic snapshots.
4. **Move the static IP** to the new instance.
5. **Update the GitHub variable `LIGHTSAIL_KNOWN_HOSTS`:** a new instance normally gets new host
   keys. Until then the Deploy workflow refuses to connect, which is safe.
6. **Re-run deletions:** tenants deleted after the snapshot was taken come back with the restore,
   and must be deleted again (privacy policy §5).
7. **Delete the copies** within 7 days.

## Set-up notes (how it was built, 2026-10-05)

1. Create the instance, then run `user-data.sh` over SSH. **Gotcha:** as a Lightsail launch script
   it runs under `sh` (Lightsail prepends lines), so `set -o pipefail` fails.
2. Attach the 8 GB disk, then run `setup-data-disk.sh`.
3. `init-env.sh` writes `.env` from Secrets Manager; the database password is generated on the
   instance.
4. Run `deploy.sh`, then switch DNS. Caddy gets its certificates once DNS points at the instance
   (`docker compose restart caddy` retries at once).
5. Other gotchas:
   - Lightsail resource names must be unique across types.
   - Docker 29 stores images and container specs in **containerd** (`/var/lib/containerd`), not
     only in Docker's `data-root`. Both had to move to the encrypted disk.

## Safeguards that keep the move back to ECS easy

- **`infra/aws/tests/hosting_parity_test.py` (runs in CI):**
  - fails if `docker-compose.yml` and the ECS template give the app different settings;
  - fails if either misses one the app needs to start;
  - fails if either drops `logServerErrorDetail=false`.

  When you add a setting to the app, add it to both. Settings deliberately set on only one side
  are listed, with a reason, at the top of the test.
- **`check-secret-sync.sh`** compares `LR_TOKEN_KEY`, the Google client, the two Stripe secrets,
  `AGENT_LINK_KEY` and the `workspaceradar-agent` access key between `.env` and Secrets Manager, by fingerprint only (no value is printed). Every customer's refresh token is
  encrypted with that key, so if the copies drift, the move back makes every customer reconnect.
  **Rule:** change a secret in Secrets Manager first, then in `.env`, then run the check.

## Moving back to ECS/RDS (when paid usage needs it)

**What it gets you:**
- a managed database (point-in-time restore, Multi-AZ if you turn it on);
- a load balancer;
- zero-downtime deploys.

**Not more than one app container.** That needs code changes first:
- a lock on the scheduled sweeps (e.g. ShedLock), so they don't run once per container;
- rate limits (scans, the contact form) counted in the database, not per container.

Until those exist, keep `DesiredCount: 1`.

1. **Check:** run `python3 infra/aws/tests/hosting_parity_test.py` and `./check-secret-sync.sh`.
   Both must pass.
2. **Create the stack next to the live site** (`infra/aws/README.md`, "First deploy").
   - Use **`FargateCapacity=FARGATE`** for paying traffic, not Spot.
   - The bootstrap stack and the ACM certificate for both names
     (`arn:aws:acm:eu-west-1:123456789012:certificate/648e02e0-…`) still exist. **The certificate
     isn't in use, so it won't auto-renew. It expires on 2027-04-21; after that, request a new one.**
   - The bootstrap needs `ExistingOidcProviderArn` (another project owns GitHub's OIDC provider).
   - Pass `DB_SUBNET_IDS` with all three default subnets: RDS has run out of `db.t4g.micro`
     capacity in two zones before.
   - **Don't touch DNS yet.** The stack comes up with an empty database (Flyway creates the schema).
3. **Let the instance reach RDS.**
   - `aws lightsail peer-vpc --region eu-west-1` peers Lightsail's network (172.26.0.0/16) with
     the default VPC.
   - Add a **temporary** inbound rule on the database's security group: TCP 5432 from 172.26.0.0/16.
4. **Maintenance window, 15–30 minutes:**
   1. Scale the ECS service to 0, so nothing writes to RDS.
   2. Stop the app on the instance: `docker compose stop app`.
   3. Dump: `docker compose exec -T db pg_dump -U "$DB_USER" -Fc licencereclaim > /opt/workspaceradar/move.dump`.
      The dump stays on the encrypted disk.
   4. Restore into RDS with a throwaway Postgres container on the instance. Use the RDS endpoint,
      and the master user and password from the stack's `DatabaseSecret`:
      `pg_restore --clean --if-exists --no-owner -h <endpoint> -U <user> -d licencereclaim move.dump`.
   5. Compare row counts of `tenant`, `seat` and `scan_job` on both sides.
   6. **Delete `move.dump`.** It contains everything.
5. **Switch.**
   1. Scale the ECS service back to 1 and wait for it to be healthy.
   2. Point both domains' A records back at the load balancer: Route 53 alias, as on 2026-10-05.
   3. Check `https://workspaceradar.com/actuator/health/liveness`, and sign in once.
6. **Clean up:**
   - Remove the temporary security-group rule.
   - `aws lightsail unpeer-vpc`.
   - Point the GitHub Deploy workflow back at the ECS stack. Its ECS version is
     `git show 18e1245:.github/workflows/deploy.yml`; it also needs the `production` environment
     added, or the OIDC trust's ref subjects.
   - Keep the instance **stopped** for a few days as a fallback, then delete the instance, the
     disk, the static IP and **their snapshots**. Every copy of customer data must be gone within
     7 days (privacy policy §5).

## Search engines

- Google reads `/sitemap.xml` (generated by `SitemapController` from each page's own date) through
  Search Console; `robots.txt` names it.
- Bing, Yandex, Naver and Seznam share IndexNow: `deploy.sh` posts every sitemap URL to
  `api.indexnow.org` after a healthy deploy, keyed by `frontend/public/indexnow-key.txt`, which the
  site serves at `/indexnow-key.txt`. The key is not a secret (it only lets someone submit our own
  URLs); rotate it by writing a new one to that file. `LIGHTSAIL_SITE` (default `workspaceradar.com`)
  is the public host name the ping uses.
