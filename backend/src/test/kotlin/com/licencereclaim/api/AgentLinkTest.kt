package com.licencereclaim.api

import com.licencereclaim.agent.AGENT_TEST_KEY
import com.licencereclaim.agent.ActionRunner
import com.licencereclaim.agent.ActionsTestBase
import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.agent.AgentTokens
import com.licencereclaim.agent.BriefingComposer
import com.licencereclaim.agent.DecisionChannel
import com.licencereclaim.agent.FakeWriterConfig
import com.licencereclaim.agent.LinkClaim
import com.licencereclaim.agent.LinkTarget
import com.licencereclaim.agent.ProposalContexts
import com.licencereclaim.agent.ProposalDecision
import com.licencereclaim.agent.ProposalDecisionService
import com.licencereclaim.agent.FindingCandidate
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.ProposalText
import com.licencereclaim.agent.ProposalCandidate
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.ProposalOutcome
import com.licencereclaim.agent.Realisable
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.agent.ProposalState
import com.licencereclaim.agent.RoutineKind
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.write.FakeGoogleWorkspaceWriter
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.AgentMessageRepository
import com.licencereclaim.persistence.AgentPreferenceRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** The signed confirm page a briefing email links to (step 3 spec §2.3): GET only reads, the button decides through every approval gate. */
class AgentLinkTest : ActionsTestBase() {
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var proposalsRepo: ProposalRepository
    @Autowired lateinit var composer: BriefingComposer
    @Autowired lateinit var decisions: ProposalDecisionService
    @Autowired lateinit var messages: AgentMessageRepository
    @Autowired lateinit var props: AgentProperties
    @Autowired lateinit var findingRepo: FindingRepository
    @Autowired lateinit var prefs: AgentPreferenceRepository
    @Autowired lateinit var contexts: ProposalContexts
    @Autowired lateinit var runner: ActionRunner
    @Autowired lateinit var actionRepo: ActionRepository

    private val tokens = AgentTokens(AGENT_TEST_KEY)

    private data class Staged(val tenantId: UUID, val messageId: UUID, val recipient: String, val text: String)

    /** A names-on tenant, scanned, with a weekly briefing queued by the real composer; [beforeCompose] runs between the two. */
    private fun staged(tag: String, beforeCompose: (UUID) -> Unit = {}): Staged {
        seedPrices()
        val recipient = "admin@link-$tag.test"
        val tenant = tenants.create("C-link-$tag", "link-$tag.test")
        credentials.save(tenant.id, recipient, "refresh-$tag", OAuthScopes.SENSITIVE)
        tenants.setNamesInEmail(tenant.id, true, recipient)
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        beforeCompose(tenant.id)
        jdbc.sql("delete from agent_message where tenant_id = ?").param(tenant.id).update()
        composer.compose(tenants.find(tenant.id)!!, jobs.latestFinished(tenant.id)!!, RoutineKind.WEEKLY_BRIEFING, "2026-W45", recipient, sample = false)
        val row = jdbc.sql("select id, rendered_text from agent_message where tenant_id = ?").param(tenant.id).query().listOfRows().single()
        writer.reset()
        return Staged(tenant.id, row["id"] as UUID, recipient, row["rendered_text"] as String)
    }

    /** The tokens the email text carries, as the recipient's mail client would follow them. */
    private fun linksIn(text: String): List<Pair<String, LinkClaim>> =
        Regex("agent/a\\?t=([^\\s\"&]+)").findAll(text)
            .map { URLDecoder.decode(it.groupValues[1], StandardCharsets.UTF_8) }
            .map { it to tokens.readLink(it)!! }.toList()

    private fun oneLink(s: Staged): Pair<String, UUID> =
        linksIn(s.text).first { it.second.target is LinkTarget.One }.let { (t, c) -> t to (c.target as LinkTarget.One).proposalId }

    private fun batchLink(s: Staged): String = linksIn(s.text).single { it.second.target == LinkTarget.Batch }.first

    private fun address(tenantId: UUID, proposalId: UUID): String =
        seats.emails(tenantId)[proposalsRepo.find(tenantId, proposalId)!!.subjectId]!!

    private fun state(tenantId: UUID, id: UUID) = proposalsRepo.find(tenantId, id)!!.state

    private fun get(token: String?): ResultActionsDsl = mockMvc.get("/agent/a") { if (token != null) param("t", token) }

    private fun post(token: String?, decision: String = "APPROVE", crossSite: Boolean = false): ResultActionsDsl = mockMvc.post("/agent/a") {
        if (token != null) param("t", token)
        param("decision", decision)
        if (crossSite) header("Sec-Fetch-Site", "cross-site")
    }

    private fun ResultActionsDsl.body(): String = andReturn().response.contentAsString

    @Test
    fun `GET shows the seat and changes nothing`() {
        val s = staged("get")
        val (token, id) = oneLink(s)
        repeat(3) {
            val page = get(token).andExpect { status { isOk() } }
                .andExpect { content { contentType("text/html;charset=UTF-8") } }
                .andExpect { header { string("Cache-Control", "no-store") } }.body()
            assertThat(page).contains(address(s.tenantId, id)).contains("Release this licence").contains("Not this one")
                .contains("You can undo this in the app for 14 days.").contains("No activity for ").contains("href=\"/home\"")
                .contains("<meta name=\"robots\" content=\"noindex\"/>").contains("<meta name=\"color-scheme\" content=\"light dark\"/>")
                .contains("<form method=\"post\" action=\"/agent/a\">")
        }
        assertThat(state(s.tenantId, id)).isEqualTo(ProposalState.PROPOSED)
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `the page sends one Referrer-Policy, the app's same-origin, on GET and on POST`() {
        val s = staged("referrer")
        val (token, _) = oneLink(s)
        for (r in listOf(get(token), post(token, "DECLINE"))) {
            assertThat(r.andReturn().response.getHeaders("Referrer-Policy")).containsExactly("same-origin")
        }
    }

    @Test
    fun `the batch page's total carries the plan's qualifier, as each line does`() {
        val s = staged("together")
        val token = batchLink(s)
        val tenantId = s.tenantId
        tenants.updatePlan(tenantId, com.licencereclaim.savings.PlanType.FLEXIBLE, null)
        assertThat(get(token).body()).containsPattern("Together: [\\d.,]+ EUR a month, starting this month\\.")
        tenants.updatePlan(tenantId, com.licencereclaim.savings.PlanType.ANNUAL_COMMITMENT, java.time.LocalDate.of(2027, 3, 1))
        assertThat(get(token).body()).containsPattern("Together: [\\d.,]+ EUR a month, at renewal if you renew for fewer licences\\.")
        tenants.updatePlan(tenantId, com.licencereclaim.savings.PlanType.UNKNOWN, null)
        assertThat(get(token).body()).containsPattern("Together: [\\d.,]+ EUR a month, if you(&#39;|')re on the Flexible plan\\.")
    }

    /** An open add-on release (ruling 194) on the tenant's first seat, resting on its own ADDON_ON_IDLE_SEAT finding. */
    private fun addOnRelease(tenantId: UUID, minor: Long): UUID {
        val job = jobs.latestFinished(tenantId)!!
        val currency = tenants.find(tenantId)!!.currency
        val seat = seats.emails(tenantId).keys.first()
        val candidate = FindingCandidate(
            FindingKind.ADDON_ON_IDLE_SEAT, SubjectType.SEAT, seat, "1010380002", minor, currency, PriceProvenance.ADMIN_DECLARED, Confidence.HIGH,
            mapOf("productId" to "101038", "holder" to "DORMANT", "daysInactive" to 97),
        )
        findingRepo.reconcile(tenantId, job.id, Instant.now(), listOf(candidate), findingRepo.open(tenantId).map { it.key }.toSet())
        val f = findingRepo.open(tenantId).single { it.kind == FindingKind.ADDON_ON_IDLE_SEAT }
        val release = ProposalCandidate(
            ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat, "1010380002", listOf(f.id), minor, currency, PriceProvenance.ADMIN_DECLARED,
            Realisable.UNKNOWN_PLAN, ProposalText.addOnRelease("DORMANT", "97", "AppSheet Enterprise Standard", minor, currency),
        )
        val now = Instant.now()
        return proposalsRepo.insertAll(tenantId, listOf(release), now, now.plusSeconds(86_400)).single()
    }

    private fun together(body: String) = Regex("<p>Together: ([^<]+)\\.</p>").find(body)?.groupValues?.get(1)

    // Ruling 197: an add-on is its own subscription, so the confirm page states it apart from the plan's total and in its own terms.
    @Test
    fun `the batch page states add-on releases apart from the plan's total, and a Workspace-only total as before`() {
        val s = staged("together-addon")
        val token = batchLink(s)
        tenants.updatePlan(s.tenantId, PlanType.FLEXIBLE, null)
        val flexible = together(get(token).body())!!
        tenants.updatePlan(s.tenantId, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 3, 1))
        val annual = together(get(token).body())!!
        assertThat(flexible).matches("[\\d.,]+ EUR a month, starting this month")
        assertThat(annual).matches("[\\d.,]+ EUR a month, at renewal if you renew for fewer licences")

        val id = addOnRelease(s.tenantId, 1000)
        jdbc.sql("update agent_message set batch_proposal_ids = array_append(batch_proposal_ids, ?) where id = ?").params(id, s.messageId).update()
        tenants.updatePlan(s.tenantId, PlanType.FLEXIBLE, null)
        val flexPage = get(token).body()
        assertThat(together(flexPage)).isEqualTo("$flexible, plus 10.00 EUR a month on an add-on, if it is billed flexibly")
        assertThat(flexPage).contains("10.00 EUR a month, if the add-on is billed flexibly</li>").doesNotContain("10.00 EUR a month, starting this month")
        tenants.updatePlan(s.tenantId, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 3, 1))
        val annualPage = get(token).body()
        assertThat(together(annualPage)).isEqualTo("$annual, plus 10.00 EUR a month on an add-on, if it is billed flexibly")
        assertThat(annualPage).contains("10.00 EUR a month, if the add-on is billed flexibly</li>").doesNotContain("10.00 EUR a month, at renewal")
    }

    @Test
    fun `an add-on release's own page states the add-on's terms, never the Workspace plan's`() {
        val s = staged("one-addon")
        val id = addOnRelease(s.tenantId, 1000)
        jdbc.sql("update agent_message set proposal_ids = array_append(proposal_ids, ?) where id = ?").params(id, s.messageId).update()
        val token = tokens.issueLink(s.tenantId, s.messageId, LinkTarget.One(id), Instant.now().plusSeconds(3600))
        for ((plan, renewal) in listOf(PlanType.FLEXIBLE to null, PlanType.ANNUAL_COMMITMENT to LocalDate.of(2027, 3, 1), PlanType.UNKNOWN to null)) {
            tenants.updatePlan(s.tenantId, plan, renewal)
            assertThat(get(token).body()).describedAs(plan.name).contains("<p>Saves 10.00 EUR a month, if the add-on is billed flexibly.</p>")
                .doesNotContain("Flexible plan").doesNotContain("starting this month")
        }
    }

    @Test
    fun `the email states an add-on release in its own terms, and the batch line sums it apart`() {
        var addOn: UUID? = null
        val s = staged("email-addon") { tenantId ->
            tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 3, 1))
            // The biggest figure, so the email lists it and the batch takes it.
            addOn = addOnRelease(tenantId, 99_900)
        }
        assertThat(s.text).contains("(999.00 EUR a month, if the add-on is billed flexibly)")
        val batch = s.text.lines().single { it.startsWith("Approve all ") }
        assertThat(batch).matches(
            "Approve all \\d+ licence releases \\([\\d.,]+ EUR a month, at renewal if you renew for fewer licences, plus 999\\.00 EUR a month on an add-on, if it is billed flexibly\\)",
        )
        assertThat(messages.findById(s.messageId)!!.batchProposalIds).contains(addOn)
    }

    @Test
    fun `POST approve releases the licence through the executor`() {
        val s = staged("approve")
        val (token, id) = oneLink(s)
        val page = post(token).andExpect { status { isOk() } }.body()
        assertThat(page).contains("Approved. I'm releasing it now; you can undo it in the app for 14 days.")
            .contains("<meta http-equiv=\"refresh\" content=\"5;url=/agent/a?t=")
        val p = proposalsRepo.find(s.tenantId, id)!!
        assertThat(p.state).isEqualTo(ProposalState.EXECUTED)
        assertThat(p.decidedVia).isEqualTo(DecisionChannel.SIGNED_LINK)
        assertThat(p.decidedBy).isEqualTo(s.recipient)
        assertThat(writer.writes).hasSize(1)
        // The page the refresh lands on says what happened.
        assertThat(get(token).andExpect { status { isOk() } }.body()).contains("released").doesNotContain("Release this licence")
    }

    @Test
    fun `POST decline declines`() {
        val s = staged("decline")
        val (token, id) = oneLink(s)
        assertThat(post(token, "DECLINE").andExpect { status { isOk() } }.body()).contains("Declined")
        val p = proposalsRepo.find(s.tenantId, id)!!
        assertThat(p.state).isEqualTo(ProposalState.DECLINED)
        assertThat(p.decidedVia).isEqualTo(DecisionChannel.SIGNED_LINK)
        assertThat(p.decidedBy).isEqualTo(s.recipient)
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `a second POST is refused politely`() {
        val s = staged("twice")
        val (token, _) = oneLink(s)
        post(token).andExpect { status { isOk() } }
        assertThat(post(token).andExpect { status { isOk() } }.body()).contains("Already decided").contains("released")
        assertThat(post(token, "DECLINE").andExpect { status { isOk() } }.body()).contains("Already decided")
        assertThat(writer.writes).hasSize(1)
    }

    @Test
    fun `the batch runs only what is still open`() {
        val s = staged("batch")
        val token = batchLink(s)
        val three = proposalsRepo.open(s.tenantId, Instant.now(), FixtureDomain.TODAY).filter { it.kind == ProposalKind.RELEASE_LICENCE }.take(3).map { it.id }
        assertThat(three).hasSize(3)
        jdbc.sql("update agent_message set batch_proposal_ids = ? where id = ?").params(three.toTypedArray(), s.messageId).update()
        val t = tenants.find(s.tenantId)!!
        decisions.decide(t, three[0], ProposalDecision.DECLINE, null, 0, false, s.recipient, DecisionChannel.APP)

        val before = get(token).andExpect { status { isOk() } }.body()
        assertThat(before).contains("Release these 2 licences").contains("Already decided").contains(" — ")
            .contains(address(s.tenantId, three[1])).contains(address(s.tenantId, three[2])).contains(address(s.tenantId, three[0]))
        assertThat(writer.calls).isEmpty()

        val after = post(token).andExpect { status { isOk() } }.body()
        assertThat(after).contains("Approved").contains("Already decided").contains(address(s.tenantId, three[0]))
        assertThat(three.drop(1).map { state(s.tenantId, it) }).containsOnly(ProposalState.EXECUTED)
        assertThat(state(s.tenantId, three[0])).isEqualTo(ProposalState.DECLINED)
        assertThat(writer.writes).hasSize(2)
        // Declining a batch is not on offer.
        post(token, "DECLINE").andExpect { status { isBadRequest() } }
    }

    /** Scheduled actions spec §5.7: a proposal scheduled in the app since the email went says so; the page offers no date (ruling 616). */
    @Test
    fun `a since-scheduled proposal's page says already approved for its date, and the click changes nothing`() {
        val s = staged("scheduled")
        val (token, id) = oneLink(s)
        val t = tenants.find(s.tenantId)!!
        val date = com.licencereclaim.agent.ScheduleRules.today(t, Instant.now()).plusDays(10)
        assertThat(decisions.approve(t, id, s.recipient, DecisionChannel.APP, scheduledFor = date)).isInstanceOf(com.licencereclaim.agent.ApproveOutcome.Approved::class.java)
        val words = "Already approved for ${date.format(com.licencereclaim.savings.SavingsLabels.longDate)}. Change the date in the app."
        val page = get(token).andExpect { status { isOk() } }.body()
        assertThat(page).contains("<title>Already approved</title>").contains(words).contains("href=\"/home\"").contains(address(s.tenantId, id))
            .doesNotContain("<form").doesNotContain("Release this licence")
        val clicked = post(token).andExpect { status { isOk() } }.body()
        assertThat(clicked).contains(words)
        val stored = proposalsRepo.find(s.tenantId, id)!!
        assertThat(stored.state to stored.schedule?.scheduledFor).describedAs("still scheduled for its own date").isEqualTo(ProposalState.APPROVED to date)
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `the batch reports a since-scheduled row as not approved, with its date, and approves the rest now`() {
        val s = staged("batch-scheduled")
        val token = batchLink(s)
        val three = proposalsRepo.open(s.tenantId, Instant.now(), FixtureDomain.TODAY).filter { it.kind == ProposalKind.RELEASE_LICENCE }.take(3).map { it.id }
        jdbc.sql("update agent_message set batch_proposal_ids = ? where id = ?").params(three.toTypedArray(), s.messageId).update()
        val t = tenants.find(s.tenantId)!!
        val date = com.licencereclaim.agent.ScheduleRules.today(t, Instant.now()).plusDays(10)
        decisions.approve(t, three[0], s.recipient, DecisionChannel.APP, scheduledFor = date)
        val longDate = date.format(com.licencereclaim.savings.SavingsLabels.longDate)

        assertThat(get(token).andExpect { status { isOk() } }.body()).contains("Release these 2 licences").contains("scheduled for $longDate")
        val after = post(token).andExpect { status { isOk() } }.body()
        assertThat(after).contains("Not approved").contains("${address(s.tenantId, three[0])} — already scheduled for $longDate")
        assertThat(three.drop(1).map { state(s.tenantId, it) }).containsOnly(ProposalState.EXECUTED)
        assertThat(proposalsRepo.find(s.tenantId, three[0])!!.schedule?.scheduledFor).isEqualTo(date)
        assertThat(writer.writes).hasSize(2)
    }

    @Test
    fun `a link stops working when names are switched off`() {
        val s = staged("namesoff")
        val (token, id) = oneLink(s)
        tenants.setNamesInEmail(s.tenantId, false, s.recipient)
        val seatEmails = seats.emails(s.tenantId).values
        for (page in listOf(get(token).andExpect { status { isOk() } }.body(), post(token).andExpect { status { isOk() } }.body(), post(batchLink(s)).body())) {
            assertThat(page).contains("Decide in the app").doesNotContain(*seatEmails.toTypedArray()).doesNotContain("Release this licence")
        }
        assertThat(state(s.tenantId, id)).isEqualTo(ProposalState.PROPOSED)
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `a link to a replaced admin decides nothing`() {
        val s = staged("replaced")
        val (token, id) = oneLink(s)
        credentials.save(s.tenantId, "someone.else@link-replaced.test", "refresh-new", OAuthScopes.SENSITIVE)
        for (decision in listOf("APPROVE", "DECLINE")) {
            assertThat(post(token, decision).andExpect { status { isOk() } }.body())
                .contains("This link was sent to ${s.recipient}, who is no longer the connected admin. Sign in to decide.")
        }
        assertThat(post(batchLink(s)).andExpect { status { isOk() } }.body()).contains("who is no longer the connected admin")
        assertThat(state(s.tenantId, id)).isEqualTo(ProposalState.PROPOSED)
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `a replaced admin's link shows no seat on GET`() {
        val s = staged("replaced-get")
        val (token, id) = oneLink(s)
        credentials.save(s.tenantId, "someone.else@link-replaced-get.test", "refresh-new", OAuthScopes.SENSITIVE)
        val seatEmails = seats.emails(s.tenantId).values
        for (page in listOf(get(token).andExpect { status { isOk() } }.body(), get(batchLink(s)).andExpect { status { isOk() } }.body())) {
            assertThat(page).contains("Sign in to decide").contains("href=\"/home\"")
                .doesNotContain(*seatEmails.toTypedArray()).doesNotContain(s.recipient).doesNotContain("Release this licence")
        }
        assertThat(state(s.tenantId, id)).isEqualTo(ProposalState.PROPOSED)
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `a replaced admin's batch POST with nothing open shows no seat and decides nothing`() {
        val s = staged("replaced-closed")
        val token = batchLink(s)
        val only = proposalsRepo.open(s.tenantId, Instant.now(), FixtureDomain.TODAY).first { it.kind == ProposalKind.RELEASE_LICENCE }.id
        jdbc.sql("update agent_message set batch_proposal_ids = ? where id = ?").params(arrayOf(only), s.messageId).update()
        decisions.decide(tenants.find(s.tenantId)!!, only, ProposalDecision.DECLINE, null, 0, false, s.recipient, DecisionChannel.APP)
        credentials.save(s.tenantId, "someone.else@link-replaced-closed.test", "refresh-new", OAuthScopes.SENSITIVE)
        val page = post(token).andExpect { status { isOk() } }.body()
        assertThat(page).contains("who is no longer the connected admin").doesNotContain(*seats.emails(s.tenantId).values.toTypedArray())
        assertThat(state(s.tenantId, only)).isEqualTo(ProposalState.DECLINED)
        assertThat(writer.calls).isEmpty()
    }

    /** No window between the page's check and the decision: decide() itself refuses a replaced decider on the email channels. */
    @Test
    fun `decide refuses a replaced decider on a link, and the app channel is unchanged`() {
        val s = staged("replaced-decide")
        val open = proposalsRepo.open(s.tenantId, Instant.now(), FixtureDomain.TODAY).filter { it.kind == ProposalKind.RELEASE_LICENCE }
        credentials.save(s.tenantId, "someone.else@link-replaced-decide.test", "refresh-new", OAuthScopes.SENSITIVE)
        val t = tenants.find(s.tenantId)!!
        for (channel in listOf(DecisionChannel.SIGNED_LINK, DecisionChannel.EMAIL_REPLY)) {
            assertThat(decisions.decide(t, open[0].id, ProposalDecision.DECLINE, null, 0, false, s.recipient, channel))
                .isEqualTo(ProposalOutcome.Refused(ProposalDecisionService.SIGN_IN_AGAIN))
        }
        assertThat(state(s.tenantId, open[0].id)).isEqualTo(ProposalState.PROPOSED)
        assertThat(decisions.decide(t, open[0].id, ProposalDecision.DECLINE, null, 0, false, "someone.else@link-replaced-decide.test", DecisionChannel.SIGNED_LINK))
            .isEqualTo(ProposalOutcome.Done)
        assertThat(decisions.decide(t, open[1].id, ProposalDecision.DECLINE, null, 0, false, s.recipient, DecisionChannel.APP)).isEqualTo(ProposalOutcome.Done)
    }

    @Test
    fun `a link to a review the message lists is refused`() {
        val s = staged("review")
        val review = ProposalCandidate(
            ProposalKind.REVIEW, SubjectType.DOMAIN, null, null, emptyList(), null, null, null, Realisable.NONE, "Have a look.", about = FindingKind.NO_2SV,
        )
        val now = Instant.now()
        val id = proposalsRepo.insertAll(s.tenantId, listOf(review), now, now.plusSeconds(86_400)).single()
        jdbc.sql("update agent_message set proposal_ids = array_append(proposal_ids, ?) where id = ?").params(id, s.messageId).update()
        assertThat(messages.findById(s.messageId)!!.proposalIds).contains(id)
        val token = tokens.issueLink(s.tenantId, s.messageId, LinkTarget.One(id), now.plusSeconds(3600))
        get(token).andExpect { status { isBadRequest() } }
        post(token).andExpect { status { isBadRequest() } }
        post(token, "DECLINE").andExpect { status { isBadRequest() } }
        assertThat(state(s.tenantId, id)).isEqualTo(ProposalState.PROPOSED)
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `an expired link decides nothing`() {
        val s = staged("expired")
        val (_, id) = oneLink(s)
        val expired = tokens.issueLink(s.tenantId, s.messageId, LinkTarget.One(id), Instant.now().minusSeconds(60))
        assertThat(get(expired).andExpect { status { isGone() } }.body()).contains("This link has expired")
            .contains("Links in an email work for 14 days. Decide in the app.").doesNotContain(address(s.tenantId, id))
        post(expired).andExpect { status { isGone() } }
        post(expired, "DECLINE").andExpect { status { isGone() } }
        assertThat(state(s.tenantId, id)).isEqualTo(ProposalState.PROPOSED)
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `a proposal not in the message is refused`() {
        val s = staged("notlisted")
        val (_, id) = oneLink(s)
        val listed = proposalsRepo.open(s.tenantId, Instant.now(), FixtureDomain.TODAY).map { it.id }.filter { it != id }
        jdbc.sql("update agent_message set proposal_ids = ? where id = ?").params(listed.toTypedArray(), s.messageId).update()
        val token = tokens.issueLink(s.tenantId, s.messageId, LinkTarget.One(id), Instant.now().plusSeconds(3600))
        assertThat(get(token).andExpect { status { isBadRequest() } }.body()).contains("This link doesn't work").doesNotContain(address(s.tenantId, id))
        post(token).andExpect { status { isBadRequest() } }
        assertThat(state(s.tenantId, id)).isEqualTo(ProposalState.PROPOSED)
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `another tenant's message is refused`() {
        val a = staged("tenant-a")
        val b = staged("tenant-b")
        val (_, bId) = oneLink(b)
        val crossed = tokens.issueLink(a.tenantId, b.messageId, LinkTarget.One(bId), Instant.now().plusSeconds(3600))
        get(crossed).andExpect { status { isBadRequest() } }
        post(crossed).andExpect { status { isBadRequest() } }
        val crossedBatch = tokens.issueLink(a.tenantId, b.messageId, LinkTarget.Batch, Instant.now().plusSeconds(3600))
        post(crossedBatch).andExpect { status { isBadRequest() } }
        assertThat(state(b.tenantId, bId)).isEqualTo(ProposalState.PROPOSED)
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `a tampered token is refused`() {
        val s = staged("tampered")
        val (token, id) = oneLink(s)
        val flipped = token.dropLast(2) + (if (token.endsWith("AA")) "BB" else "AA")
        get(flipped).andExpect { status { isBadRequest() } }
        post(flipped).andExpect { status { isBadRequest() } }
        // A link to the unsubscribe page is not a confirm link.
        post(tokens.issue(s.tenantId, s.recipient)).andExpect { status { isBadRequest() } }
        assertThat(state(s.tenantId, id)).isEqualTo(ProposalState.PROPOSED)
    }

    @Test
    fun `no token is refused`() {
        get(null).andExpect { status { isBadRequest() } }
        post(null).andExpect { status { isBadRequest() } }
        get("garbage").andExpect { status { isBadRequest() } }
    }

    @Test
    fun `an unknown decision decides nothing`() {
        val s = staged("unknown")
        val (token, id) = oneLink(s)
        post(token, "SNOOZE").andExpect { status { isBadRequest() } }
        assertThat(state(s.tenantId, id)).isEqualTo(ProposalState.PROPOSED)
    }

    /** The test contexts run with billing off, so the Spring Entitlement says everyone is paid: this page is built around a service whose does not. */
    @Test
    fun `not paid - nothing approved`() {
        val s = staged("free")
        val (token, id) = oneLink(s)
        val free = ProposalDecisionService(
            props, jobs, proposalsRepo, findingRepo, prefs, seats, results, contexts, { false }, runner, actionRepo, executor, credentials,
        )
        val page = AgentLinkController(props, messages, tenants, proposalsRepo, seats, results, findingRepo, actionRepo, free)
        for (response in listOf(page.decide(token, "APPROVE"), page.decide(batchLink(s), "APPROVE"))) {
            assertThat(response.statusCode.value()).isEqualTo(200)
            assertThat(response.body).contains("Approving needs a paid plan").contains("href=\"/settings\"")
        }
        assertThat(state(s.tenantId, id)).isEqualTo(ProposalState.PROPOSED)
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `the page carries no script and no external resource`() {
        val s = staged("noscript")
        val (token, _) = oneLink(s)
        val pages = listOf(
            get(token).body(), get(batchLink(s)).body(), get("garbage").body(),
            post(token).body(), get(token).body(), post(token).body(),
        )
        for (page in pages) {
            assertThat(page).doesNotContain("<script").doesNotContain("http://")
            assertThat(Regex("https://[^\"'\\s<]*").findAll(page).map { it.value }.toList()).allMatch { it.startsWith(props.appBaseUrl) }
            assertThat(page.replace(Regex("t=[^\"&;]+"), "t=").replace(Regex("value=\"[^\"]*\""), "")).doesNotContain("--")
        }
    }

    @Test
    fun `a seat address is escaped`() {
        val s = staged("escape")
        val (token, id) = oneLink(s)
        val seat = proposalsRepo.find(s.tenantId, id)!!.subjectId!!
        jdbc.sql("update seat set primary_email = ? where id = ?").params("<b>x</b>&\"@link-escape.test", seat).update()
        val page = get(token).andExpect { status { isOk() } }.body()
        assertThat(page).contains("&lt;b&gt;x&lt;/b&gt;&amp;&quot;@link-escape.test").doesNotContain("<b>x</b>")
    }

    @Test
    fun `a cross-site POST is refused by the filter`() {
        val s = staged("crosssite")
        val (token, id) = oneLink(s)
        post(token, crossSite = true).andExpect { status { isForbidden() } }
        assertThat(state(s.tenantId, id)).isEqualTo(ProposalState.PROPOSED)
        assertThat(writer.calls).isEmpty()
    }
}

/** The agent on, actions off: the confirm page does not exist, whatever the token. */
@Import(FakeWriterConfig::class)
class AgentLinkActionsOffTest : AgentTestBase() {
    @Autowired lateinit var writer: FakeGoogleWorkspaceWriter
    private val tokens = AgentTokens(AGENT_TEST_KEY)

    @Test
    fun `actions off - 404`() {
        val token = tokens.issueLink(UUID.randomUUID(), UUID.randomUUID(), LinkTarget.One(UUID.randomUUID()), Instant.now().plusSeconds(3600))
        mockMvc.get("/agent/a") { param("t", token) }.andExpect { status { isNotFound() } }
            .andExpect { content { contentType("text/html;charset=UTF-8") } }
            .andExpect { header { string("Cache-Control", "no-store") } }
        mockMvc.post("/agent/a") { param("t", token); param("decision", "APPROVE") }.andExpect { status { isNotFound() } }
        assertThat(writer.calls).isEmpty()
    }
}

/** The agent off: nothing is served. */
class AgentLinkOffTest : ApiTestBase() {
    @Test
    fun `the agent off serves nothing`() {
        mockMvc.get("/agent/a") { param("t", "anything.sig") }.andExpect { status { isNotFound() } }
        mockMvc.post("/agent/a") { param("t", "anything.sig"); param("decision", "APPROVE") }.andExpect { status { isNotFound() } }
    }
}
