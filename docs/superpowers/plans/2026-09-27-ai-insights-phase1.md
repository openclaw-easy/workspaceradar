# AI Insights Phase 1 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add four features:
- a per-seat "why" sentence;
- at-risk seat projections;
- never-used new licences;
- a dashboard action brief whose wording is written by Claude Opus 5 on Bedrock. Its figures
  are computed by code, and its output is validated number by number, with a template fallback.

**Architecture:** A new `com.licencereclaim.insight` package holds pure, separately tested units
(`SeatExplainer`, `AtRiskProjector`, `BriefFactsBuilder`, `TemplateBriefWriter`,
`BriefValidator`, `BriefPrompt`) and one orchestrator, `BriefService`.
- Persistence adds one table for stored briefs and one for AI attempts (migration V12).
- The only network code, `AnthropicBriefModelClient`, sits behind a `BriefModelClient`
  interface. It is created only when `ai.enabled=true`, so tests and local dev never touch AWS.
- The frontend gets a `BriefCard` on the dashboard, plus extra fields and filters on the seat
  list, the evidence panel, the renewal planner and History.

**Tech Stack:** Kotlin 2.0.21, Spring Boot 3.3.5, Postgres/Flyway, JUnit 5 and Testcontainers;
React, TypeScript, MUI v9 and Vitest. The model is reached through Anthropic's Java SDK
(`com.anthropic:anthropic-java` + `com.anthropic:anthropic-java-bedrock`, `BedrockMantleBackend`).

**Spec:** `docs/superpowers/specs/2026-09-27-ai-insights-phase1-design.md`. Read it before any task.

## Global Constraints

**Rules from CLAUDE.md:**
- **Rule 3 / Rule 9:** no figure, verdict or date is ever produced by the model. Figures shown on
  screen come from `BriefFigure`s, never from parsed text.
- **Rule 8:** nothing in this plan changes anything in Google. Brief links open read-only
  screens.
- **Rule 1:** no new Google scope.

**Model and hosting:**
- Model ID `anthropic.claude-opus-5`, on the `bedrock-mantle` endpoint.
- Region `eu-west-1` only. The app refuses to start with `ai.enabled=true` and any other
  `AWS_REGION`.
- Never use a `global.` model ID.
- Bedrock doesn't support structured outputs for Opus 5. Use one forced tool call,
  `write_brief`, with `tool_choice: {type: "tool", name: "write_brief"}`.

**Data sent to the model:** aggregate facts only. Never an email address, a Google user id, an
org-unit path or a seat UUID.

**Configuration** (defaults):
- `ai.enabled` = `false`
- `ai.model` = `anthropic.claude-opus-5`
- `ai.timeout` = `PT8S`
- `ai.daily-generations-per-tenant` = `20`

**Constants:**
- AI retry after a failure: 15 minutes.
- `AT_RISK_AFTER_DAYS` = 30. At exactly 30 days a seat is **not** at risk; at 31 it is.
- `NEVER_USED_AFTER_DAYS` = 30.
- Brief: at most 5 actions. Length limits: headline 120 characters, title 80, body 280.

**Copy:**
- The template never uses a pronoun for a person.
- Footer text: "Written by AI from your scan results. Figures are computed, not generated." when
  AI wrote it; "Summary of your scan results." when the template did.
- The fixed message for a clean domain is "Nothing needs doing this week".

**Build rules:**
- Coverage gates stay at 80% on both builds. Never lower them.
- Backend tests need Docker running (`open -a Docker`).
- Commit messages end with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Never commit `.vscode/`.

**Spec clarification made in this plan:** the never-used filter requires `dv.state = 'ACTIVE'`.
The spec's purpose is seats hidden by the new-account grace period. A DORMANT seat is already
counted under `DORMANT_ENABLED`, and counting it twice would double its money in the brief.

## Review Focus

1. **A model reply that formats a correct number differently**, such as "€1,200.00", "1.200 €"
   or "EUR 1200", must pass. A reply that says "2-step verification" must not be rejected for
   the "2". *Owned by Task 6 (validator tests).*
2. **A tenant who declared a price override after the brief was stored** must get a regenerated
   brief, not a stale one. *Owned by Task 7 (`BriefService` hash test).*
3. **Bedrock slow or down while the admin opens the dashboard.** The rest of the dashboard must
   render, and the card must show the template, not a spinner forever or an error. *Owned by
   Task 7 (service fallback) and Task 10 (the card loads independently).*
4. **A domain with no problems** gets a friendly fixed message and no model call. *Owned by
   Task 7.*
5. **The seat-list at-risk filter and the per-row at-risk flag disagreeing**, because SQL and
   Kotlin define it separately. *Owned by Task 2 (consistency test).*

---

## File map

**Backend, new files** (`backend/src/main/kotlin/com/licencereclaim/`):

| File | What it holds |
|---|---|
| `insight/SeatExplainer.kt` | the pure "why" sentence |
| `insight/AtRiskProjector.kt` | the pure at-risk projection |
| `insight/BriefModel.kt` | the facts and text types |
| `insight/BriefFactsBuilder.kt` | the pure facts builder |
| `insight/TemplateBriefWriter.kt` | the pure template writer |
| `insight/BriefValidator.kt` | the pure output validator |
| `insight/BriefPrompt.kt` | the pure system prompt and user message |
| `insight/BedrockBriefWriter.kt` | the `BriefModelClient` interface, the model-backed writer, and the SDK client |
| `insight/BriefInputsLoader.kt` | loads `BriefInputs` from the repositories |
| `insight/BriefService.kt` | orchestration, the cap, the retry and the hash |
| `insight/AiConfig.kt` | `AiProperties`, the beans and the region guard |
| `insight/InsightPricing.kt` | prices a set of seats' licences through `PricingEngine` |
| `persistence/BriefRepository.kt` | the brief and attempt tables |
| `api/BriefController.kt` | `GET /api/v1/scans/{id}/brief` |
| `api/dto/BriefDto.kt` | the brief's wire types |
| `backend/src/main/resources/db/migration/V12__scan_brief.sql` | the two new tables |

**Backend, modified files:**

| File | Change |
|---|---|
| `persistence/ScanResultRepository.kt` | `SeatRow.determiningSignal`, the `atRisk` and `neverUsed` predicates, filters and flags, `neverUsedSeatIds` |
| `api/dto/SeatDto.kt` | `why`, `atRisk`, `neverUsed`; `SeatSignalsDto.why` |
| `api/SeatController.kt` | the filters, and the explainer on both endpoints |
| `api/dto/RenewalPlanDto.kt` and `api/RenewalPlanController.kt` | the at-risk group |
| `api/dto/HistoryDto.kt` and `api/HistoryController.kt` | `neverUsedLicenceCount` |
| `scan/RetentionScheduler.kt` | prune attempts older than 2 days |
| `build.gradle.kts` and `application.yml` | the SDK dependency and the `ai.*` settings |
| `ArchitectureTest.kt` | the SDK-isolation rule |

**Frontend** (`frontend/src/`):
- new: `screens/BriefCard.tsx` and its test;
- modified: `api/types.ts`, `screens/Dashboard.tsx`, `App.tsx`, `screens/Seats.tsx`,
  `screens/SeatTable.tsx`, `screens/EvidenceDrawer.tsx`, `screens/RenewalPlan.tsx`,
  `screens/History.tsx`, each with its test file.

**Docs:** `README.md`, `docs/DATA-INVENTORY.md`, `docs/legal/privacy-policy.md`,
`docs/legal/data-processing-agreement.md`, `docs/STATUS.md`, `docs/progress.md`.

---

### Task 1: Per-seat "why" (`SeatExplainer`) on the seat list and the evidence panel's API

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/insight/SeatExplainer.kt`
- Create: `backend/src/test/kotlin/com/licencereclaim/insight/SeatExplainerTest.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/persistence/ScanResultRepository.kt` (`SeatRow`, `BaseSeatRow`, `seatRows` select)
- Modify: `backend/src/main/kotlin/com/licencereclaim/api/dto/SeatDto.kt` (`SeatDto.why`, `SeatSignalsDto.why`, `toDto`)
- Modify: `backend/src/main/kotlin/com/licencereclaim/api/SeatController.kt` (`signalsForSeat`)
- Test: `backend/src/test/kotlin/com/licencereclaim/api/SeatApiTest.kt`, `SignalsApiTest.kt`

**Interfaces:**
- Produces: `data class SeatExplanationInput(state: DormancyState, confidence: Confidence, suspended: Boolean, lastActivityAt: Instant?, determiningSignal: String?, lastLoginMisleading: Boolean, latestByApp: Map<String, Instant?> = emptyMap())`; `object SeatExplainer { fun explain(input: SeatExplanationInput): String; fun appOf(signalKey: String?): String; const val CREATION_SIGNAL = "accounts:creation_time" }`; `SeatRow.determiningSignal: String?`; `SeatDto.why: String`; `SeatSignalsDto.why: String`.

- [ ] **Step 1: Write the failing unit tests**

```kotlin
package com.licencereclaim.insight

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class SeatExplainerTest {
    private val june3 = Instant.parse("2026-06-03T10:00:00Z")
    private fun input(
        state: DormancyState = DormancyState.DORMANT,
        confidence: Confidence = Confidence.HIGH,
        suspended: Boolean = false,
        lastActivityAt: Instant? = june3,
        determiningSignal: String? = "gmail:timestamp_last_interaction",
        lastLoginMisleading: Boolean = false,
        latestByApp: Map<String, Instant?> = emptyMap(),
    ) = SeatExplanationInput(state, confidence, suspended, lastActivityAt, determiningSignal, lastLoginMisleading, latestByApp)

    @Test fun `dormant with a last activity names the date and the app`() {
        assertThat(SeatExplainer.explain(input()))
            .isEqualTo("No activity since 3 June 2026 (last seen in Gmail).")
    }

    @Test fun `dormant with no activity at all says so`() {
        assertThat(SeatExplainer.explain(input(lastActivityAt = null, determiningSignal = null)))
            .isEqualTo("No recorded activity in any app we check.")
    }

    @Test fun `suspended wins over everything`() {
        assertThat(SeatExplainer.explain(input(suspended = true)))
            .isEqualTo("Suspended in Google Workspace, and still holding a licence.")
    }

    @Test fun `unknown is explained as not judged, never as inactive`() {
        assertThat(SeatExplainer.explain(input(state = DormancyState.UNKNOWN, confidence = Confidence.DEGRADED)))
            .isEqualTo("Couldn't be judged: Google returned no usage report for this person.")
    }

    @Test fun `a new account in its grace period is not judged yet`() {
        assertThat(SeatExplainer.explain(input(state = DormancyState.ACTIVE, determiningSignal = SeatExplainer.CREATION_SIGNAL)))
            .isEqualTo("A new account, created within the inactivity threshold, so it isn't judged yet.")
    }

    @Test fun `active names the app and date`() {
        assertThat(SeatExplainer.explain(input(state = DormancyState.ACTIVE, determiningSignal = "drive:timestamp_last_active_usage")))
            .isEqualTo("Last used Drive on 3 June 2026.")
    }

    @Test fun `the sign-in sentence appears only for last-login-misleading seats`() {
        assertThat(SeatExplainer.explain(input(state = DormancyState.ACTIVE, lastLoginMisleading = true)))
            .isEqualTo(
                "Last used Gmail on 3 June 2026. The last sign-in is older than the threshold, " +
                    "so a tool that only checks sign-ins would call this seat inactive.",
            )
    }

    @Test fun `per-app detail lists each app, never when there was none`() {
        val text = SeatExplainer.explain(input(latestByApp = mapOf("Gmail" to june3, "Drive" to null)))
        assertThat(text).endsWith("Last used: Drive never, Gmail 3 June 2026.")
    }

    @Test fun `degraded confidence is qualified`() {
        assertThat(SeatExplainer.explain(input(confidence = Confidence.DEGRADED)))
            .endsWith(" Some reports were missing, so this is less certain.")
    }

    @Test fun `no pronoun is ever used for the person`() {
        val all = listOf(
            input(), input(suspended = true), input(state = DormancyState.ACTIVE, lastLoginMisleading = true),
            input(state = DormancyState.UNKNOWN), input(lastActivityAt = null),
        ).map(SeatExplainer::explain)
        all.forEach { assertThat(it).doesNotContainPattern("\\b(he|she|his|her|him|they|their)\\b") }
    }

    @Test fun `app names come from the signal key prefix`() {
        assertThat(SeatExplainer.appOf("chat:num_28day_conversations_read")).isEqualTo("Chat")
        assertThat(SeatExplainer.appOf("accounts:last_login_time")).isEqualTo("Google (sign-in)")
        assertThat(SeatExplainer.appOf(null)).isEqualTo("Workspace")
    }
}
```

- [ ] **Step 2: Run it and watch it fail**

Run: `cd backend && ./gradlew test --tests '*SeatExplainerTest'`
Expected: compilation fails, because `SeatExplainer` doesn't exist.

- [ ] **Step 3: Implement `SeatExplainer`**

```kotlin
package com.licencereclaim.insight

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What [SeatExplainer] needs about one seat. [latestByApp] is filled only where the per-signal
 *  trail is loaded (the evidence panel); list rows leave it empty. */
data class SeatExplanationInput(
    val state: DormancyState,
    val confidence: Confidence,
    val suspended: Boolean,
    val lastActivityAt: Instant?,
    val determiningSignal: String?,
    val lastLoginMisleading: Boolean,
    val latestByApp: Map<String, Instant?> = emptyMap(),
)

/**
 * The per-seat "why" (AI insights spec §2.1). A template, not a model: exact, free and testable.
 * Never uses a pronoun for the person.
 */
object SeatExplainer {
    const val CREATION_SIGNAL = "accounts:creation_time"
    private val DATE = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH).withZone(ZoneOffset.UTC)

    fun explain(input: SeatExplanationInput): String {
        val main = when {
            input.suspended -> "Suspended in Google Workspace, and still holding a licence."
            input.state == DormancyState.UNKNOWN -> "Couldn't be judged: Google returned no usage report for this person."
            input.determiningSignal == CREATION_SIGNAL ->
                "A new account, created within the inactivity threshold, so it isn't judged yet."
            input.state == DormancyState.ACTIVE -> active(input)
            else -> dormant(input)
        }
        val perApp = perApp(input.latestByApp)
        val degraded = input.confidence == Confidence.DEGRADED && input.state != DormancyState.UNKNOWN
        return listOf(main, perApp).filter { it.isNotEmpty() }.joinToString(" ") +
            if (degraded) " Some reports were missing, so this is less certain." else ""
    }

    fun appOf(signalKey: String?): String = when (signalKey?.substringBefore(':')) {
        "gmail" -> "Gmail"
        "drive" -> "Drive"
        "chat" -> "Chat"
        "accounts" -> "Google (sign-in)"
        else -> "Workspace"
    }

    private fun active(i: SeatExplanationInput): String {
        val base = i.lastActivityAt?.let { "Last used ${appOf(i.determiningSignal)} on ${DATE.format(it)}." } ?: "In use."
        return if (!i.lastLoginMisleading) base else
            "$base The last sign-in is older than the threshold, so a tool that only checks sign-ins would call this seat inactive."
    }

    private fun dormant(i: SeatExplanationInput): String =
        i.lastActivityAt?.let { "No activity since ${DATE.format(it)} (last seen in ${appOf(i.determiningSignal)})." }
            ?: "No recorded activity in any app we check."

    private fun perApp(latest: Map<String, Instant?>): String {
        if (latest.isEmpty()) return ""
        val parts = latest.entries.sortedBy { it.key }.map { (app, at) -> "$app ${at?.let(DATE::format) ?: "never"}" }
        return "Last used: ${parts.joinToString(", ")}."
    }
}
```

- [ ] **Step 4: Run the unit tests and see them pass**

Run: `cd backend && ./gradlew test --tests '*SeatExplainerTest'`
Expected: PASS, 11 tests.

- [ ] **Step 5: Add `determiningSignal` to `SeatRow`**

In `ScanResultRepository.seatRows`:
- add `dv.determining_signal,` to the select list, after `dv.last_activity_at,`;
- in the `BaseSeatRow(...)` mapping, add `determiningSignal = rs.getString("determining_signal"),`;
- add `val determiningSignal: String?` to `private data class BaseSeatRow`, after `lastActivityAt`;
- in the `SeatRow(...)` construction, add `determiningSignal = row.determiningSignal,`;
- in `data class SeatRow`, add the field after `lastActivityAt`:

```kotlin
    val daysInactive: Int?, val lastActivityAt: Instant?,
    /** The signal that decided the verdict (`dormancy_verdict.determining_signal`); feeds the "why". */
    val determiningSignal: String?,
```

- [ ] **Step 6: Write the failing API assertions**

In `SeatApiTest.kt`, add:

```kotlin
    @Test
    fun `every seat row carries a plain-language why`() {
        val (tenantId, jobId) = runFixtureScan("why")
        val rows = allSeats(tenantId, jobId)
        assertThat(rows).isNotEmpty
        rows.forEach { assertThat(it["why"].asText()).isNotBlank() }
        val suspended = rows.first { it["suspended"].asBoolean() }
        assertThat(suspended["why"].asText()).isEqualTo("Suspended in Google Workspace, and still holding a licence.")
    }
```

In `SignalsApiTest.kt`, add a test in the file's existing style. It fetches
`/api/v1/seats/{seatId}/signals` for a DORMANT seat of a fixture scan, and asserts that
`$.why` starts with `"No activity since"` or `"No recorded activity"` and contains
`"Last used: "`.

- [ ] **Step 7: Run them and watch them fail**

Run: `cd backend && ./gradlew test --tests '*SeatApiTest' --tests '*SignalsApiTest'`
Expected: FAIL, because the `why` field is missing.

- [ ] **Step 8: Wire the explainer into the DTOs**

In `SeatDto.kt`:
- add `val why: String,` to `SeatDto`, after `lastLoginMisleading`;
- add `val why: String,` to `SeatSignalsDto`, after `sampledDates`;
- in `fun SeatRow.toDto(...)`, add:

```kotlin
    why = SeatExplainer.explain(
        SeatExplanationInput(state, confidence, suspended, lastActivityAt, determiningSignal, lastLoginMisleading),
    ),
```

(import `com.licencereclaim.insight.SeatExplainer` and `SeatExplanationInput`).

In `SeatController.signalsForSeat`, before the `return`, build the per-app map from the rows,
then pass `why`. The seat's suspension comes from `verdict.suspended`, and
`lastLoginMisleading` is `false` because the panel shows the per-app line instead:

```kotlin
        val latestByApp = results.signalsForSeat(tenantId, id, resolvedJobId)
            .groupBy { SeatExplainer.appOf(it.signalKey) }
            .mapValues { (_, rows) -> rows.mapNotNull { it.lastActiveAt }.maxOrNull() }
        val why = SeatExplainer.explain(
            SeatExplanationInput(
                verdict.state, verdict.confidence, verdict.suspended, verdict.lastActivityAt,
                verdict.determiningSignal, lastLoginMisleading = false, latestByApp = latestByApp,
            ),
        )
```

Then add `why = why,` to the `SeatSignalsDto(...)` call.

- [ ] **Step 9: Run the backend tests**

Run: `cd backend && ./gradlew test --tests '*SeatApiTest' --tests '*SignalsApiTest' --tests '*SeatExplainerTest'`
Expected: PASS.

- [ ] **Step 10: Commit**

```bash
git add backend/src/main/kotlin/com/licencereclaim/insight/SeatExplainer.kt backend/src/test/kotlin/com/licencereclaim/insight/SeatExplainerTest.kt backend/src/main/kotlin/com/licencereclaim/persistence/ScanResultRepository.kt backend/src/main/kotlin/com/licencereclaim/api/dto/SeatDto.kt backend/src/main/kotlin/com/licencereclaim/api/SeatController.kt backend/src/test/kotlin/com/licencereclaim/api/SeatApiTest.kt backend/src/test/kotlin/com/licencereclaim/api/SignalsApiTest.kt
git commit -m "Insights: per-seat why sentence on seat list and signals endpoint

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 2: At-risk seats (`AtRiskProjector`, SQL filter, row flag)

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/insight/AtRiskProjector.kt`
- Create: `backend/src/test/kotlin/com/licencereclaim/insight/AtRiskProjectorTest.kt`
- Modify: `ScanResultRepository.kt` (`AT_RISK` predicate; `atRiskOnly` parameter on `seatRows` and `seatRowCount`)
- Modify: `SeatDto.kt` (`atRisk: AtRiskDto?`), `SeatController.kt` (`atRisk` query parameter, flag computation)
- Test: `SeatApiTest.kt`

**Interfaces:**
- Consumes: `SeatRow` (Task 1).
- Produces:
  - `data class AtRisk(val projectedDormantOn: LocalDate, val beforeRenewal: Boolean)`;
  - `object AtRiskProjector { const val AT_RISK_AFTER_DAYS = 30L; fun project(state: DormancyState, confidence: Confidence, lastActivityAt: Instant?, thresholdDays: Int, snapshotDate: LocalDate?, renewalDate: LocalDate?, today: LocalDate): AtRisk? }`;
  - `data class AtRiskDto(val projectedDormantOn: LocalDate, val beforeRenewal: Boolean)` on `SeatDto.atRisk`;
  - `ScanResultRepository.seatRows(..., atRiskOnly: Boolean = false)` and `seatRowCount(..., atRiskOnly: Boolean = false)`.

- [ ] **Step 1: Write the failing unit tests**

```kotlin
package com.licencereclaim.insight

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneOffset

class AtRiskProjectorTest {
    private val snapshot = LocalDate.of(2026, 9, 16)
    private val today = LocalDate.of(2026, 9, 21)
    private fun daysBeforeSnapshot(d: Long) = snapshot.minusDays(d).atStartOfDay().toInstant(ZoneOffset.UTC)
    private fun project(
        lastDaysBefore: Long?, renewal: LocalDate? = null,
        state: DormancyState = DormancyState.ACTIVE, confidence: Confidence = Confidence.HIGH,
    ) = AtRiskProjector.project(state, confidence, lastDaysBefore?.let(::daysBeforeSnapshot), 90, snapshot, renewal, today)

    @Test fun `exactly 30 days is not at risk, 31 is`() {
        assertThat(project(30)).isNull()
        assertThat(project(31)).isNotNull
    }

    @Test fun `projected date is last activity plus the threshold`() {
        assertThat(project(40)!!.projectedDormantOn).isEqualTo(snapshot.minusDays(40).plusDays(90))
    }

    @Test fun `projected date equal to the renewal date counts as before renewal`() {
        val projected = snapshot.minusDays(40).plusDays(90)
        assertThat(project(40, renewal = projected)!!.beforeRenewal).isTrue()
        assertThat(project(40, renewal = projected.minusDays(1))!!.beforeRenewal).isFalse()
    }

    @Test fun `no renewal date, or one already past, is never before renewal`() {
        assertThat(project(40)!!.beforeRenewal).isFalse()
        assertThat(project(40, renewal = today.minusDays(1))!!.beforeRenewal).isFalse()
    }

    @Test fun `only confident active seats with a known last activity qualify`() {
        assertThat(project(40, state = DormancyState.DORMANT)).isNull()
        assertThat(project(40, state = DormancyState.UNKNOWN)).isNull()
        assertThat(project(40, confidence = Confidence.DEGRADED)).isNull()
        assertThat(project(null)).isNull()
        assertThat(AtRiskProjector.project(DormancyState.ACTIVE, Confidence.HIGH, daysBeforeSnapshot(40), 90, null, null, today)).isNull()
    }
}
```

- [ ] **Step 2: Run it and watch it fail**

Run: `cd backend && ./gradlew test --tests '*AtRiskProjectorTest'`
Expected: compilation fails, because `AtRiskProjector` doesn't exist.

- [ ] **Step 3: Implement it**

```kotlin
package com.licencereclaim.insight

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** A projection, never a verdict: never counted in savings (AI insights spec §2.2). */
data class AtRisk(val projectedDormantOn: LocalDate, val beforeRenewal: Boolean)

/**
 * The Kotlin definition of "at risk". `ScanResultRepository.AT_RISK` is the SQL twin used for
 * filtering. `SeatApiTest` checks the two agree on a real scan, so they can't drift apart.
 */
object AtRiskProjector {
    const val AT_RISK_AFTER_DAYS = 30L

    fun project(
        state: DormancyState,
        confidence: Confidence,
        lastActivityAt: Instant?,
        thresholdDays: Int,
        snapshotDate: LocalDate?,
        renewalDate: LocalDate?,
        today: LocalDate,
    ): AtRisk? {
        if (state != DormancyState.ACTIVE || confidence != Confidence.HIGH) return null
        if (lastActivityAt == null || snapshotDate == null) return null
        val lastDay = LocalDate.ofInstant(lastActivityAt, ZoneOffset.UTC)
        if (!lastDay.isBefore(snapshotDate.minusDays(AT_RISK_AFTER_DAYS))) return null
        val projected = lastDay.plusDays(thresholdDays.toLong())
        val beforeRenewal = renewalDate != null && !renewalDate.isBefore(today) && !projected.isAfter(renewalDate)
        return AtRisk(projected, beforeRenewal)
    }
}
```

- [ ] **Step 4: Run the unit tests and see them pass**

Run: `cd backend && ./gradlew test --tests '*AtRiskProjectorTest'`
Expected: PASS.

- [ ] **Step 5: Write the failing API tests, including the SQL/Kotlin consistency test**

In `SeatApiTest.kt`:

```kotlin
    /** Makes three confident ACTIVE seats last active 45 days before the snapshot, so the test
     *  never depends on the fixture happening to contain one. */
    private fun makeAtRisk(tenantId: UUID, jobId: UUID): List<UUID> {
        val ids = jdbc.sql(
            """select seat_id from dormancy_verdict where tenant_id = ? and scan_job_id = ?
               and state = 'ACTIVE' and confidence = 'HIGH' and last_activity_at is not null order by seat_id limit 3""",
        ).params(tenantId, jobId).query(UUID::class.java).list()
        // One statement per seat: this codebase deliberately avoids binding array parameters.
        ids.forEach { seatId ->
            jdbc.sql(
                """update dormancy_verdict dv set last_activity_at = (j.usage_snapshot_date - 45)::timestamp
                   from scan_job j where j.id = dv.scan_job_id and dv.scan_job_id = ? and dv.seat_id = ?""",
            ).params(jobId, seatId).update()
        }
        return ids
    }

    @Test
    fun `the at-risk filter returns exactly the seats whose row carries an at-risk projection`() {
        val (tenantId, jobId) = runFixtureScan("at-risk")
        val made = makeAtRisk(tenantId, jobId)
        val flagged = allSeats(tenantId, jobId).filter { !it["atRisk"].isNull }.map { UUID.fromString(it["seatId"].asText()) }
        val filtered = allSeats(tenantId, jobId, "atRisk=true").map { UUID.fromString(it["seatId"].asText()) }

        assertThat(flagged).describedAs("guard: the test only means something if some seats are at risk").containsAll(made)
        assertThat(filtered).containsExactlyInAnyOrderElementsOf(flagged)
    }

    @Test
    fun `an at-risk row shows the projected date`() {
        val (tenantId, jobId) = runFixtureScan("at-risk-date")
        val seatId = makeAtRisk(tenantId, jobId).first()
        val row = allSeats(tenantId, jobId).first { it["seatId"].asText() == seatId.toString() }
        val snapshot = jobs.find(tenantId, jobId)!!.usageSnapshotDate!!
        assertThat(row["atRisk"]["projectedDormantOn"].asText())
            .isEqualTo(snapshot.minusDays(45).plusDays(FixtureDomain.THRESHOLD_DAYS.toLong()).toString())
    }
```

(`allSeats(tenantId, jobId, query)` is the existing helper in `ApiTestBase`. It appends
`query` to the URL; check its signature, and pass `"atRisk=true"` the same way the existing
tests pass `"lastLoginMisleading=true"`.)

- [ ] **Step 6: Run them and watch them fail**

Run: `cd backend && ./gradlew test --tests '*SeatApiTest'`
Expected: FAIL, because the `atRisk` field doesn't exist and the filter parameter is ignored.

- [ ] **Step 7: Add the SQL predicate, the filter and the row flag**

In `ScanResultRepository`'s `private companion object`, next to `LAST_LOGIN_MISLEADING`:

```kotlin
        /** SQL twin of [com.licencereclaim.insight.AtRiskProjector]; agreement is tested in SeatApiTest. */
        const val AT_RISK = """(dv.state = 'ACTIVE' and dv.confidence = 'HIGH'
                 and dv.last_activity_at is not null and j.usage_snapshot_date is not null
                 and (dv.last_activity_at at time zone 'UTC')::date < j.usage_snapshot_date - 30)"""
```

Add `atRiskOnly: Boolean = false` as the last parameter of both `seatRows` and `seatRowCount`.
In each, next to `whereMisleading`, add:

```kotlin
        val whereAtRisk = if (atRiskOnly) " and $AT_RISK" else ""
```

and append `$whereAtRisk` right after `$whereMisleading` in the `where` clause.

In `SeatDto.kt`, add:

```kotlin
/** A projection (AI insights spec §2.2), never a verdict; never part of a savings figure. */
data class AtRiskDto(val projectedDormantOn: LocalDate, val beforeRenewal: Boolean)
```

Add `val atRisk: AtRiskDto?` to `SeatDto` after `why`. Change `fun SeatRow.toDto(currency: Currency)`
to `fun SeatRow.toDto(currency: Currency, atRisk: AtRiskDto?)`, setting `atRisk = atRisk`. Update
every caller: `grep -rn "toDto(" backend/src/main/kotlin/com/licencereclaim/api`. The CSV export
passes `null`.

In `SeatController.seatsForScan`:
- add the parameter `@RequestParam(defaultValue = "false") atRisk: Boolean`;
- pass `atRiskOnly = atRisk` to both `seatRowCount` and `seatRows`;
- inject `private val calendar: com.licencereclaim.config.BusinessCalendar` into the
  constructor;
- map the rows like this:

```kotlin
                seats = rows.map { row ->
                    val projection = AtRiskProjector.project(
                        row.state, row.confidence, row.lastActivityAt, job.thresholdDays,
                        job.usageSnapshotDate, tenant.renewalDate, calendar.today(),
                    )
                    row.toDto(tenant.currency, projection?.let { AtRiskDto(it.projectedDormantOn, it.beforeRenewal) })
                },
```

- [ ] **Step 8: Run the tests**

Run: `cd backend && ./gradlew test --tests '*SeatApiTest' --tests '*AtRiskProjectorTest' --tests '*ExportTest'`
Expected: PASS.

- [ ] **Step 9: Commit**

```bash
git add backend/src
git commit -m "Insights: at-risk projection, seat filter and row flag

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 3: Never-used new licences (predicate, filter, row flag, ids)

**Files:**
- Modify: `ScanResultRepository.kt` (`NEVER_USED` predicate; `neverUsedOnly` filter; `neverUsed` row flag; `neverUsedSeatIds`)
- Modify: `SeatDto.kt` (`neverUsed: Boolean`), `SeatController.kt` (`neverUsed` query parameter)
- Test: `backend/src/test/kotlin/com/licencereclaim/persistence/NeverUsedTest.kt` (new), `SeatApiTest.kt`

**Interfaces:**
- Produces: `ScanResultRepository.neverUsedSeatIds(tenantId: UUID, jobId: UUID): Set<UUID>`;
  `SeatRow.neverUsed: Boolean`; `SeatDto.neverUsed: Boolean`; `seatRows/seatRowCount(..., neverUsedOnly: Boolean = false)`.

- [ ] **Step 1: Write the failing repository tests**

```kotlin
package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.scan.ScanOrchestrator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Never-used licences (AI insights spec §2.3). The fixture's `ent-new-*` seats were created 10
 * days before the scan and appear in no usage report, so the grace period counts them as
 * ACTIVE: exactly the case this exists for.
 */
class NeverUsedTest(
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val results: ScanResultRepository,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {

    private fun scan(tenantId: UUID, daysAgo: Long): UUID {
        val job = orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        jobs.backdateStartedAt(job.id, Instant.now().minus(Duration.ofDays(daysAgo)))
        return job.id
    }

    private fun newHires(tenantId: UUID): Set<UUID> =
        jdbc.sql("select id from seat where tenant_id = ? and primary_email like 'ent-new-%'")
            .param(tenantId).query(UUID::class.java).set()

    @Test
    fun `a licence first seen 31 days ago on a seat with no activity at all is never-used`() {
        val tenant = tenants.create("C-never-31", "never-31.test").id
        scan(tenant, daysAgo = 31)
        val latest = scan(tenant, daysAgo = 0)
        val hires = newHires(tenant)
        assertThat(hires).describedAs("guard: fixture new hires").hasSize(3)
        assertThat(results.neverUsedSeatIds(tenant, latest)).containsExactlyInAnyOrderElementsOf(hires)
    }

    @Test
    fun `first seen 29 days ago is not flagged yet`() {
        val tenant = tenants.create("C-never-29", "never-29.test").id
        scan(tenant, daysAgo = 29)
        val latest = scan(tenant, daysAgo = 0)
        assertThat(results.neverUsedSeatIds(tenant, latest)).isEmpty()
    }

    @Test
    fun `any recorded activity clears the flag, and so does suspension`() {
        val tenant = tenants.create("C-never-act", "never-act.test").id
        scan(tenant, daysAgo = 31)
        val latest = scan(tenant, daysAgo = 0)
        val (used, suspended) = newHires(tenant).sorted().take(2)
        jdbc.sql("update dormancy_verdict set last_activity_at = now() where scan_job_id = ? and seat_id = ?").params(latest, used).update()
        jdbc.sql("update dormancy_verdict set suspended = true where scan_job_id = ? and seat_id = ?").params(latest, suspended).update()
        assertThat(results.neverUsedSeatIds(tenant, latest)).doesNotContain(used, suspended).hasSize(1)
    }

    @Test
    fun `dormant seats are never double-counted as never-used`() {
        val tenant = tenants.create("C-never-dormant", "never-dormant.test").id
        scan(tenant, daysAgo = 31)
        val latest = scan(tenant, daysAgo = 0)
        val dormant = jdbc.sql("select seat_id from dormancy_verdict where scan_job_id = ? and state = 'DORMANT'")
            .param(latest).query(UUID::class.java).set()
        assertThat(results.neverUsedSeatIds(tenant, latest)).doesNotContainAnyElementsOf(dormant)
    }
}
```

- [ ] **Step 2: Run it and watch it fail**

Run: `cd backend && ./gradlew test --tests '*NeverUsedTest'`
Expected: compilation fails, because `neverUsedSeatIds` doesn't exist.

- [ ] **Step 3: Implement the predicate and the query**

In `ScanResultRepository`'s companion object:

```kotlin
        /** Never-used licences (AI insights spec §2.3), over aliases dv, s, j. ACTIVE only: a
         *  DORMANT seat is already counted as dormant, and would otherwise be counted twice. */
        const val NEVER_USED = """(dv.state = 'ACTIVE' and not dv.suspended and dv.last_activity_at is null
                 and not exists (select 1 from seat_activity a
                                 where a.scan_job_id = dv.scan_job_id and a.seat_id = dv.seat_id and a.last_active_at is not null)
                 and exists (select 1 from seat_licence sl
                             where sl.scan_job_id = dv.scan_job_id and sl.seat_id = dv.seat_id
                               and (select min(j2.started_at) from seat_licence sl2 join scan_job j2 on j2.id = sl2.scan_job_id
                                    where sl2.tenant_id = dv.tenant_id and sl2.seat_id = sl.seat_id and sl2.sku_id = sl.sku_id)
                                   <= j.started_at - interval '30 days'))"""
```

Add the method:

```kotlin
    fun neverUsedSeatIds(tenantId: UUID, jobId: UUID): Set<UUID> =
        jdbc.sql(
            """select dv.seat_id from dormancy_verdict dv
               join seat s on s.id = dv.seat_id and s.tenant_id = dv.tenant_id
               join scan_job j on j.id = dv.scan_job_id and j.tenant_id = dv.tenant_id
               where dv.tenant_id = ? and dv.scan_job_id = ? and $NEVER_USED""",
        ).params(tenantId, jobId).query(UUID::class.java).set()
```

- [ ] **Step 4: Run the repository tests and see them pass**

Run: `cd backend && ./gradlew test --tests '*NeverUsedTest'`
Expected: PASS.

- [ ] **Step 5: Write a failing API test for the filter and the flag**

In `SeatApiTest.kt`:

```kotlin
    @Test
    fun `the never-used filter and row flag agree`() {
        val (tenantId, _) = runFixtureScan("never-used-api")
        jobs.backdateStartedAt(jobs.latest(tenantId)!!.id, java.time.Instant.now().minus(java.time.Duration.ofDays(31)))
        val latest = orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY).id
        val flagged = allSeats(tenantId, latest).filter { it["neverUsed"].asBoolean() }.map { it["seatId"].asText() }
        val filtered = allSeats(tenantId, latest, "neverUsed=true").map { it["seatId"].asText() }
        assertThat(flagged).hasSize(3)
        assertThat(filtered).containsExactlyInAnyOrderElementsOf(flagged)
    }
```

- [ ] **Step 6: Run it and watch it fail**

Run: `cd backend && ./gradlew test --tests '*SeatApiTest'`
Expected: FAIL, because the `neverUsed` field is missing.

- [ ] **Step 7: Add the filter and the flag**

In `seatRows`:
- add `coalesce($NEVER_USED, false) as never_used` to the select, after `last_login_misleading`;
- add `neverUsed = rs.getBoolean("never_used"),` to the `BaseSeatRow` mapping and
  `val neverUsed: Boolean` to `BaseSeatRow`;
- add `neverUsed = row.neverUsed,` to the `SeatRow` construction, and
  `/** [ScanResultRepository.NEVER_USED]. */ val neverUsed: Boolean,` as the last field of
  `SeatRow`.

In both `seatRows` and `seatRowCount`:
- add the parameter `neverUsedOnly: Boolean = false`;
- add `val whereNeverUsed = if (neverUsedOnly) " and $NEVER_USED" else ""`, appended after
  `$whereAtRisk`.

In `SeatDto`:
- add `val neverUsed: Boolean,` after `atRisk`, with `neverUsed = neverUsed,` in `toDto`.

In `SeatController.seatsForScan`:
- add `@RequestParam(defaultValue = "false") neverUsed: Boolean`, passed as
  `neverUsedOnly = neverUsed` to both repository calls.

- [ ] **Step 8: Run the tests**

Run: `cd backend && ./gradlew test --tests '*SeatApiTest' --tests '*NeverUsedTest' --tests '*ExportTest'`
Expected: PASS.

- [ ] **Step 9: Commit**

```bash
git add backend/src
git commit -m "Insights: never-used new licences (predicate, filter, flag)

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 4: Pricing any seat's licences, and the renewal planner's at-risk group

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/insight/InsightPricing.kt`
- Modify: `api/dto/RenewalPlanDto.kt`, `api/RenewalPlanController.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/api/RenewalPlanApiTest.kt`

**Interfaces:**
- Consumes: `AtRiskProjector` (Task 2), `PricingEngine.price(seatId, skuId, currency, overrides, listPrices, asOf)`, `SkuPriceRepository.overrides(tenantId)`, `SkuPriceRepository.listPrices(currency, asOf)`, `ScanResultRepository.seatLicenceSkus(tenantId, jobId)`, `BusinessCalendar.today()`.
- Produces:
  - `@Component class InsightPricing { fun licences(tenant: Tenant, jobId: UUID, seatIds: Set<UUID>): Map<UUID, List<PricedLicence>> }`;
  - `data class AtRiskGroupDto(val seatCount: Int, val monthlyTotal: MoneyDto?, val unpricedLicenceCount: Int, val seats: List<AtRiskSeatDto>)`;
  - `data class AtRiskSeatDto(val seatId: UUID, val primaryEmail: String, val projectedDormantOn: LocalDate, val monthly: MoneyDto?)`;
  - `RenewalPlanDto.atRiskBeforeRenewal: AtRiskGroupDto?`.

- [ ] **Step 1: Write the failing API test**

In `RenewalPlanApiTest.kt`, reuse the file's existing helper that declares an annual plan with a
future renewal date, and add:

```kotlin
    @Test
    fun `seats likely unused by renewal are a separate group, never added to the releasable total`() {
        val (tenantId, jobId) = runFixtureScan("renewal-at-risk")
        val renewal = FixtureDomain.TODAY.plusDays(200)
        tenants.updatePlan(tenantId, com.licencereclaim.savings.PlanType.ANNUAL_COMMITMENT, renewal)
        jdbc.sql(
            """update dormancy_verdict dv set last_activity_at = (j.usage_snapshot_date - 45)::timestamp
               from scan_job j where j.id = dv.scan_job_id and dv.scan_job_id = ?
               and dv.seat_id in (select seat_id from dormancy_verdict where scan_job_id = ? and state = 'ACTIVE'
                                  and confidence = 'HIGH' and last_activity_at is not null order by seat_id limit 2)""",
        ).params(jobId, jobId).update()
        val before = plan(tenantId, jobId)

        assertThat(before["atRiskBeforeRenewal"]["seatCount"].asInt()).isEqualTo(2)
        assertThat(before["atRiskBeforeRenewal"]["seats"][0]["projectedDormantOn"].asText()).isNotBlank()
        val savingsTotal = savings(tenantId, jobId)["realisableAtRenewal"]["minorUnits"].asLong()
        assertThat(before["atRenewalTotal"]["minorUnits"].asLong()).isEqualTo(savingsTotal)
    }
```

`plan(...)` and `savings(...)` are small helpers doing a `mockMvc.get` with
`sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId)` and returning the parsed JSON. If the
file doesn't have them yet, add them in its existing style. The fixture scan runs with
`FixtureDomain.TODAY`, while `calendar.today()` is the real date. That's why the renewal date is
200 days out: the plan must be READY today, not only on the fixture's date. Adjust it if the
existing tests use a fixed clock bean.

- [ ] **Step 2: Run it and watch it fail**

Run: `cd backend && ./gradlew test --tests '*RenewalPlanApiTest'`
Expected: FAIL, because `atRiskBeforeRenewal` is missing.

- [ ] **Step 3: Implement `InsightPricing`**

```kotlin
package com.licencereclaim.insight

import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.pricing.PricedLicence
import com.licencereclaim.pricing.PricingEngine
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Prices the licences of seats that have no `savings_line` (ACTIVE seats: at-risk and
 * never-used), through the same [PricingEngine], overrides and list prices as everything else.
 * So a figure here can never disagree with the dashboard's rules (Rule 3).
 */
@Component
class InsightPricing(
    private val results: ScanResultRepository,
    private val prices: SkuPriceRepository,
    private val engine: PricingEngine,
    private val calendar: BusinessCalendar,
) {
    fun licences(tenant: Tenant, jobId: UUID, seatIds: Set<UUID>): Map<UUID, List<PricedLicence>> {
        if (seatIds.isEmpty()) return emptyMap()
        val asOf = calendar.today()
        val overrides = prices.overrides(tenant.id)
        val listPrices = prices.listPrices(tenant.currency, asOf)
        return results.seatLicenceSkus(tenant.id, jobId)
            .filterKeys { it in seatIds }
            .mapValues { (seatId, skus) -> skus.map { engine.price(seatId, it, tenant.currency, overrides, listPrices, asOf) } }
    }
}
```

- [ ] **Step 4: Add the DTOs and wire the controller**

In `RenewalPlanDto.kt`:

```kotlin
/** Seats projected to go unused by the renewal date (AI insights spec §2.2). A projection:
 *  deliberately NOT part of [RenewalPlanDto.atRenewalTotal]. */
data class AtRiskGroupDto(
    val seatCount: Int,
    val monthlyTotal: MoneyDto?,
    val unpricedLicenceCount: Int,
    val seats: List<AtRiskSeatDto>,
)

data class AtRiskSeatDto(val seatId: UUID, val primaryEmail: String, val projectedDormantOn: LocalDate, val monthly: MoneyDto?)
```

Add `val atRiskBeforeRenewal: AtRiskGroupDto? = null,` as the last field of `RenewalPlanDto`.

In `RenewalPlanController`:
- inject `private val pricing: InsightPricing`;
- in `build(...)`, after `val plan = ...`, compute:

```kotlin
        val atRiskGroup = if (plan.state != RenewalPlanState.READY) null else {
            val today = calendar.today()
            val projections = results.verdicts(tenant.id, job.id).mapNotNull { v ->
                AtRiskProjector.project(v.state, v.confidence, v.lastActivityAt, v.thresholdDays, job.usageSnapshotDate, tenant.renewalDate, today)
                    ?.takeIf { it.beforeRenewal }?.let { v.seatId to it }
            }.toMap()
            val priced = pricing.licences(tenant, job.id, projections.keys)
            val seatsDto = projections.entries.sortedBy { it.value.projectedDormantOn }.map { (seatId, risk) ->
                val lines = priced[seatId].orEmpty().mapNotNull { it.monthlyAmount }
                AtRiskSeatDto(
                    seatId, emails[seatId] ?: "", risk.projectedDormantOn,
                    lines.takeIf { it.isNotEmpty() }?.reduce { a, b -> a + b }?.let { MoneyDto(it.minorUnits, it.currency) },
                )
            }
            val all = priced.values.flatten()
            val pricedAmounts = all.mapNotNull { it.monthlyAmount }
            AtRiskGroupDto(
                seatCount = projections.size,
                monthlyTotal = pricedAmounts.takeIf { it.isNotEmpty() }?.reduce { a, b -> a + b }?.let { MoneyDto(it.minorUnits, it.currency) },
                unpricedLicenceCount = all.count { it.monthlyAmount == null },
                seats = seatsDto,
            ).takeIf { it.seatCount > 0 }
        }
```

Move `val emails = seats.emails(tenant.id)` above this block. Add
`atRiskBeforeRenewal = atRiskGroup,` to the `RenewalPlanDto(...)` call. The PENDING early return
keeps the default `null`.

- [ ] **Step 5: Run the tests**

Run: `cd backend && ./gradlew test --tests '*RenewalPlanApiTest'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src
git commit -m "Insights: renewal planner group for seats likely unused by renewal

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 5: Brief facts (`BriefModel.kt`, `BriefFactsBuilder`)

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/insight/BriefModel.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/insight/BriefFactsBuilder.kt`
- Create: `backend/src/test/kotlin/com/licencereclaim/insight/BriefFactsBuilderTest.kt`

**Interfaces:**
- Consumes: `SeatSavings` (`com.licencereclaim.savings`), `AiSeatRecord` / `AiSeatVerdict`, `PricedLicence`, `PlanType`, `Currency`, `Money`.
- Produces (every later task uses these exact names):

```kotlin
enum class BriefActionKind { SUSPENDED_STILL_LICENSED, DORMANT_ENABLED, UNUSED_AI_ADDONS, NEVER_USED_LICENCES,
    AT_RISK_BEFORE_RENEWAL, ADMINS_WITHOUT_2SV, DECLARE_PLAN, PRICE_MISSING, SCAN_INCOMPLETE }
enum class FigureUnit { COUNT, MONEY_MONTHLY }
enum class FigureProvenance { MEASURED, LIST_PRICE_ESTIMATE, ADMIN_DECLARED, PROJECTION }
data class BriefFigure(val value: Long, val unit: FigureUnit, val currency: Currency?, val provenance: FigureProvenance, val display: String)
data class BriefLink(val view: String, val seatsFilter: String? = null)
data class BriefAction(val id: String, val kind: BriefActionKind, val figures: List<BriefFigure>, val link: BriefLink?)
data class BriefFacts(val currency: Currency, val planType: PlanType, val renewalDate: LocalDate?,
    val realisableAtRenewalOnly: Boolean, val actions: List<BriefAction>)
data class BriefInputs(val currency: Currency, val planType: PlanType, val renewalDate: LocalDate?, val scanPartial: Boolean,
    val seatSavings: List<SeatSavings>, val aiSeats: List<AiSeatRecord>, val neverUsed: List<List<PricedLicence>>,
    val atRiskBeforeRenewal: List<List<PricedLicence>>, val adminsWithout2sv: Int, val unpricedSeatCount: Int)
object BriefFactsBuilder { const val MAX_ACTIONS = 5; fun build(inputs: BriefInputs): BriefFacts }
```

For a figure, `value` is the count, or minor units for money. `display` is exactly what the
template writes and what the model is told to copy: counts as `"7"`, money as
`Money.format()` (`"1234.56 EUR"`).

- [ ] **Step 1: Write the failing tests**

```kotlin
package com.licencereclaim.insight

import com.licencereclaim.ai.AiSeatVerdict
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.dormancy.DormancyVerdict
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.AiSeatRecord
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricedLicence
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SeatSavings
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID

class BriefFactsBuilderTest {
    private val eur = Currency.EUR
    private fun line(minor: Long?, prov: PriceProvenance = PriceProvenance.LIST_PRICE_ESTIMATE) =
        PricedLicence(UUID.randomUUID(), "sku", minor?.let { Money(it, eur) }, if (minor == null) PriceProvenance.UNPRICED else prov)
    private fun dormant(suspended: Boolean, minor: Long?) = SeatSavings(
        DormancyVerdict(UUID.randomUUID(), DormancyState.DORMANT, null, 200, 90, null, Confidence.HIGH, suspended),
        listOf(line(minor)),
    )
    private fun inputs(
        seatSavings: List<SeatSavings> = emptyList(), plan: PlanType = PlanType.FLEXIBLE,
        admins: Int = 0, partial: Boolean = false, unpriced: Int = 0,
        aiSeats: List<AiSeatRecord> = emptyList(), neverUsed: List<List<PricedLicence>> = emptyList(),
        atRisk: List<List<PricedLicence>> = emptyList(),
    ) = BriefInputs(eur, plan, null, partial, seatSavings, aiSeats, neverUsed, atRisk, admins, unpriced)

    @Test fun `admins without 2-step verification come first whatever the money`() {
        val facts = BriefFactsBuilder.build(inputs(seatSavings = listOf(dormant(false, 99_999)), admins = 1))
        assertThat(facts.actions.map { it.kind }).startsWith(BriefActionKind.ADMINS_WITHOUT_2SV, BriefActionKind.DORMANT_ENABLED)
    }

    @Test fun `money actions are ordered by monthly sum, descending`() {
        val facts = BriefFactsBuilder.build(inputs(seatSavings = listOf(dormant(true, 1_000), dormant(false, 5_000))))
        assertThat(facts.actions.map { it.kind }).containsExactly(BriefActionKind.DORMANT_ENABLED, BriefActionKind.SUSPENDED_STILL_LICENSED)
    }

    @Test fun `equal sums fall back to the kind order`() {
        val facts = BriefFactsBuilder.build(inputs(seatSavings = listOf(dormant(true, 1_000), dormant(false, 1_000))))
        assertThat(facts.actions.map { it.kind }).containsExactly(BriefActionKind.SUSPENDED_STILL_LICENSED, BriefActionKind.DORMANT_ENABLED)
    }

    @Test fun `missing inputs and an incomplete scan come last, and zero counts are dropped`() {
        val facts = BriefFactsBuilder.build(inputs(seatSavings = listOf(dormant(false, 100)), plan = PlanType.UNKNOWN, partial = true, unpriced = 3))
        assertThat(facts.actions.map { it.kind }).containsExactly(
            BriefActionKind.DORMANT_ENABLED, BriefActionKind.DECLARE_PLAN, BriefActionKind.PRICE_MISSING, BriefActionKind.SCAN_INCOMPLETE,
        )
    }

    @Test fun `at most five actions, with ids a1 to a5 in rank order`() {
        val facts = BriefFactsBuilder.build(inputs(
            seatSavings = listOf(dormant(true, 1), dormant(false, 2)), admins = 1, plan = PlanType.UNKNOWN, partial = true, unpriced = 1,
            neverUsed = listOf(listOf(line(3))),
        ))
        assertThat(facts.actions).hasSize(5)
        assertThat(facts.actions.map { it.id }).containsExactly("a1", "a2", "a3", "a4", "a5")
    }

    @Test fun `a plan other than flexible means realisable at renewal only`() {
        assertThat(BriefFactsBuilder.build(inputs(plan = PlanType.UNKNOWN)).realisableAtRenewalOnly).isTrue()
        assertThat(BriefFactsBuilder.build(inputs(plan = PlanType.ANNUAL_COMMITMENT)).realisableAtRenewalOnly).isTrue()
        assertThat(BriefFactsBuilder.build(inputs(plan = PlanType.FLEXIBLE)).realisableAtRenewalOnly).isFalse()
    }

    @Test fun `at-risk figures are marked as projections`() {
        val facts = BriefFactsBuilder.build(inputs(atRisk = listOf(listOf(line(2_530)))))
        val action = facts.actions.single()
        assertThat(action.kind).isEqualTo(BriefActionKind.AT_RISK_BEFORE_RENEWAL)
        assertThat(action.figures.map { it.provenance }).containsOnly(FigureProvenance.PROJECTION)
    }

    @Test fun `money figures use the list-price label when any line is a list-price estimate`() {
        val mixed = SeatSavings(
            DormancyVerdict(UUID.randomUUID(), DormancyState.DORMANT, null, 200, 90, null, Confidence.HIGH, false),
            listOf(line(100, PriceProvenance.ADMIN_DECLARED), line(200, PriceProvenance.LIST_PRICE_ESTIMATE)),
        )
        val money = BriefFactsBuilder.build(inputs(seatSavings = listOf(mixed))).actions.single().figures.single { it.unit == FigureUnit.MONEY_MONTHLY }
        assertThat(money.provenance).isEqualTo(FigureProvenance.LIST_PRICE_ESTIMATE)
        assertThat(money.value).isEqualTo(300)
        assertThat(money.display).isEqualTo("3.00 EUR")
    }

    @Test fun `an action whose seats are all unpriced carries a count and no money`() {
        val action = BriefFactsBuilder.build(inputs(seatSavings = listOf(dormant(false, null)))).actions.single()
        assertThat(action.figures.map { it.unit }).containsExactly(FigureUnit.COUNT)
    }

    @Test fun `unused AI add-ons count only no-activity verdicts`() {
        fun ai(v: AiSeatVerdict) = AiSeatRecord(UUID.randomUUID(), "x@y.test", "p", "sku", "Gemini", v, null, 0, null, 2_000, eur, PriceProvenance.ADMIN_DECLARED)
        val facts = BriefFactsBuilder.build(inputs(aiSeats = listOf(ai(AiSeatVerdict.NO_ACTIVITY_IN_APPS), ai(AiSeatVerdict.IN_USE))))
        assertThat(facts.actions.single().figures.first().value).isEqualTo(1)
    }

    @Test fun `a clean domain has no actions`() {
        assertThat(BriefFactsBuilder.build(inputs()).actions).isEmpty()
    }
}
```

- [ ] **Step 2: Run it and watch it fail**

Run: `cd backend && ./gradlew test --tests '*BriefFactsBuilderTest'`
Expected: compilation fails.

- [ ] **Step 3: Write `BriefModel.kt`** with exactly the declarations in the Interfaces block
above, each with a one-line KDoc. `BriefFacts`'s KDoc says: "Aggregate only: no field may ever
hold an email, a Google id, an org unit or a seat id (spec §3.1; enforced by
`BriefPromptPrivacyTest`)."

- [ ] **Step 4: Implement the builder**

```kotlin
package com.licencereclaim.insight

import com.licencereclaim.ai.AiSeatVerdict
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricedLicence
import com.licencereclaim.savings.PlanType

/** Pure. Builds and ranks the brief's actions (AI insights spec §2.4). Code decides; AI only words it. */
object BriefFactsBuilder {
    const val MAX_ACTIONS = 5
    private val TRAILING = listOf(BriefActionKind.DECLARE_PLAN, BriefActionKind.PRICE_MISSING, BriefActionKind.SCAN_INCOMPLETE)

    fun build(inputs: BriefInputs): BriefFacts {
        val c = inputs.currency
        val dormant = inputs.seatSavings.filter { it.verdict.state == DormancyState.DORMANT }
        val candidates = listOfNotNull(
            moneyAction(BriefActionKind.SUSPENDED_STILL_LICENSED, dormant.filter { it.verdict.suspended }.map { it.licences }, c, false, BriefLink("seats", "DORMANT")),
            moneyAction(BriefActionKind.DORMANT_ENABLED, dormant.filter { !it.verdict.suspended }.map { it.licences }, c, false, BriefLink("seats", "DORMANT")),
            aiAction(inputs, c),
            moneyAction(BriefActionKind.NEVER_USED_LICENCES, inputs.neverUsed, c, false, BriefLink("seats", "NEVER_USED")),
            moneyAction(BriefActionKind.AT_RISK_BEFORE_RENEWAL, inputs.atRiskBeforeRenewal, c, true, BriefLink("seats", "AT_RISK")),
            countAction(BriefActionKind.ADMINS_WITHOUT_2SV, inputs.adminsWithout2sv, BriefLink("security")),
            if (inputs.planType == PlanType.UNKNOWN) Candidate(BriefActionKind.DECLARE_PLAN, emptyList(), BriefLink("settings"), 0) else null,
            countAction(BriefActionKind.PRICE_MISSING, inputs.unpricedSeatCount, BriefLink("settings")),
            if (inputs.scanPartial) Candidate(BriefActionKind.SCAN_INCOMPLETE, emptyList(), null, 0) else null,
        )
        val ranked = candidates.sortedWith(
            compareBy<Candidate> { rankBand(it.kind) }
                .thenByDescending { it.moneyMinor }
                .thenBy { it.kind.ordinal },
        ).take(MAX_ACTIONS)
        return BriefFacts(
            currency = c,
            planType = inputs.planType,
            renewalDate = inputs.renewalDate,
            realisableAtRenewalOnly = inputs.planType != PlanType.FLEXIBLE,
            actions = ranked.mapIndexed { i, cand -> BriefAction("a${i + 1}", cand.kind, cand.figures, cand.link) },
        )
    }

    private data class Candidate(val kind: BriefActionKind, val figures: List<BriefFigure>, val link: BriefLink?, val moneyMinor: Long)

    /** 0 = security first, 1 = money, 2 = missing inputs and incomplete scan last. */
    private fun rankBand(kind: BriefActionKind) = when (kind) {
        BriefActionKind.ADMINS_WITHOUT_2SV -> 0
        in TRAILING -> 2
        else -> 1
    }

    private fun count(n: Int, provenance: FigureProvenance) = BriefFigure(n.toLong(), FigureUnit.COUNT, null, provenance, n.toString())

    private fun countAction(kind: BriefActionKind, n: Int, link: BriefLink) =
        if (n <= 0) null else Candidate(kind, listOf(count(n, FigureProvenance.MEASURED)), link, 0)

    private fun moneyAction(kind: BriefActionKind, seats: List<List<PricedLicence>>, c: Currency, projection: Boolean, link: BriefLink): Candidate? {
        if (seats.isEmpty()) return null
        val priced = seats.flatten().filter { it.monthlyAmount != null }
        val countProv = if (projection) FigureProvenance.PROJECTION else FigureProvenance.MEASURED
        val figures = mutableListOf(count(seats.size, countProv))
        var minor = 0L
        if (priced.isNotEmpty()) {
            val total = priced.fold(Money.zero(c)) { acc, l -> acc + l.monthlyAmount!! }
            minor = total.minorUnits
            val prov = when {
                projection -> FigureProvenance.PROJECTION
                priced.any { it.provenance == PriceProvenance.LIST_PRICE_ESTIMATE } -> FigureProvenance.LIST_PRICE_ESTIMATE
                else -> FigureProvenance.ADMIN_DECLARED
            }
            figures += BriefFigure(total.minorUnits, FigureUnit.MONEY_MONTHLY, c, prov, total.format())
        }
        return Candidate(kind, figures, link, minor)
    }

    private fun aiAction(inputs: BriefInputs, c: Currency): Candidate? {
        val unused = inputs.aiSeats.filter { it.verdict == AiSeatVerdict.NO_ACTIVITY_IN_APPS }
        if (unused.isEmpty()) return null
        val lines = unused.map { r ->
            listOf(PricedLicence(r.seatId, r.skuId, r.monthlyAmountMinor?.let { Money(it, r.currency) }, r.provenance))
        }
        return moneyAction(BriefActionKind.UNUSED_AI_ADDONS, lines, c, false, BriefLink("ai"))
    }
}
```

- [ ] **Step 5: Run the tests**

Run: `cd backend && ./gradlew test --tests '*BriefFactsBuilderTest'`
Expected: PASS. If `PricedLicence`'s `init` check trips on an AI record whose provenance is
UNPRICED but has an amount, that's a data bug: fix the test data, not the check.

- [ ] **Step 6: Commit**

```bash
git add backend/src
git commit -m "Insights: brief facts model and deterministic ranking

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 6: `TemplateBriefWriter` and `BriefValidator`

**Files:**
- Create: `insight/TemplateBriefWriter.kt`, `insight/BriefValidator.kt` (plus `BriefText` types added to `BriefModel.kt`)
- Create: `backend/src/test/kotlin/com/licencereclaim/insight/TemplateBriefWriterTest.kt`, `BriefValidatorTest.kt`

**Interfaces:**
- Consumes: `BriefFacts`, `BriefAction`, `BriefFigure` (Task 5).
- Produces (add to `BriefModel.kt`):

```kotlin
data class BriefActionText(val id: String, val title: String, val body: String)
data class BriefText(val headline: String, val actions: List<BriefActionText>)
enum class WrittenBy { AI, TEMPLATE }
fun interface BriefWriter { fun write(facts: BriefFacts): BriefText }
enum class RejectReason { UNKNOWN_ID, MISSING_ID, DUPLICATE_ID, TOO_LONG, UNKNOWN_NUMBER, EMAIL, PROMISES_NOW }
object TemplateBriefWriter : BriefWriter { const val CLEAN_HEADLINE = "Nothing needs doing this week" }
object BriefValidator { const val HEADLINE_MAX = 120; const val TITLE_MAX = 80; const val BODY_MAX = 280
    fun validate(facts: BriefFacts, text: BriefText): RejectReason? }
```

- [ ] **Step 1: Write the failing template test**

```kotlin
package com.licencereclaim.insight

import com.licencereclaim.money.Currency
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class TemplateBriefWriterTest {
    private fun money(minor: Long, display: String, prov: FigureProvenance = FigureProvenance.LIST_PRICE_ESTIMATE) =
        BriefFigure(minor, FigureUnit.MONEY_MONTHLY, Currency.EUR, prov, display)
    private fun count(n: Long, prov: FigureProvenance = FigureProvenance.MEASURED) = BriefFigure(n, FigureUnit.COUNT, null, prov, n.toString())
    private fun facts(vararg actions: BriefAction, atRenewalOnly: Boolean = false) =
        BriefFacts(Currency.EUR, PlanType.FLEXIBLE, null, atRenewalOnly, actions.toList())

    @Test fun `every kind renders, passes its own validator, and uses no pronoun`() {
        BriefActionKind.entries.forEach { kind ->
            val figs = when (kind) {
                BriefActionKind.DECLARE_PLAN, BriefActionKind.SCAN_INCOMPLETE -> emptyList()
                BriefActionKind.ADMINS_WITHOUT_2SV, BriefActionKind.PRICE_MISSING -> listOf(count(2))
                BriefActionKind.AT_RISK_BEFORE_RENEWAL -> listOf(count(3, FigureProvenance.PROJECTION), money(7590, "75.90 EUR", FigureProvenance.PROJECTION))
                else -> listOf(count(7), money(12_345, "123.45 EUR"))
            }
            val f = facts(BriefAction("a1", kind, figs, null), atRenewalOnly = true)
            val text = TemplateBriefWriter.write(f)
            assertThat(BriefValidator.validate(f, text)).describedAs(kind.name).isNull()
            assertThat(text.actions.single().body).doesNotContainPattern("\\b(he|she|his|her|him)\\b")
        }
    }

    @Test fun `a clean domain gets the fixed message`() {
        assertThat(TemplateBriefWriter.write(facts()).headline).isEqualTo(TemplateBriefWriter.CLEAN_HEADLINE)
    }

    @Test fun `at renewal only never says now`() {
        val f = facts(BriefAction("a1", BriefActionKind.DORMANT_ENABLED, listOf(count(7), money(100, "1.00 EUR")), null), atRenewalOnly = true)
        assertThat(TemplateBriefWriter.write(f).actions.single().body).containsIgnoringCase("at renewal").doesNotContainIgnoringCase("now")
    }
}
```

- [ ] **Step 2: Write the failing validator tests**

```kotlin
package com.licencereclaim.insight

import com.licencereclaim.money.Currency
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class BriefValidatorTest {
    private val dormant = BriefAction("a1", BriefActionKind.DORMANT_ENABLED, listOf(
        BriefFigure(7, FigureUnit.COUNT, null, FigureProvenance.MEASURED, "7"),
        BriefFigure(120_000, FigureUnit.MONEY_MONTHLY, Currency.EUR, FigureProvenance.LIST_PRICE_ESTIMATE, "1200.00 EUR"),
    ), BriefLink("seats", "DORMANT"))
    private val admins = BriefAction("a2", BriefActionKind.ADMINS_WITHOUT_2SV, listOf(
        BriefFigure(2, FigureUnit.COUNT, null, FigureProvenance.MEASURED, "2"),
    ), BriefLink("security"))
    private fun facts(atRenewalOnly: Boolean = false) = BriefFacts(Currency.EUR, PlanType.FLEXIBLE, null, atRenewalOnly, listOf(dormant, admins))
    private fun text(
        headline: String = "Two things to act on",
        a1: String = "7 inactive seats cost 1,200.00 EUR a month.",
        a2: String = "2 admins have no 2-step verification.",
        ids: List<String> = listOf("a1", "a2"),
    ) = BriefText(headline, ids.mapIndexed { i, id -> BriefActionText(id, "Title", if (i == 0) a1 else a2) })

    @Test fun `a faithful text passes`() { assertThat(BriefValidator.validate(facts(), text())).isNull() }

    @Test fun `money formatted differently still matches`() {
        listOf("€1,200.00", "1.200 €", "EUR 1200", "1200", "1 200 EUR").forEach {
            assertThat(BriefValidator.validate(facts(), text(a1 = "7 seats cost $it a month."))).describedAs(it).isNull()
        }
    }

    @Test fun `the 2 in 2-step verification is not a figure`() {
        assertThat(BriefValidator.validate(facts(), text(a2 = "2 admins have no 2-step verification (2SV)."))).isNull()
    }

    @Test fun `an invented number is rejected`() {
        assertThat(BriefValidator.validate(facts(), text(a1 = "8 inactive seats cost 1,200.00 EUR."))).isEqualTo(RejectReason.UNKNOWN_NUMBER)
    }

    @Test fun `a real number on the wrong action is rejected`() {
        assertThat(BriefValidator.validate(facts(), text(a2 = "7 admins have no 2-step verification."))).isEqualTo(RejectReason.UNKNOWN_NUMBER)
    }

    @Test fun `a headline number must belong to some action`() {
        assertThat(BriefValidator.validate(facts(), text(headline = "9 things to do"))).isEqualTo(RejectReason.UNKNOWN_NUMBER)
        assertThat(BriefValidator.validate(facts(), text(headline = "7 seats to review"))).isNull()
    }

    @Test fun `missing, duplicate and unknown ids are rejected`() {
        assertThat(BriefValidator.validate(facts(), text(ids = listOf("a1")))).isEqualTo(RejectReason.MISSING_ID)
        assertThat(BriefValidator.validate(facts(), text(ids = listOf("a1", "a1")))).isEqualTo(RejectReason.DUPLICATE_ID)
        assertThat(BriefValidator.validate(facts(), text(ids = listOf("a1", "a9")))).isEqualTo(RejectReason.UNKNOWN_ID)
    }

    @Test fun `an email address is rejected`() {
        assertThat(BriefValidator.validate(facts(), text(a1 = "7 seats, e.g. anna@example.com, cost 1200 EUR."))).isEqualTo(RejectReason.EMAIL)
    }

    @Test fun `over-length text is rejected`() {
        assertThat(BriefValidator.validate(facts(), text(headline = "x".repeat(121)))).isEqualTo(RejectReason.TOO_LONG)
        assertThat(BriefValidator.validate(facts(), text(a1 = "x".repeat(281)))).isEqualTo(RejectReason.TOO_LONG)
    }

    @Test fun `now is rejected on a money action when savings are realisable at renewal only`() {
        assertThat(BriefValidator.validate(facts(atRenewalOnly = true), text(a1 = "Release 7 seats now to save 1200 EUR.")))
            .isEqualTo(RejectReason.PROMISES_NOW)
        assertThat(BriefValidator.validate(facts(atRenewalOnly = false), text(a1 = "Release 7 seats now to save 1200 EUR."))).isNull()
    }
}
```

- [ ] **Step 3: Run both and watch them fail**

Run: `cd backend && ./gradlew test --tests '*TemplateBriefWriterTest' --tests '*BriefValidatorTest'`
Expected: compilation fails.

- [ ] **Step 4: Add the text types to `BriefModel.kt`** exactly as in the Interfaces block.

- [ ] **Step 5: Implement the validator**

```kotlin
package com.licencereclaim.insight

import java.math.BigDecimal

/**
 * Checks model output against the facts it was given (AI insights spec §3.2). Any rejection
 * means the template is used instead. Bedrock can't enforce a schema for Opus 5, so this is the
 * whole guarantee.
 */
object BriefValidator {
    const val HEADLINE_MAX = 120
    const val TITLE_MAX = 80
    const val BODY_MAX = 280

    private val NUMBER = Regex("\\d+(?:[.,\\u00A0 ]\\d+)*")
    private val EMAIL = Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")
    private val NOW = Regex("\\b(now|this month|immediately|today)\\b", RegexOption.IGNORE_CASE)
    /** Phrases whose digits are not figures. */
    private val IGNORED = Regex("2-step|2sv|two-step", RegexOption.IGNORE_CASE)
    private val MONEY_KINDS = setOf(
        BriefActionKind.SUSPENDED_STILL_LICENSED, BriefActionKind.DORMANT_ENABLED,
        BriefActionKind.UNUSED_AI_ADDONS, BriefActionKind.NEVER_USED_LICENCES,
    )

    fun validate(facts: BriefFacts, text: BriefText): RejectReason? {
        val known = facts.actions.associateBy { it.id }
        val ids = text.actions.map { it.id }
        if (ids.any { it !in known }) return RejectReason.UNKNOWN_ID
        if (ids.size != ids.toSet().size) return RejectReason.DUPLICATE_ID
        if (ids.toSet() != known.keys) return RejectReason.MISSING_ID
        if (text.headline.length > HEADLINE_MAX || text.actions.any { it.title.length > TITLE_MAX || it.body.length > BODY_MAX }) {
            return RejectReason.TOO_LONG
        }
        val all = listOf(text.headline) + text.actions.flatMap { listOf(it.title, it.body) }
        if (all.any { EMAIL.containsMatchIn(it) }) return RejectReason.EMAIL

        val allowedAll = facts.actions.flatMap { allowed(facts, it) }.toSet()
        if (!numbersIn(text.headline).all { it matchesAny allowedAll }) return RejectReason.UNKNOWN_NUMBER
        for (a in text.actions) {
            val action = known.getValue(a.id)
            val allowed = allowed(facts, action)
            if (!numbersIn(a.title + " " + a.body).all { it matchesAny allowed }) return RejectReason.UNKNOWN_NUMBER
            if (facts.realisableAtRenewalOnly && action.kind in MONEY_KINDS && NOW.containsMatchIn(a.title + " " + a.body)) {
                return RejectReason.PROMISES_NOW
            }
        }
        return null
    }

    private fun allowed(facts: BriefFacts, action: BriefAction): Set<BigDecimal> {
        val values = action.figures.map {
            if (it.unit == FigureUnit.MONEY_MONTHLY) BigDecimal.valueOf(it.value, 2) else BigDecimal.valueOf(it.value)
        }
        val dates = listOfNotNull(facts.renewalDate).flatMap {
            listOf(it.dayOfMonth, it.monthValue, it.year).map { n -> BigDecimal.valueOf(n.toLong()) }
        }
        return (values + dates).toSet()
    }

    private fun numbersIn(s: String): List<String> = NUMBER.findAll(IGNORED.replace(s, " ")).map { it.value }.toList()

    /** A token matches if any reasonable reading of its separators gives an allowed value. */
    private infix fun String.matchesAny(allowed: Set<BigDecimal>): Boolean {
        val compact = replace(" ", "").replace(" ", "")
        val readings = listOfNotNull(
            compact.replace(",", "").toBigDecimalOrNull(),                  // 1,200.00
            compact.replace(".", "").replace(",", ".").toBigDecimalOrNull(), // 1.200,00
        )
        return readings.any { r -> allowed.any { it.compareTo(r) == 0 } }
    }
}
```

- [ ] **Step 6: Implement the template**

```kotlin
package com.licencereclaim.insight

/** The brief without a model: always correct, used when AI is off, fails or is rejected. */
object TemplateBriefWriter : BriefWriter {
    const val CLEAN_HEADLINE = "Nothing needs doing this week"

    override fun write(facts: BriefFacts): BriefText {
        if (facts.actions.isEmpty()) return BriefText(CLEAN_HEADLINE, emptyList())
        val headline = if (facts.actions.size == 1) "One thing to look at" else "${facts.actions.size} things to look at"
        return BriefText(headline, facts.actions.map { a -> BriefActionText(a.id, title(a), body(facts, a)) })
    }

    private fun count(a: BriefAction) = a.figures.first { it.unit == FigureUnit.COUNT }.display
    private fun money(a: BriefAction) = a.figures.firstOrNull { it.unit == FigureUnit.MONEY_MONTHLY }?.display

    private fun when_(facts: BriefFacts) = if (facts.realisableAtRenewalOnly) "at renewal" else "once released"

    private fun title(a: BriefAction) = when (a.kind) {
        BriefActionKind.SUSPENDED_STILL_LICENSED -> "Suspended accounts still licensed"
        BriefActionKind.DORMANT_ENABLED -> "Inactive seats"
        BriefActionKind.UNUSED_AI_ADDONS -> "Unused AI add-ons"
        BriefActionKind.NEVER_USED_LICENCES -> "Licences never used"
        BriefActionKind.AT_RISK_BEFORE_RENEWAL -> "Likely unused by renewal"
        BriefActionKind.ADMINS_WITHOUT_2SV -> "Admins without 2-step verification"
        BriefActionKind.DECLARE_PLAN -> "Tell us your plan"
        BriefActionKind.PRICE_MISSING -> "Some licences have no price"
        BriefActionKind.SCAN_INCOMPLETE -> "Some figures are incomplete"
    }

    private fun body(facts: BriefFacts, a: BriefAction): String {
        val cost = money(a)?.let { " They cost $it a month, which can be saved ${when_(facts)}." } ?: ""
        return when (a.kind) {
            BriefActionKind.SUSPENDED_STILL_LICENSED -> "${count(a)} suspended accounts still hold a licence.$cost"
            BriefActionKind.DORMANT_ENABLED -> "${count(a)} enabled accounts show no activity within your threshold.$cost"
            BriefActionKind.UNUSED_AI_ADDONS -> "${count(a)} people hold a Gemini add-on with no recorded use.$cost"
            BriefActionKind.NEVER_USED_LICENCES -> "${count(a)} licences bought more than a month ago have never been used.$cost"
            BriefActionKind.AT_RISK_BEFORE_RENEWAL ->
                "${count(a)} seats are projected to go unused before your renewal." +
                    (money(a)?.let { " Projected cost: $it a month. This is a projection, not counted in savings." } ?: "")
            BriefActionKind.ADMINS_WITHOUT_2SV -> "${count(a)} accounts with admin roles have no 2-step verification."
            BriefActionKind.DECLARE_PLAN -> "Declare your plan type in Settings so savings show when they can be realised."
            BriefActionKind.PRICE_MISSING -> "${count(a)} seats hold a licence with no known price. Enter your price in Settings."
            BriefActionKind.SCAN_INCOMPLETE -> "Part of this scan didn't finish, so some figures may be missing."
        }
    }
}
```

- [ ] **Step 7: Run the tests**

Run: `cd backend && ./gradlew test --tests '*TemplateBriefWriterTest' --tests '*BriefValidatorTest'`
Expected: PASS. If "1 200 EUR" fails, check that `NUMBER` treats a single space between digit
groups as part of one token. If that makes other tokens merge, such as "7 seats", keep the
space reading but compare each space-separated part as well.

- [ ] **Step 8: Commit**

```bash
git add backend/src
git commit -m "Insights: template brief writer and number-by-number validator

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 7: Storage and orchestration (`V12`, `BriefRepository`, `BriefInputsLoader`, `BriefService`)

**Files:**
- Create: `backend/src/main/resources/db/migration/V12__scan_brief.sql`
- Create: `persistence/BriefRepository.kt`, `insight/BriefInputsLoader.kt`, `insight/BriefService.kt`, `insight/AiConfig.kt` (only `AiProperties` in this task)
- Modify: `scan/RetentionScheduler.kt` (add `pruneBriefAttempts`)
- Test: `backend/src/test/kotlin/com/licencereclaim/insight/BriefServiceTest.kt`

**Interfaces:**
- Consumes: Tasks 3–6, `AiSeatRepository.seats(tenantId, jobId)`, `HygieneRepository.seats(tenantId, jobId)`, `ScanResultRepository.verdicts/savingsLines/neverUsedSeatIds`, `InsightPricing.licences`.
- Produces:
  - `@Component class AiProperties(enabled: Boolean, model: String, timeout: Duration, dailyGenerationsPerTenant: Int)`;
  - `data class StoredBrief(jobId: UUID, factsHash: String, facts: BriefFacts, text: BriefText, writtenBy: WrittenBy, modelId: String?, promptVersion: String?, createdAt: Instant, aiRetryAfter: Instant?)`;
  - `BriefRepository.find(tenantId, jobId): StoredBrief?`, `save(tenantId, brief)`, `recordAttempt(tenantId, at: Instant)`, `attemptsSince(tenantId, since: Instant): Int`, `pruneAttempts(before: Instant): Int`;
  - `@Component class BriefInputsLoader { fun load(tenant: Tenant, job: ScanJob): BriefInputs }`;
  - `@Service class BriefService { fun briefFor(tenant: Tenant, job: ScanJob): StoredBrief }`, with constructor `(loader, repository, aiWriter: BriefWriter?, props: AiProperties, clock: Clock)`;
  - `BriefFacts.hash(): String` (sha-256 of canonical JSON).

- [ ] **Step 1: Write the migration**

```sql
-- AI insights Phase 1 (docs/superpowers/specs/2026-09-27-ai-insights-phase1-design.md §3.3).
-- One stored brief per scan; deleted with its scan by retention and with its tenant by disconnect.
create table scan_brief (
    scan_job_id    uuid primary key references scan_job(id) on delete cascade,
    tenant_id      uuid        not null references tenant(id) on delete cascade,
    facts_hash     text        not null,
    facts_json     jsonb       not null,
    text_json      jsonb       not null,
    written_by     text        not null check (written_by in ('AI', 'TEMPLATE')),
    model_id       text,
    prompt_version text,
    created_at     timestamptz not null default now(),
    ai_retry_after timestamptz,
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index scan_brief_tenant_idx on scan_brief (tenant_id);

-- Every AI attempt, successful or not, for the per-tenant daily cap. Pruned after 2 days.
create table brief_ai_attempt (
    id           bigserial primary key,
    tenant_id    uuid        not null references tenant(id) on delete cascade,
    attempted_at timestamptz not null default now()
);
create index brief_ai_attempt_tenant_idx on brief_ai_attempt (tenant_id, attempted_at);
```

The composite foreign key relies on V9's `scan_job_tenant_id_id_uk unique (tenant_id, id)`,
which exists. `DisconnectTest` covers both new tables automatically, because it scans every
`tenant_id` column.

- [ ] **Step 2: Write the failing service tests**

```kotlin
package com.licencereclaim.insight

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.BriefRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.ScanOrchestrator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger

class BriefServiceTest(
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val loader: BriefInputsLoader,
    @Autowired val repo: BriefRepository,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {

    private var now = Instant.parse("2026-09-27T10:00:00Z")
    private val clock = object : Clock() {
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId?) = this
        override fun instant() = now
    }
    private val calls = AtomicInteger()

    /** Echoes the template, so it always passes validation, and counts calls. */
    private val goodAi = BriefWriter { facts -> calls.incrementAndGet(); TemplateBriefWriter.write(facts).copy(headline = "AI headline") }
    private val failingAi = BriefWriter { calls.incrementAndGet(); throw RuntimeException("bedrock down") }
    private val lyingAi = BriefWriter { facts ->
        calls.incrementAndGet()
        val t = TemplateBriefWriter.write(facts)
        t.copy(actions = t.actions.map { it.copy(body = "999999 seats") })
    }

    private fun service(ai: BriefWriter?, enabled: Boolean = true, cap: Int = 20) =
        BriefService(loader, repo, ai, AiProperties(enabled, "anthropic.claude-opus-5", Duration.ofSeconds(8), cap), clock)

    private fun scanned(tag: String) =
        tenants.create("C-brief-$tag", "brief-$tag.test").let { t ->
            val job = orchestrator.runNow(t.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
            tenants.find(t.id)!! to jobs.find(t.id, job.id)!!
        }

    @Test fun `a good AI response is stored as AI and reused while the facts are unchanged`() {
        val (tenant, job) = scanned("good")
        val first = service(goodAi).briefFor(tenant, job)
        val second = service(goodAi).briefFor(tenant, job)
        assertThat(first.writtenBy).isEqualTo(WrittenBy.AI)
        assertThat(second.text.headline).isEqualTo("AI headline")
        assertThat(calls.get()).isEqualTo(1)
    }

    @Test fun `a Bedrock failure falls back to the template and retries only after 15 minutes`() {
        val (tenant, job) = scanned("fail")
        assertThat(service(failingAi).briefFor(tenant, job).writtenBy).isEqualTo(WrittenBy.TEMPLATE)
        now = now.plus(Duration.ofMinutes(14))
        service(failingAi).briefFor(tenant, job)
        assertThat(calls.get()).isEqualTo(1)
        now = now.plus(Duration.ofMinutes(2))
        assertThat(service(goodAi).briefFor(tenant, job).writtenBy).isEqualTo(WrittenBy.AI)
    }

    @Test fun `a rejected response falls back to the template`() {
        val (tenant, job) = scanned("reject")
        val brief = service(lyingAi).briefFor(tenant, job)
        assertThat(brief.writtenBy).isEqualTo(WrittenBy.TEMPLATE)
        assertThat(brief.text.actions.map { it.body }).noneMatch { it.contains("999999") }
    }

    @Test fun `the daily cap stops AI calls`() {
        val (tenant, job) = scanned("cap")
        repeat(2) { repo.recordAttempt(tenant.id, now) }
        assertThat(service(goodAi, cap = 2).briefFor(tenant, job).writtenBy).isEqualTo(WrittenBy.TEMPLATE)
        assertThat(calls.get()).isZero()
    }

    @Test fun `AI switched off never calls a writer`() {
        val (tenant, job) = scanned("off")
        assertThat(service(goodAi, enabled = false).briefFor(tenant, job).writtenBy).isEqualTo(WrittenBy.TEMPLATE)
        assertThat(calls.get()).isZero()
    }

    @Test fun `a price override changes the facts and regenerates the brief`() {
        val (tenant, job) = scanned("override")
        val before = service(goodAi).briefFor(tenant, job)
        jdbc.sql("update savings_line set monthly_amount_minor = monthly_amount_minor + 100 where scan_job_id = ? and monthly_amount_minor is not null")
            .param(job.id).update()
        val after = service(goodAi).briefFor(tenant, job)
        assertThat(after.factsHash).isNotEqualTo(before.factsHash)
        assertThat(calls.get()).isEqualTo(2)
    }

    @Test fun `a clean domain gets the fixed message and no model call`() {
        val (tenant, job) = scanned("clean")
        jdbc.sql("delete from savings_line where scan_job_id = ?").param(job.id).update()
        jdbc.sql("update dormancy_verdict set state = 'ACTIVE' where scan_job_id = ?").param(job.id).update()
        jdbc.sql("delete from ai_seat where scan_job_id = ?").param(job.id).update()
        jdbc.sql("delete from seat_hygiene where scan_job_id = ?").param(job.id).update()
        tenants.updatePlan(tenant.id, com.licencereclaim.savings.PlanType.FLEXIBLE, null)
        jdbc.sql("update scan_job set unpriced_seat_count = 0 where id = ?").param(job.id).update()
        val brief = service(goodAi).briefFor(tenants.find(tenant.id)!!, jobs.find(tenant.id, job.id)!!)
        assertThat(brief.text.headline).isEqualTo(TemplateBriefWriter.CLEAN_HEADLINE)
        assertThat(calls.get()).isZero()
    }
}
```

- [ ] **Step 3: Run it and watch it fail**

Run: `cd backend && ./gradlew test --tests '*BriefServiceTest'`
Expected: compilation fails.

- [ ] **Step 4: Implement `AiProperties`** (in `insight/AiConfig.kt`; the beans are added in Task 8):

```kotlin
package com.licencereclaim.insight

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.time.Duration

/** `ai.*` settings (AI insights spec §3.4). Off by default: then no AWS client is ever created. */
@Component
class AiProperties(
    @Value("\${ai.enabled:false}") val enabled: Boolean,
    @Value("\${ai.model:anthropic.claude-opus-5}") val model: String,
    @Value("\${ai.timeout:PT8S}") val timeout: Duration,
    @Value("\${ai.daily-generations-per-tenant:20}") val dailyGenerationsPerTenant: Int,
)
```

- [ ] **Step 5: Implement `BriefRepository`**

```kotlin
package com.licencereclaim.persistence

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.licencereclaim.insight.BriefFacts
import com.licencereclaim.insight.BriefText
import com.licencereclaim.insight.WrittenBy
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

data class StoredBrief(
    val jobId: UUID, val factsHash: String, val facts: BriefFacts, val text: BriefText,
    val writtenBy: WrittenBy, val modelId: String?, val promptVersion: String?,
    val createdAt: Instant, val aiRetryAfter: Instant?,
)

@Repository
class BriefRepository(private val jdbc: JdbcClient, private val mapper: ObjectMapper) {

    fun find(tenantId: UUID, jobId: UUID): StoredBrief? =
        jdbc.sql("select * from scan_brief where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).query { rs, _ ->
            StoredBrief(
                jobId = rs.getObject("scan_job_id", UUID::class.java),
                factsHash = rs.getString("facts_hash"),
                facts = mapper.readValue(rs.getString("facts_json")),
                text = mapper.readValue(rs.getString("text_json")),
                writtenBy = WrittenBy.valueOf(rs.getString("written_by")),
                modelId = rs.getString("model_id"),
                promptVersion = rs.getString("prompt_version"),
                createdAt = rs.getTimestamp("created_at").toInstant(),
                aiRetryAfter = rs.getTimestamp("ai_retry_after")?.toInstant(),
            )
        }.optional().orElse(null)

    fun save(tenantId: UUID, b: StoredBrief) {
        jdbc.sql(
            """insert into scan_brief (scan_job_id, tenant_id, facts_hash, facts_json, text_json, written_by, model_id, prompt_version, created_at, ai_retry_after)
               values (?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?)
               on conflict (scan_job_id) do update set facts_hash = excluded.facts_hash, facts_json = excluded.facts_json,
                 text_json = excluded.text_json, written_by = excluded.written_by, model_id = excluded.model_id,
                 prompt_version = excluded.prompt_version, created_at = excluded.created_at, ai_retry_after = excluded.ai_retry_after""",
        ).params(
            b.jobId, tenantId, b.factsHash, mapper.writeValueAsString(b.facts), mapper.writeValueAsString(b.text),
            b.writtenBy.name, b.modelId, b.promptVersion, Timestamp.from(b.createdAt), b.aiRetryAfter?.let(Timestamp::from),
        ).update()
    }

    fun recordAttempt(tenantId: UUID, at: Instant) {
        jdbc.sql("insert into brief_ai_attempt (tenant_id, attempted_at) values (?, ?)").params(tenantId, Timestamp.from(at)).update()
    }

    fun attemptsSince(tenantId: UUID, since: Instant): Int =
        jdbc.sql("select count(*) from brief_ai_attempt where tenant_id = ? and attempted_at >= ?")
            .params(tenantId, Timestamp.from(since)).query(Int::class.java).single()

    fun pruneAttempts(before: Instant): Int =
        jdbc.sql("delete from brief_ai_attempt where attempted_at < ?").param(Timestamp.from(before)).update()
}
```

`jackson-module-kotlin` is **not** on the classpath today (checked 2026-09-27), and Kotlin data
classes need it to deserialize. Add
`implementation("com.fasterxml.jackson.module:jackson-module-kotlin")` to
`backend/build.gradle.kts`; Spring Boot manages its version. Spring Boot's `ObjectMapper`
registers the module automatically once it's present. Run `./gradlew check` after adding it, to
make sure no existing JSON contract changed.

- [ ] **Step 6: Implement `BriefInputsLoader`**

```kotlin
package com.licencereclaim.insight

import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.persistence.AiSeatRepository
import com.licencereclaim.persistence.HygieneRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.savings.SeatSavings
import org.springframework.stereotype.Component

/** Loads everything [BriefFactsBuilder] needs for one scan. All figures come from stored scan results. */
@Component
class BriefInputsLoader(
    private val results: ScanResultRepository,
    private val aiSeats: AiSeatRepository,
    private val hygiene: HygieneRepository,
    private val pricing: InsightPricing,
    private val calendar: BusinessCalendar,
) {
    fun load(tenant: Tenant, job: ScanJob): BriefInputs {
        val verdicts = results.verdicts(tenant.id, job.id)
        val lines = results.savingsLines(tenant.id, job.id).groupBy { it.seatId }
        val today = calendar.today()
        val atRiskIds = verdicts.filter {
            AtRiskProjector.project(it.state, it.confidence, it.lastActivityAt, it.thresholdDays, job.usageSnapshotDate, tenant.renewalDate, today)
                ?.beforeRenewal == true
        }.map { it.seatId }.toSet()
        val neverUsedIds = results.neverUsedSeatIds(tenant.id, job.id)
        val priced = pricing.licences(tenant, job.id, atRiskIds + neverUsedIds)
        return BriefInputs(
            currency = tenant.currency,
            planType = tenant.planType,
            renewalDate = tenant.renewalDate,
            scanPartial = job.status == ScanStatus.PARTIAL,
            seatSavings = verdicts.map { SeatSavings(it, lines[it.seatId].orEmpty()) },
            aiSeats = aiSeats.seats(tenant.id, job.id),
            neverUsed = neverUsedIds.map { priced[it].orEmpty() },
            atRiskBeforeRenewal = atRiskIds.map { priced[it].orEmpty() },
            adminsWithout2sv = hygiene.seats(tenant.id, job.id).count { !it.suspended && (it.adminRoles ?: 0) > 0 && it.twoSvEnrolled == false },
            unpricedSeatCount = job.unpricedSeatCount ?: 0,
        )
    }
}
```

- [ ] **Step 7: Implement `BriefService`**

```kotlin
package com.licencereclaim.insight

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.licencereclaim.persistence.BriefRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.StoredBrief
import com.licencereclaim.persistence.Tenant
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/** Stable fingerprint of the facts: a price override or plan change changes it, and so regenerates the brief. */
fun BriefFacts.hash(): String {
    val json = ObjectMapper().findAndRegisterModules()
        .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
        .writeValueAsString(this)
    return MessageDigest.getInstance("SHA-256").digest(json.toByteArray()).joinToString("") { "%02x".format(it) }
}

/**
 * Returns the brief for a finished scan (AI insights spec §3.3, §4). Never throws because of the
 * model: any failure, rejection, cap or disabled setting yields the template.
 */
@Service
class BriefService(
    private val loader: BriefInputsLoader,
    private val repo: BriefRepository,
    @Autowired(required = false) private val aiWriter: BriefWriter?,
    private val props: AiProperties,
    // A Kotlin default, as BusinessCalendar does: there is no Clock bean, and tests pass their own.
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(BriefService::class.java)

    fun briefFor(tenant: Tenant, job: ScanJob): StoredBrief {
        val facts = BriefFactsBuilder.build(loader.load(tenant, job))
        val hash = facts.hash()
        val now = clock.instant()
        val stored = repo.find(tenant.id, job.id)
        val canTryAi = props.enabled && aiWriter != null && facts.actions.isNotEmpty()
        if (stored != null && stored.factsHash == hash) {
            // Only a failed or rejected AI attempt sets a retry time. A template stored while AI was
            // off or capped has none, so it is upgraded as soon as AI can run.
            val waiting = stored.aiRetryAfter?.let { now.isBefore(it) } ?: false
            if (stored.writtenBy == WrittenBy.AI || !canTryAi || waiting) return stored
        }
        if (!canTryAi || underCap(tenant, now).not()) return save(tenant, job, facts, hash, TemplateBriefWriter.write(facts), WrittenBy.TEMPLATE, null, now)

        repo.recordAttempt(tenant.id, now)
        val text = try {
            aiWriter!!.write(facts)
        } catch (e: Exception) {
            log.warn("brief AI call failed for job {}: {}", job.id, e.javaClass.simpleName)
            null
        }
        val rejection = text?.let { BriefValidator.validate(facts, it) }
        if (text != null && rejection == null) return save(tenant, job, facts, hash, text, WrittenBy.AI, null, now)
        if (rejection != null) log.warn("brief rejected for job {}: {}", job.id, rejection)
        return save(tenant, job, facts, hash, TemplateBriefWriter.write(facts), WrittenBy.TEMPLATE, now.plus(RETRY_AFTER), now)
    }

    private fun underCap(tenant: Tenant, now: Instant): Boolean {
        val dayStart = now.atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant()
        return repo.attemptsSince(tenant.id, dayStart) < props.dailyGenerationsPerTenant
    }

    private fun save(
        tenant: Tenant, job: ScanJob, facts: BriefFacts, hash: String, text: BriefText,
        by: WrittenBy, retryAfter: Instant?, now: Instant,
    ): StoredBrief {
        val brief = StoredBrief(
            job.id, hash, facts, text, by,
            if (by == WrittenBy.AI) props.model else null,
            if (by == WrittenBy.AI) BriefPrompt.VERSION else null,
            now, retryAfter,
        )
        repo.save(tenant.id, brief)
        return brief
    }

    companion object {
        val RETRY_AFTER: Duration = Duration.ofMinutes(15)
    }
}
```

`BriefPrompt.VERSION` is created in Task 8. Until then, add a stub file
`insight/BriefPrompt.kt` containing `object BriefPrompt { const val VERSION = "brief-v1" }`,
which Task 8 fills in. There is no `Clock` bean in this codebase (checked 2026-09-27), so
`clock` is a Kotlin default parameter, matching `BusinessCalendar`. Don't add a Clock bean:
`BusinessCalendar` would silently start receiving it.

**Check the "Bedrock failure, retry after 15 minutes" test** against the logic above:
- The first call fails, so the stored row gets `aiRetryAfter = t0 + 15 min`.
- At t0 + 14 min, `waiting` is true, so the stored row is returned and there's no call.
- At t0 + 16 min, `waiting` is false, so the good writer is called.

- [ ] **Step 8: Prune old attempts in the daily retention sweep**

In `RetentionScheduler`:
- add `private val briefs: com.licencereclaim.persistence.BriefRepository` to the constructor;
- add the method:

```kotlin
    /** The brief AI-attempt log only feeds the daily cap; two days is plenty. */
    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = SWEEP_INTERVAL_MS)
    fun pruneBriefAttempts() {
        briefs.pruneAttempts(Instant.now().minus(Duration.ofDays(2)))
    }
```

Add a test to `RetentionSchedulerTest` in its existing style:
- record one attempt 3 days ago and one now, through `BriefRepository.recordAttempt`, on a
  created tenant;
- call `scheduler.pruneBriefAttempts()`;
- assert `attemptsSince(tenant, Instant.EPOCH) == 1`.

- [ ] **Step 9: Run the tests**

Run: `cd backend && ./gradlew test --tests '*BriefServiceTest' --tests '*RetentionSchedulerTest' --tests '*DisconnectTest' --tests '*MigrationTest'`
Expected: PASS. If `MigrationTest` pins a table count or migration count, update it to include
V12 and its two tables, and say so in the commit message.

- [ ] **Step 10: Commit**

```bash
git add backend/src
git commit -m "Insights: stored briefs, AI attempt cap, and the brief service with template fallback

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 8: Bedrock (`BriefPrompt`, the model client, the writer, beans, guards)

**Files:**
- Modify: `backend/build.gradle.kts`, `backend/src/main/resources/application.yml`
- Fill in: `insight/BriefPrompt.kt`
- Create: `insight/BedrockBriefWriter.kt`
- Modify: `insight/AiConfig.kt` (beans and the region guard)
- Modify: `backend/src/test/kotlin/com/licencereclaim/ArchitectureTest.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/insight/BriefPromptPrivacyTest.kt`, `BedrockBriefWriterTest.kt`, `AiConfigTest.kt`

**Interfaces:**
- Consumes: `BriefFacts`, `BriefText`, `BriefWriter`, `AiProperties`, `BriefInputsLoader`.
- Produces:
  - `object BriefPrompt { const val VERSION = "brief-v1"; const val TOOL_NAME = "write_brief"; val SYSTEM: String; fun userMessage(facts: BriefFacts): String; val TOOL_SCHEMA: Map<String, Any> }`;
  - `fun interface BriefModelClient { fun complete(system: String, user: String): ModelReply }`;
  - `data class ModelReply(val stopReason: String?, val toolInputJson: String?)`;
  - `class BedrockBriefWriter(model: BriefModelClient) : BriefWriter`;
  - `class AnthropicBriefModelClient(client: AnthropicClient, model: String) : BriefModelClient`;
  - `fun requireEuWest1(env: Map<String, String>)`.

- [ ] **Step 1: Add the SDK dependency**

In `backend/build.gradle.kts` `dependencies { }`:

```kotlin
    // AI insights (docs/superpowers/specs/2026-09-27-ai-insights-phase1-design.md §3.1): Anthropic's
    // Java SDK with its Bedrock backend. Only insight/ may use it (ArchitectureTest).
    implementation("com.anthropic:anthropic-java:2.65.0")
    implementation("com.anthropic:anthropic-java-bedrock:2.65.0")
```

Run: `cd backend && ./gradlew compileKotlin`. Two known ways this can fail:
- **"Module was compiled with an incompatible version of Kotlin"**: the SDK needs a newer Kotlin.
  Raise both `kotlin("jvm")` and `kotlin("plugin.spring")` to the version the error names, then
  run `./gradlew check`.
- **At startup, a Jackson version-compatibility error from the SDK**: add
  `extra["jackson-bom.version"] = "<version the error names>"` above `dependencies`.

Record whichever happened in the commit message.

- [ ] **Step 2: Write the failing privacy test** (this is the test that keeps §3.1's promise)

```kotlin
package com.licencereclaim.insight

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.ScanOrchestrator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.util.UUID

/** Everything sent to Bedrock for the 312-seat fixture holds no personal data (spec §3.1). */
class BriefPromptPrivacyTest(
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val loader: BriefInputsLoader,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {

    @Test
    fun `the Bedrock request carries no email, Google id, org unit or seat id`() {
        val t = tenants.create("C-privacy", "privacy.test")
        val job = orchestrator.runNow(t.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val facts = BriefFactsBuilder.build(loader.load(tenants.find(t.id)!!, jobs.find(t.id, job.id)!!))
        val sent = BriefPrompt.SYSTEM + BriefPrompt.userMessage(facts)

        assertThat(facts.actions).describedAs("guard: the fixture must produce a non-empty brief").isNotEmpty
        val seats = jdbc.sql("select id, google_user_id, primary_email, org_unit_path from seat where tenant_id = ?")
            .param(t.id).query { rs, _ -> listOf(rs.getObject("id", UUID::class.java).toString(), rs.getString(2), rs.getString(3), rs.getString(4)) }
            .list()
        assertThat(seats).hasSizeGreaterThan(300)
        // Six characters or more: a short token (say a two-digit Google id) could collide with a
        // legitimate figure like "12" without being a leak.
        val forbidden = seats.flatten().filter { it.length >= 6 }.toSet()
        forbidden.forEach { assertThat(sent).describedAs("leaked: $it").doesNotContain(it) }
        assertThat(sent).doesNotContainPattern("[^\\s@\"]+@[^\\s@\"]+\\.[a-z]+")
    }
}
```

- [ ] **Step 3: Write the failing writer test** (with a fake model client)

```kotlin
package com.licencereclaim.insight

import com.licencereclaim.money.Currency
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class BedrockBriefWriterTest {
    private val facts = BriefFacts(Currency.EUR, PlanType.FLEXIBLE, null, false, listOf(
        BriefAction("a1", BriefActionKind.ADMINS_WITHOUT_2SV, listOf(BriefFigure(2, FigureUnit.COUNT, null, FigureProvenance.MEASURED, "2")), BriefLink("security")),
    ))

    @Test fun `a forced tool call is parsed into brief text`() {
        val json = """{"headline":"One security gap","actions":[{"id":"a1","title":"Protect admins","body":"2 admins lack 2-step verification."}]}"""
        val text = BedrockBriefWriter { _, _ -> ModelReply("tool_use", json) }.write(facts)
        assertThat(text.headline).isEqualTo("One security gap")
        assertThat(text.actions.single().id).isEqualTo("a1")
    }

    @Test fun `no tool call, a refusal, a cut-off answer or malformed input throws, so the service falls back`() {
        listOf(ModelReply("end_turn", null), ModelReply("refusal", null), ModelReply("max_tokens", "{"), ModelReply("tool_use", """{"headline":1}"""))
            .forEach { reply -> assertThatThrownBy { BedrockBriefWriter { _, _ -> reply }.write(facts) }.describedAs(reply.toString()) }
    }

    @Test fun `the user message is the facts as JSON and names the tool`() {
        var seenUser = ""
        runCatching { BedrockBriefWriter { _, user -> seenUser = user; ModelReply("end_turn", null) }.write(facts) }
        assertThat(seenUser).contains("\"ADMINS_WITHOUT_2SV\"").contains("\"display\":\"2\"")
        assertThat(BriefPrompt.SYSTEM).contains(BriefPrompt.TOOL_NAME)
    }
}
```

- [ ] **Step 4: Write the failing region-guard test**

```kotlin
package com.licencereclaim.insight

import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class AiConfigTest {
    @Test fun `AI refuses to start outside eu-west-1`() {
        assertThatCode { requireEuWest1(mapOf("AWS_REGION" to "eu-west-1")) }.doesNotThrowAnyException()
        assertThatThrownBy { requireEuWest1(mapOf("AWS_REGION" to "us-east-1")) }.hasMessageContaining("eu-west-1")
        assertThatThrownBy { requireEuWest1(emptyMap()) }.hasMessageContaining("eu-west-1")
    }
}
```

- [ ] **Step 5: Run all three and watch them fail**

Run: `cd backend && ./gradlew test --tests '*BriefPromptPrivacyTest' --tests '*BedrockBriefWriterTest' --tests '*AiConfigTest'`
Expected: compilation fails.

- [ ] **Step 6: Implement `BriefPrompt`**

```kotlin
package com.licencereclaim.insight

import com.fasterxml.jackson.databind.ObjectMapper

/** The fixed prompt (versioned) and the facts-only user message (AI insights spec §3.1). */
object BriefPrompt {
    const val VERSION = "brief-v1"
    const val TOOL_NAME = "write_brief"
    // ISO dates ("2027-03-01"), not arrays: the model copies what it sees.
    private val mapper = ObjectMapper().findAndRegisterModules()
        .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)

    val SYSTEM = """
        You write the short action summary at the top of a Google Workspace licence dashboard for an IT admin.
        You receive computed facts as JSON. Call the $TOOL_NAME tool exactly once. Write one headline and, for every action id, a title and a body.
        Rules:
        - Use only numbers that appear in that action's figures, copied from their "display" value. Never compute, round or invent a number.
        - If "realisableAtRenewalOnly" is true, never say a saving can be made now, this month, today or immediately; say "at renewal".
        - For figures with provenance PROJECTION, say "projected".
        - Never name a person. Never tell the admin to delete accounts; removing a licence is their decision.
        - Headline at most 120 characters, titles at most 80, bodies at most 280. Plain, direct English.
    """.trimIndent()

    val TOOL_SCHEMA: Map<String, Any> = mapOf(
        "headline" to mapOf("type" to "string", "maxLength" to 120),
        "actions" to mapOf(
            "type" to "array",
            "items" to mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "id" to mapOf("type" to "string"),
                    "title" to mapOf("type" to "string", "maxLength" to 80),
                    "body" to mapOf("type" to "string", "maxLength" to 280),
                ),
                "required" to listOf("id", "title", "body"),
            ),
        ),
    )

    fun userMessage(facts: BriefFacts): String = mapper.writeValueAsString(facts)
}
```

- [ ] **Step 7: Implement the writer and the SDK client**

```kotlin
package com.licencereclaim.insight

import com.anthropic.client.AnthropicClient
import com.anthropic.core.JsonValue
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.Tool
import com.anthropic.models.messages.ToolChoiceTool
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue

/** The model's reply, reduced to what the brief needs. Keeps the SDK out of everything else. */
data class ModelReply(val stopReason: String?, val toolInputJson: String?)

fun interface BriefModelClient { fun complete(system: String, user: String): ModelReply }

class BriefWriteException(message: String) : RuntimeException(message)

/** Writes the brief's wording with Claude on Bedrock. Anything unexpected throws; BriefService falls back. */
class BedrockBriefWriter(private val model: BriefModelClient) : BriefWriter {
    private val mapper = ObjectMapper().findAndRegisterModules()

    override fun write(facts: BriefFacts): BriefText {
        val reply = model.complete(BriefPrompt.SYSTEM, BriefPrompt.userMessage(facts))
        if (reply.stopReason != "tool_use" || reply.toolInputJson == null) throw BriefWriteException("no tool call: ${reply.stopReason}")
        return try {
            mapper.readValue<BriefText>(reply.toolInputJson)
        } catch (e: Exception) {
            throw BriefWriteException("tool input does not match the schema")
        }
    }
}

/** The only code that talks to Bedrock. Forced tool call: structured outputs aren't available for Opus 5 on Bedrock. */
class AnthropicBriefModelClient(private val client: AnthropicClient, private val model: String) : BriefModelClient {
    private val mapper = ObjectMapper()

    override fun complete(system: String, user: String): ModelReply {
        val properties = Tool.InputSchema.Properties.builder().apply {
            BriefPrompt.TOOL_SCHEMA.forEach { (k, v) -> putAdditionalProperty(k, JsonValue.from(v)) }
        }.build()
        val tool = Tool.builder()
            .name(BriefPrompt.TOOL_NAME)
            .description("Return the dashboard brief: a headline and one title and body per action id.")
            .inputSchema(Tool.InputSchema.builder().properties(properties).required(listOf("headline", "actions")).build())
            .build()
        val params = MessageCreateParams.builder()
            .model(model)
            .maxTokens(2000L)
            .system(system)
            .addTool(tool)
            .toolChoice(ToolChoiceTool.builder().name(BriefPrompt.TOOL_NAME).build())
            .addUserMessage(user)
            .build()
        val message = client.messages().create(params)
        val toolUse = message.content().firstOrNull { it.isToolUse() }?.asToolUse()
        val stop = message.stopReason().map { it.toString() }.orElse(null)
        return ModelReply(stop, toolUse?.let { mapper.writeValueAsString(it._input()) })
    }
}
```

These names come from the Java SDK reference. If the compiler rejects one, follow its error
rather than guessing further: `toolChoice(...)` may want `ToolChoice.ofTool(...)`, and
`stopReason()` may be `Optional<StopReason>` whose `toString()` gives `"tool_use"`. Verify that
`mapper.writeValueAsString(JsonValue)` produces plain JSON. If it doesn't, use
`it._input().convert(Map::class.java)` and serialize that. Both paths are exercised by the manual
live check in Task 12, not by unit tests.

- [ ] **Step 8: Add the beans and the region guard to `AiConfig.kt`**

```kotlin
/** AWS_REGION must be eu-west-1 whenever AI is on: residency is a property of the region called (spec §3.1). */
fun requireEuWest1(env: Map<String, String>) {
    require(env["AWS_REGION"] == "eu-west-1") {
        "ai.enabled=true requires AWS_REGION=eu-west-1 (found ${env["AWS_REGION"]}); refusing to send data elsewhere"
    }
}

@org.springframework.context.annotation.Configuration
class AiConfig {
    @org.springframework.context.annotation.Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = ["ai.enabled"], havingValue = "true")
    fun briefWriter(props: AiProperties): BriefWriter {
        requireEuWest1(System.getenv())
        val client = com.anthropic.client.okhttp.AnthropicOkHttpClient.builder()
            .backend(com.anthropic.bedrock.backends.BedrockMantleBackend.fromEnv())
            .timeout(props.timeout)
            .maxRetries(1)
            .build()
        return BedrockBriefWriter(AnthropicBriefModelClient(client, props.model))
    }
}
```

Use imports instead of the fully qualified names shown here. `BedrockMantleBackend.fromEnv()`
reads the region and credentials from the standard AWS chain, which includes the ECS task role.

- [ ] **Step 9: Add the settings to `application.yml`**

```yaml
# AI insights (docs/superpowers/specs/2026-09-27-ai-insights-phase1-design.md). Off by default:
# no AWS client is created. When on, AWS_REGION must be eu-west-1 (AiConfig refuses otherwise).
ai:
  enabled: ${AI_ENABLED:false}
  model: ${AI_MODEL:anthropic.claude-opus-5}
  timeout: PT8S
  daily-generations-per-tenant: 20
```

- [ ] **Step 10: Extend `ArchitectureTest`**

```kotlin
    @Test
    fun `only the insight package may use the Anthropic SDK or reach Bedrock`() {
        val offenders = mainSources.filter { f ->
            val text = f.readText()
            (text.contains("com.anthropic") || text.contains("bedrock-mantle") || text.contains("amazonaws.com")) &&
                !f.path.replace('\\', '/').contains("/com/licencereclaim/insight/")
        }
        assertThat(offenders.map { it.path }).isEmpty()
    }
```

The existing test `the decision engines stay free of framework annotations` scans only
`/dormancy/`, `/pricing/`, `/savings/`, `/money/`, `/ai/`, `/history/`, `/renewal/` and
`/hygiene/`, so the Spring classes in `insight/` don't trip it. Don't add `/insight/` to that
list.

- [ ] **Step 11: Run the tests**

Run: `cd backend && ./gradlew test --tests '*BriefPromptPrivacyTest' --tests '*BedrockBriefWriterTest' --tests '*AiConfigTest' --tests '*ArchitectureTest' --tests '*BriefServiceTest'`
Expected: PASS. The Spring context starts, because `ai.enabled` defaults to false so no
`BriefWriter` bean exists, and `BriefService` receives `null`.

- [ ] **Step 12: Commit**

```bash
git add backend
git commit -m "Insights: Bedrock brief writer (forced tool call), privacy test, eu-west-1 guard

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 9: API (`/brief`, and History's never-used count)

**Files:**
- Create: `api/BriefController.kt`, `api/dto/BriefDto.kt`
- Modify: `api/dto/HistoryDto.kt`, `api/HistoryController.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/api/BriefApiTest.kt` (new), `HistoryApiTest.kt`

**Interfaces:**
- Consumes: `BriefService.briefFor`, `StoredBrief`, `ScanResultRepository.neverUsedSeatIds`.
- Produces: `GET /api/v1/scans/{id}/brief` → `BriefDto(jobId: UUID, writtenBy: WrittenBy, headline: String, actions: List<BriefActionDto>)`; `BriefActionDto(id, kind: BriefActionKind, title, body, figures: List<BriefFigure>, link: BriefLink?)`; `HistoryDto.neverUsedLicenceCount: Int`.

- [ ] **Step 1: Write the failing API tests**

```kotlin
package com.licencereclaim.api

import com.licencereclaim.auth.OAuthController
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get

class BriefApiTest : ApiTestBase() {

    @Test fun `a finished scan has a template brief when AI is off, with figures from the facts`() {
        val (tenantId, jobId) = runFixtureScan("brief")
        val body = mockMvc.get("/api/v1/scans/$jobId/brief") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString
        val json = objectMapper.readTree(body)
        assertThat(json["writtenBy"].asText()).isEqualTo("TEMPLATE")
        assertThat(json["actions"].size()).isBetween(1, 5)
        json["actions"].forEach { a ->
            assertThat(a["title"].asText()).isNotBlank()
            a["figures"].forEach { f -> assertThat(f["value"].isIntegralNumber).isTrue() }
        }
    }

    @Test fun `no session is 401, another tenant's scan is 404, an unfinished scan is 404`() {
        val (_, jobId) = runFixtureScan("brief-guards")
        mockMvc.get("/api/v1/scans/$jobId/brief").andExpect { status { isUnauthorized() } }
        val other = tenants.create("C-brief-other", "brief-other.test").id
        mockMvc.get("/api/v1/scans/$jobId/brief") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, other) }
            .andExpect { status { isNotFound() } }
        val queued = jobs.create(other, 90)
        mockMvc.get("/api/v1/scans/${queued.id}/brief") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, other) }
            .andExpect { status { isNotFound() } }
    }
}
```

Add a FAILED-scan case in the same file, creating the job the way `ScanApiTest` creates a
failed one (`jobs.create` then `jobs.markFailed`). It expects 404.

In `HistoryApiTest`, add an assertion that the history JSON has an integer
`neverUsedLicenceCount`, equal to `0` for a single fixture scan.

- [ ] **Step 2: Run them and watch them fail**

Run: `cd backend && ./gradlew test --tests '*BriefApiTest' --tests '*HistoryApiTest'`
Expected: FAIL, with a 404 for the unknown route and a missing field.

- [ ] **Step 3: Implement the DTOs and the controller**

```kotlin
package com.licencereclaim.api.dto

import com.licencereclaim.insight.BriefActionKind
import com.licencereclaim.insight.BriefFigure
import com.licencereclaim.insight.BriefLink
import com.licencereclaim.insight.WrittenBy
import java.util.UUID

/** The dashboard brief. The UI renders figures from [BriefActionDto.figures], never from text (Rule 9). */
data class BriefDto(val jobId: UUID, val writtenBy: WrittenBy, val headline: String, val actions: List<BriefActionDto>)

data class BriefActionDto(
    val id: String, val kind: BriefActionKind, val title: String, val body: String,
    val figures: List<BriefFigure>, val link: BriefLink?,
)
```

```kotlin
package com.licencereclaim.api

import com.licencereclaim.api.dto.BriefActionDto
import com.licencereclaim.api.dto.BriefDto
import com.licencereclaim.insight.BriefService
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import jakarta.servlet.http.HttpSession
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/** `GET /api/v1/scans/{id}/brief` (AI insights spec §3.3). 404 for a scan that is FAILED or still running. */
@RestController
class BriefController(
    private val jobs: ScanJobRepository,
    private val tenants: TenantRepository,
    private val briefs: BriefService,
) {
    @GetMapping("/api/v1/scans/{id}/brief")
    fun brief(@PathVariable id: UUID, session: HttpSession): ResponseEntity<BriefDto> {
        val tenantId = session.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        if (job.status != ScanStatus.COMPLETE && job.status != ScanStatus.PARTIAL) return ResponseEntity.notFound().build()

        val stored = briefs.briefFor(tenant, job)
        val textById = stored.text.actions.associateBy { it.id }
        return ResponseEntity.ok(
            BriefDto(
                jobId = job.id,
                writtenBy = stored.writtenBy,
                headline = stored.text.headline,
                actions = stored.facts.actions.map { a ->
                    val t = textById.getValue(a.id)
                    BriefActionDto(a.id, a.kind, t.title, t.body, a.figures, a.link)
                },
            ),
        )
    }
}
```

In `HistoryDto`:
- add `val neverUsedLicenceCount: Int = 0` as the last field.

In `HistoryController`:
- set it to `results.neverUsedSeatIds(tenantId, latestCompletedJobId).size` when there is a
  latest COMPLETE scan, and `0` otherwise. Use the latest job id the controller already derives.
- inject `ScanResultRepository` if it isn't already.

- [ ] **Step 4: Run the tests**

Run: `cd backend && ./gradlew test --tests '*BriefApiTest' --tests '*HistoryApiTest'`
Expected: PASS.

- [ ] **Step 5: Run the whole backend with coverage**

Run: `cd backend && ./gradlew check`
Expected: BUILD SUCCESSFUL, with the coverage gate passing. If the gate fails because of
`AnthropicBriefModelClient` (network code with no unit test), cover it with a test that runs
`complete` against a stub `AnthropicClient` built on a `MockWebServer` backend. `mockwebserver` is
already a test dependency. Don't exclude the class and don't lower the gate.

- [ ] **Step 6: Commit**

```bash
git add backend/src
git commit -m "Insights: brief endpoint and History never-used count

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 10: Frontend `BriefCard` on the dashboard

**Files:**
- Modify: `frontend/src/api/types.ts`
- Create: `frontend/src/screens/BriefCard.tsx`, `frontend/src/screens/BriefCard.test.tsx`
- Modify: `frontend/src/screens/Dashboard.tsx`, `frontend/src/App.tsx`

**Interfaces:**
- Consumes: `GET /api/v1/scans/{id}/brief` (Task 9); `fetchJson`, `formatMoney`, `render` from `./test/render`.
- Produces:
  - `BriefDto`, `BriefActionDto`, `BriefFigure` TypeScript types;
  - `BriefCard({ jobId, onOpenLink }: { jobId: string; onOpenLink?: (view: string, seatsFilter: string | null) => void })`;
  - Dashboard prop `onOpenLink`.

- [ ] **Step 1: Add the types to `api/types.ts`**

```ts
// ---------------------------------------------------------------------------
// BriefDto.kt (AI insights Phase 1)
// ---------------------------------------------------------------------------

export type BriefActionKind =
  | "SUSPENDED_STILL_LICENSED" | "DORMANT_ENABLED" | "UNUSED_AI_ADDONS" | "NEVER_USED_LICENCES"
  | "AT_RISK_BEFORE_RENEWAL" | "ADMINS_WITHOUT_2SV" | "DECLARE_PLAN" | "PRICE_MISSING" | "SCAN_INCOMPLETE";
export type FigureProvenance = "MEASURED" | "LIST_PRICE_ESTIMATE" | "ADMIN_DECLARED" | "PROJECTION";

/** A computed figure. The card renders these, never numbers parsed from the AI's text (Rule 9). */
export interface BriefFigure {
  value: number;
  unit: "COUNT" | "MONEY_MONTHLY";
  currency: Currency | null;
  provenance: FigureProvenance;
  display: string;
}

export interface BriefActionDto {
  id: string;
  kind: BriefActionKind;
  title: string;
  body: string;
  figures: BriefFigure[];
  link: { view: string; seatsFilter: string | null } | null;
}

export interface BriefDto {
  jobId: string;
  writtenBy: "AI" | "TEMPLATE";
  headline: string;
  actions: BriefActionDto[];
}
```

- [ ] **Step 2: Write the failing component tests**

```tsx
import { render, screen, waitFor } from "../test/render";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import BriefCard from "./BriefCard";
import type { BriefDto } from "../api/types";

const brief = (over: Partial<BriefDto> = {}): BriefDto => ({
  jobId: "job-1",
  writtenBy: "AI",
  headline: "Two things this week",
  actions: [
    {
      id: "a1", kind: "DORMANT_ENABLED", title: "Inactive seats",
      // The text deliberately disagrees with the figures: the chips must show the figures.
      body: "Some text that says 999.",
      figures: [
        { value: 7, unit: "COUNT", currency: null, provenance: "MEASURED", display: "7" },
        { value: 120000, unit: "MONEY_MONTHLY", currency: "EUR", provenance: "LIST_PRICE_ESTIMATE", display: "1200.00 EUR" },
      ],
      link: { view: "seats", seatsFilter: "DORMANT" },
    },
  ],
  ...over,
});

function mockBrief(status: number, body?: unknown) {
  vi.mocked(fetch).mockResolvedValue(new Response(body === undefined ? null : JSON.stringify(body), {
    status, headers: { "Content-Type": "application/json" },
  }));
}

describe("BriefCard", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("renders figure chips from the figures, never from the AI's text", async () => {
    mockBrief(200, brief());
    render(<BriefCard jobId="job-1" />);
    expect(await screen.findByText("Two things this week")).toBeVisible();
    expect(screen.getByText("7 seats")).toBeVisible();
    expect(screen.getByText(/1,200\.00/)).toBeVisible();
    expect(screen.queryByText(/999 seats/)).toBeNull();
  });

  it("says AI wrote it only when AI wrote it", async () => {
    mockBrief(200, brief());
    const { unmount } = render(<BriefCard jobId="job-1" />);
    expect(await screen.findByText("Written by AI from your scan results. Figures are computed, not generated.")).toBeVisible();
    unmount();
    mockBrief(200, brief({ writtenBy: "TEMPLATE" }));
    render(<BriefCard jobId="job-1" />);
    expect(await screen.findByText("Summary of your scan results.")).toBeVisible();
    expect(screen.queryByText(/Written by AI/)).toBeNull();
  });

  it("labels projections and estimates", async () => {
    mockBrief(200, brief({ actions: [{ ...brief().actions[0], figures: [
      { value: 3, unit: "COUNT", currency: null, provenance: "PROJECTION", display: "3" },
    ] }] }));
    render(<BriefCard jobId="job-1" />);
    expect(await screen.findByText(/projected/i)).toBeVisible();
  });

  it("opens the action's link", async () => {
    mockBrief(200, brief());
    const onOpenLink = vi.fn();
    render(<BriefCard jobId="job-1" onOpenLink={onOpenLink} />);
    await userEvent.click(await screen.findByRole("button", { name: /review/i }));
    expect(onOpenLink).toHaveBeenCalledWith("seats", "DORMANT");
  });

  it("renders nothing when the brief can't be loaded", async () => {
    mockBrief(404);
    const { container } = render(<BriefCard jobId="job-1" />);
    await waitFor(() => expect(vi.mocked(fetch)).toHaveBeenCalled());
    await waitFor(() => expect(container.textContent).toBe(""));
  });
});
```

- [ ] **Step 3: Run it and watch it fail**

Run: `cd frontend && npx vitest run src/screens/BriefCard.test.tsx`
Expected: FAIL, because the module isn't found.

- [ ] **Step 4: Implement `BriefCard.tsx`**

```tsx
/**
 * The dashboard action brief (AI insights spec §2.4). Loads on its own so the dashboard never
 * waits for it. Figures come from `figures[]`, computed by the backend, never from the text,
 * which may have been written by AI (Rule 9).
 */
import { Box, Button, Card, Chip, Skeleton, Stack, Typography } from "@mui/material";
import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import type { BriefDto, BriefFigure } from "../api/types";
import { formatMoney } from "../format/money";

export interface BriefCardProps {
  jobId: string;
  onOpenLink?: (view: string, seatsFilter: string | null) => void;
}

const PROVENANCE_NOTE: Record<BriefFigure["provenance"], string | null> = {
  MEASURED: null,
  ADMIN_DECLARED: "your price",
  LIST_PRICE_ESTIMATE: "list-price estimate",
  PROJECTION: "projected",
};

function figureLabel(f: BriefFigure): string {
  const base = f.unit === "COUNT"
    ? `${f.value} seats`
    : `${formatMoney({ minorUnits: f.value, currency: f.currency! })} a month`;
  const note = PROVENANCE_NOTE[f.provenance];
  return note ? `${base} (${note})` : base;
}

export default function BriefCard({ jobId, onOpenLink }: BriefCardProps) {
  const [brief, setBrief] = useState<BriefDto | null>(null);
  const [state, setState] = useState<"loading" | "ready" | "hidden">("loading");

  useEffect(() => {
    let cancelled = false;
    setState("loading");
    fetchJson<BriefDto>(`/api/v1/scans/${jobId}/brief`).then((result) => {
      if (cancelled) return;
      if (result.kind === "ok") {
        setBrief(result.value);
        setState("ready");
      } else {
        setState("hidden");
      }
    });
    return () => {
      cancelled = true;
    };
  }, [jobId]);

  if (state === "hidden") return null;
  if (state === "loading" || !brief) {
    return <Skeleton variant="rounded" height={96} sx={{ mb: 2.5 }} aria-label="Loading this week's actions" />;
  }

  return (
    <Card variant="outlined" component="section" aria-labelledby="brief-heading" sx={{ p: { xs: 2, md: 2.5 }, mb: 2.5 }}>
      <Typography id="brief-heading" variant="h3" component="h2" sx={{ mb: 1.5 }}>
        {brief.headline}
      </Typography>
      <Stack spacing={1.75}>
        {brief.actions.map((a) => (
          <Box key={a.id}>
            <Typography component="h3" variant="subtitle1" sx={{ fontWeight: 600 }}>{a.title}</Typography>
            <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>{a.body}</Typography>
            <Stack direction="row" spacing={1} useFlexGap sx={{ mt: 0.75, flexWrap: "wrap", alignItems: "center" }}>
              {a.figures.map((f) => (
                <Chip key={`${a.id}-${f.unit}`} size="small" variant="outlined" label={figureLabel(f)} />
              ))}
              {a.link && onOpenLink && (
                <Button size="small" onClick={() => onOpenLink(a.link!.view, a.link!.seatsFilter)}>
                  Review
                </Button>
              )}
            </Stack>
          </Box>
        ))}
      </Stack>
      <Typography component="p" variant="caption" sx={{ color: "text.secondary", mt: 1.5 }}>
        {brief.writtenBy === "AI"
          ? "Written by AI from your scan results. Figures are computed, not generated."
          : "Summary of your scan results."}
      </Typography>
    </Card>
  );
}
```

The "opens the action's link" test clicks a button named `/review/i`. The button text is
"Review", so its accessible name matches.

- [ ] **Step 5: Run the card tests**

Run: `cd frontend && npx vitest run src/screens/BriefCard.test.tsx`
Expected: PASS. If `formatMoney` renders `"€1,200.00"`, the `/1,200\.00/` matcher still passes.
Confirm with `src/format/money.test.ts` if unsure.

- [ ] **Step 6: Mount the card on the dashboard and wire the navigation**

In `Dashboard.tsx`:
- add `onOpenLink?: (view: string, seatsFilter: string | null) => void;` to `DashboardProps`,
  and destructure it;
- in the final `return`, add this right after `<DashboardFrame>`, before `<Reconciliation`:

```tsx
      {jobId !== null && (status === "COMPLETE" || status === "PARTIAL") && (
        <BriefCard jobId={jobId} onOpenLink={onOpenLink} />
      )}
```

In `App.tsx`, where `Dashboard` is rendered (next to `onShowMissedSeats={...}`), add:

```tsx
                onOpenLink={(target, seatsFilter) => {
                  if (target === "seats") {
                    setSeatsFilter((seatsFilter ?? "") as SeatsFilterValue);
                    setView("seats");
                  } else if (target === "ai" || target === "security" || target === "settings") {
                    setView(target);
                  }
                }}
```

`SeatsFilterValue` gains `"AT_RISK"` and `"NEVER_USED"` in Task 11. Until then, the cast
compiles, and the Seats screen ignores an unknown filter.

Add an App or Dashboard test in the existing style. It mocks `/brief` and asserts that the card
shows while `/savings` still resolves independently. This is the "Bedrock slow" review-focus
item: a never-resolving `/brief` promise must not block the Reconciliation panel. Use
`mockImplementation` with a promise that never resolves for `/brief`, then assert the
reconciliation content is visible.

- [ ] **Step 7: Run the frontend suite**

Run: `cd frontend && npx vitest run --coverage`
Expected: every test PASS, and the coverage thresholds met.

- [ ] **Step 8: Commit**

```bash
git add frontend/src
git commit -m "Insights: dashboard brief card (figures from facts, AI label follows writtenBy)

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 11: Frontend: why, at-risk, never-used, renewal group, History line

**Files:**
- Modify: `frontend/src/api/types.ts` (`SeatDto.why/atRisk/neverUsed`, `SeatSignalsDto.why`, `RenewalPlanDto.atRiskBeforeRenewal`, `HistoryDto.neverUsedLicenceCount`)
- Modify: `screens/Seats.tsx` (filters), `screens/SeatTable.tsx` (qualifiers and tooltip), `screens/EvidenceDrawer.tsx` (why paragraph), `screens/RenewalPlan.tsx` (group), `screens/History.tsx` (line)
- Test: each screen's existing `.test.tsx`

**Interfaces:**
- Consumes: Tasks 1–4 and 9 fields.
- Produces: `SeatsFilterValue = DormancyState | "" | "MISSED_BY_LAST_LOGIN" | "AT_RISK" | "NEVER_USED"`.

- [ ] **Step 1: Extend the types**

```ts
// in SeatDto:
  /** Plain-language reason for the verdict, from a template (never AI). */
  why: string;
  /** A projection, never a verdict; never part of savings. */
  atRisk: { projectedDormantOn: string; beforeRenewal: boolean } | null;
  /** Licence first seen 30+ days ago on a seat with no recorded activity at all. */
  neverUsed: boolean;
// in SeatSignalsDto:
  why: string;
// in RenewalPlanDto:
  atRiskBeforeRenewal: {
    seatCount: number;
    monthlyTotal: Money | null;
    unpricedLicenceCount: number;
    seats: Array<{ seatId: string; primaryEmail: string; projectedDormantOn: string; monthly: Money | null }>;
  } | null;
// in HistoryDto:
  neverUsedLicenceCount: number;
```

Then update every test fixture object that builds a `SeatDto`, `SeatSignalsDto`,
`RenewalPlanDto` or `HistoryDto` so it type-checks. Find them with
`grep -rln "lastLoginMisleading:" src` and the like. Add `why: "…", atRisk: null, neverUsed: false`
and the others.

- [ ] **Step 2: Write the failing tests**

- **`Seats.test.tsx`:** choosing the "Likely unused by renewal" filter fetches a URL containing
  `atRisk=true`, and "Never used" fetches one containing `neverUsed=true`. Mirror the existing
  `MISSED_BY_LAST_LOGIN` test.
- **`SeatTable.test.tsx`:**
  - a row with `atRisk: { projectedDormantOn: "2026-12-01", beforeRenewal: true }` shows the text
    "· at risk by 1 Dec 2026";
  - a row with `neverUsed: true` shows "· never used";
  - the row's `why` is available as the status cell's `title` or tooltip:
    `expect(screen.getByTitle(seat.why))`.
- **`EvidenceDrawer.test.tsx`:** the drawer shows the signals' `why` text as a paragraph under the
  heading.
- **`RenewalPlan.test.tsx`:** with `atRiskBeforeRenewal: { seatCount: 2, monthlyTotal: { minorUnits: 5060, currency: "EUR" }, … }`,
  the plan shows a "Likely unused by renewal" heading and the text
  "Not included in the releasable total".
- **`History.test.tsx`:** with `neverUsedLicenceCount: 3`, it shows "3 licences bought at least
  30 days ago have never been used". With `0`, the line is absent.

Write each as a concrete test in the file's existing style, with the exact strings above.

- [ ] **Step 3: Run them and watch them fail**

Run: `cd frontend && npx vitest run src/screens`
Expected: the new assertions FAIL.

- [ ] **Step 4: Implement**

- **`Seats.tsx`:**
  - extend `SeatsFilterValue` with `| "AT_RISK" | "NEVER_USED"`;
  - add to `FILTER_OPTIONS`:
    `{ value: "AT_RISK", label: "Likely unused by renewal" }` and
    `{ value: "NEVER_USED", label: "Never used" }`;
  - in `buildSeatsUrl`, mirror the `MISSED_BY_LAST_LOGIN` branch:
    `if (filter === "AT_RISK") params.set("atRisk", "true");` and
    `if (filter === "NEVER_USED") params.set("neverUsed", "true");`.
    Make sure neither is sent as `state`.
- **`SeatTable.tsx`:**
  - put `title={seat.why}` on the status `<TableCell data-state=...>`;
  - after the `seat.lastLoginMisleading` qualifier, add:

```tsx
          {seat.atRisk && (
            <Typography component="span" variant="caption" sx={{ color: "warning.dark" }}>
              {" "}· at risk by {formatShortDate(seat.atRisk.projectedDormantOn)}
            </Typography>
          )}
          {seat.neverUsed && (
            <Typography component="span" variant="caption" sx={{ color: "text.secondary" }}>
              {" "}· never used
            </Typography>
          )}
```

  If `formatShortDate` renders "1 Dec 2026", the test string matches. If it doesn't, use the
  exact output of `formatShortDate("2026-12-01")` from `src/format/date.test.ts` in the test.
- **`EvidenceDrawer.tsx`:** under the heading block (the `Typography` at about line 160), add
  `{signals && <Typography component="p" variant="body1" sx={{ mt: 1 }}>{signals.why}</Typography>}`,
  using the variable name the component already uses for the loaded `SeatSignalsDto`.
- **`RenewalPlan.tsx`:** after the READY plan's table, when `plan.atRiskBeforeRenewal` is
  present, render a `Box` holding:
  - an `h3` "Likely unused by renewal";
  - a sentence: "{seatCount} seats are projected to go unused before your renewal ({formatMoneyOrDash(monthlyTotal)} a month). This is a projection. Not included in the releasable total.";
  - a small list of `primaryEmail — projected {formatShortDate(projectedDormantOn)}`.
- **`History.tsx`:** in the latest-change panel, when `history.neverUsedLicenceCount > 0`, render
  `<Typography component="p" variant="body2">{n} licences bought at least 30 days ago have never been used.</Typography>`.

- [ ] **Step 5: Run the frontend suite with coverage**

Run: `cd frontend && npx vitest run --coverage`
Expected: every test PASS, and the thresholds met.

- [ ] **Step 6: Commit**

```bash
git add frontend/src
git commit -m "Insights: why tooltip, at-risk and never-used flags and filters, renewal group, History line

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 12: Docs, the full verification run, and the manual Bedrock check list

**Files:**
- Modify: `README.md`, `docs/DATA-INVENTORY.md`, `docs/legal/privacy-policy.md`, `docs/legal/data-processing-agreement.md`, `docs/STATUS.md`, `docs/progress.md`

- [ ] **Step 1: `README.md`**

In the backend environment-variable table, add:
- `AI_ENABLED` (default `false`);
- `AI_MODEL` (default `anthropic.claude-opus-5`);
- a note that with AI on, `AWS_REGION` must be `eu-west-1`. The app refuses to start otherwise,
  and credentials come from the task role.

Add a "Deploying AI insights" subsection:
1. Grant the task role `bedrock-mantle:CreateInference` on `anthropic.claude-opus-5` in
   `eu-west-1`.
2. Set zero data retention for the region once:
   `curl -X PUT https://bedrock-mantle.eu-west-1.api.aws/v1/data_retention -H "x-api-key: $BEDROCK_API_KEY" -H "Content-Type: application/json" -d '{"mode":"none"}'`.
3. Set `AI_ENABLED=true`.

- [ ] **Step 2: `docs/DATA-INVENTORY.md`**
- §2: add rows for `scan_brief`, which holds aggregate facts and wording (no personal data;
  deleted with its scan), and `brief_ai_attempt` (tenant id and timestamp only; kept 2 days).
- §3: add the matching retention rows.
- §4 "Who it goes to": add Amazon Bedrock in `eu-west-1`. It receives aggregate figures only
  (counts, sums, dates, plan type), and never a name, email, Google id or org unit, as enforced by
  `BriefPromptPrivacyTest`. Bedrock doesn't store inputs or outputs by default, the account is set
  to retention mode `none`, and Anthropic has no access.
- Name the verification sources, as spec §8 does.

- [ ] **Step 3: The legal drafts**
- **Privacy policy §6:** add a row: `Amazon Web Services (Amazon Bedrock) | Writing the AI summary on the dashboard, from aggregate figures only | EU, Ireland (eu-west-1)`.
- **Privacy policy §9:** add a sentence after the list, using the spec §6 wording: *"The AI summary is generated by Amazon Bedrock in the EU (Ireland) from aggregate figures only. No names or email addresses are sent. Amazon Bedrock does not store the request or use it to train models, and Anthropic, the model's maker, has no access to it."*
- **DPA Annex 3:** add the same Bedrock row. In Annex 2 "Data minimisation", add "the AI summary receives aggregate figures only".

- [ ] **Step 4: `docs/STATUS.md` and `docs/progress.md`**
- **STATUS:** in §0 or §7, add AI insights Phase 1 as built, with the new test counts from
  Step 5.
- **STATUS, under "Still to check once an AWS account exists"**, list:
  - one real call from `eu-west-1` with `AI_ENABLED=true`, confirming the brief comes back
    `writtenBy: AI`;
  - that account retention mode `none` is accepted for Opus 5;
  - the forced-tool response shape (`stop_reason` is `tool_use`, and the tool input parses).
- **progress.md:** add a dated entry.

- [ ] **Step 5: Run the full verification**

Run: `cd backend && ./gradlew check --rerun-tasks`, then `cd frontend && npx vitest run --coverage`.
Expected: both green with the coverage gates. Record the exact test counts in STATUS and
progress.

- [ ] **Step 6: Commit and push**

```bash
git add README.md docs
git commit -m "Docs: AI insights Phase 1 (data inventory, legal drafts, deploy steps, status)

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
git push origin master
```

---

## Self-review (done while writing)

- **Spec coverage:**
  - §2.1 → Task 1
  - §2.2 → Tasks 2 and 4
  - §2.3 → Task 3
  - §2.4 → Tasks 5, 6, 7 and 10
  - §3.1 → Task 8
  - §3.2 → Task 6
  - §3.3 → Tasks 7 and 9
  - §3.4 → Tasks 7 and 8
  - §3.5 → Task 8
  - §4 → Task 7
  - §5 → the tests in every task
  - §6 → Task 12
  - §7 is design, not code
  - §8's live checks → Task 12, Step 4
- **Types used across tasks:**
  - `BriefFacts`, `BriefAction`, `BriefFigure`, `BriefLink`, `BriefText`, `BriefActionText`,
    `WrittenBy` and `RejectReason` are defined in Tasks 5 and 6 and used unchanged in Tasks 7–10;
  - `StoredBrief` (Task 7) is used in Task 9;
  - `AtRisk` / `AtRiskProjector.project` (Task 2) are used in Tasks 4 and 7;
  - `neverUsedSeatIds` (Task 3) is used in Tasks 7 and 9;
  - `InsightPricing.licences` (Task 4) is used in Task 7.
- **Review Focus:** each of the five items has a test in its owning task (Task 6 validator
  formats and 2-step; Task 7 hash, clean domain and fallback; Task 10 independent loading;
  Task 2 consistency).
- **Known build-time checks, not assumptions:**
  - the SDK's Kotlin and Jackson compatibility (Task 8, Step 1);
  - exact SDK builder names (Task 8, Step 7, compile-fix);
  - checked while writing, so they're stated as facts, not branches: V9's composite key exists;
    `jackson-module-kotlin` is absent (added in Task 7); there is no `Clock` bean; and
    `ArchitectureTest`'s engine rule doesn't scan `insight/`.
