package com.licencereclaim.agent

import com.licencereclaim.persistence.AgentPreferenceRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.HygieneRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.pricing.PriceProvenance
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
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

/**
 * Every write the admin makes to proposals from the app (agent spec §2.2, §5.3): deciding, making
 * one, and telling the agent to leave a seat alone. Each runs in one transaction under the tenant
 * lock, so it cannot interleave with a scan's reconcile or with another click on the same rows.
 * Nothing here reaches Google: approval is recorded for step 2 to execute, and only when actions are on.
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
    private val hygiene: HygieneRepository,
    private val contexts: ProposalContexts,
    private val clock: Clock = Clock.systemUTC(),
) {
    /** [snoozeDays] and [reason] are already validated by the caller. */
    fun decide(tenant: Tenant, id: UUID, decision: ProposalDecision, reason: String?, snoozeDays: Int, never: Boolean, by: String?): ProposalOutcome {
        jobs.lockTenant(tenant.id)
        val p = proposals.find(tenant.id, id) ?: return ProposalOutcome.NotFound
        val now = clock.instant()
        val ok = when (decision) {
            ProposalDecision.APPROVE -> {
                if (p.kind == ProposalKind.REVIEW) return ProposalOutcome.Refused(NOT_APPROVABLE)
                if (!props.actionsEnabled) return ProposalOutcome.Refused(ACTIONS_UNAVAILABLE)
                proposals.decide(tenant.id, id, ProposalState.APPROVED, by, DecisionChannel.APP, null, null, now)
            }
            ProposalDecision.DECLINE -> {
                val declined = proposals.decide(tenant.id, id, ProposalState.DECLINED, by, DecisionChannel.APP, reason, null, now)
                if (declined && never) learnNever(tenant, p, reason, by, now)
                declined
            }
            ProposalDecision.SNOOZE -> {
                val until = today(tenant, now).plusDays(snoozeDays.toLong())
                val wakeUp = until.atStartOfDay(tenant.timeZone).toInstant()
                proposals.snooze(tenant.id, id, until, wakeUp.plus(Duration.ofDays(ProposalRules.EXPIRES_AFTER_DAYS)))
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
        } else if (seat != null) {
            prefs.add(tenant.id, PreferenceKind.IGNORE_SEAT, seat.toString(), reason, by)
            withdrawSeat(tenant, seat, reason, by, now)
        }
    }

    /** Adds a preference; for a seat, also withdraws its open release and suspension proposals. Null on a duplicate. */
    fun addPreference(tenant: Tenant, kind: PreferenceKind, value: String, reason: String?, by: String?): Preference? {
        jobs.lockTenant(tenant.id)
        val stored = prefs.add(tenant.id, kind, value, reason, by) ?: return null
        if (kind == PreferenceKind.IGNORE_SEAT) withdrawSeat(tenant, UUID.fromString(value), reason, by, clock.instant())
        return stored
    }

    private fun withdrawSeat(tenant: Tenant, seat: UUID, reason: String?, by: String?, now: Instant) {
        proposals.openForSeat(tenant.id, seat)
            .filter { it.state == ProposalState.PROPOSED && (it.kind == ProposalKind.RELEASE_LICENCE || it.kind == ProposalKind.SUSPEND_USER) }
            .forEach { proposals.decide(tenant.id, it.id, ProposalState.DECLINED, by, DecisionChannel.APP, reason, null, now) }
    }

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
        val hygieneSeats = if (hygiene.scan(tenant.id, job.id)?.fetched == true) hygiene.seats(tenant.id, job.id) else emptyList()
        val ctx = contexts.build(
            tenant, job, findings.open(tenant.id), results.verdicts(tenant.id, job.id), hygieneSeats,
            firstScan = !jobs.hasFinishedOtherThan(tenant.id, job.id), now = now, today = today(tenant, now),
        )
        if (ProposalRules.seatBlocker(seat.id, kind, ctx, adminCreated = true) != null) return ProposalOutcome.Refused(NOT_ELIGIBLE)
        if (skuId != null && skuId !in results.seatLicenceSkus(tenant.id, job.id)[seat.id].orEmpty()) return ProposalOutcome.Refused(NOT_ELIGIBLE)
        val idle = ProposalRules.idleFindings(seat.id, kind, ctx, adminCreated = true)
        val days = idle.firstNotNullOfOrNull { it.details["daysInactive"]?.toString() }
        val candidate = if (kind == ProposalKind.RELEASE_LICENCE) {
            val line = results.savingsLines(tenant.id, job.id).firstOrNull { it.seatId == seat.id && it.skuId == skuId }
            val minor = line?.monthlyAmount?.minorUnits
            val currency = line?.monthlyAmount?.currency ?: tenant.currency
            val suspended = seat.id in ctx.suspendedSeats || idle.any { it.kind == FindingKind.SUSPENDED_STILL_LICENSED }
            ProposalCandidate(
                ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat.id, skuId, idle.map { it.id },
                minor, minor?.let { currency }, line?.provenance?.takeIf { minor != null && it != PriceProvenance.UNPRICED },
                ProposalRules.realisable(tenant.planType, minor),
                BY_YOU + ProposalText.release(suspended, days, ctx.skuNames[skuId] ?: skuId!!, minor, currency, tenant.planType, tenant.renewalDate),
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
    }
}
