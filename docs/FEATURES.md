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

## Batch 3 — React frontend

**Done when** an admin can connect, watch the figure appear in two stages, drill into a seat's
evidence, and correct a price.

### Task 19 — Scaffold and typed API client
- **Files:** `frontend/` (Vite + React + TS), `frontend/src/api/client.ts`, `frontend/src/api/types.ts`
- **Acceptance:** types mirror Batch 2's DTOs, including the absence of a plain total.

### Task 20 — Connect screen
- **Delivers:** one button; the requested scopes in plain language; the **"just use the Admin console"** objection answered inline (spec Risk 3 — still unwritten, see `CLAUDE.md` section 9).
- **Acceptance:** no email capture, no card, no demo booking anywhere in the flow (Rule 4, Rule 5).

### Task 21 — Dashboard, two-stage paint
- **Delivers:** the hero figure appearing at `ROSTER_READY` and refining at `COMPLETE`; snapshot date and confidence always visible; provenance legend; the realisability qualifier.
- **Acceptance:** an `ANNUAL_COMMITMENT` tenant can never see a bare "save X now" — the qualifier is structural, inherited from the DTO having no unqualified total.

### Task 22 — Seats table
- **Delivers:** sortable, filterable by state, with `UNKNOWN` and unpriced seats shown as first-class categories rather than hidden.
- **Acceptance:** counts reconcile exactly with the savings summary.

### Task 23 — Evidence drawer
- **Delivers:** per seat, the actual API responses that produced its verdict.
- **Acceptance:** a figure shown in a demo can be traced to its responses in two clicks (Rule 9).

### Task 24 — Settings
- **Delivers:** plan type, renewal date, per-SKU price overrides.
- **Acceptance:** declaring a plan type immediately changes the dashboard's qualifier; it is never a gate on seeing the number.

---

## Cross-batch items that are not code

These gate launch, not implementation, and nobody should discover them late:

1. **`sku_price` seed data** — real Workspace list prices per SKU per currency, including the Jan 2025 Gemini bundling (~+$2/seat). Research. **No honest figure ships without it.**
2. **The "just use the Admin console" objection copy** — needed by Task 20.
3. **A Workspace test domain** — until one exists the fixture is the only safety net, and the first real connect may surface response-shape mismatches.
4. ~~Drive/Calendar/Meet parameter verification~~ — **CLOSED 2026-09-22.**
   `drive:timestamp_last_active_usage` was correct; Calendar and Meet turned out not to be
   user-usage application types at all, so the `calendar:` key was removed before it could fail
   a live scan. See spec §14.
