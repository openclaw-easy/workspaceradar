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
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Spec 2026-11-19 (admin log) §1.2, §1.6: one listing per name, every page or nothing, redacted before it is recorded. */
class HttpAdminLogClientTest {
    private lateinit var server: MockWebServer
    private val answers = ConcurrentHashMap<String, ArrayDeque<MockResponse>>()
    private val asked = CopyOnWriteArrayList<RecordedRequest>()
    private val recorded = CopyOnWriteArrayList<Pair<String, String>>()
    private val end = Instant.parse("2026-11-19T08:00:00Z")
    private val since = AdminLogGroup.entries.associateWith { end.minus(it.window) }

    private fun json(status: Int, body: String) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)
    private fun answer(name: String, vararg responses: MockResponse) { answers.getOrPut(name) { ArrayDeque() }.addAll(responses) }
    private fun page(items: String, next: String? = null) =
        json(200, """{"kind":"admin#reports#activities",${next?.let { "\"nextPageToken\":\"$it\"," } ?: ""}"items":[$items]}""")
    private fun item(time: String, qualifier: String, events: String, actor: String = """{"email":"Admin@X.test","callerType":"USER","profileId":"111"}""") =
        """{"id":{"time":"$time","uniqueQualifier":"$qualifier","applicationName":"admin"},"actor":$actor,"ipAddress":"203.0.113.7","ownerDomain":"x.test","events":[$events]}"""
    private fun event(name: String, vararg params: String) = """{"type":"USER_SETTINGS","name":"$name","parameters":[${params.joinToString(",")}]}"""
    private fun param(name: String, value: String) = """{"name":"$name","value":"$value"}"""

    @BeforeEach
    fun start() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                val name = request.requestUrl!!.queryParameter("eventName") ?: "none"
                return answers[name]?.removeFirstOrNull() ?: json(200, "{}")
            }
        }
        server.start()
    }

    @AfterEach
    fun stop() = server.shutdown()

    private fun client() = HttpGoogleWorkspaceClient(
        restClient = RestClient.builder().build(), accessToken = { "t" }, customerId = "C1",
        rawRecorder = RawResponseRecorder { _, endpoint, _, body, _ -> recorded += endpoint to body },
        adminBaseUrl = server.url("").toString().trimEnd('/'), licensingBaseUrl = server.url("").toString().trimEnd('/'),
        maxAttempts = 2, baseBackoffMs = 1L, now = { end },
    )

    @Test
    fun `asks one listing per event name, each from its group's window, with the field mask and no end time`() {
        val listing = client().getAdminLogEvents(since)

        assertThat(listing.readNames).containsExactlyInAnyOrderElementsOf(AdminLogEvents.NAMES)
        assertThat(asked).hasSize(52)
        assertThat(asked.map { it.requestUrl!!.queryParameter("eventName") }).containsExactlyElementsOf(AdminLogEvents.NAMES)
        assertThat(asked).allSatisfy { r ->
            val url = r.requestUrl!!
            // Spec 2026-11-20 §4.1: the ten account warnings go to the login log, every other name to the admin log.
            val log = if (url.queryParameter("eventName") in AdminLogEvents.LOGIN_NAMES) "login" else "admin"
            assertThat(url.encodedPath).isEqualTo("/admin/reports/v1/activity/users/all/applications/$log")
            assertThat(url.queryParameter("endTime")).isNull()
            assertThat(url.queryParameter("maxResults")).isEqualTo("1000")
            assertThat(url.queryParameter("fields")).isEqualTo(
                "nextPageToken,items(id(time,uniqueQualifier),actor(email,callerType),events(type,name,parameters(name,value,multiValue,boolValue,intValue)))",
            )
        }
        fun startOf(name: String) = asked.single { it.requestUrl!!.queryParameter("eventName") == name }.requestUrl!!.queryParameter("startTime")
        assertThat(startOf("SUSPEND_USER")).isEqualTo("2026-05-23T08:00:00Z")
        assertThat(startOf("CHANGE_APPLICATION_SETTING")).isEqualTo("2026-10-15T08:00:00Z")
    }

    @Test
    fun `an account warning names the affected account, the attack warning its actor, and the evidence keeps only who`() {
        answer("suspicious_login", page(item("2026-11-18T09:30:00Z", "w1",
            event("suspicious_login", param("affected_email_address", "Bob@X.test"), param("login_type", "google_password"), param("is_second_factor", "false")),
            actor = """{"email":"bob@x.test","profileId":"222"}""")))
        answer("gov_attack_warning", page(item("2026-11-18T10:00:00Z", "w2", event("gov_attack_warning"), actor = """{"email":"Alice@X.test"}""")))

        val listing = client().getAdminLogEvents(since)

        val warning = listing.events.single { it.name == "suspicious_login" }
        assertThat(warning.group).isEqualTo(AdminLogGroup.GOOGLE_FLAGGED)
        assertThat(warning.userEmail).isEqualTo("bob@x.test")
        assertThat(warning.details).isEmpty()
        assertThat(listing.events.single { it.name == "gov_attack_warning" }.userEmail).isEqualTo("alice@x.test")
        val body = recorded.single { it.first == "activities.list login suspicious_login" }.second
        assertThat(body).contains("Bob@X.test").doesNotContain("login_type").doesNotContain("is_second_factor").doesNotContain("203.0.113")
        assertThat(asked.single { it.requestUrl!!.queryParameter("eventName") == "gov_attack_warning" }.requestUrl!!.encodedPath)
            .isEqualTo("/admin/reports/v1/activity/users/all/applications/login")
    }

    @Test
    fun `an account warning without its target parameter names its actor, as live Google may (spec check 6)`() {
        answer("account_disabled_password_leak", page(item("2026-11-18T09:30:00Z", "w3", event("account_disabled_password_leak"), actor = """{"email":"Small@X.test"}""")))
        answer("SUSPEND_USER", page(item("2026-11-18T09:40:00Z", "s1", event("SUSPEND_USER"), actor = """{"email":"Admin@X.test","callerType":"USER"}""")))

        val events = client().getAdminLogEvents(since).events

        assertThat(events.single { it.name == "account_disabled_password_leak" }.userEmail).isEqualTo("small@x.test")
        assertThat(events.single { it.name == "SUSPEND_USER" }.userEmail).describedAs("an admin change without its target names nobody: the actor did it").isNull()
    }

    @Test
    fun `reads every page of a name and keys each event by Google's own identity`() {
        answer("SUSPEND_USER",
            page(item("2026-11-12T10:07:47.011Z", "q1", event("SUSPEND_USER", param("USER_EMAIL", "Leaver@X.test"))), next = "p2"),
            page(item("1759312800", "q2", event("SUSPEND_USER", param("USER_EMAIL", "small@x.test")))))

        val events = client().getAdminLogEvents(since).events.filter { it.name == "SUSPEND_USER" }

        assertThat(events.map { it.key }).containsExactly(
            "2026-11-12T10:07:47.011Z|q1|SUSPEND_USER|0", "${Instant.ofEpochSecond(1_759_312_800)}|q2|SUSPEND_USER|0",
        )
        assertThat(events.map { it.userEmail }).containsExactly("leaver@x.test", "small@x.test")
        assertThat(events.first().actorEmail).isEqualTo("admin@x.test")
        assertThat(events.first().actorCallerType).isEqualTo("USER")
        assertThat(asked.filter { it.requestUrl!!.queryParameter("eventName") == "SUSPEND_USER" }[1].requestUrl!!.queryParameter("pageToken")).isEqualTo("p2")
    }

    @Test
    fun `an item's events of another name are neither kept nor recorded`() {
        answer("SUSPEND_USER", page(item("2026-11-01T09:30:00Z", "q1",
            event("SUSPEND_USER", param("USER_EMAIL", "a@x.test")) + "," + event("CHANGE_PASSWORD", param("USER_EMAIL", "a@x.test")) + "," +
                event("SUSPEND_USER", param("USER_EMAIL", "b@x.test")))))

        val events = client().getAdminLogEvents(since).events

        assertThat(events.map { it.key }).containsExactly("2026-11-01T09:30:00Z|q1|SUSPEND_USER|0", "2026-11-01T09:30:00Z|q1|SUSPEND_USER|1")
        val body = recorded.single { it.first == "activities.list admin SUSPEND_USER" }.second
        assertThat(body).doesNotContain("CHANGE_PASSWORD").doesNotContain("203.0.113").doesNotContain("profileId").doesNotContain("ownerDomain")
    }

    @Test
    fun `a name with more than five pages is unread and keeps none of its events`() {
        answer("CHANGE_APPLICATION_SETTING", *(1..6).map { n ->
            page(item("2026-11-0${n}T09:30:00Z", "q$n", event("CHANGE_APPLICATION_SETTING", param("SETTING_NAME", "s$n"))), next = "p${n + 1}")
        }.toTypedArray())

        val listing = client().getAdminLogEvents(since)

        assertThat(listing.unreadNames).containsExactly("CHANGE_APPLICATION_SETTING")
        assertThat(listing.reasonByName["CHANGE_APPLICATION_SETTING"]).isEqualTo("TOO_MANY_EVENTS")
        assertThat(listing.events.filter { it.name == "CHANGE_APPLICATION_SETTING" }).isEmpty()
        assertThat(asked.count { it.requestUrl!!.queryParameter("eventName") == "CHANGE_APPLICATION_SETTING" }).isEqualTo(5)
        assertThat(listing.readNames).hasSize(51)
    }

    @Test
    fun `a 401 stops the read after one request, and every name is unread`() {
        answer("SUSPEND_USER", json(401, """{"error":{"code":401,"status":"UNAUTHENTICATED"}}"""))

        val listing = client().getAdminLogEvents(since)

        assertThat(asked).hasSize(1)
        assertThat(listing.unreadNames).containsExactlyInAnyOrderElementsOf(AdminLogEvents.NAMES)
        assertThat(listing.reasonByName.values).containsOnly("PERMISSION_DENIED")
        assertThat(listing.events).isEmpty()
    }

    @Test
    fun `a 200 whose body is not a JSON object leaves that name unread, never read and empty`() {
        answer("SUSPEND_USER", json(200, "null"))
        answer("UNSUSPEND_USER", json(200, "[]"))
        answer("DELETE_USER", json(200, ""))

        val listing = client().getAdminLogEvents(since)

        assertThat(listing.unreadNames).containsExactlyInAnyOrder("SUSPEND_USER", "UNSUSPEND_USER", "DELETE_USER")
        assertThat(listing.reasonByName.filterKeys { it in listing.unreadNames }.values).containsOnly("UNREADABLE_RESPONSE")
        assertThat(listing.readNames).hasSize(49)
    }

    @Test
    fun `a 403 stops the read after one request, and every name is unread`() {
        answer("SUSPEND_USER", json(403, """{"error":{"code":403,"errors":[{"reason":"forbidden"}]}}"""))

        val listing = client().getAdminLogEvents(since)

        assertThat(asked).hasSize(1)
        assertThat(listing.unreadNames).containsExactlyInAnyOrderElementsOf(AdminLogEvents.NAMES)
        assertThat(listing.reasonByName.values).containsOnly("PERMISSION_DENIED")
        assertThat(listing.events).isEmpty()
    }

    @Test
    fun `a 400 or 404 on a first page is not readable, on a later page unread, and never none`() {
        // The 400 Google gave live for a name it does not take (two names in one request, 2026-11-19).
        answer("UNSUSPEND_USER", json(400, """{"error":{"code":400,"message":"Invalid request: filter.event_type doesn't follow \\w+ pattern"}}"""))
        answer("DELETE_USER", json(404, """{"error":{"code":404}}"""))
        answer("ARCHIVE_USER", page(item("2026-11-01T09:30:00Z", "q1", event("ARCHIVE_USER", param("USER_EMAIL", "a@x.test"))), next = "p2"), json(404, "{}"))

        val listing = client().getAdminLogEvents(since)

        assertThat(listing.notReadableNames).containsExactlyInAnyOrder("UNSUSPEND_USER", "DELETE_USER")
        assertThat(listing.unreadNames).containsExactly("ARCHIVE_USER")
        assertThat(listing.events.filter { it.name == "ARCHIVE_USER" }).isEmpty()
        assertThat(listing.readNames).hasSize(49)
    }

    @Test
    fun `the first name to spend its retries makes every later name unread without a request`() {
        answer("DELETE_USER", json(503, "{}"), json(503, "{}"))

        val listing = client().getAdminLogEvents(since)

        assertThat(listing.readNames).containsExactlyInAnyOrder("SUSPEND_USER", "UNSUSPEND_USER")
        assertThat(listing.unreadNames).hasSize(50)
        assertThat(listing.reasonByName.values).containsOnly("TRANSIENT_ERROR")
        assertThat(asked).hasSize(4)
    }

    @Test
    fun `an unreadable page or time makes that name unread and the rest are read`() {
        answer("SUSPEND_USER", json(200, "not json"))
        answer("UNSUSPEND_USER", page(item("not a time", "q1", event("UNSUSPEND_USER", param("USER_EMAIL", "a@x.test")))))

        val listing = client().getAdminLogEvents(since)

        assertThat(listing.unreadNames).containsExactlyInAnyOrder("SUSPEND_USER", "UNSUSPEND_USER")
        assertThat(listing.reasonByName["SUSPEND_USER"]).isEqualTo("UNREADABLE_RESPONSE")
        assertThat(listing.readNames).hasSize(50)
        assertThat(recorded.single { it.first == "activities.list admin SUSPEND_USER" }.second).contains("omitted")
    }

    @Test
    fun `the evidence keeps only the whitelist, with addresses outside the customer's accounts blanked`() {
        answer("REQUEST_MAILBOX_DUMP", page(item("2026-10-05T09:30:00Z", "q1",
            event("REQUEST_MAILBOX_DUMP", param("USER_EMAIL", "small@x.test"), param("SEARCH_QUERY_FOR_DUMP", "from:boss secret")))))
        answer("CHANGE_APPLICATION_SETTING", page(item("2026-11-18T09:30:00Z", "q2",
            event("CHANGE_APPLICATION_SETTING", param("APPLICATION_NAME", "Gmail"), param("SETTING_NAME", "Approved senders"),
                param("NEW_VALUE", "approved.sender@partner.example"), param("GROUP_EMAIL", "team@x.test"), param("SETTING_DESCRIPTION", "typed")))))
        answer("MAIL_ROUTING_DESTINATION_ADDED", page(item("2026-10-10T09:30:00Z", "q4",
            event("MAIL_ROUTING_DESTINATION_ADDED", param("USER_EMAIL", "leaver@x.test"), param("NEW_VALUE", "Boss.Private@gmail.com")))))
        answer("ASSIGN_ROLE", page(item("2026-11-12T10:07:47.011Z", "q5",
            event("ASSIGN_ROLE", param("USER_EMAIL", "carol@x.test"), param("ROLE_NAME", "_SEED_ADMIN_ROLE"), param("ROLE_ASSIGNMENT_ID", "77")))))
        answer("CREATE_DATA_TRANSFER_REQUEST", page(item("2026-10-10T09:30:00Z", "q3",
            event("CREATE_DATA_TRANSFER_REQUEST", param("USER_EMAIL", "leaver@x.test"), param("DESTINATION_USER_EMAIL", "alice@x.test"),
                """{"name":"APPLICATION_NAME","multiValue":["Drive and Docs"]}"""))))

        val listing = client().getAdminLogEvents(since)

        val dump = recorded.single { it.first == "activities.list admin REQUEST_MAILBOX_DUMP" }.second
        assertThat(dump).contains("small@x.test").doesNotContain("SEARCH_QUERY").doesNotContain("secret")
        val setting = recorded.single { it.first == "activities.list admin CHANGE_APPLICATION_SETTING" }.second
        assertThat(setting).contains("Approved senders").doesNotContain("NEW_VALUE").doesNotContain("partner.example").doesNotContain("GROUP_EMAIL")
            .doesNotContain("team@").doesNotContain("SETTING_DESCRIPTION")
        val routing = recorded.single { it.first == "activities.list admin MAIL_ROUTING_DESTINATION_ADDED" }.second
        assertThat(routing).contains("***@gmail.com").doesNotContain("Boss.Private").contains("leaver@x.test")
        val role = recorded.single { it.first == "activities.list admin ASSIGN_ROLE" }.second
        assertThat(role).doesNotContain("_SEED_ADMIN_ROLE").doesNotContain("ROLE_ASSIGNMENT_ID")
        assertThat(listing.events.single { it.name == "ASSIGN_ROLE" }.details).isEqualTo(mapOf("superAdminRole" to true))
        val transfer = recorded.single { it.first == "activities.list admin CREATE_DATA_TRANSFER_REQUEST" }.second
        assertThat(transfer).contains("alice@x.test").contains("Drive and Docs")
        assertThat(listing.events.single { it.name == "CHANGE_APPLICATION_SETTING" }.details["scope"]).isEqualTo("GROUP")
        assertThat(listing.events.single { it.name == "CREATE_DATA_TRANSFER_REQUEST" }.destinationUserEmail).isEqualTo("alice@x.test")
    }

    @Test
    fun `the evidence counts an API client's scopes, cuts sign-in and licensing values, and blanks every address but the customer's accounts`() {
        // Rulings 237 and 238: no scope list, the tables' 120-character cut, and kept()'s rewrite on every value but spec §1.6's four.
        val scopes = (1..30).joinToString(",") { "\"https://www.googleapis.com/auth/scope$it\"" }
        answer("AUTHORIZE_API_CLIENT_ACCESS", page(item("2026-11-10T09:30:00Z", "q1",
            event("AUTHORIZE_API_CLIENT_ACCESS", param("API_CLIENT_NAME", "1234567890"), """{"name":"API_SCOPES","multiValue":[$scopes]}"""))))
        answer("ENFORCE_STRONG_AUTHENTICATION", page(item("2026-11-10T09:30:00Z", "q2",
            event("ENFORCE_STRONG_AUTHENTICATION", param("NEW_VALUE", "x".repeat(300)), param("OLD_VALUE", "set by Old.Admin@x.test")))))
        answer("CHANGE_LICENSE_AUTO_ASSIGN", page(item("2026-11-10T09:30:00Z", "q3",
            event("CHANGE_LICENSE_AUTO_ASSIGN", param("PRODUCT_NAME", "Google Workspace"), param("NEW_VALUE", "y".repeat(300))))))
        answer("UPDATE_DYNAMIC_LICENSE", page(item("2026-11-10T09:30:00Z", "q4",
            event("UPDATE_DYNAMIC_LICENSE", param("PRODUCT_NAME", "Google Workspace"), param("OLD_VALUE", "rule for Someone@partner.example")))))
        answer("CREATE_EMAIL_MONITOR", page(item("2026-11-10T09:30:00Z", "q5",
            event("CREATE_EMAIL_MONITOR", param("USER_EMAIL", "leaver@x.test"), param("EMAIL_MONITOR_DEST_EMAIL", "Spy.Person@outside.example")))))
        answer("RENAME_USER", page(item("2026-11-10T09:30:00Z", "q6",
            event("RENAME_USER", param("USER_EMAIL", "old.name@x.test"), param("NEW_VALUE", "New.Name@x.test")))))

        val listing = client().getAdminLogEvents(since)

        fun evidence(name: String) = recorded.single { it.first == "activities.list admin $name" }.second
        assertThat(evidence("AUTHORIZE_API_CLIENT_ACCESS")).contains("1234567890").contains("\"radarScopeCount\":30").doesNotContain("\"scopeCount\"")
            .doesNotContain("googleapis.com").doesNotContain("API_SCOPES")
        assertThat(listing.events.single { it.name == "AUTHORIZE_API_CLIENT_ACCESS" }.details["scopeCount"]).isEqualTo(30)
        assertThat(evidence("ENFORCE_STRONG_AUTHENTICATION")).contains("x".repeat(119) + "…").doesNotContain("x".repeat(120))
            .contains("set by ***@x.test").doesNotContain("Old.Admin")
        assertThat(evidence("CHANGE_LICENSE_AUTO_ASSIGN")).contains("y".repeat(119) + "…").doesNotContain("y".repeat(120))
        assertThat(evidence("UPDATE_DYNAMIC_LICENSE")).contains("rule for ***@partner.example").doesNotContain("Someone")
        assertThat(evidence("CREATE_EMAIL_MONITOR")).contains("***@outside.example").doesNotContain("Spy.Person").contains("leaver@x.test")
        assertThat(evidence("RENAME_USER")).contains("old.name@x.test").contains("\"New.Name@x.test\"").doesNotContain("***")
        assertThat(listing.events.single { it.name == "RENAME_USER" }.renamedTo).isEqualTo("new.name@x.test")
    }

    @Test
    fun `ruling 883, with a time budget, every name after it runs out is unread without a request, and without one nothing changes`() {
        var t = end
        val ticking = HttpGoogleWorkspaceClient(
            restClient = RestClient.builder().build(), accessToken = { "t" }, customerId = "C1",
            adminBaseUrl = server.url("").toString().trimEnd('/'), licensingBaseUrl = server.url("").toString().trimEnd('/'),
            maxAttempts = 2, baseBackoffMs = 1L,
            // Each look at the clock is ten seconds later: the 90-second budget runs out after a few names.
            now = { t.also { t = t.plusSeconds(10) } }, adminLogBudget = java.time.Duration.ofSeconds(90),
        )
        val listing = ticking.getAdminLogEvents(since)
        assertThat(asked.size).isBetween(1, 10)
        assertThat(listing.readNames).hasSize(asked.size)
        assertThat(listing.unreadNames).hasSize(52 - asked.size)
        assertThat(listing.reasonByName.values.toSet()).containsExactly(HttpGoogleWorkspaceClient.TIME_BUDGET)

        asked.clear()
        assertThat(client().getAdminLogEvents(since).readNames).hasSize(52)
        assertThat(asked).hasSize(52)
    }

    @Test
    fun `ruling 895, the budget is checked before every next page, so a long name stops there, unread`() {
        var looks = 0
        answer("SUSPEND_USER", page(item("2026-11-18T08:00:00.000Z", "q1", event("SUSPEND_USER", param("USER_EMAIL", "a@x.test"))), next = "p2"),
            page(item("2026-11-18T07:00:00.000Z", "q2", event("SUSPEND_USER", param("USER_EMAIL", "b@x.test")))))
        val ticking = HttpGoogleWorkspaceClient(
            restClient = RestClient.builder().build(), accessToken = { "t" }, customerId = "C1",
            adminBaseUrl = server.url("").toString().trimEnd('/'), licensingBaseUrl = server.url("").toString().trimEnd('/'),
            maxAttempts = 2, baseBackoffMs = 1L,
            // The budget's start and the first name's check see the start; the check before the second page is past it.
            now = { if (++looks <= 2) end else end.plusSeconds(100) }, adminLogBudget = java.time.Duration.ofSeconds(90),
        )
        val listing = ticking.getAdminLogEvents(since)
        assertThat(asked).hasSize(1)
        assertThat(listing.readNames).isEmpty()
        assertThat(listing.events).describedAs("a name cut short keeps nothing").isEmpty()
        assertThat(listing.reasonByName["SUSPEND_USER"]).isEqualTo(HttpGoogleWorkspaceClient.TIME_BUDGET)
        assertThat(listing.unreadNames).hasSize(52)
    }

    @Test
    fun `the daily read's client is built with the short budget, two attempts, never the scan's seven`() {
        answer("SUSPEND_USER", json(503, "{}"), json(503, "{}"), json(503, "{}"), json(503, "{}"))
        val poll = com.licencereclaim.scan.ScanOrchestrator.pollClient(
            RestClient.builder().build(), { "t" }, "C1", RawResponseRecorder { _, _, _, _, _ -> }, adminBaseUrl = server.url("").toString().trimEnd('/'), now = { end },
        )
        val listing = poll.getAdminLogEvents(since)
        assertThat(asked).describedAs("two attempts on the first name, then every name unread without a request").hasSize(2)
        assertThat(listing.unreadNames).hasSize(52)
    }
}
