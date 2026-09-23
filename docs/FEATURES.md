# Feature & Task Breakdown

**Spec:** [`docs/superpowers/specs/2026-09-21-licence-reclamation-design.md`](superpowers/specs/2026-09-21-licence-reclamation-design.md)
**Status doc:** [`docs/STATUS.md`](STATUS.md)

The product is split into **three batches**, each producing working, testable software on its own.
Batch 1 is written out as a full TDD implementation plan. Batches 2 and 3 are specified here at
feature level — files, interfaces, acceptance criteria — and get expanded into full step-by-step
plans immediately before each batch runs, once the previous batch's interfaces are real rather
than predicted.

| Batch | Delivers | Plan | Tasks |
|---|---|---|---|
| 1 | The euro figure, computed end to end from fixtures | [full plan](superpowers/plans/2026-09-21-batch1-core-engines.md) | 1–8 |
| 2 | Real Google data, persisted, behind a REST API | [full plan](superpowers/plans/2026-09-22-batch2-persistence-pipeline-api.md) ✅ **built and merged** | 9–18 |
| 3 | The admin-facing React app | [full plan](superpowers/plans/2026-09-22-batch3-frontend.md) | 19–25 |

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
