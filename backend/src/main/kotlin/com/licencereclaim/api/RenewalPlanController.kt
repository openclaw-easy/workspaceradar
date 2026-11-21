package com.licencereclaim.api

import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.api.dto.AtRiskGroupDto
import com.licencereclaim.api.dto.AtRiskSeatDto
import com.licencereclaim.api.dto.MoneyDto
import com.licencereclaim.api.dto.RenewalPlanDto
import com.licencereclaim.api.dto.RenewalSeatDto
import com.licencereclaim.api.dto.RenewalViewState
import com.licencereclaim.billing.PaidFeature
import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.insight.AtRiskProjector
import com.licencereclaim.insight.InsightPricing
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.renewal.RenewalPlanState
import com.licencereclaim.renewal.RenewalPlanner
import com.licencereclaim.savings.SeatSavings
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.util.UUID

/**
 * The renewal planner (docs/FEATURES.md, Batch 4 feature 3): `GET /api/v1/scans/{id}/renewal-plan`
 * and its CSV, for the renewal conversation. Same guards as the savings endpoint: 401 without a
 * session, 404 across tenants, 409 on a FAILED scan.
 *
 * Built from the same verdicts and savings lines as `GET /scans/{id}/savings`, and its total
 * comes from the same [com.licencereclaim.savings.SavingsEngine], so the two can never disagree.
 */
@RestController
class RenewalPlanController(
    private val jobs: ScanJobRepository,
    private val tenants: TenantRepository,
    private val results: ScanResultRepository,
    private val seats: SeatRepository,
    private val planner: RenewalPlanner,
    private val calendar: BusinessCalendar,
    private val pricing: InsightPricing,
    private val proposals: ProposalRepository,
) {

    @GetMapping("/api/v1/scans/{id}/renewal-plan")
    fun renewalPlan(@PathVariable id: UUID, http: HttpServletRequest): ResponseEntity<RenewalPlanDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        if (job.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)
        return ResponseEntity.ok(build(tenant, job))
    }

    /** The READY plan as a file. Any other state has no plan to export, so it is a 409 -- the
     *  UI only offers the link when the plan is READY. */
    @PaidFeature
    @GetMapping("/api/v1/scans/{id}/renewal-plan.csv")
    fun renewalPlanCsv(@PathVariable id: UUID, http: HttpServletRequest): ResponseEntity<ByteArray> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        if (job.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)
        val plan = build(tenant, job)
        if (plan.state != RenewalViewState.READY) return ResponseEntity.status(409).build()

        val csv = buildString {
            // The qualifiers travel with the file, as they do on the seats export: a plan emailed
            // around must still say which scan, which renewal, and which plan's list prices fed it.
            append("# status=${job.status} snapshot_date=${job.usageSnapshotDate ?: ""} renewal_date=${plan.renewalDate}")
            append(" at_renewal_total_minor=${plan.atRenewalTotal?.minorUnits ?: ""} currency=${tenant.currency}")
            if (plan.listPriceOnAnnualPlan) append(" note=list_prices_are_annual_plan_rates")
            append('\n')
            append(HEADER).append('\n')
            plan.seats.forEachIndexed { i, s ->
                val fields = listOf(
                    (i + 1).toString(),
                    s.primaryEmail,
                    s.skuIds.joinToString(","),
                    s.monthlyAtRenewal?.minorUnits?.toString().orEmpty(),
                    s.monthlyAtRenewal?.currency?.name.orEmpty(),
                    s.provenance?.name.orEmpty(),
                    s.unpricedLicenceCount.toString(),
                    s.confidence.name,
                    s.daysInactive?.toString().orEmpty(),
                    s.suspended.toString(),
                    s.scheduledFor?.toString().orEmpty(),
                )
                append(fields.joinToString(",") { csvEscape(it) }).append('\n')
            }
        }
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_TYPE, "text/csv; charset=UTF-8")
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"renewal-plan-${job.id}.csv\"")
            .body(csv.toByteArray(StandardCharsets.UTF_8))
    }

    private fun build(tenant: Tenant, job: ScanJob): RenewalPlanDto {
        val finished = job.status == ScanStatus.COMPLETE || job.status == ScanStatus.PARTIAL
        if (!finished) {
            return RenewalPlanDto(job.id, job.status, RenewalViewState.PENDING, tenant.renewalDate, null, null, emptyList(), false)
        }
        val licencesBySeat = results.savingsLines(tenant.id, job.id).groupBy { it.seatId }
        // Read once: the plan and the at-risk group are built from the same verdicts.
        val verdicts = results.verdicts(tenant.id, job.id)
        val seatSavings = verdicts.map { SeatSavings(it, licencesBySeat[it.seatId].orEmpty()) }
        val today = calendar.today()
        val plan = planner.plan(seatSavings, tenant.planType, tenant.renewalDate, tenant.currency, today)
        val emails = seats.emails(tenant.id)
        val scheduled = if (plan.state == RenewalPlanState.READY) scheduledReleases(tenant) else emptyMap()
        val atRiskGroup = if (plan.state != RenewalPlanState.READY) null else {
            val projections = verdicts.mapNotNull { v ->
                AtRiskProjector.project(v.state, v.confidence, v.lastActivityAt, v.thresholdDays, job.usageSnapshotDate, tenant.renewalDate, today)
                    ?.takeIf { it.beforeRenewal }?.let { v.seatId to it }
            }.toMap()
            val priced = pricing.licences(tenant, job.id, projections.keys)
            val seatsDto = projections.entries.sortedBy { it.value.projectedDormantOn }.map { (seatId, risk) ->
                val lines = priced[seatId].orEmpty().mapNotNull { it.monthlyAmount }
                AtRiskSeatDto(
                    seatId, emails[seatId] ?: "", risk.projectedDormantOn,
                    lines.takeIf { it.isNotEmpty() }?.reduce { a, b -> a + b }?.let { MoneyDto(it.minorUnits, it.currency) },
                )
            }
            val all = priced.values.flatten()
            val pricedLines = all.filter { it.monthlyAmount != null }
            AtRiskGroupDto(
                seatCount = projections.size,
                monthlyTotal = pricedLines.mapNotNull { it.monthlyAmount }.takeIf { it.isNotEmpty() }
                    ?.reduce { a, b -> a + b }?.let { MoneyDto(it.minorUnits, it.currency) },
                unpricedLicenceCount = all.size - pricedLines.size,
                seats = seatsDto,
                provenance = when {
                    pricedLines.isEmpty() -> null
                    pricedLines.any { it.provenance == PriceProvenance.LIST_PRICE_ESTIMATE } -> PriceProvenance.LIST_PRICE_ESTIMATE
                    else -> PriceProvenance.ADMIN_DECLARED
                },
            ).takeIf { it.seatCount > 0 }
        }
        return RenewalPlanDto(
            jobId = job.id,
            status = job.status,
            state = when (plan.state) {
                RenewalPlanState.NOT_ANNUAL -> RenewalViewState.NOT_ANNUAL
                RenewalPlanState.NEEDS_RENEWAL_DATE -> RenewalViewState.NEEDS_RENEWAL_DATE
                RenewalPlanState.RENEWAL_PASSED -> RenewalViewState.RENEWAL_PASSED
                RenewalPlanState.READY -> RenewalViewState.READY
            },
            renewalDate = plan.renewalDate,
            daysToRenewal = plan.daysToRenewal,
            atRenewalTotal = plan.atRenewalTotal?.let { MoneyDto(it.minorUnits, it.currency) },
            seats = plan.seats.map {
                RenewalSeatDto(
                    seatId = it.seatId,
                    primaryEmail = emails[it.seatId] ?: "",
                    skuIds = it.skuIds,
                    monthlyAtRenewal = it.monthlyAtRenewal?.let { m -> MoneyDto(m.minorUnits, m.currency) },
                    provenance = it.provenance,
                    unpricedLicenceCount = it.unpricedLicenceCount,
                    confidence = it.confidence,
                    daysInactive = it.daysInactive,
                    suspended = it.suspended,
                    scheduledFor = it.skuIds.mapNotNull { sku -> scheduled[it.seatId to sku] }.minOrNull(),
                )
            },
            listPriceOnAnnualPlan = plan.listPriceOnAnnualPlan,
            atRiskBeforeRenewal = atRiskGroup,
        )
    }

    /**
     * Spec §5.5: the date of each waiting scheduled release, by (seat, SKU), the soonest when there are two. Only the tenant's own
     * rows; a held one still counts, since it is still the admin's date until they change it. This is the state **now**, read at
     * the request, not as of [job]: a plan opened (or exported) for an older scan still shows today's schedules beside that scan's
     * seats, and a release run or withdrawn since is no longer listed.
     */
    private fun scheduledReleases(tenant: Tenant): Map<Pair<UUID, String>, LocalDate> =
        proposals.scheduledWaiting(tenant.id)
            .filter { it.kind == ProposalKind.RELEASE_LICENCE && it.subjectId != null && it.skuId != null && it.schedule != null }
            .groupBy({ it.subjectId!! to it.skuId!! }, { it.schedule!!.scheduledFor })
            .mapValues { (_, dates) -> dates.min() }

    private companion object {
        // Scheduled actions spec §5.5: `scheduled_for` last, so a sheet built on the earlier file keeps its columns. It is the
        // schedule as it stands at the export, not as of the scan the rest of the row comes from.
        const val HEADER = "rank,primary_email,sku_ids,monthly_at_renewal_minor,currency,provenance," +
            "unpriced_licence_count,confidence,days_inactive,suspended,scheduled_for"
    }
}
