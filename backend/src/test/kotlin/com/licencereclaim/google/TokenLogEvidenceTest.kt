package com.licencereclaim.google

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.google.TokenFixtures.CANARY_EMAIL
import com.licencereclaim.google.TokenFixtures.CANARY_IP
import com.licencereclaim.google.TokenFixtures.CANARY_REQUESTER
import com.licencereclaim.google.TokenFixtures.CANARY_SCOPE
import com.licencereclaim.google.TokenFixtures.Ev
import com.licencereclaim.google.TokenFixtures.page
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** Token log spec §2.1 and §4, rulings 807 to 809, 819 to 821: what a page becomes, and what never survives it. */
class TokenLogEvidenceTest {
    private val json = ObjectMapper()

    @Test
    fun `events carry the key, time, client ID, name and an ordinal for the person, never an address`() {
        val people = HashMap<String, String>()
        val body = page(
            Ev("request", qualifier = "a", requester = CANARY_REQUESTER),
            Ev("request", qualifier = "b", actor = "Other@X.test", requester = null, app = "  Calendly  ", client = "not a client id!"),
        )
        val events = TokenLogEvidence.events(json.readTree(body), "request", people)!!
        assertThat(events).hasSize(2)
        assertThat(events[0].key).isEqualTo("2026-11-10T09:00:00Z|a|request|0")
        assertThat(events[0].at).isEqualTo(Instant.parse("2026-11-10T09:00:00Z"))
        assertThat(events[0].clientId).isEqualTo("111-zoom.apps.googleusercontent.com")
        assertThat(events[0].appName).isEqualTo("Zoom")
        assertThat(events[0].person).describedAs("a request counts its requester, not its actor").isEqualTo("p1")
        assertThat(events[1].clientId).describedAs("ruling 808: a malformed client ID is not trusted").isNull()
        assertThat(events[1].appName).isEqualTo("Calendly")
        assertThat(events[1].person).describedAs("no requester_email: the actor, lower-cased").isEqualTo("p2")
        assertThat(people).containsEntry(CANARY_REQUESTER, "p1").containsEntry("other@x.test", "p2")
        assertThat(events.toString()).doesNotContain(CANARY_REQUESTER).doesNotContain("other@x.test")
    }

    @Test
    fun `a grant counts its actor, the same person keeps one ordinal across pages, and other names on an item are ignored`() {
        val people = HashMap<String, String>()
        val first = TokenLogEvidence.events(json.readTree(page(Ev("authorize", qualifier = "a"))), "authorize", people)!!
        val second = TokenLogEvidence.events(json.readTree(page(Ev("authorize", qualifier = "b", actor = CANARY_EMAIL.uppercase()))), "authorize", people)!!
        assertThat(first.single().person).isEqualTo(second.single().person).isEqualTo("p1")
        assertThat(TokenLogEvidence.events(json.readTree(page(Ev("revoke"))), "authorize", people)).isEmpty()
    }

    @Test
    fun `ruling 820 - an unreadable time makes the page unreadable, a page without items is empty, and items not a list is unreadable`() {
        assertThat(TokenLogEvidence.events(json.readTree(page(Ev("request", time = "yesterday"))), "request", HashMap())).isNull()
        assertThat(TokenLogEvidence.events(json.readTree(page()), "request", HashMap())).isEmpty()
        assertThat(TokenLogEvidence.events(json.readTree("""{"items":{"a":1}}"""), "request", HashMap())).isNull()
    }

    @Test
    fun `ruling 828 (review M4) - two events at one time without a qualifier stay two, and a qualifier still identifies one`() {
        val noQualifier = """{"items":[
            {"id":{"time":"2026-11-10T09:00:00Z"},"actor":{"email":"a@x.test"},"events":[{"name":"request","parameters":[{"name":"app_name","value":"Miro"}]}]},
            {"id":{"time":"2026-11-10T09:00:00Z"},"actor":{"email":"b@x.test"},"events":[{"name":"request","parameters":[{"name":"app_name","value":"Miro"}]}]}
        ]}"""
        val first = TokenLogEvidence.events(json.readTree(noQualifier), "request", HashMap(), page = 0)!!
        assertThat(first.map { it.key }.distinct()).hasSize(2)
        val later = TokenLogEvidence.events(json.readTree(noQualifier), "request", HashMap(), page = 1)!!
        assertThat(later.map { it.key }.toSet()).describedAs("another page's items are other events").doesNotContainAnyElementsOf(first.map { it.key })
        val withQualifier = TokenLogEvidence.events(json.readTree(page(Ev("request", qualifier = "same"))), "request", HashMap(), page = 3)!!
        assertThat(withQualifier.single().key).isEqualTo("2026-11-10T09:00:00Z|same|request|0")
    }

    @Test
    fun `ruling 827 (review M7) - an address in an app's name is reduced to its domain, in the events and the evidence`() {
        val body = page(Ev("authorize", app = "Sync for jane.doe@partner.example"))
        val people = HashMap<String, String>()
        assertThat(TokenLogEvidence.events(json.readTree(body), "authorize", people)!!.single().appName).isEqualTo("Sync for ***@partner.example")
        assertThat(TokenLogEvidence.rebuild(body, "authorize", people)).doesNotContain("jane.doe").contains("***@partner.example")
        assertThat(TokenLogEvidence.appName("  Zoom  ")).isEqualTo("Zoom")
    }

    @Test
    fun `names are cut to 200 characters without splitting a surrogate pair`() {
        val long = "a".repeat(199) + "😀" + "tail"
        assertThat(TokenLogEvidence.cut(long)).hasSize(199)
        assertThat(TokenLogEvidence.cut("b".repeat(250))).hasSize(200)
        assertThat(TokenLogEvidence.cut("short")).isEqualTo("short")
    }

    @Test
    fun `ruling 819 - the rebuilt body keeps the whitelist and the ordinal, and no address, scope, IP or profile`() {
        val people = HashMap<String, String>()
        val body = page(
            Ev("request", requester = CANARY_REQUESTER, extra = listOf("unknown_new_param" to "secret-ish")),
            Ev("authorize", qualifier = "z"),
            next = "tok",
        )
        val rebuilt = TokenLogEvidence.rebuild(body, "request", people)
        assertThat(rebuilt).doesNotContain(CANARY_EMAIL).doesNotContain(CANARY_REQUESTER).doesNotContain(CANARY_SCOPE)
            .doesNotContain(CANARY_IP).doesNotContain("profileId").doesNotContain("scope_data").doesNotContain("unknown_new_param")
        val root = json.readTree(rebuilt)
        assertThat(root["nextPageToken"].asText()).isEqualTo("tok")
        assertThat(root["radarEventsOnPage"].asInt()).describedAs("only events of the requested name").isEqualTo(1)
        val event = root["items"][0]["events"][0]
        assertThat(event["radarPerson"].asText()).isEqualTo("p1")
        assertThat(event["parameters"].map { it["name"].asText() }).containsExactly("app_name", "client_id", "client_type", "app_request_info")
        assertThat(root["items"][0]["actor"]["callerType"].asText()).isEqualTo("USER")
        assertThat(root["items"][1]["events"]).describedAs("the authorize event on a request page is dropped").isEmpty()
        assertThat(TokenLogEvidence.rebuild("not json", "request", people)).contains("omitted")
    }
}
