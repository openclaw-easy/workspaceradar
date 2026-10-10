package com.licencereclaim.scan

import com.licencereclaim.auth.DisconnectService
import com.licencereclaim.billing.BillingService
import com.licencereclaim.persistence.BriefRepository
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant

/**
 * Spec section 13's 30-day `scan_evidence` retention (item 3 of the batch-2 fix wave).
 * [EvidenceRepository.prune] existed with no caller and [com.licencereclaim.LicenceReclaimApplication]
 * had no [org.springframework.scheduling.annotation.EnableScheduling] -- so retention never
 * actually ran. `scan_evidence` holds full Directory responses (every employee's email, org
 * unit, creation and last-login time) recorded by an EU-hosted product; without this sweep it
 * is retained indefinitely rather than for the 30 days the spec promises.
 *
 * Since 2026-09-27 it also enforces the rest of the retention decision
 * (docs/decisions/2026-09-27-scan-history-retention.md): scans older than [HISTORY_RETENTION],
 * the details of people no kept scan refers to, and domains no admin has opened for
 * [ABANDONED_AFTER]. The 90-day monitoring pause lives in [MonitoringScheduler].
 *
 * [RETENTION] is named rather than a literal buried in the [Scheduled] annotation or inline at
 * the call site, so the retention window is one place to read or change, not a magic number
 * duplicated across a cron string and a call.
 */
@Component
class RetentionScheduler(
    private val evidence: EvidenceRepository,
    private val jobs: ScanJobRepository,
    private val seats: SeatRepository,
    private val tenants: TenantRepository,
    private val disconnect: DisconnectService,
    private val briefs: BriefRepository,
    private val billing: BillingService,
) {

    private val log = LoggerFactory.getLogger(RetentionScheduler::class.java)

    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = FIRST_SWEEP_AFTER_MS)
    fun pruneExpiredEvidence() {
        val cutoff = Instant.now().minus(RETENTION)
        val removed = evidence.prune(cutoff)
        if (removed > 0) {
            log.info("pruned {} scan_evidence row(s) older than {}", removed, cutoff)
        }
    }

    /** Scans first, then seats: a seat is only unreferenced once the scans that named it are gone. */
    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = FIRST_SWEEP_AFTER_MS)
    fun pruneExpiredHistory() {
        val cutoff = Instant.now().minus(HISTORY_RETENTION)
        val scans = jobs.pruneHistory(cutoff)
        val people = seats.pruneUnreferenced(cutoff)
        if (scans > 0 || people > 0) {
            log.info("pruned {} scan(s) and {} seat(s) older than {}", scans, people, cutoff)
        }
    }

    /**
     * The same revoke-then-delete as the admin's own Disconnect, so there is one deletion path,
     * not two. One tenant failing never stops the sweep for the rest.
     */
    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = FIRST_SWEEP_AFTER_MS)
    fun disconnectAbandonedTenants() {
        tenants.abandonedSince(Instant.now().minus(ABANDONED_AFTER)).forEach { tenantId ->
            try {
                val result = disconnect.disconnect(tenantId)
                log.info("disconnected abandoned tenant {}: revokedAtGoogle={}", tenantId, result.revokedAtGoogle)
            } catch (e: Exception) {
                log.warn("could not disconnect abandoned tenant {}", tenantId, e)
            }
        }
    }

    /** The brief AI-attempt log only feeds the daily cap; two days is plenty. */
    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = FIRST_SWEEP_AFTER_MS)
    fun pruneBriefAttempts() {
        val cutoff = Instant.now().minus(Duration.ofDays(2))
        val removed = briefs.pruneAttempts(cutoff)
        if (removed > 0) {
            log.info("pruned {} brief_ai_attempt row(s) older than {}", removed, cutoff)
        }
    }

    /** Billing spec §4.7: subscriptions of domains disconnected while Stripe was unreachable. */
    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = FIRST_SWEEP_AFTER_MS)
    fun cancelOrphanedSubscriptions() {
        val ended = billing.cancelOrphans()
        if (ended > 0) log.info("set {} subscription(s) of disconnected domains to end", ended)
    }

    /** Webhook event ids only make redeliveries idempotent; Stripe retries for 3 days. */
    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = FIRST_SWEEP_AFTER_MS)
    fun pruneStripeEvents() {
        val removed = billing.pruneEvents(Instant.now().minus(STRIPE_EVENT_RETENTION))
        if (removed > 0) log.info("pruned {} stripe_event row(s)", removed)
    }

    /** Ended subscriptions of disconnected domains: kept 30 days past the period, then deleted. */
    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = FIRST_SWEEP_AFTER_MS)
    fun pruneEndedBillingAccounts() {
        val removed = billing.pruneEndedAccounts(Instant.now())
        if (removed > 0) log.info("deleted {} ended billing_account row(s) of disconnected domains", removed)
    }

    companion object {
        /** Spec section 13. */
        val RETENTION: Duration = Duration.ofDays(30)

        /** `stripe_event` rows (billing spec §4.1). */
        val STRIPE_EVENT_RETENTION: Duration = Duration.ofDays(30)

        /** Scan results, and the details of people no kept scan refers to. */
        val HISTORY_RETENTION: Duration = Duration.ofDays(365)

        /** No admin has opened the app for this long: the domain is disconnected. */
        val ABANDONED_AFTER: Duration = Duration.ofDays(365)

        /** Once a day is often enough for a 30-day retention window -- this is a background
         *  hygiene sweep, not a latency-sensitive path. */
        const val SWEEP_INTERVAL_MS: Long = 24 * 60 * 60 * 1000L

        /** The first sweep after a start. Not a full interval: every deploy restarts the app, and
         *  a 24h first delay let frequent deploys postpone pruning indefinitely (review 2026-10-05).
         *  Long enough that a crash-looping start doesn't sweep on every attempt. */
        const val FIRST_SWEEP_AFTER_MS: Long = 15 * 60 * 1000L
    }
}
