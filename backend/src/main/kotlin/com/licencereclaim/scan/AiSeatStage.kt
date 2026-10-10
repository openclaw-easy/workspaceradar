package com.licencereclaim.scan

import com.licencereclaim.ai.AiSeatEngine
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.persistence.AiScanRecord
import com.licencereclaim.persistence.AiSeatRecord
import com.licencereclaim.persistence.AiSeatRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.pricing.PricingEngine
import org.springframework.stereotype.Component
import java.time.LocalDate

/**
 * The AI seat view for one scan: who holds a paid AI add-on, and whether they used Gemini in
 * Workspace apps in the window. Runs after the licence scan and is deliberately independent of
 * it -- [ScanOrchestrator] calls this inside its own try/catch, so nothing here can fail a scan
 * or move its savings figure.
 *
 * Every outcome is recorded, including "could not check": an [AiScanRecord] with
 * `assignmentsFetched = false` is what lets the UI say *we could not read AI add-ons* instead of
 * rendering an empty list that reads as *you have none*.
 *
 * The activity log is only requested when there is at least one AI seat to judge. A domain with
 * no AI add-ons never needs the activity permission, and is never shown a prompt to grant it.
 */
@Component
class AiSeatStage(
    private val engine: AiSeatEngine,
    private val pricing: PricingEngine,
    private val prices: SkuPriceRepository,
    private val repo: AiSeatRepository,
) {

    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, today: LocalDate, roster: Roster) {
        val listing = client.listAiAddOnAssignments()
        if (!listing.fetched) {
            recordUnavailable(tenant, job, listing.unavailableReason ?: "UNAVAILABLE")
            return
        }
        if (listing.assignments.isEmpty()) {
            repo.save(tenant.id, job.id, AiScanRecord(true, null, null, null, null, false, 0), emptyList())
            return
        }

        val window = engine.window(today, job.thresholdDays)
        // Only the holders on the roster are asked about (audit B9), by their roster address.
        val byEmail = roster.users.associateBy { it.primaryEmail.lowercase() }
        val byId = roster.users.associateBy { it.id }
        val holders = listing.assignments
            .mapNotNull { (byEmail[it.userId.lowercase()] ?: byId[it.userId])?.primaryEmail }
            .distinct()
        val activity = client.getGeminiActivity(window.start, window.end, holders)
        val judgements = engine.judge(
            tenant.id, listing.assignments, roster.users, activity, ReclamationCalculator::seatIdFor,
            // A job always has started_at; the fallback only keeps a hand-built ScanJob working.
            prior = repo.priorHoldings(tenant.id, job.id), now = job.startedAt ?: window.end,
        )

        val overrides = prices.overrides(tenant.id)
        val listPrices = prices.listPrices(tenant.currency, tenant.planType, today)
        val seats = judgements.map { j ->
            val priced = pricing.price(j.seatId, j.skuId, tenant.currency, overrides, listPrices, today)
            AiSeatRecord(
                seatId = j.seatId,
                primaryEmail = j.primaryEmail,
                productId = j.productId,
                skuId = j.skuId,
                skuName = j.skuName,
                verdict = j.verdict,
                notJudgedReason = j.notJudgedReason,
                geminiEventCount = j.eventCount,
                lastGeminiActivityAt = j.lastActivityAt,
                monthlyAmountMinor = priced.monthlyAmount?.minorUnits,
                currency = tenant.currency,
                provenance = priced.provenance,
                heldSince = j.heldSince,
            )
        }
        repo.save(
            tenant.id, job.id,
            AiScanRecord(
                assignmentsFetched = true,
                activityFetched = activity.fetched,
                unavailableReason = activity.unavailableReason,
                windowStart = window.start,
                windowEnd = window.end,
                windowDegraded = window.degraded,
                unmatchedAssignments = listing.assignments.size - judgements.size,
            ),
            seats,
        )
    }

    /** Records that the AI view could not be built, so it is shown as unknown, never as empty. */
    fun recordUnavailable(tenant: Tenant, job: ScanJob, reason: String) {
        repo.save(tenant.id, job.id, AiScanRecord(false, null, reason, null, null, false, 0), emptyList())
    }
}
