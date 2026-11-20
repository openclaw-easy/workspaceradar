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
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/** Settings audit spec §1.2, §2, rulings 372, 373, 388: the three reads, paced, bounded and never "nothing set" when unread. */
class HttpSecurityReadClientTest {
    private lateinit var server: MockWebServer
    /** Answers by setting type (from the filter) or by path for the Directory reads. */
    private val answers = ConcurrentHashMap<String, ArrayDeque<MockResponse>>()
    private val asked = CopyOnWriteArrayList<RecordedRequest>()
    private val askedAt = CopyOnWriteArrayList<Instant>()
    private val recorded = CopyOnWriteArrayList<Triple<String, String, Int>>()
    private val clock = AtomicReference(Instant.parse("2026-11-20T08:00:00Z"))
    private val sleeps = CopyOnWriteArrayList<Long>()
    /** Moves the fake clock on by this much at every request: Google taking its time. */
    @Volatile private var requestCostMs = 0L

    private fun json(status: Int, body: String) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)
    private fun answer(key: String, vararg responses: MockResponse) { answers.getOrPut(key) { ArrayDeque() }.addAll(responses) }
    private fun typeOf(r: RecordedRequest): String? =
        r.requestUrl!!.queryParameter("filter")?.let { Regex("""\?(.+)\$'\)""").find(it)?.groupValues?.get(1)?.replace("\\\\.", ".") }

    private fun policies(vararg items: String, next: String? = null) =
        json(200, """{${next?.let { "\"nextPageToken\":\"$it\"," } ?: ""}"policies":[${items.joinToString(",")}]}""")

    private fun policy(type: String, ou: String, value: String, sort: String = "101", group: String = "", query: String? = null) =
        """{"name":"policies/x","customer":"customers/C1","type":"ADMIN","policyQuery":{"orgUnit":"orgUnits/$ou","group":"$group",""" +
            """"query":"${query ?: "entity.org_units.exists(org_unit, org_unit.org_unit_id == orgUnitId('$ou'))"}","sortOrder":$sort},""" +
            """"setting":{"type":"settings/$type","value":$value}}"""

    @BeforeEach
    fun start() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                askedAt += clock.get()
                clock.updateAndGet { it.plusMillis(requestCostMs) }
                val key = typeOf(request) ?: request.requestUrl!!.encodedPath.substringAfterLast('/')
                return answers[key]?.removeFirstOrNull() ?: when (key) {
                    "orgunits" -> json(200, """{"organizationUnits":[{"orgUnitId":"id:root1","orgUnitPath":"/"}]}""")
                    "roles", "roleassignments" -> json(200, """{"items":[]}""")
                    else -> policies()
                }
            }
        }
        server.start()
    }

    @AfterEach
    fun stop() = server.shutdown()

    private fun client() = HttpGoogleWorkspaceClient(
        restClient = RestClient.builder().build(), accessToken = { "t" }, customerId = "C1",
        rawRecorder = RawResponseRecorder { api, endpoint, _, _, status -> recorded += Triple(api, endpoint, status) },
        adminBaseUrl = server.url("").toString().trimEnd('/'), licensingBaseUrl = server.url("").toString().trimEnd('/'),
        cloudIdentityBaseUrl = server.url("").toString().trimEnd('/'),
        maxAttempts = 2, baseBackoffMs = 1L, now = { clock.get() },
        sleeper = { ms -> sleeps += ms; clock.updateAndGet { it.plusMillis(ms) } },
    )

    private val budget = Duration.ofSeconds(90)

    @Test
    fun `reads one listing per setting type, anchored, with the page size and the field mask, and parses what Google writes`() {
        answer(
            "gmail.auto_forwarding",
            policies(policy("gmail.auto_forwarding", "root1", """{"enableAutoForwarding":true,"allowed_forwarding_destination":"ANY_ADDRESS"}""", "201.00045")),
        )
        val listing = client().getPolicies(PolicySettings.TYPES, budget)

        assertThat(listing.readTypes).containsExactlyInAnyOrderElementsOf(PolicySettings.TYPES)
        assertThat(asked).hasSize(10)
        assertThat(asked.map(::typeOf)).containsExactlyElementsOf(PolicySettings.TYPES)
        assertThat(asked).allSatisfy { r ->
            val url = r.requestUrl!!
            assertThat(url.encodedPath).isEqualTo("/v1/policies")
            assertThat(url.queryParameter("pageSize")).isEqualTo("100")
            assertThat(url.queryParameter("customer")).describedAs("left to its default").isNull()
            assertThat(url.queryParameter("fields")).isEqualTo("nextPageToken,policies(name,policyQuery(orgUnit,group,query,sortOrder),setting(type,value),type)")
            assertThat(r.getHeader("Authorization")).isEqualTo("Bearer t")
        }
        assertThat(asked.first().requestUrl!!.queryParameter("filter")).isEqualTo("""setting.type.matches('^(settings/)?security\\.two_step_verification_enrollment$')""")
        val p = listing.policies.single()
        assertThat(p.settingType).isEqualTo("gmail.auto_forwarding")
        assertThat(p.orgUnitId).isEqualTo("root1")
        assertThat(p.group).describedAs("Google's empty string is no group").isNull()
        assertThat(p.sortOrder).isEqualByComparingTo(BigDecimal("201.00045"))
        assertThat(p.origin).isEqualTo("ADMIN")
        assertThat(p.value).containsEntry("enable_auto_forwarding", true).containsEntry("allowed_forwarding_destination", "ANY_ADDRESS")
        assertThat(recorded).hasSize(10).allSatisfy { assertThat(it.first to it.second).isEqualTo("cloudidentity" to "policies.list") }
    }

    @Test
    fun `waits at least 1_1 seconds between two policy requests, measured on the clock it is given`() {
        client().getPolicies(PolicySettings.TYPES, budget)
        assertThat(askedAt.zipWithNext { a, b -> Duration.between(a, b).toMillis() }).hasSize(9).allSatisfy { assertThat(it).isGreaterThanOrEqualTo(1100) }
        assertThat(sleeps).hasSize(9)
    }

    @Test
    fun `follows the page token with every other parameter unchanged, and a sixth page makes the type unread`() {
        answer("gmail.imap_access", policies(next = "p2"), policies(policy("gmail.imap_access", "root1", """{"enableImapAccess":true}""")))
        answer("gmail.pop_access", *Array(6) { policies(next = "pop$it") })
        val listing = client().getPolicies(PolicySettings.TYPES, budget)

        val imap = asked.filter { typeOf(it) == "gmail.imap_access" }
        assertThat(imap).hasSize(2)
        assertThat(imap[1].requestUrl!!.queryParameter("pageToken")).isEqualTo("p2")
        fun withoutToken(r: RecordedRequest) = r.requestUrl!!.newBuilder().removeAllQueryParameters("pageToken").build()
        assertThat(withoutToken(imap[1])).isEqualTo(withoutToken(imap[0]))
        assertThat(listing.policies.single().value).containsEntry("enable_imap_access", true)
        assertThat(asked.count { typeOf(it) == "gmail.pop_access" }).isEqualTo(5)
        assertThat(listing.readByType["gmail.pop_access"]).isEqualTo(PolicyTypeRead.UNREAD)
        assertThat(listing.reasonByType["gmail.pop_access"]).isEqualTo("TOO_MANY")
        assertThat(listing.readTypes).hasSize(9)
    }

    @Test
    fun `a 429 is retried and its type still read, and a 400 on one type blinds that type only`() {
        answer("gmail.auto_forwarding", json(429, """{"error":{"code":429,"status":"RESOURCE_EXHAUSTED"}}"""), policies())
        answer("gmail.pop_access", json(400, """{"error":{"code":400,"status":"INVALID_ARGUMENT"}}"""))
        val listing = client().getPolicies(PolicySettings.TYPES, budget)
        assertThat(listing.readByType["gmail.auto_forwarding"]).isEqualTo(PolicyTypeRead.READ)
        assertThat(listing.readByType["gmail.pop_access"]).isEqualTo(PolicyTypeRead.NOT_READABLE)
        assertThat(listing.readTypes).hasSize(9)
        val forwarding = asked.indices.filter { typeOf(asked[it]) == "gmail.auto_forwarding" }
        assertThat(forwarding).hasSize(2)
        assertThat(Duration.between(askedAt[forwarding[0]], askedAt[forwarding[1]]).toMillis()).describedAs("the retry is paced too").isGreaterThanOrEqualTo(1100)
    }

    @Test
    fun `a 403 stops every type without another request, and a disabled API is told apart`() {
        answer("security.two_step_verification_enrollment", json(403, """{"error":{"code":403,"status":"PERMISSION_DENIED","message":"The caller does not have permission"}}"""))
        val refused = client().getPolicies(PolicySettings.TYPES, budget)
        assertThat(asked).hasSize(1)
        assertThat(refused.readTypes).isEmpty()
        assertThat(refused.reasonByType.values.toSet()).containsExactly("PERMISSION_DENIED")

        asked.clear()
        answer(
            "security.two_step_verification_enrollment",
            json(403, """{"error":{"code":403,"status":"PERMISSION_DENIED","details":[{"@type":"type.googleapis.com/google.rpc.ErrorInfo","reason":"SERVICE_DISABLED"}]}}"""),
        )
        val disabled = client().getPolicies(PolicySettings.TYPES, budget)
        assertThat(asked).hasSize(1)
        assertThat(disabled.reasonByType.values.toSet()).containsExactly("SERVICE_DISABLED")
        assertThat(disabled.unreadTypes).hasSize(10)
    }

    @Test
    fun `a token missing the scope is told apart from a refusal, on every read (Batch 1 review 1c)`() {
        val insufficient = """{"error":{"code":403,"status":"PERMISSION_DENIED","message":"Request had insufficient authentication scopes.",""" +
            """"errors":[{"reason":"insufficientPermissions"}],"details":[{"@type":"type.googleapis.com/google.rpc.ErrorInfo","reason":"ACCESS_TOKEN_SCOPE_INSUFFICIENT"}]}}"""
        answer("security.two_step_verification_enrollment", json(403, insufficient))
        val policies = client().getPolicies(PolicySettings.TYPES, budget)
        assertThat(asked).describedAs("the same token answers the same for every type").hasSize(1)
        assertThat(policies.reasonByType.values.toSet()).containsExactly("SCOPE_INSUFFICIENT")
        answer("orgunits", json(403, insufficient))
        assertThat(client().getOrgUnits()).isEqualTo(OrgUnitListing.unavailable("SCOPE_INSUFFICIENT"))
        answer("roles", json(403, """{"error":{"code":403,"errors":[{"reason":"insufficientPermissions"}]}}"""))
        assertThat(client().getRoles()).isEqualTo(RoleListing.unavailable("SCOPE_INSUFFICIENT"))
    }

    @Test
    fun `a policy without a readable value makes its type unreadable, never the defaults (Batch 1 review 3)`() {
        answer("gmail.auto_forwarding", json(200, """{"policies":[{"name":"policies/x","policyQuery":{"orgUnit":"orgUnits/a","sortOrder":1},"setting":{"type":"settings/gmail.auto_forwarding"}}]}"""))
        answer("gmail.pop_access", json(200, """{"policies":[{"name":"policies/y","policyQuery":{"orgUnit":"orgUnits/a","sortOrder":1},"setting":{"type":"settings/gmail.pop_access","value":"on"}}]}"""))
        val listing = client().getPolicies(PolicySettings.TYPES, budget)
        assertThat(listing.reasonByType).containsEntry("gmail.auto_forwarding", "UNREADABLE_RESPONSE").containsEntry("gmail.pop_access", "UNREADABLE_RESPONSE")
        assertThat(listing.readTypes).doesNotContain("gmail.auto_forwarding", "gmail.pop_access").contains("gmail.imap_access")
    }

    @Test
    fun `the read stops at its time budget and every type not finished is unread`() {
        requestCostMs = 30_000
        val listing = client().getPolicies(PolicySettings.TYPES, budget)
        assertThat(listing.readTypes).hasSizeLessThan(10).isNotEmpty()
        assertThat(asked).hasSize(listing.readTypes.size)
        assertThat(listing.unreadTypes).isNotEmpty().allSatisfy { assertThat(listing.reasonByType[it]).isEqualTo("TIME_BUDGET") }
    }

    @Test
    fun `an answer Radar cannot read leaves its type unread, never empty`() {
        answer("gmail.auto_forwarding", json(200, "[]"))
        answer("gmail.imap_access", json(200, """{"policies":[{"name":"policies/x","policyQuery":{"orgUnit":"orgUnits/a"}}]}"""))
        answer("gmail.pop_access", json(500, "<html>oops</html>"), json(500, "<html>oops</html>"))
        val listing = client().getPolicies(PolicySettings.TYPES, budget)
        assertThat(listing.reasonByType["gmail.auto_forwarding"]).isEqualTo("UNREADABLE_RESPONSE")
        assertThat(listing.reasonByType["gmail.imap_access"]).isEqualTo("UNREADABLE_RESPONSE")
        assertThat(listing.reasonByType["gmail.pop_access"]).isEqualTo("TRANSIENT_ERROR")
        assertThat(listing.readTypes).describedAs("the three 2-step verification types, before").hasSize(3)
        assertThat(listing.reasonByType.filterValues { it == "TRANSIENT_ERROR" }.keys).describedAs("an outage stops the rest without a request").hasSize(5)
        assertThat(asked.count { typeOf(it) in setOf("drive_and_docs.external_sharing", "api_controls.unconfigured_third_party_apps") }).isZero()
    }

    @Test
    fun `a policy of a type not asked for is dropped`() {
        answer("gmail.auto_forwarding", policies(policy("gmail.user_email_uploads", "root1", """{"enableMailAndContactsImport":true}""")))
        val listing = client().getPolicies(listOf("gmail.auto_forwarding"), budget)
        assertThat(listing.readTypes).containsExactly("gmail.auto_forwarding")
        assertThat(listing.policies).isEmpty()
    }

    @Test
    fun `org units are read once, root included, ids normalised, never the description`() {
        answer(
            "orgunits",
            json(200, """{"organizationUnits":[{"orgUnitId":"id:root1","orgUnitPath":"/"},{"orgUnitId":"id:s1","orgUnitPath":"/Sales","parentOrgUnitId":"id:root1"}]}"""),
        )
        val listing = client().getOrgUnits()
        assertThat(listing.fetched).isTrue()
        assertThat(listing.units).containsExactly(OrgUnit("root1", "/", null), OrgUnit("s1", "/Sales", "root1"))
        val url = asked.single().requestUrl!!
        assertThat(url.encodedPath).isEqualTo("/admin/directory/v1/customer/my_customer/orgunits")
        assertThat(url.queryParameter("type")).isEqualTo("ALL_INCLUDING_PARENT")
        assertThat(url.queryParameter("fields")).isEqualTo("organizationUnits(orgUnitId,orgUnitPath,parentOrgUnitId)")
        assertThat(recorded.single().second).isEqualTo("orgunits.list")
    }

    @Test
    fun `org units refused, without a root, or unreadable are unknown`() {
        answer("orgunits", json(403, """{"error":{"code":403}}"""))
        assertThat(client().getOrgUnits()).isEqualTo(OrgUnitListing.unavailable("PERMISSION_DENIED"))
        answer("orgunits", json(200, """{"organizationUnits":[{"orgUnitId":"id:s1","orgUnitPath":"/Sales","parentOrgUnitId":"id:root1"}]}"""))
        assertThat(client().getOrgUnits()).isEqualTo(OrgUnitListing.unavailable("NO_ROOT"))
        answer("orgunits", json(200, """{"organizationUnits":[{"orgUnitPath":"/"}]}"""))
        assertThat(client().getOrgUnits().reason).isEqualTo("UNREADABLE_RESPONSE")
    }

    @Test
    fun `roles and assignments are read whole, paged, with their masks, and a refusal is unknown`() {
        answer(
            "roles",
            json(200, """{"nextPageToken":"r2","items":[{"roleId":"1","roleName":"_SEED_ADMIN_ROLE","isSystemRole":true,"isSuperAdminRole":true}]}"""),
            json(200, """{"items":[{"roleId":"2","roleName":"Billing"}]}"""),
        )
        answer(
            "roleassignments",
            json(
                200,
                """{"items":[{"roleAssignmentId":"9","roleId":"2","assignedTo":"u1","assigneeType":"USER","scopeType":"ORG_UNIT","orgUnitId":"id:s1",""" +
                    """"condition":"api.getAttribute('cloudidentity.googleapis.com/groups.labels', []).hasAny([...])","expirationDetails":{"expireTime":"2026-12-04T00:00:00Z"}},""" +
                    """{"roleAssignmentId":"10","roleId":"1","assignedTo":"u2","assigneeType":"USER","scopeType":"CUSTOMER"}]}""",
            ),
        )
        val listing = client().getRoles()
        assertThat(listing.fetched).isTrue()
        assertThat(listing.roles).containsExactly(AdminRole("1", "_SEED_ADMIN_ROLE", true, true), AdminRole("2", "Billing", null, null))
        assertThat(listing.assignments).containsExactly(
            AdminRoleAssignment("9", "2", "u1", "USER", "ORG_UNIT", "s1", true, Instant.parse("2026-12-04T00:00:00Z")),
            AdminRoleAssignment("10", "1", "u2", "USER", "CUSTOMER", null, false, null),
        )
        val roles = asked.filter { it.requestUrl!!.encodedPath.endsWith("/roles") }
        assertThat(roles).hasSize(2)
        assertThat(roles[0].requestUrl!!.encodedPath).isEqualTo("/admin/directory/v1/customer/my_customer/roles")
        assertThat(roles[0].requestUrl!!.queryParameter("fields")).isEqualTo("nextPageToken,items(roleId,roleName,isSystemRole,isSuperAdminRole)")
        assertThat(roles[0].requestUrl!!.queryParameter("maxResults")).isEqualTo("100")
        assertThat(roles[1].requestUrl!!.queryParameter("pageToken")).isEqualTo("r2")
        val assignments = asked.single { it.requestUrl!!.encodedPath.endsWith("/roleassignments") }.requestUrl!!
        assertThat(assignments.queryParameter("fields"))
            .isEqualTo("nextPageToken,items(roleAssignmentId,roleId,assignedTo,assigneeType,scopeType,orgUnitId,condition,expirationDetails)")
        assertThat(assignments.queryParameter("userKey")).isNull()

        answer("roles", json(403, """{"error":{"code":403}}"""))
        assertThat(client().getRoles()).isEqualTo(RoleListing.unavailable("PERMISSION_DENIED"))
        answer("roleassignments", json(200, """{"items":[{"roleId":"1"}]}"""))
        assertThat(client().getRoles().reason).isEqualTo("UNREADABLE_RESPONSE")
    }
}
