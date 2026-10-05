# Project Status — pick-up notes

**Last worked:** 2026-10-05 · **Next session starts at:** §0 Tomorrow, in order
**State:** `master` holds the V1, the MUI frontend, the four growth features, AI insights
Phase 1, the savings PDF and change digest, the 2026-09-30 pre-launch audit fixes, billing
currency, the `Dockerfile`, the `infra/aws/` stack and the CI/CD work (`.github/`,
`infra/aws/bootstrap.yaml`, `release.sh`, `MigrationSafetyTest`; merged 2026-09-30), the legal
pages, Impressum and contact form, and the Lightsail hosting (`infra/lightsail/`). **Live at
https://workspaceradar.com since 2026-10-05.** Test counts: §0.
**Repo:** https://github.com/OWNER/workspace-licence-reclamation (private, branch `master`)

---

## 0. Tomorrow, in order

**LIVE since 2026-10-05: https://workspaceradar.com, on one Lightsail instance (~€15 a month with the domains).**
- **Where it runs:** `infra/lightsail/README.md` is the runbook. Instance `workspaceradar-web`
  (`small_3_0`, eu-west-1a, static IP 203.0.113.10) runs Docker Compose: the unchanged app image,
  Postgres 16 and Caddy (Let's Encrypt; `workspace-radar.com` 301-redirects to it).
  - Data, secrets (`.env`) and certificate keys sit on an **8 GB attached disk, encrypted at rest**.
  - Daily snapshots, kept 7 days.
  - Logs in the journal, kept 30 days.
  - SSH is open only from the owner's IP.
- **Deploy:** push a `v*` tag, or *Actions → Deploy → Run workflow* on `master`. Either deploys to
  Lightsail over SSH (`infra/lightsail/README.md`, "Deploying"). By hand:
  `LIGHTSAIL_HOST=203.0.113.10 ./infra/lightsail/deploy.sh`.
- **History of the day:**
  - First deployed on the ECS/RDS/load-balancer stack (`infra/aws/`).
  - The owner found it too expensive (~€45–50 a month) and chose Lightsail (option A over a
    serverless rewrite).
  - The ECS stack and its **database were deleted the same day, final snapshot included**. No
    customer data existed, since Google sign-in had never been configured.
  - Details are in `progress.md`.
- **Not working yet, on purpose or pending:**
  - "Connect Google Workspace": **configured 2026-10-05** (GCP project `workspaceradar`, client
    values in Secrets Manager and `.env`, `/oauth2/authorize` redirects to Google with the client
    ID). Consent screen **In production** (unverified: warning screen, 100-user cap). No Workspace domain has
    connected yet (`GOOGLE-SETUP.md`).
  - The contact form: needs SES on the domain, `CONTACT_FORWARD_TO`, and AWS credentials for
    SES on the instance (not set up).
  - The legal pages are drafts until the placeholders are filled.
- **Owner to do:**
  - Confirm **ICANN's domain verification email**. The old SNS alarm subscription is gone with
    the stack; Lightsail has no alarms set up yet.
  - Copy `LR_TOKEN_KEY` from Secrets Manager into a password manager.

**Migration review (2026-10-05, late): done.** Three read-only reviewers covered the app on its
new host, the server and operations, and the docs, CI and the AWS account. Every finding was fixed
or recorded; `progress.md` has the list.
- The Deploy workflow ran green end to end (run 37316697108).
- A real reboot proved the boot order: the disk mounted before Docker started, and the data came
  back intact.
- ~~Delete the manual disk snapshot.~~ **Deleted 2026-10-05** at the owner's request (no real users
  yet). Backups are the automatic daily snapshots only; the first runs at 03:00 UTC that night.

**Needs the owner before launch (nothing here is code):**
1. ~~**Register the domain.**~~ **Done 2026-10-05: `workspaceradar.com` and
   `workspace-radar.com`** (Route 53, account `123456789012`, $16/yr each, auto-renew and WHOIS
   privacy on). **Click ICANN's verification email** within 15 days or the domains get suspended.
   Still to do: a TMview/USPTO trademark search for "WorkspaceRadar". Done 2026-10-05: HTTPS
   for both names, and `workspace-radar.com` 301-redirects to `workspaceradar.com` (Caddy on
   Lightsail).
2. **Fill `docs/legal/operator.properties`:** full name and contact/privacy/support email. No
   phone: the **contact form at `/contact`** (built 2026-10-05) is the second contact channel. To
   switch it on: verify the domain in SES, then set `CONTACT_ENABLED`, `CONTACT_FORWARD_TO`
   and SES access keys in the instance's `.env` (`infra/lightsail/README.md`, "Common tasks"). **Mailbox: decided 2026-10-05, Google Workspace** on
   `workspaceradar.com` (has a GDPR data processing agreement; free Gmail doesn't), set up later
   by the owner. It doubles as the **real Workspace domain for the first live connect** (step 5).
   Still to decide: how long contact messages are kept (`docs/legal/README.md`). The
   address is filled (the home address in Erlangen). Then the other placeholders in
   `docs/legal/README.md`.
3. ~~**Product name.**~~ **Done 2026-10-05: WorkspaceRadar** (WorkspaceCost for a day; why it
   changed is in `SEO-KEYWORDS.md`). It's in the UI headers, the page
   title, the JSON-LD and the legal pages (`PRODUCT_NAME` in `operator.properties`). Every page
   now carries "not affiliated with or endorsed by Google". Code packages, the repo and the AWS
   stack names keep the old working name on purpose.
4. **The flexible-plan EUR prices** read off Google's page, and the GCP console check that
   `admin.reports.audit.readonly` is sensitive.
5. **Google Cloud setup** per [`GOOGLE-SETUP.md`](GOOGLE-SETUP.md), including "In production"
   before onboarding anyone. The first live connect can use the owner's own Google Workspace on
   `workspaceradar.com` once it exists (item 2), instead of a separate trial domain.

- **Tests:** backend **769**, frontend **408** (2026-10-05, after the contact form),
  both green with the 80% coverage gates.
- ~~Deploy on hold.~~ **Deployed 2026-10-05** (above). Details in
  `progress.md`, 2026-10-02/03.
- **Domain: `workspaceradar.com`, registered 2026-10-05** (plus `workspace-radar.com` to redirect).
  The reasoning and the keyword data are in [`SEO-KEYWORDS.md`](SEO-KEYWORDS.md).
- **Second pre-launch audit, 2026-10-02/03:** findings, fixes and what's still open are in
  `progress.md` under that date. Before connecting a real domain, read the open items there,
  especially the Reports parameter-name check in `GOOGLE-SETUP.md`.
- ~~**First deploy, in order.**~~ **Done 2026-10-05** (`progress.md`):
  - Deployed to ECS/RDS, then moved to Lightsail the same day for cost.
  - Now obsolete for the live setup: the `v*` tag release and the two CI/CD live proofs. They
    apply again only after moving back (`infra/lightsail/README.md`, "Moving back to ECS/RDS").
  - **Still open from that list:** the first live Google connect. Set the consent screen to
    "In production" first; the checklist is in [`GOOGLE-SETUP.md`](GOOGLE-SETUP.md). It needs the
    Google OAuth client values on the instance and a Workspace domain: the owner's own, once
    Google Workspace exists.
- **Next, in order (2026-10-05):**
  1. The owner confirms ICANN's email and backs up `LR_TOKEN_KEY`.
  2. ~~Google Workspace on `workspaceradar.com`~~ **Done 2026-10-05** (trial until 19 Oct; mail, SPF, DKIM, DMARC set; `contact@` alias on the legal pages).
  3. ~~Google OAuth client values into Secrets Manager and `.env`.~~ **Done 2026-10-05**;
     `check-secret-sync.sh` green. The consent screen is **In production** (2026-10-05). The owner chose (2026-10-05) not to rotate the client secret.
  4. ~~The first live connect~~ **Done 2026-10-05**: OAuth, directory, licensing and Reports all answered; the scan stopped on "no usage data" (one-day-old domain). Rescan ~2026-10-09 for the first completed live scan.
  5. SES and the contact form.
  6. ~~Legal placeholders~~ **filled 2026-10-05** (defaults in `docs/legal/README.md`); a lawyer's review is still open.
  7. ~~Alerting.~~ **Set up 2026-10-05**, all emailing the owner:
     - Lightsail alarms: status check and CPU credits (verify the Lightsail contact once).
     - A Route 53 HTTPS health check with a CloudWatch alarm, `workspaceradar-site-down` in
       us-east-1 (confirm the SNS subscription email once).
     - Runbook: `infra/lightsail/README.md`, "Common tasks".
- **Still needs a person:** Google's Flexible-plan EUR prices read off the pricing page (the seeded
  ones were confirmed on 2026-10-02 to be the annual-commitment rates; flexible is JS-rendered and
  was not machine-readable), and the legal
  details for the Privacy, Terms and Support pages (§7). Since 2026-10-02 the app serves those
  pages from `docs/legal/` at `/privacy`, `/terms`, `/support` and `/dpa`, as drafts (banner plus
  `noindex`) until every placeholder is filled (`docs/legal/README.md`). **All filled 2026-10-05**: final pages.
- **No code work is needed for launch (2026-10-01).** Every remaining launch step needs an account
  or a person. What's left in code is optional: the deferred minors in §7a, and two Dependabot
  pull requests (Spring Boot 3.3.5 → 4.1.1, mockito-kotlin 5 → 6). Both are major upgrades, so
  keep them out of the first release.
- **Releasing from now on:** push a `v*` tag (or run the Deploy workflow); `deploy.sh` by hand
  is the fallback.
  Migrations after V13 must be expand-only (`README.md`, "Database migrations and rolling
  deploys").

Below: the state as of 2026-09-28, kept for reference. Where it disagrees with the block above,
the block above wins.

- **Tests on `master` (2026-09-28, history):** backend **658**, frontend **354**.
- **Added 2026-09-28, borrowed from the competitor review:**
  - the **savings report PDF** ([spec](superpowers/specs/2026-09-28-savings-report-pdf-design.md));
  - the opt-in **change digest email** ([spec](superpowers/specs/2026-09-28-change-digest-email-design.md)).
    It's off (`DIGEST_ENABLED=false`) until the app is deployed and an SES sender domain is
    verified. Like Bedrock, it has never run live.
- **AI insights Phase 1** ([spec](superpowers/specs/2026-09-27-ai-insights-phase1-design.md),
  [plan](superpowers/plans/2026-09-27-ai-insights-phase1.md)):
  - per-seat "why", at-risk projection, never-used licences priced per (seat, SKU), and the
    renewal planner's at-risk group, whose money carries its provenance;
  - the dashboard action brief. Its facts and figures always come from code. Bedrock (Claude
    Opus 5, pinned to `eu-west-1`) only writes the wording, which a validator checks number by
    number. Any failure shows the template;
  - brief links open lists whose row count equals the action's count;
  - the daily AI cap is atomic per tenant;
  - with `AI_ENABLED=false`, only the template is ever shown.
- **Never verified live (still true 2026-10-05):** no Bedrock call has run (AI is off; the
  Lightsail instance has no AWS credentials), and no Google OAuth round trip has run (no test
  domain yet). Once AI is switched on (spec §8):
  - make one real call from `eu-west-1` with `AI_ENABLED=true`, and confirm the brief comes back
    `writtenBy: AI`;
  - check that account retention mode `none` is accepted for Opus 5;
  - check the forced-tool response shape: `stop_reason` is `tool_use`, and the tool input parses;
  - check that AWS credential lookup stays within the 8 s AI timeout. On Lightsail the
    credentials are static keys in `.env`, so this mainly matters after a move back to ECS.
- **Known and accepted:**
  - The History screen's never-used line only appears once a second scan exists. It lives in the
    latest-change panel, as the spec says, and the dashboard brief shows the same seats from the
    first scan.
  - About 23 minor review findings were deferred, mostly missing edge-case tests (listed in §7a). None blocks
    launch or changes a figure.

Everything below this section is reference. These steps are the work.

**History, as of 2026-09-27** (the numbered steps below are superseded by the weekend list above;
test counts in them are from that date):

**The 2026-09-27 audit is fully resolved.** Every bug (B1–B27) and decision (D1–D3) is done,
and [`AUDIT-2026-09-27.md`](AUDIT-2026-09-27.md) §0 says how. Left from it: three live-API
checks listed in that §0. A dev database must reconnect once, because the token format changed (B16).

0. **Merged 2026-09-27.** One check remains from the merge decision (still open 2026-09-30, §7):
   - The growth features add one OAuth scope, `admin.reports.audit.readonly` (Gemini activity).
     Google's docs don't classify it. **Check it in the GCP console before launch.** If it is
     restricted, Rule 1 says drop it, and the AI seat view then only lists add-on holders
     (every seat is "not judged").
   - See `FEATURES.md` Batch 4 for what each feature does and its deliberate limits.
1. **Confirm the build is still green** — Docker Desktop must be running first:
   `cd backend && ./gradlew check` and `cd frontend && npx vitest run` (current counts in §0;
   CI now runs the same checks on every push, once GitHub Actions is unblocked). If the backend one fails in a way that looks
   dramatic, **check the Docker daemon before debugging the test** — see §5d.
2. **The launch paths in §6.** They are ordered by what blocks a release, not by effort:
   `sku_price` seed data → a Workspace test domain and a real OAuth round trip → the Marketplace
   listing. The first is research, not engineering, and it gates every honest figure the product
   shows.
3. **Before changing anything non-obvious, read the matching ruling** in `docs/decisions/`.
   Several guards look wrong until you read why they are that way.

**What happened each day:** [`progress.md`](progress.md) is the dated history. This file is
the current state.

**To run the thing:** `README.md` has the prerequisites, the env vars and what happens without
them. `docker-compose.yml` brings up Postgres.

---

## 1. Where this stands in one paragraph

**As of 2026-09-30: built, hardened, deployable as code, never deployed and never run against
real Google.**

- **`master`:** the V1 (engines, persistence, scan pipeline, REST, admin screens), rebuilt on MUI;
  the four growth features (AI seats, history with a weekly rescan, the renewal planner, the
  Security screen; `FEATURES.md` Batch 4); AI insights Phase 1; the savings report PDF; the
  opt-in change digest (off until SES exists); the fixes from both audits (2026-09-27 and
  2026-09-30); the billing-currency setting; the deployment (`Dockerfile`, `infra/lightsail/`,
  live since 2026-10-05; `infra/aws/` kept for a move back); the legal pages, Impressum and
  contact form.
  The `mui-migration` and `growth-features` branches were merged and deleted on 2026-09-27.
- **CI/CD (merged 2026-09-30):** GitHub Actions CI and a tag-triggered Deploy workflow, the
  OIDC bootstrap stack, `release.sh`, and `MigrationSafetyTest`. CI is green on GitHub. Since
  2026-10-05 the Deploy workflow deploys to Lightsail over SSH (`production` environment,
  scoped OIDC role); `release.sh` is kept for a move back to ECS.
- **Scopes:** seven on the wire. The seventh, `admin.reports.audit.readonly`, is **not yet
  confirmed** sensitive rather than restricted; check it in the GCP console (§7).

Coverage is **enforced** at 80% by both builds. **Zero restricted content scopes**, which is what
keeps annual CASA cost at zero. Test counts: §0.

**What gates launch is research and accounts, not engineering.** `sku_price` is seeded for three
SKUs in EUR only, at Google's **annual-commitment** rates (confirmed 2026-10-02 on
`workspace.google.com/intl/en_ie/pricing.html`; the price file, provenance and copy now say so).
For a Flexible tenant they understate cost, and the product says that per plan (§7). Enterprise and Frontline stay
`UNPRICED` and render as "no price", never as a fabricated figure.

**No live Google OAuth round trip has ever been performed**, and **nothing has run on AWS**: no
Workspace test domain, and no stack deployed yet (the account exists; §8). Every Google interaction to date is against the fixture.
That is the single largest unknown in the project.

History, as of 2026-09-27 (test counts are from when each row was written):

| Batch | What it delivers | State |
|---|---|---|
| 1 | The three pure engines, the fake client, the fixture | ✅ merged, 71 tests |
| 2 | Schema, OAuth, repositories, evidence, pipeline, REST, export | ✅ merged |
| 3 | The admin-facing React app, coverage enforcement, release readiness | ✅ merged, 285 backend / 156 frontend |
| — | Frontend rebuilt on MUI | ✅ merged to `master` 2026-09-27 |
| 4 | Growth features: AI seats, history + weekly rescan, renewal planner, account hygiene | ✅ merged to `master` 2026-09-27 |
| — | AI insights Phase 1, savings PDF, change digest | ✅ merged 2026-09-28 |
| — | Pre-launch audit fixes, billing currency, AWS deployment | ✅ on `master` 2026-09-30 |
| — | CI/CD | merged 2026-09-30; CI green on GitHub 2026-10-01, Deploy never run |

**Read the decision records before changing anything non-obvious.**
[`decisions/2026-09-22-batch2-rulings.md`](decisions/2026-09-22-batch2-rulings.md) holds 61 rulings
from the backend batch; [`decisions/2026-09-23-batch3-rulings.md`](decisions/2026-09-23-batch3-rulings.md)
holds the frontend batch's, including why nine tests in this project could not fail when the thing
they named broke. Each ruling records what was decided, why, and what it costs if wrong.

---

## 2. What is in the repo

| Path | What it is |
|---|---|
| `CLAUDE.md` | The product contract. Rule 3 amended 2026-09-21 — see §5. |
| `docs/IDEA.md` | Original research record. Untouched. |
| `docs/superpowers/specs/2026-09-21-licence-reclamation-design.md` | **The V1 design.** |
| `docs/superpowers/specs/` | Later designs: AI insights Phase 1, savings report PDF, change digest email. |
| `docs/FEATURES.md` | The 27-task breakdown across the three V1 batches, plus Batch 4 (growth features: 4 built, 5 reconsidered). |
| `docs/AUDIT-2026-09-27.md` | The 2026-09-27 whole-codebase audit: B1–B27 and D1–D3, all resolved (its §0). The 2026-09-30 pre-launch audit is recorded in `progress.md`. |
| `docs/DATA-INVENTORY.md` | What is stored, where, for how long and why: the factual input for a privacy policy. |
| `docs/legal/` | (final since 2026-10-05, not lawyer-reviewed) privacy policy, terms, support page, DPA and Impressum, served by the app at `/privacy`, `/terms`, `/support`, `/dpa`, `/impressum` as drafts (banner + `noindex`) until every placeholder is filled. Shared operator details in `operator.properties`. Not lawyer-reviewed. |
| `docs/SEO-KEYWORDS.md` | Keyword search volumes (Google Keyword Planner, US and DE), who ranks, the domain decision (`workspaceradar.com`, registered) and the content plan. |
| `docs/GOOGLE-SETUP.md` | Google Cloud, consent screen and Marketplace SDK setup, and the first live connect checklist. |
| `docs/progress.md` | Dated history of each day's work. |
| `docs/screenshots/` | Desktop and phone screenshots of every screen, refreshed 2026-09-25. |
| `docs/superpowers/plans/` | The three batch plans, the AI insights plan and the CI/CD plan. |
| `docs/decisions/` | Controller rulings preserved per batch, plus the scan-history retention decision — **read these before changing a guard or a copy string**. |
| `README.md` | How to run it, the environment variables, the scheduled sweeps, the known gaps, and the expand/contract rule for migrations. |
| `docker-compose.yml` | Local Postgres. |
| `Dockerfile` | The production image (base images from ECR Public). Built and smoke-tested locally 2026-09-30. |
| `infra/lightsail/` | **The live hosting (since 2026-10-05).** `docker-compose.yml` (app + Postgres 16 + Caddy), `Caddyfile`, `user-data.sh`, `init-env.sh`, `deploy.sh`, `check-secret-sync.sh`, and a README with the runbook, the safeguards and the move back to ECS. |
| `infra/aws/` | CloudFormation for `eu-west-1`: `template.yaml` (HTTPS ALB, one ECS Fargate task, encrypted RDS Postgres 16, Secrets Manager, logs, alarms), `bootstrap.yaml` (GitHub OIDC, deploy and execution roles, ECR), `deploy.sh`, `release.sh`, tests (including `hosting_parity_test.py`), README. The app stack was deployed and deleted on 2026-10-05 for cost and is kept for a move back; the bootstrap stack still exists. `cfn-lint` clean. |
| `.github/` | CI (backend, frontend, infrastructure: templates, scripts, `actionlint`, the hosting parity and SSH-access tests; image) and Dependabot (including the Lightsail compose images). The Deploy workflow releases to Lightsail on a `v*` tag. |
| `backend/` | Kotlin + Spring Boot, migrations V1–V13. JaCoCo gate at 0.80 lines wired into `check`. Count in §0. |
| `frontend/` | React + TypeScript + Vite + MUI. Vitest coverage gate at 80 on four metrics. Count in §0. |
| `docs/STATUS.md` | This file. |

---

## 3. Decisions taken at design time (2026-09-21)

Four questions were settled at the start of the session, and they shape everything downstream:

| Question | Decision | Consequence |
|---|---|---|
| Where is the "already drafted" schema / OAuth controller? | **It never existed** — earlier conversational output, never saved | Designed fresh in the spec |
| How far does "first version" go? | **Full vertical slice**, runnable locally, end to end | Backend + frontend + DB in one pass |
| Google credentials? | **GCP project exists, no Workspace test domain** | Everything is built against a fake client; the fixture domain is the regression suite |
| Contract lock (CLAUDE.md §9) | **Model plan type**, show *realisable now* vs *at renewal* separately | `tenant.plan_type`, admin-declared, defaults to showing both |

One architectural choice was then approved: **async scan job with a two-stage paint**
(roster in seconds → dormancy fills in over 10–60s), plus the provenance model described below.

---

## 4. The API findings — read this before touching the code

These came from primary sources today. They are the reason the design looks the way it does.
Do not re-research them; do not design around them from memory.

### 4.1 No Google API exposes what a customer pays

`licenseAssignments` returns `userId`, `productId`, `skuId`, `skuName`, `productName`.
**There is no price field.** The Reseller API `subscriptions.get` *does* return plan type,
seat count and `isCommitmentPlan` — but requires **reseller** credentials. A direct customer
cannot call it against their own domain.

→ Pricing is split: SKU-per-seat and dormancy are **measured**; price is **supplied** from a
maintained list-price table with an admin override. Every figure carries a provenance tag:
`MEASURED` / `LIST_PRICE_ESTIMATE` / `ADMIN_DECLARED`.

→ Same wall means **plan type is admin-declared**, not discoverable.

### 4.2 Activity data is laggy, bounded and windowed

- **Lag:** Accounts report 1–5 days · Gmail/Drive/Calendar 1–3 days · Login events near real time
- **Retention:** ~6 months (the documented 450-day query window is misleading — the data is not there)
- **Window:** `gmail:timestamp_last_interaction` and siblings report interaction only within the
  **preceding 30 days**

→ The freshest usable usage date is roughly `today − 5`, **never `today`**. A scan that asks for
yesterday gets an empty response. **This is the single most likely way the first build silently
reports every seat as dormant** — the spec spends a dedicated guard test on it.

→ A threshold longer than 30 days requires **sampling several report dates** (`S`, `S−30`,
`S−60`…). This sampling is the actual mechanism of the differentiator.

→ ~180 days is the practical maximum threshold.

### 4.3 Sources

- [Licensing API reference](https://developers.google.com/workspace/admin/licensing/reference/rest) ·
  [LicenseAssignment fields](https://googleapis.dev/java/google-api-services-licensing/latest/com/google/api/services/licensing/model/LicenseAssignment.html)
- [Reseller subscriptions.get](https://developers.google.com/workspace/admin/reseller/reference/rest/v1/subscriptions/get)
- [Reports data retention & lag times](https://knowledge.workspace.google.com/admin/reports/data-retention-and-lag-times)
- [Users Usage Report guide](https://developers.google.com/admin-sdk/reports/v1/guides/manage-usage-users) ·
  [Gmail usage parameters](https://developers.google.com/admin-sdk/reports/v1/reference/usage-ref-appendix-a/users-gmail)

---

## 5. Changes made to CLAUDE.md at design time

CLAUDE.md asserted two things that turned out to be false. Both are now corrected in place,
with the original intent preserved:

1. **§1 status block** claimed the schema, OAuth controller, tenant provisioning, listing copy
   and security page were "already drafted in prior work." They were not. Corrected, so a future
   session does not go looking for them.
2. **Rule 3** said to price a seat "from the actual SKU assigned to the seat via the Enterprise
   License Manager." The API cannot do this (§4.1). Rewritten to its implementable form — price
   per *resolved SKU* with a provenance tag — which keeps the rule's real prohibition (never a
   flat assumed per-seat rate) intact.
3. **§9 open questions** — both are now answered and marked as such.

Everything else in CLAUDE.md, including all other rules, is unchanged.

---

> **§5a–§6 are history.** Each is accurate as of its own date; test counts and "open" items in
> them may since have changed. Current state is §0, §1 and §7.

## 5a. Batch 1 is built (2026-09-21/22)

`backend/` holds the three pure engines, the Google client interface, the fake client and the
312+4-seat fixture. **71 tests, 0 failures.** The fixture yields exactly **916.90 EUR** end to end.
Branch `batch1-core-engines`, 11 commits, each task individually reviewed plus a whole-branch review.

**What the reviews caught that the tests did not:**

1. `Money.format()` was locale-dependent — on an `ar`/`fa`/`bn` JVM every euro figure would render in
   non-ASCII digits. Fixed to `Locale.ROOT`; **the plan's own code block was the source**.
2. The dormancy cutoff comparison had no boundary test: flipping `!isBefore` to `isAfter` passed all
   11 tests while turning active seats into euro claims. Proven by mutation, now pinned.
3. **The fixture proved last-login dormancy, not activity dormancy.** Reducing `DEFAULT_SIGNALS` to
   `accounts:last_login_time` alone passed all 62 tests — i.e. CLAUDE.md Rule 2, the whole
   differentiator, had zero integration coverage. Four seats whose only activity is a Gmail or count
   signal now make that mutation fail. **This is the single most important fix of the batch.**
4. `thresholdDays = 180` — the spec's own maximum — sampled past Google's ~6-month retention, which
   would have stamped every seat in every domain `DEGRADED`. Sampling is now capped at 150 days.

### Carry into Batch 2 — decisions and traps (HISTORICAL: all consumed by Batch 2; kept for the reasoning)

- **`seatIdFor` vs the `seat` primary key.** `UUID.nameUUIDFromBytes` gives a seat the same id on
  every scan, while spec §6 scopes `seat` by `scan_job_id`. **The second scan will collide.** The
  determinism is right; the schema is what must change. Decide before writing `V1__init.sql`:
  either `seat` becomes per-tenant with scan-scoped facts in other tables, or the id derivation
  includes the job id. **This is a required spec amendment before Task 9.**
- **Price tie-break.** `PricingEngine` now breaks `effectiveFrom` ties on `source` deterministically.
  A `sku_price` query without an explicit `ORDER BY` would still hand it rows in arbitrary order —
  give that query a deterministic sort or the headline figure varies between runs.
- **`UsageReport.hasData` is `rows.isNotEmpty()`.** A report with a row for one of N users counts as
  "landed". Fine for the resolver's binary question; in the HTTP client it would set `fetchedDates`
  optimistically and mask a partial report. A short report should degrade confidence, not satisfy it.
- **Evidence capture.** `ReclamationCalculator` discards the `UsageReport` objects it fetched, but
  Rule 9 needs them in `scan_evidence`. A recording decorator around `GoogleWorkspaceClient` gets
  this without restructuring the calculator.
- **Carry the reflection guard forward.** The type-based "no unqualified money field" test protects a
  Kotlin data class no admin will ever see. The field that could actually leak an unqualified total
  is the Batch 2 REST DTO, which does not exist yet. Add the same assertion there.
- **Synthetic signal keys.** `determiningSignal` can be `accounts:is_disabled` or
  `accounts:creation_time`, which are not real Reports API columns. The evidence drawer will look up
  a raw response behind them and find none — prefix them distinctly or model a separate reason enum.
- **Partially-priced seats.** A dormant seat with one priced and one `UNPRICED` licence contributes
  money and is counted as fully priced. Real gap in what the admin sees; backlog for Batch 2/3.
- Pin the Gradle wrapper before Batch 2 so the standing "incompatible with Gradle 9.0" deprecation
  warning stops hiding real warnings.

---

## 5b. Batch 2 is built (2026-09-22)

257 tests. A real admin can OAuth a real Workspace domain; the scan persists, records its evidence,
and the fixture's **916.90 EUR** is served over HTTP from Postgres. Committed spend (**533,420**
minor units) publishes at roster-ready, before dormancy runs.

**The 61 execution rulings are in [`decisions/2026-09-22-batch2-rulings.md`](decisions/2026-09-22-batch2-rulings.md)** —
read that before changing anything non-obvious, particularly around `savings_line`, seat identity,
the architecture guards, or the transaction boundaries.

**What the reviews caught that the tests did not:**

1. **A live credential leak.** Spring's `DefaultRestClient` logs the full form body at DEBUG —
   client secret and refresh token — on every token exchange. It surfaced only when the log-leak
   guard was strengthened from INFO to TRACE. That guard had been deferred twice as "merely a
   coverage gap"; it was a blindfold.
2. **CSV formula injection** in an export explicitly designed to be opened in a spreadsheet.
   RFC 4180 quoting looks like a defence and is not.
3. **`savings_line` meant two things at two times** — committed spend after stage 1, reclaimable
   after stage 2 — across the window the UI polls. A reader there would be told they could save
   their whole bill.
4. **A raw evidence recorder built and never wired**, leaving Rule 9 unbacked on the only path
   that matters. No test could catch it: unit tests injected a recorder, the end-to-end test used
   the fake.

### Known issues carried into Batch 3 (HISTORICAL: addressed in Batch 3 except where §5c repeats them)

- **Parked race:** `StaleJobReaper` deletes results before its guarded mark, so a millisecond
  interleave against a 30-minute-old running job could strip a `COMPLETE` job's results. Far
  narrower than the bug it replaced. Fix: mark first, delete only on a successful guarded update —
  but that inverts the delete-before-mark invariant used elsewhere, so decide deliberately.
- **`sku_price` has no seed data.** Still launch-gating, still research. A fresh deploy now returns
  `null` rather than a fabricated €0.00, but real list prices must not be invented (Rule 3).
- **`/seats/{id}/evidence` serves a job-level bundle**, not per-seat rows — `scan_evidence` has no
  `seat_id`. Spec §11's evidence drawer promises per-seat. Decide the component shape before
  building it: rename the route, or give `seat_activity` a reader.
- **No `pricedAt` on `SavingsDto`**, and only the tenant's *latest* job is recomputed after a price
  override. A dashboard left open across an override cannot tell a recomputed figure from a stale
  one. One field now, a redesign later.
- **`SeatDto.unpricedSkuCount` exists but nothing renders it.** Batch 3 decides how a partly-priced
  seat should look.
- The polling hook should carry its own client-side timeout regardless of the reaper.

---

## 5c. Batch 3 is built (2026-09-22/23) — the V1 is complete

Six frontend surfaces, coverage enforcement on both builds, and a release-readiness pass.
Tasks 19–27. Full rulings in `docs/decisions/2026-09-23-batch3-rulings.md`.

| Screen | What it does |
|---|---|
| Connect | The zero-friction entry point; answers the "just use the Admin console" objection on the page. |
| Dashboard | The reconciliation, the two-stage paint, the scan poller. Realisable-now vs at-renewal, never an unqualified total. |
| Seats | The seat-by-seat ledger. Licence **cost**, never a "saving" — realisability belongs to the envelope, not the row. |
| Evidence drawer | The Rule 9 surface. Distinguishes *never fetched* from *fetched but silent*. |
| Settings | Plan declaration, per-SKU price override, CSV export. No control implies removal. |

**Two lessons worth more than the code**, both recorded in the rulings doc:

1. **Nine tests shipped in this project that were structurally unable to fail when the thing they
   named broke** — one hid inside the test written to catch an earlier one, and one inside the
   coverage work written to raise the number. Absence-only assertions, literal-word blocklists, and
   `expect(...).not.toThrow()` on an `undefined` value are the shapes. Mutation evidence is now
   required for any test written to close a guard finding.
2. **The same rule on two screens drifts**, and only a whole-branch view catches it. It happened
   twice: an estimated figure carried its accessible description on one screen but not another, and
   the seats screen ignored the contract-lock qualifier the dashboard honoured — against the KDoc of
   the DTO that carried the fields for exactly that purpose. Shared product copy now lives in
   `frontend/src/lib/copy.ts` so two screens cannot word one fact two ways.

### Known issues carried out of Batch 3

- **Every page load starts a new full-domain scan.** `App` POSTs `/api/v1/scans` on mount and
  `ScanController.createScan` has no idempotency, so a reload or a second tab re-scans. Real Google
  quota exposure at a 300-seat tenant. Parked deliberately: resume/dedupe is a feature with design
  questions (what counts as the same scan; how long a completed one stays viewable), not a merge fix.
- The reaper race, the evidence-route shape and the `pricedAt` staleness from §5b are unchanged.
- ~~`backend/.../api/ApiTest.kt` is 812 lines and wants splitting.~~ **Done 2026-09-25**: six files, one per endpoint, over a shared `ApiTestBase`. See `progress.md`.

---

## 5d. The unverified backend run — RESOLVED 2026-09-23

Five `ApiTest` tests failed on the merged tree and it was genuinely unknown whether that was real
or environmental. **Re-run on a restarted Docker daemon: `BUILD SUCCESSFUL`, 285 tests, 0 failures,
0 errors, 98.81% lines.** Environmental, as suspected — the daemon had wedged mid-run after the
host disk filled, and Testcontainers took every container-backed test down with it.

Kept because the failure mode is worth recognising: **a dead container daemon produces failures
that look exactly like real regressions**, named after real product behaviour ("the fixture
domain's savings figure is served over HTTP as 916_90 EUR"). Check the daemon before debugging the
test. The tell was that all five were the container-backed ones and no other test failed.

---

## 5e. Release hardening — three gaps closed (2026-09-23)

Branch `release-hardening`. Of the four recorded known gaps, the three that were engineering are
closed; the one that is research is not, and cannot be closed by writing code.

| Gap | State | What changed |
|---|---|---|
| 1. `sku_price` has no seed data | **NARROWED** | `ListPriceSeeder` + a traceable price file. 3 SKUs, EUR, annual-commitment plan (confirmed 2026-10-02). See below — what is left is commercial, not code. |
| 2. `StaleJobReaper` race | **CLOSED** | `scan/ScanFailureWriter.kt` — mark first, delete only on a claimed row, one transaction. |
| 3. Frontend not served by the backend | **CLOSED** | `bootJar` now packages `frontend/dist` into `static/`. One runnable artifact. |
| 4. Every page load re-scans the domain | **CLOSED** | `POST /scans` reuses an in-flight or recent job for the same threshold; `force` opts out. |

**Gap 1 is narrowed, not closed, and the difference matters.** `ListPriceSeeder` loads a
maintained, idempotent, fully-traceable price table; Google's published standard
annual-commitment EUR rates for Business Starter/Standard/Plus are seeded, each row carrying its
source page, plan and confirmation date. What is *not* covered, and cannot be fixed by writing code:

- **Enterprise and Frontline have no published per-seat price** — Google says "contact sales".
  Those seats stay `UNPRICED`, an honest "we don't know" rather than a guess.
- **EUR only.** Google's pricing page is geo-localised; a second source disagreed on
  promotional detail, which is what confirmed these pages are volatile and regional.
- **These are annual-commitment rates; flexible costs more per seat** ($8.40 vs $7.00 for
  Starter in Google's USD prices), so for a `FLEXIBLE` tenant the seeded figure **understates**
  cost and saving, and the product says so. No flexible EUR rate is seeded until a person reads
  it off Google's page. The admin override exists for exactly this and takes precedence.

**Someone commercial should check the three numbers against a real Google invoice before
launch.** They were researched from primary sources, not invented — but a published list price
and what a customer actually pays are different things, and only the second makes the savings
figure true for that customer.

**Backend 307 tests, 0 failures, 98.49% lines**, `check` green including the coverage gate.
**Frontend 156**, 99.45% lines. Every new guard carries mutation evidence — the reuse rule's
threshold, status and window filters, the `force` flag, and the reaper's mark-before-delete
ordering each fail their own test and only their own when broken.

**One contract was deliberately inverted, and it is the thing to know here.** Three existing
tests asserted that a failing result-row delete still left a job `FAILED`. That produces exactly
the `FAILED`-with-orphaned-results state the ordering exists to prevent — the guarantee was
self-contradictory, not merely different. It now rolls back and the next sweep retries. README
gap 2 records the reasoning.

**A verification worth repeating.** The first check that the jar serves the UI returned
`200 text/html` — from an unrelated app already holding port 8080. The page title is what caught
it. When verifying a server by hand, assert on something only the right app could return; a
status code alone confirms that *something* answered.

---

## 5f. The last-login divergence count (2026-09-23)

Built in response to the competitive re-check (`CLAUDE.md` §5): the wedge is **not** "we show
euros" — Reach Seats already does — it is that everyone else decides dormancy from
`lastLoginTime`. That difference was a claim in a README and nowhere on the screen.

`SavingsDto.lastLoginMisleadingCount` counts seats this scan judged ACTIVE, **with a recorded
activity signal behind that verdict**, whose last sign-in alone would have put them outside the
window. The dashboard renders one line: *"4 seats are in use but have not signed in recently — a
tool that judged by last sign-in alone would have told you to reclaim them."*

**Why it is worth more than a bigger savings total.** Two tools showing different totals look
like two opinions and the bigger number tends to win. This reframes the question from *whose
number is larger* to *whose number is correct*, and it indicts every last-login competitor using
their own method, on the admin's own domain.

**Two exclusions that each cost us a bigger number, on purpose:**
- **`UNKNOWN` seats** — absence of data. Calling a rival wrong about a seat we cannot judge is
  the same dishonesty in reverse.
- **Too-new seats** — ACTIVE only because they are younger than the window, no activity signal
  at all. In the fixture this is the difference between **7 and 4**. A last-login tool really
  would flag a ten-day-old new hire, and that is a real harm — but "this seat is in use" is not
  a claim we can evidence for them (Rule 9). If that case is worth surfacing it deserves its own
  line, not a quiet inflation of this one.

**A process note worth keeping.** One mutation test in this batch silently did nothing — the
string replacement never matched, the file was unchanged, the suite passed, and it was one step
from being recorded as proof. A mutation test that no-ops is the same false-confidence shape as
the nine blind guards this project has already found. **Assert the mutation target exists before
applying it.**

---

## 5g. The drill-down, and a time bomb that went off overnight (2026-09-24)

**The divergence sentence is now verifiable seat by seat.** *"Show these seats"* opens Seats on
exactly the seats the dashboard counted, and those rows read *"Active · not signed in
recently."* The count, the filter and the per-row flag share one SQL constant,
`LAST_LOGIN_MISLEADING`. That was verified, not just designed: loosening only the filter made the
consistency test fail. The nav's own Seats button clears the filter. Without that, one click on
the sentence would leave every later visit showing four rows.

**A test that passed yesterday failed today, and nothing in the code had changed.**
`ScanOrchestratorTest`'s async test called `start()`, which sampled usage dates from
`LocalDate.now()` against a fixture pinned to 2026-09-16. It worked until the calendar moved the
sample window past the fixture's data, and on 2026-09-24 it failed on every run with
`NO_USAGE_DATA`, which is a correct refusal to judge dormancy from missing data. `start()` now
takes `today` with a wall-clock default, the same pattern `runNow` already used. The assertion now
reports the error code: a bare "expected COMPLETE but was FAILED" doesn't say why.

**While hunting for others, I found one of my own.** The scan-reuse test from 5e POSTed twice and
relied on the second request arriving before the first job's async pipeline failed. With no
stored credentials that happens within milliseconds, and a FAILED job is correctly never reused.
It passed only because the timing happened to go its way. It now seeds the in-flight job directly,
and it still fails when reuse is disabled.

**A permanent CSS guard.** `tokens.test.ts` fails on any `var()` that names an undefined token.
The dashboard's accuracy note had shipped with `var(--border)`, which doesn't exist. Browsers drop
such declarations without any error, so the border never rendered, and jsdom couldn't have
detected it.

**Backend 314, frontend 172**, both gates green.

---

## 5h. Per-seat evidence, and a tenth blind guard (2026-09-24)

**Rule 9 is now delivered per seat.** `/seats/{id}/evidence` used to return the whole job's raw
responses. The seat id only chose which job, so the drawer's *"N raw Google API calls behind
this verdict"* was a job-wide count presented as if it were about one seat. It now returns only
the Google responses that **name this seat** by default. `?scope=job` still gives the whole
scan's bundle. The payoff is clearest on an UNKNOWN seat: its evidence is the Directory and
Licensing rows and **no usage report at all**, which is the literal record of Google never
reporting on it. The drawer now says so, but only when the complete list is on screen, because a
partial page can't prove an absence.

`scan_evidence` has no `seat_id`, since one bulk response serves many seats, so the filter is a
quoted text match on the stored body. **It matches either the email or the Google user id.** The
first version matched email only, on my stated belief that every stored shape carries the email.
It doesn't: the parsed view names users by Google id. That version returned only the Directory
row for every seat, so every seat looked as if Google had never reported on it. The test caught
it by comparing the filter to an independent oracle rather than to its own SQL.

**Then the oracle itself was wrong**, in the vacuous direction. The response body is
`@JsonRawValue`, so addresses arrive as plain quoted strings, and the oracle searched for the
backslash-escaped form. It would have matched nothing, and "equals an empty expected set" can
pass vacuously. The oracle is now fixed and asserts that it is non-empty and selective.

**The tenth blind guard in this project, and I wrote it.** A test named *"one seat's address
never matches inside another's"* still passed with the quoting removed. Every bulk fixture
response names both `bp-active-1` and `bp-active-10`, so a false substring match changed
nothing. It now plants a response that names only `bp-active-10`. The collision it guards
against is the id: `bp-active-1` is a substring of `bp-active-10`, just as a real numeric Google
id `1234` is a substring of `12345`. It now fails when the quotes are dropped.

**Backend 318, frontend 176**, both gates green.

---

## 5i. Disconnect, and why two Rule 8 guards now allow one exception each (2026-09-24)

**Customers can now have their data deleted.** Before this, nothing ever deleted a tenant's data
except raw evidence after 30 days, so no privacy policy could honestly promise erasure. Settings →
*Disconnect this domain…* explains exactly what happens, including that **nothing in Workspace
changes**, and only then offers the one button that acts. It revokes our Google grant first,
because deleting first would destroy the token revocation needs, and then deletes the tenant.
Every table cascades from that row. `DisconnectTest` asks the database for every table with a
`tenant_id` column and checks each is empty afterwards, so a table added later without a cascade
fails automatically. A failed revoke doesn't stop the deletion; the admin is told to finish the
job in their Admin console.

**Two hard-won Rule 8 guards fired, which is what they're for, and both now allow one exact
exception.** Rule 8 is about the customer's *Workspace*. Deleting *our copy* of their data is a
different act, but in a licence tool an unexplained "delete" is exactly the ambiguity the rule
exists to prevent. So:
- **Backend:** exactly one DELETE mapping may exist, `DisconnectController` at
  `/api/v1/tenant`. A `DELETE /api/v1/seats/{id}` added to the same controller still fails.
- **Frontend:** exactly one removal-worded control may exist, with an exact label, reachable only
  after the explanation. A smuggled *"Also remove unused licences"* button still fails.

The rejected alternative: a synonym the guards don't list ("erase", "wipe"). The frontend guard's
own comment names that as the failure it exists to catch.

**Backend 328, frontend 192**, both gates green.

---

## 6. Resume here (as of 2026-09-28; §0 now holds the ordered next steps)

The build is done. What remains is not more code — it is the three things that stand between a
working V1 and a released one, in this order:

**Step 1 — finish `sku_price`.** Launch-gating, and narrowed since this was first written: three
SKUs (Business Starter, Standard, Plus) are seeded in EUR at annual-commitment rates (confirmed
2026-10-02). Still missing are other currencies, flexible-plan rates (the product tells a
Flexible tenant the estimate is likely low) and a check of the three numbers against a real invoice. Rule 3 forbids inventing any
of it. AI add-ons have no published price at all and stay unpriced until an admin declares one.

**Step 2 — get a Workspace test domain and perform a real OAuth round trip.** Everything to date is
fixture-driven. The first live connect is where response-shape mismatches surface, and a free trial
domain de-risks it cheaply. Until then, treat "it works" as "it works against our own fixture".

**Step 3 — the Marketplace listing.** Needs the demo video matching the consent screen (free
sensitive-scope review, ~10 days), and the "just use the Admin console" objection copy, which is
drafted on the Connect screen but not yet in listing form.

**Before any of that, if you are picking this up cold:** read `README.md` for how to run it, then
`docs/decisions/` for why the guards look the way they do. The rulings are not commentary — several
record a decision that will look wrong until you read the reason.

---

## 7. Still open — needs you, not code

Current as of 2026-09-30. Everything that can be built has been. What's below needs a decision, an
account or a person.

- **Terms of service, Privacy policy, Support: three URLs Google requires for any Marketplace
  listing.** Confirmed against Google's listing documentation. None exists, and **this blocks
  launch.** They need the operating entity, a contact address, governing law and a support
  channel, none of which should be invented. **Drafted 2026-09-27 in `docs/legal/`:** privacy
  policy, terms, support page and a GDPR Art. 28 DPA. The facts come from
  `docs/DATA-INVENTORY.md`, and every business or legal choice is a `{{PLACEHOLDER}}`.
  `docs/legal/README.md` lists what only you can fill in. They still need a lawyer's review
  before publishing.
  Erasure is now real (§5i), so the policy *can* promise it, and abandoned accounts now expire
  on their own (auto-disconnect after 12 months with no visit; see the retention item below).
- **A Workspace test domain, and one live OAuth round trip.** Nothing has run against a real
  Google tenant. This is the largest technical unknown, and a free trial domain de-risks it.
- **Flexible-plan EUR prices, and the seeded ones checked against a real invoice.** Confirmed
  2026-10-02: the three seeded figures are Google's **annual-commitment** rates
  (`workspace.google.com/intl/en_ie/pricing.html`, Annual toggle on). The price file, the
  seeder's `source` tag (plus migration V14 for already-seeded rows) and every customer-facing
  note now say so: an annual tenant's estimate matches its plan, a Flexible tenant is told its
  real cost is likely higher. Still open: Google's flexible EUR figures are rendered by
  JavaScript, so a person must read them off the page before any flexible row is added. Enterprise and Frontline have no published price at all and stay `UNPRICED`.
- **Prices in other currencies.** Since 2026-09-30 an admin can declare USD or GBP in Settings;
  every kept scan is repriced, and with no seeded USD/GBP prices each licence then shows as
  unpriced until the admin enters their own rate. Seeding a currency needs that region's
  published page, never a conversion.
- **Classify `admin.reports.audit.readonly` in the GCP console.** If it is restricted, it goes
  (Rule 1), and the AI seats view keeps working with every seat "not judged". **Researched
  2026-09-27: very likely sensitive.** Google's restricted-scope list contains no `admin.*`
  scope (DATA-INVENTORY §1). The console check is still the final word.
- ~~**A retention cap for scan history.**~~ **Done 2026-09-27.** With weekly rescans on by default, "until disconnect"
  grows by about 52 scans per tenant per year (DATA-INVENTORY §5.4). **The options are written
  up in
  [`decisions/2026-09-27-scan-history-retention.md`](decisions/2026-09-27-scan-history-retention.md)**,
  which covers three linked questions: the scan cap, departed employees' `seat` rows and
  abandoned tenants. **Decided and built 2026-09-27:**
  - scans are kept 12 months, always including the latest two COMPLETE scans;
  - seat rows go once no kept scan refers to them;
  - monitoring pauses after 90 days with no admin visit;
  - the domain is auto-disconnected after 12 months with no visit.
  Migration V11.
- **A product name and a domain.** The domain is **`workspaceradar.com`**, registered 2026-10-05
  ([`SEO-KEYWORDS.md`](SEO-KEYWORDS.md)). The product name is **WorkspaceRadar**. `og:url`, the canonical link, `og:image` and any pricing in the JSON-LD are
  deliberately absent from `index.html` until the domain is live and the name is settled.
- ~~**Hosting is decided and built as code, not yet run.**~~ **Live since 2026-10-05 on Lightsail**
  (§0). The instance has no AWS credentials. To turn on AI or email:
  1. Give it a scoped IAM user's keys in `.env`.
  2. For AI: set zero data retention, then `AI_ENABLED=true` (README "Deploying AI insights"), and
     run the live Bedrock checks in §0.
  3. For email: verify the SES sender domain before `DIGEST_ENABLED=true` or `CONTACT_ENABLED=true`.

  Until then the dashboard brief is the template, which is complete on its own, and the digest
  and the contact form are off.

---

## 7a. Optional code backlog: deferred AI-insights minors

Triaged as "defer" by the AI insights Phase 1 reviews (2026-09-27). None blocks launch or
changes a figure. Spot-checked as still open on 2026-10-01. Grouped by kind:

**Missing tests**
- `SeatExplainer`: the "In use." branch for an ACTIVE seat with a null `lastActivityAt`.
- No API test pins that a list row's "why" never has the per-app clause.
- No API test of `atRisk.beforeRenewal` through the endpoint.
- Never-used: the exactly-30-days boundary (29 and 31 are pinned).
- Renewal plan: the at-risk group's `monthlyTotal` / `unpricedLicenceCount` arithmetic, and a
  null group in non-READY states.
- `DECLARE_PLAN` using a renewal-date part.
- A loader/builder failure propagating out of `briefFor`.
- The positive `BedrockBriefWriter` bean path (enabled + `eu-west-1`).
- History: `neverUsedLicenceCount` comes from the latest COMPLETE scan across several scans.
- `/brief` on a PARTIAL scan.
- The price-override brief test edits `savings_line` directly instead of going through
  `SavingsRecomputeService.applyPriceOverride`.

**Tidiness and small efficiencies**
- `SeatController`: hoist `calendar.today()` out of the per-row map.
- `RenewalPlanController.build` reads verdicts twice per request.
- Never-used: the first-seen subquery has no `seat_licence(tenant_id, seat_id, sku_id)` index,
  and is evaluated twice when filtering.
- `RetentionScheduler.pruneBriefAttempts` logs nothing, unlike the other prunes.
- A capped tenant with a matching-hash TEMPLATE brief re-saves the same row on every load.
- `com.licencereclaim.insight` is not in `ArchitectureTest`'s pure-engine list, so
  `BriefFactsBuilder`'s "pure" claim is not enforced.
- `BriefController`'s `textById.getValue` relies on the validator's id-set equality, so a
  divergence would be a 500.
- The `write_brief` tool schema lacks `maxItems: 5` and `additionalProperties: false`.
- `BriefCard` sets state synchronously in an effect (oxlint `set-state-in-effect`).
- `EvidenceDrawer` has two adjacent `signalsState` ok blocks that could merge.
- Test hygiene: the timeout test takes ~4 s (MockWebServer shutdown), and `AiConfigTest`
  assumes sequential JUnit and a shell without `ANTHROPIC_BEDROCK_MANTLE_BASE_URL`.

**Behaviour to watch once Bedrock is live, not fix now**
- AI wording like "no one" or "two-factor" is rejected as a number word, and the brief falls
  back to the template. Watch the rejection rate.
- AWS credential lookup on a cold ECS task runs outside the 8 s AI timeout (§0's live checks). It
  doesn't apply on Lightsail, which uses static keys; it does apply after a move back to ECS.

---

## 8. Environment facts

- GitHub: `OWNER/workspace-licence-reclamation`, **private**, default branch `master`
- GCP project: `workspaceradar` (created 2026-10-05); APIs on, consent screen branded, domain verified in Search Console, 7 scopes (none restricted), web client with the live redirect URI; publishing status In production, not yet verified
- Workspace test domain: **none yet**, the largest remaining unknown. The owner's own Google
  Workspace on `workspaceradar.com` will be the first (planned)
- GitHub Actions: CI green on `master` since 2026-10-01. The budget is $0, so jobs are refused again whenever a month's included minutes run out
- Hosting: **AWS `eu-west-1` (Ireland)**, decided 2026-09-27. **Live since 2026-10-05 on one Lightsail instance:**
  `workspaceradar-web`, static IP 203.0.113.10, encrypted data disk `workspaceradar-data`,
  `infra/lightsail/`. The ECS Fargate + RDS stack (`infra/aws/`) was deployed and deleted that
  day. AI: Bedrock, Claude Opus 5, same region
  (`docs/superpowers/specs/2026-09-27-ai-insights-phase1-design.md`).
- AWS account: **`123456789012`**, which already exists and also hosts other products (ViralMint,
  another project, another project; their stacks are in `us-east-1` and `eu-central-1`). `eu-west-1` was
  empty and there was no GitHub OIDC provider as of 2026-10-02 (another project created one on
  2026-10-03, which the bootstrap stack now reuses). The local CLI runs as the IAM user
  `local-admin-user` (PowerUser plus inline IAM, ECR, ECS and Secrets Manager policies). A
  policy simulation on 2026-10-02 allowed every action the bootstrap and app stacks need. The CLI's
  default region is `us-east-1`, so pass `--region eu-west-1` or `AWS_REGION=eu-west-1`.
  Correction: docs before 2026-10-02 said "no AWS account yet". That was wrong.
- Toolchain, verified working: JDK 21, Kotlin 2.0.21, Gradle 8.10, Node + Vite 8 / Vitest 5, Postgres via
  `docker-compose.yml`. Backend tests need Docker running (Testcontainers).
- Both coverage gates fail the build below 80%; do not lower them to make a build pass.
