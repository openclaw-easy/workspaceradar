package com.licencereclaim.google

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.drive.DriveClassifier
import com.licencereclaim.google.DriveFixtures.DOC_ID
import com.licencereclaim.google.DriveFixtures.SHARED_DRIVE
import com.licencereclaim.google.DriveFixtures.TITLE
import com.licencereclaim.google.DriveFixtures.event
import com.licencereclaim.google.DriveFixtures.item
import com.licencereclaim.google.DriveFixtures.p
import com.licencereclaim.google.DriveFixtures.page
import com.licencereclaim.google.DriveFixtures.pb
import com.licencereclaim.google.DriveFixtures.pm
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** Drive sharing spec §4.1-§4.3: the evidence keeps only the counted events, and never a title, an id or an outside person. */
class DriveSharingEvidenceTest {
    private val json = ObjectMapper()
    private val own = setOf("x.test")
    private val classified: (String) -> (com.fasterxml.jackson.databind.JsonNode) -> Boolean = { name ->
        { node -> DriveClassifier.classify(DriveSharingEvidence.eventOf(node, name, "", Instant.EPOCH, null, null, null), own) != null }
    }

    @Test
    fun `the canary title and id are gone, outside people keep only their domain, and a shared drive is never named`() {
        val body = page(
            item("2026-11-20T10:00:00Z", "q1", "Outsider@Partner.example",
                event(DriveLogEvents.USER_ACCESS, p("owner", "Bob@X.test"), p("target_user", "client@partner.example"), p("new_value", "can_view"),
                    p("visibility_change", "external"), p("originating_app_id", "123"), p("owner_shared_drive_id", "SDID"))),
            item("2026-11-20T11:00:00Z", "q2", "alice@x.test",
                event(DriveLogEvents.USER_ACCESS, p("owner", SHARED_DRIVE), pb("owner_is_shared_drive", true), p("shared_drive_id", "SDID2"),
                    pm("target_user", "someone@gmail.com"), p("new_value", "can_edit"), docId = "SECONDID")),
            next = "token-2",
        )
        val refs = HashMap<String, String>()
        val out = DriveSharingEvidence.rebuild(body, DriveLogEvents.USER_ACCESS, refs, own, classified(DriveLogEvents.USER_ACCESS))

        assertThat(out).doesNotContain(TITLE, DOC_ID, "SECONDID", SHARED_DRIVE, "SDID", "client@", "someone@", "outsider@", "originating_app_id", "billable", "doc_id", "doc_title")
        val root = json.readTree(out)
        assertThat(root["nextPageToken"].asText()).isEqualTo("token-2")
        val first = root["items"][0]
        assertThat(first["actor"]["email"].asText()).isEqualTo("***@partner.example")
        assertThat(first["actor"]["callerType"].asText()).isEqualTo("USER")
        assertThat(first["id"]["uniqueQualifier"].asText()).isEqualTo("q1")
        val ev = first["events"][0]
        assertThat(ev["radarFile"].asText()).isEqualTo("f1")
        fun param(e: com.fasterxml.jackson.databind.JsonNode, name: String) = e["parameters"].first { it["name"].asText() == name }
        assertThat(param(ev, "owner")["value"].asText()).isEqualTo("bob@x.test")
        assertThat(param(ev, "target_user")["value"].asText()).isEqualTo("***@partner.example")
        val second = root["items"][1]["events"][0]
        assertThat(second["radarFile"].asText()).isEqualTo("f2")
        assertThat(param(second, "owner")["value"].asText()).isEqualTo(DriveSharingEvidence.SHARED_DRIVE)
        assertThat(param(second, "owner_is_shared_drive")["boolValue"].asBoolean()).isTrue()
        assertThat(param(second, "target_user")["multiValue"][0].asText()).isEqualTo("***@gmail.com")
        assertThat(refs).containsOnlyKeys(DOC_ID, "SECONDID")
    }

    @Test
    fun `a target_domain that holds an address keeps only its domain (Batch A review 3)`() {
        val body = page(
            item("2026-11-20T10:00:00Z", "q1", "bob@x.test",
                event(DriveLogEvents.VISIBILITY, p("owner", "bob@x.test"), p("new_value", "public_in_the_domain"), p("target_domain", "secret-local@partner.example"))),
            item("2026-11-20T10:01:00Z", "q2", "bob@x.test",
                event(DriveLogEvents.VISIBILITY, p("owner", "bob@x.test"), p("new_value", "public_in_the_domain"), p("target_domain", "partner.example"))),
        )
        val out = DriveSharingEvidence.rebuild(body, DriveLogEvents.VISIBILITY, HashMap(), own, { true })
        assertThat(out).doesNotContain("secret-local").contains("partner.example")
        val items = json.readTree(out)["items"]
        fun target(i: Int) = items[i]["events"][0]["parameters"].first { it["name"].asText() == "target_domain" }["value"].asText()
        assertThat(target(1)).isEqualTo("partner.example")
    }

    @Test
    fun `an outside value whose domain is no domain name keeps nothing of it, as a shared drive's name would be (final review 9)`() {
        val body = page(
            item("2026-11-20T10:00:00Z", "q1", "Board Room@Strategy Drive.Q4 Plans",
                event(DriveLogEvents.USER_ACCESS, p("owner", "Finance Team Drive@Budget 2027.Secret"), p("target_user", "x@Merger Talks.Acme"),
                    p("new_value", "can_view"), p("visibility_change", "external"))),
            item("2026-11-20T10:01:00Z", "q2", "bob@x.test",
                event(DriveLogEvents.USER_ACCESS, p("owner", "carol@partner.example"), p("target_user", "client@partner.example"), p("new_value", "can_view"))),
            item("2026-11-20T10:02:00Z", "q3", "bob@x.test",
                event(DriveLogEvents.USER_ACCESS, p("owner", "bob@x.test"), p("target_user", "Hiring Pipeline Drive"), p("new_value", "can_view"))),
            item("2026-11-20T10:03:00Z", "q4", "bob@x.test",
                event(DriveLogEvents.USER_ACCESS, p("owner", "bob@x.test"), p("target_user", "Partner.Example"), p("new_value", "can_view"))),
        )
        val out = DriveSharingEvidence.rebuild(body, DriveLogEvents.USER_ACCESS, HashMap(), own, { true })
        assertThat(out.lowercase()).doesNotContain("strategy drive", "q4 plans", "budget 2027", "secret", "merger talks", "acme", "hiring pipeline")
        val items = json.readTree(out)["items"]
        fun param(i: Int, name: String) = items[i]["events"][0]["parameters"].first { it["name"].asText() == name }["value"].asText()
        assertThat(items[0]["actor"]["email"].asText()).isEqualTo("***")
        assertThat(param(0, "owner")).isEqualTo("***")
        assertThat(param(0, "target_user")).isEqualTo("***")
        assertThat(param(1, "owner")).isEqualTo("***@partner.example")
        assertThat(param(1, "target_user")).isEqualTo("***@partner.example")
        assertThat(param(2, "target_user")).describedAs("a bare value that is no domain name").isEqualTo("***")
        assertThat(param(3, "target_user")).describedAs("a bare domain").isEqualTo("partner.example")
    }

    @Test
    fun `uncounted events are dropped, the page's totals are kept, and values are cut to 120 characters`() {
        val long = "v".repeat(300)
        val body = page(
            item("2026-11-20T10:00:00Z", "q1", "bob@x.test",
                event(DriveLogEvents.USER_ACCESS, p("owner", "bob@x.test"), p("target_user", "carol@x.test"), p("new_value", "can_view")),
                event("view", p("owner", "bob@x.test"))),
            item("2026-11-20T11:00:00Z", "q2", "bob@x.test",
                event(DriveLogEvents.USER_ACCESS, p("owner", "bob@x.test"), p("target_user", "x@partner.example"), p("new_value", "can_view"), p("doc_type", long))),
        )
        val out = json.readTree(DriveSharingEvidence.rebuild(body, DriveLogEvents.USER_ACCESS, HashMap(), own, classified(DriveLogEvents.USER_ACCESS)))
        assertThat(out["radarEventsOnPage"].asInt()).isEqualTo(2)
        assertThat(out["radarEventsKept"].asInt()).isEqualTo(1)
        assertThat(out["items"]).hasSize(1)
        assertThat(out["items"][0]["id"]["uniqueQualifier"].asText()).isEqualTo("q2")
        val docType = out["items"][0]["events"][0]["parameters"].first { it["name"].asText() == "doc_type" }["value"].asText()
        assertThat(docType).hasSize(120)
        assertThat(out.toString()).doesNotContain("carol@")

        val empty = json.readTree(DriveSharingEvidence.rebuild(page(), DriveLogEvents.USER_ACCESS, HashMap(), own) { true })
        assertThat(empty["radarEventsOnPage"].asInt()).isZero()
        assertThat(empty["items"]).isEmpty()
    }

    @Test
    fun `an answer that cannot be read is not kept, and a kept-test that throws keeps nothing`() {
        assertThat(DriveSharingEvidence.rebuild("<html>$TITLE</html>", DriveLogEvents.PUBLISH, HashMap(), own) { true }).doesNotContain(TITLE).contains("omitted")
        assertThat(DriveSharingEvidence.rebuild("[]", DriveLogEvents.PUBLISH, HashMap(), own) { true }).contains("omitted")
        val body = page(item("2026-11-20T10:00:00Z", "q", "a@x.test", event(DriveLogEvents.PUBLISH, p("owner", "a@x.test"))))
        assertThat(json.readTree(DriveSharingEvidence.rebuild(body, DriveLogEvents.PUBLISH, HashMap(), own) { error("boom") })["radarEventsKept"].asInt()).isZero()
        assertThat(DriveSharingEvidence.rebuildProbe("nope", "a@x.test")).contains("omitted")
    }

    @Test
    fun `the probe keeps each event's time and whether the file was the seat's own, nothing else`() {
        val body = page(item("2026-11-20T10:00:00Z", "q", "dave@x.test",
            event("edit", p("owner", "Dave@x.test")),
            event("view", p("owner", "erin@x.test")),
            event("edit", p("owner", SHARED_DRIVE), pb("owner_is_shared_drive", true))))
        val out = DriveSharingEvidence.rebuildProbe(body, "dave@x.test")
        assertThat(out).doesNotContain(TITLE, DOC_ID, SHARED_DRIVE, "erin", "dave", "edit", "view")
        val root = json.readTree(out)
        assertThat(root["items"].map { it["radarOwnFile"].asBoolean() }).containsExactly(true, false, false)
        assertThat(root["items"][0]["id"]["time"].asText()).isEqualTo("2026-11-20T10:00:00Z")
        assertThat(DriveSharingEvidence.ownFileSeen(json.readTree(body), "dave@x.test")).isTrue()
        assertThat(DriveSharingEvidence.ownFileSeen(json.readTree(body), "erin@x.test")).isTrue()
        assertThat(DriveSharingEvidence.ownFileSeen(json.readTree(body), "frank@x.test")).isFalse()
    }

    @Test
    fun `an error body keeps Google's code and reason identifiers only`() {
        val out = DriveSharingEvidence.errorBody("""{"error":{"code":403,"message":"$TITLE is private","status":"PERMISSION_DENIED","errors":[{"reason":"forbidden","message":"$DOC_ID"}]}}""")
        assertThat(out).doesNotContain(TITLE, DOC_ID).contains("403", "forbidden", "PERMISSION_DENIED")
        assertThat(DriveSharingEvidence.errorReasons("""{"error":{"errors":[{"reason":"insufficientPermissions"},{"reason":"not an identifier!"}],"details":[{"reason":"ACCESS_TOKEN_SCOPE_INSUFFICIENT"}]}}"""))
            .containsExactly("insufficientPermissions", "ACCESS_TOKEN_SCOPE_INSUFFICIENT")
        assertThat(DriveSharingEvidence.errorReasons("not json")).isEmpty()
    }

    @Test
    fun `only whitelisted parameters are read, and a page with an unreadable time is not understood`() {
        val node = json.readTree(event(DriveLogEvents.VISIBILITY, p("new_value", "people_with_link"), p("shared_drive_id", "S"), p("is_encrypted", "false")))
        assertThat(DriveSharingEvidence.parameters(node)).containsOnlyKeys("doc_id", "new_value")
        val bad = json.readTree(page(item("yesterday", "q", "a@x.test", event(DriveLogEvents.VISIBILITY))))
        assertThat(DriveSharingEvidence.events(bad, DriveLogEvents.VISIBILITY, HashMap())).isNull()
        assertThat(DriveSharingEvidence.events(json.readTree("{}"), DriveLogEvents.VISIBILITY, HashMap())).isEmpty()
    }
}
