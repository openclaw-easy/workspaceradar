# Data inventory: what this product stores, where, for how long, and why

This is the **factual input for a privacy policy**, derived from the code and the schema. It is
**not** a privacy policy. A privacy policy also needs the operating entity, a contact address,
a legal basis for each purpose and governing law. Those are business and legal decisions, and
none of them is made here.

Every row below points at the code or migration that makes it true. If you change one of those
files, this document is out of date until you update it. A privacy policy built on a stale
inventory makes claims that are no longer true, which is Rule 9 applied to legal text.

*Derived 2026-09-24 from `backend/src/main/resources/db/migration/` and the classes named below. Updated 2026-09-26 for the growth features (migrations V2–V4), which were merged into `master` on 2026-09-27; a `growth-features` mention below is now on `master`. The privacy policy, terms, support and DPA drafts built from this inventory are in `docs/legal/`. Updated 2026-09-30 for the admin-declared billing currency (`3e4238a`) and the AWS stack in `infra/aws/template.yaml` (§2.1, §3, §4). Updated 2026-10-02 after the pre-launch audit: `fields=`-restricted raw responses, `scan_job`, scan-failure logging, `logServerErrorDetail=false`, the change-email recipient cleared on reconnect, the database's network placement and the final-snapshot runbook.*

---

## 1. What we ask Google for

Requested in `auth/OAuthScopes.kt`. None is a restricted *content* scope (Gmail, Drive,
Calendar), which `ArchitectureTest` enforces at build time. The original six are sensitive-tier.
**`admin.reports.audit.readonly` (added with the growth features) is very likely sensitive, but
this is not confirmed.** Google's list of restricted scopes, checked 2026-09-27
(support.google.com/cloud/answer/13464325), contains no `admin.*` scope. The GCP console's scope
picker is the final word, so check it there before launch.

| Scope | What it lets us read | Read-only? |
|---|---|---|
| `admin.directory.user.readonly` | The user list, restricted with `fields=` to id, primary email, suspended, archived, org unit path, creation time and last sign-in time; no names, phones, addresses or other profile fields | **Yes** |
| `admin.reports.usage.readonly` | Per-user usage reports: when each app was last used; and, for the Security screen, account facts (2-step verification, admin role count, third-party app count, password strength and length compliance, less secure app access) | **Yes** |
| `admin.reports.audit.readonly` | The Gemini-in-Workspace-apps activity log: **when** each person used Gemini (event count, latest time). Never prompts or content, and the call is restricted with `fields=` so no IP address is returned or stored. The scope is requested from **every** domain at consent (`OAuthScopes.SENSITIVE`, optional to grant); the log is only **read** in a scan when someone holds a Gemini add-on. | **Yes** |
| `apps.licensing` | Which licence (SKU) each user holds | **No. Google offers no read-only licensing scope.** Documented by Google as "read/write". |
| `openid`, `email`, `profile` | The signing-in admin's identity | n/a |

**About `apps.licensing`.** The permission Google shows is "view and manage", but the product
never uses the manage half. `google/HttpGoogleWorkspaceClient.kt` only issues `GET` requests, and
`ArchitectureTest` ("no source performs a mutating HTTP call to a Google host") fails the build
if any source file pairs a mutating HTTP call with a Google host. The Connect screen says this
before the admin reaches Google's consent screen.

**Never requested:** the contents of Gmail, Drive, Calendar or any other user content.

---

## 2. What we store

Postgres. Every tenant-scoped table cascades on `tenant` deletion (`on delete cascade`).

| Table | Personal data in it | Why |
|---|---|---|
| `tenant` | Google customer id, primary domain; the admin's declared plan and renewal date; the admin's declared **billing currency** (`EUR`, `USD` or `GBP`; `EUR` until changed, `PUT /api/v1/tenant/currency`, since 2026-09-30); whether weekly monitoring is on (`growth-features`) | Identify the connected Workspace domain |
| `oauth_credential` | **Signing-in admin's email**; **refresh token, encrypted at rest (AES-GCM, `auth/TokenCipher.kt`; bound to its tenant as associated data, with a key id so the key can be rotated)**; granted scopes | Scan the domain again without a new sign-in, including the **weekly monitoring rescan** (on by default; the admin turns it off on the History screen, `tenant.monitoring_enabled`) |
| `seat` | **Every user's** Google id, **email**, org unit, suspended/archived flags, account creation time, **last sign-in time** | The roster being judged |
| `seat_licence` | Which SKU each user held, per scan | Price each seat |
| `seat_activity` | Per user, per sampled date, per signal: **when they last used that app** | The dormancy evidence (Rule 2) |
| `dormancy_verdict` | Per user: the verdict, days inactive, and the signal that decided it | The result |
| `savings_line` | Per dormant user: the cost of their licence | The savings figure |
| `scan_job` | None. Per scan: status, trigger, threshold, timestamps, sampled and fetched dates, seat and unpriced counts, committed spend; on failure `error_code` and `error_detail`, which holds only an exception class name and error code, never a message | The scan itself; every per-scan table hangs off it |
| `scan_evidence` | **Raw Google API responses**. Each call asks Google for only what it uses: users (`fields=` id, primary email, suspended, archived, org unit path, creation time, last sign-in time), usage reports (`parameters=` the activity and account-security values used; each entry also names the user's email and Google profile id), licence assignments (user email, product, SKU) and Gemini activity (`fields=` restricted, no IP address). So it holds the personal data in `seat`, `seat_licence`, `seat_activity`, `seat_hygiene` and `ai_seat` for every user in them, and nothing broader | Rule 9: a figure traceable to the responses that produced it |
| `ai_scan` | None. Whether the AI add-on listing and activity log were read, and the window | Show "could not check" as unknown, never as "none" |
| `ai_seat` | Per Gemini add-on holder (keyed to `seat`): the add-on SKU, the verdict, **Gemini event count and last-used time**, when our scans first saw them hold the add-on, and the add-on's monthly price with its currency and provenance (repriced in the new currency when the admin changes it) | The AI seat view. Only counts and a timestamp are kept from the activity log; the per-event records are not stored outside `scan_evidence` |
| `edition_scan` | None. Domain-level totals only: pooled storage used and available, its report date, and whether Vault was used in 180 days | The edition check (feature 15); the recommendation is computed at read time |
| `forwarding_scan` | None. Whether the sign-in audit log was read for forwarding, why not, and the window | Show "could not check" as unknown, never as "nobody forwards" |
| `mail_forwarding` | Per user who turned on forwarding to an outside address: **their email, the outside domain** (never the address) and when | The Security screen's forwarding warning (feature 14). Deleted with its scan. The raw response in `scan_evidence` has the address's local part blanked before it is stored |
| `hygiene_scan` | None. Whether the account report was read, and its date | Show "could not check" as unknown |
| `seat_hygiene` | Per user: **2-step verification status, admin role count, third-party app count, Google's password strength and length labels, less secure app access**, and whether the account was suspended or archived at the scan | The Security screen. Never a password, only Google's label about it |
| `tenant_sku_price_override` | The price an admin declared, and **who declared it (their email)** | Price correction, with attribution. Always in the tenant's currency: changing the billing currency **deletes every override in another currency**, attribution included (`SavingsRecomputeService.changeCurrency`, `SkuPriceRepository.deleteOverridesNotIn`) |
| `tenant_sku_commitment` | None. Per SKU: how many seats the admin says they pay for, and when they said so (no admin email) | Paid but unassigned seats (feature 13). Deleted with the tenant |
| `sku_price` | None. Public list prices only. | Estimated pricing |
| `scan_brief` | None. Aggregate facts and wording for the dashboard brief; deleted with its scan | The AI-or-template weekly summary (`docs/superpowers/specs/2026-09-27-ai-insights-phase1-design.md`) |
| `brief_ai_attempt` | Tenant id and timestamp only; kept 2 days | The per-tenant daily cap on AI generations |
| `tenant.digest_recipient` | **The email of the admin who switched change emails on**, and when (`digest_opted_in_at`). Null unless they did | Where change emails go (`docs/superpowers/specs/2026-09-28-change-digest-email-design.md`). Off by default; cleared by the switch, the email's unsubscribe link, or another admin reconnecting the domain |
| `digest_outbox` | **The recipient's email**, and aggregate counts and money for one scan's change. Never a seat's name or email | The queued change email and whether it was delivered |

The server-side session holds these values (`auth/OAuthController.kt`): a random OAuth `state`
and a PKCE code verifier, held only between the redirect to Google and the callback, which removes
both, to reject forged callbacks and stolen authorization codes; and afterwards the tenant id,
**the signed-in admin's email**, which a price override and the change-email switch are
attributed to, and the sign-in time. The session id is changed at sign-in
(`changeSessionId`), so a cookie planted before consent is worthless afterwards. Sessions live in
the application container's memory, never in the database, so a restart or redeploy ends them
all. A session ends 12 hours after sign-in however active it is (`api/SessionSupport.kt`), or
after Spring Boot's default 30 minutes without a request (no `server.servlet.session.timeout` is
set), and no API request creates one. `POST /api/v1/session/logout` discards the server-side
session and nothing else. Its cookie is `__Host-SESSION`, `HttpOnly`, `Secure` and
`SameSite=Lax` (`application.yml`; Lax because Strict would drop the cookie on the redirect back
from Google and refuse every sign-in). It holds only a random session id, and it has no
`Max-Age`, so the browser drops it when it closes; after logout or expiry it still sits in the
browser until then but points at nothing. It is the **only** cookie the product sets, and it is
strictly necessary.
API responses carry `Cache-Control: no-store`, so no seat list, CSV or PDF is kept in a browser
cache.

A connect we refuse (a partial grant, a personal account, not a super administrator) revokes
the grant Google just issued, and a grant replaced by another admin's is revoked too, so no
authorisation stays behind at Google that we no longer hold.

### 2.1 Where it runs (`infra/lightsail/`, live since 2026-10-05)

Everything is in AWS `eu-west-1` (Ireland), on **one Amazon Lightsail instance**
(`infra/lightsail/README.md`). It replaced the ECS + RDS + load balancer stack on 2026-10-05; that
stack and its database were deleted the same day, final snapshot included.

| Place | What customer data it holds | Protection and lifetime |
|---|---|---|
| Postgres 16 container, data on the attached disk `workspaceradar-data` (`/opt/workspaceradar/data/postgres`) | Everything in §2 | **Encrypted at rest:** Lightsail encrypts attached disks and their snapshots, with keys it manages. The instance's system disk isn't guaranteed to be encrypted, so no customer data or secrets are kept on it. Not reachable from outside: the port isn't published, only the app container connects |
| Daily automatic snapshots (instance and disk) | Everything in §2, as of that day | **7 days:** Lightsail keeps the last 7 daily snapshots and deletes older ones itself. Disk snapshots are encrypted |
| App container memory | Sessions (above), and a scan's data while it runs | Gone on restart or redeploy |
| System journal (container logs) | See below | **30 days** (`MaxRetentionSec=30day`) |
| `/opt/workspaceradar/.env` on the encrypted disk, `chmod 600` | None. The database credentials; `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` and `LR_TOKEN_KEY` (the key that encrypts refresh tokens). A copy of the last three stays in Secrets Manager (`licence-reclamation/app`) | Readable by the instance's admin user only |
| Caddy (TLS) | Passes traffic through; TLS ends here, HTTP redirects to HTTPS | **No access log** (Caddy writes none unless configured). Its error log has IP addresses and request headers filtered out (`Caddyfile`) |
| Docker and containerd data, and the swap file, all on the encrypted disk (`/opt/workspaceradar/{docker,containerd,swapfile}`) | Container configs and specs hold the resolved secrets (`.env` values). Swap can hold any paged-out memory, customer data included | Moved off the system disk on 2026-10-05. A grep of the system disk for `LR_TOKEN_KEY` found nothing. Docker and containerd refuse to start without the disk |

**What the application logs contain** (every `log.*` call in `backend/src/main/kotlin`, checked
2026-09-30): internal tenant ids and scan ids (random UUIDs), counts, Google's HTTP status and
error reason, the missing scope names or OAuth error code on a refused connect, and exception
class names. A failed scan is logged with the exception type and its first stack frame only, no
message (`ScanOrchestrator`). Other failures can still log an exception message and stack trace.
The production database URL sets `logServerErrorDetail=false`, so a Postgres error message does
not carry the row values that caused it. **No call logs an email address, a domain name, a person's name or
any seat data**, and the HTTP client that carries the OAuth secret and refresh token is pinned
below the level that logs bodies (`application.yml`). A failed change email is logged, and
stored in `digest_outbox.last_error`, as the SES error code and HTTP status only, or the
exception's type and where it was thrown; never SES's message or a stack trace, either of which
can name the recipient (closed 2026-10-01, gap 6). The tenant id links a log line to a tenant row
while that row exists; after disconnect it links to nothing.

Lightsail alarms (instance status, CPU credits) and a Route 53 health-check alarm email the
operator's own address. They carry metric values only. The health check requests only
`/actuator/health/liveness`, which returns `{"status":"UP"}` and no data
(`infra/lightsail/README.md`, "Common tasks").

---

## 3. How long we keep it

| Data | Kept for | Where that is enforced |
|---|---|---|
| `scan_evidence` (raw responses) | **30 days**, or until disconnect, whichever is sooner | `scan/RetentionScheduler.kt`, `RETENTION = 30 days` |
| A scan and everything it stored (`seat_licence`, `seat_activity`, `dormancy_verdict`, `savings_line`, `ai_*`, `*hygiene*`) | **12 months.** Each tenant's two latest COMPLETE scans, its newest scan and any scan in flight are kept however old | `RetentionScheduler.pruneExpiredHistory`, `ScanJobRepository.pruneHistory`, `HISTORY_RETENTION = 365 days` |
| `seat` (a person's email, org unit, last sign-in) | Until no kept scan refers to them **and** no scan has seen them for 12 months | `SeatRepository.pruneUnreferenced` |
| Everything else in §2 | **Until the admin disconnects, or 12 months after an admin last opened the app** | `auth/DisconnectService.kt`; `RetentionScheduler.disconnectAbandonedTenants`, `ABANDONED_AFTER = 365 days` |
| `scan_brief` | Deleted with its scan (12 months, or sooner on disconnect) | `V12__scan_brief.sql` foreign key `on delete cascade` to `scan_job` |
| `brief_ai_attempt` | **2 days** | `RetentionScheduler.kt`, `briefs.pruneAttempts(now - 2 days)` |
| `digest_outbox` | **30 days**, or sooner with its scan or on disconnect | `DigestSender.sweep`, `PRUNE_AFTER = 30 days`; `V13__change_digest.sql` foreign key `on delete cascade` to `scan_job` |
| `tenant_sku_price_override` in a currency the tenant no longer uses | Deleted when the admin changes the billing currency | `SavingsRecomputeService.changeCurrency` |
| **Database backups** (any of the above) | **Up to 7 days after it was deleted from the live database** | Lightsail automatic daily snapshots of the instance and the encrypted disk; Lightsail keeps the last 7 |
| Application logs | **30 days** | systemd journal, `MaxRetentionSec=30day` (`infra/lightsail/user-data.sh`) |
| Sessions | 12 hours at most; 30 minutes idle; any restart | `SessionSupport.kt`; Spring Boot default |

**Disconnect** (Settings → *Disconnect this domain…*, `DELETE /api/v1/tenant`, added 2026-09-24)
first revokes our Google grant, then deletes the `tenant` row. Every tenant-scoped table cascades
from it. `DisconnectTest` doesn't rely on the cascade declarations: it asks the database for
every table with a `tenant_id` column and checks each one is empty afterwards. A table added
later without a cascade fails that test.

**Deletion does not reach backups.** A disconnect, an expiry or a pruning deletes rows from the
live database only. The same rows stay in the daily snapshots for **up to 7 days**, and
nothing removes one tenant from a backup. They are overwritten as the backups age out. A restore
from a backup would bring deleted tenants back, so a restore would have to re-run the
deletions. Any erasure promise has to say "within 7 days from backups", not "at once
everywhere". A copy made when moving or shutting down the hosting (a final snapshot, an export such as
`move.dump`) has no automatic expiry. The legal drafts promise it is deleted within 7 days,
which holds only if the operator follows the runbook (`infra/lightsail/README.md`). On
2026-10-05 the ECS stack's final RDS snapshot was deleted the same day.

A failed revoke doesn't stop the deletion. The admin is told to remove the app's access in their
Admin console themselves, because Google didn't confirm it.

**Automatic deletion of abandoned domains (since 2026-09-27).** `tenant.last_admin_seen_at` is set
on every `GET /api/v1/session`, which every app load and sign-in makes. After 90 days without
one, weekly monitoring pauses (`MonitoringScheduler`, `monitoring.idle-pause`) and resumes on
the next visit. After 12 months the domain is disconnected through the same `DisconnectService`
the admin's own button uses. There is no warning beforehand, because no contact address is
collected (Rule 4).

---

## 4. Who it goes to

- **Contact form (`/contact`, `ContactController`, added 2026-10-05).** Name, email address and
  message are **not stored**. They are forwarded at once via Amazon SES (eu-west-1) to the
  operator's mailbox (`contact.forward-to`, a deploy setting), with Reply-To set to the visitor.
  The visitor's IP address is held in memory by `ContactRateLimiter` for at most one hour and is
  never written to the database or the logs. Nothing about the message is logged; a failure is
  logged by type only. Spring's request loggers are pinned at INFO in `application.yml`, so even
  a raised log level can't print form fields (`ContactFormTest` checks at TRACE). **Open:** the
  mailbox is a free Gmail account, which has no Art. 28 DPA (`docs/legal/README.md`).

- **Amazon Web Services, `eu-west-1`: hosting.** The database, the app container, logs and
  secrets (§2.1). This is the one sub-processor that holds everything.
- **Google.** Only the read calls in §1, made with the tenant's own OAuth token. Google is the
  data source, not a recipient of anything we store.
- **Amazon Bedrock, in `eu-west-1`** (AI insights Phase 1). It receives aggregate figures only —
  counts, sums, dates, plan type — only when `AI_ENABLED=true`, and never a name, email, Google id or org unit, which
  `BriefPromptPrivacyTest` enforces at build time. Bedrock doesn't store inputs or outputs by
  default, the account is set to retention mode `none`, and Anthropic, the model's maker, has no
  access. Verified 2026-09-27 against:
  - AWS, [Claude Opus 5 model card](https://docs.aws.amazon.com/bedrock/latest/userguide/model-card-anthropic-claude-opus-5.html)
  - Anthropic, [Claude in Amazon Bedrock](https://platform.claude.com/docs/en/build-with-claude/claude-in-amazon-bedrock)
  - AWS, [Data protection](https://docs.aws.amazon.com/bedrock/latest/userguide/data-protection.html),
    [Data retention](https://docs.aws.amazon.com/bedrock/latest/userguide/data-retention.html) and
    [Abuse detection](https://docs.aws.amazon.com/bedrock/latest/userguide/abuse-detection.html)
    (the storage exceptions for abuse detection name Claude Fable 5 and 5.1, not Opus 5)
- **Amazon SES, in `eu-west-1`** (change emails, only when `DIGEST_ENABLED=true` and only to an
  admin who switched them on). It receives the recipient's address and the email itself:
  counts, amounts, dates and the domain name, never a seat's name or email (`DigestFlowTest`
  checks the sent body). Not used live yet: change emails are off.
- **Neither Bedrock nor SES is reachable from the live instance:** a Lightsail instance has no IAM
  role, and no AWS credentials are on it. Each one needs a scoped access key added to `.env`
  first (`infra/lightsail/README.md`).
- **GitHub: source code and CI, plus one deploy key that can reach everything.**
  - `.github/workflows/ci.yml` builds and tests with fixtures and a throwaway Testcontainers
    Postgres. No customer data is involved.
  - **`deploy.yml` deploys to the live instance over SSH** with the deploy key
    `LIGHTSAIL_SSH_KEY`. That key is a secret of the GitHub `production` environment, which only
    `master` and `v*` tags can use. It logs in as `ubuntu`, who has sudo and Docker, so **whoever
    controls that key, or a workflow run on those refs, could read the database and `.env`**.
    The workflow itself only ships the image, copies the compose file and restarts. It doesn't
    read data or logs, and it doesn't call Google.
  - Its AWS role (OIDC, `bootstrap.yaml`) can only read and set the instance's firewall, to open
    SSH to the runner for the length of a deploy. It cannot read a secret.
  - GitHub is therefore a party with potential access to production. Name it in the access
    section of the DPA (Annex 2) if a lawyer considers it relevant.
- **Nobody else.** Checked, not assumed:
  - The frontend's runtime dependencies are React plus MUI and Emotion (since the MUI
    migration). None of them loads anything from a network: the icons are bundled SVG and the
    fonts are self-hosted.
  - On 2026-09-26 the built bundle was searched for hosts. It contains only `www.w3.org` (SVG
    namespaces), `react.dev` and `mui.com` (links inside error messages), and `schema.org` (the
    JSON-LD `@context`). None of them is fetched.
  - There is no analytics SDK in the browser, and every outbound host in the backend's source is
    a Google host. Since 2026-10-05 one of them is Google Analytics 4's Measurement Protocol
    (`region1.google-analytics.com`, `analytics/Ga4FunnelAnalytics.kt`), off unless configured:
    the server sends funnel step names, a source bucket and an error code, built from an
    allow-list (`analytics/Ga4Payload.kt`) with a fresh random client id per event, and no IP,
    user agent, email, domain, tenant or scan id (`Ga4PayloadTest`).
  - Also since 2026-10-05, the signed-out start page (Connect) loads Google Analytics
    (`gtag.js`, measurement id G-XXXXXXXXXX) **only after the visitor accepts the consent
    banner** (`frontend/src/screens/ConsentBanner.tsx`, `src/lib/analytics.ts`), and only on
    workspaceradar.com in a production build. Google signals and ad personalisation off; cookie
    lifetime 90 days; withdrawal deletes `_ga`/`_ga_*`. Never inside the signed-in app. The CSP
    admits Google's GA4 hosts and no other third party (`SecurityHeadersTest`). (`http://evil.example` appears in `api/Csv.kt`, but only in a comment illustrating a
    CSV-injection payload, not in a request.) The only exports are the
  admin's own CSV downloads (`api/ExportController.kt`, and the renewal plan in
  `api/RenewalPlanController.kt` on `growth-features`).
- **Fonts: self-hosted since 2026-09-25.** IBM Plex is served from the product's own origin
  (`frontend/public/fonts/`, under the SIL Open Font License). Before that, every visitor's
  browser contacted Google's font servers, sending their IP address, before agreeing to
  anything, which EU courts treat as a disclosable transfer. `src/styles/fonts.test.ts` fails if
  any third-party font host is referenced again.

---

## 5. Gaps a privacy policy cannot paper over

1. ~~**No deletion path**~~ **Closed 2026-09-24** by disconnect (§3), and abandoned accounts
   expire on their own since 2026-09-27. Also, a Marketplace
   *uninstall* isn't wired to disconnect; the product isn't Marketplace-installed yet, so there's
   no uninstall event to receive.
2. ~~**Hosting region is decided, not deployed.**~~ **Closed 2026-10-05:** live in AWS
   `eu-west-1` (Ireland) on one Lightsail instance (§2.1). No customer has connected yet.
3. ~~**Third-party font loading**~~ **Closed 2026-09-25:** fonts are self-hosted (§4).
4. ~~**Weekly rescans make "until disconnect" grow**~~ **Closed 2026-09-27:** scans are kept
   12 months (§3). The original note follows.
   - Monitoring is on by default, and each scheduled scan stores a full new set of per-user
     rows: licences, activity per sampled date, verdicts, AI seat facts and account hygiene
     facts. Over a year that is about 52 scans per tenant, all kept until disconnect.
   - The History screen needs consecutive COMPLETE scans, so what can go is a policy choice,
     for example keeping 12 months. Nothing expires today.
   - The privacy policy has to say either "until you disconnect" (true today) or whatever cap is
     chosen. The admin can already stop the growth by turning monitoring off.
5. **Backups outlive deletion by up to 7 days** (§3). Not a bug, but the privacy policy and DPA
   must say it, and there is no per-tenant purge from a backup.
6. ~~**A failed change email can log the recipient's address**~~ **Closed 2026-10-01:**
   `SesMailSender` turns every SES failure into the error code and HTTP status, and
   `DigestSender` logs and stores only that, or an exception's type (§2.1). Tested in
   `SesMailSenderTest` and `DigestFlowTest`.
