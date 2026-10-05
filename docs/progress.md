# Progress log

A dated record of what was done each day and why. For **where things stand now**, read
[`STATUS.md`](STATUS.md) §0; that file is kept current, this one is history.

---

## 2026-10-05 (night): five money and security features, in batches, all deployed

Owner's goal: finish all chosen features in batches, each with tests and its own commit, then run
every automated test and verify. Done in this order (each also on the dashboard and/or the PDF):
1. **Savings banked** (`66547dd`): released licences as money saved, by plan.
2. **Paid but unassigned seats** (`a4344e7`): seats on the invoice minus seats assigned (V15).
3. **Mail forwarded outside the domain** (`53797a1`): login audit log, domain only kept (V16).
4. **Wrong edition for the whole domain** (`0204478`): pooled storage + Vault vs cheaper editions (V17).
5. **Shared role mailboxes on paid seats** (`245de51`): from stored scan data, no new Google call.
Plus the UI polish (`e9e197c`, `713f6fc`). Privacy policy, DPA, data inventory and the OAuth
verification text were updated with each new read.

**Final verification (2026-10-05):** clean backend build 862 tests / 0 failed; frontend 479 tests,
build and lint clean (3 old warnings in untouched files); infra tests (hosting parity, deploy
policy, release, SSH access) pass; CI green on GitHub for every batch; all six screens driven in a
browser against a mock API with no errors; deployed (`7a89e52`), migrations V15–V17 applied on
production, public pages 200, new endpoints 401 without a session, legal pages final. Not verified
live: the new scan stages against real Google data -- the owner's domain has no usage data yet
(rescan due 8–9 Oct).

## 2026-10-05 (late): billing decisions so far (parked until the feature set is settled)

Brainstormed with the owner; **no spec, no code yet**. The owner paused it to add features first,
since the price should follow what the product offers. Decided so far:
- **Stripe Managed Payments** (Stripe is merchant of record: VAT, invoices, receipts, disputes;
  ~3.5% on top of card fees; Germany supported; tax code `txcd_10103001` SaaS business use).
  Customers manage subscriptions on link.com; statements read `LINK.COM* WORKSPACERADAR`.
  Owner to do: enable Managed Payments and accept its terms in the Dashboard.
- **A new, separate Stripe account for WorkspaceRadar** (the CLI is logged into the owner's
  "Openclaw Easy" account; don't use it).
- **Two size tiers, same features:** Small ≤25 licensed users €5/month (€50/year); Business 26+
  €15/month (€150/year). Tier chosen by the server from the scan's licensed-user count; a domain
  that grows keeps its price until renewal. Owner: "do not over-charge, we want more payers"; the
  numbers may change once more features exist.
- **Free vs paid:** free = one full scan (number + seat list) every 30 days; paid = scan any time,
  weekly rescans, history, AI seats, exports.
- **Integration approach (recommended, not yet approved):** server-created Checkout Session
  (`managed_payments[enabled]=true`, `client_reference_id` = tenant) + webhooks into one
  subscription record per tenant.
- Terms §4 and the privacy policy need updating (with the 30 days' notice the terms promise)
  before charging.

## 2026-10-05 (evening, last): the first live Google connect

The owner connected `admin@workspaceradar.com`. The first attempt, with a personal Gmail, was
refused as designed ("not a Google Workspace account"). Then, against real Google APIs for the
first time:
- tenant and OAuth credential stored;
- `users.list`, `licenseAssignments.listForProduct` and `userUsageReport.get` all answered, and
  each response was recorded as evidence (2 + 2 + 12 rows over two scans);
- 1 seat, holding Business Starter (`1010020027`).

Both scans then **failed correctly** with `NoUsageDataException` ("no usage data between
2026-09-28 and 2026-10-03"): the domain was created that day, and Reports lags 2–4 days. The
dashboard said so instead of guessing (Rule 2). **Next:** rescan around 2026-10-09, when the
2026-10-05 report should exist; then the demo video. Optional: one or two unused trial users, so
the demo shows a dormant seat with a figure (remove them before billing on 19 Oct).

## 2026-10-05 (night, later): legal pages final, branding verified, Google Workspace on the domain

- **Legal pages final** (`9fe5f35`): every placeholder filled with the owner's answers (AI summary
  and change emails off; German law, Erlangen) and conservative defaults, each listed in
  `docs/legal/README.md` for a lawyer. `LegalPagesApiTest` now fails if a page turns draft again.
- **OAuth branding verified and published** by Google the same evening. Data-access verification
  material: `docs/OAUTH-VERIFICATION.md`.
- **Google Workspace Business Starter** on `workspaceradar.com`. The owner signed up (account,
  password and payment are the owner's). Flexible plan, 14-day trial; billing from
  **19 Oct 2026** at €8.10/user/month. A calendar reminder on 16 Oct covers the keep-or-cancel
  decision. The owner read Google's **flexible EUR Starter price, €8.10**, off the checkout page
  (§9 of CLAUDE.md; Standard and Plus flexible prices still unread).
  - Super admin `admin@workspaceradar.com`; `contact@workspaceradar.com` is a free alias of it.
  - Route 53: a second `google-site-verification` TXT (Workspace) next to the Search Console one;
    MX `1 smtp.google.com`; SPF `v=spf1 include:_spf.google.com ~all`; DKIM
    `google._domainkey` (2048-bit, authenticating); DMARC `v=DMARC1; p=none`. The SES contact
    form will need SES's own DKIM records when it is switched on.
  - Legal pages now show `contact@workspaceradar.com` (`be6eb32`, deployed).
- **Owner still to do:** accept Google's Cloud Data Processing Addendum (Admin console → Account
  settings → Legal and compliance); the first live connect as `admin@workspaceradar.com`; the
  demo video.

## 2026-10-05 (night): Google Cloud project, consent screen and OAuth client

Fixes "Access blocked: Missing required parameter: client_id" on Connect. Done in the owner's
browser, in a new project **`workspaceradar`** (the owner's other project belongs to another tool):
- Enabled Admin SDK, Enterprise License Manager and the Marketplace SDK.
- Auth Platform: External; app name, support email and the three legal links;
  `workspaceradar.com` authorised.
- Search Console Domain property verified by an apex TXT record in Route 53.
- The seven scopes from `OAuthScopes.kt`. Google classes the four admin scopes as **sensitive**,
  `admin.reports.audit.readonly` included; **nothing is restricted** (Rule 1 holds, no CASA).
- Web client "WorkspaceRadar", redirect `https://workspaceradar.com/oauth2/callback`. The ID
  and secret went from Google's JSON download into Secrets Manager by script (never printed),
  the file was deleted, then `sync-google-client.sh` and `check-secret-sync.sh` (all three keys
  match). `/oauth2/authorize` now 302s to Google with the client ID and all seven scopes.

**Left to the owner:**
- ~~"Publish app"~~ **done by the owner**: In production (unverified, 100-user cap until Google verifies).
- ~~Replace the client secret~~: handled by the owner. The
  client also holds a second, unused secret, which can
  be deleted.
- Verification (demo video, scope justifications) and the first live connect need a Workspace
  super admin.

## 2026-10-05 (late): Lightsail migration review, and the Deploy workflow on Lightsail

The owner asked for a thorough check that the Lightsail move missed nothing. Three read-only
reviewers covered the app against its new host, the server and operations, and the docs, CI and
the AWS account. Every finding was checked in the code or on the server before it was fixed.

**Data safety: found and fixed**
- **Boot race.** `docker.service` didn't wait for the encrypted disk (`nofail`, no ordering).
  After a slow or failed mount, Postgres would have created a new empty database on the
  unencrypted system disk, and the site would have run on it.
  - Fixed: systemd drop-ins (`RequiresMountsFor` plus a `mountpoint` check) for `docker` and
    `containerd`.
  - Fixed: compose binds with `create_host_path: false`.
  - **Verified by a real reboot:** the mount came up at 13:34:12 and Docker at 13:34:20, with
    the same data.
- **Secrets on the system disk.** Docker's container configs, and containerd's metadata database
  (Docker 29 stores images and specs in containerd), held the resolved `.env` values.
  - Moved Docker's `data-root`, containerd's `root` and the swap file onto the encrypted disk.
  - A grep of the system disk for `LR_TOKEN_KEY` now finds nothing.
- **No backups yet:** the first automatic snapshot was due that night. Took a manual disk
  snapshot, then deleted it the same day at the owner's request (no real users yet). Backups are
  the automatic daily snapshots only.

**App**
- `stop_grace_period: 90s`. With Docker's 10 s default, a deploy or reboot stranded a running
  scan for about 35 minutes.
- Retention sweeps first run 15 minutes after start, not 24 hours. Before, frequent deploys could
  postpone pruning forever (new `RetentionScheduleTimingTest`).
- Stale ECS comments were reworded.

**Server**
- Postgres is on an internal network only the app joins; Caddy can't reach it.
- Caddy's error log no longer records IP addresses or headers, and the `Via` header is gone.
- Journal rotated daily, so the 30-day retention really applies.
- SSH: no root login and no forwarding.
- Unattended upgrades now cover Docker CE, and reboot at 04:30 UTC when needed (safe after the
  boot fix).
- `setup-data-disk.sh` records all of this for a rebuild.

**Deploy**
- The new Lightsail Deploy workflow was invalid: the `runner` context isn't allowed in job-level
  `env`. `actionlint` now runs in CI.
- The deploy key moved to a GitHub `production` environment (`master` and `v*` only), and was
  rotated, since the earlier repository-wide copy was readable from any branch.
- `ssh-access.sh prune` removes leftover runner addresses. The IP is passed through `env`.
- `deploy.sh` pulls newer Postgres and Caddy images, retries the build, rolls an unhealthy
  release back to the previous image, and keeps 3 images.
- Dependabot watches the compose images.
- **First runs failed twice, then passed:**
  1. AWS refused the OIDC token. This repository uses GitHub's **immutable subject**
     (`repo:OWNER@0000000/workspace-licence-reclamation@0000000000:…`), which the role now
     trusts. The ECS release path could never have authenticated either.
  2. `lightsail:GetInstancePortStates` can't be scoped to an ARN, so it's now granted on `*`.
     The write stays pinned to the instance.
  3. Run 37316697108 passed: OIDC, SSH opened, deploy, smoke test, SSH closed. The firewall was
     left at the owner's address only.

**Docs**
- The Lightsail runbook was rewritten: where the data is, who can get in, deploying, restore
  (the disk UUID survives a snapshot), and costs of about €15 with the domains.
- The DPA no longer claims point-in-time recovery.
- The data inventory names the GitHub deploy key as potential production access, and says no
  alerting exists.
- Release instructions now say "push a `v*` tag".

**Not done (recorded)**
- Alerting: a Lightsail status alarm and an external uptime and certificate check.
- The inactive ECS task definition (free) remains.
- The ACM certificate expires 2027-04-21 unless used.

## 2026-10-05: day summary

- **Name and domain:** the product is **WorkspaceRadar**. `workspaceradar.com` and
  `workspace-radar.com` were registered on Route 53. WorkspaceCost was too narrow;
  WorkspaceLens clashed with Google Lens.
- **Legal:**
  - no phone on the Impressum (owner's wish);
  - a contact form at `/contact` instead, forwarding via SES;
  - the mailbox will be Google Workspace (it has a GDPR DPA);
  - the Impressum names Max Mustermann (sole trader), home address in Erlangen.
- **Live:** https://workspaceradar.com. It was deployed to ECS/RDS first (~€45–50 a month), then
  moved the same day to **one Lightsail instance (~€12–13 a month)** at the owner's request.
  The old stack and its database were deleted, final snapshot included.
- **Safeguards for moving back later:**
  - a settings parity test in CI;
  - a secret-sync check;
  - a step-by-step runbook.
- **Tests:** backend 769, frontend 408. CI is green on `master` (`b39c5fc`).
- **Next:** STATUS §0, "Next, in order".

## 2026-10-05 (late): safeguards for moving back to ECS later

The owner plans to move back to the ECS/RDS stack once paid usage needs it. To keep that easy:
- **`infra/aws/tests/hosting_parity_test.py`** (new CI step): fails if
  `infra/lightsail/docker-compose.yml` and `infra/aws/template.yaml` give the app different
  settings, miss one `application.yml` requires, or drop `logServerErrorDetail=false`. It checks
  that it can fail (a broken copy must be reported). Documented exceptions: the SES access keys,
  on Lightsail only.
- **`infra/lightsail/check-secret-sync.sh`** compares `LR_TOKEN_KEY` and the Google client
  between the instance and Secrets Manager by SHA-256 fingerprint. All three matched on
  2026-10-05.
- **Runbook "Moving back to ECS/RDS"** in `infra/lightsail/README.md`: stack next to the live
  site, Lightsail VPC peering, `pg_dump`/`pg_restore` in a 15–30 minute window, DNS switch, and
  cleanup within 7 days.
  - It states plainly that ECS with one task gives a managed database and zero-downtime deploys,
    not horizontal scale.
  - Scaling out first needs shared sessions, a lock on the scheduled sweeps (e.g. ShedLock) and
    database-backed rate limits.
- CI's `shellcheck` now also covers `infra/lightsail/*.sh`.

## 2026-10-05 (evening): moved to Lightsail for cost; the ECS/RDS stack is deleted

The owner found ~€45–50 a month too expensive and chose **option A**: one Lightsail instance with
the unchanged app. The alternatives were Lambda + Aurora Serverless (1–2 weeks of work) or Lambda
+ DynamoDB (several weeks, rewriting the relational figures logic). The instruction was "delete the
db immediately after migration".

**Built**
- `infra/lightsail/`: `docker-compose.yml` (app + Postgres 16 + Caddy), `Caddyfile`,
  `user-data.sh`, `init-env.sh` (writes `.env` from Secrets Manager, never printed),
  `deploy.sh` (ships the image over SSH), and a README.
- Instance `small_3_0` in eu-west-1a with static IP 203.0.113.10. Firewall: 80 and 443 open,
  22 only from the owner's IP.

**Moved**
- No data migration was needed: Google sign-in had never been configured, so no customer data
  existed.
- DNS A records now point at the static IP. Caddy got Let's Encrypt certificates for both
  names after the switch (the first ACME tries hit the old load balancer).

**Hardening found along the way**
- **Lightsail guarantees encryption at rest only for attached disks**, not the system disk (AWS
  Lightsail FAQ). An 8 GB attached disk now holds `/opt/workspaceradar`: the database, `.env`
  and certificate keys. The system-disk copies were deleted.
- Logs moved from Docker's size-capped files to the **journal with 30-day retention**, which
  matches the privacy policy.
- Daily automatic snapshots of the instance and the disk, kept 7 days.

**Deleted**
- Stack `licence-reclamation`: ECS, ALB and RDS, after turning off deletion protection.
- The RDS final snapshot. RDS removes the remaining automated snapshot itself once the instance
  is gone (it can't be deleted by hand).

**Gotchas**
- Lightsail resource names must be unique across types: a key pair named `workspaceradar`
  blocked an instance of the same name.
- Lightsail prepends lines to a launch script, so it runs under `sh`.

**Docs updated:** DATA-INVENTORY §2.1 and retention, DPA encryption, privacy policy header,
STATUS, CLAUDE.md, and the `infra/aws` README banner (not the live setup).

**Still open**
- Adapt the GitHub Deploy workflow to Lightsail; until then, don't tag `v*`.
- SES credentials for the contact form.
- An uptime alarm (Lightsail).

## 2026-10-05 (later): WorkspaceRadar is live on AWS

The owner said "publish it to aws": public right away, minimal cost, Impressum name filled in
(Max Mustermann), alarms to their Gmail.

**Minimal-cost changes**
- `FargateCapacity` parameter, default `FARGATE_SPOT` (about €6 instead of €18 a month).
- The load balancer in two subnets instead of three (one fewer public IPv4).
- Estimate: **~€45–50 a month**.

**Redirect**
- `RedirectDomainName` adds a 301 listener rule, used for `workspace-radar.com`.

**Steps, in order**
1. The bootstrap stack. The first attempt was refused: GitHub's OIDC provider now exists,
   created by another project on 2026-10-03. Rerun with `ExistingOidcProviderArn`.
2. `gh variable set AWS_DEPLOY_ROLE_ARN`.
3. An ACM certificate for both names, validated by DNS in the two new hosted zones (issued
   within minutes).
4. The app secret, with an `LR_TOKEN_KEY` generated into a `chmod 600` temp file and deleted;
   the Google client values are empty for now.
5. `deploy.sh`. It refused at first because of a leftover agent worktree (`.claude/worktrees/`,
   merged, removed, now in `.gitignore`).
6. The first stack create failed: **RDS had no `db.t4g.micro` gp3 capacity** in eu-west-1a/1c.
   The stack rolled back cleanly. The new `DatabaseSubnetIds` parameter (`DB_SUBNET_IDS`) gives
   the database all three zones while the load balancer stays in two. Rerun: success, image
   `8190277faacb`.
7. Route 53 alias A records for both domains to the load balancer.

**Verified on the public internet**
- `https://workspaceradar.com` returns 200 (title "… — WorkspaceRadar"), and so do
  `/impressum` (name and address shown, still a draft) and `/contact`.
- `/actuator/health/liveness` returns 200.
- HTTP returns a 301 to HTTPS, and `workspace-radar.com/*` returns a 301 to `workspaceradar.com/*`.
- The task runs on `FARGATE_SPOT`.

**Pending on the owner**
- Confirm the SNS alarm email and ICANN's verification email.
- Google OAuth client values in the secret, and the redirect URI in GCP.
- SES and the contact form after Google Workspace.
- The legal placeholders.

## 2026-10-05: the domain is registered, and the product is WorkspaceRadar

- **Contact form at `/contact`** (owner's request: forward to their Gmail). It's the § 5 DDG second
  contact channel, so the Impressum needs no phone.
  - Server-rendered like the legal pages, so it works without JavaScript. Linked from the
    Impressum, the support page and every footer.
  - Each message is forwarded via SES to `contact.forward-to` (a deploy setting, never
    committed), from `contact@<domain>`, with Reply-To set to the visitor. **Nothing is stored.**
  - Spam: a honeypot field, 5 messages per address per hour and 50 per day, in memory. No
    third-party captcha. Cross-site posts are refused, and no session is created.
  - Nothing personal is logged. Spring's request loggers are now pinned at INFO, because at TRACE
    they printed form fields; `ContactFormTest` caught it.
  - The mail code moved from `digest` to a shared `mail` package (`MailConfig`; ArchitectureTest
    now guards `mail`). Emails can name their own sender and a Reply-To.
  - Infra: the `ContactForwardTo` parameter (NoEcho). When set, the task role gets
    `ses:SendEmail` on the domain and that address only. Runbook: `infra/aws/README.md`,
    "Contact form". SES is in the sandbox, but the owner's Gmail is already a verified identity
    in eu-west-1, so that's fine for this use.
  - Privacy policy §4/§6, DATA-INVENTORY and the legal README are updated.
  - **Mailbox:** free Gmail has no Art. 28 DPA, so the owner decided (2026-10-05) to move to
    **Google Workspace** on `workspaceradar.com` later. It also gives the project its first real
    Workspace domain for a live connect. Still open: how long messages are kept.
- **No phone number on the Impressum** (owner's request). The empty `{{CONTACT_PHONE}}` line and
  key are gone; no number had ever been filled in. Open item: § 5 DDG wants a second fast contact
  channel besides email, and a contact form satisfies it (CJEU C-298/07). Add one before going
  public, or have a lawyer confirm email alone is acceptable (`docs/legal/README.md`).

- **The name was reconsidered before buying.**
  - "Cost" limits the brand to saving money, while security, AI usage and audit features are
    planned. "Workspace" stays.
  - `workspacelens.com` was rejected because "Lens" is Google Lens. "Workspace" + "Lens" reads
    as a Google product, which Google's Marketplace branding guidelines forbid ("confusingly
    similar marks").
  - **`workspaceradar.com`** was chosen. The full path is in `SEO-KEYWORDS.md`.
- **Registered on Route 53** (account `123456789012`) with the owner's explicit go-ahead:
  `workspaceradar.com` (SUCCESSFUL) and `workspace-radar.com` (operation
  OPERATION_ID…, SUCCESSFUL), to redirect to it. Hosted zones were created automatically. Both
  expire 2027-10-05.
  - 1 year at $16 each, auto-renew on, WHOIS privacy on for all contacts.
  - The registrant details were reused from the owner's earlier domain registration.
  - ICANN's verification email must be clicked within 15 days.
- **Renamed WorkspaceCost → WorkspaceRadar.** `PRODUCT_NAME` (`lib/copy.ts`), `index.html`
  title/JSON-LD, the not-affiliated note, `operator.properties`, the tests and the docs. Frontend
  408 and the backend legal tests are green.
- Still to do: the TMview/USPTO trademark search. Before the first deploy, the certificate and
  redirect URI use `workspaceradar.com`, and the hyphenated domain gets a permanent redirect.

## 2026-10-04: renamed to WorkspaceCost

- **The product is WorkspaceCost** (owner's decision, after the domain).
  - The frontend has one `PRODUCT_NAME` constant (`lib/copy.ts`) for the Connect and app
    headers.
  - `index.html` carries it in the `<title>` and the JSON-LD, and `landing.test.tsx` checks both.
  - The legal pages get it from `PRODUCT_NAME` in `docs/legal/operator.properties`.
- **"Not affiliated with or endorsed by Google. Google Workspace is a trademark of Google LLC."**
  now sits under the legal links on every screen and in the static `index.html`. This is the
  trademark mitigation noted when the domain was chosen.
- **Kept the old working name on purpose:** the repo, `com.licencereclaim` and the AWS stack and
  resource names. No user sees them, and renaming them would only add risk.
- Backend 756, frontend 408, both green.

## 2026-10-04: domain decided, site checked locally, docs swept

- **Domain: `workspacecost.com`** (owner's decision). `.com` only: German search volume is too
  low for a `.de`.
  - It replaced `licensecosts.com` after a check showed the "license costs" volume is mostly
    driver's and business licence searches, and the name says nothing about Google Workspace.
  - "workspace" is the closest word that can legally signal Google Workspace. "Google" and
    "G Suite" are trademarks.
  - Confirmed available on Route 53 and at the registry. **Not registered:** that needs the
    registrant's name, email and phone, and an explicit go-ahead. Run a TMview/USPTO trademark
    search around the purchase.
  - Details: [`SEO-KEYWORDS.md`](SEO-KEYWORDS.md).
- **Local run checked.** `docker compose up -d` plus `./gradlew bootRun` with a generated
  `LR_TOKEN_KEY`. Flyway applied V14. `/`, `/privacy`, `/terms`, `/support`, `/dpa` and
  `/impressum` return 200, each legal page logs its unfilled placeholders, and
  `/api/v1/session` is 401 while signed out. Without Google credentials and a Workspace domain,
  only the public pages can be seen locally.
- **Living docs swept:** STATUS §0 now lists what the owner must do before launch (register the
  domain, fill `operator.properties`, settle the product name, check prices and the scope, do the
  Google Cloud setup). README test counts, CLAUDE.md status and the legal-URL open question are
  also updated.

## 2026-10-03: keyword research for the domain

Search volumes from the owner's Google Ads Keyword Planner (US and Germany, Sept 2025 – Aug
2026), an earlier free-tool pass, and availability checks via Route 53 Domains (read-only) and
the registries. Families ranked: cost > license ≈ SaaS > spend > seat ≈ unused/wasted.
"license spend" has no measurable volume, so `licensespend.com` dropped from first place;
`licensecosts.com` fits the data best. Nothing was registered. Details and the content plan are in
[`SEO-KEYWORDS.md`](SEO-KEYWORDS.md).

## 2026-10-03: Impressum, and a flaky test fixed

- **Impressum** at `/impressum` (German, § 5 DDG), for a sole trader.
  - Operator details now live once in `docs/legal/operator.properties` and fill `{{KEY}}`
    placeholders on every legal page.
  - The address is filled in (the home address in Erlangen for now; switching to a business
    address is a one-line edit). Name, contact emails and phone are still empty, so the
    Impressum, privacy policy, terms and DPA stay drafts (banner + `noindex`) until they are
    filled.
  - The Impressum is linked from every legal page, the Connect screen, the signed-in app and
    the static `index.html`.
  - The privacy policy and terms no longer ask for a company register number. A GmbH/UG later
    needs those again, plus the company name and managing director on the Impressum.
  - Address options were researched: Postflex SMART (c/o address, about €214 a year with VAT)
    against a Clevver Registered Office (no c/o, can be a registered seat, about €856 a year with
    VAT). The decision was home address now, business address maybe later.
- **Flaky test fixed:** `ScanOrchestratorTest`'s shutdown test, which failed CI run
  37072354694. Its own thread pool didn't wait on shutdown, so the released "stuck" scan kept
  inserting rows after the test returned, and `PostgresTestBase.truncateAll` deadlocked against
  it. The pool now waits for its tasks. Five consecutive runs were clean.
- Backend **755**, frontend **406**, both green.

## 2026-10-02/03: second pre-launch audit, and its fixes

Six read-only reviewers covered:
- security;
- the AWS deploy against the real account;
- Google API correctness against Google's docs;
- figures and product rules;
- privacy and legal consistency;
- the frontend first-run experience.

Each finding was checked in the code before it was fixed. Five fixers then worked in parallel,
each in its own git worktree, and their branches were merged into `master`.

**Blockers found and fixed**
- **Every real connect would have been refused** (`3a7924d`). Google's token response names
  `email` and `profile` as `…/auth/userinfo.email` and `…/auth/userinfo.profile`, and the
  granted-scope check compared literally, so every grant looked partial. The test fixture echoed
  the request back, which hid it. Granted scopes are now normalised, and the fixture answers the
  way Google does.
- **The seeded prices are annual-commitment rates** (`04576bf`). On 2026-10-02,
  workspace.google.com/intl/en_ie/pricing.html showed 6.80 / 13.60 / 21.10 EUR with the
  "Annual" toggle on. The code, provenance and copy called them flexible rates.
  - Provenance, the CSV, the PDF, the digest, the renewal plan and the dashboard legend now say
    "annual-commitment list price".
  - A Flexible tenant is told the real amounts are likely higher. No flexible price was
    invented.
  - V14 is a data-only migration that relabels already-seeded rows.
  - Flexible EUR rates still need a person to read them off the page.
- **Stale spend after repricing** (`24c1dd7`). After a currency or price change, the dashboard
  showed the old spend under the new currency. The scan status is now fetched again after any
  repricing save.
- **Stored raw responses held more personal data than the privacy policy said.** The Directory
  call used `projection=full`, and Gemini activity kept IP addresses. Fixed in `cbebd38`: every
  Directory, licence and Gemini read now asks Google for only the fields the parsers read, and
  `GoogleFieldMaskTest` checks that nothing else reaches stored evidence. The usage report has
  no field mask, on purpose: `parameters=` already limits it, and a wrong mask would quietly
  turn real activity into a false dormant verdict.
- **A missing newest usage report could count returning users as dormant and price them.**
  Fixed in `e0dd7a1`. When the snapshot date's report wasn't fetched, a seat with no in-window
  signal is now UNKNOWN (DEGRADED), and UNKNOWN seats are never priced. A missing *older* date
  still gives DORMANT/DEGRADED, as the spec says. This changes a deliberate test, and the test
  now records why.

**Important findings, fixed**
- **Legal drafts** (`b5a89a4`):
  - the Gemini scope wording;
  - which fields the raw responses hold;
  - the controller/processor split for administrator data;
  - logs and database errors;
  - the final-snapshot promise;
  - the AWS transfer safeguards;
  - Art. 28(3)(a) and (g);
  - the customer's duty to inform employees (works council);
  - `KEEP_IF` markers around AI and change emails, which are off at launch;
  - the subnet wording;
  - a DPA link on every legal page.

  New lawyer-check notes are in `docs/legal/README.md`.
- **Frontend** (`24c1dd7`):
  - AUTH_FAILED offers "Connect Google Workspace", and an abandoned or timed-out scan offers
    "Start a new scan";
  - a 429 says when to try again;
  - the Connect error banners pass contrast;
  - a Meet/Calendar caveat sits under "Dormant seats";
  - an unknown SKU id gets its own message.
- **Infra** (`95cea55`):
  - database deletion protection is off for the first create and on afterwards, so a failed
    first deploy can be cleaned up;
  - a stuck stack is refused with recovery steps;
  - restore runbook and `DatabaseSnapshotIdentifier`;
  - the final snapshot must be deleted within 7 days;
  - secrets go through a `chmod 600` file, never the command line;
  - dirty trees are refused unless `ALLOW_DIRTY=1`;
  - `MaxRAMPercentage=65`;
  - `logServerErrorDetail=false`;
  - OK actions on two alarms.
- **Google setup:** new [`GOOGLE-SETUP.md`](GOOGLE-SETUP.md) covers:
  - the APIs to enable;
  - the consent screen, which must be set to **"In production" before onboarding anyone**,
    because in Testing, refresh tokens expire after 7 days and the weekly rescan fails;
  - the 7 scopes, listed identically in the Marketplace SDK;
  - verification and the 100-user cap;
  - the first live connect checklist.

- **Backend** (`8ab1269`, `139c39b`, `843bcb6`):
  - the pre-sign-in session lives 10 minutes, not 30, so anonymous `/oauth2/authorize` floods
    can't fill the heap; the normal timeout is restored after sign-in;
  - a provisioning failure in the OAuth callback redirects to `connect_error=failed` instead
    of a bare 500;
  - another admin connecting clears the old admin's change-email recipient;
  - scan failures store and log only the exception type and first stack frame, never a
    message that could repeat an email. This applies in the orchestrator, AI-seat, hygiene and
    `failJob` paths.

All merged and pushed. After the merge: backend **749**, frontend **406**, both green with the
80% gates. Docker Desktop crashed twice during the work (`dev-environment-gotchas`); a Testcontainers
run that stops making progress means checking `docker info` first.

**CI and deploy, as of 2026-10-03:**
- **No deploy until the owner says so.** Pushing and merging to `master` (and so CI) is fine.
- The CI runs for `d7d205a` and `8188604` (the final audit commit) were cancelled, so
  `8188604` has **no CI result on GitHub**. Locally, the backend passes all 749 tests. The
  frontend passed all 406 before the backend merge, which touched no frontend file.
- The last green CI run on `master` is for the first audit push, `d7ef5b3`.
- One CI failure is on a Dependabot branch, not `master`: "Bump the backend-minor-and-patch group
  (10 updates)". `AnthropicBriefModelClientTest` "with ai disabled, or unset, there is no
  BriefWriter bean at all" fails there (`AnthropicBriefModelClientTest.kt:116`), so that bump
  group is not safe to merge as it stands.
- CI on `master` must be green before the first deploy.

**Checked and found sound**
- tenant isolation on every endpoint and query;
- super-admin-only connect;
- PKCE and state;
- cookie flags and same-origin writes;
- SQL, HTML, CSV and PDF escaping;
- no mutating Google call (Rule 8);
- integer money math;
- no currency conversion;
- dormancy never decided by last-login alone;
- the frontend/backend contract;
- the AWS account's quotas, VPC, RDS version and absence of name collisions;
- the IAM fence;
- the TLS policy.

**Open, needs a decision or a live check (not fixed)**
- **`accounts:last_login_time` vs `timestamp_last_login`.** Google's reference lists only the
  latter, while the usage guide and GAM use the former. One bad name fails every scan with a
  400. Test it first on the trial domain (GOOGLE-SETUP checklist (b)).
- **SSO-only users** (Okta/Entra) have no login signal and may look dormant. Adding
  `accounts:last_sso_time` waits on that same live check.
- **Every tenant defaults to EUR.** A US tenant that never opens Settings sees EUR list
  prices. Prompting for the billing currency is a product decision.
- **Unpriced (Enterprise/Frontline) admins** must type SKU ids by hand. **A failed rescan hides
  the last good result.** Both are larger frontend changes, deferred.
- **Spring Boot 3.3.5 is out of OSS support.** Moving to 3.5.x is recommended, but not on
  launch weekend.
- **Archived User (101034) and Voice (101033) licences are not read.**
- **The `profile` scope is unused** and could be dropped.

## 2026-10-02: the app serves its legal pages

Google requires a privacy policy, terms and support URL before it verifies the OAuth consent
screen or accepts a Marketplace listing, and its verification checks that the homepage links
the privacy policy. Until today the drafts existed only in `docs/legal/`.

- **Backend:** `LegalController` serves `/privacy`, `/terms`, `/support` and `/dpa`, rendered
  once at startup from `docs/legal/*.md` (commonmark 0.30 with GFM tables). `processResources`
  copies the files into the jar, and the Dockerfile copies `docs/legal` into the build and checks
  the jar has them.
  - Raw HTML is escaped and link URLs are sanitised.
  - The authoring comment is stripped.
  - A file without a `# Title` stops startup.
  - While any `{{PLACEHOLDER}}` is left, a page carries a "Draft, not yet in force" banner and
    `noindex`, and the app logs each unfilled placeholder at startup.
- **Frontend:** a `Legal` nav (Privacy policy, Terms of service, Support) on the Connect screen
  and under every signed-in view. `frontend/index.html` has the same links for crawlers and
  no-JS visitors, and `landing.test.tsx` fails if the two differ.
- **Docs:** the URL placeholders in the drafts are filled in (`/privacy`, `/terms`, `/dpa`).
- **Verified:** I rebuilt the image and ran it against a local Postgres. All four pages and the
  homepage return 200 HTML, and the drafts log their placeholders.
- Backend 711 → 723, frontend 370 → 371.
- AI summaries and change emails: assumed **off at launch**, the recommendation; not yet
  confirmed by the owner.

## 2026-10-02: correction, the AWS account already exists

The docs said "no AWS account yet". That was never checked, and it was wrong. The CLI is signed in to
account `123456789012`, which also hosts other products. `eu-west-1` is empty. A policy simulation
for the CLI user allows every action the bootstrap and app stacks need. STATUS §8 has the details.
STATUS, CLAUDE.md, DATA-INVENTORY and FEATURES are corrected. Nothing has been deployed yet: what
gates the first deploy is the deploy itself, not an account.

## 2026-10-01: CI runs on GitHub for the first time; change-email failures no longer log the address

- **GitHub Actions unblocked.** The monthly minutes reset. Re-running CI on `master` (27de9a1,
  run 36780884534) passed all four jobs: backend `./gradlew check`, frontend build/lint/tests,
  the infrastructure checks and the production image. This is the first CI run ever to complete.
  The Actions budget is still $0.
- **DATA-INVENTORY gap 6 closed.** SES names the recipient in some error messages (for example
  an unverified identity), and `DigestSender` logged the whole exception and stored its message
  in `digest_outbox.last_error`. Now:
  - `SesMailSender` turns every SES failure into `MailSendFailed`, carrying only the error code
    and HTTP status, or the client exception's type, and no cause;
  - `DigestSender` logs and stores only that, or an unexpected exception's type and where it
    was thrown, never a message or a stack trace.
  - `DigestEnqueuer` is unchanged: it never talks to SES, and the recipient is in no key a
    database error could print.
  - Three tests: two in `SesMailSenderTest`, and one in `DigestFlowTest` that captures every log
    level and checks the outbox. Backend 708 → 711.
- **Code is complete for launch.** Pushed as `4f62780`. Everything left before launch needs an AWS
  account, a Workspace trial domain or a person's decision (STATUS §0, §7). The deferred
  AI-insights minors had been recorded only outside the repo, so they are now listed in
  STATUS §7a as an optional backlog.

## 2026-09-30 (late): the 10 deferred CI/CD minors fixed

All from the CI/CD final review. None needed an AWS account.

- `release.sh`, `lib.sh` (tested by `infra/aws/tests/release_test.sh`, 17 checks, 5 scenarios):
  - waits while the stack is still `*_IN_PROGRESS`, which is what a cancelled run leaves behind;
  - a failed smoke test prints the image that was live before and how to roll back (no automatic
    rollback: the cause can be DNS or the certificate);
  - AWS errors are reported as they are, not as "does not exist";
  - image builds use `--provenance=false` and are retried 3 times (ECR Public throttling);
  - the smoke test reads the whole body before matching (no `pipefail`/SIGPIPE false negative).
- ECR (checked by `bootstrap_policy_test.py`): tags are immutable, and a first lifecycle rule
  keeps only 3 dirty-tree builds, so they can't push release images out of the 20 kept.
- CI:
  - no `pull_request` trigger, which ran twice alongside `push`;
  - runs on `master` are never cancelled;
  - the image job is skipped when the Deploy workflow calls CI (`release.sh` builds it anyway);
  - the image build is retried.
- `infra/aws/README.md` "Releasing":
  - the tag's whole template is applied, not only the image;
  - rollback also reverts infrastructure, within the last 20 images;
  - a failed smoke test means the operator decides;
  - GitHub keeps only the newest waiting release;
  - push at most 3 tags at once.

---

## 2026-09-30 (evening): CI/CD built, not yet run

Plan: `docs/superpowers/plans/2026-09-30-ci-cd.md`, executed on branch `ci-cd`.

- **CI** (`.github/workflows/ci.yml`) runs on every branch push and pull request: the backend
  check, the frontend build, lint and tests with coverage, and the image build. Actions are pinned
  by SHA. **Dependabot** is weekly. The Vitest timeout is now 15 s, for slower runners.
- **Migrations:** `MigrationSafetyTest` fails the build on a drop, rename, type change or
  `set not null` in any migration after V13 unless it is marked `-- contract-migration:`. The rule
  is in `README.md`. It passed on V1–V13, failed on a probe V14, and passed once the probe was
  marked.
- **CD:**
  - `infra/aws/bootstrap.yaml`: GitHub OIDC; a deploy role that can only push to one ECR
    repository and update one stack; a CloudFormation execution role.
  - `.github/workflows/deploy.yml`: deploys on a `v*` tag or a manual run, calls CI first, runs
    `infra/aws/release.sh`, and has no concurrency.
  - `release.sh` changes only `ImageUri`, reuses an image already in ECR (fast rollback), and fails
    unless the public health check answers UP.
  - `deploy.sh` now relies on the bootstrap stack and always passes `--role-arn`.
- **Verified:** `cfn-lint`, `actionlint` and `shellcheck` are clean. The script helpers were checked
  with stubs: the tag, the rebuild-skip in both directions, and the smoke test passing and failing.
- **Not verified:**
  - The first CI run on GitHub never started: "an Actions budget is preventing further use"
    (the included minutes are exhausted and the budget is $0).
  - Nothing has run against AWS: no account yet.
  - Both wait for the weekend (STATUS §0).

---

## 2026-09-30: pre-launch audit, and every security finding fixed (branch `security-fixes`)

A five-part audit ran before launch: security, scan pipeline, figures, frontend and launch readiness.
This session fixed **all eleven security findings**. None was a cross-tenant leak. The other areas'
findings are still open and are listed at the end.

**Tests:** backend 658 → **684**, frontend 354 → **363**. `./gradlew check` and
`npx vitest run --coverage` are both green, with the coverage gates held.

1. **Scan rate limit.** Admin SDK quota is shared by every tenant. A `force` start now needs 10
   minutes since the tenant's last manual scan, and a tenant gets at most 50 manual scans in 24
   hours. Both answer 429 with `Retry-After`; a running scan still answers 409 first.
   Settings: `scan.force-cooldown`, `scan.daily-manual-scans`.
2. **PKCE (S256)** on the OAuth flow. The verifier stays in the session.
3. **Refused and replaced grants are revoked at Google.** The exception is a refusal from the
   account whose grant a tenant already runs on, because Google revokes per account and client.
4. **Callback failures send the admin back to Connect with a reason** (`/?connect_error=`):
   cancelled, expired state, partial grant, personal Gmail account (new: no `hd` claim), not a super
   admin (a Directory 403 now counts as this), or any other failure. Previously these were a bare
   403 or 500.
5. **Page numbers are capped**, so `page * size` can no longer overflow into a 500.
6. **`Cache-Control: no-store`** on `/api/**`.
7. **The unsubscribe key is trimmed** where it's used, as it already was where it's validated.
8. **Sessions end 12 hours after sign-in** (`MAX_SESSION_AGE`), so a demoted admin's open tab
   stops working.
9. **No API request creates a session.** Controllers read it with `getSession(false)`.
10. **Same-origin check on writes** (`SameOriginWriteFilter`, using `Sec-Fetch-Site`, then
    `Origin`), plus the `__Host-SESSION` cookie name, which together close the sibling-subdomain
    gap that `SameSite=Lax` leaves open.
11. **Google error bodies stay out of logs and `error_detail`.** Only Google's reason code goes
    into the message; the body is still kept as evidence.

**Fixed the same day, on `google-live-fixes` (backend 684 → 690):**
- **A 400 "Data for dates later than … is not yet available" is now read as "not landed"**, the
  same as a 404, on the first page only. The snapshot probe moves on to an older date instead of
  failing the scan as `SCAN_ERROR`. Any other 400, and this one on a later page, is still permanent.
- **Google's "never" sentinel, `1970-01-01T00:00:00Z`, is read as no activity** in both the
  Directory `lastLoginTime` and the Reports timestamp signals (`google/GoogleTimes.kt`: anything at
  or before 2000-01-01). Never-used seats now show no date and qualify for the never-used group.
  This also turns an epoch-seconds value read as milliseconds into "no activity" rather than a 1970 date.
- Both were confirmed by mutation: all five new tests fail with the fix reverted.

**Then on `launch-readiness` (backend 690 → 700, frontend 363 → 367):**
- **Billing currency.** Settings gains "Your billing currency" (`PUT /api/v1/tenant/currency`). A
  change reprices **every kept scan** in one transaction, because readers label stored amounts
  with `tenant.currency`. A SKU with no list price in that currency becomes unpriced, never
  converted. Overrides in the old currency are removed. The change is refused with 409 while a
  scan runs. The override form lost its own currency control and always uses the tenant's.
  `ai_seat.currency` is now repriced too.
- **Committed spend is null, not 0.00, when nothing could be priced.** "Unpriced seat" now means
  any unpriced licence, SavingsEngine's rule. The dashboard and the PDF both say "not including
  N seats with a licence we could not price".
- `clearPriceOverride` is now `@Transactional`, as the audit found.
- Settings shows "Your session has ended" on a 401 instead of "try again".
- **Deployment:**
  - `Dockerfile` and `infra/aws/` (CloudFormation plus `deploy.sh`): HTTPS ALB, one Fargate task,
    private encrypted RDS 16 with 7-day backups, logs, and email alarms.
  - `cfn-lint` passes, but no stack has been created.
  - Actuator exposes `/actuator/health` only. Graceful shutdown and `forward-headers-strategy: native`.
  - On shutdown, scans still running after a 60 s grace are marked `SCAN_ABANDONED` at once
    (`ScanOrchestrator.failUnfinishedScansOnShutdown`). The scan pool is 4 real threads (was
    effectively 2).
  - The jar was run against a throwaway Postgres 17: health checks, the SPA, no-store, the
    `__Host-SESSION` cookie, PKCE S256, the cross-site 403, `connect_error`, and a 1 s graceful
    exit all verified.
  - The image first failed to build: Docker Hub pulls hung on this machine. Base images now come
    from `public.ecr.aws/docker/library` (the same official images, with no pull-rate limit). The
    image builds (630 MB), and the container was smoke-tested against Postgres 16: health checks,
    the SPA, the API's 401, the non-root user, the heap sizing and a graceful `docker stop`.

**Then on `audit-followups` (backend 700 → 703, frontend 367 → 370):**
- **Google retries match its quota windows.** Waits start at 1 s and double, each is capped at
  32 s, and there are 7 attempts: about a minute in the worst case. The old schedule gave up
  after about 4 s. A `Retry-After` from Google (seconds or an HTTP date) is the least we wait,
  still within the cap.
- **Seats refetches when the scan's status changes.** While nothing is judged it says "Still
  checking…", not "No seats on this page.". Its expired-session notice offers Reconnect.
- **An outage no longer sends a connected admin to Connect.** A 5xx or network failure on the
  session check shows "We can't reach the service right now" with Retry. Only a real 401 or 404
  shows Connect.
- **The brief's money chips state their currency** ("1,200.00 EUR a month").

**Still open from the audit:**
- The seeded EUR prices look like annual rates, not flexible ones. Needs a person to check.
- No Privacy, Terms or Support links (the legal placeholders need filling).

---

## 2026-09-28 (sixth session): AI insights Phase 1 merged, and four follow-up fixes

**Tests:** backend 582 → **599**, frontend 331 → **341**, on `master`. Both
`./gradlew check --rerun-tasks` and `npx vitest run --coverage` green, and the coverage gates held
at 80%.

- **Final whole-branch review of AI insights Phase 1.** It found five issues, all fixed in one
  wave (`dcd786c`):
  - the brief headline was not checked for "save now" promises on renewal-locked plans;
  - the renewal planner's at-risk money had no provenance tag (Rule 3), and the unpriced count
    was hidden;
  - brief links opened lists that didn't match the action's count. They now match exactly, using
    new filters `DORMANT_SUSPENDED`, `DORMANT_ENABLED` and `AT_RISK_BEFORE_RENEWAL` (Rule 9);
  - the evidence panel's "why" never showed the last-login sentence;
  - numbers written as words got past the validator.

  The same wave fixed:
  - plural wording at a count of 1;
  - "seats" instead of "licences" where it is a seat count;
  - sign-in no longer listed as app usage.

  The prompt version went to `brief-v2`, with a rule to write numbers as digits.
- **Merged `ai-insights-phase1` to `master` and pushed.** The feature branch was deleted locally
  and on GitHub.
- **Four follow-up fixes** (`b46aeba..e1989a2`), from the deferred review findings that could
  affect behaviour:
  - the daily AI cap is now atomic per tenant, using a transaction advisory lock around the count
    and the insert. No lock is held across the Bedrock call. The concurrency test was proven by
    deleting the lock and watching it fail. A template save never replaces a same-facts AI brief,
    and a capped tenant no longer re-saves an identical row on every load;
  - with AI off, a stored AI brief is never served. The template is shown, and the AI row is kept
    for when AI is turned back on;
  - never-used money prices only the (seat, SKU) pairs that are themselves never-used, per spec
    §2.3. The per-seat count and filter are unchanged, so brief links still match;
  - singular "none of its licences has a price yet".
- **Left:** about 23 minor findings, mostly missing edge-case tests. Everything else is in
  STATUS §7 and needs the user: legal placeholders, the scope check in the GCP console, a test
  domain, an AWS account, invoice-checked prices, and a name and domain.

---

## 2026-09-27 (fifth session): AI insights Phase 1, Tasks 5–12 (complete)

**Tests:** backend 525 → **582**, frontend 313 → **331**, both on branch
`ai-insights-phase1`. Both `./gradlew check --rerun-tasks` and `npx vitest run --coverage` green,
coverage gates held at 80%.

- **Tasks 5–11 built** with subagent-driven development, each reviewed:
  - Task 5, the brief facts builder (deterministic ranking, no model call yet);
  - Task 6, the template brief writer and the number-by-number validator (a model reply that
    formats a number differently still passes; a reply with an unrelated "2" in it, such as
    "2-step verification", is not rejected for it);
  - Task 7, stored briefs, the per-tenant daily AI-attempt cap, and `BriefService`'s template
    fallback (a stale brief is regenerated when the facts hash changes, e.g. after a price
    override; Bedrock slow or down never blocks the rest of the dashboard);
  - Task 8, the Bedrock brief writer: one forced tool call (`write_brief`), the `eu-west-1`
    region guards (`AWS_REGION`, the `aws.region` system property, and any Mantle base-URL
    override are all refused unless they say `eu-west-1`; no `global.` model id), and SDK
    retries off (`maxRetries(0)`) with a 15-minute service-level retry after a failure;
  - Task 9, the brief endpoint and the History screen's never-used count;
  - Task 10, the dashboard brief card, reading `BriefFigure`s only — never parsed text — and
    showing the AI/template footer from `writtenBy`;
  - Task 11, the per-seat why tooltip, the at-risk and never-used flags and filters, the renewal
    planner's group, and the History "since the scan before" line.
- **Task 12 (this session): docs and verification.**
  - `README.md`: `AI_ENABLED` / `AI_MODEL` env vars and a "Deploying AI insights" subsection
    (grant the task role, set Bedrock's zero-retention mode, then turn it on).
  - `docs/DATA-INVENTORY.md`: `scan_brief` and `brief_ai_attempt` in §2/§3, Amazon Bedrock added
    to §4 "Who it goes to" with the verification sources from spec §8.
  - `docs/legal/privacy-policy.md` and `docs/legal/data-processing-agreement.md`: the Bedrock
    sub-processor row and the §9/Annex-2 sentences, using the spec §6 wording verbatim. No
    `{{PLACEHOLDER}}` filled in — those stay business/legal decisions.
  - `docs/STATUS.md`: AI insights Phase 1 recorded as built (all 12 tasks) with the new test
    counts, the spec §8 "still to check once an AWS account exists" list, and two open
    product/design points found during review (the History never-used line's two-scan gate vs.
    the brief's own never-used figure having none; the renewal planner's at-risk money having no
    provenance tag).
- **Not done in this task, and not this task's call:** merging to `master` or pushing. The
  branch is committed locally only.

## 2026-09-27 (fourth session): AI insights Phase 1, Tasks 1–4

**Tests:** backend 499 → **525** on branch `ai-insights-phase1`; the frontend is unchanged.

- **Designed and approved:**
  - the spec for AI insights Phase 1;
  - hosting on AWS `eu-west-1`;
  - Bedrock with Claude Opus 5, verified against AWS's docs. Structured outputs are unavailable
    for Opus 5 on Bedrock, so the brief uses a forced tool call.
- **Tasks 1–4 built** with subagent-driven development, each reviewed:
  - the per-seat "why" sentence;
  - at-risk projection (the SQL and Kotlin definitions are tested to agree);
  - never-used new licences;
  - the renewal planner's "likely unused by renewal" group, never added to totals.
- **Plan defects fixed during execution:**
  - a duplicate query in the plan's code;
  - test SQL shifted a day by the database session's timezone;
  - an exact-count assertion that the fixture's own at-risk seats made unreliable.
- Paused after Task 4 at the user's request. Resume at Task 5.

## 2026-09-27 (third session)

**Tests:** backend 491 → **499** (retention), frontend **313**. Both re-run in full, both gates green.

- **Flaky frontend test fixed.** The B26 App test failed about 1 run in 3. App and Dashboard both
  render "Reading your directory…", and the node the test found could be replaced before it
  asserted. It now waits for polling to start. It passed 15 of 15 runs, and it still fails when
  the double poll is reintroduced.
- **`admin.reports.audit.readonly` researched: very likely sensitive.** Google's restricted-scope
  list has no `admin.*` scope. The console check is still pending.
- **Retention options written up** (`decisions/2026-09-27-scan-history-retention.md`).
  Found while reading the code:
  - History loads every COMPLETE scan per request.
  - A departed employee's `seat` row outlives their scans.
  - Monitoring never pauses for an abandoned tenant.
- **Retention built** after the user accepted the recommendation. Backend 491 → **499** tests.
  - Scans are kept 12 months, keeping the latest two COMPLETE scans, the newest scan and any
    in flight.
  - Unreferenced seats not seen for 12 months are deleted.
  - Monitoring pauses after 90 days without an admin visit.
  - The domain is auto-disconnected after 12 months without a visit.
  - Migration V11 adds `tenant.last_admin_seen_at`.
  - The keep-two clause and the seat last-seen condition were each broken on purpose, and a
    test failed both times.
- **Legal and support drafts** in `docs/legal/`: privacy policy, terms, support page and DPA.
  All with placeholders, none published.

## 2026-09-27 (second session)

**Tests:** backend 430 → **491** (98.3% line / 85.9% branch), frontend 294 → **313**. Both gates green.

- All 27 open audit bugs fixed, each with a failing test first, in four commits by group.
  D1–D3 and B6 were decided by the user. Details are in `AUDIT-2026-09-27.md` §0.
- Five new migrations, V6–V10. The refresh-token format changed, so dev databases reconnect once.

## 2026-09-27

**Tests:** backend 404 → **430** (98.0% line / 85.7% branch), frontend 263 → **294** (100% line /
93.9% branch). Both gates green.

### Whole-codebase audit

- Five parallel audits (money path, scan pipeline, auth and tenancy, growth features, frontend).
  Every finding was checked against the code before it was acted on.
- **18 defects fixed** (see [`AUDIT-2026-09-27.md`](AUDIT-2026-09-27.md) §1), each with a
  test that failed first. The ones that mattered most:
  - **Every live scan would have failed.** Google's Licensing API names a licence holder by
    email; the pipeline looked them up by Directory id. The fixture used ids, so the build
    could not see it. It now uses real, mixed-case emails, and the shared client contract
    pins that shape.
  - **No admin could have connected.** The session cookie was `SameSite=Strict`, which
    browsers drop on Google's redirect back. It is now `Lax`.
  - Only a super admin can connect now; a delegated admin could have taken over the tenant.
  - Partial Reports days, reaper races, edition changes counted as savings, and price
    overrides that missed committed spend, AI prices and running scans.
- New migration **V5** (`scan_job.last_progress_at`), used by the reaper.
- **27 open bugs and 3 product decisions** recorded in the audit file, §2 and §3.

---

## 2026-09-25

**Tests:** frontend 192 → 199 → **197** (two token tests retired with the CSS they guarded); backend unchanged at 328. Both gates are green.

### Growth feature 4: account hygiene (Security screen)

**Tests:** backend 392 → **404**, frontend 246 → **263**. Both gates green (backend 98.0% line /
85.4% branch).

- **Scope.** Seven Accounts-report facts under the scope we already hold. Parameter names were
  checked against Google's raw reference page. The password-field values are not documented,
  so unrecognised labels are kept verbatim and shown as unknown.
- **Unknown is its own answer everywhere:**
  - in the engine (tri-state);
  - in the counts (yes / no / unknown);
  - in the UI ("Unknown", never a pass).

  An empty report makes the whole view `UNAVAILABLE`.
- **Mutation checks:** 8 backend and 7 frontend.
  - Y6 ("admins without 2SV" counting non-admins) survived at first, because in every test the
    only seat without 2SV was an admin. The engine test now has a non-admin without 2SV.
- **Nav at six items overflowed by 123 px at 900 px.** Icons plus labels now start at `lg`. It
  was re-checked at seven widths, and every older screenshot was refreshed so the docs show the
  current nav.

### Growth feature 3: renewal planner

**Tests:** backend 378 → **392**, frontend 230 → **246**. Both gates green (backend 97.9% line /
84.8% branch).

- For annual-commitment tenants, the Dashboard shows the dormant seats ranked by what releasing
  them saves at renewal: days to go, evidence confidence per seat, and a CSV.
  - Without a renewal date, or with one in the past, it asks for the date instead.
  - Other plans never see it.
- The total is taken from `SavingsEngine`, not re-added. The API test checks it equals the
  savings endpoint's `realisableAtRenewal` and the sum of the seats.
- Because seeded list prices are flexible-plan rates, the plan warns that it likely overstates
  an annual plan's saving.
- **Mutation checks:** 9 backend and 6 frontend, all caught. The bash script with verified
  restores worked as intended this time.
- **Screenshot honesty:** the first renewal screenshot fixture showed 12 seats under a 916.90
  total they didn't add up to. Fixed so the reconciliation and the plan agree (221.40), because a
  doc screenshot is a claim too.

### Growth feature 2: continuous monitoring and history

**Tests:** backend 358 → **378**, frontend 216 → **230**. Both gates green (backend 97.8% line /
84.2% branch).

- **Weekly rescan, on by default, switchable on the History screen.**
  - It never starts while any scan is in flight: a check-then-insert under a per-tenant
    advisory lock. A test fires 8 simultaneous starts and gets exactly one job.
- **History is built from COMPLETE scans only.**
  - A test makes a scan FAIL *after* its roster already saw two licences disappear. That scan
    produces no change set and no release.
  - A later COMPLETE scan is compared with the last complete scan, skipping the failure.
- **A contract I nearly overturned.** I first routed the admin's POST through the same "busy"
  check. Two existing tests failed:
  - `force` starts a new scan;
  - a different threshold starts its own scan.

  Both were deliberate decisions, so the admin's path is unchanged. Only the sweep is
  guaranteed never to add a second concurrent scan. The same run exposed a real race: a job
  finishing between "busy" and "which one". `startIfIdle` now retries once.
- **The PUT-endpoint guard** was changed on purpose. It now names all three settings writes by
  path, which is stricter than the old "two, on this controller" count.
- **Mutation checks:** 8 backend and 7 frontend mutations, all caught.
  - H7 ("latest change = first two scans") survived at first, because no test had three
    complete scans. A test was added.
  - **Process slip, fixed:** the first mutation script ran under zsh, which does not word-split
    `$FILES`. So no backups were taken and none of the eight mutations was reverted. All eight
    were reversed by hand and diff-checked. The script now runs under bash, verifies each
    restore with `cmp`, and checks Docker before each run.
  - Docker also died mid-run (12 uniform failures, equal to the container-backed test count).
    Those results were discarded and re-run.
- **Nav:** five items no longer fit a phone. It is icons only below `sm` (the label stays as a
  visually hidden accessible name), labels only on tablets, and both from `md`.

### Growth feature 1: AI seat utilisation (branch `growth-features`)

**Tests:** backend 328 → **358**, frontend 197 → **216**. Both gates green (backend 98.5% line /
85.2% branch; frontend 97.4% statements).

- **Research correction.** AI add-ons are separate Licensing products (`101047` Gemini,
  `101068` Gemini Business), not SKUs under `Google-Apps`. Two web summaries of Google's
  product table disagreed, so the raw HTML was parsed instead.
- **New scope:** `admin.reports.audit.readonly`, for the `gemini_in_workspace_apps` activity log.
  Google's docs don't say whether it is sensitive or restricted. **Check this in the GCP console
  before launch** (Rule 1). Existing tenants must re-consent. Until they do, their AI seats show
  as *not judged*, with a reconnect prompt.
- **Isolation.** The AI stage runs after the licence scan inside its own try/catch. A test makes
  the stage throw and asserts the scan is still COMPLETE and the figure is still 916.90 EUR.
- **Mutation checks:**
  - 4 on the engine, 3 on the HTTP client, 5 on the stage/controller/orchestrator and 5 on the
    screen: all caught.
  - The HTTP test hung under one mutation (an extra request to an empty MockWebServer queue).
    Fixed with `QueueDispatcher.setFailFast(true)`.
- **Evidence test changed on purpose:** `licensing` is now two calls (core + AI listing), so the
  whole-job evidence test counts by endpoint.
- **Mobile:** the four-item nav overflowed a 390px phone by 25px. Nav padding is tighter below
  `sm`, and the AI table scrolls inside its own frame.

### The frontend, rebuilt on MUI

At your request, every screen now uses **MUI v9**: the landing page, app shell, dashboard,
seats, evidence drawer, settings and disconnect. Branch `mui-migration`. Screenshots of every
screen at desktop and phone width, plus the no-JavaScript landing, are in `docs/screenshots/`.

- **One typed theme** (`frontend/src/theme.ts`) replaces all eight hand-written stylesheets. An
  indigo-to-violet brand gradient where it counts, and restraint elsewhere. Money uses IBM Plex
  Serif with tabular figures. A mistyped token is now a compile error; in CSS it was silently
  dropped, which is how an invisible border shipped on 2026-09-24. That made
  `tokens.test.ts` redundant, so it was retired (199 → 197 tests).
- **Fonts stay IBM Plex, self-hosted.** MUI's default Roboto comes from Google Fonts and would
  have brought back the GDPR issue fixed the same morning.
- **The dashboard's statement is the hero.** It's a card with the headline total on a
  brand-tinted band. No figure is repeated in a separate "hero number" card, since one fact in
  two places is the drift this project has hit before.
- **Every guarantee survived, and each was re-checked with a deliberate break, not assumed.**
  Both Rule 8 guards still catch a smuggled licence-removal button inside MUI-rendered controls.
  The Evidence drawer is now MUI's `Drawer` instead of a hand-written focus trap, and it passes
  the same exact-landing-element Tab test. Unknown seats render as a muted chip, never a warning
  or error colour: the test asserts the chip's real colour, because a `data-state` attribute
  would have been true by construction.
- **Behaviour kept where MUI's defaults would have changed it:** native `<select>`s (the
  browser's own control is better on mobile and with assistive tech), the Previous/Next
  pagination rather than `TablePagination`, and nav buttons with `aria-current` rather than
  `Tabs`.
- **The accessibility floor moved into the theme.** A visible keyboard focus ring everywhere,
  and `prefers-reduced-motion` collapsing all motion, which matters more now that MUI adds its
  own.
- **Screenshots found bugs that tests couldn't**, all fixed: a filter label overlapping "All";
  a tinted band with a seam where two cells met; addresses breaking mid-word on phones; cards
  36 px round because `borderRadius: 3` multiplies the theme's 12 px; and a no-JavaScript
  visitor getting unstyled HTML, since MUI's styles are injected by JavaScript.
- **The honest cost is bundle size.** The first download for a new visitor went from **78 KB to
  130 KB gzipped**. It would have been 169 KB. Lazy-loading the signed-in screens keeps the
  tables, drawer and forms out of the landing page's download.
- **Coverage went up:** 100% lines, 97.27% statements, 92.59% branches, 99.2% functions.

### Split the API tests

`ApiTest.kt` had grown to 1,167 lines and 49 tests. `STATUS.md` had flagged it for splitting
since Batch 3, and its section comments no longer matched their contents. It's now **six files, one
per endpoint** (`Scan`, `Savings`, `Seat`, `Evidence`, `Signals`, `Session`), over a shared
`ApiTestBase` that holds the injected beans and the 12 helpers. Tests were assigned by **the
endpoint each one calls**, not by where they happened to sit.

- **Nothing lost, verified by JUnit rather than by source.** I saved the old file's reported
  test names as a baseline. After the split, the new files report the identical set of 49
  names, none lost or renamed, with 0 failures. The full backend check is still 328 tests.
- **The splitter didn't parse Kotlin.** A first attempt that counted braces broke on an
  apostrophe inside a backticked test name (`` `one seat's…` ``), reading it as a character
  literal. The version used relies on structure instead: class members sit at 4-space indent
  after a blank line. It asserts that every member holds exactly one `@Test` and that no `@Test`
  falls outside a member.
- **A false alarm about speed, resolved by measuring.** The first run took 6 minutes, against
  roughly one remembered for the old file, which briefly contradicted the new KDoc's claim that
  the six classes share one Spring context. The logs showed exactly one context started, and
  the time was inside the tests. A fair A/B, with the old file temporarily restored and both
  run warm under the same conditions, gave **old 42.0 s, new 22.4 s**. The slow runs were a cold
  JVM and a freshly restarted Docker.

### Self-hosted fonts

Every item on the tracked list needed a decision from you, so I went through the known gaps for
anything that could be built. `DATA-INVENTORY.md` §4 had one: **the page loaded IBM Plex from
Google Fonts**, so every visitor's browser sent its IP address to Google before agreeing to
anything. EU courts treat that as a disclosable transfer (a German court fined a site for it in
2022), and this product is EU-hosted and sold to EU admins.

- **Ten WOFF2 files** in `frontend/public/fonts/`: Google's own latin and latin-ext subsets,
  redistributed unmodified under the SIL Open Font License, which is included as `OFL.txt`
  because the licence requires it. No npm package, following the project's no-new-dependencies
  rule. Plex Sans is a variable font, so one file covers weights 400–600.
- **latin-ext is included on purpose.** An EU product meets Polish *ł*, Czech *ř* and Hungarian
  *ő* in org-unit names. `unicode-range` means it's only downloaded when a page uses one of
  those characters.
- **Verified against the running jar, not just the build:** each file is served as
  `font/woff2` with byte counts matching, and the page title confirmed it was our app.
- **`fonts.test.ts` guards four ways self-hosting can silently break:** a pasted third-party
  `<link>`, a rule pointing at a missing file, a file shipped that nothing uses, and the licence
  going missing. Each was mutated and each was caught.
- **`deploy.sh` now sets the fonts' content type explicitly** instead of letting `aws s3 sync`
  guess it, because older CLI versions guess `.woff2` wrong. **This part isn't verified in AWS**:
  the stack was torn down at your request, and redeploying just to check would have cost money.
  It will be checked on the next deploy.

My own assertion guard stopped one edit before it was written: my new HTML comment contained
the hostname I was checking for. The comments were reworded, which let the permanent test forbid
the hostname entirely rather than only in `<link>` tags.

---

## 2026-09-24

**Starting point:** `604147a`, where the dashboard counts the seats a last-login tool would get
wrong. **End point:** everything below, pushed to `master`. **Tests:** backend 314 → **328**,
frontend 172 → **192**; both coverage gates at 80% are green.

### What was built

| Commit | What | Why it mattered |
|---|---|---|
| `0566d86` | **"Show these seats" drill-down** from the dashboard's last-login sentence into the Seats list, with each flagged row marked *"Active · not signed in recently"* | Makes the product's differentiator (Rule 2: activity, not last sign-in) something an admin can check one seat at a time. The count, the filter and the row flag all come from one SQL predicate, so they can't disagree. |
| `63926c0` | **Per-seat evidence.** The drawer shows only the Google responses that *name the seat*. | It used to show the whole job's responses under the claim "behind this verdict". For a seat we couldn't judge, it now shows the literal record: no usage report mentions it (Rule 9). |
| `41a64d4` | **Crawlable homepage.** `index.html` now carries the Connect screen as static HTML, with a description and JSON-LD. | Crawlers that don't run JavaScript (most AI crawlers) saw an empty `<div>`, even though distribution is SEO/GEO plus the Marketplace (Rule 6). It now serves 179 readable words. |
| `41a64d4` | **Licence-permission disclosure** on Connect | Google's consent screen says "view and manage" licences one click after we say "we only read". Connect now explains that before the admin gets there. |
| `41a64d4` | **`docs/DATA-INVENTORY.md`** | The factual input for a privacy policy: what's stored, where, for how long, why. Every claim is checked against the code. |
| `cf1e49d` | **Disconnect and delete**: revoke our Google access, then delete everything held about the domain | Nothing used to delete a customer's data, so no privacy policy could promise erasure. |
| `3a42364` | **AWS static deploy** (S3 + CloudFront, eu-central-1), with deploy and teardown scripts | An outside-access test before a domain exists. See below. |

### Corrections to earlier claims

Recorded because each one changed a conclusion that had already been stated to you.

- **G License Manager's "write scopes" vs. our "read-only".** Half wrong. `apps.licensing` is
  the only licensing scope Google offers, and Google documents it as read/write. We hold it too,
  so our consent screen also says "view and manage" licences. The real difference: their
  directory scope is write and ours is read-only, and our code never calls a mutating Google
  endpoint (`ArchitectureTest` fails the build if it does). `CLAUDE.md` §5 is corrected.
- **"Every stored response names users by email."** Wrong. The parsed view names them by Google
  user id. The per-seat evidence filter matches either, and a test comparing it to an
  independent oracle caught the mistake.

### Bugs and blind spots found and fixed

- **A date time bomb.** `ScanOrchestrator.start()` sampled usage from the real calendar
  against a fixture pinned to 2026-09-16. It passed until today, then failed on every run
  (3 out of 3). `start()` now takes `today`, the same pattern `runNow` already used.
- **A race in my own scan-reuse test**, which passed only when the second request beat an
  async failure. It now seeds the in-flight job directly.
- **An undefined CSS token.** `var(--border)` doesn't exist, so the browser silently dropped the
  rule. The new `tokens.test.ts` fails on any `var()` that names an undefined token.
- **The tenth blind guard in this project**, and I wrote it: a substring-collision test that
  passed even with the quoting removed. It now plants a response that names only the colliding
  seat.
- **A test oracle that could pass on nothing.** It searched for escaped quotes that never occur,
  so an empty expected set could have matched an empty result. It now asserts that it's
  non-empty and selective.

### Guards deliberately changed

Two Rule 8 guards fired on *disconnect*, which is exactly what they're for. Each now allows
**one exact exception**. On the backend that's one `DELETE` mapping, `DisconnectController` at
`/api/v1/tenant`. On the frontend it's one exact button label, reachable only after an
explanation that nothing in Workspace changes. A smuggled `DELETE /api/v1/seats/{id}` or an
"Also remove unused licences" button still fails. I rejected the alternative, using a synonym
the guards don't list, because the frontend guard's own comment names that as the failure it
exists to catch.

### Process note worth keeping

Every mutation test now **asserts its target text exists before editing**. One mutation today
silently did nothing, because its string replacement never matched, and was one step from being
recorded as proof. A later one hit a line-wrapped target, and the assertion made it refuse to
run instead of reporting a false pass.

### AWS

Deployed, tested from outside, and **fully torn down the same day at your request.**

- **Deployed** `3a42364` to account `123456789012`, `eu-central-1`, as one CloudFormation stack
  `licence-reclamation-static`: a private S3 bucket, a CloudFront distribution, an Origin Access
  Control and a bucket policy, all tagged `project=licence-reclamation`.
- **Verified before handing over** that it served *our* page, not merely a 200: the `<h1>` and
  title were present, assets returned 200, `http://` redirected to `https://` (301), the
  security headers were set, the bucket returned 403 when accessed directly, and `/api/*`
  returned 403 as expected with no backend.
- **You tested it from outside:** it looked fine.
- **Torn down** with `infra/aws-static/teardown.sh default`: the stack reached `DELETE_COMPLETE`
  at 20:49:51 UTC. Each resource was then checked on its own. The stack, bucket, distribution and
  OAC each return a genuine *not found* (not a permission error, which would only mean "couldn't
  check"). The tagging API finds nothing tagged `project=licence-reclamation` in `eu-central-1`
  or `us-east-1`, and the URL no longer resolves. **Nothing is left running and nothing is
  costing money.**
- **Redeploying** takes one command: `infra/aws-static/deploy.sh default`. It creates a *new*
  `*.cloudfront.net` address; the old one is gone for good.

**Worth acting on:** scope the local AWS credential to this project (details kept out of the public repository).

### Still open, and all of it needs you rather than code

1. **Terms of service, Privacy policy and Support URLs.** Google requires all three for any
   Marketplace listing. They need an operating entity and contact details, which shouldn't be
   invented.
2. **A retention decision.** Should data from an account that's abandoned without
   disconnecting expire on its own?
3. **A Workspace test domain and a first live OAuth round trip.** Nothing has run against a
   real Google tenant yet.
4. **A product name and a domain.**
5. **The three seeded list prices, checked against a real Google invoice.**
