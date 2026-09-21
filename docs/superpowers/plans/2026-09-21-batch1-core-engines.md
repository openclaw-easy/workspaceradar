# Batch 1 — Core Engines Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build the three pure decision engines and the fake Google client, so the product can compute a provenance-tagged euro savings figure from a fixture domain with no database and no network.

**Architecture:** Three pure Kotlin modules — `dormancy`, `pricing`, `savings` — take data in and return verdicts, with no I/O of any kind. A `GoogleWorkspaceClient` interface sits in front of Google, with a fixture-driven fake behind it. Batch 1 ends with an end-to-end test that drives the fake through all three engines and asserts a known euro figure to the cent.

**Tech Stack:** Kotlin 2.0, JDK 21, Spring Boot 3.3, Gradle (Kotlin DSL), JUnit 5, AssertJ

**Spec:** [`docs/superpowers/specs/2026-09-21-licence-reclamation-design.md`](../specs/2026-09-21-licence-reclamation-design.md)

**Batch position:** Batch 1 of 3. Batch 2 adds persistence, the scan pipeline, OAuth and the REST API. Batch 3 adds the React frontend. Nothing in Batch 1 depends on Batch 2 or 3.

## Global Constraints

Copied verbatim from the spec. Every task's requirements implicitly include this section.

- **Money is stored as integer minor units with an explicit currency. No floating point anywhere in the money path.** No `Double`, `Float` or `BigDecimal` in any money type, signature or intermediate value.
- **Absence of data is `UNKNOWN`, never `DORMANT`.** The engine is biased toward under-claiming.
- **Price per resolved SKU — never a flat assumed per-seat rate.** Resolution order is `tenant_sku_price_override` → `sku_price` → `UNPRICED`.
- **Every figure carries a provenance tag** — `MEASURED`, `LIST_PRICE_ESTIMATE` or `ADMIN_DECLARED`.
- **No savings type may expose an unqualified total.** Every monetary total is qualified by realisability (`realisableNow` / `realisableAtRenewal`). A field named `total` is a spec violation.
- **Dormancy threshold is 30–180 days, default 90.** Values outside that range are rejected, not clamped.
- **The usage snapshot date is never today.** Resolution walks back from `today − 2` and gives up at `today − 7`.
- **No mutating Google API call may exist in any compiled code path.** Read-only only.
- **No restricted (content) OAuth scope.** Directory, Reports and Licensing only.
- Package root: `com.licencereclaim`. Source set: `backend/src/main/kotlin`, tests `backend/src/test/kotlin`.

## Review Focus

Five failure modes the spec implies that no task's happy path exercises. Each has a test pinned to the task that owns the code.

1. **Every sampled usage date returns empty** — the resolver must fail loudly rather than let the pipeline report an entire domain as dormant. *(Task 7)*
2. **A seat holds two licences** — must be priced once per licence and never double-counted into a single seat's savings line. *(Task 4)*
3. **A suspended seat holds no licence at all** — it is dormant but contributes zero money; it must not be counted as an unpriced dormant seat either. *(Task 5)*
4. **A list price exists but in the wrong currency** — must resolve to `UNPRICED`, never be treated as if the numbers were comparable. *(Task 4)*
5. **A threshold outside 30–180, or a negative/overflowing money amount** — must be rejected at construction, not silently accepted. *(Tasks 2 and 3)*

---

## File Structure

```
backend/
  build.gradle.kts                    Gradle build, Kotlin + Spring Boot + test deps
  settings.gradle.kts                 project name
  src/main/kotlin/com/licencereclaim/
    LicenceReclaimApplication.kt      Spring Boot entry point
    money/Money.kt                    Money value type + Currency enum
    dormancy/
      DormancyModel.kt                DormancyState, Confidence, ActivitySignal, SeatActivityInput, DormancyVerdict
      DormancyEngine.kt               pure: the spec section 8 decision table
    pricing/
      PricingModel.kt                 PriceProvenance, SkuPrice, PriceOverride, PricedLicence
      PricingEngine.kt                pure: override -> list price -> UNPRICED
    savings/
      SavingsModel.kt                 PlanType, SavingsSummary, SeatSavingsInput
      SavingsEngine.kt                pure: verdicts + prices + plan -> qualified totals
    google/
      GoogleWorkspaceClient.kt        interface
      GoogleModel.kt                  GoogleUser, LicenceAssignment, UsageReportRow, UsageReport
      SnapshotDateResolver.kt         walks back to the freshest non-empty report date
  src/test/kotlin/com/licencereclaim/
    money/MoneyTest.kt
    dormancy/DormancyEngineTest.kt
    pricing/PricingEngineTest.kt
    savings/SavingsEngineTest.kt
    google/FakeGoogleWorkspaceClient.kt   fixture-driven implementation
    google/FixtureDomain.kt               the 312-seat domain with a known answer
    google/SnapshotDateResolverTest.kt
    EndToEndFixtureTest.kt                drives fake -> engines -> asserts EUR 916.90
```

Each engine file is pure: no Spring annotations, no repository, no clock lookup except an injected `Clock`. This is what makes them exhaustively testable and is why the differentiator lives here.

---

## Task 1: Project skeleton

**Files:**
- Create: `backend/settings.gradle.kts`
- Create: `backend/build.gradle.kts`
- Create: `backend/src/main/kotlin/com/licencereclaim/LicenceReclaimApplication.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/ApplicationContextTest.kt`

**Interfaces:**
- Consumes: nothing
- Produces: a Gradle project where `./gradlew test` runs; package root `com.licencereclaim`

- [ ] **Step 1: Create the Gradle settings file**

```kotlin
// backend/settings.gradle.kts
rootProject.name = "licence-reclamation"
```

- [ ] **Step 2: Create the build file**

```kotlin
// backend/build.gradle.kts
plugins {
    kotlin("jvm") version "2.0.21"
    kotlin("plugin.spring") version "2.0.21"
    id("org.springframework.boot") version "3.3.5"
    id("io.spring.dependency-management") version "1.1.6"
}

group = "com.licencereclaim"
version = "0.1.0"

java { toolchain { languageVersion = JavaLanguageVersion.of(21) } }

repositories { mavenCentral() }

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.assertj:assertj-core:3.26.3")
}

kotlin { compilerOptions { freeCompilerArgs.add("-Xjsr305=strict") } }

tasks.withType<Test> { useJUnitPlatform() }
```

- [ ] **Step 3: Create the application entry point**

```kotlin
// backend/src/main/kotlin/com/licencereclaim/LicenceReclaimApplication.kt
package com.licencereclaim

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication
class LicenceReclaimApplication

fun main(args: Array<String>) {
    runApplication<LicenceReclaimApplication>(*args)
}
```

- [ ] **Step 4: Write the context test**

```kotlin
// backend/src/test/kotlin/com/licencereclaim/ApplicationContextTest.kt
package com.licencereclaim

import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest

@SpringBootTest
class ApplicationContextTest {
    @Test
    fun `application context loads`() {
    }
}
```

- [ ] **Step 5: Run the test**

Run: `cd backend && ./gradlew test`
Expected: PASS. If the Gradle wrapper is absent, generate it first with `gradle wrapper --gradle-version 8.10`.

- [ ] **Step 6: Commit**

```bash
git add backend/
git commit -m "Add Kotlin/Spring Boot project skeleton"
```

---

## Task 2: Money value type

Money is the foundation of every figure the product shows. It exists so that no float ever enters the money path (Global Constraints).

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/money/Money.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/money/MoneyTest.kt`

**Interfaces:**
- Consumes: nothing
- Produces:
  - `enum class Currency { EUR, USD, GBP }`
  - `data class Money(val minorUnits: Long, val currency: Currency)`
  - `Money.plus(other: Money): Money` — throws `IllegalArgumentException` on currency mismatch
  - `Money.times(count: Int): Money`
  - `Money.Companion.zero(currency: Currency): Money`
  - `Money.format(): String` — e.g. `"916.90 EUR"`

- [ ] **Step 1: Write the failing tests**

```kotlin
// backend/src/test/kotlin/com/licencereclaim/money/MoneyTest.kt
package com.licencereclaim.money

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class MoneyTest {

    @Test
    fun `adds two amounts in the same currency`() {
        val sum = Money(1380, Currency.EUR) + Money(2200, Currency.EUR)
        assertThat(sum).isEqualTo(Money(3580, Currency.EUR))
    }

    @Test
    fun `refuses to add different currencies`() {
        assertThatThrownBy { Money(100, Currency.EUR) + Money(100, Currency.USD) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("currency")
    }

    @Test
    fun `multiplies by a seat count`() {
        assertThat(Money(1380, Currency.EUR) * 40).isEqualTo(Money(55_200, Currency.EUR))
    }

    @Test
    fun `rejects a negative amount`() {
        assertThatThrownBy { Money(-1, Currency.EUR) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `rejects a multiplication that would overflow`() {
        assertThatThrownBy { Money(Long.MAX_VALUE / 2, Currency.EUR) * 3 }
            .isInstanceOf(ArithmeticException::class.java)
    }

    @Test
    fun `formats as major units with two decimals`() {
        assertThat(Money(91_690, Currency.EUR).format()).isEqualTo("916.90 EUR")
    }

    @Test
    fun `zero is zero in the given currency`() {
        assertThat(Money.zero(Currency.EUR)).isEqualTo(Money(0, Currency.EUR))
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `cd backend && ./gradlew test --tests '*MoneyTest*'`
Expected: FAIL — unresolved reference `Money` / `Currency`.

- [ ] **Step 3: Write the implementation**

```kotlin
// backend/src/main/kotlin/com/licencereclaim/money/Money.kt
package com.licencereclaim.money

enum class Currency { EUR, USD, GBP }

/**
 * An amount of money in integer minor units (cents). No floating point ever
 * enters the money path -- see the spec's data model section.
 */
data class Money(val minorUnits: Long, val currency: Currency) {

    init {
        require(minorUnits >= 0) { "money cannot be negative: $minorUnits" }
    }

    operator fun plus(other: Money): Money {
        require(currency == other.currency) {
            "cannot add different currency: $currency and ${other.currency}"
        }
        return Money(Math.addExact(minorUnits, other.minorUnits), currency)
    }

    operator fun times(count: Int): Money {
        require(count >= 0) { "count cannot be negative: $count" }
        return Money(Math.multiplyExact(minorUnits, count.toLong()), currency)
    }

    fun format(): String = "%d.%02d %s".format(minorUnits / 100, minorUnits % 100, currency)

    companion object {
        fun zero(currency: Currency) = Money(0, currency)
    }
}
```

- [ ] **Step 4: Run the tests to verify they pass**

Run: `cd backend && ./gradlew test --tests '*MoneyTest*'`
Expected: PASS, 7 tests.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/kotlin/com/licencereclaim/money backend/src/test/kotlin/com/licencereclaim/money
git commit -m "Add Money value type with integer minor units"
```

---

## Task 3: Dormancy engine

This is the product's differentiator. It implements the decision table in spec section 8 exactly, including the rule that governs everything else: **absence of data is `UNKNOWN`, never `DORMANT`.**

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/dormancy/DormancyModel.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/dormancy/DormancyEngine.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/dormancy/DormancyEngineTest.kt`

**Interfaces:**
- Consumes: nothing (pure)
- Produces:
  - `enum class DormancyState { DORMANT, ACTIVE, UNKNOWN }`
  - `enum class Confidence { HIGH, DEGRADED }`
  - `data class ActivitySignal(val signalKey: String, val reportDate: LocalDate, val lastActiveAt: Instant?)`
  - `data class SeatActivityInput(val seatId: UUID, val createdAt: Instant, val suspended: Boolean, val signals: List<ActivitySignal>, val sampledDates: Set<LocalDate>, val fetchedDates: Set<LocalDate>, val presentInAnyReport: Boolean)`
  - `data class DormancyVerdict(val seatId: UUID, val state: DormancyState, val lastActivityAt: Instant?, val daysInactive: Int?, val thresholdDays: Int, val determiningSignal: String?, val confidence: Confidence, val suspended: Boolean)`
  - `class DormancyEngine { fun judge(input: SeatActivityInput, snapshotDate: LocalDate, thresholdDays: Int): DormancyVerdict }`

**Evaluation order** (the order is load-bearing; a later rule must never pre-empt an earlier one):
1. reject a threshold outside 30–180
2. suspended → `DORMANT`, `suspended = true`
3. created on or after the cutoff → `ACTIVE` (too new to judge)
4. any signal active on or after the cutoff → `ACTIVE`
5. not present in any report → `UNKNOWN`
6. otherwise → `DORMANT`, confidence `HIGH` if every sampled date was fetched, else `DEGRADED`

- [ ] **Step 1: Write the failing tests — one per row of the spec's decision table**

```kotlin
// backend/src/test/kotlin/com/licencereclaim/dormancy/DormancyEngineTest.kt
package com.licencereclaim.dormancy

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

class DormancyEngineTest {

    private val engine = DormancyEngine()
    private val snapshot: LocalDate = LocalDate.of(2026, 9, 16)
    private val threshold = 90
    private val sampled = setOf(snapshot, snapshot.minusDays(30), snapshot.minusDays(60), snapshot.minusDays(90))

    private fun at(date: LocalDate): Instant = date.atStartOfDay(ZoneOffset.UTC).toInstant()

    private fun input(
        createdAt: Instant = at(snapshot.minusDays(400)),
        suspended: Boolean = false,
        signals: List<ActivitySignal> = emptyList(),
        fetched: Set<LocalDate> = sampled,
        present: Boolean = true,
    ) = SeatActivityInput(
        seatId = UUID.randomUUID(),
        createdAt = createdAt,
        suspended = suspended,
        signals = signals,
        sampledDates = sampled,
        fetchedDates = fetched,
        presentInAnyReport = present,
    )

    @Test
    fun `a signal inside the threshold makes the seat active`() {
        val verdict = engine.judge(
            input(signals = listOf(
                ActivitySignal("gmail:timestamp_last_interaction", snapshot, at(snapshot.minusDays(3))),
            )),
            snapshot, threshold,
        )
        assertThat(verdict.state).isEqualTo(DormancyState.ACTIVE)
        assertThat(verdict.determiningSignal).isEqualTo("gmail:timestamp_last_interaction")
        assertThat(verdict.daysInactive).isEqualTo(3)
    }

    @Test
    fun `the most recent signal wins when several report activity`() {
        val verdict = engine.judge(
            input(signals = listOf(
                ActivitySignal("accounts:last_login_time", snapshot, at(snapshot.minusDays(40))),
                ActivitySignal("drive:timestamp_last_active_usage", snapshot, at(snapshot.minusDays(2))),
            )),
            snapshot, threshold,
        )
        assertThat(verdict.determiningSignal).isEqualTo("drive:timestamp_last_active_usage")
        assertThat(verdict.daysInactive).isEqualTo(2)
    }

    @Test
    fun `activity older than the threshold does not rescue the seat`() {
        val verdict = engine.judge(
            input(signals = listOf(
                ActivitySignal("accounts:last_login_time", snapshot, at(snapshot.minusDays(120))),
            )),
            snapshot, threshold,
        )
        assertThat(verdict.state).isEqualTo(DormancyState.DORMANT)
        assertThat(verdict.daysInactive).isEqualTo(120)
        assertThat(verdict.confidence).isEqualTo(Confidence.HIGH)
    }

    @Test
    fun `no activity with every sample date fetched is dormant with high confidence`() {
        val verdict = engine.judge(input(), snapshot, threshold)
        assertThat(verdict.state).isEqualTo(DormancyState.DORMANT)
        assertThat(verdict.confidence).isEqualTo(Confidence.HIGH)
        assertThat(verdict.lastActivityAt).isNull()
        assertThat(verdict.daysInactive).isNull()
    }

    @Test
    fun `a missing sample date degrades confidence but stays dormant`() {
        val verdict = engine.judge(
            input(fetched = sampled - snapshot.minusDays(60)),
            snapshot, threshold,
        )
        assertThat(verdict.state).isEqualTo(DormancyState.DORMANT)
        assertThat(verdict.confidence).isEqualTo(Confidence.DEGRADED)
    }

    @Test
    fun `a seat absent from every report is unknown, never dormant`() {
        val verdict = engine.judge(input(present = false), snapshot, threshold)
        assertThat(verdict.state).isEqualTo(DormancyState.UNKNOWN)
    }

    @Test
    fun `a seat created inside the threshold window is too new to judge`() {
        val verdict = engine.judge(
            input(createdAt = at(snapshot.minusDays(10)), present = false),
            snapshot, threshold,
        )
        assertThat(verdict.state).isEqualTo(DormancyState.ACTIVE)
        assertThat(verdict.determiningSignal).isEqualTo("accounts:creation_time")
    }

    @Test
    fun `a suspended seat is dormant and flagged`() {
        val verdict = engine.judge(input(suspended = true), snapshot, threshold)
        assertThat(verdict.state).isEqualTo(DormancyState.DORMANT)
        assertThat(verdict.suspended).isTrue()
    }

    @Test
    fun `suspension beats the too-new rule`() {
        val verdict = engine.judge(
            input(createdAt = at(snapshot.minusDays(5)), suspended = true),
            snapshot, threshold,
        )
        assertThat(verdict.state).isEqualTo(DormancyState.DORMANT)
        assertThat(verdict.suspended).isTrue()
    }

    @Test
    fun `a signal that reported no interaction does not count as activity`() {
        val verdict = engine.judge(
            input(signals = listOf(ActivitySignal("gmail:timestamp_last_interaction", snapshot, null))),
            snapshot, threshold,
        )
        assertThat(verdict.state).isEqualTo(DormancyState.DORMANT)
    }

    @Test
    fun `rejects a threshold below 30 or above 180`() {
        assertThatThrownBy { engine.judge(input(), snapshot, 29) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { engine.judge(input(), snapshot, 181) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `cd backend && ./gradlew test --tests '*DormancyEngineTest*'`
Expected: FAIL — unresolved reference `DormancyEngine`.

- [ ] **Step 3: Write the model**

```kotlin
// backend/src/main/kotlin/com/licencereclaim/dormancy/DormancyModel.kt
package com.licencereclaim.dormancy

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

enum class DormancyState { DORMANT, ACTIVE, UNKNOWN }

enum class Confidence { HIGH, DEGRADED }

/** One activity signal read from one usage report. [lastActiveAt] is null when the report
 *  covered this seat but showed no interaction. */
data class ActivitySignal(
    val signalKey: String,
    val reportDate: LocalDate,
    val lastActiveAt: Instant?,
)

data class SeatActivityInput(
    val seatId: UUID,
    val createdAt: Instant,
    val suspended: Boolean,
    val signals: List<ActivitySignal>,
    /** Report dates the pipeline intended to sample. */
    val sampledDates: Set<LocalDate>,
    /** Report dates the pipeline actually retrieved. A shortfall degrades confidence. */
    val fetchedDates: Set<LocalDate>,
    /** False when this seat appeared in none of the retrieved reports. */
    val presentInAnyReport: Boolean,
)

data class DormancyVerdict(
    val seatId: UUID,
    val state: DormancyState,
    val lastActivityAt: Instant?,
    val daysInactive: Int?,
    val thresholdDays: Int,
    val determiningSignal: String?,
    val confidence: Confidence,
    val suspended: Boolean,
)
```

- [ ] **Step 4: Write the engine**

```kotlin
// backend/src/main/kotlin/com/licencereclaim/dormancy/DormancyEngine.kt
package com.licencereclaim.dormancy

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Pure. Implements the decision table in the V1 design spec, section 8.
 *
 * The governing rule is that absence of data is UNKNOWN and never DORMANT: over-claiming
 * dormancy is the accuracy failure that would destroy the product's differentiator, so the
 * engine is deliberately biased toward under-claiming.
 */
class DormancyEngine {

    fun judge(input: SeatActivityInput, snapshotDate: LocalDate, thresholdDays: Int): DormancyVerdict {
        require(thresholdDays in MIN_THRESHOLD_DAYS..MAX_THRESHOLD_DAYS) {
            "threshold must be between $MIN_THRESHOLD_DAYS and $MAX_THRESHOLD_DAYS days, was $thresholdDays"
        }

        val cutoff = snapshotDate.minusDays(thresholdDays.toLong()).atStartOfDay(ZoneOffset.UTC).toInstant()
        val snapshotInstant = snapshotDate.atStartOfDay(ZoneOffset.UTC).toInstant()
        val latest = input.signals.filter { it.lastActiveAt != null }.maxByOrNull { it.lastActiveAt!! }

        fun verdict(
            state: DormancyState,
            signal: String?,
            lastActivityAt: Instant? = latest?.lastActiveAt,
            confidence: Confidence = Confidence.HIGH,
        ) = DormancyVerdict(
            seatId = input.seatId,
            state = state,
            lastActivityAt = lastActivityAt,
            daysInactive = lastActivityAt?.let { Duration.between(it, snapshotInstant).toDays().toInt() },
            thresholdDays = thresholdDays,
            determiningSignal = signal,
            confidence = confidence,
            suspended = input.suspended,
        )

        // 1. A suspended seat is already reclaimable, whatever else is true of it.
        if (input.suspended) return verdict(DormancyState.DORMANT, SUSPENDED_SIGNAL)

        // 2. A seat created inside the window has not existed long enough to look dormant.
        if (!input.createdAt.isBefore(cutoff)) {
            return verdict(DormancyState.ACTIVE, CREATION_SIGNAL, lastActivityAt = input.createdAt)
        }

        // 3. Any signal inside the window means the seat is in use.
        if (latest != null && !latest.lastActiveAt!!.isBefore(cutoff)) {
            return verdict(DormancyState.ACTIVE, latest.signalKey)
        }

        // 4. No data at all about this seat is not evidence of dormancy.
        if (!input.presentInAnyReport) return verdict(DormancyState.UNKNOWN, null)

        // 5. Genuinely dormant. Confidence reflects how completely we covered the window.
        val complete = input.fetchedDates.containsAll(input.sampledDates)
        return verdict(
            DormancyState.DORMANT,
            latest?.signalKey,
            confidence = if (complete) Confidence.HIGH else Confidence.DEGRADED,
        )
    }

    companion object {
        const val MIN_THRESHOLD_DAYS = 30
        const val MAX_THRESHOLD_DAYS = 180
        const val DEFAULT_THRESHOLD_DAYS = 90
        private const val SUSPENDED_SIGNAL = "accounts:is_disabled"
        private const val CREATION_SIGNAL = "accounts:creation_time"
    }
}
```

- [ ] **Step 5: Run the tests to verify they pass**

Run: `cd backend && ./gradlew test --tests '*DormancyEngineTest*'`
Expected: PASS, 11 tests.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/kotlin/com/licencereclaim/dormancy backend/src/test/kotlin/com/licencereclaim/dormancy
git commit -m "Add dormancy engine implementing the spec decision table"
```

---

## Task 4: Pricing engine

Resolves a price for one licence. Because no Google API returns a price (spec section 2.1), this is where the measured SKU meets a supplied number, and where the provenance tag is assigned.

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/pricing/PricingModel.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/pricing/PricingEngine.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/pricing/PricingEngineTest.kt`

**Interfaces:**
- Consumes: `Money`, `Currency` from Task 2
- Produces:
  - `enum class PriceProvenance { ADMIN_DECLARED, LIST_PRICE_ESTIMATE, UNPRICED }`
  - `data class SkuPrice(val skuId: String, val monthlyPrice: Money, val source: String, val effectiveFrom: LocalDate)`
  - `data class PriceOverride(val skuId: String, val monthlyPrice: Money)`
  - `data class PricedLicence(val seatId: UUID, val skuId: String, val monthlyAmount: Money?, val provenance: PriceProvenance)`
  - `class PricingEngine { fun price(seatId: UUID, skuId: String, tenantCurrency: Currency, overrides: Map<String, PriceOverride>, listPrices: List<SkuPrice>, asOf: LocalDate): PricedLicence }`

- [ ] **Step 1: Write the failing tests**

```kotlin
// backend/src/test/kotlin/com/licencereclaim/pricing/PricingEngineTest.kt
package com.licencereclaim.pricing

import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID

class PricingEngineTest {

    private val engine = PricingEngine()
    private val seat: UUID = UUID.randomUUID()
    private val today: LocalDate = LocalDate.of(2026, 9, 21)
    private val standard = "1010020027"

    private fun listPrice(minor: Long, currency: Currency = Currency.EUR, from: LocalDate = LocalDate.of(2025, 1, 1)) =
        SkuPrice(standard, Money(minor, currency), "google-list-2026-01", from)

    @Test
    fun `uses the list price when there is no override`() {
        val priced = engine.price(seat, standard, Currency.EUR, emptyMap(), listOf(listPrice(1380)), today)
        assertThat(priced.monthlyAmount).isEqualTo(Money(1380, Currency.EUR))
        assertThat(priced.provenance).isEqualTo(PriceProvenance.LIST_PRICE_ESTIMATE)
    }

    @Test
    fun `an admin override beats the list price`() {
        val priced = engine.price(
            seat, standard, Currency.EUR,
            mapOf(standard to PriceOverride(standard, Money(1150, Currency.EUR))),
            listOf(listPrice(1380)), today,
        )
        assertThat(priced.monthlyAmount).isEqualTo(Money(1150, Currency.EUR))
        assertThat(priced.provenance).isEqualTo(PriceProvenance.ADMIN_DECLARED)
    }

    @Test
    fun `an unknown sku is unpriced, not zero`() {
        val priced = engine.price(seat, "unknown-sku", Currency.EUR, emptyMap(), listOf(listPrice(1380)), today)
        assertThat(priced.monthlyAmount).isNull()
        assertThat(priced.provenance).isEqualTo(PriceProvenance.UNPRICED)
    }

    @Test
    fun `a list price in another currency is unpriced, never converted`() {
        val priced = engine.price(
            seat, standard, Currency.EUR, emptyMap(),
            listOf(listPrice(1500, currency = Currency.USD)), today,
        )
        assertThat(priced.monthlyAmount).isNull()
        assertThat(priced.provenance).isEqualTo(PriceProvenance.UNPRICED)
    }

    @Test
    fun `an override in another currency is rejected rather than applied`() {
        val priced = engine.price(
            seat, standard, Currency.EUR,
            mapOf(standard to PriceOverride(standard, Money(1150, Currency.USD))),
            listOf(listPrice(1380)), today,
        )
        assertThat(priced.provenance).isEqualTo(PriceProvenance.LIST_PRICE_ESTIMATE)
        assertThat(priced.monthlyAmount).isEqualTo(Money(1380, Currency.EUR))
    }

    @Test
    fun `picks the most recent price that has taken effect`() {
        val priced = engine.price(
            seat, standard, Currency.EUR, emptyMap(),
            listOf(
                listPrice(1200, from = LocalDate.of(2024, 1, 1)),
                listPrice(1380, from = LocalDate.of(2025, 1, 1)),
                listPrice(1600, from = LocalDate.of(2027, 1, 1)),
            ),
            today,
        )
        assertThat(priced.monthlyAmount).isEqualTo(Money(1380, Currency.EUR))
    }

    @Test
    fun `two licences on one seat are priced independently`() {
        val plus = "1010020020"
        val prices = listOf(listPrice(1380), SkuPrice(plus, Money(2200, Currency.EUR), "google-list-2026-01", LocalDate.of(2025, 1, 1)))
        val a = engine.price(seat, standard, Currency.EUR, emptyMap(), prices, today)
        val b = engine.price(seat, plus, Currency.EUR, emptyMap(), prices, today)
        assertThat(a.monthlyAmount).isEqualTo(Money(1380, Currency.EUR))
        assertThat(b.monthlyAmount).isEqualTo(Money(2200, Currency.EUR))
        assertThat(a.seatId).isEqualTo(b.seatId)
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `cd backend && ./gradlew test --tests '*PricingEngineTest*'`
Expected: FAIL — unresolved reference `PricingEngine`.

- [ ] **Step 3: Write the model**

```kotlin
// backend/src/main/kotlin/com/licencereclaim/pricing/PricingModel.kt
package com.licencereclaim.pricing

import com.licencereclaim.money.Money
import java.time.LocalDate
import java.util.UUID

/** Where a figure's price came from. Shown to the admin beside every amount. */
enum class PriceProvenance { ADMIN_DECLARED, LIST_PRICE_ESTIMATE, UNPRICED }

/** A maintained list price. No Google API supplies this -- see spec section 2.1. */
data class SkuPrice(
    val skuId: String,
    val monthlyPrice: Money,
    val source: String,
    val effectiveFrom: LocalDate,
)

/** A rate the admin told us they actually pay. */
data class PriceOverride(val skuId: String, val monthlyPrice: Money)

data class PricedLicence(
    val seatId: UUID,
    val skuId: String,
    val monthlyAmount: Money?,
    val provenance: PriceProvenance,
) {
    init {
        require((monthlyAmount == null) == (provenance == PriceProvenance.UNPRICED)) {
            "an amount must be present exactly when the licence is priced"
        }
    }
}
```

- [ ] **Step 4: Write the engine**

```kotlin
// backend/src/main/kotlin/com/licencereclaim/pricing/PricingEngine.kt
package com.licencereclaim.pricing

import com.licencereclaim.money.Currency
import java.time.LocalDate
import java.util.UUID

/**
 * Pure. Resolution order is admin override, then maintained list price, then UNPRICED.
 *
 * A price in a currency other than the tenant's is never converted -- we do not hold
 * exchange rates and an invented rate would make the figure untraceable.
 */
class PricingEngine {

    fun price(
        seatId: UUID,
        skuId: String,
        tenantCurrency: Currency,
        overrides: Map<String, PriceOverride>,
        listPrices: List<SkuPrice>,
        asOf: LocalDate,
    ): PricedLicence {
        overrides[skuId]
            ?.takeIf { it.monthlyPrice.currency == tenantCurrency }
            ?.let { return PricedLicence(seatId, skuId, it.monthlyPrice, PriceProvenance.ADMIN_DECLARED) }

        listPrices
            .filter { it.skuId == skuId }
            .filter { it.monthlyPrice.currency == tenantCurrency }
            .filter { !it.effectiveFrom.isAfter(asOf) }
            .maxByOrNull { it.effectiveFrom }
            ?.let { return PricedLicence(seatId, skuId, it.monthlyPrice, PriceProvenance.LIST_PRICE_ESTIMATE) }

        return PricedLicence(seatId, skuId, null, PriceProvenance.UNPRICED)
    }
}
```

- [ ] **Step 5: Run the tests to verify they pass**

Run: `cd backend && ./gradlew test --tests '*PricingEngineTest*'`
Expected: PASS, 7 tests.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/kotlin/com/licencereclaim/pricing backend/src/test/kotlin/com/licencereclaim/pricing
git commit -m "Add pricing engine with provenance resolution"
```

---

## Task 5: Savings engine

Joins dormancy verdicts to priced licences and produces the figure the admin sees. The summary type deliberately has **no unqualified total** — realisability is part of the number, not a caption on it (spec section 9).

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/savings/SavingsModel.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/savings/SavingsEngine.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/savings/SavingsEngineTest.kt`

**Interfaces:**
- Consumes: `DormancyVerdict`, `DormancyState` (Task 3); `PricedLicence`, `PriceProvenance` (Task 4); `Money`, `Currency` (Task 2)
- Produces:
  - `enum class PlanType { FLEXIBLE, ANNUAL_COMMITMENT, UNKNOWN }`
  - `data class SeatSavings(val verdict: DormancyVerdict, val licences: List<PricedLicence>)`
  - `data class SavingsSummary(...)` — see implementation
  - `class SavingsEngine { fun summarise(seats: List<SeatSavings>, planType: PlanType, renewalDate: LocalDate?, currency: Currency): SavingsSummary }`

- [ ] **Step 1: Write the failing tests**

```kotlin
// backend/src/test/kotlin/com/licencereclaim/savings/SavingsEngineTest.kt
package com.licencereclaim.savings

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.dormancy.DormancyVerdict
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricedLicence
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID
import kotlin.reflect.full.memberProperties

class SavingsEngineTest {

    private val engine = SavingsEngine()
    private val renewal: LocalDate = LocalDate.of(2027, 3, 31)

    private fun verdict(state: DormancyState, suspended: Boolean = false, id: UUID = UUID.randomUUID()) =
        DormancyVerdict(id, state, null, null, 90, null, Confidence.HIGH, suspended)

    private fun licence(seatId: UUID, minor: Long?) = PricedLicence(
        seatId, "sku-$minor",
        minor?.let { Money(it, Currency.EUR) },
        if (minor == null) PriceProvenance.UNPRICED else PriceProvenance.LIST_PRICE_ESTIMATE,
    )

    private fun dormantSeat(minor: Long?): SeatSavings {
        val v = verdict(DormancyState.DORMANT)
        return SeatSavings(v, listOf(licence(v.seatId, minor)))
    }

    @Test
    fun `a flexible plan can realise the saving now`() {
        val s = engine.summarise(listOf(dormantSeat(1380)), PlanType.FLEXIBLE, null, Currency.EUR)
        assertThat(s.realisableNow).isEqualTo(Money(1380, Currency.EUR))
        assertThat(s.realisableAtRenewal).isNull()
    }

    @Test
    fun `an annual commitment can only realise at renewal`() {
        val s = engine.summarise(listOf(dormantSeat(1380)), PlanType.ANNUAL_COMMITMENT, renewal, Currency.EUR)
        assertThat(s.realisableNow).isNull()
        assertThat(s.realisableAtRenewal).isEqualTo(Money(1380, Currency.EUR))
        assertThat(s.renewalDate).isEqualTo(renewal)
    }

    @Test
    fun `an unknown plan shows both figures`() {
        val s = engine.summarise(listOf(dormantSeat(1380)), PlanType.UNKNOWN, null, Currency.EUR)
        assertThat(s.realisableNow).isEqualTo(Money(1380, Currency.EUR))
        assertThat(s.realisableAtRenewal).isEqualTo(Money(1380, Currency.EUR))
    }

    @Test
    fun `only dormant seats contribute money`() {
        val active = verdict(DormancyState.ACTIVE)
        val unknown = verdict(DormancyState.UNKNOWN)
        val s = engine.summarise(
            listOf(
                dormantSeat(1380),
                SeatSavings(active, listOf(licence(active.seatId, 2200))),
                SeatSavings(unknown, listOf(licence(unknown.seatId, 2530))),
            ),
            PlanType.FLEXIBLE, null, Currency.EUR,
        )
        assertThat(s.realisableNow).isEqualTo(Money(1380, Currency.EUR))
        assertThat(s.dormantSeatCount).isEqualTo(1)
        assertThat(s.unknownSeatCount).isEqualTo(1)
        assertThat(s.activeSeatCount).isEqualTo(1)
    }

    @Test
    fun `an unpriced dormant seat is counted but adds no money`() {
        val s = engine.summarise(
            listOf(dormantSeat(1380), dormantSeat(null)),
            PlanType.FLEXIBLE, null, Currency.EUR,
        )
        assertThat(s.realisableNow).isEqualTo(Money(1380, Currency.EUR))
        assertThat(s.dormantSeatCount).isEqualTo(2)
        assertThat(s.unpricedDormantSeatCount).isEqualTo(1)
    }

    @Test
    fun `a dormant seat holding no licence at all is not counted as unpriced`() {
        val bare = verdict(DormancyState.DORMANT, suspended = true)
        val s = engine.summarise(
            listOf(dormantSeat(1380), SeatSavings(bare, emptyList())),
            PlanType.FLEXIBLE, null, Currency.EUR,
        )
        assertThat(s.realisableNow).isEqualTo(Money(1380, Currency.EUR))
        assertThat(s.dormantSeatCount).isEqualTo(2)
        assertThat(s.unpricedDormantSeatCount).isZero()
        assertThat(s.suspendedDormantSeatCount).isEqualTo(1)
    }

    @Test
    fun `a seat with two licences counts once but sums both amounts`() {
        val v = verdict(DormancyState.DORMANT)
        val s = engine.summarise(
            listOf(SeatSavings(v, listOf(licence(v.seatId, 1380), licence(v.seatId, 2200)))),
            PlanType.FLEXIBLE, null, Currency.EUR,
        )
        assertThat(s.realisableNow).isEqualTo(Money(3580, Currency.EUR))
        assertThat(s.dormantSeatCount).isEqualTo(1)
    }

    @Test
    fun `breaks the figure down by provenance`() {
        val v = verdict(DormancyState.DORMANT)
        val declared = PricedLicence(v.seatId, "sku-a", Money(1150, Currency.EUR), PriceProvenance.ADMIN_DECLARED)
        val listed = PricedLicence(v.seatId, "sku-b", Money(2200, Currency.EUR), PriceProvenance.LIST_PRICE_ESTIMATE)
        val s = engine.summarise(listOf(SeatSavings(v, listOf(declared, listed))), PlanType.FLEXIBLE, null, Currency.EUR)
        assertThat(s.byProvenance[PriceProvenance.ADMIN_DECLARED]).isEqualTo(Money(1150, Currency.EUR))
        assertThat(s.byProvenance[PriceProvenance.LIST_PRICE_ESTIMATE]).isEqualTo(Money(2200, Currency.EUR))
    }

    @Test
    fun `an empty domain produces zero, not an error`() {
        val s = engine.summarise(emptyList(), PlanType.FLEXIBLE, null, Currency.EUR)
        assertThat(s.realisableNow).isEqualTo(Money.zero(Currency.EUR))
        assertThat(s.dormantSeatCount).isZero()
    }

    @Test
    fun `the summary exposes no unqualified total`() {
        val names = SavingsSummary::class.memberProperties.map { it.name }
        assertThat(names).doesNotContain("total", "totalSavings", "monthlySavings")
        assertThat(names).contains("realisableNow", "realisableAtRenewal")
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `cd backend && ./gradlew test --tests '*SavingsEngineTest*'`
Expected: FAIL — unresolved reference `SavingsEngine`.

- [ ] **Step 3: Write the model**

```kotlin
// backend/src/main/kotlin/com/licencereclaim/savings/SavingsModel.kt
package com.licencereclaim.savings

import com.licencereclaim.dormancy.DormancyVerdict
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricedLicence
import java.time.LocalDate

/** Declared by the admin -- no Google API exposes it (spec section 2.3). */
enum class PlanType { FLEXIBLE, ANNUAL_COMMITMENT, UNKNOWN }

data class SeatSavings(val verdict: DormancyVerdict, val licences: List<PricedLicence>)

/**
 * The figure the admin sees.
 *
 * There is deliberately no unqualified total field: on an annual commitment plan the
 * saving cannot be taken this month, and a bare number would promise something the
 * customer's contract cannot deliver. Realisability is part of the figure.
 */
data class SavingsSummary(
    val currency: Currency,
    val realisableNow: Money?,
    val realisableAtRenewal: Money?,
    val renewalDate: LocalDate?,
    val planType: PlanType,
    val dormantSeatCount: Int,
    val unpricedDormantSeatCount: Int,
    val suspendedDormantSeatCount: Int,
    val unknownSeatCount: Int,
    val activeSeatCount: Int,
    val byProvenance: Map<PriceProvenance, Money>,
)
```

- [ ] **Step 4: Write the engine**

```kotlin
// backend/src/main/kotlin/com/licencereclaim/savings/SavingsEngine.kt
package com.licencereclaim.savings

import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.PriceProvenance
import java.time.LocalDate

/** Pure. Joins dormancy verdicts to priced licences and qualifies the result by plan type. */
class SavingsEngine {

    fun summarise(
        seats: List<SeatSavings>,
        planType: PlanType,
        renewalDate: LocalDate?,
        currency: Currency,
    ): SavingsSummary {
        val dormant = seats.filter { it.verdict.state == DormancyState.DORMANT }

        val priced = dormant.flatMap { it.licences }.filter { it.monthlyAmount != null }
        val total = priced.fold(Money.zero(currency)) { acc, licence -> acc + licence.monthlyAmount!! }

        val byProvenance = priced
            .groupBy { it.provenance }
            .mapValues { (_, group) -> group.fold(Money.zero(currency)) { acc, l -> acc + l.monthlyAmount!! } }

        // A seat with no licences at all costs nothing and is not "unpriced" -- there was
        // nothing to price. Only a seat whose every licence failed to resolve counts here.
        val unpriced = dormant.count { seat ->
            seat.licences.isNotEmpty() && seat.licences.all { it.provenance == PriceProvenance.UNPRICED }
        }

        return SavingsSummary(
            currency = currency,
            realisableNow = if (planType != PlanType.ANNUAL_COMMITMENT) total else null,
            realisableAtRenewal = if (planType != PlanType.FLEXIBLE) total else null,
            renewalDate = renewalDate,
            planType = planType,
            dormantSeatCount = dormant.size,
            unpricedDormantSeatCount = unpriced,
            suspendedDormantSeatCount = dormant.count { it.verdict.suspended },
            unknownSeatCount = seats.count { it.verdict.state == DormancyState.UNKNOWN },
            activeSeatCount = seats.count { it.verdict.state == DormancyState.ACTIVE },
            byProvenance = byProvenance,
        )
    }
}
```

- [ ] **Step 5: Run the tests to verify they pass**

Run: `cd backend && ./gradlew test --tests '*SavingsEngineTest*'`
Expected: PASS, 10 tests.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/kotlin/com/licencereclaim/savings backend/src/test/kotlin/com/licencereclaim/savings
git commit -m "Add savings engine with realisability-qualified totals"
```

---

## Task 6: Google client interface, signal mapper and fixture domain

Puts an interface in front of Google so everything downstream is testable without credentials. Since there is no Workspace test domain (spec section 14), the fixture built here **is** the regression suite for the whole product.

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/google/GoogleModel.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/google/GoogleWorkspaceClient.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/google/ActivitySignalMapper.kt`
- Create: `backend/src/test/kotlin/com/licencereclaim/google/FakeGoogleWorkspaceClient.kt`
- Create: `backend/src/test/kotlin/com/licencereclaim/google/FixtureDomain.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/google/ActivitySignalMapperTest.kt`

**Interfaces:**
- Consumes: `ActivitySignal` (Task 3)
- Produces:
  - `data class GoogleUser(val id: String, val primaryEmail: String, val suspended: Boolean, val archived: Boolean, val orgUnitPath: String, val creationTime: Instant, val lastLoginTime: Instant?)`
  - `data class LicenceAssignment(val userId: String, val productId: String, val skuId: String, val skuName: String)`
  - `data class UsageReportRow(val userId: String, val parameters: Map<String, String?>)`
  - `data class UsageReport(val date: LocalDate, val rows: List<UsageReportRow>) { val hasData: Boolean }`
  - `interface GoogleWorkspaceClient { fun listUsers(): List<GoogleUser>; fun listLicenceAssignments(): List<LicenceAssignment>; fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport }`
  - `sealed interface SignalSpec`, `TimestampSignal`, `CountSignal`, `ActivitySignalMapper.map(row, reportDate): List<ActivitySignal>`, `ActivitySignalMapper.DEFAULT_SIGNALS`
  - `FixtureDomain` — `client`, `EXPECTED_REALISABLE_MINOR = 91_690L`, `EXPECTED_DORMANT_SEATS = 60`, `EXPECTED_UNPRICED_DORMANT_SEATS = 2`, `EXPECTED_UNKNOWN_SEATS = 4`, `listPrices`

**Note on unverified parameter names:** the Drive, Calendar and Meet signal keys are not confirmed against the live API (spec section 14, risk 1). They are held in `DEFAULT_SIGNALS` as data so a wrong name degrades one signal instead of breaking the engine. The timestamp parser accepts both epoch milliseconds and ISO-8601 because the response encoding is also unconfirmed.

- [ ] **Step 1: Write the failing mapper tests**

```kotlin
// backend/src/test/kotlin/com/licencereclaim/google/ActivitySignalMapperTest.kt
package com.licencereclaim.google

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate

class ActivitySignalMapperTest {

    private val date: LocalDate = LocalDate.of(2026, 9, 16)
    private val mapper = ActivitySignalMapper(
        listOf(TimestampSignal("gmail:timestamp_last_interaction"), CountSignal("gmail:num_emails_sent")),
    )

    @Test
    fun `reads a timestamp signal given epoch milliseconds`() {
        val instant = Instant.parse("2026-09-14T10:15:00Z")
        val signals = mapper.map(UsageReportRow("u1", mapOf("gmail:timestamp_last_interaction" to instant.toEpochMilli().toString())), date)
        assertThat(signals).singleElement().satisfies({
            assertThat(it.signalKey).isEqualTo("gmail:timestamp_last_interaction")
            assertThat(it.lastActiveAt).isEqualTo(instant)
        })
    }

    @Test
    fun `reads a timestamp signal given an ISO-8601 string`() {
        val signals = mapper.map(UsageReportRow("u1", mapOf("gmail:timestamp_last_interaction" to "2026-09-14T10:15:00Z")), date)
        assertThat(signals.single().lastActiveAt).isEqualTo(Instant.parse("2026-09-14T10:15:00Z"))
    }

    @Test
    fun `a positive count means activity on the report date`() {
        val signals = mapper.map(UsageReportRow("u1", mapOf("gmail:num_emails_sent" to "4")), date)
        assertThat(signals.single().lastActiveAt).isEqualTo(date.atStartOfDay(java.time.ZoneOffset.UTC).toInstant())
    }

    @Test
    fun `a zero count is reported as no interaction, not as activity`() {
        val signals = mapper.map(UsageReportRow("u1", mapOf("gmail:num_emails_sent" to "0")), date)
        assertThat(signals.single().lastActiveAt).isNull()
    }

    @Test
    fun `an absent parameter produces no signal at all`() {
        assertThat(mapper.map(UsageReportRow("u1", emptyMap()), date)).isEmpty()
    }

    @Test
    fun `an unparseable value is treated as no interaction rather than throwing`() {
        val signals = mapper.map(UsageReportRow("u1", mapOf("gmail:timestamp_last_interaction" to "not-a-time")), date)
        assertThat(signals.single().lastActiveAt).isNull()
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `cd backend && ./gradlew test --tests '*ActivitySignalMapperTest*'`
Expected: FAIL — unresolved reference `ActivitySignalMapper`.

- [ ] **Step 3: Write the Google model and client interface**

```kotlin
// backend/src/main/kotlin/com/licencereclaim/google/GoogleModel.kt
package com.licencereclaim.google

import java.time.Instant
import java.time.LocalDate

data class GoogleUser(
    val id: String,
    val primaryEmail: String,
    val suspended: Boolean,
    val archived: Boolean,
    val orgUnitPath: String,
    val creationTime: Instant,
    val lastLoginTime: Instant?,
)

/** From the Enterprise License Manager. Carries SKU identity only -- there is no price
 *  field in this API, which is why pricing is resolved separately (spec section 2.1). */
data class LicenceAssignment(
    val userId: String,
    val productId: String,
    val skuId: String,
    val skuName: String,
)

data class UsageReportRow(val userId: String, val parameters: Map<String, String?>)

data class UsageReport(val date: LocalDate, val rows: List<UsageReportRow>) {
    /** Google returns an empty report for a date whose data has not landed yet. */
    val hasData: Boolean get() = rows.isNotEmpty()
}
```

```kotlin
// backend/src/main/kotlin/com/licencereclaim/google/GoogleWorkspaceClient.kt
package com.licencereclaim.google

import java.time.LocalDate

/**
 * Every Google call the product makes. Read-only by construction: no method on this
 * interface mutates anything, which is how the "we read; we do not delete" rule is
 * enforced at the type level rather than by convention.
 */
interface GoogleWorkspaceClient {
    fun listUsers(): List<GoogleUser>
    fun listLicenceAssignments(): List<LicenceAssignment>
    fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport
}
```

- [ ] **Step 4: Write the signal mapper**

```kotlin
// backend/src/main/kotlin/com/licencereclaim/google/ActivitySignalMapper.kt
package com.licencereclaim.google

import com.licencereclaim.dormancy.ActivitySignal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

sealed interface SignalSpec { val key: String }

/** A parameter whose value is the moment of last interaction. */
data class TimestampSignal(override val key: String) : SignalSpec

/** A parameter whose value is a count; any positive count is activity on the report date. */
data class CountSignal(override val key: String) : SignalSpec

/**
 * Turns raw usage-report parameters into activity signals.
 *
 * Signal keys are data, not hardcoded strings, because the Drive/Calendar/Meet parameter
 * names are unverified against the live API (spec section 14). A wrong key yields no signal
 * and degrades accuracy; it cannot crash a scan.
 */
class ActivitySignalMapper(private val specs: List<SignalSpec> = DEFAULT_SIGNALS) {

    fun parameterNames(): List<String> = specs.map { it.key }

    fun map(row: UsageReportRow, reportDate: LocalDate): List<ActivitySignal> =
        specs.mapNotNull { spec ->
            if (!row.parameters.containsKey(spec.key)) return@mapNotNull null
            val raw = row.parameters[spec.key]
            val lastActive = when (spec) {
                is TimestampSignal -> parseInstant(raw)
                is CountSignal -> if ((raw?.toLongOrNull() ?: 0L) > 0L) reportDate.atStartOfDay(ZoneOffset.UTC).toInstant() else null
            }
            ActivitySignal(spec.key, reportDate, lastActive)
        }

    private fun parseInstant(raw: String?): Instant? {
        if (raw.isNullOrBlank()) return null
        raw.toLongOrNull()?.let { return if (it <= 0L) null else Instant.ofEpochMilli(it) }
        return runCatching { Instant.parse(raw) }.getOrNull()
    }

    companion object {
        /**
         * Accounts and Gmail keys are confirmed against Google's published reference.
         * The Drive/Calendar/Meet keys are UNVERIFIED -- confirm via live API discovery
         * before relying on them (spec section 14, risk 1).
         */
        val DEFAULT_SIGNALS: List<SignalSpec> = listOf(
            TimestampSignal("accounts:last_login_time"),
            TimestampSignal("gmail:timestamp_last_interaction"),
            CountSignal("gmail:num_emails_sent"),
            CountSignal("gmail:num_emails_received"),
            TimestampSignal("drive:timestamp_last_active_usage"),
            TimestampSignal("calendar:timestamp_last_interaction"),
        )
    }
}
```

- [ ] **Step 5: Run the mapper tests to verify they pass**

Run: `cd backend && ./gradlew test --tests '*ActivitySignalMapperTest*'`
Expected: PASS, 6 tests.

- [ ] **Step 6: Write the fake client**

```kotlin
// backend/src/test/kotlin/com/licencereclaim/google/FakeGoogleWorkspaceClient.kt
package com.licencereclaim.google

import java.time.LocalDate

/**
 * Fixture-driven implementation. [availableDates] models Google's reporting lag: a request
 * for a date outside it returns an empty report, exactly as the real API does.
 */
class FakeGoogleWorkspaceClient(
    private val users: List<GoogleUser>,
    private val licences: List<LicenceAssignment>,
    private val usageByDate: Map<LocalDate, List<UsageReportRow>>,
    private val availableDates: Set<LocalDate> = usageByDate.keys,
) : GoogleWorkspaceClient {

    val requestedDates: MutableList<LocalDate> = mutableListOf()

    override fun listUsers(): List<GoogleUser> = users

    override fun listLicenceAssignments(): List<LicenceAssignment> = licences

    override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport {
        requestedDates += date
        if (date !in availableDates) return UsageReport(date, emptyList())
        val rows = usageByDate[date].orEmpty().map { row ->
            UsageReportRow(row.userId, row.parameters.filterKeys { it in parameters })
        }
        return UsageReport(date, rows)
    }
}
```

- [ ] **Step 7: Write the fixture domain**

```kotlin
// backend/src/test/kotlin/com/licencereclaim/google/FixtureDomain.kt
package com.licencereclaim.google

import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.SkuPrice
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * A synthetic 312-seat domain with a known correct answer.
 *
 * There is no Workspace test domain available, so this fixture is the product's regression
 * suite. Composition, all relative to a snapshot of 2026-09-16 and a 90-day threshold:
 *
 *   Business Standard  (EUR 13.80)  200 seats = 151 active + 40 dormant + 5 suspended + 4 unknown
 *   Business Plus      (EUR 22.00)   80 seats =  70 active + 10 dormant
 *   Enterprise Standard(EUR 25.30)   30 seats =  24 active +  3 dormant + 3 created 10 days ago
 *   Frontline Starter  (no price)     2 seats =              2 dormant
 *
 *   dormant          = 40 + 10 + 3 + 2 + 5 = 60
 *   priced dormant   = 40*1380 + 10*2200 + 3*2530 + 5*1380 = 91_690 minor = EUR 916.90
 *   unpriced dormant = 2 (Frontline has no row in listPrices)
 *   unknown          = 4 (absent from every usage report)
 *   active           = 151 + 70 + 24 + 3 = 248
 */
object FixtureDomain {

    val SNAPSHOT_DATE: LocalDate = LocalDate.of(2026, 9, 16)
    val TODAY: LocalDate = LocalDate.of(2026, 9, 21)
    const val THRESHOLD_DAYS = 90

    const val EXPECTED_REALISABLE_MINOR = 91_690L
    const val EXPECTED_DORMANT_SEATS = 60
    const val EXPECTED_UNPRICED_DORMANT_SEATS = 2
    const val EXPECTED_UNKNOWN_SEATS = 4
    const val EXPECTED_ACTIVE_SEATS = 248
    const val EXPECTED_TOTAL_SEATS = 312

    private const val SKU_STANDARD = "1010020027"
    private const val SKU_PLUS = "1010020020"
    private const val SKU_ENTERPRISE = "1010020025"
    private const val SKU_FRONTLINE = "1010020030"

    val listPrices: List<SkuPrice> = listOf(
        SkuPrice(SKU_STANDARD, Money(1380, Currency.EUR), "fixture", LocalDate.of(2025, 1, 1)),
        SkuPrice(SKU_PLUS, Money(2200, Currency.EUR), "fixture", LocalDate.of(2025, 1, 1)),
        SkuPrice(SKU_ENTERPRISE, Money(2530, Currency.EUR), "fixture", LocalDate.of(2025, 1, 1)),
        // Frontline Starter deliberately has no price, to exercise UNPRICED.
    )

    val sampleDates: List<LocalDate> =
        listOf(SNAPSHOT_DATE, SNAPSHOT_DATE.minusDays(30), SNAPSHOT_DATE.minusDays(60), SNAPSHOT_DATE.minusDays(90))

    private fun at(daysBeforeSnapshot: Long): Instant =
        SNAPSHOT_DATE.minusDays(daysBeforeSnapshot).atStartOfDay(ZoneOffset.UTC).toInstant()

    private class Seat(
        val id: String,
        val sku: String,
        val suspended: Boolean = false,
        val createdDaysAgo: Long = 400,
        /** null = never active within the sampled window */
        val lastActiveDaysAgo: Long? = null,
        /** false = absent from every usage report */
        val inReports: Boolean = true,
    )

    private val seats: List<Seat> = buildList {
        repeat(151) { add(Seat("bs-active-$it", SKU_STANDARD, lastActiveDaysAgo = 2)) }
        repeat(40) { add(Seat("bs-dormant-$it", SKU_STANDARD, lastActiveDaysAgo = 200)) }
        repeat(5) { add(Seat("bs-suspended-$it", SKU_STANDARD, suspended = true)) }
        repeat(4) { add(Seat("bs-unknown-$it", SKU_STANDARD, inReports = false)) }
        repeat(70) { add(Seat("bp-active-$it", SKU_PLUS, lastActiveDaysAgo = 5)) }
        repeat(10) { add(Seat("bp-dormant-$it", SKU_PLUS)) }
        repeat(24) { add(Seat("ent-active-$it", SKU_ENTERPRISE, lastActiveDaysAgo = 1)) }
        repeat(3) { add(Seat("ent-dormant-$it", SKU_ENTERPRISE, lastActiveDaysAgo = 150)) }
        repeat(3) { add(Seat("ent-new-$it", SKU_ENTERPRISE, createdDaysAgo = 10, inReports = false)) }
        repeat(2) { add(Seat("fl-dormant-$it", SKU_FRONTLINE)) }
    }

    val client: FakeGoogleWorkspaceClient by lazy {
        val users = seats.map {
            GoogleUser(
                id = it.id,
                primaryEmail = "${it.id}@fixture.example",
                suspended = it.suspended,
                archived = false,
                orgUnitPath = "/",
                creationTime = at(it.createdDaysAgo),
                lastLoginTime = it.lastActiveDaysAgo?.let { d -> at(d) },
            )
        }
        val licences = seats.map { LicenceAssignment(it.id, "Google-Apps", it.sku, it.sku) }
        val usage = sampleDates.associateWith { date ->
            seats.filter { it.inReports }.map { seat ->
                val active = seat.lastActiveDaysAgo
                    ?.let { SNAPSHOT_DATE.minusDays(it) }
                    ?.takeIf { it == date }
                UsageReportRow(
                    seat.id,
                    mapOf(
                        "accounts:last_login_time" to seat.lastActiveDaysAgo?.let { at(it).toEpochMilli().toString() },
                        "gmail:timestamp_last_interaction" to active?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli()?.toString(),
                    ),
                )
            }
        }
        FakeGoogleWorkspaceClient(users, licences, usage)
    }
}
```

- [ ] **Step 8: Verify the fixture's own arithmetic**

Add this test to `FixtureDomainTest.kt` so the fixture cannot drift from its documented answer:

```kotlin
// backend/src/test/kotlin/com/licencereclaim/google/FixtureDomainTest.kt
package com.licencereclaim.google

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class FixtureDomainTest {

    @Test
    fun `the fixture has the documented shape`() {
        assertThat(FixtureDomain.client.listUsers()).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
        assertThat(FixtureDomain.client.listLicenceAssignments()).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
    }

    @Test
    fun `every sampled date returns data`() {
        FixtureDomain.sampleDates.forEach { date ->
            assertThat(FixtureDomain.client.getUserUsageReport(date, listOf("accounts:last_login_time")).hasData)
                .`as`("report for %s", date).isTrue()
        }
    }
}
```

- [ ] **Step 9: Run the tests**

Run: `cd backend && ./gradlew test --tests '*google*'`
Expected: PASS, 8 tests.

- [ ] **Step 10: Commit**

```bash
git add backend/src/main/kotlin/com/licencereclaim/google backend/src/test/kotlin/com/licencereclaim/google
git commit -m "Add Google client interface, signal mapper and fixture domain"
```

---

## Task 7: Snapshot date resolver

The single most dangerous failure in the product. Usage data lags 1–5 days, so a scan that asks for today or yesterday gets an empty report — and an empty report, fed naively into the dormancy engine, says *every seat in the domain is dormant*. This resolver exists to make that impossible.

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/google/SnapshotDateResolver.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/google/SnapshotDateResolverTest.kt`

**Interfaces:**
- Consumes: `GoogleWorkspaceClient`, `UsageReport` (Task 6)
- Produces:
  - `class NoUsageDataException(message: String) : RuntimeException(message)`
  - `class SnapshotDateResolver(client: GoogleWorkspaceClient) { fun resolve(today: LocalDate): LocalDate }`
  - Constants `OLDEST_LAG_DAYS = 2`, `GIVE_UP_LAG_DAYS = 7`

- [ ] **Step 1: Write the failing tests**

```kotlin
// backend/src/test/kotlin/com/licencereclaim/google/SnapshotDateResolverTest.kt
package com.licencereclaim.google

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.LocalDate

class SnapshotDateResolverTest {

    private val today: LocalDate = LocalDate.of(2026, 9, 21)

    private fun clientWithDataOn(vararg dates: LocalDate): FakeGoogleWorkspaceClient {
        val rows = listOf(UsageReportRow("u1", mapOf("accounts:last_login_time" to "1")))
        return FakeGoogleWorkspaceClient(emptyList(), emptyList(), dates.associateWith { rows })
    }

    @Test
    fun `returns the freshest date that actually has data`() {
        val client = clientWithDataOn(today.minusDays(2), today.minusDays(3))
        assertThat(SnapshotDateResolver(client).resolve(today)).isEqualTo(today.minusDays(2))
    }

    @Test
    fun `walks back past empty dates`() {
        val client = clientWithDataOn(today.minusDays(5))
        assertThat(SnapshotDateResolver(client).resolve(today)).isEqualTo(today.minusDays(5))
    }

    @Test
    fun `never asks for today or yesterday`() {
        val client = clientWithDataOn(today.minusDays(4))
        SnapshotDateResolver(client).resolve(today)
        assertThat(client.requestedDates).doesNotContain(today, today.minusDays(1))
    }

    @Test
    fun `fails loudly when no date has data, rather than reporting a dormant domain`() {
        val client = clientWithDataOn()
        assertThatThrownBy { SnapshotDateResolver(client).resolve(today) }
            .isInstanceOf(NoUsageDataException::class.java)
            .hasMessageContaining(today.minusDays(7).toString())
    }

    @Test
    fun `gives up after seven days rather than searching indefinitely`() {
        val client = clientWithDataOn(today.minusDays(30))
        assertThatThrownBy { SnapshotDateResolver(client).resolve(today) }
            .isInstanceOf(NoUsageDataException::class.java)
        assertThat(client.requestedDates).hasSize(6)
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `cd backend && ./gradlew test --tests '*SnapshotDateResolverTest*'`
Expected: FAIL — unresolved reference `SnapshotDateResolver`.

- [ ] **Step 3: Write the resolver**

```kotlin
// backend/src/main/kotlin/com/licencereclaim/google/SnapshotDateResolver.kt
package com.licencereclaim.google

import java.time.LocalDate

/** Raised when no recent date has usage data. Fails the scan; never degrades to "all dormant". */
class NoUsageDataException(message: String) : RuntimeException(message)

/**
 * Finds the freshest date for which Google actually has usage data.
 *
 * Usage reports lag 1-5 days (Accounts) and 1-3 days (Gmail/Drive/Calendar), so the freshest
 * usable date is never today. Asking for a date whose data has not landed returns an empty
 * report, and an empty report would make every seat look dormant -- so exhausting the search
 * is a hard failure, not a result.
 */
class SnapshotDateResolver(private val client: GoogleWorkspaceClient) {

    fun resolve(today: LocalDate): LocalDate {
        for (lag in OLDEST_LAG_DAYS..GIVE_UP_LAG_DAYS) {
            val candidate = today.minusDays(lag.toLong())
            if (client.getUserUsageReport(candidate, PROBE_PARAMETERS).hasData) return candidate
        }
        throw NoUsageDataException(
            "no usage data between ${today.minusDays(GIVE_UP_LAG_DAYS.toLong())} and " +
                "${today.minusDays(OLDEST_LAG_DAYS.toLong())}; refusing to report dormancy from missing data",
        )
    }

    companion object {
        const val OLDEST_LAG_DAYS = 2
        const val GIVE_UP_LAG_DAYS = 7
        private val PROBE_PARAMETERS = listOf("accounts:last_login_time")
    }
}
```

- [ ] **Step 4: Run the tests to verify they pass**

Run: `cd backend && ./gradlew test --tests '*SnapshotDateResolverTest*'`
Expected: PASS, 5 tests.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/kotlin/com/licencereclaim/google/SnapshotDateResolver.kt backend/src/test/kotlin/com/licencereclaim/google/SnapshotDateResolverTest.kt
git commit -m "Add snapshot date resolver that fails rather than assume dormancy"
```

---

## Task 8: Reclamation calculator and the end-to-end figure

Wires the fake client through all three engines and asserts the fixture's euro figure to the cent. This is the deliverable that makes Batch 1 real: a traceable savings number, computed end to end, with no database and no network. Batch 2's scan pipeline calls this same class.

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/scan/ReclamationCalculator.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/EndToEndFixtureTest.kt`

**Interfaces:**
- Consumes: everything from Tasks 2–7
- Produces:
  - `data class ScanConfig(val thresholdDays: Int, val currency: Currency, val planType: PlanType, val renewalDate: LocalDate?, val overrides: Map<String, PriceOverride>, val listPrices: List<SkuPrice>)`
  - `data class ReclamationResult(val snapshotDate: LocalDate, val sampledDates: Set<LocalDate>, val fetchedDates: Set<LocalDate>, val seats: List<SeatSavings>, val summary: SavingsSummary)`
  - `class ReclamationCalculator(...) { fun calculate(today: LocalDate, config: ScanConfig): ReclamationResult }`
  - `ReclamationCalculator.sampleDates(snapshot: LocalDate, thresholdDays: Int): List<LocalDate>`

- [ ] **Step 1: Write the failing end-to-end test**

```kotlin
// backend/src/test/kotlin/com/licencereclaim/EndToEndFixtureTest.kt
package com.licencereclaim

import com.licencereclaim.dormancy.DormancyEngine
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.SnapshotDateResolver
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.PriceOverride
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricingEngine
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SavingsEngine
import com.licencereclaim.scan.ReclamationCalculator
import com.licencereclaim.scan.ScanConfig
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class EndToEndFixtureTest {

    private val client = FixtureDomain.client

    private val calculator = ReclamationCalculator(
        client = client,
        resolver = SnapshotDateResolver(client),
        mapper = ActivitySignalMapper(),
        dormancyEngine = DormancyEngine(),
        pricingEngine = PricingEngine(),
        savingsEngine = SavingsEngine(),
    )

    private fun config(
        planType: PlanType = PlanType.FLEXIBLE,
        overrides: Map<String, PriceOverride> = emptyMap(),
    ) = ScanConfig(
        thresholdDays = FixtureDomain.THRESHOLD_DAYS,
        currency = Currency.EUR,
        planType = planType,
        renewalDate = null,
        overrides = overrides,
        listPrices = FixtureDomain.listPrices,
    )

    @Test
    fun `computes the fixture domain's savings figure to the cent`() {
        val result = calculator.calculate(FixtureDomain.TODAY, config())

        assertThat(result.snapshotDate).isEqualTo(FixtureDomain.SNAPSHOT_DATE)
        assertThat(result.summary.realisableNow)
            .isEqualTo(Money(FixtureDomain.EXPECTED_REALISABLE_MINOR, Currency.EUR))
        assertThat(result.summary.realisableNow!!.format()).isEqualTo("916.90 EUR")
    }

    @Test
    fun `classifies every seat in the fixture domain`() {
        val s = calculator.calculate(FixtureDomain.TODAY, config()).summary

        assertThat(s.dormantSeatCount).isEqualTo(FixtureDomain.EXPECTED_DORMANT_SEATS)
        assertThat(s.unpricedDormantSeatCount).isEqualTo(FixtureDomain.EXPECTED_UNPRICED_DORMANT_SEATS)
        assertThat(s.unknownSeatCount).isEqualTo(FixtureDomain.EXPECTED_UNKNOWN_SEATS)
        assertThat(s.activeSeatCount).isEqualTo(FixtureDomain.EXPECTED_ACTIVE_SEATS)
        assertThat(s.dormantSeatCount + s.unknownSeatCount + s.activeSeatCount)
            .isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
    }

    @Test
    fun `an annual commitment plan shows the figure only at renewal`() {
        val s = calculator.calculate(FixtureDomain.TODAY, config(planType = PlanType.ANNUAL_COMMITMENT)).summary
        assertThat(s.realisableNow).isNull()
        assertThat(s.realisableAtRenewal).isEqualTo(Money(FixtureDomain.EXPECTED_REALISABLE_MINOR, Currency.EUR))
    }

    @Test
    fun `an admin override changes the figure and its provenance`() {
        val s = calculator.calculate(
            FixtureDomain.TODAY,
            config(overrides = mapOf("1010020027" to PriceOverride("1010020027", Money(1000, Currency.EUR)))),
        ).summary

        // 45 dormant Business Standard seats (40 dormant + 5 suspended) move from 1380 to 1000.
        val expected = FixtureDomain.EXPECTED_REALISABLE_MINOR - (45 * 380L)
        assertThat(s.realisableNow).isEqualTo(Money(expected, Currency.EUR))
        assertThat(s.byProvenance[PriceProvenance.ADMIN_DECLARED]).isEqualTo(Money(45 * 1000L, Currency.EUR))
    }

    @Test
    fun `every sampled date was fetched, so confidence is not degraded`() {
        val result = calculator.calculate(FixtureDomain.TODAY, config())
        assertThat(result.fetchedDates).containsExactlyInAnyOrderElementsOf(result.sampledDates)
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `cd backend && ./gradlew test --tests '*EndToEndFixtureTest*'`
Expected: FAIL — unresolved reference `ReclamationCalculator`.

- [ ] **Step 3: Write the calculator**

```kotlin
// backend/src/main/kotlin/com/licencereclaim/scan/ReclamationCalculator.kt
package com.licencereclaim.scan

import com.licencereclaim.dormancy.ActivitySignal
import com.licencereclaim.dormancy.DormancyEngine
import com.licencereclaim.dormancy.SeatActivityInput
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.SnapshotDateResolver
import com.licencereclaim.money.Currency
import com.licencereclaim.pricing.PriceOverride
import com.licencereclaim.pricing.PricingEngine
import com.licencereclaim.pricing.SkuPrice
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SavingsEngine
import com.licencereclaim.savings.SavingsSummary
import com.licencereclaim.savings.SeatSavings
import java.time.LocalDate
import java.util.UUID

data class ScanConfig(
    val thresholdDays: Int,
    val currency: Currency,
    val planType: PlanType,
    val renewalDate: LocalDate?,
    val overrides: Map<String, PriceOverride>,
    val listPrices: List<SkuPrice>,
)

data class ReclamationResult(
    val snapshotDate: LocalDate,
    val sampledDates: Set<LocalDate>,
    val fetchedDates: Set<LocalDate>,
    val seats: List<SeatSavings>,
    val summary: SavingsSummary,
)

/**
 * Drives one complete calculation: resolve a snapshot date, sample usage reports backwards
 * across the threshold, judge dormancy, price each licence, and qualify the total.
 *
 * Each usage report only reports interaction within its own preceding 30 days, so a threshold
 * longer than 30 days requires several sample dates. That sampling is the mechanism behind the
 * product's differentiator -- it is why dormancy here means actual activity rather than last-login.
 */
class ReclamationCalculator(
    private val client: GoogleWorkspaceClient,
    private val resolver: SnapshotDateResolver,
    private val mapper: ActivitySignalMapper,
    private val dormancyEngine: DormancyEngine,
    private val pricingEngine: PricingEngine,
    private val savingsEngine: SavingsEngine,
) {

    fun calculate(today: LocalDate, config: ScanConfig): ReclamationResult {
        val snapshot = resolver.resolve(today)
        val sampled = sampleDates(snapshot, config.thresholdDays)
        val parameters = mapper.parameterNames()

        val reports = sampled.map { client.getUserUsageReport(it, parameters) }.filter { it.hasData }
        val fetched = reports.map { it.date }.toSet()

        val signalsByUser = mutableMapOf<String, MutableList<ActivitySignal>>()
        val present = mutableSetOf<String>()
        reports.forEach { report ->
            report.rows.forEach { row ->
                present += row.userId
                signalsByUser.getOrPut(row.userId) { mutableListOf() } += mapper.map(row, report.date)
            }
        }

        val licencesByUser = client.listLicenceAssignments().groupBy { it.userId }

        val seats = client.listUsers().map { user ->
            val seatId = seatIdFor(user.id)
            val verdict = dormancyEngine.judge(
                SeatActivityInput(
                    seatId = seatId,
                    createdAt = user.creationTime,
                    suspended = user.suspended,
                    signals = signalsByUser[user.id].orEmpty(),
                    sampledDates = sampled.toSet(),
                    fetchedDates = fetched,
                    presentInAnyReport = user.id in present,
                ),
                snapshot,
                config.thresholdDays,
            )
            val priced = licencesByUser[user.id].orEmpty().map {
                pricingEngine.price(seatId, it.skuId, config.currency, config.overrides, config.listPrices, today)
            }
            SeatSavings(verdict, priced)
        }

        return ReclamationResult(
            snapshotDate = snapshot,
            sampledDates = sampled.toSet(),
            fetchedDates = fetched,
            seats = seats,
            summary = savingsEngine.summarise(seats, config.planType, config.renewalDate, config.currency),
        )
    }

    companion object {
        private const val REPORT_WINDOW_DAYS = 30

        /** Stable seat id derived from the Google user id, so repeated scans agree. */
        fun seatIdFor(googleUserId: String): UUID =
            UUID.nameUUIDFromBytes("google-user:$googleUserId".toByteArray())

        /**
         * Sample dates tiling the threshold period, newest first. One extra window beyond the
         * strict minimum, so a verdict never depends on a seat's activity falling exactly on
         * the boundary of the oldest report's 30-day window.
         */
        fun sampleDates(snapshot: LocalDate, thresholdDays: Int): List<LocalDate> {
            val windows = (thresholdDays + REPORT_WINDOW_DAYS - 1) / REPORT_WINDOW_DAYS + 1
            return (0 until windows).map { snapshot.minusDays((REPORT_WINDOW_DAYS * it).toLong()) }
        }
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `cd backend && ./gradlew test --tests '*EndToEndFixtureTest*'`
Expected: PASS, 5 tests. If the figure is off, the fixture's arithmetic is documented in `FixtureDomain`'s header comment — reconcile against it rather than adjusting the expected constant.

- [ ] **Step 5: Run the whole suite**

Run: `cd backend && ./gradlew test`
Expected: PASS, 54 tests.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/kotlin/com/licencereclaim/scan backend/src/test/kotlin/com/licencereclaim/EndToEndFixtureTest.kt
git commit -m "Add reclamation calculator and end-to-end fixture assertion"
```

---

## Batch 1 done when

- `./gradlew test` is green, 54 tests.
- `EndToEndFixtureTest` asserts **916.90 EUR** from the fixture domain, through the real engines.
- No `Double`, `Float` or `BigDecimal` appears in any money type or signature.
- `SavingsSummary` has no unqualified total property.
- No mutating Google call is *possible*: `GoogleWorkspaceClient` declares no mutating method, so
  this is structural in Batch 1. The automated architecture test arrives in Batch 2, alongside the
  HTTP implementation that could otherwise reach a mutating endpoint.

**Batch 2** (persistence, scan pipeline, OAuth, REST API) consumes `ReclamationCalculator`, `GoogleWorkspaceClient` and every engine unchanged. **Batch 3** is the React frontend against Batch 2's API.
