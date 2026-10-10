# Project Status — pick-up notes

**Last updated:** 2026-10-10 (backend audit fixes) · **Repo:** https://github.com/OWNER/workspace-licence-reclamation
(private, branch `master`, the only branch)

This file is the **current state**. What happened each day, and why, is in
[`progress.md`](progress.md). Where an older doc disagrees with this one, this one wins.

---

## 0. Where it stands

**Live since 2026-10-05 at https://workspaceradar.com**, on one Lightsail instance in eu-west-1
(~€15 a month with the domains).

- **Hosting:** `infra/lightsail/README.md` is the runbook. Instance `workspaceradar-web`
  (`small_3_0`, eu-west-1a, static IP 203.0.113.10) runs Docker Compose: the app image,
  Postgres 16 and Caddy (Let's Encrypt; `workspace-radar.com` 301-redirects to it).
  - Data, secrets (`.env`) and certificate keys are on an 8 GB attached disk, encrypted at rest.
  - Daily snapshots kept 7 days; logs in the journal kept 30 days; SSH open only from the owner's IP.
  - Alerting emails the owner: Lightsail alarms (status check, CPU credits) and a Route 53 HTTPS
    health check with the CloudWatch alarm `workspaceradar-site-down` (us-east-1).
  - The ECS/RDS stack (`infra/aws/`) was deployed and deleted the same day, for cost, database
    and final snapshot included. It is kept as a template; the bootstrap stack (OIDC roles, ECR)
    still exists.
- **Deploy:** push a `v*` tag, or *Actions → Deploy → Run workflow* on `master`; both deploy to
  Lightsail over SSH. By hand: `LIGHTSAIL_HOST=203.0.113.10 ./infra/lightsail/deploy.sh`.
  Migrations after V13 must be expand-only (`README.md`, "Database migrations and rolling deploys").
- **Built and deployed:** the V1 (Batches 1–3), the four growth features (AI seats, history with
  weekly rescans, renewal planner, Security screen), AI insights Phase 1, the savings report PDF,
  the change digest email, billing currency, the 2026-10-05 money and security features (savings
  banked, paid-but-unassigned seats, mail forwarded outside the domain, edition fit, shared role
  mailboxes), the legal pages, Impressum and contact form, and GA4 analytics (server-side funnel
  events plus a consent banner on the start page). [`FEATURES.md`](FEATURES.md) has what each does.
- **Switched off on purpose:** AI insights (`AI_ENABLED=false`; the instance has no AWS
  credentials), the change digest and the contact form (both need SES, not set up). With AI off,
  the dashboard brief is the template, which is complete on its own.
- **Google:** GCP project `workspaceradar`; seven scopes, none restricted
  (`admin.reports.audit.readonly` confirmed sensitive in the console on 2026-10-05); consent screen
  **In production, unverified** (warning screen, 100-user cap); branding verified. The **first
  live OAuth round trip** ran on 2026-10-05 against the owner's domain: directory, licensing and
  Reports all answered, and the scan stopped correctly on "no usage data" (the domain was a day
  old). **No live scan has completed yet.**
- **Legal pages:** final since 2026-10-05, not lawyer-reviewed (defaults listed in
  `docs/legal/README.md`). Served at `/privacy`, `/terms`, `/support`, `/dpa`, `/impressum`.
- **Prices:** `sku_price` is seeded for Business Starter, Standard and Plus in EUR, at Google's
  annual-commitment rates. A Flexible tenant is told the estimate understates its cost.
  Enterprise, Frontline, AI add-ons and USD/GBP stay unpriced until an admin enters a rate.
- **Tests (2026-10-10):** backend **999**, frontend **509**, both green with the 80%
  coverage gates. CI runs the same on every push.
- **2026-10-10 audit fixes** are merged and **deployed** (`30ba5ec`, CI and the deploy's smoke
  test green; `progress.md`, 2026-10-10). Includes migration V18 (expand-only). Behaviour change: mail
  received no longer counts as use.

## 1. Next, in order

1. **Rescan around 2026-10-09**, when Reports has data for the owner's domain: the first completed
   live scan. Check the raw `scan_evidence` body for the unit of `gmail:timestamp_last_interaction`
   and `drive:timestamp_last_active_usage` (now read by magnitude; Google documents no unit). It also exercises the 2026-10-05 scan stages (forwarding, edition fit) against real
   Google for the first time. Optional: one or two unused trial users, so the demo shows a
   dormant seat with a figure; remove them before the Workspace trial bills on **19 Oct**.
2. **The demo video and Google's verification** (`OAUTH-VERIFICATION.md` has the scope
   justifications and the video script). Removes the unverified-app warning and the 100-user cap.
3. **The Marketplace listing** (`GOOGLE-SETUP.md`): needs the verified app, the listing copy and
   the three legal URLs, which exist.
4. **Billing:** decisions so far are in `progress.md`, 2026-10-05 (Stripe Managed Payments, two
   size tiers). Parked until the feature set is settled; no spec or code yet. Terms §4 and the
   privacy policy need updating, with the 30 days' notice the terms promise, before charging.
5. **SES**, if the contact form or the digest should go on: verify the domain in SES, give the
   instance a scoped IAM user's keys, then `CONTACT_ENABLED` / `DIGEST_ENABLED`
   (`infra/lightsail/README.md`, "Common tasks").

## 2. Needs the owner (nothing here is code)

- Confirm ICANN's domain verification email, and keep `LR_TOKEN_KEY` from Secrets Manager in a
  password manager, if not done yet.
- Accept Google's Cloud data processing terms in the Workspace Admin console.
- Google's **Flexible-plan EUR prices**, read off the pricing page by a person (the page renders
  them with JavaScript; never scale the annual ones up by a guess), and the three seeded prices
  checked against a real invoice.
- A TMview/USPTO trademark search for "WorkspaceRadar".
- A lawyer's review of the legal pages, and how long contact messages are kept.
- Whether to turn on AI insights. If yes: zero data retention, then `AI_ENABLED=true`
  (README, "Deploying AI insights"), then the live checks in §3.
- Ten open Dependabot pull requests. Several are major upgrades (Spring Boot 4, Postgres 18,
  TypeScript 7, Gradle 9, Node 26); take them one at a time, not in a release rush.

## 3. Never verified live

- **Bedrock** has never been called. Once AI is on: one real call from `eu-west-1` returning
  `writtenBy: AI`; account retention mode `none` accepted for Opus 5; the forced-tool response
  shape (`stop_reason` is `tool_use`, the input parses); credential lookup within the 8 s timeout
  (mainly matters after a move back to ECS; Lightsail uses static keys).
- **SES** (digest, contact form) has never sent a message.
- **A completed scan** against real Google (§1 step 1).

Known and accepted: the History screen's never-used line appears only once a second scan exists
(the dashboard brief shows the same seats from the first scan).

## 4. Optional code backlog: deferred AI-insights minors

Triaged as "defer" by the AI insights Phase 1 reviews (2026-09-27). None blocks launch or
changes a figure. Spot-checked as still open on 2026-10-01.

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

---

## 5. The API findings — read this before touching the code

These came from primary sources at design time (2026-09-21). They are the reason the design looks
the way it does. Do not re-research them; do not design around them from memory.

### 5.1 No Google API exposes what a customer pays

`licenseAssignments` returns `userId`, `productId`, `skuId`, `skuName`, `productName`.
**There is no price field.** The Reseller API `subscriptions.get` *does* return plan type,
seat count and `isCommitmentPlan` — but requires **reseller** credentials. A direct customer
cannot call it against their own domain.

→ Pricing is split: SKU-per-seat and dormancy are **measured**; price is **supplied** from a
maintained list-price table with an admin override. Every figure carries a provenance tag:
`MEASURED` / `LIST_PRICE_ESTIMATE` / `ADMIN_DECLARED`.

→ Same wall means **plan type is admin-declared**, not discoverable.

### 5.2 Activity data is laggy, bounded and windowed

- **Lag:** Accounts report 1–5 days · Gmail/Drive/Calendar 1–3 days · Login events near real time
- **Retention:** ~6 months (the documented 450-day query window is misleading — the data is not there)
- **Window:** `gmail:timestamp_last_interaction` and siblings report interaction only within the
  **preceding 30 days**

→ The freshest usable usage date is roughly `today − 5`, **never `today`**. A scan that asks for
yesterday gets an empty response. **This is the single most likely way a scan silently
reports every seat as dormant** — the spec spends a dedicated guard test on it.

→ A threshold longer than 30 days requires **sampling several report dates** (`S`, `S−30`,
`S−60`…). This sampling is the actual mechanism of the differentiator.

→ ~180 days is the practical maximum threshold.

### 5.3 Sources

- [Licensing API reference](https://developers.google.com/workspace/admin/licensing/reference/rest) ·
  [LicenseAssignment fields](https://googleapis.dev/java/google-api-services-licensing/latest/com/google/api/services/licensing/model/LicenseAssignment.html)
- [Reseller subscriptions.get](https://developers.google.com/workspace/admin/reseller/reference/rest/v1/subscriptions/get)
- [Reports data retention & lag times](https://knowledge.workspace.google.com/admin/reports/data-retention-and-lag-times)
- [Users Usage Report guide](https://developers.google.com/admin-sdk/reports/v1/guides/manage-usage-users) ·
  [Gmail usage parameters](https://developers.google.com/admin-sdk/reports/v1/reference/usage-ref-appendix-a/users-gmail)

---

## 6. What is in the repo

| Path | What it is |
|---|---|
| `CLAUDE.md` | The product contract and rules. |
| `docs/IDEA.md` | The original research record. |
| `docs/superpowers/specs/` | Designs: the V1 (`2026-09-21-licence-reclamation-design.md`), AI insights Phase 1, savings report PDF, change digest email. |
| `docs/FEATURES.md` | What is built, feature by feature, with the deliberate limits. Code comments cite its feature numbers. |
| `docs/decisions/` | Rulings from the backend and frontend batches, and the scan-history retention decision. **Read these before changing a guard or a copy string**: several guards look wrong until you read why. |
| `docs/DATA-INVENTORY.md` | What is stored, where, for how long and why: the factual basis of the privacy policy. |
| `docs/legal/` | Privacy policy, terms, support page, DPA and Impressum, served by the app. Operator details in `operator.properties`. |
| `docs/GOOGLE-SETUP.md` | Google Cloud, consent screen and Marketplace SDK setup. |
| `docs/OAUTH-VERIFICATION.md` | Scope justifications and the demo video script for Google's verification. |
| `docs/SEO-KEYWORDS.md` | Keyword research, the domain decision and the content plan. |
| `docs/progress.md` | Dated history of each day's work. |
| `README.md` | How to run it, the environment variables, the scheduled sweeps, the known gaps, and the expand/contract rule for migrations. |
| `Dockerfile`, `docker-compose.yml` | The production image (base images from ECR Public); local Postgres. |
| `infra/lightsail/` | **The live hosting**: compose file, `Caddyfile`, setup and deploy scripts, and the runbook. |
| `infra/aws/` | The ECS Fargate + RDS CloudFormation, kept for a move back; `bootstrap.yaml` (GitHub OIDC, roles, ECR) is still deployed. |
| `.github/` | CI (backend, frontend, infrastructure, image), the Deploy workflow (Lightsail over SSH), Dependabot. |
| `backend/` | Kotlin + Spring Boot, Flyway migrations V1–V17, JaCoCo gate at 0.80 lines. |
| `frontend/` | React + TypeScript + Vite + MUI, Vitest coverage gate at 80 on four metrics. |

## 7. Environment facts

- GitHub Actions: the budget is $0, so jobs are refused whenever a month's included minutes run out.
- AWS account **`123456789012`**, shared with other products (ViralMint, another project,
  another project; their stacks are in `us-east-1` and `eu-central-1`). The local CLI runs as the
  IAM user `local-admin-user`; its default region is `us-east-1`, so pass `--region eu-west-1`.
- AI: Bedrock, Claude Opus 5, in `eu-west-1`
  ([spec](superpowers/specs/2026-09-27-ai-insights-phase1-design.md)).
- Google Workspace on `workspaceradar.com`: Business Starter trial (billing from 19 Oct),
  `admin@` super admin, `contact@` alias; MX, SPF, DKIM and DMARC in Route 53.
- Toolchain: JDK 21, Kotlin 2.0.21, Gradle 8.10, Node + Vite 8 / Vitest 5, Postgres via
  `docker-compose.yml`. Backend tests need Docker running (Testcontainers); if a backend build
  fails dramatically, check the Docker daemon before debugging the test.
- Both coverage gates fail the build below 80%; do not lower them to make a build pass.
