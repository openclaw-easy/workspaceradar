package com.licencereclaim.scan

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.PostgresTestBase
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.RetryableGoogleException
import com.licencereclaim.google.UsageReport
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.mock.mockito.SpyBean
import org.springframework.core.task.TaskExecutor
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.client.RestClient
import java.time.LocalDate
import java.util.concurrent.RejectedExecutionException

/**
 * Regression coverage for [ScanOrchestrator], and the batch's single most important guarantee:
 * a scan that cannot fetch usage data FAILS, it never quietly reports a dormant domain. See
 * CLAUDE.md's framing of this exact failure mode and [DormancyStage]'s KDoc for why no verdict
 * can exist once [com.licencereclaim.google.NoUsageDataException] has been thrown.
 */
class ScanOrchestratorTest(
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val rosterStage: RosterStage,
    @Autowired val dormancyStage: DormancyStage,
    @Autowired val tenants: TenantRepository,
    @Autowired val evidence: EvidenceRepository,
    @Autowired val objectMapper: ObjectMapper,
    @Autowired val jdbc: JdbcClient,
    @Autowired val failures: ScanFailureWriter,
    @Autowired val aiSeatStage: AiSeatStage,
    @Autowired val hygieneStage: HygieneStage,
    @Autowired val leaverStage: LeaverStage,
    @Autowired val addOnStage: AddOnStage,
    @Autowired val adminLogStage: AdminLogStage,
    @Autowired val customerReportStage: CustomerReportStage,
    @Autowired val adminAccountStage: AdminAccountStage,
    @Autowired val mailDnsStage: MailDnsStage,
    @Autowired val securityReadStage: SecurityReadStage,
    @Autowired val forwardingStage: ForwardingStage,
    @Autowired val editionStage: EditionStage,
    @Autowired val recompute: SavingsRecomputeService,
) : PostgresTestBase() {

    // @SpyBean rather than @Autowired -- forced to throw in the failJob tests below, the same
    // technique DormancyStageAtomicityTest uses on `results`. Every other test in this class
    // uses these completely normally; unstubbed, a spy just delegates to the real bean.
    @SpyBean
    lateinit var jobs: ScanJobRepository

    @SpyBean
    lateinit var results: ScanResultRepository

    private fun seedPrices() {
        FixtureDomain.listPrices.forEach { price ->
            jdbc.sql(
                """insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from)
                   values (?, ?, ?, ?, ?)
                   on conflict (sku_id, currency, effective_from, source) do nothing""",
            ).params(
                price.skuId, price.monthlyPrice.currency.name, price.monthlyPrice.minorUnits,
                price.source, price.effectiveFrom,
            ).update()
        }
    }

    /** D3: the one failure monitoring must not retry within hours is a refused Google grant. */
    @Test
    fun `a scan whose Google credential is refused fails as AUTH_FAILED, not SCAN_ERROR`() {
        seedPrices()
        val tenant = tenants.create("C-orch-auth", "orch-auth.test")
        val refused = object : com.licencereclaim.google.GoogleWorkspaceClient by FixtureDomain.client {
            override fun listUsers() = throw com.licencereclaim.google.GoogleCredentialRejectedException("HTTP 400")
        }

        orchestrator.runNow(tenant.id, 90, refused, FixtureDomain.TODAY)

        assertThat(jobs.latest(tenant.id)!!.errorCode).isEqualTo("AUTH_FAILED")
    }

    /**
     * 2026-10-10 audit: a permission lost after connect (a 401/403 from Directory, Licensing or
     * Reports) failed as SCAN_ERROR -- transient to monitoring, so retried every 6 hours for 90
     * days while the admin was never told to reconnect. It is the admin's to fix: AUTH_FAILED.
     */
    @Test
    fun `a permission lost after connect fails as AUTH_FAILED, so the admin is told to reconnect`() {
        seedPrices()
        val tenant = tenants.create("C-orch-perm", "orch-perm.test")
        val refused = object : com.licencereclaim.google.GoogleWorkspaceClient by FixtureDomain.client {
            override fun listLicenceAssignments() =
                throw com.licencereclaim.google.GooglePermissionDeniedException("Google licensing returned 403 (forbidden)")
        }

        orchestrator.runNow(tenant.id, 90, refused, FixtureDomain.TODAY)

        assertThat(jobs.latest(tenant.id)!!.errorCode).isEqualTo("AUTH_FAILED")
    }

    /** 2026-10-10 audit: our own OAuth client misconfigured is the operator's problem, not every tenant's. */
    @Test
    fun `our own OAuth client being refused fails as SCAN_ERROR, not AUTH_FAILED`() {
        seedPrices()
        val tenant = tenants.create("C-orch-client", "orch-client.test")
        val refused = object : com.licencereclaim.google.GoogleWorkspaceClient by FixtureDomain.client {
            override fun listUsers() = throw com.licencereclaim.auth.OAuthClientConfigurationException("invalid_client")
        }

        orchestrator.runNow(tenant.id, 90, refused, FixtureDomain.TODAY)

        assertThat(jobs.latest(tenant.id)!!.errorCode).isEqualTo("SCAN_ERROR")
    }

    /**
     * 2026-10-10 audit: Licensing lags Directory after a rename or delete, so one licence can name
     * an address no Directory user has. That failed the whole scan. Now the licence is left out
     * -- never priced, never judged -- recorded as evidence, and the scan completes for the rest.
     */
    @Test
    fun `a licence naming no Directory user is left out and recorded, and the scan completes`() {
        seedPrices()
        val tenant = tenants.create("C-orch-unmatched", "orch-unmatched.test")
        val lagging = object : com.licencereclaim.google.GoogleWorkspaceClient by FixtureDomain.client {
            override fun listLicenceAssignments() = FixtureDomain.client.listLicenceAssignments() +
                com.licencereclaim.google.LicenceAssignment("renamed-away@fixture.example", "Google-Apps", "1010020027", "Business Standard")
        }

        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, lagging, FixtureDomain.TODAY)

        assertThat(job.status).isIn(ScanStatus.COMPLETE, ScanStatus.PARTIAL)
        assertThat(job.seatCount).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
        val licences = jdbc.sql("select count(*) from seat_licence where scan_job_id = ?").param(job.id).query(Int::class.java).single()
        assertThat(licences).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
        val recorded = evidence.all(tenant.id, job.id).filter { it.endpoint == "licenseAssignments.unmatched" }
        assertThat(recorded).singleElement().satisfies({
            assertThat(it.responseBody).contains("renamed-away@fixture.example").contains("\"excludedCount\": 1")
        })
    }

    /** The same pipeline, recording funnel events; the shared bean's analytics is switched off in tests. */
    private fun countingOrchestrator(
        analytics: com.licencereclaim.analytics.FunnelAnalytics, leaver: LeaverStage = leaverStage, adminLog: AdminLogStage = adminLogStage,
        customerReport: CustomerReportStage = customerReportStage, adminAccount: AdminAccountStage = adminAccountStage,
        mailDns: MailDnsStage = mailDnsStage,
    ) = ScanOrchestrator(
        tenants, jobs, results, evidence, objectMapper, rosterStage, dormancyStage,
        org.springframework.core.task.SyncTaskExecutor(), org.springframework.core.task.SyncTaskExecutor(),
        failures, aiSeatStage, hygieneStage, forwardingStage, editionStage, leaver, addOnStage, adminLog, adminAccount, mailDns, customerReport, recompute, securityReadStage,
        java.time.Duration.ofSeconds(60), analytics,
    )

    @Test
    fun `the leaver stage throwing fails nothing, and the scan finishes with its figures`() {
        seedPrices()
        val throwing = object : LeaverStage(org.mockito.Mockito.mock(com.licencereclaim.persistence.LeaverStorageRepository::class.java)) {
            override fun run(tenant: com.licencereclaim.persistence.Tenant, job: com.licencereclaim.persistence.ScanJob, client: com.licencereclaim.google.GoogleWorkspaceClient, reportDate: java.time.LocalDate, roster: Roster) {
                throw IllegalStateException("simulated bug in the leaver stage")
            }
        }
        val tenant = tenants.create("C-orch-leaver-throws", "orch-leaver-throws.test")
        val job = countingOrchestrator(com.licencereclaim.analytics.RecordingAnalytics(), throwing).runNow(tenant.id, 90, FixtureDomain.client, FixtureDomain.TODAY)

        assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(results.verdicts(tenant.id, job.id)).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
        assertThat(jdbc.sql("select count(*) from seat_leaver_storage where scan_job_id = ?").param(job.id).query(Int::class.java).single()).isZero()
    }

    @Test
    fun `failed first scans are counted with their code until one succeeds, and later scans are not the funnel`() {
        seedPrices()
        val analytics = com.licencereclaim.analytics.RecordingAnalytics()
        val counting = countingOrchestrator(analytics)
        val tenant = tenants.create("C-orch-funnel", "orch-funnel.test")
        val empty = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = emptyMap(),
        )

        counting.runNow(tenant.id, 90, empty, FixtureDomain.TODAY)
        counting.runNow(tenant.id, 90, FixtureDomain.client, FixtureDomain.TODAY)
        counting.runNow(tenant.id, 90, FixtureDomain.client, FixtureDomain.TODAY)
        counting.runNow(tenant.id, 90, empty, FixtureDomain.TODAY)

        assertThat(analytics.events.map { it.event to it.reason }).containsExactly(
            com.licencereclaim.analytics.FunnelEvent.FIRST_SCAN_FAILED to "NO_USAGE_DATA",
            com.licencereclaim.analytics.FunnelEvent.FIRST_SCAN_OK to null,
        )
        assertThat(analytics.events).allMatch { it.source == null }
    }

    @Test
    fun `a scheduled retry of a domain that never succeeded is not the funnel`() {
        seedPrices()
        val analytics = com.licencereclaim.analytics.RecordingAnalytics()
        val counting = countingOrchestrator(analytics)
        val tenant = tenants.create("C-orch-funnel-sched", "orch-funnel-sched.test")
        val empty = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = emptyMap(),
        )

        counting.startIfIdle(tenant.id, 90, com.licencereclaim.persistence.ScanTrigger.SCHEDULED, { empty }, FixtureDomain.TODAY)

        assertThat(jobs.latest(tenant.id)!!.status).isEqualTo(ScanStatus.FAILED)
        assertThat(analytics.events).isEmpty()
    }

    @Test
    fun `a domain whose every sampled report is empty FAILS the scan, never reports mass dormancy`() {
        seedPrices()
        val tenant = tenants.create("C-orch-empty", "orch-empty.test")
        val empty = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = emptyMap(),
        )

        orchestrator.runNow(tenant.id, 90, empty, FixtureDomain.TODAY)

        val job = jobs.latest(tenant.id)!!
        assertThat(job.status).isEqualTo(ScanStatus.FAILED)
        assertThat(job.errorCode).isEqualTo("NO_USAGE_DATA")
        assertThat(results.verdicts(tenant.id, job.id)).isEmpty()
    }

    /**
     * Fix-wave regression 3: distinct from the test above. There, [com.licencereclaim.google.SnapshotDateResolver]'s
     * own probe finds nothing, so it throws before the sample loop is ever reached. Here the
     * probe succeeds (a real snapshot date resolves), but a 5xx burst spanning exactly the
     * sample loop's window -- distinct dates and parameters from the probe -- makes every
     * sampled fetch throw. Before this fix, [ReclamationCalculator.calculate]'s per-date
     * `runCatching` dropped every one of them, `fetched` came back empty, nothing threw,
     * every seat persisted as `UNKNOWN`, and the job landed `PARTIAL` -- a scan resting on
     * zero usage evidence presented as a result instead of the outright failure it actually
     * is. The floor this fix adds must restore the exact same [ScanStatus.FAILED] /
     * `NO_USAGE_DATA` / no-verdicts-persisted guarantee as the resolver-fails case above.
     */
    @Test
    fun `every sample date failing after the snapshot already resolved still FAILS the scan as NO_USAGE_DATA`() {
        seedPrices()
        val tenant = tenants.create("C-orch-all-samples-fail", "orch-all-samples-fail.test")
        // The probe (SnapshotDateResolver) goes through usageAvailability, which this double leaves
        // delegated to the fixture, so the snapshot resolves while every sample-loop report
        // fails -- without needing to know either call's exact dates.
        val allSamplesFail = object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport =
                // The snapshot probe is usageAvailability, which still delegates, so the date resolves.
                throw RetryableGoogleException("simulated 5xx burst for $date")
        }

        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, allSamplesFail, FixtureDomain.TODAY)

        val job = jobs.latest(tenant.id)!!
        assertThat(job.status).isEqualTo(ScanStatus.FAILED)
        assertThat(job.errorCode).isEqualTo("NO_USAGE_DATA")
        assertThat(results.verdicts(tenant.id, job.id)).isEmpty()
    }

    @Test
    fun `the fixture domain persists a 916_90 EUR figure end to end`() {
        seedPrices()
        val tenant = tenants.create("C-orch-fixture", "orch-fixture.test")

        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)

        val job = jobs.latest(tenant.id)!!
        assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)

        val lines = results.savingsLines(tenant.id, job.id)
        val dormantTotal = lines.filter { it.monthlyAmount != null }
            .fold(Money.zero(Currency.EUR)) { acc, l -> acc + l.monthlyAmount!! }
        assertThat(dormantTotal).isEqualTo(Money(FixtureDomain.EXPECTED_REALISABLE_MINOR, Currency.EUR))
    }

    /**
     * Task 19 fix round 2: a COMPLETE job persists both `scan_job.sampled_dates` and
     * `fetched_dates`, and they agree with what [ReclamationCalculator] itself computed --
     * [ReclamationCalculator.sampleDates] for the former, and every one of
     * [FixtureDomain.sampleDates] for the latter, since nothing was dropped on this run.
     */
    @Test
    fun `a completed scan persists the sampled and fetched dates ReclamationCalculator actually computed`() {
        seedPrices()
        val tenant = tenants.create("C-orch-sample-dates", "orch-sample-dates.test")

        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)

        val job = jobs.latest(tenant.id)!!
        assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(job.sampledDates).containsExactlyInAnyOrderElementsOf(
            ReclamationCalculator.sampleDates(FixtureDomain.SNAPSHOT_DATE, FixtureDomain.THRESHOLD_DAYS),
        )
        assertThat(job.fetchedDates).containsExactlyInAnyOrderElementsOf(FixtureDomain.sampleDates)
        assertThat(job.partialDates).isEmpty()
    }

    /**
     * Live scan, 2026-10-13: Google returned rows for every date and flagged Gmail as not landed
     * on each one. The scan used to fail NO_USAGE_DATA with that data in hand. It now finishes
     * PARTIAL, keeps the activity it saw, prices no seat as idle on the strength of the gap, and
     * records which dates were partial.
     */
    @Test
    fun `a domain whose every report is only partly landed finishes PARTIAL instead of failing`() {
        seedPrices()
        val tenant = tenants.create("C-orch-all-partial", "orch-all-partial.test")
        val fullParameters = ActivitySignalMapper().parameterNames()
        val allPartial = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, fullParameters).rows },
            partialDates = FixtureDomain.sampleDates.toSet(),
        )

        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, allPartial, FixtureDomain.TODAY)

        val job = jobs.latest(tenant.id)!!
        assertThat(job.status).isEqualTo(ScanStatus.PARTIAL)
        assertThat(job.errorCode).isNull()
        assertThat(job.usageSnapshotDate).isEqualTo(FixtureDomain.SNAPSHOT_DATE)
        assertThat(job.fetchedDates).containsExactlyInAnyOrderElementsOf(FixtureDomain.sampleDates)
        assertThat(job.partialDates).containsExactlyInAnyOrderElementsOf(FixtureDomain.sampleDates)

        val verdicts = results.verdicts(tenant.id, job.id)
        assertThat(verdicts).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
        assertThat(verdicts.count { it.state == DormancyState.ACTIVE }).isEqualTo(FixtureDomain.EXPECTED_ACTIVE_SEATS)
        assertThat(verdicts.filter { it.state == DormancyState.DORMANT }).allSatisfy { assertThat(it.suspended).isTrue() }
        // Only suspended seats are priced as savings: their verdict needs no usage data at all.
        val suspendedSeats = verdicts.filter { it.suspended }.mapTo(HashSet()) { it.seatId }
        assertThat(results.savingsLines(tenant.id, job.id)).allSatisfy { assertThat(it.seatId).isIn(suspendedSeats) }
    }

    /**
     * The mid-scan window that used to be misleading: between `ROSTER_READY` and stage 2
     * finishing, `savings_line` held every priced licence on the roster (stage 1's committed
     * spend), so a reader polling mid-scan -- which is the whole point of the two-stage paint,
     * per the coordinator's fix request -- would see every licensed seat listed as a
     * "saving" and could tell an admin they can reclaim their entire Workspace bill. The fix
     * moves the committed figures onto `scan_job` and makes `savings_line` stage 2's alone, so
     * this window is now honest: no savings rows exist yet, and the committed-spend figures
     * that DO exist live somewhere that cannot be mistaken for a saving.
     */
    @Test
    fun `a job at ROSTER_READY exposes committed spend and no savings`() {
        seedPrices()
        val tenant = tenants.create("C-orch-roster-ready", "orch-roster-ready.test")
        val job = jobs.create(tenant.id, FixtureDomain.THRESHOLD_DAYS)

        rosterStage.run(tenant, job, FixtureDomain.client, FixtureDomain.TODAY)

        val rosterReady = jobs.find(tenant.id, job.id)!!
        assertThat(rosterReady.status).isEqualTo(ScanStatus.ROSTER_READY)
        assertThat(rosterReady.seatCount).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
        assertThat(rosterReady.committedMonthlyMinor).isEqualTo(533_420L)
        assertThat(rosterReady.unpricedSeatCount).isEqualTo(2)
        assertThat(results.savingsLines(tenant.id, job.id)).isEmpty()
    }

    @Test
    fun `a missed sample date finishes PARTIAL with degraded verdicts, not COMPLETE`() {
        seedPrices()
        val tenant = tenants.create("C-orch-partial", "orch-partial.test")

        val fullParameters = ActivitySignalMapper().parameterNames()
        val usageByDate = FixtureDomain.sampleDates.associateWith { date ->
            FixtureDomain.client.getUserUsageReport(date, fullParameters).rows
        }
        val missingDate = FixtureDomain.sampleDates[2]
        val available = FixtureDomain.sampleDates.toSet() - missingDate
        val degraded = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = usageByDate,
            availableDates = available,
        )

        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, degraded, FixtureDomain.TODAY)

        val job = jobs.latest(tenant.id)!!
        assertThat(job.status).isEqualTo(ScanStatus.PARTIAL)

        val verdicts = results.verdicts(tenant.id, job.id)
        assertThat(verdicts).isNotEmpty()
        assertThat(verdicts).anySatisfy { assertThat(it.confidence).isEqualTo(Confidence.DEGRADED) }

        // Task 19 fix round 2: PARTIAL's whole meaning is that fetchedDates fell short of
        // sampledDates -- asserted here directly against the persisted arrays, not just via
        // the DEGRADED confidence they produced downstream.
        assertThat(job.sampledDates).isNotNull()
        assertThat(job.fetchedDates).isNotNull()
        assertThat(job.sampledDates).contains(missingDate)
        assertThat(job.fetchedDates).doesNotContain(missingDate)
        assertThat(job.sampledDates).containsAll(job.fetchedDates)
        assertThat(job.fetchedDates!!.size).isLessThan(job.sampledDates!!.size)
    }

    @Test
    fun `re-running a stage overwrites its own rows and nothing else`() {
        seedPrices()
        val tenant = tenants.create("C-orch-rerun", "orch-rerun.test")

        val job1 = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val verdictCount1 = results.verdicts(tenant.id, job1.id).size
        val activityCount1 = countActivity(job1.id)

        val job2 = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val verdictCount2 = results.verdicts(tenant.id, job2.id).size
        val activityCount2 = countActivity(job2.id)

        // Two separate jobs, each with its own full, undoubled row set -- a rerun of the
        // pipeline against the same tenant must not leak rows between job ids.
        assertThat(verdictCount1).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
        assertThat(verdictCount2).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
        assertThat(activityCount2).isEqualTo(activityCount1)

        // And running the SAME job's stage twice (the idempotency the batch actually cares
        // about) does not double its own rows either.
        val tenant2 = tenants.create("C-orch-rerun-samejob", "orch-rerun-samejob.test")
        val job = jobs.create(tenant2.id, FixtureDomain.THRESHOLD_DAYS)
        val rosterResult = rosterStage.run(tenants.find(tenant2.id)!!, job, FixtureDomain.client, FixtureDomain.TODAY)
        dormancyStage.run(tenants.find(tenant2.id)!!, job, FixtureDomain.client, FixtureDomain.TODAY, rosterResult.roster)
        val firstRun = results.verdicts(tenant2.id, job.id).size
        dormancyStage.run(tenants.find(tenant2.id)!!, job, FixtureDomain.client, FixtureDomain.TODAY, rosterResult.roster)
        val secondRun = results.verdicts(tenant2.id, job.id).size
        assertThat(secondRun).isEqualTo(firstRun)
    }

    /**
     * [ScanOrchestrator.start] is the async entry point -- it must hand back the job in
     * QUEUED status immediately, without waiting for the pipeline, and the pipeline must
     * still reach the same terminal state [runNow] reaches inline. This is what "the async
     * path shares the logic runNow exercises" means in practice: same [runPipeline], just
     * fired onto the executor instead of called directly.
     */
    @Test
    fun `start returns the QUEUED job immediately and the pipeline still completes on the executor`() {
        seedPrices()
        val tenant = tenants.create("C-orch-async", "orch-async.test")

        // Pinned to the fixture's own date. Unpinned, this test sampled from the real calendar
        // and broke on 2026-09-24 -- the first day the window no longer overlapped the
        // fixture's usage data -- with NO_USAGE_DATA, a correct refusal on missing data.
        val queued = orchestrator.start(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        assertThat(queued.status).isEqualTo(ScanStatus.QUEUED)

        val terminal = setOf(ScanStatus.COMPLETE, ScanStatus.PARTIAL, ScanStatus.FAILED)
        val deadline = System.currentTimeMillis() + 10_000
        var finished = jobs.find(tenant.id, queued.id)!!
        while (finished.status !in terminal && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
            finished = jobs.find(tenant.id, queued.id)!!
        }

        // Names the error code on failure. A bare "expected COMPLETE but was FAILED" says the
        // pipeline threw and nothing about where -- which is exactly the question anyone
        // reading this failure needs answered first.
        assertThat(finished.status)
            .describedAs("pipeline ended with errorCode=%s", finished.errorCode)
            .isEqualTo(ScanStatus.COMPLETE)
    }

    /**
     * The exact test the review's finding 1 said would have caught the bug: the shipped
     * composition (`ScanOrchestrator.runPipeline`) must wrap the client once and hand that
     * same wrapped instance to BOTH stages, so Directory and Licensing evidence -- the calls
     * behind `committed_monthly_minor`, the first number an admin sees -- is recorded exactly
     * as reliably as the usage-report calls behind the savings figure. Asserting only
     * `"reports"` here previously let a version through where `RosterStage` received the raw,
     * unwrapped client and wrote no evidence at all.
     */
    @Test
    fun `evidence is recorded for the directory, licensing and usage report calls`() {
        seedPrices()
        val tenant = tenants.create("C-orch-evidence", "orch-evidence.test")

        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)

        val apis = evidence.all(tenant.id, job.id).map { it.api }
        assertThat(apis).contains("directory", "licensing", "reports")
    }

    /**
     * Finding 4: the only prior check on `thresholdDays` was inside `DormancyEngine.judge`,
     * reached only after a job existed and a full roster had already been fetched from
     * Google -- the caller then saw a generic SCAN_ERROR on a FAILED job rather than a
     * rejected request. Validating up front means an out-of-range value never gets that far:
     * no job row, no Google call, an exception the caller sees synchronously.
     */
    @Test
    fun `an out-of-range threshold is rejected before any job is created`() {
        val tenant = tenants.create("C-orch-bad-threshold", "orch-bad-threshold.test")

        assertThatThrownBy { orchestrator.runNow(tenant.id, 10, FixtureDomain.client, FixtureDomain.TODAY) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { orchestrator.start(tenant.id, 400, FixtureDomain.client) }
            .isInstanceOf(IllegalArgumentException::class.java)

        assertThat(jobs.latest(tenant.id)).isNull()
    }

    /**
     * Pre-launch audit: a deploy stranded every running scan for 30-35 minutes, and the tenant
     * could not rescan meanwhile. On shutdown, a scan still running after the grace period is
     * marked abandoned at once. Its own orchestrator and pool, so the shared ones are untouched.
     */
    @Test
    fun `a scan still running when the server shuts down is marked abandoned at once, a finished one is left alone`() {
        seedPrices()
        val stuckTenant = tenants.create("C-orch-shutdown", "orch-shutdown.test")
        val doneTenant = tenants.create("C-orch-shutdown-done", "orch-shutdown-done.test")
        val release = java.util.concurrent.CountDownLatch(1)
        val entered = java.util.concurrent.CountDownLatch(1)
        val blocking = object : com.licencereclaim.google.GoogleWorkspaceClient by FixtureDomain.client {
            override fun listUsers(): List<com.licencereclaim.google.GoogleUser> {
                entered.countDown()
                release.await(30, java.util.concurrent.TimeUnit.SECONDS)
                return FixtureDomain.client.listUsers()
            }
        }
        // shutdown() must wait for the released scan to finish its writes. Otherwise the test
        // returns while that scan is still inserting seat rows, and the next test's TRUNCATE in
        // PostgresTestBase deadlocks against it (seen on CI and locally, 2026-10-03).
        val pool = org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor().apply {
            corePoolSize = 2
            setWaitForTasksToCompleteOnShutdown(true)
            setAwaitTerminationSeconds(30)
            initialize()
        }
        val shuttingDown = ScanOrchestrator(
            tenants, jobs, results, evidence, objectMapper, rosterStage, dormancyStage, pool, pool,
            failures, aiSeatStage, hygieneStage, forwardingStage, editionStage, leaverStage, addOnStage, adminLogStage, adminAccountStage, mailDnsStage, customerReportStage, recompute, securityReadStage, java.time.Duration.ofMillis(300),
        )
        try {
            val finished = shuttingDown.start(doneTenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
            awaitTerminal(doneTenant.id, finished.id)
            val stuck = shuttingDown.start(stuckTenant.id, FixtureDomain.THRESHOLD_DAYS, blocking, FixtureDomain.TODAY)
            assertThat(entered.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue()

            shuttingDown.failUnfinishedScansOnShutdown()

            val after = jobs.find(stuckTenant.id, stuck.id)!!
            assertThat(after.status).isEqualTo(ScanStatus.FAILED)
            assertThat(after.errorCode).isEqualTo(StaleJobReaper.ERROR_CODE)
            assertThat(jobs.find(doneTenant.id, finished.id)!!.status).isIn(ScanStatus.COMPLETE, ScanStatus.PARTIAL)
        } finally {
            release.countDown()
            pool.shutdown()
        }
    }

    private fun awaitTerminal(tenantId: java.util.UUID, jobId: java.util.UUID) {
        val deadline = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < deadline) {
            if (jobs.find(tenantId, jobId)!!.status in setOf(ScanStatus.COMPLETE, ScanStatus.PARTIAL, ScanStatus.FAILED)) return
            Thread.sleep(50)
        }
        error("scan $jobId never finished")
    }

    /**
     * Finding 3: the real [AsyncConfig] executor is bounded (4 threads, queue 50), and
     * under load `executor.execute` can throw [RejectedExecutionException] -- after
     * `jobs.create` has already persisted a QUEUED row the pipeline will now never advance.
     * Rather than shrinking the real pool to force a rejection (which would leak into every
     * other test sharing this Spring context), this constructs a second, unmanaged
     * [ScanOrchestrator] directly with the real autowired dependencies plus a trivial
     * [TaskExecutor] test double that always rejects -- the real pool config is untouched.
     */
    @Test
    fun `start marks the job SCAN_REJECTED when the executor rejects the task`() {
        seedPrices()
        val tenant = tenants.create("C-orch-rejected", "orch-rejected.test")
        val rejectingExecutor = TaskExecutor { throw RejectedExecutionException("pool exhausted (test double)") }
        val orchestratorWithRejectingExecutor = ScanOrchestrator(
            tenants, jobs, results, evidence, objectMapper, rosterStage, dormancyStage, rejectingExecutor, rejectingExecutor,
            failures, aiSeatStage, hygieneStage, forwardingStage, editionStage, leaverStage, addOnStage, adminLogStage, adminAccountStage, mailDnsStage, customerReportStage, recompute, securityReadStage,
        )

        val job = orchestratorWithRejectingExecutor.start(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client)

        assertThat(job.status).isEqualTo(ScanStatus.FAILED)
        assertThat(job.errorCode).isEqualTo("SCAN_REJECTED")
    }

    /**
     * The finding above covers the simpler `start(tenantId, thresholdDays, client)` overload
     * (used only by tests); [com.licencereclaim.api.ScanController.createScan] calls the OTHER
     * `start` overload -- the one that builds its own [com.licencereclaim.google.HttpGoogleWorkspaceClient]
     * via [ScanOrchestrator.buildHttpClient] -- which has its own, separate try/catch around
     * `executor.execute`. Same guarantee, the actual production entry point. The rejection
     * fires before [buildHttpClient]'s result is ever used to make a call, so the dummy
     * [RestClient]/token/customer-id arguments are never exercised.
     */
    @Test
    fun `the real client-building start overload also marks the job SCAN_REJECTED when the executor rejects`() {
        seedPrices()
        val tenant = tenants.create("C-orch-rejected-real", "orch-rejected-real.test")
        val rejectingExecutor = TaskExecutor { throw RejectedExecutionException("pool exhausted (test double)") }
        val orchestratorWithRejectingExecutor = ScanOrchestrator(
            tenants, jobs, results, evidence, objectMapper, rosterStage, dormancyStage, rejectingExecutor, rejectingExecutor,
            failures, aiSeatStage, hygieneStage, forwardingStage, editionStage, leaverStage, addOnStage, adminLogStage, adminAccountStage, mailDnsStage, customerReportStage, recompute, securityReadStage,
        )

        val job = orchestratorWithRejectingExecutor.start(
            tenantId = tenant.id,
            thresholdDays = FixtureDomain.THRESHOLD_DAYS,
            restClient = RestClient.builder().build(),
            accessToken = { "unused-token" },
            customerId = "C00000000",
        )

        assertThat(job.status).isEqualTo(ScanStatus.FAILED)
        assertThat(job.errorCode).isEqualTo("SCAN_REJECTED")
    }

    /**
     * **Contract changed with [ScanFailureWriter]** (README known gap 2). This test previously
     * asserted the opposite: that a failing delete still left the job FAILED. That behaviour
     * produced precisely the state the ordering was supposed to prevent -- a FAILED job with a
     * complete-looking result set still sitting behind it -- so the guarantee it encoded was
     * self-contradictory, not merely different.
     *
     * The mark and the delete now share one transaction, so a failing delete rolls the mark
     * back with it and the job is left in flight. That is deliberately the weaker-looking
     * outcome: an admin polls a little longer and [StaleJobReaper] sweeps the job within
     * [StaleJobReaper.STALE_AFTER], where the old behaviour left a permanently inconsistent
     * row that nothing would ever revisit. No exception escapes either way -- `runPipeline`
     * runs on a background thread nobody is watching.
     */
    @Test
    fun `failJob rolls the FAILED mark back rather than stranding a job with orphaned results`() {
        seedPrices()
        val tenant = tenants.create("C-orch-failjob-delete-throws", "orch-failjob-delete-throws.test")
        val empty = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = emptyMap(),
        )
        doThrow(RuntimeException("boom -- forced failure clearing result rows"))
            .whenever(results).deleteResults(any(), any())

        assertThatCode { orchestrator.runNow(tenant.id, 90, empty, FixtureDomain.TODAY) }.doesNotThrowAnyException()

        val job = jobs.latest(tenant.id)!!
        assertThat(job.status)
            .describedAs("the mark must roll back with the delete, leaving the job for the reaper")
            .isNotEqualTo(ScanStatus.FAILED)
        assertThat(job.errorCode).isNull()
        verify(results).deleteResults(tenant.id, job.id)
    }

    /**
     * The other half of the same guarantee: a failure recording FAILED itself must be logged,
     * not left to escape [ScanOrchestrator.runPipeline] -- which, on the [ScanOrchestrator.start]
     * path, runs on a background thread whose default uncaught-exception handling nobody is
     * watching. There is no FAILED end state to assert (the mark genuinely never landed, so
     * the job is left wherever [RosterStage.run] left it -- ROSTER_READY, since that stage
     * completes before [DormancyStage.run] throws); what this test proves is that the mark was
     * attempted, that the delete was correctly NOT attempted after it threw, and that neither
     * exception escaped the call.
     */
    @Test
    fun `failJob does not let a failure marking the job FAILED escape the pipeline`() {
        seedPrices()
        val tenant = tenants.create("C-orch-failjob-mark-throws", "orch-failjob-mark-throws.test")
        val empty = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = emptyMap(),
        )
        doThrow(RuntimeException("boom -- forced failure marking FAILED"))
            .whenever(jobs).markFailed(any(), any(), any(), any())

        assertThatCode { orchestrator.runNow(tenant.id, 90, empty, FixtureDomain.TODAY) }.doesNotThrowAnyException()

        val job = jobs.latest(tenant.id)!!
        verify(jobs).markFailed(eq(tenant.id), eq(job.id), eq("NO_USAGE_DATA"), any())
        // The delete is no longer reached: [ScanFailureWriter] marks first and deletes only
        // once the guarded UPDATE has claimed the row, so a throwing mark stops the sequence
        // before any evidence is touched. That ordering is the whole point of gap 2's fix.
        verify(results, never()).deleteResults(any(), any())
        assertThat(job.status).isNotEqualTo(ScanStatus.FAILED)
    }

    /**
     * Pre-launch audit 2026-10-02: a Postgres error message repeats the values it was writing
     * (emails, Google user ids), and the job stored `e.message` as its failure detail and logged
     * the whole exception. Only the type is kept, and the log names the type and where it was
     * thrown -- the same treatment AgentMessageSender gives the identical problem.
     */
    @Test
    fun `a failed scan stores and logs the exception type, never its message`() {
        seedPrices()
        val leak = "jane.doe@leak.test"
        val tenant = tenants.create("C-orch-leak", "orch-leak.test")
        val failing = object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun listUsers() = throw IllegalStateException(
                "duplicate key value violates unique constraint: ($leak, 1001234)", RuntimeException("cause: $leak"),
            )
        }
        val refused = object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun listUsers() = throw IllegalStateException(
                "wrapped for $leak", com.licencereclaim.google.GoogleCredentialRejectedException("refused for $leak"),
            )
        }
        val refusedTenant = tenants.create("C-orch-leak-auth", "orch-leak-auth.test")
        val appender = ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>().apply { start() }
        val root = org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as ch.qos.logback.classic.Logger
        val originalLevel = root.level
        root.level = ch.qos.logback.classic.Level.TRACE
        root.addAppender(appender)

        try {
            orchestrator.runNow(tenant.id, 90, failing, FixtureDomain.TODAY)
            orchestrator.runNow(refusedTenant.id, 90, refused, FixtureDomain.TODAY)
        } finally {
            root.detachAppender(appender)
            root.level = originalLevel
        }

        fun detail(tenantId: java.util.UUID) = jdbc.sql("select error_code, error_detail from scan_job where tenant_id = ?")
            .param(tenantId).query { rs, _ -> rs.getString(1) to rs.getString(2) }.single()
        assertThat(detail(tenant.id)).isEqualTo("SCAN_ERROR" to "IllegalStateException")
        assertThat(detail(refusedTenant.id)).isEqualTo("AUTH_FAILED" to "IllegalStateException")
        val logged = appender.list.joinToString("\n") { event ->
            event.formattedMessage + generateSequence(event.throwableProxy) { it.cause }.joinToString { it.message.orEmpty() }
        }
        assertThat(logged).contains("IllegalStateException").contains(tenant.id.toString()).doesNotContain(leak)
    }

    private fun countActivity(jobId: java.util.UUID): Int =
        jdbc.sql("select count(*) from seat_activity where scan_job_id = ?")
            .param(jobId).query(Int::class.java).single()

    @Test
    fun `the admin log stage throwing fails nothing, and the scan records the whole log unknown`() {
        seedPrices()
        val repo = org.mockito.Mockito.mock(com.licencereclaim.persistence.AdminLogRepository::class.java)
        val throwing = object : AdminLogStage(repo, org.mockito.Mockito.mock(com.licencereclaim.persistence.SeatRepository::class.java)) {
            override fun run(tenant: com.licencereclaim.persistence.Tenant, job: com.licencereclaim.persistence.ScanJob, client: com.licencereclaim.google.GoogleWorkspaceClient) {
                throw IllegalStateException("simulated bug in the admin log stage")
            }
        }
        val tenant = tenants.create("C-orch-adminlog-throws", "orch-adminlog-throws.test")
        val job = countingOrchestrator(com.licencereclaim.analytics.RecordingAnalytics(), adminLog = throwing).runNow(tenant.id, 90, FixtureDomain.client, FixtureDomain.TODAY)

        assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(results.verdicts(tenant.id, job.id)).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
        // mockito-kotlin's matchers (already used by RetentionSchedulerTest): Mockito's own return null into Kotlin's non-null parameters.
        org.mockito.kotlin.verify(repo).save(
            org.mockito.kotlin.eq(tenant.id), org.mockito.kotlin.eq(job.id),
            org.mockito.kotlin.argThat { fetched == false && unavailableReason == "ADMIN_LOG_STAGE_ERROR" },
            org.mockito.kotlin.eq(emptyList()),
        )
    }

    @Test
    fun `the admin account stage throwing fails nothing, and the scan records every admin unknown`() {
        seedPrices()
        val repo = org.mockito.Mockito.mock(com.licencereclaim.persistence.AdminAccountRepository::class.java)
        val throwing = object : AdminAccountStage(repo) {
            override fun run(tenant: com.licencereclaim.persistence.Tenant, job: com.licencereclaim.persistence.ScanJob, client: com.licencereclaim.google.GoogleWorkspaceClient, roster: Roster) {
                throw IllegalStateException("simulated bug in the admin account stage")
            }
        }
        val tenant = tenants.create("C-orch-admins-throws", "orch-admins-throws.test")
        val job = countingOrchestrator(com.licencereclaim.analytics.RecordingAnalytics(), adminAccount = throwing).runNow(tenant.id, 90, FixtureDomain.client, FixtureDomain.TODAY)

        assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(results.verdicts(tenant.id, job.id)).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
        org.mockito.kotlin.verify(repo).save(
            org.mockito.kotlin.eq(tenant.id), org.mockito.kotlin.eq(job.id),
            org.mockito.kotlin.eq(com.licencereclaim.persistence.AdminAccountScanRecord(false, "ADMIN_ACCOUNT_STAGE_ERROR")),
            org.mockito.kotlin.eq(emptyList()),
        )
    }

    @Test
    fun `the mail DNS stage throwing fails nothing, and the scan records every status unknown`() {
        seedPrices()
        val repo = org.mockito.Mockito.mock(com.licencereclaim.persistence.MailDnsRepository::class.java)
        val throwing = object : MailDnsStage(
            org.mockito.Mockito.mock(com.licencereclaim.dns.MailDnsResolver::class.java), repo, evidence,
            java.time.Clock.fixed(java.time.Instant.parse("2026-11-20T08:00:00Z"), java.time.ZoneOffset.UTC),
        ) {
            override fun run(tenant: com.licencereclaim.persistence.Tenant, job: com.licencereclaim.persistence.ScanJob) {
                throw IllegalStateException("simulated bug in the mail DNS stage")
            }
        }
        val tenant = tenants.create("C-orch-dns-throws", "orch-dns-throws.test")
        val job = countingOrchestrator(com.licencereclaim.analytics.RecordingAnalytics(), mailDns = throwing).runNow(tenant.id, 90, FixtureDomain.client, FixtureDomain.TODAY)

        assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(results.verdicts(tenant.id, job.id)).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
        org.mockito.kotlin.verify(repo).save(
            org.mockito.kotlin.eq(tenant.id), org.mockito.kotlin.eq(job.id),
            org.mockito.kotlin.argThat { !fetched && unavailableReason == "MAIL_DNS_STAGE_ERROR" && mx == null && spf == null && dmarc == null },
        )
    }

    @Test
    fun `the customer report stage throwing fails nothing, and the scan records both reads unknown`() {
        seedPrices()
        val repo = org.mockito.Mockito.mock(com.licencereclaim.persistence.CustomerReportRepository::class.java)
        val throwing = object : CustomerReportStage(repo) {
            override fun run(tenant: com.licencereclaim.persistence.Tenant, job: com.licencereclaim.persistence.ScanJob, client: com.licencereclaim.google.GoogleWorkspaceClient, reportDate: java.time.LocalDate) {
                throw IllegalStateException("simulated bug in the customer report stage")
            }
        }
        val tenant = tenants.create("C-orch-customer-throws", "orch-customer-throws.test")
        val job = countingOrchestrator(com.licencereclaim.analytics.RecordingAnalytics(), customerReport = throwing).runNow(tenant.id, 90, FixtureDomain.client, FixtureDomain.TODAY)

        assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(results.verdicts(tenant.id, job.id)).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
        org.mockito.kotlin.verify(repo).save(
            org.mockito.kotlin.eq(tenant.id), org.mockito.kotlin.eq(job.id),
            org.mockito.kotlin.eq(com.licencereclaim.persistence.CustomerReportRecord.unread("CUSTOMER_REPORT_STAGE_ERROR")),
            org.mockito.kotlin.eq(emptyList()),
        )
    }

    @Test
    fun `an admin's console work is never a use signal, a price or a verdict`() {
        seedPrices()
        val quiet = tenants.create("C-orch-adminlog-quiet", "orch-adminlog-quiet.test")
        val busy = tenants.create("C-orch-adminlog-busy", "orch-adminlog-busy.test")
        val at = java.time.Instant.now().minus(java.time.Duration.ofDays(2))
        val events = FixtureDomain.client.listUsers().take(40).mapIndexed { i, u ->
            com.licencereclaim.google.AdminLogEvent("$at|q$i|UNSUSPEND_USER|0", "UNSUSPEND_USER", com.licencereclaim.google.AdminLogGroup.ACCOUNTS, at,
                FixtureDomain.client.listUsers().first().primaryEmail, "USER", u.primaryEmail, null, null)
        }
        val client = object : com.licencereclaim.google.GoogleWorkspaceClient by FixtureDomain.client {
            override fun getAdminLogEvents(since: Map<com.licencereclaim.google.AdminLogGroup, java.time.Instant>) =
                com.licencereclaim.google.AdminLogListing.allRead(events)
        }
        val a = orchestrator.runNow(quiet.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val b = orchestrator.runNow(busy.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)

        fun summary(t: java.util.UUID, j: java.util.UUID) = results.verdicts(t, j).groupingBy { it.state to it.confidence }.eachCount() to
            results.savingsLines(t, j).sumOf { it.monthlyAmount?.minorUnits ?: 0L }
        assertThat(summary(busy.id, b.id)).isEqualTo(summary(quiet.id, a.id))
        assertThat(jobs.find(busy.id, b.id)!!.committedMonthlyMinor).isEqualTo(jobs.find(quiet.id, a.id)!!.committedMonthlyMinor)
        assertThat(jdbc.sql("select count(*) from admin_log_event where tenant_id = ?").param(busy.id).query(Int::class.java).single()).isEqualTo(40)
    }
}
