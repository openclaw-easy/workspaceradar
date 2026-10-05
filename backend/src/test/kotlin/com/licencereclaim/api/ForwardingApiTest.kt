package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.ForwardingActivity
import com.licencereclaim.google.ForwardingEvent
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * Mail forwarded outside the domain (feature 14), end to end: a real scan of the fixture domain
 * whose login log reports forwarding turned on, served on the Security endpoint. "Could not
 * check" must never read as "nobody forwards", and only the destination's domain is held.
 */
class ForwardingApiTest : ApiTestBase() {

    private val today = FixtureDomain.TODAY
    private fun daysAgo(n: Long): Instant = today.atStartOfDay().toInstant(ZoneOffset.UTC).minusSeconds(86_400 * n)

    private inner class ForwardingClient(private val events: List<ForwardingEvent>?) : GoogleWorkspaceClient by FixtureDomain.client {
        override fun getMailForwardingEvents(start: Instant, end: Instant): ForwardingActivity =
            events?.let { es -> ForwardingActivity(es.filter { it.at >= start && it.at < end }, true, start, end) }
                ?: ForwardingActivity.unavailable(start, end, "HTTP_403")
    }

    private fun scan(tag: String, client: GoogleWorkspaceClient): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-fwd-$tag", "fwd-$tag.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, today)
        assertThat(job.status).isIn(ScanStatus.COMPLETE, ScanStatus.PARTIAL)
        return tenant.id to job.id
    }

    private fun forwarding(tenantId: UUID, jobId: UUID): JsonNode = objectMapper.readTree(
        mockMvc.get("/api/v1/scans/$jobId/hygiene") { signedIn(tenantId) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString,
    )["forwarding"]

    @Test
    fun `forwarding turned on to outside domains is listed per user and domain, latest first, within the window`() {
        val (tenantId, jobId) = scan(
            "listed",
            ForwardingClient(
                listOf(
                    ForwardingEvent("anna@fixture.example", "gmail.com", daysAgo(40)),
                    ForwardingEvent("anna@fixture.example", "gmail.com", daysAgo(10)),
                    ForwardingEvent("ben@fixture.example", "outlook.com", daysAgo(5)),
                    // Outside the 180-day window: not read.
                    ForwardingEvent("old@fixture.example", "yahoo.com", daysAgo(400)),
                ),
            ),
        )

        val f = forwarding(tenantId, jobId)
        assertThat(f["state"].asText()).isEqualTo("READY")
        assertThat(f["events"].map { it["primaryEmail"].asText() to it["destinationDomain"].asText() })
            .containsExactly("ben@fixture.example" to "outlook.com", "anna@fixture.example" to "gmail.com")
        // Anna turned it on twice: the latest time is kept.
        assertThat(Instant.parse(f["events"][1]["turnedOnAt"].asText())).isEqualTo(daysAgo(10))
        assertThat(Instant.parse(f["windowEnd"].asText())).isAfter(Instant.parse(f["windowStart"].asText()))
    }

    @Test
    fun `a log nobody turned forwarding on in is READY with no events -- a real answer`() {
        val (tenantId, jobId) = scan("none", ForwardingClient(emptyList()))

        val f = forwarding(tenantId, jobId)
        assertThat(f["state"].asText()).isEqualTo("READY")
        assertThat(f["events"]).isEmpty()
    }

    @Test
    fun `a log that could not be read is UNAVAILABLE with its reason, never an empty READY`() {
        val (tenantId, jobId) = scan("unavailable", ForwardingClient(null))

        val f = forwarding(tenantId, jobId)
        assertThat(f["state"].asText()).isEqualTo("UNAVAILABLE")
        assertThat(f["unavailableReason"].asText()).isEqualTo("HTTP_403")
        assertThat(f["events"]).isEmpty()
    }

    @Test
    fun `only the domain is stored -- the outside address never reaches the database`() {
        val (tenantId, _) = scan("minimal", ForwardingClient(listOf(ForwardingEvent("anna@fixture.example", "gmail.com", daysAgo(3)))))

        val columns = jdbc.sql(
            "select column_name from information_schema.columns where table_name = 'mail_forwarding' order by column_name",
        ).query(String::class.java).list()
        assertThat(columns).containsExactlyInAnyOrder("scan_job_id", "tenant_id", "actor_email", "destination_domain", "turned_on_at")
        val stored = jdbc.sql("select destination_domain from mail_forwarding where tenant_id = ?").param(tenantId)
            .query(String::class.java).list()
        assertThat(stored).containsExactly("gmail.com")
    }
}
