package com.licencereclaim.agent

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.ScanFinishedListener
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.util.UUID

data class AfterScanResult(val created: List<UUID>, val resolved: List<UUID>, val proposed: List<UUID>)

/**
 * Runs once per finished scan, after `markFinished` (spec §2.1, §2.2). Never throws: a problem
 * here must never fail or alter a scan. Everything runs under the tenant lock, so a settings
 * write or a second scan finishing cannot interleave with the reconcile. A reconcile that commits
 * marks the scan (`scan_job.agent_reconciled_at`, ruling 570); a failed one leaves it unmarked.
 */
@Component
class AgentScanHook(
    private val props: AgentProperties,
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val loader: FindingInputsLoader,
    private val findings: FindingRepository,
    private val proposals: ProposalRepository,
    private val actions: ActionRepository,
    private val contexts: ProposalContexts,
    private val runner: ActionRunner,
    private val figures: OpenProposalFigures,
    /**
     * Judges each scheduled approval again on this scan ([ActionExecutor.preflightScheduled], ruling 611). Spring injects it;
     * a construction without one (a test about something else) skips that step.
     */
    private val executor: ActionExecutor? = null,
    /** Routines hook in here (Task 10) without this class knowing them. */
    private val listeners: List<Listener> = emptyList(),
) : ScanFinishedListener {
    fun interface Listener { fun scanReconciled(tenant: Tenant, job: ScanJob, result: AfterScanResult) }

    private val log = LoggerFactory.getLogger(AgentScanHook::class.java)

    override fun scanFinished(tenantId: UUID, job: ScanJob) { afterScan(tenantId, job) }

    fun afterScan(tenantId: UUID, job: ScanJob): AfterScanResult? = guarded(tenantId, job, recovering = false)

    /**
     * Ruling 571: [afterScan] again for a scan whose reconcile never committed, from `HookRecoverySweep`. Under the tenant lock it
     * goes ahead only while [job] is still the tenant's latest finished scan, so an older scan's findings never replace a newer
     * one's; otherwise null, and nothing is written.
     */
    fun recover(tenantId: UUID, job: ScanJob): AfterScanResult? = guarded(tenantId, job, recovering = true)

    private fun guarded(tenantId: UUID, job: ScanJob, recovering: Boolean): AfterScanResult? = try {
        run(tenantId, job, recovering)
    } catch (e: Exception) {
        // Type and place only: a Postgres error repeats the values it was writing.
        log.warn("agent hook failed for scan {} tenant {}: {} at {}", job.id, tenantId, e.javaClass.simpleName, e.stackTrace.firstOrNull())
        null
    }

    private fun run(tenantId: UUID, job: ScanJob, recovering: Boolean): AfterScanResult? {
        if (!props.enabled) return null
        if (job.status != ScanStatus.COMPLETE && job.status != ScanStatus.PARTIAL) return null
        val tenant = tenants.find(tenantId) ?: return null
        val now = Instant.now()

        val result = jobs.inTenantLock(tenantId) inLock@{
            // Ruling 571: a recovery runs only while this is the latest finished scan; a newer one's hook has the say.
            if (recovering && jobs.latestFinished(tenantId)?.takeIf { it.agentReconciledAt == null }?.id != job.id) return@inLock null
            // Read under the lock: a plan or currency change that landed since must not be overwritten by what this scan read first.
            val locked = tenants.find(tenantId) ?: tenant
            // The one date this run judges by, the tenant's own: a snooze wakes on the day the proposal rules call today.
            val today = now.atZone(locked.timeZone).toLocalDate()
            val inputs = loader.load(locked, job)
            val candidates = FindingProducers.produce(inputs)
            // A seat judged DEGRADED this scan cannot resolve its own findings: the scan could not see enough.
            val degradedSeats = inputs.verdicts.filter { it.confidence == Confidence.DEGRADED }.map { it.seatId }.toSet()
            // Nor can a stage that could not fetch its data resolve that stage's findings: not seen is not gone.
            val keepOpen = findings.open(tenantId)
                .filter { f ->
                    f.subjectId in degradedSeats || f.kind in inputs.unavailableKinds ||
                        (f.kind == FindingKind.SUPER_ADMIN_NOT_SIGNING_IN && f.subjectId in inputs.signInUnknownSeats) ||
                        (f.kind == FindingKind.ADMIN_NO_PASSKEY && f.subjectId in inputs.strengthUnknownSeats) ||
                        (f.kind == FindingKind.SUPER_ADMIN_NO_RECOVERY && f.subjectId in inputs.recoveryUnknownSeats) ||
                        // Drive sharing spec §3.4, §6.1: an owner the log does not cover is never "no longer shared".
                        (f.kind == FindingKind.DRIVE_FILES_PUBLIC && f.subjectId in inputs.driveUnknownSeats) ||
                        // Mobile devices ruling 1030: a seat with a device not known either way is never "wiped" or "fine".
                        (f.kind == FindingKind.DEVICE_ON_LEAVER && f.subjectId in inputs.deviceUnknownSeats[f.kind].orEmpty()) ||
                        // Ruling 1038: a compromised finding only when the unknown device could be one it counted (by model).
                        (f.kind == FindingKind.DEVICE_COMPROMISED && FindingProducers.compromisedMayStillBe(f, inputs.deviceRows)) ||
                        (f.kind == FindingKind.ADDON_ON_IDLE_SEAT && f.details["productId"] in inputs.addOnUnreadProducts)
                }
                // Batch B review 5 (ruling 724): for the Drive kind, keeping open only stops a resolution. A seat this scan found
                // open files for is updated from what it read, even on a read that cannot resolve.
                // Groups audit spec §4 (ruling 963): the same for the groups kinds, read in part.
                .filterNot { (it.kind == FindingKind.DRIVE_FILES_PUBLIC || it.kind in FindingKind.GROUPS_KINDS) && it.key in candidates.map { c -> c.key } }
                // Mobile devices spec §5 (ruling 1016): the same for the device kinds; a partial read updates what it saw again.
                .filterNot { it.kind in FindingKind.DEVICE_KINDS && it.key in candidates.map { c -> c.key } }
                .map { it.key }.toSet()

            findings.wakeSnoozed(tenantId, today)
            val rec = findings.reconcile(tenantId, job.id, now, candidates, keepOpen)
            proposals.expire(tenantId, now)
            // Approvals Google never confirmed are settled by this scan (spec §4.3), from what it measured: the licence, the suspended flag, else the finding.
            // Only those that finished before this scan started: a scan that began earlier may not have seen the write.
            val keptOpenIds = findings.open(tenantId).filter { it.key in keepOpen }.map { it.id }.toSet()
            job.startedAt?.let { started -> proposals.settleUnknown(tenantId, job.id, rec.resolved, keptOpenIds, started, now) }
            proposals.skipWhoseFindingResolved(tenantId, rec.resolved, now)
            proposals.skipReleasesOfLicencesGone(tenantId, job.id, now)
            job.startedAt?.let { started -> actions.closeUndoOfUnsuspended(tenantId, job.id, started, now) }
            val ctx = contexts.build(locked, job, findings.open(tenantId), inputs.verdicts, inputs.hygiene, now = now, today = today)
                .copy(
                    mailDnsLook = MailDnsLook(inputs.mailDns), driveRecheck = DriveRecheck(FindingKind.DRIVE_FILES_PUBLIC in inputs.unavailableKinds, inputs.driveUnknownSeats),
                    groupsNotRechecked = inputs.unavailableKinds.intersect(FindingKind.GROUPS_KINDS) - candidates.map { it.kind }.toSet(),
                )
            // Eligibility is judged again on every scan: what was proposed on a seat that has since become an admin or the
            // connected admin, turned active, or that this scan could not judge is withdrawn, not left to be approved (spec §4.2).
            // An approval that waits is judged by the executor, in the run below.
            val adminSeats = ctx.adminSeats + setOfNotNull(ctx.connectedAdminSeat)
            proposals.skipProposedOnSeats(tenantId, adminSeats + ctx.activeSeats + ctx.degradedSeats, now)
            // Scheduled actions spec §3.3: the two skips above leave scheduled rows alone; they are judged here by the claim's own
            // rule, so a schedule that will not happen ends now, with an evidence row, not on its date. No Google call.
            executor?.preflightScheduled(locked, job, now)
            // Spec 2026-11-19 (admin log) §4.1: a seat that now holds an Archived User licence is past the review's question, and
            // one that became an admin or the connected admin is never to be archived (ruling 270); active and degraded keep
            // theirs (ruling 264).
            proposals.skipProposedByKeys(tenantId, (ctx.archivedUser?.holders.orEmpty() + adminSeats).map(ProposalRules::archiveReviewKey).toSet(), now)
            val proposed = proposals.insertAll(tenantId, ProposalRules.propose(ctx), now, now.plus(Duration.ofDays(ProposalRules.EXPIRES_AFTER_DAYS)))
            // Ruling 226: an open Archived User review states the admin's current price, not the one it was raised with.
            // Settings audit: an open settings review names this scan's units.
            // Drive sharing spec §6.1: an open Drive review states the finding's counts and dates as this scan has them.
            proposals.rewriteOpenExplanations(tenantId, (ProposalRules.archiveReviews(ctx) + ProposalRules.settingsReviews(ctx) + ProposalRules.driveReviews(ctx) + ProposalRules.deviceReviews(ctx) + ProposalRules.groupsReviews(ctx)).associate { it.key to it.explanation })
            // Ruling 482: an open mail DNS review says what this scan's look saw: a fixed gap goes, an unknown one says so.
            proposals.rewriteOpenReviews(tenantId, ProposalRules.mailDnsReviews(ctx).associate { it.key to (it.explanation to it.reviewUrl) })
            // What is still open says this scan's figures, in today's plan and currency: its key stops the rules making it again.
            // After the new ones are in: the storage check counts every release open, so older rows must see them too.
            figures.refresh(tenantId)
            // Ruling 570: the last write of the reconcile, in its transaction, so the marker commits with it or not at all. Ask's
            // finding-derived "none" waits for it; a failure above rolls it back with everything else and leaves it null.
            jobs.markAgentReconciled(tenantId, job.id)
            AfterScanResult(rec.created, rec.resolved, proposed)
        } ?: return null
        // Approvals waiting on a fresh scan (or a scope) are judged again now; the work happens off this thread.
        if (props.actionsEnabled) runner.runSoon(tenantId)
        listeners.forEach { l ->
            runCatching { l.scanReconciled(tenant, job, result) }
                .onFailure { log.warn("agent listener {} failed for scan {}: {}", l.javaClass.simpleName, job.id, it.javaClass.simpleName) }
        }
        return result
    }
}
