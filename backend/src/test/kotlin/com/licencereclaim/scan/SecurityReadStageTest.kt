package com.licencereclaim.scan

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.PolicyListing
import com.licencereclaim.google.PolicySettings
import com.licencereclaim.google.RoleListing
import com.licencereclaim.google.SettingCheckId
import com.licencereclaim.google.SettingPolicy
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ForwardingRepository
import com.licencereclaim.persistence.ForwardingRow
import com.licencereclaim.persistence.ForwardingScanRecord
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SecurityReadRepository
import com.licencereclaim.persistence.SecurityReadStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.security.AssigneeKind
import com.licencereclaim.security.Verdict
import com.licencereclaim.security.VerdictSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.TestPropertySource
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * Settings audit spec §1.2-§1.6, §2, ruling 512: the security stage reads only with its gate on and each scope held, stores
 * what it read, unread as unknown, and never moves a verdict, a price or a total. The same context as
 * [com.licencereclaim.api.SecurityReadGrantApiTest]: the preview list turns the reads on for `C-sec-preview` only.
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
class SecurityReadStageTest(
    @Autowired val repo: SecurityReadRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val seats: SeatRepository,
    @Autowired val credentials: CredentialRepository,
    @Autowired val forwarding: ForwardingRepository,
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val failures: ScanFailureWriter,
    @Autowired val agentProps: AgentProperties,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {
    private val now = Instant.parse("2026-11-20T08:00:00Z")
    private val allScopes = OAuthScopes.SENSITIVE + OAuthScopes.SECURITY_READ

    private fun stage(on: Boolean = true) = SecurityReadStage(
        repo, FeatureGates(agentProps, securityReadsEnabled = on), credentials, forwarding, Clock.fixed(now, ZoneOffset.UTC),
    )

    /** A tenant with the fixture's seats stored and a job in flight, as the stage finds them after the roster. */
    private fun staged(customerId: String, scopes: List<String> = allScopes): Triple<com.licencereclaim.persistence.Tenant, com.licencereclaim.persistence.ScanJob, Roster> {
        val tenant = tenants.create(customerId, "$customerId.test")
        credentials.save(tenant.id, "admin@$customerId.test", "refresh", scopes)
        val client = FixtureDomain.clientWithSecurityReads()
        val users = client.listUsers()
        seats.upsertAll(tenant.id, users)
        return Triple(tenant, jobs.create(tenant.id, 90), Roster(users, client.listLicenceAssignments()))
    }

    private fun count(table: String, jobId: UUID): Int =
        jdbc.sql("select count(*) from $table where scan_job_id = ?").param(jobId).query(Int::class.java).single()

    @Test
    fun `with the gate off nothing is asked of Google and nothing is stored, even with every scope held`() {
        val (tenant, job, roster) = staged("C-sec-off")
        val client = FixtureDomain.clientWithSecurityReads()
        stage(on = false).run(tenant, job, client, FixtureDomain.SNAPSHOT_DATE, roster)
        stage(on = false).recordUnavailable(tenant, job)
        assertThat(client.orgUnitReads + client.policyReads + client.roleReads).isZero()
        assertThat(repo.forScan(tenant.id, job.id)).isNull()
    }

    @Test
    fun `reads the tree, the settings and the roles, and stores verdicts only for the checks read`() {
        val (tenant, job, roster) = staged("C-sec-read")
        stage().run(tenant, job, FixtureDomain.clientWithSecurityReads(), FixtureDomain.SNAPSHOT_DATE, roster)

        val view = repo.forScan(tenant.id, job.id)!!
        assertThat(view.scan.orgUnits to view.scan.settings to view.scan.roles)
            .isEqualTo(SecurityReadStatus.READ to SecurityReadStatus.READ to SecurityReadStatus.READ)
        assertThat(view.scan.readTypes).containsExactlyInAnyOrderElementsOf(PolicySettings.TYPES)
        assertThat(view.scan.readAt).isEqualTo(now)
        assertThat(view.orgUnits.map { it.path }).containsExactly("/", "/Sales")
        assertThat(view.verdicts).hasSize(12)
        val forwardingRoot = view.verdicts.single { it.check == SettingCheckId.AUTO_FORWARDING && it.orgUnitId == "root" }
        assertThat(forwardingRoot.verdict to forwardingRoot.source).isEqualTo(Verdict.RISKY to VerdictSource.POLICY)
        assertThat(forwardingRoot.facts).containsEntry("allowed_forwarding_destination", "ANY_ADDRESS")
        val forwardingSales = view.verdicts.single { it.check == SettingCheckId.AUTO_FORWARDING && it.orgUnitId == "sales" }
        assertThat(forwardingSales.verdict).isEqualTo(Verdict.OK)
        assertThat(view.verdicts.single { it.check == SettingCheckId.TWO_SV && it.orgUnitId == "root" }.verdict).isEqualTo(Verdict.OK)

        assertThat(view.roles.map { it.assignmentId to it.assigneeKind })
            .containsExactlyInAnyOrder("a1" to AssigneeKind.SEAT, "a2" to AssigneeKind.GROUP, "a3" to AssigneeKind.UNMATCHED)
        val superAdmin = view.roles.single { it.assignmentId == "a1" }
        assertThat(superAdmin.roleName).isEqualTo("Super Admin")
        assertThat(superAdmin.seatId).isEqualTo(ReclamationCalculator.seatIdFor(tenant.id, roster.users.first().id))
        assertThat(view.roles.single { it.assignmentId == "a2" }.scopeOrgUnitId).isEqualTo("sales")
    }

    @Test
    fun `the per-type unread reasons are logged at INFO, by type and code only, for the first-run check (final review 5)`() {
        val (tenant, job, roster) = staged("C-sec-log", OAuthScopes.SENSITIVE + OAuthScopes.POLICIES_READ + OAuthScopes.ROLES_READ)
        val logger = org.slf4j.LoggerFactory.getLogger(SecurityReadStage::class.java) as ch.qos.logback.classic.Logger
        val appender = ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            stage().run(tenant, job, FixtureDomain.clientWithSecurityReads(), FixtureDomain.SNAPSHOT_DATE, roster)
        } finally {
            logger.detachAppender(appender)
        }
        val line = appender.list.single { it.formattedMessage.contains("unread") }
        assertThat(line.level).isEqualTo(ch.qos.logback.classic.Level.INFO)
        assertThat(line.formattedMessage).contains(job.id.toString(), tenant.id.toString(), "settings=FAILED", "orgUnits=NOT_GRANTED")
            .contains("${PolicySettings.TYPES.first()}=${SecurityReadStage.NO_ORG_UNITS}")
            .doesNotContain("@")
    }

    @Test
    fun `a scope not held is not granted and never asked for, and without the org units the policies are not spent`() {
        val (tenant, job, roster) = staged("C-sec-partial", OAuthScopes.SENSITIVE + OAuthScopes.POLICIES_READ + OAuthScopes.ROLES_READ)
        val client = FixtureDomain.clientWithSecurityReads()
        stage().run(tenant, job, client, FixtureDomain.SNAPSHOT_DATE, roster)
        val scan = repo.forScan(tenant.id, job.id)!!.scan
        assertThat(scan.orgUnits).isEqualTo(SecurityReadStatus.NOT_GRANTED)
        assertThat(scan.settings).describedAs("nothing could be placed: could not read, never fine").isEqualTo(SecurityReadStatus.FAILED)
        assertThat(scan.unreadTypes).containsExactlyInAnyOrderElementsOf(PolicySettings.TYPES)
        assertThat(scan.roles).isEqualTo(SecurityReadStatus.READ)
        assertThat(client.orgUnitReads to client.policyReads).isEqualTo(0 to 0)
        assertThat(client.roleReads).isEqualTo(1)
        assertThat(count("setting_verdict", job.id)).isZero()

        val (t2, j2, r2) = staged("C-sec-none", OAuthScopes.SENSITIVE)
        val c2 = FixtureDomain.clientWithSecurityReads()
        stage().run(t2, j2, c2, FixtureDomain.SNAPSHOT_DATE, r2)
        val none = repo.forScan(t2.id, j2.id)!!.scan
        assertThat(listOf(none.orgUnits, none.settings, none.roles)).containsOnly(SecurityReadStatus.NOT_GRANTED)
        assertThat(c2.orgUnitReads + c2.policyReads + c2.roleReads).isZero()
    }

    @Test
    fun `refusals are told apart from failures, and an unread check stores no verdict`() {
        val (tenant, job, roster) = staged("C-sec-refused")
        val refused = object : com.licencereclaim.google.GoogleWorkspaceClient by FixtureDomain.clientWithSecurityReads() {
            override fun getPolicies(types: List<String>, budget: Duration) = PolicyListing.unavailable(types, "PERMISSION_DENIED")
            override fun getRoles() = RoleListing.unavailable("PERMISSION_DENIED")
            override fun getOrgUnits() = FixtureDomain.SECURITY_ORG_UNITS
        }
        stage().run(tenant, job, refused, FixtureDomain.SNAPSHOT_DATE, roster)
        val scan = repo.forScan(tenant.id, job.id)!!.scan
        assertThat(scan.settings to scan.roles).isEqualTo(SecurityReadStatus.PERMISSION_DENIED to SecurityReadStatus.PERMISSION_DENIED)
        assertThat(count("setting_verdict", job.id)).isZero()

        val (t2, j2, r2) = staged("C-sec-half")
        val half = object : com.licencereclaim.google.GoogleWorkspaceClient by FixtureDomain.clientWithSecurityReads() {
            override fun getOrgUnits() = FixtureDomain.SECURITY_ORG_UNITS
            override fun getPolicies(types: List<String>, budget: Duration): PolicyListing {
                assertThat(budget).isEqualTo(Duration.ofSeconds(90))
                val read = types.filterNot { it == PolicySettings.POP }
                return PolicyListing(
                    FixtureDomain.SECURITY_POLICIES,
                    read.associateWith { com.licencereclaim.google.PolicyTypeRead.READ } + (PolicySettings.POP to com.licencereclaim.google.PolicyTypeRead.NOT_READABLE),
                    mapOf(PolicySettings.POP to "HTTP_400"),
                )
            }
            override fun getRoles() = RoleListing.unavailable("TRANSIENT_ERROR")
        }
        stage().run(t2, j2, half, FixtureDomain.SNAPSHOT_DATE, r2)
        val view = repo.forScan(t2.id, j2.id)!!
        assertThat(view.scan.settings).isEqualTo(SecurityReadStatus.PARTIAL)
        assertThat(view.scan.notReadableTypes).containsExactly(PolicySettings.POP)
        assertThat(view.scan.roles).isEqualTo(SecurityReadStatus.FAILED)
        assertThat(view.verdicts.map { it.check }.toSet()).describedAs("mail apps needs POP, which was not read")
            .doesNotContain(SettingCheckId.MAIL_APPS).contains(SettingCheckId.AUTO_FORWARDING)

        val (t3, j3, _) = staged("C-sec-broken")
        stage().recordUnavailable(t3, j3)
        val broken = repo.forScan(t3.id, j3.id)!!.scan
        assertThat(listOf(broken.orgUnits, broken.settings, broken.roles)).containsOnly(SecurityReadStatus.FAILED)
    }

    @Test
    fun `this scan's forwarding rows upgrade the unit the forwarder sits in`() {
        val (tenant, job, roster) = staged("C-sec-evidence")
        val limited = listOf(
            SettingPolicy("p", PolicySettings.AUTO_FORWARDING, "ADMIN", "root", null, null, java.math.BigDecimal.ONE,
                mapOf("enable_auto_forwarding" to true, "allowed_forwarding_destination" to "INTERNAL_ADDRESSES")),
        )
        val forwarder = roster.users.first()
        forwarding.save(
            tenant.id, job.id, ForwardingScanRecord(true, null, now.minus(Duration.ofDays(180)), now),
            listOf(ForwardingRow(forwarder.primaryEmail, "outside.example", now.minus(Duration.ofDays(3)))),
        )
        stage().run(tenant, job, FixtureDomain.clientWithSecurityReads(policies = limited), FixtureDomain.SNAPSHOT_DATE, roster)
        val root = repo.forScan(tenant.id, job.id)!!.verdicts.single { it.check == SettingCheckId.AUTO_FORWARDING && it.orgUnitId == "root" }
        assertThat(root.verdict to root.source).isEqualTo(Verdict.RISKY to VerdictSource.EVIDENCE)
        assertThat(root.facts).containsEntry("forwarding_seen", 1)
    }

    @Test
    fun `a stage read again replaces its rows, a failed scan loses them, and a deleted tenant takes them along`() {
        val (tenant, job, roster) = staged("C-sec-cascade")
        stage().run(tenant, job, FixtureDomain.clientWithSecurityReads(), FixtureDomain.SNAPSHOT_DATE, roster)
        stage().run(tenant, job, FixtureDomain.clientWithSecurityReads(), FixtureDomain.SNAPSHOT_DATE, roster)
        assertThat(count("org_unit_seen", job.id)).isEqualTo(2)
        assertThat(count("role_assignment_seen", job.id)).isEqualTo(3)

        assertThat(failures.failAndClear(tenant.id, job.id, "TEST", null)).isTrue()
        listOf("security_read_scan", "org_unit_seen", "setting_verdict", "role_assignment_seen").forEach { assertThat(count(it, job.id)).describedAs(it).isZero() }

        val (t2, j2, r2) = staged("C-sec-delete")
        stage().run(t2, j2, FixtureDomain.clientWithSecurityReads(), FixtureDomain.SNAPSHOT_DATE, r2)
        jdbc.sql("delete from tenant where id = ?").param(t2.id).update()
        listOf("security_read_scan", "org_unit_seen", "setting_verdict", "role_assignment_seen").forEach { assertThat(count(it, j2.id)).describedAs(it).isZero() }

        // Retention deletes the scan_job row (ScanJobRepository.pruneHistory): its security rows go with it.
        val (t3, j3, r3) = staged("C-sec-pruned")
        stage().run(t3, j3, FixtureDomain.clientWithSecurityReads(), FixtureDomain.SNAPSHOT_DATE, r3)
        jdbc.sql("delete from scan_job where id = ?").param(j3.id).update()
        listOf("security_read_scan", "org_unit_seen", "setting_verdict", "role_assignment_seen").forEach { assertThat(count(it, j3.id)).describedAs(it).isZero() }
    }

    @Test
    fun `a deleted seat leaves its role assignment without a seat, and a finished job takes no rows`() {
        val (tenant, job, roster) = staged("C-sec-seatgone")
        stage().run(tenant, job, FixtureDomain.clientWithSecurityReads(), FixtureDomain.SNAPSHOT_DATE, roster)
        val seatId = ReclamationCalculator.seatIdFor(tenant.id, roster.users.first().id)
        jdbc.sql("delete from seat_licence where seat_id = ?").param(seatId).update()
        jdbc.sql("delete from seat where id = ?").param(seatId).update()
        assertThat(repo.forScan(tenant.id, job.id)!!.roles.single { it.assignmentId == "a1" }.seatId).isNull()

        jobs.markFinished(tenant.id, job.id, ScanStatus.COMPLETE, null)
        assertThat(runCatching { stage().run(tenant, job, FixtureDomain.clientWithSecurityReads(), FixtureDomain.SNAPSHOT_DATE, roster) }.exceptionOrNull())
            .isInstanceOf(com.licencereclaim.persistence.JobNoLongerInFlightException::class.java)
    }

    /** Ruling 512: the same scan with the reads on and off has the same verdicts, prices and totals. */
    @Test
    fun `a scan with the security reads on judges, prices and totals exactly as one with them off`() {
        FixtureDomain.listPrices.forEach { price ->
            jdbc.sql("insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from, plan) values (?, ?, ?, ?, ?, 'ANNUAL')")
                .params(price.skuId, price.monthlyPrice.currency.name, price.monthlyPrice.minorUnits, price.source, price.effectiveFrom).update()
        }
        val on = tenants.create("C-sec-preview", "sec-on.test").also { credentials.save(it.id, "admin@sec-on.test", "r", allScopes) }
        val off = tenants.create("C-sec-not-previewed", "sec-off.test").also { credentials.save(it.id, "admin@sec-off.test", "r", allScopes) }
        val onClient = FixtureDomain.clientWithSecurityReads()
        val offClient = FixtureDomain.clientWithSecurityReads()
        val onJob = orchestrator.runNow(on.id, FixtureDomain.THRESHOLD_DAYS, onClient, FixtureDomain.TODAY)
        val offJob = orchestrator.runNow(off.id, FixtureDomain.THRESHOLD_DAYS, offClient, FixtureDomain.TODAY)

        assertThat(onJob.status).isEqualTo(offJob.status)
        assertThat(onClient.policyReads).isEqualTo(1)
        assertThat(offClient.orgUnitReads + offClient.policyReads + offClient.roleReads).isZero()
        assertThat(repo.forScan(on.id, onJob.id)!!.scan.settings).isEqualTo(SecurityReadStatus.READ)
        assertThat(repo.forScan(off.id, offJob.id)).isNull()
        fun verdicts(t: UUID, j: UUID) = jdbc.sql("select state || ':' || confidence || ':' || coalesce(days_inactive, -1) from dormancy_verdict where tenant_id = ? and scan_job_id = ? order by 1")
            .params(t, j).query(String::class.java).list()
        fun savings(t: UUID, j: UUID) = jdbc.sql("select count(*) || ':' || coalesce(sum(monthly_amount_minor), 0) from savings_line where tenant_id = ? and scan_job_id = ?")
            .params(t, j).query(String::class.java).single()
        assertThat(verdicts(on.id, onJob.id)).isEqualTo(verdicts(off.id, offJob.id)).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
        assertThat(savings(on.id, onJob.id)).isEqualTo(savings(off.id, offJob.id))
        assertThat(jobs.find(on.id, onJob.id)!!.committedMonthlyMinor).isEqualTo(jobs.find(off.id, offJob.id)!!.committedMonthlyMinor)
    }
}
