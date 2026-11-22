package com.licencereclaim.scan

import com.licencereclaim.analytics.FunnelAnalytics
import com.licencereclaim.analytics.FunnelEvent
import com.licencereclaim.billing.ScanBillingListener
import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.config.AsyncConfig
import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.dormancy.DormancyEngine
import com.licencereclaim.google.GoogleCredentialRejectedException
import com.licencereclaim.google.GooglePermissionDeniedException
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.HttpGoogleWorkspaceClient
import com.licencereclaim.google.NoUsageDataException
import com.licencereclaim.google.RawResponseRecorder
import com.licencereclaim.google.RecordingGoogleWorkspaceClient
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.JobNoLongerInFlightException
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanTrigger
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.task.TaskExecutor
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * Drives one scan end to end: create the job, run the roster stage, then the dormancy stage,
 * and land the job in whatever terminal status the result earns.
 *
 * [start] and [runNow] both funnel through [runPipeline] -- the only difference between them
 * is whether that call happens on [executor] (so the caller gets the QUEUED job back
 * immediately and polls) or inline on the calling thread (so a test can assert on the
 * finished job without racing a background thread). There is exactly one pipeline
 * implementation; nothing about status transitions, error codes or persistence is
 * duplicated between the two entry points.
 *
 * [runPipeline] hands [roster] and [dormancy] the same client instance -- Task 15 fix round 2,
 * finding 1 -- so every Google call either stage makes, Directory/Licensing as much as
 * Reports, lands in `scan_evidence`. [RosterStage.run]'s [RosterResult.roster] is then reused
 * for [DormancyStage.run] rather than re-fetched, so a scan reads the roster from Google once.
 *
 * There are two ways evidence gets recorded, and [runPipeline] picks exactly one per call
 * (never both -- that would double every evidence row):
 *
 *  - The production path ([start] with Google credentials, via [buildHttpClient]) constructs
 *    an [HttpGoogleWorkspaceClient] with a [RawResponseRecorder] wired to [evidence] using the
 *    job id that now exists. That recorder captures Google's literal response body and its
 *    *real* HTTP status -- a 404 "not landed yet", a 429, a 500 -- once per HTTP response,
 *    including every retried attempt. [runPipeline] recognises this case (`client is
 *    HttpGoogleWorkspaceClient`) and does NOT additionally wrap it in
 *    [RecordingGoogleWorkspaceClient]: that decorator only records the *parsed* domain object
 *    on success and hardcodes `http_status = 200` for every row (it has no way to see the real
 *    status -- [GoogleWorkspaceClient] never surfaces one). Wrapping both would duplicate every
 *    row while making the raw one look redundant; recording only the raw one is strictly more
 *    evidence, not less, so the parsed-view wrap is dropped for this path.
 *  - Every other caller (fakes/fixtures in tests, and [start]/[runNow]'s `client:
 *    GoogleWorkspaceClient` overload) has no raw HTTP response to hand over at all -- a
 *    [com.licencereclaim.google.FakeGoogleWorkspaceClient] never made an HTTP call in the
 *    first place. For that path [runPipeline] still wraps in [RecordingGoogleWorkspaceClient],
 *    exactly as before, so the fixture/test path keeps recording *something* traceable rather
 *    than nothing.
 */
@Component
class ScanOrchestrator(
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val results: ScanResultRepository,
    private val evidence: EvidenceRepository,
    private val objectMapper: ObjectMapper,
    private val roster: RosterStage,
    private val dormancy: DormancyStage,
    @Qualifier(AsyncConfig.BEAN_NAME) private val executor: TaskExecutor,
    /** Scheduled rescans run here, never on [executor], which admins' own scans wait for (B12). */
    @Qualifier(AsyncConfig.MONITORING_BEAN_NAME) private val monitoringExecutor: TaskExecutor,
    private val failures: ScanFailureWriter,
    private val aiSeats: AiSeatStage,
    private val hygiene: HygieneStage,
    private val forwarding: ForwardingStage,
    private val edition: EditionStage,
    private val leaver: LeaverStage,
    private val addOns: AddOnStage,
    private val adminLog: AdminLogStage,
    private val adminAccount: AdminAccountStage,
    private val mailDns: MailDnsStage,
    private val customerReport: CustomerReportStage,
    private val recompute: SavingsRecomputeService,
    /** Settings audit spec §1-§2: after the admin log, isolated like it; off for a tenant, it asks and stores nothing. */
    private val securityReads: SecurityReadStage,
    /** See [failUnfinishedScansOnShutdown]. After the web server's own graceful drain, and inside
     *  the host's stop timeout: `stop_grace_period: 90s` on Lightsail (docker-compose.yml), 120 s
     *  on ECS. */
    @Value("\${scan.shutdown-grace:PT60S}") private val shutdownGrace: Duration = Duration.ofSeconds(60),
    /** A domain's first scan is the funnel's last step ([recordFirstScan]). */
    private val analytics: FunnelAnalytics = FunnelAnalytics.NONE,
    /** Where a scan's default date comes from: [BusinessCalendar.reportDay], Google's UTC day. */
    private val calendar: BusinessCalendar = BusinessCalendar(),
    /** Billing (spec §3): a paying domain's price follows its size from the next renewal. */
    private val billingListener: ScanBillingListener = ScanBillingListener.NONE,
    /** The agent's findings and proposals (spec §2.1). */
    private val finishedListener: ScanFinishedListener = ScanFinishedListener.NONE,
    /**
     * Batch 1 review 1: a security-read grant made while this scan ran could not be read by it (its token was minted before);
     * the scan asks for one more once it has finished. Lazy: the starter reaches back to this orchestrator.
     */
    @org.springframework.context.annotation.Lazy private val followUps: GrantScanStarter = GrantScanStarter.NONE,
    /** Drive sharing spec §7.1: the last stage, isolated like the rest; off for a tenant, never entered. Null: not wired (a test). */
    private val driveSharing: DriveSharingStage? = null,
    /** Token log spec §6: after the security reads, before the Drive read; off for a tenant, never entered. Null: not wired (a test). */
    private val tokenLog: TokenLogStage? = null,
    /** Alert center spec §7: after the token log, before the Drive read; off for a tenant, never entered. Null: not wired (a test). */
    private val alertCenter: AlertCenterStage? = null,
    /** Mobile devices spec §2: after the token log, before the Drive read; off for a tenant, never entered. Null: not wired (a test). */
    private val mobileDevices: MobileDeviceStage? = null,
    /** Groups audit spec §6: after the token log, before the Drive read; off for a tenant, never entered. Null: not wired (a test). */
    private val groupsAudit: GroupsAuditStage? = null,
) {
    private val log = LoggerFactory.getLogger(ScanOrchestrator::class.java)

    /**
     * Async: returns the QUEUED job immediately; the pipeline runs on [executor]. If the
     * executor itself rejects the task -- the pool is bounded, so this can happen under load,
     * and it happens *after* [jobs.create] has already persisted a QUEUED row -- the job is
     * marked FAILED synchronously, right here, before returning, rather than being left
     * QUEUED forever while a caller polls a job nothing will ever advance.
     */
    fun start(
        tenantId: UUID,
        thresholdDays: Int,
        client: GoogleWorkspaceClient,
        // Defaulted to the calendar's report day, exactly as production wants, and the same
        // idiom [runNow] already uses. It exists so a caller can pin the date: without it this
        // was the ONLY path whose sample window could not be fixed, and a test driving it
        // against a date-pinned fixture passed until the calendar moved past the fixture's
        // data and then failed every run -- a time bomb, not a flake.
        today: LocalDate = calendar.reportDay(),
    ): ScanJob {
        requireValidThreshold(thresholdDays)
        requireTenant(tenantId)
        val job = jobs.create(tenantId, thresholdDays)
        val tenant = requireTenant(tenantId)
        try {
            submit(executor, tenant, job, client, today)
        } catch (e: RejectedExecutionException) {
            log.error("scan {} for tenant {} rejected by the executor", job.id, tenant.id, e)
            failJob(tenant, job, "SCAN_REJECTED", e.message)
            return jobs.find(tenantId, job.id) ?: job
        }
        return job
    }

    /**
     * Starts a scan unconditionally (no in-flight check: production callers go through
     * [startIfIdle], which refuses a second concurrent scan for the tenant; this is for tests
     * and fixtures). Builds the [HttpGoogleWorkspaceClient] itself, here, rather than taking a
     * pre-built one, because the job id its [RawResponseRecorder] needs to write real evidence
     * does not exist until [jobs.create] has run. See the class KDoc for why that recorder is
     * wired here instead of the client being handed a no-op default (it used to be built one
     * layer up, with no recorder at all, so `scan_evidence` held only
     * [RecordingGoogleWorkspaceClient]'s parsed view -- and a hardcoded `200` -- of a live domain).
     */
    fun start(
        tenantId: UUID,
        thresholdDays: Int,
        restClient: RestClient,
        accessToken: () -> String,
        customerId: String,
        // Defaulted to null -- [HttpGoogleWorkspaceClient] then falls back to the real Google
        // hosts, exactly as production wants. Only a test (pointing at MockWebServer instead
        // of the network) ever supplies these.
        adminBaseUrl: String? = null,
        licensingBaseUrl: String? = null,
        // Same reason as the other overload's `today`.
        today: LocalDate = calendar.reportDay(),
    ): ScanJob {
        requireValidThreshold(thresholdDays)
        requireTenant(tenantId)
        val job = jobs.create(tenantId, thresholdDays)
        val tenant = requireTenant(tenantId)
        val client = buildHttpClient(restClient, accessToken, customerId, tenant.id, job.id, adminBaseUrl, licensingBaseUrl)
        try {
            submit(executor, tenant, job, client, today)
        } catch (e: RejectedExecutionException) {
            log.error("scan {} for tenant {} rejected by the executor", job.id, tenant.id, e)
            failJob(tenant, job, "SCAN_REJECTED", e.message)
            return jobs.find(tenantId, job.id) ?: job
        }
        return job
    }

    /** What [startIfIdle] did: started a new job, or found one already running for the tenant. */
    sealed interface StartOutcome {
        data class Started(val job: ScanJob) : StartOutcome
        data class Busy(val inFlight: ScanJob) : StartOutcome
    }

    /**
     * Starts a scan unless one is already running for this tenant. The monitoring sweep comes
     * through here, so it never adds a second concurrent scan (docs/FEATURES.md, Batch 4
     * feature 2). Since decision D2 (2026-09-27) an admin's click comes through here too, so a
     * `force` or a different threshold while a scan runs is refused rather than run alongside
     * it. [clientFor] receives the new job, because a real
     * client's evidence recorder needs the job id -- see [httpClientFor].
     */
    fun startIfIdle(
        tenantId: UUID,
        thresholdDays: Int,
        trigger: ScanTrigger,
        clientFor: (ScanJob) -> GoogleWorkspaceClient,
        today: LocalDate = calendar.reportDay(),
    ): StartOutcome {
        requireValidThreshold(thresholdDays)
        requireTenant(tenantId)
        // A running scan can finish between "busy" and "which one": if it has, try once more.
        val job = jobs.createIfIdle(tenantId, thresholdDays, trigger)
            ?: jobs.inFlight(tenantId)?.let { return StartOutcome.Busy(it) }
            ?: jobs.createIfIdle(tenantId, thresholdDays, trigger)
            ?: return StartOutcome.Busy(jobs.inFlight(tenantId) ?: error("tenant $tenantId stayed busy with no scan in flight"))
        val tenant = requireTenant(tenantId)
        try {
            val client = clientFor(job)
            val pool = if (trigger == ScanTrigger.SCHEDULED) monitoringExecutor else executor
            submit(pool, tenant, job, client, today)
        } catch (e: RejectedExecutionException) {
            log.error("scan {} for tenant {} rejected by the executor", job.id, tenant.id, e)
            failJob(tenant, job, "SCAN_REJECTED", e.message)
            return StartOutcome.Started(jobs.find(tenantId, job.id) ?: job)
        }
        return StartOutcome.Started(job)
    }

    /** The production client factory for [startIfIdle]: a real Google client whose raw
     *  evidence is recorded under the job it is given. */
    fun httpClientFor(
        restClient: RestClient,
        accessToken: () -> String,
        customerId: String,
    ): (ScanJob) -> GoogleWorkspaceClient = { job ->
        buildHttpClient(restClient, accessToken, customerId, job.tenantId, job.id)
    }

    /**
     * Admin-log poll spec (2026-11-21) §2.3, ruling 861: the client the daily admin-log read uses. Its responses are recorded
     * under [baseJobId], a finished scan, with [POLL_EVIDENCE_PREFIX] before each endpoint, so the scan's own evidence links
     * never show them; and with no heartbeat, which a finished scan would refuse.
     */
    fun pollClientFor(restClient: RestClient, accessToken: () -> String, customerId: String, tenantId: UUID, baseJobId: UUID): GoogleWorkspaceClient =
        pollClient(restClient, accessToken, customerId, RawResponseRecorder { api, endpoint, params, body, status ->
            evidence.record(tenantId, baseJobId, api, POLL_EVIDENCE_PREFIX + endpoint, params, body, status)
        })

    /** Builds the one [HttpGoogleWorkspaceClient] a real scan uses, with its
     *  [RawResponseRecorder] writing to [evidence] under this exact job -- see the class KDoc
     *  for why this must happen after [jobs.create], not in [com.licencereclaim.api.ScanController]. */
    private fun buildHttpClient(
        restClient: RestClient,
        accessToken: () -> String,
        customerId: String,
        tenantId: UUID,
        jobId: UUID,
        adminBaseUrl: String? = null,
        licensingBaseUrl: String? = null,
    ): HttpGoogleWorkspaceClient {
        val rawRecorder = RawResponseRecorder { api, endpoint, params, body, status ->
            evidence.record(tenantId, jobId, api, endpoint, params, body, status)
            heartbeat(tenantId, jobId)
        }
        return HttpGoogleWorkspaceClient(
            restClient = restClient,
            accessToken = accessToken,
            customerId = customerId,
            rawRecorder = rawRecorder,
            adminBaseUrl = adminBaseUrl ?: HttpGoogleWorkspaceClient.DEFAULT_ADMIN_BASE_URL,
            licensingBaseUrl = licensingBaseUrl ?: HttpGoogleWorkspaceClient.DEFAULT_LICENSING_BASE_URL,
        )
    }

    /** Synchronous: runs the whole pipeline inline and returns the job in its final status.
     *  For tests, and for any caller that genuinely wants to block on the result. */
    fun runNow(
        tenantId: UUID,
        thresholdDays: Int,
        client: GoogleWorkspaceClient,
        today: LocalDate = calendar.reportDay(),
    ): ScanJob {
        requireValidThreshold(thresholdDays)
        requireTenant(tenantId)
        val job = jobs.create(tenantId, thresholdDays)
        val tenant = requireTenant(tenantId)
        runPipeline(tenant, job, client, today)
        return jobs.find(tenantId, job.id)!!
    }

    /**
     * Read before the job exists, so a missing tenant creates no job row; and read again after,
     * for the pipeline to use (audit 2026-10-10, finding 3). From the moment the job is in flight
     * a currency change is refused under the tenant lock
     * ([SavingsRecomputeService.changeCurrency]), so only a read taken after creation is
     * guaranteed to be the currency the scan's figures are labelled with when it saves them.
     */
    private fun requireTenant(tenantId: UUID): Tenant =
        tenants.find(tenantId) ?: error("no tenant $tenantId")

    /**
     * Rejects an out-of-range threshold before a job row -- or a single Google call -- ever
     * exists (finding 4). The only other check on this value lives inside
     * [DormancyEngine.judge], by which point a job would already have been created and a full
     * roster already fetched, and the caller would see a generic SCAN_ERROR on a failed job
     * rather than a synchronously rejected request.
     */
    private fun requireValidThreshold(thresholdDays: Int) {
        require(thresholdDays in DormancyEngine.MIN_THRESHOLD_DAYS..DormancyEngine.MAX_THRESHOLD_DAYS) {
            "thresholdDays must be between ${DormancyEngine.MIN_THRESHOLD_DAYS} and " +
                "${DormancyEngine.MAX_THRESHOLD_DAYS}, was $thresholdDays"
        }
    }

    /**
     * Stamps progress after every Google response this scan records (audit B13). Stamping only
     * between stages let one long stage -- many sampled dates, many Gemini holders -- outlast
     * [StaleJobReaper]'s threshold while it was working. A job already reaped stops right here,
     * before its next Google call, rather than at the next stage boundary.
     */
    private fun heartbeat(tenantId: UUID, jobId: UUID) {
        if (!jobs.recordProgress(tenantId, jobId)) throw JobNoLongerInFlightException(jobId)
    }

    /** Scans this JVM has handed to an executor and not yet seen finish: job id -> tenant id. */
    private val running = ConcurrentHashMap<UUID, UUID>()

    private fun submit(pool: TaskExecutor, tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, today: LocalDate) {
        running[job.id] = tenant.id
        try {
            pool.execute {
                try {
                    runPipeline(tenant, job, client, today)
                } finally {
                    running.remove(job.id)
                }
            }
        } catch (e: RejectedExecutionException) {
            running.remove(job.id)
            throw e
        }
    }

    /**
     * A deploy or restart used to strand every scan this JVM was running at QUEUED or
     * ROSTER_READY until [StaleJobReaper] swept it 30-35 minutes later. Meanwhile the tenant
     * could not start another (one scan at a time), and an admin who opened the app was handed
     * that dead job to poll.
     *
     * On shutdown the executors stop taking work and get [shutdownGrace] to finish what they
     * have -- most scans take well under a minute. Whatever is still unfinished is then marked
     * [StaleJobReaper.ERROR_CODE] at once, exactly as the reaper would, so the next request
     * after the restart starts a fresh scan. A pipeline thread still running after that stops
     * at its next progress check, which sees the job is no longer in flight.
     *
     * Only jobs *this* JVM started are touched, so a second instance's scans (a rolling
     * deploy) are never failed by the one going away.
     */
    @PreDestroy
    fun failUnfinishedScansOnShutdown() {
        val deadline = System.nanoTime() + shutdownGrace.toNanos()
        listOf(executor, monitoringExecutor).filterIsInstance<ThreadPoolTaskExecutor>().forEach { it.threadPoolExecutor.shutdown() }
        listOf(executor, monitoringExecutor).filterIsInstance<ThreadPoolTaskExecutor>().forEach {
            it.threadPoolExecutor.awaitTermination((deadline - System.nanoTime()).coerceAtLeast(0), TimeUnit.NANOSECONDS)
        }
        running.forEach { (jobId, tenantId) ->
            try {
                if (failures.failAndClear(tenantId, jobId, StaleJobReaper.ERROR_CODE, "interrupted by a server restart")) {
                    log.warn("scan {} for tenant {} was interrupted by shutdown; marked {}", jobId, tenantId, StaleJobReaper.ERROR_CODE)
                }
            } catch (e: Exception) {
                log.error("could not mark interrupted scan {} for tenant {}; the reaper will", jobId, tenantId, e)
            }
        }
    }

    private fun runPipeline(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, today: LocalDate) {
        // A job can be reaped while it waits in the executor queue, or between stages while it
        // runs; the reaper cannot stop this thread. Each check both stamps progress (what keeps
        // the reaper off a slow but live job) and stops the pipeline once the job is terminal,
        // so it never spends Google quota or writes results behind a FAILED status.
        fun stillInFlight(stage: String): Boolean =
            jobs.recordProgress(tenant.id, job.id).also {
                if (!it) log.warn("scan {} for tenant {} is no longer in flight; stopping before {}", job.id, tenant.id, stage)
            }

        // The job is "started" only now, when a thread has it (audit 2026-10-10, finding 1):
        // until this stamp the reaper treats it as waiting, not abandoned, and an admin's scan
        // may supersede it if it is a scheduled one -- in which case this finds it terminal.
        if (!jobs.markPickedUp(tenant.id, job.id)) {
            log.warn("scan {} for tenant {} is no longer in flight; not starting it", job.id, tenant.id)
            return
        }
        try {
            // See the class KDoc: an HttpGoogleWorkspaceClient already recorded its own raw
            // evidence (built by buildHttpClient, wired to this exact job) as each HTTP call
            // happened -- wrapping it again here would duplicate every row. Anything else
            // (a fake, a fixture) has no raw response to have recorded, so it still gets
            // wrapped in the parsed-view recorder, same as before this fix.
            val recording = if (client is HttpGoogleWorkspaceClient) {
                client
            } else {
                RecordingGoogleWorkspaceClient(client, evidence, tenant.id, job.id, objectMapper) { heartbeat(tenant.id, job.id) }
            }
            // Batch 1 review 1: what the token can carry, before its first request (null: the security reads are off here).
            val securityScopes = try { securityReads.scopesAtStart(tenant) } catch (e: Exception) { log.warn("scan {} tenant {}: granted scopes unreadable: {}", job.id, tenant.id, describe(e)); null }
            // Alert center spec §7, ruling 919: the same for `apps.alerts` (null: the alert read is off here, or not wired).
            val alertScopes = alertCenter?.let { stage ->
                try { stage.scopesAtStart(tenant) } catch (e: Exception) { log.warn("scan {} tenant {}: granted scopes unreadable for the alert read: {}", job.id, tenant.id, describe(e)); null }
            }
            // Mobile devices spec §7 (ruling 1020): the device scope on this scan's token, read before its first request (null: off).
            val deviceStage = mobileDevices
            val deviceScopes = if (deviceStage == null) null else try { deviceStage.scopesAtStart(tenant) } catch (e: Exception) { log.warn("scan {} tenant {}: granted scopes unreadable for the device read: {}", job.id, tenant.id, describe(e)); null }
            // Groups audit spec §6: the same for the groups scopes (null: the groups audit is off here, or not wired).
            val groupScopes = try { groupsAudit?.scopesAtStart(tenant) } catch (e: Exception) { log.warn("scan {} tenant {}: granted scopes unreadable: {}", job.id, tenant.id, describe(e)); null }
            val rosterResult = roster.run(tenant, job, recording, today)
            // DormancyStage.run persists sampledDates/fetchedDates itself, inside
            // ScanResultRepository.saveScanResults's own transaction, alongside the verdicts
            // they describe -- see that method's KDoc (Task 19 fix round 3) for why a separate,
            // later write from here was a bug: it left a window where a request could observe
            // committed verdicts sitting behind still-null date columns.
            val result = dormancy.run(tenant, job, recording, today, rosterResult.roster)
            if (!stillInFlight("the AI seat view")) return

            // The AI seat view is independent of the licence scan and must never be able to
            // fail it or move its figure: its own failure is recorded as "could not check" and
            // the scan carries on to COMPLETE/PARTIAL exactly as before. Runs before
            // markFinished, so a finished scan always has an AI outcome recorded -- the AI view
            // never has to guess whether it is still pending.
            try {
                aiSeats.run(tenant, job, recording, today, rosterResult.roster)
            } catch (e: JobNoLongerInFlightException) {
                throw e
            } catch (e: Exception) {
                log.warn("AI seat view for scan {} tenant {} could not be built: {}", job.id, tenant.id, describe(e))
                runCatching { aiSeats.recordUnavailable(tenant, job, "AI_STAGE_ERROR") }
            }

            // Account hygiene: the same isolation, read on the date the verdicts were measured.
            if (!stillInFlight("account hygiene")) return
            try {
                hygiene.run(tenant, job, recording, result.snapshotDate, rosterResult.roster)
            } catch (e: JobNoLongerInFlightException) {
                throw e
            } catch (e: Exception) {
                log.warn("hygiene view for scan {} tenant {} could not be built: {}", job.id, tenant.id, describe(e))
                runCatching { hygiene.recordUnavailable(tenant, job, "HYGIENE_STAGE_ERROR", result.snapshotDate) }
            }

            // Mail forwarded outside the domain: the same isolation; a failure is "could not check".
            if (!stillInFlight("mail forwarding")) return
            try {
                forwarding.run(tenant, job, recording, today)
            } catch (e: JobNoLongerInFlightException) {
                throw e
            } catch (e: Exception) {
                log.warn("forwarding view for scan {} tenant {} could not be built: {}", job.id, tenant.id, describe(e))
                runCatching { forwarding.recordUnavailable(tenant, job, "FORWARDING_STAGE_ERROR", today) }
            }

            // The edition check's facts (storage, Vault): the same isolation; unknown stays unknown.
            if (!stillInFlight("edition facts")) return
            try {
                edition.run(tenant, job, recording, result.snapshotDate, today)
            } catch (e: JobNoLongerInFlightException) {
                throw e
            } catch (e: Exception) {
                log.warn("edition facts for scan {} tenant {} could not be read: {}", job.id, tenant.id, describe(e))
                runCatching { edition.recordUnavailable(tenant, job, "EDITION_STAGE_ERROR") }
            }

            // The storage of suspended accounts that hold a licence: the same isolation. A failure stores no rows, and no row is unknown.
            if (!stillInFlight("leaver storage")) return
            try {
                leaver.run(tenant, job, recording, result.snapshotDate, rosterResult.roster)
            } catch (e: JobNoLongerInFlightException) {
                throw e
            } catch (e: Exception) {
                log.warn("leaver storage for scan {} tenant {} could not be read: {}", job.id, tenant.id, describe(e))
            }

            // Every other licence product (spec 2026-11-19 §3): the same isolation, so it can never fail a scan or move its
            // figure. A failure is recorded as "could not check" (ruling 175).
            if (!stillInFlight("add-on licences")) return
            try {
                addOns.run(tenant, job, recording, today, rosterResult.roster)
            } catch (e: JobNoLongerInFlightException) {
                throw e
            } catch (e: Exception) {
                log.warn("add-on licences for scan {} tenant {} could not be read: {}", job.id, tenant.id, describe(e))
                runCatching { addOns.recordUnavailable(tenant, job, "ADDON_STAGE_ERROR") }
            }

            // Google's admin audit log (spec 2026-11-19 admin log §1.7): the same isolation; a failure is the whole log unknown.
            if (!stillInFlight("admin log")) return
            try {
                adminLog.run(tenant, job, recording)
            } catch (e: JobNoLongerInFlightException) {
                throw e
            } catch (e: Exception) {
                log.warn("admin log for scan {} tenant {} could not be read: {}", job.id, tenant.id, describe(e))
                runCatching { adminLog.recordUnavailable(tenant, job, "ADMIN_LOG_STAGE_ERROR") }
            }

            // How the admin accounts are protected (spec 2026-11-20 §1, §2, ruling 435): the same isolation.
            if (!stillInFlight("admin accounts")) return
            try {
                adminAccount.run(tenant, job, recording, rosterResult.roster)
            } catch (e: JobNoLongerInFlightException) {
                throw e
            } catch (e: Exception) {
                log.warn("admin accounts for scan {} tenant {} could not be read: {}", job.id, tenant.id, describe(e))
                runCatching { adminAccount.recordUnavailable(tenant, job, "ADMIN_ACCOUNT_STAGE_ERROR") }
            }

            // The primary domain's public mail DNS (spec 2026-11-20 §3, ruling 435): the same isolation; a failure is every status unknown.
            if (!stillInFlight("mail DNS")) return
            try {
                mailDns.run(tenant, job)
            } catch (e: JobNoLongerInFlightException) {
                throw e
            } catch (e: Exception) {
                log.warn("mail DNS for scan {} tenant {} could not be read: {}", job.id, tenant.id, describe(e))
                runCatching { mailDns.recordUnavailable(tenant, job, "MAIL_DNS_STAGE_ERROR") }
            }

            // The customer report's storage bands and app list (spec 2026-11-20 §6, §7, ruling 435): the same isolation.
            if (!stillInFlight("customer report")) return
            try {
                customerReport.run(tenant, job, recording, result.snapshotDate)
            } catch (e: JobNoLongerInFlightException) {
                throw e
            } catch (e: Exception) {
                log.warn("customer report for scan {} tenant {} could not be read: {}", job.id, tenant.id, describe(e))
                runCatching { customerReport.recordUnavailable(tenant, job, "CUSTOMER_REPORT_STAGE_ERROR") }
            }

            // The settings, org units and admin roles (settings audit spec §1.2, ruling 512): the same isolation; a failure is
            // the whole read unknown, never "fine", and nothing here touches a verdict, a price or a total.
            // Only with the gate on: off, the stage would ask and store nothing, and the scan must be what it was (Batch 1 review 4).
            if (securityScopes != null) {
                if (!stillInFlight("security reads")) return
                try {
                    securityReads.run(tenant, job, recording, result.snapshotDate, rosterResult.roster, securityScopes)
                } catch (e: JobNoLongerInFlightException) {
                    throw e
                } catch (e: Exception) {
                    log.warn("security reads for scan {} tenant {} could not be read: {}", job.id, tenant.id, describe(e))
                    runCatching { securityReads.recordUnavailable(tenant, job) }
                }
            }

            // Google's token log (token log spec 2026-11-21 §6, ruling 825): the same isolation; a failure is the whole read unknown,
            // never "nobody asked". Only with the gate on: off, the stage is not entered and the scan is exactly what it was (ruling 817).
            val token = tokenLog
            if (token != null && runCatching { token.enabled(tenant) }.getOrDefault(false)) {
                if (!stillInFlight("token log")) return
                try {
                    token.run(tenant, job, recording)
                } catch (e: JobNoLongerInFlightException) {
                    throw e
                } catch (e: Exception) {
                    log.warn("token log for scan {} tenant {} could not be read: {}", job.id, tenant.id, describe(e))
                    runCatching { token.recordUnavailable(tenant, job, TokenLogStage.STAGE_ERROR) }
                }
            }

            // Google's alerts (alert center spec 2026-11-21 §7): the same isolation; a failure is the whole read unknown, never "no
            // alerts". Only with the gate on: off, the stage is not entered and the scan is exactly what it was (ruling 900).
            val alerts = alertCenter
            if (alerts != null && alertScopes != null) {
                if (!stillInFlight("alert center")) return
                try {
                    alerts.run(tenant, job, recording, alertScopes)
                } catch (e: JobNoLongerInFlightException) {
                    throw e
                } catch (e: Exception) {
                    log.warn("alert center for scan {} tenant {} could not be read: {}", job.id, tenant.id, describe(e))
                    runCatching { alerts.recordUnavailable(tenant, job, AlertCenterStage.STAGE_ERROR) }
                }
            }

            // Phones and tablets (mobile devices spec 2026-11-21 §2, ruling 1022): the same isolation; a failure is the whole read
            // unknown, never "no devices". Only with the gate on: off, the stage is not entered and the scan is exactly what it was.
            if (deviceStage != null && deviceScopes != null) {
                if (!stillInFlight("mobile devices")) return
                try {
                    deviceStage.run(tenant, job, recording, rosterResult.roster, deviceScopes)
                } catch (e: JobNoLongerInFlightException) {
                    throw e
                } catch (e: Exception) {
                    log.warn("mobile devices for scan {} tenant {} could not be read: {}", job.id, tenant.id, describe(e))
                    runCatching { deviceStage.recordUnavailable(tenant, job, MobileDeviceStage.STAGE_ERROR) }
                }
            }

            // The groups (groups audit spec 2026-11-21 §6): the same isolation; a failure is the whole read unknown, never "no group
            // open". Only with the gate on: off, the stage is not entered and the scan is exactly what it was (ruling 950).
            val groups = groupsAudit
            if (groups != null && groupScopes != null) {
                if (!stillInFlight("groups audit")) return
                try {
                    groups.run(tenant, job, recording, rosterResult.roster, groupScopes)
                } catch (e: JobNoLongerInFlightException) {
                    throw e
                } catch (e: Exception) {
                    log.warn("groups audit for scan {} tenant {} could not be read: {}", job.id, tenant.id, describe(e))
                    runCatching { groups.recordUnavailable(tenant, job, groupScopes) }
                }
            }

            // Google's Drive log (drive sharing spec 2026-11-21 §7.1, ruling 675): last, because it is the longest read and nothing
            // waits on it; the same isolation, and a failure is the whole read unknown, never "nothing shared". Only with the gate
            // on: off, the stage is not entered, no heartbeat is spent and the scan is exactly what it was (ruling 676).
            val drive = driveSharing
            if (drive != null && runCatching { drive.enabled(tenant) }.getOrDefault(false)) {
                if (!stillInFlight("drive sharing")) return
                try {
                    drive.run(tenant, job, recording, rosterResult.roster, drive.driveUse(tenant, job))
                } catch (e: JobNoLongerInFlightException) {
                    throw e
                } catch (e: Exception) {
                    log.warn("drive sharing for scan {} tenant {} could not be read: {}", job.id, tenant.id, describe(e))
                    runCatching { drive.recordUnavailable(tenant, job, DriveSharingStage.STAGE_ERROR) }
                }
            }

            // COMPLETE requires every sampled date to have been fetched with every application
            // landed; a missing or partly landed date is PARTIAL, never silently promoted to
            // COMPLETE. This is exactly the completeDates-vs-sampledDates comparison
            // DormancyEngine itself uses to decide Confidence.DEGRADED per verdict, applied here
            // at the job level.
            val status = if (result.completeDates.containsAll(result.sampledDates)) {
                ScanStatus.COMPLETE
            } else {
                ScanStatus.PARTIAL
            }
            // This scan loaded its prices when it started; an override the admin declared since
            // then must still reach its figures before they are published. Under the tenant lock,
            // with the tenant read again there, so every figure is priced and labelled in one
            // currency (audit 2026-10-10, finding 3).
            recompute.repriceFinishing(tenant.id, job.id, today)
            if (!jobs.markFinished(tenant.id, job.id, status, result.snapshotDate)) {
                // Reaped or failed by the shutdown hook after the last stage saved: its results are
                // already cleared, and a FAILED job must not reach the agent or count as a first scan.
                log.warn("scan {} for tenant {} was failed while finishing; its results were discarded", job.id, tenant.id)
                return
            }
            // Never throws and never alters the scan: the hook swallows its own errors.
            runCatching { jobs.find(tenant.id, job.id) }.getOrNull()?.let { finishedListener.scanFinished(tenant.id, it) }
            // Never fails or changes a finished scan: the listener swallows its own errors.
            runCatching { billingListener.scanFinished(tenant.id) }
            // Batch 1 review 1, ruling 538: a read scope granted while this scan ran was not on its token; one more scan reads it.
            val securityGrantSince = securityScopes != null && runCatching { securityReads.grantedSince(tenant, securityScopes) }.getOrDefault(false)
            // Alert center spec §7, ruling 919: likewise for `apps.alerts`.
            val alertGrantSince = alertScopes != null && runCatching { alertCenter?.grantedSince(tenant, alertScopes) == true }.getOrDefault(false)
            // Mobile devices ruling 1020: likewise for the device scope.
            val deviceGrantSince = deviceStage != null && deviceScopes != null && runCatching { deviceStage.grantedSince(tenant, deviceScopes) }.getOrDefault(false)
            // Groups audit ruling 971: likewise for the two groups scopes.
            val groupsGrantSince = groupScopes != null && runCatching { groupsAudit?.grantedSince(tenant, groupScopes) == true }.getOrDefault(false)
            if (securityGrantSince || alertGrantSince || deviceGrantSince || groupsGrantSince) {
                log.info("scan {} tenant {}: a read grant arrived during the scan; asking for one more", job.id, tenant.id)
                runCatching { followUps.startAfterGrant(tenant.id) }
            }
            recordFirstScan(tenant, job, null)
        } catch (e: JobNoLongerInFlightException) {
            // Reaped mid-stage; DormancyStage's save refused to write behind the failure.
            log.warn("scan {} for tenant {} was reaped while running; its results were discarded", job.id, tenant.id)
        } catch (e: NoUsageDataException) {
            // The single most dangerous failure mode this batch guards against: an empty
            // report must never be read as "no activity". Fails the job outright and, because
            // DormancyStage never reaches its persistence calls when calculate() throws, no
            // dormancy_verdict row exists for this job either.
            log.warn("scan {} for tenant {} failed: no usage data", job.id, tenant.id, e)
            failJob(tenant, job, "NO_USAGE_DATA", e.message)
        } catch (e: Exception) {
            // Neither the message nor the stack trace is stored or logged (pre-launch audit
            // 2026-10-02): a Postgres error repeats the values it was writing -- emails, Google
            // user ids -- and so can a Google error wrapped on the way up. The type, and where
            // it was thrown, is what diagnosis needs; the same rule as AgentMessageSender's.
            // A refused grant is the one failure only the admin can fix, and monitoring must not
            // retry it within hours (D3), so it gets its own code wherever in the chain it sits.
            // So is a permission lost after connect (a 401/403 on a core read, 2026-10-10 audit),
            // which used to be SCAN_ERROR: retried for 90 days, the admin never told to reconnect.
            // Our own OAuth client being refused is NOT this: no reconnect fixes it (SCAN_ERROR, logged at error).
            if (generateSequence<Throwable>(e) { it.cause }.any { it is GoogleCredentialRejectedException || it is GooglePermissionDeniedException }) {
                log.warn("scan {} for tenant {} failed: Google refused the stored credential or its permission ({})", job.id, tenant.id, describe(e))
                failJob(tenant, job, AUTH_FAILED, e.javaClass.simpleName)
            } else {
                log.error("scan {} for tenant {} failed: {}", job.id, tenant.id, describe(e))
                failJob(tenant, job, "SCAN_ERROR", e.javaClass.simpleName)
            }
        }
    }

    /** An exception's type and the frame it was thrown from -- never its message (see above). */
    private fun describe(e: Throwable): String = "${e.javaClass.simpleName} at ${e.stackTrace.firstOrNull()}"

    /**
     * The single path that puts a job into FAILED: [ScanFailureWriter] marks and clears its
     * stage-2 rows in one transaction, marking first, so a job the system calls FAILED never has
     * a complete result set sitting behind it (the case: `markFinished` throwing after
     * [DormancyStage.run] already committed), and the guarded mark cannot decline after the
     * clear has run. A failure to record a failure must not be silent, but it is logged at error
     * level rather than escaping [runPipeline] -- a background thread whose uncaught exceptions
     * nobody is watching -- so the job is at worst stranded until the reaper, never silently.
     *
     * The funnel step is recorded only when this call is the one that failed the job: a job the
     * reaper already failed was counted by it, and a job already finished was not a failure.
     */
    private fun failJob(tenant: Tenant, job: ScanJob, errorCode: String, detail: String?) {
        val failedHere = try {
            failures.failAndClear(tenant.id, job.id, errorCode, detail)
        } catch (e: Exception) {
            log.error(
                "failed to mark scan {} tenant {} as FAILED ({}) -- job may be stranded: {}",
                job.id, tenant.id, errorCode, describe(e),
            )
            false
        }
        if (failedHere) recordFirstScan(tenant, job, errorCode)
    }

    /**
     * The funnel's last step, for scans until a domain's first one with results: no other scan
     * of this tenant finished COMPLETE or PARTIAL. A first scan that fails and is retried counts
     * each attempt; once one succeeded, later scans (scheduled rescans included) are not the funnel. Outside every
     * guarantee above: whatever happens here, the scan's own outcome is already final.
     */
    private fun recordFirstScan(tenant: Tenant, job: ScanJob, errorCode: String?) {
        // A scheduled retry of a domain that has never succeeded is not a person in the funnel.
        if (job.trigger == ScanTrigger.SCHEDULED) return
        runCatching {
            if (jobs.hasFinishedOtherThan(tenant.id, job.id)) return
            if (errorCode == null) analytics.record(FunnelEvent.FIRST_SCAN_OK, null, null)
            else analytics.record(FunnelEvent.FIRST_SCAN_FAILED, null, errorCode)
        }
    }

    companion object {

        /** The stored Google grant was refused; the admin has to reconnect. See [TenantRepository.dueForMonitoring]. */
        const val AUTH_FAILED = "AUTH_FAILED"

        /** Ruling 861: what the daily admin-log read's evidence endpoints start with, under its base scan. */
        const val POLL_EVIDENCE_PREFIX = "daily check "

        /**
         * Ruling 883: the daily read's client, with its short budget. The weekly scan re-reads everything, so a slow Google costs the
         * daily read, not a tenant's turn. [adminBaseUrl] and [now] are parameters so a test pins what this passes.
         */
        fun pollClient(
            restClient: RestClient, accessToken: () -> String, customerId: String, recorder: RawResponseRecorder,
            adminBaseUrl: String = HttpGoogleWorkspaceClient.DEFAULT_ADMIN_BASE_URL, now: () -> Instant = Instant::now,
        ): GoogleWorkspaceClient = HttpGoogleWorkspaceClient(
            restClient = restClient,
            accessToken = accessToken,
            customerId = customerId,
            rawRecorder = recorder,
            adminBaseUrl = adminBaseUrl,
            maxAttempts = POLL_MAX_ATTEMPTS,
            maxBackoffMs = POLL_MAX_BACKOFF_MS,
            maxRetryAfterMs = POLL_MAX_RETRY_AFTER_MS,
            now = now,
            adminLogBudget = POLL_BUDGET,
        )

        /** Ruling 883: the daily read's retries and its whole time for one tenant. */
        const val POLL_MAX_ATTEMPTS = 2
        const val POLL_MAX_BACKOFF_MS = 2_000L
        const val POLL_MAX_RETRY_AFTER_MS = 5_000L
        val POLL_BUDGET: java.time.Duration = java.time.Duration.ofSeconds(90)
    }
}
