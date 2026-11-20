package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.agent.FindingCandidate
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.BriefingComposer
import com.licencereclaim.agent.BriefingTemplate
import com.licencereclaim.agent.ProposalCandidate
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.Realisable
import com.licencereclaim.agent.RoutineKind
import com.licencereclaim.agent.RoutineSwitch
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.agent.SwitchResult
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.billing.Entitlement
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.ForwardingActivity
import com.licencereclaim.google.ForwardingEvent
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.savings.PlanType
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.hamcrest.Matchers.startsWith
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** Everything under `/api/v1/agent` with the agent on (agent spec §5), through the real request pipeline. */
class AgentApiTest : AgentTestBase() {
    @Autowired lateinit var proposalRepo: ProposalRepository
    @Autowired lateinit var prefRepo: com.licencereclaim.persistence.AgentPreferenceRepository
    @Autowired lateinit var findingRepo: com.licencereclaim.persistence.FindingRepository
    @Autowired lateinit var priceRepo: com.licencereclaim.persistence.SkuPriceRepository
    @Autowired lateinit var seatRepo: com.licencereclaim.persistence.SeatRepository
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var routineRepo: AgentRoutineRepository
    @Autowired lateinit var composer: BriefingComposer
    @Autowired lateinit var props: AgentProperties

    private val base = "/api/v1/agent"

    /** The fixture scan, with the connected admin's credential saved first so the sample briefing is queued. */
    private fun scanned(tag: String, adminEmail: String = "Admin@agent.test"): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-agent-api-$tag", "api-$tag.test")
        credentials.save(tenant.id, adminEmail, "refresh-$tag", listOf("scope"))
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        return tenant.id to job.id
    }

    private fun json(body: String): JsonNode = objectMapper.readTree(body)

    /** Signed in as the admin whose credential the tenant holds, unless a test says otherwise: anyone else's writes are refused (ruling 37). */
    private fun MockHttpServletRequestDsl.admin(tenantId: UUID, email: String? = credentials.adminEmail(tenantId) ?: "admin@agent.test") {
        signedIn(tenantId)
        if (email != null) sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, email)
    }

    private fun getJson(tenantId: UUID, path: String): JsonNode =
        json(mockMvc.get(path) { admin(tenantId) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)

    private fun allProposals(tenantId: UUID, state: String = "PROPOSED"): List<JsonNode> {
        val out = mutableListOf<JsonNode>()
        var page = 0
        while (true) {
            val rows = getJson(tenantId, "$base/proposals?state=$state&size=50&page=$page").toList()
            if (rows.isEmpty()) return out
            out += rows
            page++
        }
    }

    private fun decide(tenantId: UUID, id: Any, body: String) = mockMvc.post("$base/proposals/$id/decision") {
        admin(tenantId)
        contentType = MediaType.APPLICATION_JSON
        content = body
    }

    private fun propose(tenantId: UUID, body: String) = mockMvc.post("$base/proposals") {
        admin(tenantId)
        contentType = MediaType.APPLICATION_JSON
        content = body
    }

    private fun releaseOf(tenantId: UUID, seatId: UUID): JsonNode =
        allProposals(tenantId).single { it["seatId"].asText() == seatId.toString() && it["kind"].asText() == "RELEASE_LICENCE" }

    // ---- Home ----

    @Test
    fun `home carries the 58 release proposals' figures, the top 5 of them and the template's headline`() {
        val (tenantId, jobId) = scanned("home")
        val home = getJson(tenantId, "$base/home")

        assertThat(home["enabled"].asBoolean()).isTrue()
        assertThat(home["agentName"].asText()).isEqualTo("Radar")
        assertThat(home["timeZone"].asText()).describedAs("the tenant's zone, for Home's routine times").isEqualTo("Europe/Berlin")
        assertThat(home["actionsEnabled"].asBoolean()).isFalse()
        assertThat(home["jobId"].asText()).isEqualTo(jobId.toString())
        assertThat(home["scanStatus"].asText()).isIn("COMPLETE", "PARTIAL")
        assertThat(home["stale"].asBoolean()).isFalse()
        assertThat(home["scanAgeDays"].asLong()).isZero()
        assertThat(home["releaseCount"].asInt()).isEqualTo(58)
        assertThat(home["releaseMonthlyMinor"].asLong()).isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR)
        assertThat(home["releaseEstimated"].asBoolean()).describedAs("the fixture is priced from the list").isTrue()
        assertThat(home["currency"].asText()).isEqualTo("EUR")
        assertThat(home["proposals"].size()).isEqualTo(5)
        assertThat(home["proposals"].map { it["primaryEmail"].asText() }).allSatisfy { assertThat(it).endsWith("@fixture.example") }
        assertThat(home["proposalCount"].asInt()).isEqualTo(allProposals(tenantId).size)
        assertThat(home["number"]["monthlyMinor"].asLong()).isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR)
        assertThat(home["number"]["count"].asInt()).isEqualTo(FixtureDomain.EXPECTED_DORMANT_SEATS)
        assertThat(home["findingCounts"]["DORMANT_SEAT"].asInt()).isEqualTo(FixtureDomain.EXPECTED_DORMANT_SEATS - 5)
        assertThat(home["routines"].map { it["kind"].asText() }).containsExactly("WEEKLY_BRIEFING", "RENEWAL_COUNTDOWN", "CHANGES")
        assertThat(home["sampleSentAt"].isNull).isFalse()

        val tenant = tenants.find(tenantId)!!
        val facts = composer.factsFor(tenant, jobs.find(tenantId, jobId)!!, sample = false)!!
        val template = BriefingTemplate.write(facts)
        assertThat(home["lead"]["headline"].asText()).isEqualTo(template.headline)
            .contains("916.90 EUR a month on 60 seats: 55 unused in 90 days, 5 suspended")
        assertThat(home["lead"]["text"].asText()).startsWith("You're paying 916.90 EUR a month")
        assertThat(home["lead"]["writtenBy"].asText()).isEqualTo("TEMPLATE")
        // The top 5 are the email's top 5, biggest figure first.
        assertThat(home["proposals"].map { UUID.fromString(it["id"].asText()) }).isEqualTo(facts.proposals.map { it.id })

        mockMvc.get("$base/home?jobId=$jobId") { admin(tenantId) }.andExpect { status { isOk() } }
        mockMvc.get("$base/home?jobId=${UUID.randomUUID()}") { admin(tenantId) }.andExpect { status { isNotFound() } }
        mockMvc.get("$base/home").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `home counts the releases it sums, so a proposal priced in another currency is in neither`() {
        val (tenantId, _) = scanned("home-currency")
        val moved = jdbc.sql("select id, monthly_minor from agent_proposal where tenant_id = ? and kind = 'RELEASE_LICENCE' order by id limit 1")
            .param(tenantId).query().singleRow()
        jdbc.sql("update agent_proposal set currency = 'GBP' where id = ?").param(moved["id"]).update()
        val home = getJson(tenantId, "$base/home")
        assertThat(home["releaseCount"].asInt()).isEqualTo(57)
        assertThat(home["openReleaseCount"].asInt()).describedAs("every open release, which is what approve-all would list").isEqualTo(58)
        assertThat(home["releaseMonthlyMinor"].asLong()).isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR - (moved["monthly_minor"] as Number).toLong())
    }

    @Test
    fun `home before any scan says nothing yet and shows the routines`() {
        val tenant = tenants.create("C-agent-api-empty", "api-empty.test")
        mockMvc.get("$base/home") { admin(tenant.id) }.andExpect {
            status { isOk() }
            jsonPath("$.jobId") { value(null) }
            jsonPath("$.lead") { value(null) }
            jsonPath("$.proposals.length()") { value(0) }
            jsonPath("$.routines.length()") { value(3) }
            jsonPath("$.stale") { value(false) }
        }
    }

    @Test
    fun `home flags a scan older than 14 days as stale`() {
        val (tenantId, jobId) = scanned("home-stale")
        // Twenty of the tenant's calendar days, not 20 x 24 hours: across a clock change those differ for an hour each night.
        jobs.backdateStartedAt(jobId, Instant.now().atZone(tenants.find(tenantId)!!.timeZone).minusDays(20).toInstant())
        mockMvc.get("$base/home") { admin(tenantId) }.andExpect {
            status { isOk() }
            jsonPath("$.stale") { value(true) }
            jsonPath("$.scanAgeDays") { value(20) }
        }
    }

    @Test
    fun `home after a second scan lists what changed`() {
        val (tenantId, _) = scanned("home-changes")
        orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.clientWithout("bs-dormant-0"), FixtureDomain.TODAY)
        val home = getJson(tenantId, "$base/home")
        val gone = home["changes"].single { it["kind"].asText() == "USERS_GONE" }
        assertThat(gone["count"].asInt()).isEqualTo(1)
        assertThat(gone["monthlyMinor"].isNull).isTrue()
        assertThat(gone["estimated"].asBoolean()).isFalse()
        val released = home["changes"].single { it["kind"].asText() == "RELEASED" }
        assertThat(released["monthlyMinor"].asLong()).isEqualTo(1380)
        assertThat(released["estimated"].asBoolean()).describedAs("a list price fed it").isTrue()
        assertThat(home["changes"].map { it["kind"].asText() }).allSatisfy { assertThat(it).isIn(com.licencereclaim.api.dto.ChangeLineDto.KINDS) }
        assertThat(home["changes"].map { it["count"].asInt() }).allSatisfy { assertThat(it).isPositive() }
        assertThat(home["watch"].map { it["count"].asInt() }).allSatisfy { assertThat(it).isPositive() }
    }

    @Test
    fun `home sends a watch line for add-ons on idle accounts, with no figure while none is priced`() {
        val (tenantId, jobId) = scanned("home-addon-watch")
        val seat = seatRepo.emails(tenantId).keys.first()
        findingRepo.reconcile(
            tenantId, jobId, Instant.now(),
            listOf(FindingCandidate(FindingKind.ADDON_ON_IDLE_SEAT, SubjectType.SEAT, seat, "1010380002", null, null, null, com.licencereclaim.dormancy.Confidence.HIGH, mapOf("productId" to "101038", "holder" to "DORMANT"))),
            findingRepo.open(tenantId).map { it.key }.toSet(),
        )
        val line = getJson(tenantId, "$base/home")["watch"].single { it["kind"].asText() == "ADDON_ON_IDLE_SEAT" }
        assertThat(line["count"].asInt()).isEqualTo(1)
        assertThat(line["monthlyMinor"].isNull).isTrue()
        assertThat(line["estimated"].asBoolean()).isFalse()
    }

    private fun addOnFinding(seat: UUID, sku: String, minor: Long?, currency: com.licencereclaim.money.Currency?) = FindingCandidate(
        FindingKind.ADDON_ON_IDLE_SEAT, SubjectType.SEAT, seat, sku, minor, currency,
        minor?.let { com.licencereclaim.pricing.PriceProvenance.ADMIN_DECLARED }, com.licencereclaim.dormancy.Confidence.HIGH,
        mapOf("productId" to "101038", "holder" to "DORMANT"),
    )

    private fun watchAddOns(tenantId: UUID, jobId: UUID, vararg candidates: FindingCandidate): JsonNode {
        findingRepo.reconcile(tenantId, jobId, Instant.now(), candidates.toList(), findingRepo.open(tenantId).map { it.key }.toSet())
        return getJson(tenantId, "$base/home")["watch"].single { it["kind"].asText() == "ADDON_ON_IDLE_SEAT" }
    }

    @Test
    fun `the add-on watch line has a figure only when every finding's SKU is priced in the tenant's currency`() {
        // Ruling 196: priced from the declared rates as they are now, not the figure the scan stored.
        fun line(tag: String, figures: (com.licencereclaim.money.Currency, com.licencereclaim.money.Currency) -> List<Pair<Long?, com.licencereclaim.money.Currency?>>): JsonNode {
            val (tenantId, jobId) = scanned("addon-watch-$tag")
            val currency = tenants.find(tenantId)!!.currency
            val other = com.licencereclaim.money.Currency.entries.first { it != currency }
            val seats = seatRepo.emails(tenantId).keys.toList()
            figures(currency, other).forEachIndexed { n, (minor, cur) ->
                if (minor != null) priceRepo.upsertOverride(tenantId, "s$n", com.licencereclaim.money.Money(minor, cur!!), "admin@x.test")
            }
            val candidates = figures(currency, other).mapIndexed { n, _ -> addOnFinding(seats[n], "s$n", null, null) }
            return watchAddOns(tenantId, jobId, *candidates.toTypedArray())
        }
        val mixed = line("mixed") { c, _ -> listOf(900L to c, null to null) }
        assertThat(mixed["count"].asInt()).isEqualTo(2)
        assertThat(mixed["monthlyMinor"].isNull).describedAs("mixed priced/unpriced: no partial figure, so the unpriced note shows").isTrue()

        val priced = line("priced") { c, _ -> listOf(900L to c, 600L to c) }
        assertThat(priced["monthlyMinor"].asLong()).isEqualTo(1500)
        assertThat(priced["currency"].asText()).isNotBlank()

        val foreign = line("foreign") { c, o -> listOf(900L to c, 600L to o) }
        assertThat(foreign["monthlyMinor"].isNull).describedAs("a figure in another currency is never summed").isTrue()
    }

    @Test
    fun `a price declared after the scan reaches the add-on watch line at once, not at the next scan (ruling 196)`() {
        val (tenantId, jobId) = scanned("addon-watch-repriced")
        val currency = tenants.find(tenantId)!!.currency
        val seat = seatRepo.emails(tenantId).keys.first()
        assertThat(watchAddOns(tenantId, jobId, addOnFinding(seat, "1010380002", null, null))["monthlyMinor"].isNull).isTrue()

        priceRepo.upsertOverride(tenantId, "1010380002", com.licencereclaim.money.Money(900, currency), "admin@x.test")

        val line = getJson(tenantId, "$base/home")["watch"].single { it["kind"].asText() == "ADDON_ON_IDLE_SEAT" }
        assertThat(line["monthlyMinor"].asLong()).isEqualTo(900)
        assertThat(line["currency"].asText()).isEqualTo(currency.name)
        assertThat(line["estimated"].asBoolean()).describedAs("an admin's own rate").isFalse()

        priceRepo.deleteOverride(tenantId, "1010380002")
        assertThat(getJson(tenantId, "$base/home")["watch"].single { it["kind"].asText() == "ADDON_ON_IDLE_SEAT" }["monthlyMinor"].isNull)
            .describedAs("withdrawn: no figure, though the finding was once priced").isTrue()
    }

    @Test
    fun `the add-on watch line leaves out seats the admin ignores, and set-aside findings`() {
        val (tenantId, jobId) = scanned("addon-watch-ignored")
        val (a, b, c) = seatRepo.emails(tenantId).keys.toList().let { Triple(it[0], it[1], it[2]) }
        watchAddOns(tenantId, jobId, addOnFinding(a, "s1", null, null), addOnFinding(b, "s2", null, null), addOnFinding(c, "s3", null, null))
        prefRepo.add(tenantId, com.licencereclaim.agent.PreferenceKind.IGNORE_SEAT, a.toString(), null, "admin@x.test")
        val f = findingRepo.open(tenantId).single { it.kind == FindingKind.ADDON_ON_IDLE_SEAT && it.subjectId == b }
        findingRepo.setAdminState(tenantId, f.id, com.licencereclaim.agent.AdminState.IGNORED, null, "set aside")
        val line = getJson(tenantId, "$base/home")["watch"].single { it["kind"].asText() == "ADDON_ON_IDLE_SEAT" }
        assertThat(line["count"].asInt()).isEqualTo(1)
    }

    // Ruling 197: an add-on release is on a plan of its own; the plan-qualified release total is the Workspace releases' only.
    @Test
    fun `an add-on release is marked on its DTO and summed apart from Home's release total`() {
        val (tenantId, jobId) = scanned("home-addon-release")
        val before = getJson(tenantId, "$base/home")
        val currency = tenants.find(tenantId)!!.currency
        val seat = seatRepo.emails(tenantId).keys.first()
        findingRepo.reconcile(tenantId, jobId, Instant.now(), listOf(addOnFinding(seat, "1010380002", 1000, currency)), findingRepo.open(tenantId).map { it.key }.toSet())
        val f = findingRepo.open(tenantId).single { it.kind == FindingKind.ADDON_ON_IDLE_SEAT }
        val now = Instant.now()
        val id = proposalRepo.insertAll(
            tenantId,
            listOf(
                ProposalCandidate(
                    ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat, "1010380002", listOf(f.id), 1000, currency,
                    com.licencereclaim.pricing.PriceProvenance.ADMIN_DECLARED, Realisable.UNKNOWN_PLAN,
                    com.licencereclaim.agent.ProposalText.addOnRelease("DORMANT", "97", "AppSheet Enterprise Standard", 1000, currency),
                ),
            ),
            now, now.plusSeconds(86_400),
        ).single()

        val home = getJson(tenantId, "$base/home")
        assertThat(before["addOnReleaseCount"].asInt()).isZero()
        assertThat(before["addOnReleaseMonthlyMinor"].isNull).isTrue()
        assertThat(home["releaseCount"]).describedAs("Workspace releases only").isEqualTo(before["releaseCount"])
        assertThat(home["releaseMonthlyMinor"]).isEqualTo(before["releaseMonthlyMinor"])
        assertThat(home["releaseEstimated"]).isEqualTo(before["releaseEstimated"])
        assertThat(home["addOnReleaseCount"].asInt()).isEqualTo(1)
        assertThat(home["addOnReleaseMonthlyMinor"].asLong()).isEqualTo(1000)
        assertThat(home["addOnReleaseEstimated"].asBoolean()).isFalse()
        assertThat(home["openReleaseCount"].asInt()).describedAs("approve-all still lists it").isEqualTo(before["openReleaseCount"].asInt() + 1)

        val all = allProposals(tenantId)
        assertThat(all.single { it["id"].asText() == id.toString() }["addOn"].asBoolean()).isTrue()
        assertThat(all.filter { it["id"].asText() != id.toString() }).isNotEmpty.allSatisfy { assertThat(it["addOn"].asBoolean()).isFalse() }
        assertThat(getJson(tenantId, "$base/proposals/$id")["addOn"].asBoolean()).isTrue()
    }

    // ---- proposals ----

    @Test
    fun `decline shrinks the list by one, and a second decline is ALREADY_DECIDED`() {
        val (tenantId, _) = scanned("decline")
        val before = allProposals(tenantId)
        val id = before.first()["id"].asText()
        decide(tenantId, id, """{"decision":"DECLINE","reason":"still needed"}""").andExpect { status { isNoContent() } }
        assertThat(allProposals(tenantId)).hasSize(before.size - 1)
        decide(tenantId, id, """{"decision":"DECLINE"}""").andExpect {
            status { isConflict() }
            jsonPath("$.reason") { value("ALREADY_DECIDED") }
        }
        val declined = allProposals(tenantId, "DECLINED").single()
        assertThat(declined["declineReason"].asText()).isEqualTo("still needed")
        assertThat(declined["state"].asText()).isEqualTo("DECLINED")
        assertThat(declined["decidedBy"].asText()).describedAs("Activity says who decided").isEqualTo("admin@agent.test")
        assertThat(before.first()["decidedBy"].isNull).isTrue()
        decide(tenantId, before[1]["id"].asText(), """{"decision":"DECLINE","reason":"${"x".repeat(201)}"}""").andExpect { status { isBadRequest() } }
        jdbc.sql("update agent_proposal set expires_at = now() - interval '1 minute' where id = ?").param(UUID.fromString(before[1]["id"].asText())).update()
        decide(tenantId, before[1]["id"].asText(), """{"decision":"DECLINE"}""").andExpect {
            status { isConflict() }
            jsonPath("$.reason") { value("EXPIRED") }
        }
    }

    @Test
    fun `another tenant's proposal is not found`() {
        val (tenantId, _) = scanned("iso")
        val other = tenants.create("C-agent-api-iso-other", "api-iso-other.test").id
        val target = allProposals(tenantId).first()
        val id = UUID.fromString(target["id"].asText())
        val before = proposalRepo.find(tenantId, id)
        for (d in listOf("DECLINE", "SNOOZE", "DONE", "APPROVE")) {
            decide(other, id, """{"decision":"$d"}""").andExpect { status { isNotFound() } }
        }
        assertThat(proposalRepo.find(tenantId, id)).isEqualTo(before)
        mockMvc.post("$base/proposals/$id/decision") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"decision":"DECLINE"}"""
        }.andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `approve is ACTIONS_UNAVAILABLE in step 1, done is only for a review, snooze hides it`() {
        val (tenantId, _) = scanned("approve")
        val release = allProposals(tenantId).first { it["kind"].asText() == "RELEASE_LICENCE" }
        decide(tenantId, release["id"].asText(), """{"decision":"APPROVE"}""").andExpect {
            status { isConflict() }
            jsonPath("$.reason") { value("ACTIONS_UNAVAILABLE") }
        }
        decide(tenantId, release["id"].asText(), """{"decision":"DONE"}""").andExpect {
            status { isConflict() }
            jsonPath("$.reason") { value("NOT_A_REVIEW") }
        }
        assertThat(proposalRepo.find(tenantId, UUID.fromString(release["id"].asText()))!!.state).isEqualTo(com.licencereclaim.agent.ProposalState.PROPOSED)

        decide(tenantId, release["id"].asText(), """{"decision":"SNOOZE","snoozeDays":91}""").andExpect { status { isBadRequest() } }
        decide(tenantId, release["id"].asText(), """{"decision":"SNOOZE","snoozeDays":0}""").andExpect { status { isBadRequest() } }
        val count = allProposals(tenantId).size
        decide(tenantId, release["id"].asText(), """{"decision":"SNOOZE","snoozeDays":30}""").andExpect { status { isNoContent() } }
        assertThat(allProposals(tenantId)).hasSize(count - 1)
        val snoozed = proposalRepo.find(tenantId, UUID.fromString(release["id"].asText()))!!
        val today = LocalDate.now(tenants.find(tenantId)!!.timeZone)
        assertThat(snoozed.snoozedUntil).isEqualTo(today.plusDays(30))
        assertThat(snoozed.expiresAt).describedAs("does not expire while snoozed").isAfter(today.plusDays(30).atStartOfDay(ZoneOffset.UTC).toInstant())
        decide(tenantId, allProposals(tenantId).first()["id"].asText(), """{"decision":"SNOOZE"}""").andExpect { status { isNoContent() } }
        assertThat(allProposals(tenantId)).hasSize(count - 2)

        // A REVIEW the admin did in the console.
        val seat = seatIdByEmailPrefix(tenantId, "bs-active-0@")
        val now = Instant.now()
        val reviewId = proposalRepo.insertAll(
            tenantId,
            listOf(ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, seat, null, emptyList(), null, null, null, Realisable.NONE, "check", "https://admin.google.com/ac/users")),
            now, now.plus(Duration.ofDays(14)),
        ).single()
        decide(tenantId, reviewId, """{"decision":"APPROVE"}""").andExpect {
            status { isConflict() }
            jsonPath("$.reason") { value("NOT_APPROVABLE") }
        }
        decide(tenantId, reviewId, """{"decision":"DONE"}""").andExpect { status { isNoContent() } }
        assertThat(proposalRepo.find(tenantId, reviewId)!!.doneDeclaredAt).isNotNull()
        decide(tenantId, reviewId, """{"decision":"DONE"}""").andExpect {
            status { isConflict() }
            jsonPath("$.reason") { value("ALREADY_DECIDED") }
        }
        decide(tenantId, UUID.randomUUID(), """{"decision":"DECLINE"}""").andExpect { status { isNotFound() } }
        decide(tenantId, reviewId, """{"decision":"MAYBE"}""").andExpect { status { isBadRequest() } }
    }

    @Test
    fun `the action endpoints are 404 while actions are off, and approve-all refuses every id`() {
        val (tenantId, _) = scanned("actions-off")
        val release = allProposals(tenantId).first { it["kind"].asText() == "RELEASE_LICENCE" }["id"].asText()
        mockMvc.get("$base/actions") { admin(tenantId) }.andExpect { status { isNotFound() } }
        mockMvc.get("$base/actions/${UUID.randomUUID()}") { admin(tenantId) }.andExpect { status { isNotFound() } }
        mockMvc.post("$base/actions/${UUID.randomUUID()}/undo") { admin(tenantId) }.andExpect { status { isNotFound() } }
        val home = getJson(tenantId, "$base/home")
        assertThat(home["recentActions"]).isEmpty()
        assertThat(home["canSuspend"].asBoolean()).isFalse()
        assertThat(getJson(tenantId, "$base/settings")["canSuspend"].asBoolean()).isFalse()
        val refused = json(mockMvc.post("$base/proposals/approve-all") {
            admin(tenantId); contentType = MediaType.APPLICATION_JSON; content = """{"ids":["$release"]}"""
        }.andExpect { status { isOk() } }.andReturn().response.contentAsString)
        assertThat(refused["approved"]).isEmpty()
        assertThat(refused["refused"].map { it["reason"].asText() }).containsExactly("ACTIONS_UNAVAILABLE")
        val one = getJson(tenantId, "$base/proposals/$release")
        assertThat(one["state"].asText()).isEqualTo("PROPOSED")
        assertThat(one["latestAction"].isNull).isTrue()
        assertThat(one["holdReason"].isNull).isTrue()
    }

    @Test
    fun `creating a proposal - NOT_ELIGIBLE, ALREADY_PROPOSED, and after a decline it is the admin's`() {
        val (tenantId, _) = scanned("create", adminEmail = "bs-dormant-7@fixture.example")
        val active = seatIdByEmailPrefix(tenantId, "bs-active-0@")
        val dormant = seatIdByEmailPrefix(tenantId, "bs-dormant-0@")
        val suspended = seatIdByEmailPrefix(tenantId, "bs-suspended-0@")
        val connectedAdmin = seatIdByEmailPrefix(tenantId, "bs-dormant-7@")
        val standard = "1010020027"

        fun notEligible(body: String) = propose(tenantId, body).andExpect {
            status { isConflict() }
            jsonPath("$.reason") { value("NOT_ELIGIBLE") }
        }
        notEligible("""{"seatId":"$active","kind":"RELEASE_LICENCE","skuId":"$standard"}""")
        notEligible("""{"seatId":"$active","kind":"SUSPEND_USER"}""")
        notEligible("""{"seatId":"$dormant","kind":"RELEASE_LICENCE","skuId":"1010020020"}""")
        notEligible("""{"seatId":"$suspended","kind":"SUSPEND_USER"}""")
        notEligible("""{"seatId":"$connectedAdmin","kind":"SUSPEND_USER"}""")
        propose(tenantId, """{"seatId":"$dormant","kind":"RELEASE_LICENCE"}""").andExpect { status { isBadRequest() } }
        propose(tenantId, """{"seatId":"$dormant","kind":"REVIEW"}""").andExpect { status { isBadRequest() } }
        propose(tenantId, """{"seatId":"${UUID.randomUUID()}","kind":"SUSPEND_USER"}""").andExpect { status { isNotFound() } }

        val body = """{"seatId":"$dormant","kind":"RELEASE_LICENCE","skuId":"$standard"}"""
        propose(tenantId, body).andExpect {
            status { isConflict() }
            jsonPath("$.reason") { value("ALREADY_PROPOSED") }
        }
        decide(tenantId, releaseOf(tenantId, dormant)["id"].asText(), """{"decision":"DECLINE"}""").andExpect { status { isNoContent() } }
        propose(tenantId, body).andExpect {
            status { isCreated() }
            jsonPath("$.createdVia") { value("ADMIN") }
            jsonPath("$.kind") { value("RELEASE_LICENCE") }
            jsonPath("$.seatId") { value(dormant.toString()) }
            jsonPath("$.primaryEmail") { value(startsWith("bs-dormant-0@")) }
            jsonPath("$.monthlyMinor") { value(1380) }
            jsonPath("$.currency") { value("EUR") }
            jsonPath("$.provenance") { value("LIST_PRICE_ESTIMATE") }
            jsonPath("$.realisable") { value("UNKNOWN_PLAN") }
            jsonPath("$.skuName") { value(org.hamcrest.Matchers.notNullValue()) }
            jsonPath("$.daysInactive") { value(org.hamcrest.Matchers.greaterThan(90)) }
            jsonPath("$.explanation") { value(startsWith("Proposed by you. No activity for ")) }
        }
        assertThat(releaseOf(tenantId, dormant)["createdVia"].asText()).isEqualTo("ADMIN")
        propose(tenantId, body).andExpect { status { isConflict() }; jsonPath("$.reason") { value("ALREADY_PROPOSED") } }

        // Another tenant's seat does not exist here.
        val other = tenants.create("C-agent-api-create-o", "api-create-o.test").id
        mockMvc.post("$base/proposals") {
            admin(other)
            contentType = MediaType.APPLICATION_JSON
            content = body
        }.andExpect { status { isNotFound() } }
    }

    @Test
    fun `no proposal can be made before a finished scan`() {
        val tenant = tenants.create("C-agent-api-noscan", "api-noscan.test")
        val seat = seatWithNoScanHistory(tenant.id)
        propose(tenant.id, """{"seatId":"$seat","kind":"SUSPEND_USER"}""").andExpect {
            status { isConflict() }
            jsonPath("$.reason") { value("NO_SCAN") }
        }
    }

    @Test
    fun `an UNKNOWN seat and a DEGRADED seat are not eligible, the scan could not see enough`() {
        val (tenantId, _) = scanned("create-unknown")
        val unknown = seatIdByEmailPrefix(tenantId, "bs-unknown-0@")
        propose(tenantId, """{"seatId":"$unknown","kind":"SUSPEND_USER"}""").andExpect { status { isConflict() }; jsonPath("$.reason") { value("NOT_ELIGIBLE") } }
        propose(tenantId, """{"seatId":"$unknown","kind":"RELEASE_LICENCE","skuId":"1010020027"}""").andExpect { status { isConflict() }; jsonPath("$.reason") { value("NOT_ELIGIBLE") } }

        val second = orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.clientWithPartialDates(FixtureDomain.sampleDates.toSet()), FixtureDomain.TODAY)
        val degraded = results.verdicts(tenantId, second.id).first { it.confidence == com.licencereclaim.dormancy.Confidence.DEGRADED }.seatId
        propose(tenantId, """{"seatId":"$degraded","kind":"SUSPEND_USER"}""").andExpect { status { isConflict() }; jsonPath("$.reason") { value("NOT_ELIGIBLE") } }
    }

    private inner class ForwardingClient(private val events: List<ForwardingEvent>) : GoogleWorkspaceClient by FixtureDomain.client {
        override fun getMailForwardingEvents(start: Instant, end: Instant): ForwardingActivity =
            ForwardingActivity(events.filter { it.at >= start && it.at < end }, true, start, end)
    }

    @Test
    fun `never on a review ignores its findings, and the next scan does not raise it again`() {
        seedPrices()
        val tenant = tenants.create("C-agent-api-fwd", "api-fwd.test")
        val at = FixtureDomain.TODAY.atStartOfDay().toInstant(ZoneOffset.UTC).minus(Duration.ofDays(5))
        val client = ForwardingClient(listOf(ForwardingEvent("bs-active-0@fixture.example", "gmail.com", at), ForwardingEvent("bs-active-1@fixture.example", "outlook.com", at)))
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        val reviews = allProposals(tenant.id).filter { it["kind"].asText() == "REVIEW" && it["primaryEmail"]?.asText()?.startsWith("bs-active-") == true }
        assertThat(reviews).hasSize(2)
        assertThat(reviews.map { it["reviewOf"].asText() }).describedAs("what each review is about, for the card's words").containsOnly("MAIL_FORWARDED_OUTSIDE")
        val learned = reviews.single { it["primaryEmail"].asText().startsWith("bs-active-0@") }
        decide(tenant.id, learned["id"].asText(), """{"decision":"DECLINE","reason":"a known shared inbox","never":true}""").andExpect { status { isNoContent() } }
        decide(tenant.id, reviews.single { it != learned }["id"].asText(), """{"decision":"DECLINE"}""").andExpect { status { isNoContent() } }

        val finding = getJson(tenant.id, "$base/findings?kind=MAIL_FORWARDED_OUTSIDE").single { it["primaryEmail"].asText().startsWith("bs-active-0@") }
        assertThat(finding["adminState"].asText()).isEqualTo("IGNORED")
        assertThat(finding["ignoreReason"].asText()).isEqualTo("a known shared inbox")
        assertThat(getJson(tenant.id, "$base/preferences").size()).describedAs("a review teaches no seat preference").isZero()

        jdbc.sql("update agent_proposal set decided_at = decided_at - interval '100 days' where tenant_id = ? and state = 'DECLINED'").param(tenant.id).update()
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        val again = allProposals(tenant.id).filter { it["kind"].asText() == "REVIEW" && it["primaryEmail"]?.asText()?.startsWith("bs-active-") == true }
        assertThat(again.map { it["primaryEmail"].asText() }).describedAs("only the control's review returns").allSatisfy { assertThat(it).startsWith("bs-active-1@") }
        assertThat(again).hasSize(1)
    }

    @Test
    fun `an admin seat is not eligible`() {
        val (tenantId, jobId) = scanned("create-admin")
        val dormant = seatIdByEmailPrefix(tenantId, "bs-dormant-3@")
        // The fixture's hygiene report has the seat; it now holds an admin role.
        assertThat(jdbc.sql("update seat_hygiene set admin_roles = 1 where tenant_id = ? and scan_job_id = ? and seat_id = ?")
            .params(tenantId, jobId, dormant).update()).isEqualTo(1)
        decide(tenantId, allProposals(tenantId).single { it["seatId"].asText() == dormant.toString() && it["kind"].asText() == "SUSPEND_USER" }["id"].asText(), """{"decision":"DECLINE"}""")
        propose(tenantId, """{"seatId":"$dormant","kind":"SUSPEND_USER"}""").andExpect {
            status { isConflict() }
            jsonPath("$.reason") { value("NOT_ELIGIBLE") }
        }
    }

    @Test
    fun `decline with never teaches the agent, so the next scan proposes nothing on that seat`() {
        val (tenantId, _) = scanned("never")
        val learned = seatIdByEmailPrefix(tenantId, "bs-dormant-1@")
        val control = seatIdByEmailPrefix(tenantId, "bs-dormant-2@")
        decide(tenantId, releaseOf(tenantId, learned)["id"].asText(), """{"decision":"DECLINE","reason":"keeps the archive","never":true}""")
            .andExpect { status { isNoContent() } }
        decide(tenantId, releaseOf(tenantId, control)["id"].asText(), """{"decision":"DECLINE"}""").andExpect { status { isNoContent() } }
        // The seat's other open proposal (the suspension) goes with it; the control seat's stays.
        assertThat(allProposals(tenantId).filter { it["seatId"].asText() == learned.toString() }).isEmpty()
        assertThat(allProposals(tenantId).filter { it["seatId"].asText() == control.toString() }.map { it["kind"].asText() }).containsExactly("SUSPEND_USER")

        val prefs = getJson(tenantId, "$base/preferences")
        val pref = prefs.single()
        assertThat(pref["kind"].asText()).isEqualTo("IGNORE_SEAT")
        assertThat(pref["value"].asText()).isEqualTo(learned.toString())
        assertThat(pref["label"].asText()).startsWith("bs-dormant-1@")
        assertThat(pref["reason"].asText()).isEqualTo("keeps the archive")

        // Past the decline cool-down, so only the preference can keep the seat out.
        jdbc.sql("update agent_proposal set decided_at = decided_at - interval '100 days' where tenant_id = ? and state = 'DECLINED'").param(tenantId).update()
        orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val open = allProposals(tenantId)
        assertThat(open.filter { it["seatId"].asText() == learned.toString() }).isEmpty()
        assertThat(open.filter { it["seatId"].asText() == control.toString() }.map { it["kind"].asText() }).contains("RELEASE_LICENCE")
    }

    // ---- findings ----

    @Test
    fun `findings page by kind and seat, with the address, and their state can be set`() {
        val (tenantId, _) = scanned("findings")
        val dormant = getJson(tenantId, "$base/findings?kind=DORMANT_SEAT&size=200")
        assertThat(dormant.size()).isEqualTo(FixtureDomain.EXPECTED_DORMANT_SEATS - 5)
        assertThat(dormant.map { it["primaryEmail"].asText() }).allSatisfy { assertThat(it).endsWith("@fixture.example") }
        assertThat(getJson(tenantId, "$base/findings?kind=DORMANT_SEAT&size=10&page=1").size()).isEqualTo(10)
        val seat = seatIdByEmailPrefix(tenantId, "bs-dormant-0@")
        val forSeat = getJson(tenantId, "$base/findings?seatId=$seat")
        assertThat(forSeat.map { it["seatId"].asText() }.toSet()).containsExactly(seat.toString())
        val id = forSeat.first { it["kind"].asText() == "DORMANT_SEAT" }["id"].asText()

        fun putState(body: String, as_: UUID = tenantId) = mockMvc.put("$base/findings/$id/state") {
            admin(as_)
            contentType = MediaType.APPLICATION_JSON
            content = body
        }
        putState("""{"state":"SNOOZED"}""").andExpect {
            status { isBadRequest() }
            jsonPath("$.error") { value("SNOOZE_NEEDS_DATE") }
        }
        putState("""{"state":"SNOOZED","until":"2000-01-01"}""").andExpect { status { isBadRequest() } }
        val other = tenants.create("C-agent-api-findings-o", "api-findings-o.test").id
        putState("""{"state":"IGNORED","reason":"x"}""", other).andExpect { status { isNotFound() } }
        val until = LocalDate.now().plusDays(10)
        putState("""{"state":"SNOOZED","until":"$until"}""").andExpect { status { isNoContent() } }
        mockMvc.get("$base/findings?seatId=$seat&kind=DORMANT_SEAT") { admin(tenantId) }.andExpect {
            status { isOk() }
            jsonPath("$[0].adminState") { value("SNOOZED") }
            jsonPath("$[0].snoozedUntil") { value(until.toString()) }
            jsonPath("$[0].monthlyMinor") { value(1380) }
        }
        putState("""{"state":"IGNORED","reason":"shared inbox"}""").andExpect { status { isNoContent() } }
        putState("""{"state":"OPEN"}""").andExpect { status { isNoContent() } }
        mockMvc.put("$base/findings/${UUID.randomUUID()}/state") {
            admin(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"state":"OPEN"}"""
        }.andExpect { status { isNotFound() } }
    }

    // ---- routines ----

    @Test
    fun `switching the weekly briefing on needs the signed-in admin's address, and GET shows it on`() {
        val (tenantId, _) = scanned("routine", adminEmail = "Finance.Admin@API-routine.test")
        fun put(kind: String, body: String, email: String?) = mockMvc.put("$base/routines/$kind") {
            admin(tenantId, email)
            contentType = MediaType.APPLICATION_JSON
            content = body
        }
        put("WEEKLY_BRIEFING", """{"enabled":true}""", null).andExpect {
            status { isConflict() }
            jsonPath("$.reason") { value("SIGN_IN_AGAIN") }
        }
        put("WEEKLY_BRIEFING", """{"enabled":true}""", "Finance.Admin@API-routine.test").andExpect {
            status { isOk() }
            jsonPath("$.enabled") { value(true) }
            jsonPath("$.recipient") { value("finance.admin@api-routine.test") }
        }
        val weekly = getJson(tenantId, "$base/routines").single { it["kind"].asText() == "WEEKLY_BRIEFING" }
        assertThat(weekly["enabled"].asBoolean()).isTrue()
        assertThat(weekly["recipient"].asText()).isEqualTo("finance.admin@api-routine.test")
        assertThat(weekly["available"].asBoolean()).isTrue()
        assertThat(weekly["nextRunAt"].isNull).isFalse()

        put("WEEKLY_BRIEFING", """{"enabled":false}""", null).andExpect {
            status { isOk() }
            jsonPath("$.enabled") { value(false) }
        }
        assertThat(routineRepo.find(tenantId, RoutineKind.WEEKLY_BRIEFING)!!.recipient).describedAs("kept for later").isEqualTo("finance.admin@api-routine.test")
        put("CHANGES", """{"enabled":false}""", null).andExpect { status { isOk() }; jsonPath("$.enabled") { value(false) } }
        put("NOT_A_ROUTINE", """{"enabled":true}""", "Finance.Admin@API-routine.test").andExpect { status { isBadRequest() } }
    }

    @Test
    fun `only the routines with content of their own are listed or switchable`() {
        val (tenantId, _) = scanned("renewal")
        assertThat(getJson(tenantId, "$base/routines").map { it["kind"].asText() }).containsExactly("WEEKLY_BRIEFING", "RENEWAL_COUNTDOWN", "CHANGES")
        mockMvc.put("$base/routines/MONTHLY_SAVINGS_STATEMENT") {
            admin(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"enabled":true}"""
        }.andExpect { status { isNotFound() } }
        assertThat(routineRepo.find(tenantId, RoutineKind.MONTHLY_SAVINGS_STATEMENT)).isNull()
    }

    @Test
    fun `the renewal countdown is offered only on an annual plan with a renewal ahead, and a refusal says why`() {
        val (tenantId, _) = scanned("renewal-api")
        fun listed() = getJson(tenantId, "$base/routines").single { it["kind"].asText() == "RENEWAL_COUNTDOWN" }
        fun switchOn() = mockMvc.put("$base/routines/RENEWAL_COUNTDOWN") {
            admin(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"enabled":true}"""
        }
        for (plan in listOf(PlanType.FLEXIBLE, PlanType.UNKNOWN)) {
            // A date declared on another plan changes nothing: there is no commitment to renew.
            tenants.updatePlan(tenantId, plan, LocalDate.now().plusDays(50))
            assertThat(listed()["available"].asBoolean()).isFalse()
            assertThat(listed()["unavailableReason"].asText()).isEqualTo("NOT_ANNUAL")
            switchOn().andExpect { status { isConflict() }; jsonPath("$.reason") { value("NOT_ANNUAL") } }
        }
        assertThat(routineRepo.find(tenantId, RoutineKind.RENEWAL_COUNTDOWN)).isNull()

        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, LocalDate.now().plusDays(50))
        assertThat(listed()["available"].asBoolean()).isTrue()
        switchOn().andExpect { status { isOk() }; jsonPath("$.enabled") { value(true) } }

        // Left on, then the plan changed: said to be sending nothing, with no time promised.
        tenants.updatePlan(tenantId, PlanType.FLEXIBLE, null)
        assertThat(listed()["enabled"].asBoolean()).isTrue()
        assertThat(listed()["unavailableReason"].asText()).isEqualTo("NOT_ANNUAL")
        assertThat(listed()["nextRunAt"].isNull).isTrue()
        assertThat(listed()["firstSendSoon"].asBoolean()).isFalse()
    }

    @Test
    fun `the renewal countdown needs a renewal date`() {
        val (tenantId, _) = scanned("renewal-switch")
        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, null)
        val switch = RoutineSwitch(props, routineRepo, jobs, Entitlement.EVERYONE, Clock.systemUTC())
        fun countdown() = switch.statuses(tenants.find(tenantId)!!).single { it.kind == RoutineKind.RENEWAL_COUNTDOWN }
        assertThat(countdown().available).isFalse()
        assertThat(countdown().unavailableReason).isEqualTo("NO_RENEWAL_DATE")
        assertThat(switch.set(tenants.find(tenantId)!!, RoutineKind.RENEWAL_COUNTDOWN, true, "admin@x.test")).isEqualTo(SwitchResult.Refused("NO_RENEWAL_DATE"))

        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, LocalDate.now().plusDays(200))
        val on = switch.set(tenants.find(tenantId)!!, RoutineKind.RENEWAL_COUNTDOWN, true, "admin@x.test") as SwitchResult.Done
        assertThat(on.status.enabled).isTrue()
        assertThat(on.status.firstSendSoon).isFalse()
        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, LocalDate.now().minusDays(2))
        assertThat(countdown().unavailableReason).isEqualTo("RENEWAL_DATE_PASSED")
    }

    /** Sunday 1 November 2026: 08:00 and Wednesday 28 October 12:00 in Berlin (CET). */
    private fun switchAt(instant: String) =
        RoutineSwitch(props, routineRepo, jobs, Entitlement.EVERYONE, Clock.fixed(Instant.parse(instant), ZoneOffset.UTC))

    @Test
    fun `switching on within 24 hours of the next period skips the catch-up, earlier it sends one soon`() {
        val (tenantId, _) = scanned("catch-up")
        val tenant = tenants.find(tenantId)!!

        val sunday = switchAt("2026-11-01T07:00:00Z").set(tenant, RoutineKind.WEEKLY_BRIEFING, true, "Admin@x.test") as SwitchResult.Done
        assertThat(routineRepo.find(tenantId, RoutineKind.WEEKLY_BRIEFING)!!.lastPeriod).isEqualTo("2026-W44")
        assertThat(routineRepo.find(tenantId, RoutineKind.WEEKLY_BRIEFING)!!.lastRunAt).isNull()
        assertThat(sunday.status.firstSendSoon).isFalse()
        assertThat(sunday.status.nextRunAt).isEqualTo(Instant.parse("2026-11-02T06:00:00Z"))
        assertThat(sunday.status.recipient).isEqualTo("admin@x.test")

        val (other, _) = scanned("catch-up-wed")
        val wednesday = switchAt("2026-10-28T11:00:00Z").set(tenants.find(other)!!, RoutineKind.WEEKLY_BRIEFING, true, "admin@y.test") as SwitchResult.Done
        assertThat(routineRepo.find(other, RoutineKind.WEEKLY_BRIEFING)!!.lastPeriod).isNull()
        assertThat(wednesday.status.firstSendSoon).isTrue()
        assertThat(wednesday.status.nextRunAt).isEqualTo(Instant.parse("2026-10-28T11:00:00Z").plusMillis(props.sweepIntervalMs))

        val unpaid = RoutineSwitch(props, routineRepo, jobs, { false }, Clock.systemUTC())
        assertThat(unpaid.statuses(tenant).map { it.unavailableReason }.toSet()).containsExactly("PAID_FEATURE")
        assertThat(unpaid.set(tenant, RoutineKind.CHANGES, true, "a@x.test")).isEqualTo(SwitchResult.Refused("PAID_FEATURE"))
    }

    @Test
    fun `settings says what a stale scan does, the countdown still goes and the monthly statement waits`() {
        val (tenantId, job) = scanned("stale-status")
        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2026, 12, 2))
        jobs.backdateStartedAt(job, Instant.parse("2026-05-01T00:00:00Z"))
        val now = Instant.parse("2026-11-03T08:00:00Z")
        routineRepo.set(tenantId, RoutineKind.RENEWAL_COUNTDOWN, true, "admin@x.test", "admin@x.test", now)
        routineRepo.set(tenantId, RoutineKind.MONTHLY_SAVINGS_STATEMENT, true, "admin@x.test", "admin@x.test", now)
        fun status(kind: RoutineKind) = RoutineSwitch(props, routineRepo, jobs, Entitlement.EVERYONE, Clock.fixed(now, ZoneOffset.UTC)).statuses(tenants.find(tenantId)!!).single { it.kind == kind }

        val countdown = status(RoutineKind.RENEWAL_COUNTDOWN)
        assertThat(countdown.firstSendSoon).isTrue()
        assertThat(countdown.nextRunAt).isEqualTo(now.plusMillis(props.sweepIntervalMs))

        val monthly = status(RoutineKind.MONTHLY_SAVINGS_STATEMENT)
        assertThat(monthly.firstSendSoon).describedAs("it speaks money, so it waits for a fresh scan").isFalse()
        assertThat(monthly.nextRunAt).isNull()

        // Sent: the next email is the next threshold's.
        routineRepo.markRun(tenantId, RoutineKind.RENEWAL_COUNTDOWN, "R30|2026-12-02", now)
        val after = status(RoutineKind.RENEWAL_COUNTDOWN)
        assertThat(after.firstSendSoon).isFalse()
        assertThat(after.nextRunAt).isEqualTo(Instant.parse("2026-11-16T06:00:00Z"))
    }

    @Test
    fun `settings says a countdown held for the weekly briefing goes tomorrow, not within minutes`() {
        val (tenantId, job) = scanned("held-status")
        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2026, 12, 2))
        val monday = Instant.parse("2026-11-02T06:00:00Z") // 07:00 in Berlin
        jobs.backdateStartedAt(job, monday.minus(Duration.ofHours(1)))
        routineRepo.set(tenantId, RoutineKind.RENEWAL_COUNTDOWN, true, "admin@x.test", "admin@x.test", monday)
        routineRepo.set(tenantId, RoutineKind.WEEKLY_BRIEFING, true, "admin@x.test", "admin@x.test", monday)
        fun countdown(at: Instant) = RoutineSwitch(props, routineRepo, jobs, Entitlement.EVERYONE, Clock.fixed(at, ZoneOffset.UTC)).statuses(tenants.find(tenantId)!!).single { it.kind == RoutineKind.RENEWAL_COUNTDOWN }

        val held = countdown(monday)
        assertThat(held.firstSendSoon).isFalse()
        assertThat(held.nextRunAt).isEqualTo(Instant.parse("2026-11-03T06:00:00Z"))

        val tuesday = Instant.parse("2026-11-03T06:00:00Z")
        assertThat(countdown(tuesday).firstSendSoon).isTrue()

        // Stale: the fixed notice is not held.
        jobs.backdateStartedAt(job, monday.minus(Duration.ofDays(200)))
        assertThat(countdown(monday).firstSendSoon).isTrue()
    }

    @Test
    fun `a routine left on after the plan lapsed promises no email`() {
        val (tenantId, _) = scanned("lapsed")
        routineRepo.set(tenantId, RoutineKind.WEEKLY_BRIEFING, true, "admin@x.test", "admin@x.test", Instant.now())
        val tenant = tenants.find(tenantId)!!
        val at = Clock.fixed(Instant.parse("2026-12-07T08:00:00Z"), ZoneOffset.UTC)
        val paid = RoutineSwitch(props, routineRepo, jobs, Entitlement.EVERYONE, at).statuses(tenant).single { it.kind == RoutineKind.WEEKLY_BRIEFING }
        assertThat(paid.firstSendSoon).describedAs("the control: on a paid plan it is due").isTrue()

        val lapsed = RoutineSwitch(props, routineRepo, jobs, { false }, at).statuses(tenant).single { it.kind == RoutineKind.WEEKLY_BRIEFING }

        assertThat(lapsed.enabled).isTrue()
        assertThat(lapsed.unavailableReason).isEqualTo("PAID_FEATURE")
        assertThat(lapsed.firstSendSoon).isFalse()
        assertThat(lapsed.nextRunAt).isNull()
    }

    // ---- activity ----

    @Test
    fun `activity lists the sample briefing without its body, and one message with it`() {
        val (tenantId, _) = scanned("activity", adminEmail = "Admin@api-activity.test")
        val list = getJson(tenantId, "$base/activity")
        val sample = list.single()
        assertThat(sample["sample"].asBoolean()).isTrue()
        assertThat(sample["routineKind"].asText()).isEqualTo("WEEKLY_BRIEFING")
        assertThat(sample["recipient"].asText()).isEqualTo("admin@api-activity.test")
        assertThat(sample["renderedText"].isNull).isTrue()
        assertThat(sample["subject"].asText()).startsWith("A first look at api-activity.test: ")
        mockMvc.get("$base/activity/${sample["id"].asText()}") { admin(tenantId) }.andExpect {
            status { isOk() }
            jsonPath("$.renderedText") { value(org.hamcrest.Matchers.containsString("916.90 EUR")) }
            jsonPath("$.writtenBy") { value("TEMPLATE") }
        }
        val other = tenants.create("C-agent-api-activity-o", "api-activity-o.test").id
        mockMvc.get("$base/activity/${sample["id"].asText()}") { admin(other) }.andExpect { status { isNotFound() } }
        assertThat(getJson(other, "$base/activity").size()).isZero()
        assertThat(getJson(tenantId, "$base/activity?page=1").size()).isZero()
    }

    // ---- preferences ----

    @Test
    fun `preferences are added once, listed and deleted`() {
        val (tenantId, _) = scanned("prefs")
        val seat = seatIdByEmailPrefix(tenantId, "bs-dormant-4@")
        fun add(body: String) = mockMvc.post("$base/preferences") {
            admin(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = body
        }
        val created = json(
            add("""{"kind":"IGNORE_SEAT","value":"$seat","reason":"board member"}""")
                .andExpect { status { isCreated() } }.andReturn().response.contentAsString,
        )
        assertThat(created["label"].asText()).startsWith("bs-dormant-4@")
        assertThat(created["createdBy"].asText()).isEqualTo("admin@agent.test")
        // The seat's open release and suspension are withdrawn with it.
        assertThat(allProposals(tenantId).filter { it["seatId"].asText() == seat.toString() }).isEmpty()
        add("""{"kind":"IGNORE_SEAT","value":"$seat"}""").andExpect { status { isConflict() }; jsonPath("$.reason") { value("ALREADY_SET") } }
        add("""{"kind":"IGNORE_SEAT","value":"${UUID.randomUUID()}"}""").andExpect { status { isBadRequest() } }
        add("""{"kind":"IGNORE_SEAT","value":"not-a-uuid"}""").andExpect { status { isBadRequest() } }
        add("""{"kind":"IGNORE_KIND","value":"NOT_A_KIND"}""").andExpect { status { isBadRequest() } }
        add("""{"kind":"IGNORE_OU","value":"no-slash"}""").andExpect { status { isBadRequest() } }
        add("""{"kind":"IGNORE_KIND","value":"THIRD_PARTY_APP"}""").andExpect { status { isCreated() }; jsonPath("$.label") { value("THIRD_PARTY_APP") } }
        add("""{"kind":"IGNORE_OU","value":"/Contractors"}""").andExpect { status { isCreated() } }
        add("""{"kind":"IGNORE_OU","value":"/x","reason":"${"r".repeat(201)}"}""").andExpect { status { isBadRequest() } }
        // Settings' add form takes the address the admin knows; the rule is still kept by seat id.
        val byAddress = jdbc.sql("select id, primary_email from seat where tenant_id = ? and primary_email like 'bs-dormant-5@%'")
            .param(tenantId).query { rs, _ -> rs.getObject("id", UUID::class.java) to rs.getString("primary_email") }.single()
        val viaEmail = json(
            add("""{"kind":"IGNORE_SEAT","value":"  ${byAddress.second.uppercase()} "}""")
                .andExpect { status { isCreated() } }.andReturn().response.contentAsString,
        )
        assertThat(viaEmail["value"].asText()).isEqualTo(byAddress.first.toString())
        assertThat(viaEmail["label"].asText()).isEqualTo(byAddress.second)
        add("""{"kind":"IGNORE_SEAT","value":"nobody@api-prefs.test"}""").andExpect { status { isBadRequest() }; jsonPath("$.error") { value("UNKNOWN_SEAT") } }
        assertThat(getJson(tenantId, "$base/preferences").size()).isEqualTo(4)

        val id = created["id"].asText()
        val other = tenants.create("C-agent-api-prefs-o", "api-prefs-o.test").id
        mockMvc.delete("$base/preferences/$id") { admin(other) }.andExpect { status { isNotFound() } }
        mockMvc.delete("$base/preferences/$id") { admin(tenantId) }.andExpect { status { isNoContent() } }
        mockMvc.delete("$base/preferences/$id") { admin(tenantId) }.andExpect { status { isNotFound() } }
        assertThat(getJson(tenantId, "$base/preferences").size()).isEqualTo(3)
    }

    // ---- settings ----

    @Test
    fun `settings - an unknown zone is 400, a known one and names in email stick`() {
        val tenant = tenants.create("C-agent-api-settings", "api-settings.test")
        fun put(body: String) = mockMvc.put("$base/settings") {
            admin(tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = body
        }
        mockMvc.get("$base/settings") { admin(tenant.id) }.andExpect {
            status { isOk() }
            jsonPath("$.timeZone") { value("Europe/Berlin") }
            jsonPath("$.namesInEmail") { value(false) }
            jsonPath("$.agentName") { value("Radar") }
            jsonPath("$.actionsEnabled") { value(false) }
        }
        put("""{"timeZone":"Mars/Olympus"}""").andExpect {
            status { isBadRequest() }
            jsonPath("$.error") { value("UNKNOWN_TIME_ZONE") }
        }
        put("""{"timeZone":"+02:00"}""").andExpect { status { isBadRequest() }; jsonPath("$.error") { value("UNKNOWN_TIME_ZONE") } }
        put("""{"namesInEmail":true}""").andExpect { status { isOk() }; jsonPath("$.namesInEmail") { value(true) } }
        put("""{"timeZone":"America/New_York"}""").andExpect { status { isOk() }; jsonPath("$.timeZone") { value("America/New_York") } }
        mockMvc.get("$base/settings") { admin(tenant.id) }.andExpect {
            status { isOk() }
            jsonPath("$.namesInEmail") { value(true) }
            jsonPath("$.timeZone") { value("America/New_York") }
        }
        mockMvc.get("$base/home") { admin(tenant.id) }.andExpect {
            status { isOk() }
            jsonPath("$.timeZone") { value("America/New_York") }
        }
        assertThat(tenants.find(tenant.id)!!.namesInEmail).isTrue()
        mockMvc.get("$base/settings").andExpect { status { isUnauthorized() } }
    }
}
