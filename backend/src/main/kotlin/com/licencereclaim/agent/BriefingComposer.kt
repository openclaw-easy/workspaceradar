package com.licencereclaim.agent

import com.licencereclaim.persistence.AgentMessageRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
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
import java.util.UUID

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
    private val findings: FindingRepository,
    private val proposals: ProposalRepository,
    private val results: ScanResultRepository,
    private val seats: SeatRepository,
    private val savings: SavingsReader,
    private val history: HistoryService,
    private val briefings: BriefingService,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val tokens by lazy { AgentTokens(props.linkKey) }

    /** The briefing's facts for [job], or null when the scan has no savings figure to speak from. */
    fun factsFor(tenant: Tenant, job: ScanJob, sample: Boolean): BriefingFacts? =
        inputsFor(tenant, job, sample)?.let(BriefingFactsBuilder::build)

    /** Queues the email; the new message's id, or null when this period already has one (or there is nothing to say from). */
    fun compose(tenant: Tenant, job: ScanJob, routine: RoutineKind, periodKey: String, recipient: String, sample: Boolean): UUID? {
        val to = recipient.trim().lowercase()
        val inputs = inputsFor(tenant, job, sample) ?: return null
        val facts = BriefingFactsBuilder.build(inputs)
        val stored = briefings.textFor(tenant, job, facts)
        val email = BriefingEmail.render(facts, stored.text, labels(tenant, inputs, facts, sample), links(tenant, to), props.agentName, to, routine)
        return messages.enqueue(
            tenantId = tenant.id, routineKind = routine, periodKey = periodKey, scanJobId = job.id, recipient = to,
            messageId = messageId(), subject = email.subject, facts = facts, text = email.text, html = email.html,
            writtenBy = stored.writtenBy, proposalIds = facts.proposals.map { it.id }, sample = sample,
        )
    }

    private fun inputsFor(tenant: Tenant, job: ScanJob, sample: Boolean): BriefingInputs? {
        val summary = savings.read(tenant, job).summary ?: return null
        val now = clock.instant()
        val today = now.atZone(tenant.timeZone).toLocalDate()
        return BriefingInputs(
            primaryDomain = tenant.primaryDomain,
            planType = tenant.planType,
            renewalDate = tenant.renewalDate,
            summary = summary,
            scanStartedAt = job.startedAt ?: return null,
            thresholdDays = job.thresholdDays,
            zone = tenant.timeZone,
            // Unresolved only: the facts' ignored-idle count trusts that.
            openFindings = findings.open(tenant.id),
            openProposals = proposals.open(tenant.id, now, today),
            skuNames = results.skuNames(tenant.id, job.id),
            createdThisScan = findings.createdByScan(tenant.id, job.id),
            // Only when the latest change ends at this very scan: otherwise it is not "what just changed".
            latestChange = history.history(tenant.id).latestChange?.takeIf { it.to.jobId == job.id },
            today = today,
            sample = sample,
        )
    }

    /** Seat addresses for the proposal lines, only when the admin allowed names in email, and never in a sample (spec §3.6, §3.7). */
    private fun labels(tenant: Tenant, inputs: BriefingInputs, facts: BriefingFacts, sample: Boolean): Map<UUID, String> {
        if (sample || !tenant.namesInEmail || facts.proposals.isEmpty()) return emptyMap()
        val emails = seats.emails(tenant.id)
        val subjects = inputs.openProposals.associate { it.id to it.subjectId }
        return facts.proposals.mapNotNull { p -> subjects[p.id]?.let(emails::get)?.let { p.id to it } }.toMap()
    }

    private fun links(tenant: Tenant, recipient: String): BriefingEmail.Links {
        val base = props.appBaseUrl.trimEnd('/')
        return BriefingEmail.Links(
            home = "$base/home",
            proposal = { id -> "$base/p/$id" },
            unsubscribe = unsubscribeUrl(tenant.id, recipient),
            settings = "$base/settings",
        )
    }

    /** The link in the body and in the `List-Unsubscribe` header; the token is deterministic, so both agree. */
    fun unsubscribeUrl(tenantId: UUID, recipient: String): String =
        props.appBaseUrl.trimEnd('/') + "/agent/unsubscribe?t=" +
            URLEncoder.encode(tokens.issue(tenantId, recipient.trim().lowercase()), StandardCharsets.UTF_8)

    /** RFC 5322 `Message-ID`, ours: a later reply's `In-Reply-To` names it (spec §3.5). */
    private fun messageId(): String = "<${UUID.randomUUID()}@${props.from.substringAfter('@').ifBlank { "agent.invalid" }}>"
}
