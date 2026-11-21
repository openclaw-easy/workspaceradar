package com.licencereclaim.agent

import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.billing.Entitlement
import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.google.AddOnTreatment
import com.licencereclaim.google.write.GoogleCall
import com.licencereclaim.google.write.GoogleWorkspaceWriter
import com.licencereclaim.google.write.GoogleWriterFactory
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.AddOnRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.DataTransferRepository
import com.licencereclaim.persistence.TransferStatusUpdate
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SeatRecord
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Executes approvals (agent spec §4.3): the only caller of [GoogleWorkspaceWriter]. For each
 * APPROVED proposal, under the tenant lock: still approved and unexpired, the newest finished scan
 * fresh, every finding still open, the seat still eligible on that scan, under the daily rate, the
 * scope granted; then the claim (an `action_evidence` row). Outside the lock: the fresh reads (a
 * licence write first reads the user by Google id, then the licence), one write. Under the lock
 * again: the row and the proposal finalised, unless the sweep reaped the claim meanwhile (then
 * neither is touched: the reaped row and the held proposal wait for the next scan). Nothing
 * here throws to its caller; a failure is a FAILED row the admin can see.
 *
 * A scheduled approval (scheduled actions spec §3) is claimed only from its `due_at` and never at or after its `run_by`; at
 * the claim it is also judged on the plan it was scheduled under, and every approval but an undo on the plan being paid. A
 * scan before its date judges it with the claim's own skip rule ([preflightScheduled]).
 *
 * A data transfer (data transfer spec 2026-11-21 §4) is claimed as any approval is, judged on the newest scan by its own rule
 * ([judgeTransfer]), and performed by [performTransfer]: the leaver's and the recipient's fresh reads, the applications list, the
 * transfer list, then the one request. It is never retried and has no undo; where it stands is read back later by
 * [refreshTransfers], and an unknown outcome is settled from Google's transfer list by [settleUnknownTransfers], never by a resend.
 */
@Component
class ActionExecutor(
    private val props: AgentProperties,
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val proposals: ProposalRepository,
    private val findings: FindingRepository,
    private val seats: SeatRepository,
    private val results: ScanResultRepository,
    private val addOns: AddOnRepository,
    private val credentials: CredentialRepository,
    private val actions: ActionRepository,
    private val writers: GoogleWriterFactory,
    private val contexts: ProposalContexts,
    private val clock: Clock = Clock.systemUTC(),
    private val gates: FeatureGates = FeatureGates(props),
    /** Spec §3.2 step 5 (ruling 610). Required (ruling 642): a construction that forgot it would run every approval as paid. */
    private val entitlement: Entitlement,
    /**
     * Savepoints for [preflightScheduled] (ruling 658), which runs inside the scan hook's reconcile transaction: a row that throws
     * is rolled back alone. Spring injects it; a construction without one (a test about something else) runs the rows unisolated.
     */
    private val txManager: PlatformTransactionManager? = null,
    /** Data transfer spec §5: the approved transfers' recipients and statuses. Absent (a test about something else): no transfer runs. */
    private val transfers: DataTransferRepository? = null,
) {
    private val log = LoggerFactory.getLogger(ActionExecutor::class.java)

    /** A savepoint inside the caller's transaction (ruling 658); without a transaction manager, the block as it is. */
    private val savepoint: TransactionTemplate? = txManager?.let { TransactionTemplate(it).apply { propagationBehavior = TransactionDefinition.PROPAGATION_NESTED } }

    private fun <T : Any> isolated(block: () -> T): T = savepoint?.execute { block() } ?: block()

    /**
     * Every pending approval of the tenant, oldest first, stopping at the first FAILED (spec §4.3). The entitlement is read once
     * for the sweep (ruling 656), not once per row: a lapsed domain's approvals, held `NOT_PAID`, are queued every minute.
     */
    fun runPending(tenantId: UUID): List<ActionRecord> {
        if (!props.actionsEnabled) return emptyList()
        val tenant = tenants.find(tenantId) ?: return emptyList()
        // Ruling 1101 (R-2): a lapsed transfer approval ends here, in the claim path (the grant's return comes through here too).
        expireLapsedTransfers(tenant)
        val paid = lazy { entitlement.isPaid(tenant) }
        val out = mutableListOf<ActionRecord>()
        for (p in proposals.pendingApprovals(tenantId, clock.instant())) {
            val record = execute(tenant, p.id, paid) ?: continue
            out += record
            if (record.outcome == ActionOutcome.FAILED) break
        }
        return out
    }

    private sealed interface Claim {
        data class Go(
            val actionId: UUID, val proposal: Proposal, val userEmail: String, val googleUserId: String, val productId: String?,
            val transfer: TransferGo? = null,
        ) : Claim
        /** Claimed, then found not to describe the world any more: already finalised as SKIPPED_CHANGED. */
        data class Skipped(val actionId: UUID) : Claim
        data object None : Claim
    }

    /**
     * One proposal. Its record, or null when nothing ran: not APPROVED, held (the proposal's `holdReason` says why), or claimed by
     * another runner. [paid] is read only for a row that needs it; [runPending] shares one read across its sweep.
     */
    fun execute(tenant: Tenant, proposalId: UUID, paid: Lazy<Boolean> = lazy { entitlement.isPaid(tenant) }): ActionRecord? {
        if (!props.actionsEnabled) return null
        val claim = try {
            jobs.inTenantLock(tenant.id) { claim(tenant, proposalId, paid) }
        } catch (e: Exception) {
            log.warn("tenant {}: claiming proposal {} failed: {}", tenant.id, proposalId, e.javaClass.simpleName)
            return null
        }
        if (claim is Claim.Skipped) return actions.find(tenant.id, claim.actionId)
        if (claim !is Claim.Go) return null
        val performed = try {
            perform(writers.forTenant(tenant.id), claim)
        } catch (e: Exception) {
            // The writer never throws; this is a programming error, recorded rather than left RUNNING.
            log.error("tenant {}: action {} threw {}", tenant.id, claim.actionId, e.javaClass.simpleName)
            Performed(null, null, ActionOutcome.FAILED, "INTERNAL_${e.javaClass.simpleName}")
        }
        val outcome = performed.outcome
        val reason = performed.reason
        val write = performed.write
        fun finalise(calls: Performed) = jobs.inTenantLock(tenant.id) {
            // The database's clock, not the JVM's: a scan decides whether this write came before it by comparing this with its own
            // `started_at`, which is the database's `now()`. Two clocks read it wrong by their skew (ruling 80).
            val now = actions.databaseNow()
            if (!actions.finish(tenant.id, claim.actionId, calls.precheck?.recorded(), calls.write?.recorded(), outcome, reason, now, calls.identity?.recorded(), calls.more.map { it.recorded() })) {
                // The sweep reaped this claim as CLAIM_TIMED_OUT while the call was still live, and held the proposal for the
                // next scan. That row stays as it is and the proposal stays held (held again here, idempotently: the reap holds in
                // its own statement now, but a row reaped by an older release may have lost its hold): the scan settles it. Google's answer is only
                // logged, by type (no address, no body).
                proposals.setHold(tenant.id, proposalId, HoldReason.UNKNOWN_OUTCOME)
                log.error(
                    "tenant {}: action {} on proposal {} was reaped before it finished; Google's answer ({} {}, write status {}) is not recorded",
                    tenant.id, claim.actionId, proposalId, outcome, reason, write?.status,
                )
                return@inTenantLock false
            }
            val moved = when (outcome) {
                ActionOutcome.DONE -> proposals.finishExecution(tenant.id, proposalId, ProposalState.EXECUTED, now)
                ActionOutcome.FAILED -> proposals.finishExecution(tenant.id, proposalId, ProposalState.FAILED, now)
                ActionOutcome.SKIPPED_CHANGED -> proposals.finishExecution(tenant.id, proposalId, ProposalState.SKIPPED_CHANGED, now)
                ActionOutcome.UNKNOWN_OUTCOME -> proposals.setHold(tenant.id, proposalId, HoldReason.UNKNOWN_OUTCOME)
                ActionOutcome.RUNNING -> error("an action does not end RUNNING")
            }
            // Nothing else moves an APPROVED proposal with a RUNNING claim; if something did, the evidence row and the proposal now disagree.
            if (!moved) log.error("tenant {}: action {} ended {}, but proposal {} was no longer APPROVED; left as it was", tenant.id, claim.actionId, outcome, proposalId)
            true
        }
        val recorded = try {
            finalise(performed)
        } catch (e: Exception) {
            // Google's answer is the record of what happened, and a body jsonb refuses must not lose it (or leave the row RUNNING
            // for the reaper, which calls an answered write unknown). Once more, every body as an opaque string (ruling 43).
            log.warn("tenant {}: recording action {} failed ({}); once more with the bodies wrapped", tenant.id, claim.actionId, e.javaClass.simpleName)
            try {
                finalise(performed.copy(precheck = performed.precheck?.opaque(), write = performed.write?.opaque(), identity = performed.identity?.opaque(), more = performed.more.map { it.opaque() }))
            } catch (e2: Exception) {
                // The row stays RUNNING: the sweep reaps it as unknown and holds the proposal, so nothing is ever sent twice.
                log.error("tenant {}: action {} on proposal {} ended {} {}, write status {}, and could not be recorded: {}", tenant.id, claim.actionId, proposalId, outcome, reason, write?.status, e2.javaClass.simpleName)
                false
            }
        }
        if (recorded) log.info("tenant {}: action {} on proposal {} {} {}", tenant.id, claim.actionId, proposalId, claim.proposal.kind, outcome)
        // The transfer's own row, after the evidence is safe: a failure here never costs the record of what Google was asked (Rule 8).
        if (recorded && claim.transfer != null) {
            try {
                jobs.inTenantLock(tenant.id) { recordTransfer(tenant, claim, performed, outcome, actions.databaseNow()) }
            } catch (e: Exception) {
                log.error("tenant {}: transfer row of action {} could not be updated: {}", tenant.id, claim.actionId, e.javaClass.simpleName)
            }
        }
        return actions.find(tenant.id, claim.actionId)
    }

    /**
     * Under the lock: every check of spec §4.3 steps 1, 2 and 4, then the claim, in the order of scheduled actions spec §3.2:
     * not approved or held for a scan or the admin, expired, a review, a schedule past its window ([HoldReason.SCHEDULE_MISSED]),
     * not paid ([HoldReason.NOT_PAID], before the scan's age: ruling 655), a stale scan, the skips ([judge]), a schedule whose plan
     * changed ([HoldReason.PLAN_CHANGED]), the rate, the scope. A scheduled row not yet due is never claimed (ruling 629).
     */
    private fun claim(tenant: Tenant, proposalId: UUID, paid: Lazy<Boolean>): Claim {
        val now = clock.instant()
        val p = proposals.find(tenant.id, proposalId) ?: return Claim.None
        // UNKNOWN_OUTCOME waits for a scan; SCHEDULE_MISSED and PLAN_CHANGED for the admin's new date (ruling 629).
        if (p.state != ProposalState.APPROVED || p.holdReason in HoldReason.NOT_RUN_AGAIN) return Claim.None
        if (actions.hasUnknownOutcome(tenant.id, p.id)) {
            // An earlier attempt may have reached Google, and its hold never landed (a reaper from before the reap held in the
            // same statement, or a hand edit). Never sent again: held, so only the next scan's settleUnknown ends it (ruling 21).
            proposals.setHold(tenant.id, p.id, HoldReason.UNKNOWN_OUTCOME)
            log.error("tenant {}: proposal {} had an unknown outcome but no hold; held again, not run", tenant.id, p.id)
            return Claim.None
        }
        if (!p.expiresAt.isAfter(now)) {
            // Approved but never run before it lapsed (held for a scope or a scan): expire it, or it blocks its key forever.
            proposals.expireApproved(tenant.id, p.id, now)
            return Claim.None
        }
        if (p.kind == ProposalKind.REVIEW) return Claim.None
        val schedule = p.schedule
        // Never before its date: the runner's query leaves it out until due_at, and so does a direct call.
        if (schedule != null && now.isBefore(schedule.dueAt)) return Claim.None
        fun hold(reason: HoldReason): Claim { proposals.setHold(tenant.id, p.id, reason); return Claim.None }
        // Before the scan check: a missed date needs no scan to be missed (ruling 612). Never a late run (ruling 606).
        if (schedule != null && !now.isBefore(schedule.runBy)) return hold(HoldReason.SCHEDULE_MISSED)

        // An undo rests on no finding and needs no fresh scan: it reads Google itself, and a domain whose plan lapsed has no
        // rescans, while undoing is never paid. It would otherwise wait for a scan that never comes, and expire.
        val isUndo = p.undoOfActionId != null
        // Ruling 610: approve checked paid at the click, which may be months before the run; an undo is never paid (ruling 16).
        // Ruling 655: before the scan's age, since a lapsed plan has no rescans: "run a scan" would hide the hold the admin can
        // act on, and the briefing counts NOT_PAID. Before the judgement too, so a held row builds no context (ruling 656).
        if (!isUndo && !paid.value) return hold(HoldReason.NOT_PAID)
        val job = jobs.latestFinished(tenant.id)
        if (!isUndo && job?.startedAt?.isBefore(now.minus(ActionRules.MAX_SCAN_AGE)) != false) return hold(HoldReason.SCAN_STALE)

        val judged = judge(tenant, p, job, writeCheck(tenant, job, now))
        val skip = judged.skip
        // Only what would reach Google waits for the plan, the rate or a scope; a skip calls nothing, so it need not.
        if (skip == null) {
            // Ruling 609: the saving that was approved lands as approved only under the plan and renewal date it was scheduled under.
            if (schedule != null && ScheduleRules.planChanged(schedule, tenants.find(tenant.id) ?: tenant)) return hold(HoldReason.PLAN_CHANGED)
            // Ruling 1093 (M-8): a release waits while the seat's file transfer is not over, however it was approved (a card, Approve
            // all, the email's confirm page, a date); it runs on its own once Google says the transfer ended.
            if (p.kind == ProposalKind.RELEASE_LICENCE && !isUndo && transferUnfinished(tenant, judged.seat?.id)) return hold(HoldReason.TRANSFER_UNFINISHED)
            if (actions.countSince(tenant.id, now.minus(Duration.ofDays(1))) >= ActionRules.MAX_PER_DAY) return hold(HoldReason.RATE_LIMITED)
            if (ActionRules.needsDirectoryWrite(p.kind) && !OAuthScopes.hasDirectoryWrite(credentials.grantedScopes(tenant.id))) return hold(HoldReason.SCOPE_REQUIRED)
            if (ActionRules.needsDataTransfer(p.kind) && !OAuthScopes.hasDataTransfer(credentials.grantedScopes(tenant.id))) return hold(HoldReason.SCOPE_REQUIRED)
            if (p.holdReason != null) proposals.setHold(tenant.id, p.id, null)
        }
        val actionId = actions.claim(tenant.id, p, judged.productId, p.decidedBy, p.decidedAt, now) ?: return Claim.None
        if (skip != null) {
            actions.finish(tenant.id, actionId, null, null, ActionOutcome.SKIPPED_CHANGED, skip, now)
            proposals.finishExecution(tenant.id, p.id, ProposalState.SKIPPED_CHANGED, now)
            if (p.kind == ProposalKind.TRANSFER_DATA) transfers?.markOutcome(tenant.id, p.id, actionId, DataTransferRules.TransferStatus.NOT_SENT)
            return Claim.Skipped(actionId)
        }
        val seat = judged.seat!!
        return Claim.Go(actionId, p, seat.primaryEmail, seat.googleUserId, judged.productId, judged.transfer)
    }

    /**
     * Scheduled actions spec §3.3 (ruling 611): every scheduled approval not yet claimed, due or not, held or not, judged on
     * [job] by the claim's own skip rule ([judge]). A skip ends as the claim ends one: an evidence row (outcome SKIPPED_CHANGED,
     * its reason, the schedule, no call) and the proposal SKIPPED_CHANGED. No Google call; the daily rate does not count it. A
     * row still valid is left alone, and so is one the judgement is unsure of ([DEFINITE_SKIPS], ruling 644): a seat this scan
     * could not judge, a product it could not read, or the suspension switch, may read otherwise on the next scan, so the claim
     * on the day judges it. The caller (the scan hook) holds the tenant lock. Nothing while actions are off. Returns how many
     * were skipped.
     *
     * It runs inside the hook's reconcile transaction, so each row is judged and ended under its own savepoint (ruling 658): a
     * row that throws is rolled back alone and left for the next scan or its day, logged by id and type, and the whole step's
     * failure (its read) is caught the same way. A throw never costs the reconcile or its marker.
     */
    fun preflightScheduled(tenant: Tenant, job: ScanJob, now: Instant): Int {
        if (!props.actionsEnabled) return 0
        return try {
            isolated { preflightRows(tenant, job, now) }
        } catch (e: Exception) {
            log.warn("tenant {}: the scheduled preflight on scan {} failed: {}", tenant.id, job.id, e.javaClass.simpleName)
            0
        }
    }

    private fun preflightRows(tenant: Tenant, job: ScanJob, now: Instant): Int {
        val rows = proposals.scheduledWaiting(tenant.id)
        if (rows.isEmpty()) return 0
        val ctx = writeCheck(tenant, job, now)
        var skipped = 0
        for (p in rows) {
            val ended = try {
                isolated { preflightOne(tenant, p, job, ctx, now) }
            } catch (e: Exception) {
                log.warn("tenant {}: the preflight of scheduled proposal {} failed, left for later: {}", tenant.id, p.id, e.javaClass.simpleName)
                false
            }
            if (ended) skipped++
        }
        return skipped
    }

    /** One scheduled row: true when a definite skip ended it. */
    private fun preflightOne(tenant: Tenant, p: Proposal, job: ScanJob, ctx: Lazy<ProposalContext>, now: Instant): Boolean {
        val judged = judge(tenant, p, job, ctx)
        // Ruling 644: only a definite change ends a schedule before its date; an unsure one is the claim's to judge on the day.
        val reason = judged.skip?.takeIf { it in DEFINITE_SKIPS } ?: return false
        val actionId = actions.claim(tenant.id, p, judged.productId, p.decidedBy, p.decidedAt, now) ?: return false
        actions.finish(tenant.id, actionId, null, null, ActionOutcome.SKIPPED_CHANGED, reason, now)
        proposals.finishExecution(tenant.id, p.id, ProposalState.SKIPPED_CHANGED, now)
        log.info("tenant {}: scheduled proposal {} skipped before its date: {}", tenant.id, p.id, reason)
        return true
    }

    /**
     * Spec §4.3 step 2 and the eligibility checks (scheduled actions spec §3.2 step 7): why [p] no longer describes the world on
     * [job], or null. [ctx] is the write check's context, built from [now] when not given. The claim and [preflightScheduled]
     * judge by this one function, so the two cannot drift (ruling 34's "one function", extended).
     */
    fun skipReason(tenant: Tenant, p: Proposal, job: ScanJob?, ctx: ProposalContext?, now: Instant): String? =
        judge(tenant, p, job, ctx?.let(::lazyOf) ?: writeCheck(tenant, job, now)).skip

    /** The write check's context on [job], built only when a seat needs judging (an undo, or a row with no seat, never reads it). */
    private fun writeCheck(tenant: Tenant, job: ScanJob?, now: Instant): Lazy<ProposalContext> =
        lazy { contexts.forWriteCheck(tenant, job!!, now, now.atZone(tenant.timeZone).toLocalDate()) }

    /** What [judge] found: the product the claim records, the seat, and the skip reason (null: go on). */
    private data class Judged(val productId: String?, val seat: SeatRecord?, val skip: String?, val transfer: TransferGo? = null)

    private fun judge(tenant: Tenant, p: Proposal, job: ScanJob?, ctx: Lazy<ProposalContext>): Judged {
        if (p.kind == ProposalKind.TRANSFER_DATA) return judgeTransfer(tenant, p, job)
        val isUndo = p.undoOfActionId != null
        val seat = p.subjectId?.let { seats.find(tenant.id, it) }
        val open = findings.byIds(tenant.id, p.findingIds)
        // An undo rests on no finding; anything else must still describe the world (spec §4.3 step 2).
        val stillHolds = isUndo || (open.size == p.findingIds.size && open.all { it.open })
        // A Workspace licence, else an add-on (spec 2026-11-19 §3), as the newest scan saw it on the seat. An add-on whose
        // product that scan could not read has no line there: no product id, so the release is skipped (ruling 181).
        val workspaceProduct = if (p.kind == ProposalKind.RELEASE_LICENCE) p.skuId?.let { sku -> seat?.let { results.licenceProductId(tenant.id, job!!.id, it.id, sku) } } else null
        val addOnProduct = if (p.kind == ProposalKind.RELEASE_LICENCE && workspaceProduct == null) {
            p.skuId?.let { sku -> seat?.let { addOns.productId(tenant.id, job!!.id, it.id, sku) } }
        } else null
        val productId = when (p.kind) {
            ProposalKind.RELEASE_LICENCE -> workspaceProduct ?: addOnProduct
            ProposalKind.REASSIGN_LICENCE -> p.undoOfActionId?.let { actions.find(tenant.id, it)?.productId }
            else -> null
        }
        // Ruling 187: at the write boundary, only an add-on the rules may release is released, whatever made the proposal. Vault,
        // Voice and Assured Controls are reviews; an inventory product is never acted on.
        val addOnNotReleasable = addOnProduct != null && AddOnProducts.treatment(addOnProduct, p.skuId!!) != AddOnTreatment.RELEASABLE
        // Eligibility is judged again here, on the newest scan: a seat that became an admin, the connected admin, active or
        // not judgeable since the approval is never written to (spec §4.2). An undo puts back what this app changed: exempt.
        val blocked = if (seat != null && !isUndo) ProposalRules.writeBlocker(seat.id, ctx.value) else null
        val skip = when {
            ActionRules.needsDirectoryWrite(p.kind) && !gates.suspensions(tenant) -> "SUSPENSIONS_OFF"
            seat == null -> "SEAT_GONE"
            !stillHolds -> "FINDING_RESOLVED"
            blocked != null -> ActionRules.skipReason(blocked)
            (p.kind == ProposalKind.RELEASE_LICENCE || p.kind == ProposalKind.REASSIGN_LICENCE) && productId == null -> "PRODUCT_UNKNOWN"
            addOnNotReleasable -> "SEAT_NOT_ELIGIBLE"
            else -> null
        }
        return Judged(productId, seat, skip)
    }

    /**
     * Data transfer spec §4.2 (rulings 1053, 1055): a transfer still describes the world on [job] when its gate is on, both seats
     * are still there, the leaver is suspended on that scan, the recipient is on it and neither suspended nor archived, and no
     * other transfer from this leaver is under way. It rests on no finding, so a finding that resolved (the licence released,
     * say) does not end it. No Google call.
     */
    private fun judgeTransfer(tenant: Tenant, p: Proposal, job: ScanJob?): Judged {
        val seat = p.subjectId?.let { seats.find(tenant.id, it) }
        val req = transfers?.find(tenant.id, p.id)
        val recipient = req?.let { seats.find(tenant.id, it.recipientSeatId) }
        val skip = when {
            transfers == null || !gates.dataTransfer(tenant) -> "DATA_TRANSFER_OFF"
            seat == null -> "SEAT_GONE"
            req == null || req.sourceSeatId != seat.id -> "TRANSFER_NOT_RECORDED"
            recipient == null -> "RECIPIENT_GONE"
            else -> {
                val onScan = job?.let { transfers.suspendedOnScan(tenant.id, it.id, setOf(seat.id, recipient.id)) }.orEmpty()
                DataTransferRules.standing(onScan[seat.id], onScan[recipient.id])
                    ?: if (transfers.unfinishedForSource(tenant.id, seat.id, excluding = p.id) != null) "TRANSFER_IN_PROGRESS" else null
            }
        }
        val go = if (skip == null) TransferGo(recipient!!.primaryEmail, recipient.googleUserId, req!!.includeCalendar) else null
        return Judged(null, seat, skip, go)
    }

    private data class Performed(
        val precheck: GoogleCall?, val write: GoogleCall?, val outcome: ActionOutcome, val reason: String?, val identity: GoogleCall? = null,
        /** A data transfer's calls beyond the three slots (V54): the recipient's read, the applications list. */
        val more: List<GoogleCall> = emptyList(),
    )

    /** Who a claimed transfer is for: the recipient as the newest scan knew them, and whether the calendar goes too. */
    private data class TransferGo(val recipientEmail: String, val recipientGoogleId: String, val includeCalendar: Boolean)

    /**
     * Outside the lock: the fresh reads, then the write only if they say the world is as approved. A licence call names the
     * user by an address up to a scan old, so the user is first read by the id Google never reuses: gone, or an address that
     * has moved, and nothing is written (the address may now be someone else's). A suspension's one read is that same read.
     */
    private fun perform(w: GoogleWorkspaceWriter, c: Claim.Go): Performed {
        val p = c.proposal
        if (p.kind == ProposalKind.TRANSFER_DATA) return performTransfer(p.tenantId, w, c, c.transfer ?: error("a transfer is claimed with its recipient"))
        val licenceWrite = p.kind == ProposalKind.RELEASE_LICENCE || p.kind == ProposalKind.REASSIGN_LICENCE
        val identity = if (licenceWrite) w.getUser(c.googleUserId) else null
        if (identity != null) refusedBy(p.kind, identity, c.userEmail)?.let { return it.copy(identity = identity) }
        val pre = when (p.kind) {
            ProposalKind.RELEASE_LICENCE, ProposalKind.REASSIGN_LICENCE -> w.getLicenceAssignment(c.productId!!, p.skuId!!, c.userEmail)
            ProposalKind.SUSPEND_USER, ProposalKind.UNSUSPEND_USER -> w.getUser(c.googleUserId)
            ProposalKind.REVIEW -> error("a review is never executed")
            ProposalKind.TRANSFER_DATA -> error("a transfer is performed by performTransfer")
        }
        if (identity == null) refusedBy(p.kind, pre, null)?.let { return it.copy(precheck = pre) }
        if (pre.transport == Transport.NOT_SENT) return notSent(pre).copy(precheck = pre, identity = identity)
        when (ActionRules.preconditionHolds(p.kind, pre.status, pre.responseJson)) {
            null -> return Performed(pre, null, ActionOutcome.FAILED, unanswered(pre), identity)
            false -> return Performed(pre, null, ActionOutcome.SKIPPED_CHANGED, when (p.kind) {
                ProposalKind.RELEASE_LICENCE -> "LICENCE_NOT_ASSIGNED"
                ProposalKind.REASSIGN_LICENCE -> "LICENCE_ALREADY_ASSIGNED"
                ProposalKind.SUSPEND_USER -> "ALREADY_SUSPENDED"
                ProposalKind.UNSUSPEND_USER -> "NOT_SUSPENDED"
                ProposalKind.REVIEW, ProposalKind.TRANSFER_DATA -> error("unreachable")
            }, identity)
            true -> Unit
        }
        val write = when (p.kind) {
            ProposalKind.RELEASE_LICENCE -> w.releaseLicence(c.productId!!, p.skuId!!, c.userEmail)
            ProposalKind.REASSIGN_LICENCE -> w.reassignLicence(c.productId!!, p.skuId!!, c.userEmail)
            ProposalKind.SUSPEND_USER -> w.setSuspended(c.googleUserId, true)
            ProposalKind.UNSUSPEND_USER -> w.setSuspended(c.googleUserId, false)
            ProposalKind.REVIEW, ProposalKind.TRANSFER_DATA -> error("unreachable")
        }
        val (outcome, reason) = ActionRules.outcomeOf(write.status, write.transport)
        // A request that never left says why (a rejected credential asks the admin to reconnect), instead of the generic reason; so does a refusal the admin can do something about.
        val named = if (write.transport == Transport.NOT_SENT) ActionRules.notSentReason(write.responseJson) else ActionRules.refusalReason(write.status, write.responseJson) ?: reason
        return Performed(pre, write, outcome, named, identity)
    }

    /**
     * Data transfer spec §4.3: the leaver read by Google id (still there, the same address, still suspended), the recipient the
     * same way (still there, the same address, neither suspended nor archived), the applications list (Drive, and Calendar when
     * asked for), the transfer list (nothing from this leaver under way), then the one request. Each read that does not answer
     * the question stops it with nothing sent. The request is never retried once it may have left ([HttpGoogleWorkspaceWriter]).
     */
    private fun performTransfer(tenantId: UUID, w: GoogleWorkspaceWriter, c: Claim.Go, t: TransferGo): Performed {
        val source = w.getTransferParty(c.googleUserId)
        partyRefusal(DataTransferRules.Party.SOURCE, source, c.userEmail)?.let { return it.copy(identity = source) }
        val recipient = w.getTransferParty(t.recipientGoogleId)
        partyRefusal(DataTransferRules.Party.RECIPIENT, recipient, t.recipientEmail)?.let { return it.copy(identity = source, more = listOf(recipient)) }
        val apps = w.listTransferApplications()
        val more = listOf(recipient, apps)
        if (apps.transport == Transport.NOT_SENT) return notSent(apps).copy(identity = source, more = more)
        when (DataTransferRules.appCheck(apps.status, apps.responseJson, t.includeCalendar)) {
            DataTransferRules.AppCheck.OK -> Unit
            DataTransferRules.AppCheck.DRIVE_MISSING -> return Performed(null, null, ActionOutcome.FAILED, "DRIVE_NOT_TRANSFERABLE", source, more)
            DataTransferRules.AppCheck.CALENDAR_MISSING -> return Performed(null, null, ActionOutcome.FAILED, "CALENDAR_NOT_TRANSFERABLE", source, more)
            DataTransferRules.AppCheck.UNREADABLE -> return Performed(null, null, ActionOutcome.FAILED, unanswered(apps), source, more)
        }
        val pre = w.listTransfers(c.googleUserId)
        if (pre.transport == Transport.NOT_SENT) return notSent(pre).copy(precheck = pre, identity = source, more = more)
        when (DataTransferRules.listCheck(pre.status, pre.responseJson)) {
            DataTransferRules.ListCheck.CLEAR -> Unit
            DataTransferRules.ListCheck.IN_PROGRESS -> return Performed(pre, null, ActionOutcome.SKIPPED_CHANGED, "TRANSFER_IN_PROGRESS", source, more)
            DataTransferRules.ListCheck.TOO_MANY -> return Performed(pre, null, ActionOutcome.FAILED, "PRECHECK_TOO_MANY_TRANSFERS", source, more)
            DataTransferRules.ListCheck.UNREADABLE -> return Performed(pre, null, ActionOutcome.FAILED, unanswered(pre), source, more)
        }
        // Ruling 1089 (M-7): the one irreversible call goes only on a claim that is still this run's. A claim the reaper gave up on
        // (a stalled run past its timeout) may already be settled "not listed"; sending now would make that false.
        if (!actions.stillClaimed(tenantId, c.actionId, clock.instant().minus(ActionRules.TRANSFER_CLAIM_TIMEOUT))) {
            return Performed(pre, null, ActionOutcome.FAILED, DataTransferRules.CLAIM_LOST, source, more)
        }
        val write = w.insertTransfer(c.googleUserId, t.recipientGoogleId, DataTransferRules.applications(t.includeCalendar))
        val (outcome, reason) = ActionRules.outcomeOf(write.status, write.transport)
        val named = if (write.transport == Transport.NOT_SENT) ActionRules.notSentReason(write.responseJson) else reason
        return Performed(pre, write, outcome, named, source, more)
    }

    /** What one side's fresh read refuses, or null to go on; the caller fills in the calls. */
    private fun partyRefusal(party: DataTransferRules.Party, read: GoogleCall, expectedEmail: String): Performed? {
        if (read.transport == Transport.NOT_SENT) return notSent(read)
        val recipient = party == DataTransferRules.Party.RECIPIENT
        return when (DataTransferRules.party(party, read.status, read.responseJson, expectedEmail)) {
            DataTransferRules.FreshParty.FINE -> null
            DataTransferRules.FreshParty.GONE -> Performed(null, null, ActionOutcome.SKIPPED_CHANGED, if (recipient) "RECIPIENT_GONE" else "USER_GONE")
            DataTransferRules.FreshParty.ADDRESS_CHANGED -> Performed(null, null, ActionOutcome.SKIPPED_CHANGED, if (recipient) "RECIPIENT_ADDRESS_CHANGED" else "USER_ADDRESS_CHANGED")
            DataTransferRules.FreshParty.SOURCE_NOT_SUSPENDED -> Performed(null, null, ActionOutcome.SKIPPED_CHANGED, DataTransferRules.SOURCE_NOT_SUSPENDED)
            DataTransferRules.FreshParty.SOURCE_ARCHIVED -> Performed(null, null, ActionOutcome.SKIPPED_CHANGED, DataTransferRules.SOURCE_ARCHIVED)
            DataTransferRules.FreshParty.RECIPIENT_NOT_ACTIVE -> Performed(null, null, ActionOutcome.SKIPPED_CHANGED, DataTransferRules.RECIPIENT_NOT_ACTIVE)
            DataTransferRules.FreshParty.UNREADABLE -> Performed(null, null, ActionOutcome.FAILED, unanswered(read))
        }
    }

    /**
     * Right after the evidence row is final: the transfer's own row (data transfer spec §5.1). Google accepted it: its id, its first
     * status, the next read. Answered with a refusal: [DataTransferRules.TransferStatus.REFUSED] (ruling 1086). No request made:
     * [DataTransferRules.TransferStatus.NOT_SENT]. No answer: [DataTransferRules.TransferStatus.UNCONFIRMED] until the transfer list
     * settles it.
     */
    private fun recordTransfer(tenant: Tenant, claim: Claim.Go, calls: Performed, outcome: ActionOutcome, now: Instant) {
        val store = transfers ?: return
        val p = claim.proposal.id
        val write = calls.write
        when {
            outcome == ActionOutcome.DONE -> {
                val parsed = DataTransferRules.parseTransfer(write?.responseJson)
                val requested = DataTransferRules.applicationIds(claim.transfer?.includeCalendar == true)
                store.markRequested(tenant.id, p, claim.actionId, parsed?.id, statusUpdate(parsed, write?.responseJson, now, now, requested, initial = true), requestedAt = now)
            }
            outcome == ActionOutcome.UNKNOWN_OUTCOME -> store.markOutcome(tenant.id, p, claim.actionId, DataTransferRules.TransferStatus.UNCONFIRMED)
            write == null || write.transport == Transport.NOT_SENT -> store.markOutcome(tenant.id, p, claim.actionId, DataTransferRules.TransferStatus.NOT_SENT)
            else -> store.markOutcome(tenant.id, p, claim.actionId, DataTransferRules.TransferStatus.REFUSED)
        }
    }

    /**
     * What a status read (or the request's own answer, [initial]) stores: Google's codes verbatim, Radar's status for the [requested]
     * applications (ruling 1090), when to read again. Only the request's own answer may lack a code (a request not yet started).
     */
    private fun statusUpdate(
        parsed: DataTransferRules.ParsedTransfer?, response: String?, requestedAt: Instant, now: Instant, requested: Set<String>, initial: Boolean,
    ): TransferStatusUpdate {
        val status = if (initial && parsed?.overall == null) DataTransferRules.TransferStatus.REQUESTED else parsed!!.statusFor(requested)
        return TransferStatusUpdate(
            status = status, googleStatus = parsed?.overall, driveStatus = parsed?.apps?.get(DataTransferRules.DRIVE_APP_ID),
            calendarStatus = parsed?.apps?.get(DataTransferRules.CALENDAR_APP_ID), statusResponse = response, checkedAt = now,
            nextCheckAt = if (status.final) null else DataTransferRules.nextCheck(requestedAt, now), googleTransferId = parsed?.id,
        )
    }

    /**
     * Data transfer spec §4.4, ruling 1063: reads where each transfer of the tenant that is due stands (`transfers.get` by its id,
     * or the leaver's transfer list when Google's first answer gave none) and stores it. Never sends anything. Off (actions, the
     * gate, or the scope not held) it reads nothing. At most [limit] per call, and none once [withinBudget] says the round's time is
     * spent (ruling 1094). A later read with no status code did not answer (M-5); a 404 ends the reads, the status unknown (N-1).
     * Returns how many statuses were stored.
     */
    fun refreshTransfers(tenant: Tenant, limit: Int = REFRESH_LIMIT, withinBudget: () -> Boolean = { true }): Int {
        val store = transfers ?: return 0
        if (!props.actionsEnabled || !gates.dataTransfer(tenant)) return 0
        if (!OAuthScopes.hasDataTransfer(credentials.grantedScopes(tenant.id))) return 0
        val now = clock.instant()
        repairLostUpdates(tenant, now)
        val due = store.due(tenant.id, now, limit)
        if (due.isEmpty()) return 0
        val w = writers.forTenant(tenant.id)
        var stored = 0
        for (d in due) {
            if (!withinBudget()) break
            try {
                val requestedAt = d.requestedAt ?: d.createdAt
                val next = DataTransferRules.nextCheck(requestedAt, now)
                val requested = DataTransferRules.applicationIds(d.includeCalendar)
                val id = d.googleTransferId
                val read = if (id != null) w.getTransfer(id) else seats.find(tenant.id, d.sourceSeatId)?.let { w.listTransfers(it.googleUserId) }
                if (read == null) { store.deferCheck(tenant.id, d.proposalId, null); continue }
                val parsed = when {
                    read.status != 200 -> null
                    id != null -> DataTransferRules.parseTransfer(read.responseJson)
                    else -> {
                        val recipient = seats.find(tenant.id, d.recipientSeatId)
                        val known = store.knownGoogleIds(tenant.id, d.proposalId)
                        DataTransferRules.parseList(read.responseJson)?.let { page -> recipient?.let { DataTransferRules.settledBy(page, it.googleUserId, requestedAt, known) } }
                    }
                }
                if (read.status == 404 && id != null) {
                    // Google no longer lists the transfer: unknown, never done (ruling 1062), and no longer read (N-1, ruling 1088).
                    store.updateStatus(tenant.id, d.proposalId, TransferStatusUpdate(DataTransferRules.TransferStatus.UNRECOGNISED, null, null, null, read.responseJson, now, null))
                    stored++
                } else if (parsed?.overall == null) {
                    store.deferCheck(tenant.id, d.proposalId, next)
                } else {
                    store.updateStatus(tenant.id, d.proposalId, statusUpdate(parsed, read.responseJson, requestedAt, now, requested, initial = false))
                    stored++
                }
            } catch (e: Exception) {
                log.warn("tenant {}: reading transfer {} failed: {}", tenant.id, d.proposalId, e.javaClass.simpleName)
            }
        }
        return stored
    }

    /**
     * Ruling 1092 (M-2): a row whose own update was lost after the evidence was final (a failure between the two, or a process that
     * died) is rebuilt from the action Google accepted: its answer gives the id and first status, and the reads carry on from there.
     * No Google call. Returns how many were repaired.
     */
    private fun repairLostUpdates(tenant: Tenant, now: Instant): Int {
        val store = transfers ?: return 0
        var repaired = 0
        for ((d, actionId, response) in store.lostUpdates(tenant.id, REFRESH_LIMIT)) {
            try {
                val parsed = DataTransferRules.parseTransfer(response)
                val requestedAt = parsed?.requestTime ?: d.createdAt
                val update = statusUpdate(parsed, response, requestedAt, now, DataTransferRules.applicationIds(d.includeCalendar), initial = true)
                // A row with no Google id is read through the leaver's list; one that is due now is read on this very round.
                if (store.markRequested(tenant.id, d.proposalId, actionId, parsed?.id, update.copy(nextCheckAt = if (update.status.final) null else now), requestedAt)) repaired++
            } catch (e: Exception) {
                log.warn("tenant {}: repairing transfer {} failed: {}", tenant.id, d.proposalId, e.javaClass.simpleName)
            }
        }
        if (repaired > 0) log.warn("tenant {}: {} transfer row(s) rebuilt from their evidence", tenant.id, repaired)
        return repaired
    }

    /**
     * Data transfer spec §4.5, rulings 1066 and 1091: a transfer request whose answer never came is settled from Google's transfer
     * list, read at least [DataTransferRules.SETTLE_AFTER] after it ended. A transfer to the same recipient requested since the claim
     * means it landed: the row DONE (`SETTLED_BY_TRANSFER_LIST`), the proposal EXECUTED, the transfer's id kept. None, on a list that
     * is all there is and dates every transfer to that recipient, means Google does not list it: FAILED (`UNKNOWN_OUTCOME_UNSETTLED`),
     * the row [DataTransferRules.TransferStatus.NOT_LISTED], and the admin may approve it again. Otherwise it waits. The list read is
     * kept on the row. Never a resend. Stops once [withinBudget] says the round's time is spent. Returns how many settled.
     */
    fun settleUnknownTransfers(tenant: Tenant, withinBudget: () -> Boolean = { true }): Int {
        val store = transfers ?: return 0
        if (!props.actionsEnabled || !gates.dataTransfer(tenant)) return 0
        if (!OAuthScopes.hasDataTransfer(credentials.grantedScopes(tenant.id))) return 0
        val now = clock.instant()
        val rows = actions.unknownTransfers(tenant.id, now.minus(DataTransferRules.SETTLE_AFTER))
        if (rows.isEmpty()) return 0
        val w = writers.forTenant(tenant.id)
        var settled = 0
        for (a in rows) {
            if (!withinBudget()) break
            try {
                val req = store.find(tenant.id, a.proposalId) ?: continue
                val source = a.subjectId?.let { seats.find(tenant.id, it) } ?: continue
                val recipient = seats.find(tenant.id, req.recipientSeatId) ?: continue
                val read = w.listTransfers(source.googleUserId)
                if (read.status != 200) continue
                val page = DataTransferRules.parseList(read.responseJson) ?: continue
                val settlement = DataTransferRules.settle(page, recipient.googleUserId, a.startedAt, store.knownGoogleIds(tenant.id, a.proposalId))
                if (settlement is DataTransferRules.Settlement.Undecided) continue
                val found = (settlement as? DataTransferRules.Settlement.Found)?.transfer
                val requested = DataTransferRules.applicationIds(req.includeCalendar)
                val done = jobs.inTenantLock(tenant.id) {
                    val outcome = if (found != null) ActionOutcome.DONE else ActionOutcome.FAILED
                    val reason = if (found != null) DataTransferRules.SETTLED_BY_TRANSFER_LIST else "UNKNOWN_OUTCOME_UNSETTLED"
                    if (!actions.settleUnknownTransfer(tenant.id, a.id, outcome, reason, read.recorded())) return@inTenantLock false
                    if (proposals.find(tenant.id, a.proposalId)?.state == ProposalState.APPROVED) {
                        proposals.finishExecution(tenant.id, a.proposalId, if (found != null) ProposalState.EXECUTED else ProposalState.FAILED, now)
                    }
                    if (found != null) {
                        val at = found.requestTime ?: a.startedAt
                        store.markRequested(tenant.id, a.proposalId, a.id, found.id, statusUpdate(found, read.responseJson, at, now, requested, initial = true), at)
                    } else store.markOutcome(tenant.id, a.proposalId, a.id, DataTransferRules.TransferStatus.NOT_LISTED)
                    true
                }
                if (done) { settled++; log.info("tenant {}: unknown transfer {} settled {}", tenant.id, a.id, if (found != null) "requested" else "not listed") }
            } catch (e: Exception) {
                log.warn("tenant {}: settling transfer {} failed: {}", tenant.id, a.id, e.javaClass.simpleName)
            }
        }
        return settled
    }

    /** Ruling 1101: every lapsed transfer approval of [tenant] expired now, under the tenant lock; failures are logged, never thrown. */
    fun expireLapsedTransfers(tenant: Tenant): Int = try {
        jobs.inTenantLock(tenant.id) { proposals.expireLapsedTransfers(tenant.id, clock.instant()) }
    } catch (e: Exception) {
        log.warn("tenant {}: expiring lapsed transfers failed: {}", tenant.id, e.javaClass.simpleName)
        0
    }

    /**
     * Ruling 1100 (R-1): every transfer of [tenant] still unfinished [DataTransferRules.UNRESOLVED_AFTER] after its request (or its
     * approval) is closed UNRESOLVED: it no longer holds a release or blocks a new transfer, and the admin is told to check the Admin
     * console. An approval still open on it (waiting, or held for an unknown outcome the list never settled) ends FAILED, so its key
     * is free; its action keeps what it recorded (an unknown outcome stays unknown). No Google call. Returns how many were closed.
     */
    fun closeStaleTransfers(tenant: Tenant): Int {
        val store = transfers ?: return 0
        val now = clock.instant()
        val rows = store.stale(tenant.id, now.minus(DataTransferRules.UNRESOLVED_AFTER))
        var closed = 0
        for (d in rows) {
            try {
                val done = jobs.inTenantLock(tenant.id) {
                    if (actions.latestForProposal(tenant.id, d.proposalId)?.outcome == ActionOutcome.RUNNING) return@inTenantLock false
                    if (!store.markUnresolved(tenant.id, d.proposalId, now)) return@inTenantLock false
                    if (proposals.find(tenant.id, d.proposalId)?.state == ProposalState.APPROVED) proposals.finishExecution(tenant.id, d.proposalId, ProposalState.FAILED, now)
                    true
                }
                if (done) closed++
            } catch (e: Exception) {
                log.warn("tenant {}: closing transfer {} failed: {}", tenant.id, d.proposalId, e.javaClass.simpleName)
            }
        }
        if (closed > 0) log.warn("tenant {}: {} transfer(s) closed with no word from Google after {} days", tenant.id, closed, DataTransferRules.UNRESOLVED_AFTER.toDays())
        return closed
    }

    /** Whether [seatId] has a transfer not yet over, while transfers are on for the tenant (ruling 1093). */
    private fun transferUnfinished(tenant: Tenant, seatId: UUID?): Boolean {
        val store = transfers ?: return false
        if (seatId == null || !gates.dataTransfer(tenant)) return false
        return seatId in store.seatsWithUnfinished(tenant.id, setOf(seatId))
    }

    /** What the Directory read refuses, or null to go on. The calls are filled in by the caller, which knows the slot this read belongs in. */
    private fun refusedBy(kind: ProposalKind, read: GoogleCall, expectedEmail: String?): Performed? {
        if (read.transport == Transport.NOT_SENT) return notSent(read)
        return when (ActionRules.freshUser(kind, read.status, read.responseJson, expectedEmail)) {
            ActionRules.FreshUser.FINE -> null
            ActionRules.FreshUser.GONE -> Performed(null, null, ActionOutcome.SKIPPED_CHANGED, "USER_GONE")
            ActionRules.FreshUser.ADDRESS_CHANGED -> Performed(null, null, ActionOutcome.SKIPPED_CHANGED, "USER_ADDRESS_CHANGED")
            ActionRules.FreshUser.ADMIN -> Performed(null, null, ActionOutcome.SKIPPED_CHANGED, "USER_IS_ADMIN")
            ActionRules.FreshUser.UNREADABLE -> Performed(null, null, ActionOutcome.FAILED, unanswered(read))
        }
    }

    /** Nothing left the machine (no token, or the grant was rejected): fail cleanly, write nothing. */
    private fun notSent(read: GoogleCall): Performed {
        val why = ActionRules.notSentReason(read.responseJson)
        return Performed(null, null, ActionOutcome.FAILED, if (why == "CREDENTIAL_REJECTED") "PRECHECK_CREDENTIAL_REJECTED" else "PRECHECK_NOT_SENT")
    }

    private fun unanswered(read: GoogleCall) = if (read.status != null) "PRECHECK_HTTP_${read.status}" else "PRECHECK_${read.transport}"

    /** Whether this tenant's credential can suspend users today (Home and Settings say so). */
    fun canSuspend(tenantId: UUID): Boolean = OAuthScopes.hasDirectoryWrite(credentials.grantedScopes(tenantId))

    companion object {
        /**
         * Ruling 644: the skips that end a schedule before its date. Each is a change the scan saw: the finding resolved (the
         * account was used, or it left the directory), the seat is gone, it is now an admin or the connected admin, or it is now
         * active. `SEAT_NOT_JUDGED`, `PRODUCT_UNKNOWN`, `SEAT_NOT_ELIGIBLE` and `SUSPENSIONS_OFF` are not: they are left for the claim.
         */
        val DEFINITE_SKIPS = setOf("FINDING_RESOLVED", "SEAT_GONE", "SEAT_IS_ADMIN", "SEAT_IS_CONNECTED_ADMIN", "SEAT_ACTIVE")
        /** How many transfer statuses one [refreshTransfers] reads at most (one tenant, one poll). */
        const val REFRESH_LIMIT = 20
    }
}
