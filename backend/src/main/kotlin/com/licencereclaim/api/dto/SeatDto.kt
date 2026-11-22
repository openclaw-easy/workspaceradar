package com.licencereclaim.api.dto

import com.licencereclaim.adminlog.LeaverKind
import com.licencereclaim.adminlog.LeaverStep
import com.licencereclaim.adminlog.LeaverSummary
import com.licencereclaim.adminlog.LeaverView
import com.licencereclaim.adminlog.StepStatus
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.insight.SeatExplainer
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRow
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * One row of `GET /api/v1/scans/{id}/seats`. [monthlyLicenceCost] is this seat's own resolved
 * licence cost -- present only when its licences resolved to a single, priced total (see
 * [com.licencereclaim.persistence.ScanResultRepository.seatRows]'s KDoc for the
 * mixed-provenance case); `null` for an ACTIVE/UNKNOWN seat, which has no `savings_line` row at
 * all.
 *
 * Deliberately **not** named or framed as a saving: it is a real, useful number on its own, but
 * whether it can actually be released this month depends on [SeatPageDto.planType], which lives
 * on the envelope, not this row -- calling it a saving here is exactly the unqualified promise
 * CLAUDE.md risk 1 warns against ("the UI must never promise savings that the customer's plan
 * cannot realise this month").
 */
data class SeatDto(
    val seatId: UUID,
    val primaryEmail: String,
    val orgUnitPath: String,
    val state: DormancyState,
    val confidence: Confidence,
    val suspended: Boolean,
    val daysInactive: Int?,
    val lastActivityAt: Instant?,
    val skuIds: List<String>,
    val monthlyLicenceCost: MoneyDto?,
    val provenance: PriceProvenance?,
    /** Item 10 of the batch-2 fix wave: how many of [skuIds] did NOT resolve to a price and
     *  so are excluded from [monthlyLicenceCost] -- see [SeatRow.unpricedSkuCount]'s own KDoc.
     *  A partly-priced seat must carry this signal itself; Batch 3 decides how to render it. */
    val unpricedSkuCount: Int,
    /** True for a seat the dashboard's last-login divergence count includes -- in use, with an
     *  activity signal to show for it, but outside the window by last sign-in alone. Lets the
     *  seat list mark exactly the seats that sentence is about, so an admin can check the
     *  claim one seat at a time instead of taking the number on trust (Rule 9). */
    val lastLoginMisleading: Boolean,
    /** The plain-language "why" behind [state] (AI insights spec §2.1) -- a template, never
     *  model-generated, so it carries no provenance tag of its own. */
    val why: String,
    /** A projection (AI insights spec §2.2), never a verdict; never part of a savings figure. */
    val atRisk: AtRiskDto?,
    /** [SeatRow.neverUsed] -- AI insights spec §2.3. */
    val neverUsed: Boolean,
    /** [SeatRow.neverSignedIn]. */
    val neverSignedIn: Boolean = false,
)

/** A projection (AI insights spec §2.2), never a verdict; never part of a savings figure. */
data class AtRiskDto(val projectedDormantOn: LocalDate, val beforeRenewal: Boolean)

fun SeatRow.toDto(currency: Currency, atRisk: AtRiskDto?) = SeatDto(
    seatId = seatId,
    primaryEmail = primaryEmail,
    orgUnitPath = orgUnitPath,
    state = state,
    confidence = confidence,
    suspended = suspended,
    daysInactive = daysInactive,
    lastActivityAt = lastActivityAt,
    skuIds = skuIds,
    monthlyLicenceCost = monthlyAmountMinor?.let { MoneyDto(it, currency) },
    provenance = provenance,
    unpricedSkuCount = unpricedSkuCount,
    lastLoginMisleading = lastLoginMisleading,
    why = SeatExplainer.explain(this),
    atRisk = atRisk,
    neverUsed = neverUsed,
    neverSignedIn = neverSignedIn,
)

/**
 * Paginated response envelope. Carries the same job-level qualifiers
 * [SavingsDto] does -- [status], [snapshotDate] and [degradedVerdictCount] -- so a client
 * cannot sum [SeatDto.monthlyLicenceCost] down a [com.licencereclaim.persistence.ScanStatus.PARTIAL]
 * page and render it as confidently as a
 * [com.licencereclaim.persistence.ScanStatus.COMPLETE] one (this endpoint had exactly that gap
 * before it carried these fields -- only a per-row `confidence` existed, with no job-level
 * signal a client summing the column would ever see).
 *
 * [planType] and [renewalDate] carry the same read-time plan context [SavingsDto] does (see its
 * KDoc), so a client can qualify [SeatDto.monthlyLicenceCost] the same way it qualifies
 * [SavingsDto.realisableNow]/[SavingsDto.realisableAtRenewal] -- an
 * [com.licencereclaim.savings.PlanType.ANNUAL_COMMITMENT] tenant's seat list must not be
 * rendered as a table of money the admin can release this month.
 *
 * [page] is 0-based; [totalCount] is the filtered count across every page, not just this one --
 * a client needs it to render "page X of Y" without a second round trip.
 */
data class SeatPageDto(
    val jobId: UUID,
    val status: ScanStatus,
    val snapshotDate: LocalDate?,
    val degradedVerdictCount: Int,
    val planType: PlanType,
    val renewalDate: LocalDate?,
    val page: Int,
    val size: Int,
    val totalCount: Int,
    val seats: List<SeatDto>,
    /** Archived users this scan did not judge (audit B6), so the screen can say they were left out. */
    val archivedSkippedCount: Int,
    /** Google's own product name for each SKU id on this page ("Google Workspace Business Standard"). */
    val skuNames: Map<String, String> = emptyMap(),
    /** Spec 2026-11-19 §3: the add-on licences of the seats on this page, by seat id. */
    val addOns: Map<UUID, List<AddOnChipDto>> = emptyMap(),
    /** False when this scan could not read add-ons at all: "could not check", never none. Null for a scan from before the read. */
    val addOnsRead: Boolean? = null,
    /** Products this scan could not read (refused or failed), by name. Products Google answered 400 or 404 for are not named (spec §3). */
    val addOnsUnread: List<String> = emptyList(),
    val archivedAccounts: List<InventoryAccountDto> = emptyList(),
    val vaultFormerEmployees: List<InventoryAccountDto> = emptyList(),
    /** Spec 2026-11-19 (admin log) §3.1 as corrected by ruling 219: every leaver on this scan, with its checklist, on every page. */
    val leavers: List<LeaverDto> = emptyList(),
    /** Ruling 260: true when the checklist could not be built right now; [leavers] is then empty and must not read as "no leavers". */
    val leaversUnavailable: Boolean = false,
    /**
     * Mobile devices spec §1, ruling 1018: phones and tablets per seat on this page, only seats with one or more, only when the
     * device read is on for the tenant and this scan read them (READ or PARTIAL). Absent is never "none".
     */
    @get:com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
    val devices: Map<UUID, Int> = emptyMap(),
    /**
     * The device read's state on this scan (`READ`, `PARTIAL`, ...); null with the read off or not run. Both device keys are left out
     * of the JSON when empty or null, so the page is byte-identical with the flag off (review M-5).
     */
    @get:com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    val devicesRead: String? = null,
)

/** Spec 2026-11-19 (admin log) §3, ruling 221: how many of the four log steps the admin log shows. */
data class LeaverSummaryDto(val seen: Int, val total: Int, val unknown: Int, val logRead: Boolean)
data class LeaverLinkDto(val label: String, val url: String)
data class LeaverStepDto(val step: LeaverStep, val title: String, val status: StepStatus, val lines: List<String>, val links: List<LeaverLinkDto>)
data class LeaverDto(
    val seatId: UUID, val email: String, val kind: LeaverKind, val summary: LeaverSummaryDto, val steps: List<LeaverStepDto>,
    /** Data transfer spec §7.2: absent (not null in the JSON) while the feature is off for the tenant, so the page is as before. */
    @get:com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    val dataTransfer: LeaverTransferDto? = null,
)

fun LeaverSummary.toDto() = LeaverSummaryDto(seen, total, unknown, logRead)
fun LeaverView.toDto() = LeaverDto(
    entry.seatId, email, entry.kind, entry.summary.toDto(),
    entry.steps.map { s -> LeaverStepDto(s.step, s.title, s.status, s.lines, s.links.map { LeaverLinkDto(it.label, it.url) }) },
)

/**
 * Spec 2026-11-19 §3: one add-on licence a seat holds, with the price it is costed at and what it is to the agent
 * ([com.licencereclaim.google.AddOnProducts.treatment]): an INVENTORY licence is never asked to be priced (final review I4).
 */
data class AddOnChipDto(
    val productId: String,
    val skuId: String,
    val skuName: String,
    val monthlyCost: MoneyDto?,
    val provenance: PriceProvenance,
    val treatment: com.licencereclaim.google.AddOnTreatment,
)

/** An archived account with its Archived User SKU, or a seat on Vault Former Employee: inventory, no finding. */
data class InventoryAccountDto(val seatId: UUID, val email: String, val skuName: String)

/**
 * One activity signal read from one fetched report, as `GET /api/v1/seats/{id}/signals` (Task
 * 19) serves it. [lastActiveAt] null means the report covered this seat and showed no
 * interaction -- see [com.licencereclaim.dormancy.ActivitySignal]'s own KDoc, the same meaning
 * carried through unchanged from write to wire. This type only ever appears inside a
 * [SampledDateDto] whose [SampledDateDto.fetched] is `true` -- see that type's KDoc for why a
 * signal-shaped placeholder is deliberately never fabricated for an unfetched date.
 */
data class SignalDto(
    val signalKey: String,
    val lastActiveAt: Instant?,
)

/**
 * One date `GET /api/v1/seats/{id}/signals` (Task 19) sampled for this seat. Every entry in
 * [SeatSignalsDto.sampledDates] is, by construction, a date the scan intended to sample --
 * that is what put it in the list -- so there is no separate "sampled" flag here to carry a
 * distinction that never varies.
 *
 * [fetched] and [signals] are deliberately two different SHAPES for the two cases the
 * product's governing rule exists to keep apart -- "absence of data is not absence of
 * activity" ([com.licencereclaim.dormancy.DormancyEngine]'s own KDoc):
 *
 *  - **Never fetched** (a persistent 429/5xx dropped after retries -- see
 *    [com.licencereclaim.scan.ReclamationCalculator.calculate]): `fetched = false`,
 *    [signals] is EMPTY. There is nothing to report, and nothing is fabricated to fill the gap.
 *  - **Fetched, no interaction shown**: `fetched = true`, [signals] is NON-EMPTY, with every
 *    entry's [SignalDto.lastActiveAt] `null`.
 *
 * [partial] (live scan, 2026-10-13) marks a fetched date Google flagged as only partly landed:
 * the activity in [signals] happened, but a missing one may just not have landed, so it is
 * never read as no activity. Always false when [fetched] is false.
 *
 * An earlier version of this type carried one flat list of signal rows with a `fetched`
 * boolean on each row, using a sentinel `signalKey` ("not_fetched") to stand in for a row with
 * nothing real to report. That was rejected on review: a sentinel string is the weakest way to
 * carry this distinction -- it cannot be typed against, it invites a `signalKey ===
 * "not_fetched"` check in a consumer instead of a `fetched` check, and the rule protecting it
 * lived in a comment rather than in the shape. Structuring the two cases as different shapes
 * (empty list vs. populated list) means a consumer cannot conflate them by reading the wrong
 * field -- there is no field to misread.
 */
data class SampledDateDto(
    val reportDate: LocalDate,
    val fetched: Boolean,
    val signals: List<SignalDto>,
    val partial: Boolean = false,
)

/**
 * `GET /api/v1/seats/{id}/signals` (Task 19) -- the full per-seat evidence trail behind one
 * verdict: every date the scan sampled, whether it was actually fetched, and what (if
 * anything) each fetched date showed for this seat. The verdict summary fields
 * ([state]/[confidence]/[daysInactive]/[lastActivityAt]/[determiningSignal]) mirror
 * [com.licencereclaim.dormancy.DormancyVerdict] so a client never has to reconcile this
 * response against a separately-fetched seat row to know what the verdict actually was.
 *
 * [sampledDates] is ordered oldest to newest, so a drawer can render it as a timeline with no
 * re-sorting -- the reverse of
 * [com.licencereclaim.scan.ReclamationCalculator.sampleDates]'s own newest-first order, which
 * exists for that function's own purpose (walking backward from the snapshot).
 */
data class SeatSignalsDto(
    val seatId: UUID,
    val jobId: UUID,
    val primaryEmail: String,
    val state: DormancyState,
    val confidence: Confidence,
    val daysInactive: Int?,
    val lastActivityAt: Instant?,
    val determiningSignal: String?,
    val sampledDates: List<SampledDateDto>,
    /** The plain-language "why" behind [state], built with the per-app detail line -- see
     *  [SeatExplainer]'s own KDoc. */
    val why: String,
    /** Spec 2026-11-19 §1: false when this scan could not read mail-app use (refused, or a scan from before it was read). */
    val mailAppSignalsRead: Boolean = false,
)
