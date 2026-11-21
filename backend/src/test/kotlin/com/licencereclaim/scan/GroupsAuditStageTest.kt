package com.licencereclaim.scan

import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.GroupMember
import com.licencereclaim.google.GroupPartRead
import com.licencereclaim.google.GroupRead
import com.licencereclaim.google.GroupSettingsValues
import com.licencereclaim.google.GroupsListing
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.GroupsAuditRepository
import com.licencereclaim.persistence.GroupsReadStatus
import com.licencereclaim.persistence.ScanStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.task.SyncTaskExecutor
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Groups audit spec §6, ruling 950: the stage's gate and scopes, what it stores, its isolation from the scan, and the flag off. */
class GroupsAuditStageTest : ApiTestBase() {
    @Autowired lateinit var repo: GroupsAuditRepository
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var agentProps: AgentProperties
    @Autowired lateinit var evidence: EvidenceRepository
    @Autowired lateinit var dormancyStage: DormancyStage
    @Autowired lateinit var failures: ScanFailureWriter
    @Autowired lateinit var aiSeatStage: AiSeatStage
    @Autowired lateinit var hygieneStage: HygieneStage
    @Autowired lateinit var forwardingStage: ForwardingStage
    @Autowired lateinit var editionStage: EditionStage
    @Autowired lateinit var leaverStage: LeaverStage
    @Autowired lateinit var addOnStage: AddOnStage
    @Autowired lateinit var adminLogStage: AdminLogStage
    @Autowired lateinit var adminAccountStage: AdminAccountStage
    @Autowired lateinit var mailDnsStage: MailDnsStage
    @Autowired lateinit var customerReportStage: CustomerReportStage
    @Autowired lateinit var recompute: SavingsRecomputeService
    @Autowired lateinit var securityReadStage: SecurityReadStage

    private fun stage(on: Boolean = true, preview: String = "") =
        GroupsAuditStage(repo, FeatureGates(agentProps, groupsAuditEnabled = on, groupsAuditPreviewCustomerIds = preview), credentials)

    /** FixtureDomain with groups: one open to the internet with an outside member, owned by a suspended seat. */
    private class GroupsClient(
        private val listing: GroupsListing? = null,
        private val throws: Boolean = false,
        private val onCall: () -> Unit = {},
    ) : GoogleWorkspaceClient by FixtureDomain.client {
        val calls = AtomicInteger()
        val settingsAsked = CopyOnWriteArrayList<Boolean>()
        override fun getGroupsAudit(budget: Duration, readSettings: Boolean): GroupsListing {
            calls.incrementAndGet(); settingsAsked += readSettings; onCall()
            if (throws) error("boom")
            return listing ?: GroupsListing(
                1, true, null,
                listOf(
                    GroupRead(
                        "g1", "open@fixture.example", "Open", 3,
                        GroupSettingsValues("ANYONE_CAN_JOIN", "ALL_MEMBERS_CAN_VIEW", "ALL_MEMBERS_CAN_VIEW", "ALL_MEMBERS_CAN_POST", true), null,
                        listOf(
                            GroupMember("bs-suspended-0", "fixture.example", "OWNER", "USER"), GroupMember("x1", "partner.test", "MEMBER", "USER"),
                            GroupMember("bs-active-0", "fixture.example", "MEMBER", "USER"),
                        ),
                        GroupPartRead.READ,
                    ),
                ),
                readSettings,
            )
        }
    }

    private fun tenant(id: String, scopes: List<String> = OAuthScopes.SENSITIVE + OAuthScopes.GROUPS_READ): UUID {
        val t = tenants.create(id, "${UUID.randomUUID()}.test")
        credentials.save(t.id, "admin@groups.test", "refresh", scopes)
        return t.id
    }

    private fun roster() = Roster(FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments())

    @Test
    fun `with every scope it stores the scan row and one row per group, leavers as seats and outside members as domains`() {
        val t = tenant("C-ga-read")
        val job = jobs.create(t, 90)
        val client = GroupsClient()
        stage().run(tenants.find(t)!!, job, client, roster())
        assertThat(client.settingsAsked).containsExactly(true)
        val scan = repo.scan(t, job.id)!!
        assertThat(listOf(scan.listStatus, scan.settingsStatus, scan.membersStatus)).containsOnly(GroupsReadStatus.READ)
        val row = repo.groups(t, job.id).single()
        assertThat(row.email).isEqualTo("open@fixture.example")
        assertThat(row.whoCanJoin).isEqualTo("ANYONE_CAN_JOIN")
        assertThat(row.outsideMembers).isOne()
        assertThat(row.outsideDomains).containsExactly("partner.test")
        assertThat(row.leaverSeatIds).containsExactly(ReclamationCalculator.seatIdFor(t, "bs-suspended-0"))
        assertThat(row.leaverOwners).isOne()
    }

    @Test
    fun `a group an open finding names that the complete list no longer has is recorded as absent, and only from a complete list (ruling 994)`() {
        val t = tenant("C-ga-absent")
        val finding = com.licencereclaim.agent.Finding(
            UUID.randomUUID(), t, com.licencereclaim.agent.FindingKind.GROUP_OPEN_TO_INTERNET, com.licencereclaim.agent.SubjectType.DOMAIN, null, null, "k",
            null, null, null, com.licencereclaim.dormancy.Confidence.HIGH, mapOf("allGroups" to listOf("open@fixture.example", "gone@fixture.example")),
            java.time.Instant.EPOCH, java.time.Instant.EPOCH, UUID.randomUUID(), UUID.randomUUID(), null, null, com.licencereclaim.agent.AdminState.OPEN, null, null,
        )
        val findings = org.mockito.Mockito.mock(com.licencereclaim.persistence.FindingRepository::class.java)
        org.mockito.Mockito.`when`(findings.openOfKind(t, com.licencereclaim.agent.FindingKind.GROUP_OPEN_TO_INTERNET)).thenReturn(listOf(finding))
        val withFindings = GroupsAuditStage(repo, FeatureGates(agentProps, groupsAuditEnabled = true), credentials, findings = findings)
        val job = jobs.create(t, 90)
        val complete = GroupsClient().getGroupsAudit(Duration.ZERO, true).copy(listedEmails = setOf("open@fixture.example"))
        withFindings.run(tenants.find(t)!!, job, GroupsClient(listing = complete), roster())
        assertThat(repo.scan(t, job.id)!!.absentGroups).containsExactly("gone@fixture.example")

        val job2 = jobs.create(t, 90)
        withFindings.run(tenants.find(t)!!, job2, GroupsClient(listing = complete.copy(listComplete = false)), roster())
        assertThat(repo.scan(t, job2.id)!!.absentGroups).describedAs("a cut list says nothing is gone").isEmpty()
    }

    @Test
    fun `without the group scope nothing is asked, and without the settings scope the settings are not`() {
        val none = tenant("C-ga-none", OAuthScopes.SENSITIVE)
        val job = jobs.create(none, 90)
        val client = GroupsClient()
        stage().run(tenants.find(none)!!, job, client, roster())
        assertThat(client.calls.get()).isZero()
        assertThat(repo.scan(none, job.id)!!.listStatus).isEqualTo(GroupsReadStatus.NOT_GRANTED)

        val half = tenant("C-ga-half", OAuthScopes.SENSITIVE + OAuthScopes.GROUPS_DIRECTORY_READ)
        val job2 = jobs.create(half, 90)
        val c2 = GroupsClient()
        stage().run(tenants.find(half)!!, job2, c2, roster())
        assertThat(c2.settingsAsked).containsExactly(false)
        assertThat(repo.scan(half, job2.id)!!.settingsStatus).isEqualTo(GroupsReadStatus.NOT_GRANTED)
    }

    @Test
    fun `the gate off asks nothing and stores nothing, and the preview list turns it on for its customer only`() {
        val t = tenant("C-ga-off")
        val job = jobs.create(t, 90)
        val client = GroupsClient()
        stage(on = false).run(tenants.find(t)!!, job, client, roster())
        stage(on = false).recordUnavailable(tenants.find(t)!!, job, null)
        assertThat(client.calls.get()).isZero()
        assertThat(repo.scan(t, job.id)).isNull()
        assertThat(stage(on = false, preview = " C-ga-off , other").enabled(tenants.find(t)!!)).isTrue()
        assertThat(stage(on = false, preview = "other").scopesAtStart(tenants.find(t)!!)).isNull()
    }

    private fun orchestrator(stage: GroupsAuditStage?, followUps: MutableList<UUID> = mutableListOf()) = ScanOrchestrator(
        tenants, jobs, results, evidence, objectMapper, rosterStage, dormancyStage, SyncTaskExecutor(), SyncTaskExecutor(),
        failures, aiSeatStage, hygieneStage, forwardingStage, editionStage, leaverStage, addOnStage, adminLogStage, adminAccountStage,
        mailDnsStage, customerReportStage, recompute, securityReadStage, Duration.ofSeconds(60),
        followUps = GrantScanStarter { followUps += it; null }, groupsAudit = stage,
    )

    @Test
    fun `flag off, a scan is what it was, with no groups request, no row, the same figures (parity)`() {
        seedPrices()
        val off = tenant("C-ga-parity-off")
        val wired = GroupsClient()
        val jobOff = orchestrator(stage(on = false)).runNow(off, FixtureDomain.THRESHOLD_DAYS, wired, FixtureDomain.TODAY)
        val base = tenant("C-ga-parity-base")
        val jobBase = orchestrator(null).runNow(base, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        assertThat(wired.calls.get()).isZero()
        assertThat(repo.scan(off, jobOff.id)).isNull()
        assertThat(jobOff.status).isEqualTo(jobBase.status)
        // Fix wave M-7 (ruling 986): the same figures, verdicts and Google calls, keyed by the user rather than the tenant's seat id.
        fun userOf(t: UUID): Map<UUID, String> = FixtureDomain.client.listUsers().associate { ReclamationCalculator.seatIdFor(t, it.id) to it.id }
        fun lines(t: UUID, j: UUID) = userOf(t).let { u -> results.savingsLines(t, j).map { listOf(u[it.seatId], it.skuId, it.monthlyAmount, it.provenance) }.sortedBy { it.toString() } }
        fun verdicts(t: UUID, j: UUID) = userOf(t).let { u -> results.verdicts(t, j).map { listOf(u[it.seatId], it.state, it.daysInactive, it.confidence) }.sortedBy { it.toString() } }
        assertThat(lines(off, jobOff.id)).isNotEmpty().isEqualTo(lines(base, jobBase.id))
        assertThat(verdicts(off, jobOff.id)).isNotEmpty().isEqualTo(verdicts(base, jobBase.id))
        fun calls(t: UUID, j: UUID) = tenants.find(t)!!.primaryDomain.let { d -> evidence.all(t, j).map { it.endpoint.replace(d, "DOMAIN") }.sorted() }
        assertThat(calls(off, jobOff.id)).isEqualTo(calls(base, jobBase.id))
        assertThat(evidence.all(off, jobOff.id).map { it.endpoint }.filter { "groups" in it }).isEmpty()
    }

    @Test
    fun `a stage that throws never fails the scan, and every part is unknown`() {
        seedPrices()
        val t = tenant("C-ga-throws")
        val job = orchestrator(stage()).runNow(t, FixtureDomain.THRESHOLD_DAYS, GroupsClient(throws = true), FixtureDomain.TODAY)
        assertThat(job.status).isIn(ScanStatus.COMPLETE, ScanStatus.PARTIAL)
        val scan = repo.scan(t, job.id)!!
        assertThat(scan.listStatus).isEqualTo(GroupsReadStatus.FAILED)
        assertThat(scan.reason).isEqualTo(GroupsAuditStage.STAGE_ERROR)
    }

    @Test
    fun `a grant made while a scan runs is not used by it, and one more scan is asked for`() {
        seedPrices()
        val t = tenant("C-ga-midgrant", OAuthScopes.SENSITIVE)
        val asked = mutableListOf<UUID>()
        val client = object : GoogleWorkspaceClient by GroupsClient() {
            override fun listUsers() = FixtureDomain.client.listUsers().also { credentials.addScopes(t, OAuthScopes.GROUPS_READ) }
        }
        val job = orchestrator(stage(), asked).runNow(t, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        assertThat(repo.scan(t, job.id)!!.listStatus).isEqualTo(GroupsReadStatus.NOT_GRANTED)
        assertThat(asked).containsExactly(t)
    }
}
