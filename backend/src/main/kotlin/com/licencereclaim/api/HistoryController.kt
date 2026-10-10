package com.licencereclaim.api

import com.licencereclaim.api.dto.BankedSavingsDto
import com.licencereclaim.api.dto.ChangeSetDto
import com.licencereclaim.api.dto.HistoryDto
import com.licencereclaim.api.dto.HistoryScanDto
import com.licencereclaim.api.dto.MoneyDto
import com.licencereclaim.api.dto.ReleasedLicenceDto
import com.licencereclaim.api.dto.ReleasedSummaryDto
import com.licencereclaim.api.dto.SeatRefDto
import com.licencereclaim.billing.PaidFeature
import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.digest.DigestProperties
import com.licencereclaim.history.BankedSavingsCalculator
import com.licencereclaim.history.ReleasedLicence
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.HistoryService
import com.licencereclaim.scan.MonitoringScheduler
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * `GET /api/v1/history` (docs/FEATURES.md, Batch 4 feature 2). Tenant-scoped off the session like
 * every other endpoint. The monitoring switch is a settings write, on [TenantSettingsController].
 */
@RestController
class HistoryController(
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val seats: SeatRepository,
    private val history: HistoryService,
    private val scheduler: MonitoringScheduler,
    private val results: ScanResultRepository,
    private val digest: DigestProperties,
    private val banked: BankedSavingsCalculator,
    private val calendar: BusinessCalendar,
) {

    @PaidFeature
    @GetMapping("/api/v1/history")
    fun history(http: HttpServletRequest): ResponseEntity<HistoryDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()

        val h = history.history(tenantId)
        val emails = seats.emails(tenantId)
        val skuNames by lazy { results.skuNamesForTenant(tenantId) }
        val recent = jobs.recent(tenantId, RECENT_SCANS)
        fun ref(id: UUID) = SeatRefDto(id, emails[id] ?: "")
        fun dto(r: ReleasedLicence) = ReleasedLicenceDto(
            seatId = r.seatId,
            primaryEmail = emails[r.seatId] ?: "",
            skuId = r.skuId,
            skuName = skuNames[r.skuId],
            monthlyCost = r.monthlyMinor?.let { MoneyDto(it, tenant.currency) },
            provenance = r.provenance,
            releasedBy = r.releasedBy,
        )

        val released = h.releasedSinceFirst
        val priced = released.mapNotNull { it.monthlyMinor }
        val bank = banked.calculate(released, tenant.planType, tenant.renewalDate, calendar.today())
        fun money(minor: Long?) = minor?.let { MoneyDto(it, tenant.currency) }
        val latestCompleted = h.completed.lastOrNull()
        val neverUsedLicenceCount = latestCompleted?.let { results.neverUsedSeatIds(tenantId, it.id).size } ?: 0
        return ResponseEntity.ok(
            HistoryDto(
                monitoringEnabled = tenant.monitoringEnabled,
                intervalDays = scheduler.intervalDays,
                nextScanDueAfter = recent.firstOrNull()?.startedAt
                    ?.takeIf { tenant.monitoringEnabled }?.let(scheduler::nextDueAfter),
                scans = recent.map { HistoryScanDto(it.id, it.startedAt!!, it.status, it.trigger, it.thresholdDays) },
                completedScanCount = h.completed.size,
                latestChange = h.latestChange?.let { c ->
                    ChangeSetDto(
                        fromJobId = c.from.jobId,
                        toJobId = c.to.jobId,
                        fromStartedAt = c.from.startedAt,
                        toStartedAt = c.to.startedAt,
                        thresholdChanged = c.thresholdChanged,
                        becameDormant = c.becameDormant.map(::ref),
                        returnedToActivity = c.returnedToActivity.map(::ref),
                        released = c.released.map(::dto),
                    )
                },
                released = ReleasedSummaryDto(
                    since = h.completed.firstOrNull()?.startedAt,
                    count = released.size,
                    monthlyValue = priced.takeIf { it.isNotEmpty() }?.let { MoneyDto(it.sum(), tenant.currency) },
                    unpricedCount = released.size - priced.size,
                    byProvenance = released.filter { it.monthlyMinor != null }
                        .groupBy { it.provenance }
                        .mapValues { (_, rs) -> MoneyDto(rs.sumOf { it.monthlyMinor!! }, tenant.currency) },
                    items = released.map(::dto),
                    banked = BankedSavingsDto(
                        realisation = bank.realisation,
                        monthlyValue = money(bank.monthlyMinor),
                        accruedToDate = money(bank.accruedMinor),
                        countingFrom = bank.countingFrom,
                        nextEffectiveOn = bank.nextEffectiveOn,
                    ),
                ),
                neverUsedLicenceCount = neverUsedLicenceCount,
                digestAvailable = digest.enabled,
                digestRecipient = tenant.digestRecipient.takeIf { digest.enabled },
            ),
        )
    }

    private companion object {
        const val RECENT_SCANS = 20
    }
}
