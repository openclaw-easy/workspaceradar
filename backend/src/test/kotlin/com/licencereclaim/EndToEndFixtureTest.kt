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

    @Test
    fun `the maximum threshold never samples past Google's reporting retention`() {
        val dates = ReclamationCalculator.sampleDates(FixtureDomain.SNAPSHOT_DATE, 180)
        assertThat(dates).allSatisfy { date ->
            assertThat(date).isAfterOrEqualTo(FixtureDomain.SNAPSHOT_DATE.minusDays(150))
        }
    }

    @Test
    fun `the fixture's threshold still samples exactly the four dates it relies on`() {
        val dates = ReclamationCalculator.sampleDates(FixtureDomain.SNAPSHOT_DATE, 90)
        assertThat(dates).containsExactly(
            FixtureDomain.SNAPSHOT_DATE,
            FixtureDomain.SNAPSHOT_DATE.minusDays(30),
            FixtureDomain.SNAPSHOT_DATE.minusDays(60),
            FixtureDomain.SNAPSHOT_DATE.minusDays(90),
        )
    }
}
