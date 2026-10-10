package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.google.AiAddOnListing
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GeminiActivity
import com.licencereclaim.google.GeminiUserActivity
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import java.time.Instant
import java.util.UUID

/**
 * `GET /api/v1/scans/{id}/ai-seats` (docs/FEATURES.md, Batch 4 feature 1), driven end to end:
 * a real scan through [com.licencereclaim.scan.ScanOrchestrator] against the fixture domain,
 * with AI add-ons and Gemini activity layered on by delegation so the licence scan underneath
 * is exactly the one every other API test uses -- which is what lets these tests assert that
 * the AI view leaves the 916.90 EUR figure alone.
 */
class AiSeatsApiTest : ApiTestBase() {

    @Autowired private lateinit var skuPrices: SkuPriceRepository

    private val inWindow = Instant.parse("2026-09-01T10:00:00Z")

    /**
     * bp-active-0: AI add-on, used Gemini twice             -> IN_USE
     * bp-active-1: AI add-on, no Gemini events (by email)   -> NO_ACTIVITY_IN_APPS, priced by override
     * bs-dormant-0: Gemini Business, no events              -> NO_ACTIVITY_IN_APPS, unpriced
     * ent-new-0: created 10 days ago, no events             -> NOT_JUDGED (ACCOUNT_TOO_NEW)
     * ghost: holds an add-on, not on the roster             -> unmatched, not shown
     */
    private val aiAssignments = listOf(
        LicenceAssignment("bp-active-0", "101047", AI_SKU, "AI Expanded Access"),
        LicenceAssignment("BP-Active-1@fixture.example", "101047", AI_SKU, "AI Expanded Access"),
        LicenceAssignment("bs-dormant-0", "101068", GEMINI_BUSINESS_SKU, "Gemini Business"),
        LicenceAssignment("ent-new-0", "101047", AI_SKU, "AI Expanded Access"),
        LicenceAssignment("ghost@elsewhere.example", "101047", AI_SKU, "AI Expanded Access"),
    )

    private inner class AiClient(
        private val listing: AiAddOnListing = AiAddOnListing(aiAssignments, fetched = true),
        private val activityFetched: Boolean = true,
        private val throwOnListing: Boolean = false,
    ) : GoogleWorkspaceClient by FixtureDomain.client {
        var activityCalls = 0
        var askedAbout: Collection<String> = emptyList()

        override fun listAiAddOnAssignments(): AiAddOnListing {
            if (throwOnListing) throw IllegalStateException("simulated bug in the AI stage")
            return listing
        }

        override fun getGeminiActivity(start: Instant, end: Instant, userEmails: Collection<String>): GeminiActivity {
            activityCalls++
            askedAbout = userEmails
            return if (activityFetched) {
                GeminiActivity(
                    mapOf("bp-active-0@fixture.example" to GeminiUserActivity(2, inWindow)),
                    fetched = true, windowStart = start, windowEnd = end,
                )
            } else {
                GeminiActivity(emptyMap(), fetched = false, windowStart = start, windowEnd = end, unavailableReason = "PERMISSION_DENIED")
            }
        }
    }

    private fun scan(tag: String, client: GoogleWorkspaceClient): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-ai-$tag", "ai-$tag.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        return tenant.id to job.id
    }

    private fun aiView(tenantId: UUID, jobId: UUID): JsonNode = objectMapper.readTree(
        mockMvc.get("/api/v1/scans/$jobId/ai-seats") { signedIn(tenantId) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString,
    )

    private fun JsonNode.seatByEmail(prefix: String): JsonNode =
        this["seats"].single { it["primaryEmail"].asText().startsWith(prefix) }

    private fun assertSavingsUnchanged(tenantId: UUID, jobId: UUID) {
        mockMvc.get("/api/v1/scans/$jobId/savings") { signedIn(tenantId) }
            .andExpect {
                status { isOk() }
                jsonPath("$.status") { value("COMPLETE") }
                jsonPath("$.realisableNow.minorUnits") { value(FixtureDomain.EXPECTED_REALISABLE_MINOR.toInt()) }
            }
    }

    @Test
    fun `each AI seat gets its own verdict, and only priced no-activity seats are summed`() {
        seedPrices()
        val tenant = tenants.create("C-ai-mixed", "ai-mixed.test")
        skuPrices.upsertOverride(tenant.id, AI_SKU, Money(2_000, Currency.EUR), "admin@ai-mixed.test")
        // A baseline scan first: on the very first one, when each add-on was assigned is unknown.
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, AiClient(), FixtureDomain.TODAY)
        val client = AiClient()
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)

        val body = aiView(tenant.id, job.id)
        assertThat(body["state"].asText()).isEqualTo("READY")
        assertThat(body["activityFetched"].asBoolean()).isTrue()
        assertThat(body["seatCount"].asInt()).isEqualTo(4)
        assertThat(body["inUseCount"].asInt()).isEqualTo(1)
        assertThat(body["noActivityCount"].asInt()).isEqualTo(2)
        assertThat(body["notJudgedCount"].asInt()).isEqualTo(1)
        assertThat(body["seats"].map { it["primaryEmail"].asText() }).doesNotContain("ghost@elsewhere.example")

        val used = body.seatByEmail("bp-active-0@")
        assertThat(used["verdict"].asText()).isEqualTo("IN_USE")
        assertThat(used["geminiEventCount"].asInt()).isEqualTo(2)
        assertThat(Instant.parse(used["lastGeminiActivityAt"].asText())).isEqualTo(inWindow)

        // Matched by e-mail in a different case than the roster holds.
        val idle = body.seatByEmail("bp-active-1@")
        assertThat(idle["verdict"].asText()).isEqualTo("NO_ACTIVITY_IN_APPS")
        assertThat(idle["geminiEventCount"].asInt()).isZero()
        assertThat(idle["monthlyCost"]["minorUnits"].asLong()).isEqualTo(2_000)
        assertThat(idle["provenance"].asText()).isEqualTo("ADMIN_DECLARED")

        // No published price for Gemini Business and no override: unpriced, never zero (Rule 3).
        val unpriced = body.seatByEmail("bs-dormant-0@")
        assertThat(unpriced["verdict"].asText()).isEqualTo("NO_ACTIVITY_IN_APPS")
        assertThat(unpriced["monthlyCost"].isNull).isTrue()
        assertThat(unpriced["provenance"].asText()).isEqualTo("UNPRICED")

        val fresh = body.seatByEmail("ent-new-0@")
        assertThat(fresh["verdict"].asText()).isEqualTo("NOT_JUDGED")
        assertThat(fresh["notJudgedReason"].asText()).isEqualTo("ACCOUNT_TOO_NEW")

        assertThat(body["noActivityMonthlyCost"]["minorUnits"].asLong()).isEqualTo(2_000)
        assertThat(body["noActivityMonthlyCost"]["currency"].asText()).isEqualTo("EUR")
        assertThat(body["noActivityUnpricedCount"].asInt()).isEqualTo(1)
        assertThat(client.activityCalls).isEqualTo(1)
        // B9: only the four holders on the roster are asked about, by their roster address.
        assertThat(client.askedAbout).containsExactlyInAnyOrder(
            "bp-active-0@fixture.example", "bp-active-1@fixture.example", "bs-dormant-0@fixture.example", "ent-new-0@fixture.example",
        )

        // The AI view is its own figure. A dormant seat holding an add-on is not counted twice,
        // and the core savings number does not move by a cent.
        assertSavingsUnchanged(tenant.id, job.id)
    }

    @Test
    fun `on the first scan no seat without activity is judged, so no no-activity cost is claimed`() {
        val (tenantId, jobId) = scan("first", AiClient())
        val body = aiView(tenantId, jobId)

        assertThat(body["inUseCount"].asInt()).isEqualTo(1)
        assertThat(body["noActivityCount"].asInt()).isZero()
        assertThat(body["noActivityMonthlyCost"].isNull).isTrue()
        assertThat(body.seatByEmail("bp-active-1@")["notJudgedReason"].asText()).isEqualTo("FIRST_OBSERVATION")
    }

    @Test
    fun `an add-on assigned between two scans is not judged on the second -- it may be a day old`() {
        seedPrices()
        val tenant = tenants.create("C-ai-newly", "ai-newly.test")
        val withoutOne = aiAssignments.filterNot { it.userId.startsWith("BP-Active-1") }
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, AiClient(AiAddOnListing(withoutOne, fetched = true)), FixtureDomain.TODAY)
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, AiClient(), FixtureDomain.TODAY)

        val body = aiView(tenant.id, job.id)
        assertThat(body.seatByEmail("bp-active-1@")["notJudgedReason"].asText()).isEqualTo("ASSIGNED_RECENTLY")
        assertThat(body.seatByEmail("bs-dormant-0@")["verdict"].asText()).isEqualTo("NO_ACTIVITY_IN_APPS")
    }

    @Test
    fun `the window covers the scan threshold, ending at the end of the scan day`() {
        val (tenantId, jobId) = scan("window", AiClient())
        val body = aiView(tenantId, jobId)

        val end = FixtureDomain.TODAY.plusDays(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant()
        assertThat(Instant.parse(body["windowEnd"].asText())).isEqualTo(end)
        assertThat(Instant.parse(body["windowStart"].asText())).isEqualTo(end.minus(java.time.Duration.ofDays(FixtureDomain.THRESHOLD_DAYS.toLong())))
        assertThat(body["windowDegraded"].asBoolean()).isFalse()
    }

    @Test
    fun `an unreadable activity log leaves every seat unjudged -- never no-activity`() {
        val (tenantId, jobId) = scan("denied", AiClient(activityFetched = false))
        val body = aiView(tenantId, jobId)

        assertThat(body["state"].asText()).isEqualTo("READY")
        assertThat(body["activityFetched"].asBoolean()).isFalse()
        assertThat(body["activityUnavailableReason"].asText()).isEqualTo("PERMISSION_DENIED")
        assertThat(body["seatCount"].asInt()).isEqualTo(4)
        assertThat(body["noActivityCount"].asInt()).isZero()
        assertThat(body["noActivityMonthlyCost"].isNull).isTrue()
        body["seats"].forEach {
            assertThat(it["verdict"].asText()).isEqualTo("NOT_JUDGED")
            assertThat(it["notJudgedReason"].asText()).isEqualTo("ACTIVITY_UNAVAILABLE")
            assertThat(it["geminiEventCount"].isNull).describedAs("unknown, not zero").isTrue()
        }
    }

    @Test
    fun `an unreadable add-on listing is UNAVAILABLE, not an empty list, and the scan still completes`() {
        val client = AiClient(listing = AiAddOnListing(emptyList(), fetched = false, unavailableReason = "PERMISSION_DENIED"))
        val (tenantId, jobId) = scan("listing-denied", client)
        val body = aiView(tenantId, jobId)

        assertThat(body["status"].asText()).isEqualTo("COMPLETE")
        assertThat(body["state"].asText()).isEqualTo("UNAVAILABLE")
        assertThat(body["unavailableReason"].asText()).isEqualTo("PERMISSION_DENIED")
        assertThat(body["seats"]).isEmpty()
        assertThat(client.activityCalls).isZero()
        assertSavingsUnchanged(tenantId, jobId)
    }

    @Test
    fun `a domain with no AI add-ons is READY with none, and its activity log is never requested`() {
        val client = AiClient(listing = AiAddOnListing(emptyList(), fetched = true))
        val (tenantId, jobId) = scan("none", client)
        val body = aiView(tenantId, jobId)

        assertThat(body["state"].asText()).isEqualTo("READY")
        assertThat(body["seatCount"].asInt()).isZero()
        assertThat(body["activityFetched"].isNull).describedAs("never needed, so never read").isTrue()
        assertThat(client.activityCalls).isZero()
    }

    @Test
    fun `a bug in the AI stage is recorded as AI_STAGE_ERROR and cannot fail the licence scan`() {
        val (tenantId, jobId) = scan("throws", AiClient(throwOnListing = true))
        val body = aiView(tenantId, jobId)

        assertThat(jobs.find(tenantId, jobId)!!.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(body["state"].asText()).isEqualTo("UNAVAILABLE")
        assertThat(body["unavailableReason"].asText()).isEqualTo("AI_STAGE_ERROR")
        assertSavingsUnchanged(tenantId, jobId)
    }

    @Test
    fun `a scan finished before the AI view existed is NOT_RECORDED`() {
        val (tenantId, jobId) = scan("legacy", AiClient())
        jdbc.sql("delete from ai_seat where scan_job_id = ?").param(jobId).update()
        jdbc.sql("delete from ai_scan where scan_job_id = ?").param(jobId).update()

        val body = aiView(tenantId, jobId)
        assertThat(body["state"].asText()).isEqualTo("NOT_RECORDED")
        assertThat(body["seats"]).isEmpty()
    }

    @Test
    fun `a scan still running is PENDING`() {
        val tenant = tenants.create("C-ai-pending", "ai-pending.test")
        val job = jobs.create(tenant.id, FixtureDomain.THRESHOLD_DAYS)

        val body = aiView(tenant.id, job.id)
        assertThat(body["state"].asText()).isEqualTo("PENDING")
    }

    @Test
    fun `a FAILED scan is a 409, an unknown session a 401, and another tenant's scan a 404`() {
        val (tenantId, jobId) = scan("guards", AiClient())

        mockMvc.get("/api/v1/scans/$jobId/ai-seats").andExpect { status { isUnauthorized() } }

        val other = tenants.create("C-ai-other", "ai-other.test")
        mockMvc.get("/api/v1/scans/$jobId/ai-seats") { signedIn(other.id) }
            .andExpect { status { isNotFound() } }

        val failed = jobs.create(tenantId, FixtureDomain.THRESHOLD_DAYS)
        jobs.markFailed(tenantId, failed.id, "NO_USAGE_DATA", null)
        mockMvc.get("/api/v1/scans/${failed.id}/ai-seats") { signedIn(tenantId) }
            .andExpect { status { isEqualTo(409) } }
    }

    @Test
    fun `an AI seat's per-seat evidence includes the add-on listing and the activity log that judged it`() {
        val (tenantId, _) = scan("evidence", AiClient())
        val seatId = seatIdByEmailPrefix(tenantId, "bp-active-0@")

        val endpoints = evidenceRows(tenantId, seatId, "seat").map { it["endpoint"].asText() }
        assertThat(endpoints).contains("aiAddOns.listForProduct", "activities.list gemini_in_workspace_apps")

        // And a seat with no add-on is not "named" by the AI listing.
        val plain = seatIdByEmailPrefix(tenantId, "bs-active-0@")
        assertThat(evidenceRows(tenantId, plain, "seat").map { it["endpoint"].asText() })
            .doesNotContain("aiAddOns.listForProduct")
    }

    @Test
    fun `a rescan replaces the AI view rather than adding to it`() {
        val (tenantId, jobId) = scan("rerun", AiClient())
        val tenant = tenants.find(tenantId)!!
        val job = jobs.find(tenantId, jobId)!!
        // Re-running the stage for the same job must not duplicate rows. The stage only writes
        // while its job is in flight (audit 2026-10-10, finding 5), so the re-run happens as if
        // the job were still running, and the job is put back as it finished.
        jdbc.sql("update scan_job set status = 'ROSTER_READY' where id = ?").param(jobId).update()
        aiSeatStageRerun(tenant, job)
        jdbc.sql("update scan_job set status = ? where id = ?").params(job.status.name, jobId).update()
        assertThat(aiView(tenantId, jobId)["seatCount"].asInt()).isEqualTo(4)
    }

    /** The AI screen tells the admin to enter a price in Settings "to see it here". It must
     *  then appear without waiting a week for the next scheduled rescan. */
    @Test
    fun `a price override for an AI add-on reprices the AI view without a rescan`() {
        val (tenantId, jobId) = scan("override", AiClient())

        mockMvc.put("/api/v1/tenant/prices/$GEMINI_BUSINESS_SKU") {
            signedIn(tenantId)
            contentType = org.springframework.http.MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":1800,"currency":"EUR"}"""
        }.andExpect { status { isNoContent() } }

        val seat = aiView(tenantId, jobId)["seats"].single { it["skuId"].asText() == GEMINI_BUSINESS_SKU }
        assertThat(seat["monthlyCost"]["minorUnits"].asLong()).isEqualTo(1800L)
        assertThat(seat["provenance"].asText()).isEqualTo("ADMIN_DECLARED")
    }

    @Autowired private lateinit var aiSeatStage: com.licencereclaim.scan.AiSeatStage

    private fun aiSeatStageRerun(tenant: com.licencereclaim.persistence.Tenant, job: com.licencereclaim.persistence.ScanJob) {
        val roster = com.licencereclaim.scan.Roster(FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments())
        aiSeatStage.run(tenant, job, AiClient(), FixtureDomain.TODAY, roster)
    }

    private companion object {
        const val AI_SKU = "1010470009"
        const val GEMINI_BUSINESS_SKU = "1010680001"
    }
}
