package com.licencereclaim.api

import com.licencereclaim.auth.OAuthController
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.savings.PlanType
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** `GET /api/v1/scans/{id}/brief` (AI insights spec §3.3). */
class BriefApiTest : ApiTestBase() {

    @Test fun `a finished scan has a template brief when AI is off, with figures from the facts`() {
        val (tenantId, jobId) = runFixtureScan("brief")
        val body = mockMvc.get("/api/v1/scans/$jobId/brief") { signedIn(tenantId) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString
        val json = objectMapper.readTree(body)
        assertThat(json["writtenBy"].asText()).isEqualTo("TEMPLATE")
        assertThat(json["actions"].size()).isBetween(1, 5)
        json["actions"].forEach { a ->
            assertThat(a["title"].asText()).isNotBlank()
            a["figures"].forEach { f -> assertThat(f["value"].isIntegralNumber).isTrue() }
        }
    }

    @Test fun `no session is 401, another tenant's scan is 404, an unfinished scan is 404`() {
        val (_, jobId) = runFixtureScan("brief-guards")
        mockMvc.get("/api/v1/scans/$jobId/brief").andExpect { status { isUnauthorized() } }
        val other = tenants.create("C-brief-other", "brief-other.test").id
        mockMvc.get("/api/v1/scans/$jobId/brief") { signedIn(other) }
            .andExpect { status { isNotFound() } }
        val queued = jobs.create(other, 90)
        mockMvc.get("/api/v1/scans/${queued.id}/brief") { signedIn(other) }
            .andExpect { status { isNotFound() } }
    }

    @Test fun `a FAILED scan is 404, not a brief reconstructed from nothing`() {
        val tenant = tenants.create("C-brief-failed", "brief-failed.test")
        val failed = jobs.create(tenant.id, 90)
        jobs.markFailed(tenant.id, failed.id, "NO_USAGE_DATA", null)
        mockMvc.get("/api/v1/scans/${failed.id}/brief") { signedIn(tenant.id) }
            .andExpect { status { isNotFound() } }
    }

    /** A PARTIAL scan has results, so it has a brief, and the brief says the figures are incomplete. */
    @Test fun `a PARTIAL scan gets a brief that says some usage reports were missing or incomplete`() {
        seedPrices()
        val tenant = tenants.create("C-brief-partial", "brief-partial.test")
        val fullParameters = ActivitySignalMapper().parameterNames()
        val usageByDate = FixtureDomain.sampleDates.associateWith { date ->
            FixtureDomain.client.getUserUsageReport(date, fullParameters).rows
        }
        val degraded = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = usageByDate, availableDates = FixtureDomain.sampleDates.toSet() - FixtureDomain.SNAPSHOT_DATE.minusDays(60),
        )
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, degraded, FixtureDomain.TODAY)
        assertThat(job.status).describedAs("guard").isEqualTo(ScanStatus.PARTIAL)
        // Room in the five actions for the trailing one: a declared plan, and every seat priced.
        tenants.updatePlan(tenant.id, PlanType.FLEXIBLE, null)
        jdbc.sql("update scan_job set unpriced_seat_count = 0 where id = ?").param(job.id).update()

        val json = objectMapper.readTree(
            mockMvc.get("/api/v1/scans/${job.id}/brief") { signedIn(tenant.id) }
                .andExpect { status { isOk() } }.andReturn().response.contentAsString,
        )
        val incomplete = json["actions"].single { it["kind"].asText() == "SCAN_INCOMPLETE" }
        assertThat(incomplete["body"].asText()).isEqualTo("Some of Google's usage reports were missing or incomplete, so some seats may not have been judged.")
    }

    /** The validator guarantees one text per action; stored text that somehow diverged from its
     *  facts used to be a 500 on the dashboard. The facts are still right, so they get the template. */
    @Test fun `stored text that does not match the brief's actions falls back to the template, never a 500`() {
        val (tenantId, jobId) = runFixtureScan("brief-diverged")
        val url = "/api/v1/scans/$jobId/brief"
        val original = objectMapper.readTree(
            mockMvc.get(url) { signedIn(tenantId) }.andExpect { status { isOk() } }.andReturn().response.contentAsString,
        )
        assertThat(original["actions"].size()).describedAs("guard").isPositive()
        jdbc.sql(
            """update scan_brief set text_json = jsonb_set(jsonb_set(text_json, '{actions}', '[]'::jsonb), '{headline}', '"Stored"'::jsonb)
               where scan_job_id = ?""",
        ).param(jobId).update()

        val served = objectMapper.readTree(
            mockMvc.get(url) { signedIn(tenantId) }.andExpect { status { isOk() } }.andReturn().response.contentAsString,
        )
        assertThat(served["writtenBy"].asText()).isEqualTo("TEMPLATE")
        assertThat(served["headline"].asText()).isEqualTo(original["headline"].asText()).isNotEqualTo("Stored")
        assertThat(served["actions"]).isEqualTo(original["actions"])
    }

    /** The frontend's `buildSeatsUrl`, for each filter a brief action can link to. */
    private val seatsQuery = mapOf(
        "DORMANT_SUSPENDED" to "&state=DORMANT&suspended=true&licensed=true",
        "DORMANT_ENABLED" to "&state=DORMANT&suspended=false",
        "AT_RISK_BEFORE_RENEWAL" to "&beforeRenewal=true",
        "NEVER_USED" to "&neverUsed=true",
    )

    /** Rule 9: "Review" must open a list of exactly the seats the action counted. */
    @Test fun `every brief link to the seat list opens exactly as many seats as its action counts`() {
        val (tenantId, first) = runFixtureScan("brief-links")
        // A second scan 31 days on, so the never-used rule has a licence old enough to apply.
        jobs.backdateStartedAt(first, Instant.now().minus(Duration.ofDays(31)))
        val jobId = orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY).id
        // Three confident ACTIVE seats last active 45 days before the snapshot: at risk, and
        // projected dormant before a renewal that is always still ahead of the real date.
        jdbc.sql(
            """select seat_id from dormancy_verdict where scan_job_id = ? and state = 'ACTIVE'
               and confidence = 'HIGH' and last_activity_at is not null order by seat_id limit 3""",
        ).param(jobId).query(UUID::class.java).list().forEach { seatId ->
            jdbc.sql(
                """update dormancy_verdict dv
                   set last_activity_at = ((j.usage_snapshot_date - 45)::timestamp at time zone 'UTC')
                   from scan_job j where j.id = dv.scan_job_id and dv.scan_job_id = ? and dv.seat_id = ?""",
            ).params(jobId, seatId).update()
        }
        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, LocalDate.now(ZoneId.of("Europe/Berlin")).plusDays(100))

        val brief = objectMapper.readTree(
            mockMvc.get("/api/v1/scans/$jobId/brief") { signedIn(tenantId) }
                .andExpect { status { isOk() } }.andReturn().response.contentAsString,
        )
        val linked = brief["actions"].filter { it["link"] != null && !it["link"].isNull && it["link"]["view"].asText() == "seats" }
        assertThat(linked.map { it["link"]["seatsFilter"].asText() })
            .describedAs("guard: every seat-list filter a brief can link to is exercised")
            .containsExactlyInAnyOrderElementsOf(seatsQuery.keys)
        linked.forEach { action ->
            val filter = action["link"]["seatsFilter"].asText()
            val count = action["figures"].first { it["unit"].asText() == "COUNT" }["value"].asLong()
            val listed = allSeats(tenantId, jobId, seatsQuery.getValue(filter))
            assertThat(listed.size.toLong()).describedAs("${action["kind"].asText()} -> $filter").isEqualTo(count)
        }
    }
}
