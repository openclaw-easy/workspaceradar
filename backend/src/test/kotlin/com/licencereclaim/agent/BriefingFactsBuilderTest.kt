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
import java.time.Duration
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
    fun `a seat Radar released is not also counted as released outside Radar`() {
        val s1 = UUID.randomUUID()
        val s2 = UUID.randomUUID()
        val base = change()
        val two = base.copy(released = listOf(
            ReleasedLicence(s1, "std", 1500, PriceProvenance.ADMIN_DECLARED, fromJob, toJob, Instant.parse("2026-10-21T06:00:00Z")),
            ReleasedLicence(s2, "std", 1500, PriceProvenance.ADMIN_DECLARED, fromJob, toJob, Instant.parse("2026-10-21T06:00:00Z")),
        ))
        val done = ActionRecord(UUID.randomUUID(), tenant, UUID.randomUUID(), ProposalKind.RELEASE_LICENCE, s1, "std", "Google-Apps", null, null,
            ActionOutcome.DONE, null, "admin@x.test", t0, null, t0, t0)
        val facts = BriefingFactsBuilder.build(inputs(change = two).copy(radarReleasesInChange = listOf(done)))
        assertThat(facts.changes.released).isEqualTo(BriefingAmount(1, 1500, 0, false))
    }

    @Test
    fun `a release reported by the previous briefing but between this briefing's two scans is not said again`() {
        // Rescans keep their own rolling week: the release finished before the previous briefing (so not in this DONE
        // window), yet after this change set's first scan (so in the change set's release list).
        val release = ActionRecord(UUID.randomUUID(), tenant, UUID.randomUUID(), ProposalKind.RELEASE_LICENCE, seatB, "std", "Google-Apps", null, null,
            ActionOutcome.DONE, null, "admin@x.test", t0, null, t0, Instant.parse("2026-10-16T06:00:00Z"))
        val facts = BriefingFactsBuilder.build(inputs(change = change()).copy(
            actionsSince = emptyList(), actionsWindowStart = Instant.parse("2026-10-18T06:00:00Z"), now = Instant.parse("2026-10-21T07:00:00Z"),
            radarReleasesInChange = listOf(release),
        ))
        assertThat(facts.changes.released.empty).isTrue()
        assertThat(facts.done.empty).isTrue()
    }

    @Test
    fun `releases in the DONE window are not what CHANGES subtracts`() {
        val release = ActionRecord(UUID.randomUUID(), tenant, UUID.randomUUID(), ProposalKind.RELEASE_LICENCE, seatB, "std", "Google-Apps", null, null,
            ActionOutcome.DONE, null, "admin@x.test", t0, null, t0, Instant.parse("2026-10-22T06:00:00Z"))
        val facts = BriefingFactsBuilder.build(inputs(change = change()).copy(actionsSince = listOf(release)))
        assertThat(facts.changes.released.count).isEqualTo(1)
    }

    private fun figured(id: UUID, minor: Long?, currency: Currency = Currency.EUR, provenance: PriceProvenance = PriceProvenance.ADMIN_DECLARED) =
        proposal(ProposalKind.RELEASE_LICENCE, minor).copy(id = id, currency = minor?.let { currency }, provenance = minor?.let { provenance })

    private fun doneInputs(vararg figures: Pair<ActionRecord, Proposal?>) = inputs().copy(
        actionsSince = figures.map { it.first }, actionsWindowStart = Instant.parse("2026-10-21T06:00:00Z"), now = Instant.parse("2026-10-28T06:00:00Z"),
        doneProposals = figures.mapNotNull { (a, p) -> p?.let { a.proposalId to it } }.toMap(),
    )

    private fun released(at: String = "2026-10-25T06:00:00Z") = ActionRecord(UUID.randomUUID(), tenant, UUID.randomUUID(), ProposalKind.RELEASE_LICENCE,
        UUID.randomUUID(), "std", "Google-Apps", null, null, ActionOutcome.DONE, null, "admin@x.test", t0, null, t0, Instant.parse(at))

    @Test
    fun `a done release priced in another currency is counted as unpriced, never summed`() {
        val eur = released()
        val usd = released()
        val f = BriefingFactsBuilder.build(doneInputs(eur to figured(eur.proposalId, 1440), usd to figured(usd.proposalId, 1600, Currency.USD)))
        assertThat(f.done.released).isEqualTo(BriefingAmount(2, 1440, 1, false))
        assertThat(f.done.statedMonthlyMinor()).isNull()
    }

    // Ruling 197: an add-on release is told apart by the composer and carried to the email, its line and the DONE part alike.
    @Test
    fun `an add-on release is marked on its line and counted apart in the done figure`() {
        val ws = proposal(ProposalKind.RELEASE_LICENCE, 1380)
        val addOn = proposal(ProposalKind.RELEASE_LICENCE, 1000).copy(realisable = Realisable.UNKNOWN_PLAN)
        val lines = BriefingFactsBuilder.build(inputs(proposals = listOf(ws, addOn)).copy(addOnReleaseIds = setOf(addOn.id))).proposals
        assertThat(lines.single { it.id == addOn.id }.addOn).isTrue()
        assertThat(lines.single { it.id == ws.id }.addOn).isFalse()

        val a = released()
        val b = released()
        val f = BriefingFactsBuilder.build(
            doneInputs(a to figured(a.proposalId, 1440), b to figured(b.proposalId, 1000)).copy(addOnReleaseIds = setOf(b.proposalId)),
        )
        assertThat(f.done.released).isEqualTo(BriefingAmount(2, 2440, 0, false))
        assertThat(f.done.releasedAddOns).isEqualTo(BriefingAmount(1, 1000, 0, false))
        // Without add-ons the part is empty, as every DONE figure was before.
        assertThat(BriefingFactsBuilder.build(doneInputs(a to figured(a.proposalId, 1440))).done.releasedAddOns).isEqualTo(BriefingAmount.NONE)
    }

    @Test
    fun `a done figure fed by a list price is estimated`() {
        val a = released()
        val b = released()
        val f = BriefingFactsBuilder.build(doneInputs(a to figured(a.proposalId, 1440), b to figured(b.proposalId, 1360, provenance = PriceProvenance.LIST_PRICE_ESTIMATE)))
        assertThat(f.done.released).isEqualTo(BriefingAmount(2, 2800, 0, true))
        assertThat(f.done.statedFigureEstimated()).isTrue()
    }

    @Test
    fun `a scan in between the briefings makes an empty change set no proof of a quiet week`() {
        // The previous briefing went out on 18 October; a manual scan on 20 October and this one on 21 October found nothing
        // between them. What moved between the 18th and the 20th is in no change set this briefing reads.
        val between = change().copy(
            from = snapshot(fromJob, "2026-10-20T06:00:00Z"), becameDormant = emptyList(), released = emptyList(),
        )
        val i = inputs(change = between).copy(previousBriefingAt = Instant.parse("2026-10-18T06:00:00Z"), actionsWindowStart = Instant.parse("2026-10-18T06:00:00Z"), now = Instant.parse("2026-10-28T06:00:00Z"))
        assertThat(BriefingFactsBuilder.build(i).changes.empty).isTrue()
        assertThat(BriefingFactsBuilder.build(i).quiet).isFalse()
        // The same empty change set from a scan before the previous briefing reaches back to it: quiet.
        val reaching = between.copy(from = snapshot(fromJob, "2026-10-18T06:00:00Z"))
        assertThat(BriefingFactsBuilder.build(i.copy(latestChange = reaching)).quiet).isTrue()
    }

    @Test
    fun `the done part appears after the number when actions finished in the window`() {
        val done = ActionRecord(UUID.randomUUID(), tenant, UUID.randomUUID(), ProposalKind.RELEASE_LICENCE, seatA, "std", "Google-Apps", null, null,
            ActionOutcome.DONE, null, "admin@x.test", t0, null, t0, Instant.parse("2026-10-25T06:00:00Z"))
        val i = inputs().copy(
            actionsSince = listOf(done), actionsWindowStart = Instant.parse("2026-10-21T06:00:00Z"),
            now = Instant.parse("2026-10-28T06:00:00Z"), doneProposals = mapOf(done.proposalId to figured(done.proposalId, 1380L)),
        )
        val facts = BriefingFactsBuilder.build(i)
        assertThat(facts.done.released).isEqualTo(BriefingAmount(1, 1380, 0, false))
        assertThat(facts.parts()).containsExactly(BriefingPart.NUMBER, BriefingPart.DONE)
        assertThat(facts.stable().done).isEqualTo(BriefingDone.NONE)
    }

    private val prev = Instant.parse("2026-10-21T06:00:00Z")
    private fun quietInputs(renewal: LocalDate? = null, proposals: List<Proposal> = emptyList(), previous: Instant? = prev) =
        inputs(proposals = proposals, renewal = renewal).copy(previousBriefingAt = previous, actionsWindowStart = prev, now = Instant.parse("2026-10-28T06:00:00Z"))

    @Test
    fun `a week with nothing new is quiet`() {
        val old = proposal(ProposalKind.RELEASE_LICENCE, 1380, createdAt = prev.minusSeconds(3600))
        val f = BriefingFactsBuilder.build(quietInputs(proposals = listOf(old)))
        assertThat(f.quiet).isTrue()
        assertThat(f.quietSince).isEqualTo(LocalDate.of(2026, 10, 21))
        assertThat(f.stable().quiet).isFalse()
    }

    @Test
    fun `a week with one of Google's account warnings is never quiet, and the facts carry it`() {
        val f = BriefingFactsBuilder.build(quietInputs().copy(flagged = BriefingFlagged(suspicious = 1)))
        assertThat(f.quiet).isFalse()
        assertThat(f.flagged.suspicious).isEqualTo(1)
        assertThat(f.parts()).contains(BriefingPart.FLAGGED)
    }

    @Test
    fun `the first weekly is never quiet`() {
        assertThat(BriefingFactsBuilder.build(quietInputs(previous = null)).quiet).isFalse()
    }

    @Test
    fun `a new proposal makes it not quiet`() {
        val fresh = proposal(ProposalKind.RELEASE_LICENCE, 1380, createdAt = prev.plusSeconds(3600))
        assertThat(BriefingFactsBuilder.build(quietInputs(proposals = listOf(fresh))).quiet).isFalse()
    }

    @Test
    fun `renewal within 30 days makes it not quiet`() {
        assertThat(BriefingFactsBuilder.build(quietInputs(renewal = today.plusDays(30))).quiet).isFalse()
        assertThat(BriefingFactsBuilder.build(quietInputs(renewal = today.plusDays(31))).quiet).isTrue()
    }

    @Test
    fun `a release by Radar makes it not quiet`() {
        val done = ActionRecord(UUID.randomUUID(), tenant, UUID.randomUUID(), ProposalKind.RELEASE_LICENCE, seatA, "std", "Google-Apps", null, null,
            ActionOutcome.DONE, null, "admin@x.test", t0, null, t0, Instant.parse("2026-10-25T06:00:00Z"))
        val f = BriefingFactsBuilder.build(quietInputs().copy(actionsSince = listOf(done), doneProposals = mapOf(done.proposalId to figured(done.proposalId, 1380L))))
        assertThat(f.quiet).isFalse()
    }

    @Test
    fun `the sample is never quiet`() {
        assertThat(BriefingFactsBuilder.build(quietInputs().copy(sample = true)).quiet).isFalse()
    }

    private fun priced(n: Int, monthly: Long? = 1000, currency: Currency = Currency.EUR) =
        proposal(ProposalKind.RELEASE_LICENCE, monthly, createdAt = prev.minusSeconds(60L * n)).copy(currency = currency)

    @Test
    fun `the open proposals figure sums every open proposal, not only the five listed`() {
        val f = BriefingFactsBuilder.build(quietInputs(proposals = (1..7).map { priced(it, 100L * it) }))
        assertThat(f.proposals).hasSize(5)
        assertThat(f.openProposalsMonthlyMinor).isEqualTo(2800L)
        assertThat(f.stable().openProposalsMonthlyMinor).isNull()
    }

    @Test
    fun `an unpriced or other-currency open proposal leaves the figure out`() {
        assertThat(BriefingFactsBuilder.build(quietInputs(proposals = listOf(priced(1), priced(2, monthly = null)))).openProposalsMonthlyMinor).isNull()
        assertThat(BriefingFactsBuilder.build(quietInputs(proposals = listOf(priced(1), priced(2, currency = Currency.USD)))).openProposalsMonthlyMinor).isNull()
        assertThat(BriefingFactsBuilder.build(quietInputs()).openProposalsMonthlyMinor).isNull()
    }

    @Test
    fun `old frozen facts still parse`() {
        val mapper = com.fasterxml.jackson.module.kotlin.jacksonObjectMapper().findAndRegisterModules()
            .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
        val tree = mapper.readTree(mapper.writeValueAsString(BriefingFixtures.everything())) as com.fasterxml.jackson.databind.node.ObjectNode
        tree.remove("done")
        tree.remove("cameOnWithSubscription")
        val parsed = mapper.readValue(tree.toString(), BriefingFacts::class.java)
        assertThat(parsed.done).isEqualTo(BriefingDone.NONE)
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
        val facts = BriefingFactsBuilder.build(inputs(summary = summary(null).copy(dormantSeatCount = 0, unpricedDormantSeatCount = 0, licensedDormantSeatCount = 0), renewal = null))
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
        val s = summary(null).copy(realisableAtRenewal = Money(2000, Currency.EUR), dormantSeatCount = 3, licensedDormantSeatCount = 3, unpricedDormantSeatCount = 0)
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

    // ---- "paying for" counts what holds a licence (ruling 58) ----

    private fun verdict(state: DormancyState, suspended: Boolean = false) = com.licencereclaim.dormancy.DormancyVerdict(
        UUID.randomUUID(), state, null, null, 90, null, Confidence.HIGH, suspended,
    )

    private fun licence(seat: UUID, minor: Long?) = com.licencereclaim.pricing.PricedLicence(
        seat, "std", minor?.let { Money(it, Currency.EUR) }, if (minor == null) PriceProvenance.UNPRICED else PriceProvenance.LIST_PRICE_ESTIMATE,
    )

    private fun engine(vararg seats: Pair<com.licencereclaim.dormancy.DormancyVerdict, Long?>, noLicence: Int = 0): SavingsSummary {
        val held = seats.map { (v, minor) -> com.licencereclaim.savings.SeatSavings(v, listOf(licence(v.seatId, minor))) }
        val bare = List(noLicence) { com.licencereclaim.savings.SeatSavings(verdict(DormancyState.DORMANT), emptyList()) }
        return com.licencereclaim.savings.SavingsEngine().summarise(held + bare, PlanType.FLEXIBLE, null, Currency.EUR)
    }

    @Test
    fun `dormant seats holding no licence are not idle money, and no zero figure is spoken`() {
        val f = BriefingFactsBuilder.build(inputs(summary = engine(noLicence = 3)))
        assertThat(f.idle).isEqualTo(BriefingAmount.NONE)
        assertThat(f.parts()).doesNotContain(BriefingPart.NUMBER)
        assertThat(BriefingTemplate.write(f).headline).isEqualTo(BriefingTemplate.CLEAN_HEADLINE)
    }

    @Test
    fun `the count is the seats that hold a licence, and the money is still the dashboard's`() {
        val summary = engine(verdict(DormancyState.DORMANT) to 1380L, verdict(DormancyState.DORMANT) to 620L, noLicence = 4)
        val f = BriefingFactsBuilder.build(inputs(summary = summary))
        assertThat(f.idle.count).isEqualTo(2)
        assertThat(f.idle.monthlyMinor).isEqualTo(summary.realisableNow!!.minorUnits).isEqualTo(2000L)
    }

    @Test
    fun `suspended seats are counted apart, and only those holding a licence`() {
        val summary = engine(
            verdict(DormancyState.DORMANT) to 1380L, verdict(DormancyState.DORMANT, suspended = true) to 620L,
        ).copy(suspendedDormantSeatCount = 5)
        val f = BriefingFactsBuilder.build(inputs(summary = summary))
        assertThat(f.idleSuspended).isEqualTo(1)
    }

    // ---- a scan that could not see everything ----

    @Test
    fun `seats the scan could not judge are in the facts, whatever the rest says`() {
        val f = BriefingFactsBuilder.build(inputs(
            summary = summary(null).copy(dormantSeatCount = 0, unpricedDormantSeatCount = 0, licensedDormantSeatCount = 0, unknownSeatCount = 3),
        ).copy(degradedSeats = 2))
        assertThat(f.unknownSeats).isEqualTo(3)
        assertThat(f.degradedSeats).isEqualTo(2)
        assertThat(f.partlyJudged).isTrue()
        assertThat(f.parts()).isEmpty()
    }

    // ---- what the admin said to leave alone (ruling 57) ----

    @Test
    fun `an idle finding counts as ignored by its state, its seat or its kind, once`() {
        val bySeat = finding(FindingKind.DORMANT_SEAT, 1380)
        val byState = finding(FindingKind.SUSPENDED_STILL_LICENSED, 500, state = AdminState.SNOOZED)
        val both = finding(FindingKind.DORMANT_SEAT, 900, state = AdminState.IGNORED)
        val neither = finding(FindingKind.DORMANT_SEAT, 100)
        val i = inputs(findings = listOf(bySeat, byState, both, neither)).copy(ignoredSeats = setOf(bySeat.subjectId!!, both.subjectId!!))
        assertThat(BriefingFactsBuilder.build(i).idleIgnored).isEqualTo(3)
        assertThat(BriefingFactsBuilder.build(inputs(findings = listOf(neither)).copy(ignoredKinds = setOf(FindingKind.DORMANT_SEAT))).idleIgnored).isEqualTo(1)
    }

    @Test
    fun `an ignored dormant seat holding no licence is not counted against the seats that do`() {
        val bare = finding(FindingKind.DORMANT_SEAT, details = mapOf("skuIds" to emptyList<String>()), state = AdminState.IGNORED)
        assertThat(BriefingFactsBuilder.build(inputs(findings = listOf(bare))).idleIgnored).isZero()
    }

    @Test
    fun `an ignored kind leaves the watch list and the changes`() {
        val i = inputs(
            findings = listOf(finding(FindingKind.ADMIN_ROLE), finding(FindingKind.NO_2SV)),
            created = listOf(finding(FindingKind.NEW_USER), finding(FindingKind.USER_GONE), finding(FindingKind.ADMIN_ROLE, details = mapOf("newSinceLastScan" to true))),
        ).copy(ignoredKinds = setOf(FindingKind.ADMIN_ROLE, FindingKind.NEW_USER))
        val f = BriefingFactsBuilder.build(i)
        assertThat(f.watch.adminRoles).isZero()
        assertThat(f.watch.withoutTwoSv).isEqualTo(1)
        assertThat(f.changes.newUsers).isZero()
        assertThat(f.changes.newAdminRoles).isZero()
        assertThat(f.changes.usersGone).isEqualTo(1)
    }

    @Test
    fun `an ignored seat leaves the licence lines, and the domain's security counts stay true`() {
        val risky = finding(FindingKind.AT_RISK_BEFORE_RENEWAL, 700)
        val neverUsed = finding(FindingKind.NEVER_USED_LICENCE, 700).copy(subjectId = risky.subjectId)
        val twoSv = finding(FindingKind.NO_2SV).copy(subjectId = risky.subjectId)
        val admin = finding(FindingKind.ADMIN_ROLE).copy(subjectId = risky.subjectId)
        val f = BriefingFactsBuilder.build(inputs(findings = listOf(risky, neverUsed, twoSv, admin)).copy(ignoredSeats = setOf(risky.subjectId!!)))
        assertThat(f.watch.atRiskBeforeRenewal.empty).isTrue()
        assertThat(f.watch.neverUsedInGrace).isZero()
        assertThat(f.watch.withoutTwoSv).isEqualTo(1)
        assertThat(f.watch.adminRoles).isEqualTo(1)
    }

    @Test
    fun `an ignored seat drops out of the dormancy changes, an ignored dormant kind empties them`() {
        val c = change().copy(returnedToActivity = listOf(seatB))
        val bySeat = BriefingFactsBuilder.build(inputs(change = c).copy(ignoredSeats = setOf(seatA, seatB)))
        assertThat(bySeat.changes.becameDormant.empty).isTrue()
        assertThat(bySeat.changes.returnedToActivity).isZero()
        val byKind = BriefingFactsBuilder.build(inputs(change = c).copy(ignoredKinds = setOf(FindingKind.DORMANT_SEAT)))
        assertThat(byKind.changes.becameDormant.empty).isTrue()
        assertThat(byKind.changes.released.count).describedAs("a released licence is a fact, not a nag").isEqualTo(1)
    }

    @Test
    fun `a finding priced in a currency since replaced is unpriced, never summed`() {
        val eur = finding(FindingKind.AT_RISK_BEFORE_RENEWAL, 700)
        val i = inputs(findings = listOf(eur), summary = summary(null).copy(currency = Currency.USD))
        assertThat(BriefingFactsBuilder.build(i).watch.atRiskBeforeRenewal).isEqualTo(BriefingAmount(1, null, 1, false))
    }

    @Test
    fun `a seat now counted as active is its own change, not a return`() {
        val counted = change().copy(becameDormant = emptyList(), returnedToActivity = listOf(seatB), nowCountedActive = listOf(seatA))
        val facts = BriefingFactsBuilder.build(inputs(change = counted))
        assertThat(facts.changes.nowCountedActive).isEqualTo(1)
        assertThat(facts.changes.returnedToActivity).isEqualTo(1)
        assertThat(facts.changes.empty).isFalse()
    }

    @Test
    fun `the never-used line counts the seats nobody ever signed in to`() {
        val signedNever = finding(FindingKind.NEVER_USED_LICENCE, details = mapOf("neverSignedIn" to true))
        val other = finding(FindingKind.NEVER_USED_LICENCE)
        val facts = BriefingFactsBuilder.build(inputs(findings = listOf(signedNever, other)))
        assertThat(facts.watch.neverUsedInGrace).isEqualTo(2)
        assertThat(facts.watch.neverUsedNeverSignedIn).isEqualTo(1)
    }

    // ---- Scheduled actions spec §5.6 ----

    private val sendAt = Instant.parse("2026-10-28T06:00:00Z")

    private fun scheduledRow(dueIn: Duration, hold: HoldReason? = null, kind: ProposalKind = ProposalKind.RELEASE_LICENCE): Proposal {
        val due = sendAt.plus(dueIn)
        val zone = ZoneId.of("UTC")
        val s = Schedule(due.atZone(zone).toLocalDate(), zone, due, due.plus(Duration.ofHours(72)), PlanType.FLEXIBLE, null, t0)
        return proposal(kind, 1380).copy(state = ProposalState.APPROVED, decidedAt = t0, schedule = s, holdReason = hold)
    }

    @Test
    fun `the scheduled facts count what is due within seven days of the send and every row held for the admin`() {
        val soon = scheduledRow(Duration.ofDays(2))
        val sooner = scheduledRow(Duration.ofHours(30))
        val later = scheduledRow(Duration.ofDays(8))
        val missed = scheduledRow(Duration.ofDays(-4), HoldReason.SCHEDULE_MISSED)
        val changed = scheduledRow(Duration.ofDays(20), HoldReason.PLAN_CHANGED)
        val unpaid = scheduledRow(Duration.ofDays(1), HoldReason.NOT_PAID)
        val s = BriefingFactsBuilder.scheduled(listOf(soon, later, missed, changed, sooner, unpaid), sendAt, mapOf("std" to "Business Standard"))
        assertThat(s.dueThisWeek).describedAs("not a held one, not one 8 days out").isEqualTo(2)
        assertThat(s.firstDue).isEqualTo(sooner.schedule!!.scheduledFor)
        assertThat(Triple(s.missed, s.planChanged, s.notPaid)).isEqualTo(Triple(1, 1, 1))
        assertThat(s.rows.map { it.id }).describedAs("held first, then the soonest").containsExactly(missed.id, unpaid.id, changed.id, sooner.id, soon.id)
        assertThat(s.rows.first().skuName).isEqualTo("Business Standard")
        assertThat(s.rows.map { it.held }).describedAs("each named row says whether it waits for the admin").containsExactly(true, true, true, false, false)
        assertThat(s.rows.map { it.kind }.toSet()).containsExactly(ProposalKind.RELEASE_LICENCE)
        assertThat(s.allReleases).isTrue()
        val suspension = scheduledRow(Duration.ofDays(3), kind = ProposalKind.SUSPEND_USER)
        val mixed = BriefingFactsBuilder.scheduled(listOf(soon, suspension), sendAt, emptyMap())
        assertThat(mixed.allReleases).isFalse()
        assertThat(mixed.rows.single { it.id == suspension.id }.kind).describedAs("the row carries its kind").isEqualTo(ProposalKind.SUSPEND_USER)
        assertThat(BriefingFactsBuilder.scheduled(listOf(later), sendAt, emptyMap()).empty).describedAs("nothing this week, nothing held").isTrue()
        assertThat(BriefingFactsBuilder.scheduled(listOf(proposal(ProposalKind.RELEASE_LICENCE, 1380)), sendAt, emptyMap()).empty).describedAs("an open proposal is not a schedule").isTrue()
    }

    @Test
    fun `a week whose only news is a schedule is not quiet, and the sample never has one`() {
        val old = proposal(ProposalKind.RELEASE_LICENCE, 1380, createdAt = prev.minusSeconds(3600))
        val due = scheduledRow(Duration.ofDays(2))
        val f = BriefingFactsBuilder.build(quietInputs(proposals = listOf(old)).copy(now = sendAt, scheduled = listOf(due)))
        assertThat(f.quiet).isFalse()
        assertThat(f.scheduled.dueThisWeek).isEqualTo(1)
        assertThat(f.parts()).contains(BriefingPart.SCHEDULED)
        assertThat(BriefingFactsBuilder.build(quietInputs(proposals = listOf(old)).copy(now = sendAt)).quiet).describedAs("parity: without it, quiet").isTrue()
        assertThat(BriefingFactsBuilder.build(quietInputs().copy(now = sendAt, scheduled = listOf(due), sample = true)).scheduled).isEqualTo(BriefingScheduled.NONE)
    }
}
