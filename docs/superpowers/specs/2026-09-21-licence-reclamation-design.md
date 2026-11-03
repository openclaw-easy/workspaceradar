# Google Workspace Licence Reclamation — V1 Design

**Date:** 2026-09-21
**Status:** Approved design; built and merged to `master` (Batches 1–3, `docs/FEATURES.md`), live since 2026-10-05
**Contract:** [CLAUDE.md](../../../CLAUDE.md) · **Research record:** [docs/IDEA.md](../../IDEA.md)

---

## 1. Intent

Give an SMB Google Workspace admin, within one minute of connecting, a defensible
monthly euro figure for the licences their domain is paying for and nobody is using.

**Success criterion for V1:** a real admin connects a real domain, and a number appears
on screen that the admin can click into and see the individual Google API responses that
produced it. If the number is not traceable, V1 has failed regardless of how it looks.

**Who this is for:** the admin who wants the number now. Not the enterprise buyer.

### Decisions taken during brainstorming

| Question | Decision |
|---|---|
| Prior drafted schema/controller | Does not exist. Designed fresh here. |
| V1 scope | Full vertical slice, runnable locally, end to end. |
| Google credentials | GCP project exists; **no Workspace test domain**. Build against a fake client. |
| Contract lock (CLAUDE.md §9) | Model plan type; show *realisable now* and *realisable at renewal* separately. |
| Scan execution | Async job, two-stage paint. |

---

## 2. What the APIs actually permit

Three findings from primary-source verification. They constrain the whole design, so they
are recorded here rather than rediscovered later.

### 2.1 No Google API exposes what a customer pays

`licenseAssignments` returns `userId`, `productId`, `skuId`, `skuName`, `productName` —
**no price field**. The Reseller API `subscriptions.get` does return plan type, seat count
and `isCommitmentPlan`, but requires *reseller* credentials; a direct customer cannot call
it against their own domain.

CLAUDE.md Rule 3 ("price from the actual SKU assigned to the seat via the Enterprise
License Manager") is therefore **not implementable as written**. Its intent is preserved by
splitting the claim into measured and supplied factors:

| Factor | Source | Provenance tag |
|---|---|---|
| Which SKU each seat holds | Licensing API | `MEASURED` |
| Whether the seat is dormant | Reports API | `MEASURED` |
| What that SKU costs per month | maintained price table | `LIST_PRICE_ESTIMATE` |
| …or what the admin says it costs | admin input | `ADMIN_DECLARED` |

Rule 3's real prohibition — a flat assumed per-seat rate — still holds: pricing is always
per resolved SKU. Rule 9 is satisfied because every figure carries its tag and links to the
responses behind it.

### 2.2 Activity data is laggy, bounded, and windowed

- **Lag:** Accounts report 1–5 days; Gmail / Drive / Calendar 1–3 days. Login events are
  near real time.
- **Retention:** ~6 months for activity reports. (The documented 450-day query window is
  misleading — the data is not there.)
- **Window:** `gmail:timestamp_last_interaction` and its siblings only report interaction
  **within the preceding 30 days**.

Consequences, all load-bearing:

1. The freshest usable usage date is roughly `today − 5`, never `today`. A scan that asks
   for yesterday gets an empty response — **the most likely way a naive build silently
   reports every seat as dormant.**
2. Every verdict is stamped with the snapshot date it came from, and the UI shows it.
3. ~180 days is the practical maximum dormancy threshold.
4. Because each report covers only 30 days, a threshold longer than 30 days requires
   **sampling several report dates**. This is the actual mechanism of the differentiator.

### 2.3 Plan type is not discoverable

Same Reseller-API wall. Plan type is **admin-declared**, optional, and defaults to
`UNKNOWN` — which renders both figures rather than blocking. Asking must never gate the
number (§4 of the contract).

---

## 3. Scope

### In

Google OAuth connect · tenant provisioning · Directory + Licensing + Reports ingestion ·
dormancy engine · savings engine with provenance · per-seat evidence trail · React
dashboard · CSV export · plan-type and price-override settings · fake Google client and
fixture domain.

### Out (explicitly)

Marketplace listing submission · billing or payment · **any licence-removal action**
(Rule 8 — V1 reports and exports only) · non-Google SaaS · scheduled rescans · email
digests · PDF export · multi-admin accounts.

---

## 4. OAuth scopes

| Scope | Tier | Why |
|---|---|---|
| `admin.directory.user.readonly` | Sensitive | seat roster, suspension state, OU |
| `admin.reports.usage.readonly` | Sensitive | dormancy signal |
| `apps.licensing` | Sensitive | SKU per seat |
| `openid`, `email`, `profile` | Basic | identify the admin |

**None are restricted.** No Gmail/Drive/Calendar *content* scope — CLAUDE.md Rule 1 holds,
CASA is avoided, upfront spend stays at zero.

⚠️ `apps.licensing` appears to have no read-only variant. We request the read/write scope
but the code path for mutation does not exist. The security page must say so plainly, and
an architecture test asserts no mutating licensing call is ever compiled in. *Verify the
absence of a readonly variant against live API discovery during implementation.*

---

## 5. Architecture

```
React + TS (Vite)
      │  REST/JSON
Kotlin + Spring Boot 3 ─── GoogleWorkspaceClient (interface)
      │                      ├── HttpGoogleWorkspaceClient  (real)
      │                      └── FakeGoogleWorkspaceClient   (fixtures)
PostgreSQL (Flyway)
```

Backend modules, each independently testable:

| Module | Responsibility | Depends on |
|---|---|---|
| `auth` | OAuth dance, token storage, tenant provisioning | google client |
| `google` | the client interface + both implementations | — |
| `scan` | job orchestration, two-stage pipeline, evidence capture | google, persistence |
| `dormancy` | **pure** — signals in, verdicts out | — |
| `pricing` | **pure** — SKUs + price sources in, priced lines out | — |
| `savings` | **pure** — verdicts + prices + plan in, totals out | dormancy, pricing |
| `api` | REST controllers, DTOs, tenant scoping | all |

The three pure modules hold the entire differentiator and take no I/O. They are unit
tested exhaustively without a database or a network.

---

## 6. Data model

Money is stored as integer **minor units** with an explicit currency. No floating point
anywhere in the money path.

```sql
tenant(
  id uuid pk, google_customer_id text unique, primary_domain text,
  currency char(3) not null default 'EUR',
  plan_type text not null default 'UNKNOWN',   -- FLEXIBLE | ANNUAL_COMMITMENT | UNKNOWN
  plan_declared_at timestamptz, renewal_date date,
  created_at timestamptz)

oauth_credential(
  tenant_id uuid fk, admin_email text, refresh_token_encrypted bytea,
  granted_scopes text[], created_at, updated_at)

scan_job(
  id uuid pk, tenant_id uuid fk,
  status text,        -- QUEUED | ROSTER_READY | COMPLETE | FAILED | PARTIAL
  usage_snapshot_date date, threshold_days int,
  started_at, roster_ready_at, finished_at, error_code, error_detail)

-- AMENDED 2026-09-22. A seat's identity is stable across scans: `ReclamationCalculator`
-- derives its id deterministically from the Google user id, so a scan-job-scoped `seat`
-- row would collide on the primary key the second time a tenant is scanned. Identity
-- therefore lives here and per-scan truth lives in the scan-scoped tables below.
seat(
  id uuid pk,                       -- deterministic: UUID v3 of "google-user:<googleUserId>"
  tenant_id uuid fk, google_user_id text, primary_email text,
  suspended bool, archived bool, org_unit_path text,   -- CURRENT values, upserted each scan
  creation_time timestamptz, last_login_time timestamptz,
  first_seen_at timestamptz, last_seen_at timestamptz,
  unique (tenant_id, google_user_id))

seat_licence(id, tenant_id, scan_job_id, seat_id, product_id, sku_id, sku_name)

seat_activity(                      -- one row per signal per seat: the evidence
  id, tenant_id, scan_job_id, seat_id,
  signal_key text,                  -- e.g. 'gmail:timestamp_last_interaction'
  report_date date, last_active_at timestamptz, raw_value text)

dormancy_verdict(
  scan_job_id, seat_id,
  state text,                       -- DORMANT | ACTIVE | UNKNOWN
  last_activity_at timestamptz, days_inactive int, threshold_days int,
  determining_signal text,
  confidence text)                  -- HIGH | DEGRADED

sku_price(                          -- global reference, seeded + maintained by us
  sku_id, currency, monthly_list_price_minor bigint,
  source text, effective_from date, pk(sku_id, currency, effective_from))

tenant_sku_price_override(
  tenant_id, sku_id, currency, monthly_price_minor bigint,
  declared_by text, declared_at timestamptz)

savings_line(
  scan_job_id, seat_id, sku_id,
  monthly_amount_minor bigint, currency char(3),
  price_provenance text,            -- ADMIN_DECLARED | LIST_PRICE_ESTIMATE | UNPRICED
  realisable_now bool)

scan_evidence(                      -- Rule 9
  id, scan_job_id, api text, endpoint text, request_params jsonb,
  response_body jsonb, http_status int, fetched_at timestamptz)
```

**Seat identity vs. per-scan truth (amendment, 2026-09-22).** `seat` holds *who* a seat is and
its current attributes; every fact that was true only of one scan stays in `seat_licence`,
`seat_activity`, `dormancy_verdict` and `savings_line`, each keyed by `(scan_job_id, seat_id)`.
Nothing is lost by upserting the mutable columns: `dormancy_verdict.suspended` already preserves
the scan-time suspension state, and `seat_licence` already records the SKU held during that scan.
The upside is that seat history across scans becomes queryable — "this seat has been dormant for
three consecutive scans" is a join, not a migration.

`scan_evidence` is what makes a demo figure traceable. It is retained 30 days then pruned,
and is never exposed across tenants.

---

## 7. Scan pipeline (two-stage)

**Stage 1 — roster (seconds).** `users.list` (500/page) + `licenseAssignments.listForProduct`
for each Workspace product. Writes `seat` and `seat_licence`, prices every seat, sets
`status = ROSTER_READY`. The UI can now show *"312 seats, €4,180/mo"* — a real, measured
number, on screen almost immediately. §4 is satisfied here, not at the end.

**Stage 2 — dormancy (10–60s).**

1. **Resolve the snapshot date.** Walk back from `today − 2`, requesting a cheap probe
   report per day, until a non-empty response. Give up at `today − 7` and fail the job
   loudly rather than reporting a domain of dormant seats. Store in
   `scan_job.usage_snapshot_date`. *(2026-10-10 audit: the one-row probe asks for the same
   parameter list the samples do, and a partial-data warning counts as "not landed", so a
   date where Accounts has landed but Gmail/Drive have not is stepped past rather than
   accepted and then dropped, which made every seat UNKNOWN.)* *(Changed 2026-10-13, live
   scan: a new domain's Gmail was flagged partial on every date for a week, so "step past
   partial" failed every scan with data in hand. The probe now answers none / partial /
   complete; the resolver still prefers the freshest **complete** date in the window, and only
   if there is none settles for the freshest **partial** one. See §8 for why that is safe.)*
2. **Sample backwards.** For threshold `T`, request `userUsageReport` at dates
   `S, S−30, S−60 … ` until `T` is covered. Each report covers a 30-day interaction window,
   so the samples tile the threshold period.
3. **Record every signal** into `seat_activity` — raw, per seat, per date.
4. **Decide** (see §8) and write `dormancy_verdict`.
5. Recompute `savings_line.realisable_now`. Set `status = COMPLETE` when every sample
   date was fetched with every application landed, or `PARTIAL` when one or more could not
   be fetched or came back flagged partial (2026-10-13) — `PARTIAL` means the figure is
   usable but some verdicts may carry `DEGRADED` confidence, and the UI says so. Partly
   landed dates are kept (their activity is real) and recorded in `scan_job.partial_dates`.

Rate-limit and 5xx handling: exponential backoff with jitter, bounded retries. A sample
date that cannot be fetched degrades confidence; it never silently becomes dormancy.

Idempotent by `scan_job_id` — a retried stage overwrites its own rows and nothing else.

---

## 8. Dormancy engine (pure)

A seat is **ACTIVE** if any signal shows interaction inside the threshold period:

- `accounts:last_login_time`
- `gmail:timestamp_last_interaction`, `gmail:num_emails_sent`
- Drive, Calendar and Meet equivalents

*Changed 2026-10-10 (audit): `gmail:num_emails_received` is no longer a dormancy signal.
Receiving mail is passive: a leaver's mailbox keeps receiving newsletters, and counting that
kept the seat ACTIVE for ever. It is still fetched and stored (`PassiveCountSignal`) because the
shared-mailbox check needs to know an inbox receives mail, but it never decides a verdict,
never clears the never-used flag and never appears as "Last used" in the seat's why. Also
2026-10-10: the integer timestamps (`gmail:timestamp_last_interaction`,
`drive:timestamp_last_active_usage`) are documented by Google only as "integer", so their unit
(seconds, milliseconds or microseconds) is read from their magnitude; a value outside all three
plausible ranges is no signal, never a date.*

*Exact Drive/Calendar/Meet parameter names must be confirmed against live API discovery
during implementation — community reports show at least one commonly cited name
(`drive:last_active_usage_time`) is rejected by the API. The plan carries this as an
explicit verification task; the engine treats the signal list as configuration, not
hardcoded strings.*

**The governing rule: absence of data is `UNKNOWN`, never `DORMANT`.**

| Situation | State |
|---|---|
| A signal shows activity within `T` | `ACTIVE` (confidence `DEGRADED` when the newest report was missing or only partly landed: the last activity is then only a lower bound; 2026-10-13) |
| All sample dates fetched, no signal in `T` | `DORMANT`, confidence `HIGH` |
| Some sample dates missing or beyond retention | `DORMANT`, confidence `DEGRADED` |
| An older sample date only partly landed (2026-10-13) | `DORMANT`, confidence `DEGRADED` |
| Newest (snapshot) report not fetched, or only partly landed, and no signal in `T` | `UNKNOWN` — the missing application may hold the activity |
| Seat absent from every usage report | `UNKNOWN` |
| Seat created inside the threshold window | `ACTIVE` (too new to judge) |
| Seat suspended | `DORMANT`, flagged separately — already reclaimable |

`UNKNOWN` seats are counted and shown, and are **excluded from the headline savings
figure.** Over-claiming dormancy is the accuracy failure that kills the differentiator
(CLAUDE.md §5 — it is the exact complaint levelled at Torii); the engine is biased toward
under-claiming.

Default threshold 90 days, admin-configurable 30–180.

---

## 9. Savings engine (pure)

```
monthly_saving = Σ  price(sku, tenant)   over seats where state = DORMANT
```

Price resolution, in order: `tenant_sku_price_override` → `sku_price` → `UNPRICED`.
`UNPRICED` seats are surfaced as *"N dormant seats we could not price"*, never as zero and
never guessed.

Realisability, per the contract-lock risk:

| `plan_type` | Headline |
|---|---|
| `FLEXIBLE` | "€X/mo realisable now" |
| `ANNUAL_COMMITMENT` | "€X/mo realisable at renewal" + `renewal_date` if known |
| `UNKNOWN` | **both**, side by side, with a one-click declare |

The UI must never render a bare "save €X now" without the realisability qualifier — this is
the CLAUDE.md Risk 1 guard, enforced at the DTO level (the savings DTO has no total field
that is not qualified).

---

## 10. API surface

```
GET    /api/v1/session                      current admin + tenant
GET    /oauth2/authorize  ·  /oauth2/callback
POST   /api/v1/scans                        → 202 {jobId}
GET    /api/v1/scans                        the latest scan's {jobId}, or null; starts nothing
GET    /api/v1/scans/{id}                   status, stage, snapshot date, confidence
GET    /api/v1/scans/{id}/savings           headline + provenance breakdown
GET    /api/v1/scans/{id}/seats?state=&page= paginated seat list
GET    /api/v1/scans/{id}/seats.csv         export
GET    /api/v1/seats/{id}/evidence          Rule 9 — the raw responses behind the verdict
PUT    /api/v1/tenant/plan                  {planType, renewalDate}
PUT    /api/v1/tenant/prices/{skuId}        {monthlyPriceMinor, currency}
```

Every handler resolves the tenant from the session and scopes every query by `tenant_id` in
the repository layer. An integration test asserts cross-tenant reads return 404.

---

## 11. Frontend

Vite + React + TypeScript. Four screens:

1. **Connect** — one button, the scope list in plain language, and the "just use the Admin
   console" objection answered inline (CLAUDE.md Risk 3).
2. **Dashboard** — the hero figure, rendered in two stages as the job progresses; snapshot
   date and confidence always visible; provenance legend; the realisability qualifier.
3. **Seats** — sortable table, filter by state, CSV export, evidence drawer per seat
   showing the actual API responses.
4. **Settings** — plan type, renewal date, per-SKU price overrides.

No destructive control anywhere in V1 (Rule 8).

---

## 12. Testing

TDD throughout; the pure engines are written test-first.

| Layer | Approach |
|---|---|
| `dormancy`, `pricing`, `savings` | exhaustive unit tests, no I/O — including every row of the §8 table |
| `GoogleWorkspaceClient` | one contract test suite run against both implementations |
| Persistence / API | Testcontainers Postgres, real HTTP |
| End to end | fake client + a fixture domain: 312 seats, 4 SKUs, planted dormant/active/unknown/too-new/suspended cases with a known correct answer |

The fixture domain's expected savings figure is asserted to the cent. Since there is no
Workspace test domain, this fixture **is** the regression suite.

Two guard tests earn their place specifically:
- the snapshot-date resolver, fed a run of empty reports, fails the job rather than
  declaring mass dormancy;
- no compiled code path calls a mutating Licensing or Directory method.

---

## 13. Security and tenancy

Refresh tokens encrypted at rest (AES-GCM, key from environment, never in the repo).
EU-region hosting and an EU Postgres. Tenant isolation enforced in the repository layer and
asserted by test. No content scopes, ever, without an explicit decision (Rule 1).
`scan_evidence` pruned at 30 days.

---

## 14. Known risks carried forward

1. ~~**Drive/Calendar/Meet parameter names are unverified.**~~ **CLOSED 2026-09-22**, verified
   against Google's published user-usage parameter reference without needing a test domain:
   - `drive:timestamp_last_active_usage` is **correct** as written.
   - **Calendar and Meet are not user-usage application types at all.** The user usage report has
     exactly six: Accounts, Chat, Classroom, Drive/Docs, Gmail, Google+. The `calendar:` and
     `meet:` prefixes exist only on the *customer* usage report, so the `calendar:` key that was
     in `DEFAULT_SIGNALS` would have been rejected and, being sent in the same request as the
     valid keys, would likely have failed every scan outright. Removed; `drive:num_items_created`
     added in its place.
   - Chat and Classroom are valid application types and remain available if more signal is wanted.
2. **No test domain.** The fake client is the whole safety net until real credentials are
   pointed at a live tenant; the first real connect may surface shape mismatches.
3. **List prices drift.** `sku_price` needs a maintenance routine before launch, and the
   Jan 2025 Gemini bundling (~+$2/seat) must be reflected in the seed data.
4. **Suspended-seat overlap.** Suspended seats may already be unlicensed; stage 1 must not
   double-count them into the savings figure.
