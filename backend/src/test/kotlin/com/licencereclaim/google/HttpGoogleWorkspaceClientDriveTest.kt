package com.licencereclaim.google

import com.licencereclaim.google.DriveFixtures.DOC_ID
import com.licencereclaim.google.DriveFixtures.SHARED_DRIVE
import com.licencereclaim.google.DriveFixtures.TITLE
import com.licencereclaim.google.DriveFixtures.event
import com.licencereclaim.google.DriveFixtures.item
import com.licencereclaim.google.DriveFixtures.p
import com.licencereclaim.google.DriveFixtures.page
import com.licencereclaim.google.DriveFixtures.pb
import com.licencereclaim.google.DriveFixtures.pm
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.web.client.RestClient
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/** Drive sharing spec §2.1-§2.2 and §3.4: one listing per name, capped and budgeted, every recorded body rebuilt first. */
class HttpGoogleWorkspaceClientDriveTest {
    private lateinit var server: MockWebServer
    private val answers = ConcurrentHashMap<String, ArrayDeque<MockResponse>>()
    /** A name whose every request answers this (after its queued answers). */
    private val always = ConcurrentHashMap<String, (Int) -> MockResponse>()
    private val asked = CopyOnWriteArrayList<RecordedRequest>()
    private val recorded = CopyOnWriteArrayList<Triple<String, String, Int>>()
    private val start = Instant.parse("2026-10-22T08:00:00Z")
    private val clock = AtomicReference(Instant.parse("2026-11-21T08:00:00Z"))
    private var onRequest: () -> Unit = {}
    private val own = setOf("x.test")

    private fun json(status: Int, body: String) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)
    private fun answer(name: String, vararg responses: MockResponse) { answers.getOrPut(name) { ArrayDeque() }.addAll(responses) }
    private fun names() = asked.mapNotNull { it.requestUrl!!.queryParameter("eventName") }

    @BeforeEach
    fun up() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                onRequest()
                val url = request.requestUrl!!
                val key = url.queryParameter("eventName") ?: "probe:" + url.pathSegments[url.pathSegments.size - 3]
                answers[key]?.removeFirstOrNull()?.let { return it }
                always[key]?.let { return it(asked.count { r -> (r.requestUrl!!.queryParameter("eventName") ?: "") == key }) }
                return json(200, page())
            }
        }
        server.start()
    }

    @AfterEach
    fun down() = server.shutdown()

    private fun client(maxAttempts: Int = 2) = HttpGoogleWorkspaceClient(
        restClient = RestClient.builder().build(), accessToken = { "t" }, customerId = "C1",
        rawRecorder = RawResponseRecorder { _, endpoint, _, body, status -> recorded += Triple(endpoint, body, status) },
        adminBaseUrl = server.url("").toString().trimEnd('/'), licensingBaseUrl = server.url("").toString().trimEnd('/'),
        maxAttempts = maxAttempts, baseBackoffMs = 1L, now = { clock.get() },
    )

    private fun read(probes: (Set<String>) -> List<String> = { emptyList() }, budget: Duration = DriveSharingRead.BUDGET) =
        client().getDriveSharingEvents(start, budget, probes, own)

    @Test
    fun `asks the eight names in order, one request each, with the mask, the start and no end time`() {
        val listing = read()
        assertThat(names()).containsExactlyElementsOf(DriveLogEvents.NAMES)
        assertThat(asked).allSatisfy { r ->
            val url = r.requestUrl!!
            assertThat(url.encodedPath).isEqualTo("/admin/reports/v1/activity/users/all/applications/drive")
            assertThat(url.queryParameter("startTime")).isEqualTo("2026-10-22T08:00:00Z")
            assertThat(url.queryParameter("endTime")).isNull()
            assertThat(url.queryParameter("filters")).describedAs("ruling 679").isNull()
            assertThat(url.queryParameter("maxResults")).isEqualTo("1000")
            assertThat(url.queryParameter("fields")).isEqualTo(
                "nextPageToken,items(id(time,uniqueQualifier),actor(email,callerType),events(type,name,parameters(name,value,boolValue,multiValue)))",
            )
        }
        assertThat(listing.readByName.values).containsOnly(DriveNameRead.READ)
        assertThat(listing.refused).isNull()
        assertThat(listing.coverageEvents).isEmpty()
    }

    @Test
    fun `parses each event of the asked name, with multiValue and boolValue, an ordinal for the file and no shared drive name`() {
        answer(
            DriveLogEvents.VISIBILITY,
            json(200, page(
                item("2026-11-20T10:00:00.000Z", "q1", "Alice@X.test",
                    event(DriveLogEvents.VISIBILITY, p("owner", "Alice@X.test"), pb("owner_is_shared_drive", false), p("new_value", "people_with_link"), p("doc_type", "folder")),
                    event("view", p("owner", "alice@x.test"))),
                item("2026-11-20T11:00:00.000Z", "q2", "bob@x.test",
                    event(DriveLogEvents.VISIBILITY, p("owner", SHARED_DRIVE), pb("owner_is_shared_drive", true), pm("new_value", "public_on_the_web"), docId = "OTHERID")),
                item("2026-11-20T12:00:00.000Z", "q3", "alice@x.test",
                    event(DriveLogEvents.VISIBILITY, p("owner", "alice@x.test"), p("new_value", "private"))),
            )),
        )
        val events = read().events
        assertThat(events).hasSize(3)
        val (a, b, c) = events
        assertThat(a.key).isEqualTo("2026-11-20T10:00:00Z|q1|change_document_visibility|0")
        assertThat(a.owner).isEqualTo("alice@x.test")
        assertThat(a.actorEmail).isEqualTo("alice@x.test")
        assertThat(a.actorCallerType).isEqualTo("USER")
        assertThat(a.fileRef).isEqualTo("f1")
        assertThat(a.docType).isEqualTo("folder")
        assertThat(a.params).containsEntry("new_value", "people_with_link").doesNotContainKeys("doc_title", "doc_id", "billable", "owner")
        assertThat(b.ownerIsSharedDrive).isTrue()
        assertThat(b.owner).describedAs("a shared drive's name never leaves the client").isNull()
        assertThat(b.params).containsEntry("new_value", "public_on_the_web")
        assertThat(b.fileRef).isEqualTo("f2")
        assertThat(c.fileRef).describedAs("one file, one ordinal, within the call").isEqualTo("f1")
        assertThat(events.toString()).doesNotContain(TITLE, DOC_ID, SHARED_DRIVE, "alice")
    }

    @Test
    fun `page 11 of a name is never asked, the name is PARTIAL with its ten pages counted, and the rest still read`() {
        always[DriveLogEvents.USER_ACCESS] = { n ->
            json(200, page(item("2026-11-${10 + (n % 10)}T10:00:00Z", "u$n", "bob@x.test",
                event(DriveLogEvents.USER_ACCESS, p("owner", "bob@x.test"), p("target_user", "c$n@partner.example"), p("new_value", "can_view"), docId = "d$n")), next = "t$n"))
        }
        val listing = read()
        assertThat(names().count { it == DriveLogEvents.USER_ACCESS }).isEqualTo(10)
        assertThat(listing.readByName[DriveLogEvents.USER_ACCESS]).isEqualTo(DriveNameRead.PARTIAL)
        assertThat(listing.reasonByName[DriveLogEvents.USER_ACCESS]).isEqualTo(DriveSharingRead.NAME_PAGE_CAP)
        assertThat(listing.events.count { it.name == DriveLogEvents.USER_ACCESS }).isEqualTo(10)
        assertThat(listing.pagesByName[DriveLogEvents.USER_ACCESS]).isEqualTo(10)
        assertThat(listing.readByName.filterKeys { it != DriveLogEvents.USER_ACCESS }.values).containsOnly(DriveNameRead.READ)
    }

    @Test
    fun `forty pages in all end the read, every later name is unread PAGE_CAP and never asked`() {
        DriveLogEvents.NAMES.take(4).forEach { name -> always[name] = { n -> json(200, page(next = "$name-$n")) } }
        val listing = read()
        assertThat(asked).hasSize(40)
        assertThat(DriveLogEvents.NAMES.take(4).map { listing.readByName[it] }).containsOnly(DriveNameRead.PARTIAL)
        DriveLogEvents.NAMES.drop(4).forEach {
            assertThat(listing.readByName[it]).isEqualTo(DriveNameRead.UNREAD)
            assertThat(listing.reasonByName[it]).isEqualTo(DriveSharingRead.PAGE_CAP)
        }
    }

    @Test
    fun `no request is started once the budget is spent`() {
        onRequest = { clock.updateAndGet { it.plusSeconds(61) } }
        val listing = read()
        assertThat(names()).containsExactly(DriveLogEvents.PUBLISH, DriveLogEvents.MEMBERSHIP)
        assertThat(listing.readByName[DriveLogEvents.PUBLISH]).isEqualTo(DriveNameRead.READ)
        DriveLogEvents.NAMES.drop(2).forEach {
            assertThat(listing.readByName[it]).isEqualTo(DriveNameRead.UNREAD)
            assertThat(listing.reasonByName[it]).isEqualTo(DriveSharingRead.TIME_BUDGET)
        }
        assertThat(listing.coverageEvents).describedAs("no probe past the budget").isEmpty()
    }

    @Test
    fun `a budget spent in the middle of a name leaves it PARTIAL with what was read`() {
        always[DriveLogEvents.PUBLISH] = { n -> json(200, page(item("2026-11-20T10:00:0${n % 10}Z", "p$n", "carol@x.test",
            event(DriveLogEvents.PUBLISH, p("owner", "carol@x.test"), p("new_publish_visibility", "public_on_the_web"), docId = "d$n")), next = "t$n")) }
        onRequest = { clock.updateAndGet { it.plusSeconds(50) } }
        val listing = read()
        assertThat(asked).hasSize(3)
        assertThat(listing.readByName[DriveLogEvents.PUBLISH]).isEqualTo(DriveNameRead.PARTIAL)
        assertThat(listing.reasonByName[DriveLogEvents.PUBLISH]).isEqualTo(DriveSharingRead.TIME_BUDGET)
        assertThat(listing.events).hasSize(3)
    }

    @Test
    fun `a 403 for the scope is PERMISSION_DENIED, nothing more is asked, and it is not a refusal`() {
        answer(DriveLogEvents.PUBLISH, json(403, """{"error":{"code":403,"message":"Request had insufficient authentication scopes.","errors":[{"reason":"insufficientPermissions"}]}}"""))
        val listing = read(probes = { listOf("a@x.test") })
        assertThat(asked).hasSize(1)
        assertThat(listing.refused).isNull()
        assertThat(listing.readByName.values).containsOnly(DriveNameRead.UNREAD)
        assertThat(listing.reasonByName.values).containsOnly(DriveSharingRead.PERMISSION_DENIED)
        assertThat(listing.coverageEvents).isEmpty()
    }

    @Test
    fun `a 403 forbidden on the first name is the read refused, with Google's status and reason only, and nothing else asked`() {
        answer(DriveLogEvents.PUBLISH, json(403, """{"error":{"code":403,"message":"Caller does not have access to $TITLE","errors":[{"reason":"forbidden","message":"$DOC_ID"}]}}"""))
        val listing = read(probes = { listOf("a@x.test") })
        assertThat(asked).hasSize(1)
        assertThat(listing.refused).isEqualTo("HTTP_403:forbidden")
        assertThat(listing.readByName.values).containsOnly(DriveNameRead.UNREAD)
        assertThat(listing.events).isEmpty()
        assertThat(listing.coverageEvents).isEmpty()
        assertThat(recorded.single().second).contains("forbidden").doesNotContain(TITLE, DOC_ID, "Caller")
        assertThat(recorded.single().third).isEqualTo(403)
    }

    @Test
    fun `a 400 on the first name is a refusal too, and a 400 on name 7 is that name not readable`() {
        answer(DriveLogEvents.PUBLISH, json(400, """{"error":{"code":400,"message":"bad"}}"""))
        assertThat(read().refused).isEqualTo("HTTP_400")
        asked.clear()
        answer(DriveLogEvents.ACCESS_SCOPE_HR, json(400, """{"error":{"code":400,"message":"Invalid value for eventName","errors":[{"reason":"invalid"}]}}"""))
        val listing = read()
        assertThat(asked).hasSize(8)
        assertThat(listing.refused).isNull()
        assertThat(listing.readByName[DriveLogEvents.ACCESS_SCOPE_HR]).isEqualTo(DriveNameRead.NOT_READABLE)
        assertThat(listing.reasonByName[DriveLogEvents.ACCESS_SCOPE_HR]).isEqualTo("HTTP_400")
        assertThat(listing.readByName.filterKeys { it != DriveLogEvents.ACCESS_SCOPE_HR }.values).containsOnly(DriveNameRead.READ)
    }

    @Test
    fun `a 403 on a later name stops the read from there, keeping what was read`() {
        answer(DriveLogEvents.ACCESS_SCOPE, json(403, """{"error":{"code":403,"errors":[{"reason":"forbidden"}]}}"""))
        val listing = read()
        assertThat(asked).hasSize(4)
        assertThat(listing.refused).isNull()
        assertThat(DriveLogEvents.NAMES.take(3).map { listing.readByName[it] }).containsOnly(DriveNameRead.READ)
        assertThat(DriveLogEvents.NAMES.drop(3).map { listing.reasonByName[it] }).containsOnly(DriveSharingRead.PERMISSION_DENIED)
    }

    @Test
    fun `a 503 storm spends one retry budget, then every later name is unread without a request`() {
        always[DriveLogEvents.PUBLISH] = { json(503, "<html>unavailable</html>") }
        val listing = read()
        assertThat(asked).hasSize(2)
        assertThat(listing.readByName.values).containsOnly(DriveNameRead.UNREAD)
        assertThat(listing.reasonByName.values).containsOnly(DriveSharingRead.TRANSIENT_ERROR)
        assertThat(recorded.map { it.second }).allSatisfy { assertThat(it).doesNotContain("html") }
    }

    @Test
    fun `an unreadable second page ends the name as PARTIAL, and an unreadable first page as UNREAD`() {
        answer(DriveLogEvents.MEMBERSHIP, json(200, page(next = "t1")), json(200, "[]"))
        answer(DriveLogEvents.VISIBILITY, json(200, page(item("not a time", "q", "a@x.test", event(DriveLogEvents.VISIBILITY)))))
        val listing = read()
        assertThat(listing.readByName[DriveLogEvents.MEMBERSHIP]).isEqualTo(DriveNameRead.PARTIAL)
        assertThat(listing.reasonByName[DriveLogEvents.MEMBERSHIP]).isEqualTo(DriveSharingRead.UNREADABLE_RESPONSE)
        assertThat(listing.readByName[DriveLogEvents.VISIBILITY]).isEqualTo(DriveNameRead.UNREAD)
        assertThat(listing.readByName[DriveLogEvents.USER_ACCESS]).isEqualTo(DriveNameRead.READ)
    }

    @Test
    fun `a probe page with more to read and no own file is UNREAD, not SILENT, and one with an own file is LOGGED (Batch A review 4)`() {
        answer("probe:gail@x.test", json(200, page(item("2026-11-19T10:00:00Z", "g", "gail@x.test", event("view", p("owner", "dave@x.test"))), next = "more")))
        answer("probe:hal@x.test", json(200, page(item("2026-11-19T10:00:00Z", "h", "hal@x.test", event("edit", p("owner", "hal@x.test"))), next = "more")))
        val c = read(probes = { listOf("gail@x.test", "hal@x.test") }).coverageEvents
        assertThat(c.getValue("gail@x.test")).isEqualTo(ProbeResult.unread(DriveSharingRead.PROBE_INCOMPLETE))
        assertThat(c.getValue("hal@x.test")).isEqualTo(ProbeResult(true, true, null))
        assertThat(asked.count { it.requestUrl!!.queryParameter("eventName") == null }).describedAs("one page each, never a second").isEqualTo(2)
    }

    @Test
    fun `the probe is given the owners seen, asks at most nine seats' own events, and keeps only times and own-file flags`() {
        answer(DriveLogEvents.PUBLISH, json(200, page(item("2026-11-20T10:00:00Z", "q", "carol@x.test",
            event(DriveLogEvents.PUBLISH, p("owner", "Carol@x.test"), p("new_publish_visibility", "public_on_the_web")),
            event(DriveLogEvents.PUBLISH, p("owner", SHARED_DRIVE), pb("owner_is_shared_drive", true))))))
        answer("probe:dave@x.test", json(200, page(item("2026-11-19T10:00:00Z", "d", "dave@x.test",
            event("edit", p("owner", "dave@x.test")), event("view", p("owner", "erin@x.test"))))))
        answer("probe:erin@x.test", json(200, page(item("2026-11-19T10:00:00Z", "e", "erin@x.test", event("view", p("owner", "dave@x.test"))))))
        answer("probe:fay@x.test", json(404, """{"error":{"code":404,"message":"fay@x.test not found"}}"""))
        var given: Set<String>? = null
        val emails = listOf("dave@x.test", "erin@x.test", "fay@x.test") + (1..9).map { "s$it@x.test" }
        val listing = read(probes = { owners -> given = owners; emails })

        assertThat(given).containsExactly("carol@x.test")
        val probes = asked.filter { it.requestUrl!!.queryParameter("eventName") == null }
        assertThat(probes).hasSize(9)
        assertThat(probes).allSatisfy { r ->
            assertThat(r.requestUrl!!.encodedPath).matches("/admin/reports/v1/activity/users/[^/]+/applications/drive")
            assertThat(r.requestUrl!!.queryParameter("maxResults")).isEqualTo("100")
            assertThat(r.requestUrl!!.queryParameter("startTime")).isEqualTo("2026-10-22T08:00:00Z")
        }
        val c = listing.coverageEvents
        assertThat(c.getValue("dave@x.test")).isEqualTo(ProbeResult(true, true, null))
        assertThat(c.getValue("erin@x.test")).describedAs("someone else's file proves nothing").isEqualTo(ProbeResult(true, false, null))
        assertThat(c.getValue("fay@x.test")).isEqualTo(ProbeResult.unread("HTTP_404"))
        assertThat(c.filterKeys { it.startsWith("s") }.values.filter { it.reason == DriveSharingRead.PROBE_CAP }).hasSize(3)
        val probeBodies = recorded.filter { it.first == "activities.list drive probe" }.map { it.second }
        assertThat(probeBodies).hasSize(9)
        assertThat(probeBodies.joinToString()).contains("radarOwnFile").doesNotContain(TITLE, DOC_ID, "owner", "edit", "not found")
    }

    @Test
    fun `a probe refused stops the probes after it`() {
        answer("probe:a@x.test", json(403, """{"error":{"code":403}}"""))
        answer(DriveLogEvents.PUBLISH, json(200, page()))
        val listing = read(probes = { listOf("a@x.test", "b@x.test") })
        assertThat(listing.coverageEvents.getValue("a@x.test").reason).isEqualTo(DriveSharingRead.PERMISSION_DENIED)
        assertThat(listing.coverageEvents.getValue("b@x.test").reason).isEqualTo(DriveSharingRead.PERMISSION_DENIED)
        assertThat(asked.count { it.requestUrl!!.queryParameter("eventName") == null }).isEqualTo(1)
    }

    @Test
    fun `every recorded page is rebuilt, with no title, no id, no outside address, only the events a count rests on`() {
        answer(DriveLogEvents.USER_ACCESS, json(200, page(
            item("2026-11-20T10:00:00Z", "q1", "outsider@partner.example",
                event(DriveLogEvents.USER_ACCESS, p("owner", "bob@x.test"), p("target_user", "client@partner.example"), p("new_value", "can_view"))),
            item("2026-11-20T11:00:00Z", "q2", "bob@x.test",
                event(DriveLogEvents.USER_ACCESS, p("owner", "bob@x.test"), p("target_user", "carol@x.test"), p("new_value", "can_edit"))),
        )))
        read()
        val body = recorded.single { it.first == "activities.list drive change_user_access" }.second
        assertThat(body).doesNotContain(TITLE, DOC_ID, "client@", "outsider@", "carol@", "203.0.113.9", "ownerDomain", "profileId", "billable")
        assertThat(body).contains("***@partner.example", "bob@x.test", "\"radarFile\":\"f1\"", "\"radarEventsOnPage\":2", "\"radarEventsKept\":1")
    }

    @Test
    fun `the interface's default answers every name unread, and never throws`() {
        val listing = (object : GoogleWorkspaceClient by FixtureDomain.client {})
            .getDriveSharingEvents(start, DriveSharingRead.BUDGET, { error("never asked") }, own)
        assertThat(listing.readByName.values).containsOnly(DriveNameRead.UNREAD)
        assertThat(listing.reasonByName.values).containsOnly(DriveSharingRead.NOT_SUPPORTED)
    }
}
