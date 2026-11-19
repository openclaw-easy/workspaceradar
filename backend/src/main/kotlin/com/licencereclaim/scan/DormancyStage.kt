package com.licencereclaim.scan

import com.licencereclaim.dormancy.DormancyEngine
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.OptionalSignalGuard
import com.licencereclaim.google.SnapshotDateResolver
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.pricing.PricingEngine
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SavingsEngine
import org.springframework.stereotype.Component
import java.time.LocalDate

/**
 * Stage 2 of the scan pipeline: samples usage reports across the threshold window, judges
 * dormancy per seat (Reports API activity, never last-login alone -- CLAUDE.md rule 2), and
 * prices the seats found dormant.
 *
 * [SnapshotDateResolver.resolve] throws [com.licencereclaim.google.NoUsageDataException] when
 * no recent date has data at all; that exception is deliberately let propagate out of [run]
 * uncaught. Persisting a verdict happens strictly after [ReclamationCalculator.calculate]
 * returns, so a thrown [com.licencereclaim.google.NoUsageDataException] leaves every table this
 * stage writes untouched -- there is no code path between "the fetch failed" and "a verdict got
 * written". [ScanOrchestrator] is the layer that turns that exception into a failed job.
 *
 * Takes [client] and [roster] as given rather than fetching or wrapping either itself (Task 15
 * fix round 2, finding 1): [ScanOrchestrator] wraps the client in
 * [com.licencereclaim.google.RecordingGoogleWorkspaceClient] exactly once and hands the same
 * wrapped instance to both stages, and [roster] is [RosterStage]'s own read reused here. Two
 * separate wraps would have meant Directory/Licensing evidence recorded only when stage 1 ran
 * through that wrapper (it didn't, before this fix); two separate roster fetches would have
 * doubled Google quota and let the committed figure and the savings figure disagree if a
 * licence changed between stages. This class fetches nothing from Google except the usage
 * reports stage 2 alone needs.
 *
 * Persistence is one call to [ScanResultRepository.saveScanResults], which is the transactional
 * boundary for all three underlying writes (Task 15 fix round 3): either all three commit, or
 * none do. That boundary deliberately does NOT live on this method -- an earlier version of
 * this fix put `@Transactional` directly on [run], which also spans the Google fetch above and
 * would pin a pooled database connection open for the entire scan (tens of seconds of HTTP
 * round trips), exhausting HikariCP's pool under a handful of concurrent scans and starving the
 * status polling the two-stage paint depends on. Fetch and compute stay outside any
 * transaction; only the final write is wrapped, and only at the repository layer. See
 * [ScanResultRepository.deleteResults] for the other half of the FAILED-job guarantee, which
 * covers a failure in [ScanOrchestrator]'s own status transition *after* this method has
 * already returned successfully.
 *
 * [ReclamationCalculator] is deliberately not itself a Spring bean: its `client` constructor
 * argument is per-job (wrapped fresh for each scan), so it is built here from the pure engines
 * that ARE Spring beans ([EngineConfig]) plus a per-call [SnapshotDateResolver].
 *
 * Deliberately takes no [com.licencereclaim.persistence.ScanJobRepository]: job status
 * transitions (`markFinished`/`markFailed`) belong entirely to [ScanOrchestrator], which is
 * also the only place that decides COMPLETE vs PARTIAL vs FAILED. A dependency this class
 * would never call is a bug waiting to happen, not a convenience.
 */
@Component
class DormancyStage(
    private val results: ScanResultRepository,
    private val prices: SkuPriceRepository,
    private val mapper: ActivitySignalMapper,
    private val dormancyEngine: DormancyEngine,
    private val pricingEngine: PricingEngine,
    private val savingsEngine: SavingsEngine,
) {

    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, today: LocalDate, roster: Roster): ReclamationResult {
        // Spec 2026-11-19 §1: the optional mail-app keys are asked about first and dropped for this scan if Google refuses
        // them, so a refused name can never fail the scan. Resolver and calculator read the same set.
        val selection = OptionalSignalGuard.select(client, today, mapper)
        val signals = selection.mapper
        val calculator = ReclamationCalculator(
            client = client,
            resolver = SnapshotDateResolver(client, signals.parameterNames()),
            mapper = signals,
            dormancyEngine = dormancyEngine,
            pricingEngine = pricingEngine,
            savingsEngine = savingsEngine,
        )

        val config = ScanConfig(
            tenantId = tenant.id,
            thresholdDays = job.thresholdDays,
            currency = tenant.currency,
            planType = tenant.planType,
            renewalDate = tenant.renewalDate,
            overrides = prices.overrides(tenant.id),
            listPrices = prices.listPrices(tenant.currency, tenant.planType, today),
        )

        // Nothing below this line runs unless calculate() returns normally. A
        // NoUsageDataException raised inside it propagates straight out of run() -- no
        // verdict, no activity row and no savings line is ever written from a failed fetch.
        val result = calculator.calculate(today, config, roster)

        // savings_line means one thing only -- a dormant seat's reclaimable licence line --
        // and this is the sole writer of it; RosterStage's committed-spend figure lives on
        // scan_job instead, so there is nothing here to overwrite the meaning of. Re-running
        // this stage for the same job still replaces (delete-then-insert, scoped to this job)
        // only its own previous rows.
        val dormantLicences = result.seats
            .filter { it.verdict.state == DormancyState.DORMANT }
            .flatMap { it.licences }

        results.saveScanResults(
            tenantId = tenant.id,
            jobId = job.id,
            signalsBySeat = result.signalsBySeat,
            verdicts = result.seats.map { it.verdict },
            lines = dormantLicences,
            realisableNow = tenant.planType != PlanType.ANNUAL_COMMITMENT,
            // Task 19 fix round 3: written inside saveScanResults's own transaction, alongside
            // the verdicts they describe -- see that method's KDoc for why a separate, later
            // write (this class's own prior fix round) was a bug.
            sampledDates = result.sampledDates.toList(),
            fetchedDates = result.fetchedDates.toList(),
            partialDates = result.partialDates.toList(),
            optionalSignalsDropped = selection.dropped,
        )

        return result
    }
}
