package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.agent.ActionsTestBase
import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.agent.DecisionChannel
import com.licencereclaim.agent.ProposalCandidate
import com.licencereclaim.agent.ProposalDecisionService
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.ProposalState
import com.licencereclaim.agent.Realisable
import com.licencereclaim.agent.ScheduleRules
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.billing.Entitlement
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.util.AopTestUtils
import org.springframework.test.util.ReflectionTestUtils
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

/**
 * Scheduled approved actions through the HTTP surface (spec §4.1, §5.4, §5.5, §6, §8): approve with a date, approve-all with a
 * date, `PUT /proposals/{id}/schedule`, `GET /schedule-options`, the schedule on proposals and actions, and both CSVs. Actions on,
 * Google's writes going to the scripted fake.
 */
class ScheduledActionsApiTest : ActionsTestBase() {
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var proposalRepo: ProposalRepository
    @Autowired lateinit var decisions: ProposalDecisionService
    @Autowired lateinit var recompute: com.licencereclaim.scan.SavingsRecomputeService

    private val base = "/api/v1/agent"
    private val admin = "admin@agent.test"
    private val berlin = ZoneId.of("Europe/Berlin")

    private fun scanned(tag: String, plan: PlanType? = null, renewal: LocalDate? = null): UUID {
        seedPrices()
        val tenant = tenants.create("C-sched-api-$tag", "sched-api-$tag.test")
        if (plan != null) tenants.updatePlan(tenant.id, plan, renewal)
        credentials.save(tenant.id, admin, "refresh-$tag", listOf("scope"))
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        return tenant.id
    }

    private fun today(t: UUID): LocalDate = ScheduleRules.today(tenants.find(t)!!, Instant.now())

    private fun json(body: String): JsonNode = objectMapper.readTree(body)

    private fun MockHttpServletRequestDsl.admin(tenantId: UUID) {
        signedIn(tenantId)
        sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, admin)
    }

    private fun getJson(t: UUID, path: String): JsonNode =
        json(mockMvc.get(path) { admin(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)

    private fun decide(t: UUID, id: Any, body: String) = mockMvc.post("$base/proposals/$id/decision") {
        admin(t); contentType = MediaType.APPLICATION_JSON; content = body
    }.andReturn().response

    private fun schedule(t: UUID, id: Any, body: String, crossSite: Boolean = false) = mockMvc.put("$base/proposals/$id/schedule") {
        admin(t); contentType = MediaType.APPLICATION_JSON; content = body
        if (crossSite) header("Sec-Fetch-Site", "cross-site")
    }.andReturn().response

    private fun approveAll(t: UUID, body: String) = mockMvc.post("$base/proposals/approve-all") {
        admin(t); contentType = MediaType.APPLICATION_JSON; content = body
    }.andReturn().response

    private fun release(t: UUID, prefix: String = "bs-dormant-0@"): UUID {
        val seat = seatIdByEmailPrefix(t, prefix)
        return proposalRepo.openForSeat(t, seat).first { it.kind == ProposalKind.RELEASE_LICENCE }.id
    }

    private fun review(t: UUID): UUID = proposalRepo.insertAll(
        t, listOf(ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, seatIdByEmailPrefix(t, "bs-active-0@"), null, emptyList(), null, null, null, Realisable.NONE, "check", "https://admin.google.com/ac/users")),
        Instant.now(), Instant.now().plus(Duration.ofDays(14)),
    ).single()

    private fun dueAt(date: LocalDate): Instant = ZonedDateTime.of(date, LocalTime.of(6, 0), berlin).toInstant()

    /** Moves a waiting schedule's window around now (the check wants `run_by > due_at`), as the clock reaching its date would. */
    private fun makeDue(t: UUID, id: UUID) {
        val now = Instant.now()
        jdbc.sql("update agent_proposal set due_at = ?, run_by = ? where tenant_id = ? and id = ?")
            .params(java.sql.Timestamp.from(now.minusSeconds(60)), java.sql.Timestamp.from(now.plus(Duration.ofHours(71))), t, id).update()
    }

    /** Swaps the decision service's entitlement for one that says the tenant is not paid, for [block]. */
    private fun unpaid(block: () -> Unit) {
        val target = AopTestUtils.getUltimateTargetObject<ProposalDecisionService>(decisions)
        val original = ReflectionTestUtils.getField(target, "entitlement")
        ReflectionTestUtils.setField(target, "entitlement", Entitlement { false })
        try { block() } finally { ReflectionTestUtils.setField(target, "entitlement", original) }
    }

    @Test
    fun `approve with a date answers the scheduled proposal, writes nothing, and lists it with its schedule`() {
        val t = scanned("approve")
        val id = release(t)
        val date = today(t).plusDays(10)
        val r = decide(t, id, """{"decision":"APPROVE","scheduledFor":"$date"}""")
        assertThat(r.status).isEqualTo(200)
        val dto = json(r.contentAsString)["proposal"]
        assertThat(dto["state"].asText()).isEqualTo("APPROVED")
        assertThat(dto["holdReason"].isNull).isTrue()
        assertThat(dto["schedule"]["scheduledFor"].asText()).isEqualTo(date.toString())
        assertThat(dto["schedule"]["zone"].asText()).isEqualTo("Europe/Berlin")
        assertThat(Instant.parse(dto["schedule"]["dueAt"].asText())).isEqualTo(dueAt(date))
        assertThat(Instant.parse(dto["schedule"]["runBy"].asText())).isEqualTo(dueAt(date).plus(Duration.ofHours(72)))
        assertThat(dto["withdrawable"].asBoolean()).isTrue()
        assertThat(writer.calls).describedAs("nothing reaches Google before the date").isEmpty()

        val listed = getJson(t, "$base/proposals?state=APPROVED").single { it["id"].asText() == id.toString() }
        assertThat(listed["schedule"]["scheduledFor"].asText()).isEqualTo(date.toString())
        assertThat(getJson(t, "$base/proposals/$id")["schedule"]["scheduledFor"].asText()).isEqualTo(date.toString())

        // Parity: an approval without a date runs now and carries no schedule.
        val now = json(decide(t, release(t, "bs-dormant-2@"), """{"decision":"APPROVE"}""").contentAsString)["proposal"]
        assertThat(now["state"].asText()).isEqualTo("EXECUTED")
        assertThat(now["schedule"].isNull).isTrue()
        // The date is read with APPROVE only.
        val declined = release(t, "bs-dormant-3@")
        assertThat(decide(t, declined, """{"decision":"DECLINE","scheduledFor":"$date"}""").status).isEqualTo(204)
        assertThat(proposalRepo.find(t, declined)!!.let { it.state to it.schedule }).isEqualTo(ProposalState.DECLINED to null)
    }

    @Test
    fun `a withdrawn scheduled approval keeps its columns but is no longer shown as scheduled`() {
        val t = scanned("withdrawn")
        val id = release(t)
        assertThat(decide(t, id, """{"decision":"APPROVE","scheduledFor":"${today(t).plusDays(10)}"}""").status).isEqualTo(200)
        assertThat(decide(t, id, """{"decision":"DECLINE"}""").status).isEqualTo(204)
        val dto = getJson(t, "$base/proposals/$id")
        assertThat(dto["state"].asText()).isEqualTo("DECLINED")
        assertThat(dto["schedule"].isNull).describedAs("never chipped Scheduled once it is no longer an approval").isTrue()
    }

    @Test
    fun `a date outside the window is a 400 and a full date or a review is a 409, and nothing is approved`() {
        val t = scanned("refused")
        val id = release(t)
        for (date in listOf(today(t), today(t).minusDays(1), today(t).plusDays(91))) {
            val r = decide(t, id, """{"decision":"APPROVE","scheduledFor":"$date"}""")
            assertThat(r.status).describedAs("$date").isEqualTo(400)
            assertThat(json(r.contentAsString)["error"].asText()).isEqualTo("DATE_OUT_OF_RANGE")
        }
        assertThat(proposalRepo.find(t, id)!!.state).isEqualTo(ProposalState.PROPOSED)

        val full = today(t).plusDays(5)
        val s = ScheduleRules.schedule(full, tenants.find(t)!!, Instant.now())
        repeat(ScheduleRules.MAX_PER_DATE) {
            val c = ProposalCandidate(ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seatIdByEmailPrefix(t, "bs-dormant-4@"), "fill-$it-${UUID.randomUUID()}", emptyList(), 100, Currency.EUR, PriceProvenance.LIST_PRICE_ESTIMATE, Realisable.NOW, "x")
            val fill = proposalRepo.insertAll(t, listOf(c), Instant.now(), Instant.now().plus(Duration.ofDays(14))).single()
            assertThat(proposalRepo.approveScheduled(t, fill, admin, DecisionChannel.APP, Instant.now(), s, ScheduleRules.expiresAt(s))).isTrue()
        }
        val r = decide(t, id, """{"decision":"APPROVE","scheduledFor":"$full"}""")
        assertThat(r.status).isEqualTo(409)
        assertThat(json(r.contentAsString)["reason"].asText()).isEqualTo("SCHEDULE_FULL")
        assertThat(decide(t, id, """{"decision":"APPROVE","scheduledFor":"${full.plusDays(1)}"}""").status).describedAs("the next day has room").isEqualTo(200)

        val rev = decide(t, review(t), """{"decision":"APPROVE","scheduledFor":"$full"}""")
        assertThat(rev.status).isEqualTo(409)
        assertThat(json(rev.contentAsString)["reason"].asText()).isEqualTo("NOT_SCHEDULABLE")
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `changing the date answers 204 and re-dates the row, and Run now runs it with no schedule on its evidence`() {
        val t = scanned("reschedule")
        val id = release(t)
        val first = today(t).plusDays(10)
        assertThat(decide(t, id, """{"decision":"APPROVE","scheduledFor":"$first"}""").status).isEqualTo(200)
        val later = first.plusDays(3)
        val moved = schedule(t, id, """{"scheduledFor":"$later"}""")
        assertThat(moved.status).isEqualTo(204)
        assertThat(moved.contentAsString).isEmpty()
        val dto = getJson(t, "$base/proposals/$id")
        assertThat(dto["schedule"]["scheduledFor"].asText()).isEqualTo(later.toString())
        assertThat(Instant.parse(dto["schedule"]["dueAt"].asText())).isEqualTo(dueAt(later))
        assertThat(dto["state"].asText()).isEqualTo("APPROVED")
        assertThat(writer.calls).isEmpty()

        val out = schedule(t, id, """{"scheduledFor":"${today(t).plusDays(91)}"}""")
        assertThat(out.status).isEqualTo(400)
        assertThat(json(out.contentAsString)["error"].asText()).isEqualTo("DATE_OUT_OF_RANGE")
        assertThat(proposalRepo.find(t, id)!!.schedule!!.scheduledFor).isEqualTo(later)

        val beforeRunNow = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS)
        assertThat(schedule(t, id, """{"scheduledFor":null}""").status).isEqualTo(204)
        val ran = getJson(t, "$base/proposals/$id")
        assertThat(ran["state"].asText()).isEqualTo("EXECUTED")
        assertThat(ran["schedule"].isNull).describedAs("ruling 617: what ran was an immediate approval").isTrue()
        assertThat(writer.writes).hasSize(1)
        val action = getJson(t, "$base/actions").single { it["proposalId"].asText() == id.toString() }
        assertThat(action["scheduledFor"].isNull).isTrue()
        assertThat(action["dueAt"].isNull).isTrue()
        // Ruling 657: the Run now moment is kept, on the proposal and on its evidence, so the trail says the date was overridden.
        val runNowAt = Instant.parse(action["runNowAt"].asText())
        assertThat(runNowAt).isBetween(beforeRunNow, Instant.now())
        assertThat(proposalRepo.find(t, id)!!.runNowAt).isEqualTo(runNowAt)
        assertThat(Instant.parse(getJson(t, "$base/actions/${action["id"].asText()}")["runNowAt"].asText())).isEqualTo(runNowAt)
        // An approval scheduled and run on its date, or one never scheduled, carries none.
        val plain = json(decide(t, release(t, "bs-dormant-2@"), """{"decision":"APPROVE"}""").contentAsString)["proposal"]["id"].asText()
        assertThat(getJson(t, "$base/actions").single { it["proposalId"].asText() == plain }["runNowAt"].isNull).isTrue()

        val again = schedule(t, id, """{"scheduledFor":"$later"}""")
        assertThat(again.status).describedAs("an executed row has nothing to re-date").isEqualTo(409)
        assertThat(json(again.contentAsString)["reason"].asText()).isEqualTo("ALREADY_DECIDED")
    }

    @Test
    fun `the schedule body must name the date or an explicit null, and the row must be this tenant's scheduled approval`() {
        val t = scanned("body")
        val id = release(t)
        val date = today(t).plusDays(10)
        assertThat(decide(t, id, """{"decision":"APPROVE","scheduledFor":"$date"}""").status).isEqualTo(200)
        for (body in listOf("{}", """{"scheduledFor":5}""", """{"scheduledFor":"15 December"}""", "[]", """{"other":null}""")) {
            val r = schedule(t, id, body)
            assertThat(r.status).describedAs(body).isEqualTo(400)
            assertThat(json(r.contentAsString)["error"].asText()).isEqualTo(AgentController.SCHEDULED_FOR_REQUIRED)
        }
        assertThat(proposalRepo.find(t, id)!!.let { it.state to it.schedule?.scheduledFor }).describedAs("an empty body never means Run now")
            .isEqualTo(ProposalState.APPROVED to date)
        assertThat(writer.calls).isEmpty()

        // Another tenant's id, or none, is 404; nothing changes on either side.
        val other = scanned("body-other")
        assertThat(schedule(other, id, """{"scheduledFor":null}""").status).isEqualTo(404)
        assertThat(schedule(t, UUID.randomUUID(), """{"scheduledFor":null}""").status).isEqualTo(404)
        assertThat(proposalRepo.find(t, id)!!.state).isEqualTo(ProposalState.APPROVED)

        // Only a row that has a schedule can be re-dated (ruling 618).
        val immediate = release(t, "bs-dormant-2@")
        assertThat(proposalRepo.decide(t, immediate, ProposalState.APPROVED, admin, DecisionChannel.APP, null, null, Instant.now())).isTrue()
        val r = schedule(t, immediate, """{"scheduledFor":"$date"}""")
        assertThat(r.status).isEqualTo(409)
        assertThat(json(r.contentAsString)["reason"].asText()).isEqualTo("NOT_SCHEDULED")

        // CSRF: a cross-site write is refused before the handler, as every other write.
        assertThat(schedule(t, id, """{"scheduledFor":null}""", crossSite = true).status).isEqualTo(403)
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `an unpaid domain is a 402 for approving with a date and for changing one, and nothing changes`() {
        val t = scanned("unpaid")
        val id = release(t)
        val date = today(t).plusDays(10)
        assertThat(decide(t, id, """{"decision":"APPROVE","scheduledFor":"$date"}""").status).isEqualTo(200)
        val other = release(t, "bs-dormant-2@")
        unpaid {
            val r = schedule(t, id, """{"scheduledFor":null}""")
            assertThat(r.status).isEqualTo(402)
            assertThat(json(r.contentAsString)["reason"].asText()).isEqualTo("PAID_FEATURE")
            assertThat(decide(t, other, """{"decision":"APPROVE","scheduledFor":"$date"}""").status).isEqualTo(402)
            assertThat(approveAll(t, """{"ids":["$other"],"scheduledFor":"$date"}""").status).isEqualTo(402)
        }
        assertThat(proposalRepo.find(t, id)!!.schedule!!.scheduledFor).isEqualTo(date)
        assertThat(proposalRepo.find(t, other)!!.state).isEqualTo(ProposalState.PROPOSED)
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `approve-all with a date schedules each, refuses a review per id, and a date outside the window is a 400 for the call`() {
        val t = scanned("all")
        val a = release(t)
        val b = release(t, "bs-dormant-2@")
        val rev = review(t)
        val out = approveAll(t, """{"ids":["$a","$b"],"scheduledFor":"${today(t)}"}""")
        assertThat(out.status).isEqualTo(400)
        assertThat(json(out.contentAsString)["error"].asText()).isEqualTo("DATE_OUT_OF_RANGE")
        assertThat(listOf(a, b).map { proposalRepo.find(t, it)!!.state }).containsOnly(ProposalState.PROPOSED)

        val date = today(t).plusDays(7)
        val r = approveAll(t, """{"ids":["$a","$b","$rev"],"scheduledFor":"$date"}""")
        assertThat(r.status).isEqualTo(200)
        val body = json(r.contentAsString)
        assertThat(body["approved"].map { it.asText() }).containsExactly(a.toString(), b.toString())
        assertThat(body["refused"].single()["id"].asText()).isEqualTo(rev.toString())
        assertThat(body["refused"].single()["reason"].asText()).isEqualTo("NOT_SCHEDULABLE")
        assertThat(listOf(a, b).map { proposalRepo.find(t, it)!!.schedule!!.scheduledFor }).containsOnly(date)
        assertThat(writer.calls).isEmpty()
    }

    /**
     * Final review (Rule 8, ruling 653): only an absent key or an explicit null means "now" on POST approve and approve-all. An
     * empty or blank string, or a word, is a 400 and nothing is approved: Jackson would read "" as null, an immediate approval
     * that reaches Google within a minute.
     */
    @Test
    fun `an empty, blank or unparseable scheduledFor on approve or approve-all is a 400 and approves nothing`() {
        val t = scanned("bad-date")
        val a = release(t)
        val b = release(t, "bs-dormant-2@")
        for (bad in listOf("\"\"", "\" \"", "\"tomorrow\"", "5", "true", "{}")) {
            val one = decide(t, a, """{"decision":"APPROVE","scheduledFor":$bad}""")
            assertThat(one.status).describedAs("approve with $bad").isEqualTo(400)
            assertThat(json(one.contentAsString)["error"].asText()).describedAs("approve with $bad").isEqualTo("SCHEDULED_FOR_INVALID")
            val all = approveAll(t, """{"ids":["$a","$b"],"scheduledFor":$bad}""")
            assertThat(all.status).describedAs("approve-all with $bad").isEqualTo(400)
            assertThat(json(all.contentAsString)["error"].asText()).describedAs("approve-all with $bad").isEqualTo("SCHEDULED_FOR_INVALID")
        }
        assertThat(listOf(a, b).map { proposalRepo.find(t, it)!!.state }).containsOnly(ProposalState.PROPOSED)
        assertThat(writer.calls).describedAs("nothing reached Google").isEmpty()

        // A decision other than APPROVE never reads the date, as before.
        assertThat(decide(t, b, """{"decision":"SNOOZE","scheduledFor":""}""").status).isEqualTo(204)
        // An explicit null is now, as an absent key is.
        assertThat(json(decide(t, a, """{"decision":"APPROVE","scheduledFor":null}""").contentAsString)["proposal"]["state"].asText()).isEqualTo("EXECUTED")
    }

    /**
     * Final wave (ruling 659): after a plan change the row is held with the figure it was approved at, and the card's dialog reads
     * the figure under the plan now (`currentFigure`); confirming the date re-prices the approval at the current plan, so the
     * approval records the figure it now stands for.
     */
    @Test
    fun `a date confirmed after a plan change re-prices the approval at the current plan, and the held row carries the current figure`() {
        val renewal = LocalDate.now(berlin).plusDays(120)
        val t = scanned("reprice", PlanType.ANNUAL_COMMITMENT, renewal)
        val id = release(t)
        val date = today(t).plusDays(10)
        assertThat(decide(t, id, """{"decision":"APPROVE","scheduledFor":"$date"}""").status).isEqualTo(200)
        val approved = proposalRepo.find(t, id)!!
        assertThat(approved.realisable).isEqualTo(Realisable.AT_RENEWAL)
        val sku = approved.skuId!!
        assertThat(getJson(t, "$base/proposals/$id")["currentFigure"].isNull).describedAs("no plan change, nothing to compare").isTrue()

        // A price change alone holds nothing (ruling 609), and the plan change does; the figure stays the approved one meanwhile.
        recompute.applyPriceOverride(t, sku, com.licencereclaim.money.Money(approved.monthlyMinor!! + 250, Currency.EUR), admin)
        recompute.changePlan(t, PlanType.FLEXIBLE, null)
        val held = getJson(t, "$base/proposals/$id")
        assertThat(held["holdReason"].asText()).isEqualTo("PLAN_CHANGED")
        assertThat(held["monthlyMinor"].asLong()).describedAs("what was approved").isEqualTo(approved.monthlyMinor)
        assertThat(held["currentFigure"]["monthlyMinor"].asLong()).isEqualTo(approved.monthlyMinor + 250)
        assertThat(held["currentFigure"]["currency"].asText()).isEqualTo("EUR")
        assertThat(held["currentFigure"]["realisable"].asText()).isEqualTo("NOW")

        assertThat(schedule(t, id, """{"scheduledFor":"$date"}""").status).isEqualTo(204)
        val confirmed = proposalRepo.find(t, id)!!
        assertThat(confirmed.holdReason).isNull()
        assertThat(confirmed.schedule!!.plan).isEqualTo(PlanType.FLEXIBLE)
        assertThat(confirmed.monthlyMinor).describedAs("the approval records the new figure").isEqualTo(approved.monthlyMinor + 250)
        assertThat(confirmed.provenance).isEqualTo(PriceProvenance.ADMIN_DECLARED)
        assertThat(confirmed.realisable).isEqualTo(Realisable.NOW)
        assertThat(getJson(t, "$base/proposals/$id")["currentFigure"].isNull).isTrue()
        assertThat(writer.calls).isEmpty()
    }

    /**
     * Ruling 663: the re-price is extra to the decision. One that fails, even on a SQL error that would abort the transaction,
     * leaves the figure as approved and the date (or the Run now) confirmed.
     */
    @Test
    fun `a re-price that fails leaves the approved figure and still confirms the date, and Run now still runs`() {
        val renewal = LocalDate.now(berlin).plusDays(120)
        val t = scanned("reprice-fails", PlanType.ANNUAL_COMMITMENT, renewal)
        val id = release(t)
        val other = release(t, "bs-dormant-2@")
        val date = today(t).plusDays(10)
        for (p in listOf(id, other)) assertThat(decide(t, p, """{"decision":"APPROVE","scheduledFor":"$date"}""").status).isEqualTo(200)
        val approved = proposalRepo.find(t, id)!!
        recompute.applyPriceOverride(t, approved.skuId!!, com.licencereclaim.money.Money(approved.monthlyMinor!! + 250, Currency.EUR), admin)
        recompute.changePlan(t, PlanType.FLEXIBLE, null)
        assertThat(proposalRepo.find(t, id)!!.holdReason).isEqualTo(com.licencereclaim.agent.HoldReason.PLAN_CHANGED)

        val target = AopTestUtils.getUltimateTargetObject<ProposalDecisionService>(decisions)
        val original = ReflectionTestUtils.getField(target, "figures")
        // A failure inside the database: on Postgres it aborts the surrounding transaction unless it ran under its own savepoint.
        val failing = mock<com.licencereclaim.agent.OpenProposalFigures> {
            on { repriceApproved(any(), any()) } doAnswer { jdbc.sql("select 1 / 0").query().singleValue(); true }
        }
        ReflectionTestUtils.setField(target, "figures", failing)
        try {
            assertThat(schedule(t, id, """{"scheduledFor":"${date.plusDays(1)}"}""").status).isEqualTo(204)
            val confirmed = proposalRepo.find(t, id)!!
            assertThat(confirmed.holdReason).isNull()
            assertThat(confirmed.schedule!!.scheduledFor).isEqualTo(date.plusDays(1))
            assertThat(confirmed.schedule!!.plan).isEqualTo(PlanType.FLEXIBLE)
            assertThat(confirmed.monthlyMinor to confirmed.realisable).describedAs("the figure as approved").isEqualTo(approved.monthlyMinor to approved.realisable)

            assertThat(schedule(t, other, """{"scheduledFor":null}""").status).isEqualTo(204)
            assertThat(proposalRepo.find(t, other)!!.state).describedAs("Run now still runs").isEqualTo(ProposalState.EXECUTED)
            assertThat(writer.writes).hasSize(1)
        } finally {
            ReflectionTestUtils.setField(target, "figures", original)
        }
    }

    @Test
    fun `approve-all with an explicit null scheduledFor approves now`() {
        val t = scanned("all-null")
        val a = release(t)
        val r = approveAll(t, """{"ids":["$a"],"scheduledFor":null}""")
        assertThat(r.status).isEqualTo(200)
        assertThat(json(r.contentAsString)["approved"].map { it.asText() }).containsExactly(a.toString())
        assertThat(proposalRepo.find(t, a)!!.schedule).isNull()
    }

    @Test
    fun `a scheduled run carries its schedule on the action and as the last column of the action log`() {
        val t = scanned("evidence")
        val id = release(t)
        val date = today(t).plusDays(3)
        assertThat(decide(t, id, """{"decision":"APPROVE","scheduledFor":"$date"}""").status).isEqualTo(200)
        makeDue(t, id)
        executor.runPending(t)
        assertThat(writer.writes).hasSize(1)

        val action = getJson(t, "$base/actions").single { it["proposalId"].asText() == id.toString() }
        assertThat(action["outcome"].asText()).isEqualTo("DONE")
        assertThat(action["scheduledFor"].asText()).isEqualTo(date.toString())
        assertThat(action["scheduledZone"].asText()).isEqualTo("Europe/Berlin")
        assertThat(action["dueAt"].isNull).isFalse()
        assertThat(action["scheduledAt"].isNull).isFalse()
        assertThat(getJson(t, "$base/actions/${action["id"].asText()}")["scheduledFor"].asText()).isEqualTo(date.toString())

        // An immediate one beside it: the column is empty.
        val now = release(t, "bs-dormant-2@")
        assertThat(decide(t, now, """{"decision":"APPROVE"}""").status).isEqualTo(200)
        val csv = String(mockMvc.get("$base/actions.csv") { admin(t) }.andReturn().response.contentAsByteArray, Charsets.UTF_8).split("\r\n")
        assertThat(csv[1]).endsWith(",proposal_id,scheduled_for")
        assertThat(csv.single { it.contains(",$id,") || it.endsWith(",$id,$date") }).endsWith(",$id,$date")
        assertThat(csv.single { it.contains(",$now") }).endsWith(",$now,")
    }

    @Test
    fun `the options follow the plan - ninety days, the day before an annual renewal with its week-before, or a year`() {
        val unknown = scanned("opt-unknown")
        val o = getJson(unknown, "$base/schedule-options")
        val day = today(unknown)
        assertThat(o["today"].asText()).isEqualTo(day.toString())
        assertThat(o["earliest"].asText()).isEqualTo(day.plusDays(1).toString())
        assertThat(o["latest"].asText()).isEqualTo(day.plusDays(90).toString())
        assertThat(o["latestReason"].asText()).isEqualTo("NINETY_DAYS")
        assertThat(o["beforeRenewal"].isNull).isTrue()
        assertThat(o["zone"].asText()).isEqualTo("Europe/Berlin")
        assertThat(o["dueTime"].asText()).isEqualTo("06:00")

        val flexible = scanned("opt-flex", PlanType.FLEXIBLE, day.plusDays(30))
        assertThat(getJson(flexible, "$base/schedule-options").let { it["latestReason"].asText() to it["beforeRenewal"].isNull }).isEqualTo("NINETY_DAYS" to true)

        val renewal = day.plusDays(30)
        val annual = scanned("opt-annual", PlanType.ANNUAL_COMMITMENT, renewal)
        val a = getJson(annual, "$base/schedule-options")
        assertThat(a["latest"].asText()).isEqualTo(renewal.minusDays(1).toString())
        assertThat(a["latestReason"].asText()).isEqualTo("RENEWAL")
        assertThat(a["beforeRenewal"].asText()).isEqualTo(renewal.minusDays(7).toString())

        val far = scanned("opt-far", PlanType.ANNUAL_COMMITMENT, day.plusDays(500))
        val f = getJson(far, "$base/schedule-options")
        assertThat(f["latest"].asText()).isEqualTo(day.plusDays(366).toString())
        assertThat(f["latestReason"].asText()).isEqualTo("YEAR")
        assertThat(f["beforeRenewal"].isNull).describedAs("ruling 626: never a date the approval would refuse").isTrue()

        val noDate = scanned("opt-nodate", PlanType.ANNUAL_COMMITMENT, null)
        assertThat(getJson(noDate, "$base/schedule-options").let { it["latestReason"].asText() to it["beforeRenewal"].isNull }).isEqualTo("NINETY_DAYS" to true)

        assertThat(mockMvc.get("$base/schedule-options").andReturn().response.status).describedAs("no session").isEqualTo(401)
    }

    @Test
    fun `an annual renewal that has passed or is tomorrow is a 409 for the options and for a date, and Now still approves`() {
        val t = scanned("renewal-passed")
        tenants.updatePlan(t, PlanType.ANNUAL_COMMITMENT, today(t).plusDays(1))
        val o = mockMvc.get("$base/schedule-options") { admin(t) }.andReturn().response
        assertThat(o.status to json(o.contentAsString)["reason"].asText()).isEqualTo(409 to "RENEWAL_DATE_PASSED")
        val r = decide(t, release(t), """{"decision":"APPROVE","scheduledFor":"${today(t).plusDays(1)}"}""")
        assertThat(r.status to json(r.contentAsString)["reason"].asText()).isEqualTo(409 to "RENEWAL_DATE_PASSED")
        val all = approveAll(t, """{"ids":["${release(t)}"],"scheduledFor":"${today(t).plusDays(1)}"}""")
        assertThat(all.status to json(all.contentAsString)["reason"].asText()).isEqualTo(409 to "RENEWAL_DATE_PASSED")
        assertThat(json(decide(t, release(t), """{"decision":"APPROVE"}""").contentAsString)["proposal"]["state"].asText()).isEqualTo("EXECUTED")
    }

    @Test
    fun `the renewal plan and its CSV say when a seat's release is scheduled`() {
        val renewal = LocalDate.now(berlin).plusDays(40)
        val t = scanned("renewal", PlanType.ANNUAL_COMMITMENT, renewal)
        val seat = seatIdByEmailPrefix(t, "bs-dormant-0@")
        val email = seats.emails(t)[seat]!!
        val date = renewal.minusDays(7)
        assertThat(decide(t, release(t), """{"decision":"APPROVE","scheduledFor":"$date"}""").status).isEqualTo(200)
        val job = jobs.latestFinished(t)!!.id

        val plan = getJson(t, "/api/v1/scans/$job/renewal-plan")
        assertThat(plan["state"].asText()).isEqualTo("READY")
        val rows = plan["seats"].toList()
        assertThat(rows.single { it["seatId"].asText() == seat.toString() }["scheduledFor"].asText()).isEqualTo(date.toString())
        assertThat(rows.filter { it["seatId"].asText() != seat.toString() }).allMatch { it["scheduledFor"].isNull }

        val csv = mockMvc.get("/api/v1/scans/$job/renewal-plan.csv") { admin(t) }.andReturn().response.contentAsString.trimEnd().lines()
        assertThat(csv[1]).endsWith(",suspended,scheduled_for")
        assertThat(csv.single { it.contains(email) }).endsWith(",$date")
        assertThat(csv.drop(2).filterNot { it.contains(email) }).allMatch { it.endsWith(",") }
    }
}

/** With the agent on and actions off, the schedule endpoints do not exist (spec §11), as `/actions` does not. */
class ScheduledActionsOffApiTest : AgentTestBase() {
    @Autowired lateinit var proposalRepo: ProposalRepository

    @Test
    fun `with actions off the schedule endpoints are 404 and an approval with a date is refused`() {
        seedPrices()
        val tenant = tenants.create("C-sched-off", "sched-off.test")
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val seat = seatIdByEmailPrefix(tenant.id, "bs-dormant-0@")
        val id = proposalRepo.openForSeat(tenant.id, seat).first { it.kind == ProposalKind.RELEASE_LICENCE }.id
        assertThat(mockMvc.get("/api/v1/agent/schedule-options") { signedIn(tenant.id) }.andReturn().response.status).isEqualTo(404)
        assertThat(
            mockMvc.put("/api/v1/agent/proposals/$id/schedule") { signedIn(tenant.id); contentType = MediaType.APPLICATION_JSON; content = """{"scheduledFor":null}""" }
                .andReturn().response.status,
        ).isEqualTo(404)
        val date = ScheduleRules.today(tenants.find(tenant.id)!!, Instant.now()).plusDays(5)
        val r = mockMvc.post("/api/v1/agent/proposals/$id/decision") {
            signedIn(tenant.id); contentType = MediaType.APPLICATION_JSON; content = """{"decision":"APPROVE","scheduledFor":"$date"}"""
        }.andReturn().response
        assertThat(r.status).isEqualTo(409)
        assertThat(objectMapper.readTree(r.contentAsString)["reason"].asText()).isEqualTo("ACTIONS_UNAVAILABLE")

        // Review fix (ruling 645): a date out of range does not hide that actions are off, for one or for a list.
        val today = ScheduleRules.today(tenants.find(tenant.id)!!, Instant.now())
        val one = mockMvc.post("/api/v1/agent/proposals/$id/decision") {
            signedIn(tenant.id); contentType = MediaType.APPLICATION_JSON; content = """{"decision":"APPROVE","scheduledFor":"$today"}"""
        }.andReturn().response
        assertThat(one.status to objectMapper.readTree(one.contentAsString)["reason"].asText()).isEqualTo(409 to "ACTIONS_UNAVAILABLE")
        val all = mockMvc.post("/api/v1/agent/proposals/approve-all") {
            signedIn(tenant.id); contentType = MediaType.APPLICATION_JSON; content = """{"ids":["$id"],"scheduledFor":"$today"}"""
        }.andReturn().response
        assertThat(all.status).isEqualTo(200)
        assertThat(objectMapper.readTree(all.contentAsString)["refused"].single()["reason"].asText()).isEqualTo("ACTIONS_UNAVAILABLE")
        assertThat(proposalRepo.find(tenant.id, id)!!.state).isEqualTo(ProposalState.PROPOSED)
    }
}
