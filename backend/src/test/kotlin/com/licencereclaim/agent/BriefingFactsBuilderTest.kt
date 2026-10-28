package com.licencereclaim.agent

import com.licencereclaim.dormancy.Confidence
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
import java.time.ZoneId
import java.util.UUID

class BriefingFactsBuilderTest {

    private val tenant = UUID.randomUUID()
    private val seatA = UUID.randomUUID()
    private val seatB = UUID.randomUUID()
    private val fromJob = UUID.randomUUID()
    private val toJob = UUID.randomUUID()
    private val today = LocalDate.of(2026, 10, 28)
    private val t0 = Instant.parse("2026-10-20T06:00:00Z")

    private fun finding(
        kind: FindingKind, monthly: Long? = null, details: Map<String, Any?> = emptyMap(),
        state: AdminState = AdminState.OPEN, id: UUID = UUID.randomUUID(),
    ) = Finding(
        id = id, tenantId = tenant, kind = kind, subjectType = SubjectType.SEAT, subjectId = UUID.randomUUID(), skuId = "std",
        key = "k-$id", monthlyMinor = monthly, currency = monthly?.let { Currency.EUR },
        provenance = monthly?.let { PriceProvenance.LIST_PRICE_ESTIMATE } ?: if (kind.carriesFigure) PriceProvenance.UNPRICED else null,
        confidence = Confidence.HIGH, details = details, firstSeenAt = t0, lastSeenAt = t0,
        firstScanJobId = fromJob, lastScanJobId = toJob, resolvedAt = null, resolvedByScanJobId = null,
        adminState = state, snoozedUntil = null, ignoreReason = null,
    )

    private fun proposal(kind: ProposalKind, monthly: Long?, findingIds: List<UUID> = emptyList(), createdAt: Instant = t0, sku: String? = "std") = Proposal(
        id = UUID.randomUUID(), tenantId = tenant, kind = kind, subjectType = SubjectType.SEAT, subjectId = UUID.randomUUID(), skuId = sku,
        key = "p-${UUID.randomUUID()}", findingIds = findingIds, monthlyMinor = monthly, currency = monthly?.let { Currency.EUR },
        provenance = monthly?.let { PriceProvenance.LIST_PRICE_ESTIMATE }, realisable = Realisable.NOW, explanation = "x", reviewUrl = null,
        state = ProposalState.PROPOSED, createdVia = CreatedVia.RULES, createdAt = createdAt, expiresAt = createdAt.plusSeconds(86400),
        decidedAt = null, decidedBy = null, decidedVia = null, declineReason = null, snoozedUntil = null, doneDeclaredAt = null,
    )

    private fun snapshot(job: UUID, at: String, costs: Map<Pair<UUID, String>, LineCost> = emptyMap()) = ScanSnapshot(
        jobId = job, startedAt = Instant.parse(at), thresholdDays = 60,
        stateBySeat = emptyMap<UUID, DormancyState>(), skusBySeat = emptyMap(), costBySeatSku = costs,
    )

    private fun change(thresholdChanged: Boolean = false) = ChangeSet(
        from = snapshot(fromJob, "2026-10-14T06:00:00Z"),
        to = snapshot(toJob, "2026-10-21T06:00:00Z", mapOf((seatA to "std") to LineCost(1360, PriceProvenance.LIST_PRICE_ESTIMATE))),
        thresholdChanged = thresholdChanged,
        becameDormant = listOf(seatA),
        returnedToActivity = emptyList(),
        released = listOf(ReleasedLicence(seatB, "std", 1500, PriceProvenance.ADMIN_DECLARED, fromJob, toJob, Instant.parse("2026-10-21T06:00:00Z"))),
    )

    private fun summary(realisableNow: Money? = Money(1380, Currency.EUR)) = SavingsSummary(
        currency = Currency.EUR, realisableNow = realisableNow, realisableAtRenewal = null, renewalDate = today.plusDays(40),
        planType = PlanType.FLEXIBLE, dormantSeatCount = 2, unpricedDormantSeatCount = 1, suspendedDormantSeatCount = 0,
        unknownSeatCount = 0, activeSeatCount = 10,
        byProvenance = if (realisableNow == null) emptyMap() else mapOf(PriceProvenance.LIST_PRICE_ESTIMATE to Money(1380, Currency.EUR)),
    )

    private fun inputs(
        findings: List<Finding> = emptyList(), proposals: List<Proposal> = emptyList(), created: List<Finding> = emptyList(),
        change: ChangeSet? = null, renewal: LocalDate? = today.plusDays(40), summary: SavingsSummary = summary(),
    ) = BriefingInputs(
        primaryDomain = "example.test", planType = PlanType.FLEXIBLE, renewalDate = renewal, summary = summary,
        scanStartedAt = Instant.parse("2026-10-21T06:00:00Z"), thresholdDays = 60, zone = ZoneId.of("UTC"),
        openFindings = findings, openProposals = proposals, skuNames = mapOf("std" to "Business Standard"),
        createdThisScan = created, latestChange = change, today = today, sample = false,
    )

    private fun full(change: ChangeSet? = change()): BriefingFacts {
        val dormantId = UUID.randomUUID()
        val dormant = finding(FindingKind.DORMANT_SEAT, 1380, mapOf("daysInactive" to 94), id = dormantId)
        val unpriced = finding(FindingKind.SUSPENDED_STILL_LICENSED, null)
        val twoSv = finding(FindingKind.NO_2SV)
        return BriefingFactsBuilder.build(inputs(
            findings = listOf(dormant, unpriced, twoSv),
            proposals = listOf(proposal(ProposalKind.RELEASE_LICENCE, 1380, listOf(dormantId)), proposal(ProposalKind.SUSPEND_USER, null)),
            created = listOf(finding(FindingKind.NEW_USER), finding(FindingKind.USER_GONE)),
            change = change,
        ))
    }

    @Test
    fun `idle is the dormant plus suspended pair, priced and unpriced counted apart`() {
        assertThat(full().idle).isEqualTo(BriefingAmount(2, 1380, 1, true))
    }

    @Test
    fun `a full tenant has all four parts in order`() {
        val facts = full()
        assertThat(facts.parts()).containsExactly(BriefingPart.NUMBER, BriefingPart.CHANGES, BriefingPart.PROPOSE, BriefingPart.WATCH)
        assertThat(facts.watch.daysToRenewal).isEqualTo(40L)
        assertThat(facts.watch.withoutTwoSv).isEqualTo(1)
        assertThat(facts.changes.becameDormant).isEqualTo(BriefingAmount(1, 1360, 0, true))
        assertThat(facts.changes.released).isEqualTo(BriefingAmount(1, 1500, 0, false))
        assertThat(facts.changes.newUsers).isEqualTo(1)
        assertThat(facts.changes.usersGone).isEqualTo(1)
        assertThat(facts.previousScanOn).isEqualTo(LocalDate.of(2026, 10, 14))
        assertThat(facts.scanOn).isEqualTo(LocalDate.of(2026, 10, 21))
        assertThat(facts.realisableNowMinor).isEqualTo(1380L)
        assertThat(facts.figureEstimated).isTrue()
    }

    @Test
    fun `an empty tenant has no parts`() {
        val facts = BriefingFactsBuilder.build(inputs(summary = summary(null).copy(dormantSeatCount = 0, unpricedDormantSeatCount = 0), renewal = null))
        assertThat(facts.parts()).isEmpty()
        assertThat(facts.idle).isEqualTo(BriefingAmount.NONE)
        assertThat(facts.figureEstimated).isFalse()
    }

    @Test
    fun `watch counts only open findings`() {
        val facts = BriefingFactsBuilder.build(inputs(findings = listOf(
            finding(FindingKind.NEVER_USED_LICENCE, 700),
            finding(FindingKind.NEVER_USED_LICENCE, 700, state = AdminState.IGNORED),
            finding(FindingKind.NO_2SV, state = AdminState.SNOOZED),
        )))
        assertThat(facts.watch.neverUsedInGrace).isEqualTo(1)
        assertThat(facts.watch.withoutTwoSv).isEqualTo(0)
    }

    @Test
    fun `proposals are priced first, then oldest, and capped at five`() {
        val priced = (1..6).map { proposal(ProposalKind.RELEASE_LICENCE, 100L * it, createdAt = t0.plusSeconds(it.toLong())) }
        val unpriced = proposal(ProposalKind.SUSPEND_USER, null)
        val tieOld = proposal(ProposalKind.RELEASE_LICENCE, 50, createdAt = t0.minusSeconds(10))
        val tieNew = proposal(ProposalKind.RELEASE_LICENCE, 50, createdAt = t0.plusSeconds(10))
        assertThat(BriefingFactsBuilder.build(inputs(proposals = listOf(tieNew, tieOld))).proposals.map { it.id }).containsExactly(tieOld.id, tieNew.id)
        val facts = BriefingFactsBuilder.build(inputs(proposals = priced + unpriced))
        assertThat(facts.proposals).hasSize(5)
        assertThat(facts.proposals.map { it.monthlyMinor }).containsExactly(600L, 500L, 400L, 300L, 200L)
        assertThat(facts.openProposalCount).describedAs("the count is every open proposal, not the five listed").isEqualTo(7)
        assertThat(facts.stable().openProposalCount).describedAs("never in the model's facts").isZero()
        val withUnpriced = BriefingFactsBuilder.build(inputs(proposals = priced.take(2) + unpriced))
        assertThat(withUnpriced.proposals.map { it.monthlyMinor }).containsExactly(200L, 100L, null)
    }

    @Test
    fun `new admin roles and outside forwarding count only what the previous scan saw was not there`() {
        fun created(kind: FindingKind, new: Boolean?) = finding(kind, details = if (new == null) emptyMap() else mapOf("newSinceLastScan" to new))
        val facts = BriefingFactsBuilder.build(inputs(created = listOf(
            created(FindingKind.ADMIN_ROLE, true), created(FindingKind.ADMIN_ROLE, false), created(FindingKind.ADMIN_ROLE, null),
            created(FindingKind.MAIL_FORWARDED_OUTSIDE, true), created(FindingKind.MAIL_FORWARDED_OUTSIDE, true), created(FindingKind.MAIL_FORWARDED_OUTSIDE, false),
        )))
        assertThat(facts.changes.newAdminRoles).isEqualTo(1)
        assertThat(facts.changes.newOutsideForwarding).isEqualTo(2)
        // A first scan's rows are created now too, and say false: nothing is claimed as new.
        val first = BriefingFactsBuilder.build(inputs(created = listOf(created(FindingKind.ADMIN_ROLE, false), created(FindingKind.MAIL_FORWARDED_OUTSIDE, false))))
        assertThat(first.changes.newAdminRoles).isZero()
        assertThat(first.changes.newOutsideForwarding).isZero()
    }

    @Test
    fun `days inactive come from the finding and describe names nobody`() {
        val facts = full()
        val release = facts.proposals.first { it.kind == ProposalKind.RELEASE_LICENCE }
        assertThat(release.daysInactive).isEqualTo(94)
        assertThat(release.skuName).isEqualTo("Business Standard")
        assertThat(release.description).isEqualTo("Release a Business Standard licence on a seat with no activity for 94 days")
        facts.proposals.forEach { assertThat(it.description).doesNotContain("@").doesNotContain("--") }
        assertThat(BriefingFactsBuilder.describe(ProposalKind.REVIEW, null, null)).isEqualTo("Review in the Admin console")
    }

    @Test
    fun `a threshold change hides the dormancy transitions but keeps releases and the previous scan`() {
        val facts = full(change(thresholdChanged = true))
        assertThat(facts.previousScanOn).isEqualTo(LocalDate.of(2026, 10, 14))
        assertThat(facts.changes.becameDormant.empty).isTrue()
        assertThat(facts.changes.returnedToActivity).isEqualTo(0)
        assertThat(facts.changes.released).isEqualTo(BriefingAmount(1, 1500, 0, false))
    }

    @Test
    fun `idle follows the savings summary, and ignored idle findings are counted apart`() {
        val ignored = finding(FindingKind.DORMANT_SEAT, 900, state = AdminState.IGNORED)
        val snoozed = finding(FindingKind.SUSPENDED_STILL_LICENSED, 400, state = AdminState.SNOOZED)
        val open = finding(FindingKind.DORMANT_SEAT, 1380)
        val noise = finding(FindingKind.NEVER_USED_LICENCE, 700, state = AdminState.IGNORED)
        val facts = BriefingFactsBuilder.build(inputs(findings = listOf(ignored, snoozed, open, noise)))
        assertThat(facts.idleIgnored).isEqualTo(2)
        assertThat(facts.idle).isEqualTo(BriefingAmount(2, 1380, 1, true))
    }

    @Test
    fun `idle falls back to the renewal figure when nothing is realisable now`() {
        val s = summary(null).copy(realisableAtRenewal = Money(2000, Currency.EUR), dormantSeatCount = 3, unpricedDormantSeatCount = 0)
        assertThat(BriefingFactsBuilder.build(inputs(summary = s)).idle).isEqualTo(BriefingAmount(3, 2000, 0, false))
    }

    @Test
    fun `a seat with several unpriced lines counts once`() {
        val c = change().let {
            it.copy(to = it.to.copy(costBySeatSku = mapOf(
                (seatA to "std") to LineCost(null, PriceProvenance.UNPRICED),
                (seatA to "addon") to LineCost(null, PriceProvenance.UNPRICED),
            )))
        }
        assertThat(full(c).changes.becameDormant).isEqualTo(BriefingAmount(1, null, 1, false))
    }

    @Test
    fun `renewal today is a countdown of zero`() {
        assertThat(BriefingFactsBuilder.build(inputs(renewal = today)).watch.daysToRenewal).isEqualTo(0L)
    }

    @Test
    fun `an unknown sku name is not leaked as a raw id`() {
        val p = proposal(ProposalKind.RELEASE_LICENCE, 100, sku = "1010020027")
        val facts = BriefingFactsBuilder.build(inputs(proposals = listOf(p)))
        assertThat(facts.proposals.single().skuName).isNull()
        assertThat(facts.proposals.single().description).isEqualTo("Release a licence")
    }

    @Test
    fun `a past renewal date gives no countdown`() {
        val facts = BriefingFactsBuilder.build(inputs(renewal = today.minusDays(1)))
        assertThat(facts.watch.daysToRenewal).isNull()
    }
}
