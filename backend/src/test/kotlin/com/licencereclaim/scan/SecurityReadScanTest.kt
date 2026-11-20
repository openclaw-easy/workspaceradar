package com.licencereclaim.scan

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.PostgresTestBase
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.OrgUnitListing
import com.licencereclaim.google.PolicyListing
import com.licencereclaim.google.RoleListing
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SecurityReadRepository
import com.licencereclaim.persistence.SecurityReadStatus
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.TestPropertySource
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Batch 1 review: a grant made while a scan runs, a stage that throws, and the mail-app evidence query, through the real
 * stages. The same context as [SecurityReadStageTest]: the preview list turns the reads on for `C-sec-preview` only.
 */
@AutoConfigureMockMvc
@TestPropertySource(
    properties = [
        "agent.enabled=true", "agent.actions-enabled=true", "agent.suspensions-enabled=true", "agent.from=radar@app.test",
        "agent.app-base-url=https://app.test", "agent.link-key=${com.licencereclaim.agent.AGENT_TEST_KEY}", "agent.name=Radar",
        "licencereclaim.security-reads.preview-customer-ids=C-sec-preview, C-sec-other-preview",
    ],
)
@org.springframework.context.annotation.Import(com.licencereclaim.agent.RecordingMailConfig::class)
class SecurityReadScanTest : PostgresTestBase() {
    @Autowired lateinit var tenants: TenantRepository
    @Autowired lateinit var jobs: ScanJobRepository
    @Autowired lateinit var results: ScanResultRepository
    @Autowired lateinit var evidence: EvidenceRepository
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var repo: SecurityReadRepository
    @Autowired lateinit var jdbc: JdbcClient
    @Autowired lateinit var rosterStage: RosterStage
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
    @Autowired lateinit var springOrchestrator: ScanOrchestrator
    @Autowired lateinit var forwarding: com.licencereclaim.persistence.ForwardingRepository
    @Autowired lateinit var agentProps: com.licencereclaim.agent.AgentProperties

    private val followUps = CopyOnWriteArrayList<UUID>()

    private fun orchestrator(stage: SecurityReadStage = securityReadStage) = ScanOrchestrator(
        tenants, jobs, results, evidence, objectMapper, rosterStage, dormancyStage,
        org.springframework.core.task.SyncTaskExecutor(), org.springframework.core.task.SyncTaskExecutor(),
        failures, aiSeatStage, hygieneStage, forwardingStage, editionStage, leaverStage, addOnStage, adminLogStage, adminAccountStage, mailDnsStage, customerReportStage, recompute, stage,
        Duration.ofSeconds(60), followUps = GrantScanStarter { followUps += it; null },
    )

    @Test
    fun `Spring hands the orchestrator the real grant scan starter, lazily (review fix 8)`() {
        val field = ScanOrchestrator::class.java.getDeclaredField("followUps").apply { isAccessible = true }
        val starter = field.get(springOrchestrator)
        assertThat(starter).isNotSameAs(GrantScanStarter.NONE)
        assertThat(starter.toString()).describedAs("the lazy proxy's target").contains("ScanStarter")
    }

    @Test
    fun `with the gate off the security stage is never entered, so no scope is read and no heartbeat spent (review fix 8)`() {
        seedPrices()
        val creds = org.mockito.Mockito.mock(CredentialRepository::class.java)
        val off = SecurityReadStage(repo, com.licencereclaim.config.FeatureGates(agentProps, securityReadsEnabled = false), creds, forwarding)
        val t = tenant(OAuthScopes.SENSITIVE + OAuthScopes.SECURITY_READ)
        val fixture = FixtureDomain.clientWithSecurityReads()
        val counted = OldToken(fixture) {}
        val job = orchestrator(off).runNow(t, FixtureDomain.THRESHOLD_DAYS, counted, FixtureDomain.TODAY)
        assertThat(job.status).isIn(ScanStatus.COMPLETE, ScanStatus.PARTIAL)
        org.mockito.Mockito.verifyNoInteractions(creds)
        assertThat(counted.securityCalls.get()).isZero()
        assertThat(repo.forScan(t, job.id)).isNull()
        assertThat(followUps).isEmpty()
    }

    private fun tenant(scopes: List<String>): UUID {
        val t = tenants.create("C-sec-preview", "${UUID.randomUUID()}.test")
        credentials.save(t.id, "admin@sec.test", "refresh", scopes)
        return t.id
    }

    /** What a token minted before the grant gets from Google: a 403 on each read; counted, so a request shows. */
    private class OldToken(private val delegate: GoogleWorkspaceClient, private val onRoster: () -> Unit) : GoogleWorkspaceClient by delegate {
        val securityCalls = AtomicInteger()
        override fun listUsers(): List<GoogleUser> = delegate.listUsers().also { onRoster() }
        override fun getOrgUnits(): OrgUnitListing = OrgUnitListing.unavailable("PERMISSION_DENIED").also { securityCalls.incrementAndGet() }
        override fun getPolicies(types: List<String>, budget: Duration): PolicyListing = PolicyListing.unavailable(types, "PERMISSION_DENIED").also { securityCalls.incrementAndGet() }
        override fun getRoles(): RoleListing = RoleListing.unavailable("PERMISSION_DENIED").also { securityCalls.incrementAndGet() }
    }

    @Test
    fun `a grant made while a scan runs is not read by it, never ends in a refusal, and one more scan is asked for (Batch 1 review 1)`() {
        seedPrices()
        val t = tenant(OAuthScopes.SENSITIVE)
        val client = OldToken(FixtureDomain.clientWithSecurityReads()) { credentials.addScopes(t, OAuthScopes.SECURITY_READ) }
        val job = orchestrator().runNow(t, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        assertThat(job.status).isIn(ScanStatus.COMPLETE, ScanStatus.PARTIAL)
        assertThat(client.securityCalls.get()).describedAs("no request on scopes granted after the scan began").isZero()
        val scan = repo.forScan(t, job.id)!!.scan
        assertThat(listOf(scan.orgUnits, scan.settings, scan.roles)).containsOnly(SecurityReadStatus.NOT_GRANTED)
        assertThat(followUps).containsExactly(t)

        // The next scan holds them from its start, and asks for no further one.
        followUps.clear()
        val next = orchestrator().runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.clientWithSecurityReads(), FixtureDomain.TODAY)
        assertThat(repo.forScan(t, next.id)!!.scan.orgUnits).isEqualTo(SecurityReadStatus.READ)
        assertThat(followUps).isEmpty()
    }

    @Test
    fun `a security stage that throws fails nothing, and its reads are recorded unknown (Batch 1 review 5)`() {
        seedPrices()
        val t = tenant(OAuthScopes.SENSITIVE + OAuthScopes.SECURITY_READ)
        val fixture = FixtureDomain.clientWithSecurityReads()
        val throwing = object : GoogleWorkspaceClient by fixture {
            override fun getOrgUnits(): OrgUnitListing = throw IllegalStateException("simulated bug in the security reads")
        }
        val job = orchestrator().runNow(t, FixtureDomain.THRESHOLD_DAYS, throwing, FixtureDomain.TODAY)
        assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(results.verdicts(t, job.id)).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
        val scan = repo.forScan(t, job.id)!!.scan
        assertThat(listOf(scan.orgUnits, scan.settings, scan.roles)).containsOnly(SecurityReadStatus.FAILED)
        assertThat(followUps).isEmpty()
    }

    @Test
    fun `mail-app use counts only the IMAP and POP rows inside the usage window, and only when the keys were read (Batch 1 review 5)`() {
        seedPrices()
        val t = tenant(OAuthScopes.SENSITIVE)
        val job = orchestrator().runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val stored = jobs.find(t, job.id)!!
        val seats = jdbc.sql("select seat_id from dormancy_verdict where tenant_id = ? and scan_job_id = ? order by seat_id limit 3").params(t, job.id)
            .query(UUID::class.java).list()
        val windowStart = stored.usageSnapshotDate!!.minusDays(stored.thresholdDays.toLong()).atStartOfDay(ZoneOffset.UTC).toInstant()
        fun activity(seat: UUID, key: String, at: Instant) = jdbc.sql(
            "insert into seat_activity (id, tenant_id, scan_job_id, seat_id, signal_key, report_date, last_active_at) values (?, ?, ?, ?, ?, ?, ?)",
        ).params(UUID.randomUUID(), t, job.id, seat, key, stored.usageSnapshotDate, Timestamp.from(at)).update()
        activity(seats[0], SecurityReadRepository.IMAP_KEY, windowStart.plusSeconds(3600))
        activity(seats[1], SecurityReadRepository.POP_KEY, windowStart)
        activity(seats[2], SecurityReadRepository.IMAP_KEY, windowStart.minusSeconds(1))
        activity(seats[2], "gmail:timestamp_last_webmail", windowStart.plusSeconds(3600))

        jdbc.sql("update scan_job set optional_signals_dropped = false where id = ?").param(job.id).update()
        assertThat(repo.mailAppUse(t, job.id, stored.usageSnapshotDate!!)).isEqualTo(mapOf("imap" to setOf(seats[0]), "pop" to setOf(seats[1])))
        jdbc.sql("update scan_job set optional_signals_dropped = true where id = ?").param(job.id).update()
        assertThat(repo.mailAppUse(t, job.id, stored.usageSnapshotDate!!)).describedAs("keys not read: nothing proves use").isEmpty()
        assertThat(repo.mailAppUse(UUID.randomUUID(), job.id, stored.usageSnapshotDate!!)).describedAs("another tenant's scan").isEmpty()
    }

    @Test
    fun `IMAP use in this scan's usage report reaches its own mail-apps verdict, before the scan is finished (final review 1)`() {
        seedPrices()
        val t = tenant(OAuthScopes.SENSITIVE + OAuthScopes.SECURITY_READ)
        val fixture = FixtureDomain.clientWithSecurityReads()
        val imapUser = fixture.listUsers().first { !it.suspended }.id
        val usedAt = FixtureDomain.SNAPSHOT_DATE.minusDays(2).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli().toString()
        val withImap = object : GoogleWorkspaceClient by fixture {
            override fun getUserUsageReport(date: java.time.LocalDate, parameters: List<String>) = fixture.getUserUsageReport(date, parameters).let { r ->
                r.copy(rows = r.rows.map { if (it.userId == imapUser) it.copy(parameters = it.parameters + (SecurityReadRepository.IMAP_KEY to usedAt)) else it })
            }
        }
        val job = orchestrator().runNow(t, FixtureDomain.THRESHOLD_DAYS, withImap, FixtureDomain.TODAY)
        assertThat(job.status).isIn(ScanStatus.COMPLETE, ScanStatus.PARTIAL)
        assertThat(jobs.find(t, job.id)!!.optionalSignalsDropped).describedAs("the scan read the mail-app keys").isFalse()
        val root = repo.forScan(t, job.id)!!.verdicts.single { it.check == com.licencereclaim.google.SettingCheckId.MAIL_APPS && it.orgUnitId == "root" }
        assertThat(root.facts["imap"]).isEqualTo("ON")
        assertThat(root.facts["imap_source"]).describedAs("no IMAP policy is set: the use is the evidence").isEqualTo("EVIDENCE")
    }

    private fun seedPrices() {
        FixtureDomain.listPrices.forEach { price ->
            jdbc.sql(
                """insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from, plan)
                   values (?, ?, ?, ?, ?, 'ANNUAL') on conflict (sku_id, currency, effective_from, source) do nothing""",
            ).params(price.skuId, price.monthlyPrice.currency.name, price.monthlyPrice.minorUnits, price.source, price.effectiveFrom).update()
        }
    }
}
