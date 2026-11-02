package com.licencereclaim.agent

import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.pricing.PriceProvenance
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

class AgentScanHookTest : AgentTestBase() {
    @Autowired lateinit var findings: FindingRepository
    @Autowired lateinit var proposals: ProposalRepository
    @Autowired lateinit var composer: BriefingComposer

    private fun scan(tenantId: java.util.UUID, client: com.licencereclaim.google.GoogleWorkspaceClient) =
        orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)

    private fun openProposals(tenantId: java.util.UUID) = proposals.open(tenantId, java.time.Instant.now(), FixtureDomain.TODAY)

    private fun facts(tenantId: java.util.UUID, job: com.licencereclaim.persistence.ScanJob) =
        composer.factsFor(tenants.find(tenantId)!!, job, sample = false)!!

    @Test
    fun `with the hygiene report unreadable a dormant admin still gets no release or suspension, on the Directory's own flag`() {
        seedPrices()
        val tenant = tenants.create("C-hook-adminflag", "hook-adminflag.test")
        scan(tenant.id, FixtureDomain.clientWith(admins = setOf("bs-dormant-0"), hygieneReadable = false))
        val seat = seatIdByEmailPrefix(tenant.id, "bs-dormant-0@")
        assertThat(openProposals(tenant.id).filter { it.subjectId == seat && it.kind != ProposalKind.REVIEW }).isEmpty()
        assertThat(openProposals(tenant.id).any { it.kind == ProposalKind.RELEASE_LICENCE }).describedAs("others still get one").isTrue()
    }

    @Test
    fun `the fixture domain yields its 60 dormant seats as findings and priced releases as proposals`() {
        val (tenantId, _) = runFixtureScan("hook")
        val open = findings.open(tenantId)
        assertThat(open.count { it.kind == FindingKind.DORMANT_SEAT }).isEqualTo(FixtureDomain.EXPECTED_DORMANT_SEATS - 5)
        assertThat(open.count { it.kind == FindingKind.SUSPENDED_STILL_LICENSED }).isEqualTo(5)
        assertThat(open.filter { it.kind in FindingKind.IDLE_KINDS }.sumOf { it.monthlyMinor ?: 0 }).isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR)
        assertThat(open.filter { it.kind == FindingKind.DORMANT_SEAT && it.monthlyMinor == null }).hasSize(FixtureDomain.EXPECTED_UNPRICED_DORMANT_SEATS)
        assertThat(open.map { it.kind }).doesNotContain(FindingKind.NEW_USER, FindingKind.USER_GONE)
        val props = proposals.open(tenantId, java.time.Instant.now(), FixtureDomain.TODAY)
        assertThat(props.count { it.kind == ProposalKind.RELEASE_LICENCE }).isEqualTo(58)
        assertThat(props.count { it.kind == ProposalKind.SUSPEND_USER }).isEqualTo(55)
        assertThat(props.filter { it.kind == ProposalKind.RELEASE_LICENCE }.sumOf { it.monthlyMinor ?: 0 }).isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR)
    }

    @Test
    fun `a second scan resolves what is gone and reports the departed user`() {
        val (tenantId, _) = runFixtureScan("hook2")
        val seatId = seatIdByEmailPrefix(tenantId, "bs-dormant-0@")
        val before = findings.open(tenantId).single { it.subjectId == seatId && it.kind == FindingKind.DORMANT_SEAT }
        orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.clientWithout("bs-dormant-0"), FixtureDomain.TODAY)
        val after = findings.find(tenantId, before.id)!!
        assertThat(after.resolvedAt).isNotNull()
        val gone = findings.open(tenantId).single { it.kind == FindingKind.USER_GONE }
        assertThat(gone.subjectId).isEqualTo(seatId)
        assertThat(gone.monthlyMinor).isEqualTo(1380L)
        assertThat(proposals.open(tenantId, java.time.Instant.now(), FixtureDomain.TODAY).none { it.subjectId == seatId && it.kind == ProposalKind.RELEASE_LICENCE }).isTrue()
        val skipped = jdbc.sql("select count(*) from agent_proposal where tenant_id = ? and subject_id = ? and state = 'SKIPPED_CHANGED'").params(tenantId, seatId).query(Int::class.java).single()
        assertThat(skipped).isGreaterThan(0)
        val review = openProposals(tenantId).single { it.kind == ProposalKind.REVIEW && it.subjectId == seatId }

        // The next scan finds the user still gone: the USER_GONE finding resolves, its review stays to its expiry.
        orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.clientWithout("bs-dormant-0"), FixtureDomain.TODAY)
        assertThat(findings.find(tenantId, gone.id)!!.resolvedAt).isNotNull()
        assertThat(proposals.find(tenantId, review.id)!!.state).isEqualTo(ProposalState.PROPOSED)
    }

    @Test
    fun `a first scan claims no new admin role or forwarding, the next one claims only what it did not see before`() {
        seedPrices()
        val tenantId = tenants.create("C-hook-new", "hook-new.test").id
        val first = scan(tenantId, FixtureDomain.clientWith(admins = setOf("bs-active-0"), forwarding = mapOf("bs-active-1" to "gmail.com")))
        val admin0 = seatIdByEmailPrefix(tenantId, "bs-active-0@")
        val firstRole = findings.open(tenantId).single { it.kind == FindingKind.ADMIN_ROLE }
        assertThat(firstRole.subjectId).isEqualTo(admin0)
        assertThat(firstRole.details["newSinceLastScan"]).isEqualTo(false)
        assertThat(findings.open(tenantId).single { it.kind == FindingKind.MAIL_FORWARDED_OUTSIDE }.details["newSinceLastScan"]).isEqualTo(false)
        assertThat(openProposals(tenantId).filter { it.kind == ProposalKind.REVIEW && it.key.endsWith("|ADMIN_ROLE") }).isEmpty()
        assertThat(facts(tenantId, first).changes.newAdminRoles).isZero()
        assertThat(facts(tenantId, first).changes.newOutsideForwarding).isZero()

        val second = scan(tenantId, FixtureDomain.clientWith(
            admins = setOf("bs-active-0", "bs-active-2"),
            forwarding = mapOf("bs-active-1" to "gmail.com", "bs-active-3" to "outside.example"),
        ))
        val admin2 = seatIdByEmailPrefix(tenantId, "bs-active-2@")
        val reviews = openProposals(tenantId).filter { it.kind == ProposalKind.REVIEW && it.key.endsWith("|ADMIN_ROLE") }
        assertThat(reviews.map { it.subjectId }).containsExactly(admin2)
        assertThat(facts(tenantId, second).changes.newAdminRoles).isEqualTo(1)
        assertThat(facts(tenantId, second).changes.newOutsideForwarding).isEqualTo(1)
        assertThat(findings.open(tenantId).single { it.kind == FindingKind.ADMIN_ROLE && it.subjectId == admin0 }.details["newSinceLastScan"]).isEqualTo(false)

        // The admin checks it and marks it done. A scan that cannot read the hygiene report keeps the
        // finding open with its old flag: the role is not new, and the review is not raised again.
        assertThat(proposals.markDone(tenantId, reviews.single().id, java.time.Instant.now())).isTrue()
        val blind = scan(tenantId, FixtureDomain.clientWith(admins = setOf("bs-active-0", "bs-active-2"), hygieneReadable = false))
        val kept = findings.open(tenantId).single { it.kind == FindingKind.ADMIN_ROLE && it.subjectId == admin2 }
        assertThat(kept.details["newSinceLastScan"]).describedAs("kept open untouched").isEqualTo(true)
        assertThat(kept.lastScanJobId).isNotEqualTo(blind.id)
        assertThat(openProposals(tenantId).filter { it.kind == ProposalKind.REVIEW && it.key.endsWith("|ADMIN_ROLE") }).isEmpty()
        assertThat(facts(tenantId, blind).changes.newAdminRoles).isZero()
    }

    @Test
    fun `a scan that could not read the forwarding log keeps its findings and their reviews open`() {
        seedPrices()
        val tenantId = tenants.create("C-hook-blind", "hook-blind.test").id
        scan(tenantId, FixtureDomain.clientWith(forwarding = mapOf("bs-active-1" to "gmail.com")))
        val forwarded = findings.open(tenantId).single { it.kind == FindingKind.MAIL_FORWARDED_OUTSIDE }
        val review = openProposals(tenantId).single { it.kind == ProposalKind.REVIEW && it.key.endsWith("|MAIL_FORWARDED_OUTSIDE") }

        scan(tenantId, FixtureDomain.clientWith(forwardingReadable = false))
        assertThat(findings.find(tenantId, forwarded.id)!!.resolvedAt).describedAs("not seen is not gone").isNull()
        assertThat(proposals.find(tenantId, review.id)!!.state).isNotEqualTo(ProposalState.SKIPPED_CHANGED).isEqualTo(ProposalState.PROPOSED)

        // After a blind scan, the next readable one cannot call anything new: it had nothing to compare with.
        scan(tenantId, FixtureDomain.clientWith(forwarding = mapOf("bs-active-1" to "gmail.com", "bs-active-3" to "outside.example")))
        assertThat(findings.open(tenantId).filter { it.kind == FindingKind.MAIL_FORWARDED_OUTSIDE }.map { it.details["newSinceLastScan"] }).containsOnly(false)

        // And a readable log without the forwarding does resolve it.
        scan(tenantId, FixtureDomain.client)
        assertThat(findings.find(tenantId, forwarded.id)!!.resolvedAt).isNotNull()
    }

    @Test
    fun `a degraded verdict leaves the finding open`() {
        val (tenantId, firstJobId) = runFixtureScan("hook3")
        val openBefore = findings.open(tenantId).filter { it.kind == FindingKind.DORMANT_SEAT }.map { it.id }.toSet()
        val partial = FixtureDomain.clientWithPartialDates(FixtureDomain.sampleDates.toSet())
        val second = orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, partial, FixtureDomain.TODAY)
        assertThat(second.status).isIn(ScanStatus.COMPLETE, ScanStatus.PARTIAL)
        assertThat(results.verdicts(tenantId, second.id).count { it.confidence == Confidence.DEGRADED }).isGreaterThan(0)
        val after = findings.open(tenantId).filter { it.kind == FindingKind.DORMANT_SEAT }
        assertThat(after.map { it.id }.toSet()).isEqualTo(openBefore)
        assertThat(after.map { it.lastScanJobId }.toSet()).containsExactly(firstJobId)
    }

    @Test
    fun `seats that have no savings line are priced, never-used licences carry their list price`() {
        val (tenantId, firstJobId) = runFixtureScan("hook5")
        // The three ent-new seats are ACTIVE with no activity; once their licences are 30 days old they are never-used.
        jobs.backdateStartedAt(firstJobId, java.time.Instant.now().minus(java.time.Duration.ofDays(31)))
        orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val neverUsed = findings.open(tenantId).filter { it.kind == FindingKind.NEVER_USED_LICENCE }
        assertThat(neverUsed).hasSize(3)
        assertThat(neverUsed).allSatisfy {
            assertThat(it.monthlyMinor).isEqualTo(2530L)
            assertThat(it.provenance).isEqualTo(PriceProvenance.LIST_PRICE_ESTIMATE)
        }
    }

    @Test
    fun `a failed scan leaves findings untouched`() {
        val (tenantId, _) = runFixtureScan("hook4")
        val before = findings.open(tenantId).map { it.id to it.lastScanJobId }
        val empty = FakeGoogleWorkspaceClient(users = emptyList(), licences = emptyList(), usageByDate = emptyMap())
        runCatching { orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, empty, FixtureDomain.TODAY) }
        assertThat(findings.open(tenantId).map { it.id to it.lastScanJobId }).isEqualTo(before)
    }
}
