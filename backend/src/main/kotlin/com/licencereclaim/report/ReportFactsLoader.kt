package com.licencereclaim.report

import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.history.BankedSavingsCalculator
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SeatRow
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.scan.DomainLicenceService
import com.licencereclaim.scan.HistoryService
import com.licencereclaim.scan.SavingsReader
import org.springframework.stereotype.Component
import java.time.LocalDate

/**
 * Gathers [ReportFacts] for one scan. The figure comes from [SavingsReader], the same code the
 * dashboard's `GET /savings` uses, and the seats from [ScanResultRepository.seatRows], the same
 * query as the seat list and `seats.csv`. The report adds no arithmetic of its own.
 */
@Component
class ReportFactsLoader(
    private val results: ScanResultRepository,
    private val savingsReader: SavingsReader,
    private val history: HistoryService,
    private val banked: BankedSavingsCalculator,
    private val calendar: BusinessCalendar,
    private val licences: DomainLicenceService,
    private val editions: com.licencereclaim.scan.EditionFitService,
    private val mailboxes: com.licencereclaim.scan.SharedMailboxService,
) {

    /** Null while dormancy has not run: there is no figure to report. */
    fun load(tenant: Tenant, job: ScanJob, today: LocalDate): ReportFacts? {
        val reading = savingsReader.read(tenant, job)
        val summary = reading.summary ?: return null

        val names = results.skuNames(tenant.id, job.id)
        val dormant = results.seatRowCount(tenant.id, job.id, DormancyState.DORMANT)
        val seats = results.seatRows(tenant.id, job.id, DormancyState.DORMANT, limit = dormant, offset = 0)
            .sortedWith(compareByDescending<SeatRow> { it.monthlyAmountMinor ?: -1L }.thenBy { it.primaryEmail })
            .map { row ->
                ReportSeat(
                    primaryEmail = row.primaryEmail,
                    orgUnitPath = row.orgUnitPath,
                    suspended = row.suspended,
                    daysInactive = row.daysInactive,
                    neverUsed = row.neverUsed,
                    licenceNames = row.skuIds.map { names[it] ?: it },
                    monthlyCost = row.monthlyAmountMinor?.let { Money(it, tenant.currency) },
                    provenance = row.provenance,
                    unpricedSkuCount = row.unpricedSkuCount,
                )
            }

        // Tenant-wide, as of today: the same figure as the dashboard and History (GET /history).
        val h = history.history(tenant.id)
        val bank = banked.calculate(h.releasedSinceFirst, tenant.planType, tenant.renewalDate, today)

        return ReportFacts(
            primaryDomain = tenant.primaryDomain,
            generatedOn = today,
            jobId = job.id,
            status = job.status,
            snapshotDate = job.usageSnapshotDate,
            pricedAt = reading.pricedAt,
            thresholdDays = job.thresholdDays,
            committedMonthly = job.committedMonthlyMinor?.let { Money(it, tenant.currency) },
            unpricedSeatCount = job.unpricedSeatCount ?: 0,
            summary = summary,
            degradedVerdictCount = reading.degradedVerdictCount,
            lastLoginMisleadingCount = reading.lastLoginMisleadingCount,
            seats = seats,
            banked = bank,
            bankedSince = h.completed.firstOrNull()?.startedAt?.atZone(calendar.zone)?.toLocalDate(),
            unassigned = licences.unassigned(tenant),
            editionFit = editions.assess(tenant, job.id)?.second,
            sharedMailboxes = mailboxes.find(tenant, job.id),
        )
    }
}
