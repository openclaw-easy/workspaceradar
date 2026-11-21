package com.licencereclaim.api

import com.licencereclaim.agent.ActionOutcome
import com.licencereclaim.agent.AddOnRelease
import com.licencereclaim.agent.ActionRecord
import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.agent.AgentTokens
import com.licencereclaim.agent.ApproveOutcome
import com.licencereclaim.agent.BriefingEmail
import com.licencereclaim.agent.DecisionChannel
import com.licencereclaim.agent.Finding
import com.licencereclaim.agent.LinkClaim
import com.licencereclaim.agent.LinkTarget
import com.licencereclaim.agent.Proposal
import com.licencereclaim.agent.ProposalDecision
import com.licencereclaim.agent.ProposalDecisionService
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.ProposalOutcome
import com.licencereclaim.agent.ProposalState
import com.licencereclaim.agent.Realisable
import com.licencereclaim.agent.approvableByLink
import com.licencereclaim.api.AgentPages.esc
import com.licencereclaim.api.AgentPages.page
import com.licencereclaim.money.MoneyText
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.AgentMessageRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.QueuedMessage
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.savings.SavingsLabels
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The confirm page a weekly briefing links each approvable proposal to, and its "approve all" line
 * (step 3 spec §2.3). Signed out: the signed token ([AgentTokens.readLink]) is the authority, the
 * decider is the recipient of the message it came in, read from that row on use.
 *
 *  - `GET` only reads, because mail scanners follow links: it never reaches a decision method.
 *  - `POST` (a same-origin form; [com.licencereclaim.config.SameOriginWriteFilter] refuses a
 *    cross-site one) approves or declines through [ProposalDecisionService], so every gate there
 *    applies unchanged: paid, actions on, still proposed, not expired, and the recipient still the
 *    connected admin. The page adds its own in front, in this order on both verbs: agent and
 *    actions on, the signature, the link's 14 days, the message (and that it is the token's
 *    tenant's), names in email still on, and the proposal being one that message carried.
 *
 * A link whose recipient is no longer the connected admin reads and decides nothing (ruling 7).
 *
 * An approval from here is always immediate (scheduled actions spec §5.7, ruling 616): the page offers no date. A proposal
 * scheduled in the app since the email went says so, "Already approved for {date}", and the batch reports it as not approved.
 *
 * Nothing here logs a seat's or the recipient's address.
 */
@RestController
class AgentLinkController(
    private val props: AgentProperties,
    private val messages: AgentMessageRepository,
    private val tenants: TenantRepository,
    private val proposals: ProposalRepository,
    private val seats: SeatRepository,
    private val results: ScanResultRepository,
    private val findings: FindingRepository,
    private val actions: ActionRepository,
    private val decisions: ProposalDecisionService,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(AgentLinkController::class.java)
    private val tokens by lazy { AgentTokens(props.linkKey) }

    /** A link that passed every check in front of the decision: the message it came in and the tenant as it is now. */
    private data class Link(val token: String, val claim: LinkClaim, val message: QueuedMessage, val tenant: Tenant)

    private sealed interface Checked {
        data class Ok(val link: Link) : Checked
        /** [why] is for the log; [claim] when the signature verified. */
        data class Refused(val response: ResponseEntity<String>, val why: String, val claim: LinkClaim?) : Checked
    }

    @GetMapping("/agent/a", produces = [MediaType.TEXT_HTML_VALUE])
    fun show(@RequestParam(name = "t", required = false) token: String?): ResponseEntity<String> {
        val link = when (val c = check(token, post = false)) {
            is Checked.Refused -> return c.response
            is Checked.Ok -> c.link
        }
        return when (val target = link.claim.target) {
            is LinkTarget.One -> showOne(link, target.proposalId)
            LinkTarget.Batch -> showBatch(link)
        }
    }

    @PostMapping("/agent/a", produces = [MediaType.TEXT_HTML_VALUE])
    fun decide(
        @RequestParam(name = "t", required = false) token: String?,
        @RequestParam(name = "decision", required = false) decision: String?,
    ): ResponseEntity<String> {
        val (response, outcome, claim) = when (val c = check(token, post = true)) {
            is Checked.Refused -> Triple(c.response, c.why, c.claim)
            is Checked.Ok -> {
                val (r, o) = act(c.link, decision)
                Triple(r, o, c.link.claim)
            }
        }
        log.info(
            "confirm link: tenant {} message {} target {} decision {}: {}",
            claim?.tenantId, claim?.messageId, claim?.target?.let(::wire), decision?.takeIf { it == "APPROVE" || it == "DECLINE" } ?: "OTHER", outcome,
        )
        return response
    }

    /**
     * The checks in front of any read or decision, in the order the spec gives, then (ruling 7) that the message's recipient is
     * still the connected admin: a former admin's link reads nothing. [post] picks the refusal's words: the click names the
     * address the link was sent to, as the spec says; a GET, which anyone holding the link can make, names nobody.
     */
    private fun check(token: String?, post: Boolean): Checked {
        if (!props.enabled || !props.actionsEnabled) return Checked.Refused(AgentPages.notFound(), "OFF", null)
        val claim = token?.let(tokens::readLink) ?: return Checked.Refused(invalid(), "BAD_TOKEN", null)
        if (claim.expires.isBefore(clock.instant())) return Checked.Refused(expired(), "LINK_EXPIRED", claim)
        val message = messages.findById(claim.messageId)?.takeIf { it.tenantId == claim.tenantId }
            ?: return Checked.Refused(invalid(), "NO_MESSAGE", claim)
        val tenant = tenants.find(claim.tenantId) ?: return Checked.Refused(invalid(), "NO_TENANT", claim)
        if (!tenant.namesInEmail) return Checked.Refused(decideInApp(), "NAMES_OFF", claim)
        val carried = when (val target = claim.target) {
            is LinkTarget.One -> target.proposalId in message.proposalIds
            LinkTarget.Batch -> message.batchProposalIds.isNotEmpty()
        }
        if (!carried) return Checked.Refused(invalid(), "NOT_IN_MESSAGE", claim)
        if (decisions.isReplaced(tenant, message.recipient)) {
            return Checked.Refused(if (post) replacedAdmin(message.recipient) else replacedAdminQuiet(), ProposalDecisionService.SIGN_IN_AGAIN, claim)
        }
        return Checked.Ok(Link(token, claim, message, tenant))
    }

    // ---- GET: reads only ----

    private fun showOne(link: Link, id: UUID): ResponseEntity<String> {
        val p = linkable(link, id) ?: return invalid()
        val now = clock.instant()
        val seen = Seen.of(this, link.tenant)
        if (!open(p, now)) {
            scheduledFor(p)?.let { return alreadyScheduled(seen, p, it) }
            return ok(page(closedTitle(p, now), seen.block(p) + closedWords(link.tenant, p, now) + HOME))
        }
        return ok(
            page(
                "Release this licence?",
                seen.block(p) + "<p>You can undo this in the app for 14 days.</p>" +
                    form(link.token, "<button type=\"submit\" name=\"decision\" value=\"APPROVE\">Release this licence</button> " +
                        "<button type=\"submit\" name=\"decision\" value=\"DECLINE\">Not this one</button>") + HOME,
            ),
        )
    }

    private fun showBatch(link: Link): ResponseEntity<String> {
        val now = clock.instant()
        val (open, closed) = batch(link, now)
        val seen = Seen.of(this, link.tenant)
        val decided = alreadyDecided(seen, link.tenant, closed, now)
        if (open.isEmpty()) return ok(page("Nothing left to approve", "<p>Every licence this link covered is already decided.</p>$decided$HOME"))
        val n = open.size
        val title = if (n == 1) "Release this licence?" else "Release these $n licences?"
        val button = if (n == 1) "Release this licence" else "Release these $n licences"
        return ok(
            page(
                title,
                "<ul>" + open.joinToString("") { "<li>${seen.line(it)}</li>" } + "</ul>" + total(link.tenant, open, seen) +
                    "<p>You can undo each in the app for 14 days.</p>" +
                    form(link.token, "<button type=\"submit\" name=\"decision\" value=\"APPROVE\">${esc(button)}</button>") +
                    decided + HOME,
            ),
        )
    }

    // ---- POST: the click ----

    /** The page and, for the log, what happened. */
    private fun act(link: Link, decision: String?): Pair<ResponseEntity<String>, String> {
        val d = when (decision) {
            "APPROVE" -> ProposalDecision.APPROVE
            "DECLINE" -> ProposalDecision.DECLINE
            else -> return invalid() to "BAD_DECISION"
        }
        return when (val target = link.claim.target) {
            is LinkTarget.One -> actOne(link, target.proposalId, d)
            LinkTarget.Batch -> if (d == ProposalDecision.APPROVE) approveBatch(link) else invalid() to "BAD_DECISION"
        }
    }

    private fun actOne(link: Link, id: UUID, d: ProposalDecision): Pair<ResponseEntity<String>, String> {
        val p = linkable(link, id) ?: return invalid() to "NOT_LINKABLE"
        val by = link.message.recipient
        if (d == ProposalDecision.APPROVE) {
            return when (val o = decisions.approve(link.tenant, p.id, by, DecisionChannel.SIGNED_LINK)) {
                is ApproveOutcome.Approved -> approved(link, "Approved. I'm releasing it now; you can undo it in the app for 14 days.", "") to "APPROVED"
                ApproveOutcome.PaidFeature -> paid() to "PAID_FEATURE"
                ApproveOutcome.NotFound -> invalid() to "NOT_FOUND"
                is ApproveOutcome.Refused -> refusedOne(link, p.id, o.reason) to o.reason
            }
        }
        // decide() refuses a decider who is no longer the connected admin on this channel, under the tenant lock.
        return when (val o = decisions.decide(link.tenant, p.id, ProposalDecision.DECLINE, null, 0, false, by, DecisionChannel.SIGNED_LINK)) {
            ProposalOutcome.Done -> ok(page("Declined", Seen.of(this, link.tenant).block(p) + "<p>Declined. Nothing changes in Google Workspace.</p>$HOME")) to "DECLINED"
            is ProposalOutcome.Refused -> refusedOne(link, p.id, o.reason) to o.reason
            ProposalOutcome.NotFound, is ProposalOutcome.Created -> invalid() to "NOT_FOUND"
        }
    }

    private fun refusedOne(link: Link, id: UUID, reason: String): ResponseEntity<String> {
        val p = proposals.find(link.tenant.id, id) ?: return invalid()
        val now = clock.instant()
        return when (reason) {
            ProposalDecisionService.SIGN_IN_AGAIN -> replacedAdmin(link.message.recipient)
            ProposalDecisionService.ALREADY_DECIDED, ProposalDecisionService.EXPIRED -> scheduledFor(p)?.let { alreadyScheduled(Seen.of(this, link.tenant), p, it) } ?:
                ok(page(if (reason == ProposalDecisionService.EXPIRED) "This proposal has expired" else "Already decided", Seen.of(this, link.tenant).block(p) + closedWords(link.tenant, p, now) + HOME))
            else -> decideInApp()
        }
    }

    /** Runs once over what is still open of the frozen list; reports per seat what was approved, refused and already decided. */
    private fun approveBatch(link: Link): Pair<ResponseEntity<String>, String> {
        val now = clock.instant()
        val (open, decided) = batch(link, now)
        if (open.isEmpty()) return showBatch(link) to "NOTHING_OPEN"
        // Spec §5.7: a row scheduled in the app since the email went is reported as not approved, with its date.
        val (scheduled, closed) = decided.partition { scheduledFor(it) != null }
        val r = decisions.approveAll(link.tenant, open.map { it.id }, link.message.recipient, DecisionChannel.SIGNED_LINK)
            ?: return paid() to "PAID_FEATURE"
        if (r.approved.isEmpty() && r.refused.all { it.second == ProposalDecisionService.SIGN_IN_AGAIN }) {
            return replacedAdmin(link.message.recipient) to ProposalDecisionService.SIGN_IN_AGAIN
        }
        val seen = Seen.of(this, link.tenant)
        val byId = open.associateBy { it.id }
        val approved = r.approved.mapNotNull { byId[it] }
        val body = StringBuilder()
        if (approved.isNotEmpty()) {
            val them = if (approved.size == 1) "it" else "them"
            body.append("<p>Approved. I'm releasing $them now; you can undo each in the app for 14 days.</p><ul>")
            approved.forEach { body.append("<li>${seen.line(it)}</li>") }
            body.append("</ul>")
        }
        if (r.refused.isNotEmpty() || scheduled.isNotEmpty()) {
            body.append("<h2 style=\"font-size:1.1rem\">Not approved</h2><ul>")
            r.refused.forEach { (id, reason) -> body.append("<li>${seen.address(byId[id])} — ${esc(refusedWords(link.tenant, id, reason))}</li>") }
            scheduled.forEach { body.append("<li>${seen.address(it)} — ${esc(scheduledWords(scheduledFor(it)!!))}</li>") }
            body.append("</ul>")
        }
        body.append(alreadyDecided(seen, link.tenant, closed, now)).append(HOME)
        val title = if (approved.isEmpty()) "Nothing approved" else "Approved"
        val response = if (approved.isEmpty()) ok(page(title, body.toString())) else approved(link, null, body.toString())
        return response to "APPROVED ${approved.size}, REFUSED ${r.refused.size + scheduled.size}"
    }

    // ---- what the pages show ----

    /** A proposal of this tenant that a link may act on (a release); null otherwise. */
    private fun linkable(link: Link, id: UUID): Proposal? = proposals.find(link.tenant.id, id)?.takeIf { it.kind.approvableByLink }

    private fun open(p: Proposal, now: Instant) = p.state == ProposalState.PROPOSED && p.expiresAt.isAfter(now)

    /** The date an approval made in the app is scheduled for, while it is still approved and not yet done; null otherwise. */
    private fun scheduledFor(p: Proposal): LocalDate? = p.schedule?.scheduledFor?.takeIf { p.state == ProposalState.APPROVED }

    /** Spec §5.7, verbatim: the date, and where to change it. No button: the page never offers a date (ruling 616). */
    private fun alreadyScheduled(seen: Seen, p: Proposal, date: LocalDate) = ok(
        page("Already approved", seen.block(p) + "<p>${esc("Already approved for ${date.format(SavingsLabels.longDate)}. Change the date in the app.")}</p>$HOME"),
    )

    private fun scheduledWords(date: LocalDate) = "already scheduled for ${date.format(SavingsLabels.longDate)}"

    /** A row the batch could not approve because it was scheduled in the app meanwhile says so with its date (re-read: it changed under us). */
    private fun refusedWords(tenant: Tenant, id: UUID, reason: String): String {
        val date = if (reason == ProposalDecisionService.ALREADY_DECIDED) proposals.find(tenant.id, id)?.let(::scheduledFor) else null
        return date?.let(::scheduledWords) ?: reasonWords(reason)
    }

    /** The batch's frozen list as it stands: still open, and already decided. Ids no longer stored are dropped. */
    private fun batch(link: Link, now: Instant): Pair<List<Proposal>, List<Proposal>> {
        val stored = proposals.byIds(link.tenant.id, link.message.batchProposalIds).associateBy { it.id }
        val listed = link.message.batchProposalIds.distinct().mapNotNull { stored[it] }.filter { it.kind.approvableByLink }
        return listed.partition { open(it, now) }
    }

    /** What the page knows about the tenant's seats, read once per request; each proposal's findings once, when first asked. */
    private class Seen(
        private val emails: Map<UUID, String>, private val skuNames: Map<String, String>, private val tenant: Tenant,
        private val findingsOf: (Proposal) -> List<Finding>,
    ) {
        private val rested = HashMap<UUID, List<Finding>>()
        private fun rested(p: Proposal) = rested.getOrPut(p.id) { findingsOf(p) }
        private fun days(p: Proposal): Int? = rested(p).firstNotNullOfOrNull { it.details["daysInactive"]?.toString()?.toIntOrNull() }

        /** Ruling 197: an add-on release, billed on a plan of its own. */
        fun addOn(p: Proposal): Boolean = AddOnRelease.of(p, rested(p))

        fun address(p: Proposal?): String = esc(p?.subjectId?.let { emails[it] } ?: "a seat no longer in the directory")
        private fun sku(p: Proposal) = p.skuId?.let { esc(skuNames[it] ?: it) }

        /** One line of a list: address, SKU, figure. */
        fun line(p: Proposal) = "<strong>${address(p)}</strong>" + (sku(p)?.let { " — $it" } ?: "") + (figure(p)?.let { " — ${esc(it)}" } ?: "")

        /** The proposal's own page: address and SKU, figure and when it is realisable, days without activity. */
        fun block(p: Proposal): String {
            val d = days(p)
            return "<p><strong>${address(p)}</strong>" + (sku(p)?.let { "<br/>$it" } ?: "") + "</p>" +
                (figure(p)?.let { "<p>Saves ${esc(it)}.</p>" } ?: "") +
                (d?.let { "<p>No activity for $it ${if (it == 1) "day" else "days"}.</p>" } ?: "")
        }

        fun figure(p: Proposal): String? = p.monthlyMinor?.let {
            val addOn = addOn(p)
            val timing = BriefingEmail.timing(p.realisable, addOn) ?: "starting this month".takeIf { p.realisable == Realisable.NOW && !addOn }
            "${MoneyText.grouped(it)} ${p.currency ?: tenant.currency} a month" + (timing?.let { t -> ", $t" } ?: "")
        }

        companion object {
            fun of(c: AgentLinkController, tenant: Tenant) = Seen(
                c.seats.emails(tenant.id), c.results.skuNamesForTenant(tenant.id), tenant,
            ) { p -> c.findings.byIds(tenant.id, p.findingIds) }
        }
    }

    private fun total(tenant: Tenant, open: List<Proposal>, seen: Seen): String {
        val priced = open.filter { it.monthlyMinor != null }
        val currencies = priced.map { it.currency ?: tenant.currency }.distinct()
        if (priced.size < 2 || currencies.size != 1) return ""
        val currency = currencies.single()
        // The single lines' qualifier for the plan declared now (CLAUDE.md Risk 1): a sum is never stated without it.
        val timing = BriefingEmail.planTiming(tenant.planType) ?: "starting this month"
        val addOns = priced.filter(seen::addOn)
        if (addOns.isEmpty()) {
            val sum = "${MoneyText.grouped(priced.sumOf { it.monthlyMinor!! })} $currency a month"
            val which = if (priced.size == open.size) "" else " for the ${priced.size} with a price"
            return "<p>Together: ${esc("$sum$which, $timing")}.</p>"
        }
        // Ruling 197: add-on releases are on plans of their own, so the plan's qualifier covers the Workspace releases only.
        val workspace = (priced - addOns.toSet()).takeIf { it.isNotEmpty() }?.sumOf { it.monthlyMinor!! }
        val words = BriefingEmail.releaseSum(workspace, addOns.sumOf { it.monthlyMinor!! }, addOns.size, currency, timing)
        val which = if (priced.size == open.size) "" else ", for the ${priced.size} with a price"
        return "<p>Together${esc(which)}: ${esc(words)}.</p>"
    }

    private fun alreadyDecided(seen: Seen, tenant: Tenant, closed: List<Proposal>, now: Instant): String =
        if (closed.isEmpty()) "" else "<h2 style=\"font-size:1.1rem\">Already decided</h2><ul>" +
            closed.joinToString("") { "<li>${seen.line(it)} — ${esc(stateWords(tenant, it, now))}</li>" } + "</ul>"

    private fun closedTitle(p: Proposal, now: Instant) = when {
        p.state == ProposalState.DECLINED -> "Declined"
        p.state == ProposalState.EXPIRED || (p.state == ProposalState.PROPOSED && !p.expiresAt.isAfter(now)) -> "This proposal has expired"
        p.state == ProposalState.SKIPPED_CHANGED -> "Skipped"
        else -> "Approved"
    }

    /** The proposal's state in words and, once approved, its latest action's outcome. */
    private fun closedWords(tenant: Tenant, p: Proposal, now: Instant): String {
        val action = if (p.state in RAN) actions.latestForProposal(tenant.id, p.id) else null
        return "<p>${esc(stateWords(tenant, p, now))}</p>" + (action?.let { "<p>${esc(actionWords(tenant, it))}</p>" } ?: "")
    }

    private fun stateWords(tenant: Tenant, p: Proposal, now: Instant): String {
        val on = p.decidedAt?.let { " on " + day(tenant, it) } ?: ""
        val did = when (p.kind) {
            ProposalKind.RELEASE_LICENCE -> "released"
            ProposalKind.SUSPEND_USER -> "suspended"
            ProposalKind.UNSUSPEND_USER -> "unsuspended"
            ProposalKind.REASSIGN_LICENCE -> "licence put back"
            ProposalKind.REVIEW -> "done"
            ProposalKind.TRANSFER_DATA -> "transfer requested"
        }
        return when (p.state) {
            ProposalState.PROPOSED -> if (p.expiresAt.isAfter(now)) "Waiting for your decision." else "Expired."
            ProposalState.APPROVED -> p.schedule?.let { "Approved$on; scheduled for ${it.scheduledFor.format(SavingsLabels.longDate)}." } ?: "Approved$on; waiting to run."
            ProposalState.EXECUTED -> "Approved$on; $did."
            ProposalState.FAILED -> "Approved$on; it did not go through."
            ProposalState.SKIPPED_CHANGED -> if (p.decidedAt != null) "Approved$on; skipped, because the seat changed since the scan." else "Skipped: the seat changed since the scan."
            ProposalState.DECLINED -> "Declined."
            ProposalState.EXPIRED -> "Expired."
        }
    }

    private fun actionWords(tenant: Tenant, a: ActionRecord): String {
        val undone = a.outcome == ActionOutcome.DONE && actions.undoneBy(tenant.id, listOf(a.id)).containsKey(a.id)
        return when {
            undone -> "Google confirmed it, and it has since been undone in the app."
            a.outcome == ActionOutcome.RUNNING -> "Running now."
            a.outcome == ActionOutcome.DONE -> "Google confirmed it" + (a.finishedAt?.let { " on " + day(tenant, it) } ?: "") + "."
            a.outcome == ActionOutcome.FAILED -> "Google refused it; the details are under Activity in the app."
            a.outcome == ActionOutcome.UNKNOWN_OUTCOME -> "Google's answer was unclear, so I'm checking before doing anything more; the details are under Activity in the app."
            else -> "I changed nothing: the seat had changed since the scan."
        }
    }

    private fun reasonWords(reason: String) = when (reason) {
        ProposalDecisionService.ALREADY_DECIDED -> "already decided"
        ProposalDecisionService.EXPIRED -> "expired"
        ProposalDecisionService.NOT_FOUND -> "no longer there"
        ProposalDecisionService.ACTIONS_UNAVAILABLE -> "approving is switched off"
        ProposalDecisionService.SIGN_IN_AGAIN -> "sent to an admin who is no longer connected"
        else -> "not something I can do from a link"
    }

    private fun day(tenant: Tenant, at: Instant) = at.atZone(tenant.timeZone).toLocalDate().format(SavingsLabels.dayMonth)

    private fun form(token: String, buttons: String) =
        "<form method=\"post\" action=\"/agent/a\"><input type=\"hidden\" name=\"t\" value=\"${esc(token)}\"/>$buttons</form>"

    // ---- pages ----

    private fun approved(link: Link, sentence: String?, body: String): ResponseEntity<String> {
        val back = "/agent/a?t=" + URLEncoder.encode(link.token, StandardCharsets.UTF_8)
        val refresh = "<meta http-equiv=\"refresh\" content=\"${esc("5;url=$back")}\"/>"
        return ok(page("Approved", (sentence?.let { "<p>${esc(it)}</p>" } ?: "") + body + (if (sentence != null) HOME else ""), refresh))
    }

    private fun paid() = ok(
        page("Approving needs a paid plan", "<p>Nothing was changed. You can subscribe in <a href=\"/settings\">Settings</a>, then approve from this email or in the app.</p>$HOME"),
    )

    private fun replacedAdmin(recipient: String) = ok(
        page(
            "Sign in to decide",
            "<p>${esc("This link was sent to $recipient, who is no longer the connected admin. Sign in to decide.")}</p>$HOME",
        ),
    )

    /** The GET's refusal for a former admin's link: no seat and no address. */
    private fun replacedAdminQuiet() = ok(page("Sign in to decide", "<p>This link was sent to an earlier admin. Sign in to decide.</p>$HOME"))

    private fun decideInApp() = ok(page("Decide in the app", "<p>This link can't be used to decide. Open the app to see what's waiting.</p>$HOME"))

    private fun invalid() = respond(
        HttpStatus.BAD_REQUEST,
        page("This link doesn't work", "<p>It may have been copied incompletely. Every briefing carries fresh links, and you can decide in the app.</p>$HOME"),
    )

    private fun expired() = respond(HttpStatus.GONE, page("This link has expired", "<p>Links in an email work for 14 days. Decide in the app.</p>$HOME"))

    private fun ok(body: String) = respond(HttpStatus.OK, body)

    /** UTF-8 ([AgentPages.HTML]). Never cached (it names a seat) and never sent on as a referrer (its address carries the token). */
    private fun respond(status: HttpStatus, body: String): ResponseEntity<String> =
        ResponseEntity.status(status).contentType(AgentPages.HTML)
            // No Referrer-Policy of its own: the global same-origin one ([com.licencereclaim.config.SecurityHeadersFilter]) keeps
            // the token out of other sites' logs, and a stricter one makes older browsers send `Origin: null` on the form POST,
            // which SameOriginWriteFilter refuses.
            .header("Cache-Control", "no-store").body(body)

    private fun wire(t: LinkTarget) = when (t) {
        is LinkTarget.One -> t.proposalId.toString()
        LinkTarget.Batch -> "BATCH"
    }

    private companion object {
        const val HOME = "<p><a href=\"/home\">Open the app</a></p>"
        val RAN = setOf(ProposalState.APPROVED, ProposalState.EXECUTED, ProposalState.FAILED, ProposalState.SKIPPED_CHANGED)
    }
}
