package com.licencereclaim.agent

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.money.Currency
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class ProposalRulesTest {
    private val tenant = UUID.randomUUID()
    private val seat = UUID.randomUUID()
    private val t0 = Instant.parse("2026-10-01T00:00:00Z")

    private fun finding(kind: FindingKind, seatId: UUID? = seat, minor: Long? = 1380, confidence: Confidence = Confidence.HIGH, state: AdminState = AdminState.OPEN, details: Map<String, Any?> = mapOf("daysInactive" to 120, "skuIds" to listOf("1010020027"))) =
        Finding(UUID.randomUUID(), tenant, kind, if (seatId == null) SubjectType.DOMAIN else SubjectType.SEAT, seatId, null, FindingKey.of(kind, seatId, null),
            minor, minor?.let { Currency.EUR }, minor?.let { PriceProvenance.LIST_PRICE_ESTIMATE }, confidence, details, t0, t0, UUID.randomUUID(), UUID.randomUUID(), null, null, state, null, null)

    private fun ctx(findings: List<Finding>, plan: PlanType = PlanType.FLEXIBLE, renewal: LocalDate? = null, adminSeats: Set<UUID> = emptySet(), ignoredSeats: Set<UUID> = emptySet(), openKeys: Set<String> = emptySet(), declined: Set<String> = emptySet(), suspendedSeats: Set<UUID> = emptySet(), skuNames: Map<String, String> = mapOf("1010020027" to "Business Standard"), activeSeats: Set<UUID> = emptySet(), firstScan: Boolean = false, thisScanJobId: UUID = UUID.randomUUID(), connectedAdminSeat: UUID? = null) =
        ProposalContext(findings, plan, renewal, adminSeats, connectedAdminSeat, ignoredSeats, setOf(), openKeys, declined, suspendedSeats, activeSeats, skuNames, firstScan, thisScanJobId, LocalDate.of(2026, 10, 28))

    @Test
    fun `a high-confidence priced dormant seat gets a release and a suspend proposal`() {
        val out = ProposalRules.propose(ctx(listOf(finding(FindingKind.DORMANT_SEAT))))
        assertThat(out.map { it.kind }).containsExactlyInAnyOrder(ProposalKind.RELEASE_LICENCE, ProposalKind.SUSPEND_USER)
        val release = out.single { it.kind == ProposalKind.RELEASE_LICENCE }
        assertThat(release.skuId).isEqualTo("1010020027")
        assertThat(release.monthlyMinor).isEqualTo(1380L)
        assertThat(release.realisable).isEqualTo(Realisable.NOW)
        assertThat(release.explanation).contains("120 days").contains("Business Standard").contains("13.80 EUR")
    }

    @Test
    fun `no proposal from a degraded finding`() {
        assertThat(ProposalRules.propose(ctx(listOf(finding(FindingKind.DORMANT_SEAT, confidence = Confidence.DEGRADED))))).isEmpty()
    }

    @Test
    fun `an unpriced seat is never proposed for release but may be suspended`() {
        val out = ProposalRules.propose(ctx(listOf(finding(FindingKind.DORMANT_SEAT, minor = null))))
        assertThat(out.map { it.kind }).containsExactly(ProposalKind.SUSPEND_USER)
    }

    @Test
    fun `admins, the connected admin, ignored and snoozed seats, and seats with an open or recently declined proposal are skipped`() {
        val f = finding(FindingKind.DORMANT_SEAT)
        assertThat(ProposalRules.propose(ctx(listOf(f), adminSeats = setOf(seat)))).isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(f), connectedAdminSeat = seat))).isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(f), ignoredSeats = setOf(seat)))).isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(finding(FindingKind.DORMANT_SEAT, state = AdminState.SNOOZED))))).isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(finding(FindingKind.DORMANT_SEAT, state = AdminState.IGNORED))))).isEmpty()
        val releaseKey = ProposalKey.of(ProposalKind.RELEASE_LICENCE, seat, "1010020027")
        assertThat(ProposalRules.propose(ctx(listOf(f), openKeys = setOf(releaseKey))).map { it.kind }).containsExactly(ProposalKind.SUSPEND_USER)
        assertThat(ProposalRules.propose(ctx(listOf(f), declined = setOf(releaseKey))).map { it.kind }).containsExactly(ProposalKind.SUSPEND_USER)
    }

    @Test
    fun `a suspended-still-licensed seat gets only a release`() {
        val out = ProposalRules.propose(ctx(listOf(finding(FindingKind.SUSPENDED_STILL_LICENSED)), suspendedSeats = setOf(seat)))
        assertThat(out.map { it.kind }).containsExactly(ProposalKind.RELEASE_LICENCE)
        assertThat(out.single().explanation).contains("suspended")
    }

    @Test
    fun `the plan decides the realisable tag and the wording`() {
        val f = finding(FindingKind.DORMANT_SEAT)
        val annual = ProposalRules.propose(ctx(listOf(f), PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 3, 1))).single { it.kind == ProposalKind.RELEASE_LICENCE }
        assertThat(annual.realisable).isEqualTo(Realisable.AT_RENEWAL)
        assertThat(annual.explanation).contains("1 March 2027").doesNotContain("this month")
        val unknown = ProposalRules.propose(ctx(listOf(f), PlanType.UNKNOWN)).single { it.kind == ProposalKind.RELEASE_LICENCE }
        assertThat(unknown.realisable).isEqualTo(Realisable.UNKNOWN_PLAN)
        assertThat(unknown.explanation).contains("Flexible")
    }

    @Test
    fun `one release per licence on a multi-licence seat`() {
        val f = finding(FindingKind.DORMANT_SEAT, details = mapOf("daysInactive" to 100, "skuIds" to listOf("1010020027", "1010020020")))
        val out = ProposalRules.propose(ctx(listOf(f), skuNames = mapOf("1010020027" to "Business Standard", "1010020020" to "Business Plus")))
        assertThat(out.filter { it.kind == ProposalKind.RELEASE_LICENCE }.map { it.skuId }).containsExactlyInAnyOrder("1010020027", "1010020020")
        // The seat's figure is not known per licence here: each release carries no figure rather than the seat's whole sum.
        assertThat(out.filter { it.kind == ProposalKind.RELEASE_LICENCE }.map { it.monthlyMinor }).containsOnlyNulls()
    }

    @Test
    fun `REVIEW proposals for 2SV, new admin roles, outside forwarding and departed users`() {
        val job = UUID.randomUUID()
        val adminNew = finding(FindingKind.ADMIN_ROLE, minor = null, details = emptyMap()).copy(firstScanJobId = job)
        val adminOld = finding(FindingKind.ADMIN_ROLE, seatId = UUID.randomUUID(), minor = null, details = emptyMap())
        val no2sv = finding(FindingKind.NO_2SV, seatId = UUID.randomUUID(), minor = null, details = mapOf("enforced" to false))
        val fwd = finding(FindingKind.MAIL_FORWARDED_OUTSIDE, seatId = UUID.randomUUID(), minor = null, details = mapOf("destinationDomain" to "gmail.com"))
        val gone = finding(FindingKind.USER_GONE, seatId = UUID.randomUUID(), minor = null, details = emptyMap())
        val out = ProposalRules.propose(ctx(listOf(adminNew, adminOld, no2sv, fwd, gone), thisScanJobId = job))
        assertThat(out).allMatch { it.kind == ProposalKind.REVIEW }
        assertThat(out.map { it.subjectId }).contains(adminNew.subjectId, fwd.subjectId, gone.subjectId).doesNotContain(adminOld.subjectId)
        val twoSv = out.single { it.subjectType == SubjectType.DOMAIN }
        assertThat(twoSv.reviewUrl).isEqualTo("https://admin.google.com/ac/security/2sv")
        assertThat(twoSv.explanation).contains("1 account")
        assertThat(out.single { it.subjectId == fwd.subjectId }.explanation).contains("gmail.com")
    }

    @Test
    fun `no ADMIN_ROLE review on a tenant's first scan`() {
        val job = UUID.randomUUID()
        val adminNew = finding(FindingKind.ADMIN_ROLE, minor = null, details = emptyMap()).copy(firstScanJobId = job)
        assertThat(ProposalRules.propose(ctx(listOf(adminNew), thisScanJobId = job, firstScan = true))).isEmpty()
    }
}
