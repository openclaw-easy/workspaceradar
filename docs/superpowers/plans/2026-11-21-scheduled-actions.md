# Scheduled approved actions (item 14) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:subagent-driven-development (or superpowers:executing-plans).
> Tasks are bullet specs, not code: write the tests named, make them pass, keep to the interfaces given.

**Spec:** [`docs/superpowers/specs/2026-11-21-scheduled-actions-design.md`](../specs/2026-11-21-scheduled-actions-design.md). It wins
on wording; this plan wins on names and order. **Rulings:** `docs/decisions/2026-11-21-scheduled-actions-rulings.md` (600 onwards);
add a ruling for every decision the build makes that the spec does not.

## Global Constraints

- No new OAuth scope, no consent-screen change, no new Google write. `ArchitectureTest` unchanged: three writes, and only
  `agent/ActionExecutor.kt` reaches the writer. Nothing before `due_at` calls Google (Rule 8).
- At the due time, the claim's existing checks run unchanged and in their order, with the four of spec §3.2 inserted. The
  fresh reads and the evidence row are unchanged except the schedule columns.
- Migration **V47** only, expand-only (`MigrationSafetyTest`). Renumber before merging if another branch lands a V47.
- No new feature flag: everything sits behind `AGENT_ACTIONS_ENABLED` (new endpoints 404 when off). Suspensions stay behind
  ruling 91.
- Times: `due_at` and `run_by` are instants computed once, from the `Clock` bean (never `Instant.now()`), in the tenant's zone
  at scheduling. Dates the API takes are `LocalDate`.
- Copy is the spec's, verbatim. The email names nobody unless names in email is on.
- Gates per task: `cd backend && ./gradlew check --no-daemon` (JaCoCo 80 %, needs Docker); frontend tasks also
  `cd frontend && npm run build && npm run lint && npx vitest run --coverage` (80 %). Before any deploy:
  `scripts/e2e-server.sh` and `docs/E2E.md` step 14 (owner's rule), then spec §10.3.
- Commits: explicit paths only; doc-only commits carry `[skip ci]`; every message ends
  `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Never the owner's phone number or address, anywhere.

## Review Focus

1. Nothing scheduled is ever claimed before `due_at` or after `run_by`; `pendingApprovals` and `tenantsWithPendingApprovals` agree.
2. A scheduled row ends only through the executor (run, skip or expiry), never by `skipWhoseFindingResolved`/`skipProposedOnSeats`.
3. `NOT_PAID` applies to every approval but an undo; undo is never paid-gated (ruling 16).
4. Reschedule, withdraw and claim race safely under the tenant lock; a `RUNNING` or unknown row is never rescheduled.
5. The evidence row carries the schedule for a scheduled run and none for Run now; the CSV and Actions tab agree.

---

## Batch A: backend core (Tasks 1–3)

### Task 1: V47, the model, the repositories

**Files:** `db/migration/V47__scheduled_actions.sql`, `agent/AgentModel.kt` (`Proposal`, `Schedule`), `agent/ActionModel.kt`
(`HoldReason`, `ActionRecord`), `persistence/ProposalRepository.kt`, `persistence/ActionRepository.kt`.

- Interfaces: spec §7 SQL verbatim; `HoldReason += NOT_PAID, PLAN_CHANGED, SCHEDULE_MISSED`; `Proposal.schedule: Schedule?`;
  `ActionRecord.scheduled: ActionSchedule?` (`scheduledFor`, `zone`, `dueAt`, `scheduledAt`);
  `ProposalRepository.approveScheduled(tenantId, id, by, via, now, s: Schedule, expiresAt): Boolean` (PROPOSED → APPROVED with
  the schedule, one statement), `reschedule(tenantId, id, s: Schedule?, expiresAt, now): Boolean` (only `EXPIRABLE_APPROVED`
  rows with `scheduled_for` set; clears the three new holds), `scheduledWaiting(tenantId): List<Proposal>`,
  `countScheduled(tenantId, on: LocalDate?): Int`, `holdPlanChanged(tenantId, plan, renewal): Int`.
- Behaviour: `pendingApprovals`/`tenantsWithPendingApprovals` add `(due_at is null or due_at <= ?)` and exclude
  `SCHEDULE_MISSED`, `PLAN_CHANGED`; order `coalesce(due_at, decided_at), decided_at, id`. `skipWhoseFindingResolved` and
  `skipProposedOnSeats` add `scheduled_for is null`. `returnApprovalsOfReplacedAdmin` nulls the seven columns and sets
  `expires_at = now + 14 days`. `ActionRepository.claim` copies the schedule.
- Tests: `ProposalRepositoryTest` (not-due row invisible to both queries; due row visible; held-missed invisible; order;
  the two skips leave a scheduled row; returned row loses its schedule); `MigrationSafetyTest` passes; a V47 check test
  (a half-written schedule and `run_by <= due_at` are refused).

### Task 2: `ScheduleRules` and the decision service

**Files:** new `agent/ScheduleRules.kt` (pure), `agent/ProposalDecisionService.kt`.

- Interfaces: `ScheduleRules.window(tenant, today): ScheduleWindow(earliest, latest, latestReason)`;
  `beforeRenewal(tenant, today, realisable): LocalDate?`; `schedule(date, tenant, now): Schedule` (06:00 in the tenant's
  zone, `run_by` per §1.4); `expiresAt(s) = runBy + 14 days`; `MAX_PER_DATE = 50`, `MAX_WAITING = 200`, `DUE_TIME = 06:00`,
  `RUN_WINDOW = 72h`; `planChanged(s, tenant): Boolean` (§3.2 step 7). `approve(tenant, id, by, channel, scheduledFor:
  LocalDate? = null)`, `approveAll(tenant, ids, by, channel, scheduledFor: LocalDate? = null)`, new
  `reschedule(tenant, id, scheduledFor: LocalDate?, by): ApproveOutcome`. New refusals `DATE_OUT_OF_RANGE`,
  `SCHEDULE_FULL`, `NOT_SCHEDULABLE`, `NOT_SCHEDULED`.
- Behaviour: spec §1.3, §4.1, §6. Approve with a date does not call `runner.runSoon`; Run now does. Gate order as
  `approve` today, then the date checks; `SIGN_IN_AGAIN` inside the lock.
- Tests: `ScheduleRulesTest` (every row of spec §10.1's first bullet, including the every-zone 06:00 sweep);
  `ProposalDecisionServiceTest` (spec §10.1's second bullet).

### Task 3: the executor, the scan hook, the plan hold

**Files:** `agent/ActionExecutor.kt`, `agent/AgentScanHook.kt`, `agent/OpenProposalFigures.kt`.

- Interfaces: `ActionExecutor.skipReason(tenant, p, job, ctx, now): String?` (step 6, extracted, used by `claim`);
  `preflightScheduled(tenant, job, now): Int` (caller holds the lock; no writer call); `ActionExecutor` takes `Entitlement`.
- Behaviour: spec §3.2 order exactly (missed → stale → skips → plan → paid → rate → scope); §3.3 preflight called by the hook
  after `skipProposedOnSeats`; §3.4 `figuresChanged` calls `holdPlanChanged`.
- Tests: `ActionExecutorTest` (spec §10.1's third bullet, with a `MutableClock`); `AgentScanHookTest` (spec §10.1's fourth
  bullet); `ArchitectureTest` unchanged and green.

## Batch B: API, page, briefing (Tasks 4–5)

### Task 4: endpoints, DTOs, the confirm page, the CSVs

**Files:** `api/AgentController.kt`, `api/dto/AgentDto.kt`, `api/dto/ActionDto.kt`, `api/AgentLinkController.kt` /
`AgentPages.kt`, `api/ActionExportController.kt`, `api/RenewalPlanController.kt`, `adminlog/LeaverChecklistService.kt`
(the suspension date for `suspendedOn`).

- Interfaces: spec §8 table verbatim (`ScheduleDto`, `ScheduleOptionsDto`, `PUT /proposals/{id}/schedule`,
  `GET /schedule-options`, the two request fields, `ProposalDto.schedule`, `suspendedOn`, the four `ActionDto` fields);
  `scheduled_for` last column in both CSVs.
- Behaviour: 400 / 402 / 404 / 409 as spec §8; the confirm page's "Already approved for {date}" and the batch refusal (§5.7).
- Tests: `AgentApiTest` (approve with a date, out of range, full, reschedule, Run now, options for each plan),
  `AgentApiOffTest` (new endpoints 404), `AgentLinkTest`, `ActionExportControllerTest` (the column, empty when
  unscheduled), `ExportTest` or the renewal plan test (the column).

### Task 5: the briefing's `SCHEDULED` part

**Files:** `agent/BriefingFacts.kt`, `BriefingTemplate.kt`, `BriefingService.kt` / the facts builder, `SampleBriefing.kt`.

- Interfaces: `BriefingPart.SCHEDULED` between `DONE` and `CHANGES`; `data class BriefingScheduled(val dueThisWeek: Int = 0,
  val firstDue: LocalDate? = null, val held: Int = 0, val lines: List<String> = emptyList())` with `empty`;
  `BriefingTemplate.scheduledLead(s)`.
- Behaviour: spec §5.6 verbatim; not in `MODEL_PARTS`; `stable()` drops it; counts against the quiet week; empty in the sample.
- Tests: `BriefingTemplateTest`, `BriefingPrivacyTest` (no address with names off), `BriefingFactsBuilderTest`.

## Batch C: frontend (Task 6)

### Task 6: dialog, card, Home, Activity, renewal plan

**Files:** `api/types.ts`, `api/client.ts`, `screens/ApproveDialog.tsx`, `ApproveAllDialog.tsx`, `ProposalCard.tsx`,
`Home.tsx`, `RecentActions.tsx`, `ActionsTab.tsx`, `RenewalPlan.tsx`, `lib/actions.ts`, `lib/action-titles.fixture.json`
(CSV columns), `format/date.ts`.

- Interfaces: `ScheduleDto`, `ScheduleOptionsDto`; `approve(id, scheduledFor?)`, `approveAll(ids, scheduledFor?)`,
  `reschedule(id, scheduledFor | null)`, `scheduleOptions()`; a `WhenChoice` component shared by both dialogs and Change date.
- Behaviour: spec §5.1–5.5 copy verbatim; options read once per dialog; a failed options read leaves only Now; ruling 70's
  unknown-outcome reading for reschedule (read the proposal back).
- Tests: spec §10.1's frontend bullet; coverage 80 %.

## Batch D: e2e and documents (Task 7)

### Task 7: harness step, register, inventory

**Files:** `docs/E2E.md` (step 14), `docs/FEATURES.md` (feature 20 gains "Scheduled approvals"; feature 3 a line),
`docs/STATUS.md`, `docs/DATA-INVENTORY.md` (spec §9), `docs/superpowers/specs/2026-10-28-workspace-agent-design.md` §4.3 (one
amendment line), the support page, `llms.txt`, the landing FAQ (spec §9's sentence), `SitemapController.HOME_UPDATED` if the
home page changed.

- Behaviour: walk spec §10.2 on `scripts/e2e-server.sh`; add a stub row only if the fixture cannot reach a step; record
  what stayed stubbed (`NOT_PAID`, the per-date cap).
- Gate: the walk passes; `landing.test.tsx` still matches; `[skip ci]` on the doc-only commit.
