package com.licencereclaim

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyEngine
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.RetryableGoogleException
import com.licencereclaim.google.SnapshotDateResolver
import com.licencereclaim.google.UsageAvailability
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
import java.time.LocalDate
import java.util.UUID

class EndToEndFixtureTest {

    private val client = FixtureDomain.client

    // No database here, so any stable UUID identifies the fixture's one tenant -- seatIdFor
    // just needs a consistent tenant id across the calls in a single test.
    private val tenantId: UUID = UUID.fromString("00000000-0000-0000-0000-000000000001")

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
        tenantId = tenantId,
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

    /**
     * Item 4 of the batch-2 fix wave: a sample date whose fetch exhausts its retries (a
     * persistent 429/5xx, modelled here as [RetryableGoogleException] escaping
     * [client.getUserUsageReport]) must be dropped -- absent from [ReclamationResult.fetchedDates]
     * while still present in [ReclamationResult.sampledDates] -- rather than throwing out of
     * [ReclamationCalculator.calculate] and failing the whole job. Before this fix, `calculate`
     * had no `runCatching` around the per-date fetch, so this exact scenario would propagate
     * all the way to [com.licencereclaim.scan.ScanOrchestrator], which has no catch for
     * anything but [com.licencereclaim.google.NoUsageDataException] -- one flaky retry on one
     * of four sample dates would discard a scan with three-quarters of its evidence intact.
     *
     * [throwingDate] is a sampled date ([FixtureDomain.SNAPSHOT_DATE] minus one step), never one of
     * [SnapshotDateResolver]'s own probe dates (which walk back from [FixtureDomain.TODAY], five
     * days later) -- so [SnapshotDateResolver.resolve] itself is untouched and this test
     * exercises only the sampled-date fetch loop the fix actually changed.
     */
    @Test
    fun `a sample date whose fetch exhausts retries is dropped -- PARTIAL, never a failed job`() {
        val throwingDate = FixtureDomain.sampleDates[1]
        val flaky = object : GoogleWorkspaceClient by client {
            override fun getUserUsageReport(date: LocalDate, parameters: List<String>) =
                if (date == throwingDate) {
                    throw RetryableGoogleException("simulated exhausted retry for $date")
                } else {
                    client.getUserUsageReport(date, parameters)
                }
        }
        val flakyCalculator = ReclamationCalculator(
            client = flaky,
            resolver = SnapshotDateResolver(flaky),
            mapper = ActivitySignalMapper(),
            dormancyEngine = DormancyEngine(),
            pricingEngine = PricingEngine(),
            savingsEngine = SavingsEngine(),
        )

        val result = flakyCalculator.calculate(FixtureDomain.TODAY, config())

        assertThat(result.sampledDates).contains(throwingDate)
        assertThat(result.fetchedDates).doesNotContain(throwingDate)
        assertThat(result.fetchedDates.containsAll(result.sampledDates)).isFalse()
        // An older date missing keeps the spec's behaviour (spec section 8): dormant, degraded.
        assertThat(result.seats).anySatisfy {
            assertThat(it.verdict.state).isEqualTo(com.licencereclaim.dormancy.DormancyState.DORMANT)
            assertThat(it.verdict.suspended).isFalse()
            assertThat(it.verdict.confidence).isEqualTo(com.licencereclaim.dormancy.Confidence.DEGRADED)
        }
    }

    /**
     * Pre-launch audit 2026-10-02: the snapshot-date report is the only one carrying the most
     * recent ~30 days of activity timestamps. With it missing, a user who came back last week
     * looks idle on the older reports alone, and was priced into the headline figure as
     * dormant. Now every such seat is UNKNOWN, and only what needs no activity data -- a
     * suspended seat -- is still counted.
     */
    @Test
    fun `a missing snapshot report leaves no activity-judged seat dormant and none priced`() {
        val snapshot = FixtureDomain.SNAPSHOT_DATE
        val noSnapshotReport = object : GoogleWorkspaceClient by client {
            override fun getUserUsageReport(date: LocalDate, parameters: List<String>) =
                if (date == snapshot) {
                    throw RetryableGoogleException("simulated exhausted retry for $date")
                } else {
                    client.getUserUsageReport(date, parameters)
                }
        }
        val result = ReclamationCalculator(
            client = noSnapshotReport,
            resolver = SnapshotDateResolver(noSnapshotReport),
            mapper = ActivitySignalMapper(),
            dormancyEngine = DormancyEngine(),
            pricingEngine = PricingEngine(),
            savingsEngine = SavingsEngine(),
        ).calculate(FixtureDomain.TODAY, config())

        assertThat(result.snapshotDate).isEqualTo(snapshot)
        assertThat(result.fetchedDates).doesNotContain(snapshot).isNotEmpty()
        val dormant = result.seats.filter { it.verdict.state == com.licencereclaim.dormancy.DormancyState.DORMANT }
        assertThat(dormant).allSatisfy { assertThat(it.verdict.suspended).isTrue() }
        assertThat(result.seats).anySatisfy {
            assertThat(it.verdict.state).isEqualTo(com.licencereclaim.dormancy.DormancyState.UNKNOWN)
            assertThat(it.verdict.confidence).isEqualTo(com.licencereclaim.dormancy.Confidence.DEGRADED)
        }
        val suspendedCost = dormant.flatMap { it.licences }.mapNotNull { it.monthlyAmount }
            .fold(Money.zero(Currency.EUR)) { acc, m -> acc + m }
        assertThat(result.summary.realisableNow).isEqualTo(suspendedCost)
        assertThat(result.summary.realisableNow).isNotEqualTo(Money(FixtureDomain.EXPECTED_REALISABLE_MINOR, Currency.EUR))
    }

    /**
     * The companion guarantee item 4 insists must not move: a domain whose SnapshotDateResolver
     * probe itself never lands on data (every recent date is empty, not merely one sampled date
     * throwing) must still fail outright via [com.licencereclaim.google.NoUsageDataException] --
     * the `runCatching` this fix added wraps only the sampled-date loop inside `calculate`, never
     * [SnapshotDateResolver.resolve]'s own call. [com.licencereclaim.scan.ScanOrchestratorTest]
     * and [com.licencereclaim.scan.DormancyStageTest] already cover this end to end; this is the
     * calculator-level companion pinning the same invariant at the layer this fix touched.
     */
    @Test
    fun `a resolver that can find no recent data still throws, is not swallowed by the sample-date fix`() {
        val neverLands = object : GoogleWorkspaceClient by client {
            override fun usageAvailability(date: LocalDate, parameters: List<String>) = com.licencereclaim.google.UsageAvailability.NONE
            override fun getUserUsageReport(date: LocalDate, parameters: List<String>) =
                com.licencereclaim.google.UsageReport(date, emptyList())
        }
        val noDataCalculator = ReclamationCalculator(
            client = neverLands,
            resolver = SnapshotDateResolver(neverLands),
            mapper = ActivitySignalMapper(),
            dormancyEngine = DormancyEngine(),
            pricingEngine = PricingEngine(),
            savingsEngine = SavingsEngine(),
        )

        org.assertj.core.api.Assertions.assertThatThrownBy { noDataCalculator.calculate(FixtureDomain.TODAY, config()) }
            .isInstanceOf(com.licencereclaim.google.NoUsageDataException::class.java)
    }

    // ---- Partly landed reports (live scan, 2026-10-13) ----

    /** The fixture domain, with Google flagging [partial] dates as only partly landed. */
    private fun calculatorWithPartial(partial: Set<LocalDate>): ReclamationCalculator {
        val flagged = object : GoogleWorkspaceClient by client {
            override fun usageAvailability(date: LocalDate, parameters: List<String>) =
                client.usageAvailability(date, parameters).let {
                    if (date in partial && it != UsageAvailability.NONE) UsageAvailability.PARTIAL else it
                }
            override fun getUserUsageReport(date: LocalDate, parameters: List<String>) =
                client.getUserUsageReport(date, parameters).let { if (date in partial) it.copy(incomplete = true) else it }
        }
        return ReclamationCalculator(flagged, SnapshotDateResolver(flagged), ActivitySignalMapper(), DormancyEngine(), PricingEngine(), SavingsEngine())
    }

    private val baseline by lazy { calculator.calculate(FixtureDomain.TODAY, config()) }

    /**
     * The property partial data must keep, seat by seat, against the fully landed baseline: no
     * activity is lost (ACTIVE stays ACTIVE), and no idleness is claimed from a gap (a seat
     * dormant only for lack of activity becomes UNKNOWN). Suspension needs no usage data.
     */
    private fun assertNeverOverclaims(result: com.licencereclaim.scan.ReclamationResult) {
        val before = baseline.seats.associate { it.verdict.seatId to it.verdict }
        assertThat(result.seats).hasSameSizeAs(baseline.seats)
        result.seats.map { it.verdict }.forEach { v ->
            val expected = when (before.getValue(v.seatId).state) {
                DormancyState.ACTIVE -> DormancyState.ACTIVE
                DormancyState.DORMANT -> if (v.suspended) DormancyState.DORMANT else DormancyState.UNKNOWN
                DormancyState.UNKNOWN -> DormancyState.UNKNOWN
            }
            assertThat(v.state).describedAs("seat %s", v.seatId).isEqualTo(expected)
        }
        assertThat(result.summary.dormantSeatCount).isEqualTo(result.seats.count { it.verdict.suspended })
    }

    @Test
    fun `a partly landed snapshot is scanned, not failed, and claims no idleness from its gap`() {
        val result = calculatorWithPartial(setOf(FixtureDomain.SNAPSHOT_DATE)).calculate(FixtureDomain.TODAY, config())

        assertThat(result.snapshotDate).isEqualTo(FixtureDomain.SNAPSHOT_DATE)
        assertThat(result.fetchedDates).isEqualTo(baseline.fetchedDates)
        assertThat(result.partialDates).containsExactly(FixtureDomain.SNAPSHOT_DATE)
        assertNeverOverclaims(result)
        assertThat(result.summary.activeSeatCount).isEqualTo(FixtureDomain.EXPECTED_ACTIVE_SEATS)
    }

    /** The live case: Gmail flagged on every date. Still a result, still nothing over-claimed. */
    @Test
    fun `when every sampled date is partly landed the scan still completes and over-claims nothing`() {
        val result = calculatorWithPartial(FixtureDomain.sampleDates.toSet()).calculate(FixtureDomain.TODAY, config())

        assertThat(result.completeDates).isEmpty()
        assertThat(result.partialDates).isEqualTo(result.fetchedDates)
        assertNeverOverclaims(result)
    }

    @Test
    fun `a partly landed older date keeps every dormant verdict, at degraded confidence`() {
        val older = FixtureDomain.sampleDates[2]
        val result = calculatorWithPartial(setOf(older)).calculate(FixtureDomain.TODAY, config())

        assertThat(result.partialDates).containsExactly(older)
        assertThat(result.summary.dormantSeatCount).isEqualTo(FixtureDomain.EXPECTED_DORMANT_SEATS)
        assertThat(result.summary.realisableNow).isEqualTo(Money(FixtureDomain.EXPECTED_REALISABLE_MINOR, Currency.EUR))
        assertThat(result.seats.filter { it.verdict.state == DormancyState.DORMANT && !it.verdict.suspended })
            .allSatisfy { assertThat(it.verdict.confidence).isEqualTo(Confidence.DEGRADED) }
    }

    /** Live scan, 2026-10-13: a 9-day-old account's 28-day Chat count was dated before it existed. */
    @Test
    fun `a young account's rolling Chat count is dated no earlier than its creation day`() {
        val created = FixtureDomain.SNAPSHOT_DATE.minusDays(9)
        val user = com.licencereclaim.google.GoogleUser(
            "young", "young@fixture.example", suspended = false, archived = false, orgUnitPath = "/",
            creationTime = created.atTime(15, 0).toInstant(java.time.ZoneOffset.UTC), lastLoginTime = null,
        )
        val row = com.licencereclaim.google.UsageReportRow("young", mapOf("chat:num_28day_conversations_read" to "1"))
        val young = com.licencereclaim.google.FakeGoogleWorkspaceClient(listOf(user), emptyList(), mapOf(FixtureDomain.SNAPSHOT_DATE to listOf(row)))
        val result = ReclamationCalculator(young, SnapshotDateResolver(young), ActivitySignalMapper(), DormancyEngine(), PricingEngine(), SavingsEngine())
            .calculate(FixtureDomain.TODAY, config())

        val chat = result.signalsBySeat.values.single().single { it.signalKey == "chat:num_28day_conversations_read" }
        assertThat(chat.lastActiveAt).isEqualTo(created.atStartOfDay(java.time.ZoneOffset.UTC).toInstant())
    }

    @Test
    fun `fully landed reports leave every date complete`() {
        assertThat(baseline.completeDates).isEqualTo(baseline.fetchedDates)
        assertThat(baseline.partialDates).isEmpty()
    }

    @Test
    fun `the maximum threshold never samples past Google's reporting retention`() {
        val dates = ReclamationCalculator.sampleDates(FixtureDomain.SNAPSHOT_DATE, 180)
        assertThat(dates).allSatisfy { date ->
            assertThat(date).isAfterOrEqualTo(FixtureDomain.SNAPSHOT_DATE.minusDays(ReclamationCalculator.MAX_SAMPLE_OFFSET_DAYS.toLong()))
        }
    }

    @Test
    fun `the fixture's threshold still samples exactly the four dates it relies on`() {
        val step = ReclamationCalculator.SAMPLE_STEP_DAYS.toLong()
        val dates = ReclamationCalculator.sampleDates(FixtureDomain.SNAPSHOT_DATE, 90)
        assertThat(dates).containsExactly(
            FixtureDomain.SNAPSHOT_DATE,
            FixtureDomain.SNAPSHOT_DATE.minusDays(step),
            FixtureDomain.SNAPSHOT_DATE.minusDays(2 * step),
            FixtureDomain.SNAPSHOT_DATE.minusDays(3 * step),
        ).isEqualTo(FixtureDomain.sampleDates)
    }
}
