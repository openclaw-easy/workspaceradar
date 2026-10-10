package com.licencereclaim.digest

import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.history.ChangeSet
import com.licencereclaim.history.LineCost
import com.licencereclaim.history.ReleasedLicence
import com.licencereclaim.history.ScanSnapshot
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SavingsSummary
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class DigestFactsBuilderTest {

    private val seatA = UUID.randomUUID()
    private val seatB = UUID.randomUUID()
    private val seatC = UUID.randomUUID()
    private val fromJob = UUID.randomUUID()
    private val toJob = UUID.randomUUID()

    private fun snapshot(job: UUID, at: String, costs: Map<Pair<UUID, String>, LineCost> = emptyMap()) = ScanSnapshot(
        jobId = job, startedAt = Instant.parse(at), thresholdDays = 60,
        stateBySeat = emptyMap<UUID, DormancyState>(), skusBySeat = emptyMap(), costBySeatSku = costs,
    )

    private fun released(minor: Long?, provenance: PriceProvenance) = ReleasedLicence(
        seatId = UUID.randomUUID(), skuId = "sku", monthlyMinor = minor, provenance = provenance,
        fromJobId = fromJob, toJobId = toJob, releasedBy = Instant.parse("2026-09-28T06:00:00Z"),
    )

    private fun change(
        becameDormant: List<UUID> = listOf(seatA, seatB),
        released: List<ReleasedLicence> = emptyList(),
        thresholdChanged: Boolean = false,
    ) = ChangeSet(
        from = snapshot(fromJob, "2026-09-21T06:00:00Z"),
        to = snapshot(
            toJob, "2026-09-28T06:00:00Z",
            mapOf(
                (seatA to "std") to LineCost(1360, PriceProvenance.LIST_PRICE_ESTIMATE),
                (seatB to "std") to LineCost(1500, PriceProvenance.ADMIN_DECLARED),
                (seatB to "addon") to LineCost(null, PriceProvenance.UNPRICED),
                // Dormant in both scans, so not "became dormant": must not be counted.
                (seatC to "std") to LineCost(9999, PriceProvenance.LIST_PRICE_ESTIMATE),
            ),
        ),
        thresholdChanged = thresholdChanged,
        becameDormant = becameDormant,
        returnedToActivity = emptyList(),
        released = released,
    )

    private fun summary(listPriceMinor: Long = 0, plan: PlanType = PlanType.FLEXIBLE) = SavingsSummary(
        currency = Currency.EUR,
        realisableNow = Money(50_000, Currency.EUR),
        realisableAtRenewal = null,
        renewalDate = LocalDate.of(2027, 3, 31),
        planType = plan,
        dormantSeatCount = 3, unpricedDormantSeatCount = 0, suspendedDormantSeatCount = 0,
        unknownSeatCount = 0, activeSeatCount = 10,
        byProvenance = mapOf(PriceProvenance.LIST_PRICE_ESTIMATE to Money(listPriceMinor, Currency.EUR)),
    )

    /** Audit 2026-10-10, finding 6: the dates an EU admin reads are their own calendar's. */
    @Test
    fun `scan dates are the business zone's days, not UTC's`() {
        val late = change().let { it.copy(to = it.to.copy(startedAt = Instant.parse("2026-09-28T22:30:00Z"))) }

        val facts = DigestFactsBuilder.build(late, summary(), "example.test", java.time.ZoneId.of("Europe/Berlin"))!!

        assertThat(facts.scanOn).isEqualTo(LocalDate.of(2026, 9, 29))
    }

    @Test
    fun `newly dormant seats are costed from the new scan, their own lines only`() {
        val facts = DigestFactsBuilder.build(change(), summary(), "example.test")!!

        assertThat(facts.becameDormant).isEqualTo(DigestAmount(count = 2, monthlyMinor = 1360 + 1500, unpricedCount = 1, estimated = true))
        assertThat(facts.jobId).isEqualTo(toJob)
        assertThat(facts.previousScanOn).isEqualTo(LocalDate.of(2026, 9, 21))
        assertThat(facts.scanOn).isEqualTo(LocalDate.of(2026, 9, 28))
    }

    @Test
    fun `released licences carry their value, unpriced count and estimate flag`() {
        val facts = DigestFactsBuilder.build(
            change(
                becameDormant = emptyList(),
                released = listOf(released(1380, PriceProvenance.ADMIN_DECLARED), released(null, PriceProvenance.UNPRICED)),
            ),
            summary(),
            "example.test",
        )!!

        assertThat(facts.becameDormant).isEqualTo(DigestAmount(0, null, 0, false))
        assertThat(facts.released).isEqualTo(DigestAmount(count = 2, monthlyMinor = 1380, unpricedCount = 1, estimated = false))
    }

    @Test
    fun `the current figure is copied with its plan, and marked estimated only when list prices fed it`() {
        val declaredOnly = DigestFactsBuilder.build(change(becameDormant = listOf(seatB)), summary(listPriceMinor = 0, plan = PlanType.UNKNOWN), "d")!!
        assertThat(declaredOnly.figureEstimated).isFalse()
        assertThat(declaredOnly.anyEstimated).isFalse()
        assertThat(declaredOnly.planType).isEqualTo(PlanType.UNKNOWN)
        assertThat(declaredOnly.realisableNowMinor).isEqualTo(50_000)
        assertThat(declaredOnly.realisableAtRenewalMinor).isNull()
        assertThat(declaredOnly.renewalDate).isEqualTo(LocalDate.of(2027, 3, 31))

        val estimated = DigestFactsBuilder.build(change(becameDormant = listOf(seatB)), summary(listPriceMinor = 1), "d")!!
        assertThat(estimated.figureEstimated).isTrue()
        assertThat(estimated.anyEstimated).isTrue()
    }

    @Test
    fun `nothing to tell means no digest`() {
        assertThat(DigestFactsBuilder.build(change(becameDormant = emptyList()), summary(), "d")).isNull()
    }

    @Test
    fun `a threshold change means no digest, even with releases`() {
        val c = change(thresholdChanged = true, released = listOf(released(1380, PriceProvenance.ADMIN_DECLARED)))
        assertThat(DigestFactsBuilder.build(c, summary(), "d")).isNull()
    }
}
