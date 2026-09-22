# Project Status — pick-up notes

**Last worked:** 2026-09-22 · **Next session starts at:** §6 Resume here
**Repo:** https://github.com/OWNER/workspace-licence-reclamation (private, branch `master`)

---

## 1. Where this stands in one paragraph

**Two of three batches are built and merged.** The backend is complete: a real admin can OAuth a
real Google Workspace domain, the scan runs in two stages, persists every verdict with the Google
responses behind it, and serves the fixture's **916.90 EUR** over HTTP from Postgres. **257 backend
tests, 0 failures.** Batch 3 — the React frontend — is planned in full and its first task is
running. One thing has been outstanding since day one and is still outstanding: **`sku_price` has
no seed data**, and that is research, not engineering.

**Nothing is blocked.**

| Batch | What it delivers | State |
|---|---|---|
| 1 | The three pure engines, the fake client, the fixture | ✅ merged, 71 tests |
| 2 | Schema, OAuth, repositories, evidence, pipeline, REST, export | ✅ merged, 257 tests |
| 3 | The admin-facing React app | 📋 planned, task 19 of 25 in flight |

**Read the decision records before changing anything non-obvious:**
[`decisions/2026-09-22-batch2-rulings.md`](decisions/2026-09-22-batch2-rulings.md) holds 61 rulings
with their reasoning and what each costs if wrong.

---

## 2. What is in the repo

| Path | What it is |
|---|---|
| `CLAUDE.md` | The product contract, amended 2026-09-21 — see §5. |
| `backend/` | Kotlin + Spring Boot. 57 main sources, 38 test sources, 257 tests. |
| `docs/superpowers/specs/…-design.md` | The V1 design, with the 2026-09-22 amendments to §6 and §14. |
| `docs/FEATURES.md` | The 25-task breakdown across three batches. |
| `docs/superpowers/plans/` | Three implementation plans, one per batch. |
| `docs/decisions/` | Execution decision records — the rulings and their reasoning. |
| `docs/IDEA.md` | Original research record. Untouched. |
| `docs/STATUS.md` | This file. |

No frontend yet — Batch 3 creates `frontend/`.

---

## 3. Decisions taken today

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

## 5. Changes made to CLAUDE.md today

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

### Carry into Batch 2 — decisions and traps, not suggestions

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

### Known issues carried into Batch 3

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

## 6. Resume here

**Step 0 — you:** read `docs/superpowers/specs/2026-09-21-licence-reclamation-design.md`,
especially **§8 (dormancy decision table)** and **§9 (realisability)**. Those two sections encode
the product promise and are the expensive things to change after code exists. Everything below
is gated on your sign-off.

**Step 1 — verify the unverified parameter names.** The Drive / Calendar / Meet usage parameter
names in §8 of the spec are *not confirmed*. Community reports show at least one commonly cited
name (`drive:last_active_usage_time`) is rejected by the API. Hit live API discovery with the
existing GCP project and pin down the real names. Signals are configuration rather than
hardcoded strings, so a wrong name degrades one signal instead of breaking the engine.

**Step 2 — implementation plan.** Invoke the `writing-plans` skill against the approved spec.
This is the required next step and was deliberately not done today (the spec gate comes first).

**Step 3 — build, test-first, in this order:**
1. The three **pure** modules — `dormancy`, `pricing`, `savings`. No I/O, exhaustively unit
   tested, including every row of the spec's §8 table. The entire differentiator lives here.
2. `GoogleWorkspaceClient` interface + `FakeGoogleWorkspaceClient` + the fixture domain
   (312 seats, 4 SKUs, planted dormant/active/unknown/too-new/suspended cases, expected savings
   asserted to the cent).
3. Persistence (Flyway + Postgres), then the scan pipeline, then the REST surface.
4. `HttpGoogleWorkspaceClient` against the shared contract test suite.
5. React frontend.

---

## 7. Still open — needs you, not code

- **`sku_price` seed data.** Someone has to compile real Workspace list prices per SKU per
  currency before launch, including the Jan 2025 Gemini bundling (~+$2/seat). This is research,
  not engineering, and it gates any honest savings figure.
- **A Workspace test domain.** Until one exists, the fixture domain is the only safety net and
  the first real connect may surface response-shape mismatches. A free trial domain would
  de-risk this cheaply.
- **Objection copy** for "just use the Admin console" (CLAUDE.md Risk 3) — needed for the Connect
  screen and the landing page. Not yet drafted.

---

## 8. Environment facts

- GitHub: `OWNER/workspace-licence-reclamation`, **private**, default branch `master`
  (offered to rename to `main`; not done)
- GCP project: exists, APIs presumed enabled — **not yet verified**
- Workspace test domain: **none**
- Local toolchain (Kotlin/JDK/Node/Postgres): **not yet checked** — verify before Step 3
