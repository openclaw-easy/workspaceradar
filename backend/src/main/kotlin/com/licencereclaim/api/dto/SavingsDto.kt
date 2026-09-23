package com.licencereclaim.api.dto

import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SavingsSummary
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * `GET /api/v1/scans/{id}/savings` -- the headline figure and its provenance breakdown.
 *
 * Carries **no unqualified money field**. [SavingsDtoTest] guards this with a reflection check
 * over every [MoneyDto]-typed property: exactly [realisableNow] and [realisableAtRenewal] may
 * exist, both already qualified by realisability, mirroring the guard Batch 1 put on
 * [SavingsSummary] itself -- this is the field an admin's browser actually renders, so the
 * carried-forward guard matters more here than the one on the domain type it wraps.
 * [byProvenance] does not count: its classifier is `Map`, not [MoneyDto], and every entry in it
 * is already tagged by [PriceProvenance] rather than being a bare total.
 *
 * A [PARTIAL][ScanStatus.PARTIAL] job legitimately carries a real euro figure built on
 * *degraded* verdicts -- some sample dates were never fetched. [status] and
 * [degradedVerdictCount] ride along on every response so a client can never render that figure
 * as confidently as a [COMPLETE][ScanStatus.COMPLETE] one without looking at [status] first.
 *
 * A [FAILED][ScanStatus.FAILED] job never reaches this type at all -- see
 * [com.licencereclaim.api.ScanFailedException] and [com.licencereclaim.api.ApiExceptionHandler]:
 * nothing is behind a failed job's figures (Task 15 deletes its result rows before marking it
 * failed), so serving a zero-looking [SavingsDto] for one would be indistinguishable from a
 * genuine "nothing to reclaim" answer.
 *
 * [planType] and [renewalDate] -- and therefore which of [realisableNow]/[realisableAtRenewal]
 * is non-null -- are read at request time, off the tenant's *current* plan, not whatever plan
 * was on record when this job ran. This is a deliberate choice, not an oversight: a plan change
 * between scan and read intentionally changes a historical job's answer here, because the
 * question this endpoint answers is "what can be released now", not "what could have been
 * released when this scan ran". `savings_line.realisable_now` still records the plan-at-scan-time
 * fact for history; this response never reads that column.
 */
data class SavingsDto(
    val jobId: UUID,
    val status: ScanStatus,
    val snapshotDate: LocalDate?,
    val currency: Currency,
    val realisableNow: MoneyDto?,
    val realisableAtRenewal: MoneyDto?,
    val renewalDate: LocalDate?,
    val planType: PlanType,
    val dormantSeatCount: Int,
    val unpricedDormantSeatCount: Int,
    val suspendedDormantSeatCount: Int,
    val unknownSeatCount: Int,
    val activeSeatCount: Int,
    val byProvenance: Map<PriceProvenance, MoneyDto>,
    /** Count of verdicts behind this figure judged with [com.licencereclaim.dormancy.Confidence.DEGRADED]
     *  confidence -- the carried-forward PARTIAL-vs-COMPLETE signal (see the class KDoc). Zero
     *  on a COMPLETE job or on a job that has not reached dormancy yet. */
    val degradedVerdictCount: Int,
    /**
     * Most recent [com.licencereclaim.persistence.ScanResultRepository.maxPricedAt] across this
     * job's `savings_line` rows -- when these figures were last computed. `null` only when the
     * job has none yet ([notYetComputed]'s QUEUED/ROSTER_READY case, or a COMPLETE/PARTIAL job
     * with zero dormant seats). Task 19: without this, a dashboard left open across a price
     * override ([com.licencereclaim.scan.SavingsRecomputeService]) has no way to tell a
     * recomputed figure from a stale one it is still displaying.
     */
    val pricedAt: Instant?,
    /**
     * Seats this scan judged ACTIVE that a last-login-only tool would have told the admin to
     * reclaim -- see
     * [com.licencereclaim.persistence.ScanResultRepository.lastLoginMisleadingCount] for the
     * exact definition and why `UNKNOWN` seats are excluded.
     *
     * This is the one figure on the dashboard that is not about money. It exists because the
     * product's differentiator (Rule 2: activity, not last-login) is otherwise invisible: two
     * tools showing different savings totals look like two opinions, and the bigger number
     * tends to win. This says what the difference actually costs -- accounts that still work,
     * taken away from people still using them.
     */
    val lastLoginMisleadingCount: Int,
) {
    companion object {
        fun from(
            job: ScanJob,
            summary: SavingsSummary,
            degradedVerdictCount: Int,
            pricedAt: Instant?,
            lastLoginMisleadingCount: Int,
        ) = SavingsDto(
            jobId = job.id,
            status = job.status,
            snapshotDate = job.usageSnapshotDate,
            currency = summary.currency,
            realisableNow = summary.realisableNow?.toDto(),
            realisableAtRenewal = summary.realisableAtRenewal?.toDto(),
            renewalDate = summary.renewalDate,
            planType = summary.planType,
            dormantSeatCount = summary.dormantSeatCount,
            unpricedDormantSeatCount = summary.unpricedDormantSeatCount,
            suspendedDormantSeatCount = summary.suspendedDormantSeatCount,
            unknownSeatCount = summary.unknownSeatCount,
            activeSeatCount = summary.activeSeatCount,
            byProvenance = summary.byProvenance.mapValues { it.value.toDto() },
            degradedVerdictCount = degradedVerdictCount,
            pricedAt = pricedAt,
            lastLoginMisleadingCount = lastLoginMisleadingCount,
        )

        /**
         * QUEUED / ROSTER_READY: dormancy has not run yet, so no verdicts and no savings lines
         * exist for this job. [realisableNow]/[realisableAtRenewal] are `null` here -- never a
         * computed [com.licencereclaim.money.Money.zero] -- because a null cannot be
         * misrendered as "EUR 0.00 saved"; a real zero-dormant-seats COMPLETE job is the only
         * state allowed to say that. [pricedAt] is `null` for the same reason -- no
         * `savings_line` row exists yet to have a `priced_at`.
         */
        fun notYetComputed(job: ScanJob, tenant: Tenant, degradedVerdictCount: Int) = SavingsDto(
            jobId = job.id,
            status = job.status,
            snapshotDate = job.usageSnapshotDate,
            currency = tenant.currency,
            realisableNow = null,
            realisableAtRenewal = null,
            renewalDate = tenant.renewalDate,
            planType = tenant.planType,
            dormantSeatCount = 0,
            unpricedDormantSeatCount = 0,
            suspendedDormantSeatCount = 0,
            unknownSeatCount = 0,
            activeSeatCount = 0,
            byProvenance = emptyMap(),
            degradedVerdictCount = degradedVerdictCount,
            pricedAt = null,
            // Zero, not a claim: dormancy has not run, so no verdict exists to disagree with
            // last-login about. The dashboard renders the line only when this is non-zero.
            lastLoginMisleadingCount = 0,
        )
    }
}

/** Body for the 409 a `FAILED` job's savings request gets instead of a [SavingsDto] -- see
 *  [com.licencereclaim.api.ScanFailedException]. */
data class ScanFailedDto(val jobId: UUID, val status: ScanStatus, val errorCode: String?)
