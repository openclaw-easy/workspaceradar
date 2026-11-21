package com.licencereclaim.api

import com.licencereclaim.agent.ActionsTestBase
import com.licencereclaim.agent.HoldReason
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.ScheduleRules
import com.licencereclaim.ask.StatementCounter
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.savings.PlanType
import com.licencereclaim.scan.SavingsRecomputeService
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/**
 * Ruling 664: a page of approvals prices its plan-changed schedules' `currentFigure` (ruling 659) from one set of reads, so the
 * statements a page costs do not grow with the number of plan-changed rows on it.
 */
@Import(StatementCounter.Wrapper::class)
class ScheduledFigureStatementsTest : ActionsTestBase() {
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var proposalRepo: ProposalRepository
    @Autowired lateinit var recompute: SavingsRecomputeService

    private val admin = "admin@agent.test"
    private val berlin = ZoneId.of("Europe/Berlin")

    /** A scanned annual tenant with [n] releases scheduled, then moved to Flexible, so all [n] are held PLAN_CHANGED. */
    private fun planChanged(tag: String, n: Int): UUID {
        seedPrices()
        val t = tenants.create("C-sched-stmts-$tag", "sched-stmts-$tag.test").id
        tenants.updatePlan(t, PlanType.ANNUAL_COMMITMENT, LocalDate.now(berlin).plusDays(120))
        credentials.save(t, admin, "refresh-$tag", listOf("scope"))
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val today = ScheduleRules.today(tenants.find(t)!!, Instant.now())
        val releases = proposalRepo.open(t, Instant.now(), today).filter { it.kind == ProposalKind.RELEASE_LICENCE }.take(n)
        releases.forEachIndexed { i, p ->
            val r = mockMvc.post("/api/v1/agent/proposals/${p.id}/decision") {
                admin(t); contentType = MediaType.APPLICATION_JSON; content = """{"decision":"APPROVE","scheduledFor":"${today.plusDays(10L + i)}"}"""
            }.andReturn().response
            assertThat(r.status).isEqualTo(200)
        }
        recompute.changePlan(t, PlanType.FLEXIBLE, null)
        assertThat(releases.map { proposalRepo.find(t, it.id)!!.holdReason }).containsOnly(HoldReason.PLAN_CHANGED)
        return t
    }

    private fun org.springframework.test.web.servlet.MockHttpServletRequestDsl.admin(t: UUID) {
        signedIn(t)
        sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, admin)
    }

    /** The statements one page of approvals costs, and how many of its rows carry a current figure. */
    private fun approvedPage(t: UUID): Pair<Int, Int> {
        val (body, statements) = StatementCounter.counting {
            mockMvc.get("/api/v1/agent/proposals?state=APPROVED") { admin(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString
        }
        val rows = objectMapper.readTree(body).let { if (it.isArray) it else it["items"] ?: it["proposals"] ?: it["content"] }
        return statements to rows.count { !it["currentFigure"].isNull }
    }

    @Test
    fun `the current figures of a page cost the same statements for one plan-changed schedule as for four`() {
        val one = planChanged("one", 1)
        val four = planChanged("four", 4)
        approvedPage(one) // warm: the first request of a context loads what later ones reuse
        val (forOne, figuresOne) = approvedPage(one)
        val (forFour, figuresFour) = approvedPage(four)
        assertThat(figuresOne to figuresFour).isEqualTo(1 to 4)
        assertThat(forFour).describedAs("statements for four plan-changed rows against one").isEqualTo(forOne)
    }
}
