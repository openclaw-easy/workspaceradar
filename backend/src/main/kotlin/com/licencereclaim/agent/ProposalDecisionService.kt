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
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.pricing.PriceProvenance
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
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
    /** Reads the tenant again under the lock, so a schedule snapshots the plan as it is at that moment. Absent: the caller's copy. */
    private val tenants: TenantRepository? = null,
    /** Re-prices a schedule whose plan changed when its date is decided again (ruling 659). Absent: the figure stays. */
    private val figures: OpenProposalFigures? = null,
    /** A savepoint for that re-price (ruling 663), so one that fails in the database is rolled back alone. Absent: unisolated. */
    private val txManager: PlatformTransactionManager? = null,
) {
    private val log = LoggerFactory.getLogger(ProposalDecisionService::class.java)

    private val savepoint: TransactionTemplate? = txManager?.let { TransactionTemplate(it).apply { propagationBehavior = TransactionDefinition.PROPAGATION_NESTED } }

    /**
     * Ruling 663: the re-price is extra to the decision it follows. One that fails is rolled back to its savepoint and logged (ids
     * and type only); the row keeps the figure it was approved at, and the date or the Run now stands.
     */
    private fun repriceQuietly(tenant: Tenant, p: Proposal) {
        val f = figures ?: return
        try {
            savepoint?.execute { f.repriceApproved(tenant, p) } ?: f.repriceApproved(tenant, p)
        } catch (e: Exception) {
            log.warn("tenant {}: re-pricing approval {} after a plan change failed, its figure stays as approved: {}", tenant.id, p.id, e.javaClass.simpleName)
        }
    }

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
     *
     * With [scheduledFor] it is an approval with a date (scheduled actions spec §1, §4.1): a review or an undo is refused
     * [NOT_SCHEDULABLE] where a review is refused today (ruling 627), the date is judged after the paid check
     * ([DATE_OUT_OF_RANGE], [SCHEDULE_FULL]), and the runner is not woken: nothing is due before the date. Without one,
     * nothing differs from before.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun approve(tenant: Tenant, id: UUID, by: String?, channel: DecisionChannel = DecisionChannel.APP, scheduledFor: LocalDate? = null): ApproveOutcome {
        val stored: ApproveOutcome = jobs.inTenantLock(tenant.id) {
            val p = visible(tenant, proposals.find(tenant.id, id)) ?: return@inTenantLock ApproveOutcome.NotFound
            if (p.kind == ProposalKind.REVIEW) return@inTenantLock ApproveOutcome.Refused(if (scheduledFor != null) NOT_SCHEDULABLE else NOT_APPROVABLE)
            // Ruling 1064: a transfer is approved only with its recipient, in the app's transfer dialog; never here, nor from an email.
            if (p.kind == ProposalKind.TRANSFER_DATA) return@inTenantLock ApproveOutcome.Refused(NOT_APPROVABLE)
            if (scheduledFor != null && !ScheduleRules.schedulable(p)) return@inTenantLock ApproveOutcome.Refused(NOT_SCHEDULABLE)
            if (!props.actionsEnabled || suspensionOff(tenant, p.kind)) return@inTenantLock ApproveOutcome.Refused(ACTIONS_UNAVAILABLE)
            if (isReplaced(tenant, by)) return@inTenantLock ApproveOutcome.Refused(SIGN_IN_AGAIN)
            val now = clock.instant()
            if (p.state != ProposalState.PROPOSED) return@inTenantLock ApproveOutcome.Refused(ALREADY_DECIDED)
            if (!p.expiresAt.isAfter(now)) return@inTenantLock ApproveOutcome.Refused(EXPIRED)
            if (!entitlement.isPaid(tenant)) return@inTenantLock ApproveOutcome.PaidFeature
            if (scheduledFor != null) {
                val locked = current(tenant)
                dateRefusal(locked, scheduledFor, now, movingFrom = null)?.let { return@inTenantLock ApproveOutcome.Refused(it) }
                val s = ScheduleRules.schedule(scheduledFor, locked, now)
                if (!proposals.approveScheduled(tenant.id, id, by, channel, now, s, ScheduleRules.expiresAt(s))) {
                    return@inTenantLock ApproveOutcome.Refused(ALREADY_DECIDED)
                }
            } else if (!proposals.decide(tenant.id, id, ProposalState.APPROVED, by, channel, null, null, now)) {
                return@inTenantLock ApproveOutcome.Refused(ALREADY_DECIDED)
            }
            ApproveOutcome.Approved(id, needsGrant = needsGrant(tenant, p.kind))
        }
        if (stored is ApproveOutcome.Approved && scheduledFor == null) runner.runSoon(tenant.id)
        return stored
    }

    /**
     * Spec §4.1: a new date for a scheduled approval that is only waiting, or none ([scheduledFor] null: Run now, which clears
     * the schedule and runs it). Approve's gates (actions on, the suspension gate, not a replaced admin, paid: ruling 613), then
     * the date against today and the plan now; a date already the row's own does not count against its own date's cap. Only a
     * row with a schedule ([NOT_SCHEDULED], ruling 618); one with a call in flight or an unknown outcome is refused
     * [ALREADY_DECIDED], under the lock the claim also takes.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun reschedule(tenant: Tenant, id: UUID, scheduledFor: LocalDate?, by: String?): ApproveOutcome {
        val stored: ApproveOutcome = jobs.inTenantLock(tenant.id) {
            val p = visible(tenant, proposals.find(tenant.id, id)) ?: return@inTenantLock ApproveOutcome.NotFound
            if (!ScheduleRules.schedulable(p)) return@inTenantLock ApproveOutcome.Refused(NOT_SCHEDULABLE)
            if (!props.actionsEnabled || suspensionOff(tenant, p.kind)) return@inTenantLock ApproveOutcome.Refused(ACTIONS_UNAVAILABLE)
            if (isReplaced(tenant, by)) return@inTenantLock ApproveOutcome.Refused(SIGN_IN_AGAIN)
            val now = clock.instant()
            if (p.state != ProposalState.APPROVED) return@inTenantLock ApproveOutcome.Refused(ALREADY_DECIDED)
            val was = p.schedule ?: return@inTenantLock ApproveOutcome.Refused(NOT_SCHEDULED)
            if (!p.expiresAt.isAfter(now)) return@inTenantLock ApproveOutcome.Refused(EXPIRED)
            if (!entitlement.isPaid(tenant)) return@inTenantLock ApproveOutcome.PaidFeature
            val s = scheduledFor?.let { date ->
                val locked = current(tenant)
                dateRefusal(locked, date, now, movingFrom = was.scheduledFor)?.let { return@inTenantLock ApproveOutcome.Refused(it) }
                ScheduleRules.schedule(date, locked, now)
            }
            val expiresAt = s?.let(ScheduleRules::expiresAt) ?: now.plus(Duration.ofDays(ProposalRules.EXPIRES_AFTER_DAYS))
            if (!proposals.reschedule(tenant.id, id, s, expiresAt, now)) return@inTenantLock ApproveOutcome.Refused(ALREADY_DECIDED)
            // Ruling 659: a date decided again (or Run now) on a plan other than the one it was scheduled under is decided on the
            // plan now, so the approval records the figure under it; a currency or price change alone leaves it as approved.
            val locked = current(tenant)
            if (ScheduleRules.planChanged(was, locked)) repriceQuietly(locked, p)
            ApproveOutcome.Approved(id, needsGrant = needsGrant(tenant, p.kind))
        }
        if (stored is ApproveOutcome.Approved && scheduledFor == null) runner.runSoon(tenant.id)
        return stored
    }

    /**
     * Why [date] cannot be scheduled for now (spec §1.3), or null: outside the window, or its date full, or (for a new schedule,
     * [movingFrom] null) the tenant's waiting schedules full. A row moving from [movingFrom] already counts on that date and in
     * the waiting total, so it is left out of both.
     */
    private fun dateRefusal(tenant: Tenant, date: LocalDate, now: Instant, movingFrom: LocalDate?): String? {
        val window = ScheduleRules.window(tenant, ScheduleRules.today(tenant, now)) ?: return RENEWAL_DATE_PASSED
        if (!window.contains(date)) return DATE_OUT_OF_RANGE
        val onDate = proposals.countScheduled(tenant.id, date) - (if (movingFrom == date) 1 else 0)
        if (onDate >= ScheduleRules.MAX_PER_DATE) return SCHEDULE_FULL
        if (movingFrom == null && proposals.countScheduled(tenant.id, null) >= ScheduleRules.MAX_WAITING) return SCHEDULE_FULL
        return null
    }

    /** The tenant as stored now; the caller holds the tenant lock, which a plan change also takes. */
    private fun current(tenant: Tenant): Tenant = tenants?.find(tenant.id) ?: tenant

    /** Ruling 542: a settings review hidden with the security reads off (or a Drive review with Drive sharing off) is not there to see, decide or approve. */
    private fun visible(tenant: Tenant, p: Proposal?): Proposal? = p?.takeUnless { SettingsVisibility.hidden(it, gates.hiddenKinds(tenant)) }

    /**
     * [callRefused]: the whole call was refused and nothing was approved: a date outside the window ([DATE_OUT_OF_RANGE]), or an
     * annual renewal date that leaves no window ([RENEWAL_DATE_PASSED], ruling 643). Never while actions are off or the decider
     * is a replaced admin: those are said per id (ruling 645).
     */
    data class ApproveAllOutcome(val approved: List<UUID>, val refused: List<Pair<UUID, String>>, val needsGrant: Boolean, val callRefused: String? = null)

    /**
     * Spec §5.2 "Approve all releases": each id judged on its own, one paid check for all (null:
     * not paid, nothing changed). The approvals are dated a microsecond apart in the order given,
     * so the executor, which runs oldest approval first, runs them as the admin listed them.
     *
     * With [scheduledFor] (scheduled actions spec §6): one date for the list. Outside the window, the call is refused and nothing
     * is approved; otherwise each id is judged as without a date, plus [NOT_SCHEDULABLE] for a review or an undo and
     * [SCHEDULE_FULL] once the date's or the tenant's cap is reached, in list order. The runner is not woken.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun approveAll(tenant: Tenant, ids: List<UUID>, by: String?, channel: DecisionChannel = DecisionChannel.APP, scheduledFor: LocalDate? = null): ApproveAllOutcome? {
        if (!entitlement.isPaid(tenant)) return null
        val approved = mutableListOf<UUID>()
        val refused = mutableListOf<Pair<UUID, String>>()
        var grant = false
        val callRefused: String? = jobs.inTenantLock(tenant.id) inLock@{
            val now = clock.instant()
            val stale = isReplaced(tenant, by)
            val locked = if (scheduledFor != null) current(tenant) else tenant
            // Ruling 645: actions off, or a replaced admin, is said per id as without a date; the window is judged only past them.
            val gated = !props.actionsEnabled || stale
            if (scheduledFor != null && !gated) {
                val window = ScheduleRules.window(locked, ScheduleRules.today(locked, now)) ?: return@inLock RENEWAL_DATE_PASSED
                if (!window.contains(scheduledFor)) return@inLock DATE_OUT_OF_RANGE
            }
            // Only built when it can be stored: past the gates, every id below is refused before it is read.
            val s = scheduledFor?.takeIf { !gated }?.let { ScheduleRules.schedule(it, locked, now) }
            var onDate = scheduledFor?.let { proposals.countScheduled(tenant.id, it) } ?: 0
            var waiting = if (scheduledFor != null) proposals.countScheduled(tenant.id, null) else 0
            ids.distinct().forEachIndexed { i, id ->
                val p = visible(tenant, proposals.find(tenant.id, id))
                val at = now.plus(i.toLong(), ChronoUnit.MICROS)
                when {
                    p == null -> refused += id to NOT_FOUND
                    p.kind == ProposalKind.REVIEW || p.kind == ProposalKind.TRANSFER_DATA -> refused += id to (if (scheduledFor != null) NOT_SCHEDULABLE else NOT_APPROVABLE)
                    scheduledFor != null && !ScheduleRules.schedulable(p) -> refused += id to NOT_SCHEDULABLE
                    !props.actionsEnabled || suspensionOff(tenant, p.kind) -> refused += id to ACTIONS_UNAVAILABLE
                    stale -> refused += id to SIGN_IN_AGAIN
                    p.state != ProposalState.PROPOSED -> refused += id to ALREADY_DECIDED
                    !p.expiresAt.isAfter(now) -> refused += id to EXPIRED
                    s != null && (onDate >= ScheduleRules.MAX_PER_DATE || waiting >= ScheduleRules.MAX_WAITING) -> refused += id to SCHEDULE_FULL
                    s != null && proposals.approveScheduled(tenant.id, id, by, channel, at, s, ScheduleRules.expiresAt(s)) -> {
                        approved += id
                        onDate++
                        waiting++
                        grant = grant || needsGrant(tenant, p.kind)
                    }
                    // Without a date only: an approval asked with one is never stored as immediate, whatever made `s` null.
                    scheduledFor == null && proposals.decide(tenant.id, id, ProposalState.APPROVED, by, channel, null, null, at) -> {
                        approved += id
                        grant = grant || needsGrant(tenant, p.kind)
                    }
                    else -> refused += id to ALREADY_DECIDED
                }
            }
            null
        }
        if (callRefused != null) return ApproveAllOutcome(emptyList(), emptyList(), needsGrant = false, callRefused = callRefused)
        if (approved.isNotEmpty() && scheduledFor == null) runner.runSoon(tenant.id)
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
        /** Scheduled actions spec §8: a date outside the window (400). */
        const val DATE_OUT_OF_RANGE = "DATE_OUT_OF_RANGE"
        /** The date's 50, or the tenant's 200 waiting, are taken (409). */
        const val SCHEDULE_FULL = "SCHEDULE_FULL"
        /** A review or an undo: only a release or a suspension runs on a date (409). */
        const val NOT_SCHEDULABLE = "NOT_SCHEDULABLE"
        /** A date change on an approval that has none (409, ruling 618). */
        const val NOT_SCHEDULED = "NOT_SCHEDULED"
        /** An annual plan whose declared renewal date has passed or is tomorrow: no date is left before it (409, ruling 643). */
        const val RENEWAL_DATE_PASSED = "RENEWAL_DATE_PASSED"
    }
}
