# Feature register

**Spec:** [`docs/superpowers/specs/2026-09-21-licence-reclamation-design.md`](superpowers/specs/2026-09-21-licence-reclamation-design.md)
**Status doc:** [`docs/STATUS.md`](STATUS.md) · **Daily history:** [`docs/progress.md`](progress.md)

What WorkspaceRadar does, feature by feature, with the reason for each and its deliberate limits.
Code comments cite this file by number ("Batch 4 feature 2", "feature 13"), so **the numbers and
headings below are stable: never renumber them.** Everything listed here is built and on
`master`, live at https://workspaceradar.com since 2026-10-05, except Batch 4 features 5–9
(decided against) and anything marked "off at launch".

The V1 was built in three batches (1–3); the growth features came after it (Batch 4). The
step-by-step implementation plans for Batches 1–3, AI insights and CI/CD were deleted on
2026-10-06 once executed; they are in git history (`docs/superpowers/plans/`). The rulings made
while executing Batches 2 and 3 are kept in [`decisions/`](decisions/).

| Batch | Delivers | Tasks / features |
|---|---|---|
| 1 | The euro figure, computed end to end from fixtures | Tasks 1–8 |
| 2 | Real Google data, persisted, behind a REST API | Tasks 9–18 |
| 3 | The admin-facing React app | Tasks 19–27 |
| 4 | Growth features, added after the V1 | Features 1–20 (19 and 20 are the agent, which reshapes the product) |

---

## Batch 1 — Core engines

A traceable savings figure with no database and no network. The fixture domain (312 seats)
yields exactly **916.90 EUR**, asserted to the cent.

| # | Task | Delivers |
|---|---|---|
| 1 | Project skeleton | Gradle + Spring Boot |
| 2 | `Money` value type | integer minor units, no floating point in the money path |
| 3 | **Dormancy engine** | the spec's §8 decision table; absence of data is `UNKNOWN`; mail received is not use (2026-10-10 audit); mail read in a mail app (IMAP/POP) or on the web counts as use, probed first and dropped for a scan if Google refuses the names (2026-11-19) |
| 4 | **Pricing engine** | override → list price → `UNPRICED`, with a provenance tag |
| 5 | **Savings engine** | realisability-qualified totals; no unqualified total exists |
| 6 | Google client + fixture domain | the interface, signal mapper, and the 312-seat regression fixture |
| 7 | Snapshot date resolver | fails loudly rather than reporting a domain as dormant |
| 8 | Reclamation calculator | wires it all together |

Tasks 3, 4 and 5 are the entire differentiator and are pure functions: the highest-value code in
the product and the cheapest to test.

---

## Batch 2 — Persistence, pipeline, OAuth, API

Turns the engines into a service that reads a real Google tenant and serves JSON, with the
evidence endpoint showing the API responses behind every figure.

| # | Task | Delivers, and the guarantee that matters |
|---|---|---|
| 9 | Schema and test harness | Every table in spec §6 (Flyway `V1__init.sql`); money is `bigint` minor units beside a `char(3)` currency; every tenant-scoped table has an indexed `tenant_id` |
| 10 | Tenant provisioning, encrypted credentials | AES-GCM refresh tokens (key from the environment); no token value in any log |
| 11 | Scan repositories | Tenant scoping in the repository layer; **cross-tenant isolation test** (A's scan id as tenant B returns nothing) |
| 12 | Evidence capture and pruning | Every Google request/response in `scan_evidence`, pruned at 30 days; a verdict traces back to the exact response (Rule 9) |
| 13 | HTTP Google client, read-only guard | Directory, Licensing and Reports, paginated with jittered backoff; one contract suite for fake and HTTP clients; `ArchitectureTest` fails the build if any path can reach a mutating Google endpoint (since 2026-10-31, except the three allow-listed calls in `google/write/`, feature 20 of Batch 4) |
| 14 | Stage 1: roster scan | Seats and licences priced at `ROSTER_READY`, before any dormancy work, so a real number appears first (zero friction) |
| 15 | Stage 2: dormancy scan | Snapshot resolution, sampling, verdicts; `COMPLETE` / `PARTIAL` / `FAILED`. All-empty reports are `FAILED`, **never** a domain of dormant seats |
| 16 | Google OAuth | Authorization-code flow, tenant provisioning, silent refresh; a test pins the requested scope set — no restricted scope (Rule 1) |
| 17 | REST API | Spec §10 endpoints; the savings DTO has **no unqualified total field**; every response carries snapshot date and confidence |
| 18 | Export and settings | Seat CSV; plan type, renewal date, per-SKU price overrides (provenance flips to `ADMIN_DECLARED` without a rescan); **no destructive endpoint** (Rule 8) |

**Added to Task 18 on 2026-09-30 (`3e4238a`):**
- **Billing currency.** `PUT /api/v1/tenant/currency` sets the currency of the tenant's Google
  invoice (`EUR`, `USD`, `GBP`; default `EUR`). Every kept scan is repriced in it and overrides in
  other currencies are dropped. A SKU with no list price in that currency becomes unpriced;
  **nothing is ever converted**. Refused with 409 while a scan runs.
- **Committed spend is never a false 0.00.** When nothing on the roster could be priced, "Monthly
  licence spend" shows a dash (dashboard and PDF); when only some could, a line names how many
  seats the total leaves out.

---

## Batch 3 — React frontend

An admin can connect, watch the figure appear in two stages, drill into a seat's evidence, and
correct a price. Task numbers follow the batch-3 plan (19–27), which the commits use.

| # | Task | Delivers |
|---|---|---|
| 19 | Backend readers for the UI | `GET /seats` pagination and the per-seat signals/evidence read |
| 20 | Scaffold and typed API client | Vite + React + TS; types mirror the DTOs, **including the absence of a plain total** |
| 21 | Connect screen | One action; scopes in plain language; the "just use the Admin console" objection answered inline. No email, card or demo booking (Rules 4, 5) |
| 22 | Dashboard | Hero figure at `ROSTER_READY`, refined at `COMPLETE`; snapshot date, confidence, provenance and the realisability qualifier always visible |
| 23 | Seats table | Sortable, filterable; `UNKNOWN` and unpriced seats are first-class, never hidden; counts reconcile with the summary |
| 24 | Evidence drawer — the Rule 9 surface | Per seat, only the Google responses that name that seat; *never fetched* vs *fetched but silent* |
| 25 | Settings and export | Plan type, renewal date, price overrides, CSV. Declaring a plan changes the qualifier and never gates the number |
| 26 | Coverage gates | JaCoCo and Vitest at 80% in both builds |
| 27 | Release readiness | The system booted and driven end to end |

The frontend moved to MUI v9 on 2026-09-25. What the batch-3 reviews caught that the tests
did not (tests that could not fail; one rule worded two ways on two screens, now prevented by
`frontend/src/lib/copy.ts`) is in
[`decisions/2026-09-23-batch3-rulings.md`](decisions/2026-09-23-batch3-rulings.md).

The four gaps carried out of Batch 3 are all closed: list prices are seeded (`ListPriceSeeder`,
three Business SKUs in EUR at annual-commitment and, since 2026-10-10, Flexible rates, picked by
the tenant's declared plan — CLAUDE.md §9 has what is still open), a
recent scan is reused within `scan.reuse-window` instead of rescanning on every load, the backend
serves the built frontend, and evidence is per seat (`63926c0`).

---

## Batch 4 — Growth features (post-V1)

**Why this batch exists.** The V1's value is one-shot: an admin connects, sees the idle-seat
figure, removes the seats, and has no reason to return or keep paying. The 2026-09-25 market
research found that admins pay per seat, per year, for tools they use continuously (GAT Labs
€16–48/user/year, Patronum $8/user/year), and that nobody charges much for a one-off report. So
this batch adds value that recurs, and aims the differentiator (real activity joined to real
price) at more of the Workspace bill.

| # | Feature | Status | In one line |
|---|---|---|---|
| 1 | AI seat utilisation | Built 2026-09-25 | Who holds a paid AI add-on and whether they use Gemini in Workspace apps |
| 2 | Continuous monitoring and history | Built 2026-09-25 | Weekly rescans, what changed since the last scan, licences released since joining |
| 3 | Renewal planner | Built 2026-09-25 | For annual-plan tenants: days to renewal and which seats to release first |
| 4 | Security hygiene | Built 2026-09-25 | 2SV, admin roles, third-party apps, password strength, from data we already read |
| 5 | Per-user edition downgrade | Not building | Business editions cannot be mixed in one organisation |
| 6 | Recovering "shadow AI" purchases | Not building | Not company spend: employees pay with their own card |
| 7 | Gmail/Drive content features | Not building | Restricted scopes (annual CASA cost), and GAT's home ground |
| 8 | Automated licence removal / offboarding | Not building | Needs write scopes and breaks Rule 8. *Automatic* removal stays out; removal on the admin's explicit approval is the agent's step 2 (feature 20) |
| 9 | Other SaaS platforms | Not building | A different company; dilutes the Marketplace position |
| 10 | Savings report (PDF) | Built 2026-09-28 | The figure, its qualifiers and the named dormant seats, for the approver who never logs in ([spec](superpowers/specs/2026-09-28-savings-report-pdf-design.md)) |
| 11 | Change digest email | Built 2026-09-28, **off at launch**; **deleted 2026-10-28**, replaced by the agent's `CHANGES` routine (feature 19) | Opt-in email when a weekly rescan finds newly dormant seats or released licences; counts only, no names ([spec](superpowers/specs/2026-09-28-change-digest-email-design.md)) |
| 12 | Savings banked | Built 2026-10-05 | Released licences as money saved, qualified by plan |
| 13 | Paid but unassigned seats | Built 2026-10-05 | Seats on the invoice that no one is assigned |
| 14 | Mail forwarded outside the domain | Built 2026-10-05 | Who forwards mail to which outside domain |
| 15 | Wrong plan for the whole domain | Built 2026-10-05 | Is the domain on a bigger Business edition than it needs |
| 16 | Shared mailboxes on paid seats | Built 2026-10-05 | Role addresses on a paid seat that a free Group or alias would serve |
| 17 | AI insights, Phase 1 | Built 2026-09-28; **the AI wording is off at launch** | Per-seat "why", at-risk and never-used seats, and the dashboard action brief ([spec](superpowers/specs/2026-09-27-ai-insights-phase1-design.md)) |
| 18 | Billing (WorkspaceRadar Paid) | Built 2026-10-10, dark | The number stays free; the paid plan unlocks scans any time, rescans, history, AI seats and exports ([spec](superpowers/specs/2026-10-10-billing-design.md)) |
| 19 | The agent, step 1 | Built 2026-10-28, **on in production since 2026-10-31** (`AGENT_ENABLED`, `false` by default in the code) | Findings, proposals, routines and the weekly briefing email; Home, Activity and the agent's Settings; nothing executes in step 1 ([spec](superpowers/specs/2026-10-28-workspace-agent-design.md)) |
| 20 | The agent, step 2 (approved actions) | Built 2026-10-31, **on in production since 2026-10-31** (`AGENT_ACTIONS_ENABLED`, `false` by default in the code); no Google write has run live yet | Release a licence or suspend a user on the admin's approval, with a fresh check, Google's calls kept verbatim, undo, approve all, the write scope requested incrementally |

### 1. AI seat utilisation

- **Every other licence product (2026-11-19):** Archived User, Vault, Voice, AppSheet and eight more are read per product; `ADDON_ON_IDLE_SEAT` flags one on a dormant, suspended or archived seat (not in the idle figure), with an approved release or a review; archived accounts are listed on People and Home.
- **Archived User instead of release (2026-11-19):** a REVIEW on a suspended seat, priced only by the admin's own Archived User rate (Settings), with no figure of its own.

- **Delivers:** every seat holding a paid AI add-on, and whether that person used Gemini in
  Workspace apps within the window, joined to the add-on's cost.
- **Data:** add-on holders from the Licensing API. AI add-ons are **their own products**, not
  SKUs under `Google-Apps`: `101047` ("Gemini", incl. SKU `1010470009` AI Expanded Access) and
  `101068` ("Gemini Business"), confirmed from Google's raw product/SKU table on 2026-09-25.
  Activity from the Reports **activity** log `gemini_in_workspace_apps` (from 2025-06-20, 180-day
  history), requested only when someone holds an add-on.
- **Scope:** `admin.reports.audit.readonly`, classified sensitive, not restricted (Rule 1; see
  `docs/OAUTH-VERIFICATION.md`).
- **Deliberate limits:**
  - *No activity* is claimed only when the log was actually fetched; otherwise the seat is
    **not judged**, never "unused" (`ai/AiSeatEngine.kt`: `IN_USE` / `NO_ACTIVITY_IN_APPS` /
    `NOT_JUDGED`).
  - The log covers Gemini *inside Workspace apps* only, so the UI says "no Gemini activity in
    Workspace apps", never "unused" (NotebookLM or the Gemini app may still be in use).
  - AI add-ons have no published list price: `UNPRICED` until the admin declares a rate. Their
    cost is its own figure, never added to licence savings.
  - `scan/AiSeatStage.kt` is isolated: it can never fail a scan or move the savings figure.

### 2. Continuous monitoring and history

- **Delivers:** a scheduled background rescan per tenant with the stored refresh token; "what
  changed since the last scan" (newly dormant, returned to activity, released); and **licences
  released since the first scan**, with their monthly value (History screen).
- **Rule 9:** "released" is only claimed from our own data: a licence on a dormant seat in one
  finished scan and absent in the next. Nothing is inferred from a failed scan
  (`history/ChangeEngine.kt`, pure; UNKNOWN is never a transition; a threshold change suppresses
  dormancy transitions but not releases).
- **Partial scans** (changed 2026-10-13): History compares COMPLETE and PARTIAL scans alike, because
  a domain whose Gmail data stayed partial for a week would otherwise never have had one. A
  dormancy transition needs a HIGH-confidence verdict on both sides (a DEGRADED one rests on
  missing or partly landed reports). A release needs only the licence list, which a usage-report
  gap does not touch, plus the earlier scan's dormant verdict. Elsewhere, absence of activity is
  read only from fully landed data: never-used licences need a scan whose every sampled report
  landed in full, and the shared-mailbox check counts a zero only on a fully landed date.
  Retention keeps the two newest finished scans, and a scheduled PARTIAL scan can send the change
  email.
- **Scheduling** (`scan/MonitoringScheduler.kt`, hourly sweep): rescans when monitoring is on, a
  credential is stored, the tenant has scanned before, nothing is in flight, and the last scan of
  any outcome started more than `monitoring.interval` (7 days) ago. A failed scan counts as last,
  so a revoked token is retried weekly, not hourly. Monitoring pauses after 90 days without an
  admin visit ([retention decision](decisions/2026-09-27-scan-history-retention.md)).
- **Deliberate limit:** "never two scans at once" holds for the sweep (`createIfIdle`, under a
  per-tenant advisory lock), not for an admin's deliberate click.

### 3. Renewal planner

- **Delivers:** for an `ANNUAL_COMMITMENT` tenant with a renewal date, the days remaining and the
  dormant seats ordered by what releasing them saves at renewal (biggest first; at equal price,
  HIGH confidence first; unpriced last), plus a CSV for the renewal conversation. Shown on the
  Dashboard.
- **Deliberate limits:** never shown to a non-annual tenant, never without a renewal date (it asks
  for one). Its total *is* `SavingsEngine.realisableAtRenewal`, so no figure appears that is not
  already in the savings envelope. An annual tenant is priced at the annual-commitment rates, so
  on this annual-only plan the estimate matches the plan; the CSV says which list price it used.
- **Scheduled releases (2026-11-21, branch `scheduled-actions-2026-11`, not merged):** a seat whose release is scheduled says
  "Release scheduled for {date}", the CSV gains `scheduled_for` (the schedule as it stands at the export), and with an open
  release realisable at renewal the planner offers "Schedule these releases for {renewal − 7}", which opens the existing
  Approve-all dialog with that date chosen (feature 20, Scheduled approvals).

### 4. Security hygiene

- **Delivers:** per seat and in aggregate, from the Accounts usage report under a scope we
  already hold: 2SV enrolled/enforced, admin roles, authorised third-party apps, password
  strength and length compliance, less-secure-app access (Security screen).
- **Deliberate limits:** hygiene facts, not alarms (a test forbids alarm vocabulary); a complement
  to the licence view, not a security suite. Every fact is tri-state: a missing parameter is
  unknown, never compliant or non-compliant; an empty report is `UNAVAILABLE`. Unrecognised
  password labels are shown verbatim as "Unknown (Google: …)".
- **Admin changes (2026-11-19):** Google's admin audit log, 42 named events, on a Security timeline (30 days, or each group's window) and as a template-only briefing part; automated events are shown, never counted; setting values are never kept.
- **Hygiene extras (2026-11-20, built, not deployed;** [spec](superpowers/specs/2026-11-20-hygiene-extras-design.md), rulings 400 onwards in
  [decisions/2026-11-20-hygiene-extras-rulings.md](decisions/2026-11-20-hygiene-extras-rulings.md)**):** no new scope, no new write.
  - *Admin accounts:* a table of every active admin with how sign-in is protected (Google's `is_2sv_protected` and enrolled passkey and
    security key counts, optional keys probed first), which second steps their sign-ins used in 30 days (the `login` log's
    `login_success`, at most 25 admins), and, for super admins only (at most 20), whether a recovery email and phone are set, presence
    only: the value is reduced to yes/no inside the client and is in no table, log, evidence row or DTO. Findings `ADMIN_NO_PASSKEY`
    (both counts known zero, 2SV not known off or unprotecting) and `SUPER_ADMIN_NO_RECOVERY` (both known absent), each with a review.
  - *Mail authentication:* the primary domain's MX, SPF, DMARC (with the parent walk) and DKIM under Google's default selector, from
    public DNS (dnsjava on the hosting provider's resolver, 15 s per scan); one `MAIL_DNS_GAP` finding per domain with a review
    linking Google's guide for the first gap. SERVFAIL or a timeout is unknown, never a gap, and never resolves the finding.
  - *Flagged by Google:* the ten account warnings of the `login` log (leaked password, hijacked, spam, other disablement, a
    government-backed attack, suspicious sign-ins, a suspicious session), 180 days, on Security and as a template-only `FLAGGED`
    briefing part ("in case you missed it"); never a finding, never an admin change. The leaver checklist names a disablement.
  - *Apps with access to your users' data:* Google's customer report `accounts:authorized_apps` (names and user counts, never who),
    parsed defensively: an odd shape is "Could not read", never "no apps".
  - **Deliberate limits:** no SMS-only finding (Google says what was used, not what is enrolled); SPF includes, the lookup limit,
    DNSSEC, other DKIM selectors and secondary domains are not checked; no Alert Center; the app list's real payload is unseen.

### 5–9. Not building

- **5. Per-user edition downgrade.** Google does not allow mixing Business editions in one
  organisation, so a per-user recommendation could not be acted on. (Feature 15 answers the
  question that *is* actionable: the whole domain's edition.)
- **6. Shadow AI purchases.** User-initiated AI Expanded Access purchases (April 2026, US/Canada)
  are paid with the employee's own payment method: not company spend to recover.
- **7. Content features.** Reading Gmail or Drive content (sharing audits, DLP) needs restricted
  scopes and an annual CASA assessment ($500–4,500), and competes with GAT's full suite.
  Sharing *history* is read from the Drive audit log under the held audit scope (feature 24), with no Drive scope and no file
  names; a current sharing inventory still needs a restricted scope.
- **8. Automated removal / offboarding.** Requires write scopes, contradicts Rule 8, and is
  CloudM's, Patronum's and GAT Flow's territory.
- **9. Other platforms.** Reach Seats' path. A different product and company, and it dilutes the
  Workspace Marketplace position.

Revisit any of these only if its reason stops being true.

### 10. Savings report (PDF)

The admin who runs the scan is rarely the one who approves releasing licences. One PDF makes the
case on its own: the figure with its qualifiers, the named dormant seats, and the lines from
features 12, 13, 15 and 16. Nothing in it may overstate what can be saved once detached from the
UI (Risk 1, Rules 3 and 9).

### 11. Change digest email — off at launch; deleted 2026-10-28

Opt-in email when a weekly rescan finds newly dormant seats or released licences: counts only,
no names, one-click unsubscribe. Off (`DIGEST_ENABLED=false`) until an SES sender domain is
verified; it has never run live, and the legal pages do not mention it while it is off.

**Deleted 2026-10-28** with agent step 1 (feature 19): the package, `digest_outbox`, the two
tenant columns (contract migration V25), the controller, the History switch and the
`DIGEST_*` settings. The agent's `CHANGES` routine sends the same kind of email, with the
digest's trigger conditions plus "a finding was created or resolved by this scan". Ruling:
[decisions/2026-10-28-agent-step1-rulings.md](decisions/2026-10-28-agent-step1-rulings.md) #2.

### 12. Savings banked

"Saved with WorkspaceRadar" on the dashboard and in the PDF: licences released since joining
(feature 2), as money saved, qualified by plan — Flexible: from the release; annual: from the
renewal on or after each release; undeclared plan: **no claim**. Includes a day-prorated estimate
so far (`history/BankedSavingsCalculator.kt`).

### 13. Paid but unassigned seats

The Licensing API shows who is assigned a licence, not how many the invoice pays for. So the
admin enters the seats on their invoice per licence (Settings, `V15`), and the difference is
costed per licence (`savings/UnassignedSeatsCalculator.kt`). Annual plan: money to drop at
renewal. Flexible: **no money claimed**, since Google bills per user. Dashboard card and
PDF line, kept apart from the idle-seat figure.

### 14. Mail forwarded outside the domain

Login audit event `email_forwarding_out_of_domain` over 180 days (existing
`admin.reports.audit.readonly` scope): who turned forwarding on, to which outside domain, when
(`scan/ForwardingStage.kt`, `V16`). Only the domain is stored; the raw evidence has the
address's local part blanked. Security screen card; "couldn't check" never reads as "nobody".

- **Leaver checklist (2026-11-19):** each suspended, still-licensed or departed seat's offboarding steps as the admin log shows them (Seen, Not seen, Unknown), on People and on its proposal; the restore countdown for a deletion.

### 15. Wrong plan for the whole domain

Customer usage report `accounts:used_quota_in_mb` (retried up to 2 days back) and Vault audit
use over 180 days: the cheapest cheaper Business edition whose pooled storage keeps 20 % headroom
(`savings/EditionFitEngine.kt`, `V17`). Vault use keeps Plus; mixed editions and unknowns are
not judged; Meet recording and meeting size are listed as checks for the admin. Dashboard card
and PDF line.

**Storage pressure (2026-11-20, built, not deployed):** a line on Home where the edition card sits, from Google's own counts of
users by storage use (`accounts:num_users_used_quota_*`, a customer report request of its own) and the pool of the domain's one
Business edition: shown when 80 % or more of the pool is used or anyone is at 80 % of their quota. Inside the edition card, a
recommended move with users near their quota carries a caveat. No per-user storage is read; not a finding, not in email.

### 16. Shared mailboxes on paid seats

Active, unsuspended seats named for a role (English and German words; "admin" excluded) that
receive mail but created no Drive file and sent no Chat message on any sampled date: a free
Google Group or alias would do. Computed from stored scan data, priced at read time
(`savings/SharedMailboxEngine.kt`). Dashboard card and PDF line. **A suggestion, never a
verdict**: mailbox delegation is only visible behind a restricted scope.
Since the 2026-10-10 audit, mail *received* no longer makes a seat ACTIVE (it is passive: a
leaver's inbox keeps receiving newsletters). The count is still fetched for this check, so a
role inbox is listed here only when something else (a sign-in, mail sent) keeps it ACTIVE; one
that nobody signs in to is now an idle seat instead, and counted once, there.

### 17. AI insights, Phase 1

- **Never signed in (2026-11-19):** a dormant or never-used seat Google marks as never claimed (`agreedToTerms` false, no use) says so; People has a Never signed in tag and filter. A supporting fact, never a verdict.

**Code computes, AI explains.** Every figure, verdict and date comes from deterministic code; a
model only words facts already computed, and a validator checks its output number by number.
- **Per-seat "why"**: a template sentence on the seat list (no model).
- **At-risk seats**: seats still active (HIGH confidence) whose last activity is more than 30
  days before the snapshot, plus a renewal-planner group for them, with the money's provenance
  shown (no model).
- **Never-used new licences**: priced per (seat, SKU) pair (no model).
- **Dashboard action brief**: facts and links from code; Bedrock (Claude Opus 5, pinned to
  `eu-west-1`) writes the wording when `AI_ENABLED=true`. Any failure, and every request while AI
  is off, shows the template brief. A daily AI cap per tenant is atomic.

**Off at launch:** `AI_ENABLED=false`, so only the template brief is shown; no Bedrock call has
run live. The checks to make when switching it on are in the spec §8 and `docs/STATUS.md`.

### 18. Billing (WorkspaceRadar Paid) — built, dark

Stripe Managed Payments (Link is the merchant of record). **The number stays free:** connecting,
one full scan every 30 days, the savings figure and the seat list. **Paid** (EUR 5 a month or
EUR 50 a year up to 25 licensed users, EUR 15 or EUR 150 from 26) unlocks scans any time, weekly
rescans and the change email, History, AI seats and the three exports. The server picks the tier
from the latest scan and moves it at renewal (`proration_behavior=none`). Settings → Plan upgrades
and opens the Stripe portal; locked features show one short card with Upgrade; the server answers
402 as the backstop. Disconnecting ends the subscription with the period paid, or at once if a payment is overdue. Webhooks are signed,
idempotent and re-fetch the subscription. Off until `BILLING_ENABLED=true` and
`BILLING_CHARGES_FROM` (spec `superpowers/specs/2026-10-10-billing-design.md`).

### 19. The agent, step 1 — built, on since 2026-10-31

The product becomes an agent for the Workspace admin: it watches the domain, briefs by email,
proposes actions with their euro effect, and acts only on explicit approval (step 2). Step 1
builds everything except the acting ([spec](superpowers/specs/2026-10-28-workspace-agent-design.md)
§11; rulings in [decisions/2026-10-28-agent-step1-rulings.md](decisions/2026-10-28-agent-step1-rulings.md)).

- **Delivers:**
  - *Findings* (`agent_finding`): after every finished scan, one pure producer per existing
    feature turns stored results into findings (dormant and suspended-still-licensed seats,
    never-used licences, at-risk before renewal, unused AI add-ons, unassigned seats, shared
    mailboxes on paid seats, an oversized edition, outside forwarding, 2SV gaps, admin roles,
    third-party apps, new users, users gone), each with its figure and provenance where it has
    one. Resolved by code when a later scan no longer shows them; the admin can snooze or ignore.
  - *Proposals* (`agent_proposal`, `ProposalRules`): release a licence (one per licence, priced
    per licence), suspend a user, and `REVIEW` with an Admin console link and "I did this". Only
    `HIGH`-confidence, priced, non-admin seats; 14-day expiry; a declined proposal is not
    re-proposed for 90 days; "never" teaches an ignore rule. **Approve is refused** in step 1; step 2 (feature 20) executes it.
  - *Routines* (`agent_routine`): the weekly briefing (Monday 07:00 in the tenant's zone),
    `CHANGES` after a scheduled rescan, the renewal countdown (90/30/7 days) and a monthly
    statement. All **off until the admin switches one on** (paid); one free *sample briefing* goes
    to the connecting admin after their first own scan, once per tenant, naming nobody.
  - *The briefing*: four parts (the number, what changed, what I propose, watch list) from
    `BriefingFacts`, written by a template that is complete on its own; with `AI_ENABLED`, Bedrock
    rewrites the headline and lead sentences under `BriefingValidator`, from facts with no names
    in them. Every email says which scan it is from; a stale scan sends one "rescans are paused"
    notice instead.
  - *Sending* (`agent_message`, `AgentMessageSender`): Amazon SES in `eu-west-1`, at least once,
    with `List-Unsubscribe` one-click; unsubscribe turns every routine off for that address.
  - *The app*: react-router; **Home** (the agent's lead with the figure, proposal cards, what
    changed, watch list), **Activity** (every email sent, with its text; a Proposals tab, open and
    decided), the agent's part of **Settings** (routines, names in email, time zone, the
    preference list), `/p/{id}` deep links from email, a *propose* menu on seat rows.
  - *Sessions in Postgres* (Spring Session JDBC, V26): a deploy no longer signs admins out.
- **Deliberate limits:**
  - **No execution in step 1.** Step 1 contained no Google write; approving was refused
    (`ACTIONS_UNAVAILABLE`). Step 2 (feature 20) adds execution, off until
    `AGENT_ACTIONS_ENABLED=true`. No reply-by-email (step 3), no signed approval links (step 3),
    no conversation (step 4).
  - **Names in email are off by default.** Emails carry counts, figures and anonymous seat
    descriptions; every button opens the app. The admin may switch names on in Settings
    (recorded with who and when); the sample briefing never names anyone either way.
  - **English only**; no `LANGUAGE` preference yet.
  - **No quiet hours** yet.
  - **The monthly statement and the renewal countdown use the weekly briefing's template**; their
    own bodies (banked savings with the PDF, the renewal planner's list) are still not built (step 2 shipped without them).
  - The `Message-ID` is stored on every message but not yet sent as a header (step 3, for reply
    matching).

### 20. The agent, step 2 — approved actions, built, on since 2026-10-31

The agent acts, and only on the admin's explicit approval of that specific change. The app now
releases a licence or suspends a user, after a fresh read of the seat, and keeps Google's
request and answer verbatim ([spec](superpowers/specs/2026-10-28-workspace-agent-design.md) §4, §5;
rulings in [decisions/2026-10-31-agent-step2-rulings.md](decisions/2026-10-31-agent-step2-rulings.md)).
Off until `AGENT_ACTIONS_ENABLED=true` (which needs `AGENT_ENABLED=true`); both are on in production
since 2026-10-31, and the write scope's incremental grant ran live on the owner's tenant, but no
Google write has run live yet (no test user on the domain).

- **Delivers:**
  - *Execution* (`agent/ActionExecutor`): Approve on a proposal stores the approval and returns;
    the executor then checks, in order and under the tenant lock, that the approval is live and
    unexpired, that the newest finished scan is at most 8 days old, that the tenant is under the
    daily rate, and that the grant holds the scope the write needs; it claims the approval (the
    evidence row), and if the seat is gone, a finding has resolved or the licence's product is
    unknown the action is `SKIPPED_CHANGED` there. Outside the lock it makes a **fresh read from
    Google** (if the seat no longer looks as the proposal says the action is `SKIPPED_CHANGED`
    and nothing is written), then writes. Only these calls exist (`google/write/`): `DELETE` a licence
    assignment, `POST` a licence assignment (the undo of a release) and `PUT` a user's
    `suspended` flag; since 2026-11-21 a fourth, `POST` a data transfer (§30, behind `DATA_TRANSFER_ENABLED`). An approval the checks hold stays `APPROVED` with a reason
    (`SCOPE_REQUIRED`, `RATE_LIMITED`, `SCAN_STALE`, `UNKNOWN_OUTCOME`) and is looked at again.
  - *The evidence row* (`action_evidence`, V29): per attempt, the seat, SKU and product, the
    precondition read and the write verbatim with Google's status and response, who approved and
    when, the outcome. Kept 365 days.
  - *Undo*: a done release is put back (`REASSIGN_LICENCE`) for 14 days while nothing later touched
    that licence, a suspension is lifted (`UNSUSPEND_USER`) while nothing later touched the seat and
    no later scan has shown it unsuspended (ruling 41). An undo is its own approved proposal
    and its own evidence row, from one click after a confirm dialog; it is never gated by the paid
    check.
  - *Approve all*: `POST /proposals/approve-all` takes an explicit list of ids (up to 200), so
    the list the dialog shows is exactly what is approved; execution is sequential and stops at the
    first failure, the rest stay approved for a retry. The dialog's total says when the plan lets
    the admin have the saving.
  - *Suspensions are off since 2026-11-03* (`AGENT_SUSPENSIONS_ENABLED`, default `false`, ruling 91), until Google has verified the scope below; nothing proposes, approves or runs one, and the Propose menu and Settings do not mention it.
  - *The incremental scope*: releasing and re-assigning need nothing new (`apps.licensing`, held
    since connect). A suspension needs `admin.directory.user`, requested at the moment of the
    first approval through `GET /oauth2/grant`, with `include_granted_scopes=true` and a login hint,
    from a signed-in session, accepted only from the same Google account and domain as the
    connection. The connect screen still asks for the same seven scopes.
  - *The app*: the Approve dialog states the plan effect (annual commitment or flexible) before
    the admin confirms, and the card polls until Google has confirmed; holds and failures are
    in plain words; Home's **Done recently** (last 7 days, with Undo); the Activity **Actions**
    tab, which shows the two Google calls verbatim; the Settings line on the permission.
  - *The copy*: "today the app only reads" became the approval promise (the app changes nothing
    without the admin's approval of that specific change, and logs every change it makes) on
    Connect, `index.html`, the Security screen, the FAQ, the guide, `llms.txt` and the legal pages.
    True with actions off and on.
  - *The build guard*: `ArchitectureTest` allow-lists exactly the mutating calls (three in step 2, four since the data transfer
    of 2026-11-21) and lets
    only `agent/ActionExecutor.kt` reference the writer; a test proves the deny rule still fails
    on a synthetic offender.
- **Deliberate limits:**
  - **Execution is asynchronous.** One action thread runs a tenant's approvals right after the
    click and again on a 60-second sweep (`AGENT_ACTION_SWEEP_INTERVAL_MS`), which also reaps a
    claim left running for over 30 minutes (one execution takes 9 at the very worst: the writer
    waits at most 30 s for a `Retry-After`), and a reaped claim is never overwritten by an answer
    that arrives after it.
  - **50 actions per tenant per 24 hours**, then `RATE_LIMITED` until room frees.
  - **No action on a stale scan** (older than 8 days): `SCAN_STALE`, with no new scan triggered.
  - **`UNKNOWN_OUTCOME` is never retried.** If a write may have left and no answer came back
    (a 5xx or a timeout), the next scan that started after the action finished settles it from
    what Google shows.
  - **No rescan after an action** (quota). The finding stays until the next scan resolves it;
    Done recently covers the gap.
  - The renewal countdown (offered since 2026-11-05: 90, 30, 16 days before renewal) and the monthly statement's own bodies are not built.
  - Reply-by-email is step 3b; conversation is step 4.
- **The action log as CSV (2026-11-20, built, not deployed):** `GET /api/v1/agent/actions.csv`, "Download CSV" on Activity's Actions
  tab when it has rows. Every `action_evidence` row of the tenant, newest first, at most 10,000 with a truncation line; the list's
  columns and words (`ActionText.title`, pinned to the frontend's by a shared fixture), decimal amounts, HTTP statuses but never
  Google's bodies (they stay under Details), UTF-8 with BOM, CRLF, every field through `csvEscape`. 404 with actions off; not a
  paid feature (ruling 426), as undo is never gated.
- **Scheduled approvals (2026-11-21, built on `scheduled-actions-2026-11`, not merged, not deployed):** an approval may carry a
  date ([spec](superpowers/specs/2026-11-21-scheduled-actions-design.md), rulings 600–652, migration V47). Approve offers
  Now, "The week before renewal" (annual plan, figure realisable at renewal) or a date from tomorrow to the day before renewal
  (annual) or 90 days (otherwise). The action is due at 06:00 in the tenant's zone and runs through the same executor, fresh
  reads and evidence row, which records the date. Nothing reaches Google before then.
  - *Before the date:* each scan judges the row again with the claim's own skip rule. A resolved finding, a seat gone, or a seat
    that became an admin or active ends it `SKIPPED_CHANGED`, with an evidence row and no Google call. A plan or annual renewal
    date change holds it `PLAN_CHANGED` until the admin confirms the date.
  - *On the day:* past a 72-hour window (cut at the renewal) it is held `SCHEDULE_MISSED`, never run late. A lapsed paid plan
    holds every approval but an undo `NOT_PAID`.
  - *Changing it:* Change date, Run now (the evidence then carries no date) and Withdraw, under the tenant lock. Limits are 50
    per date and 200 waiting.
  - *Where it shows:* Home's Scheduled section, the card's chip and holds, Activity's "Scheduled for …" line, and the action CSV's
    last column `scheduled_for`. The weekly briefing's `SCHEDULED` part ("Coming up", the held rows, named only with names in
    email on) comes from the template only. Email approvals stay immediate; the confirm page says "Already approved for
    {date}". There is no new scope, no new Google write and no new flag (`AGENT_ACTIONS_ENABLED`).
  - *Not built (ruling 602, the owner's question):* a release on a still-active person's last day.
  - *Rolling back past V47* needs `infra/lightsail/rollback-past-v47.sql` first (ruling 641).

### 21. The agent, step 3a — built 2026-11-07, not yet deployed

Spec `docs/superpowers/specs/2026-11-07-agent-step3-design.md`; rulings in `docs/decisions/2026-11-07-agent-step3a-rulings.md`.

- **Weekly briefing on at upgrade** (`WeeklyOnUpgrade`): switched on at the first paid subscription, checked at checkout sync and on Home. Never with billing off, never for a complimentary domain, never over an explicit off.
- **"What I did"**: a part listing actions finished since the last real weekly, from `action_evidence`, never model text; a week with only that is headed "What I did on <domain>".
- **Quiet week**: one line when nothing is new, only after a previous real weekly, with the open proposals' figure when all are priced in one currency.
- **Approve from the email**: numbered proposal lines with signed confirm links and an "approve all N releases" batch link (batch frozen at queue time, capped at 50), `RELEASE_LICENCE` only, names in email on only. The confirm page `/agent/a?t=` is server-rendered: GET reads and changes nothing, POST decides through every approval gate.
- **Your domain as I see it**: a card on Home with three questions (plan, seats to leave alone), saved to Settings, and an upgrade notice, both under the savings number.

### 22. Ask Radar — built 2026-11-20, not deployed

Fifteen fixed questions on Home, under the agent's lead ([spec](superpowers/specs/2026-11-20-ask-radar-design.md), rulings 273 to
346 in `docs/decisions/2026-11-20-ask-radar-rulings.md`). Each answer is counted by code from the rows the newest finished scan
already stored, through the reader the linked screen uses, so "4 accounts" opens a list of 4 (Rule 9). No Google call, no write, no
new table, no model: `AI_ENABLED` is not read, and `ArchitectureTest` fails on any model type or unlisted reader in the ask path.
An answer opens only `/p/{id}` and the existing Approve all dialog. Unknown is never "none": an unread or partial source answers
"Could not check" or "Partly checked" and names what was not read, and no answer says "all", "each" or "every" over zero. The
Gemini question is paid, as the AI seat screen is. Free text with a model is designed (spec §4.2) and not built.

With it, two add-on follow-ups: no add-on release is raised while its product is unread on the scan (ruling 273), and Settings keeps
a declared add-on rate visible, marked "Not seen on the latest scan", while its product is unread (ruling 274).

### 23. Settings audit and admin roles — built 2026-11-20 on `settings-audit-2026-11`, not deployed, off

Behind `SECURITY_READS_ENABLED` (default off) and its preview list ([spec](superpowers/specs/2026-11-20-settings-audit-design.md),
rulings 369 to 562 in `docs/decisions/2026-11-20-settings-audit-rulings.md`). Security offers "Check your Admin console settings";
one incremental grant adds three read-only scopes (`cloud-identity.policies.readonly`, `admin.directory.orgunit.readonly`,
`admin.directory.rolemanagement.readonly`), never asked at connect. Each scan then reads ten Admin console settings (one Cloud
Identity Policy listing per type, paced at 1.1 s, 90 s budget), the org unit tree and the admin roles, and shows six checks per
unit (2-step verification, forwarding, mail apps, third-party apps, Drive sharing, Marketplace) as Risky / Fine / Could not tell,
with the source and a console link. Five settings findings and `ADMIN_ROLE_VIA_GROUP` each raise one REVIEW, no figure; role names
reach the hygiene table, an "Admin roles" list and Ask Radar's "Who can administer the domain?". The reads never fail a scan
and never touch a verdict, price or total (ruling 512); nothing is written to Google (no new write). The **archive
action was dropped** (ruling 513), so `admin.directory.user` stays out. Google has not verified the three scopes: the submission
package, first preview run and rollback SQL are in `OAUTH-VERIFICATION.md`, "Third submission"; walked on the local harness as
`docs/E2E.md` step 13.

### 24. Files shared outside the domain — built 2026-11-21 on `drive-sharing-2026-11`, not deployed, off

Behind `DRIVE_SHARING_ENABLED` (default off) ([spec](superpowers/specs/2026-11-21-drive-sharing-design.md), rulings 650 to 739 in
`docs/decisions/2026-11-21-drive-sharing-rulings.md`). **No new scope:** each scan reads Google's `drive` audit log under the held,
verified `admin.reports.audit.readonly`, eight sharing event names one request each, for the last 30 days (10 pages a name, 40 a
scan, 120 s), and probes at most 9 seats' own Drive events to tell whether Google logs their edition at all. Security's "Files shared
outside your domain" lists, per file owner (or, for shared drives, the account that changed the sharing), files made public on the
web, published, made shareable with anyone who has the link, or shared outside with the outside domains, and outside people added
to shared drives; Home gets a "What changed" line and a chip, the briefing a counts-only `DRIVE_SHARING` part that names nobody and
no outside domain, Ask Radar one chip. `DRIVE_FILES_PUBLIC` raises one REVIEW per seat with files still open to anyone, no figure and
no action: Radar never changes sharing (no new write). Unknown is never "none": a refused, cut-short or silent read, or an
edition Google does not log, says which. Radar keeps no file name, no file id (raw or hashed) and no shared drive name, and keeps
outside people as domains only; `DriveSharingPrivacyTest` and the harness's `driveSecretStored` check it. It is a history of changes,
not the current state. Walked on the local harness as `docs/E2E.md` step 15; the owner's live checks (spec §9, check 1 the gate:
does Business Starter get the log) come before the flag goes on.

### 25. App requests and recent access changes — built 2026-11-21, merged and deployed 2026-11-21, off

Behind `TOKEN_LOG_ENABLED` (default off) ([spec](superpowers/specs/2026-11-21-token-log-design.md), rulings 800 to 838 in
`docs/decisions/2026-11-21-token-log-rulings.md`; research item #21). **No new scope:** each scan reads Google's `token` audit log
under the held, verified `admin.reports.audit.readonly`, three event names one request each (`request`, `revoke`, `authorize`), the
last 30 days (5 pages a name, 12 a scan, 60 s). Security's "App requests and recent access changes", right after the app list,
shows apps people asked for (how many people, how many requests, the last day, the client ID API controls searches by) and apps
given or removed access. Not a finding, not in the briefing, no Home line (ruling 813). **"Still pulling data" is not built:**
Google writes API-call events only for some Enterprise and Education editions, so on Business editions silence cannot mean idle
(ruling 802). People are counted, never kept: addresses become per-read ordinals inside the client, and no scope is kept
(`tokenSecretStored` in the harness). Each part says "Nobody …" only when its own names were read in full. Walked on the local
harness as `docs/E2E.md` step 16; the owner's live checks (spec §8) come before the flag goes on.
### 26. Daily admin-log read and same-day security alerts — built 2026-11-21, merged and deployed 2026-11-21, off

Behind `ADMIN_LOG_POLL_ENABLED` (default off) ([spec](superpowers/specs/2026-11-21-admin-log-poll-design.md), rulings 850 to 878 in
`docs/decisions/2026-11-21-admin-log-poll-rulings.md`; research item #24). **No new scope, no Google write:** once a tenant-local day
at or after 07:00, the same 52 `admin` and `login` names a scan reads, from the latest scan's start minus an hour, under the held
`admin.reports.audit.readonly`; no Directory, Licensing or usage read. Stored insert-only under the tenant lock, never during a scan.
Security's "Admin changes" and "Flagged by Google" open with "Since this scan" on the latest scan; Home gets a daily-check line. The
weekly briefing is unchanged: each event is counted once, on the next scan (`AdminLogPollExactlyOnceTest`). **Same-day security
alerts** (a routine, off until switched on in Settings, paid, the weekly's unsubscribe rules): at most one email a day, counts only,
for a new admin, 2-step verification off for an admin, an email monitor, a mailbox export, domain-wide access for an API client, or
Google's hijacked, password-leak and government-attack warnings. Migration V50; rollback past it needs
`infra/lightsail/rollback-admin-log-poll.sql`. Walked on the local harness as `docs/E2E.md` step 17.

> **§27 to §30 in production (2026-11-22):** merged to master at 2918125e and deployed 2026-11-22; `ALERT_CENTER_ENABLED`,
> `MOBILE_DEVICES_ENABLED`, `GROUPS_AUDIT_ENABLED` and `DATA_TRANSFER_ENABLED` are off, and each preview list holds the owner's tenant
> only. Their five scopes are not yet on Google's consent screen, so each grant fails at Google (`invalid_scope`) until the owner adds
> them after the Product Hunt launch on 24 Nov (`OAUTH-VERIFICATION.md`, "Fourth submission"). The final review's fixes are on branch
> `wave2-fixes-2026-11`, not merged, not deployed.

### 27. Google's alerts — built 2026-11-21 on `alert-center-2026-11`; merged to master (2918125e) and deployed 2026-11-22, off (owner's tenant in the preview list)

Behind `ALERT_CENTER_ENABLED` and `ALERT_CENTER_PREVIEW_CUSTOMER_IDS` (default off/empty) ([spec](superpowers/specs/2026-11-21-alert-center-design.md),
rulings 900 to 922 in `docs/decisions/2026-11-21-alert-center-rulings.md`; research item #18). **One new sensitive scope,
`apps.alerts`**, asked from Security only ("Allow Radar to read Google's alerts"), never at connect; Google calls it "See and delete"
and offers no read-only one, so the offer quotes that and says Radar only reads, and `ArchitectureTest` fails the build on any Alert
Center path but `alerts.list`. Each scan lists the alerts created in the last 30 days (5 pages, 30 s), with a mask that leaves out each
alert's `data` and assignee. Security's "Google's alerts", after Google-flagged sign-ins: per type, count, highest severity, open or
closed, latest day, a link to the console's alert center, and a marker on the types another part says on the same scan (account
warnings, admin changes, ruling 923). The weekly briefing's `ALERT_CENTER` part and Home's line count the alerts new by id that no
other part says (counts only). Not a
finding, no Ask chip. Migration V51; rollback past it needs `infra/lightsail/rollback-alert-center.sql`. Walked on the local harness
as `docs/E2E.md` step 18. **Google's guide says the API needs a service account with domain-wide delegation; live check 1 (spec §9)
decides whether the admin's own grant works at all.**

### 28. Phones and tablets — built 2026-11-21 on `mobile-devices-2026-11`; merged to master (2918125e) and deployed 2026-11-22, off (owner's tenant in the preview list)

Behind `MOBILE_DEVICES_ENABLED` (default off) and `MOBILE_DEVICES_PREVIEW_CUSTOMER_IDS` ([spec](superpowers/specs/2026-11-21-mobile-devices-design.md),
rulings 1000 to 1040 in `docs/decisions/2026-11-21-mobile-devices-rulings.md`; research item #22). **One new optional read-only scope,**
`admin.directory.device.mobile.readonly`, asked from Security ("Allow Radar to read phones and tablets", `GrantFeature.DEVICES_READ`),
never at connect; not yet on the consent screen nor verified (the owner's step). Each scan reads Directory `mobiledevices.list` once
(`projection=FULL` with a nine-field mask, 100 a page, 30 pages, 60 s): no IMEI, serial, MAC, operator, other accounts or apps are
asked for, and Google's resource id is used in memory only. Stored per device (V53): the seat, its state, type, model, OS, status,
last sync, compromised and encryption status. Security's "Phones and tablets" opens on what needs a look (leavers' phones not wiped,
compromised, waiting for approval), with filters for 90 days without a sync; People shows "N phones or tablets" beside a seat. Two
findings, each with one REVIEW linking the console: `DEVICE_ON_LEAVER` (a suspended or archived account still on a device that was
not wiped) and `DEVICE_COMPROMISED`. **No Google write:** Radar never approves, blocks, wipes or deletes a device (`ArchitectureTest`).
An empty list is never "no phones" (Google lists devices only while mobile management is on). Walked on the local harness as
`docs/E2E.md` step 20; the owner's live checks (spec §10) come before the flag goes on. Rolling back past V53 once the read was on:
`infra/lightsail/rollback-mobile-devices.sql` first.

### 29. Groups open to the internet or to outside members — built 2026-11-21 on `groups-audit-2026-11`; merged to master (2918125e) and deployed 2026-11-22, off (owner's tenant in the preview list)

Behind `GROUPS_AUDIT_ENABLED` (default off) and `GROUPS_AUDIT_PREVIEW_CUSTOMER_IDS` ([spec](superpowers/specs/2026-11-21-groups-audit-design.md),
rulings 950 to 999 in `docs/decisions/2026-11-21-groups-audit-rulings.md`; research item #20). **Two new optional scopes**, asked together
from Security's "Groups" (`/oauth2/grant?feature=GROUPS_READ`), never at connect, not yet verified by Google:
`admin.directory.group.readonly` (`groups.list`, `members.list`) and `apps.groups.settings` (only `groups.get`; Google words it "view and
manage", the offer says Radar only reads, and `ArchitectureTest` pins it). **No Google write.** Each scan lists the groups (25 pages), then
for the first 200 by address reads six settings and the direct members (5 pages a group, 300 a scan), inside 120 s; a capped read says
"first N of M". Security's "Groups" lists the groups that need a look; three DOMAIN findings with a REVIEW each linking the Admin
console's Groups page: `GROUP_OPEN_TO_INTERNET` (anyone can read, or anyone can join with outside members allowed), `GROUP_OUTSIDE_MEMBERS`,
`GROUP_OWNED_BY_LEAVERS` (every owner suspended or archived). A capped read still drops groups it read as fixed and carries the rest
(fix wave, rulings 977 to 992). Anyone-can-post, no owner, join-without-outsiders and suspended members are shown, never raised. No member address or outside
person is kept: members are reduced to role, type and address domain inside the client; leavers are seat ids. Migration V52; rollback past
it needs `infra/lightsail/rollback-groups-audit.sql`. Walked on the local harness as `docs/E2E.md` step 19.

---

### 30. Transfer a leaver's files — built 2026-11-21 on `data-transfer-2026-11`; merged to master (2918125e) and deployed 2026-11-22, off (owner's tenant in the preview list)

Research item #19, extending the leaver checklist (#6 of the gap analysis; admin-log spec §3). Spec
`docs/superpowers/specs/2026-11-21-data-transfer-design.md`, rulings 1050 to 1085 in `docs/decisions/2026-11-21-data-transfer-rulings.md`.

- **What:** on People → Leavers, a suspended leaver's Data transfer step offers **Transfer files…**. The dialog says what moves
  (every file the person owns in My Drive, private and shared) and that it cannot be undone; the admin chooses an active colleague
  (no suggestion), may add future calendar events (Google cancels private ones, said), ticks "I understand this cannot be undone."
  and approves. The step then shows Google's own status: Waiting to start, Requested, In progress, Completed or Failed, or Unknown
  for an answer Radar does not know; green only on Google's "completed".
- **How:** the fourth Google write. `ActionExecutor` reads both people by Google id, the applications the domain can transfer and
  the leaver's transfer list, then makes one `transfers.insert`; every call verbatim in `action_evidence` (V54 `more_calls`). A light
  poll (`DataTransferPoller`, every 2 minutes) reads each transfer's status; an unknown outcome is settled from Google's transfer
  list, never resent. No undo, no scheduling, no email approval, not a proposal card. A release of the same seat is held while the
  transfer is not over, and runs once it is (ruling 1093). The poll runs on its own thread with a round budget.
- **Flags:** `DATA_TRANSFER_ENABLED` (default off) and `DATA_TRANSFER_PREVIEW_CUSTOMER_IDS`, only with `AGENT_ACTIONS_ENABLED`. Scope
  `admin.datatransfer`, incremental (`/oauth2/grant?feature=DATA_TRANSFER`), not yet verified by Google.
- **E2E:** `docs/E2E.md` step 21 (`E2E_DATA_TRANSFER`).

## Around the product (not numbered features)

- **Last-login comparison** (`604147a`): one dashboard line counting seats judged active on real
  activity that a last-login tool would have flagged as idle. It makes the differentiator
  (Rule 2) visible on screen.
- **Disconnect and delete** (`cf1e49d`): revokes our Google grant, then deletes the tenant and
  every table cascading from it. The one permitted DELETE; it changes nothing in Workspace.
- **Retention** (`V11`): 12 months of scan history, seat pruning, idle tenants paused and later
  disconnected ([decision](decisions/2026-09-27-scan-history-retention.md)).
- **Public pages:** crawlable landing copy in `frontend/index.html` identical to the Connect
  screen (`landing.test.tsx`), FAQ and JSON-LD structured data, `llms.txt` and `llms-full.txt` (LlmsController), robots and a generated sitemap (SitemapController)
  (`57534c1`, `747bf8f`); legal pages, DPA and Impressum from `docs/legal/`; a contact form at
  `/contact` (off; SES is ready since 2026-10-31, but the form has not been switched on).
- **Funnel analytics** (2026-10-05/06, `340d7b3`, `2af25be`, `511274a`):
  - *Server side:* nine anonymous funnel events (landing view, connect click, consent ok/failed,
    first scan ok/failed, checkout started, subscription started/ended with tier and interval
    only) sent to GA4's Measurement Protocol at Google's EU endpoint. Each
    carries only an allow-listed name, traffic-source bucket and error code, with a fresh random
    client id: no cookie, nothing identifying. Scheduled rescans never count as first scans;
    crawlers following the Connect link are not clicks. Off unless `GA4_MEASUREMENT_ID` and
    `GA4_API_SECRET` are set; fire-and-forget, never affects a request or scan.
  - *Browser:* `gtag.js` only on the signed-out start page, only after **Accept** in the consent
    banner (Accept and Decline equal weight; ignoring it means no; Decline deletes `_ga*`).
    Never inside the app. Google's hosts are allowed only in the start page's CSP; the signed-in
    app keeps `'self'`, and `/` revalidates on every load so the two policies never mix
    (`55eb902`).
- **Billing:** see feature 18 above; built, dark.
