package com.licencereclaim.api

import com.licencereclaim.adminlog.LeaverChecklistService
import com.licencereclaim.api.dto.AddOnChipDto
import com.licencereclaim.api.dto.AtRiskDto
import com.licencereclaim.api.dto.InventoryAccountDto
import com.licencereclaim.api.dto.JobEvidenceDto
import com.licencereclaim.api.dto.LeaverDto
import com.licencereclaim.api.dto.MoneyDto
import com.licencereclaim.api.dto.SampledDateDto
import com.licencereclaim.api.dto.SeatPageDto
import com.licencereclaim.api.dto.SeatSignalsDto
import com.licencereclaim.api.dto.SignalDto
import com.licencereclaim.api.dto.toDto
import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.insight.AtRiskProjector
import com.licencereclaim.insight.SeatExplainer
import com.licencereclaim.insight.SeatExplanationInput
import com.licencereclaim.persistence.AddOnLicenceRecord
import com.licencereclaim.persistence.AddOnRepository
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.ReclamationCalculator
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * `GET /api/v1/scans/{id}/seats` and `GET /api/v1/seats/{id}/evidence` (spec section 10).
 * Export (`seats.csv`) and settings belong to Task 18 -- neither is built here.
 */
@RestController
class SeatController(
    private val jobs: ScanJobRepository,
    private val tenants: TenantRepository,
    private val results: ScanResultRepository,
    private val seats: SeatRepository,
    private val evidence: EvidenceRepository,
    private val calendar: BusinessCalendar,
    private val addOns: AddOnRepository,
    private val leaverChecklists: LeaverChecklistService,
    /** Mobile devices spec §1 (ruling 1018): People's count; null (a test), none. */
    private val gates: com.licencereclaim.config.FeatureGates? = null,
    private val mobileDevices: com.licencereclaim.persistence.MobileDeviceRepository? = null,
    /** Data transfer spec §7.2: each suspended leaver's transfer. Absent (a test about something else): none is shown. */
    private val dataTransfers: com.licencereclaim.agent.DataTransferService? = null,
) {

    /**
     * [page] is 0-based; [size] is capped at [MAX_PAGE_SIZE] so an unbounded query string can
     * never turn one request into an unbounded result set.
     * [com.licencereclaim.persistence.ScanResultRepository.seatRows] orders deterministically
     * by `primary_email, seat_id`, which is what makes paging through this endpoint stable.
     *
     * A [ScanStatus.FAILED] job throws [ScanFailedException] (409), the same treatment the
     * savings endpoint gets, for the same reason: Task 15 deletes a failed job's result rows,
     * so a bare `200 {totalCount: 0, seats: []}` would be indistinguishable from "this domain
     * genuinely has no seats".
     */
    @GetMapping("/api/v1/scans/{id}/seats")
    fun seatsForScan(
        @PathVariable id: UUID,
        @RequestParam(required = false) state: DormancyState?,
        @RequestParam(defaultValue = "false") lastLoginMisleading: Boolean,
        @RequestParam(defaultValue = "false") atRisk: Boolean,
        @RequestParam(defaultValue = "false") neverUsed: Boolean,
        @RequestParam(defaultValue = "false") neverSignedIn: Boolean,
        // The brief's links (Rule 9: each opens exactly the seats its action counts):
        // `suspended` splits a state into suspended/enabled accounts; `beforeRenewal` narrows
        // at-risk seats to those projected dormant by the tenant's renewal date.
        @RequestParam(required = false) suspended: Boolean?,
        // `licensed` narrows to seats holding a licence in this scan (or none): the brief's
        // "suspended, still licensed" action counts only suspended seats with one to release.
        @RequestParam(required = false) licensed: Boolean?,
        @RequestParam(defaultValue = "false") beforeRenewal: Boolean,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
        http: HttpServletRequest,
    ): ResponseEntity<SeatPageDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        if (job.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)

        val pageNumber = normalizedPage(page)
        val pageSize = normalizedSize(size)
        // As AtRiskProjector: no seat is "before renewal" without a renewal date that is still ahead.
        val today = calendar.today()
        val atRiskBy = tenant.renewalDate?.takeIf { beforeRenewal && !it.isBefore(today) }
        val matchesNothing = beforeRenewal && atRiskBy == null
        val total = if (matchesNothing) 0 else results.seatRowCount(
            tenantId, job.id, state,
            lastLoginMisleadingOnly = lastLoginMisleading, atRiskOnly = atRisk, neverUsedOnly = neverUsed, neverSignedInOnly = neverSignedIn,
            suspended = suspended, atRiskBy = atRiskBy, licensed = licensed,
        )
        val rows = if (matchesNothing) emptyList() else results.seatRows(
            tenantId, job.id, state,
            limit = pageSize, offset = pageNumber * pageSize,
            lastLoginMisleadingOnly = lastLoginMisleading, atRiskOnly = atRisk, neverUsedOnly = neverUsed, neverSignedInOnly = neverSignedIn,
            suspended = suspended, atRiskBy = atRiskBy, licensed = licensed,
        )
        val degradedCount = results.verdicts(tenantId, job.id).count { it.confidence == Confidence.DEGRADED }

        val addOnScan = addOns.scan(tenantId, job.id)
        val addOnLines = if (addOnScan?.fetched == true) addOns.licences(tenantId, job.id) else emptyList()
        val pageSeats = rows.map { it.seatId }.toSet()
        val archivedIds = if (addOnLines.isEmpty()) emptySet() else seats.archivedIds(tenantId)
        val archivedLines = addOnLines.filter { AddOnProducts.isArchivedInventory(it, archivedIds) }
        val vaultLines = addOnLines.filter(AddOnProducts::isVaultFormerEmployee)
        val emails = if (archivedLines.isEmpty() && vaultLines.isEmpty()) emptyMap() else seats.emails(tenantId)
        // A seat once, however many lines it holds (Home counts a seat once); a row with no known email is skipped, never rendered blank.
        fun inventoryOf(lines: List<AddOnLicenceRecord>) = lines.distinctBy { it.seatId }
            .mapNotNull { l -> emails[l.seatId]?.takeIf { it.isNotBlank() }?.let { InventoryAccountDto(l.seatId, it, l.skuName) } }.sortedBy { it.email }

        val leaversOutcome = leaversOf(tenant, job)
        val (deviceCounts, devicesRead) = devicesOf(tenant, job, pageSeats)
        return ResponseEntity.ok(
            SeatPageDto(
                jobId = job.id,
                status = job.status,
                snapshotDate = job.usageSnapshotDate,
                degradedVerdictCount = degradedCount,
                planType = tenant.planType,
                renewalDate = tenant.renewalDate,
                page = pageNumber,
                size = pageSize,
                totalCount = total,
                seats = rows.map { row ->
                    val projection = AtRiskProjector.project(
                        row.state, row.confidence, row.lastActivityAt, job.thresholdDays,
                        job.usageSnapshotDate, tenant.renewalDate, today,
                    )
                    row.toDto(tenant.currency, projection?.let { AtRiskDto(it.projectedDormantOn, it.beforeRenewal) })
                },
                archivedSkippedCount = job.archivedSkippedCount ?: 0,
                skuNames = results.skuNames(tenantId, job.id).filterKeys { id -> rows.any { id in it.skuIds } },
                addOns = addOnLines.filter { it.seatId in pageSeats }.groupBy { it.seatId }.mapValues { (_, ls) ->
                    ls.map {
                        AddOnChipDto(
                            it.productId, it.skuId, it.skuName, it.monthlyAmountMinor?.let { m -> MoneyDto(m, it.currency) }, it.provenance,
                            AddOnProducts.treatment(it.productId, it.skuId),
                        )
                    }
                },
                addOnsRead = addOnScan?.fetched,
                addOnsUnread = addOnScan?.unreadProducts.orEmpty().map(AddOnProducts::name).sorted(),
                archivedAccounts = inventoryOf(archivedLines),
                vaultFormerEmployees = inventoryOf(vaultLines),
                // Ruling 219: the leavers ride on every page; only a scan that finished has the findings they come from.
                leavers = leaversOutcome.first,
                leaversUnavailable = leaversOutcome.second,
                devices = deviceCounts,
                devicesRead = devicesRead,
            ),
        )
    }

    /** Ruling 1018: optional to People like the leavers; a failure answers nothing, never a page error and never "none". */
    private fun devicesOf(tenant: com.licencereclaim.persistence.Tenant, job: com.licencereclaim.persistence.ScanJob, pageSeats: Set<UUID>): Pair<Map<UUID, Int>, String?> {
        val repo = mobileDevices ?: return emptyMap<UUID, Int>() to null
        if (gates?.mobileDevices(tenant) != true) return emptyMap<UUID, Int>() to null
        return try {
            val scan = repo.scan(tenant.id, job.id) ?: return emptyMap<UUID, Int>() to null
            (if (scan.shown) repo.countsBySeat(tenant.id, job.id, pageSeats) else emptyMap()) to scan.status.name
        } catch (e: Exception) {
            org.slf4j.LoggerFactory.getLogger(SeatController::class.java)
                .warn("Device counts could not be read for tenant {} scan {}: {}", tenant.id, job.id, e.javaClass.name)
            emptyMap<UUID, Int>() to null
        }
    }

    /**
     * Ruling 260 (overrides 259 on the seat page): the leaver checklist is an optional part of People. A failure building it
     * must not take the page down, so it answers no leavers and `unavailable = true`; the log names the tenant, the scan
     * and the exception class only.
     */
    private fun leaversOf(tenant: com.licencereclaim.persistence.Tenant, job: com.licencereclaim.persistence.ScanJob): Pair<List<LeaverDto>, Boolean> {
        if (job.status != ScanStatus.COMPLETE && job.status != ScanStatus.PARTIAL) return emptyList<LeaverDto>() to false
        return try {
            val views = leaverChecklists.forScan(tenant, job)
            val suspended = views.filter { it.entry.kind == com.licencereclaim.adminlog.LeaverKind.SUSPENDED }.map { it.entry.seatId }
            // Ruling 1050: offered for a suspended leaver only (a deleted user's files can no longer be transferred from here).
            // Ruling 1096 (M-9): the transfer read is optional; its failure leaves the checklist without it, never unavailable.
            val latest = try {
                dataTransfers?.takeIf { it.enabled(tenant) }?.let { it.latestForSeats(tenant, suspended) }
            } catch (e: Exception) {
                org.slf4j.LoggerFactory.getLogger(SeatController::class.java)
                    .warn("Transfers could not be read for tenant {} scan {}: {}", tenant.id, job.id, e.javaClass.name)
                null
            }
            views.map { v ->
                val dto = v.toDto()
                if (latest == null || v.entry.kind != com.licencereclaim.adminlog.LeaverKind.SUSPENDED) dto
                else {
                    val last = latest[v.entry.seatId]
                    dto.copy(dataTransfer = com.licencereclaim.api.dto.LeaverTransferDto(
                        offer = last == null || !dataTransfers!!.blocks(last),
                        latest = last?.toDto(DataTransferController.withdrawable(last)),
                    ))
                }
            } to false
        } catch (e: Exception) {
            org.slf4j.LoggerFactory.getLogger(SeatController::class.java)
                .warn("Leaver checklist could not be built for tenant {} scan {}: {}", tenant.id, job.id, e.javaClass.name)
            emptyList<LeaverDto>() to true
        }
    }

    /**
     * Rule 9: the job's evidence bundle behind this seat's current verdict (see
     * [JobEvidenceDto]'s KDoc for why "behind this seat" cannot mean "filtered to this seat" --
     * `scan_evidence` has no `seat_id` column). Resolves to the most recent job that actually
     * judged this seat -- see
     * [com.licencereclaim.persistence.ScanResultRepository.latestJobIdForSeat]'s KDoc for why
     * that is not simply the tenant's most recent job. Paginated the same way the seat list is,
     * with the same [MAX_PAGE_SIZE] cap.
     */
    @GetMapping("/api/v1/seats/{id}/evidence")
    fun evidenceForSeat(
        @PathVariable id: UUID,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
        // "seat" (default): only the Google responses that name this seat. "job": the whole
        // scan's bundle, which is what this route used to return for every seat -- see
        // [com.licencereclaim.persistence.EvidenceRepository.page]'s KDoc.
        @RequestParam(defaultValue = "seat") scope: String,
        // The scan the caller is looking at (B4). Absent: the latest one to judge this seat.
        @RequestParam(required = false) jobId: UUID?,
        http: HttpServletRequest,
    ): ResponseEntity<JobEvidenceDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val seat = seats.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        val scopedToSeat = when (scope) {
            "seat" -> true
            "job" -> false
            else -> throw BadRequestException("scope must be 'seat' or 'job'")
        }
        val mentioning = if (scopedToSeat) seat else null

        val pageNumber = normalizedPage(page)
        val pageSize = normalizedSize(size)
        if (jobId != null && results.jobIdIfItJudgedSeat(tenantId, id, jobId) == null) {
            return ResponseEntity.notFound().build()
        }
        val resolvedJobId = jobId ?: results.latestJobIdForSeat(tenantId, id)
            ?: return ResponseEntity.ok(
                JobEvidenceDto(
                    seatId = id, jobId = null, page = pageNumber, size = pageSize, totalCount = 0,
                    rows = emptyList(), scopedToSeat = scopedToSeat,
                ),
            )

        val total = evidence.count(tenantId, resolvedJobId, mentioning)
        val rows = evidence.page(
            tenantId, resolvedJobId, limit = pageSize, offset = pageNumber * pageSize, mentioning = mentioning,
        ).map { it.toDto() }
        return ResponseEntity.ok(
            JobEvidenceDto(
                seatId = id, jobId = resolvedJobId, page = pageNumber, size = pageSize, totalCount = total,
                rows = rows, scopedToSeat = scopedToSeat,
            ),
        )
    }

    /**
     * `GET /api/v1/seats/{id}/signals` (Rule 9's evidence drawer, Task 19) -- the full per-seat
     * activity trail behind [com.licencereclaim.api.dto.SeatSignalsDto]'s verdict summary.
     * Batch 2 left `seat_activity` write-only; this is what ends that. Same guard order and
     * job resolution as [evidenceForSeat]: 401 on a stale session, 404 for a seat that does not
     * belong to this tenant, resolved to the most recent job that actually judged this seat
     * ([com.licencereclaim.persistence.ScanResultRepository.latestJobIdForSeat]) -- unlike
     * [evidenceForSeat], a seat with no such job 404s outright rather than serving an empty
     * body, because [com.licencereclaim.api.dto.SeatSignalsDto.jobId] is not nullable: there is
     * no verdict to describe without one.
     *
     * Reads [com.licencereclaim.persistence.ScanJob.sampledDates] and
     * [com.licencereclaim.persistence.ScanJob.fetchedDates] -- the facts
     * [com.licencereclaim.scan.ReclamationCalculator.calculate] actually computed, persisted by
     * [com.licencereclaim.persistence.ScanResultRepository.saveSampleDates] inside the same
     * transaction as the verdicts they describe -- rather than re-deriving or inferring either.
     * Two separate bugs that approach had, both closed by reading the persisted facts instead:
     *
     *  - Re-deriving `sampledDates` from
     *    [com.licencereclaim.scan.ReclamationCalculator.sampleDates] only stays correct for a
     *    historical job as long as that formula's constants never change; a later change would
     *    silently reconstruct a past job's evidence under a different rule than the one that
     *    actually ran it.
     *  - Inferring `fetched` from whether
     *    [com.licencereclaim.persistence.ScanResultRepository.signalsForSeat] returned rows is
     *    wrong for a seat a fetched report simply said nothing about --
     *    [com.licencereclaim.google.ActivitySignalMapper.map] skips a signal entirely when
     *    Google's response omits that parameter key, so such a seat has zero `seat_activity`
     *    rows for a date the scan genuinely fetched. The old inference rendered that as "never
     *    fetched" -- a false statement about what the scan did, and the exact sampled/fetched
     *    conflation this endpoint exists to prevent, returning through a back door.
     *
     * Falls back to the old derive/infer behaviour only for a job scanned before this column
     * existed (`sampledDates`/`fetchedDates` null on [job]) -- the best available approximation
     * when the real facts were never recorded, not the default path for anything scanned after
     * this fix. **Named limit, not left implicit:** for such a pre-fix job, this fallback
     * cannot tell "never checked" apart from "checked, and this report said nothing about this
     * seat" -- both render `fetched = false` from row presence alone, which is exactly
     * inference-2's conflation, unavoidable here because the real fact was never recorded for
     * that job. Any job scanned after this fix does not have this limitation: `fetched` comes
     * from [com.licencereclaim.persistence.ScanJob.fetchedDates] directly, so the two cases are
     * always distinguishable.
     *
     * Every sampled date is rendered as one [com.licencereclaim.api.dto.SampledDateDto]: an
     * EMPTY `signals` list when `fetched = false`, a non-empty one otherwise -- the two cases
     * are different shapes, never collapsed into one flag or one fabricated placeholder value
     * (see that type's KDoc for why an earlier, rejected version of this endpoint got that
     * wrong). `.sorted()` re-orders [com.licencereclaim.persistence.ScanJob.sampledDates] (or
     * the derived fallback) to oldest-first -- see
     * [com.licencereclaim.api.dto.SeatSignalsDto.sampledDates]'s KDoc for why.
     */
    @GetMapping("/api/v1/seats/{id}/signals")
    fun signalsForSeat(
        @PathVariable id: UUID,
        // As on [evidenceForSeat]: the scan the caller is looking at, else the latest (B4).
        @RequestParam(required = false) jobId: UUID?,
        http: HttpServletRequest,
    ): ResponseEntity<SeatSignalsDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val seat = seats.find(tenantId, id) ?: return ResponseEntity.notFound().build()

        val resolvedJobId =
            (if (jobId != null) results.jobIdIfItJudgedSeat(tenantId, id, jobId) else results.latestJobIdForSeat(tenantId, id))
                ?: return ResponseEntity.notFound().build()
        val job = jobs.find(tenantId, resolvedJobId) ?: return ResponseEntity.notFound().build()
        val snapshotDate = job.usageSnapshotDate ?: return ResponseEntity.notFound().build()
        val verdict = results.verdicts(tenantId, resolvedJobId).firstOrNull { it.seatId == id }
            ?: return ResponseEntity.notFound().build()

        val rows = results.signalsForSeat(tenantId, id, resolvedJobId)
        val rowsByDate = rows.groupBy { it.reportDate }
        val sampledDatesOldestFirst =
            (job.sampledDates ?: ReclamationCalculator.sampleDates(snapshotDate, job.thresholdDays)).sorted()
        val fetchedDatesSet = job.fetchedDates?.toSet() ?: rowsByDate.keys
        // Null before V22, when a partial date was dropped rather than kept: none was partial.
        val partialDatesSet = job.partialDates?.toSet().orEmpty()
        val sampledDates = sampledDatesOldestFirst.map { date ->
            SampledDateDto(
                reportDate = date,
                fetched = date in fetchedDatesSet,
                signals = rowsByDate[date].orEmpty().map { SignalDto(it.signalKey, it.lastActiveAt) },
                partial = date in fetchedDatesSet && date in partialDatesSet,
            )
        }

        // Mail arriving is not the person using Gmail (2026-10-10 audit): in the trail, not in "Last used".
        val latestByApp = rows.filter { it.signalKey !in ActivitySignalMapper.PASSIVE_SIGNAL_KEYS }
            .groupBy { SeatExplainer.appOf(it.signalKey) }
            .mapValues { (_, appRows) -> appRows.mapNotNull { it.lastActiveAt }.maxOrNull() }
        val why = SeatExplainer.explain(
            SeatExplanationInput(
                verdict.state, verdict.confidence, verdict.suspended, verdict.lastActivityAt,
                verdict.determiningSignal,
                lastLoginMisleading = results.isLastLoginMisleading(tenantId, resolvedJobId, id),
                holdsLicence = results.holdsLicence(tenantId, resolvedJobId, id),
                latestByApp = latestByApp,
                stillReceivesMail = rows.any { it.signalKey in ActivitySignalMapper.PASSIVE_SIGNAL_KEYS && it.lastActiveAt != null },
            ),
        )

        return ResponseEntity.ok(
            SeatSignalsDto(
                seatId = id,
                jobId = resolvedJobId,
                primaryEmail = seat.primaryEmail,
                state = verdict.state,
                confidence = verdict.confidence,
                daysInactive = verdict.daysInactive,
                lastActivityAt = verdict.lastActivityAt,
                determiningSignal = verdict.determiningSignal,
                sampledDates = sampledDates,
                why = why,
                mailAppSignalsRead = job.optionalSignalsDropped == false,
            ),
        )
    }
}
