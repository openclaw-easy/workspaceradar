# WorkspaceRadar agent, rollout step 2 (approved actions): implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ship rollout step 2 of the agent: an approved proposal is executed against Google (release a licence, suspend a user), each write recorded verbatim with the approval it rests on, with an undo (re-assign, unsuspend), the one new write scope granted incrementally the first time it is needed, an allow-list build guard around the only package that may write, and the Activity view showing every action. Everything sits behind `AGENT_ACTIONS_ENABLED` (default false); off, the product behaves exactly as step 1 left it.

**Architecture:** A new `google/write/` package holds the only code that may call a mutating Google endpoint (`GoogleWorkspaceWriter`, its HTTP implementation, a per-tenant factory). `agent/ActionExecutor` is its single caller: under the tenant lock it re-checks the approval, the scan's freshness, the finding, the daily rate and the granted scopes, claims the proposal with an `action_evidence` row, releases the lock, performs one precondition read and one write, then finalises the row and the proposal. `agent/ActionRunner` runs approvals right after the click and on a one-minute sweep. The incremental grant reuses the OAuth controller's state/PKCE machinery with one extra session mark. The frontend approves through a confirm dialog, then polls the proposal until Google has answered.

**Tech Stack:** Kotlin 2.4 / Spring Boot 3.3 / Postgres 16 / Flyway / JUnit 5 + Testcontainers + MockMvc + MockWebServer; React 19 / TypeScript / MUI v9 / Vitest + Testing Library; react-router v7.

**Spec:** `docs/superpowers/specs/2026-10-28-workspace-agent-design.md` (§2.2 proposal states, §2.3 action, §4.1 catalogue, §4.3 execution, §4.4 undo, §4.5 scopes, §4.6 build guard, §4.7 rules, §5.2 Home, §5.3 Activity, §8 data, §10 testing, §11 rollout step 2). Step 1's rulings: `docs/decisions/2026-10-28-agent-step1-rulings.md`. Step 1's plan, for the house style of every file touched here: `docs/superpowers/plans/2026-10-28-agent-step1.md`.

## Global Constraints

- **Rule 8 (CLAUDE.md §8):** we change nothing without the admin's explicit approval of that specific change, and every change is traceable to the approval and to Google's response. One `action_evidence` row per Google write, holding the verb, endpoint, request and Google's literal response and status, plus who approved and when.
- **Rule 1:** no restricted (content) scope. The one new scope is `https://www.googleapis.com/auth/admin.directory.user` (sensitive, not restricted). `OAuthScopeTest` pins the connect set unchanged (seven scopes) and the full set as connect set plus this one.
- **The connect screen requests exactly today's seven scopes.** The write scope is requested only by `GET /oauth2/grant`, with `include_granted_scopes=true`, from a signed-in session, and only when an approval needs it.
- **Only `google/write/` may call a mutating Google endpoint**, and inside it exactly three mutating calls exist: `DELETE .../apps/licensing/v1/product/{p}/sku/{s}/user/{u}`, `POST .../apps/licensing/v1/product/{p}/sku/{s}/user`, `PUT .../admin/directory/v1/users/{id}`. `ArchitectureTest` fails the build on anything else, and on any reference to `GoogleWorkspaceWriter` outside `google/write/` and `agent/ActionExecutor.kt`.
- **Never retry a write that may have left.** A connection failure before sending and a 429 are retried (bounded); a 5xx or a read timeout is `UNKNOWN_OUTCOME`, recorded, never retried; the next finished scan settles it.
- **Never a Google call while the tenant lock is held** (CredentialRepository.replace's rule). The executor claims under the lock, calls Google outside it, finalises under it again.
- **At most 50 actions per tenant per 24 hours** (spec §4.3); the 51st waits with `hold_reason = RATE_LIMITED` and the admin is told.
- **No Google write without a fresh read first**: the licence is still assigned (release) or not assigned (re-assign); the user is unsuspended (suspend) or suspended (unsuspend). A mismatch is `SKIPPED_CHANGED`, never a write.
- **The newest finished scan must have started at most 8 days ago** and every finding the proposal rests on must still be open; otherwise the action waits (`SCAN_STALE`) or is skipped (`SKIPPED_CHANGED`).
- Money is `bigint` minor units beside a `char(3)` currency; no `Double`, `Float` or `BigDecimal` in a file that mentions `Money` or `minor` (`ArchitectureTest`).
- Every new table is tenant-scoped: `tenant_id not null ... on delete cascade`, an index on `tenant_id`, composite FKs `(tenant_id, x) references y (tenant_id, id)` where a seat or proposal is referenced (V9 rule).
- Migrations are expand-only (`MigrationSafetyTest`). The one unique index V28 adds to an existing table (`agent_proposal (tenant_id, id)`, which the primary key already makes unique) goes in its own file marked `-- contract-migration: <reason>`.
- Pure decision code (`agent/ActionRules.kt`) has no `org.springframework`, no `.now(`, no `Clock`; it joins `ArchitectureTest.PURE_AGENT_FILES`.
- Approving is paid (`Entitlement.isPaid`); a free tenant gets 402 `PAID_FEATURE`. Declining, snoozing and undoing a suspension are never gated.
- No per-person data reaches a model prompt (nothing here calls a model).
- Every user-visible string uses a real em dash, never `--`; copy states facts, not alarms.
- Both coverage gates stay at 80% (JaCoCo LINE; Vitest lines/functions/branches/statements).
- Everything new sits behind `agent.actions-enabled` (`AGENT_ACTIONS_ENABLED`, default false, requires `agent.enabled`). Off: approve is refused `ACTIONS_UNAVAILABLE` as today, no runner sweeps, `/oauth2/grant` answers 404, the action endpoints answer 404, and the frontend keeps the disabled Approve with its tooltip.
- Work on branch `agent-step-2`. Commit after every task with a message that names what shipped, ending `Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>`.

## Review Focus

1. **A write must never run twice for one approval**, however many sweeps or clicks overlap: the claim is an `action_evidence` row with `outcome = RUNNING`, unique per `(tenant_id, proposal_id)` while running, inserted under the tenant lock; a second runner finds the claim and does nothing. Pinned in Task 3 (`a second runner finds the claim and makes no second call`).
2. **An `UNKNOWN_OUTCOME` is never re-executed by the runner**, only settled by a scan: the proposal stays `APPROVED` with `hold_reason = UNKNOWN_OUTCOME`, the sweep skips it, and the next finished scan marks it `EXECUTED` if the finding resolved, else `FAILED`. Pinned in Task 3 (`a 5xx is UNKNOWN_OUTCOME and the runner leaves it alone`) and Task 3 (`the next scan settles an unknown outcome both ways`).
3. **The precondition read decides, not the stored scan:** a licence released in the Admin console between scan and approval must be `SKIPPED_CHANGED` with no `DELETE`. Pinned in Task 3 (`a licence already gone is skipped, nothing is written`).
4. **A grant from another Google account must not become this tenant's credential**: the callback compares the consenting email and customer id with the stored credential, refuses with `grant_error=wrong_account`, and revokes the token it was handed. Pinned in Task 5 (`a grant by a different account is refused and revoked`).
5. **Approving on a free domain is refused server-side**, whatever the UI shows: 402 `PAID_FEATURE`, state unchanged. Pinned in Task 4 (`approve on a free tenant is 402 and changes nothing`).

## Decisions made in planning (become step 2 rulings)

1. **Execution is asynchronous.** Approve stores `APPROVED` and returns 200 with an `ApprovalDto`; `ActionRunner` executes the tenant's approvals right away on a one-thread executor and again on a 60-second sweep (recovery after a restart). The UI polls `GET /proposals/{id}`.
2. **Holds are a column.** `agent_proposal.hold_reason` (`SCOPE_REQUIRED`, `RATE_LIMITED`, `SCAN_STALE`, `UNKNOWN_OUTCOME`) says why an `APPROVED` proposal has not run; every hold but `UNKNOWN_OUTCOME` is re-evaluated on each run.
3. **The writer package also holds the two precondition reads** (`GET` licence assignment, `GET` user), because they belong to the same call sequence and the same evidence row. The allow-list test counts mutating verbs only.
4. **The Directory write uses the stable Google user id, the licensing writes the primary email** (`userId` in the Licensing API is the address, as `listLicenceAssignments` already shows).
5. **Undo is its own approved proposal** (`REASSIGN_LICENCE` / `UNSUSPEND_USER`, `created_via = ADMIN`, `undo_of_action_id` set), created and approved by one `POST /actions/{id}/undo` after a confirm dialog, executed like any other. A release is undoable for 14 days; a suspension while no later action touched the seat.
6. **Bulk approve lists explicit ids** (`POST /proposals/approve-all {ids}`) so "exactly what it covers" is literally what is approved; execution is sequential and stops at the first `FAILED`, the rest stay `APPROVED` for a retry.
7. **The product id travels on the action row** (`action_evidence.product_id`) so an undo can re-assign a licence the scan no longer lists.
8. **A finding is not touched by an action.** The next scan resolves it; until then Home shows "Done recently" from `action_evidence` so the admin sees what happened. No rescan is triggered by an action (quota).
9. **The copy becomes true in both states.** "Today the app only reads" becomes "The app changes nothing without your explicit approval of that specific change, and logs every change it makes"; true with actions off (it changes nothing) and on.
10. **Out of this plan**, listed as follow-ups in STATUS: the renewal countdown's and monthly statement's own bodies; auto-enabling the weekly briefing on upgrade; the briefing's "what I did" line; signed email links (step 3).

---

## File structure

**Backend, new (`backend/src/main/kotlin/com/licencereclaim/`):**

| File | Responsibility |
|---|---|
| `resources/db/migration/V28__agent_proposal_tenant_id_uk.sql` | contract-marked: unique index on `agent_proposal (tenant_id, id)` for the V9 composite FK |
| `resources/db/migration/V29__agent_actions.sql` | `action_evidence`, `agent_proposal.hold_reason`, `agent_proposal.undo_of_action_id` |
| `agent/ActionModel.kt` | `ActionOutcome`, `HoldReason`, `RecordedCall`, `ActionRecord` |
| `agent/ActionRules.kt` | pure: constants, `holdFor(...)`, `outcomeOf(call)`, `undoable(...)`, `inverseKind` |
| `agent/ActionExecutor.kt` | Spring: the only caller of `GoogleWorkspaceWriter`; `runPending`, `execute` |
| `agent/ActionRunner.kt` | Spring: the one-thread executor, `runSoon`, the `@Scheduled` sweep, reaping stale claims |
| `agent/ActionConfig.kt` | the `actionTaskExecutor` bean |
| `google/write/GoogleWorkspaceWriter.kt` | the interface, `GoogleCall`, `Transport`, `GoogleWriterFactory` |
| `google/write/HttpGoogleWorkspaceWriter.kt` | RestClient implementation, bounded retry for not-sent and 429 only |
| `google/write/GoogleWriteConfig.kt` | the `GoogleWriterFactory` bean (RestClient + `GoogleOAuthService.accessTokenSource`) |
| `persistence/ActionRepository.kt` | `action_evidence` |
| `api/dto/ActionDto.kt` | `ActionDto`, `ActionCallDto`, `ApprovalDto`, `ApproveAllRequestDto`, `ApproveAllResponseDto` |

**Backend, modified:** `agent/AgentModel.kt` (`ProposalDecision` unchanged; `Proposal` gains `holdReason`, `undoOfActionId`), `agent/AgentProperties.kt` (`action-sweep-interval-ms`), `agent/ProposalDecisionService.kt` (approve: paid gate, hold evaluation, `approveAll`, `undo`), `agent/AgentScanHook.kt` (settle unknown outcomes, run pending after reconcile), `persistence/ProposalRepository.kt` (hold columns, `pendingApprovals`, `settleUnknown`, `tenantsWithPendingApprovals`), `persistence/CredentialRepository.kt` (`grantedScopes`, `addScopes`), `persistence/ScanResultRepository.kt` (`licenceProductId`), `auth/OAuthScopes.kt` (`DIRECTORY_WRITE`, `WITH_ACTIONS`), `auth/GoogleOAuthService.kt` (`grantUrl`), `auth/OAuthController.kt` (`/oauth2/grant`, the grant branch of the callback), `api/AgentController.kt` (approve response, `GET /proposals/{id}`, approve-all, actions, undo, Home's `recentActions`/`canSuspend`), `api/dto/AgentDto.kt` (`ProposalDto.holdReason`, `latestAction`; `HomeDto.recentActions`, `canSuspend`; `AgentSettingsDto.canSuspend`), `scan/RetentionScheduler.kt` (prune actions after 365 days), `application.yml`, `test/.../ArchitectureTest.kt`, `test/.../auth/OAuthScopeTest.kt`, `test/.../persistence/MigrationTest.kt`.

**Frontend, new (`frontend/src/`):** `screens/ApproveDialog.tsx`, `screens/ApproveAllDialog.tsx`, `screens/RecentActions.tsx`, `screens/ActionsTab.tsx`, `lib/actions.ts`. **Modified:** `api/types.ts`, `lib/agent.ts`, `screens/ProposalCard.tsx`, `screens/AgentPanel.tsx`, `screens/Activity.tsx`, `screens/AgentSettings.tsx`, `screens/Connect.tsx`, `screens/Security.tsx`, `lib/landing.ts`, `index.html`, `test/agent.ts`, and their tests.

**Docs (Task 9):** `CLAUDE.md`, `docs/FEATURES.md` (feature 20), `docs/STATUS.md`, `docs/DATA-INVENTORY.md`, `README.md`, `docs/OAUTH-VERIFICATION.md`, `docs/GOOGLE-SETUP.md`, `infra/lightsail/docker-compose.yml` (comment), `docs/legal/privacy-policy.md`, `docs/legal/terms-of-service.md`, `docs/legal/support.md`, `docs/legal/data-processing-agreement.md`, `backend/src/main/resources/guides/unused-google-workspace-licenses.md`, `docs/progress.md`, new `docs/decisions/2026-10-31-agent-step2-rulings.md`.

---

### Task 1: Schema, the action model, repositories, the scope constants and the build guard

**Files:**
- Create: `backend/src/main/resources/db/migration/V28__agent_proposal_tenant_id_uk.sql`
- Create: `backend/src/main/resources/db/migration/V29__agent_actions.sql`
- Create: `backend/src/main/kotlin/com/licencereclaim/agent/ActionModel.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/agent/ActionRules.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/persistence/ActionRepository.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/agent/AgentModel.kt` (`Proposal`)
- Modify: `backend/src/main/kotlin/com/licencereclaim/persistence/ProposalRepository.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/persistence/CredentialRepository.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/persistence/ScanResultRepository.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/auth/OAuthScopes.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/agent/AgentProperties.kt`
- Modify: `backend/src/main/resources/application.yml`
- Modify: `backend/src/test/kotlin/com/licencereclaim/ArchitectureTest.kt`
- Modify: `backend/src/test/kotlin/com/licencereclaim/auth/OAuthScopeTest.kt`
- Modify: `backend/src/test/kotlin/com/licencereclaim/persistence/MigrationTest.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/agent/ActionRulesTest.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/persistence/ActionRepositoryTest.kt`

**Interfaces:**
- Consumes: `Proposal`, `ProposalKind`, `ProposalState`, `DecisionChannel` (`agent/AgentModel.kt`); `JdbcClient` repositories' style (`ProposalRepository`).
- Produces (later tasks rely on these exact names):
  - `enum class ActionOutcome { RUNNING, DONE, FAILED, UNKNOWN_OUTCOME, SKIPPED_CHANGED }`
  - `enum class HoldReason { SCOPE_REQUIRED, RATE_LIMITED, SCAN_STALE, UNKNOWN_OUTCOME }`
  - `data class RecordedCall(val endpoint: String, val verb: String, val requestJson: String, val status: Int?, val responseJson: String?)`
  - `data class ActionRecord(id, tenantId, proposalId, kind: ProposalKind, subjectId: UUID?, skuId: String?, productId: String?, precheck: RecordedCall?, write: RecordedCall?, outcome: ActionOutcome, reason: String?, approvedBy: String?, approvedAt: Instant?, startedAt: Instant, finishedAt: Instant?, undoOfActionId: UUID?)`
  - `ActionRules.MAX_PER_DAY = 50`, `ActionRules.MAX_SCAN_AGE = Duration.ofDays(8)`, `ActionRules.UNDO_WINDOW = Duration.ofDays(14)`, `ActionRules.CLAIM_TIMEOUT = Duration.ofMinutes(10)`, `ActionRules.inverseKind(kind): ProposalKind?`, `ActionRules.needsDirectoryWrite(kind): Boolean`, `ActionRules.outcomeOf(status: Int?, transport: Transport): Pair<ActionOutcome, String?>` (see Task 2 for `Transport`; defined here as `enum class Transport { ANSWERED, NOT_SENT, MAY_HAVE_BEEN_SENT }` in `ActionModel.kt`, re-exported by the write package), `ActionRules.preconditionHolds(kind, status: Int?, body: String?): Boolean?`, `ActionRules.undoable(action: ActionRecord, laterOnSeat: Boolean, now: Instant): Boolean`.
  - `ActionRepository.claim(tenantId, proposal: Proposal, productId: String?, approvedBy: String?, approvedAt: Instant?, now: Instant): UUID?` (null when a RUNNING claim exists), `finish(tenantId, id, precheck: RecordedCall?, write: RecordedCall?, outcome, reason, now)`, `find(tenantId, id): ActionRecord?`, `page(tenantId, page, size): List<ActionRecord>`, `recent(tenantId, since: Instant, limit: Int): List<ActionRecord>`, `latestForProposal(tenantId, proposalId): ActionRecord?`, `countSince(tenantId, since: Instant): Int` (outcomes DONE, FAILED, UNKNOWN_OUTCOME, RUNNING), `laterActionOnSeat(tenantId, seatId, after: Instant, excluding: UUID): Boolean`, `reapStaleClaims(olderThan: Instant, now: Instant): Int`, `pruneFinishedBefore(cutoff: Instant): Int`.
  - `ProposalRepository`: `Proposal.holdReason: HoldReason?`, `Proposal.undoOfActionId: UUID?`; `setHold(tenantId, id, reason: HoldReason?): Boolean`; `finishExecution(tenantId, id, state: ProposalState, now): Boolean` (APPROVED to EXECUTED/FAILED/SKIPPED_CHANGED, clears the hold); `pendingApprovals(tenantId, now): List<Proposal>` (APPROVED, not expired, hold is null or not UNKNOWN_OUTCOME, oldest decision first); `tenantsWithPendingApprovals(now): List<UUID>`; `settleUnknown(tenantId, resolvedFindingIds: List<UUID>, keepOpenFindingIds: Set<UUID>, now): Pair<Int, Int>` (executed, failed); `insertUndo(tenantId, candidate: ProposalCandidate, undoOfActionId: UUID, by: String?, now, expiresAt): UUID?` (inserts already APPROVED, `created_via = ADMIN`).
  - `CredentialRepository.grantedScopes(tenantId): List<String>`, `CredentialRepository.addScopes(tenantId, scopes: Collection<String>)`.
  - `ScanResultRepository.licenceProductId(tenantId, jobId, seatId, skuId): String?`.
  - `OAuthScopes.DIRECTORY_WRITE = "https://www.googleapis.com/auth/admin.directory.user"`, `OAuthScopes.WITH_ACTIONS: List<String> = SENSITIVE + DIRECTORY_WRITE`, `OAuthScopes.hasDirectoryWrite(granted: Collection<String>): Boolean`.
  - `AgentProperties.actionSweepIntervalMs: Long` (`agent.action-sweep-interval-ms`, default 60000).

- [ ] **Step 1: Write the two migrations**

`V28__agent_proposal_tenant_id_uk.sql`:

```sql
-- contract-migration: a unique index on agent_proposal (tenant_id, id), whose id is already the primary key, can refuse no write the running release makes; it exists only so action_evidence (V29) can carry the V9 composite foreign key.
create unique index agent_proposal_tenant_id_id_uk on agent_proposal (tenant_id, id);
```

`V29__agent_actions.sql`:

```sql
-- Agent step 2 (docs/superpowers/specs/2026-10-28-workspace-agent-design.md §2.3, §4.3). Expand-only.

-- Why an APPROVED proposal has not run yet (ActionRules). Null: nothing is holding it.
alter table agent_proposal add column hold_reason text;
alter table agent_proposal add column undo_of_action_id uuid;

-- One row per attempt to act on an approval: the claim (RUNNING), then the precondition read and
-- the write, verbatim, with Google's status and body (Rule 8: every change traces to its approval
-- and to Google's response). Kept 365 days (RetentionScheduler).
create table action_evidence (
    id                 uuid primary key,
    tenant_id          uuid        not null references tenant(id) on delete cascade,
    proposal_id        uuid        not null,
    kind               text        not null,
    subject_id         uuid,
    sku_id             text,
    product_id         text,
    precheck_endpoint  text,
    precheck_verb      text,
    precheck_request   jsonb,
    precheck_status    int,
    precheck_response  jsonb,
    write_endpoint     text,
    write_verb         text,
    write_request      jsonb,
    write_status       int,
    write_response     jsonb,
    outcome            text        not null default 'RUNNING',
    reason             text,
    approved_by        text,
    approved_at        timestamptz,
    undo_of_action_id  uuid,
    started_at         timestamptz not null,
    finished_at        timestamptz,
    foreign key (tenant_id, proposal_id) references agent_proposal (tenant_id, id) on delete cascade,
    foreign key (tenant_id, subject_id) references seat (tenant_id, id) on delete cascade,
    constraint action_evidence_outcome_ck check (outcome in ('RUNNING', 'DONE', 'FAILED', 'UNKNOWN_OUTCOME', 'SKIPPED_CHANGED')),
    constraint action_evidence_precheck_verb_ck check (precheck_verb is null or precheck_verb = 'GET'),
    constraint action_evidence_write_verb_ck check (write_verb is null or write_verb in ('DELETE', 'POST', 'PUT'))
);
create index action_evidence_tenant_idx on action_evidence (tenant_id);
create index action_evidence_proposal_idx on action_evidence (tenant_id, proposal_id);
create index action_evidence_subject_idx on action_evidence (tenant_id, subject_id) where subject_id is not null;
create index action_evidence_started_idx on action_evidence (tenant_id, started_at desc);
-- One claim at a time per proposal: the second runner finds this and does nothing.
create unique index action_evidence_running_idx on action_evidence (tenant_id, proposal_id) where outcome = 'RUNNING';
```

- [ ] **Step 2: Add the schema tests to `MigrationTest.kt`**

```kotlin
    @Test
    fun `action evidence exists, is tenant-scoped to its proposal and seat, and allows one running claim`() {
        val tables = jdbc.sql("select table_name from information_schema.tables where table_schema = 'public'").query(String::class.java).list()
        assertThat(tables).contains("action_evidence")
        val columns = jdbc.sql("select column_name from information_schema.columns where table_name = 'agent_proposal'").query(String::class.java).list()
        assertThat(columns).contains("hold_reason", "undo_of_action_id")
        val fks = jdbc.sql(
            """select pg_get_constraintdef(c.oid) from pg_constraint c
               where c.conrelid = 'action_evidence'::regclass and c.contype = 'f'""",
        ).query(String::class.java).list()
        assertThat(fks).anyMatch { it.contains("(tenant_id, proposal_id) REFERENCES agent_proposal(tenant_id, id)") }
        assertThat(fks).anyMatch { it.contains("(tenant_id, subject_id) REFERENCES seat(tenant_id, id)") }
    }
```

- [ ] **Step 3: Run the migration tests; expect failure on the missing table, then pass after the files exist**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.persistence.MigrationTest' --tests 'com.licencereclaim.persistence.MigrationSafetyTest'`
Expected: `MigrationSafetyTest` passes (V28 is contract-marked with a reason; V29 is additive); `MigrationTest` passes once V28/V29 exist.

- [ ] **Step 4: Write `ActionModel.kt`**

```kotlin
package com.licencereclaim.agent

import java.time.Instant
import java.util.UUID

enum class ActionOutcome { RUNNING, DONE, FAILED, UNKNOWN_OUTCOME, SKIPPED_CHANGED }

/** Why an APPROVED proposal has not run (spec §4.3). Every hold but UNKNOWN_OUTCOME is re-judged on each run. */
enum class HoldReason { SCOPE_REQUIRED, RATE_LIMITED, SCAN_STALE, UNKNOWN_OUTCOME }

/** How far an HTTP call got: Google answered; it never left; or it left and no answer came back. */
enum class Transport { ANSWERED, NOT_SENT, MAY_HAVE_BEEN_SENT }

/** One Google call as it happened; [requestJson] and [responseJson] are stored verbatim (jsonb). */
data class RecordedCall(val endpoint: String, val verb: String, val requestJson: String, val status: Int?, val responseJson: String?)

data class ActionRecord(
    val id: UUID,
    val tenantId: UUID,
    val proposalId: UUID,
    val kind: ProposalKind,
    val subjectId: UUID?,
    val skuId: String?,
    val productId: String?,
    val precheck: RecordedCall?,
    val write: RecordedCall?,
    val outcome: ActionOutcome,
    val reason: String?,
    val approvedBy: String?,
    val approvedAt: Instant?,
    val undoOfActionId: UUID?,
    val startedAt: Instant,
    val finishedAt: Instant?,
)
```

- [ ] **Step 5: Write the failing `ActionRulesTest.kt`**

```kotlin
package com.licencereclaim.agent

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID

class ActionRulesTest {
    private val now = Instant.parse("2026-10-31T10:00:00Z")

    @Test
    fun `an answered 2xx is DONE, a 4xx is FAILED with its status, a 5xx is UNKNOWN`() {
        assertThat(ActionRules.outcomeOf(200, Transport.ANSWERED)).isEqualTo(ActionOutcome.DONE to null)
        assertThat(ActionRules.outcomeOf(204, Transport.ANSWERED)).isEqualTo(ActionOutcome.DONE to null)
        assertThat(ActionRules.outcomeOf(403, Transport.ANSWERED)).isEqualTo(ActionOutcome.FAILED to "HTTP_403")
        assertThat(ActionRules.outcomeOf(404, Transport.ANSWERED)).isEqualTo(ActionOutcome.FAILED to "HTTP_404")
        assertThat(ActionRules.outcomeOf(429, Transport.ANSWERED)).isEqualTo(ActionOutcome.FAILED to "HTTP_429")
        assertThat(ActionRules.outcomeOf(500, Transport.ANSWERED)).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME to "HTTP_500")
        assertThat(ActionRules.outcomeOf(503, Transport.ANSWERED)).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME to "HTTP_503")
    }

    @Test
    fun `a request that never left is FAILED as unreachable, one that may have left is UNKNOWN`() {
        assertThat(ActionRules.outcomeOf(null, Transport.NOT_SENT)).isEqualTo(ActionOutcome.FAILED to "UNREACHABLE")
        assertThat(ActionRules.outcomeOf(null, Transport.MAY_HAVE_BEEN_SENT)).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME to "NO_ANSWER")
    }

    @Test
    fun `the precondition holds when the licence is assigned for a release and absent for a re-assign`() {
        assertThat(ActionRules.preconditionHolds(ProposalKind.RELEASE_LICENCE, 200, """{"userId":"a@x"}""")).isTrue()
        assertThat(ActionRules.preconditionHolds(ProposalKind.RELEASE_LICENCE, 404, """{"error":{"code":404}}""")).isFalse()
        assertThat(ActionRules.preconditionHolds(ProposalKind.REASSIGN_LICENCE, 404, "{}")).isTrue()
        assertThat(ActionRules.preconditionHolds(ProposalKind.REASSIGN_LICENCE, 200, "{}")).isFalse()
    }

    @Test
    fun `the precondition for suspending reads the user's suspended flag, and an unreadable answer is unknown`() {
        assertThat(ActionRules.preconditionHolds(ProposalKind.SUSPEND_USER, 200, """{"suspended":false}""")).isTrue()
        assertThat(ActionRules.preconditionHolds(ProposalKind.SUSPEND_USER, 200, """{"suspended":true}""")).isFalse()
        assertThat(ActionRules.preconditionHolds(ProposalKind.UNSUSPEND_USER, 200, """{"suspended":true}""")).isTrue()
        assertThat(ActionRules.preconditionHolds(ProposalKind.UNSUSPEND_USER, 200, """{"suspended":false}""")).isFalse()
        assertThat(ActionRules.preconditionHolds(ProposalKind.SUSPEND_USER, 500, "<html>")).isNull()
        assertThat(ActionRules.preconditionHolds(ProposalKind.SUSPEND_USER, 200, "not json")).isNull()
        assertThat(ActionRules.preconditionHolds(ProposalKind.SUSPEND_USER, 404, "{}")).isFalse()
    }

    @Test
    fun `only releases and suspensions have an inverse, and only the directory writes need the new scope`() {
        assertThat(ActionRules.inverseKind(ProposalKind.RELEASE_LICENCE)).isEqualTo(ProposalKind.REASSIGN_LICENCE)
        assertThat(ActionRules.inverseKind(ProposalKind.SUSPEND_USER)).isEqualTo(ProposalKind.UNSUSPEND_USER)
        assertThat(ActionRules.inverseKind(ProposalKind.REASSIGN_LICENCE)).isNull()
        assertThat(ActionRules.inverseKind(ProposalKind.REVIEW)).isNull()
        assertThat(ActionRules.needsDirectoryWrite(ProposalKind.SUSPEND_USER)).isTrue()
        assertThat(ActionRules.needsDirectoryWrite(ProposalKind.UNSUSPEND_USER)).isTrue()
        assertThat(ActionRules.needsDirectoryWrite(ProposalKind.RELEASE_LICENCE)).isFalse()
        assertThat(ActionRules.needsDirectoryWrite(ProposalKind.REASSIGN_LICENCE)).isFalse()
    }

    private fun done(kind: ProposalKind, finishedAt: Instant) = ActionRecord(
        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), kind, UUID.randomUUID(), "sku", "Google-Apps",
        null, null, ActionOutcome.DONE, null, "admin@x", finishedAt, null, finishedAt, finishedAt,
    )

    @Test
    fun `a release is undoable for 14 days, a suspension while nothing later touched the seat, a failure never`() {
        val release = done(ProposalKind.RELEASE_LICENCE, now.minus(Duration.ofDays(13)))
        assertThat(ActionRules.undoable(release, laterOnSeat = false, now = now)).isTrue()
        assertThat(ActionRules.undoable(release.copy(finishedAt = now.minus(Duration.ofDays(15))), laterOnSeat = false, now = now)).isFalse()
        assertThat(ActionRules.undoable(release, laterOnSeat = true, now = now)).isFalse()
        val suspend = done(ProposalKind.SUSPEND_USER, now.minus(Duration.ofDays(40)))
        assertThat(ActionRules.undoable(suspend, laterOnSeat = false, now = now)).isTrue()
        assertThat(ActionRules.undoable(suspend.copy(outcome = ActionOutcome.FAILED), laterOnSeat = false, now = now)).isFalse()
        assertThat(ActionRules.undoable(done(ProposalKind.REASSIGN_LICENCE, now), laterOnSeat = false, now = now)).isFalse()
    }
}
```

- [ ] **Step 6: Run it to verify it fails**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.agent.ActionRulesTest'`
Expected: compilation failure, `ActionRules` unresolved.

- [ ] **Step 7: Write `ActionRules.kt` (pure)**

```kotlin
package com.licencereclaim.agent

import com.fasterxml.jackson.databind.ObjectMapper
import java.time.Duration
import java.time.Instant

/**
 * The deterministic part of acting (spec §4.3, §4.4): how far a Google call got and what that
 * makes of the action, whether the precondition read allows the write, which kind undoes which,
 * and when an undo is still offered. Pure: no Spring, no clock, no I/O ([com.licencereclaim.ArchitectureTest]).
 */
object ActionRules {
    /** Spec §4.3: at most this many actions per tenant per day; above it, approvals wait. */
    const val MAX_PER_DAY = 50
    /** The newest finished scan must be at most this old for an approval to run. */
    val MAX_SCAN_AGE: Duration = Duration.ofDays(8)
    /** Spec §4.4: a release can be undone (re-assigned) for this long. */
    val UNDO_WINDOW: Duration = Duration.ofDays(14)
    /** A RUNNING claim older than this belongs to a process that died: reaped as UNKNOWN_OUTCOME. */
    val CLAIM_TIMEOUT: Duration = Duration.ofMinutes(10)

    private val json = ObjectMapper()

    /**
     * What a write's transport and status make of the action. A 2xx is done. Any 4xx is a refusal
     * Google made before changing anything (429 included: the HTTP layer has already retried it),
     * so it failed cleanly. A 5xx, or no answer after the request left, may have changed the
     * domain: unknown, never retried (spec §4.3). A request that never left failed cleanly.
     */
    fun outcomeOf(status: Int?, transport: Transport): Pair<ActionOutcome, String?> = when (transport) {
        Transport.NOT_SENT -> ActionOutcome.FAILED to "UNREACHABLE"
        Transport.MAY_HAVE_BEEN_SENT -> ActionOutcome.UNKNOWN_OUTCOME to "NO_ANSWER"
        Transport.ANSWERED -> when {
            status == null -> ActionOutcome.UNKNOWN_OUTCOME to "NO_ANSWER"
            status in 200..299 -> ActionOutcome.DONE to null
            status in 400..499 -> ActionOutcome.FAILED to "HTTP_$status"
            else -> ActionOutcome.UNKNOWN_OUTCOME to "HTTP_$status"
        }
    }

    /**
     * Whether the fresh read says the write still makes sense: true to go ahead, false to skip
     * ([ActionOutcome.SKIPPED_CHANGED]), null when the read itself did not answer the question
     * (a 5xx, an unparseable body), in which case nothing is written and the action fails.
     * The Licensing GET answers 200 with the assignment or 404 when there is none; the Directory
     * GET answers the user with its `suspended` flag.
     */
    fun preconditionHolds(kind: ProposalKind, status: Int?, body: String?): Boolean? = when (kind) {
        ProposalKind.RELEASE_LICENCE -> when (status) { 200 -> true; 404 -> false; else -> null }
        ProposalKind.REASSIGN_LICENCE -> when (status) { 404 -> true; 200 -> false; else -> null }
        ProposalKind.SUSPEND_USER, ProposalKind.UNSUSPEND_USER -> when (status) {
            200 -> suspendedFlag(body)?.let { suspended -> if (kind == ProposalKind.SUSPEND_USER) !suspended else suspended }
            404 -> false
            else -> null
        }
        ProposalKind.REVIEW -> null
    }

    private fun suspendedFlag(body: String?): Boolean? = try {
        json.readTree(body ?: return null)?.get("suspended")?.takeIf { it.isBoolean }?.booleanValue()
    } catch (e: Exception) {
        null
    }

    fun inverseKind(kind: ProposalKind): ProposalKind? = when (kind) {
        ProposalKind.RELEASE_LICENCE -> ProposalKind.REASSIGN_LICENCE
        ProposalKind.SUSPEND_USER -> ProposalKind.UNSUSPEND_USER
        else -> null
    }

    /** The Directory write scope (spec §4.5) is needed only to change a user's suspended flag. */
    fun needsDirectoryWrite(kind: ProposalKind): Boolean = kind == ProposalKind.SUSPEND_USER || kind == ProposalKind.UNSUSPEND_USER

    /**
     * Spec §4.4: a done release is undoable for [UNDO_WINDOW]; a done suspension while no later
     * action touched the seat. Nothing else is undoable, and nothing that was not DONE.
     */
    fun undoable(action: ActionRecord, laterOnSeat: Boolean, now: Instant): Boolean {
        if (action.outcome != ActionOutcome.DONE || laterOnSeat || inverseKind(action.kind) == null) return false
        val finished = action.finishedAt ?: return false
        return action.kind != ProposalKind.RELEASE_LICENCE || finished.plus(UNDO_WINDOW).isAfter(now)
    }
}
```

- [ ] **Step 8: Run `ActionRulesTest`; expect PASS**

- [ ] **Step 9: Extend `Proposal` and `ProposalRepository`**

In `AgentModel.kt`, add to `Proposal` (last two fields, with defaults so step 1 constructors in tests still compile):

```kotlin
    val holdReason: HoldReason? = null,
    val undoOfActionId: UUID? = null,
```

In `ProposalRepository.kt`: add `hold_reason, undo_of_action_id` to `SELECT`, and to `map`:

```kotlin
        holdReason = rs.getString("hold_reason")?.let { HoldReason.valueOf(it) },
        undoOfActionId = rs.getObject("undo_of_action_id", UUID::class.java),
```

Add the methods:

```kotlin
    /** Records or clears why an APPROVED proposal is waiting; false when it is not this tenant's APPROVED row. */
    fun setHold(tenantId: UUID, id: UUID, reason: HoldReason?): Boolean =
        jdbc.sql("update agent_proposal set hold_reason = ? where tenant_id = ? and id = ? and state = 'APPROVED'")
            .params(reason?.name, tenantId, id).update() > 0

    /** The end of an execution: APPROVED becomes EXECUTED, FAILED or SKIPPED_CHANGED, and the hold goes. */
    fun finishExecution(tenantId: UUID, id: UUID, state: ProposalState, now: Instant): Boolean {
        require(state == ProposalState.EXECUTED || state == ProposalState.FAILED || state == ProposalState.SKIPPED_CHANGED) { "an execution ends EXECUTED, FAILED or SKIPPED_CHANGED, not $state" }
        return jdbc.sql(
            "update agent_proposal set state = ?, hold_reason = null, done_declared_at = case when ? = 'EXECUTED' then ? else done_declared_at end where tenant_id = ? and id = ? and state = 'APPROVED'",
        ).params(state.name, state.name, Timestamp.from(now), tenantId, id).update() > 0
    }

    /** APPROVED, not expired, and not waiting on a scan to settle an unknown outcome; oldest approval first. */
    fun pendingApprovals(tenantId: UUID, now: Instant): List<Proposal> =
        jdbc.sql(
            """$SELECT where tenant_id = ? and state = 'APPROVED' and expires_at > ?
               and (hold_reason is null or hold_reason <> 'UNKNOWN_OUTCOME') order by decided_at, id""",
        ).params(tenantId, Timestamp.from(now)).query { rs, _ -> map(rs) }.list()

    fun tenantsWithPendingApprovals(now: Instant): List<UUID> =
        jdbc.sql(
            """select distinct tenant_id from agent_proposal where state = 'APPROVED' and expires_at > ?
               and (hold_reason is null or hold_reason <> 'UNKNOWN_OUTCOME')""",
        ).param(Timestamp.from(now)).query { rs, _ -> rs.getObject("tenant_id", UUID::class.java) }.list()

    /**
     * A finished scan settles the approvals whose write Google never confirmed (spec §4.3): one
     * whose finding has resolved is EXECUTED (the write landed); one whose finding is still open,
     * and whose seat this scan could judge, is FAILED, so the admin may approve it again. A finding
     * the scan could not judge ([keepOpenFindingIds]) settles nothing. Returns (executed, failed).
     */
    fun settleUnknown(tenantId: UUID, resolvedFindingIds: List<UUID>, keepOpenFindingIds: Set<UUID>, now: Instant): Pair<Int, Int> {
        val executed = if (resolvedFindingIds.isEmpty()) 0 else jdbc.sql(
            """update agent_proposal set state = 'EXECUTED', hold_reason = null, done_declared_at = ?
               where tenant_id = ? and state = 'APPROVED' and hold_reason = 'UNKNOWN_OUTCOME' and finding_ids && ?""",
        ).params(Timestamp.from(now), tenantId, resolvedFindingIds.toTypedArray()).update()
        val failed = jdbc.sql(
            """update agent_proposal set state = 'FAILED', hold_reason = null
               where tenant_id = ? and state = 'APPROVED' and hold_reason = 'UNKNOWN_OUTCOME' and not (finding_ids && ?)""",
        ).params(tenantId, keepOpenFindingIds.toTypedArray()).update()
        return executed to failed
    }

    /** An undo (spec §4.4): inserted already APPROVED by the admin who clicked, naming the action it undoes. Null when its key is already open. */
    fun insertUndo(tenantId: UUID, c: ProposalCandidate, undoOfActionId: UUID, by: String?, now: Instant, expiresAt: Instant): UUID? =
        jdbc.sql(
            """insert into agent_proposal (id, tenant_id, kind, subject_type, subject_id, sku_id, proposal_key, finding_ids, monthly_minor,
                                           currency, provenance, realisable, explanation, review_url, created_at, expires_at, created_via,
                                           state, decided_at, decided_by, decided_via, undo_of_action_id)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ADMIN', 'APPROVED', ?, ?, 'APP', ?)
               on conflict (tenant_id, proposal_key) where state in ('PROPOSED', 'APPROVED') do nothing
               returning id""",
        ).params(
            UUID.randomUUID(), tenantId, c.kind.name, c.subjectType.name, c.subjectId, c.skuId, c.key, c.findingIds.toTypedArray(), c.monthlyMinor,
            c.currency?.name, c.provenance?.name, c.realisable.name, c.explanation, c.reviewUrl, Timestamp.from(now), Timestamp.from(expiresAt),
            Timestamp.from(now), by, undoOfActionId,
        ).query { rs, _ -> rs.getObject("id", UUID::class.java) }.optional().orElse(null)
```

Also widen `decide`'s KDoc: an APPROVED row's `decided_at` is the approval time the action row copies as `approved_at`.

- [ ] **Step 10: Write `ActionRepository.kt`**

```kotlin
package com.licencereclaim.persistence

import com.licencereclaim.agent.ActionOutcome
import com.licencereclaim.agent.ActionRecord
import com.licencereclaim.agent.Proposal
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.RecordedCall
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * `action_evidence` (spec §2.3): the claim on an approval, then the two Google calls verbatim. The
 * jsonb columns take a String cast with `?::jsonb`; the writer already guarantees valid JSON
 * ([com.licencereclaim.google.write.HttpGoogleWorkspaceWriter] wraps a non-JSON body as `{"raw": ...}`).
 */
@Repository
class ActionRepository(private val jdbc: JdbcClient) {

    /** The claim: a RUNNING row. Null when the proposal already has one (the partial unique index), so a second runner stops. */
    fun claim(tenantId: UUID, p: Proposal, productId: String?, approvedBy: String?, approvedAt: Instant?, now: Instant): UUID? {
        val id = UUID.randomUUID()
        return try {
            jdbc.sql(
                """insert into action_evidence (id, tenant_id, proposal_id, kind, subject_id, sku_id, product_id, outcome, approved_by, approved_at, undo_of_action_id, started_at)
                   values (?, ?, ?, ?, ?, ?, ?, 'RUNNING', ?, ?, ?, ?)""",
            ).params(id, tenantId, p.id, p.kind.name, p.subjectId, p.skuId, productId, approvedBy, approvedAt?.let(Timestamp::from), p.undoOfActionId, Timestamp.from(now)).update()
            id
        } catch (e: DuplicateKeyException) {
            null
        }
    }

    fun finish(tenantId: UUID, id: UUID, precheck: RecordedCall?, write: RecordedCall?, outcome: ActionOutcome, reason: String?, now: Instant): Boolean {
        require(outcome != ActionOutcome.RUNNING) { "finish ends a claim; it cannot leave it RUNNING" }
        return jdbc.sql(
            """update action_evidence set
                 precheck_endpoint = ?, precheck_verb = ?, precheck_request = ?::jsonb, precheck_status = ?, precheck_response = ?::jsonb,
                 write_endpoint = ?, write_verb = ?, write_request = ?::jsonb, write_status = ?, write_response = ?::jsonb,
                 outcome = ?, reason = ?, finished_at = ?
               where tenant_id = ? and id = ? and outcome = 'RUNNING'""",
        ).params(
            precheck?.endpoint, precheck?.verb, precheck?.requestJson, precheck?.status, precheck?.responseJson,
            write?.endpoint, write?.verb, write?.requestJson, write?.status, write?.responseJson,
            outcome.name, reason?.take(200), Timestamp.from(now), tenantId, id,
        ).update() > 0
    }

    fun find(tenantId: UUID, id: UUID): ActionRecord? =
        jdbc.sql("$SELECT where tenant_id = ? and id = ?").params(tenantId, id).query { rs, _ -> map(rs) }.optional().orElse(null)

    /** Newest first; [page] is zero-based. */
    fun page(tenantId: UUID, page: Int, size: Int): List<ActionRecord> =
        jdbc.sql("$SELECT where tenant_id = ? order by started_at desc, id limit ? offset ?")
            .params(tenantId, size, page.toLong() * size).query { rs, _ -> map(rs) }.list()

    /** Finished actions since [since], newest first, for Home's "done recently". */
    fun recent(tenantId: UUID, since: Instant, limit: Int): List<ActionRecord> =
        jdbc.sql("$SELECT where tenant_id = ? and outcome <> 'RUNNING' and started_at >= ? order by started_at desc, id limit ?")
            .params(tenantId, Timestamp.from(since), limit).query { rs, _ -> map(rs) }.list()

    fun latestForProposal(tenantId: UUID, proposalId: UUID): ActionRecord? =
        jdbc.sql("$SELECT where tenant_id = ? and proposal_id = ? order by started_at desc, id limit 1")
            .params(tenantId, proposalId).query { rs, _ -> map(rs) }.optional().orElse(null)

    /** Attempts that reached, or may have reached, Google since [since]: what the daily rate counts (spec §4.3). */
    fun countSince(tenantId: UUID, since: Instant): Int =
        jdbc.sql("select count(*) from action_evidence where tenant_id = ? and started_at >= ? and outcome in ('RUNNING', 'DONE', 'FAILED', 'UNKNOWN_OUTCOME')")
            .params(tenantId, Timestamp.from(since)).query(Int::class.java).single()

    /** Whether any other action on [seatId] finished DONE or UNKNOWN after [after]: an undo would then not restore what the admin saw. */
    fun laterActionOnSeat(tenantId: UUID, seatId: UUID, after: Instant, excluding: UUID): Boolean =
        jdbc.sql(
            """select exists (select 1 from action_evidence where tenant_id = ? and subject_id = ? and id <> ?
                 and started_at > ? and outcome in ('RUNNING', 'DONE', 'UNKNOWN_OUTCOME'))""",
        ).params(tenantId, seatId, excluding, Timestamp.from(after)).query(Boolean::class.java).single()

    /** A claim older than [olderThan] belongs to a process that died mid-call: nobody knows whether the write left. */
    fun reapStaleClaims(olderThan: Instant, now: Instant): List<Pair<UUID, UUID>> =
        jdbc.sql(
            """update action_evidence set outcome = 'UNKNOWN_OUTCOME', reason = 'CLAIM_TIMED_OUT', finished_at = ?
               where outcome = 'RUNNING' and started_at < ? returning tenant_id, proposal_id""",
        ).params(Timestamp.from(now), Timestamp.from(olderThan)).query { rs, _ -> rs.getObject("tenant_id", UUID::class.java) to rs.getObject("proposal_id", UUID::class.java) }.list()

    /** Retention: 365 days (spec §2.3). */
    fun pruneFinishedBefore(cutoff: Instant): Int =
        jdbc.sql("delete from action_evidence where outcome <> 'RUNNING' and finished_at < ?").param(Timestamp.from(cutoff)).update()

    private fun call(rs: ResultSet, prefix: String): RecordedCall? {
        val endpoint = rs.getString("${prefix}_endpoint") ?: return null
        return RecordedCall(endpoint, rs.getString("${prefix}_verb"), rs.getString("${prefix}_request"),
            rs.getInt("${prefix}_status").let { if (rs.wasNull()) null else it }, rs.getString("${prefix}_response"))
    }

    private fun map(rs: ResultSet) = ActionRecord(
        id = rs.getObject("id", UUID::class.java),
        tenantId = rs.getObject("tenant_id", UUID::class.java),
        proposalId = rs.getObject("proposal_id", UUID::class.java),
        kind = ProposalKind.valueOf(rs.getString("kind")),
        subjectId = rs.getObject("subject_id", UUID::class.java),
        skuId = rs.getString("sku_id"),
        productId = rs.getString("product_id"),
        precheck = call(rs, "precheck"),
        write = call(rs, "write"),
        outcome = ActionOutcome.valueOf(rs.getString("outcome")),
        reason = rs.getString("reason"),
        approvedBy = rs.getString("approved_by"),
        approvedAt = rs.getTimestamp("approved_at")?.toInstant(),
        undoOfActionId = rs.getObject("undo_of_action_id", UUID::class.java),
        startedAt = rs.getTimestamp("started_at").toInstant(),
        finishedAt = rs.getTimestamp("finished_at")?.toInstant(),
    )

    private companion object {
        const val SELECT = """select id, tenant_id, proposal_id, kind, subject_id, sku_id, product_id,
            precheck_endpoint, precheck_verb, precheck_request, precheck_status, precheck_response,
            write_endpoint, write_verb, write_request, write_status, write_response,
            outcome, reason, approved_by, approved_at, undo_of_action_id, started_at, finished_at from action_evidence"""
    }
}
```

- [ ] **Step 11: Write the failing `ActionRepositoryTest.kt`** (Postgres, `PostgresTestBase`; seed a tenant, a seat and a proposal with plain SQL as `MigrationTest.seedTenant` does)

```kotlin
package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.agent.ActionOutcome
import com.licencereclaim.agent.HoldReason
import com.licencereclaim.agent.ProposalCandidate
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.ProposalState
import com.licencereclaim.agent.Realisable
import com.licencereclaim.agent.RecordedCall
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.agent.DecisionChannel
import com.licencereclaim.money.Currency
import com.licencereclaim.pricing.PriceProvenance
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Duration
import java.time.Instant
import java.util.UUID

class ActionRepositoryTest(
    @Autowired val jdbc: JdbcClient,
    @Autowired val actions: ActionRepository,
    @Autowired val proposals: ProposalRepository,
    @Autowired val tenants: TenantRepository,
) : PostgresTestBase() {
    private val now = Instant.parse("2026-10-31T10:00:00Z")

    private fun seat(tenantId: UUID): UUID {
        val id = UUID.randomUUID()
        jdbc.sql(
            """insert into seat (id, tenant_id, google_user_id, primary_email, suspended, archived, org_unit_path, creation_time, first_seen_at, last_seen_at)
               values (?, ?, ?, ?, false, false, '/', now(), now(), now())""",
        ).params(id, tenantId, "g-$id", "u-$id@t.test").update()
        return id
    }

    private fun approved(tenantId: UUID, seatId: UUID, sku: String = "sku-1"): UUID {
        val c = ProposalCandidate(ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seatId, sku, emptyList(), 1000, Currency.EUR, PriceProvenance.LIST_PRICE_ESTIMATE, Realisable.NOW, "x")
        val id = proposals.insertAll(tenantId, listOf(c), now, now.plus(Duration.ofDays(14))).single()
        assertThat(proposals.decide(tenantId, id, ProposalState.APPROVED, "admin@t.test", DecisionChannel.APP, null, null, now)).isTrue()
        return id
    }

    @Test
    fun `one claim per proposal, finished with both calls verbatim, counted by the day`() {
        val t = tenants.create("C-act-1", "act1.test").id
        val s = seat(t)
        val p = proposals.find(t, approved(t, s))!!
        val claim = actions.claim(t, p, "Google-Apps", "admin@t.test", p.decidedAt, now)
        assertThat(claim).isNotNull()
        assertThat(actions.claim(t, p, "Google-Apps", "admin@t.test", p.decidedAt, now)).describedAs("a second claim while one runs").isNull()
        assertThat(actions.countSince(t, now.minus(Duration.ofDays(1)))).isEqualTo(1)

        val pre = RecordedCall("licensing.licenseAssignments.get", "GET", """{"userId":"u@t.test"}""", 200, """{"skuId":"sku-1"}""")
        val write = RecordedCall("licensing.licenseAssignments.delete", "DELETE", """{"userId":"u@t.test"}""", 200, """{"raw":""}""")
        assertThat(actions.finish(t, claim!!, pre, write, ActionOutcome.DONE, null, now.plusSeconds(2))).isTrue()
        val row = actions.find(t, claim)!!
        assertThat(row.outcome).isEqualTo(ActionOutcome.DONE)
        assertThat(row.precheck).isEqualTo(pre)
        assertThat(row.write?.verb).isEqualTo("DELETE")
        assertThat(row.write?.responseJson).isEqualTo("""{"raw": ""}""")
        assertThat(row.approvedBy).isEqualTo("admin@t.test")
        assertThat(row.finishedAt).isEqualTo(now.plusSeconds(2))
        assertThat(actions.finish(t, claim, pre, write, ActionOutcome.DONE, null, now)).describedAs("finishing twice").isFalse()
        assertThat(actions.latestForProposal(t, p.id)?.id).isEqualTo(claim)
        assertThat(actions.recent(t, now.minus(Duration.ofDays(7)), 5)).hasSize(1)
        assertThat(actions.page(t, 0, 10)).hasSize(1)
    }

    @Test
    fun `another tenant's action is not found, and a stale claim is reaped as unknown`() {
        val a = tenants.create("C-act-a", "acta.test").id
        val b = tenants.create("C-act-b", "actb.test").id
        val p = proposals.find(a, approved(a, seat(a)))!!
        val claim = actions.claim(a, p, null, null, null, now.minus(Duration.ofMinutes(11)))!!
        assertThat(actions.find(b, claim)).isNull()
        val reaped = actions.reapStaleClaims(now.minus(Duration.ofMinutes(10)), now)
        assertThat(reaped).containsExactly(a to p.id)
        assertThat(actions.find(a, claim)!!.outcome).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
        assertThat(actions.find(a, claim)!!.reason).isEqualTo("CLAIM_TIMED_OUT")
    }

    @Test
    fun `holds, pending approvals, settling unknown outcomes, and an undo row`() {
        val t = tenants.create("C-act-h", "acth.test").id
        val s = seat(t)
        val id = approved(t, s)
        assertThat(proposals.pendingApprovals(t, now).map { it.id }).containsExactly(id)
        assertThat(proposals.tenantsWithPendingApprovals(now)).contains(t)
        assertThat(proposals.setHold(t, id, HoldReason.UNKNOWN_OUTCOME)).isTrue()
        assertThat(proposals.find(t, id)!!.holdReason).isEqualTo(HoldReason.UNKNOWN_OUTCOME)
        assertThat(proposals.pendingApprovals(t, now)).describedAs("an unknown outcome is not re-run").isEmpty()
        assertThat(proposals.tenantsWithPendingApprovals(now)).doesNotContain(t)

        // A finding the proposal rests on: settle both ways.
        val f = UUID.randomUUID()
        jdbc.sql("update agent_proposal set finding_ids = ? where id = ?").params(arrayOf(f), id).update()
        assertThat(proposals.settleUnknown(t, emptyList(), setOf(f), now)).describedAs("a seat the scan could not judge settles nothing").isEqualTo(0 to 0)
        assertThat(proposals.find(t, id)!!.state).isEqualTo(ProposalState.APPROVED)
        assertThat(proposals.settleUnknown(t, listOf(f), emptySet(), now)).isEqualTo(1 to 0)
        assertThat(proposals.find(t, id)!!.state).isEqualTo(ProposalState.EXECUTED)
        assertThat(proposals.find(t, id)!!.holdReason).isNull()

        val id2 = approved(t, s, "sku-2")
        proposals.setHold(t, id2, HoldReason.UNKNOWN_OUTCOME)
        assertThat(proposals.settleUnknown(t, emptyList(), emptySet(), now)).isEqualTo(0 to 1)
        assertThat(proposals.find(t, id2)!!.state).isEqualTo(ProposalState.FAILED)

        val id3 = approved(t, s, "sku-3")
        assertThat(proposals.finishExecution(t, id3, ProposalState.SKIPPED_CHANGED, now)).isTrue()
        assertThat(proposals.finishExecution(t, id3, ProposalState.EXECUTED, now)).describedAs("not APPROVED any more").isFalse()

        val undo = ProposalCandidate(ProposalKind.REASSIGN_LICENCE, SubjectType.SEAT, s, "sku-1", emptyList(), null, null, null, Realisable.NONE, "undo")
        val actionId = UUID.randomUUID()
        val undoId = proposals.insertUndo(t, undo, actionId, "admin@t.test", now, now.plus(Duration.ofDays(14)))
        val row = proposals.find(t, undoId!!)!!
        assertThat(row.state).isEqualTo(ProposalState.APPROVED)
        assertThat(row.undoOfActionId).isEqualTo(actionId)
        assertThat(row.decidedBy).isEqualTo("admin@t.test")
        assertThat(proposals.insertUndo(t, undo, actionId, null, now, now.plus(Duration.ofDays(14)))).describedAs("same key open").isNull()
    }
}
```

- [ ] **Step 12: Run both repository tests; expect PASS** (`./gradlew test --tests 'com.licencereclaim.persistence.ActionRepositoryTest'`). Fix the `seat` insert columns against `V1__init.sql` if the seat table has further not-null columns (`first_seen_at`, `last_seen_at` exist per `MigrationTest`).

- [ ] **Step 13: `CredentialRepository` scopes and `ScanResultRepository.licenceProductId`**

```kotlin
    /** The scopes Google granted this tenant's credential, as stored at connect or by an incremental grant. */
    fun grantedScopes(tenantId: UUID): List<String> =
        jdbc.sql("select granted_scopes from oauth_credential where tenant_id = ?").param(tenantId)
            .query { rs, _ -> (rs.getArray("granted_scopes").array as Array<*>).map { it as String } }.optional().orElse(emptyList())

    /** An incremental grant that came back without a refresh token (a repeat consent): the scopes are still recorded. */
    fun addScopes(tenantId: UUID, scopes: Collection<String>) {
        jdbc.sql(
            """update oauth_credential set granted_scopes = (select array(select distinct unnest(granted_scopes || ?::text[]))), updated_at = now()
               where tenant_id = ?""",
        ).params(scopes.toTypedArray(), tenantId).update()
    }
```

```kotlin
    /** The Licensing product the scan saw [skuId] under for [seatId]: the write path needs both ids. */
    fun licenceProductId(tenantId: UUID, jobId: UUID, seatId: UUID, skuId: String): String? =
        jdbc.sql("select product_id from seat_licence where tenant_id = ? and scan_job_id = ? and seat_id = ? and sku_id = ?")
            .params(tenantId, jobId, seatId, skuId).query(String::class.java).optional().orElse(null)
```

Add to `CredentialRepositoryTest` (existing file): save with two scopes, `addScopes` with one old and one new, assert three distinct scopes come back.

- [ ] **Step 14: `OAuthScopes` and `OAuthScopeTest`**

In `OAuthScopes.kt` add:

```kotlin
    /**
     * The one write scope (agent spec §4.5), requested incrementally the first time an admin
     * approves a suspension, never on the Connect screen. Sensitive, not restricted (Rule 1).
     */
    const val DIRECTORY_WRITE = "https://www.googleapis.com/auth/admin.directory.user"

    /** Everything the verified app may hold: the connect set plus the write scope. */
    val WITH_ACTIONS: List<String> = SENSITIVE + DIRECTORY_WRITE

    fun hasDirectoryWrite(granted: Collection<String>): Boolean = DIRECTORY_WRITE in normaliseGranted(granted)
```

`OAuthScopes` is `internal`; make `DIRECTORY_WRITE`, `WITH_ACTIONS`, `hasDirectoryWrite` reachable by making the object `object OAuthScopes` (public), keeping its KDoc.

Add to `OAuthScopeTest`:

```kotlin
    @Test
    fun `the full set is the connect set plus exactly the directory write scope, and the connect set is unchanged`() {
        assertThat(OAuthScopes.WITH_ACTIONS).containsExactlyInAnyOrderElementsOf(GoogleOAuthService.SCOPES + "https://www.googleapis.com/auth/admin.directory.user")
        assertThat(OAuthScopes.WITH_ACTIONS).noneMatch { it.contains("auth/gmail.") || it.contains("auth/drive") || it.contains("auth/calendar") || it.contains("mail.google.com") }
        assertThat(OAuthScopes.hasDirectoryWrite(listOf("https://www.googleapis.com/auth/admin.directory.user.readonly"))).isFalse()
        assertThat(OAuthScopes.hasDirectoryWrite(OAuthScopes.WITH_ACTIONS)).isTrue()
    }
```

- [ ] **Step 15: `AgentProperties` and `application.yml`**

Add to `AgentProperties`: `@Value("\${agent.action-sweep-interval-ms:60000}") val actionSweepIntervalMs: Long = 60_000,` and in `requireComplete`: `require(actionSweepIntervalMs > 0) { "agent.action-sweep-interval-ms must be positive" }`. Update the `actionsEnabled` KDoc: "Step 2: approvals execute; off, approve is refused and no runner sweeps." In `application.yml` under `agent:` add `action-sweep-interval-ms: ${AGENT_ACTION_SWEEP_INTERVAL_MS:60000}`. Add a case to `AgentPropertiesTest`: a zero interval is refused.

- [ ] **Step 16: Rewrite the build guard in `ArchitectureTest.kt`**

Replace the body of `no source performs a mutating HTTP call to a Google host` so the rule is a function applied to a file list, exempting `/google/write/`, and add three tests:

```kotlin
    /** The rule itself, over any file list, so a test can prove it still bites. */
    private fun mutatingOffenders(files: List<File>): List<File> = files.filter { file ->
        val text = file.readText()
        val textExcludingOAuthHost = text.replace("oauth2.googleapis.com", "")
        listOf(".delete(", ".put(", ".patch(", ".post(").any { it in text } && "googleapis.com" in textExcludingOAuthHost
    }

    private fun inWritePackage(f: File) = f.path.replace('\\', '/').contains("/google/write/")

    @Test
    fun `no source outside the write package performs a mutating HTTP call to a Google host`() {
        assertThat(mutatingOffenders(mainSources.filterNot(::inWritePackage))).describedAs("mutating Google call").isEmpty()
    }

    /** The deny rule is proven on a synthetic offender, so an edit that blunts it fails here (spec §10). */
    @Test
    fun `the deny rule still catches a mutating call outside the write package`() {
        val dir = java.nio.file.Files.createTempDirectory("arch").toFile()
        val offender = File(dir, "Rogue.kt").apply { writeText("val x = restClient.delete().uri(\"https://licensing.googleapis.com/x\")") }
        assertThat(mutatingOffenders(listOf(offender))).containsExactly(offender)
        offender.delete(); dir.delete()
    }

    /**
     * Agent spec §4.6: inside `google/write/` exactly three mutating verbs exist, each on one path
     * template, and no other mutating verb or Google path appears. The paths are pinned as literals
     * here, not read from the code, so a fourth endpoint cannot slip in by editing a constant.
     */
    @Test
    fun `the write package holds exactly the three allowed mutating endpoints`() {
        val writeSources = mainSources.filter(::inWritePackage)
        assertThat(writeSources.map { it.name }).contains("HttpGoogleWorkspaceWriter.kt", "GoogleWorkspaceWriter.kt")
        val text = writeSources.joinToString("\n") { it.readText() }
        assertThat(text).doesNotContain(".patch(")
        // Every string literal that starts with a slash: the URL segments the writer concatenates, and nothing else may.
        val paths = Regex("\"(/[^\"]*)\"").findAll(text).map { it.groupValues[1] }.toSet()
        assertThat(paths).containsExactlyInAnyOrder(
            "/apps/licensing/v1/product/", "/sku/", "/user/", "/user",
            "/admin/directory/v1/users/",
        )
        assertThat(Regex("\\.delete\\(").findAll(text).count()).isEqualTo(1)
        assertThat(Regex("\\.post\\(").findAll(text).count()).isEqualTo(1)
        assertThat(Regex("\\.put\\(").findAll(text).count()).isEqualTo(1)
    }

    /** Spec §4.6: the writer has one caller. */
    @Test
    fun `GoogleWorkspaceWriter is referenced only from the write package and ActionExecutor`() {
        val users = mainSources.filter { "GoogleWorkspaceWriter" in it.readText() }
        assertThat(users).isNotEmpty()
        assertThat(users.filterNot { inWritePackage(it) || it.name == "ActionExecutor.kt" }.map { it.path }).isEmpty()
    }
```

Add `"ActionRules.kt"` and `"ActionModel.kt"` to `PURE_AGENT_FILES`. Update the class KDoc: step 2 added the allow-listed write package; the path literals the allow-list pins are the segments `HttpGoogleWorkspaceWriter` concatenates (Task 2 writes URLs from exactly those five string literals).

- [ ] **Step 17: Run the whole backend suite** (`./gradlew test`). Expected: `ArchitectureTest`'s allow-list test FAILS (no write package yet) and the single-caller test FAILS (no reference yet). Mark both `@Disabled("Task 2 adds the write package")` for this commit only, with Task 2 re-enabling them. Everything else green.

- [ ] **Step 18: Commit**

```bash
git checkout -b agent-step-2
git add -A
git commit -m "Agent step 2: action schema (V28, V29), the action model and rules, repositories, the write scope constants, and the build guard's allow-list and single-caller tests

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

### Task 2: The write package: `GoogleWorkspaceWriter`, its HTTP implementation and the factory bean

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/google/write/GoogleWorkspaceWriter.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/google/write/HttpGoogleWorkspaceWriter.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/google/write/GoogleWriteConfig.kt`
- Modify: `backend/src/test/kotlin/com/licencereclaim/ArchitectureTest.kt` (remove the two `@Disabled`)
- Test: `backend/src/test/kotlin/com/licencereclaim/google/write/HttpGoogleWorkspaceWriterTest.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/google/write/FakeGoogleWorkspaceWriter.kt` (test support, used by Tasks 3 and 4)

**Interfaces:**
- Consumes: `Transport`, `RecordedCall` (`agent/ActionModel.kt`); `RestClient` bean (`config/RestClientConfig`); `GoogleOAuthService.accessTokenSource(tenantId)`; `GoogleRetry.DEFAULT_*` constants for the retry shape.
- Produces:
  - `data class GoogleCall(val endpoint: String, val verb: String, val requestJson: String, val status: Int?, val responseJson: String?, val transport: Transport) { fun recorded(): RecordedCall }`
  - `interface GoogleWorkspaceWriter { fun getLicenceAssignment(productId, skuId, userEmail): GoogleCall; fun getUser(userId): GoogleCall; fun releaseLicence(productId, skuId, userEmail): GoogleCall; fun reassignLicence(productId, skuId, userEmail): GoogleCall; fun setSuspended(userId, suspended: Boolean): GoogleCall }`
  - `fun interface GoogleWriterFactory { fun forTenant(tenantId: UUID): GoogleWorkspaceWriter }` (a Spring bean)
  - `class HttpGoogleWorkspaceWriter(restClient, accessToken: () -> String, licensingBaseUrl = DEFAULT_LICENSING_BASE_URL, adminBaseUrl = DEFAULT_ADMIN_BASE_URL, maxAttempts = 3, baseBackoffMs = 1000, sleep: (Long) -> Unit = Thread::sleep)`
  - Endpoint names on `GoogleCall.endpoint`: `licensing.licenseAssignments.get`, `licensing.licenseAssignments.delete`, `licensing.licenseAssignments.insert`, `directory.users.get`, `directory.users.update`.

- [ ] **Step 1: Write the failing `HttpGoogleWorkspaceWriterTest.kt`** (MockWebServer, as `HttpGoogleWorkspaceClientTest` does)

```kotlin
package com.licencereclaim.google.write

import com.licencereclaim.agent.Transport
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.boot.web.client.ClientHttpRequestFactories
import org.springframework.boot.web.client.ClientHttpRequestFactorySettings
import org.springframework.web.client.RestClient
import java.time.Duration

class HttpGoogleWorkspaceWriterTest {
    private lateinit var server: MockWebServer
    private val waits = mutableListOf<Long>()

    @BeforeEach fun start() { server = MockWebServer(); server.start() }
    @AfterEach fun stop() { server.shutdown() }

    private fun writer(readTimeoutMs: Long = 2_000): HttpGoogleWorkspaceWriter {
        val base = server.url("").toString().trimEnd('/')
        val settings = ClientHttpRequestFactorySettings.DEFAULTS.withConnectTimeout(Duration.ofSeconds(2)).withReadTimeout(Duration.ofMillis(readTimeoutMs))
        return HttpGoogleWorkspaceWriter(
            restClient = RestClient.builder().requestFactory(ClientHttpRequestFactories.get(settings)).build(),
            accessToken = { "tok" }, licensingBaseUrl = base, adminBaseUrl = base, maxAttempts = 3, baseBackoffMs = 1, sleep = { waits += it },
        )
    }

    @Test
    fun `release sends one DELETE to the exact licensing path with the bearer token and records the answer verbatim`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))
        val call = writer().releaseLicence("Google-Apps", "1010020027", "Alex@Example.com")
        val req = server.takeRequest()
        assertThat(req.method).isEqualTo("DELETE")
        assertThat(req.path).isEqualTo("/apps/licensing/v1/product/Google-Apps/sku/1010020027/user/Alex%40Example.com")
        assertThat(req.getHeader("Authorization")).isEqualTo("Bearer tok")
        assertThat(call.endpoint).isEqualTo("licensing.licenseAssignments.delete")
        assertThat(call.verb).isEqualTo("DELETE")
        assertThat(call.status).isEqualTo(200)
        assertThat(call.transport).isEqualTo(Transport.ANSWERED)
        assertThat(call.requestJson).isEqualTo("""{"productId":"Google-Apps","skuId":"1010020027","userId":"Alex@Example.com"}""")
        assertThat(call.responseJson).describedAs("an empty body is still valid jsonb").isEqualTo("""{"raw":""}""")
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun `reassign POSTs the userId body to the collection path, suspend PUTs the flag to the user`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"userId":"a@x.test","skuId":"1010020027"}"""))
        val insert = writer().reassignLicence("Google-Apps", "1010020027", "a@x.test")
        val req = server.takeRequest()
        assertThat(req.method).isEqualTo("POST")
        assertThat(req.path).isEqualTo("/apps/licensing/v1/product/Google-Apps/sku/1010020027/user")
        assertThat(req.body.readUtf8()).isEqualTo("""{"userId":"a@x.test"}""")
        assertThat(req.getHeader("Content-Type")).startsWith("application/json")
        assertThat(insert.endpoint).isEqualTo("licensing.licenseAssignments.insert")
        assertThat(insert.responseJson).isEqualTo("""{"userId":"a@x.test","skuId":"1010020027"}""")

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"g1","suspended":true}"""))
        val put = writer().setSuspended("g1", true)
        val req2 = server.takeRequest()
        assertThat(req2.method).isEqualTo("PUT")
        assertThat(req2.path).isEqualTo("/admin/directory/v1/users/g1")
        assertThat(req2.body.readUtf8()).isEqualTo("""{"suspended":true}""")
        assertThat(put.endpoint).isEqualTo("directory.users.update")
        assertThat(put.requestJson).isEqualTo("""{"userId":"g1","suspended":true}""")
    }

    @Test
    fun `the precondition reads are GETs on the same paths, with projection basic for the user`() {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":404}}"""))
        val lic = writer().getLicenceAssignment("Google-Apps", "1010020027", "a@x.test")
        assertThat(server.takeRequest().let { it.method to it.path }).isEqualTo("GET" to "/apps/licensing/v1/product/Google-Apps/sku/1010020027/user/a%40x.test")
        assertThat(lic.endpoint).isEqualTo("licensing.licenseAssignments.get")
        assertThat(lic.status).isEqualTo(404)
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"suspended":false}"""))
        val user = writer().getUser("g1")
        assertThat(server.takeRequest().let { it.method to it.path }).isEqualTo("GET" to "/admin/directory/v1/users/g1?projection=basic&fields=id%2CprimaryEmail%2Csuspended")
        assertThat(user.endpoint).isEqualTo("directory.users.get")
        assertThat(user.responseJson).isEqualTo("""{"suspended":false}""")
    }

    @Test
    fun `a 403 is answered once, never retried`() {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":403,"errors":[{"reason":"forbidden"}]}}"""))
        val call = writer().releaseLicence("p", "s", "u@x")
        assertThat(call.status).isEqualTo(403)
        assertThat(call.transport).isEqualTo(Transport.ANSWERED)
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(waits).isEmpty()
    }

    @Test
    fun `a 429 is retried with Retry-After, then the last answer is recorded`() {
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "2").setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(429).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(429).setBody("{}"))
        val call = writer().releaseLicence("p", "s", "u@x")
        assertThat(server.requestCount).isEqualTo(3)
        assertThat(call.status).isEqualTo(429)
        assertThat(waits).hasSize(2)
        assertThat(waits[0]).isGreaterThanOrEqualTo(2_000)
    }

    @Test
    fun `a 5xx is answered once and never retried, since the write may have landed`() {
        server.enqueue(MockResponse().setResponseCode(503).setBody("<html>bad gateway</html>"))
        val call = writer().releaseLicence("p", "s", "u@x")
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(call.status).isEqualTo(503)
        assertThat(call.transport).isEqualTo(Transport.ANSWERED)
        assertThat(call.responseJson).isEqualTo("""{"raw":"<html>bad gateway</html>"}""")
    }

    @Test
    fun `a read timeout after sending is MAY_HAVE_BEEN_SENT with no status and no retry`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val call = writer(readTimeoutMs = 200).releaseLicence("p", "s", "u@x")
        assertThat(call.transport).isEqualTo(Transport.MAY_HAVE_BEEN_SENT)
        assertThat(call.status).isNull()
        assertThat(call.responseJson).isNull()
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun `a connection refused is retried and ends NOT_SENT`() {
        val port = server.port
        server.shutdown()
        val w = HttpGoogleWorkspaceWriter(RestClient.builder().build(), { "tok" }, "http://127.0.0.1:$port", "http://127.0.0.1:$port", maxAttempts = 3, baseBackoffMs = 1, sleep = { waits += it })
        val call = w.releaseLicence("p", "s", "u@x")
        assertThat(call.transport).isEqualTo(Transport.NOT_SENT)
        assertThat(call.status).isNull()
        assertThat(waits).hasSize(2)
        server = MockWebServer(); server.start() // for @AfterEach
    }

    @Test
    fun `the access token is read per call, never cached here`() {
        var n = 0
        val base = server.url("").toString().trimEnd('/')
        val w = HttpGoogleWorkspaceWriter(RestClient.builder().build(), { "tok-${++n}" }, base, base, maxAttempts = 1, baseBackoffMs = 1, sleep = {})
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        w.getUser("g1"); w.getUser("g1")
        assertThat(server.takeRequest().getHeader("Authorization")).isEqualTo("Bearer tok-1")
        assertThat(server.takeRequest().getHeader("Authorization")).isEqualTo("Bearer tok-2")
    }
}
```

- [ ] **Step 2: Run it; expect compilation failure** (`./gradlew test --tests 'com.licencereclaim.google.write.*'`).

- [ ] **Step 3: Write `GoogleWorkspaceWriter.kt`**

```kotlin
package com.licencereclaim.google.write

import com.licencereclaim.agent.RecordedCall
import com.licencereclaim.agent.Transport
import java.util.UUID

/**
 * One Google call as it happened, for `action_evidence` (Rule 8). [status] and [responseJson] are
 * null when no answer came back; [transport] says whether the request left at all.
 */
data class GoogleCall(
    val endpoint: String,
    val verb: String,
    val requestJson: String,
    val status: Int?,
    val responseJson: String?,
    val transport: Transport,
) {
    fun recorded() = RecordedCall(endpoint, verb, requestJson, status, responseJson)
}

/**
 * The only Google writes this product makes (agent spec §4.1, §4.6), plus the two reads that
 * check their preconditions. Three mutating calls, each one endpoint and one verb; the build
 * ([com.licencereclaim.ArchitectureTest]) pins the endpoints and verbs inside this package and
 * allows exactly one caller, [com.licencereclaim.agent.ActionExecutor], which runs them only for
 * an APPROVED proposal (Rule 8). Nothing here retries a request that may have left.
 */
interface GoogleWorkspaceWriter {
    /** `licenseAssignments.get`: 200 with the assignment, 404 when the user does not hold the SKU. */
    fun getLicenceAssignment(productId: String, skuId: String, userEmail: String): GoogleCall
    /** `users.get` with `projection=basic`: the `suspended` flag is what the caller reads. */
    fun getUser(userId: String): GoogleCall
    /** `licenseAssignments.delete`. */
    fun releaseLicence(productId: String, skuId: String, userEmail: String): GoogleCall
    /** `licenseAssignments.insert`: the undo of a release (spec §4.4). */
    fun reassignLicence(productId: String, skuId: String, userEmail: String): GoogleCall
    /** `users.update` with `{"suspended": ...}`; the Directory API applies patch semantics to `update`. */
    fun setSuspended(userId: String, suspended: Boolean): GoogleCall
}

/** A writer whose access tokens are the tenant's; built per execution, never cached. */
fun interface GoogleWriterFactory {
    fun forTenant(tenantId: UUID): GoogleWorkspaceWriter
}
```

- [ ] **Step 4: Write `HttpGoogleWorkspaceWriter.kt`**

```kotlin
package com.licencereclaim.google.write

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.agent.Transport
import org.slf4j.LoggerFactory
import org.springframework.http.MediaType
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient
import java.net.ConnectException
import java.net.URI
import java.net.URLEncoder
import java.net.UnknownHostException
import kotlin.random.Random

/**
 * The RestClient implementation of [GoogleWorkspaceWriter]. Two things differ from the read
 * client's retry ([com.licencereclaim.google.GoogleRetry]): a retry happens only when the request
 * provably did not change anything (it never left, or Google answered 429 before processing it),
 * at most [maxAttempts] times; and nothing is thrown. Every outcome, including no answer at all,
 * comes back as a [GoogleCall] for the evidence row, and [com.licencereclaim.agent.ActionRules]
 * decides what it means.
 *
 * URLs are built from the five path segments below and nothing else: [com.licencereclaim.ArchitectureTest]
 * reads every slash-opening string literal in this package and allows exactly those.
 */
class HttpGoogleWorkspaceWriter(
    private val restClient: RestClient,
    private val accessToken: () -> String,
    private val licensingBaseUrl: String = DEFAULT_LICENSING_BASE_URL,
    private val adminBaseUrl: String = DEFAULT_ADMIN_BASE_URL,
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    private val baseBackoffMs: Long = 1_000L,
    private val sleep: (Long) -> Unit = Thread::sleep,
) : GoogleWorkspaceWriter {
    private val json = ObjectMapper()
    private val log = LoggerFactory.getLogger(HttpGoogleWorkspaceWriter::class.java)

    override fun getLicenceAssignment(productId: String, skuId: String, userEmail: String): GoogleCall =
        perform("licensing.licenseAssignments.get", "GET", licenceUrl(productId, skuId, userEmail), licenceParams(productId, skuId, userEmail), null)

    override fun getUser(userId: String): GoogleCall =
        perform("directory.users.get", "GET", "$adminBaseUrl$USERS$userId?projection=basic&fields=${enc("id,primaryEmail,suspended")}", mapOf("userId" to userId), null)

    override fun releaseLicence(productId: String, skuId: String, userEmail: String): GoogleCall =
        perform("licensing.licenseAssignments.delete", "DELETE", licenceUrl(productId, skuId, userEmail), licenceParams(productId, skuId, userEmail), null)

    override fun reassignLicence(productId: String, skuId: String, userEmail: String): GoogleCall =
        perform("licensing.licenseAssignments.insert", "POST", "$licensingBaseUrl$PRODUCT$productId$SKU$skuId$USER_COLLECTION",
            licenceParams(productId, skuId, userEmail), json.writeValueAsString(mapOf("userId" to userEmail)))

    override fun setSuspended(userId: String, suspended: Boolean): GoogleCall =
        perform("directory.users.update", "PUT", "$adminBaseUrl$USERS$userId", mapOf("userId" to userId, "suspended" to suspended), json.writeValueAsString(mapOf("suspended" to suspended)))

    private fun licenceUrl(productId: String, skuId: String, userEmail: String) = "$licensingBaseUrl$PRODUCT$productId$SKU$skuId$USER$ { enc(userEmail) }"
    private fun licenceParams(productId: String, skuId: String, userEmail: String) = mapOf("productId" to productId, "skuId" to skuId, "userId" to userEmail)

    private class Answer(val status: Int, val body: String, val retryAfterMs: Long?)

    private fun perform(endpoint: String, verb: String, url: String, params: Map<String, Any?>, body: String?): GoogleCall {
        val requestJson = json.writeValueAsString(params)
        var last: GoogleCall? = null
        for (attempt in 0 until maxAttempts) {
            val call = attempt(endpoint, verb, url, requestJson, body)
            last = call
            val retryable = call.transport == Transport.NOT_SENT || call.status == 429
            if (!retryable || attempt == maxAttempts - 1) return call
            val wait = maxOf((1L shl attempt) * baseBackoffMs + Random.nextLong(baseBackoffMs.coerceAtLeast(1L)), retryAfter(call))
            log.warn("Google {} {} did not go through (attempt {}/{}); retrying in {}ms", verb, endpoint, attempt + 1, maxAttempts, wait)
            sleep(wait)
        }
        return last!!
    }

    private val retryAfterByCall = java.util.WeakHashMap<GoogleCall, Long>()
    private fun retryAfter(call: GoogleCall): Long = synchronized(retryAfterByCall) { retryAfterByCall[call] ?: 0L }

    private fun attempt(endpoint: String, verb: String, url: String, requestJson: String, body: String?): GoogleCall {
        val uri = URI.create(url)
        val spec = when (verb) {
            "GET" -> restClient.get().uri(uri)
            "DELETE" -> restClient.delete().uri(uri)
            "POST" -> restClient.post().uri(uri).contentType(MediaType.APPLICATION_JSON).body(body!!)
            "PUT" -> restClient.put().uri(uri).contentType(MediaType.APPLICATION_JSON).body(body!!)
            else -> error("verb $verb is not one this writer makes")
        }
        return try {
            val answer = spec.header("Authorization", "Bearer ${accessToken()}").exchange { _, response ->
                Answer(response.statusCode.value(), response.body.readBytes().toString(Charsets.UTF_8), response.headers.getFirst("Retry-After")?.trim()?.toLongOrNull()?.let { it * 1000 })
            } ?: return GoogleCall(endpoint, verb, requestJson, null, null, Transport.MAY_HAVE_BEEN_SENT)
            GoogleCall(endpoint, verb, requestJson, answer.status, asJson(answer.body), Transport.ANSWERED)
                .also { c -> answer.retryAfterMs?.let { ms -> synchronized(retryAfterByCall) { retryAfterByCall[c] = ms.coerceAtMost(MAX_RETRY_AFTER_MS) } } }
        } catch (e: ResourceAccessException) {
            // Only a failure to connect proves nothing left; a timeout mid-exchange proves nothing (spec §4.3).
            val notSent = generateSequence<Throwable>(e) { it.cause }.any { it is ConnectException || it is UnknownHostException }
            GoogleCall(endpoint, verb, requestJson, null, null, if (notSent) Transport.NOT_SENT else Transport.MAY_HAVE_BEEN_SENT)
        }
    }

    /** `action_evidence` columns are jsonb: a body that is not JSON (an HTML 503, an empty 200) is kept verbatim inside `{"raw": ...}`. */
    private fun asJson(body: String): String {
        val parsed = try { json.readTree(body) } catch (e: Exception) { null }
        return if (parsed != null && !parsed.isMissingNode) body else json.writeValueAsString(mapOf("raw" to body))
    }

    private fun enc(value: String) = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

    companion object {
        const val DEFAULT_LICENSING_BASE_URL = "https://licensing.googleapis.com"
        const val DEFAULT_ADMIN_BASE_URL = "https://admin.googleapis.com"
        const val DEFAULT_MAX_ATTEMPTS = 3
        const val MAX_RETRY_AFTER_MS = 120_000L
        // The only path segments in this package (ArchitectureTest reads them as the allow-list).
        private const val PRODUCT = "/apps/licensing/v1/product/"
        private const val SKU = "/sku/"
        private const val USER = "/user/"
        private const val USER_COLLECTION = "/user"
        private const val USERS = "/admin/directory/v1/users/"
    }
}
```

Note for the implementer: `licenceUrl` must read `"$licensingBaseUrl$PRODUCT$productId$SKU$skuId$USER${enc(userEmail)}"` (the plan's rendering above has a stray space); the `WeakHashMap` for `Retry-After` is one way to carry the header to the retry loop; a simpler one is to return a private `Attempt(call, retryAfterMs)` from `attempt` and read it in `perform`. Prefer the simpler one.

- [ ] **Step 5: Write `GoogleWriteConfig.kt`**

```kotlin
package com.licencereclaim.google.write

import com.licencereclaim.auth.GoogleOAuthService
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.web.client.RestClient

/** The production [GoogleWriterFactory]: the shared RestClient and the tenant's own token source. */
@Configuration
class GoogleWriteConfig {
    @Bean
    fun googleWriterFactory(restClient: RestClient, oauth: GoogleOAuthService): GoogleWriterFactory =
        GoogleWriterFactory { tenantId -> HttpGoogleWorkspaceWriter(restClient, oauth.accessTokenSource(tenantId)) }
}
```

- [ ] **Step 6: Write the test double `FakeGoogleWorkspaceWriter.kt`** (test sources)

```kotlin
package com.licencereclaim.google.write

import com.licencereclaim.agent.Transport
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Scripted answers per (verb, endpoint); records every call. The default script: every licence
 * is assigned (GET 200), every user unsuspended, every write 200.
 */
class FakeGoogleWorkspaceWriter : GoogleWorkspaceWriter {
    data class Scripted(val status: Int?, val body: String?, val transport: Transport = Transport.ANSWERED)
    val calls = CopyOnWriteArrayList<GoogleCall>()
    private val script = java.util.concurrent.ConcurrentHashMap<String, ArrayDeque<Scripted>>()

    fun answer(verb: String, endpoint: String, vararg answers: Scripted) { script.getOrPut("$verb $endpoint") { ArrayDeque() }.addAll(answers) }
    fun reset() { calls.clear(); script.clear() }
    val writes get() = calls.filter { it.verb != "GET" }

    private fun call(endpoint: String, verb: String, params: Map<String, Any?>, default: Scripted): GoogleCall {
        val s = script["$verb $endpoint"]?.removeFirstOrNull() ?: default
        return GoogleCall(endpoint, verb, com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(params), s.status, s.body, s.transport).also { calls += it }
    }

    override fun getLicenceAssignment(productId: String, skuId: String, userEmail: String) =
        call("licensing.licenseAssignments.get", "GET", mapOf("productId" to productId, "skuId" to skuId, "userId" to userEmail), Scripted(200, """{"skuId":"$skuId","userId":"$userEmail"}"""))
    override fun getUser(userId: String) = call("directory.users.get", "GET", mapOf("userId" to userId), Scripted(200, """{"id":"$userId","suspended":false}"""))
    override fun releaseLicence(productId: String, skuId: String, userEmail: String) =
        call("licensing.licenseAssignments.delete", "DELETE", mapOf("productId" to productId, "skuId" to skuId, "userId" to userEmail), Scripted(200, """{"raw":""}"""))
    override fun reassignLicence(productId: String, skuId: String, userEmail: String) =
        call("licensing.licenseAssignments.insert", "POST", mapOf("productId" to productId, "skuId" to skuId, "userId" to userEmail), Scripted(200, """{"skuId":"$skuId","userId":"$userEmail"}"""))
    override fun setSuspended(userId: String, suspended: Boolean) =
        call("directory.users.update", "PUT", mapOf("userId" to userId, "suspended" to suspended), Scripted(200, """{"id":"$userId","suspended":$suspended}"""))
}
```

- [ ] **Step 7: Run the writer tests and `ArchitectureTest` with the two `@Disabled` removed; expect PASS.** If the allow-list test's literal set differs, fix the writer to use exactly the five constants (never a sixth literal), not the test.

- [ ] **Step 8: Commit**

```bash
git add -A
git commit -m "Agent step 2: the write package, three allow-listed Google writes and their two precondition reads, recorded verbatim, retried only when the request provably never landed

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

### Task 3: `ActionExecutor`, `ActionRunner`, and the scan hook settling unknown outcomes

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/agent/ActionExecutor.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/agent/ActionRunner.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/agent/ActionConfig.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/agent/AgentScanHook.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/scan/RetentionScheduler.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/agent/ActionsTestBase.kt` (shared by Task 4)
- Test: `backend/src/test/kotlin/com/licencereclaim/agent/ActionExecutorTest.kt`

**Interfaces:**
- Consumes: Task 1's repositories and rules; Task 2's `GoogleWriterFactory`, `GoogleCall`, `FakeGoogleWorkspaceWriter`; `ScanJobRepository.inTenantLock/latestFinished`, `FindingRepository.byIds`, `SeatRepository.find`, `ScanResultRepository.licenceProductId`, `CredentialRepository.grantedScopes`, `OAuthScopes.hasDirectoryWrite`, `Entitlement`.
- Produces:
  - `class ActionExecutor { fun runPending(tenantId: UUID): List<ActionRecord>; fun execute(tenant: Tenant, proposalId: UUID): ActionRecord? }` where `execute` returns null when nothing ran (held, claimed elsewhere, not APPROVED) and the proposal's `holdReason` says why.
  - `class ActionRunner { fun runSoon(tenantId: UUID); fun sweep() }` (`@Scheduled`), bean `actionTaskExecutor: TaskExecutor` (`ActionConfig.BEAN_NAME`).
  - `AgentScanHook`: after `reconcile`, before `skipWhoseFindingResolved`: `proposals.settleUnknown(tenantId, rec.resolved, keepOpenFindingIds, now)`; after the lock: `runner.runSoon(tenantId)` when `props.actionsEnabled`.
  - `ActionsTestBase` (Spring, `agent.actions-enabled=true`, `@Primary` `FakeGoogleWorkspaceWriter` behind a `GoogleWriterFactory`, a synchronous `actionTaskExecutor`).

- [ ] **Step 1: Write `ActionsTestBase.kt`**

```kotlin
package com.licencereclaim.agent

import com.licencereclaim.google.write.FakeGoogleWorkspaceWriter
import com.licencereclaim.google.write.GoogleWriterFactory
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.core.task.SyncTaskExecutor
import org.springframework.core.task.TaskExecutor
import org.springframework.test.context.TestPropertySource

@TestConfiguration
class FakeWriterConfig {
    @Bean fun fakeWriter() = FakeGoogleWorkspaceWriter()
    @Bean @Primary fun fakeWriterFactory(fake: FakeGoogleWorkspaceWriter): GoogleWriterFactory = GoogleWriterFactory { fake }
    /** Approvals run inline, so a test asserts right after the request returns. */
    @Bean(ActionConfig.BEAN_NAME) @Primary fun syncActionExecutor(): TaskExecutor = SyncTaskExecutor()
}

/** The agent on with actions on, Google writes going to a scripted fake. Its own cached Spring context. */
@TestPropertySource(properties = ["agent.actions-enabled=true"])
@Import(FakeWriterConfig::class)
abstract class ActionsTestBase : AgentTestBase() {
    @Autowired protected lateinit var writer: FakeGoogleWorkspaceWriter
    @Autowired protected lateinit var executor: ActionExecutor

    @BeforeEach fun resetWriter() = writer.reset()
}
```

(Each test class autowires `ProposalRepository`, `ActionRepository`, `FindingRepository`, `CredentialRepository` itself.) If `ActionConfig`'s bean is registered with `@Bean(BEAN_NAME)`, the test's `@Primary` bean of the same name must be allowed: set `spring.main.allow-bean-definition-overriding=true` in this `@TestPropertySource`, or give `ActionConfig` `@ConditionalOnMissingBean(name = [BEAN_NAME])`. Prefer the conditional.

- [ ] **Step 2: Write the failing `ActionExecutorTest.kt`**

Every test starts from `scanned(tag)` as `AgentApiTest` does (prices seeded, credential saved with the seven connect scopes, the fixture scan run), then approves a proposal with `ProposalDecisionService.decide(..., APPROVE, ...)`, wired in Task 4; until then approve directly with `proposalRepo.decide(tenantId, id, APPROVED, "admin@x", APP, null, null, now)`.

```kotlin
package com.licencereclaim.agent

import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.write.FakeGoogleWorkspaceWriter.Scripted
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.util.UUID

class ActionExecutorTest : ActionsTestBase() {
    @Autowired lateinit var proposals: ProposalRepository
    @Autowired lateinit var actions: ActionRepository
    @Autowired lateinit var findings: FindingRepository
    @Autowired lateinit var credentials: CredentialRepository

    private fun scanned(tag: String, scopes: List<String> = OAuthScopes.SENSITIVE): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-exec-$tag", "exec-$tag.test")
        credentials.save(tenant.id, "admin@exec-$tag.test", "refresh-$tag", scopes)
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        return tenant.id to job.id
    }

    private fun approve(tenantId: UUID, p: Proposal): Proposal {
        assertThat(proposals.decide(tenantId, p.id, ProposalState.APPROVED, "admin@x.test", DecisionChannel.APP, null, null, Instant.now())).isTrue()
        return proposals.find(tenantId, p.id)!!
    }

    private fun openRelease(tenantId: UUID, prefix: String = "bs-dormant-0@"): Proposal {
        val seat = seatIdByEmailPrefix(tenantId, prefix)
        return proposals.open(tenantId, Instant.now(), FixtureDomain.TODAY).first { it.subjectId == seat && it.kind == ProposalKind.RELEASE_LICENCE }
    }

    private fun openSuspend(tenantId: UUID, prefix: String = "bs-dormant-1@"): Proposal {
        val seat = seatIdByEmailPrefix(tenantId, prefix)
        return proposals.open(tenantId, Instant.now(), FixtureDomain.TODAY).first { it.subjectId == seat && it.kind == ProposalKind.SUSPEND_USER }
    }

    @Test
    fun `an approved release is read, then deleted, and the evidence names the approval and Google's answer`() {
        val (t, job) = scanned("ok")
        val p = approve(t, openRelease(t))
        val email = emailOf(t, p.subjectId!!)
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.DONE)
        assertThat(writer.calls.map { it.verb to it.endpoint }).containsExactly(
            "GET" to "licensing.licenseAssignments.get", "DELETE" to "licensing.licenseAssignments.delete",
        )
        assertThat(writer.calls[1].requestJson).contains("\"userId\":\"$email\"").contains("\"skuId\":\"${p.skuId}\"")
        assertThat(record.productId).isEqualTo(results.licenceProductId(t, job, p.subjectId!!, p.skuId!!))
        assertThat(record.approvedBy).isEqualTo("admin@x.test")
        assertThat(record.approvedAt).isEqualTo(p.decidedAt)
        assertThat(record.write?.status).isEqualTo(200)
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.EXECUTED)
        assertThat(findings.byIds(t, p.findingIds).all { it.open }).describedAs("an action never touches a finding; the next scan does").isTrue()
    }

    @Test
    fun `a licence already gone is skipped, nothing is written`() {
        val (t, _) = scanned("gone")
        val p = approve(t, openRelease(t))
        writer.answer("GET", "licensing.licenseAssignments.get", Scripted(404, """{"error":{"code":404}}"""))
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.SKIPPED_CHANGED)
        assertThat(record.reason).isEqualTo("LICENCE_NOT_ASSIGNED")
        assertThat(record.precheck?.status).isEqualTo(404)
        assertThat(record.write).isNull()
        assertThat(writer.writes).isEmpty()
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
    }

    @Test
    fun `a 5xx is UNKNOWN_OUTCOME and the runner leaves it alone`() {
        val (t, _) = scanned("unknown")
        val p = approve(t, openRelease(t))
        writer.answer("DELETE", "licensing.licenseAssignments.delete", Scripted(503, """{"raw":"<html>"}"""))
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
        assertThat(record.reason).isEqualTo("HTTP_503")
        val after = proposals.find(t, p.id)!!
        assertThat(after.state).isEqualTo(ProposalState.APPROVED)
        assertThat(after.holdReason).isEqualTo(HoldReason.UNKNOWN_OUTCOME)
        writer.reset()
        assertThat(executor.runPending(t)).isEmpty()
        assertThat(executor.execute(tenants.find(t)!!, p.id)).isNull()
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `the next scan settles an unknown outcome both ways`() {
        val (t, _) = scanned("settle")
        val gone = approve(t, openRelease(t, "bs-dormant-0@"))
        val stays = approve(t, openRelease(t, "bs-dormant-2@"))
        writer.answer("DELETE", "licensing.licenseAssignments.delete", Scripted(502, "{}"), Scripted(502, "{}"))
        executor.execute(tenants.find(t)!!, gone.id); executor.execute(tenants.find(t)!!, stays.id)
        // The rescan no longer lists bs-dormant-0: its finding resolves, so its release landed; bs-dormant-2 is still there.
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.clientWithout("bs-dormant-0"), FixtureDomain.TODAY)
        assertThat(proposals.find(t, gone.id)!!.state).isEqualTo(ProposalState.EXECUTED)
        assertThat(proposals.find(t, stays.id)!!.state).isEqualTo(ProposalState.FAILED)
        assertThat(proposals.open(t, Instant.now(), FixtureDomain.TODAY).any { it.subjectId == stays.subjectId && it.kind == ProposalKind.RELEASE_LICENCE })
            .describedAs("the rules propose it again on that scan").isTrue()
    }

    @Test
    fun `a suspension without the directory write scope waits for the grant and calls nothing`() {
        val (t, _) = scanned("scope")
        val p = approve(t, openSuspend(t))
        assertThat(executor.execute(tenants.find(t)!!, p.id)).isNull()
        assertThat(proposals.find(t, p.id)!!.holdReason).isEqualTo(HoldReason.SCOPE_REQUIRED)
        assertThat(writer.calls).isEmpty()
        // The grant arrives: the same run now suspends.
        credentials.addScopes(t, listOf(OAuthScopes.DIRECTORY_WRITE))
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.DONE)
        assertThat(writer.calls.map { it.verb to it.endpoint }).containsExactly("GET" to "directory.users.get", "PUT" to "directory.users.update")
        assertThat(writer.calls[1].requestJson).isEqualTo("""{"userId":"${googleIdOf(t, p.subjectId!!)}","suspended":true}""")
        assertThat(proposals.find(t, p.id)!!.holdReason).isNull()
    }

    @Test
    fun `a user already suspended is skipped`() {
        val (t, _) = scanned("susp", OAuthScopes.WITH_ACTIONS)
        val p = approve(t, openSuspend(t))
        writer.answer("GET", "directory.users.get", Scripted(200, """{"id":"x","suspended":true}"""))
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.SKIPPED_CHANGED)
        assertThat(record.reason).isEqualTo("ALREADY_SUSPENDED")
        assertThat(writer.writes).isEmpty()
    }

    @Test
    fun `a stale scan holds the approval until a fresh one, then it runs`() {
        val (t, job) = scanned("stale")
        val p = approve(t, openRelease(t))
        jobs.backdateStartedAt(job, Instant.now().minus(ActionRules.MAX_SCAN_AGE).minusSeconds(60))
        assertThat(executor.execute(tenants.find(t)!!, p.id)).isNull()
        assertThat(proposals.find(t, p.id)!!.holdReason).isEqualTo(HoldReason.SCAN_STALE)
        assertThat(writer.calls).isEmpty()
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        // The hook runs pending approvals after a scan (the sync executor ran it inline).
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.EXECUTED)
    }

    @Test
    fun `the 51st action in a day waits as rate limited`() {
        val (t, _) = scanned("rate")
        val open = proposals.open(t, Instant.now(), FixtureDomain.TODAY).filter { it.kind == ProposalKind.RELEASE_LICENCE }
        assertThat(open.size).isGreaterThan(ActionRules.MAX_PER_DAY)
        open.forEach { approve(t, it) }
        val ran = executor.runPending(t)
        assertThat(ran).hasSize(ActionRules.MAX_PER_DAY)
        assertThat(ran.map { it.outcome }).containsOnly(ActionOutcome.DONE)
        val waiting = proposals.find(t, open[ActionRules.MAX_PER_DAY].id)!!
        assertThat(waiting.state).isEqualTo(ProposalState.APPROVED)
        assertThat(waiting.holdReason).isEqualTo(HoldReason.RATE_LIMITED)
    }

    @Test
    fun `a bulk run stops at the first failure and leaves the rest approved`() {
        val (t, _) = scanned("bulk")
        val three = proposals.open(t, Instant.now(), FixtureDomain.TODAY).filter { it.kind == ProposalKind.RELEASE_LICENCE }.take(3).map { approve(t, it) }
        writer.answer("DELETE", "licensing.licenseAssignments.delete", Scripted(200, "{}"), Scripted(403, """{"error":{"code":403}}"""))
        val ran = executor.runPending(t)
        assertThat(ran.map { it.outcome }).containsExactly(ActionOutcome.DONE, ActionOutcome.FAILED)
        assertThat(ran[1].reason).isEqualTo("HTTP_403")
        assertThat(proposals.find(t, three[2].id)!!.state).isEqualTo(ProposalState.APPROVED)
        assertThat(proposals.find(t, three[2].id)!!.holdReason).isNull()
    }

    @Test
    fun `a second runner finds the claim and makes no second call`() {
        val (t, _) = scanned("claim")
        val p = approve(t, openRelease(t))
        // A claim left by another runner mid-call.
        assertThat(actions.claim(t, p, "Google-Apps", "admin@x.test", p.decidedAt, Instant.now())).isNotNull()
        assertThat(executor.execute(tenants.find(t)!!, p.id)).isNull()
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `a precondition read that does not answer fails the action without a write`() {
        val (t, _) = scanned("preread")
        val p = approve(t, openRelease(t))
        writer.answer("GET", "licensing.licenseAssignments.get", Scripted(500, "{}"))
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.FAILED)
        assertThat(record.reason).isEqualTo("PRECHECK_HTTP_500")
        assertThat(writer.writes).isEmpty()
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.FAILED)
    }

    @Test
    fun `a proposal whose finding resolved meanwhile is skipped, and a PROPOSED one is never run`() {
        val (t, _) = scanned("resolved")
        val p = approve(t, openRelease(t))
        jdbc.sql("update agent_finding set resolved_at = now() where tenant_id = ? and id = any(?)").params(t, p.findingIds.toTypedArray()).update()
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.SKIPPED_CHANGED)
        assertThat(record.reason).isEqualTo("FINDING_RESOLVED")
        assertThat(writer.calls).isEmpty()
        val proposed = openRelease(t, "bs-dormant-3@")
        assertThat(executor.execute(tenants.find(t)!!, proposed.id)).isNull()
        assertThat(writer.calls).isEmpty()
    }
}
```

- [ ] **Step 3: Run it; expect compilation failure.**

- [ ] **Step 4: Write `ActionConfig.kt`**

```kotlin
package com.licencereclaim.agent

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.task.TaskExecutor
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor

/** One thread for every tenant's approvals (spec §4.3: one at a time per tenant; the product's scale needs no more). */
@Configuration
class ActionConfig {
    @Bean(BEAN_NAME)
    @ConditionalOnMissingBean(name = [BEAN_NAME])
    fun actionTaskExecutor(): TaskExecutor = ThreadPoolTaskExecutor().apply {
        corePoolSize = 1; maxPoolSize = 1; queueCapacity = 200
        setThreadNamePrefix("action-")
        initialize()
    }
    companion object { const val BEAN_NAME = "actionTaskExecutor" }
}
```

- [ ] **Step 5: Write `ActionExecutor.kt`**

```kotlin
package com.licencereclaim.agent

import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.write.GoogleCall
import com.licencereclaim.google.write.GoogleWorkspaceWriter
import com.licencereclaim.google.write.GoogleWriterFactory
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Executes approvals (agent spec §4.3): the only caller of [GoogleWorkspaceWriter]. For each
 * APPROVED proposal, under the tenant lock: still approved and unexpired, the newest finished scan
 * fresh, every finding still open, under the daily rate, the scope granted; then the claim (an
 * `action_evidence` row). Outside the lock: one precondition read, one write. Under the lock
 * again: the row and the proposal finalised. Nothing here throws to its caller; a failure is a
 * FAILED row the admin can see.
 */
@Component
class ActionExecutor(
    private val props: AgentProperties,
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val proposals: ProposalRepository,
    private val findings: FindingRepository,
    private val seats: SeatRepository,
    private val results: ScanResultRepository,
    private val credentials: CredentialRepository,
    private val actions: ActionRepository,
    private val writers: GoogleWriterFactory,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(ActionExecutor::class.java)

    /** Every pending approval of the tenant, oldest first, stopping at the first FAILED (spec §4.3). */
    fun runPending(tenantId: UUID): List<ActionRecord> {
        if (!props.actionsEnabled) return emptyList()
        val tenant = tenants.find(tenantId) ?: return emptyList()
        val out = mutableListOf<ActionRecord>()
        for (p in proposals.pendingApprovals(tenantId, clock.instant())) {
            val record = execute(tenant, p.id) ?: continue
            out += record
            if (record.outcome == ActionOutcome.FAILED) break
        }
        return out
    }

    private sealed interface Claim {
        data class Go(val actionId: UUID, val proposal: Proposal, val userEmail: String, val googleUserId: String, val productId: String?) : Claim
        data object Nothing : Claim
    }

    /** One proposal. Null when nothing ran: not APPROVED, held (the proposal's `holdReason` says why), or claimed by another runner. */
    fun execute(tenant: Tenant, proposalId: UUID): ActionRecord? {
        if (!props.actionsEnabled) return null
        val claim = try {
            jobs.inTenantLock(tenant.id) { claim(tenant, proposalId) }
        } catch (e: Exception) {
            log.warn("tenant {}: claiming proposal {} failed: {}", tenant.id, proposalId, e.javaClass.simpleName)
            return null
        }
        if (claim !is Claim.Go) return null
        val writer = writers.forTenant(tenant.id)
        val (precheck, write, outcome, reason) = try {
            perform(writer, claim)
        } catch (e: Exception) {
            // The writer never throws; this is a programming error, recorded rather than left RUNNING.
            log.error("tenant {}: action {} threw {}", tenant.id, claim.actionId, e.javaClass.simpleName)
            Performed(null, null, ActionOutcome.FAILED, "INTERNAL_${e.javaClass.simpleName}")
        }
        val now = clock.instant()
        jobs.inTenantLock(tenant.id) {
            actions.finish(tenant.id, claim.actionId, precheck?.recorded(), write?.recorded(), outcome, reason, now)
            when (outcome) {
                ActionOutcome.DONE -> proposals.finishExecution(tenant.id, proposalId, ProposalState.EXECUTED, now)
                ActionOutcome.FAILED -> proposals.finishExecution(tenant.id, proposalId, ProposalState.FAILED, now)
                ActionOutcome.SKIPPED_CHANGED -> proposals.finishExecution(tenant.id, proposalId, ProposalState.SKIPPED_CHANGED, now)
                ActionOutcome.UNKNOWN_OUTCOME -> proposals.setHold(tenant.id, proposalId, HoldReason.UNKNOWN_OUTCOME)
                ActionOutcome.RUNNING -> error("an action does not end RUNNING")
            }
        }
        log.info("tenant {}: action {} on proposal {} {} {}", tenant.id, claim.actionId, proposalId, claim.proposal.kind, outcome)
        return actions.find(tenant.id, claim.actionId)
    }

    /** Under the lock: every check of spec §4.3 steps 1, 2 and 4, then the claim. */
    private fun claim(tenant: Tenant, proposalId: UUID): Claim {
        val now = clock.instant()
        val p = proposals.find(tenant.id, proposalId) ?: return Claim.Nothing
        if (p.state != ProposalState.APPROVED || !p.expiresAt.isAfter(now) || p.holdReason == HoldReason.UNKNOWN_OUTCOME) return Claim.Nothing
        if (p.kind == ProposalKind.REVIEW) return Claim.Nothing
        fun hold(reason: HoldReason): Claim { proposals.setHold(tenant.id, p.id, reason); return Claim.Nothing }

        val job = jobs.latestFinished(tenant.id) ?: return hold(HoldReason.SCAN_STALE)
        if (job.startedAt?.isBefore(now.minus(ActionRules.MAX_SCAN_AGE)) != false) return hold(HoldReason.SCAN_STALE)
        if (actions.countSince(tenant.id, now.minus(Duration.ofDays(1))) >= ActionRules.MAX_PER_DAY) return hold(HoldReason.RATE_LIMITED)
        if (ActionRules.needsDirectoryWrite(p.kind) && !OAuthScopes.hasDirectoryWrite(credentials.grantedScopes(tenant.id))) return hold(HoldReason.SCOPE_REQUIRED)
        if (p.holdReason != null) proposals.setHold(tenant.id, p.id, null)

        val seat = p.subjectId?.let { seats.find(tenant.id, it) }
        val open = findings.byIds(tenant.id, p.findingIds)
        // An undo rests on no finding; anything else must still describe the world (spec §4.3 step 2).
        val stillHolds = p.undoOfActionId != null || (open.size == p.findingIds.size && open.all { it.open })
        val productId = when (p.kind) {
            ProposalKind.RELEASE_LICENCE -> p.skuId?.let { sku -> seat?.let { results.licenceProductId(tenant.id, job.id, it.id, sku) } }
            ProposalKind.REASSIGN_LICENCE -> p.undoOfActionId?.let { actions.find(tenant.id, it)?.productId }
            else -> null
        }
        val actionId = actions.claim(tenant.id, p, productId, p.decidedBy, p.decidedAt, now) ?: return Claim.Nothing
        val skip = when {
            seat == null -> "SEAT_GONE"
            !stillHolds -> "FINDING_RESOLVED"
            (p.kind == ProposalKind.RELEASE_LICENCE || p.kind == ProposalKind.REASSIGN_LICENCE) && productId == null -> "PRODUCT_UNKNOWN"
            else -> null
        }
        if (skip != null) {
            actions.finish(tenant.id, actionId, null, null, ActionOutcome.SKIPPED_CHANGED, skip, now)
            proposals.finishExecution(tenant.id, p.id, ProposalState.SKIPPED_CHANGED, now)
            return Claim.Nothing
        }
        return Claim.Go(actionId, p, seat!!.primaryEmail, seat.googleUserId, productId)
    }

    private data class Performed(val precheck: GoogleCall?, val write: GoogleCall?, val outcome: ActionOutcome, val reason: String?)

    /** Outside the lock: the fresh read, then the write only if the read says the world is as approved. */
    private fun perform(w: GoogleWorkspaceWriter, c: Claim.Go): Performed {
        val p = c.proposal
        val pre = when (p.kind) {
            ProposalKind.RELEASE_LICENCE, ProposalKind.REASSIGN_LICENCE -> w.getLicenceAssignment(c.productId!!, p.skuId!!, c.userEmail)
            ProposalKind.SUSPEND_USER, ProposalKind.UNSUSPEND_USER -> w.getUser(c.googleUserId)
            ProposalKind.REVIEW -> error("a review is never executed")
        }
        when (ActionRules.preconditionHolds(p.kind, pre.status, pre.responseJson)) {
            null -> return Performed(pre, null, ActionOutcome.FAILED, if (pre.status != null) "PRECHECK_HTTP_${pre.status}" else "PRECHECK_${pre.transport}")
            false -> return Performed(pre, null, ActionOutcome.SKIPPED_CHANGED, when (p.kind) {
                ProposalKind.RELEASE_LICENCE -> "LICENCE_NOT_ASSIGNED"
                ProposalKind.REASSIGN_LICENCE -> "LICENCE_ALREADY_ASSIGNED"
                ProposalKind.SUSPEND_USER -> if (pre.status == 404) "USER_GONE" else "ALREADY_SUSPENDED"
                ProposalKind.UNSUSPEND_USER -> if (pre.status == 404) "USER_GONE" else "NOT_SUSPENDED"
                ProposalKind.REVIEW -> error("unreachable")
            })
            true -> Unit
        }
        val write = when (p.kind) {
            ProposalKind.RELEASE_LICENCE -> w.releaseLicence(c.productId!!, p.skuId!!, c.userEmail)
            ProposalKind.REASSIGN_LICENCE -> w.reassignLicence(c.productId!!, p.skuId!!, c.userEmail)
            ProposalKind.SUSPEND_USER -> w.setSuspended(c.googleUserId, true)
            ProposalKind.UNSUSPEND_USER -> w.setSuspended(c.googleUserId, false)
            ProposalKind.REVIEW -> error("unreachable")
        }
        val (outcome, reason) = ActionRules.outcomeOf(write.status, write.transport)
        return Performed(pre, write, outcome, reason)
    }

    /** Whether this tenant's credential can suspend users today (Home and Settings say so). */
    fun canSuspend(tenantId: UUID): Boolean = OAuthScopes.hasDirectoryWrite(credentials.grantedScopes(tenantId))
}
```

- [ ] **Step 6: Write `ActionRunner.kt`**

```kotlin
package com.licencereclaim.agent

import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.ProposalRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.core.task.TaskExecutor
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.util.UUID

/**
 * Runs approvals: right after a click ([runSoon]) and on a sweep that also catches what a restart
 * interrupted. A claim older than [ActionRules.CLAIM_TIMEOUT] is reaped as UNKNOWN_OUTCOME: the
 * process that held it died mid-call, and nobody knows whether the write left (spec §4.3).
 */
@Component
class ActionRunner(
    private val props: AgentProperties,
    private val executor: ActionExecutor,
    private val proposals: ProposalRepository,
    private val actions: ActionRepository,
    @Qualifier(ActionConfig.BEAN_NAME) private val pool: TaskExecutor,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(ActionRunner::class.java)

    fun runSoon(tenantId: UUID) {
        if (!props.actionsEnabled) return
        try {
            pool.execute { runCatching { executor.runPending(tenantId) }.onFailure { log.warn("actions for tenant {} failed: {}", tenantId, it.javaClass.simpleName) } }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            log.warn("action queue full; tenant {} waits for the sweep", tenantId)
        }
    }

    @Scheduled(fixedDelayString = "\${agent.action-sweep-interval-ms:60000}", initialDelayString = "\${agent.action-sweep-interval-ms:60000}")
    fun sweep() {
        if (!props.actionsEnabled) return
        runCatching { runDue() }.onFailure { log.error("action sweep failed: {} at {}", it.javaClass.simpleName, it.stackTrace.firstOrNull()) }
    }

    /** Reaps dead claims, then runs every tenant with something approved and unheld. Returns how many tenants ran. */
    fun runDue(): Int {
        val now = clock.instant()
        actions.reapStaleClaims(now.minus(ActionRules.CLAIM_TIMEOUT), now).forEach { (tenantId, proposalId) ->
            proposals.setHold(tenantId, proposalId, HoldReason.UNKNOWN_OUTCOME)
            log.warn("tenant {}: action on proposal {} timed out mid-call; marked unknown", tenantId, proposalId)
        }
        val tenants = proposals.tenantsWithPendingApprovals(now)
        tenants.forEach { runCatching { executor.runPending(it) }.onFailure { e -> log.warn("actions for tenant {} failed: {}", it, e.javaClass.simpleName) } }
        return tenants.size
    }
}
```

- [ ] **Step 7: Wire the scan hook and retention**

In `AgentScanHook`: add constructor parameter `private val runner: ActionRunner`, and inside the lock, after `findings.reconcile(...)` and `proposals.expire(...)`, before `skipWhoseFindingResolved`:

```kotlin
            // Approvals Google never confirmed are settled by this scan (spec §4.3): resolved finding = it landed.
            val keptOpenIds = findings.open(tenantId).filter { it.key in keepOpen }.map { it.id }.toSet()
            proposals.settleUnknown(tenantId, rec.resolved, keptOpenIds, now)
```

and after the lock, before the listeners: `if (props.actionsEnabled) runner.runSoon(tenantId)`. Circular dependency check: `ActionRunner` does not depend on the hook; fine.

In `RetentionScheduler`: inject `ActionRepository` and add

```kotlin
    /** Agent spec §2.3: actions are kept 365 days. */
    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = FIRST_SWEEP_AFTER_MS)
    fun pruneOldActions() {
        val removed = actions.pruneFinishedBefore(Instant.now().minus(Duration.ofDays(365)))
        if (removed > 0) log.info("pruned {} action_evidence row(s)", removed)
    }
```

- [ ] **Step 8: Run `ActionExecutorTest`; expect PASS.** Also add to `AgentScanHookOffTest` (agent on, actions off): approving a proposal directly in the repository and running the orchestrator makes no call on the writer and leaves the proposal APPROVED (`executor.runPending` returns empty with `actionsEnabled=false`). Put that test in `ActionExecutorTest`'s sibling `ActionsOffTest : AgentTestBase` with the fake writer imported but `agent.actions-enabled` left false.

- [ ] **Step 9: Run the whole backend suite; expect green.**

- [ ] **Step 10: Commit**

```bash
git add -A
git commit -m "Agent step 2: the executor (claim under the lock, read then write outside it, finalise), the runner and its sweep, unknown outcomes settled by the next scan, actions kept 365 days

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

### Task 4: Approving, approve-all, undo, the action endpoints, and Home's "done recently"

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/api/dto/ActionDto.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/agent/ProposalDecisionService.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/api/AgentController.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/api/dto/AgentDto.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/api/ActionsApiTest.kt`
- Modify: `backend/src/test/kotlin/com/licencereclaim/api/AgentApiTest.kt` (the step 1 approve test keeps asserting `ACTIONS_UNAVAILABLE`: that context has actions off)

**Interfaces:**
- Consumes: Task 3's `ActionExecutor.canSuspend`, `ActionRunner.runSoon`; Task 1's `ActionRepository`, `ProposalRepository.insertUndo`, `ActionRules`; `Entitlement.isPaid`; `ProposalText` (`agent/ProposalRules.kt`) for the undo's explanation.
- Produces (the frontend's contract, Task 6):
  - `POST /api/v1/agent/proposals/{id}/decision` with `APPROVE`: 200 `ApprovalDto`; 402 `{reason: PAID_FEATURE}` on a free tenant; 409 `{reason}` as before (`ALREADY_DECIDED`, `EXPIRED`, `NOT_APPROVABLE`, `ACTIONS_UNAVAILABLE`).
  - `data class ApprovalDto(val proposal: ProposalDto, val grantUrl: String?)` where `grantUrl` is `/oauth2/grant?return=<encoded /home?proposal=id>` when the proposal is held `SCOPE_REQUIRED` right after the inline run.
  - `GET /api/v1/agent/proposals/{id}`: `ProposalDto` (404 for another tenant's).
  - `ProposalDto` gains `holdReason: HoldReason?`, `latestAction: ActionSummaryDto?`, `undoOfActionId: UUID?`.
  - `data class ActionSummaryDto(val id: UUID, val outcome: ActionOutcome, val reason: String?, val startedAt: Instant, val finishedAt: Instant?)`
  - `POST /api/v1/agent/proposals/approve-all` body `ApproveAllRequestDto(val ids: List<UUID>)` (1..200): 200 `ApproveAllResponseDto(val approved: List<UUID>, val refused: List<RefusedDto>, val grantUrl: String?)`, `data class RefusedDto(val id: UUID, val reason: String)`; 402 on a free tenant; `@PaidFeature`-free (the service gates, so the body can list refusals).
  - `GET /api/v1/agent/actions?page&size`: `List<ActionDto>`; `GET /api/v1/agent/actions/{id}`: `ActionDto` with the two calls; `POST /api/v1/agent/actions/{id}/undo`: 200 `ApprovalDto`, 409 `{reason: NOT_UNDOABLE}` / `ALREADY_PROPOSED`, 404.
  - `data class ActionCallDto(val endpoint: String, val verb: String, val request: String /* raw JSON */, val status: Int?, val response: String? /* raw JSON */)` serialised with `@JsonRawValue` on `request`/`response`.
  - `data class ActionDto(val id: UUID, val proposalId: UUID, val kind: ProposalKind, val seatId: UUID?, val primaryEmail: String?, val skuId: String?, val skuName: String?, val monthlyMinor: Long?, val currency: Currency?, val outcome: ActionOutcome, val reason: String?, val approvedBy: String?, val approvedAt: Instant?, val startedAt: Instant, val finishedAt: Instant?, val undoable: Boolean, val undoOfActionId: UUID?, val undoneByActionId: UUID?, val precheck: ActionCallDto?, val write: ActionCallDto?)` (the two calls only from `GET /actions/{id}`; the list sends them null).
  - `HomeDto` gains `recentActions: List<ActionDto>` (finished in the last 7 days, newest first, at most 5, without the calls) and `canSuspend: Boolean`; `AgentSettingsDto` gains `canSuspend: Boolean`.
  - `ProposalDecisionService`: `approve(tenant, id, by): ApproveOutcome` (`sealed interface ApproveOutcome { Approved(proposal, grantUrl?); NotFound; Refused(reason); Paid }`), `approveAll(tenant, ids, by): ApproveAllOutcome`, `undo(tenant, actionId, by): ApproveOutcome`. Inline execution: after `APPROVED` is stored, `runner.runSoon(tenant.id)`; the response then reads the proposal back once (an inline run in tests has already finished; in production it is still `APPROVED`, which the UI polls).
  - `PAID_FEATURE` reason constant reused from `BillingReasons`.

- [ ] **Step 1: Write the failing `ActionsApiTest.kt`** (extends `ActionsTestBase`; helpers as in `AgentApiTest`: `scanned`, `admin`, `getJson`, `decide`)

```kotlin
    @Test
    fun `approve runs the release and answers with the executed proposal and its action`() {
        val (t, _) = scanned("approve")
        val p = releaseOf(t, seatIdByEmailPrefix(t, "bs-dormant-0@"))
        val body = json(decide(t, p["id"].asText(), """{"decision":"APPROVE"}""").andExpect { status { isOk() } }.andReturn().response.contentAsString)
        assertThat(body["proposal"]["state"].asText()).isEqualTo("EXECUTED")
        assertThat(body["proposal"]["latestAction"]["outcome"].asText()).isEqualTo("DONE")
        assertThat(body["grantUrl"].isNull).isTrue()
        assertThat(writer.writes).hasSize(1)
        val one = getJson(t, "$base/proposals/${p["id"].asText()}")
        assertThat(one["state"].asText()).isEqualTo("EXECUTED")
        assertThat(one["decidedBy"].asText()).isEqualTo("admin@agent.test")
    }

    @Test
    fun `approve on a free tenant is 402 and changes nothing`() {
        val (t, _) = scanned("free")
        entitlement.markFree(t) // see Step 2: the test entitlement switch AgentTestBase/BillingTestSupport already offers; if none exists, set `billing.enabled=true` in this context and leave the tenant without a subscription
        val p = releaseOf(t, seatIdByEmailPrefix(t, "bs-dormant-0@"))
        decide(t, p["id"].asText(), """{"decision":"APPROVE"}""").andExpect { status { isPaymentRequired() }; jsonPath("$.reason") { value("PAID_FEATURE") } }
        assertThat(getJson(t, "$base/proposals/${p["id"].asText()}")["state"].asText()).isEqualTo("PROPOSED")
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `approving a suspension without the scope answers the grant url, and the proposal waits`() {
        val (t, _) = scanned("grant")
        val seat = seatIdByEmailPrefix(t, "bs-dormant-1@")
        val p = allProposals(t).single { it["seatId"].asText() == seat.toString() && it["kind"].asText() == "SUSPEND_USER" }
        val body = json(decide(t, p["id"].asText(), """{"decision":"APPROVE"}""").andExpect { status { isOk() } }.andReturn().response.contentAsString)
        assertThat(body["proposal"]["state"].asText()).isEqualTo("APPROVED")
        assertThat(body["proposal"]["holdReason"].asText()).isEqualTo("SCOPE_REQUIRED")
        assertThat(body["grantUrl"].asText()).isEqualTo("/oauth2/grant?return=%2Fhome%3Fproposal%3D${p["id"].asText()}")
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `approve-all approves exactly the ids given, refuses what it cannot, and runs them in order`() {
        val (t, _) = scanned("all")
        val releases = allProposals(t).filter { it["kind"].asText() == "RELEASE_LICENCE" }.take(3).map { it["id"].asText() }
        val review = allProposals(t).first { it["kind"].asText() == "REVIEW" }["id"].asText()
        val body = json(mockMvc.post("$base/proposals/approve-all") {
            admin(t); contentType = MediaType.APPLICATION_JSON
            content = """{"ids":["${releases[0]}","${releases[1]}","$review","${UUID.randomUUID()}"]}"""
        }.andExpect { status { isOk() } }.andReturn().response.contentAsString)
        assertThat(body["approved"].map { it.asText() }).containsExactly(releases[0], releases[1])
        assertThat(body["refused"].map { it["id"].asText() to it["reason"].asText() }).contains(review to "NOT_APPROVABLE").anyMatch { it.second == "NOT_FOUND" }
        assertThat(writer.writes).hasSize(2)
        assertThat(getJson(t, "$base/proposals/${releases[2]}")["state"].asText()).isEqualTo("PROPOSED")
        mockMvc.post("$base/proposals/approve-all") { admin(t); contentType = MediaType.APPLICATION_JSON; content = """{"ids":[]}""" }
            .andExpect { status { isBadRequest() }; jsonPath("$.error") { value("IDS_REQUIRED") } }
    }

    @Test
    fun `actions list newest first without the calls, one action carries them verbatim, another tenant's is 404`() {
        val (t, _) = scanned("list")
        val p = releaseOf(t, seatIdByEmailPrefix(t, "bs-dormant-0@"))
        decide(t, p["id"].asText(), """{"decision":"APPROVE"}""").andExpect { status { isOk() } }
        val list = getJson(t, "$base/actions?page=0&size=10")
        assertThat(list).hasSize(1)
        assertThat(list[0]["outcome"].asText()).isEqualTo("DONE")
        assertThat(list[0]["primaryEmail"].asText()).startsWith("bs-dormant-0@")
        assertThat(list[0]["skuName"].asText()).isNotBlank()
        assertThat(list[0]["monthlyMinor"].asLong()).isEqualTo(p["monthlyMinor"].asLong())
        assertThat(list[0]["undoable"].asBoolean()).isTrue()
        assertThat(list[0]["write"].isNull).isTrue()
        val one = getJson(t, "$base/actions/${list[0]["id"].asText()}")
        assertThat(one["write"]["verb"].asText()).isEqualTo("DELETE")
        assertThat(one["write"]["endpoint"].asText()).isEqualTo("licensing.licenseAssignments.delete")
        assertThat(one["write"]["request"]["skuId"].asText()).isEqualTo(p["skuId"].asText())
        assertThat(one["write"]["status"].asInt()).isEqualTo(200)
        assertThat(one["precheck"]["verb"].asText()).isEqualTo("GET")
        assertThat(one["approvedBy"].asText()).isEqualTo("admin@agent.test")
        val (other, _) = scanned("list-other")
        mockMvc.get("$base/actions/${list[0]["id"].asText()}") { admin(other) }.andExpect { status { isNotFound() } }
    }

    @Test
    fun `undo re-assigns the licence as its own approved proposal, then the release is no longer undoable`() {
        val (t, _) = scanned("undo")
        val p = releaseOf(t, seatIdByEmailPrefix(t, "bs-dormant-0@"))
        decide(t, p["id"].asText(), """{"decision":"APPROVE"}""").andExpect { status { isOk() } }
        val actionId = getJson(t, "$base/actions?page=0&size=10")[0]["id"].asText()
        writer.answer("GET", "licensing.licenseAssignments.get", Scripted(404, "{}"))
        val body = json(mockMvc.post("$base/actions/$actionId/undo") { admin(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)
        assertThat(body["proposal"]["kind"].asText()).isEqualTo("REASSIGN_LICENCE")
        assertThat(body["proposal"]["state"].asText()).isEqualTo("EXECUTED")
        assertThat(body["proposal"]["createdVia"].asText()).isEqualTo("ADMIN")
        assertThat(body["proposal"]["undoOfActionId"].asText()).isEqualTo(actionId)
        assertThat(writer.writes.last().verb).isEqualTo("POST")
        assertThat(writer.writes.last().requestJson).contains(p["skuId"].asText())
        val list = getJson(t, "$base/actions?page=0&size=10")
        assertThat(list).hasSize(2)
        val release = list.first { it["id"].asText() == actionId }
        assertThat(release["undoable"].asBoolean()).isFalse()
        assertThat(release["undoneByActionId"].asText()).isEqualTo(list.first { it["kind"].asText() == "REASSIGN_LICENCE" }["id"].asText())
        mockMvc.post("$base/actions/$actionId/undo") { admin(t) }.andExpect { status { isConflict() }; jsonPath("$.reason") { value("NOT_UNDOABLE") } }
    }

    @Test
    fun `home lists what was done recently and whether suspending is possible`() {
        val (t, _) = scanned("home")
        val p = releaseOf(t, seatIdByEmailPrefix(t, "bs-dormant-0@"))
        decide(t, p["id"].asText(), """{"decision":"APPROVE"}""").andExpect { status { isOk() } }
        val home = getJson(t, "$base/home")
        assertThat(home["actionsEnabled"].asBoolean()).isTrue()
        assertThat(home["canSuspend"].asBoolean()).isFalse()
        assertThat(home["recentActions"]).hasSize(1)
        assertThat(home["recentActions"][0]["kind"].asText()).isEqualTo("RELEASE_LICENCE")
        assertThat(getJson(t, "$base/settings")["canSuspend"].asBoolean()).isFalse()
    }
```

For the paid gate: `AgentApiTest` already proves a routine switch answers 402 for a free tenant, so the test context has a way to make a tenant free; read `backend/src/test/kotlin/com/licencereclaim/billing/` for the helper (`BillingTestSupport` or a `@TestPropertySource` `billing.enabled=true` with no subscription) and use the same.

- [ ] **Step 2: Run it; expect failures (404s and missing fields).**

- [ ] **Step 3: The DTOs**

In `AgentDto.kt`: add `val holdReason: HoldReason?`, `val latestAction: ActionSummaryDto?`, `val undoOfActionId: UUID?` to `ProposalDto`; `val recentActions: List<ActionDto>`, `val canSuspend: Boolean` to `HomeDto`; `val canSuspend: Boolean` to `AgentSettingsDto`. Create `ActionDto.kt`:

```kotlin
package com.licencereclaim.api.dto

import com.fasterxml.jackson.annotation.JsonRawValue
import com.licencereclaim.agent.ActionOutcome
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.money.Currency
import java.time.Instant
import java.util.UUID

/** One Google call, verbatim (Rule 8): `request` and `response` are the stored JSON, not re-serialised. */
data class ActionCallDto(val endpoint: String, val verb: String, @get:JsonRawValue val request: String, val status: Int?, @get:JsonRawValue val response: String?)

data class ActionSummaryDto(val id: UUID, val outcome: ActionOutcome, val reason: String?, val startedAt: Instant, val finishedAt: Instant?)

/** An action: what was done to whom, on whose approval, what Google answered, and whether it can be undone. */
data class ActionDto(
    val id: UUID, val proposalId: UUID, val kind: ProposalKind, val seatId: UUID?, val primaryEmail: String?,
    val skuId: String?, val skuName: String?, val monthlyMinor: Long?, val currency: Currency?,
    val outcome: ActionOutcome, val reason: String?, val approvedBy: String?, val approvedAt: Instant?,
    val startedAt: Instant, val finishedAt: Instant?, val undoable: Boolean, val undoOfActionId: UUID?, val undoneByActionId: UUID?,
    val precheck: ActionCallDto?, val write: ActionCallDto?,
)

data class ApprovalDto(val proposal: ProposalDto, val grantUrl: String?)
data class ApproveAllRequestDto(val ids: List<UUID> = emptyList())
data class RefusedDto(val id: UUID, val reason: String)
data class ApproveAllResponseDto(val approved: List<UUID>, val refused: List<RefusedDto>, val grantUrl: String?)
```

- [ ] **Step 4: `ProposalDecisionService`**

Add constructor parameters `private val entitlement: Entitlement`, `private val runner: ActionRunner`, `private val actions: ActionRepository`, `private val executor: ActionExecutor`. Replace the `APPROVE` branch of `decide` with a call to `approve`, and add:

```kotlin
sealed interface ApproveOutcome {
    data class Approved(val proposalId: UUID, val needsGrant: Boolean) : ApproveOutcome
    data object NotFound : ApproveOutcome
    data object PaidFeature : ApproveOutcome
    data class Refused(val reason: String) : ApproveOutcome
}

    /**
     * The approval itself (spec §4.3 step 1), then the run. The gate order matters: a review or a
     * closed proposal is refused before the paid check, so a free admin sees the real reason.
     */
    fun approve(tenant: Tenant, id: UUID, by: String?): ApproveOutcome {
        val stored = jobs.inTenantLock(tenant.id) {
            val p = proposals.find(tenant.id, id) ?: return@inTenantLock ApproveOutcome.NotFound
            if (p.kind == ProposalKind.REVIEW) return@inTenantLock ApproveOutcome.Refused(NOT_APPROVABLE)
            if (!props.actionsEnabled) return@inTenantLock ApproveOutcome.Refused(ACTIONS_UNAVAILABLE)
            val now = clock.instant()
            if (p.state != ProposalState.PROPOSED || !p.expiresAt.isAfter(now)) return@inTenantLock ApproveOutcome.Refused(if (p.state == ProposalState.PROPOSED) EXPIRED else ALREADY_DECIDED)
            if (!entitlement.isPaid(tenant)) return@inTenantLock ApproveOutcome.PaidFeature
            if (!proposals.decide(tenant.id, id, ProposalState.APPROVED, by, DecisionChannel.APP, null, null, now)) return@inTenantLock ApproveOutcome.Refused(ALREADY_DECIDED)
            ApproveOutcome.Approved(id, needsGrant = ActionRules.needsDirectoryWrite(p.kind) && !executor.canSuspend(tenant.id))
        }
        if (stored is ApproveOutcome.Approved) runner.runSoon(tenant.id)
        return stored
    }

    data class ApproveAllOutcome(val approved: List<UUID>, val refused: List<Pair<UUID, String>>, val needsGrant: Boolean)

    /** Spec §5.2 "Approve all releases": each id judged on its own; one paid check for all. */
    fun approveAll(tenant: Tenant, ids: List<UUID>, by: String?): ApproveAllOutcome? {
        if (!entitlement.isPaid(tenant)) return null
        val approved = mutableListOf<UUID>(); val refused = mutableListOf<Pair<UUID, String>>(); var grant = false
        jobs.inTenantLock(tenant.id) {
            val now = clock.instant()
            for (id in ids.distinct()) {
                val p = proposals.find(tenant.id, id)
                when {
                    p == null -> refused += id to "NOT_FOUND"
                    p.kind == ProposalKind.REVIEW -> refused += id to NOT_APPROVABLE
                    !props.actionsEnabled -> refused += id to ACTIONS_UNAVAILABLE
                    p.state != ProposalState.PROPOSED -> refused += id to ALREADY_DECIDED
                    !p.expiresAt.isAfter(now) -> refused += id to EXPIRED
                    proposals.decide(tenant.id, id, ProposalState.APPROVED, by, DecisionChannel.APP, null, null, now) -> {
                        approved += id; grant = grant || (ActionRules.needsDirectoryWrite(p.kind) && !executor.canSuspend(tenant.id))
                    }
                    else -> refused += id to ALREADY_DECIDED
                }
            }
        }
        if (approved.isNotEmpty()) runner.runSoon(tenant.id)
        return ApproveAllOutcome(approved, refused, grant)
    }

    /**
     * Spec §4.4: the inverse of a done action, as its own proposal approved by this click. The
     * undo rests on no finding; it names the action it undoes, which carries the product id.
     */
    fun undo(tenant: Tenant, actionId: UUID, by: String?): ApproveOutcome {
        val stored = jobs.inTenantLock(tenant.id) {
            val a = actions.find(tenant.id, actionId) ?: return@inTenantLock ApproveOutcome.NotFound
            if (!props.actionsEnabled) return@inTenantLock ApproveOutcome.Refused(ACTIONS_UNAVAILABLE)
            val now = clock.instant()
            val later = a.subjectId?.let { actions.laterActionOnSeat(tenant.id, it, a.startedAt, a.id) } ?: true
            if (!ActionRules.undoable(a, later, now)) return@inTenantLock ApproveOutcome.Refused(NOT_UNDOABLE)
            // Re-assigning costs money again (a paid feature's reversal is not gated); unsuspending is never gated.
            val inverse = ActionRules.inverseKind(a.kind)!!
            val seat = a.subjectId?.let { seats.find(tenant.id, it) } ?: return@inTenantLock ApproveOutcome.Refused(NOT_UNDOABLE)
            val skuName = a.skuId?.let { results.skuNamesForTenant(tenant.id)[it] ?: it }
            val candidate = ProposalCandidate(
                inverse, SubjectType.SEAT, seat.id, a.skuId, emptyList(), null, null, null, Realisable.NONE,
                if (inverse == ProposalKind.REASSIGN_LICENCE) ProposalText.reassign(skuName!!) else ProposalText.unsuspend(),
            )
            val id = proposals.insertUndo(tenant.id, candidate, a.id, by, now, now.plus(Duration.ofDays(ProposalRules.EXPIRES_AFTER_DAYS)))
                ?: return@inTenantLock ApproveOutcome.Refused(ALREADY_PROPOSED)
            ApproveOutcome.Approved(id, needsGrant = ActionRules.needsDirectoryWrite(inverse) && !executor.canSuspend(tenant.id))
        }
        if (stored is ApproveOutcome.Approved) runner.runSoon(tenant.id)
        return stored
    }
```

Add `const val NOT_UNDOABLE = "NOT_UNDOABLE"`. Add to `ProposalText`:

```kotlin
    fun reassign(skuName: String) = "Undo of a release you approved: the $skuName licence goes back on this account."
    fun unsuspend() = "Undo of a suspension you approved: sign-in is allowed again. Nothing else changes."
```

`ProposalRulesTest` gets one test asserting both sentences name nobody and end with a full stop.

- [ ] **Step 5: `AgentController`**

Inject `ActionRepository`, `ActionExecutor`. In `decide`, the `APPROVE` branch: `when (val r = decisions.approve(tenant, id, who(http, tenant)))` → `Approved` → 200 `ApprovalDto(view.dtos(listOf(proposals.find(tenant.id, r.proposalId)!!)).single(), grantUrlFor(tenant, r.proposalId))`; `PaidFeature` → 402 `{reason: PAID_FEATURE}`; `NotFound` → 404; `Refused` → 409. `grantUrlFor` returns `"/oauth2/grant?return=" + URLEncoder.encode("/home?proposal=$id", UTF_8)` when the stored proposal's `holdReason == SCOPE_REQUIRED` **or** `r.needsGrant` (the inline run may not have happened yet in production). Add:

```kotlin
    @GetMapping("/proposals/{id}")
    fun proposal(@PathVariable id: UUID, http: HttpServletRequest): ResponseEntity<ProposalDto> { ... 404 for another tenant's ... }

    @PostMapping("/proposals/approve-all")
    fun approveAll(@RequestBody body: ApproveAllRequestDto, http: HttpServletRequest): ResponseEntity<Any> {
        val tenant = tenant(http) ?: return unauthorized()
        if (body.ids.isEmpty()) return badRequest("IDS_REQUIRED")
        if (body.ids.size > MAX_BULK) return badRequest("TOO_MANY_IDS")
        val r = decisions.approveAll(tenant, body.ids, who(http, tenant)) ?: return ResponseEntity.status(HttpStatus.PAYMENT_REQUIRED).body(mapOf("reason" to BillingReasons.PAID_FEATURE))
        val grant = if (r.needsGrant) grantUrl("/home") else null
        return ResponseEntity.ok(ApproveAllResponseDto(r.approved, r.refused.map { RefusedDto(it.first, it.second) }, grant))
    }

    @GetMapping("/actions")
    fun actions(@RequestParam(defaultValue = "0") page: Int, @RequestParam(defaultValue = "50") size: Int, http: HttpServletRequest): ResponseEntity<List<ActionDto>>

    @GetMapping("/actions/{id}")
    fun action(@PathVariable id: UUID, http: HttpServletRequest): ResponseEntity<ActionDto>  // with the calls

    @PostMapping("/actions/{id}/undo")
    fun undo(@PathVariable id: UUID, http: HttpServletRequest): ResponseEntity<Any>  // ApprovalDto / 404 / 409 / 402 never
```

`ActionView` (an inner class like `ProposalView`): one `seats.emails`, one `skuNamesForTenant`, one `proposals.byIds` for the figures (`monthlyMinor`/`currency` from the proposal the action executed), `undoable = ActionRules.undoable(a, actions.laterActionOnSeat(...), now)` and `undoneByActionId` = the id of a DONE action whose `undoOfActionId == a.id` (one query: `actions.undoneBy(tenantId, ids: Collection<UUID>): Map<UUID, UUID>`, add to `ActionRepository`). `ProposalView.dtos` fills `holdReason`, `undoOfActionId` and `latestAction` (one `actions.latestForProposals(tenantId, ids): Map<UUID, ActionRecord>` query, add it). Home: `recentActions = actionView.dtos(actions.recent(tenant.id, now.minus(Duration.ofDays(7)), 5), withCalls = false)`, `canSuspend = executor.canSuspend(tenant.id)`. `settingsDto` gains `canSuspend`. `MAX_BULK = 200`.

All action endpoints answer 404 when `!props.actionsEnabled` (a one-line check at the top of each, after the tenant), so step 1 deployments show nothing new.

- [ ] **Step 6: Run `ActionsApiTest` and `AgentApiTest`; expect PASS.** `AgentApiTest`'s `approve is ACTIONS_UNAVAILABLE in step 1 ...` keeps passing in its own context (actions off). Add there: `GET /actions` is 404 with actions off.

- [ ] **Step 7: Run the whole backend suite; expect green. Commit**

```bash
git add -A
git commit -m "Agent step 2: approve runs the action and answers with it; approve-all; undo as its own approved proposal; the action endpoints with Google's calls verbatim; Home's done-recently and canSuspend

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

### Task 5: The incremental grant of the directory write scope

**Files:**
- Modify: `backend/src/main/kotlin/com/licencereclaim/auth/GoogleOAuthService.kt` (`grantUrl`)
- Modify: `backend/src/main/kotlin/com/licencereclaim/auth/OAuthController.kt` (`/oauth2/grant`, the grant branch of `callback`)
- Modify: `backend/src/main/kotlin/com/licencereclaim/auth/TenantProvisioner.kt` (`extendGrant`)
- Modify: `backend/src/test/kotlin/com/licencereclaim/auth/OAuthControllerTest.kt`
- Modify: `backend/src/test/kotlin/com/licencereclaim/auth/GoogleOAuthServiceTest.kt`
- Modify: `backend/src/test/kotlin/com/licencereclaim/api/SpaRoutesTest.kt` (`/oauth2/grant` is not an SPA route)

**Interfaces:**
- Consumes: `OAuthScopes.WITH_ACTIONS`, `OAuthScopes.DIRECTORY_WRITE`; `PendingConnects`; `CredentialRepository.replace/addScopes/adminEmail`; `GoogleOAuthService.exchange/revokeToken`; `ActionRunner.runSoon`; `AgentProperties.actionsEnabled`.
- Produces:
  - `GoogleOAuthService.grantUrl(state, codeChallenge, loginHint: String): String` (same as `authorizationUrl` with `scope = WITH_ACTIONS`, `include_granted_scopes=true`, `login_hint`).
  - `GET /oauth2/grant?return=<path>`: 404 unless `agent.actions-enabled`; 401 without a signed-in tenant; otherwise stores a `GrantMark(tenantId, returnPath)` in the session beside the pending state and redirects to Google. `return` must start with `/` and not `//`; anything else becomes `/home`.
  - The callback, when the session carries a `GrantMark` for the consumed state: `exchange`, then `provisioner.extendGrant(tenantId, token)`; success redirects to the return path with `&granted=1` appended (`?granted=1` when it has no query); a refusal redirects to `/home?grant_error=<code>` with codes `wrong_account`, `cancelled`, `failed`.
  - `TenantProvisioner.extendGrant(tenantId, token): Boolean`: false (and the new token revoked) when `token.googleCustomerId` or `token.adminEmail` differ from the tenant's stored ones; else `credentials.replace(...)` with `token.grantedScopes` when a refresh token came back, or `credentials.addScopes(tenantId, token.grantedScopes)` when none did; then `runner.runSoon(tenantId)`.
  - `OAuthController.GRANT_MARK_ATTRIBUTE = "oauth_grant"`, `data class GrantMark(val tenantId: UUID, val state: String, val returnPath: String) : Serializable`.

- [ ] **Step 1: Write the failing tests in `OAuthControllerTest.kt`**

```kotlin
    private fun signedInSession(tenantId: UUID) = MockHttpSession().apply {
        setAttribute(OAuthController.TENANT_ATTRIBUTE, tenantId)
        setAttribute(OAuthController.SIGNED_IN_AT_ATTRIBUTE, java.time.Instant.now())
        setAttribute(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "admin@example.com")
    }

    @Test
    fun `grant needs a signed-in session and actions on, then sends Google the full scope set incrementally`() {
        val tenantId = UUID.randomUUID()
        whenever(oauth.grantUrl(any(), any(), eq("admin@example.com"))).thenReturn("https://accounts.google.com/o/oauth2/v2/auth?scope=full&include_granted_scopes=true")
        val anon = MockHttpServletResponse()
        controller.grant("/home?proposal=p1", MockHttpServletRequest(), anon)
        assertThat(anon.status).isEqualTo(401)

        val off = OAuthController(oauth, provisioner, actionsEnabled = { false })
        val offResponse = MockHttpServletResponse()
        off.grant("/home", requestWithSession(signedInSession(tenantId)), offResponse)
        assertThat(offResponse.status).isEqualTo(404)

        val session = signedInSession(tenantId)
        val response = MockHttpServletResponse()
        controller.grant("/home?proposal=p1", requestWithSession(session), response)
        assertThat(response.redirectedUrl).contains("include_granted_scopes=true")
        val mark = session.getAttribute(OAuthController.GRANT_MARK_ATTRIBUTE) as OAuthController.GrantMark
        assertThat(mark.tenantId).isEqualTo(tenantId)
        assertThat(mark.returnPath).isEqualTo("/home?proposal=p1")
        assertThat(pending(session)!!.states).containsExactly(mark.state)
        assertThat(session.maxInactiveInterval).describedAs("a signed-in session keeps its lifetime").isNotEqualTo(OAuthController.PRE_AUTH_SESSION_TIMEOUT_SECONDS)
    }

    @Test
    fun `an outside return path is replaced by home`() {
        val session = signedInSession(UUID.randomUUID())
        whenever(oauth.grantUrl(any(), any(), any())).thenReturn("https://accounts.google.com/x")
        controller.grant("https://evil.example/x", requestWithSession(session), MockHttpServletResponse())
        assertThat((session.getAttribute(OAuthController.GRANT_MARK_ATTRIBUTE) as OAuthController.GrantMark).returnPath).isEqualTo("/home")
        controller.grant("//evil.example", requestWithSession(session), MockHttpServletResponse())
        assertThat((session.getAttribute(OAuthController.GRANT_MARK_ATTRIBUTE) as OAuthController.GrantMark).returnPath).isEqualTo("/home")
    }

    @Test
    fun `a grant callback extends the credential and returns to the proposal`() {
        val tenantId = UUID.randomUUID()
        val session = signedInSession(tenantId).apply {
            setAttribute(OAuthController.PENDING_CONNECTS_ATTRIBUTE, PendingConnects().apply { add("s1", "v1", java.time.Instant.now()) })
            setAttribute(OAuthController.GRANT_MARK_ATTRIBUTE, OAuthController.GrantMark(tenantId, "s1", "/home?proposal=p1"))
        }
        val token = fullyGrantedToken().copy(grantedScopes = OAuthScopes.WITH_ACTIONS)
        whenever(oauth.exchange("code", "v1")).thenReturn(token)
        whenever(provisioner.extendGrant(tenantId, token)).thenReturn(true)
        val response = MockHttpServletResponse()
        controller.callback("s1", "code", null, requestWithSession(session), response)
        assertThat(response.redirectedUrl).isEqualTo("/home?proposal=p1&granted=1")
        verify(provisioner, never()).provision(any())
        assertThat(session.getAttribute(OAuthController.GRANT_MARK_ATTRIBUTE)).isNull()
        assertThat(session.getAttribute(OAuthController.TENANT_ATTRIBUTE)).describedAs("still signed in as the same tenant").isEqualTo(tenantId)
    }

    @Test
    fun `a grant by a different account is refused and revoked`() {
        val tenantId = UUID.randomUUID()
        val session = signedInSession(tenantId).apply {
            setAttribute(OAuthController.PENDING_CONNECTS_ATTRIBUTE, PendingConnects().apply { add("s1", "v1", java.time.Instant.now()) })
            setAttribute(OAuthController.GRANT_MARK_ATTRIBUTE, OAuthController.GrantMark(tenantId, "s1", "/home"))
        }
        val token = fullyGrantedToken().copy(adminEmail = "someone-else@example.com")
        whenever(oauth.exchange("code", "v1")).thenReturn(token)
        whenever(provisioner.extendGrant(tenantId, token)).thenReturn(false) // the provisioner revoked it
        val response = MockHttpServletResponse()
        controller.callback("s1", "code", null, requestWithSession(session), response)
        assertThat(response.redirectedUrl).isEqualTo("/home?grant_error=wrong_account")
        verify(provisioner, never()).provision(any())
    }

    @Test
    fun `a cancelled grant goes back to home with its own reason, and a grant mark for another state is ignored`() {
        val tenantId = UUID.randomUUID()
        val session = signedInSession(tenantId).apply {
            setAttribute(OAuthController.PENDING_CONNECTS_ATTRIBUTE, PendingConnects().apply { add("s1", "v1", java.time.Instant.now()) })
            setAttribute(OAuthController.GRANT_MARK_ATTRIBUTE, OAuthController.GrantMark(tenantId, "s1", "/home"))
        }
        val response = MockHttpServletResponse()
        controller.callback("s1", null, "access_denied", requestWithSession(session), response)
        assertThat(response.redirectedUrl).isEqualTo("/home?grant_error=cancelled")
        verify(oauth, never()).exchange(any(), any())
    }
```

`OAuthController` gains a constructor parameter `actionsEnabled: () -> Boolean = { true }` for these tests; the Spring wiring passes `{ agentProps.actionsEnabled }` (inject `AgentProperties`; a `() -> Boolean` lambda keeps the existing test constructor `OAuthController(oauth, provisioner)` compiling).

- [ ] **Step 2: Add to `TenantProvisionerTest`** (or create it beside `TenantProvisioner.kt`'s existing tests): `extendGrant` with the stored admin's email and customer id stores the union of scopes through `replace` and revokes nothing; with another email it revokes the new refresh token and stores nothing; with no refresh token it `addScopes`; it calls `runner.runSoon`. Use the Postgres-backed `CredentialRepository` as `TenantProvisioner`'s existing tests do, with `oauth` and `runner` mocked.

- [ ] **Step 3: Add to `GoogleOAuthServiceTest`**: `grantUrl` carries every scope of `OAuthScopes.WITH_ACTIONS`, `include_granted_scopes=true`, `login_hint=<email>`, `access_type=offline`, `prompt=consent`, and the same PKCE parameters as `authorizationUrl`.

- [ ] **Step 4: Run; expect failures. Implement.**

`GoogleOAuthService`:

```kotlin
    /**
     * The incremental grant (agent spec §4.5): the full set with `include_granted_scopes=true`, so
     * Google shows the admin only the one scope they have not granted, and `login_hint` so the
     * consent lands on the account whose credential we hold. The connect screen never uses this.
     */
    fun grantUrl(state: String, codeChallenge: String, loginHint: String): String =
        UriComponentsBuilder.fromHttpUrl(AUTHORIZATION_ENDPOINT)
            .queryParam("client_id", clientId).queryParam("redirect_uri", redirectUri).queryParam("response_type", "code")
            .queryParam("scope", OAuthScopes.WITH_ACTIONS.joinToString(" "))
            .queryParam("include_granted_scopes", "true").queryParam("login_hint", loginHint)
            .queryParam("access_type", "offline").queryParam("prompt", "consent").queryParam("state", state)
            .queryParam("code_challenge", codeChallenge).queryParam("code_challenge_method", "S256")
            .build().encode().toUriString()
```

`OAuthController`:

```kotlin
    data class GrantMark(val tenantId: UUID, val state: String, val returnPath: String) : Serializable {
        companion object { private const val serialVersionUID = 1L }
    }

    /** Agent spec §4.5: asks Google for the directory write scope, from a signed-in session only, and comes back to [returnPath]. */
    @GetMapping("/oauth2/grant")
    fun grant(@RequestParam(name = "return", required = false) returnPath: String?, request: HttpServletRequest, response: HttpServletResponse) {
        if (!actionsEnabled()) { response.status = 404; return }
        val tenantId = request.tenantId() ?: run { response.status = 401; return }
        val session = request.getSession(false)!!
        val adminEmail = request.adminEmail() ?: credentialEmail(tenantId) ?: run { response.status = 401; return }
        val state = UUID.randomUUID().toString()
        val verifier = GoogleOAuthService.newCodeVerifier()
        val pending = (session.getAttribute(PENDING_CONNECTS_ATTRIBUTE) as? PendingConnects) ?: PendingConnects()
        pending.add(state, verifier, Instant.now())
        session.setAttribute(PENDING_CONNECTS_ATTRIBUTE, pending)
        session.setAttribute(GRANT_MARK_ATTRIBUTE, GrantMark(tenantId, state, safeReturnPath(returnPath)))
        response.sendRedirect(oauth.grantUrl(state, GoogleOAuthService.codeChallenge(verifier), adminEmail))
    }

    /** Only a path on this site: starts with one slash, not two, no scheme. Anything else is Home. */
    internal fun safeReturnPath(raw: String?): String =
        raw?.takeIf { it.startsWith("/") && !it.startsWith("//") && !it.contains("\\") && it.length <= 512 } ?: "/home"
```

`credentialEmail` needs `CredentialRepository`; inject it as an optional constructor parameter `credentials: CredentialRepository? = null` so the mocked tests keep compiling (session email is set in them). In `callback`, right after the pending state is consumed:

```kotlin
        val grant = (session?.getAttribute(GRANT_MARK_ATTRIBUTE) as? GrantMark)?.takeIf { state != null && it.state == state }
        if (grant != null) {
            session.removeAttribute(GRANT_MARK_ATTRIBUTE)
            return finishGrant(grant, code, error, verifier, response)
        }
```

```kotlin
    private fun finishGrant(grant: GrantMark, code: String?, error: String?, verifier: String?, response: HttpServletResponse) {
        fun refuse(code: String) = response.sendRedirect("/home?grant_error=$code")
        if (error != null) { log.info("grant: admin did not complete consent"); return refuse("cancelled") }
        if (verifier == null || code == null) { log.warn("grant callback rejected: state mismatch or missing code"); return refuse("failed") }
        val token = try { oauth.exchange(code, verifier) } catch (e: Exception) {
            log.warn("grant exchange failed: {}", e.javaClass.simpleName); return refuse("failed")
        }
        val extended = try { provisioner.extendGrant(grant.tenantId, token) } catch (e: Exception) {
            log.warn("grant could not be stored: {}", e.javaClass.simpleName); return refuse("failed")
        }
        if (!extended) return refuse("wrong_account")
        val sep = if ("?" in grant.returnPath) "&" else "?"
        response.sendRedirect("${grant.returnPath}${sep}granted=1")
    }
```

`TenantProvisioner.extendGrant`:

```kotlin
    /**
     * An incremental grant (agent spec §4.5) must come from the account whose credential this tenant
     * runs on: another account's refresh token would silently become the tenant's, and its scans
     * would run as someone who never connected. The customer id and the consenting email must both
     * match; otherwise the new grant is revoked at Google and nothing is stored. Google does not
     * always return a refresh token on a repeat consent; the scopes are then recorded on the stored
     * one, which an incremental grant has widened on Google's side.
     */
    fun extendGrant(tenantId: UUID, token: TokenResponse): Boolean {
        val tenant = tenants.find(tenantId) ?: return false
        val currentAdmin = credentials.adminEmail(tenantId)
        if (tenant.googleCustomerId != token.googleCustomerId || currentAdmin == null || !currentAdmin.equals(token.adminEmail, ignoreCase = true)) {
            val revoked = oauth.revokeToken(token.refreshToken ?: token.accessToken)
            log.warn("tenant {}: grant by another account refused; revokedAtGoogle={}", tenantId, revoked)
            return false
        }
        val refreshToken = token.refreshToken
        if (refreshToken != null) credentials.replace(tenantId, token.adminEmail, refreshToken, token.grantedScopes)
        else credentials.addScopes(tenantId, token.grantedScopes)
        log.info("tenant {}: credential extended to {} scope(s)", tenantId, token.grantedScopes.size)
        runner.runSoon(tenantId)
        return true
    }
```

`TenantProvisioner` gains `private val runner: ActionRunner` (constructor). Check `ArchitectureTest`: `TenantProvisioner.kt` must not contain a Google host literal beside a mutating verb; it does not.

- [ ] **Step 5: `SpaRoutesTest`:** `GET /oauth2/grant` unauthenticated with actions on answers 401, not the SPA; with actions off, 404. Add the two cases in the right contexts (`ActionsTestBase` for the first; the existing `SpaRoutesTest` context for the second).

- [ ] **Step 6: Run the suites; expect green. Commit**

```bash
git add -A
git commit -m "Agent step 2: the directory write scope granted incrementally from a signed-in session, same account only, back to the proposal; the runner picks the waiting approval up

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

### Task 6: Frontend: types, copy, and the proposal card's approve flow

**Files:**
- Modify: `frontend/src/api/types.ts`
- Modify: `frontend/src/lib/agent.ts`
- Create: `frontend/src/lib/actions.ts`
- Create: `frontend/src/screens/ApproveDialog.tsx`
- Modify: `frontend/src/screens/ProposalCard.tsx`
- Modify: `frontend/src/test/agent.ts`
- Test: `frontend/src/lib/actions.test.ts`, `frontend/src/screens/ProposalCard.test.tsx`, `frontend/src/screens/ApproveDialog.test.tsx`

**Interfaces:**
- Consumes: Task 4's wire contract (`ApprovalDto`, `ProposalDto.holdReason/latestAction/undoOfActionId`, `GET /proposals/{id}`, 402 `PAID_FEATURE`).
- Produces:
  - `types.ts`: `HoldReason`, `ActionOutcome`, `ActionCallDto`, `ActionSummaryDto`, `ActionDto`, `ApprovalDto`, `ApproveAllRequestDto`, `ApproveAllResponseDto`, the new `ProposalDto`/`HomeDto`/`AgentSettingsDto` fields; `DecisionRefusal` gains `"PAID_FEATURE" | "NOT_UNDOABLE"`.
  - `lib/actions.ts`: `type ApproveResult = { state: ProposalState; holdReason: HoldReason | null; outcome: ActionOutcome | null; reason: string | null }`; `approveResultText(r: ApproveResult, kind: ProposalKind): string`; `holdText(h: HoldReason): string`; `actionOutcomeText(a: Pick<ActionDto, "outcome" | "reason">): { label: string; tone: "success" | "warning" | "error" | "default"; detail: string | null }`; `actionTitle(a: Pick<ActionDto, "kind" | "skuName">): string`; `approveEffectText(p: ProposalDto, planType: PlanType, renewalDate: string | null): string[]` (the sentences the confirm dialog shows); `settled(p: ProposalDto): boolean` (state not APPROVED, or APPROVED with a hold); `pollProposal(id, { intervalMs, timeoutMs, fetch }): Promise<ProposalDto | null>`.
  - `ProposalCard` prop `onDecided: (id: string, decision: ProposalDecision, result?: ApproveResult) => void`, new props `planType: PlanType`, `renewalDate: string | null`, `canSuspend: boolean`, `pollMs?: number` (default 2000).
  - `ApproveDialog` props: `{ proposal, planType, renewalDate, canSuspend, busy, onConfirm, onCancel }`.

- [ ] **Step 1: Types.** Add to `types.ts`, mirroring the Kotlin names:

```ts
/** agent/ActionModel.kt: `enum class HoldReason` */
export type HoldReason = "SCOPE_REQUIRED" | "RATE_LIMITED" | "SCAN_STALE" | "UNKNOWN_OUTCOME";
/** agent/ActionModel.kt: `enum class ActionOutcome` */
export type ActionOutcome = "RUNNING" | "DONE" | "FAILED" | "UNKNOWN_OUTCOME" | "SKIPPED_CHANGED";

export interface ActionCallDto { endpoint: string; verb: string; request: unknown; status: number | null; response: unknown }
export interface ActionSummaryDto { id: string; outcome: ActionOutcome; reason: string | null; startedAt: string; finishedAt: string | null }
export interface ActionDto {
  id: string; proposalId: string; kind: ProposalKind; seatId: string | null; primaryEmail: string | null;
  skuId: string | null; skuName: string | null; monthlyMinor: number | null; currency: Currency | null;
  outcome: ActionOutcome; reason: string | null; approvedBy: string | null; approvedAt: string | null;
  startedAt: string; finishedAt: string | null; undoable: boolean; undoOfActionId: string | null; undoneByActionId: string | null;
  /** Only from `GET /actions/{id}`. */
  precheck: ActionCallDto | null; write: ActionCallDto | null;
}
export interface ApprovalDto { proposal: ProposalDto; grantUrl: string | null }
export interface ApproveAllRequestDto { ids: string[] }
export interface ApproveAllResponseDto { approved: string[]; refused: Array<{ id: string; reason: string }>; grantUrl: string | null }
```

`ProposalDto` += `holdReason: HoldReason | null; latestAction: ActionSummaryDto | null; undoOfActionId: string | null;` `HomeDto` += `recentActions: ActionDto[]; canSuspend: boolean;` `AgentSettingsDto` += `canSuspend: boolean`. Update `test/agent.ts` fixtures (`proposalDto`: `holdReason: null, latestAction: null, undoOfActionId: null`; `homeDto`: `recentActions: [], canSuspend: false`) and add `actionDto(over)` with a DONE release by default.

- [ ] **Step 2: Write the failing `actions.test.ts`**

```ts
import { describe, expect, it, vi } from "vitest";
import { actionDto, proposalDto } from "../test/agent";
import { actionOutcomeText, actionTitle, approveEffectText, approveResultText, holdText, pollProposal, settled } from "./actions";

describe("approve results", () => {
  it("says what happened in plain words, per kind", () => {
    expect(approveResultText({ state: "EXECUTED", holdReason: null, outcome: "DONE", reason: null }, "RELEASE_LICENCE")).toBe("Done. The licence is released; Google confirmed it.");
    expect(approveResultText({ state: "EXECUTED", holdReason: null, outcome: "DONE", reason: null }, "SUSPEND_USER")).toBe("Done. The account is suspended; Google confirmed it.");
    expect(approveResultText({ state: "FAILED", holdReason: null, outcome: "FAILED", reason: "HTTP_403" }, "RELEASE_LICENCE")).toBe("Google refused (403). Nothing changed. Check the app's permissions in your Admin console, then approve again.");
    expect(approveResultText({ state: "SKIPPED_CHANGED", holdReason: null, outcome: "SKIPPED_CHANGED", reason: "LICENCE_NOT_ASSIGNED" }, "RELEASE_LICENCE")).toBe("Skipped: the licence was no longer assigned when I looked. Nothing changed.");
    expect(approveResultText({ state: "APPROVED", holdReason: "UNKNOWN_OUTCOME", outcome: "UNKNOWN_OUTCOME", reason: "HTTP_503" }, "RELEASE_LICENCE")).toBe("Google didn't confirm. I'm not retrying; the next scan will tell whether it happened.");
    expect(approveResultText({ state: "APPROVED", holdReason: "SCOPE_REQUIRED", outcome: null, reason: null }, "SUSPEND_USER")).toBe(holdText("SCOPE_REQUIRED"));
    expect(approveResultText({ state: "APPROVED", holdReason: null, outcome: null, reason: null }, "RELEASE_LICENCE")).toBe("Approved. Still working on it; it will show under Activity when done.");
  });

  it("explains every hold", () => {
    expect(holdText("SCOPE_REQUIRED")).toBe("Waiting for Google's permission to suspend users.");
    expect(holdText("RATE_LIMITED")).toBe("Waiting: I make at most 50 changes a day in one domain. This one goes next.");
    expect(holdText("SCAN_STALE")).toBe("Waiting for a fresh scan: the last one is more than 8 days old. Run a scan and I'll carry on.");
    expect(holdText("UNKNOWN_OUTCOME")).toBe("Google didn't confirm. I'm not retrying; the next scan will tell whether it happened.");
  });

  it("labels an action's outcome with a tone and a detail", () => {
    expect(actionOutcomeText({ outcome: "DONE", reason: null })).toEqual({ label: "Done", tone: "success", detail: null });
    expect(actionOutcomeText({ outcome: "FAILED", reason: "UNREACHABLE" })).toEqual({ label: "Failed", tone: "error", detail: "Google could not be reached. Nothing changed." });
    expect(actionOutcomeText({ outcome: "SKIPPED_CHANGED", reason: "ALREADY_SUSPENDED" })).toEqual({ label: "Skipped", tone: "default", detail: "The account was already suspended." });
    expect(actionOutcomeText({ outcome: "UNKNOWN_OUTCOME", reason: "NO_ANSWER" })).toEqual({ label: "Unconfirmed", tone: "warning", detail: "Google didn't answer. The next scan will tell whether it happened." });
    expect(actionOutcomeText({ outcome: "RUNNING", reason: null })).toEqual({ label: "Working", tone: "default", detail: null });
  });

  it("titles an action and settles a proposal", () => {
    expect(actionTitle({ kind: "RELEASE_LICENCE", skuName: "Business Standard" })).toBe("Released the Business Standard licence");
    expect(actionTitle({ kind: "SUSPEND_USER", skuName: null })).toBe("Suspended the account");
    expect(actionTitle({ kind: "REASSIGN_LICENCE", skuName: "Business Standard" })).toBe("Re-assigned the Business Standard licence (undo)");
    expect(actionTitle({ kind: "UNSUSPEND_USER", skuName: null })).toBe("Unsuspended the account (undo)");
    expect(settled(proposalDto({ state: "APPROVED" }))).toBe(false);
    expect(settled(proposalDto({ state: "APPROVED", holdReason: "RATE_LIMITED" }))).toBe(true);
    expect(settled(proposalDto({ state: "EXECUTED" }))).toBe(true);
  });

  it("spells out the effect before the admin confirms", () => {
    const release = proposalDto({ realisable: "AT_RENEWAL" });
    expect(approveEffectText(release, "ANNUAL_COMMITMENT", "2027-03-01")).toEqual([
      "The Business Standard licence is removed from alex@example.com. The account and its data stay.",
      "On your annual plan the seat stays paid until renewal on 1 March 2027; it is free for the next hire now, and 14.40 EUR a month comes off the bill at renewal.",
      "You can undo this for 14 days from Activity: the licence is re-assigned.",
    ]);
    expect(approveEffectText(proposalDto(), "FLEXIBLE", null)[1]).toBe("On the Flexible plan the charge stops from the next billing cycle: 14.40 EUR a month.");
    expect(approveEffectText(proposalDto({ kind: "SUSPEND_USER", skuId: null, skuName: null, monthlyMinor: null, currency: null, realisable: "NONE" }), "FLEXIBLE", null)).toEqual([
      "Sign-in to alex@example.com is blocked. Nothing is deleted and the licence stays until you release it.",
      "You can undo this any time from Activity.",
    ]);
  });

  it("polls a proposal until it settles or time runs out", async () => {
    const fetchFn = vi.fn()
      .mockResolvedValueOnce(new Response(JSON.stringify(proposalDto({ state: "APPROVED" })), { status: 200 }))
      .mockResolvedValueOnce(new Response(JSON.stringify(proposalDto({ state: "EXECUTED" })), { status: 200 }));
    const result = await pollProposal("p1", { intervalMs: 1, timeoutMs: 1000, fetch: fetchFn });
    expect(result?.state).toBe("EXECUTED");
    const slow = vi.fn().mockResolvedValue(new Response(JSON.stringify(proposalDto({ state: "APPROVED" })), { status: 200 }));
    expect(await pollProposal("p1", { intervalMs: 1, timeoutMs: 5, fetch: slow })).toBeNull();
  });
});
```

The `actionDto` import is used by `ActionsTab` tests (Task 7); keep it here only if used, else drop it.

- [ ] **Step 3: Write `lib/actions.ts`** to satisfy exactly those strings. `approveEffectText` uses `formatMoney` and `formatLongDate` (from `../format`), `figureText` is not reused (the dialog needs sentences). `pollProposal` uses `fetchJson`-like parsing but takes `fetch` for tests; a `notFound`/error ends the poll with `null`. Reason texts for `actionOutcomeText` detail: `UNREACHABLE` → "Google could not be reached. Nothing changed."; `HTTP_403` → "Google refused: permission denied. Nothing changed."; `HTTP_404` → "Google answered not found. Nothing changed."; other `HTTP_4xx` → "Google refused (4xx). Nothing changed."; `PRECHECK_*` → "I could not check the current state first, so I did nothing."; `LICENCE_NOT_ASSIGNED` → "The licence was no longer assigned."; `LICENCE_ALREADY_ASSIGNED` → "The licence was already assigned."; `ALREADY_SUSPENDED` → "The account was already suspended."; `NOT_SUSPENDED` → "The account was not suspended."; `USER_GONE`/`SEAT_GONE` → "The account no longer exists."; `FINDING_RESOLVED` → "The situation had already changed by the time it ran."; `PRODUCT_UNKNOWN` → "I could not tell which Google product the licence belongs to."; `UNKNOWN_OUTCOME_UNSETTLED` → "Google never confirmed, and the next scan still showed the licence. Approve again if you still want it."; `NO_ANSWER`/`CLAIM_TIMED_OUT`/`HTTP_5xx` with outcome UNKNOWN → "Google didn't answer. The next scan will tell whether it happened."

- [ ] **Step 4: Write the failing `ApproveDialog.test.tsx`**: renders the title ("Release the Business Standard licence?" / "Suspend the account?"), the seat, the effect sentences from `approveEffectText`, the note "The first time, Google will ask you to allow WorkspaceRadar to suspend users; you come straight back here." only for a suspension when `canSuspend` is false, a primary button labelled "Release licence" / "Suspend account" that calls `onConfirm`, Cancel calls `onCancel`, and both buttons disabled while `busy`.

- [ ] **Step 5: Write `ApproveDialog.tsx`** (MUI `Dialog`, `aria-labelledby`, the effect as a `<ul>`).

- [ ] **Step 6: Rewrite `ProposalCard.test.tsx`'s approve tests and add:**
  - "approves after confirming, then shows Google's confirmation": fetch mock answers the decision POST with 200 `ApprovalDto` (`proposal.state: "APPROVED"`), then `GET /proposals/p1` with `state: "EXECUTED", latestAction: { outcome: "DONE" }`; after clicking Approve then "Release licence", the card shows "Done. The licence is released; Google confirmed it." and `onDecided` is called with `("p1", "APPROVE", { state: "EXECUTED", holdReason: null, outcome: "DONE", reason: null })`. Use `pollMs={1}`.
  - "a suspension without the permission sends the admin to Google": the POST answers `{ proposal: {state: "APPROVED", holdReason: "SCOPE_REQUIRED"}, grantUrl: "/oauth2/grant?return=..." }`; the card shows the hold text and a link/button "Allow in Google" with `href` equal to `grantUrl`; `window.location.assign` is not called automatically (the admin clicks; a test can't follow a navigation).
  - "a free domain is told it is a paid feature": POST answers 402 `{reason: "PAID_FEATURE"}` and the card shows `decisionErrorText("PAID_FEATURE")` = `Part of ${PAID_PLAN_NAME}.`
  - "cancelling the dialog sends nothing".
  - Keep "keeps Approve disabled, with the reason, until approvals ship" for `actionsEnabled=false`.

- [ ] **Step 7: Implement in `ProposalCard.tsx`**: state `approving: "idle" | "confirm" | "sending" | "polling" | { kind: "settled"; result: ApproveResult; grantUrl: string | null }`. Approve click → `"confirm"` (renders `ApproveDialog`); confirm → POST; on `ok` with `ApprovalDto`: if `settled(dto.proposal)` → settled with `result` from the DTO (`outcome`/`reason` from `latestAction`); else `"polling"` via `pollProposal(p.id, { intervalMs: pollMs, timeoutMs: 90_000 })`; a null poll → settled with `{ state: "APPROVED", holdReason: null, outcome: null, reason: null }`. Render the settled result as an `Alert` (`success` for DONE, `warning` for holds/UNKNOWN, `error` for FAILED, `info` for SKIPPED), with the "Allow in Google" `Button href={grantUrl}` when `holdReason === "SCOPE_REQUIRED"`. Then call `onDecided`. While `sending`/`polling` the buttons are disabled and a `LinearProgress aria-label="Asking Google"` shows. Add `decisionErrorText` cases: `PAID_FEATURE` → `Part of ${PAID_PLAN_NAME}.`, `NOT_UNDOABLE` → "This can't be undone any more: the window has passed or the seat changed since."

- [ ] **Step 8: Run `npm test`; expect green. Run `npm run lint` and `npm run build`. Commit**

```bash
git add -A
git commit -m "Agent step 2 (frontend): the approve flow, a confirm dialog that states the plan effect, polling until Google confirms, holds and failures in plain words

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

### Task 7: Frontend: approve all, done recently, the Actions tab with undo, and Settings

**Files:**
- Create: `frontend/src/screens/ApproveAllDialog.tsx`
- Create: `frontend/src/screens/RecentActions.tsx`
- Create: `frontend/src/screens/ActionsTab.tsx`
- Modify: `frontend/src/screens/AgentPanel.tsx`, `frontend/src/screens/Activity.tsx`, `frontend/src/screens/AgentSettings.tsx`, `frontend/src/screens/Home.tsx` (passes `planType`/`renewalDate` from the session to the panel)
- Test: `ApproveAllDialog.test.tsx`, `RecentActions.test.tsx`, `ActionsTab.test.tsx`, `AgentPanel.test.tsx`, `Activity.test.tsx`, `AgentSettings.test.tsx`

**Interfaces:**
- Consumes: Task 6's `lib/actions.ts`, `ProposalCard` props; Task 4's endpoints.
- Produces: `AgentPanel` props `planType: PlanType`, `renewalDate: string | null` (from `SessionDto`); Activity tab `actions` (`?tab=actions`, label "Actions"); `RecentActions` props `{ actions: ActionDto[]; onUndone: () => void }`.

- [ ] **Step 1: `ApproveAllDialog`** (test first): props `{ releases: ProposalDto[]; currency: Currency; onConfirm: (ids: string[]) => void; onCancel; busy }`. Lists every release (seat, SKU, figure with realisability), the total in `currency` for the lines priced in it, "N releases" in the title, the sentence "Each one is released only after a fresh check that the licence is still assigned. Anything that changed since the scan is skipped, not released.", primary button "Release N licences". Test: renders all lines and the total; confirm passes exactly the listed ids.

- [ ] **Step 2: `AgentPanel`**: when `home.actionsEnabled && home.releaseCount >= 2 && !locked`, a button "Approve all N releases" beside "See all"; it loads `GET /proposals?state=PROPOSED&size=200`, filters `RELEASE_LICENCE`, opens the dialog; confirm → `POST /proposals/approve-all {ids}`; then shows a progress `Alert` "Working through N releases…" and polls `GET /proposals?state=APPROVED&size=200` every `pollMs` until no listed id is still `APPROVED` without a hold, or 3 minutes; then refreshes Home and shows "N released, M skipped, K failed" counted from `GET /actions?page=0&size=200` rows whose `proposalId` is in the approved set (one fetch). With `grantUrl` in the response, show the "Allow in Google" button as the card does. A locked (free) tenant sees `PaidButton` instead. Pass `planType`, `renewalDate`, `canSuspend: home.canSuspend` to every `ProposalCard`. Render `<RecentActions actions={home.recentActions} onUndone={refresh} />` under the proposals when `home.recentActions.length > 0`. Tests: the button appears only with two or more releases and actions on; the flow posts the ids; a 402 shows the paid text.

- [ ] **Step 3: `RecentActions`**: a "Done recently" section: one line per action (`actionTitle`, seat, `actionOutcomeText` chip, when), an "Undo" button where `undoable`, which opens a small confirm dialog ("Re-assign the Business Standard licence to alex@example.com?" / "Unsuspend alex@example.com?", with "This is its own approval and is logged like any other change."), then `POST /actions/{id}/undo`, polls the returned proposal as the card does, shows the result and calls `onUndone`. A link "All actions" to `/activity?tab=actions`. Tests: lines render; undo posts and reports.

- [ ] **Step 4: `ActionsTab`** (in Activity, tab `actions`): a table of `GET /actions` pages (newest first): what (`actionTitle`), who (seat email), outcome chip with detail, approved by, when; a "Details" button opening a dialog with the two calls (`verb endpoint`, status, request and response pretty-printed from the raw JSON in `<pre>`), the approval (who, when) and the proposal's explanation link to `/activity?tab=proposals`; "Undo" where `undoable` (same component as `RecentActions` uses: extract `UndoButton.tsx` inside `RecentActions.tsx` or its own file). Empty state: "Nothing done yet. When you approve a proposal, what I did and what Google answered show up here." Error state with Retry, "Show older actions" paging, as the Emails tab. With `actionsEnabled` false (from `/settings`), the tab is hidden and `?tab=actions` reads as the emails tab. Tests mirror `Activity.test.tsx`'s Emails tests: lists, details dialog shows the verb and status, hidden with actions off, undo flow.

- [ ] **Step 5: `AgentSettings`**: a line under the routines: "Approved actions: on" / "Approved actions: not yet available in this deployment" from `actionsEnabled`, and when on: "Permission to suspend users: granted" / "Permission to suspend users: not yet. Google asks for it the first time you approve a suspension; you can also grant it now." with a link `/oauth2/grant?return=%2Fsettings`. On `?granted=1` in the address (Home or Settings), show a one-time `Alert` "Permission granted. Waiting approvals are running now." and remove the parameter; on `?grant_error=`, the matching text (`wrong_account`: "That was a different Google account. Grant the permission from the account that connected this domain."; `cancelled`: "Google's permission screen was closed. Nothing changed."; `failed`: "The permission could not be stored. Try again in a minute."). Put the parameter handling in a small hook `useGrantNotice()` in `lib/actions.ts` (or `hooks/`), used by `AgentPanel` and `AgentSettings`. Tests: both lines; the notice appears once per parameter.

- [ ] **Step 6: Run `npm test`, `npm run lint`, `npm run build`; the coverage gate must hold. Commit**

```bash
git add -A
git commit -m "Agent step 2 (frontend): approve all releases with the list it covers, done recently with undo, the Actions tab with Google's calls, the permission line in Settings

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

### Task 8: The copy: true with actions off and on

**Files:**
- Modify: `frontend/src/screens/Connect.tsx`, `frontend/src/screens/Security.tsx`, `frontend/src/lib/landing.ts`, `frontend/index.html` (three places and the FAQ JSON-LD), `frontend/src/screens/Connect.test.tsx`, `frontend/src/screens/Security.test.tsx`, `frontend/src/landing.test.tsx`
- Modify: `backend/src/main/resources/guides/unused-google-workspace-licenses.md` (the comparison row)
- Modify: `docs/legal/privacy-policy.md`, `docs/legal/terms-of-service.md`, `docs/legal/support.md`, `docs/legal/data-processing-agreement.md`, `docs/legal/README.md`; the backend tests that pin legal text (`backend/src/test/kotlin/com/licencereclaim/legal/`) follow

**Interfaces:** none new. `landing.test.tsx` keeps pinning `index.html` to `lib/landing.ts` word for word; `GuideTest` keeps the JSON-LD in step.

- [ ] **Step 1: The promise sentence** (Connect bullet, `index.html` bullet, Security `PROMISE`), one string in all three places:

> "The app changes nothing in your Workspace without your explicit approval of that specific change, and every change it makes is logged with Google's response. Until you approve something, it only reads."

- [ ] **Step 2: The verification notice** (Connect line 230 and `index.html` line 281): replace "The app only reads, and acts only on your approval once approved actions arrive: it makes no call that could change your Workspace." with "The app changes nothing without your explicit approval of that specific change; until you approve something, it only reads."

- [ ] **Step 3: The FAQ answer** (`landing.ts`, `index.html` text and JSON-LD): "Does WorkspaceRadar remove licences?" →

> "Only when you approve that specific release. The agent proposes; you approve one proposal or a listed set; each release is made after a fresh check that the licence is still assigned, and is logged with Google's response. You can undo a release for 14 days. Where approvals are not switched on, releasing a licence stays something you do in the Admin console."

- [ ] **Step 4: Tests.** `Connect.test.tsx` lines 100 to 107 and `Security.test.tsx` line 97 assert the new strings; `landing.test.tsx` passes once `index.html` and `landing.ts` agree. Run `npm test`.

- [ ] **Step 5: The guide's table row:** "| Changes to your domain | You make them | Only what you approve, one proposal at a time, each logged with Google's answer |". Run `GuideTest`.

- [ ] **Step 6: Legal pages** (facts only; the lawyer review in STATUS §2 covers them):
  - `privacy-policy.md` "About View and manage Google Workspace licenses": "Today the app only reads ... before then." → "The app changes a licence or a user only when an administrator approves that specific change in the app; each change is checked against Google first and recorded with Google's response, kept 365 days (see section 4). Our build process fails if any other part of our code makes a changing request to Google." Add to the scope table: `admin.directory.user` | "Suspend or unsuspend a user you approved suspending" | "Requested only when you first approve a suspension, from the account that connected the domain". Add to section 4's table: "Actions (`action_evidence`)": the change you approved, who approved it and when, the request and Google's response | 365 days.
  - `terms-of-service.md` §1: "**Today it only reads** ..." → "**It changes nothing without your approval.** A licence is released, or a user suspended or unsuspended, only when an administrator approves that specific proposal in the app; every change is logged with Google's response. You remain responsible for each approval and for its effect on your Google contract."
  - `support.md` lines 27 to 28: the same two sentences in the support voice.
  - `data-processing-agreement.md` line 155: "Read-only Google permissions for the directory and reports." → "Google permissions limited to the directory, reports and licensing; a directory write permission only where an administrator approves suspending users."
  - `docs/legal/README.md` line 57: note the 2026-10-31 change.
  - Run the backend `legal` tests; update their pinned sentences.

- [ ] **Step 7: Commit**

```bash
git add -A
git commit -m "Agent step 2: the read-only claims become the approval promise, true with actions off and on; legal pages state the write scope, the logging and the retention

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

### Task 9: Documentation, CLAUDE.md, deploy notes, and the rulings record

**Files:**
- Modify: `CLAUDE.md`, `docs/FEATURES.md`, `docs/STATUS.md`, `docs/DATA-INVENTORY.md`, `README.md`, `docs/OAUTH-VERIFICATION.md`, `docs/GOOGLE-SETUP.md`, `infra/lightsail/docker-compose.yml` (comment on `AGENT_ACTIONS_ENABLED`), `docs/progress.md`
- Create: `docs/decisions/2026-10-31-agent-step2-rulings.md`

- [ ] **Step 1: `CLAUDE.md`.** In the status block: "Agent step 1 built 2026-10-28 ...; steps 2–4 pending" → "Agent steps 1 and 2 built (2026-10-28, 2026-10-31), behind `AGENT_ENABLED` and `AGENT_ACTIONS_ENABLED`; steps 3–4 pending." Replace "**today no code makes a Google write.**" with "**the only Google writes live in `google/write/` (release, re-assign, set suspended), each run only for an approved proposal by `ActionExecutor`, recorded in `action_evidence`; `ArchitectureTest` allow-lists exactly those three.**" In §1 "What it does today": add step 2's sentence. In §8 Rule 8's note: step 2 shipped the writes behind their approvals. In §2's Agent row: mention the write package. Keep every other line.

- [ ] **Step 2: `docs/FEATURES.md`**: add "### 20. The agent, step 2 — approved actions, built, off" after feature 19, in feature 19's shape: Delivers (execution with the four checks, the evidence row, undo, approve all, the incremental scope, the Actions tab, done recently, the copy change), Deliberate limits (asynchronous with a 60 s sweep; 50 a day; no action on a stale scan; `UNKNOWN_OUTCOME` settled by the next scan; no rescan after an action; renewal countdown and statement bodies still step-2 polish; signed links step 3). Amend feature 19's "No execution yet" limit to point at 20.

- [ ] **Step 3: `docs/STATUS.md`**: §0 a bullet "Agent step 2: built 2026-10-31, ships dark (`AGENT_ACTIONS_ENABLED=false`)", with the migrations V28, V29. §1 item 6 gains the owner steps for actions: add `https://www.googleapis.com/auth/admin.directory.user` to the OAuth consent screen's scopes in the GCP console (`GOOGLE-SETUP.md`) and to the verification submission with its justification (`OAUTH-VERIFICATION.md`); re-record the demo video with the incremental consent step; then `AGENT_ACTIONS_ENABLED=true` (after `AGENT_ENABLED`); first live action on the owner's own domain against a test user. §4 follow-ups: the two routine bodies, auto-enable on upgrade, the briefing's "what I did" line, step 3. §3 "Never verified live": a real Google write.

- [ ] **Step 4: `docs/DATA-INVENTORY.md`**: V1–V29; the `action_evidence` row (what it holds: the seat id, SKU, product, the two calls verbatim including Google's response body, which names the user by email; who approved, their email; outcome) and its retention row (365 days, `RetentionScheduler.pruneOldActions`); the `agent_proposal` row gains `hold_reason`, `undo_of_action_id`; the scopes section gains the write scope and when it is requested.

- [ ] **Step 5: `README.md` "Deploying the agent"**: a step 7 "Approved actions (step 2)": the consent-screen scope first, then `AGENT_ACTIONS_ENABLED=true`; the runner's sweep interval `AGENT_ACTION_SWEEP_INTERVAL_MS`; what to check after the first live action (`action_evidence` row, the Activity tab). Update the Flyway sentence (V1 through V29). `infra/lightsail/docker-compose.yml`: the comment on `AGENT_ACTIONS_ENABLED` says step 2 is built and what turning it on requires.

- [ ] **Step 6: `docs/OAUTH-VERIFICATION.md`**: a justification paragraph for `admin.directory.user` ("Used only to set a user's `suspended` flag when the administrator approves a suspension proposal in the app; requested incrementally at that moment; every call is logged with the response; no other user field is written") and the demo script step. `docs/GOOGLE-SETUP.md`: the scope in the consent-screen list, marked "incremental; not requested at connect".

- [ ] **Step 7: `docs/decisions/2026-10-31-agent-step2-rulings.md`**: the ten planning decisions above plus every ruling made during execution, one line each, in the step 1 file's style.

- [ ] **Step 8: `docs/progress.md`**: a dated entry "2026-10-31: the agent, step 2 (built, off)" with what shipped, the counts (tests, migrations), and the owner's next steps.

- [ ] **Step 9: Full check:** `cd backend && ./gradlew check` and `cd frontend && npm run lint && npm test && npm run build`. Commit

```bash
git add -A
git commit -m "Agent step 2: docs, CLAUDE.md, deploy notes, the verification justification for the write scope, and the step 2 rulings

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

## Self-review notes (written with the spec open)

- **§4.1 catalogue:** RELEASE (Task 2/3), SUSPEND (Task 2/3/5), UNSUSPEND and REASSIGN as undos (Task 4), REVIEW unchanged. Covered.
- **§4.3 steps 1–4:** Task 3's `claim` (APPROVED and unexpired; scan ≤ 8 days and finding open; fresh read in `perform`; scope or hold). Rate 50/day: Task 3. Sequential, stop on first FAILED: `runPending`. No retry after the request may have left: Task 2's writer + `ActionRules.outcomeOf`. Covered.
- **§4.4 undo:** 14 days for releases, unsuspend any time while nothing later touched the seat; a failed undo is a FAILED row, never retried silently. Covered (Task 1 rules, Task 4 service, Task 7 UI).
- **§4.5 scopes:** Task 5 (incremental, `include_granted_scopes`, stored on `granted_scopes`, checked before the write in Task 3). `OAuthScopeTest` pins both sets (Task 1).
- **§4.6 build guard:** Task 1's three tests (allow-list, single caller, deny rule proven on a synthetic offender), Task 2 satisfies them. Every write captured verbatim: `action_evidence` (Task 1/3).
- **§4.7 rules / copy:** Task 8.
- **§5.2 Home:** approve with the plan effect before confirm (Task 6), approve all lists what it covers (Task 7), paid gate (Task 4/6).
- **§5.3 Activity (actions):** Task 7, with evidence and undo.
- **§8 data:** `action_evidence` and the two proposal columns (Task 1); 365-day retention (Task 3).
- **§10 testing:** MockWebServer contract tests for the three endpoints (Task 2); executor tests for stale scan, changed seat, ambiguous response never retried, missing scope → grant (Task 3); ArchitectureTest's deny rule proven still to fail (Task 1). Covered.
- **§11 step 2 row:** every item present; `AGENT_ACTIONS_ENABLED` gates all of it.
- **Type consistency:** `ActionOutcome`, `HoldReason`, `Transport`, `RecordedCall`, `GoogleCall.recorded()`, `ActionRecord` field order (Task 1's `ActionRulesTest.done(...)` constructor call matches `ActionRecord`'s parameter order: id, tenantId, proposalId, kind, subjectId, skuId, productId, precheck, write, outcome, reason, approvedBy, approvedAt, undoOfActionId, startedAt, finishedAt). `ApproveOutcome`/`ApprovalDto`/`grantUrl` consistent between Tasks 4, 5, 6.
- **Placeholders:** none intended; where a step says "mirror X", X is a file that exists in the repository at the stated path.
