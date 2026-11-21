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
        data class Go(val actionId: UUID, val proposal: Proposal, val userEmail: String, val googleUserId: String, val productId: String?) : Claim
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
            if (!actions.finish(tenant.id, claim.actionId, calls.precheck?.recorded(), calls.write?.recorded(), outcome, reason, now, calls.identity?.recorded())) {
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
                finalise(performed.copy(precheck = performed.precheck?.opaque(), write = performed.write?.opaque(), identity = performed.identity?.opaque()))
            } catch (e2: Exception) {
                // The row stays RUNNING: the sweep reaps it as unknown and holds the proposal, so nothing is ever sent twice.
                log.error("tenant {}: action {} on proposal {} ended {} {}, write status {}, and could not be recorded: {}", tenant.id, claim.actionId, proposalId, outcome, reason, write?.status, e2.javaClass.simpleName)
                false
            }
        }
        if (recorded) log.info("tenant {}: action {} on proposal {} {} {}", tenant.id, claim.actionId, proposalId, claim.proposal.kind, outcome)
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
            if (actions.countSince(tenant.id, now.minus(Duration.ofDays(1))) >= ActionRules.MAX_PER_DAY) return hold(HoldReason.RATE_LIMITED)
            if (ActionRules.needsDirectoryWrite(p.kind) && !OAuthScopes.hasDirectoryWrite(credentials.grantedScopes(tenant.id))) return hold(HoldReason.SCOPE_REQUIRED)
            if (p.holdReason != null) proposals.setHold(tenant.id, p.id, null)
        }
        val actionId = actions.claim(tenant.id, p, judged.productId, p.decidedBy, p.decidedAt, now) ?: return Claim.None
        if (skip != null) {
            actions.finish(tenant.id, actionId, null, null, ActionOutcome.SKIPPED_CHANGED, skip, now)
            proposals.finishExecution(tenant.id, p.id, ProposalState.SKIPPED_CHANGED, now)
            return Claim.Skipped(actionId)
        }
        val seat = judged.seat!!
        return Claim.Go(actionId, p, seat.primaryEmail, seat.googleUserId, judged.productId)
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
    private data class Judged(val productId: String?, val seat: SeatRecord?, val skip: String?)

    private fun judge(tenant: Tenant, p: Proposal, job: ScanJob?, ctx: Lazy<ProposalContext>): Judged {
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

    private data class Performed(val precheck: GoogleCall?, val write: GoogleCall?, val outcome: ActionOutcome, val reason: String?, val identity: GoogleCall? = null)

    /**
     * Outside the lock: the fresh reads, then the write only if they say the world is as approved. A licence call names the
     * user by an address up to a scan old, so the user is first read by the id Google never reuses: gone, or an address that
     * has moved, and nothing is written (the address may now be someone else's). A suspension's one read is that same read.
     */
    private fun perform(w: GoogleWorkspaceWriter, c: Claim.Go): Performed {
        val p = c.proposal
        val licenceWrite = p.kind == ProposalKind.RELEASE_LICENCE || p.kind == ProposalKind.REASSIGN_LICENCE
        val identity = if (licenceWrite) w.getUser(c.googleUserId) else null
        if (identity != null) refusedBy(p.kind, identity, c.userEmail)?.let { return it.copy(identity = identity) }
        val pre = when (p.kind) {
            ProposalKind.RELEASE_LICENCE, ProposalKind.REASSIGN_LICENCE -> w.getLicenceAssignment(c.productId!!, p.skuId!!, c.userEmail)
            ProposalKind.SUSPEND_USER, ProposalKind.UNSUSPEND_USER -> w.getUser(c.googleUserId)
            ProposalKind.REVIEW -> error("a review is never executed")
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
                ProposalKind.REVIEW -> error("unreachable")
            }, identity)
            true -> Unit
        }
        val write = when (p.kind) {
            ProposalKind.RELEASE_LICENCE -> w.releaseLicence(c.productId!!, p.skuId!!, c.userEmail)
            ProposalKind.REASSIGN_LICENCE -> w.reassignLicence(c.productId!!, p.skuId!!, c.userEmail)
            ProposalKind.SUSPEND_USER -> w.setSuspended(c.googleUserId, true)
            ProposalKind.UNSUSPEND_USER -> w.setSuspended(c.googleUserId, false)
            ProposalKind.REVIEW -> error("unreachable")
        }
        val (outcome, reason) = ActionRules.outcomeOf(write.status, write.transport)
        // A request that never left says why (a rejected credential asks the admin to reconnect), instead of the generic reason; so does a refusal the admin can do something about.
        val named = if (write.transport == Transport.NOT_SENT) ActionRules.notSentReason(write.responseJson) else ActionRules.refusalReason(write.status, write.responseJson) ?: reason
        return Performed(pre, write, outcome, named, identity)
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
    }
}
