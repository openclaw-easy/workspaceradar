package com.licencereclaim.agent

import com.licencereclaim.billing.Entitlement
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.AgentPreferenceRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.pricing.PriceProvenance
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.temporal.ChronoUnit
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

sealed interface ProposalOutcome {
    data class Created(val id: UUID) : ProposalOutcome
    data object Done : ProposalOutcome
    data object NotFound : ProposalOutcome
    data class Refused(val reason: String) : ProposalOutcome
}

/** The result of an approval or an undo. [Approved] names the stored APPROVED proposal; [needsGrant]: running it needs the Directory write scope the tenant has not granted. */
sealed interface ApproveOutcome {
    data class Approved(val proposalId: UUID, val needsGrant: Boolean) : ApproveOutcome
    data object NotFound : ApproveOutcome
    data object PaidFeature : ApproveOutcome
    data class Refused(val reason: String) : ApproveOutcome
}

/**
 * Every write the admin makes to proposals from the app (agent spec §2.2, §5.3): deciding, making
 * one, and telling the agent to leave a seat alone. Each runs in one transaction under the tenant
 * lock, so it cannot interleave with a scan's reconcile or with another click on the same rows.
 * Nothing here reaches Google: an approval is recorded (only when actions are on) and handed to
 * the [ActionRunner], which executes it after the transaction that stored it has committed.
 */
@Service
@Transactional
class ProposalDecisionService(
    private val props: AgentProperties,
    private val jobs: ScanJobRepository,
    private val proposals: ProposalRepository,
    private val findings: FindingRepository,
    private val prefs: AgentPreferenceRepository,
    private val seats: SeatRepository,
    private val results: ScanResultRepository,
    private val contexts: ProposalContexts,
    private val entitlement: Entitlement,
    private val runner: ActionRunner,
    private val actions: ActionRepository,
    private val executor: ActionExecutor,
    private val credentials: CredentialRepository,
    private val clock: Clock = Clock.systemUTC(),
    private val gates: FeatureGates = FeatureGates(props),
) {
    /** [snoozeDays] and [reason] are already validated by the caller. */
    fun decide(tenant: Tenant, id: UUID, decision: ProposalDecision, reason: String?, snoozeDays: Int, never: Boolean, by: String?, channel: DecisionChannel = DecisionChannel.APP): ProposalOutcome {
        jobs.lockTenant(tenant.id)
        val p = visible(tenant, proposals.find(tenant.id, id)) ?: return ProposalOutcome.NotFound
        // In the app the signed-in admin is checked by the request's guard; from an email only the decider named on the message is
        // known, so it is checked here, under the lock the credential swap also takes.
        if (channel != DecisionChannel.APP && isReplaced(tenant, by)) return ProposalOutcome.Refused(SIGN_IN_AGAIN)
        val now = clock.instant()
        val ok = when (decision) {
            // An approval is followed by a run, which must start after this transaction commits: see [approve].
            ProposalDecision.APPROVE -> throw IllegalArgumentException("an approval goes through approve()")
            ProposalDecision.DECLINE -> {
                val declined = declineOrWithdraw(tenant, id, by, reason, now, channel)
                if (declined && never) learnNever(tenant, p, reason, by, now)
                declined
            }
            ProposalDecision.SNOOZE -> {
                val until = today(tenant, now).plusDays(snoozeDays.toLong())
                val wakeUp = until.atStartOfDay(tenant.timeZone).toInstant()
                proposals.snooze(tenant.id, id, until, wakeUp.plus(Duration.ofDays(ProposalRules.EXPIRES_AFTER_DAYS)), now)
            }
            ProposalDecision.DONE -> {
                if (p.kind != ProposalKind.REVIEW) return ProposalOutcome.Refused(NOT_A_REVIEW)
                proposals.markDone(tenant.id, id, now)
            }
        }
        return if (ok) ProposalOutcome.Done else ProposalOutcome.Refused(if (p.state == ProposalState.PROPOSED && !p.expiresAt.isAfter(now)) EXPIRED else ALREADY_DECIDED)
    }

    /**
     * "Never for this one". A release or suspension puts the seat on the ignore list, so the rules
     * stop proposing on it, and withdraws its other open release or suspension proposals. A review
     * ignores the findings it was raised on, so the same situation is not raised again; a new
     * situation (another seat forwarding, say) still is.
     */
    private fun learnNever(tenant: Tenant, p: Proposal, reason: String?, by: String?, now: Instant) {
        val seat = p.subjectId
        if (p.kind == ProposalKind.REVIEW) {
            p.findingIds.forEach { findings.setAdminState(tenant.id, it, AdminState.IGNORED, null, reason) }
        } else if (seat != null && seatAction(p)) {
            prefs.add(tenant.id, PreferenceKind.IGNORE_SEAT, seat.toString(), reason, by)
            withdrawSeat(tenant, seat, reason, by, now)
        }
    }

    /**
     * Adds a preference, and withdraws what it says to leave alone: every open release or suspension on the seat, or on the
     * seats in the org unit; for a kind of finding, every proposal resting on one (a review too, since that kind is what it
     * asks about). An approval that is only waiting goes as well: "leave this alone" must hold for it, or it would run when
     * the hold clears. What was already claimed runs. Null on a duplicate.
     */
    fun addPreference(tenant: Tenant, kind: PreferenceKind, value: String, reason: String?, by: String?): Preference? {
        jobs.lockTenant(tenant.id)
        val stored = prefs.add(tenant.id, kind, value, reason, by) ?: return null
        val now = clock.instant()
        when (kind) {
            PreferenceKind.IGNORE_SEAT -> withdrawSeat(tenant, UUID.fromString(value), reason, by, now)
            PreferenceKind.IGNORE_OU -> withdraw(tenant, proposals.openForSeats(tenant.id, seats.idsInOrgUnits(tenant.id, setOf(value))).filter(::seatAction), reason, by, now)
            PreferenceKind.IGNORE_KIND -> {
                val ofKind = findings.open(tenant.id).filter { it.kind.name == value }.map { it.id }.toSet()
                withdraw(tenant, proposals.openRestingOn(tenant.id, ofKind), reason, by, now)
            }
        }
        return stored
    }

    private fun withdrawSeat(tenant: Tenant, seat: UUID, reason: String?, by: String?, now: Instant) {
        withdraw(tenant, proposals.openForSeat(tenant.id, seat).filter(::seatAction), reason, by, now)
    }

    /** Only a release or a suspension: an undo the admin clicked, or a review of the seat, is not what a seat preference is about. */
    private fun seatAction(p: Proposal) = p.kind == ProposalKind.RELEASE_LICENCE || p.kind == ProposalKind.SUSPEND_USER

    private fun withdraw(tenant: Tenant, rows: List<Proposal>, reason: String?, by: String?, now: Instant) {
        rows.forEach { declineOrWithdraw(tenant, it.id, by, reason, now, DecisionChannel.APP) }
    }

    /** An open proposal is declined; an approval is taken back if it is only waiting ([ProposalRepository.withdrawApproval]). The caller holds the tenant lock. */
    private fun declineOrWithdraw(tenant: Tenant, id: UUID, by: String?, reason: String?, now: Instant, channel: DecisionChannel): Boolean =
        proposals.decide(tenant.id, id, ProposalState.DECLINED, by, channel, reason, null, now) ||
            proposals.withdrawApproval(tenant.id, id, by, channel, reason, now)

    /**
     * A release ([skuId] required) or a suspension the admin asks for. Judged by the rules' own
     * [ProposalRules.seatBlocker] on the latest finished scan, without the ignore lists or the
     * decline cool-down: the admin asked. The figure is the seat's savings line for that SKU.
     */
    fun create(tenant: Tenant, seatId: UUID, kind: ProposalKind, skuId: String?): ProposalOutcome {
        require(kind == ProposalKind.RELEASE_LICENCE || kind == ProposalKind.SUSPEND_USER) { "the admin proposes releases and suspensions only" }
        require(kind != ProposalKind.RELEASE_LICENCE || skuId != null) { "a release names its SKU" }
        jobs.lockTenant(tenant.id)
        val seat = seats.find(tenant.id, seatId) ?: return ProposalOutcome.NotFound
        val job = jobs.latestFinished(tenant.id) ?: return ProposalOutcome.Refused(NO_SCAN)
        val now = clock.instant()
        val ctx = contexts.forFinishedScan(tenant, job, now, today(tenant, now))
        if (ProposalRules.seatBlocker(seat.id, kind, ctx, adminCreated = true) != null) return ProposalOutcome.Refused(NOT_ELIGIBLE)
        if (skuId != null && skuId !in results.seatLicenceSkus(tenant.id, job.id)[seat.id].orEmpty()) return ProposalOutcome.Refused(NOT_ELIGIBLE)
        val idle = ProposalRules.idleFindings(seat.id, kind, ctx, adminCreated = true)
        val days = idle.firstNotNullOfOrNull { it.details["daysInactive"]?.toString() }
        val candidate = if (kind == ProposalKind.RELEASE_LICENCE) {
            val line = results.savingsLines(tenant.id, job.id).firstOrNull { it.seatId == seat.id && it.skuId == skuId }
            val minor = line?.monthlyAmount?.minorUnits
            val currency = line?.monthlyAmount?.currency ?: tenant.currency
            val suspended = seat.id in ctx.suspendedSeats || idle.any { it.kind == FindingKind.SUSPENDED_STILL_LICENSED }
            val releases = StorageCheck.releasesBySku(ctx.openProposalKeys + ProposalKey.of(ProposalKind.RELEASE_LICENCE, seat.id, skuId))[skuId] ?: 1
            ProposalCandidate(
                ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat.id, skuId, idle.map { it.id },
                minor, minor?.let { currency }, line?.provenance?.takeIf { minor != null && it != PriceProvenance.UNPRICED },
                ProposalRules.realisable(tenant.planType, minor),
                BY_YOU + ProposalText.release(suspended, days, ctx.skuNames[skuId] ?: skuId!!, minor, currency, tenant.planType, tenant.renewalDate, StorageCheck.afterRelease(ctx.domainStorage, skuId!!, releases), ProposalText.heldMb(idle), ProposalText.neverSignedIn(idle)),
            )
        } else {
            ProposalCandidate(
                ProposalKind.SUSPEND_USER, SubjectType.SEAT, seat.id, null, idle.map { it.id }, null, null, null,
                Realisable.NONE, BY_YOU + ProposalText.suspend(days),
            )
        }
        if (candidate.key in ctx.openProposalKeys) return ProposalOutcome.Refused(ALREADY_PROPOSED)
        val id = proposals.insertAll(tenant.id, listOf(candidate), now, now.plus(Duration.ofDays(ProposalRules.EXPIRES_AFTER_DAYS)), CreatedVia.ADMIN)
            .singleOrNull() ?: return ProposalOutcome.Refused(ALREADY_PROPOSED)
        return ProposalOutcome.Created(id)
    }

    /**
     * The approval itself (spec §4.3 step 1), then the run. Not in the class's transaction: the
     * approval is stored and committed under the tenant lock first, because the run happens on
     * another thread and must find it. The gate order matters: a review or a closed proposal is
     * refused before the paid check, so a free admin sees the real reason.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun approve(tenant: Tenant, id: UUID, by: String?, channel: DecisionChannel = DecisionChannel.APP): ApproveOutcome {
        val stored: ApproveOutcome = jobs.inTenantLock(tenant.id) {
            val p = visible(tenant, proposals.find(tenant.id, id)) ?: return@inTenantLock ApproveOutcome.NotFound
            if (p.kind == ProposalKind.REVIEW) return@inTenantLock ApproveOutcome.Refused(NOT_APPROVABLE)
            if (!props.actionsEnabled || suspensionOff(tenant, p.kind)) return@inTenantLock ApproveOutcome.Refused(ACTIONS_UNAVAILABLE)
            if (isReplaced(tenant, by)) return@inTenantLock ApproveOutcome.Refused(SIGN_IN_AGAIN)
            val now = clock.instant()
            if (p.state != ProposalState.PROPOSED) return@inTenantLock ApproveOutcome.Refused(ALREADY_DECIDED)
            if (!p.expiresAt.isAfter(now)) return@inTenantLock ApproveOutcome.Refused(EXPIRED)
            if (!entitlement.isPaid(tenant)) return@inTenantLock ApproveOutcome.PaidFeature
            if (!proposals.decide(tenant.id, id, ProposalState.APPROVED, by, channel, null, null, now)) {
                return@inTenantLock ApproveOutcome.Refused(ALREADY_DECIDED)
            }
            ApproveOutcome.Approved(id, needsGrant = needsGrant(tenant, p.kind))
        }
        if (stored is ApproveOutcome.Approved) runner.runSoon(tenant.id)
        return stored
    }

    /** Ruling 542: a settings review hidden with the security reads off (or a Drive review with Drive sharing off) is not there to see, decide or approve. */
    private fun visible(tenant: Tenant, p: Proposal?): Proposal? = p?.takeUnless { SettingsVisibility.hidden(it, gates.hiddenKinds(tenant)) }

    data class ApproveAllOutcome(val approved: List<UUID>, val refused: List<Pair<UUID, String>>, val needsGrant: Boolean)

    /**
     * Spec §5.2 "Approve all releases": each id judged on its own, one paid check for all (null:
     * not paid, nothing changed). The approvals are dated a microsecond apart in the order given,
     * so the executor, which runs oldest approval first, runs them as the admin listed them.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun approveAll(tenant: Tenant, ids: List<UUID>, by: String?, channel: DecisionChannel = DecisionChannel.APP): ApproveAllOutcome? {
        if (!entitlement.isPaid(tenant)) return null
        val approved = mutableListOf<UUID>()
        val refused = mutableListOf<Pair<UUID, String>>()
        var grant = false
        jobs.inTenantLock(tenant.id) {
            val now = clock.instant()
            val stale = isReplaced(tenant, by)
            ids.distinct().forEachIndexed { i, id ->
                val p = visible(tenant, proposals.find(tenant.id, id))
                when {
                    p == null -> refused += id to NOT_FOUND
                    p.kind == ProposalKind.REVIEW -> refused += id to NOT_APPROVABLE
                    !props.actionsEnabled || suspensionOff(tenant, p.kind) -> refused += id to ACTIONS_UNAVAILABLE
                    stale -> refused += id to SIGN_IN_AGAIN
                    p.state != ProposalState.PROPOSED -> refused += id to ALREADY_DECIDED
                    !p.expiresAt.isAfter(now) -> refused += id to EXPIRED
                    proposals.decide(tenant.id, id, ProposalState.APPROVED, by, channel, null, null, now.plus(i.toLong(), ChronoUnit.MICROS)) -> {
                        approved += id
                        grant = grant || needsGrant(tenant, p.kind)
                    }
                    else -> refused += id to ALREADY_DECIDED
                }
            }
        }
        if (approved.isNotEmpty()) runner.runSoon(tenant.id)
        return ApproveAllOutcome(approved, refused, grant)
    }

    /**
     * Spec §4.4: the inverse of a done action, as its own proposal approved by this click. The
     * undo rests on no finding; it names the action it undoes, which carries the product id.
     * Not gated by the paid check: putting a licence back, or unblocking sign-in, is a reversal.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun undo(tenant: Tenant, actionId: UUID, by: String?): ApproveOutcome {
        val stored: ApproveOutcome = jobs.inTenantLock(tenant.id) {
            val a = actions.find(tenant.id, actionId) ?: return@inTenantLock ApproveOutcome.NotFound
            if (!props.actionsEnabled || suspensionOff(tenant, a.kind)) return@inTenantLock ApproveOutcome.Refused(ACTIONS_UNAVAILABLE)
            if (isReplaced(tenant, by)) return@inTenantLock ApproveOutcome.Refused(SIGN_IN_AGAIN)
            val now = clock.instant()
            val later = actions.laterActionBlocksUndo(tenant.id, a)
            if (!ActionRules.undoable(a, later, now)) return@inTenantLock ApproveOutcome.Refused(NOT_UNDOABLE)
            val inverse = ActionRules.inverseKind(a.kind) ?: return@inTenantLock ApproveOutcome.Refused(NOT_UNDOABLE)
            val seat = a.subjectId?.let { seats.find(tenant.id, it) } ?: return@inTenantLock ApproveOutcome.Refused(NOT_UNDOABLE)
            val skuName = a.skuId?.let { results.skuNamesForTenant(tenant.id)[it] ?: it }
            val candidate = ProposalCandidate(
                inverse, SubjectType.SEAT, seat.id, a.skuId, emptyList(), null, null, null, Realisable.NONE,
                if (inverse == ProposalKind.REASSIGN_LICENCE) ProposalText.reassign(skuName ?: "Google Workspace") else ProposalText.unsuspend(),
            )
            val id = proposals.insertUndo(tenant.id, candidate, a.id, by, now, now.plus(Duration.ofDays(ProposalRules.EXPIRES_AFTER_DAYS)))
                ?: return@inTenantLock ApproveOutcome.Refused(ALREADY_PROPOSED)
            ApproveOutcome.Approved(id, needsGrant = needsGrant(tenant, inverse))
        }
        if (stored is ApproveOutcome.Approved) runner.runSoon(tenant.id)
        return stored
    }

    /**
     * [by] is not the connected admin. Every decision checks it under the tenant lock, which the credential swap also takes: the
     * request's gate ([com.licencereclaim.api.CurrentAdminGuard]) checked the session outside it, and another admin's connect can
     * land between that check and this approval. An approval stored after the swap would run on the new admin's grant. The
     * confirm page also asks it before reading anything, so a former admin's link shows no seat.
     */
    @Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
    fun isReplaced(tenant: Tenant, by: String?): Boolean {
        val current = credentials.adminEmail(tenant.id) ?: return false
        return by != null && !by.trim().equals(current.trim(), ignoreCase = true)
    }

    /** Suspending or unsuspending while [FeatureGates.suspensions] is off for the tenant: refused, whatever scope the admin holds. */
    private fun suspensionOff(tenant: Tenant, kind: ProposalKind) = ActionRules.needsDirectoryWrite(kind) && !gates.suspensions(tenant)

    private fun needsGrant(tenant: Tenant, kind: ProposalKind) = ActionRules.needsDirectoryWrite(kind) && !executor.canSuspend(tenant.id)

    private fun today(tenant: Tenant, now: Instant): LocalDate = now.atZone(tenant.timeZone).toLocalDate()

    companion object {
        const val BY_YOU = "Proposed by you. "
        const val NOT_ELIGIBLE = "NOT_ELIGIBLE"
        const val NO_SCAN = "NO_SCAN"
        const val ALREADY_PROPOSED = "ALREADY_PROPOSED"
        const val ALREADY_DECIDED = "ALREADY_DECIDED"
        const val EXPIRED = "EXPIRED"
        const val ACTIONS_UNAVAILABLE = "ACTIONS_UNAVAILABLE"
        const val NOT_A_REVIEW = "NOT_A_REVIEW"
        const val NOT_APPROVABLE = "NOT_APPROVABLE"
        const val NOT_UNDOABLE = "NOT_UNDOABLE"
        const val NOT_FOUND = "NOT_FOUND"
        const val SIGN_IN_AGAIN = "SIGN_IN_AGAIN"
    }
}
