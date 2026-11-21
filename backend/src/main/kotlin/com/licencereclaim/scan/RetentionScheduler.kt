package com.licencereclaim.scan

import com.licencereclaim.auth.DisconnectService
import com.licencereclaim.billing.BillingService
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.AgentMessageRepository
import com.licencereclaim.persistence.BriefRepository
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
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
    private val messages: AgentMessageRepository,
    private val findings: FindingRepository,
    private val proposals: ProposalRepository,
    private val actions: ActionRepository,
    private val abandonWarning: AbandonWarning,
    private val adminLogs: com.licencereclaim.persistence.AdminLogRepository,
    private val driveSharing: com.licencereclaim.persistence.DriveSharingRepository,
    private val tokenLog: com.licencereclaim.persistence.TokenLogRepository,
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

    /**
     * Scans first, then seats: a seat is only unreferenced once the scans that named it are gone. Every per-scan table goes with
     * its scan by the tenant-scoped keys, V44's (admin accounts, mail DNS, customer report, apps) included: nothing else to prune.
     */
    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = FIRST_SWEEP_AFTER_MS)
    fun pruneExpiredHistory() {
        val cutoff = Instant.now().minus(HISTORY_RETENTION)
        val scans = jobs.pruneHistory(cutoff)
        val people = seats.pruneUnreferenced(cutoff)
        if (scans > 0 || people > 0) {
            log.info("pruned {} scan(s) and {} seat(s) older than {}", scans, people, cutoff)
        }
    }

    /** Spec 2026-11-19 (admin log) §1.3: no admin-log event is kept past the window Radar reads it in (180 days, settings 35). */
    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = FIRST_SWEEP_AFTER_MS)
    fun pruneAdminLog() {
        val removed = adminLogs.pruneOutsideWindows(Instant.now())
        if (removed > 0) log.info("pruned {} admin_log_event row(s) past their window", removed)
    }

    /**
     * Drive sharing spec §4.5: a person's sharing counts are kept 180 days after their scan's read (what Google keeps), and the
     * boundary keys 30 days. The scan row, states and codes only, follows its scan.
     */
    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = FIRST_SWEEP_AFTER_MS)
    fun pruneDriveSharing() {
        val now = Instant.now()
        val owners = driveSharing.pruneOwners(now.minus(DRIVE_OWNER_RETENTION))
        val boundaries = driveSharing.clearBoundaries(now.minus(DRIVE_BOUNDARY_RETENTION))
        if (owners > 0 || boundaries > 0) log.info("pruned {} drive_sharing_owner row(s) and emptied {} boundary list(s)", owners, boundaries)
    }

    /** Token log spec §4, ruling 816: per-app counts are kept 180 days after their scan's read; the scan row follows its scan. */
    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = FIRST_SWEEP_AFTER_MS)
    fun pruneTokenLog() {
        val apps = tokenLog.pruneApps(Instant.now().minus(TOKEN_APP_RETENTION))
        if (apps > 0) log.info("pruned {} token_log_app row(s)", apps)
    }

    /**
     * The same revoke-then-delete as the admin's own Disconnect, so there is one deletion path,
     * not two. One tenant failing never stops the sweep for the rest.
     *
     * Since 2026-11-02 the connecting admin gets one email first ([AbandonWarning]), [ABANDON_NOTICE]
     * ahead, and a domain with a paid subscription is left alone: `last_admin_seen_at` moves only when
     * someone opens the app, so an admin who pays and reads the emails looked abandoned. A warning
     * that can't be sent postpones the deletion by [ABANDON_NOTICE], so the retention the privacy
     * policy promises doesn't depend on SES. One that gets out only just before then still gives its
     * full notice, so the most a deletion can run late is twice [ABANDON_NOTICE], about 60 days.
     */
    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = FIRST_SWEEP_AFTER_MS)
    fun disconnectAbandonedTenants() {
        val now = Instant.now()
        tenants.forgetAbandonWarningsOfPayers()
        abandonWarning.sendDue(now, now.minus(ABANDONED_AFTER.minus(ABANDON_NOTICE)))
        tenants.abandonedSince(
            seenBefore = now.minus(ABANDONED_AFTER),
            warnedBefore = now.minus(ABANDON_NOTICE),
            unwarnedSeenBefore = now.minus(ABANDONED_AFTER.plus(ABANDON_NOTICE)),
        ).forEach { tenantId ->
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

    /** Webhooks Stripe gave up on: a subscription stored as live whose period has passed is asked about. */
    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = FIRST_SWEEP_AFTER_MS)
    fun refreshStaleSubscriptions() {
        val refreshed = billing.refreshStaleSubscriptions(Instant.now())
        if (refreshed > 0) log.info("refreshed {} subscription(s) whose period had passed", refreshed)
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

    /** The agent's emails (agent spec §8): the bodies name seats when names-in-email is on, so they go first. */
    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = FIRST_SWEEP_AFTER_MS)
    fun pruneAgentMessageBodies() {
        val blanked = messages.pruneBodiesOlderThan(AGENT_MESSAGE_BODY_RETENTION)
        if (blanked > 0) log.info("blanked the bodies of {} agent_message row(s)", blanked)
    }

    /** The Activity list keeps a year of emails, as History keeps a year of scans. */
    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = FIRST_SWEEP_AFTER_MS)
    fun pruneAgentMessages() {
        val removed = messages.pruneOlderThan(AGENT_RECORD_RETENTION)
        if (removed > 0) log.info("pruned {} agent_message row(s)", removed)
    }

    /** A resolved finding is history: kept a year after it resolved. An open one is never pruned. */
    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = FIRST_SWEEP_AFTER_MS)
    fun pruneResolvedFindings() {
        val removed = findings.pruneResolvedBefore(Instant.now().minus(AGENT_RECORD_RETENTION))
        if (removed > 0) log.info("pruned {} resolved agent_finding row(s)", removed)
    }

    /** A decided proposal (declined, done, skipped, expired, failed) is kept a year after the decision. */
    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = FIRST_SWEEP_AFTER_MS)
    fun pruneDecidedProposals() {
        val removed = proposals.pruneDecidedBefore(Instant.now().minus(AGENT_RECORD_RETENTION))
        if (removed > 0) log.info("pruned {} decided agent_proposal row(s)", removed)
    }

    /** Agent spec §2.3: actions are kept 365 days. */
    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = FIRST_SWEEP_AFTER_MS)
    fun pruneOldActions() {
        val removed = actions.pruneFinishedBefore(Instant.now().minus(AGENT_RECORD_RETENTION))
        if (removed > 0) log.info("pruned {} action_evidence row(s)", removed)
    }

    companion object {
        /** Spec section 13. */
        val RETENTION: Duration = Duration.ofDays(30)

        /** `stripe_event` rows (billing spec §4.1). */
        val STRIPE_EVENT_RETENTION: Duration = Duration.ofDays(30)

        /** Scan results, and the details of people no kept scan refers to. */
        val HISTORY_RETENTION: Duration = Duration.ofDays(365)

        /** Drive sharing spec §4.5: per-owner sharing counts, as long as Google keeps the Drive log. */
        val DRIVE_OWNER_RETENTION: Duration = Duration.ofDays(180)

        /** Drive sharing spec §4.5: the boundary keys of a scan's last hour. */
        val DRIVE_BOUNDARY_RETENTION: Duration = Duration.ofDays(30)

        /** Token log spec §4: per-app token counts, as long as Google keeps the token log. */
        val TOKEN_APP_RETENTION: Duration = Duration.ofDays(180)

        /** An agent email's rendered text and HTML. */
        val AGENT_MESSAGE_BODY_RETENTION: Duration = Duration.ofDays(30)

        /** Agent emails, resolved findings and decided proposals. */
        val AGENT_RECORD_RETENTION: Duration = Duration.ofDays(365)

        /** No admin has opened the app for this long: the domain is disconnected. */
        val ABANDONED_AFTER: Duration = Duration.ofDays(365)

        /** How long before that the connecting admin is warned, and the least notice a warning gives. */
        val ABANDON_NOTICE: Duration = Duration.ofDays(30)

        /** Once a day is often enough for a 30-day retention window -- this is a background
         *  hygiene sweep, not a latency-sensitive path. */
        const val SWEEP_INTERVAL_MS: Long = 24 * 60 * 60 * 1000L

        /** The first sweep after a start. Not a full interval: every deploy restarts the app, and
         *  a 24h first delay let frequent deploys postpone pruning indefinitely (review 2026-10-05).
         *  Long enough that a crash-looping start doesn't sweep on every attempt. */
        const val FIRST_SWEEP_AFTER_MS: Long = 15 * 60 * 1000L
    }
}
