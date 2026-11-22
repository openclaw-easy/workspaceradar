package com.licencereclaim.api.dto

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.agent.AdminState
import com.licencereclaim.agent.CreatedVia
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.HoldReason
import com.licencereclaim.agent.LatestReason
import com.licencereclaim.agent.PreferenceKind
import com.licencereclaim.agent.ProposalDecision
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.ProposalState
import com.licencereclaim.agent.Realisable
import com.licencereclaim.agent.RoutineKind
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.insight.WrittenBy
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/*
 * The agent API (everything under `/api/v1/agent`, agent spec §5). Money is `monthlyMinor` + `currency`, as on
 * the finding and proposal rows; the frontend formats it. Every figure here is read from a stored
 * row (a finding, a proposal, the scan's savings summary); nothing is computed for display only.
 */

/** Home: what the agent would say about the scan it speaks from, plus what is waiting on the admin. */
data class HomeDto(
    val enabled: Boolean,
    val actionsEnabled: Boolean,
    val agentName: String,
    val namesInEmail: Boolean,
    /** The tenant's IANA zone (`Europe/Berlin`): routine times on Home are shown in it. */
    val timeZone: String,
    /** The finished scan Home speaks from; null before the first one. */
    val jobId: UUID?,
    val scanStatus: ScanStatus?,
    val scanOn: LocalDate?,
    val scanAgeDays: Long?,
    /** Older than the weekly briefing will speak from: Home suggests a rescan. */
    val stale: Boolean,
    /** Null when there is no finished scan, or it has no savings figure to speak from. */
    val lead: LeadDto?,
    val number: NumberDto?,
    /** How much of the domain the scan could not judge, in the email's words; null when it judged every seat. */
    val coverageNote: String? = null,
    /** The top [com.licencereclaim.agent.BriefingFactsBuilder.MAX_PROPOSALS], as the email lists them; `/proposals` pages the rest. */
    val proposals: List<ProposalDto>,
    /** Every open proposal, not only the ones in [proposals]. */
    val proposalCount: Int,
    /** The open Workspace releases in the tenant's currency, the ones [releaseMonthlyMinor] adds up; add-on releases are counted apart (ruling 197). */
    val releaseCount: Int,
    /** Every open release, add-ons included, in any currency or unpriced: what "Approve all releases" would list, so the button shows for it. */
    val openReleaseCount: Int,
    /** The sum of the open Workspace releases' figures; null when none carries one. */
    val releaseMonthlyMinor: Long?,
    /** True when any line in [releaseMonthlyMinor] is a list-price estimate rather than a price the admin declared. */
    val releaseEstimated: Boolean,
    val currency: Currency,
    val changes: List<ChangeLineDto>,
    val watch: List<WatchLineDto>,
    /** Unresolved findings the admin has not snoozed or ignored, by kind. */
    val findingCounts: Map<FindingKind, Int>,
    val routines: List<RoutineDto>,
    val sampleSentAt: Instant?,
    /** Actions finished in the last 7 days, newest first, at most 5, without the Google calls. */
    val recentActions: List<ActionDto>,
    /** The credential holds the Directory write scope: a suspension can run without sending the admin to Google. */
    val canSuspend: Boolean,
    /**
     * Ruling 197: the open add-on releases in the tenant's currency and their sum, apart from [releaseMonthlyMinor]: an add-on
     * is billed on a plan of its own, so the Workspace plan's qualifier never covers it.
     */
    val addOnReleaseCount: Int = 0,
    val addOnReleaseMonthlyMinor: Long? = null,
    val addOnReleaseEstimated: Boolean = false,
    /** Spec §2.4: the ADMIN_LOG lead from the same facts as the email; null when there is no such part. */
    val adminLogLine: String? = null,
    /** Ruling 490: the FLAGGED lead from the same facts as the email (counts, no names); null when there is no such part. */
    val flaggedLine: String? = null,
    /** Drive sharing spec §6.4: the DRIVE_SHARING lead (counts only), or null. */
    val driveLine: String? = null,
    /** Alert center spec §5.3: the ALERT_CENTER lead (counts only); absent when none, so the flag off adds no key (review M-5). */
    @get:com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    val alertsLine: String? = null,
    /** Admin-log poll spec (2026-11-21) §4.2: what the daily read found since the scan (counts only); absent (not null) when none. */
    @get:com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    val dailyCheckLine: String? = null,
    /** The Security section [dailyCheckLine] links to: `admin-changes` or `flagged-by-google`; absent with no line. */
    @get:com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    val dailyCheckAnchor: String? = null,
    /** Spec 2026-11-20 §3: Ask Radar's chips, their words from `AskText`; none before the first finished scan. */
    val ask: List<AskQuestionDto> = emptyList(),
)

data class LeadDto(val headline: String, val text: String, val writtenBy: WrittenBy)

/** The dashboard's idle figure, as the briefing states it. */
data class NumberDto(
    val count: Int,
    val monthlyMinor: Long?,
    val currency: Currency,
    val unpricedCount: Int,
    val estimated: Boolean,
    val ignoredCount: Int,
    val realisableNowMinor: Long?,
    val realisableAtRenewalMinor: Long?,
    val planType: PlanType,
    val renewalDate: LocalDate?,
    val thresholdDays: Int,
)

data class ProposalDto(
    val id: UUID,
    val kind: ProposalKind,
    val subjectType: SubjectType,
    val seatId: UUID?,
    /** Always present in the app for a seat; `namesInEmail` governs email only. */
    val primaryEmail: String?,
    val skuId: String?,
    val skuName: String?,
    val monthlyMinor: Long?,
    val currency: Currency?,
    val provenance: PriceProvenance?,
    val realisable: Realisable,
    val explanation: String,
    val reviewUrl: String?,
    val state: ProposalState,
    val createdVia: CreatedVia,
    val createdAt: Instant,
    val expiresAt: Instant,
    val daysInactive: Int?,
    val findingIds: List<UUID>,
    val snoozedUntil: LocalDate?,
    val decidedAt: Instant?,
    /** Who answered: the signed-in admin's address, as recorded; null while open or when no one did (expired). */
    val decidedBy: String?,
    val declineReason: String?,
    /** Why an APPROVED proposal has not run; null otherwise. */
    val holdReason: HoldReason?,
    /** The newest action on this proposal, once it has been tried. */
    val latestAction: ActionSummaryDto?,
    /** For an undo: the action it reverses. */
    val undoOfActionId: UUID?,
    /** An APPROVED proposal that is only waiting (held, or queued and not yet claimed): DECLINE takes it back. No call is under way, and none may have left. */
    val withdrawable: Boolean = false,
    /** A release of an add-on, billed on a plan the app does not know: its figure never takes the Workspace plan's timing (rulings 194, 197). */
    val addOn: Boolean = false,
    /** Spec §3.1: for a release of a suspended seat or a departed-account review, how many offboarding steps the admin log shows. */
    val leaver: LeaverSummaryDto? = null,
    /** For a REVIEW: the kind of finding it is about (its key, else its first finding), so the card can word its link; null otherwise. */
    val reviewOf: FindingKind? = null,
    /** Scheduled actions spec §8: the date an approval runs on, as approved; null for an immediate approval or an open proposal. */
    val schedule: ScheduleDto? = null,
    /** Spec §2: for a release of a suspended seat, the day the admin log shows it suspended (the latest `SUSPEND_USER`); null when not known. */
    val suspendedOn: LocalDate? = null,
    /**
     * Ruling 659: on a waiting scheduled release whose plan changed since it was scheduled, its figure under the plan declared now
     * (the dialog that confirms the date says what waiting costs on it); null otherwise. The row's own figure stays the approved one.
     */
    val currentFigure: CurrentFigureDto? = null,
    /**
     * Data transfer spec §7.4, ruling 1071: on a release of a seat whose file transfer is not over, true, so the approval says to
     * wait for it. Absent otherwise, and always while the feature is off.
     */
    @get:com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    val transferUnfinished: Boolean? = null,
    /** Ruling 1100: on a release of a seat whose newest transfer closed with no word from Google, true; absent otherwise and while off. */
    @get:com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    val transferUnresolved: Boolean? = null,
)

/** A release's figure under the plan declared now (ruling 659): the monthly amount, its currency and provenance, and when it lands. */
data class CurrentFigureDto(val monthlyMinor: Long?, val currency: Currency?, val provenance: PriceProvenance?, val realisable: Realisable)

/**
 * Scheduled actions spec §8: an approval's date and the zone it was scheduled in (an IANA id), when it is due (06:00 local), the
 * last moment it may still run, and when the date was set. Fixed once stored: a later time-zone change in Settings does not move it.
 */
data class ScheduleDto(val scheduledFor: LocalDate, val zone: String, val dueAt: Instant, val runBy: Instant, val scheduledAt: Instant)

/**
 * `GET /schedule-options` (spec §1.3, §2, §8): the dates the Approve dialog may offer, both ends included, in the tenant's zone
 * now. [beforeRenewal] is the renewal date − 7 when the plan and the window allow it; the dialog offers it only for a proposal
 * realisable at renewal (ruling 633).
 */
data class ScheduleOptionsDto(
    val today: LocalDate,
    val earliest: LocalDate,
    val latest: LocalDate,
    val latestReason: LatestReason,
    val beforeRenewal: LocalDate?,
    val zone: String,
    val dueTime: String,
)

/** One line of "what changed". [kind] is one of [KINDS]; [estimated]: the figure rests on at least one list-price estimate. */
data class ChangeLineDto(val kind: String, val count: Int, val monthlyMinor: Long?, val currency: Currency?, val estimated: Boolean) {
    companion object {
        val KINDS = listOf(
            "BECAME_DORMANT", "RETURNED_TO_ACTIVITY", "NOW_COUNTED_ACTIVE", "RELEASED", "NEW_USERS", "USERS_GONE", "NEW_ADMIN_ROLES", "NEW_OUTSIDE_FORWARDING",
        )
    }
}

/** [estimated]: the figure rests on at least one list-price estimate. */
data class WatchLineDto(val kind: FindingKind, val count: Int, val monthlyMinor: Long?, val currency: Currency?, val estimated: Boolean, val daysToRenewal: Long?, val neverSignedIn: Int? = null)

data class FindingDto(
    val id: UUID,
    val kind: FindingKind,
    val subjectType: SubjectType,
    val seatId: UUID?,
    val primaryEmail: String?,
    val skuId: String?,
    val monthlyMinor: Long?,
    val currency: Currency?,
    val provenance: PriceProvenance?,
    val confidence: Confidence,
    val details: Map<String, Any?>,
    val firstSeenAt: Instant,
    val lastSeenAt: Instant,
    val firstScanJobId: UUID,
    val lastScanJobId: UUID,
    val resolvedAt: Instant?,
    val adminState: AdminState,
    val snoozedUntil: LocalDate?,
    val ignoreReason: String?,
)

data class RoutineDto(
    val kind: RoutineKind,
    val enabled: Boolean,
    val recipient: String?,
    val lastRunAt: Instant?,
    val available: Boolean,
    /** `NO_RENEWAL_DATE`, `RENEWAL_DATE_PASSED` or `PAID_FEATURE`; null when [available]. */
    val unavailableReason: String?,
    val nextRunAt: Instant?,
    /** On with a period due now: the first email goes within the next sweep (15 minutes). */
    val firstSendSoon: Boolean,
    /** `APP` (switched on in Settings) or `UPGRADE` (came on with the first paid subscription). */
    val enabledVia: String,
    val enabledAt: Instant?,
)

/** An email the agent queued. [renderedText] only from `GET /activity/{id}`. */
data class MessageDto(
    val id: UUID,
    val routineKind: RoutineKind,
    val recipient: String,
    val subject: String,
    val scanJobId: UUID?,
    val createdAt: Instant,
    val sentAt: Instant?,
    val lastError: String?,
    val sample: Boolean,
    val writtenBy: WrittenBy,
    val proposalIds: List<UUID>,
    val renderedText: String?,
)

data class PreferenceDto(
    val id: UUID,
    val kind: PreferenceKind,
    val value: String,
    /** What [value] stands for: a seat's address for `IGNORE_SEAT`; the value itself otherwise. */
    val label: String,
    val reason: String?,
    val createdAt: Instant,
    val createdBy: String?,
)

data class AgentSettingsDto(val timeZone: String, val namesInEmail: Boolean, val agentName: String, val actionsEnabled: Boolean, val canSuspend: Boolean, val suspensionsEnabled: Boolean)

// ---- request bodies ----

data class CreateProposalRequestDto(val seatId: UUID, val kind: ProposalKind, val skuId: String? = null)

data class DecisionRequestDto(
    val decision: ProposalDecision,
    val reason: String? = null,
    val snoozeDays: Int? = null,
    /** With DECLINE: for a release or suspension, never propose on this seat again (an `IGNORE_SEAT` preference); for a review, its findings are ignored. */
    val never: Boolean? = null,
    /**
     * With APPROVE only (scheduled actions spec §8): the date to run it on, an ISO date string; absent or JSON null runs it now.
     * Anything else that is not a date is a 400 (ruling 653): read as JSON, since Jackson reads "" as a null [LocalDate].
     * Ignored with any other decision.
     */
    val scheduledFor: JsonNode? = null,
)

data class FindingStateRequestDto(val state: AdminState, val until: LocalDate? = null, val reason: String? = null)

data class RoutineUpdateRequestDto(val enabled: Boolean)

/** [value]: for `IGNORE_SEAT`, the seat's id or its primary address; a finding kind's name; an org unit path. */
data class PreferenceRequestDto(val kind: PreferenceKind, val value: String, val reason: String? = null)

data class AgentSettingsUpdateDto(val timeZone: String? = null, val namesInEmail: Boolean? = null)
