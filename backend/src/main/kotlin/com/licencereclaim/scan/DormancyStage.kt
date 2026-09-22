package com.licencereclaim.scan

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.dormancy.DormancyEngine
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.RecordingGoogleWorkspaceClient
import com.licencereclaim.google.SnapshotDateResolver
import com.licencereclaim.persistence.EvidenceRepository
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
 * The client handed to [ReclamationCalculator] is always wrapped in
 * [RecordingGoogleWorkspaceClient] first, so every usage-report call this stage makes lands in
 * `scan_evidence` (Rule 9) exactly as stage 1 already does for Directory and Licensing.
 *
 * [ReclamationCalculator] is deliberately not itself a Spring bean: its `client` constructor
 * argument is per-job (wrapped fresh for each scan), so it is built here from the pure engines
 * that ARE Spring beans ([EngineConfig]) plus a per-call [SnapshotDateResolver] -- a singleton
 * `ReclamationCalculator` bean would have to fix `client` at container-startup time, which
 * cannot work for a per-scan credential.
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
    private val evidence: EvidenceRepository,
    private val objectMapper: ObjectMapper,
    private val mapper: ActivitySignalMapper,
    private val dormancyEngine: DormancyEngine,
    private val pricingEngine: PricingEngine,
    private val savingsEngine: SavingsEngine,
) {

    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, today: LocalDate): ReclamationResult {
        val recording = RecordingGoogleWorkspaceClient(client, evidence, tenant.id, job.id, objectMapper)
        val calculator = ReclamationCalculator(
            client = recording,
            resolver = SnapshotDateResolver(recording),
            mapper = mapper,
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
            listPrices = prices.listPrices(tenant.currency, today),
        )

        // Nothing below this line runs unless calculate() returns normally. A
        // NoUsageDataException raised inside it propagates straight out of run() -- no
        // verdict, no activity row and no savings line is ever written from a failed fetch.
        val result = calculator.calculate(today, config)

        results.saveActivity(tenant.id, job.id, result.signalsBySeat)
        results.saveVerdicts(tenant.id, job.id, result.seats.map { it.verdict })

        // savings_line means one thing only -- a dormant seat's reclaimable licence line --
        // and this is the sole writer of it; RosterStage's committed-spend figure lives on
        // scan_job instead, so there is nothing here to overwrite the meaning of. Re-running
        // this stage for the same job still replaces (delete-then-insert, scoped to this job)
        // only its own previous rows.
        val dormantLicences = result.seats
            .filter { it.verdict.state == DormancyState.DORMANT }
            .flatMap { it.licences }
        results.saveSavingsLines(
            tenant.id, job.id, dormantLicences,
            realisableNow = tenant.planType != PlanType.ANNUAL_COMMITMENT,
        )

        return result
    }
}
