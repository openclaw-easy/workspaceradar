package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.get
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/** Alert center spec §3 and §5.1, rulings 910, 917, 919: Security's alert endpoint in each state, tenant-scoped, with the gate on. */
@TestPropertySource(properties = ["licencereclaim.alert-center.enabled=true"])
class AlertCenterControllerTest : ApiTestBase() {
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var repo: com.licencereclaim.persistence.AlertCenterRepository

    private fun get(t: UUID, job: UUID): JsonNode =
        objectMapper.readTree(mockMvc.get("/api/v1/scans/$job/alert-center") { signedIn(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)

    private fun grant(t: UUID) = credentials.save(t, "admin@alerts.test", "refresh", OAuthScopes.SENSITIVE + OAuthScopes.ALERTS_READ)

    private data class Seed(val id: String, val type: String, val source: String, val at: String, val status: String? = null, val severity: String? = null)

    private fun seed(t: UUID, j: UUID, read: String = "READ", reason: String? = null, refused: String? = null, alerts: List<Seed> = emptyList()) {
        jdbc.sql("delete from alert_center_alert where scan_job_id = ?").param(j).update()
        jdbc.sql("delete from alert_center_scan where scan_job_id = ?").param(j).update()
        jdbc.sql(
            """insert into alert_center_scan (scan_job_id, tenant_id, read_state, reason, refused, window_start, window_end, pages, alerts_seen)
               values (?, ?, ?, ?, ?, ?, ?, 1, ?)""",
        ).params(j, t, read, reason, refused, Timestamp.from(Instant.parse("2026-10-22T08:00:00Z")), Timestamp.from(Instant.parse("2026-11-21T08:00:00Z")), alerts.size).update()
        alerts.forEach { a ->
            jdbc.sql("insert into alert_center_alert (tenant_id, scan_job_id, alert_id, type, source, created_at, status, severity) values (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(t, j, a.id, a.type, a.source, Timestamp.from(Instant.parse(a.at)), a.status, a.severity).update()
        }
    }

    /** This scan's audit-log read, as the admin log stage leaves it: [names] read in full (ruling 923). */
    private fun adminLogRead(t: UUID, j: UUID, names: Set<String>) {
        jdbc.sql("delete from admin_log_scan where scan_job_id = ?").param(j).update()
        jdbc.sql("insert into admin_log_scan (scan_job_id, tenant_id, fetched, window_end, read_events) values (?, ?, true, now(), ?::text[])")
            .params(j, t, names.toTypedArray()).update()
    }

    @Test
    fun `without the permission the section offers it, whatever the scan stored`() {
        val (t, j) = runFixtureScan("ac-offer")
        val dto = get(t, j)
        assertThat(dto["state"].asText()).isEqualTo("OFFER")
        assertThat(dto["groups"]).isEmpty()
        val session = objectMapper.readTree(mockMvc.get("/api/v1/session") { signedIn(t) }.andReturn().response.contentAsString)
        assertThat(session["alertCenterEnabled"].asBoolean()).isTrue()
    }

    @Test
    fun `granted after the scan began, the next scan reads it`() {
        val (t, j) = runFixtureScan("ac-next")
        grant(t)
        assertThat(get(t, j)["state"].asText()).describedAs("the scan ran without the scope: NOT_GRANTED stored").isEqualTo("NEXT_SCAN")
    }

    @Test
    fun `READ groups by type, the highest severity first, with open and closed counts, days in the tenant's zone and the overlap marked`() {
        val (t, j) = runFixtureScan("ac-read")
        grant(t)
        tenants.setTimeZone(t, java.time.ZoneId.of("Europe/Berlin"))
        adminLogRead(t, j, setOf("account_disabled_password_leak", "GRANT_ADMIN_PRIVILEGE"))
        seed(t, j, alerts = listOf(
            Seed("a1", "Suspicious device activity", "Mobile device management", "2026-11-10T23:30:00Z", "NOT_STARTED", "MEDIUM"),
            Seed("a2", "Suspicious device activity", "Mobile device management", "2026-11-05T10:00:00Z", "CLOSED", "LOW"),
            Seed("a3", "Leaked password", "Google identity", "2026-11-12T10:00:00Z", "IN_PROGRESS", "HIGH"),
            Seed("a4", "User granted Admin privilege", "User Changes", "2026-11-01T10:00:00Z", null, null),
        ))
        val dto = get(t, j)
        assertThat(dto["state"].asText()).isEqualTo("READ")
        assertThat(dto["total"].asInt()).isEqualTo(4)
        assertThat(dto["high"].asInt()).isEqualTo(1)
        assertThat(dto["open"].asInt()).isEqualTo(2)
        assertThat(dto["partial"].asBoolean()).isFalse()
        assertThat(dto["windowStart"].asText()).isEqualTo("2026-10-22")
        assertThat(dto["consoleUrl"].asText()).isEqualTo("https://admin.google.com/ac/ac")
        val groups = dto["groups"].toList()
        assertThat(groups.map { it["type"].asText() }).containsExactly("Leaked password", "Suspicious device activity", "User granted Admin privilege")
        assertThat(groups[0]["overlap"].asText()).isEqualTo("ACCOUNT_WARNING")
        assertThat(groups[1]["overlap"].isNull).isTrue()
        assertThat(groups[2]["overlap"].asText()).isEqualTo("ADMIN_CHANGE")
        assertThat(groups[1]["count"].asInt()).isEqualTo(2)
        assertThat(groups[1]["severity"].asText()).isEqualTo("MEDIUM")
        assertThat(groups[1]["open"].asInt() to groups[1]["closed"].asInt()).isEqualTo(1 to 1)
        assertThat(groups[1]["latestOn"].asText()).describedAs("23:30 UTC is the next day in Berlin").isEqualTo("2026-11-11")
        assertThat(groups[2]["severity"].isNull).isTrue()
        assertThat(groups[2]["statusUnknown"].asInt()).isOne()
    }

    @Test
    fun `ruling 923 - a type no other part reports, or one whose log was not read on this scan, is not marked as said elsewhere`() {
        val (t, j) = runFixtureScan("ac-overlap")
        grant(t)
        seed(t, j, alerts = listOf(
            Seed("a1", "Leaked password", "Google identity", "2026-11-12T10:00:00Z"),
            Seed("a2", "Users password changed", "User Changes", "2026-11-12T10:00:00Z"),
            Seed("a3", "Account suspension warning", "Google identity", "2026-11-12T10:00:00Z"),
            Seed("a4", "Email settings changed", "App Settings Changed", "2026-11-12T10:00:00Z"),
        ))
        adminLogRead(t, j, setOf("GRANT_ADMIN_PRIVILEGE", "CHANGE_EMAIL_SETTING"))
        val overlaps = get(t, j)["groups"].associate { it["type"].asText() to it["overlap"].takeUnless { o -> o.isNull }?.asText() }
        assertThat(overlaps).describedAs("login log not read; password changes and suspension warnings are no other part's; email needs both names")
            .isEqualTo(mapOf("Leaked password" to null, "Users password changed" to null, "Account suspension warning" to null, "Email settings changed" to null))
        adminLogRead(t, j, setOf("account_disabled_password_leak", "CHANGE_EMAIL_SETTING", "CHANGE_GMAIL_SETTING"))
        val again = get(t, j)["groups"].associate { it["type"].asText() to it["overlap"].takeUnless { o -> o.isNull }?.asText() }
        assertThat(again["Leaked password"]).isEqualTo("ACCOUNT_WARNING")
        assertThat(again["Email settings changed"]).isEqualTo("ADMIN_CHANGE")
        assertThat(again["Users password changed"]).isNull()
        assertThat(again["Account suspension warning"]).isNull()
    }

    @Test
    fun `ruling 924 - Google refusing the token's permission says so with its code and offers the grant again`() {
        val (t, j) = runFixtureScan("ac-denied")
        grant(t)
        seed(t, j, read = "UNREAD", reason = "PERMISSION_DENIED", refused = "HTTP_403:insufficientPermissions")
        assertThat(repo.latestReadDenied(t)).describedAs("ruling 933: a grant now retries").isTrue()
        seed(t, j, read = "READ")
        assertThat(repo.latestReadDenied(t)).isFalse()
        seed(t, j, read = "UNREAD", reason = "PERMISSION_DENIED", refused = "HTTP_403:insufficientPermissions")
        get(t, j).let {
            assertThat(it["state"].asText()).isEqualTo("NOT_ALLOWED")
            assertThat(it["refusedReason"].asText()).isEqualTo("HTTP_403:insufficientPermissions")
            assertThat(it["reason"].isNull).isTrue()
        }
    }

    @Test
    fun `READ with no alerts says so, PARTIAL says at least, and the others carry their codes only`() {
        val (t, j) = runFixtureScan("ac-states")
        grant(t)
        seed(t, j)
        get(t, j).let { assertThat(it["state"].asText() to it["total"].asInt()).isEqualTo("READ" to 0) }
        seed(t, j, read = "PARTIAL", reason = "PAGE_CAP", alerts = listOf(Seed("a1", "Apps outage", "Apps outage", "2026-11-10T10:00:00Z")))
        get(t, j).let { assertThat(Triple(it["state"].asText(), it["partial"].asBoolean(), it["reason"].asText())).isEqualTo(Triple("PARTIAL", true, "PAGE_CAP")) }
        seed(t, j, read = "REFUSED", reason = "REFUSED", refused = "HTTP_403:forbidden")
        get(t, j).let {
            assertThat(it["state"].asText()).isEqualTo("REFUSED")
            assertThat(it["refusedReason"].asText()).isEqualTo("HTTP_403:forbidden")
            assertThat(it["groups"]).isEmpty()
        }
        seed(t, j, read = "UNREAD", reason = "API_DISABLED", alerts = listOf(Seed("ignored", "Apps outage", "Apps outage", "2026-11-10T10:00:00Z")))
        get(t, j).let {
            assertThat(it["state"].asText() to it["reason"].asText()).isEqualTo("UNREAD" to "API_DISABLED")
            assertThat(it["groups"]).describedAs("no groups for a read that did not happen").isEmpty()
        }
        seed(t, j, read = "NOT_READABLE", reason = "HTTP_404")
        assertThat(get(t, j)["state"].asText()).isEqualTo("NOT_READABLE")
    }

    @Test
    fun `a running scan waits, another tenant's scan is 404, a failed one 409, and no session is 401`() {
        val (t, j) = runFixtureScan("ac-scope")
        grant(t)
        val running = jobs.create(t, 90)
        assertThat(get(t, running.id)["state"].asText()).isEqualTo("WAITING")
        val (other, _) = runFixtureScan("ac-scope-other")
        mockMvc.get("/api/v1/scans/$j/alert-center") { signedIn(other) }.andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/scans/$j/alert-center").andExpect { status { isUnauthorized() } }
        val failed = jobs.create(t, 90)
        jdbc.sql("update scan_job set status = ?, error_code = 'X' where id = ?").params(ScanStatus.FAILED.name, failed.id).update()
        mockMvc.get("/api/v1/scans/${failed.id}/alert-center") { signedIn(t) }.andExpect { status { isConflict() } }
    }
}
