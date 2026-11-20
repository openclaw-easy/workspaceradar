package com.licencereclaim.api

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.PostgresTestBase
import com.licencereclaim.agent.BriefingComposer
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.agent.FindingCandidate
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.ProposalCandidate
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.Realisable
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Ruling 542 with the Batch 3 review's paging fix (ruling 558): settings findings and their reviews hidden with the security
 * reads off are left out in the query, before the limit, so a page is full; Approve all reads a short page as "these are all".
 * A hidden row is not found by id either, for reading, deciding or approving.
 */
@AutoConfigureMockMvc
@TestPropertySource(
    properties = [
        "agent.enabled=true", "agent.actions-enabled=true", "agent.from=radar@app.test",
        "agent.app-base-url=https://app.test", "agent.link-key=${com.licencereclaim.agent.AGENT_TEST_KEY}", "agent.name=Radar",
        "licencereclaim.security-reads.preview-customer-ids=C-hidden-on",
    ],
)
@org.springframework.context.annotation.Import(com.licencereclaim.agent.RecordingMailConfig::class)
class SettingsHiddenPagingTest : PostgresTestBase() {
    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var tenants: TenantRepository
    @Autowired lateinit var seats: SeatRepository
    @Autowired lateinit var jobs: ScanJobRepository
    @Autowired lateinit var proposals: ProposalRepository
    @Autowired lateinit var findings: FindingRepository
    @Autowired lateinit var gates: FeatureGates
    @Autowired lateinit var composer: BriefingComposer
    @Autowired lateinit var decisions: com.licencereclaim.agent.ProposalDecisionService

    private val now: Instant = Instant.now().truncatedTo(ChronoUnit.MILLIS)

    /** 196 releases, then 5 settings reviews, then 5 other reviews: 206 open, 201 of them visible with the reads off. */
    private fun seed(customerId: String): Pair<UUID, UUID> {
        val t = tenants.create(customerId, "${UUID.randomUUID()}.test").id
        val user = GoogleUser("u-$customerId", "u@$customerId.test", false, false, "/", Instant.parse("2020-01-01T00:00:00Z"), null)
        val seat = seats.upsertAll(t, listOf(user)).getValue(user.id)
        val releases = (1..196).map {
            ProposalCandidate(ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat, "sku-$it", emptyList(), 1000L + it, Currency.EUR, PriceProvenance.LIST_PRICE_ESTIMATE, Realisable.NOW, "r$it")
        }
        fun review(about: FindingKind, i: Int) =
            ProposalCandidate(ProposalKind.REVIEW, SubjectType.DOMAIN, null, "x$i", emptyList(), null, null, null, Realisable.NONE, "review $i", about = about)
        proposals.insertAll(t, releases, now, now.plus(30, ChronoUnit.DAYS))
        proposals.insertAll(t, (1..5).map { review(FindingKind.SETTING_DRIVE_PUBLIC_LINKS, it) }, now.plusSeconds(1), now.plus(30, ChronoUnit.DAYS))
        proposals.insertAll(t, (6..10).map { review(FindingKind.ADMIN_ROLE, it) }, now.plusSeconds(2), now.plus(30, ChronoUnit.DAYS))
        // The settings finding first seen before three findings with no figure either, so it sorts inside a page of three.
        val forwarding = FindingCandidate(FindingKind.SETTING_FORWARDING_OUTSIDE, SubjectType.DOMAIN, null, null, null, null, null, Confidence.HIGH, emptyMap())
        findings.reconcile(t, jobs.create(t, 90).id, now, listOf(forwarding), emptySet())
        findings.reconcile(
            t, jobs.create(t, 90).id, now.plusSeconds(60),
            listOf(forwarding) + (1..3).map { FindingCandidate(FindingKind.DORMANT_SEAT, SubjectType.SEAT, seat, "sku-$it", null, null, null, Confidence.HIGH, emptyMap()) },
            emptySet(),
        )
        return t to seat
    }

    private fun page(t: UUID, path: String) =
        objectMapper.readTree(mockMvc.get(path) { signedIn(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)

    @Test
    fun `with the reads off a page of proposals is full and holds no settings review, and the next page holds the rest`() {
        val (t, _) = seed("C-hidden-off")
        val first = page(t, "/api/v1/agent/proposals?state=PROPOSED&size=200")
        assertThat(first).hasSize(200)
        assertThat(first.map { it["explanation"].asText() }).noneMatch { it in (1..5).map { i -> "review $i" } }
        val second = page(t, "/api/v1/agent/proposals?state=PROPOSED&size=200&page=1")
        assertThat(second).hasSize(1)
    }

    @Test
    fun `with the reads on every review is listed`() {
        val (t, _) = seed("C-hidden-on")
        assertThat(page(t, "/api/v1/agent/proposals?state=PROPOSED&size=200")).hasSize(200)
        assertThat(page(t, "/api/v1/agent/proposals?state=PROPOSED&size=200&page=1")).hasSize(6)
        assertThat(page(t, "/api/v1/agent/findings?size=3")).hasSize(3)
        assertThat(page(t, "/api/v1/agent/findings?size=10").map { it["kind"].asText() }).contains("SETTING_FORWARDING_OUTSIDE")
    }

    @Test
    fun `with the reads off a settings finding is left out of a page before its limit`() {
        val (t, _) = seed("C-hidden-off-f")
        // Oldest first among findings with no figure: the hidden one would have taken a place in this page.
        val rows = page(t, "/api/v1/agent/findings?size=3")
        assertThat(rows).hasSize(3)
        assertThat(rows.map { it["kind"].asText() }).containsOnly("DORMANT_SEAT")
    }

    @Test
    fun `Home's finding counts leave out the hidden settings kinds with the reads off, and count them with the reads on (final review 8)`() {
        val (off, _) = seed("C-hidden-off-home")
        val offCounts = page(off, "/api/v1/agent/home")["findingCounts"]
        assertThat(offCounts["DORMANT_SEAT"].asInt()).isEqualTo(3)
        assertThat(offCounts.has("SETTING_FORWARDING_OUTSIDE")).isFalse()

        val (on, _) = seed("C-hidden-on")
        assertThat(page(on, "/api/v1/agent/home")["findingCounts"]["SETTING_FORWARDING_OUTSIDE"].asInt()).isEqualTo(1)
    }

    @Test
    fun `a hidden settings review or finding is not found by id, for reading, deciding or approving`() {
        val (t, _) = seed("C-hidden-off-id")
        val hidden = proposals.open(t, now, java.time.LocalDate.now()).first { it.explanation == "review 1" }
        val visible = proposals.open(t, now, java.time.LocalDate.now()).first { it.explanation == "review 6" }
        mockMvc.get("/api/v1/agent/proposals/${hidden.id}") { signedIn(t) }.andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/agent/proposals/${visible.id}") { signedIn(t) }.andExpect { status { isOk() } }
        mockMvc.post("/api/v1/agent/proposals/${hidden.id}/decision") {
            signedIn(t); contentType = MediaType.APPLICATION_JSON; content = """{"decision":"DECLINE"}"""
        }.andExpect { status { isNotFound() } }
        mockMvc.post("/api/v1/agent/proposals/${hidden.id}/decision") {
            signedIn(t); contentType = MediaType.APPLICATION_JSON; content = """{"decision":"APPROVE"}"""
        }.andExpect { status { isNotFound() } }
        assertThat(proposals.find(t, hidden.id)!!.state.name).isEqualTo("PROPOSED")

        val finding = findings.open(t).first { it.kind == FindingKind.SETTING_FORWARDING_OUTSIDE }
        mockMvc.put("/api/v1/agent/findings/${finding.id}/state") {
            signedIn(t); contentType = MediaType.APPLICATION_JSON; content = """{"state":"IGNORED"}"""
        }.andExpect { status { isNotFound() } }
        assertThat(findings.find(t, finding.id)!!.adminState.name).isEqualTo("OPEN")
    }

    @Test
    fun `the briefing composer and the decision service get the application's FeatureGates, not their own default`() {
        for ((type, bean) in listOf(BriefingComposer::class.java to composer, com.licencereclaim.agent.ProposalDecisionService::class.java to decisions)) {
            val target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject<Any>(bean)
            val field = type.getDeclaredField("gates").apply { isAccessible = true }
            assertThat(field.get(target)).describedAs(type.simpleName).isSameAs(gates)
        }
    }
}
