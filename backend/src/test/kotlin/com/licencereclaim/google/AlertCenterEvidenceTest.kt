package com.licencereclaim.google

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.google.AlertCenterFixtures.A
import com.licencereclaim.google.AlertCenterFixtures.CANARY_ASSIGNEE
import com.licencereclaim.google.AlertCenterFixtures.CANARY_DATA
import com.licencereclaim.google.AlertCenterFixtures.CANARY_EMAIL
import com.licencereclaim.google.AlertCenterFixtures.page
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** Alert center spec §2.1, §4.3: what one page keeps, and what it never does. */
class AlertCenterEvidenceTest {
    private val json = ObjectMapper()

    @Test
    fun `the rebuilt page keeps only the whitelisted fields, never the data, the assignee, the link or an etag`() {
        val body = AlertCenterEvidence.rebuild(page(A("a1", "2026-11-20T10:00:00Z"), A("a2", "2026-11-19T10:00:00Z", deleted = true), next = "tok"))
        assertThat(body).doesNotContain(CANARY_EMAIL, CANARY_ASSIGNEE, CANARY_DATA, "etag", "securityInvestigationToolLink", "customerId", "tok")
        val root = json.readTree(body)
        assertThat(root["radarAlertsOnPage"].asInt()).isEqualTo(2)
        assertThat(root["radarHasNextPage"].asBoolean()).isTrue()
        val first = root["alerts"][0]
        assertThat(first.fieldNames().asSequence().toList()).describedAs("review M-4: no start, end or update time").containsExactlyInAnyOrder(
            "alertId", "createTime", "type", "source", "metadata",
        )
        assertThat(first["metadata"].fieldNames().asSequence().toList()).containsExactlyInAnyOrder("status", "severity")
        assertThat(root["alerts"][1]["deleted"].asBoolean()).isTrue()
    }

    @Test
    fun `review N-4 - a create time the evidence keeps is a time, never other text`() {
        val body = AlertCenterEvidence.rebuild("""{"alerts":[{"alertId":"a1","createTime":"$CANARY_EMAIL"},{"alertId":"a2","createTime":"2026-11-20T10:00:00Z"}]}""")
        assertThat(body).doesNotContain(CANARY_EMAIL)
        assertThat(json.readTree(body)["alerts"][1]["createTime"].asText()).isEqualTo("2026-11-20T10:00:00Z")
    }

    @Test
    fun `a body that is not an object is recorded as a marker, never verbatim`() {
        assertThat(AlertCenterEvidence.rebuild("<html>$CANARY_EMAIL</html>")).isEqualTo(AlertCenterEvidence.UNREADABLE_BODY)
    }

    @Test
    fun `parses alerts, skips deleted ones, keeps only documented status and severity`() {
        val root = json.readTree(page(
            A("a1", "2026-11-20T10:00:00Z", status = "IN_PROGRESS", severity = "HIGH", end = "2026-11-20T11:00:00Z"),
            A("a2", "2026-11-19T10:00:00Z", deleted = true),
            A("a3", "2026-11-18T10:00:00Z", status = "SOMETHING_NEW", severity = ""),
        ))
        val (alerts, deleted) = AlertCenterEvidence.alerts(root)!!
        assertThat(deleted).isOne()
        assertThat(alerts.map { it.alertId }).containsExactly("a1", "a3")
        assertThat(alerts[0].status).isEqualTo("IN_PROGRESS")
        assertThat(alerts[0].severity).isEqualTo("HIGH")
        assertThat(alerts[0].createdAt).isEqualTo(Instant.parse("2026-11-20T10:00:00Z"))
        assertThat(alerts[1].status).describedAs("an undocumented status is unknown").isNull()
        assertThat(alerts[1].severity).describedAs("Google's empty severity is unknown").isNull()
        assertThat(alerts.toString()).doesNotContain(CANARY_EMAIL, CANARY_DATA)
    }

    @Test
    fun `an alert without an id or a readable create time makes the page unreadable`() {
        assertThat(AlertCenterEvidence.alerts(json.readTree("""{"alerts":[{"createTime":"2026-11-20T10:00:00Z"}]}"""))).isNull()
        assertThat(AlertCenterEvidence.alerts(json.readTree("""{"alerts":[{"alertId":"a1","createTime":"yesterday"}]}"""))).isNull()
        assertThat(AlertCenterEvidence.alerts(json.readTree("""{"alerts":[{"alertId":"bad id!","createTime":"2026-11-20T10:00:00Z"}]}"""))).isNull()
        assertThat(AlertCenterEvidence.alerts(json.readTree("""{"alerts":{}}"""))).isNull()
        assertThat(AlertCenterEvidence.alerts(json.readTree("{}"))).isEqualTo(emptyList<GoogleAlert>() to 0)
    }

    @Test
    fun `a missing type or source is counted under its own words, never dropped`() {
        val (alerts, _) = AlertCenterEvidence.alerts(json.readTree("""{"alerts":[{"alertId":"a1","createTime":"2026-11-20T10:00:00Z"}]}"""))!!
        assertThat(alerts.single().type).isEqualTo(AlertCenterEvidence.UNKNOWN_TYPE)
        assertThat(alerts.single().source).isEqualTo(AlertCenterEvidence.UNKNOWN_SOURCE)
    }

    @Test
    fun `text masks any address and cuts to the limit without splitting a surrogate pair`() {
        assertThat(AlertCenterEvidence.text("  Rule for $CANARY_EMAIL  ")).isEqualTo("Rule for ***@alerts.example")
        assertThat(AlertCenterEvidence.text("   ")).isNull()
        val long = "a".repeat(AlertCenterRead.MAX_TEXT - 1) + "😀" + "b"
        val cut = AlertCenterEvidence.text(long)!!
        assertThat(cut.length).isEqualTo(AlertCenterRead.MAX_TEXT - 1)
        assertThat(AlertCenterEvidence.text("x".repeat(500))!!.length).isEqualTo(AlertCenterRead.MAX_TEXT)
    }

    @Test
    fun `the mask asks for no data, assignee, link or etag`() {
        val fields = Regex("[A-Za-z]+").findAll(AlertCenterRead.FIELDS).map { it.value }.toSet()
        assertThat(fields).doesNotContain("data", "assignee", "etag", "securityInvestigationToolLink", "customerId")
        assertThat(fields).contains("metadata", "status", "severity")
    }
}
