package com.licencereclaim.agent

import com.licencereclaim.api.ApiTestBase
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
import org.springframework.test.context.TestPropertySource

@TestPropertySource(properties = ["agent.enabled=true", "agent.from=radar@test.example", "agent.app-base-url=https://app.test", "agent.link-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", "agent.name=Radar"])
class AgentScanHookTest : ApiTestBase() {
    @Autowired lateinit var findings: FindingRepository
    @Autowired lateinit var proposals: ProposalRepository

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
