package com.licencereclaim.agent

import com.licencereclaim.adminlog.AdminLogReader
import com.licencereclaim.insight.WrittenBy
import com.licencereclaim.mail.OutgoingEmail
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.AgentMessageRepository
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.QueuedMessage
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.scan.HistoryService
import com.licencereclaim.scan.SavingsReader
import org.springframework.stereotype.Component
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** What [BriefingComposer.compose] did. */
sealed interface ComposeResult {
    data class Queued(val id: UUID) : ComposeResult
    /** This (tenant, routine, period) already has a message: the period is done. */
    data object AlreadyQueued : ComposeResult
    /** The scan has no savings figure to speak from: nothing was queued, and the period is not done. */
    data object NothingToSay : ComposeResult
}

/**
 * Turns a finished scan into a queued email (spec §3.1): facts from the stored findings,
 * proposals and savings summary, words from [BriefingService], the rendered email, and one
 * `agent_message` row per (tenant, routine, period).
 *
 * [factsFor] is separate from [compose] so Home shows exactly the facts the email would.
 */
@Component
class BriefingComposer(
    private val props: AgentProperties,
    private val messages: AgentMessageRepository,
    private val routines: AgentRoutineRepository,
    private val findings: FindingRepository,
    private val proposals: ProposalRepository,
    private val actions: ActionRepository,
    private val results: ScanResultRepository,
    private val seats: SeatRepository,
    private val savings: SavingsReader,
    private val history: HistoryService,
    private val briefings: BriefingService,
    private val contexts: ProposalContexts,
    private val adminLogs: AdminLogReader,
    private val drive: DriveBriefingReader,
    /** Alert center spec §5.2. Null: not wired (a test); then no alert part. */
    private val alertCenter: AlertCenterBriefingReader? = null,
    private val clock: Clock = Clock.systemUTC(),
    private val gates: com.licencereclaim.config.FeatureGates = com.licencereclaim.config.FeatureGates(props),
) {
    private val tokens by lazy { AgentTokens(props.linkKey) }

    /** The briefing's facts for [job], or null when the scan has no savings figure to speak from. */
    fun factsFor(tenant: Tenant, job: ScanJob, sample: Boolean): BriefingFacts? =
        inputsFor(tenant, job, sample)?.let(BriefingFactsBuilder::build)

    /** Queues the briefing email for [job] under [periodKey]. */
    fun compose(tenant: Tenant, job: ScanJob, routine: RoutineKind, periodKey: String, recipient: String, sample: Boolean): ComposeResult {
        val to = recipient.trim().lowercase()
        val base = inputsFor(tenant, job, sample) ?: return ComposeResult.NothingToSay
        // The first weekly after the upgrade says why it came; asked before this message is queued.
        val weekly = routine == RoutineKind.WEEKLY_BRIEFING && !sample
        val inputs = if (weekly) {
            // The previous window ended when that briefing was composed, which is its row's created_at ([enqueue] below):
            // starting this one at its send time would lose what finished while it waited in the outbox.
            val previous = messages.lastBriefingQueuedAt(tenant.id)
            // The first weekly reaches back to its change set's first scan too: the CHANGES part leaves Radar's releases in that
            // window to this part, and no earlier briefing reported them (ruling 163).
            val start = previous ?: listOfNotNull(base.now.minus(Duration.ofDays(7)), base.latestChange?.from?.startedAt).min()
            val done = actions.finishedBetween(tenant.id, start, base.now)
            // The change set's own window: what Radar released between its two scans, reported now or in an earlier briefing.
            val inChange = base.latestChange?.let { actions.finishedBetween(tenant.id, it.from.startedAt, it.to.startedAt) }.orEmpty()
            val doneProposals = proposals.byIds(tenant.id, done.map { it.proposalId }.distinct())
            base.copy(
                previousBriefingAt = previous,
                actionsWindowStart = start,
                actionsSince = done,
                doneProposals = doneProposals.associateBy { it.id },
                addOnReleaseIds = base.addOnReleaseIds + addOnIds(tenant.id, doneProposals),
                radarReleasesInChange = inChange,
                // Scheduled actions spec §5.6: only while actions are on, when a schedule can run at all.
                scheduled = if (props.actionsEnabled) proposals.scheduledWaiting(tenant.id) else emptyList(),
                cameOnWithSubscription = routines.find(tenant.id, RoutineKind.WEEKLY_BRIEFING)?.via == RoutineVia.UPGRADE &&
                    previous == null,
            )
        } else base
        val built = BriefingFactsBuilder.build(inputs)
        val proposalLabels = labels(tenant, inputs, built, sample)
        // Confirm links only when seat addresses are named and actions are on; a sample and a quiet briefing carry none.
        val linksOn = props.actionsEnabled && !sample && !built.quiet && tenant.namesInEmail && proposalLabels.isNotEmpty()
        val labels = proposalLabels + scheduledLabels(tenant, inputs, built, sample)
        val facts = built.copy(approveFromEmail = linksOn)
        // A quiet week is the template's alone: the model never writes it.
        val quietText = if (facts.quiet) BriefingTemplate.write(facts) else null
        val stored = if (quietText == null) briefings.textFor(tenant, job, facts) else null
        val text = quietText ?: stored!!.text
        val writtenBy = if (quietText != null) WrittenBy.TEMPLATE else stored!!.writtenBy
        val id = UUID.randomUUID()
        val expires = clock.instant().plus(AgentTokens.LINK_VALIDITY)
        val batchIds = if (linksOn) {
            inputs.openProposals.filter { it.kind == ProposalKind.RELEASE_LICENCE }
                .sortedWith(compareByDescending<Proposal> { it.monthlyMinor ?: -1L }.thenBy { it.createdAt })
                .take(MAX_BATCH).map { it.id }.takeIf { it.size >= 2 }.orEmpty()
        } else emptyList()
        val links = links(tenant.id, to).copy(
            confirm = if (linksOn) { pid -> linkUrl(tokens.issueLink(tenant.id, id, LinkTarget.One(pid), expires)) } else null,
            batch = batchIds.takeIf { it.isNotEmpty() }?.let { ids ->
                val figure = batchFigure(ids, inputs, tenant)
                val addOns = ids.filter { it in inputs.addOnReleaseIds }
                BriefingEmail.BatchLink(
                    linkUrl(tokens.issueLink(tenant.id, id, LinkTarget.Batch, expires)), ids.size, figure, tenant.currency,
                    // Ruling 197: the add-on releases' part, stated apart from the plan's qualifier.
                    addOnMonthlyMinor = figure?.takeIf { addOns.isNotEmpty() }?.let { batchFigure(addOns, inputs, tenant) }, addOns = addOns.size,
                )
            },
            namesHint = props.actionsEnabled && !sample && !tenant.namesInEmail && facts.proposals.any { it.kind.approvableByLink },
        )
        val email = BriefingEmail.render(facts, text, labels, links, props.agentName, to, routine)
        return result(
            messages.enqueue(
                tenantId = tenant.id, routineKind = routine, periodKey = periodKey, scanJobId = job.id, recipient = to,
                messageId = messageId(), subject = email.subject, facts = facts, text = email.text, html = email.html,
                writtenBy = writtenBy, proposalIds = facts.proposals.map { it.id }, sample = sample, namesSeats = labels.isNotEmpty(),
                id = id, batchProposalIds = batchIds,
                // The DONE window's end, so the next weekly's starts exactly where this one's ended.
                createdAt = if (weekly) base.now else null,
            ),
        )
    }

    /**
     * [row]'s email again, from its frozen facts, in the template's words and naming no seat: for the sender, when what
     * was frozen no longer holds. A fixed notice has no briefing to render in its place: its body stands, under its own subject.
     */
    fun renderAgain(row: QueuedMessage): OutgoingEmail {
        val facts = messages.parseFacts(row)
        // Only the renewal countdown has such a notice (the paused notice is known by its period, and never comes here).
        if (facts.fixedNotice) return OutgoingEmail(row.recipient, BriefingEmail.renewalSubject(facts.primaryDomain), row.renderedText, row.renderedHtml)
        val plain = facts.copy(approveFromEmail = false)
        return BriefingEmail.render(plain, BriefingTemplate.write(plain), emptyMap(), links(row.tenantId, row.recipient), props.agentName, row.recipient, row.routineKind)
    }

    /**
     * Queues, once per stale scan (period `paused|<jobId>`), the fixed notice that replaces a weekly
     * briefing whose latest scan is too old to speak from. The facts are stored for the record; the
     * body names no figure.
     */
    fun composePaused(tenant: Tenant, job: ScanJob, recipient: String): ComposeResult {
        val to = recipient.trim().lowercase()
        val facts = factsFor(tenant, job, sample = false) ?: return ComposeResult.NothingToSay
        val email = BriefingEmail.pausedNotice(tenant.primaryDomain, facts.scanOn, links(tenant.id, to), props.agentName, to)
        return result(
            messages.enqueue(
                tenantId = tenant.id, routineKind = RoutineKind.WEEKLY_BRIEFING, periodKey = pausedPeriod(job.id), scanJobId = job.id,
                recipient = to, messageId = messageId(), subject = email.subject, facts = facts, text = email.text, html = email.html,
                writtenBy = WrittenBy.TEMPLATE, proposalIds = emptyList(), sample = false,
            ),
        )
    }

    /**
     * Queues the renewal countdown of [periodKey] as a fixed notice, for a scan too old to speak from ([stale]), or a fresh
     * one with no figure: the same period as the full email, so a threshold gets one or the other. [today] is the tenant's.
     */
    fun composeRenewalNotice(tenant: Tenant, job: ScanJob, periodKey: String, recipient: String, today: LocalDate, stale: Boolean): ComposeResult {
        val renewal = tenant.renewalDate ?: return ComposeResult.NothingToSay
        val to = recipient.trim().lowercase()
        val scanOn = job.startedAt?.atZone(tenant.timeZone)?.toLocalDate()
        val email = BriefingEmail.renewalNotice(tenant.primaryDomain, renewal, today, scanOn, links(tenant.id, to), props.agentName, to, stale)
        val facts = BriefingFacts.withoutFigures(
            tenant.primaryDomain, tenant.currency, tenant.planType, renewal, scanOn ?: today, job.thresholdDays, ChronoUnit.DAYS.between(today, renewal),
        )
        return result(
            messages.enqueue(
                tenantId = tenant.id, routineKind = RoutineKind.RENEWAL_COUNTDOWN, periodKey = periodKey, scanJobId = job.id,
                recipient = to, messageId = messageId(), subject = email.subject, facts = facts, text = email.text, html = email.html,
                writtenBy = WrittenBy.TEMPLATE, proposalIds = emptyList(), sample = false,
            ),
        )
    }

    private fun result(id: UUID?): ComposeResult = id?.let { ComposeResult.Queued(it) } ?: ComposeResult.AlreadyQueued

    private fun inputsFor(tenant: Tenant, job: ScanJob, sample: Boolean): BriefingInputs? {
        val reading = savings.read(tenant, job)
        val summary = reading.summary ?: return null
        val now = clock.instant()
        val today = now.atZone(tenant.timeZone).toLocalDate()
        val hidden = gates.hiddenKinds(tenant)
        val open = SettingsVisibility.proposals(proposals.open(tenant.id, now, today), hidden)
        return BriefingInputs(
            primaryDomain = tenant.primaryDomain,
            planType = tenant.planType,
            renewalDate = tenant.renewalDate,
            summary = summary,
            scanStartedAt = job.startedAt ?: return null,
            thresholdDays = job.thresholdDays,
            zone = tenant.timeZone,
            // Unresolved only: the facts' ignored-idle count trusts that.
            openFindings = SettingsVisibility.findings(findings.open(tenant.id), hidden),
            openProposals = open,
            addOnReleaseIds = addOnIds(tenant.id, open),
            skuNames = results.skuNames(tenant.id, job.id),
            createdThisScan = SettingsVisibility.findings(findings.createdByScan(tenant.id, job.id), hidden),
            // Only when the latest change ends at this very scan: otherwise it is not "what just changed".
            latestChange = history.history(tenant.id).latestChange?.takeIf { it.to.jobId == job.id },
            today = today,
            now = now,
            sample = sample,
            degradedSeats = reading.judgedOnIncompleteEvidence,
            ignoredSeats = contexts.ignoredSeats(tenant.id),
            ignoredKinds = contexts.ignoredKinds(tenant.id),
            adminLog = adminLogFacts(tenant, job),
            // Ruling 459: the one sample nobody asked for carries no account warning.
            flagged = if (sample) BriefingFlagged.NONE else flaggedFacts(tenant, job),
            drive = driveFacts(tenant, job),
            // Ruling 911: the sample nobody asked for carries no alert line.
            alerts = if (sample) BriefingAlerts.NONE else alertFacts(tenant, job),
        )
    }

    /** Alert center spec §5.2: optional as the admin log is (ruling 271); a failure reading it leaves the part out. */
    private fun alertFacts(tenant: Tenant, job: ScanJob): BriefingAlerts = try {
        alertCenter?.facts(tenant, job) ?: BriefingAlerts.NONE
    } catch (e: Exception) {
        log.warn("alert center briefing facts could not be read for tenant {}: {}", tenant.id, e.javaClass.name)
        BriefingAlerts.NONE
    }

    /** Drive sharing spec §6.3: optional as the admin log is (ruling 271); a failure reading it leaves the part out. */
    private fun driveFacts(tenant: Tenant, job: ScanJob): BriefingDrive = try {
        drive.facts(tenant, job)
    } catch (e: Exception) {
        log.warn("Drive sharing briefing facts could not be read for tenant {}: {}", tenant.id, e.javaClass.name)
        BriefingDrive.NONE
    }

    /** Spec 2026-11-20 §4.2: optional as the admin log is (ruling 271); a failure reading it leaves the part out. */
    private fun flaggedFacts(tenant: Tenant, job: ScanJob): BriefingFlagged = try {
        adminLogs.flagged(tenant, job)
    } catch (e: Exception) {
        log.warn("Google flagged briefing facts could not be read for tenant {}: {}", tenant.id, e.javaClass.name)
        BriefingFlagged.NONE
    }

    /** Ruling 271: the admin log is optional to the briefing (and so to Home); a failure reading it leaves its part out. */
    private fun adminLogFacts(tenant: Tenant, job: ScanJob): BriefingAdminLog = try {
        adminLogs.briefing(tenant, job)
    } catch (e: Exception) {
        log.warn("Admin log briefing facts could not be read for tenant {}: {}", tenant.id, e.javaClass.name)
        BriefingAdminLog.NONE
    }

    /** Seat addresses for the proposal lines, only when the admin allowed names in email, and never in a sample (spec §3.6, §3.7). */
    private fun labels(tenant: Tenant, inputs: BriefingInputs, facts: BriefingFacts, sample: Boolean): Map<UUID, String> {
        if (sample || !tenant.namesInEmail || facts.proposals.isEmpty()) return emptyMap()
        val emails = seats.emails(tenant.id)
        val subjects = inputs.openProposals.associate { it.id to it.subjectId }
        return facts.proposals.mapNotNull { p -> subjects[p.id]?.let(emails::get)?.let { p.id to it } }.toMap()
    }

    /** Spec §5.6: the scheduled rows' addresses, on the same terms as the proposal lines' ([labels]); never in the facts. */
    private fun scheduledLabels(tenant: Tenant, inputs: BriefingInputs, facts: BriefingFacts, sample: Boolean): Map<UUID, String> {
        if (sample || !tenant.namesInEmail || facts.scheduled.rows.isEmpty()) return emptyMap()
        val emails = seats.emails(tenant.id)
        val subjects = inputs.scheduled.associate { it.id to it.subjectId }
        return facts.scheduled.rows.mapNotNull { r -> subjects[r.id]?.let(emails::get)?.let { r.id to it } }.toMap()
    }

    private fun linkUrl(token: String) = props.appBaseUrl.trimEnd('/') + "/agent/a?t=" + URLEncoder.encode(token, StandardCharsets.UTF_8)

    /** Ruling 197: which of [rows] are add-on releases, from the findings they rest on. */
    private fun addOnIds(tenantId: UUID, rows: List<Proposal>): Set<UUID> {
        val releases = rows.filter { it.kind == ProposalKind.RELEASE_LICENCE }
        if (releases.isEmpty()) return emptySet()
        return AddOnRelease.ids(releases, findings.byIds(tenantId, releases.flatMap { it.findingIds }.toSet()))
    }

    /** The batch's monthly figure: null unless every proposal in it is priced in the tenant's own currency. */

    private fun batchFigure(ids: List<UUID>, inputs: BriefingInputs, tenant: Tenant): Long? {
        val chosen = inputs.openProposals.filter { it.id in ids }
        if (chosen.any { it.monthlyMinor == null || it.currency != tenant.currency }) return null
        return chosen.sumOf { it.monthlyMinor!! }
    }

    private fun links(tenantId: UUID, recipient: String): BriefingEmail.Links {
        val base = props.appBaseUrl.trimEnd('/')
        return BriefingEmail.Links(
            home = "$base/home",
            proposal = { id -> "$base/p/$id" },
            unsubscribe = unsubscribeUrl(tenantId, recipient),
            settings = "$base/settings",
        )
    }

    /** The footer's links for an email that is not a briefing (the same-day alert, admin-log poll spec §4.3). */
    fun emailLinks(tenantId: UUID, recipient: String): BriefingEmail.Links = links(tenantId, recipient.trim().lowercase())

    /** The link in the body and in the `List-Unsubscribe` header; the token is deterministic, so both agree. */
    fun unsubscribeUrl(tenantId: UUID, recipient: String): String =
        props.appBaseUrl.trimEnd('/') + "/agent/unsubscribe?t=" +
            URLEncoder.encode(tokens.issue(tenantId, recipient.trim().lowercase()), StandardCharsets.UTF_8)

    companion object {
        private val log = org.slf4j.LoggerFactory.getLogger(BriefingComposer::class.java)

        /** The most licences one email's approve-all link covers. */
        const val MAX_BATCH = 50

        fun pausedPeriod(jobId: UUID) = "paused|$jobId"
    }

    /** RFC 5322 `Message-ID`, ours: a later reply's `In-Reply-To` names it (spec §3.5). */
    private fun messageId(): String = "<${UUID.randomUUID()}@${props.from.substringAfter('@').ifBlank { "agent.invalid" }}>"
}
