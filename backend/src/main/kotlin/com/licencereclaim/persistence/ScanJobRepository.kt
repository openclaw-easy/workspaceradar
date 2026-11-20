package com.licencereclaim.persistence

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.Date
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

enum class ScanStatus { QUEUED, ROSTER_READY, COMPLETE, PARTIAL, FAILED }

/** Who started a scan: the admin, or the weekly monitoring sweep. */
enum class ScanTrigger { MANUAL, SCHEDULED }

/**
 * A caller supplied a job id that does not belong to the tenant it supplied alongside it.
 * Thrown by [ScanJobRepository]'s mutators, which are the layer that knows the mismatch
 * happened -- mapped to 404 (not 403) at the API boundary
 * ([com.licencereclaim.api.ApiExceptionHandler]) so a response never confirms the id exists
 * under another tenant.
 *
 * Deliberately a plain [RuntimeException], not an [IllegalArgumentException]: this is an
 * authorization outcome, not a malformed request, and the two must stay distinguishable by
 * *type* at the API boundary rather than by matching a string against the exception's message
 * -- a coupling that a later, entirely reasonable-looking rewording of that message would
 * silently break, turning a cross-tenant mutation into a leaking 400 instead of a 404 with no
 * test going red to catch it.
 */
class TenantMismatchException(val jobId: UUID, val tenantId: UUID) :
    RuntimeException("scan job $jobId does not belong to tenant $tenantId")

data class ScanJob(
    val id: UUID,
    val tenantId: UUID,
    val status: ScanStatus,
    val usageSnapshotDate: LocalDate?,
    val thresholdDays: Int,
    val errorCode: String?,
    /**
     * Stage-1 roster figures, written once by [markRosterReady] -- the COMMITTED spend
     * across every priced licence on the roster right now, not a saving. Null until the
     * roster stage completes. `savings_line` is never a source for these; it holds only
     * dormant seats' reclaimable licences, written solely by stage 2.
     */
    val seatCount: Int?,
    val committedMonthlyMinor: Long?,
    val unpricedSeatCount: Int?,
    /**
     * The facts [com.licencereclaim.scan.ReclamationCalculator.calculate] actually computed
     * for this job -- every date it intended to sample, and every one of those it actually
     * fetched. Written once by
     * [com.licencereclaim.persistence.ScanResultRepository.saveSampleDates], called from
     * [com.licencereclaim.persistence.ScanResultRepository.saveScanResults] in the same
     * transaction as the verdicts they describe (Task 19 fix round 3 -- an earlier round wrote
     * these from a separate, later `ScanJobRepository` mutator, which left a window where a
     * request could observe committed verdicts sitting behind still-null date columns; see
     * `saveScanResults`'s own KDoc). Null until then -- QUEUED/ROSTER_READY, a job that never
     * reached stage 2, or (Task 15) a job stage 2 failed on, whose result rows were deleted.
     *
     * `GET /api/v1/seats/{id}/signals` ([com.licencereclaim.api.SeatController.signalsForSeat])
     * reads these instead of re-deriving [sampledDates] from
     * [com.licencereclaim.scan.ReclamationCalculator.sampleDates] (which only stays correct
     * for a historical job as long as that formula never changes) or inferring [fetchedDates]
     * from `seat_activity` row presence (which is wrong for a seat a fetched report simply
     * said nothing about). For a job scanned before this column existed, both are null and
     * that endpoint falls back to the old derive/infer behaviour -- an honest limit worth
     * naming directly: for such a job, "never checked" and "checked but this report said
     * nothing about this seat" are genuinely indistinguishable from the persisted data alone,
     * not merely unlabelled. See that handler's own KDoc.
     */
    val sampledDates: List<LocalDate>?,
    val fetchedDates: List<LocalDate>?,
    /** The [fetchedDates] Google flagged as only partly landed (V22): their activity is evidence,
     *  their silence is not. Null for a job scanned before V22, which kept no partial date. */
    val partialDates: List<LocalDate>? = null,
    val startedAt: Instant? = null,
    val trigger: ScanTrigger = ScanTrigger.MANUAL,
    /** Archived users left out of the dormancy judgement (audit B6); null before the roster stage. */
    val archivedSkippedCount: Int? = null,
    /** When an executor thread picked the job up ([ScanJobRepository.markPickedUp]); null while it
     *  still waits in a queue, and for jobs from before V18. */
    val pickedUpAt: Instant? = null,
    /** Spec 2026-11-19 §1 (V40): whether this scan read the mail-app signals; null for a scan from before them. */
    val optionalSignalsDropped: Boolean? = null,
    /** V40: this scan read a different signal set from the finished scan before it. */
    val signalSetChanged: Boolean = false,
    /** When the job was marked finished (or failed); null while it runs. The agent's hook runs right after. */
    val finishedAt: Instant? = null,
    /**
     * Ruling 570 (V46): when the agent's hook finished reconciling this scan's findings, written in the reconcile's own
     * transaction ([markAgentReconciled]). Null while it has not, after a failed hook until `HookRecoverySweep` reconciles the
     * scan (ruling 571), and always with the agent off.
     */
    val agentReconciledAt: Instant? = null,
) {
    /**
     * A scheduled scan still waiting in the monitoring queue: nothing has run for it, so an
     * admin's own scan takes its place rather than waiting behind it (audit 2026-10-10, finding 1;
     * see [ScanJobRepository.createIfIdle]).
     */
    val waitingScheduled: Boolean
        get() = trigger == ScanTrigger.SCHEDULED && status == ScanStatus.QUEUED && pickedUpAt == null
}

/**
 * One row per scan run. Unlike [SeatRepository], a job's id is not deterministic -- every
 * scan is a distinct row, which is what lets Task 14/15 read back a specific run's results.
 */
@Repository
class ScanJobRepository(private val jdbc: JdbcClient) {

    /** A scan row, created unconditionally: no in-flight check, so production callers go through
     *  [createIfIdle] (one scan per tenant at a time); this is for fixtures and tests. It still
     *  takes the per-tenant lock, so [createIfIdle]'s check-then-insert can never interleave with it. */
    @Transactional
    fun create(tenantId: UUID, thresholdDays: Int): ScanJob {
        lockTenant(tenantId)
        val id = UUID.randomUUID()
        jdbc.sql(
            """insert into scan_job (id, tenant_id, status, threshold_days)
               values (?, ?, ?, ?)""",
        ).params(id, tenantId, ScanStatus.QUEUED.name, thresholdDays).update()
        return find(tenantId, id)!!
    }

    /**
     * Creates a QUEUED job unless one is already in flight for this tenant, in which case it
     * returns null. The monitoring sweep starts scans only through this, so it never starts a
     * scan while any other -- scheduled or the admin's -- is running. The check and the insert run under a per-tenant transaction
     * advisory lock: without it, two callers could both see "nothing in flight" and both insert.
     *
     * One exception, for an admin's ([ScanTrigger.MANUAL]) scan only: a scheduled scan still
     * waiting in the monitoring queue ([ScanJob.waitingScheduled]) is failed as [SUPERSEDED]
     * and the admin's starts instead (audit 2026-10-10, finding 1). That queue runs one scan at a
     * time, so the admin could otherwise wait behind a whole sweep. Safe because nothing has run
     * for it: the guarded UPDATEs here and in [markPickedUp] serialise on the row, so either the
     * thread picked it up first (it is running; the admin gets "busy") or it was superseded first
     * (the thread finds it terminal and does nothing).
     */
    @Transactional
    fun createIfIdle(tenantId: UUID, thresholdDays: Int, trigger: ScanTrigger): ScanJob? {
        lockTenant(tenantId)
        if (trigger == ScanTrigger.MANUAL) supersedeWaitingScheduled(tenantId)
        if (inFlight(tenantId) != null) return null
        val id = UUID.randomUUID()
        jdbc.sql(
            """insert into scan_job (id, tenant_id, status, threshold_days, trigger)
               values (?, ?, ?, ?, ?)""",
        ).params(id, tenantId, ScanStatus.QUEUED.name, thresholdDays, trigger.name).update()
        return find(tenantId, id)!!
    }

    private fun supersedeWaitingScheduled(tenantId: UUID) {
        jdbc.sql(
            """update scan_job set status = ?, error_code = ?, error_detail = ?, finished_at = now()
               where tenant_id = ? and status = ? and trigger = ? and picked_up_at is null""",
        ).params(
            ScanStatus.FAILED.name, SUPERSEDED, "replaced by an admin's scan before it started",
            tenantId, ScanStatus.QUEUED.name, ScanTrigger.SCHEDULED.name,
        ).update()
    }

    /**
     * The per-tenant lock: held until the surrounding transaction ends, so it must be called
     * inside one. Keyed on the tenant id folded to 64 bits. Taken by job creation, by every
     * settings write that reprices figures (currency, price overrides) and by a scan's final
     * repricing ([com.licencereclaim.scan.SavingsRecomputeService]), so "is a scan in flight?"
     * and "which currency is the tenant in?" are each answered consistently under it (audit
     * 2026-10-10, finding 3).
     */
    fun lockTenant(tenantId: UUID) {
        jdbc.sql("select pg_advisory_xact_lock(?)")
            .param(tenantId.mostSignificantBits xor tenantId.leastSignificantBits)
            .query { _, _ -> Unit }.list()
    }

    /** Runs [block] in one transaction holding the tenant lock, so it cannot interleave with a settings write or another scan finishing. */
    @Transactional
    fun <T> inTenantLock(tenantId: UUID, block: () -> T): T {
        lockTenant(tenantId)
        return block()
    }

    /**
     * Ruling 570: the agent's hook reconciled [jobId]'s findings. Called by `AgentScanHook` as the last write inside its tenant-lock
     * transaction, so the marker commits with the reconcile or not at all. Tenant-scoped; a job gone meanwhile is left alone.
     */
    fun markAgentReconciled(tenantId: UUID, jobId: UUID) {
        jdbc.sql("update scan_job set agent_reconciled_at = now() where id = ? and tenant_id = ?").params(jobId, tenantId).update()
    }

    /**
     * Ruling 571: each tenant's latest finished scan (COMPLETE or PARTIAL, newest `started_at`, as [latestFinished]) that has no
     * hook marker and finished before [finishedBefore], for tenants with no scan in flight; oldest finish first, at most [limit].
     * Global, not per tenant: `HookRecoverySweep` reconciles each one again.
     */
    fun unreconciledLatest(finishedBefore: Instant, limit: Int): List<ScanJob> =
        jdbc.sql(
            """$SELECT where id in (select distinct on (tenant_id) id from scan_job
                                    where status in (?, ?) order by tenant_id, started_at desc)
                 and agent_reconciled_at is null and finished_at < ?
                 and not exists (select 1 from scan_job f where f.tenant_id = scan_job.tenant_id and f.status in (?, ?))
               order by finished_at limit ?""",
        ).params(
            ScanStatus.COMPLETE.name, ScanStatus.PARTIAL.name, Timestamp.from(finishedBefore),
            ScanStatus.QUEUED.name, ScanStatus.ROSTER_READY.name, limit,
        ).query(::map).list()

    /** The tenant's scan that is still running, if any. */
    fun inFlight(tenantId: UUID): ScanJob? =
        jdbc.sql("$SELECT where tenant_id = ? and status in (?, ?) order by started_at desc limit 1")
            .params(tenantId, ScanStatus.QUEUED.name, ScanStatus.ROSTER_READY.name)
            .query(::map).optional().orElse(null)

    /** The tenant's most recent [limit] scans of any outcome, newest first. */
    fun recent(tenantId: UUID, limit: Int): List<ScanJob> =
        jdbc.sql("$SELECT where tenant_id = ? order by started_at desc limit ?")
            .params(tenantId, limit).query(::map).list()

    /** Scans that finished with results (COMPLETE or PARTIAL), oldest first: what the history is
     *  built from (docs/FEATURES.md, Batch 4 feature 2). Nothing is inferred from a failed scan;
     *  [com.licencereclaim.history.ChangeEngine] keeps a PARTIAL scan's gaps out of its changes. */
    fun finishedOldestFirst(tenantId: UUID): List<ScanJob> =
        jdbc.sql("$SELECT where tenant_id = ? and status in (?, ?) order by started_at asc")
            .params(tenantId, ScanStatus.COMPLETE.name, ScanStatus.PARTIAL.name).query(::map).list()

    /** Ruling 287: the newest scan of the tenant that finished (COMPLETE or PARTIAL) and started before [job]: "the last scan". */
    fun previousFinished(tenantId: UUID, job: ScanJob): ScanJob? {
        val started = job.startedAt ?: return null
        return jdbc.sql("$SELECT where tenant_id = ? and id <> ? and status in (?, ?) and started_at < ? order by started_at desc limit 1")
            .params(tenantId, job.id, ScanStatus.COMPLETE.name, ScanStatus.PARTIAL.name, Timestamp.from(started))
            .query(::map).optional().orElse(null)
    }

    /**
     * Retention (docs/decisions/2026-09-27-scan-history-retention.md): deletes every scan that
     * started before [olderThan], and with it -- `on delete cascade` -- everything it stored.
     * Global, not per tenant. Always kept, however old:
     *  - each tenant's two most recent finished scans (COMPLETE or PARTIAL), so History and the
     *    dashboard never go blank for a tenant with monitoring off;
     *  - each tenant's newest scan of any outcome, so a failure is still shown as one;
     *  - any scan still in flight.
     * Returns the number of scans deleted.
     */
    fun pruneHistory(olderThan: Instant): Int =
        jdbc.sql(
            """delete from scan_job j
               where j.started_at < ?
                 and j.status not in ('QUEUED', 'ROSTER_READY')
                 and j.id not in (select id from (select id, row_number() over (partition by tenant_id order by started_at desc) as rn
                                                  from scan_job where status in ('COMPLETE', 'PARTIAL')) latest_finished
                                  where rn <= 2)
                 and j.id not in (select distinct on (tenant_id) id from scan_job order by tenant_id, started_at desc)""",
        ).param(Timestamp.from(olderThan)).update()

    /** The threshold of the tenant's most recent finished scan, which a scheduled rescan reuses. */
    fun latestFinished(tenantId: UUID): ScanJob? =
        jdbc.sql("$SELECT where tenant_id = ? and status in (?, ?) order by started_at desc limit 1")
            .params(tenantId, ScanStatus.COMPLETE.name, ScanStatus.PARTIAL.name)
            .query(::map).optional().orElse(null)

    /** Whether any scan of this tenant other than [jobId] finished with results (COMPLETE or PARTIAL). */
    fun hasFinishedOtherThan(tenantId: UUID, jobId: UUID): Boolean =
        jdbc.sql("select exists (select 1 from scan_job where tenant_id = ? and id <> ? and status in (?, ?))")
            .params(tenantId, jobId, ScanStatus.COMPLETE.name, ScanStatus.PARTIAL.name)
            .query(Boolean::class.java).single()

    fun find(tenantId: UUID, jobId: UUID): ScanJob? =
        jdbc.sql("$SELECT where tenant_id = ? and id = ?")
            .params(tenantId, jobId).query(::map).optional().orElse(null)

    fun latest(tenantId: UUID): ScanJob? =
        jdbc.sql("$SELECT where tenant_id = ? order by started_at desc limit 1")
            .param(tenantId).query(::map).optional().orElse(null)

    /**
     * All status mutations are tenant-scoped in the UPDATE itself, and check the
     * affected-row count -- a caller that passes a [jobId] it has not proven belongs to
     * [tenantId] must fail loudly, not silently do nothing to another tenant's row. See
     * [TenantMismatchException]'s KDoc for why that failure is a distinct exception type
     * rather than an [IllegalArgumentException] with a matched message.
     *
     * Status and the roster figures land in the same UPDATE, so a reader can never observe
     * `ROSTER_READY` without [seatCount]/[committedMonthlyMinor]/[unpricedSeatCount] already
     * populated alongside it.
     *
     * Fix-wave regression 2: the UPDATE is now also predicated on the row still being
     * [ScanStatus.QUEUED] -- the only status roster completion can legitimately transition
     * from. Without this, [com.licencereclaim.scan.StaleJobReaper] reaping a job to `FAILED`
     * moments before a genuinely-still-running [com.licencereclaim.scan.RosterStage] finishes
     * would have this call silently resurrect it back to `ROSTER_READY`, the same shape of bug
     * [markFinished] had. See [requireTransitionOrIgnore] for what a lost race then does.
     */
    fun markRosterReady(
        tenantId: UUID,
        jobId: UUID,
        seatCount: Int,
        committedMonthlyMinor: Long?,
        unpricedSeatCount: Int,
        archivedSkippedCount: Int = 0,
    ) {
        val updated = jdbc.sql(
            """update scan_job set status = ?, roster_ready_at = now(), last_progress_at = now(),
                                   seat_count = ?, committed_monthly_minor = ?, unpriced_seat_count = ?,
                                   archived_skipped_count = ?
               where id = ? and tenant_id = ? and status = ?""",
        ).params(
            ScanStatus.ROSTER_READY.name, seatCount, committedMonthlyMinor, unpricedSeatCount, archivedSkippedCount,
            jobId, tenantId, ScanStatus.QUEUED.name,
        ).update()
        requireTransitionOrIgnore(tenantId, jobId, updated)
    }

    /**
     * Fix-wave regression 2: before this fix, this UPDATE was unconditional on the row's
     * current status, so [com.licencereclaim.scan.StaleJobReaper] reaping a job to
     * `FAILED`/`SCAN_ABANDONED` -- entirely legitimately, because it really had been stuck
     * past the staleness threshold -- did not stop the pipeline that had, in fact, finally
     * started making progress from calling this method afterwards and silently flipping the
     * row straight back to `COMPLETE` (or `PARTIAL`), with the dormancy verdicts and savings
     * lines the reaper had already deleted never re-created. That is a `COMPLETE` job serving
     * `{minorUnits: 0}` -- the exact failure item 5 of this batch existed to prevent,
     * reintroduced by item 9 of the same batch. The UPDATE now only applies from
     * [ScanStatus.QUEUED] or [ScanStatus.ROSTER_READY] -- the only statuses a live pipeline
     * can legitimately be finishing from -- so a job the reaper already moved to `FAILED`
     * cannot be overwritten by a late-arriving `markFinished` call.
     */
    /** True when this call finished the job; false when it had already left the in-flight
     *  statuses (reaped, or failed by the shutdown hook), a lost race the caller must not
     *  announce as a finished scan. */
    fun markFinished(tenantId: UUID, jobId: UUID, status: ScanStatus, snapshotDate: LocalDate?): Boolean {
        val updated = jdbc.sql(
            """update scan_job set status = ?, usage_snapshot_date = ?, finished_at = now()
               where id = ? and tenant_id = ? and status in (?, ?)""",
        ).params(
            status.name, snapshotDate, jobId, tenantId, ScanStatus.QUEUED.name, ScanStatus.ROSTER_READY.name,
        ).update()
        requireTransitionOrIgnore(tenantId, jobId, updated)
        return updated == 1
    }

    /**
     * Jobs stranded in a non-terminal status ([ScanStatus.QUEUED] or
     * [ScanStatus.ROSTER_READY]) that have made no progress (`last_progress_at`, see
     * [recordProgress]) since [olderThan] -- or, for a SCHEDULED job still QUEUED that no thread
     * has picked up, since [queuedBefore]: waiting in the one-thread monitoring queue is not
     * abandonment (audit 2026-10-10, finding 1), so it gets a bound only a lost queue could
     * exceed. An admin's scan keeps [olderThan]: its queue is short, and an admin is polling. See
     * [com.licencereclaim.scan.StaleJobReaper], item 9 of the batch-2 fix wave. Every failure
     * path inside [com.licencereclaim.scan.ScanOrchestrator.runPipeline] is guarded, but a
     * JVM restart, a deploy, or a genuinely hung Google call has no code path there to run at
     * all -- this is the sweep that gives such a job a terminal status instead of leaving a
     * caller polling it forever.
     */
    fun staleJobs(olderThan: Instant, queuedBefore: Instant): List<ScanJob> =
        jdbc.sql(
            """$SELECT where status in (?, ?)
                 and last_progress_at < case when status = ? and trigger = ? and picked_up_at is null
                                             then ?::timestamptz else ?::timestamptz end""",
        ).params(
            ScanStatus.QUEUED.name, ScanStatus.ROSTER_READY.name,
            ScanStatus.QUEUED.name, ScanTrigger.SCHEDULED.name, Timestamp.from(queuedBefore), Timestamp.from(olderThan),
        ).query(::map).list()

    /**
     * The most recent job this tenant already has that a new `POST /api/v1/scans` should reuse
     * instead of starting another full-domain scan, or null when there is none.
     *
     * **Why this exists.** `App` POSTs a scan on every mount, so a reload, a second tab or a
     * back-navigation each used to kick off a fresh scan of the entire domain against Google's
     * Directory, Reports and Licensing APIs. On a 300-seat tenant that is real quota burn for
     * an answer the tenant already has.
     *
     * **What counts as reusable**, decided here rather than left to each caller:
     * - **Same [thresholdDays].** A different threshold is a genuinely different question --
     *   "dormant for 90 days" and "dormant for 30 days" are not the same scan, so a threshold
     *   change always earns a new one.
     * - **In flight** ([ScanStatus.QUEUED] or [ScanStatus.ROSTER_READY]) -- the caller should
     *   poll the run already going, never race a second one against it.
     * - **Or finished successfully** ([ScanStatus.COMPLETE] or [ScanStatus.PARTIAL]) and
     *   started no earlier than [notStartedBefore]. A [ScanStatus.PARTIAL] job counts: it is a
     *   real answer that carries its own degraded-confidence qualifier, and re-scanning does
     *   not make the Reports API's missing days reappear.
     * - **Never [ScanStatus.FAILED].** A retry after a failure must actually retry; reusing a
     *   failure would strand the tenant on it with no way forward but the `force` flag.
     * - **Never a scheduled scan still waiting in the queue** ([ScanJob.waitingScheduled]): the
     *   admin would wait behind the whole monitoring queue. [createIfIdle] supersedes it instead.
     *
     * The window bounds both cases, not just the finished one. An in-flight job older than the
     * window is one [com.licencereclaim.scan.StaleJobReaper] is about to mark
     * [ScanStatus.FAILED] anyway, and pinning new callers to a job that is already being reaped
     * would hand them a job id that turns terminal-failed under them.
     */
    fun reusableJob(tenantId: UUID, thresholdDays: Int, notStartedBefore: Instant): ScanJob? =
        jdbc.sql(
            """$SELECT where tenant_id = ? and threshold_days = ? and started_at >= ?
                 and status in (?, ?, ?, ?)
                 and not (status = ? and trigger = ? and picked_up_at is null)
               order by started_at desc limit 1""",
        ).params(
            tenantId,
            thresholdDays,
            Timestamp.from(notStartedBefore),
            ScanStatus.QUEUED.name,
            ScanStatus.ROSTER_READY.name,
            ScanStatus.COMPLETE.name,
            ScanStatus.PARTIAL.name,
            ScanStatus.QUEUED.name,
            ScanTrigger.SCHEDULED.name,
        ).query(::map).optional().orElse(null)

    /**
     * Every kept scan of this tenant, for a currency change to reprice. FAILED ones too (audit
     * 2026-10-10, finding 4): their stage-2 rows are gone, but a scan that failed after its roster
     * keeps a committed-spend figure, and every reader labels it with the tenant's currency.
     */
    fun repriceableIds(tenantId: UUID): List<UUID> =
        jdbc.sql("select id from scan_job where tenant_id = ? order by started_at")
            .param(tenantId)
            .query(UUID::class.java)
            .list()

    /** Admin-started scans since [since], newest first -- what the scan rate limit counts. */
    fun manualStartsSince(tenantId: UUID, since: Instant): List<Instant> =
        jdbc.sql(
            """select started_at from scan_job where tenant_id = ? and trigger = ? and started_at >= ?
               order by started_at desc""",
        ).params(tenantId, ScanTrigger.MANUAL.name, Timestamp.from(since))
            .query { rs, _ -> rs.getTimestamp("started_at").toInstant() }
            .list()

    /**
     * When the tenant's latest admin-started scan that finished with results started, or null.
     * Billing's free-scan rule (spec §2): COMPLETE and PARTIAL use the free scan; FAILED -- which
     * includes SCAN_ABANDONED and SCAN_SUPERSEDED -- does not, and scheduled scans never count.
     */
    fun lastCompletedManualStart(tenantId: UUID): Instant? =
        jdbc.sql(
            """select started_at from scan_job where tenant_id = ? and trigger = ? and status in (?, ?)
               order by started_at desc limit 1""",
        ).params(tenantId, ScanTrigger.MANUAL.name, ScanStatus.COMPLETE.name, ScanStatus.PARTIAL.name)
            .query { rs, _ -> rs.getTimestamp("started_at").toInstant() }
            .optional().orElse(null)

    /**
     * Stamps the moment an executor thread picked the job up (once) and its progress, and says
     * whether the job was still in flight. `false` means it was reaped, superseded or otherwise
     * finished while it waited, so the pipeline must not run. Guarded on status like every
     * transition here, which is what makes superseding a waiting job safe: see [createIfIdle].
     */
    fun markPickedUp(tenantId: UUID, jobId: UUID): Boolean =
        jdbc.sql(
            """update scan_job set picked_up_at = coalesce(picked_up_at, now()), last_progress_at = now()
               where id = ? and tenant_id = ? and status in (?, ?)""",
        ).params(jobId, tenantId, ScanStatus.QUEUED.name, ScanStatus.ROSTER_READY.name).update() > 0

    /**
     * Test support only -- same shape as [EvidenceRepository.backdate]: ages a job's
     * `started_at` so [StaleJobReaper][com.licencereclaim.scan.StaleJobReaper] tests can
     * exercise the 30-minute staleness boundary without actually waiting 30 minutes.
     * `internal` rather than public: nothing in the running product should ever backdate a
     * job's own start time.
     */
    internal fun backdateStartedAt(jobId: UUID, startedAt: Instant) {
        jdbc.sql("update scan_job set started_at = ?, last_progress_at = ? where id = ?")
            .params(Timestamp.from(startedAt), Timestamp.from(startedAt), jobId).update()
    }

    /**
     * Row-locks a job for a price recompute, for the rest of the caller's transaction, and
     * returns it -- or null when it no longer exists. A FAILED job is returned too: its results
     * are gone, but its committed-spend figure is not (see [repriceableIds]). The lock serialises
     * two recomputes of the same job, and a recompute against the pipeline's own save, so their
     * delete-then-insert of savings lines can never interleave into duplicates.
     */
    fun lockForRepricing(tenantId: UUID, jobId: UUID): ScanJob? =
        jdbc.sql("$SELECT where tenant_id = ? and id = ? for update")
            .params(tenantId, jobId)
            .query(::map).optional().orElse(null)

    /** Replaces the roster stage's committed figures after a price override re-resolved them. */
    fun updateCommitted(tenantId: UUID, jobId: UUID, committedMonthlyMinor: Long?, unpricedSeatCount: Int) {
        jdbc.sql("update scan_job set committed_monthly_minor = ?, unpriced_seat_count = ? where id = ? and tenant_id = ?")
            .params(committedMonthlyMinor, unpricedSeatCount, jobId, tenantId).update()
    }

    /**
     * Stamps `last_progress_at` on a job that is still in flight, and says whether it was.
     * [com.licencereclaim.scan.ScanOrchestrator] calls it as it picks a job up and between
     * stages: the stamp is what keeps [com.licencereclaim.scan.StaleJobReaper] off a job that
     * is slow but alive, and `false` means the job was already reaped (or otherwise finished),
     * so the pipeline must stop rather than write results behind a terminal status.
     */
    fun recordProgress(tenantId: UUID, jobId: UUID): Boolean =
        jdbc.sql(
            """update scan_job set last_progress_at = now()
               where id = ? and tenant_id = ? and status in (?, ?)""",
        ).params(jobId, tenantId, ScanStatus.QUEUED.name, ScanStatus.ROSTER_READY.name).update() > 0

    /**
     * Fix-wave regression 2: same predicate, same reason as [markFinished] -- but here it cuts
     * both ways. It stops [com.licencereclaim.scan.ScanOrchestrator]'s own failure path from
     * clobbering a job the reaper (or the live pipeline itself) already moved to a terminal
     * status, AND -- the more dangerous direction -- it stops [com.licencereclaim.scan.StaleJobReaper]
     * itself from reaping a job that raced to genuinely finish (`COMPLETE`/`PARTIAL`) between
     * [staleJobs] listing it and this UPDATE running: without the predicate, the reaper could
     * flip an honestly-completed job to `FAILED`, which is worse than the regression this fix
     * exists for -- destroying a correct result rather than merely failing to protect one.
     */
    fun markFailed(tenantId: UUID, jobId: UUID, errorCode: String, detail: String?): Boolean {
        val updated = jdbc.sql(
            """update scan_job set status = ?, error_code = ?, error_detail = ?, finished_at = now()
               where id = ? and tenant_id = ? and status in (?, ?)""",
        ).params(
            ScanStatus.FAILED.name, errorCode, detail, jobId, tenantId, ScanStatus.QUEUED.name, ScanStatus.ROSTER_READY.name,
        ).update()
        requireTransitionOrIgnore(tenantId, jobId, updated)
        // The row count, not just the absence of a throw: `requireTransitionOrIgnore` treats a
        // lost race as a no-op on purpose (see its KDoc), so "did not throw" says nothing about
        // whether this job is now FAILED. [ScanFailureWriter] needs that distinction to decide
        // whether deleting the job's results is safe.
        return updated > 0
    }

    /**
     * Shared tail for every status-transitioning method above. [updated] is the row count the
     * UPDATE actually touched -- already predicated on the row starting from the status the
     * transition expects. Zero rows updated is ambiguous by itself: either [jobId] genuinely
     * does not belong to [tenantId] at all (the original [TenantMismatchException] case), or
     * it does, but something else already moved it out of the expected starting status first
     * (lost a race -- [com.licencereclaim.scan.StaleJobReaper] against the live pipeline, in
     * either direction).
     *
     * **Decision:** a lost race is ignored, not thrown. Only "this (tenantId, jobId) pair does
     * not exist" throws. Whichever writer won the race already recorded a status this row will
     * now permanently keep (nothing here ever transitions a terminal status back out of
     * itself); a caller that lost the race silently doing nothing is correct, since the
     * alternative -- throwing -- would turn an expected, harmless race into a loud failure
     * that would itself need to be swallowed by every caller (see
     * [com.licencereclaim.scan.ScanOrchestrator.runPipeline], which has no code path today
     * that could sensibly react to "my own status update was declined").
     */
    private fun requireTransitionOrIgnore(tenantId: UUID, jobId: UUID, updated: Int) {
        if (updated == 1) return
        if (find(tenantId, jobId) == null) throw TenantMismatchException(jobId, tenantId)
        // else: the row exists under this tenant but already left the expected starting
        // status -- a lost race, ignored by design (see this method's KDoc).
    }

    private fun map(rs: java.sql.ResultSet, @Suppress("UNUSED_PARAMETER") rowNum: Int) = ScanJob(
        id = rs.getObject("id", UUID::class.java),
        tenantId = rs.getObject("tenant_id", UUID::class.java),
        status = ScanStatus.valueOf(rs.getString("status")),
        usageSnapshotDate = rs.getDate("usage_snapshot_date")?.toLocalDate(),
        thresholdDays = rs.getInt("threshold_days"),
        errorCode = rs.getString("error_code"),
        seatCount = rs.getInt("seat_count").let { if (rs.wasNull()) null else it },
        committedMonthlyMinor = rs.getLong("committed_monthly_minor").let { if (rs.wasNull()) null else it },
        unpricedSeatCount = rs.getInt("unpriced_seat_count").let { if (rs.wasNull()) null else it },
        sampledDates = readDateArray(rs, "sampled_dates"),
        fetchedDates = readDateArray(rs, "fetched_dates"),
        partialDates = readDateArray(rs, "partial_dates"),
        startedAt = rs.getTimestamp("started_at").toInstant(),
        trigger = ScanTrigger.valueOf(rs.getString("trigger")),
        archivedSkippedCount = rs.getInt("archived_skipped_count").let { if (rs.wasNull()) null else it },
        pickedUpAt = rs.getTimestamp("picked_up_at")?.toInstant(),
        optionalSignalsDropped = rs.getObject("optional_signals_dropped") as Boolean?,
        signalSetChanged = rs.getBoolean("signal_set_changed"),
        finishedAt = rs.getTimestamp("finished_at")?.toInstant(),
        agentReconciledAt = rs.getTimestamp("agent_reconciled_at")?.toInstant(),
    )

    /** Reads a nullable Postgres `date[]` column back as `List<LocalDate>?` -- null exactly
     *  when the column itself is null (see [ScanJob.sampledDates]/[ScanJob.fetchedDates]'s own
     *  KDoc for when that is). [java.sql.Array.getArray] hands back `Array<java.sql.Date>` for
     *  a `date[]` column, mirroring [Date.valueOf] used to write it in
     *  [com.licencereclaim.persistence.ScanResultRepository.saveSampleDates]. */
    private fun readDateArray(rs: java.sql.ResultSet, column: String): List<LocalDate>? {
        val array = rs.getArray(column) ?: return null
        @Suppress("UNCHECKED_CAST")
        val elements = array.array as Array<Date>
        return elements.map { it.toLocalDate() }
    }

    companion object {
        /** The error code of a scheduled scan an admin's scan replaced before it started. */
        const val SUPERSEDED = "SCAN_SUPERSEDED"

        private const val SELECT = """select id, tenant_id, status, usage_snapshot_date,
                                     threshold_days, error_code,
                                     seat_count, committed_monthly_minor, unpriced_seat_count,
                                     sampled_dates, fetched_dates, partial_dates, started_at, trigger, archived_skipped_count,
                                     picked_up_at, optional_signals_dropped, signal_set_changed, finished_at, agent_reconciled_at
                              from scan_job"""
    }
}
