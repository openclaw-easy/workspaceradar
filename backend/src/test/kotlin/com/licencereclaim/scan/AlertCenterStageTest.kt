package com.licencereclaim.scan

import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.google.AlertCenterRead
import com.licencereclaim.google.AlertListing
import com.licencereclaim.google.AlertRead
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleAlert
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.persistence.AlertCenterRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.ScanStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.task.SyncTaskExecutor
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Alert center spec §3, §4 and §7, rulings 900, 907, 919: the read's states as stored, the stage isolated, the flag off. */
class AlertCenterStageTest : ApiTestBase() {
    @Autowired lateinit var repo: AlertCenterRepository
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

    private val now: Instant = Instant.now().truncatedTo(ChronoUnit.SECONDS)

    private fun gates(on: Boolean = true, preview: String = "") = FeatureGates(agentProps, alertCenterEnabled = on, alertCenterPreviewCustomerIds = preview)
    private fun stage(on: Boolean = true, preview: String = "") = AlertCenterStage(repo, gates(on, preview), credentials, Clock.fixed(now, ZoneOffset.UTC))

    private fun alert(id: String, daysAgo: Long, type: String = "Suspicious device activity", source: String = "Mobile device management", severity: String? = "MEDIUM") =
        GoogleAlert(id, type, source, now.minus(daysAgo, ChronoUnit.DAYS), null, null, null, "NOT_STARTED", severity)

    private class AlertsOnly(private val listing: AlertListing) : GoogleWorkspaceClient by FixtureDomain.client {
        val calls = AtomicInteger()
        var start: Instant? = null
        override fun getAlerts(start: Instant, budget: Duration): AlertListing {
            calls.incrementAndGet(); this.start = start
            return listing
        }
    }

    private fun grant(t: UUID) = credentials.save(t, "admin@alerts.test", "refresh", OAuthScopes.SENSITIVE + OAuthScopes.ALERTS_READ)

    @Test
    fun `a read stores its alerts, in the 30-day window, and leaves an alert outside it out`() {
        val t = tenants.create("C-ac-read", "ac-read.test")
        grant(t.id)
        val job = jobs.create(t.id, 90)
        val client = AlertsOnly(AlertListing(AlertRead.READ, null, listOf(alert("a1", 1, severity = "HIGH"), alert("a2", 5), alert("old", 45)), pages = 1, deletedSkipped = 2))
        stage().run(t, job, client)
        assertThat(client.calls.get()).isOne()
        assertThat(client.start).isEqualTo(now.minus(30, ChronoUnit.DAYS))
        val scan = repo.scan(t.id, job.id)!!
        assertThat(scan.read).isEqualTo(AlertRead.READ)
        assertThat(scan.alertsSeen).isEqualTo(2)
        assertThat(scan.deletedSkipped).isEqualTo(2)
        assertThat(repo.alerts(t.id, job.id).map { it.alertId }).containsExactly("a1", "a2")
    }

    @Test
    fun `without the scope on this scan's token nothing is asked, and the read is stored as not granted`() {
        val t = tenants.create("C-ac-nogrant", "ac-nogrant.test")
        credentials.save(t.id, "admin@alerts.test", "refresh", OAuthScopes.SENSITIVE)
        val job = jobs.create(t.id, 90)
        val client = AlertsOnly(AlertListing(AlertRead.READ, null, listOf(alert("a1", 1))))
        stage().run(t, job, client)
        assertThat(client.calls.get()).isZero()
        val scan = repo.scan(t.id, job.id)!!
        assertThat(scan.read to scan.reason).isEqualTo(AlertRead.UNREAD to AlertCenterRead.NOT_GRANTED)
        assertThat(repo.alerts(t.id, job.id)).isEmpty()
        // Ruling 919: what the token carried at the scan's start wins over a grant made since.
        val j2 = jobs.create(t.id, 90)
        grant(t.id)
        stage().run(t, j2, client, granted = OAuthScopes.SENSITIVE)
        assertThat(client.calls.get()).isZero()
        assertThat(stage().grantedSince(t, OAuthScopes.SENSITIVE)).isTrue()
        assertThat(stage().grantedSince(t, OAuthScopes.SENSITIVE + OAuthScopes.ALERTS_READ)).isFalse()
        assertThat(stage(on = false).grantedSince(t, OAuthScopes.SENSITIVE)).isFalse()
    }

    @Test
    fun `refused, unreadable and partial reads are stored as such, never as no alerts`() {
        val t = tenants.create("C-ac-states", "ac-states.test")
        grant(t.id)
        val j1 = jobs.create(t.id, 90)
        stage().run(t, j1, AlertsOnly(AlertListing(AlertRead.REFUSED, AlertCenterRead.REFUSED, emptyList(), refused = "HTTP_403:forbidden")))
        repo.scan(t.id, j1.id)!!.let { assertThat(Triple(it.read, it.refused, it.fetched)).isEqualTo(Triple(AlertRead.REFUSED, "HTTP_403:forbidden", false)) }
        val j2 = jobs.create(t.id, 90)
        stage().run(t, j2, AlertsOnly(AlertListing(AlertRead.PARTIAL, AlertCenterRead.PAGE_CAP, listOf(alert("a1", 1)), pages = 5)))
        repo.scan(t.id, j2.id)!!.let { assertThat(Triple(it.read, it.reason, it.fetched)).isEqualTo(Triple(AlertRead.PARTIAL, AlertCenterRead.PAGE_CAP, true)) }
        val j3 = jobs.create(t.id, 90)
        stage().run(t, j3, AlertsOnly(AlertListing(AlertRead.UNREAD, AlertCenterRead.API_DISABLED, listOf(alert("ignored", 1)))))
        assertThat(repo.alerts(t.id, j3.id)).describedAs("alerts of a read that did not happen are never stored").isEmpty()
    }

    @Test
    fun `the preview list turns the read on for the listed customer only`() {
        val owner = tenants.create("C-ac-owner", "ac-owner.test").also { grant(it.id) }
        val other = tenants.create("C-ac-other", "ac-other.test").also { grant(it.id) }
        val s = stage(on = false, preview = " C-ac-owner , ")
        assertThat(s.enabled(owner)).isTrue()
        assertThat(s.enabled(other)).isFalse()
        assertThat(s.scopesAtStart(other)).isNull()
        val client = AlertsOnly(AlertListing(AlertRead.READ, null, emptyList()))
        val j = jobs.create(other.id, 90)
        s.run(other, j, client)
        s.recordUnavailable(other, j, AlertCenterStage.STAGE_ERROR)
        assertThat(client.calls.get()).isZero()
        assertThat(repo.scan(other.id, j.id)).isNull()
    }

    @Test
    fun `Spring hands the scan orchestrator the alert stage, off by default`() {
        val field = ScanOrchestrator::class.java.getDeclaredField("alertCenter").apply { isAccessible = true }
        val wired = field.get(orchestrator) as AlertCenterStage?
        assertThat(wired).isNotNull()
        assertThat(wired!!.enabled(tenants.create("C-ac-wired", "ac-wired.test"))).describedAs("ALERT_CENTER_ENABLED unset").isFalse()
    }

    private fun orchestrator(alerts: AlertCenterStage?) = ScanOrchestrator(
        tenants, jobs, results, evidence, objectMapper, rosterStage, dormancyStage, SyncTaskExecutor(), SyncTaskExecutor(),
        failures, aiSeatStage, hygieneStage, forwardingStage, editionStage, leaverStage, addOnStage, adminLogStage, adminAccountStage,
        mailDnsStage, customerReportStage, recompute, securityReadStage, Duration.ofSeconds(60), alertCenter = alerts,
    )

    @Test
    fun `an alert read that throws leaves the scan finished, with the read stored as unknown`() {
        seedPrices()
        val t = tenants.create("C-ac-throws", "ac-throws.test")
        grant(t.id)
        val throwing = object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun getAlerts(start: Instant, budget: Duration): AlertListing = throw IllegalStateException("simulated bug in the alert read")
        }
        val job = orchestrator(stage()).runNow(t.id, FixtureDomain.THRESHOLD_DAYS, throwing, FixtureDomain.TODAY)
        assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(results.verdicts(t.id, job.id)).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
        val scan = repo.scan(t.id, job.id)!!
        assertThat(scan.read to scan.reason).isEqualTo(AlertRead.UNREAD to AlertCenterStage.STAGE_ERROR)
    }

    @Test
    fun `ruling 900 - with the flag off a scan is what it was without the stage, with no request, no row, the same evidence and figures`() {
        seedPrices()
        fun scan(tag: String, alerts: AlertCenterStage?): Triple<UUID, UUID, AlertsOnly> {
            val t = tenants.create("C-ac-parity-$tag", "ac-parity-$tag.test")
            grant(t.id)
            val client = AlertsOnly(AlertListing(AlertRead.READ, null, listOf(alert("a1", 1)), pages = 1))
            val job = orchestrator(alerts).runNow(t.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
            assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
            return Triple(t.id, job.id, client)
        }
        val (tNone, jNone, _) = scan("none", null)
        val (tOff, jOff, offClient) = scan("off", stage(on = false))
        val (tOn, jOn, onClient) = scan("on", stage(on = true))

        assertThat(offClient.calls.get()).isZero()
        assertThat(onClient.calls.get()).isOne()
        fun same(text: String) = text.replace(Regex("ac-parity-(none|off|on)\\.test"), "D")
        fun endpoints(t: UUID, j: UUID) = evidence.all(t, j).map { it.api to same(it.endpoint) }.sortedBy { "${it.first} ${it.second}" }
        assertThat(endpoints(tOff, jOff)).isEqualTo(endpoints(tNone, jNone))
        assertThat(endpoints(tOn, jOn) - endpoints(tNone, jNone).toSet()).containsExactly("alertcenter" to "alerts.list")
        fun bodies(t: UUID, j: UUID) = evidence.all(t, j).map { same(it.responseBody) }.sorted()
        assertThat(bodies(tOff, jOff)).isEqualTo(bodies(tNone, jNone))
        listOf("alert_center_scan", "alert_center_alert").forEach { table ->
            assertThat(jdbc.sql("select count(*) from $table where tenant_id in (?, ?)").params(tNone, tOff).query(Int::class.java).single()).describedAs(table).isZero()
        }
        assertThat(repo.alerts(tOn, jOn)).hasSize(1)
        fun verdicts(t: UUID, j: UUID) = results.verdicts(t, j).map { Triple(it.state, it.daysInactive, it.determiningSignal) }.sortedBy { it.toString() }
        fun savings(t: UUID, j: UUID) = results.savingsLines(t, j).let { ls -> ls.size to ls.sumOf { it.monthlyAmount?.minorUnits ?: 0L } }
        assertThat(verdicts(tOff, jOff)).isEqualTo(verdicts(tNone, jNone))
        assertThat(verdicts(tOn, jOn)).isEqualTo(verdicts(tNone, jNone))
        assertThat(savings(tOn, jOn)).isEqualTo(savings(tNone, jNone))
        assertThat(jobs.find(tOn, jOn)!!.status).isEqualTo(jobs.find(tNone, jNone)!!.status)
    }

    @Test
    fun `the repository cleans what the table would refuse, and a failed scan's rows go with it`() {
        val t = tenants.create("C-ac-clean", "ac-clean.test")
        grant(t.id)
        val job = jobs.create(t.id, 90)
        val odd = listOf(
            alert("ok-1", 1).copy(type = "Rule for someone@outside.example " + "x".repeat(200), severity = "CRITICAL", status = "WEIRD"),
            alert("bad id", 1),
        )
        stage().run(t, job, AlertsOnly(AlertListing(AlertRead.READ, null, odd)))
        val row = repo.alerts(t.id, job.id).single()
        assertThat(row.type).startsWith("Rule for ***@outside.example").hasSize(AlertCenterRead.MAX_TEXT)
        assertThat(row.severity).isNull()
        assertThat(row.status).isNull()
        results.deleteResults(t.id, job.id)
        assertThat(repo.scan(t.id, job.id)).isNull()
        assertThat(repo.alerts(t.id, job.id)).isEmpty()
    }
}
