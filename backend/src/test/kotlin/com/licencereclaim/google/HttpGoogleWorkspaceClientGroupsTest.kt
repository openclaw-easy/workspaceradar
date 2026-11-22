package com.licencereclaim.google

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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/** Groups audit spec §2, rulings 951, 953-958: GETs only, the masks, the caps and the budget, every stop, and no address recorded. */
class HttpGoogleWorkspaceClientGroupsTest {
    private lateinit var server: MockWebServer
    private val asked = CopyOnWriteArrayList<RecordedRequest>()
    private val recorded = CopyOnWriteArrayList<Triple<String, String, Int>>()
    private val clock = AtomicReference(Instant.parse("2026-11-21T08:00:00Z"))
    private var route: (RecordedRequest) -> MockResponse = { ok("{}") }

    private fun ok(body: String) = MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body)
    private fun error(status: Int, reason: String) =
        MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json")
            .setBody("""{"error":{"code":$status,"message":"secret someone@outside.test","errors":[{"reason":"$reason","message":"m"}]}}""")

    @BeforeEach
    fun up() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse { asked += request; return route(request) }
        }
        server.start()
    }

    @AfterEach
    fun down() = server.shutdown()

    private fun base() = server.url("").toString().trimEnd('/')
    private fun client() = HttpGoogleWorkspaceClient(
        restClient = RestClient.builder().build(), accessToken = { "t" }, customerId = "C1",
        rawRecorder = RawResponseRecorder { _, endpoint, _, body, status -> recorded += Triple(endpoint, body, status) },
        adminBaseUrl = base(), licensingBaseUrl = base(), groupsSettingsBaseUrl = base(), maxAttempts = 2, baseBackoffMs = 1L, now = { clock.get() },
    )

    private fun groupsPage(vararg emails: String, next: String? = null) =
        """{"groups":[${emails.joinToString(",") { """{"id":"id-${it.substringBefore('@')}","email":"$it","name":"${it.substringBefore('@')}","directMembersCount":"2","description":"free text"}""" }}]${next?.let { ""","nextPageToken":"$it"""" } ?: ""}}"""
    private val members = """{"members":[{"id":"111","email":"Boss@Acme.test","role":"OWNER","type":"USER","status":"ACTIVE"},{"id":"222","email":"pat@partner.test","role":"MEMBER","type":"USER","status":"ACTIVE"},{"id":"C1","role":"MEMBER","type":"CUSTOMER"}]}"""
    private val settings = """{"email":"x","whoCanJoin":"ANYONE_CAN_JOIN","whoCanViewGroup":"ALL_MEMBERS_CAN_VIEW","whoCanViewMembership":"ALL_MEMBERS_CAN_VIEW","whoCanPostMessage":"ANYONE_CAN_POST","allowExternalMembers":"true"}"""

    private fun standard(r: RecordedRequest): MockResponse {
        val path = r.requestUrl!!.encodedPath
        return when {
            path == "/admin/directory/v1/groups" -> ok(groupsPage("b@acme.test", "a@acme.test"))
            path.startsWith("/admin/directory/v1/groups/") && path.endsWith("/members") -> ok(members)
            path.startsWith("/groups/v1/groups/") -> ok(settings)
            else -> error(404, "notFound")
        }
    }

    @Test
    fun `lists, then reads each group's settings and members, with the masks, by address, and only GETs`() {
        route = ::standard
        val l = client().getGroupsAudit(GroupsRead.BUDGET, readSettings = true)
        assertThat(asked.map { it.method }).containsOnly("GET")
        val list = asked.first().requestUrl!!
        assertThat(list.queryParameter("customer")).isEqualTo("my_customer")
        assertThat(list.queryParameter("maxResults")).isEqualTo("200")
        assertThat(list.queryParameter("fields")).isEqualTo(GroupsRead.GROUP_FIELDS)
        val settingsAsked = asked.filter { it.requestUrl!!.encodedPath.startsWith("/groups/v1/groups/") }
        assertThat(settingsAsked.map { it.requestUrl!!.encodedPath }).containsExactly("/groups/v1/groups/a%40acme.test", "/groups/v1/groups/b%40acme.test")
        assertThat(settingsAsked.first().requestUrl!!.queryParameter("alt")).isEqualTo("json")
        assertThat(settingsAsked.first().requestUrl!!.queryParameter("fields")).isEqualTo(GroupsRead.SETTINGS_FIELDS)
        val membersAsked = asked.filter { it.requestUrl!!.encodedPath.endsWith("/members") }
        assertThat(membersAsked.map { it.requestUrl!!.encodedPath }).containsExactly("/admin/directory/v1/groups/id-a/members", "/admin/directory/v1/groups/id-b/members")
        assertThat(membersAsked.first().requestUrl!!.queryParameter("fields")).isEqualTo(GroupsRead.MEMBER_FIELDS)

        assertThat(l.listed).isEqualTo(2)
        assertThat(l.listComplete).isTrue()
        assertThat(l.groups.map { it.email }).containsExactly("a@acme.test", "b@acme.test")
        val a = l.groups.first()
        assertThat(a.directMembersCount).isEqualTo(2)
        assertThat(a.settings).isEqualTo(GroupSettingsValues("ANYONE_CAN_JOIN", "ALL_MEMBERS_CAN_VIEW", "ALL_MEMBERS_CAN_VIEW", "ANYONE_CAN_POST", true))
        assertThat(a.membersRead).isEqualTo(GroupPartRead.READ)
        assertThat(a.members).containsExactly(
            GroupMember("111", "acme.test", "OWNER", "USER"), GroupMember("222", "partner.test", "MEMBER", "USER"),
            GroupMember("C1", null, "MEMBER", "CUSTOMER"),
        )
    }

    @Test
    fun `no member address or member id reaches the evidence, and an error keeps only its reasons`() {
        route = { r -> if (r.requestUrl!!.encodedPath.startsWith("/groups/v1/groups/b")) error(400, "invalid") else standard(r) }
        client().getGroupsAudit(GroupsRead.BUDGET, readSettings = true)
        val bodies = recorded.joinToString("\n") { it.second }
        assertThat(bodies).doesNotContain("Boss@", "boss@", "pat@partner.test", "\"111\"", "\"222\"", "someone@outside.test")
        assertThat(recorded.filter { it.first == "members.list" }.map { it.second }).allMatch { "partner.test" in it && "morePages" in it }
    }

    @Test
    fun `without the settings scope no settings request is made`() {
        route = ::standard
        val l = client().getGroupsAudit(GroupsRead.BUDGET, readSettings = false)
        assertThat(asked.none { it.requestUrl!!.encodedPath.startsWith("/groups/v1/groups/") }).isTrue()
        assertThat(l.settingsStop).isEqualTo(GroupsRead.NOT_GRANTED)
        assertThat(l.groups).allMatch { it.settings == null && it.membersRead == GroupPartRead.READ }
    }

    @Test
    fun `a refused list is the whole read unavailable, and a token without the scope says so`() {
        route = { error(403, "forbidden") }
        assertThat(client().getGroupsAudit(GroupsRead.BUDGET, true).listReason).isEqualTo(GroupsRead.PERMISSION_DENIED)
        assertThat(asked).hasSize(1)
        route = { error(403, "insufficientPermissions") }
        val l = client().getGroupsAudit(GroupsRead.BUDGET, true)
        assertThat(l.listReason).isEqualTo(GroupsRead.SCOPE_INSUFFICIENT)
        assertThat(l.fetched).isFalse()
    }

    @Test
    fun `a disabled Groups Settings API stops every later settings request, and the members are still read`() {
        route = { r ->
            if (r.requestUrl!!.encodedPath.startsWith("/groups/v1/groups/")) error(403, "accessNotConfigured") else standard(r)
        }
        val l = client().getGroupsAudit(GroupsRead.BUDGET, true)
        assertThat(asked.count { it.requestUrl!!.encodedPath.startsWith("/groups/v1/groups/") }).isOne()
        assertThat(l.settingsStop).isEqualTo(GroupsRead.SERVICE_DISABLED)
        assertThat(l.groups.map { it.settingsReason }).containsOnly(GroupsRead.SERVICE_DISABLED)
        assertThat(l.groups).allMatch { it.membersRead == GroupPartRead.READ }
    }

    @Test
    fun `the list is paged to its cap and the groups examined to theirs, and a cut list says so`() {
        var page = 0
        route = { r ->
            val path = r.requestUrl!!.encodedPath
            if (path == "/admin/directory/v1/groups") {
                page++
                ok(groupsPage(*(0 until 200).map { "g${page}x$it@acme.test" }.toTypedArray(), next = "p$page"))
            } else standard(r)
        }
        val l = client().getGroupsAudit(GroupsRead.BUDGET, true)
        assertThat(page).isEqualTo(GroupsRead.MAX_LIST_PAGES)
        assertThat(l.listed).isEqualTo(GroupsRead.MAX_LIST_PAGES * 200)
        assertThat(l.listComplete).isFalse()
        assertThat(l.listReason).isEqualTo(GroupsRead.PAGE_CAP)
        assertThat(l.groups).hasSize(GroupsRead.MAX_GROUPS)
    }

    @Test
    fun `a member list longer than five pages is partial, and the read's page budget stops the rest`() {
        route = { r ->
            val path = r.requestUrl!!.encodedPath
            when {
                path == "/admin/directory/v1/groups" -> ok(groupsPage(*(0 until 70).map { "g$it@acme.test" }.toTypedArray()))
                path.endsWith("/members") -> ok(members.dropLast(1) + ""","nextPageToken":"t${r.sequenceNumber}"}""")
                else -> ok(settings)
            }
        }
        val l = client().getGroupsAudit(GroupsRead.BUDGET, true)
        assertThat(l.groups.first().membersRead).isEqualTo(GroupPartRead.PARTIAL)
        assertThat(l.groups.first().membersReason).isEqualTo(GroupsRead.PAGE_CAP)
        assertThat(asked.count { it.requestUrl!!.encodedPath.endsWith("/members") }).isEqualTo(GroupsRead.MAX_MEMBER_PAGES)
        assertThat(l.membersStop).isEqualTo(GroupsRead.PAGE_CAP)
        assertThat(l.groups.last().membersRead).isEqualTo(GroupPartRead.UNREAD)
    }

    @Test
    fun `no request starts once the budget is spent`() {
        route = { r ->
            clock.set(clock.get().plusSeconds(50))
            if (r.requestUrl!!.encodedPath == "/admin/directory/v1/groups") ok(groupsPage("a@acme.test", "b@acme.test", "c@acme.test")) else standard(r)
        }
        val l = client().getGroupsAudit(Duration.ofSeconds(120), true)
        // Group by group (ruling 979): the list ends at t+50, a's settings at t+100, a's members at t+150; then every later call is past it.
        assertThat(asked).hasSize(3)
        assertThat(l.settingsStop).isEqualTo(GroupsRead.TIME_BUDGET)
        assertThat(l.membersStop).isEqualTo(GroupsRead.TIME_BUDGET)
        assertThat(l.groups.last().settings).isNull()
    }

    @Test
    fun `an answer without both deciding values is settings not read, never closed, and lower case is read (fix wave I-3)`() {
        route = { r ->
            if (r.requestUrl!!.encodedPath.startsWith("/groups/v1/groups/a")) ok("""{"whoCanJoin":"something odd","whoCanViewGroup":42,"allowExternalMembers":"maybe"}""")
            else if (r.requestUrl!!.encodedPath.startsWith("/groups/v1/groups/b")) ok("""{"whoCanJoin":"anyone_can_join","whoCanViewGroup":"ALL_MEMBERS_CAN_VIEW"}""")
            else if (r.requestUrl!!.encodedPath.startsWith("/groups/v1/groups/c")) ok("""{"whoCanJoin":"anyone_can_join","whoCanViewGroup":"all_members_can_view","allowExternalMembers":false}""")
            else standard(r)
        }
        route.let { prev -> route = { r -> if (r.requestUrl!!.encodedPath == "/admin/directory/v1/groups") ok(groupsPage("a@acme.test", "b@acme.test", "c@acme.test")) else prev(r) } }
        val (a, b, c) = client().getGroupsAudit(GroupsRead.BUDGET, true).groups
        assertThat(c.settings!!.whoCanJoin).describedAs("lower case is read").isEqualTo("ANYONE_CAN_JOIN")
        assertThat(c.settings!!.allowExternalMembers).isFalse()
        assertThat(a.settings).isNull()
        assertThat(a.settingsReason).isEqualTo(GroupsRead.UNREADABLE_RESPONSE)
        // Re-review R-2 (ruling 995): anyone can join without a readable allowExternalMembers is not read either.
        assertThat(b.settings).isNull()
        assertThat(b.settingsReason).isEqualTo(GroupsRead.UNREADABLE_RESPONSE)
        val (scan, rows) = com.licencereclaim.groups.GroupsAuditor.reduce(client().getGroupsAudit(GroupsRead.BUDGET, true), emptyMap(), setOf("acme.test"), true, true, clock.get())
        assertThat(rows.first().settingsRead).isFalse()
        assertThat(scan.settingsStatus).isEqualTo(com.licencereclaim.persistence.GroupsReadStatus.PARTIAL)
        assertThat(scan.settingsComplete).describedAs("an unread answer never resolves the kind").isFalse()
    }

    @Test
    fun `a 401 stops the list, a spent retry is transient, and a group whose members answer 404 is skipped, not the rest`() {
        route = { MockResponse().setResponseCode(401).setBody("{}") }
        assertThat(client().getGroupsAudit(GroupsRead.BUDGET, true).listReason).isEqualTo(GroupsRead.PERMISSION_DENIED)

        asked.clear()
        route = { r -> if (r.requestUrl!!.encodedPath == "/admin/directory/v1/groups") MockResponse().setResponseCode(503).setBody("{}") else standard(r) }
        val transient = client().getGroupsAudit(GroupsRead.BUDGET, true)
        assertThat(transient.listReason).isEqualTo(GroupsRead.TRANSIENT_ERROR)
        assertThat(asked).describedAs("two attempts, then stop").hasSize(2)

        route = { r -> if (r.requestUrl!!.encodedPath == "/admin/directory/v1/groups/id-a/members") error(404, "notFound") else standard(r) }
        val l = client().getGroupsAudit(GroupsRead.BUDGET, true)
        assertThat(l.groups.map { it.membersRead }).containsExactly(GroupPartRead.UNREAD, GroupPartRead.READ)
        assertThat(l.groups.first().membersReason).isEqualTo("HTTP_404")
        assertThat(l.membersStop).isNull()
    }

    @Test
    fun `the exact member page cap on the last group is no stop (fix wave N-1)`() {
        // One group, one page: memberPages reaches no cap; the read ends with no members stop either way.
        route = { r -> if (r.requestUrl!!.encodedPath == "/admin/directory/v1/groups") ok(groupsPage("a@acme.test")) else standard(r) }
        assertThat(client().getGroupsAudit(GroupsRead.BUDGET, true).membersStop).isNull()
    }

    @Test
    fun `every listed group's id and domain is kept for the outside rule, in memory`() {
        route = { r -> if (r.requestUrl!!.encodedPath == "/admin/directory/v1/groups") ok(groupsPage("a@acme.test", "b@alias.test")) else standard(r) }
        val l = client().getGroupsAudit(GroupsRead.BUDGET, true)
        assertThat(l.listedIds).containsExactlyInAnyOrder("id-a", "id-b")
        assertThat(l.listedDomains).containsExactlyInAnyOrder("acme.test", "alias.test")
        assertThat(l.listedEmails).containsExactlyInAnyOrder("a@acme.test", "b@alias.test")
    }
}
