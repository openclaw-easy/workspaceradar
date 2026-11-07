# Agent step 3a: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ship part 3a of agent step 3: the weekly briefing switches on at upgrade, reports what Radar did, and keeps a quiet week to one line; proposals can be approved from the email through a signed confirm page (single and batch); Home shows "your domain as I see it" with three closed questions; the agent docs are put right.

**Architecture:** Pure engines in `agent/` gain the new facts (`BriefingDone`, `quiet`) and wording; the composer feeds them from the action and message tables. A new server-rendered `AgentLinkController` (modelled on `AgentUnsubscribeController`) serves the signed confirm page: GET reads, a same-origin form POST decides through the existing `ProposalDecisionService` gates. The profile card is one new read endpoint plus a React card that writes through endpoints that already exist. No model, no new scope, no new AWS resource.

**Tech Stack:** Kotlin 2.4 / Spring Boot 3.3 / Postgres 16 / Flyway / JUnit 5 + Testcontainers + MockMvc; React 19 / TypeScript / MUI v9 / Vitest + Testing Library.

**Spec:** `docs/superpowers/specs/2026-11-07-agent-step3-design.md` (§1, §2, §3, §7, §8 "3a", §9). Background: `docs/superpowers/specs/2026-10-28-workspace-agent-design.md` §2.4, §3.1, §3.3, §3.4, §3.7; rulings in `docs/decisions/2026-10-28-agent-step1-rulings.md` and `docs/decisions/2026-10-31-agent-step2-rulings.md`.

## Global Constraints

- Code computes every figure and decides every outcome; no model is called anywhere in this plan (spec "No model is used anywhere in step 3").
- Rule 8: nothing reaches Google except through `ProposalDecisionService.approve` / `approveAll` → `ActionRunner` → `ActionExecutor`, with every existing gate (paid, actions on, still `PROPOSED`, not expired, `replaced(tenant, by)`). The link page adds gates; it never removes one.
- A GET never changes state. Mail scanners follow links.
- Signed links and seat addresses in email exist only while the tenant's `names_in_email` is on (agent spec §3.7), and are checked again on use, not only at send.
- `BriefingFacts` holds counts, figures, kinds and dates only: no email, Google id, org unit or seat id (`BriefingPrivacyTest` must keep passing unchanged).
- Facts frozen in `agent_message.facts` before this release must still deserialize: every new `BriefingFacts` field has a default.
- Money is `bigint` minor units with a currency; no `Double`/`Float`/`BigDecimal` near money (`ArchitectureTest`).
- Pure engines: no `org.springframework`, no `.now(`, no `Clock` (`ArchitectureTest`).
- Migrations expand-only, one file `V38__agent_step3a.sql` (`MigrationSafetyTest`).
- Rule 4: no email asked for; auto-enable only on a real paid subscription, never with billing off, never after an explicit off.
- User-visible strings: a real em dash (—) where a dash is meant, never `--`; British spelling ("licence" as noun).
- Both coverage gates stay at 80% (JaCoCo LINE; Vitest).
- `AGENT_ENABLED=false` keeps the app exactly as today: the link page answers 404, no auto-enable, the profile endpoint 404s, Home shows the dashboard.
- Commit after every task; message says what shipped; end with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Run backend tests with `cd backend && ./gradlew test --tests '<pattern>'`; the full gate is `./gradlew check`. Frontend: `cd frontend && npx vitest run <file>`; full gate `npm run test:coverage` and `npm run typecheck` and `npm run lint`.

## Review Focus

1. **Names switched off after the email went out.** A confirm link opened (GET or POST) after the admin turned names in email off must show no seat address and decide nothing; it sends them to the app. Pinned in Task 7 (`a link stops working when names are switched off`).
2. **The batch link after some seats were decided one by one.** Only the still-open proposals run; each other one is listed as refused with its reason, and nothing is approved twice. Pinned in Task 7 (`the batch runs only what is still open`).
3. **A link sent to an earlier admin.** When another admin has connected since, the recipient is no longer the connected admin: refused with the "no longer the connected admin" page, nothing stored. Pinned in Task 7 (`a link to a replaced admin decides nothing`).
4. **Auto-enable firing where it must not.** Billing off (`Entitlement.EVERYONE`), a complimentary tenant, or a tenant whose admin switched the weekly off before: no row is created or changed. Pinned in Task 2 (three tests).
5. **A briefing called quiet when it is not.** The first weekly after the sample, a week with a new proposal, a week with renewal 30 days away, or a week where Radar released a licence must not be quiet; a quiet briefing on a partial scan still carries the coverage note. Pinned in Task 4.

---

## File structure

**Backend, new:**

| File | Responsibility |
|---|---|
| `backend/src/main/resources/db/migration/V38__agent_step3a.sql` | the four columns of spec §8 "3a" |
| `backend/src/main/kotlin/com/licencereclaim/agent/BriefingDone.kt` | pure: `BriefingDone` facts and `BriefingDoneBuilder.build(actions, since, zone, now)` |
| `backend/src/main/kotlin/com/licencereclaim/agent/WeeklyOnUpgrade.kt` | Spring: switches the weekly briefing on once, at the first paid subscription |
| `backend/src/main/kotlin/com/licencereclaim/api/AgentLinkController.kt` | the signed confirm page: GET reads, POST decides |
| `backend/src/main/kotlin/com/licencereclaim/agent/DomainProfile.kt` | Spring: the facts for "your domain as I see it" |

**Backend, modified:** `AgentTokens.kt` (link tokens), `BriefingFacts.kt` (new fields, quiet, CHANGES subtraction), `BriefingTemplate.kt` (DONE lead, quiet form, numbered lines, confirm/batch links, names hint), `BriefingComposer.kt` (inputs, ids, links), `ProposalDecisionService.kt` (channel parameter), `RoutineSwitch.kt` (`enableOnUpgrade`), `AgentRoutineRepository.kt`, `AgentMessageRepository.kt`, `TenantRepository.kt`, `BillingHooks.kt` + `BillingService.kt` (`paidBySubscription`), `BillingController.kt` and `AgentController.kt` (hooks, profile endpoints, routine DTO fields), `mail/MailSender.kt` (SES Message-ID helper), `api/dto/*` for new DTOs.

**Frontend, new:** `frontend/src/screens/ProfileCard.tsx` (+ test), `frontend/src/screens/UpgradeNotice.tsx` (+ test).
**Frontend, modified:** `api/types.ts`, `screens/Home.tsx`, `screens/Dashboard.tsx` (a slot under the number), `App.tsx` (Home gets `onSessionChange`, `onRepriced`), `test/agent.ts` (DTO factories), `screens/ProposalCard.tsx` (decline dialog copy).

**Docs, modified (Task 10):** the agent spec, `docs/STATUS.md`, `docs/FEATURES.md` (if it lists routines), `CLAUDE.md` §1, plus a new `docs/decisions/2026-11-07-agent-step3a-rulings.md`.

---

## Batch 1: the briefing turns up and closes the loop

### Task 1: Migration and repository plumbing

**Files:**
- Create: `backend/src/main/resources/db/migration/V38__agent_step3a.sql`
- Modify: `backend/src/main/kotlin/com/licencereclaim/persistence/AgentRoutineRepository.kt`, `AgentMessageRepository.kt`, `TenantRepository.kt`, `backend/src/main/kotlin/com/licencereclaim/mail/MailSender.kt`, `backend/src/main/kotlin/com/licencereclaim/agent/AgentMessageSender.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/persistence/AgentStep3aRepositoryTest.kt` (new; extend `AgentTestBase`)

**Interfaces:**
- Produces:
  - `enum class RoutineVia { APP, UPGRADE }` in `agent/AgentModel.kt`; `Routine.via: RoutineVia` (default `APP`).
  - `AgentRoutineRepository.enableIfAbsent(tenantId: UUID, kind: RoutineKind, recipient: String, by: String?, at: Instant, via: RoutineVia): Boolean` — inserts an enabled row only when none exists (`on conflict do nothing`); true when it inserted.
  - `AgentMessageRepository.enqueue(..., id: UUID = UUID.randomUUID(), batchProposalIds: List<UUID> = emptyList())` — the caller may fix the id before rendering.
  - `QueuedMessage.batchProposalIds: List<UUID> = emptyList()`, `QueuedMessage.sentMessageId: String? = null`.
  - `AgentMessageRepository.markSent(id, providerMessageId)` also stores `sent_message_id = SesMessageIds.header(providerMessageId)` when non-null.
  - `AgentMessageRepository.lastBriefingSentAt(tenantId: UUID): Instant?` — max `sent_at` over `WEEKLY_BRIEFING` rows with `sample = false` and `period_key not like 'paused|%'`.
  - `AgentMessageRepository.findById(id: UUID): QueuedMessage?` — by id alone (the link page knows the tenant only from the token; it compares).
  - `object SesMessageIds { fun header(providerId: String): String = "<$providerId@eu-west-1.amazonses.com>" }` in `mail/`.
  - `Tenant.profileAnsweredAt: Instant?`; `TenantRepository.markProfileAnswered(tenantId: UUID, at: Instant)`.

- [ ] **Step 1: Write the migration**

```sql
-- Agent step 3a (spec docs/superpowers/specs/2026-11-07-agent-step3-design.md §8). Expand-only.
-- How a routine came on: by the admin in the app, or with the first paid subscription (§1.1).
alter table agent_routine add column set_via text not null default 'APP'
    check (set_via in ('APP', 'UPGRADE'));
-- The release proposals one "approve all" link in this message covers, frozen at queue time (§2.1).
alter table agent_message add column batch_proposal_ids uuid[] not null default '{}';
-- The Message-ID the recipient actually sees: SES replaces ours (§2.4).
alter table agent_message add column sent_message_id text;
-- When the admin answered or dismissed "your domain as I see it" (§3).
alter table tenant add column profile_answered_at timestamptz;
```

- [ ] **Step 2: Write failing repository tests** in `AgentStep3aRepositoryTest`:
  - `enableIfAbsent inserts once and never touches an existing row` — call twice: first returns true with `via = UPGRADE`, `enabled = true`; second returns false. Then for another tenant `set(..., enabled = false, ...)` first, `enableIfAbsent` returns false and the row stays disabled.
  - `set keeps APP as the via` — a plain `set` row reads back `via = APP`.
  - `enqueue with a fixed id and a batch` — `enqueue(id = fixed, batchProposalIds = listOf(a, b))` returns `fixed`; `find` reads both ids back in order.
  - `markSent stores the SES message id` — after `markSent(id, "0102abc")`, `sentMessageId == "<0102abc@eu-west-1.amazonses.com>"`; `markSent(id2, null)` leaves it null.
  - `lastBriefingSentAt ignores the sample, the paused notice and other routines` — four sent rows (sample weekly, `paused|x` weekly, CHANGES, a real weekly at T); returns T.
  - `markProfileAnswered` round-trips through `tenants.find`.

- [ ] **Step 3: Run them, expect failures** — `cd backend && ./gradlew test --tests 'com.licencereclaim.persistence.AgentStep3aRepositoryTest'` → compilation errors / FAIL.

- [ ] **Step 4: Implement.** Map the new columns in each repository's `map` (`rs.getArray("batch_proposal_ids")` like `proposal_ids`; `set_via` → `RoutineVia.valueOf`). In `enableIfAbsent`:

```kotlin
fun enableIfAbsent(tenantId: UUID, kind: RoutineKind, recipient: String, by: String?, at: Instant, via: RoutineVia): Boolean =
    jdbc.sql(
        """insert into agent_routine (tenant_id, kind, enabled, recipient, enabled_at, enabled_by, set_via)
           values (?, ?, true, ?, ?, ?, ?)
           on conflict (tenant_id, kind) do nothing""",
    ).params(tenantId, kind.name, recipient, Timestamp.from(at), by, via.name).update() > 0
```

`set(...)` keeps its signature; an upsert from the app writes `set_via = 'APP'` only on insert (do not overwrite an `UPGRADE` row's via on a later toggle; the notice keys on it). Add every new column to the explicit column list in `page(...)`'s select (it lists columns by name).

- [ ] **Step 5: Run the tests** (same command) → PASS. Then `./gradlew test --tests 'com.licencereclaim.agent.*' --tests 'com.licencereclaim.persistence.*'` → PASS (nothing else broke).

- [ ] **Step 6: Commit** — `git commit -m "Store how a routine came on, a message's batch and its SES Message-ID, and when the profile was answered"`.

---

### Task 2: The weekly briefing comes on with the first paid subscription

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/agent/WeeklyOnUpgrade.kt`
- Modify: `billing/BillingHooks.kt`, `billing/BillingService.kt`, `api/BillingController.kt`, `api/AgentController.kt` (home + routine DTO), `api/dto/` (RoutineDto), `agent/RoutineSwitch.kt`, `agent/BriefingFacts.kt`, `agent/BriefingTemplate.kt`, `agent/BriefingComposer.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/agent/WeeklyOnUpgradeTest.kt` (new, `AgentTestBase`), `BriefingEmailTest.kt` (extend)

**Interfaces:**
- Consumes: Task 1's `enableIfAbsent`, `RoutineVia`, `lastBriefingSentAt`.
- Produces:
  - `Entitlement.paidBySubscription(tenant: Tenant): Boolean` — a default member returning `false`; `BillingService` overrides: `status.active && status.paid && !status.complimentary && account?.subscription is live` (reuse `EntitlementRules.PAID_STATUSES` on the stored subscription).
  - `RoutineSwitch.enableOnUpgrade(tenant: Tenant, sessionEmail: String?): Boolean`.
  - `WeeklyOnUpgrade.maybeEnable(tenant: Tenant, sessionEmail: String?): Boolean` — no-op unless `props.enabled` and `entitlement.paidBySubscription(tenant)`.
  - `RoutineDto.enabledVia: String` (`"APP"`/`"UPGRADE"`), `RoutineDto.enabledAt: Instant?`.
  - `BriefingFacts.cameOnWithSubscription: Boolean = false` (excluded from `stable()`).

- [ ] **Step 1: Write failing tests** in `WeeklyOnUpgradeTest` (use a test `Entitlement` bean or the billing test support already used by billing tests; read `backend/src/test/kotlin/com/licencereclaim/billing/` for how a paid subscription is staged, and reuse it):
  - `the first paid subscription switches the weekly on for the admin who paid` — paid by subscription, no row → `maybeEnable(t, "Admin@X.test")` true; row enabled, recipient `admin@x.test`, via `UPGRADE`.
  - `an explicit off wins` — row exists disabled → false, still disabled.
  - `billing off switches nothing on` — `Entitlement.EVERYONE` (paid for everyone) → false, no row.
  - `a complimentary tenant is not switched on` — complimentary → false.
  - `the checkout sync switches it on` — MockMvc `POST /api/v1/billing/checkout/{id}/sync` with a session whose admin email is set and a gateway double that reports a paid session → weekly row exists via UPGRADE.
  - `Home catches a lost return` — paid by subscription, no row, `GET /api/v1/agent/home` as the connected admin → row exists; the response's weekly `RoutineDto.enabledVia == "UPGRADE"`.
  - `with the agent off nothing happens` — in `AgentScanHookOffTest`'s configuration style (agent disabled), the sync leaves `agent_routine` empty.
- In `BriefingEmailTest`: `the first briefing after upgrade says why it came` — facts with `cameOnWithSubscription = true` render the why line `"You're getting this because the weekly briefing came on with your subscription for example.com."`; false keeps today's line.

- [ ] **Step 2: Run, expect FAIL** — `./gradlew test --tests 'com.licencereclaim.agent.WeeklyOnUpgradeTest' --tests 'com.licencereclaim.agent.BriefingEmailTest'`.

- [ ] **Step 3: Implement.**

`RoutineSwitch.enableOnUpgrade`:

```kotlin
/** Spec 2026-11-07 §1.1: on once, at the first paid subscription; never over an existing row (an explicit off wins). */
fun enableOnUpgrade(tenant: Tenant, sessionEmail: String?): Boolean {
    val recipient = sessionEmail?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
    val now = clock.instant()
    if (unavailableReason(tenant, RoutineKind.WEEKLY_BRIEFING, now) != null) return false
    if (!routines.enableIfAbsent(tenant.id, RoutineKind.WEEKLY_BRIEFING, recipient, recipient, now, RoutineVia.UPGRADE)) return false
    val stored = routines.find(tenant.id, RoutineKind.WEEKLY_BRIEFING)
    RoutineClock.periodToSkipOnEnable(RoutineKind.WEEKLY_BRIEFING, LocalDateTime.ofInstant(now, tenant.timeZone), stored?.lastPeriod, tenant.renewalDate)
        ?.let { routines.skipPeriod(tenant.id, RoutineKind.WEEKLY_BRIEFING, it) }
    return true
}
```

`WeeklyOnUpgrade`:

```kotlin
@Component
class WeeklyOnUpgrade(private val props: AgentProperties, private val entitlement: Entitlement, private val routines: RoutineSwitch) {
    private val log = LoggerFactory.getLogger(WeeklyOnUpgrade::class.java)

    /** Never throws: a failure here must not fail the checkout sync or Home. */
    fun maybeEnable(tenant: Tenant, sessionEmail: String?): Boolean = runCatching {
        props.enabled && entitlement.paidBySubscription(tenant) && routines.enableOnUpgrade(tenant, sessionEmail)
    }.onFailure { log.warn("tenant {}: weekly briefing not switched on at upgrade", tenant.id, it) }.getOrDefault(false)
}
```

`BillingController.syncCheckout`: after `billing.syncCheckout(...)` returns true, call `weeklyOnUpgrade.maybeEnable(tenant, http.adminEmail())`. `AgentController.home`: call it first thing after resolving the tenant, with `http.adminEmail()` (the signed-in admin; never the stored credential's email). `RoutineDto` gains `enabledVia` and `enabledAt` from `Routine.via` / `enabledAt` (`RoutineStatus` carries them through).

`BriefingComposer.compose`: for `routine == WEEKLY_BRIEFING && !sample`, set `cameOnWithSubscription = routineRow?.via == RoutineVia.UPGRADE && messages.lastBriefingSentAt(tenant.id) == null` on the facts (via `BriefingInputs.cameOnWithSubscription`, copied by the builder). `BriefingEmail.render`'s why line uses it.

- [ ] **Step 4: Run tests** → PASS; then `./gradlew test --tests 'com.licencereclaim.billing.*' --tests 'com.licencereclaim.api.*' --tests 'com.licencereclaim.agent.*'` → PASS.

- [ ] **Step 5: Commit** — `"Switch the weekly briefing on with the first paid subscription, once, never over an explicit off"`.

---

### Task 3: "What I did": the DONE part

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/agent/BriefingDone.kt`
- Modify: `agent/BriefingFacts.kt`, `agent/BriefingTemplate.kt`, `agent/BriefingComposer.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/agent/BriefingDoneTest.kt` (new, pure), `BriefingTemplateTest.kt`, `BriefingFactsBuilderTest.kt`, `BriefingPrivacyTest.kt` (must pass unchanged), `RoutineFlowTest.kt` (one integration case)

**Interfaces:**
- Consumes: `ActionRecord`, `ActionOutcome`, `ActionRules.UNDO_WINDOW`, `ActionRepository.recent(tenantId, since, limit)`, Task 1's `lastBriefingSentAt`.
- Produces:
  - `data class BriefingDone(val released: BriefingAmount, val undone: Int, val notThrough: Int, val undoUntil: LocalDate?, val since: LocalDate?) { val empty: Boolean; companion object { val NONE } }`
  - `object BriefingDoneBuilder { fun build(actions: List<ActionRecord>, since: Instant, zone: ZoneId, now: Instant, priceOf: (ActionRecord) -> Long?): BriefingDone }` plus `fun releasedSeatSkus(actions: List<ActionRecord>): Set<Pair<UUID, String>>`.
  - `BriefingPart.DONE` between `NUMBER` and `CHANGES`; `BriefingFacts.done: BriefingDone = BriefingDone.NONE`.
  - `BriefingInputs.actionsSince: List<ActionRecord> = emptyList()`, `BriefingInputs.actionsWindowStart: Instant? = null`.

- [ ] **Step 1: Write the pure tests** in `BriefingDoneTest`:

```kotlin
class BriefingDoneTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val now = Instant.parse("2026-11-09T06:00:00Z")
    private val since = Instant.parse("2026-11-02T06:00:00Z")

    private fun action(kind: ProposalKind, outcome: ActionOutcome, finished: Instant?, undoOf: UUID? = null, sku: String? = "1010020027") =
        ActionRecord(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), kind, UUID.randomUUID(), sku, "Google-Apps", null, null,
            outcome, null, "admin@x.test", finished, undoOf, finished ?: now, finished)

    @Test fun `releases done in the window are counted and priced`() {
        val a = action(ProposalKind.RELEASE_LICENCE, ActionOutcome.DONE, Instant.parse("2026-11-03T10:00:00Z"))
        val b = action(ProposalKind.RELEASE_LICENCE, ActionOutcome.DONE, Instant.parse("2026-11-05T10:00:00Z"))
        val d = BriefingDoneBuilder.build(listOf(a, b), since, zone, now) { 1440L }
        assertThat(d.released).isEqualTo(BriefingAmount(2, 2880L, 0, false))
        assertThat(d.undoUntil).isEqualTo(LocalDate.of(2026, 11, 17)) // earliest: 3 Nov + 14 days
    }
    @Test fun `an undone release is not counted as released, the undo is`() { /* release DONE + REASSIGN undo DONE with undoOf = release.id → released.count 0, undone 1 */ }
    @Test fun `failed, unknown and skipped are one not-through count`() { /* FAILED, UNKNOWN_OUTCOME, SKIPPED_CHANGED → notThrough 3, released empty */ }
    @Test fun `running and out-of-window actions are ignored`() { /* RUNNING; finished before since → empty */ }
    @Test fun `an unpriced release is counted, not summed`() { /* priceOf returns null → BriefingAmount(1, null, 1, false) */ }
    @Test fun `no undo date once every window has closed`() { /* finished 20 days before now → undoUntil null */ }
}
```

(Write the bodies of the commented tests in full; each is three lines like the first.)

In `BriefingFactsBuilderTest`: `a seat Radar released is not also counted as released outside Radar` — a `latestChange` whose `released` holds seats S1 and S2, and `actionsSince` holding a DONE release of (S1, sku) → `changes.released.count == 1`.
In `BriefingTemplateTest`: the DONE lead for (2 released, 2880 EUR, undo until 17 Nov, 1 not through) reads exactly:
`"Since 2 November, I released 2 licences you approved (28.80 EUR a month). You can undo each in the app until 17 November. 1 approved change did not go through; Activity says why."`; and `DONE is never a model part` (`BriefingPart.DONE !in BriefingTemplate.MODEL_PARTS`).
In `BriefingFactsBuilderTest`: `old frozen facts still parse` — deserialize a JSON string of `BriefingFacts` captured from today's `master` (write it into the test from `mapper.writeValueAsString` of a fixture before your change, then remove the `done`/`quiet` keys by hand) with the repository's `ObjectMapper` → no exception, `done == BriefingDone.NONE`.
In `RoutineFlowTest`: `the weekly briefing reports the release Radar made` — stage a DONE release action after a sent weekly briefing, run the sweep for the next Monday, the queued text contains `"I released 1 licence you approved"` (after "Since …,").

- [ ] **Step 2: Run, expect FAIL** — `./gradlew test --tests 'com.licencereclaim.agent.BriefingDoneTest' --tests 'com.licencereclaim.agent.BriefingTemplateTest' --tests 'com.licencereclaim.agent.BriefingFactsBuilderTest'`.

- [ ] **Step 3: Implement `BriefingDone.kt`:**

```kotlin
package com.licencereclaim.agent

/** What Radar did since the last weekly briefing (spec 2026-11-07 §1.2). Counts, figures and dates only. */
data class BriefingDone(
    val released: BriefingAmount,
    val undone: Int,
    val notThrough: Int,
    /** The earliest day an undo of a counted release is still open until; null when none is. */
    val undoUntil: LocalDate?,
    /** The day the window starts, for "Since 2 November". */
    val since: LocalDate?,
) {
    val empty: Boolean get() = released.empty && undone == 0 && notThrough == 0
    companion object { val NONE = BriefingDone(BriefingAmount.NONE, 0, 0, null, null) }
}

/** Pure. */
object BriefingDoneBuilder {
    private val NOT_THROUGH = setOf(ActionOutcome.FAILED, ActionOutcome.UNKNOWN_OUTCOME, ActionOutcome.SKIPPED_CHANGED)

    fun build(actions: List<ActionRecord>, since: Instant, zone: ZoneId, now: Instant, priceOf: (ActionRecord) -> Long?): BriefingDone {
        val window = actions.filter { it.finishedAt != null && !it.finishedAt.isBefore(since) && !it.finishedAt.isAfter(now) }
        val undoneIds = window.filter { it.outcome == ActionOutcome.DONE && it.undoOfActionId != null }.mapNotNull { it.undoOfActionId }.toSet()
        val releases = window.filter { it.kind == ProposalKind.RELEASE_LICENCE && it.undoOfActionId == null && it.outcome == ActionOutcome.DONE && it.id !in undoneIds }
        val prices = releases.map(priceOf)
        val undoUntil = releases.mapNotNull { it.finishedAt?.plus(ActionRules.UNDO_WINDOW) }.filter { it.isAfter(now) }.minOrNull()
        return BriefingDone(
            released = BriefingAmount(releases.size, prices.filterNotNull().takeIf { it.isNotEmpty() }?.sum(), prices.count { it == null }, false),
            undone = window.count { it.undoOfActionId != null && it.outcome == ActionOutcome.DONE },
            notThrough = window.count { it.outcome in NOT_THROUGH },
            undoUntil = undoUntil?.atZone(zone)?.toLocalDate(),
            since = since.atZone(zone).toLocalDate(),
        )
    }

    /** (seat, SKU) pairs Radar released in the window: the CHANGES part does not count them again. */
    fun releasedSeatSkus(actions: List<ActionRecord>): Set<Pair<UUID, String>> =
        actions.filter { it.kind == ProposalKind.RELEASE_LICENCE && it.undoOfActionId == null && it.outcome == ActionOutcome.DONE }
            .mapNotNull { a -> a.subjectId?.let { s -> a.skuId?.let { s to it } } }.toSet()
}
```

Builder: `done = i.actionsWindowStart?.let { BriefingDoneBuilder.build(i.actionsSince, it, i.zone, i.now, priceOf) } ?: BriefingDone.NONE` where `priceOf` takes the action's proposal figure (`i.proposalFigures[a.proposalId]`, a `Map<UUID, Long?>` the composer loads with `proposals.find` for each action's proposal, in the tenant currency only) — add `BriefingInputs.now: Instant` and `BriefingInputs.proposalFigures: Map<UUID, Long> = emptyMap()`. Subtract `releasedSeatSkus(i.actionsSince)` from `change.released` before building the `released` amount. Add `DONE` to `parts()` after NUMBER when `!done.empty`. `stable()` sets `done = BriefingDone.NONE`.

Template lead for DONE (code only):

```kotlin
BriefingPart.DONE -> {
    val d = f.done
    val since = "Since " + (d.since?.format(SavingsLabels.dayMonth) ?: "the last briefing") + ","
    val released = d.released.count.takeIf { it > 0 }?.let { n ->
        "I released ${licences(n)} you approved" + (d.released.monthlyMinor?.let { " (${money(it, f)} a month)" } ?: "") + "."
    }
    val undo = d.undoUntil?.let { "You can undo ${if (d.released.count == 1) "it" else "each"} in the app until ${it.format(SavingsLabels.dayMonth)}." }
    val undone = d.undone.takeIf { it > 0 }?.let { "I undid ${if (it == 1) "1 change" else "$it changes"} you asked me to." }
    val failed = d.notThrough.takeIf { it > 0 }?.let { "${if (it == 1) "1 approved change" else "$it approved changes"} did not go through; Activity says why." }
    "$since " + listOfNotNull(released, undo, undone, failed).joinToString(" ")
}
```

(If `SavingsLabels` has no day-month formatter, add `val dayMonth: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM", Locale.UK)` there.)

Composer: `actionsWindowStart = if (routine == WEEKLY_BRIEFING && !sample) messages.lastBriefingSentAt(tenant.id) ?: now.minus(Duration.ofDays(7)) else null`; `actionsSince = actions.recent(tenant.id, start, 200)`. `factsFor` (Home) passes no window, so Home is unchanged.

- [ ] **Step 4: Run tests** → PASS, including `BriefingPrivacyTest` and every `com.licencereclaim.agent.*` test.

- [ ] **Step 5: Commit** — `"Say in the weekly briefing what Radar did since the last one, and stop counting its releases twice"`.

---

### Task 4: A quiet week is one line

**Files:** Modify `agent/BriefingFacts.kt`, `agent/BriefingTemplate.kt`, `agent/BriefingComposer.kt`. Test: `BriefingTemplateTest.kt`, `BriefingEmailTest.kt`, `BriefingFactsBuilderTest.kt`, `RoutineFlowTest.kt`.

**Interfaces:**
- Consumes: Task 3's `done`, `actionsWindowStart`.
- Produces: `BriefingFacts.quiet: Boolean = false`, `BriefingFacts.quietSince: LocalDate? = null` (both excluded from `stable()`); `BriefingTemplate.QUIET_HEADLINE_PREFIX = "A quiet week on"`.

- [ ] **Step 1: Failing tests.**
  - Builder (`BriefingFactsBuilderTest`), with `previousBriefingAt` set (new input `BriefingInputs.previousBriefingAt: Instant? = null`):
    - `a week with nothing new is quiet` — no change set, no actions, open proposals all created before `previousBriefingAt`, no renewal → `quiet == true`, `quietSince` = that day.
    - `the first weekly is never quiet` — `previousBriefingAt = null` → false.
    - `a new proposal makes it not quiet` — one open proposal `createdAt` after `previousBriefingAt` → false.
    - `renewal within 30 days makes it not quiet` — `renewalDate = today + 30` → false; `today + 31` → true.
    - `a release by Radar makes it not quiet` — one DONE release in the window → false.
    - `the sample is never quiet`.
  - Template (`BriefingTemplateTest`): quiet facts → `write(f).headline == "A quiet week on example.com"` and no leads.
  - Email (`BriefingEmailTest`):
    - `a quiet briefing is short` — text contains `"Nothing changed since 2 November."` and, with 3 open proposals worth 4320, `"3 proposals worth 43.20 EUR a month are still waiting in the app."`; contains no `"You're paying"` and no bullet lines; subject `"Your weekly briefing for example.com: A quiet week on example.com"` collapses to `"A quiet week on example.com"` (make `subject` return the headline alone when quiet).
    - `a quiet briefing on a partial scan keeps the coverage note` — `unknownSeats = 4` → the coverage note line is present.
  - `RoutineFlowTest`: `two Mondays with nothing new: the second briefing is quiet`.

- [ ] **Step 2: Run, expect FAIL.**

- [ ] **Step 3: Implement.** Builder:

```kotlin
val quiet = !i.sample && i.previousBriefingAt != null && changes.empty && done.empty &&
    i.openProposals.none { it.createdAt.isAfter(i.previousBriefingAt) } &&
    !(watch.daysToRenewal != null && watch.daysToRenewal <= 30)
```

Template `write`: `if (f.quiet) return BriefingText("$QUIET_HEADLINE_PREFIX ${f.primaryDomain}", emptyMap())` before anything else. `BriefingEmail.render`: when `f.quiet`, lines are: headline, scan line, coverage note (if any), `"Nothing changed since ${f.quietSince.format(dayMonth)}."` + (open proposals > 0 → the waiting sentence, linked to `links.home`), the figure note only if a figure is stated (none is), then the footer as usual. Composer: when `facts.quiet`, use `BriefingTemplate.write(facts)` and `WrittenBy.TEMPLATE` instead of `briefings.textFor` (the model never writes a quiet week). `previousBriefingAt = messages.lastBriefingSentAt(tenant.id)` for weekly, non-sample only.

- [ ] **Step 4: Run** `./gradlew test --tests 'com.licencereclaim.agent.*'` → PASS.

- [ ] **Step 5: Commit** — `"Keep a quiet week's briefing to one line, and never call a week quiet when anything moved"`.

---

## Batch 2: approve from the email

### Task 5: Link tokens

**Files:** Modify `agent/AgentTokens.kt`. Test: `AgentTokensTest.kt`.

**Interfaces:**
- Produces:
  - `data class LinkClaim(val tenantId: UUID, val messageId: UUID, val target: LinkTarget, val expires: Instant)`
  - `sealed interface LinkTarget { data class One(val proposalId: UUID) : LinkTarget; data object Batch : LinkTarget }`
  - `AgentTokens.issueLink(tenantId: UUID, messageId: UUID, target: LinkTarget, expires: Instant): String`
  - `AgentTokens.readLink(token: String): LinkClaim?` — null unless the signature verifies; does **not** check expiry (the page says "expired" separately).
  - `AgentTokens.LINK_VALIDITY: Duration = Duration.ofDays(14)`.

- [ ] **Step 1: Failing tests** in `AgentTokensTest`:
  - `a link token round-trips` (One and Batch).
  - `a tampered payload or signature does not read` — flip one character in each half → null.
  - `an unsubscribe token is not a link token and the reverse` — `readLink(issue(t, r))` null; `verify(issueLink(...), t, r)` false.
  - `a token from another key does not read`.
  - `garbage does not throw` — `""`, `"."`, `"a.b"`, 10 kB of `x` → null.

- [ ] **Step 2: Run, expect FAIL.**

- [ ] **Step 3: Implement:**

```kotlin
fun issueLink(tenantId: UUID, messageId: UUID, target: LinkTarget, expires: Instant): String {
    val payload = "$tenantId|$messageId|${target.wire()}|${expires.epochSecond}"
    return "${enc(payload.toByteArray())}.${enc(linkMac(payload))}"
}

fun readLink(token: String): LinkClaim? = runCatching {
    if (token.length > 512) return null
    val payload = String(Base64.getUrlDecoder().decode(token.substringBefore('.')))
    val sig = Base64.getUrlDecoder().decode(token.substringAfter('.', ""))
    if (!MessageDigest.isEqual(sig, linkMac(payload))) return null
    val (t, m, target, exp) = payload.split('|').takeIf { it.size == 4 } ?: return null
    LinkClaim(UUID.fromString(t), UUID.fromString(m), if (target == "BATCH") LinkTarget.Batch else LinkTarget.One(UUID.fromString(target)), Instant.ofEpochSecond(exp.toLong()))
}.getOrNull()

private fun linkMac(payload: String): ByteArray =
    Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal("agent-link|$payload".toByteArray())

private fun LinkTarget.wire() = when (this) { is LinkTarget.One -> proposalId.toString(); LinkTarget.Batch -> "BATCH" }
```

Update the class KDoc to describe both purposes.

- [ ] **Step 4: Run** → PASS. **Step 5: Commit** — `"Sign confirm-page links with their own purpose, message and expiry"`.

---

### Task 6: The email carries the decision

**Files:** Modify `agent/BriefingTemplate.kt` (`BriefingEmail`), `agent/BriefingComposer.kt`, `agent/ProposalDecisionService.kt`. Test: `BriefingEmailTest.kt`, `RoutineFlowTest.kt`, `ActionExecutorTest.kt` or a new `DecisionChannelTest.kt`.

**Interfaces:**
- Consumes: Task 1's `enqueue(id, batchProposalIds)`, Task 5's `issueLink`.
- Produces:
  - `BriefingEmail.Links` gains `confirm: ((UUID) -> String)? = null`, `batch: BatchLink? = null`, `namesHint: Boolean = false`; `data class BatchLink(val url: String, val count: Int, val monthlyMinor: Long?, val currency: Currency)`.
  - Proposal lines are numbered `"1. "`, `"2. "`… in `f.proposals` order (the order 3b's reply grammar will use).
  - `ProposalDecisionService.approve(tenant, id, by, channel: DecisionChannel = DecisionChannel.APP)`, `approveAll(tenant, ids, by, channel = APP)`, `decide(..., by, channel = APP)`; the stored `decided_via` is the channel.
  - `BriefingComposer.MAX_BATCH = 50`.

- [ ] **Step 1: Failing tests.**
  - `BriefingEmailTest`:
    - `with confirm links each approvable line links to its confirm page` — `Links(confirm = { "https://app.test/agent/a?t=$it" })`: the RELEASE line's text link label is `"Approve or decline"` with that URL; a REVIEW line keeps `"Review in the app"` and `/p/{id}`.
    - `lines are numbered` — `"1. alex@example.com: Release a Business Standard licence…"`.
    - `the batch line states the count and the figure` — `BatchLink(url, 23, 33120, EUR)` → a line `"Approve all 23 licence releases (331.20 EUR a month)"` linked to the URL, after the proposal lines; `monthlyMinor = null` → no figure in brackets.
    - `with names off the hint is shown once, and no confirm link` — `namesHint = true` → `"To approve straight from this email, turn on names in email in Settings."` appears once, linked to settings.
    - `the PROPOSE lead no longer says only "in the app" when links are present` — with `confirm != null`: `"… Nothing happens until you approve one."`; without: unchanged.
    - HTML: the link labels and URLs are escaped (`&` in a token URL becomes `&amp;`).
  - `RoutineFlowTest`:
    - `names on: the weekly email carries confirm links whose token names this message` — read the queued row; extract one `t=` value; `AgentTokens.readLink` gives this tenant, this row's id, a `LinkTarget.One` in `proposal_ids`, expiry 14 days after queue time (±1 minute).
    - `names on, two or more open releases: the batch is frozen on the message` — `batch_proposal_ids` equals the open RELEASE proposal ids at queue time, at most 50, biggest figure first.
    - `names off: no confirm link, no batch, the hint` — no `agent/a?t=` in text or HTML; `batch_proposal_ids` empty.
    - `actions off: no confirm link and no hint`.
    - `the sample never carries links` — sample text has no `agent/a?t=`.
  - Decision channel: `an approval through a link is stored as SIGNED_LINK` — `approve(t, id, by, DecisionChannel.SIGNED_LINK)` → `proposals.find(...).decidedVia == SIGNED_LINK`; same for `approveAll` and `decide(DECLINE)`.

- [ ] **Step 2: Run, expect FAIL.**

- [ ] **Step 3: Implement.** Replace `lines: MutableList<Pair<String, String?>>` in `BriefingEmail` with `data class Line(val text: String, val link: String? = null, val linkLabel: String = "Review in the app")`; `assemble` prints `"  $linkLabel: $link"` in text and `<a href=…>linkLabel</a>` in HTML. In `render`:

```kotlin
f.proposals.forEachIndexed { i, p ->
    val confirm = links.confirm?.takeIf { p.kind.approvableByLink }?.invoke(p.id)
    lines += Line("${i + 1}. $label${p.description}$figure", confirm ?: links.proposal(p.id), if (confirm != null) "Approve or decline" else "Review in the app")
}
links.batch?.let { b -> lines += Line("Approve all ${b.count} licence releases" + (b.monthlyMinor?.let { " (${MoneyText.grouped(it)} ${b.currency} a month)" } ?: ""), b.url, "Open") }
if (links.namesHint) lines += Line("To approve straight from this email, turn on names in email in Settings.", links.settings, "Settings")
```

with `val ProposalKind.approvableByLink: Boolean get() = this == ProposalKind.RELEASE_LICENCE` in `BriefingTemplate.kt` (suspensions stay off, ruling 91; widen only with them).

Composer `compose`:

```kotlin
val id = UUID.randomUUID()
val linksOn = props.actionsEnabled && !sample && tenant.namesInEmail && labels.isNotEmpty()
val expires = clock.instant().plus(AgentTokens.LINK_VALIDITY)
val batchIds = if (linksOn) inputs.openProposals.filter { it.kind == ProposalKind.RELEASE_LICENCE }
    .sortedWith(compareByDescending<Proposal> { it.monthlyMinor ?: -1L }.thenBy { it.createdAt }).take(MAX_BATCH).map { it.id }
    .takeIf { it.size >= 2 }.orEmpty() else emptyList()
val links = links(tenant.id, to).copy(
    confirm = if (linksOn) { pid -> linkUrl(tokens.issueLink(tenant.id, id, LinkTarget.One(pid), expires)) } else null,
    batch = batchIds.takeIf { it.isNotEmpty() }?.let { ids -> BatchLink(linkUrl(tokens.issueLink(tenant.id, id, LinkTarget.Batch, expires)), ids.size, batchFigure(ids, inputs, tenant), tenant.currency) },
    namesHint = props.actionsEnabled && !sample && !tenant.namesInEmail && facts.proposals.any { it.kind.approvableByLink },
)
// enqueue(id = id, batchProposalIds = batchIds, …)
```

`linkUrl(token) = props.appBaseUrl.trimEnd('/') + "/agent/a?t=" + URLEncoder.encode(token, UTF_8)`. `batchFigure` sums `monthlyMinor` of those proposals in `tenant.currency`, null if any is unpriced or in another currency. `renderAgain` keeps building `Links` without `confirm`/`batch` (names were switched off, so they must go).

In `ProposalDecisionService`, thread `channel` into each `proposals.decide(..., DecisionChannel.APP, ...)` call it replaces.

- [ ] **Step 4: Run** `./gradlew test --tests 'com.licencereclaim.agent.*' --tests 'com.licencereclaim.api.*'` → PASS.

- [ ] **Step 5: Commit** — `"Number the proposals in the email and link each approvable one, and all of them, to a signed confirm page"`.

---

### Task 7: The confirm page

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/api/AgentLinkController.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/api/AgentLinkTest.kt` (new, extends `ActionsTestBase` so approvals run synchronously against the fake writer)

**Interfaces:**
- Consumes: Task 1 (`findById`, `batchProposalIds`), Task 5 (`readLink`), Task 6 (`approve`/`approveAll`/`decide` with `channel`), `ProposalRepository.find`, `SeatRepository.emails(tenantId)`, `ScanResultRepository.skuNamesForTenant`, `ActionRepository.latestForProposal`, `TenantRepository.find`, `PublicPage.ICONS` / `DARK_*`.
- Produces: `GET /agent/a?t=`, `POST /agent/a` (form fields `t`, `decision` = `APPROVE` | `DECLINE`).

Page states (title — body), all `noindex`, light/dark like the unsubscribe page, every one with a link to `/home`:

| When | GET shows | POST does |
|---|---|---|
| agent or actions off | 404 "Not found" | 404 |
| token does not read | 400 "This link doesn't work" | same |
| expired | 410 "This link has expired" — "Links in an email work for 14 days. Decide in the app." | same, nothing decided |
| message missing, or its tenant ≠ token's | 400 "This link doesn't work" | same |
| tenant's names in email is off now | 200 "Decide in the app" — no address shown | nothing decided, same page |
| One: proposal not in the message's `proposal_ids` | 400 "This link doesn't work" | same |
| One: PROPOSED | the seat address, SKU name, figure and timing ("this month" / "at renewal, …" / "if you're on the Flexible plan"), "No activity for N days", "You can undo this in the app for 14 days.", two buttons **Release this licence** / **Not this one** | APPROVE → `approve(..., by = message.recipient, SIGNED_LINK)`; DECLINE → `decide(DECLINE, reason = null, snoozeDays = 0, never = false, by = recipient, SIGNED_LINK)` |
| One: not PROPOSED | its state in words ("Approved on 9 November; released.", "Declined.", "Expired.") and, when approved, the latest action's outcome | refuses with the same words |
| Batch | a list of every proposal in `batch_proposal_ids` that is still PROPOSED (address, SKU, figure), the total, one button **Release these N licences**; already-decided ones listed under "Already decided" | `approveAll(tenant, stillOpenIds, recipient, SIGNED_LINK)`; the result lists approved and refused with reasons in words |
| POST outcome `PaidFeature` / `null` | — | 200 "Approving needs a paid plan" with the Settings link |
| POST outcome `Refused(SIGN_IN_AGAIN)` | — | 200 "This link was sent to {recipient}, who is no longer the connected admin. Sign in to decide." |
| POST outcome `Approved` | — | 200 "Approved. I'm releasing it now; you can undo it in the app for 14 days." with `<meta http-equiv="refresh" content="5;url=/agent/a?t=…">` |

- [ ] **Step 1: Failing tests** in `AgentLinkTest` (stage a tenant with names on, a weekly message queued by the composer, i.e. through the real `RoutineFlowTest` helpers, so tokens come from real email text; or issue tokens directly with `AgentTokens(AGENT_TEST_KEY).issueLink` against a message row you enqueue):
  - `GET shows the seat and changes nothing` — 200, body contains the address and "Release this licence"; the proposal is still PROPOSED; the fake writer recorded no call. Repeat the GET twice (a scanner) → still nothing.
  - `POST approve releases the licence through the executor` — 200 "Approved"; proposal `APPROVED` then `DONE` (sync executor) with `decidedVia = SIGNED_LINK`, `decidedBy = recipient`; one write recorded by the fake writer.
  - `POST decline declines` — state `DECLINED`, via `SIGNED_LINK`, no write.
  - `a second POST is refused politely` — second approve → the "already decided" words; still one write.
  - `the batch runs only what is still open` — batch of 3; decline one in the app first; POST batch → two approved, the declined one listed as already decided; exactly two writes.
  - `a link stops working when names are switched off` — `tenants.setNamesInEmail(t, false, …)`: GET body has no `@` address and says "Decide in the app"; POST decides nothing.
  - `a link to a replaced admin decides nothing` — change the stored credential's admin email; POST → the "no longer the connected admin" page; proposal still PROPOSED.
  - `an expired link decides nothing` — token with `expires` in the past → 410 on GET and POST.
  - `a proposal not in the message is refused` — token for a real proposal id of the tenant that the message does not list → 400.
  - `another tenant's message is refused` — token for tenant A naming tenant B's message → 400.
  - `a tampered token is refused`, `no token is refused`.
  - `not paid: nothing approved` — entitlement says unpaid → "needs a paid plan", PROPOSED.
  - `actions off: 404` — in a context with `agent.actions-enabled=false` (follow `ActionsOffTest`'s setup).
  - `the page carries no script and no external resource` — body contains no `<script` and no `http://` / `https://` other than the app's own base URL.
  - `a cross-site POST is refused by the filter` — `Sec-Fetch-Site: cross-site` → 403, nothing decided.

- [ ] **Step 2: Run, expect FAIL.**

- [ ] **Step 3: Implement** `AgentLinkController`, copying the page scaffold (`page`, `STYLE`, `esc`, `notFound`) from `AgentUnsubscribeController` — move those three helpers into a small `internal object AgentPages` in `api/` that both controllers use, and change the unsubscribe controller to call it (its tests must still pass unchanged). Resolve in this order on both verbs: flags → `readLink` → expiry (`claim.expires.isBefore(clock.instant())`) → `messages.findById(claim.messageId)` with `tenantId == claim.tenantId` → tenant → `tenant.namesInEmail` → target membership (`proposalIds` for One, `batchProposalIds` non-empty for Batch). Only then read or decide. Figures through `MoneyText.grouped` and the timing words already used by `BriefingEmail.render` (extract that `timing` `when` into a shared function rather than copying it). Log one info line per POST with tenant, message, target and outcome, never the address.

- [ ] **Step 4: Run** `./gradlew test --tests 'com.licencereclaim.api.AgentLinkTest' --tests 'com.licencereclaim.api.AgentUnsubscribeTest'` → PASS; then `./gradlew check` → PASS (coverage, ArchitectureTest).

- [ ] **Step 5: Commit** — `"Serve the signed confirm page: GET shows the seat, only the button decides, every approval gate applies"`.

---

## Batch 3: your domain as I see it

### Task 8: The profile endpoint

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/agent/DomainProfile.kt`
- Modify: `api/AgentController.kt`, `api/dto/` (new `ProfileDto`, `ProfileSkuDto`, `ProfileSeatDto`)
- Test: `backend/src/test/kotlin/com/licencereclaim/api/AgentProfileTest.kt` (new, `AgentTestBase`)

**Interfaces:**
- Produces:
  - `GET /api/v1/agent/profile` → `ProfileDto(answered: Boolean, skus: List<ProfileSkuDto(skuId, name, count)>, seats: Int, notJudged: Int, adminRoles: Int, soleSuperAdmin: Boolean, planType: PlanType, renewalDate: LocalDate?, idleSeats: List<ProfileSeatDto(seatId, email, skuName, monthlyMinor, currency)>)`; 204 when no finished scan.
  - `PUT /api/v1/agent/profile/answered` → 204; sets `profile_answered_at` (idempotent: keeps the first time).

- [ ] **Step 1: Failing tests:**
  - `the profile lists licences by SKU, judged seats, admins and the plan` — seed a finished scan with the existing scan fixtures used by `AgentApiTest` (two Business Standard, one Business Starter, one unjudged seat, an open `SOLE_SUPER_ADMIN` finding, two `ADMIN_ROLE` findings) → exact DTO.
  - `idle seats: biggest first, at most 10, none already ignored` — 12 open idle findings, one with an `IGNORE_SEAT` preference → 10 rows, sorted by `monthlyMinor` desc, the ignored seat absent.
  - `answered is remembered` — PUT then GET → `answered = true`; a second PUT keeps the first timestamp.
  - `another tenant's session sees its own profile only`; `signed out → 401`; `agent off → 404` (in `AgentApiOffTest`).
  - `no finished scan → 204`.

- [ ] **Step 2: Run, expect FAIL.**

- [ ] **Step 3: Implement** `DomainProfile.read(tenant: Tenant): ProfileDto?` using `jobs.latestFinished`, `results.seatLicenceSkus(tenant.id, job.id)` (count seats per SKU), `results.skuNames`, `savings.read(tenant, job).summary` (`unknownSeatCount`; total seats from the summary or `job`), `findings.countsByKind(tenant.id)` for `ADMIN_ROLE` and `SOLE_SUPER_ADMIN`, `findings.open(tenant.id)` filtered to `FindingKind.IDLE_KINDS` with `adminState == OPEN` and `subjectId !in contexts.ignoredSeats(tenant.id)`, emails from `seats.emails(tenant.id)`, SKU name from the finding's first `skuIds` entry. Controller endpoints follow the existing ones' guard pattern (`tenant(http) ?: unauthorized()`).

- [ ] **Step 4: Run** → PASS. **Step 5: Commit** — `"Read back the domain as Radar sees it: licences by SKU, coverage, admins, plan and idle seats"`.

---

### Task 9: The profile card and the upgrade notice on Home

**Files:**
- Create: `frontend/src/screens/ProfileCard.tsx`, `ProfileCard.test.tsx`, `frontend/src/screens/UpgradeNotice.tsx`, `UpgradeNotice.test.tsx`
- Modify: `frontend/src/api/types.ts` (`ProfileDto`, `ProfileSkuDto`, `ProfileSeatDto`; `RoutineDto.enabledVia`, `enabledAt`), `frontend/src/test/agent.ts` (`profileDto()` factory; `routineDto` defaults `enabledVia: "APP"`, `enabledAt: null`), `screens/Dashboard.tsx` (new optional prop `belowNumber?: ReactNode`, rendered directly under the savings hero), `screens/Home.tsx`, `App.tsx`, `screens/Home.test.tsx`

**Interfaces:**
- Consumes: Task 8's endpoints; existing `PUT /api/v1/tenant/plan` (`PlanUpdateRequestDto`; Annual requires `renewalDate` in the same request), `POST /api/v1/agent/preferences` (`{ kind: "IGNORE_SEAT", value: seatId, reason }`), `fetchJson` from `api/client.ts`.
- Produces: `<ProfileCard tenantId planType renewalDate onPlanSaved={(planType, renewalDate) => void} />`; `<UpgradeNotice tenantId routines />`.

Card copy (exact; British English; no exclamation marks):
- Title: "Your domain as I see it"
- Facts: one line per SKU "{count} × {name}"; "{seats − notJudged} of {seats} seats judged" + (notJudged > 0 → " · {notJudged} I couldn't judge"); "{adminRoles} admin roles" + (soleSuperAdmin → " · only one super admin"); plan line: FLEXIBLE "You're on the Flexible plan." / ANNUAL_COMMITMENT "You're on an annual plan, renewing on {date}." / UNKNOWN "I'm assuming an annual plan, the lower figure, so I never overstate a saving."
- Q1 "Which plan are you on?" — three buttons: "Flexible", "Annual commitment", "I don't know". Flexible and I don't know save at once (`renewalDate: null`); Annual shows a date field "When does it renew?" and a **Save** button (disabled until a date is entered).
- Q3 (only when `idleSeats` is non-empty): "Should I leave any of these alone? Shared mailboxes and archive accounts often look idle." — one checkbox per seat ("{email} · {skuName} · {figure} a month"), a **Leave these alone** button posting one preference per ticked seat with reason `"Leave alone (told on Home)"`.
- Footer buttons: **Done** (PUT answered, hide) and **Not now** (PUT answered, hide). Any saved answer also counts: after Q1 or Q3 saves, the card PUTs answered but stays open until Done, so the admin sees the result.
- Each save shows "Saved." or the error text from `fetchJson`'s failure kind; nothing is optimistic.

Upgrade notice: shown when the weekly `RoutineDto` has `enabled && enabledVia === "UPGRADE"` and `enabledAt` is within 14 days and `localStorage["wr.upgradeNotice." + tenantId]` is not set (wrap every storage access in try/catch). Text: "Your weekly briefing is on: Mondays from 07:00 to {recipient}. Turn it off in Settings." with a Settings link and a close button that sets the key.

- [ ] **Step 1: Failing tests** (`ProfileCard.test.tsx`, mocking `fetch` the way `AgentSettings.test.tsx` does):
  - renders the facts lines exactly for a `profileDto()` with two SKUs, one unjudged seat, sole super admin, UNKNOWN plan.
  - `Flexible` sends `PUT /api/v1/tenant/plan` `{"planType":"FLEXIBLE","renewalDate":null}` then `PUT /api/v1/agent/profile/answered`, calls `onPlanSaved("FLEXIBLE", null)`, shows "Saved.".
  - `Annual` shows the date field; Save disabled until a date; then sends `{"planType":"ANNUAL_COMMITMENT","renewalDate":"2027-03-01"}`.
  - a failed plan save shows the error and does not call `onPlanSaved`.
  - ticking two seats and pressing "Leave these alone" posts two preferences with the exact reason; the seats disappear from the list.
  - no idle seats → no Q3.
  - `answered: true` → renders nothing; 204 from GET → renders nothing.
  - `Not now` PUTs answered and hides the card.
  - keyboard: every control reachable by Tab, buttons have accessible names (query by role and name).
- `UpgradeNotice.test.tsx`: shows for UPGRADE within 14 days; hidden for APP, for 15 days old, for disabled; close sets the key and hides; a throwing `localStorage` still renders and closes.
- `Home.test.tsx`: with the agent on, the profile card renders under the savings figure (assert DOM order: the number's heading precedes "Your domain as I see it"); agent off → no card.

- [ ] **Step 2: Run, expect FAIL** — `cd frontend && npx vitest run src/screens/ProfileCard.test.tsx src/screens/UpgradeNotice.test.tsx src/screens/Home.test.tsx`.

- [ ] **Step 3: Implement** with MUI components already used in `AgentSettings.tsx` (Card, Stack, Typography, Button, Checkbox, TextField type="date"); colours only from the theme (`colour-guard` test). In `App.tsx` pass `onSessionChange` and `onRepriced` to Home exactly as to Settings; Home passes `onPlanSaved={(planType, renewalDate) => { onSessionChange?.({ ...session, planType, renewalDate }); onRepriced?.(); }}`.

- [ ] **Step 4: Run** the three files → PASS; then `npm run typecheck && npm run lint && npm run test:coverage` → PASS.

- [ ] **Step 5: Commit** — `"Show the domain as Radar sees it on Home and ask the three questions that sharpen every briefing"`.

---

## Batch 4: true docs, and the end-to-end check

### Task 10: Put the docs right, record the rulings, verify end to end

**Files:**
- Modify: `docs/superpowers/specs/2026-10-28-workspace-agent-design.md`, `docs/STATUS.md`, `docs/FEATURES.md` (if it lists routines; check with `grep -n RENEWAL_COUNTDOWN docs/FEATURES.md`), `CLAUDE.md`, `frontend/src/screens/ProposalCard.tsx` (+ its test)
- Create: `docs/decisions/2026-11-07-agent-step3a-rulings.md`

- [ ] **Step 1: The decline dialog promise.** In `ProposalCard.tsx` replace "It helps me propose better next time" with "I'll keep it with the decision." Update the test that pins the old string. Run `npx vitest run src/screens/ProposalCard.test.tsx` → PASS.

- [ ] **Step 2: Docs edits** (each a one-line or one-paragraph change; quote the code location in the edit where it helps):
  1. Agent spec header: replace "Nothing in it is built" with "Steps 1 and 2 are built and live since 2026-10-31; step 3 is redesigned in `2026-11-07-agent-step3-design.md`."
  2. Agent spec §2.4 renewal row: "90, 30, 16 days before renewal" (as `RoutineClock.kt:22`).
  3. Agent spec §3.3: sender `radar@workspaceradar.com` (name "Radar").
  4. Agent spec §2.5: list the three built kinds; mark `SNOOZE` (a date on the proposal), `QUIET_HOURS`, `LANGUAGE` as not built and `NAMES_IN_EMAIL` as a tenant setting.
  5. Agent spec §2.4 weekly row default: "on at the first paid subscription (2026-11-07 spec §1.1); one free sample after the first scan".
  6. Agent spec §3.1/§3.4/§3.5/§8/§11: a one-line pointer each to the 2026-11-07 spec ("superseded by …"); §8's `V26__agent_reply.sql` → "a later migration (V26 is taken)".
  7. `docs/STATUS.md` and `FEATURES.md`: the renewal countdown is offered; add the 3a features under the current section with today's date.
  8. `CLAUDE.md` §1: after "suspends the user" add "(suspensions off in production, ruling 91)"; after "Bedrock may reword it" add "(AI off in production: every email is the template)". Add one sentence to the top status block: "**2026-11-07:** step 3a built (briefing on at upgrade, what I did, quiet week, approve from the email by a signed confirm page, the domain profile on Home); 3b (replies by email) designed, not built."

- [ ] **Step 3: Rulings file** `docs/decisions/2026-11-07-agent-step3a-rulings.md`, numbered from the last ruling in the step-2 file + 1, one paragraph each in the existing style ("Costs if wrong: …"), at least: the confirm page is server-rendered, not an SPA route; auto-enable only on a subscription, checked at sync and on Home; DONE is never model text; quiet requires a previous real weekly; the batch is frozen at queue time and capped at 50; confirm links only for `RELEASE_LICENCE`; SES overwrites Message-ID, so `sent_message_id` is recorded and 3b matches by Reply-To token. Add any ruling an implementer made during Tasks 1–9 (ask each task's report for them).

- [ ] **Step 4: Full gates.** `cd backend && ./gradlew check` → PASS. `cd frontend && npm run typecheck && npm run lint && npm run test:coverage` → PASS.

- [ ] **Step 5: End to end** (owner's rule, `docs/E2E.md`): run `scripts/e2e-server.sh` as that doc describes, with `AGENT_ENABLED=true`, `AGENT_ACTIONS_ENABLED=true`, names in email on for the e2e tenant. Verify by hand and write down in the hand-off: (a) a queued weekly email's confirm link opens the page, a second GET changes nothing, the button releases against the e2e Google stub and the proposal reads `DONE`; (b) the batch link on a message with ≥2 releases; (c) switching names off makes the same link say "Decide in the app"; (d) the profile card on Home saves a plan and a "leave alone" seat, both visible in Settings afterwards; (e) the next weekly email's "What I did" line. Say plainly what stayed stubbed (Google, SES, Stripe).

- [ ] **Step 6: Commit** — `"Put the agent docs right, record the step 3a rulings"`.

---

## Self-review notes (for the executor)

- Spec §1.1 → Task 2; §1.2 → Task 3; §1.3 → Task 4; §2.1 → Task 6; §2.2 → Task 5; §2.3 → Task 7; §2.4 → Task 1; §3 → Tasks 8–9; §7 → Task 10; §8 "3a" → Task 1; §9 3a items → Tasks 1–10.
- Names used across tasks: `RoutineVia`, `enableIfAbsent`, `lastBriefingSentAt`, `findById`, `SesMessageIds.header`, `BriefingDone`, `BriefingDoneBuilder`, `LinkClaim`, `LinkTarget.One/Batch`, `issueLink`, `readLink`, `LINK_VALIDITY`, `BatchLink`, `approvableByLink`, `DecisionChannel.SIGNED_LINK`, `ProfileDto`. Keep them exactly.
- Where a step says "follow the existing pattern", the named file is the pattern; do not invent a new one.
