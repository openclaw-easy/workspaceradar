# Feature & Task Breakdown

**Spec:** [`docs/superpowers/specs/2026-09-21-licence-reclamation-design.md`](superpowers/specs/2026-09-21-licence-reclamation-design.md)
**Status doc:** [`docs/STATUS.md`](STATUS.md)

The V1 was split into **three batches**, each producing working, testable software on its own.
A fourth, the growth features, was added after the V1 and is described at the end (Batch 4).
Batch 1 is written out as a full TDD implementation plan. Batches 2 and 3 are specified here at
feature level — files, interfaces, acceptance criteria — and get expanded into full step-by-step
plans immediately before each batch runs, once the previous batch's interfaces are real rather
than predicted.

| Batch | Delivers | Plan | Tasks |
|---|---|---|---|
| 1 | The euro figure, computed end to end from fixtures | [full plan](superpowers/plans/2026-09-21-batch1-core-engines.md) ✅ **built and merged** | 1–8 |
| 2 | Real Google data, persisted, behind a REST API | [full plan](superpowers/plans/2026-09-22-batch2-persistence-pipeline-api.md) ✅ **built and merged** | 9–18 |
| 3 | The admin-facing React app | [full plan](superpowers/plans/2026-09-22-batch3-frontend.md) ✅ **built and merged** | 19–25 |
| 4 | Growth features: AI seats, history, renewal planner, account hygiene | [below](#batch-4--growth-features-post-v1) ✅ **built on `growth-features`, not merged** | — |

**Dependency rule:** batches are strictly sequential; tasks inside a batch are mostly sequential
because each builds on the previous task's types. Tasks 20–24 can be parallelised across workers.

---

## Batch 1 — Core engines ✅ **built and merged** (71 tests, 916.90 EUR)

Produces a traceable savings figure with no database and no network. **Done when** `./gradlew test`
is green at 54 tests and the fixture domain yields exactly **916.90 EUR**.

| # | Task | Delivers |
|---|---|---|
| 1 | Project skeleton | Gradle + Spring Boot, `./gradlew test` runs |
| 2 | `Money` value type | integer minor units, no floating point in the money path |
| 3 | **Dormancy engine** | the spec's section 8 decision table; absence of data is `UNKNOWN` |
| 4 | **Pricing engine** | override → list price → `UNPRICED`, with a provenance tag |
| 5 | **Savings engine** | realisability-qualified totals; no unqualified total exists |
| 6 | Google client + fixture domain | the interface, signal mapper, and the 312-seat regression fixture |
| 7 | Snapshot date resolver | fails loudly rather than reporting a domain as dormant |
| 8 | Reclamation calculator | wires it all together; asserts the figure to the cent |

Tasks 3, 4 and 5 are the entire differentiator and are pure functions. They are the highest-value
code in the product and the cheapest to test.

---

## Batch 2 — Persistence, pipeline, OAuth, API ✅ **built and merged** (257 tests)

Turns the engines into a service that reads a real Google tenant and serves JSON.
**Done when** an admin can OAuth a real Workspace domain and `GET /api/v1/scans/{id}/savings`
returns a provenance-tagged figure, with the evidence endpoint showing the API responses behind it.

### Task 9 — Schema and test harness
- **Files:** `backend/src/main/resources/db/migration/V1__init.sql`, `backend/src/test/kotlin/.../PostgresTestBase.kt`
- **Delivers:** every table in spec section 6 — `tenant`, `oauth_credential`, `scan_job`, `seat`, `seat_licence`, `seat_activity`, `dormancy_verdict`, `sku_price`, `tenant_sku_price_override`, `savings_line`, `scan_evidence`. Testcontainers Postgres base class.
- **Acceptance:** migration applies cleanly; money columns are `bigint` minor units with a `char(3)` currency beside them; every tenant-scoped table has a `tenant_id` foreign key and an index on it.

### Task 10 — Tenant provisioning and encrypted credentials
- **Files:** `persistence/TenantRepository.kt`, `auth/TokenCipher.kt`, `auth/CredentialRepository.kt`
- **Delivers:** AES-GCM encryption of refresh tokens with the key from environment; tenant creation keyed on `google_customer_id`.
- **Acceptance:** a round-trip test proves the stored bytes are not the plaintext token; a test asserts no token value appears in any log output.

### Task 11 — Scan repositories with tenant scoping
- **Files:** `persistence/SeatRepository.kt`, `ScanJobRepository.kt`, `VerdictRepository.kt`, `SavingsRepository.kt`
- **Delivers:** persistence for everything the calculator produces, scoped by `tenant_id` in the repository layer rather than the controller.
- **Acceptance:** **cross-tenant isolation test** — tenant A's scan id, requested as tenant B, returns nothing. This is the test that matters most in Batch 2.

### Task 12 — Evidence capture and pruning
- **Files:** `scan/EvidenceRecorder.kt`, `scan/EvidencePruner.kt`
- **Delivers:** every Google request/response persisted to `scan_evidence` with params and status; a scheduled prune at 30 days.
- **Acceptance:** a scan produces evidence rows traceable from a seat's verdict back to the exact response that justified it — this is what makes Rule 9 real rather than aspirational.

### Task 13 — HTTP Google client and the read-only guard
- **Files:** `google/HttpGoogleWorkspaceClient.kt`, `google/GoogleClientContractTest.kt`, `ArchitectureTest.kt`
- **Delivers:** the real client (Directory `users.list`, Licensing `listForProduct`, Reports `userUsageReport`), paginated and backed off with jitter; one contract test suite run against **both** the fake and the HTTP client.
- **Acceptance:** the architecture test fails the build if any compiled path can reach a mutating Directory or Licensing endpoint. **First task in this batch must be verifying the Drive/Calendar/Meet parameter names against live API discovery** (spec section 14, risk 1).

### Task 14 — Stage 1: roster scan
- **Files:** `scan/RosterStage.kt`
- **Delivers:** Directory + Licensing pull, seats and licences persisted and priced, `scan_job.status = ROSTER_READY`.
- **Acceptance:** on the fixture domain, a real number ("312 seats, 4,180.00 EUR/mo") is queryable within the first stage, before any dormancy work runs. This is what keeps the zero-friction promise honest.

### Task 15 — Stage 2: dormancy scan
- **Files:** `scan/DormancyStage.kt`, `scan/ScanOrchestrator.kt`
- **Delivers:** snapshot resolution, backward sampling, signal persistence, verdicts, recomputed savings; `COMPLETE` when every sampled date was fetched, `PARTIAL` when not, `FAILED` on `NoUsageDataException`.
- **Acceptance:** a fake whose reports are all empty produces `FAILED`, **not** a domain of dormant seats. Idempotent: re-running a stage overwrites its own rows and nothing else.

### Task 16 — Google OAuth
- **Files:** `auth/OAuthController.kt`, `auth/GoogleOAuthService.kt`
- **Delivers:** authorization-code flow, the four scopes from spec section 4, tenant provisioning on first consent, silent refresh.
- **Acceptance:** no restricted scope is requested anywhere; a test asserts the requested scope set exactly matches the spec's list.

### Task 17 — REST API
- **Files:** `api/ScanController.kt`, `api/SavingsController.kt`, `api/SeatController.kt`, `api/dto/*.kt`
- **Delivers:** the endpoints in spec section 10.
- **Acceptance:** the savings DTO has **no unqualified total field** — enforced by the same reflection test used in Task 5. Every response carries the snapshot date and confidence.

### Task 18 — Export and settings
- **Files:** `api/ExportController.kt`, `api/TenantSettingsController.kt`
- **Delivers:** CSV export of the seat list; `PUT` for plan type, renewal date and per-SKU price overrides.
- **Acceptance:** changing a price override changes the figure and flips its provenance to `ADMIN_DECLARED` without a rescan. **No destructive endpoint exists** (Rule 8).
- **Added 2026-09-30 (`3e4238a`): billing currency.** `PUT /api/v1/tenant/currency` sets the
  currency the tenant's Google invoice is in (`EUR`, `USD`, `GBP`; every tenant starts in `EUR`).
  `SavingsRecomputeService.changeCurrency` reprices every kept, non-failed scan in it — savings
  lines, committed spend and `ai_seat` prices — and deletes price overrides in any other
  currency. A SKU with no list price in the new currency becomes unpriced; nothing is ever
  converted. Refused with 409 while a scan runs. The override form always uses the tenant's
  currency and has no currency control of its own. Settings shows it as "Your billing currency".
- **Changed 2026-09-30 (`3e4238a`): committed spend is never a false 0.00.** When no licence on
  the roster could be priced, `committedMonthly` is null and "Monthly licence spend" shows a dash
  on the dashboard and in the PDF report. When only some could, a line under it names how many
  seats the total leaves out (`unpricedSeatCount`), in the same words on both.

---

## Batch 3 — React frontend ✅ **built and merged** (285 backend + 156 frontend tests)

**Done when** an admin can connect, watch the figure appear in two stages, drill into a seat's
evidence, and correct a price. — **Met.** Merged to `master` in `8a11e35`.

> ⚠️ **Numbering:** this section previously listed the frontend work as Tasks 19–24. The batch-3
> plan numbers the same work **19–27** — it opens with a backend task, and adds two tasks after
> Settings that did not exist when this file was written. The plan's numbering is authoritative
> and is what the commit messages and task reports use; this section now matches it.

| # | Task | Delivers |
|---|---|---|
| 19 | Backend — the two readers the UI needs | `GET /seats` pagination and the per-seat evidence read the screens depend on |
| 20 | Scaffold, tokens and the typed API client | Vite + React + TS; types mirror Batch 2's DTOs, **including the absence of a plain total** |
| 21 | Connect screen | One action; the scopes in plain language; the "just use the Admin console" objection answered inline. No email capture, no card, no demo booking (Rules 4, 5) |
| 22 | Dashboard — the reconciliation and two-stage paint | Hero figure at `ROSTER_READY`, refined at `COMPLETE`; snapshot date, confidence and provenance always visible; the realisability qualifier |
| 23 | Seats table | Sortable, filterable; `UNKNOWN` and unpriced seats are first-class categories, never hidden; counts reconcile with the summary |
| 24 | Evidence drawer — the Rule 9 surface | Per seat, the actual API responses behind its verdict; distinguishes *never fetched* from *fetched but silent* |
| 25 | Settings and export | Plan type, renewal date, per-SKU price override, CSV export. Declaring a plan changes the dashboard qualifier and is never a gate on seeing the number |
| 26 | Coverage instrumentation and gap closure | JaCoCo and Vitest gates wired into both builds at 80%, and the gaps they exposed closed |
| 27 | Release readiness — run the whole thing | The system booted and driven end to end, rather than inferred from a green suite |

**What the reviews caught that the tests did not** — the full record is in
[`decisions/2026-09-23-batch3-rulings.md`](decisions/2026-09-23-batch3-rulings.md):

- **Nine tests shipped in this project that could not fail** when the thing they named broke —
  one inside a test written to catch an earlier one, one inside the coverage work written to raise
  the number. Absence-only assertions, literal-word blocklists and `expect(...).not.toThrow()` on
  an `undefined` value are the shapes to recognise.
- **The same rule drifted between screens twice**, caught only by a whole-branch view. Shared
  product copy now lives in `frontend/src/lib/copy.ts` so two screens cannot word one fact two ways.

### Known gaps carried out of Batch 3

Recorded in `README.md`, not glossed:

1. **`sku_price` has no seed data** — cross-batch item 1 below. Renders em dashes, never a
   fabricated figure.
2. **Every page load starts a new full-domain scan** — `App` POSTs `/api/v1/scans` on mount and
   `ScanController.createScan` has no idempotency. Real Google quota exposure at a 300-seat tenant.
   Parked deliberately: resume/dedupe is a feature with design questions, not a merge fix.
3. **The built frontend is not wired into the backend's static serving** — the Vite proxy is a
   dev-only story.
4. **`/seats/{id}/evidence` serves a job-level bundle**, not per-seat rows.

---

## Cross-batch items that are not code

These gate launch, not implementation, and nobody should discover them late:

1. **`sku_price` seed data** — real Workspace list prices per SKU per currency, including the Jan 2025 Gemini bundling (~+$2/seat). Research. **No honest figure ships without it.**
2. **The "just use the Admin console" objection copy** — **PARTLY CLOSED 2026-09-23.**
   Written and shipped on the Connect screen (`frontend/src/screens/Connect.tsx`), where it
   concedes the true part first ("Partly. The console shows last sign-in…") before naming what the
   console structurally cannot do: price a seat. It is a genuine heading and paragraph, not an
   accordion — hiding the answer behind a disclosure would be the opposite of answering it.
   **Still open:** the landing-page version. There is no landing page in this repo yet, so this
   stays open until there is one. `CLAUDE.md` §9 carries the same split.
3. **A Workspace test domain** — until one exists the fixture is the only safety net, and the first real connect may surface response-shape mismatches.
4. ~~Drive/Calendar/Meet parameter verification~~ — **CLOSED 2026-09-22.**
   `drive:timestamp_last_active_usage` was correct; Calendar and Meet turned out not to be
   user-usage application types at all, so the `calendar:` key was removed before it could fail
   a live scan. See spec §14.

---

## Batch 4 — Growth features (post-V1)

**Why this batch exists.** The V1's value is one-shot: an admin connects, sees the idle-seat
figure, removes the seats, and has no reason to return or keep paying. The 2026-09-25 market
research found that admins pay per seat, per year, for tools they use continuously (GAT Labs
€16–48/user/year, Patronum $8/user/year), and that nobody charges much for a one-off report. So
this batch adds value that recurs, and aims the product's differentiator (real activity joined to
real price) at the newest and most expensive line on a Workspace bill.

**Status legend:** `TODO` = decided, being built. `RECONSIDERING` = considered and not being built
now, for the recorded reason; revisit only if that reason stops being true.

| # | Feature | Status | In one line |
|---|---|---|---|
| 1 | AI seat utilisation | **DONE** 2026-09-25 | Who holds a paid AI add-on (~$20/user/month since 2026-03-01) and whether they use Gemini |
| 2 | Continuous monitoring and history | **DONE** 2026-09-25 | Scheduled rescans, what changed since the last scan, and licences released since joining |
| 3 | Renewal planner | **DONE** 2026-09-25 | For annual-plan tenants: days to renewal and which seats to release first |
| 4 | Security hygiene | **DONE** 2026-09-25 | 2SV, admin roles, third-party apps and password strength, from data we already read |
| 5 | Per-user edition downgrade | **RECONSIDERING** | Not actionable: Business editions cannot be mixed in one organisation |
| 6 | Recovering "shadow AI" purchases | **RECONSIDERING** | Not company spend: employees pay with their own card |
| 7 | Gmail/Drive content features (sharing audit, DLP) | **RECONSIDERING** | Restricted scopes: annual CASA cost, and GAT's home ground |
| 8 | Automated licence removal / offboarding | **RECONSIDERING** | Needs write scopes and breaks Rule 8; crowded territory |
| 9 | Other SaaS platforms (Microsoft 365, Slack, …) | **RECONSIDERING** | A different company; dilutes the Workspace Marketplace position |
| 10 | Savings report (PDF) | **DONE** 2026-09-28 | The figure, its qualifiers and the named dormant seats, for the approver who never logs in ([spec](superpowers/specs/2026-09-28-savings-report-pdf-design.md)) |
| 12 | Savings banked | **DONE** 2026-10-05 | "Saved with WorkspaceRadar" on the dashboard and in the PDF: released licences as money saved, qualified by plan (Flexible = now, annual = from the renewal on or after each release, undeclared = no claim), with a day-prorated estimate so far (`history/BankedSavingsCalculator.kt`) |
| 13 | Paid but unassigned seats | **DONE** 2026-10-05 | Admin enters the seats on their invoice per licence (Settings); seats paid for but assigned to no one, costed per licence (`savings/UnassignedSeatsCalculator.kt`). Annual plan: money to drop at renewal. Flexible: no money claimed, Google bills per user. Dashboard card and PDF line; kept apart from the idle-seat figure |
| 14 | Mail forwarded outside the domain | **DONE** 2026-10-05 | Login audit log `email_forwarding_out_of_domain` over 180 days (existing `admin.reports.audit.readonly` scope): who turned forwarding on, to which outside domain, when. Only the domain is kept; the raw evidence has the address's local part blanked. Security screen card; "couldn't check" never reads as "nobody" (`scan/ForwardingStage.kt`) |
| 15 | Wrong plan for the whole domain | **DONE** 2026-10-05 | Customer usage report `accounts:used_quota_in_mb` (retried up to 2 days back) and Vault audit use (180 days): the cheapest cheaper Business edition whose pooled storage keeps 20 % headroom; Vault keeps Plus; mixed editions and unknowns not judged; Meet recording/meeting size listed as checks (`savings/EditionFitEngine.kt`). Dashboard card and PDF line |
| 16 | Shared mailboxes on paid seats | **DONE** 2026-10-05 | Active, unsuspended seats named for a role (EN/DE words; 'admin' excluded) that receive mail but created no Drive file and sent no Chat message on any sampled date: a free Google Group or alias would do. From stored scan data only, priced at read time (`savings/SharedMailboxEngine.kt`). Dashboard card and PDF line; a suggestion, never a verdict (delegation is behind a restricted scope) |
| 11 | Change digest email | **DONE** 2026-09-28, not live | Opt-in email when a weekly rescan finds newly dormant seats or released licences; counts only, no names ([spec](superpowers/specs/2026-09-28-change-digest-email-design.md)). Needs a deployment and a verified sender domain |

### 1. AI seat utilisation — DONE 2026-09-25

- **Delivers:** every seat holding a paid AI add-on, and whether that person used Gemini in
  Workspace apps within the window, joined to the add-on's cost. The same verdict discipline as
  licence dormancy: *no recorded Gemini activity* is only claimed when the activity log was
  actually fetched for the window; if it was not, the seat is **UNKNOWN**, never "unused".
- **Data:** add-on holders come from the Licensing API we already read, but AI add-ons are
  **their own products**, not SKUs under `Google-Apps`: product `101047` ("Gemini", incl. SKU
  `1010470009` AI Expanded Access) and `101068` ("Gemini Business"). Confirmed from Google's raw
  product/SKU table on 2026-09-25; summaries of that page disagreed with each other. Activity comes from the Reports API **activity** log
  `gemini_in_workspace_apps` (available from 2025-06-20, 180-day rolling history).
- **Cost:** one new OAuth scope, `admin.reports.audit.readonly`. Its classification must be
  confirmed as **sensitive, not restricted** in the Google Cloud console before launch (Rule 1).
  Existing tenants must re-consent.
- **Known limit, stated in the product:** the activity log covers Gemini *inside Workspace apps*.
  If an add-on also unlocks products the log does not cover (e.g. NotebookLM, the Gemini app), a
  seat with no in-app activity may still be in use elsewhere. The UI must say "no Gemini activity
  in Workspace apps", never "unused".
- **Acceptance:** no false "unused" when the log was not fetched; the claim's wording is limited
  to what the log covers; costs follow the same provenance rules as licences (Rule 3).
- **As built:** `ai/AiSeatEngine.kt` (pure verdicts: `IN_USE` / `NO_ACTIVITY_IN_APPS` /
  `NOT_JUDGED` with reason `ACTIVITY_UNAVAILABLE` or `ACCOUNT_TOO_NEW`), `scan/AiSeatStage.kt`
  (runs after the licence scan inside its own try/catch, so it can never fail a scan or move the
  savings figure), tables `ai_scan` / `ai_seat` (`V2__ai_seats.sql`), endpoint
  `GET /api/v1/scans/{id}/ai-seats` with four view states (`PENDING`, `NOT_RECORDED`,
  `UNAVAILABLE`, `READY`), and the **AI seats** screen. The activity log is only requested when
  someone holds an add-on. AI add-ons have no published list price, so they stay `UNPRICED`
  until the admin declares a rate in Settings. The no-activity cost is its own figure and is
  never added to licence savings.

### 2. Continuous monitoring and history — DONE 2026-09-25

- **Delivers:** a scheduled background rescan per tenant, using the stored refresh token; a
  "what changed since the last scan" view (seats that became dormant, returned to activity, or
  were released); and **licences released since the first scan**, with their monthly value.
- **Rule 9:** "released" is only claimed from our own data: a licence present on a dormant seat in
  one completed scan and absent in the next. Nothing is inferred from a failed or partial scan.
- **Acceptance:** a failed scheduled scan never produces a change set; the release total is
  computed only from pairs of completed scans; scheduling respects the reuse window and never runs
  two scans for a tenant at once.
- **As built:**
  - `scan/MonitoringScheduler.kt` sweeps hourly. It rescans a tenant when all of these hold:
    - monitoring is on;
    - there is a stored credential;
    - the tenant has scanned before;
    - nothing is in flight;
    - the last scan of any outcome started more than `monitoring.interval` (default 7 days) ago.

    A failed scan counts as "last", so a revoked token is retried weekly, not hourly. The rescan
    reuses the threshold of the last finished scan.
  - Scheduled scans start only through `ScanJobRepository.createIfIdle`, a check-then-insert
    under a per-tenant Postgres advisory lock. `create` (the admin's path) takes the same lock.
  - **Deliberate limit:** an admin's own click still starts a scan even while one is running.
    `force` and a different threshold were existing, tested decisions to allow exactly that, so
    "never two at once" is guaranteed for the *sweep*, not for a deliberate click.
  - `history/ChangeEngine.kt` is pure. It compares consecutive COMPLETE scans only. A
    threshold change suppresses dormancy transitions but not releases. UNKNOWN is never a
    transition.
  - `GET /api/v1/history`, `PUT /api/v1/tenant/monitoring` (on `TenantSettingsController`, so
    the closed set of PUT endpoints stays in one controller), `scan_job.trigger`
    (`MANUAL`/`SCHEDULED`), and the **History** screen.

### 3. Renewal planner — DONE 2026-09-25

- **Delivers:** for an `ANNUAL_COMMITMENT` tenant with a renewal date, the days remaining and the
  dormant seats ordered by what releasing them saves at renewal, with evidence confidence shown
  per seat. An exportable list for the renewal conversation.
- **Acceptance:** never shown to a tenant whose plan is not annual, and never shown without a
  renewal date (it asks for one instead). No figure appears that is not already in the savings
  envelope.
- **As built:**
  - `renewal/RenewalPlanner.kt` is pure. Its states are `NOT_ANNUAL`, `NEEDS_RENEWAL_DATE`,
    `RENEWAL_PASSED` and `READY`.
  - Seat order: biggest monthly saving first; at equal price a HIGH-confidence verdict first;
    unpriced seats last. Dormant seats that hold no licence are left out.
  - Its total is `SavingsEngine`'s own `realisableAtRenewal`, so it matches the envelope by
    construction. The API test asserts the equality, and that the seats sum to it.
  - `GET /api/v1/scans/{id}/renewal-plan` and `.csv`. The CSV is a 409 unless the plan is
    READY, and its first line carries the qualifiers. CSV escaping moved to `api/Csv.kt`, shared
    with the seats export.
  - The plan is rendered on the Dashboard, and only for `ANNUAL_COMMITMENT` (a test asserts a
    flexible tenant never even requests it).
  - **List-price caveat:** seeded prices are Google's annual-commitment rates (confirmed
    2026-10-02, CLAUDE.md §9), so on this annual-only plan the estimate matches the declared
    plan. The plan says which list price it used whenever one is in it (CSV:
    `note=list_prices_are_annual_plan_rates`).

### 4. Security hygiene — DONE 2026-09-25

- **Delivers:** per seat and in aggregate: 2-step verification enrolled/enforced, number of admin
  roles, number of third-party apps authorised, password strength and length compliance, and
  whether less-secure-app access is allowed. All from the Accounts usage report under the scope we
  already hold.
- **Framing:** hygiene facts, not alarms. It is a complement to the licence view, not a security
  suite.
- **Acceptance:** absence of a parameter in the report is shown as unknown, never as compliant or
  non-compliant. No new scope.
- **As built:**
  - **Parameters.** Seven Accounts parameters, names checked against Google's raw reference
    page on 2026-09-25: `is_2sv_enrolled`, `is_2sv_enforced`, `num_roles_assigned`,
    `num_authorized_apps`, `password_strength`, `password_length_compliance` and
    `is_less_secure_apps_access_allowed`.
    - Google does not enumerate the two password fields' values. Only `STRONG`/`WEAK` and
      `COMPLIANT`/`NON_COMPLIANT` are interpreted.
    - Any other label is stored verbatim and shown as "Unknown (Google: …)".
  - **Engine.** `hygiene/HygieneEngine.kt` is pure. Each fact is tri-state, and every count is
    yes / no / unknown.
  - **Stage.** `scan/HygieneStage.kt` makes one extra report call on the scan's snapshot date,
    isolated like the AI stage. An empty report is `UNAVAILABLE`, never a clean result.
  - **Storage and API.** Tables `hygiene_scan` / `seat_hygiene` (V4) and
    `GET /api/v1/scans/{id}/hygiene`.
  - **UI.** The **Security** screen states counts as "X of Y people Google reported on" and has
    no alarm vocabulary; a test forbids it.
- **Nav:** with six items, the nav is icons only on a phone, labels only up to `lg`, and icons
  plus labels from `lg`. It was checked with no overflow at 390, 600, 768, 900, 1024, 1200 and
  1280 px.

### 5–9. Reconsidering

- **5. Per-user edition downgrade.** Google does not allow mixing Business editions within one
  organisation: everyone gets the same subscription. A per-user "move to a cheaper edition"
  recommendation could not be acted on.
- **6. Shadow AI purchases.** User-initiated AI Expanded Access purchases (April 2026, US/Canada)
  are paid with the employee's own payment method, so they are not company spend to recover.
- **7. Content features.** Anything reading Gmail or Drive content (sharing audits, DLP) needs
  restricted scopes and an annual CASA assessment ($500–4,500), and competes with GAT's full suite.
- **8. Automated removal / offboarding.** Requires write scopes, contradicts Rule 8, and is
  CloudM's, Patronum's and GAT Flow's territory.
- **9. Other platforms.** Reach Seats' path (six platforms). A different product and company,
  and it dilutes the Workspace Marketplace position.
