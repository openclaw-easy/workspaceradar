package com.licencereclaim.agent

import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.persistence.AgentPreferenceRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.ScanFinishedListener
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.util.UUID

data class AfterScanResult(val created: List<UUID>, val resolved: List<UUID>, val proposed: List<UUID>)

/**
 * Runs once per finished scan, after `markFinished` (spec §2.1, §2.2). Never throws: a problem
 * here must never fail or alter a scan. Everything runs under the tenant lock, so a settings
 * write or a second scan finishing cannot interleave with the reconcile.
 */
@Component
class AgentScanHook(
    private val props: AgentProperties,
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val loader: FindingInputsLoader,
    private val findings: FindingRepository,
    private val proposals: ProposalRepository,
    private val prefs: AgentPreferenceRepository,
    private val credentials: CredentialRepository,
    private val seats: SeatRepository,
    private val results: ScanResultRepository,
    private val calendar: BusinessCalendar,
    /** Routines hook in here (Task 10) without this class knowing them. */
    private val listeners: List<Listener> = emptyList(),
) : ScanFinishedListener {
    fun interface Listener { fun scanReconciled(tenant: Tenant, job: ScanJob, result: AfterScanResult) }

    private val log = LoggerFactory.getLogger(AgentScanHook::class.java)

    override fun scanFinished(tenantId: UUID, job: ScanJob) { afterScan(tenantId, job) }

    fun afterScan(tenantId: UUID, job: ScanJob): AfterScanResult? = try {
        run(tenantId, job)
    } catch (e: Exception) {
        // Type and place only: a Postgres error repeats the values it was writing.
        log.warn("agent hook failed for scan {} tenant {}: {} at {}", job.id, tenantId, e.javaClass.simpleName, e.stackTrace.firstOrNull())
        null
    }

    private fun run(tenantId: UUID, job: ScanJob): AfterScanResult? {
        if (!props.enabled) return null
        if (job.status != ScanStatus.COMPLETE && job.status != ScanStatus.PARTIAL) return null
        val tenant = tenants.find(tenantId) ?: return null
        val now = Instant.now()
        val today = calendar.today()

        val result = jobs.inTenantLock(tenantId) {
            val inputs = loader.load(tenant, job)
            val candidates = FindingProducers.produce(inputs)
            // A seat judged DEGRADED this scan cannot resolve its own findings: the scan could not see enough.
            val degradedSeats = inputs.verdicts.filter { it.confidence == Confidence.DEGRADED }.map { it.seatId }.toSet()
            val keepOpen = findings.open(tenantId).filter { it.subjectId in degradedSeats }.map { it.key }.toSet()

            findings.wakeSnoozed(tenantId, today)
            val rec = findings.reconcile(tenantId, job.id, now, candidates, keepOpen)
            proposals.expire(tenantId, now)
            proposals.skipWhoseFindingResolved(tenantId, rec.resolved, now)
            val open = findings.open(tenantId)
            val adminEmail = credentials.adminEmail(tenantId)?.lowercase()
            val emails = seats.emails(tenantId)
            val ctx = ProposalContext(
                findings = open,
                planType = tenant.planType,
                renewalDate = tenant.renewalDate,
                adminSeats = inputs.hygiene.filter { it.admin == true }.map { it.seatId }.toSet(),
                connectedAdminSeat = adminEmail?.let { a -> emails.entries.firstOrNull { it.value.lowercase() == a }?.key },
                ignoredSeats = prefs.ignoredSeats(tenantId) + ignoredByOu(tenantId, prefs.ignoredOus(tenantId)),
                ignoredKinds = prefs.ignoredKinds(tenantId),
                openProposalKeys = proposals.openKeys(tenantId),
                recentlyDeclinedKeys = proposals.declinedKeysSince(tenantId, now.minus(Duration.ofDays(ProposalRules.DECLINE_COOLDOWN_DAYS))),
                suspendedSeats = inputs.verdicts.filter { it.suspended }.map { it.seatId }.toSet(),
                activeSeats = inputs.verdicts.filter { it.state == DormancyState.ACTIVE }.map { it.seatId }.toSet(),
                degradedSeats = degradedSeats,
                skuNames = results.skuNames(tenantId, job.id),
                firstScan = inputs.previousSeatIds == null,
                thisScanJobId = job.id,
                today = today,
            )
            val proposed = proposals.insertAll(tenantId, ProposalRules.propose(ctx), now, now.plus(Duration.ofDays(ProposalRules.EXPIRES_AFTER_DAYS)))
            AfterScanResult(rec.created, rec.resolved, proposed)
        }
        listeners.forEach { l ->
            runCatching { l.scanReconciled(tenant, job, result) }
                .onFailure { log.warn("agent listener {} failed for scan {}: {}", l.javaClass.simpleName, job.id, it.javaClass.simpleName) }
        }
        return result
    }

    private fun ignoredByOu(tenantId: UUID, ous: Set<String>): Set<UUID> =
        if (ous.isEmpty()) emptySet() else seats.idsInOrgUnits(tenantId, ous)
}
