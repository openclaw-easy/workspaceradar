package com.licencereclaim.google

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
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

/**
 * Data minimisation (pre-launch audit 2026-10-02). Every raw body is stored in `scan_evidence`
 * and served back by the evidence endpoint, so whatever Google returns is what we keep. The
 * Directory read used `projection=full` with no field mask, which stored phone numbers, postal
 * addresses and custom schema fields the privacy policy says we never read; the Gemini log
 * stored every event's IP address.
 *
 * The server here honours `fields=` the way Google's partial-response syntax does, so these
 * tests check both halves: the mask is sent, and the masked body still carries every field the
 * parser reads (the parsed result is unchanged).
 */
class GoogleFieldMaskTest {

    private lateinit var server: MockWebServer
    private val mapper = ObjectMapper()
    private val recorded = mutableListOf<String>()

    /** Full, unmasked bodies, keyed by a path fragment; served masked by the request's `fields`. */
    private val fullBodies = linkedMapOf<String, String>()

    @BeforeEach
    fun start() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                val body = fullBodies.entries.firstOrNull { path.contains(it.key) }?.value
                    ?: return MockResponse().setResponseCode(404)
                val fields = request.requestUrl!!.queryParameter("fields")
                val served = if (fields == null) body else mapper.writeValueAsString(applyMask(mapper.readTree(body), parseMask(fields)))
                return MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(served)
            }
        }
        server.start()
    }

    @AfterEach
    fun stop() {
        server.shutdown()
    }

    private fun client() = HttpGoogleWorkspaceClient(
        restClient = RestClient.builder().build(),
        accessToken = { "test-token" },
        customerId = "C123",
        rawRecorder = RawResponseRecorder { _, _, _, body, _ -> recorded += body },
        adminBaseUrl = server.url("").toString().trimEnd('/'),
        licensingBaseUrl = server.url("").toString().trimEnd('/'),
        maxAttempts = 1,
        now = { Instant.parse("2026-09-27T12:00:00Z") },
    )

    // ---- Directory users.list ----

    private val fullUser = """{"kind":"admin#directory#user","id":"1001","etag":"\"e\"","primaryEmail":"alice@ex.test",
        "name":{"givenName":"Alice","familyName":"Example","fullName":"Alice Example"},
        "isAdmin":false,"isDelegatedAdmin":false,"agreedToTerms":true,"changePasswordAtNextLogin":false,"suspended":false,"archived":false,"orgUnitPath":"/Sales",
        "creationTime":"2024-01-01T00:00:00.000Z","lastLoginTime":"2026-09-10T09:00:00.000Z",
        "phones":[{"value":"+353 1 555 0100","type":"work"}],
        "addresses":[{"type":"home","formatted":"1 Secret Lane, Dublin"}],
        "recoveryEmail":"alice.private@elsewhere.test","recoveryPhone":"+353870000000",
        "customSchemas":{"HR":{"salaryBand":"B7"}},"thumbnailPhotoUrl":"https://photo.test/a"}"""

    @Test
    fun `the user list asks for the basic projection and only the fields the parser reads`() {
        fullBodies["/admin/directory/v1/users"] = """{"kind":"admin#directory#users","users":[$fullUser]}"""

        client().listUsers()

        val url = server.takeRequest().requestUrl!!
        assertThat(url.queryParameter("projection")).isEqualTo("basic")
        assertThat(url.queryParameter("fields"))
            .isEqualTo("nextPageToken,users(id,primaryEmail,suspended,archived,orgUnitPath,creationTime,lastLoginTime,isAdmin,isDelegatedAdmin,agreedToTerms,changePasswordAtNextLogin)")
        // Encoded, not raw: a literal `(` `,` `)` in the query is left to each proxy's mercy.
        assertThat(url.encodedQuery).contains("fields=nextPageToken%2Cusers%28id%2C")
    }

    @Test
    fun `a stored user page holds nothing beyond the listed fields, and parses exactly as before`() {
        fullBodies["/admin/directory/v1/users"] = """{"kind":"admin#directory#users","users":[$fullUser]}"""

        val users = client().listUsers()

        assertThat(users).containsExactly(
            GoogleUser(
                id = "1001", primaryEmail = "alice@ex.test", suspended = false, archived = false, orgUnitPath = "/Sales",
                creationTime = Instant.parse("2024-01-01T00:00:00Z"), lastLoginTime = Instant.parse("2026-09-10T09:00:00Z"),
                isAdmin = false, isSuperAdmin = false, agreedToTerms = true, changePasswordAtNextLogin = false,
            ),
        )
        val stored = mapper.readTree(recorded.single())
        assertThat(stored.fieldNames().asSequence().toSet()).containsExactlyInAnyOrder("users")
        assertThat(stored["users"][0].fieldNames().asSequence().toSet())
            .containsExactlyInAnyOrder(
                "id", "primaryEmail", "suspended", "archived", "orgUnitPath", "creationTime", "lastLoginTime", "isAdmin", "isDelegatedAdmin",
                "agreedToTerms", "changePasswordAtNextLogin",
            )
        assertThat(recorded.single()).doesNotContain("555", "Secret Lane", "elsewhere.test", "salaryBand", "Alice Example")
    }

    @Test
    fun `a super admin is the Directory's isAdmin flag alone, and a flag Google did not send stays unknown`() {
        fun user(id: String, flags: String) = """{"id":"$id","primaryEmail":"$id@ex.test","orgUnitPath":"/",
            "creationTime":"2024-01-01T00:00:00.000Z"$flags}"""
        fullBodies["/admin/directory/v1/users"] = """{"users":[
            ${user("super", ",\"isAdmin\":true,\"isDelegatedAdmin\":false")},
            ${user("delegated", ",\"isAdmin\":false,\"isDelegatedAdmin\":true")},
            ${user("delegatedOnly", ",\"isDelegatedAdmin\":true")},
            ${user("garbled", ",\"isAdmin\":\"true\"")},
            ${user("silent", "")}
        ]}"""
        val users = client().listUsers().associateBy { it.id }
        assertThat(users.getValue("super").isSuperAdmin).isTrue()
        assertThat(users.getValue("delegated").isSuperAdmin).describedAs("a delegated admin is an admin, not a super admin").isFalse()
        assertThat(users.getValue("delegated").isAdmin).isTrue()
        assertThat(users.getValue("delegatedOnly").isSuperAdmin).describedAs("no answer about the flag").isNull()
        assertThat(users.getValue("delegatedOnly").isAdmin).isTrue()
        assertThat(users.getValue("garbled").isSuperAdmin).isNull()
        assertThat(users.getValue("silent").isSuperAdmin).isNull()
    }

    @Test
    fun `the two sign-in booleans are read as Google sent them, and one it did not send stays unknown`() {
        fun user(id: String, flags: String) = """{"id":"$id","primaryEmail":"$id@ex.test","orgUnitPath":"/",
            "creationTime":"2024-01-01T00:00:00.000Z"$flags}"""
        fullBodies["/admin/directory/v1/users"] = """{"users":[
            ${user("unclaimed", ",\"agreedToTerms\":false,\"changePasswordAtNextLogin\":true")},
            ${user("claimed", ",\"agreedToTerms\":true,\"changePasswordAtNextLogin\":false")},
            ${user("garbled", ",\"agreedToTerms\":\"false\"")},
            ${user("silent", "")}
        ]}"""
        val users = client().listUsers().associateBy { it.id }
        assertThat(users.getValue("unclaimed").agreedToTerms).isFalse()
        assertThat(users.getValue("unclaimed").changePasswordAtNextLogin).isTrue()
        assertThat(users.getValue("claimed").agreedToTerms).isTrue()
        assertThat(users.getValue("garbled").agreedToTerms).isNull()
        assertThat(users.getValue("silent").agreedToTerms).isNull()
        assertThat(users.getValue("silent").changePasswordAtNextLogin).isNull()
    }

    /** Live scan, 2026-10-13: the usage report left out the role count, hiding the super admin. */
    @Test
    fun `a user is an admin if Google says either kind of admin, and not one only if it says no to both`() {
        fun user(id: String, flags: String) = """{"id":"$id","primaryEmail":"$id@ex.test","orgUnitPath":"/",
            "creationTime":"2024-01-01T00:00:00.000Z"$flags}"""
        fullBodies["/admin/directory/v1/users"] = """{"users":[
            ${user("super", ",\"isAdmin\":true,\"isDelegatedAdmin\":false")},
            ${user("delegated", ",\"isAdmin\":false,\"isDelegatedAdmin\":true")},
            ${user("neither", ",\"isAdmin\":false,\"isDelegatedAdmin\":false")},
            ${user("half", ",\"isAdmin\":false")},
            ${user("silent", "")}]}"""

        val admin = client().listUsers().associate { it.id to it.isAdmin }

        assertThat(admin).isEqualTo(mapOf("super" to true, "delegated" to true, "neither" to false, "half" to null, "silent" to null))
    }

    // ---- Gemini activities.list ----

    private val fullActivity = """{"kind":"admin#reports#activities","items":[
        {"kind":"admin#reports#activity","id":{"time":"2026-09-10T09:00:00.000Z","uniqueQualifier":"-1","applicationName":"gemini_in_workspace_apps","customerId":"C123"},
         "actor":{"email":"a@ex.test","profileId":"1"},"ipAddress":"203.0.113.7",
         "events":[{"type":"ai_usage_event","name":"feature_utilization","parameters":[{"name":"app_name","value":"docs"}]},
                   {"type":"ai_usage_event","name":"feature_utilization"}]}]}"""

    @Test
    fun `the Gemini log asks only for each event's time and name, never its IP address`() {
        fullBodies["/applications/gemini_in_workspace_apps"] = fullActivity

        val result = client().getGeminiActivity(
            Instant.parse("2026-06-25T00:00:00Z"), Instant.parse("2026-09-23T00:00:00Z"), listOf("a@ex.test"),
        )

        assertThat(server.takeRequest().requestUrl!!.queryParameter("fields"))
            .isEqualTo("nextPageToken,items(id/time,events/name)")
        assertThat(result.byUserEmail["a@ex.test"])
            .describedAs("the masked body still counts both events and keeps the time")
            .isEqualTo(GeminiUserActivity(2, Instant.parse("2026-09-10T09:00:00Z")))
        assertThat(recorded.single()).doesNotContain("203.0.113.7", "ipAddress", "app_name", "actor")
    }

    // ---- Licensing listForProduct ----

    @Test
    fun `the licence listing keeps the four fields the parser reads, and parses exactly as before`() {
        fullBodies["/apps/licensing/v1/product/Google-Apps/users"] =
            """{"kind":"licensing#licenseAssignmentList","etag":"\"e\"","items":[{"kind":"licensing#licenseAssignment",
              "etags":"\"x\"","selfLink":"https://licensing.test/self","userId":"a@ex.test","productId":"Google-Apps",
              "productName":"Google Workspace","skuId":"1010020027","skuName":"Google Workspace Business Starter"}]}"""

        val assignments = client().listLicenceAssignments()

        assertThat(server.takeRequest().requestUrl!!.queryParameter("fields"))
            .isEqualTo("nextPageToken,items(userId,productId,skuId,skuName)")
        assertThat(assignments).containsExactly(
            LicenceAssignment("a@ex.test", "Google-Apps", "1010020027", "Google Workspace Business Starter"),
        )
        assertThat(recorded.single()).doesNotContain("selfLink", "productName")
    }

    @Test
    fun `the AI add-on listing uses the same licence field mask`() {
        fullBodies["/apps/licensing/v1/product/"] = """{"items":[]}"""

        client().listAiAddOnAssignments()

        assertThat(server.takeRequest().requestUrl!!.queryParameter("fields"))
            .isEqualTo("nextPageToken,items(userId,productId,skuId,skuName)")
    }

    // ---- a minimal model of Google's partial-response `fields` syntax ----
    // `a,b(c,d),e/f`: a selection is a map of field name to its sub-selection (null = whole).

    private fun parseMask(expr: String): Map<String, Any?> {
        var i = 0
        fun parseList(): MutableMap<String, Any?> {
            val result: MutableMap<String, Any?> = linkedMapOf()
            while (i < expr.length && expr[i] != ')') {
                val path = mutableListOf<String>()
                val name = StringBuilder()
                while (i < expr.length && expr[i] !in ",()") {
                    if (expr[i] == '/') { path += name.toString(); name.clear() } else name.append(expr[i])
                    i++
                }
                path += name.toString()
                var leaf: Any? = null
                if (i < expr.length && expr[i] == '(') { i++; leaf = parseList(); i++ }
                var target = result
                for ((index, segment) in path.withIndex()) {
                    if (index == path.lastIndex) {
                        target[segment] = leaf
                    } else {
                        @Suppress("UNCHECKED_CAST")
                        target = target.getOrPut(segment) { linkedMapOf<String, Any?>() } as MutableMap<String, Any?>
                    }
                }
                if (i < expr.length && expr[i] == ',') i++
            }
            return result
        }
        return parseList()
    }

    private fun applyMask(node: JsonNode, mask: Map<String, Any?>): JsonNode = when (node) {
        is ArrayNode -> mapper.createArrayNode().also { out -> node.forEach { out.add(applyMask(it, mask)) } }
        is ObjectNode -> mapper.createObjectNode().also { out ->
            for ((name, sub) in mask) {
                val child = node[name] ?: continue
                @Suppress("UNCHECKED_CAST")
                out.set<JsonNode>(name, if (sub == null) child else applyMask(child, sub as Map<String, Any?>))
            }
        }
        else -> node
    }
}
