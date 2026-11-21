package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TokenAppRow
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.get
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/** Token log spec §3 and §5, rulings 810, 821, 824: Security's token endpoint in each state, tenant-scoped, with the gate on. */
@TestPropertySource(properties = ["licencereclaim.token-log.enabled=true"])
class TokenLogControllerTest : ApiTestBase() {
    private fun get(t: UUID, job: UUID): JsonNode =
        objectMapper.readTree(mockMvc.get("/api/v1/scans/$job/token-log") { signedIn(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)

    private val windowStart = Instant.parse("2026-10-22T08:00:00Z")

    private fun seed(
        t: UUID, j: UUID, fetched: Boolean = true, reason: String? = null, read: Set<String> = setOf("request", "revoke", "authorize"),
        partial: Set<String> = emptySet(), notReadable: Set<String> = emptySet(), apps: List<TokenAppRow> = emptyList(), more: Int = 0, unattributed: Int = 0,
        unattributedGrants: Int = 0, unattributedRevokes: Int = 0,
    ) {
        // The scan is finished, so its rows are written as a stage on the owner's tenant would have written them, straight to V49.
        jdbc.sql("delete from token_log_app where scan_job_id = ?").param(j).update()
        jdbc.sql("delete from token_log_scan where scan_job_id = ?").param(j).update()
        jdbc.sql(
            """insert into token_log_scan (scan_job_id, tenant_id, fetched, unavailable_reason, window_start, window_end, read_events,
                                           partial_events, not_readable_events, events_seen, unattributed_requests, unattributed_grants,
                                           unattributed_revokes, more_apps)
               values (?, ?, ?, ?, ?, ?, ?::text[], ?::text[], ?::text[], 5, ?, ?, ?, ?)""",
        ).params(
            j, t, fetched, reason, Timestamp.from(windowStart), Timestamp.from(Instant.parse("2026-11-21T08:00:00Z")),
            read.toTypedArray(), partial.toTypedArray(), notReadable.toTypedArray(), unattributed, unattributedGrants, unattributedRevokes, more,
        ).update()
        apps.forEach { a ->
            jdbc.sql(
                """insert into token_log_app (tenant_id, scan_job_id, client_id, app_name, requests, requesters, unidentified_requests,
                                              last_requested_at, grants, granters, unidentified_grants, last_granted_at, revokes, last_revoked_at)
                   values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            ).params(
                t, j, a.clientId, a.appName, a.requests, a.requesters, a.unidentifiedRequests, a.lastRequestedAt?.let(Timestamp::from), a.grants, a.granters, a.unidentifiedGrants,
                a.lastGrantedAt?.let(Timestamp::from), a.revokes, a.lastRevokedAt?.let(Timestamp::from),
            ).update()
        }
    }

    @Test
    fun `READ lists requests most asked first and changes most recent first, with days in the tenant's zone`() {
        val (t, j) = runFixtureScan("tl-read")
        tenants.setTimeZone(t, java.time.ZoneId.of("Europe/Berlin"))
        seed(
            t, j, more = 2, unattributed = 1,
            apps = listOf(
                TokenAppRow("zoom-id", "Zoom", requests = 4, requesters = 3, lastRequestedAt = Instant.parse("2026-11-10T23:30:00Z"), unidentifiedRequests = 1),
                TokenAppRow("cal-id", "Calendly", requests = 1, requesters = 1, lastRequestedAt = Instant.parse("2026-11-12T10:00:00Z"),
                    grants = 2, granters = 2, lastGrantedAt = Instant.parse("2026-11-01T10:00:00Z")),
                TokenAppRow("slack-id", "Slack", revokes = 3, lastRevokedAt = Instant.parse("2026-11-15T10:00:00Z")),
            ),
        )
        val dto = get(t, j)
        assertThat(dto["state"].asText()).isEqualTo("READ")
        assertThat(dto["windowStart"].asText()).isEqualTo("2026-10-22")
        assertThat(dto["windowEnd"].asText()).describedAs("ruling 833: the scan's day, in Berlin").isEqualTo("2026-11-21")
        assertThat(dto["requestsRead"].asText()).isEqualTo("READ")
        val requested = dto["requested"]
        assertThat(requested.map { it["name"].asText() }).containsExactly("Zoom", "Calendly")
        assertThat(requested[0]["people"].asInt() to requested[0]["requests"].asInt()).isEqualTo(3 to 4)
        assertThat(requested[0]["lastOn"].asText()).describedAs("23:30 UTC is the next day in Berlin").isEqualTo("2026-11-11")
        assertThat(requested[0]["clientId"].asText()).isEqualTo("zoom-id")
        assertThat(requested[0]["peopleAtLeast"].asBoolean()).describedAs("ruling 831: one request named nobody").isTrue()
        assertThat(requested[1]["peopleAtLeast"].asBoolean()).isFalse()
        val changed = dto["changed"]
        assertThat(changed.map { it["name"].asText() }).containsExactly("Slack", "Calendly")
        assertThat(changed[0]["removals"].asInt()).isEqualTo(3)
        assertThat(changed[0]["lastRemovedOn"].asText()).isEqualTo("2026-11-15")
        assertThat(changed[0]["people"].asInt()).describedAs("ruling 810: no people count for removals").isZero()
        assertThat(changed[0]["lastGivenOn"].isNull).isTrue()
        assertThat(changed[1]["people"].asInt()).isEqualTo(2)
        assertThat(dto["moreApps"].asInt()).isEqualTo(2)
        assertThat(dto["unattributed"].asInt()).isOne()
        assertThat(dto["unattributedRequests"].asInt()).isOne()
        assertThat(dto["unattributedChanges"].asInt()).isZero()
        assertThat(dto.toString()).doesNotContain("@")
    }

    @Test
    fun `ruling 830 (review I1) - every name read, no app named, yet events counted per part, so no part can say nobody`() {
        val (t, j) = runFixtureScan("tl-unnamed")
        seed(t, j, unattributed = 3, unattributedGrants = 2, unattributedRevokes = 1)
        val dto = get(t, j)
        assertThat(dto["state"].asText()).isEqualTo("READ")
        assertThat(dto["requested"]).isEmpty()
        assertThat(dto["changed"]).isEmpty()
        assertThat(dto["unattributedRequests"].asInt()).isEqualTo(3)
        assertThat(dto["unattributedChanges"].asInt()).isEqualTo(3)
        seed(t, j, read = setOf("request"), notReadable = setOf("revoke", "authorize"), unattributed = 0, unattributedGrants = 2, unattributedRevokes = 1)
        val partial = get(t, j)
        assertThat(partial["unattributedChanges"].asInt()).describedAs("a name not read contributes nothing").isZero()
    }

    @Test
    fun `PARTIAL shows a part only when its own name was read, and says which state each part is in`() {
        val (t, j) = runFixtureScan("tl-partial")
        seed(
            t, j, read = setOf("revoke"), partial = setOf("authorize"), notReadable = setOf("request"),
            apps = listOf(TokenAppRow("zoom-id", "Zoom", requests = 2, requesters = 2, lastRequestedAt = Instant.parse("2026-11-10T10:00:00Z"),
                grants = 1, granters = 1, lastGrantedAt = Instant.parse("2026-11-11T10:00:00Z"))),
        )
        val dto = get(t, j)
        assertThat(dto["state"].asText()).isEqualTo("PARTIAL")
        assertThat(dto["requestsRead"].asText()).isEqualTo("NOT_READABLE")
        assertThat(dto["grantsRead"].asText()).isEqualTo("PARTIAL")
        assertThat(dto["revokesRead"].asText()).isEqualTo("READ")
        assertThat(dto["requested"]).describedAs("requests were not read: never shown, never 'none'").isEmpty()
        assertThat(dto["changed"].single()["grants"].asInt()).isOne()
    }

    @Test
    fun `REFUSED gives Google's status and code only, UNREAD and no row give nothing, a running scan is WAITING`() {
        val (t, j) = runFixtureScan("tl-refused")
        seed(t, j, fetched = false, reason = "REFUSED:HTTP_403:forbidden", read = emptySet())
        val refused = get(t, j)
        assertThat(refused["state"].asText()).isEqualTo("REFUSED")
        assertThat(refused["refusedReason"].asText()).isEqualTo("403 forbidden")
        assertThat(refused["requested"]).isEmpty()
        assertThat(refused["windowStart"].isNull).isTrue()

        seed(t, j, fetched = false, reason = "PERMISSION_DENIED", read = emptySet())
        assertThat(get(t, j)["state"].asText()).isEqualTo("UNREAD")
        jdbc.sql("delete from token_log_scan where scan_job_id = ?").param(j).update()
        assertThat(get(t, j)["state"].asText()).describedAs("a finished scan with no row: nothing read").isEqualTo("UNREAD")

        val running = jobs.create(t, 90)
        assertThat(get(t, running.id)["state"].asText()).isEqualTo("WAITING")
    }

    @Test
    fun `401 without a session, 404 for another tenant's scan, 409 on a failed one`() {
        val (t, j) = runFixtureScan("tl-auth")
        mockMvc.get("/api/v1/scans/$j/token-log").andExpect { status { isUnauthorized() } }
        val other = tenants.create("C-tl-other", "tl-other.test").id
        mockMvc.get("/api/v1/scans/$j/token-log") { signedIn(other) }.andExpect { status { isNotFound() } }
        val failed = jobs.create(t, 90)
        jobs.markFailed(t, failed.id, "SCAN_ERROR", null)
        assertThat(jobs.find(t, failed.id)!!.status).isEqualTo(ScanStatus.FAILED)
        mockMvc.get("/api/v1/scans/${failed.id}/token-log") { signedIn(t) }.andExpect { status { isConflict() } }
        val session = objectMapper.readTree(mockMvc.get("/api/v1/session") { signedIn(t) }.andReturn().response.contentAsString)
        assertThat(session["tokenLogEnabled"].asBoolean()).isTrue()
    }
}
