package e2e

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.security.MessageDigest
import java.util.Base64

/**
 * Stands in for Google on localhost, and only for Google: the real `HttpGoogleWorkspaceClient`, `HttpGoogleWorkspaceWriter` and
 * `GoogleOAuthService` build their real URLs, and [GoogleHostRouter] brings those requests here. Every route, parameter and body
 * is checked against what the app is documented to send, and the answers carry Google's documented shapes (`fields` applied).
 *
 * **Anything it does not recognise is refused:** a 400 in Google's error shape, a line on stderr, and `unrecognised` in
 * `GET /__stub/log`. Optional reads degrade quietly in the product (unknown stays unknown), so a wrong URL there would
 * otherwise look like a scan with less data: check that list. Suspending has no route on purpose: it is off.
 *
 * **Scopes are Google's to give** (settings audit spec §6.2): the stub keeps what this client was granted, a consent at
 * `/__e2e/consent` adds to it ([issueCode], `include_granted_scopes`), each access token carries the grant as it stood when the
 * token was issued, and the three security reads answer 403 `ACCESS_TOKEN_SCOPE_INSUFFICIENT` to a token without their scope.
 */
class GoogleStub(private val port: Int, private val clock: Clock, private val clientId: String, private val clientSecret: String) {
    private val json = ObjectMapper()
    private val log = CopyOnWriteArrayList<Map<String, Any?>>()
    private val sequence = AtomicLong()
    /** Each access token issued, with the scopes it carries. */
    private val issuedTokens = ConcurrentHashMap<String, Set<String>>()
    /** What this client holds for the fixture's admin; /__e2e/login stands for a consent to the connect set. */
    @Volatile private var grantedScopes: Set<String> = com.licencereclaim.auth.OAuthScopes.SENSITIVE.toSet()
    /** Codes the consent stand-in handed out and the token endpoint has not spent: code to (scopes, S256 challenge, redirect URI). */
    private val codes = ConcurrentHashMap<String, Triple<Set<String>, String, String>>()
    @Volatile private var state = StubDomain.State()
    private lateinit var server: HttpServer

    fun start() {
        server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0)
        server.executor = Executors.newFixedThreadPool(8) { r -> Thread(r, "google-stub").apply { isDaemon = true } }
        server.createContext("/") { exchange -> exchange.use(::handle) }
        server.start()
    }

    fun stop() = server.stop(0)

    /** What [FixtureDnsResolver] answers: part of the fixture's state, so a scenario moves it and `reset` restores it. */
    fun dnsFixture(): DnsFixture = state.dns

    private fun today(): LocalDate = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC)

    // ---- the plumbing ----------------------------------------------------------------------------------------------

    private class Refused(val status: Int, val body: Map<String, Any?>, val unrecognised: Boolean = false) : RuntimeException()

    private data class Reply(val status: Int, val body: JsonNode?, val headers: Map<String, String> = emptyMap())

    private class Req(val method: String, val googleHost: String?, val rawPath: String, val rawQuery: String?, val query: Map<String, String>, val auth: String?, val contentType: String?, val body: String)

    private fun handle(exchange: HttpExchange) {
        val rawPath = exchange.requestURI.rawPath
        if (rawPath.startsWith("/__stub/")) return control(exchange, rawPath)
        val req = Req(
            exchange.requestMethod, exchange.requestHeaders.getFirst(GoogleHostRouter.HOST_HEADER), rawPath, exchange.requestURI.rawQuery,
            parseForm(exchange.requestURI.rawQuery), exchange.requestHeaders.getFirst("Authorization"), exchange.requestHeaders.getFirst("Content-Type"),
            exchange.requestBody.readBytes().toString(Charsets.UTF_8),
        )
        var unrecognised = false
        val reply = try {
            route(req)
        } catch (e: Refused) {
            unrecognised = e.unrecognised
            Reply(e.status, json.valueToTree(e.body))
        } catch (e: Exception) {
            // A bug in the stub must not look like a Google answer the app can read.
            unrecognised = true
            System.err.println("[e2e-stub] FAILED ${req.method} $rawPath: $e")
            Reply(500, json.valueToTree(errorBody(500, "E2E stub failed: $e", "internalError")))
        }
        val isWrite = req.method != "GET" && req.googleHost != OAUTH
        log += linkedMapOf(
            "seq" to sequence.incrementAndGet(), "at" to Instant.now().toString(), "method" to req.method, "host" to req.googleHost,
            "path" to rawPath, "query" to req.rawQuery, "status" to reply.status, "unrecognised" to unrecognised,
            "body" to req.body.takeIf { isWrite && it.isNotEmpty() },
        )
        if (unrecognised) System.err.println("[e2e-stub] UNRECOGNISED ${req.method} ${req.googleHost} $rawPath?${req.rawQuery} -> ${reply.status}")
        val bytes = reply.body?.let { json.writeValueAsBytes(it) }
        exchange.responseHeaders.set("Content-Type", "application/json; charset=UTF-8")
        reply.headers.forEach { (k, v) -> exchange.responseHeaders.set(k, v) }
        exchange.sendResponseHeaders(reply.status, bytes?.size?.toLong()?.takeIf { it > 0 } ?: -1)
        bytes?.let { b -> exchange.responseBody.use { it.write(b) } }
    }

    private fun parseForm(raw: String?): Map<String, String> =
        raw.orEmpty().split('&').filter { it.isNotEmpty() }.associate {
            URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to URLDecoder.decode(it.substringAfter('=', ""), Charsets.UTF_8)
        }

    private fun errorBody(code: Int, message: String, reason: String): Map<String, Any?> = mapOf(
        "error" to mapOf("code" to code, "message" to message, "errors" to listOf(mapOf("message" to message, "domain" to "global", "reason" to reason))),
    )

    private fun unrecognised(req: Req, why: String): Nothing =
        throw Refused(400, errorBody(400, "E2E stub does not recognise ${req.method} ${req.rawPath}?${req.rawQuery}: $why", "E2E_STUB_UNRECOGNISED"), unrecognised = true)

    private fun requireQuery(req: Req, allowed: Set<String>, vararg required: String) {
        val unknown = req.query.keys - allowed
        if (unknown.isNotEmpty()) unrecognised(req, "unknown parameter(s) $unknown")
        val missing = required.toSet() - req.query.keys
        if (missing.isNotEmpty()) unrecognised(req, "missing parameter(s) $missing")
    }

    private fun requireHost(req: Req, host: String) {
        if (req.googleHost != host) unrecognised(req, "this path lives on $host, and the code asked ${req.googleHost}")
    }

    private fun requireBearer(req: Req): Set<String> {
        val token = req.auth?.removePrefix("Bearer ")
        return token?.let { issuedTokens[it] }
            ?: throw Refused(401, mapOf("error" to mapOf("code" to 401, "message" to "Request had invalid authentication credentials.", "status" to "UNAUTHENTICATED")))
    }

    /** A token minted without [scope]: Google's 403 for it (live wording), which the app reads as "the token lacks it", not a refusal. */
    private fun requireScope(req: Req, scope: String) {
        if (scope in requireBearer(req)) return
        throw Refused(403, mapOf("error" to mapOf(
            "code" to 403, "message" to "Request had insufficient authentication scopes.", "status" to "PERMISSION_DENIED",
            "errors" to listOf(mapOf("message" to "Insufficient Permission", "domain" to "global", "reason" to "insufficientPermissions")),
            "details" to listOf(mapOf("@type" to "type.googleapis.com/google.rpc.ErrorInfo", "reason" to "ACCESS_TOKEN_SCOPE_INSUFFICIENT", "domain" to "googleapis.com")),
        )))
    }

    /**
     * The consent stand-in's half of a grant: Google records the consent ([scopes] join what this client already holds) and
     * hands back a one-time code bound to the PKCE challenge and the redirect URI, as `GET /o/oauth2/v2/auth` does.
     */
    fun issueCode(scopes: Set<String>, codeChallenge: String, redirectUri: String): String {
        grantedScopes = grantedScopes + scopes
        val code = "stub-code-${UUID.randomUUID()}"
        codes[code] = Triple(grantedScopes, codeChallenge, redirectUri)
        return code
    }

    /** What this client holds now, for the consent stand-in (it shows only what is new, as Google's screen does). */
    fun granted(): Set<String> = grantedScopes

    private fun decode(segment: String) = URLDecoder.decode(segment.replace("+", "%2B"), Charsets.UTF_8)

    private fun masked(req: Req, body: Map<String, Any?>): Reply {
        val tree: JsonNode = json.valueToTree(body)
        val fields = req.query["fields"] ?: return Reply(200, tree)
        val mask = try {
            FieldMask.parse(fields)
        } catch (e: IllegalArgumentException) {
            unrecognised(req, e.message ?: "bad field mask")
        }
        return Reply(200, mask.apply(tree, json))
    }

    /** The page of [rows] a `maxResults` and `pageToken` ask for. The token is an offset, opaque to the app. */
    private fun <T> page(req: Req, rows: List<T>, limit: IntRange): Pair<List<T>, String?> {
        val size = req.query["maxResults"]?.toIntOrNull() ?: limit.last
        if (size !in limit) throw Refused(400, errorBody(400, "Invalid value '$size' for maxResults", "invalid"))
        val offset = req.query["pageToken"]?.let { it.toIntOrNull() ?: unrecognised(req, "a page token this stub never issued") } ?: 0
        val next = (offset + size).takeIf { it < rows.size }?.toString()
        return rows.drop(offset).take(size) to next
    }

    // ---- the routes ------------------------------------------------------------------------------------------------

    private fun route(req: Req): Reply {
        val parts = req.rawPath.trim('/').split('/')
        return when {
            req.method == "POST" && req.rawPath == "/token" -> { requireHost(req, OAUTH); token(req) }
            req.method == "POST" && req.rawPath == "/revoke" -> { requireHost(req, OAUTH); revoke(req) }
            req.rawPath.startsWith("/admin/directory/v1/users") -> { requireHost(req, ADMIN); directory(req, parts) }
            req.rawPath == "/admin/directory/v1/groups" || req.rawPath.startsWith("/admin/directory/v1/groups/") -> { requireHost(req, ADMIN); groupsDirectory(req, parts) }
            req.rawPath.startsWith("/groups/v1/groups/") -> { requireHost(req, WWW); groupSettings(req, parts) }
            req.rawPath.startsWith("/admin/datatransfer/v1/") -> { requireHost(req, ADMIN); dataTransfer(req, parts) }
            req.rawPath.startsWith("/admin/directory/v1/customer/") -> { requireHost(req, ADMIN); customerDirectory(req, parts) }
            req.rawPath == "/v1/policies" -> { requireHost(req, CLOUD_IDENTITY); policies(req) }
            // Alert center spec §8: the list, and nothing else. Any other Alert Center path (one alert, delete, undelete, the
            // batch verbs, feedback, settings) falls to "no such route" below and is unrecognised: Radar never calls one.
            req.rawPath == "/v1beta1/alerts" -> { requireHost(req, ALERT_CENTER); alertList(req) }
            req.rawPath.startsWith("/admin/reports/v1/usage/") -> { requireHost(req, ADMIN); usage(req, parts) }
            req.rawPath.startsWith("/admin/reports/v1/activity/") -> { requireHost(req, ADMIN); activity(req, parts) }
            req.rawPath.startsWith("/apps/licensing/v1/product/") -> { requireHost(req, LICENSING); licensing(req, parts) }
            else -> unrecognised(req, "no such route")
        }
    }

    private fun token(req: Req): Reply {
        if (req.contentType?.startsWith("application/x-www-form-urlencoded") != true) unrecognised(req, "the token endpoint takes a form")
        val form = parseForm(req.body)
        if (form["client_id"] != clientId || form["client_secret"] != clientSecret) throw Refused(401, mapOf("error" to "invalid_client"))
        return when (form["grant_type"]) {
            "refresh_token" -> {
                if (form["refresh_token"] != StubDomain.REFRESH_TOKEN) throw Refused(400, mapOf("error" to "invalid_grant", "error_description" to "Token has been expired or revoked."))
                val scopes = grantedScopes
                val token = "stub-access-${UUID.randomUUID()}"
                issuedTokens[token] = scopes
                Reply(200, json.valueToTree(mapOf("access_token" to token, "expires_in" to 3599, "scope" to scopes.joinToString(" "), "token_type" to "Bearer")))
            }
            // The consent stand-in's code (an incremental grant): single use, bound to the PKCE verifier and the redirect URI.
            "authorization_code" -> {
                val (scopes, challenge, redirect) = form["code"]?.let { codes.remove(it) }
                    ?: throw Refused(400, mapOf("error" to "invalid_grant", "error_description" to "Malformed auth code."))
                if (form["redirect_uri"] != redirect) throw Refused(400, mapOf("error" to "redirect_uri_mismatch"))
                val verifier = form["code_verifier"] ?: throw Refused(400, mapOf("error" to "invalid_grant", "error_description" to "Missing code verifier."))
                val s256 = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
                if (s256 != challenge) throw Refused(400, mapOf("error" to "invalid_grant", "error_description" to "Invalid code verifier."))
                val token = "stub-access-${UUID.randomUUID()}"
                issuedTokens[token] = scopes
                Reply(200, json.valueToTree(mapOf(
                    "access_token" to token, "expires_in" to 3599, "refresh_token" to StubDomain.REFRESH_TOKEN, "scope" to scopes.joinToString(" "),
                    "token_type" to "Bearer", "id_token" to idToken(),
                )))
            }
            else -> unrecognised(req, "the token endpoint takes a refresh or the consent stand-in's code")
        }
    }

    /** An ID token as the app reads it: only the payload's `email` and `hd` (it is not verified, the token came from Google directly). */
    private fun idToken(): String {
        fun part(value: Any) = Base64.getUrlEncoder().withoutPadding().encodeToString(json.writeValueAsBytes(value))
        val payload = mapOf("iss" to "https://accounts.google.com", "aud" to clientId, "email" to StubDomain.ADMIN_EMAIL, "email_verified" to true, "hd" to StubDomain.DOMAIN)
        return "${part(mapOf("alg" to "RS256", "typ" to "JWT"))}.${part(payload)}.stub-signature"
    }

    private fun revoke(req: Req): Reply {
        if (parseForm(req.body)["token"].isNullOrBlank()) unrecognised(req, "a revoke names a token")
        // Google revokes per user and client: the next sign-in at /__e2e/login is a consent to the connect set again.
        grantedScopes = com.licencereclaim.auth.OAuthScopes.SENSITIVE.toSet()
        return Reply(200, json.createObjectNode())
    }

    // Directory: users.list and users.get.
    private fun directory(req: Req, parts: List<String>): Reply {
        if (req.method != "GET") unrecognised(req, "suspending is off in this harness, and the Directory has no other write")
        requireBearer(req)
        val today = today()
        return when (parts.size) {
            4 -> {
                requireQuery(req, setOf("customer", "maxResults", "projection", "fields", "pageToken"), "customer")
                if (req.query["customer"] != StubDomain.CUSTOMER_ID) throw Refused(404, errorBody(404, "Resource Not Found: customer", "notFound"))
                if (req.query["projection"] !in setOf(null, "basic")) unrecognised(req, "the app asks for projection=basic")
                val (rows, next) = page(req, state.users, 1..500)
                masked(req, mapOf("kind" to "admin#directory#users", "etag" to "\"stub\"", "users" to rows.map { directoryUser(it, today) }).withNext(next))
            }
            5 -> {
                requireQuery(req, setOf("projection", "fields"))
                // Spec 2026-11-20 §2.1: a users.get that names a recovery field asks for presence and nothing beyond
                // id,recoveryEmail,recoveryPhone; any other mask (the writer's pre-check) must not name one.
                val fields = req.query["fields"]
                val recovery = fields != null && "recovery" in fields
                if (recovery && !fields!!.split(',').map { it.trim() }.all { it in RECOVERY_MASK }) {
                    unrecognised(req, "a users.get for recovery details asks for ${RECOVERY_MASK.joinToString(",")} and nothing beyond")
                }
                if (recovery && req.query["projection"] != null) unrecognised(req, "the recovery read sends no projection")
                if (recovery && state.recoveryRefused) throw Refused(403, errorBody(403, "Not Authorized to access this resource/api", "forbidden"))
                val user = state.user(decode(parts[4])) ?: throw Refused(404, errorBody(404, "Resource Not Found: userKey", "notFound"))
                if (recovery && !user.superAdmin) unrecognised(req, "recovery details are read for super admins only")
                masked(req, directoryUser(user, today))
            }
            else -> unrecognised(req, "no such Directory route")
        }
    }

    private fun Map<String, Any?>.withNext(next: String?): Map<String, Any?> = if (next == null) this else this + ("nextPageToken" to next)

    private fun directoryUser(u: StubUser, today: LocalDate): Map<String, Any?> = buildMap {
        put("kind", "admin#directory#user")
        put("id", u.id)
        put("etag", "\"stub-${u.id}\"")
        put("primaryEmail", u.email)
        put("name", mapOf("givenName" to u.local, "familyName" to "E2E", "fullName" to "${u.local} E2E"))
        put("isAdmin", u.superAdmin)
        put("isDelegatedAdmin", false)
        put("lastLoginTime", if (u.neverSignedIn) StubDomain.NEVER else StubDomain.at(today, u.lastLoginDaysAgo).toString())
        put("creationTime", StubDomain.createdAt(today, u).toString())
        put("agreedToTerms", !u.neverSignedIn)
        put("suspended", u.suspended)
        if (u.suspended) put("suspensionReason", "ADMIN")
        put("archived", u.archived)
        put("changePasswordAtNextLogin", u.neverSignedIn && u.firstPasswordNeverSet)
        put("ipWhitelisted", false)
        put("emails", listOf(mapOf("address" to u.email, "primary" to true)))
        put("customerId", StubDomain.CUSTOMER_ID)
        put("orgUnitPath", u.orgUnitPath)
        put("isMailboxSetup", true)
        put("isEnrolledIn2Sv", u.twoSv)
        put("isEnforcedIn2Sv", false)
        put("includeInGlobalAddressList", true)
        // Google returns these on the user resource when set, and leaves the key out when not; every mask the app sends but the
        // recovery one drops them, and `/__e2e/status`'s `recoveryValueStored` says whether either value was ever kept.
        u.recoveryEmail?.let { put("recoveryEmail", it) }
        u.recoveryPhone?.let { put("recoveryPhone", it) }
    }

    // ---- the groups audit (groups audit spec 2026-11-21 §7) ----

    /** `groups.list` and `members.list`, read only: any other verb, a filter, a domain or a user key is unrecognised. */
    private fun groupsDirectory(req: Req, parts: List<String>): Reply {
        if (req.method != "GET") unrecognised(req, "the app reads groups and their members, it never writes them")
        requireScope(req, com.licencereclaim.auth.OAuthScopes.GROUPS_DIRECTORY_READ)
        if (state.groupsRefused) refusedRead()
        val groups = state.allGroups()
        return when {
            parts.size == 4 -> {
                requireQuery(req, setOf("customer", "maxResults", "fields", "pageToken"), "customer")
                if (req.query["customer"] != "my_customer") unrecognised(req, "the app lists the whole customer's groups (customer=my_customer)")
                val rows = groups.map { g ->
                    mapOf("kind" to "admin#directory#group", "id" to g.id, "email" to g.email, "name" to g.name,
                        "directMembersCount" to g.members.size.toString(), "description" to "Typed by an admin", "adminCreated" to true,
                        "aliases" to listOf("alias-${g.email}"))
                }
                val (page, next) = page(req, rows, 1..200)
                masked(req, mapOf("kind" to "admin#directory#groups", "etag" to "\"stub\"", "groups" to page).withNext(next))
            }
            parts.size == 6 && parts[5] == "members" -> {
                requireQuery(req, setOf("maxResults", "fields", "pageToken"))
                val g = groups.firstOrNull { it.id == decode(parts[4]) } ?: throw Refused(404, errorBody(404, "Resource Not Found: groupKey", "notFound"))
                val rows = g.members.map { m ->
                    buildMap {
                        put("kind", "admin#directory#member"); put("etag", "\"stub-${m.id}\""); put("id", m.id); put("role", m.role)
                        put("type", m.type); put("status", "ACTIVE"); put("delivery_settings", "ALL_MAIL")
                        m.email?.let { put("email", it) }
                    }
                }
                val (page, next) = page(req, rows, 1..200)
                masked(req, mapOf("kind" to "admin#directory#members", "etag" to "\"stub\"", "members" to page).withNext(next))
            }
            else -> unrecognised(req, "no such groups route")
        }
    }

    /** The Groups Settings API's `groups.get`, JSON only (`alt=json`), read only. */
    private fun groupSettings(req: Req, parts: List<String>): Reply {
        if (req.method != "GET") unrecognised(req, "the app reads group settings, it never updates or patches them")
        if (parts.size != 4) unrecognised(req, "no such Groups Settings route")
        requireScope(req, com.licencereclaim.auth.OAuthScopes.GROUPS_SETTINGS)
        requireQuery(req, setOf("alt", "fields"), "alt")
        if (req.query["alt"] != "json") unrecognised(req, "the app asks for JSON (alt=json); the API's default is Atom")
        if (state.groupsSettingsDisabled) throw Refused(403, mapOf("error" to mapOf(
            "code" to 403, "message" to "Groups Settings API has not been used in project 1 before or it is disabled.", "status" to "PERMISSION_DENIED",
            "errors" to listOf(mapOf("message" to "disabled", "domain" to "usageLimits", "reason" to "accessNotConfigured")),
        )))
        val email = decode(parts[3])
        val g = state.allGroups().firstOrNull { it.email == email } ?: throw Refused(404, errorBody(404, "Not Found", "notFound"))
        val settings = g.settings ?: throw Refused(404, errorBody(404, "Not Found", "notFound"))
        return masked(req, settings + mapOf("email" to g.email, "name" to g.name))
    }

    // ---- Data Transfer (data transfer spec 2026-11-21 §9) ----

    /** One transfer Google holds: its resource as `transfers.get` answers it, and how many times its status was read. */
    private class StubTransfer(val id: String, val oldOwner: String, val newOwner: String, val apps: List<String>, val requestTime: Instant, var reads: Int = 0, var status: String = "new")

    private val transfers = java.util.concurrent.CopyOnWriteArrayList<StubTransfer>()

    /** Google's documented ids (developers.google.com, transfer parameters, read 2026-11-21) and the parameters each takes. */
    private val transferApps = mapOf(
        "55656082996" to ("Drive and Docs" to mapOf("PRIVACY_LEVEL" to setOf("PRIVATE", "SHARED"))),
        "435070579839" to ("Calendar" to mapOf("RELEASE_RESOURCES" to setOf("TRUE"))),
    )

    private fun transferResource(t: StubTransfer): Map<String, Any?> = mapOf(
        "kind" to "admin#datatransfer#DataTransfer", "etag" to "\"stub-${t.id}\"", "id" to t.id,
        "oldOwnerUserId" to t.oldOwner, "newOwnerUserId" to t.newOwner, "requestTime" to t.requestTime.toString(), "overallTransferStatusCode" to t.status,
        "applicationDataTransfers" to t.apps.map { a ->
            mapOf("applicationId" to a, "applicationTransferStatus" to t.status,
                "applicationTransferParams" to transferApps.getValue(a).second.map { (k, v) -> mapOf("key" to k, "value" to v.sorted()) })
        },
    )

    /**
     * `applications.list`, `transfers.list` by the leaver, `transfers.insert` and `transfers.get`, under the Data Transfer scope.
     * The insert checks Google's own rules for a new owner (data transfer spec §2): the leaver exists, the recipient exists and is
     * neither suspended nor archived, and every application and parameter is one Google documents. A transfer is `new`, then
     * `inProgress` on its first read, then `completed` (or `failed` under `scenario/transfer-fails`) on the second.
     */
    private fun dataTransfer(req: Req, parts: List<String>): Reply {
        requireScope(req, com.licencereclaim.auth.OAuthScopes.DATA_TRANSFER)
        val rest = parts.drop(3)
        return when {
            req.method == "GET" && rest == listOf("applications") -> {
                requireQuery(req, setOf("maxResults", "pageToken", "customerId"))
                Reply(200, json.valueToTree(mapOf("kind" to "admin#datatransfer#applicationsList", "applications" to transferApps.map { (id, v) ->
                    mapOf("kind" to "admin#datatransfer#ApplicationResource", "id" to id, "name" to v.first,
                        "transferParams" to v.second.map { (k, vals) -> mapOf("key" to k, "value" to vals.sorted()) })
                })))
            }
            req.method == "GET" && rest == listOf("transfers") -> {
                requireQuery(req, setOf("oldOwnerUserId", "newOwnerUserId", "maxResults", "pageToken", "status", "customerId"), "oldOwnerUserId")
                val rows = transfers.filter { it.oldOwner == req.query["oldOwnerUserId"] }
                val (pageRows, next) = page(req, rows, 1..100)
                Reply(200, json.valueToTree(mapOf("kind" to "admin#datatransfer#dataTransfersList", "dataTransfers" to pageRows.map(::transferResource)).withNext(next)))
            }
            req.method == "POST" && rest == listOf("transfers") -> insertTransfer(req)
            req.method == "GET" && rest.size == 2 && rest[0] == "transfers" -> {
                requireQuery(req, emptySet())
                val t = transfers.firstOrNull { it.id == decode(rest[1]) } ?: throw Refused(404, errorBody(404, "Resource Not Found: dataTransferId", "notFound"))
                t.reads++
                t.status = when {
                    t.reads == 1 -> "inProgress"
                    state.transferFails -> "failed"
                    else -> "completed"
                }
                Reply(200, json.valueToTree(transferResource(t)))
            }
            else -> unrecognised(req, "no such Data Transfer route")
        }
    }

    private fun insertTransfer(req: Req): Reply {
        if (req.contentType?.startsWith("application/json") != true) unrecognised(req, "transfers.insert takes a JSON body")
        requireQuery(req, emptySet())
        val body = json.readTree(req.body)
        val allowed = setOf("oldOwnerUserId", "newOwnerUserId", "applicationDataTransfers")
        val extra = body.fieldNames().asSequence().toSet() - allowed
        if (extra.isNotEmpty()) unrecognised(req, "a DataTransfer the app sends names only $allowed, not $extra")
        val old = body.get("oldOwnerUserId")?.asText() ?: unrecognised(req, "no oldOwnerUserId")
        val new = body.get("newOwnerUserId")?.asText() ?: unrecognised(req, "no newOwnerUserId")
        val apps = body.get("applicationDataTransfers")?.takeIf { it.isArray && it.size() > 0 } ?: unrecognised(req, "no applicationDataTransfers")
        val ids = apps.map { a ->
            val id = a.get("applicationId")?.asText() ?: unrecognised(req, "an application without its id")
            val (_, params) = transferApps[id] ?: unrecognised(req, "application $id is not one Google documents")
            a.get("applicationTransferParams")?.forEach { p ->
                val key = p.get("key")?.asText() ?: unrecognised(req, "a parameter without its key")
                val values = p.get("value")?.map { it.asText() }?.toSet() ?: unrecognised(req, "a parameter without its values")
                val known = params[key] ?: unrecognised(req, "$key is not a parameter of application $id")
                if (!known.containsAll(values)) unrecognised(req, "$key takes ${known.sorted()}, not ${values.sorted()}")
            }
            id
        }
        val source = state.user(old) ?: throw Refused(400, errorBody(400, "Invalid oldOwnerUserId", "invalid"))
        val target = state.user(new) ?: throw Refused(400, errorBody(400, "Invalid newOwnerUserId", "invalid"))
        if (target.suspended || target.archived) throw Refused(400, errorBody(400, "The new owner must be an active user", "invalid"))
        if (source.id == target.id) throw Refused(400, errorBody(400, "Old and new owners must differ", "invalid"))
        if (state.transferRefused) throw Refused(400, errorBody(400, "Destination user does not have enough storage", "invalid"))
        val t = StubTransfer("stub-transfer-${transfers.size + 1}", source.id, target.id, ids, clock.instant().truncatedTo(ChronoUnit.SECONDS))
        transfers += t
        // `scenario/transfer-lost-answer`: Google took the request and the answer never arrived intact (a 503 after the work).
        if (state.transferLostAnswer) throw Refused(503, errorBody(503, "Backend Error", "backendError"))
        return Reply(200, json.valueToTree(transferResource(t)))
    }

    // ---- the security reads (settings audit spec §1.2, §2, §6.2) ----

    /** Directory under a customer: `orgunits.list`, `roles.list` and `roleAssignments.list`, read-only. */
    private fun customerDirectory(req: Req, parts: List<String>): Reply {
        // Mobile devices spec §2 (ruling 1017): the list, read-only; any single device's path, an action or a delete is refused.
        if (parts.size >= 6 && parts[5] == "devices") {
            if (req.method != "GET") unrecognised(req, "the app never approves, blocks, wipes or deletes a device")
            if (parts.size != 7 || parts[6] != "mobile") unrecognised(req, "the app reads the mobile device list only, never one device or an action")
            if (parts[4] != "my_customer") unrecognised(req, "the app reads devices as my_customer")
            return mobileDevices(req)
        }
        if (req.method != "GET") unrecognised(req, "the app reads org units and admin roles, it never writes them")
        if (parts.size != 6) unrecognised(req, "no such Directory route")
        if (parts[4] != "my_customer" && parts[4] != StubDomain.CUSTOMER_ID) throw Refused(404, errorBody(404, "Resource Not Found: customer", "notFound"))
        return when (parts[5]) {
            "orgunits" -> orgUnits(req)
            "roles" -> roles(req)
            "roleassignments" -> roleAssignments(req)
            else -> unrecognised(req, "the app reads no ${parts[5]} under a customer")
        }
    }

    private fun refusedRead(): Nothing = throw Refused(403, errorBody(403, "Not Authorized to access this resource/api", "forbidden"))

    /**
     * Mobile devices spec §2, §8: `mobiledevices.list` with the device scope, `projection=FULL`, at most 100 a page and exactly the
     * spec's mask, which the stub applies as Google does unless `devices-ignore-mask` says otherwise.
     */
    private fun mobileDevices(req: Req): Reply {
        requireScope(req, com.licencereclaim.auth.OAuthScopes.DEVICES_READ)
        requireQuery(req, setOf("projection", "maxResults", "fields", "pageToken"), "projection", "maxResults", "fields")
        if (req.query["projection"] != "FULL") unrecognised(req, "the app asks for projection=FULL with a mask (ruling 1002)")
        if (req.query["fields"] != DEVICE_FIELDS) unrecognised(req, "the device read asks for exactly the spec's mask (§2), not ${req.query["fields"]}")
        if (state.devicesRefused) refusedRead()
        val all = if (state.devicesEmpty) emptyList() else state.devices + if (state.devicesFlood) state.devicesFloodList else emptyList()
        val (rows, next) = page(req, all, 1..100)
        val body = mapOf("kind" to "admin#directory#mobiledevices", "etag" to "\"stub\"").let { if (rows.isEmpty()) it else it + ("mobiledevices" to rows.map(::deviceItem)) }.withNext(next)
        return if (state.devicesIgnoreMask) Reply(200, json.valueToTree(body)) else masked(req, body)
    }

    /** Google's shape (MobileDevice), with every identifier Radar must never ask for, keep or record. */
    private fun deviceItem(d: StubDevice): Map<String, Any?> = buildMap {
        put("kind", "admin#directory#mobiledevice"); put("etag", "\"stub-${d.id}\"")
        put("resourceId", "${StubDomain.DEVICE_CANARY_RESOURCE}${d.id}")
        put("deviceId", "${StubDomain.DEVICE_CANARY_DEVICE_ID}-${d.id}")
        put("name", d.emails.map { it.substringBefore('@') })
        put("email", d.emails)
        put("model", d.model); put("os", d.os); put("type", d.type); put("status", d.status)
        d.lastSync?.let { put("firstSync", it.minus(400, ChronoUnit.DAYS).toString()); put("lastSync", it.toString()) }
        put("userAgent", "Google Apps Device Policy 4.14")
        put("hardwareId", StubDomain.DEVICE_CANARY_IMEI); put("imei", StubDomain.DEVICE_CANARY_IMEI); put("meid", StubDomain.DEVICE_CANARY_IMEI)
        put("serialNumber", StubDomain.DEVICE_CANARY_SERIAL); put("wifiMacAddress", "aa:bb:cc:dd:ee:${d.id.takeLast(2)}")
        put("networkOperator", StubDomain.DEVICE_CANARY_CARRIER); put("otherAccountsInfo", listOf(StubDomain.DEVICE_CANARY_ACCOUNT))
        d.compromised?.let { put("deviceCompromisedStatus", it) }
        d.encryption?.let { put("encryptionStatus", it) }
        put("applications", listOf(mapOf("packageName" to "com.canary.app", "displayName" to "Canary App", "versionName" to "1", "versionCode" to 1, "permission" to listOf("CAMERA"))))
    }

    private fun orgUnits(req: Req): Reply {
        requireScope(req, com.licencereclaim.auth.OAuthScopes.ORG_UNITS_READ)
        requireQuery(req, setOf("type", "fields", "orgUnitPath"), "type")
        if (req.query["type"] != "ALL_INCLUDING_PARENT") unrecognised(req, "the app asks for every unit including the root (type=ALL_INCLUDING_PARENT)")
        if (req.query["orgUnitPath"] != null) unrecognised(req, "the app reads the whole tree, from the root")
        if (state.orgUnitsRefused) refusedRead()
        val units = StubDomain.ORG_UNITS.map { u ->
            buildMap {
                put("kind", "admin#directory#orgUnit"); put("etag", "\"stub-${u.id}\"")
                put("name", u.path.substringAfterLast('/').ifEmpty { StubDomain.DOMAIN })
                // Free text an administrator typed: the mask must drop it.
                put("description", "Typed by an admin: ${u.path}")
                put("orgUnitPath", u.path); put("orgUnitId", "id:${u.id}"); put("blockInheritance", false)
                u.parentId?.let { p -> put("parentOrgUnitId", "id:$p"); put("parentOrgUnitPath", StubDomain.ORG_UNITS.first { it.id == p }.path) }
            }
        }
        return masked(req, mapOf("kind" to "admin#directory#orgUnits", "etag" to "\"stub\"", "organizationUnits" to units))
    }

    private fun roles(req: Req): Reply {
        requireScope(req, com.licencereclaim.auth.OAuthScopes.ROLES_READ)
        requireQuery(req, setOf("maxResults", "fields", "pageToken"))
        if (state.rolesRefused) refusedRead()
        val rows = StubDomain.ROLES.map { r ->
            mapOf(
                "kind" to "admin#directory#role", "etag" to "\"stub-${r.id}\"", "roleId" to r.id, "roleName" to r.name,
                // Never requested: the mask must drop both.
                "roleDescription" to "Described by Google or an admin", "rolePrivileges" to listOf(mapOf("privilegeName" to "SUPER_ADMIN", "serviceId" to "00haapch16h1ysv")),
                "isSystemRole" to r.system, "isSuperAdminRole" to r.superAdmin,
            )
        }
        val (page, next) = page(req, rows, 1..100)
        return masked(req, mapOf("kind" to "admin#directory#roles", "etag" to "\"stub\"", "items" to page).withNext(next))
    }

    private fun roleAssignments(req: Req): Reply {
        requireScope(req, com.licencereclaim.auth.OAuthScopes.ROLES_READ)
        requireQuery(req, setOf("maxResults", "fields", "pageToken"))
        if (state.rolesRefused) refusedRead()
        val now = clock.instant()
        val rows = StubDomain.ROLE_ASSIGNMENTS.map { a ->
            buildMap {
                put("kind", "admin#directory#roleAssignment"); put("etag", "\"stub-${a.id}\"")
                put("roleAssignmentId", a.id); put("roleId", a.roleId); put("assignedTo", a.assignedTo); put("assigneeType", a.assigneeType)
                put("scopeType", if (a.unitId != null) "ORG_UNIT" else "CUSTOMER")
                a.unitId?.let { put("orgUnitId", it) }
                a.expiresDaysFromNow?.let { put("expirationDetails", mapOf("expireTime" to now.plus(it, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS).toString())) }
            }
        }
        val (page, next) = page(req, rows, 1..100)
        return masked(req, mapOf("kind" to "admin#directory#roleAssignments", "etag" to "\"stub\"", "items" to page).withNext(next))
    }

    /**
     * `policies.list`, as documented and seen live: one type per request through the anchored filter (anything else is
     * unrecognised), `pageSize` at most 100, a `pageToken` only with the same other parameters, `setting.type` with its
     * `settings/` prefix. The second request of a fixture state is a 429 with `Retry-After`, to prove the app waits and retries.
     */
    private fun policies(req: Req): Reply {
        if (req.method != "GET") unrecognised(req, "the app lists policies, it never changes one")
        requireScope(req, com.licencereclaim.auth.OAuthScopes.POLICIES_READ)
        requireQuery(req, setOf("pageSize", "filter", "fields", "pageToken"), "filter")
        val size = req.query["pageSize"]?.toIntOrNull() ?: 50
        if (size !in 1..100) throw Refused(400, errorBody(400, "Invalid value for page_size: must be between 1 and 100", "invalid"))
        val filter = req.query.getValue("filter")
        val type = StubDomain.POLICY_TYPES.firstOrNull { filter == "setting.type.matches('^(settings/)?${it.replace(".", "\\\\.")}$')" }
            ?: unrecognised(req, "a filter that is not one of the ten anchored per-type filters: $filter")
        if (state.policyRequests.incrementAndGet() == 2) {
            return Reply(429, json.valueToTree(errorBody(429, "Quota exceeded for quota metric 'Queries' and limit 'Queries per minute per user'", "rateLimitExceeded")), mapOf("Retry-After" to "1"))
        }
        if (state.policiesDisabled) {
            throw Refused(403, mapOf("error" to mapOf(
                "code" to 403, "status" to "PERMISSION_DENIED",
                "message" to "Cloud Identity API has not been used in project 914438602226 before or it is disabled.",
                "errors" to listOf(mapOf("message" to "Cloud Identity API has not been used in project 914438602226 before or it is disabled.", "domain" to "usageLimits", "reason" to "accessNotConfigured")),
                "details" to listOf(mapOf("@type" to "type.googleapis.com/google.rpc.ErrorInfo", "reason" to "SERVICE_DISABLED", "domain" to "googleapis.com")),
            )))
        }
        if (state.policiesRefused) throw Refused(403, mapOf("error" to mapOf("code" to 403, "message" to "The caller does not have permission", "status" to "PERMISSION_DENIED")))
        if (state.policyType400 && type == StubDomain.TYPE_400) throw Refused(400, mapOf("error" to mapOf("code" to 400, "message" to "Request contains an invalid argument.", "status" to "INVALID_ARGUMENT")))
        // The token is the offset and the other parameters it was issued for: Google refuses a token sent with changed ones.
        val others = "${req.query["pageSize"]}|$filter|${req.query["fields"]}"
        val offset = req.query["pageToken"]?.let { t ->
            val (o, sig) = t.split(':', limit = 2).takeIf { it.size == 2 } ?: unrecognised(req, "a page token this stub never issued")
            if (sig != others.hashCode().toString()) unrecognised(req, "a pageToken sent with other parameters than the request it came from")
            o.toIntOrNull() ?: unrecognised(req, "a page token this stub never issued")
        } ?: 0
        val all = StubDomain.policies(state.securityDay).filter { it.type == type }
        val step = if (type in StubDomain.PAGED_POLICY_TYPES) 1 else size
        val rows = all.drop(offset).take(step).map { p ->
            mapOf(
                "name" to "policies/${p.id}", "customer" to "customers/${StubDomain.CUSTOMER_ID}",
                "policyQuery" to buildMap {
                    put("query", p.policyQuery)
                    // Google sets `orgUnit` only for a policy on one unit (ruling 537).
                    p.unitId?.let { put("orgUnit", "orgUnits/$it") }
                    put("group", "")
                    put("sortOrder", p.sortOrder)
                },
                "setting" to mapOf("type" to "settings/${p.type}", "value" to p.value),
                "type" to "ADMIN",
            )
        }
        val next = (offset + step).takeIf { it < all.size }?.let { "$it:${others.hashCode()}" }
        val body: Map<String, Any?> = if (rows.isEmpty()) emptyMap() else mapOf("policies" to rows)
        return masked(req, body.withNext(next))
    }

    // Reports: userUsageReport.get (for `all` and for one user) and customerUsageReports.get.
    private fun usage(req: Req, parts: List<String>): Reply {
        if (req.method != "GET") unrecognised(req, "a report is read-only")
        requireBearer(req)
        return when {
            parts.size == 8 && parts[4] == "users" && parts[6] == "dates" -> userUsage(req, decode(parts[5]), parts[7])
            parts.size == 6 && parts[4] == "dates" -> customerUsage(req, parts[5])
            else -> unrecognised(req, "no such report route")
        }
    }

    private fun reportDate(req: Req, raw: String): LocalDate =
        try {
            LocalDate.parse(raw)
        } catch (e: DateTimeParseException) {
            unrecognised(req, "a report date is yyyy-mm-dd")
        }.also { if (it.isAfter(today())) throw Refused(400, errorBody(400, "Start date can not be later than ${today()}", "invalid")) }

    private fun notLanded(): Reply = Reply(200, json.valueToTree(mapOf(
        "kind" to "admin#reports#usageReports", "etag" to "\"stub\"",
        "warnings" to listOf(mapOf("code" to "DATA_NOT_AVAILABLE", "message" to "Data for dates later than ${today().minusDays(StubDomain.LANDED_LAG_DAYS)} is not yet available. Please check back later")),
    )))

    /** A date Google holds only partly, with no row: the shape `HttpGoogleWorkspaceClient` reads as no data for the date. */
    private fun partlyLanded(): Reply = Reply(200, json.valueToTree(mapOf(
        "kind" to "admin#reports#usageReports", "etag" to "\"stub\"",
        "warnings" to listOf(mapOf("code" to "PARTIAL_DATA_AVAILABLE", "message" to "Data for some applications is not available for this date.")),
    )))

    private fun userUsage(req: Req, userKey: String, rawDate: String): Reply {
        requireQuery(req, setOf("parameters", "maxResults", "pageToken"), "parameters")
        val date = reportDate(req, rawDate)
        val names = req.query.getValue("parameters").split(',')
        val unknown = names - USER_PARAMETERS
        if (unknown.isNotEmpty()) throw Refused(400, errorBody(400, "Invalid value '$unknown'. Values must be among the report's parameters.", "E2E_STUB_UNRECOGNISED"), unrecognised = true)
        if (state.rejectStrengthKeys && names.any { it in STRENGTH_KEYS }) {
            throw Refused(400, errorBody(400, "Invalid value '${names.filter { it in STRENGTH_KEYS }}'. Values must be among the report's parameters.", "invalid"))
        }
        if (state.rejectMailAppKeys && names.any { it in MAIL_APP_KEYS }) {
            throw Refused(400, errorBody(400, "Invalid value '${names.filter { it in MAIL_APP_KEYS }}'. Values must be among the report's parameters.", "invalid"))
        }
        val subjects = if (userKey == "all") {
            state.users
        } else {
            listOf(state.user(userKey) ?: throw Refused(404, errorBody(404, "Resource Not Found: userKey", "notFound")))
        }
        if (date.isAfter(today().minusDays(StubDomain.LANDED_LAG_DAYS))) return notLanded()
        // `scenario/hygiene-empty`: Google has the date only partly, and no row, for the hygiene parameters (HygieneStage: NO_REPORT_DATA).
        if (state.hygieneEmpty && names.any { it in HYGIENE_KEYS }) return partlyLanded()
        val (rows, next) = page(req, subjects, 1..1000)
        return Reply(200, json.valueToTree(mapOf(
            "kind" to "admin#reports#usageReports", "etag" to "\"stub\"",
            "usageReports" to rows.map { userRow(it, date, names) },
        ).withNext(next)))
    }

    private fun userRow(u: StubUser, date: LocalDate, names: List<String>): Map<String, Any?> = mapOf(
        "kind" to "admin#reports#usageReport", "date" to date.toString(), "etag" to "\"stub-${u.id}-$date\"",
        "entity" to mapOf("type" to "USER", "customerId" to StubDomain.CUSTOMER_ID, "userEmail" to u.email, "profileId" to u.id),
        "parameters" to names.mapNotNull { parameter(u, date, it) },
    )

    /** One parameter as Google types it, or null when the report has no such value that day: its timestamps reach back about 30 days. */
    private fun parameter(u: StubUser, date: LocalDate, name: String): Map<String, Any?>? {
        val today = today()
        val lastUse = u.lastUseDaysAgo?.let { today.minusDays(it) }
        val usedThatDay = lastUse != null && !lastUse.isBefore(date)
        fun int(n: Long) = mapOf("name" to name, "intValue" to n.toString())
        fun bool(b: Boolean) = mapOf("name" to name, "boolValue" to b)
        fun string(s: String) = mapOf("name" to name, "stringValue" to s)
        fun recentUse(respondAs: String, writeOnly: Boolean): Map<String, Any?>? {
            if (lastUse == null || (writeOnly && !u.writes)) return null
            val seen = minOf(lastUse, date)
            if (ChronoUnit.DAYS.between(seen, date) > StubDomain.REPORT_REACH_DAYS) return null
            return mapOf("name" to respondAs, "datetimeValue" to seen.atTime(15, 0).toInstant(ZoneOffset.UTC).toString())
        }
        return when (name) {
            "accounts:last_login_time" -> if (u.neverSignedIn) mapOf("name" to name, "datetimeValue" to StubDomain.NEVER) else {
                val login = LocalDate.ofInstant(StubDomain.at(today, u.lastLoginDaysAgo), ZoneOffset.UTC)
                mapOf("name" to name, "datetimeValue" to minOf(login, date).atTime(9, 30).toInstant(ZoneOffset.UTC).toString())
            }
            // Live scan, 2026-10-10: asked for the documented name, Google answered under this one.
            "gmail:timestamp_last_interaction" -> if (u.imapOnly) null else recentUse("gmail:last_interaction_time", writeOnly = false)
            "gmail:timestamp_last_imap" -> when {
                u.imapOnly -> recentUse("gmail:last_imap_time", writeOnly = false)
                // Google's "never", on one account, so the sentinel's path is exercised.
                u.local == "carol" -> mapOf("name" to "gmail:last_imap_time", "datetimeValue" to StubDomain.NEVER)
                else -> null
            }
            "gmail:timestamp_last_pop", "gmail:timestamp_last_webmail" -> null
            "drive:timestamp_last_active_usage" -> recentUse("drive:last_active_usage_time", writeOnly = true)
            "gmail:num_emails_sent" -> int(if (usedThatDay && u.writes) 4 else 0)
            // Mail arrives whether or not anyone is there: the trap of a leaver's newsletters.
            "gmail:num_emails_received" -> int(if (u.archived) 0 else 7)
            "drive:num_items_created" -> int(if (usedThatDay && u.writes) 2 else 0)
            "chat:num_28day_conversations_read", "chat:num_28day_messages_and_reactions_sent" -> int(if (usedThatDay && u.writes) 9 else 0)
            "accounts:is_2sv_enrolled" -> bool(u.twoSv)
            "accounts:is_2sv_enforced" -> bool(false)
            "accounts:num_roles_assigned" -> int(u.adminRoles.toLong())
            "accounts:num_authorized_apps" -> int(u.authorizedApps.toLong())
            "accounts:password_strength" -> string("STRONG")
            "accounts:password_length_compliance" -> string("COMPLIANT")
            "accounts:is_less_secure_apps_access_allowed" -> bool(false)
            "accounts:used_quota_in_mb" -> int(u.usedMb)
            "accounts:is_2sv_protected" -> bool(u.twoSv)
            "accounts:num_passkeys_enrolled" -> int(u.passkeys.toLong())
            "accounts:num_security_keys" -> int(u.securityKeys.toLong())
            else -> error("no answer for $name")
        }
    }

    private fun customerUsage(req: Req, rawDate: String): Reply {
        requireQuery(req, setOf("parameters"), "parameters")
        val date = reportDate(req, rawDate)
        val names = req.query.getValue("parameters").split(',')
        val unknown = names - CUSTOMER_PARAMETERS
        if (unknown.isNotEmpty()) throw Refused(400, errorBody(400, "Invalid value '$unknown'", "E2E_STUB_UNRECOGNISED"), unrecognised = true)
        // Spec 2026-11-20 §6, §7: the edition check's storage, the bands and the app list are three requests, never one.
        val groups = listOf(STORAGE_PARAMETERS, BAND_PARAMETERS, setOf(AUTHORIZED_APPS)).filter { g -> names.any { it in g } }
        if (groups.size != 1) unrecognised(req, "the storage figures, the storage bands and the app list are separate requests")
        if (state.bandsRefused && names.any { it in BAND_PARAMETERS }) {
            throw Refused(400, errorBody(400, "Invalid value '${names.filter { it in BAND_PARAMETERS }}'. Values must be among the report's parameters.", "invalid"))
        }
        if (date.isAfter(today().minusDays(StubDomain.LANDED_LAG_DAYS))) return notLanded()
        val bands = state.users.groupingBy { u -> (u.usedMb * 100 / StubDomain.STANDARD_POOL_MB).let { if (it >= 80) 2 else if (it >= 50) 1 else 0 } }.eachCount()
        val values = mapOf(
            "accounts:used_quota_in_mb" to state.users.sumOf { it.usedMb },
            "accounts:total_quota_in_mb" to state.totalQuotaMb(),
            "accounts:num_users_used_quota_lt_50percent" to (bands[0] ?: 0).toLong(),
            "accounts:num_users_used_quota_ge_50_lt_80percent" to (bands[1] ?: 0).toLong(),
            "accounts:num_users_used_quota_ge_80percent" to (bands[2] ?: 0).toLong(),
        )
        return Reply(200, json.valueToTree(mapOf(
            "kind" to "admin#reports#usageReports", "etag" to "\"stub\"",
            "usageReports" to listOf(mapOf(
                "kind" to "admin#reports#usageReport", "date" to date.toString(), "etag" to "\"stub-$date\"",
                "entity" to mapOf("type" to "CUSTOMER", "customerId" to StubDomain.CUSTOMER_ID),
                "parameters" to names.map {
                    if (it == AUTHORIZED_APPS) mapOf("name" to it, "msgValue" to authorizedApps()) else mapOf("name" to it, "intValue" to values.getValue(it).toString())
                },
            )),
        )))
    }

    /**
     * Spec 2026-11-20 §7: no live payload has been seen, so the stub sends the shape the parser is written for, both forms of a
     * count (a number and a numeric string) and both name keys, with Google's `client_id`, which the raw evidence keeps and the
     * app's own tables never do. `scenario/apps-odd-shape`: entries none of which can be counted (UNREADABLE, never "no apps").
     */
    private fun authorizedApps(): List<Map<String, Any?>> =
        if (state.appsOddShape) {
            listOf(mapOf("client_name" to "Odd App", "num_users" to "several"), mapOf("client_id" to "000-odd.apps.googleusercontent.com", "num_users" to -1))
        } else {
            listOf(
                mapOf("client_id" to "111-zoom.apps.googleusercontent.com", "client_name" to "Zoom for Google Workspace", "num_users" to "3"),
                mapOf("client_id" to "222-slack.apps.googleusercontent.com", "client_name" to "Slack", "num_users" to 2),
                mapOf("client_id" to "333-calendly.apps.googleusercontent.com", "app_name" to "Calendly", "num_users" to 1),
            )
        }

    // Reports: activities.list, for the logs the app reads.
    private fun activity(req: Req, parts: List<String>): Reply {
        if (req.method != "GET") unrecognised(req, "a log is read-only")
        requireBearer(req)
        if (parts.size != 8 || parts[4] != "users" || parts[6] != "applications") unrecognised(req, "no such activity route")
        requireQuery(req, setOf("startTime", "endTime", "eventName", "maxResults", "fields", "pageToken"), "startTime")
        val start = instant(req, "startTime")!!
        val end = instant(req, "endTime")
        if (end != null && end.isAfter(clock.instant().plus(1, ChronoUnit.MINUTES))) throw Refused(400, errorBody(400, "End time can not be greater than current time", "invalid"))
        val userKey = decode(parts[5])
        if (parts[7] == "admin") return adminLog(req, userKey, start)
        if (parts[7] == "drive") return driveLog(req, userKey, start)
        if (parts[7] == "token") return tokenLog(req, userKey, start)
        val today = today()
        val events: List<Pair<StubUser, Map<String, Any?>>> = when (parts[7]) {
            "gemini_in_workspace_apps" -> {
                if (userKey == "all") unrecognised(req, "the Gemini log is read one holder at a time (audit B9), never the whole domain")
                val holder = state.user(userKey) ?: throw Refused(404, errorBody(404, "Resource Not Found: userKey", "notFound"))
                if (holder.local == GEMINI_ACTIVE) {
                    listOf(2L, 5L).map { holder to activityItem(holder, today, it, "gemini_in_workspace_apps", "feature_utilization", emptyList()) }
                } else {
                    emptyList()
                }
            }
            "login" -> {
                // Spec 2026-11-20 §1.1, §4.1: the ten warnings and each admin's login_success, beside the forwarding read.
                val name = req.query["eventName"] ?: unrecognised(req, "the login log is read one event name at a time")
                if (name in StubDomain.LOGIN_WARNING_NAMES) return loginWarnings(req, userKey, start, name)
                if (name == "login_success") return signIns(req, userKey, start)
                if (name != "email_forwarding_out_of_domain") {
                    unrecognised(req, "the login events the app reads are the ten account warnings, login_success and email_forwarding_out_of_domain")
                }
                if (userKey != "all") unrecognised(req, "the login log is read for the domain")
                if (state.forwardingRefused) throw Refused(403, errorBody(403, "Not Authorized to access this resource/api", "forbidden"))
                state.users.filter { it.local == FORWARDER }.map { u ->
                    u to activityItem(u, today, 12, "login", "email_forwarding_out_of_domain", listOf(mapOf("name" to "email_forwarding_destination_address", "value" to StubDomain.FORWARDS_TO)))
                }
            }
            "vault" -> {
                if (userKey != "all") unrecognised(req, "the Vault log is read for the domain")
                emptyList()
            }
            else -> unrecognised(req, "the app reads no log named ${parts[7]}")
        }
        val inWindow = events.map { it.second }.filter { item ->
            val at = Instant.parse(((item["id"] as Map<*, *>)["time"]) as String)
            !at.isBefore(start) && (end == null || !at.isAfter(end))
        }
        val (rows, next) = page(req, inWindow, 1..1000)
        return masked(req, mapOf("kind" to "admin#reports#activities", "etag" to "\"stub\"").let { if (rows.isEmpty()) it else it + ("items" to rows) }.withNext(next))
    }

    /**
     * Admin-log poll spec (2026-11-21) §2.2: the daily read asks from its base scan's start minus an hour, which a fresh scan
     * keeps within 15 days of now (a scan stays fresh for 14). Anything older than that, or in the future, is neither read.
     */
    private fun isDailyCheckWindow(start: Instant): Boolean {
        val now = clock.instant()
        return !start.isAfter(now) && start.isAfter(now.minus(15, ChronoUnit.DAYS))
    }

    /** Spec 2026-11-19 (admin log) §5: one name per request, its group's window, the field mask applied, paged, newest first as live. */
    private fun adminLog(req: Req, userKey: String, start: Instant): Reply {
        if (userKey != "all") unrecognised(req, "the admin log is read for the domain")
        val name = req.query["eventName"] ?: unrecognised(req, "the admin log is read one event name at a time, never whole")
        // Live 2026-11-19: a comma list is Google's own 400, not something the stub fails to understand.
        if (',' in name) throw Refused(400, errorBody(400, "Invalid request: filter.event_type doesn't follow \\w+ pattern", "invalid"))
        if (name !in ADMIN_EVENT_NAMES) unrecognised(req, "the app reads no admin event named $name")
        if (req.query["endTime"] != null) unrecognised(req, "the admin log read sends no endTime")
        val window = if (name in ADMIN_SETTINGS_NAMES) 35L else 180L
        val expected = clock.instant().minus(window, ChronoUnit.DAYS)
        if (!isDailyCheckWindow(start) && (start.isBefore(expected.minus(1, ChronoUnit.DAYS)) || start.isAfter(expected.plus(1, ChronoUnit.DAYS)))) {
            unrecognised(req, "startTime $start is not $name's $window-day window, nor a daily check's")
        }
        if (state.adminLogRefused) throw Refused(403, errorBody(403, "Not Authorized to access this resource/api", "forbidden"))
        if (name == state.adminLogUnknown) throw Refused(400, errorBody(400, "Invalid request: filter.event_type doesn't follow \\w+ pattern", "invalid"))
        val now = clock.instant()
        val events = if (state.adminLogFlood && name == "CHANGE_APPLICATION_SETTING") {
            (0 until 5500).map { i -> StubAdminEvent("flood-$i", name, StubDomain.ADMIN_EMAIL, null, now.minus(2, ChronoUnit.DAYS).minusSeconds(i.toLong()), listOf("APPLICATION_NAME" to "Gmail", "SETTING_NAME" to "Rule $i")) }
        } else {
            state.adminEvents.filter { it.name == name }
        }
        val items = events.filter { !it.at.isBefore(start) && !it.at.isAfter(now) }.sortedByDescending { it.at }.map(::adminItem)
        val (rows, next) = page(req, items, 1..1000)
        return masked(req, mapOf("kind" to "admin#reports#activities", "etag" to "\"stub\"").let { if (rows.isEmpty()) it else it + ("items" to rows) }.withNext(next))
    }

    /**
     * Drive sharing spec (2026-11-21) §9: the `drive` log. The domain-wide read asks one of the eight names per request, never a
     * list and never none; the coverage probe asks one seat's own events (`users/{email}`, no `eventName`, at most 100). Both send
     * the spec's mask exactly, no `endTime`, and a `startTime` 30 days back (a minute's slack, a day the other way); anything else is
     * unrecognised. Every event carries the canary title and a canary id, and shared drive items the canary drive name.
     */
    private fun driveLog(req: Req, userKey: String, start: Instant): Reply {
        if (req.query["endTime"] != null) unrecognised(req, "the Drive read sends no endTime")
        if (req.query["fields"] != DRIVE_FIELDS) unrecognised(req, "the Drive read asks for exactly the spec's mask (§2.2), not ${req.query["fields"]}")
        val now = clock.instant()
        val real = Instant.now()
        val oldest = minOf(now, real).minus(30, ChronoUnit.DAYS).minus(1, ChronoUnit.MINUTES)
        val newest = maxOf(now, real).minus(29, ChronoUnit.DAYS)
        if (start.isBefore(oldest) || start.isAfter(newest)) unrecognised(req, "startTime $start is not the Drive read's 30-day window")
        val name = req.query["eventName"]
        val probe = userKey != "all"
        if (probe) {
            if (name != null) unrecognised(req, "the coverage probe asks for a seat's own events, with no eventName")
            val seat = state.user(userKey) ?: unrecognised(req, "the coverage probe asks for a seat of the domain, not $userKey")
            val size = req.query["maxResults"]?.toIntOrNull() ?: unrecognised(req, "the coverage probe names its maxResults")
            if (size > 100) unrecognised(req, "the coverage probe asks for at most 100 events")
            if (req.query["pageToken"] != null) unrecognised(req, "the coverage probe reads one page")
            if (state.driveRefused) throw Refused(403, errorBody(403, "Not Authorized to access this resource/api", "forbidden"))
            // Google's per-user log is the user's own actions.
            val own = if (state.driveSilent) emptyList() else state.driveEvents.filter { it.actor.equals(seat.email, ignoreCase = true) }
            return driveItems(req, own, start, now)
        }
        if (name == null) unrecognised(req, "the Drive log is read one event name at a time, never whole")
        if (',' in name) throw Refused(400, errorBody(400, "Invalid request: filter.event_type doesn't follow \\w+ pattern", "invalid"))
        if (name !in StubDomain.DRIVE_EVENT_NAMES) unrecognised(req, "the app reads no Drive event named $name")
        if (state.driveRefused) throw Refused(403, errorBody(403, "Not Authorized to access this resource/api", "forbidden"))
        if (state.driveUnknown && name == StubDomain.DRIVE_UNKNOWN_NAME) throw Refused(400, errorBody(400, "Invalid request: unknown event name", "invalid"))
        val events = when {
            state.driveSilent -> emptyList()
            state.driveFlood && name == StubDomain.DRIVE_FLOOD_NAME -> state.driveEvents.filter { it.name == name } + state.driveFloodEvents
            else -> state.driveEvents.filter { it.name == name }
        }
        return driveItems(req, events, start, now)
    }

    /**
     * Token log spec (2026-11-21) §7: the `token` log. The app asks one of the three names per request, domain-wide, never a list
     * and never none, with the spec's mask exactly, no `endTime`, and a `startTime` 30 days back; anything else is unrecognised.
     * Every event carries Google's `scope`, `scope_data`, `requester_email` (a request), `ipAddress` and `actor.profileId`.
     */
    private fun tokenLog(req: Req, userKey: String, start: Instant): Reply {
        if (userKey != "all") unrecognised(req, "the token log is read for the domain")
        if (req.query["endTime"] != null) unrecognised(req, "the token read sends no endTime")
        if (req.query["fields"] != TOKEN_FIELDS) unrecognised(req, "the token read asks for exactly the spec's mask (§2), not ${req.query["fields"]}")
        val now = clock.instant()
        val real = Instant.now()
        val oldest = minOf(now, real).minus(30, ChronoUnit.DAYS).minus(1, ChronoUnit.MINUTES)
        val newest = maxOf(now, real).minus(29, ChronoUnit.DAYS)
        if (start.isBefore(oldest) || start.isAfter(newest)) unrecognised(req, "startTime $start is not the token read's 30-day window")
        val name = req.query["eventName"] ?: unrecognised(req, "the token log is read one event name at a time, never whole")
        if (',' in name) throw Refused(400, errorBody(400, "Invalid request: filter.event_type doesn't follow \\w+ pattern", "invalid"))
        if (name !in StubDomain.TOKEN_EVENT_NAMES) unrecognised(req, "the app reads no token event named $name")
        if (state.tokenRefused) throw Refused(403, errorBody(403, "Not Authorized to access this resource/api", "forbidden"))
        if (state.tokenUnknown && name == StubDomain.TOKEN_UNKNOWN_NAME) throw Refused(400, errorBody(400, "Invalid request: unknown event name", "invalid"))
        val events = state.tokenEvents.filter { it.name == name } + if (state.tokenFlood && name == StubDomain.TOKEN_FLOOD_NAME) state.tokenFloodEvents else emptyList()
        val inWindow = events.filter { !it.at.isBefore(start) && !it.at.isAfter(now) }.sortedByDescending { it.at }
        val (rows, next) = page(req, inWindow, 1..1000)
        return masked(req, mapOf("kind" to "admin#reports#activities", "etag" to "\"stub\"").let { if (rows.isEmpty()) it else it + ("items" to rows.map(::tokenItem)) }.withNext(next))
    }

    /** Google's shape (Token Audit activity events), with what the mask must drop and the parameters Radar never keeps. */
    private fun tokenItem(e: StubTokenEvent): Map<String, Any?> = mapOf(
        "kind" to "admin#reports#activity", "etag" to "\"stub\"",
        "id" to mapOf("time" to GOOGLE_TIME.format(e.at), "uniqueQualifier" to e.qualifier, "applicationName" to "token", "customerId" to StubDomain.CUSTOMER_ID),
        "actor" to mapOf("callerType" to "USER", "email" to e.actor, "profileId" to "stub-profile"),
        "ipAddress" to "203.0.113.8",
        "events" to listOf(mapOf(
            "type" to "auth",
            "name" to e.name,
            "parameters" to buildList {
                e.app?.let { add(mapOf("name" to "app_name", "value" to it)) }
                e.client?.let { add(mapOf("name" to "client_id", "value" to it)) }
                add(mapOf("name" to "client_type", "value" to "WEB"))
                add(mapOf("name" to "scope", "multiValue" to listOf(StubDomain.TOKEN_CANARY_SCOPE, "https://www.googleapis.com/auth/calendar")))
                add(mapOf("name" to "scope_data", "multiMessageValue" to listOf(mapOf("parameter" to listOf(mapOf("name" to "scope_name", "value" to StubDomain.TOKEN_CANARY_SCOPE))))))
                if (e.name == "request") {
                    add(mapOf("name" to "app_request_info", "value" to "APP_REQUEST_TYPE_INDIVIDUAL"))
                    e.requester?.let { add(mapOf("name" to "requester_email", "value" to it)) }
                }
            },
        )),
    )

    /**
     * Alert center spec (2026-11-21) §2, §8: `alerts.list`, a GET with exactly the spec's page size, filter, order and mask, no
     * `customerId`, a `createTime >=` 30 days back, and only with `apps.alerts` on the token (Google's 403 otherwise). The answer
     * carries what the mask must drop (each alert's `data`, assignee, investigation link and etags) with the canaries in them.
     */
    private fun alertList(req: Req): Reply {
        if (req.method != "GET") unrecognised(req, "Radar only lists alerts; nothing else is ever sent to the Alert Center")
        requireQuery(req, setOf("pageSize", "filter", "orderBy", "fields", "pageToken"), "pageSize", "filter", "orderBy", "fields")
        requireScope(req, ALERTS_SCOPE)
        if (req.query["fields"] != ALERT_FIELDS) unrecognised(req, "the alert read asks for exactly the spec's mask (§2), not ${req.query["fields"]}")
        if (req.query["orderBy"] != "createTime desc") unrecognised(req, "the alert read is newest first")
        val filter = req.query["filter"]!!
        val start = Regex("^createTime >= \"([^\"]+)\"$").find(filter)?.groupValues?.get(1)?.let { runCatching { Instant.parse(it) }.getOrNull() }
            ?: unrecognised(req, "the alert read filters by createTime only, not $filter")
        val now = clock.instant()
        val real = Instant.now()
        val oldest = minOf(now, real).minus(30, ChronoUnit.DAYS).minus(1, ChronoUnit.MINUTES)
        val newest = maxOf(now, real).minus(29, ChronoUnit.DAYS)
        if (start.isBefore(oldest) || start.isAfter(newest)) unrecognised(req, "createTime $start is not the alert read's 30-day window")
        if (state.alertsScopeDenied) throw Refused(403, mapOf("error" to mapOf("code" to 403, "message" to "Request had insufficient authentication scopes.", "status" to "PERMISSION_DENIED",
            "errors" to listOf(mapOf("message" to "Insufficient Permission", "domain" to "global", "reason" to "insufficientPermissions")))))
        if (state.alertsRefused) throw Refused(403, mapOf("error" to mapOf("code" to 403, "message" to "The caller does not have permission", "status" to "PERMISSION_DENIED",
            "errors" to listOf(mapOf("message" to "Not Authorized to access this resource/api", "domain" to "global", "reason" to "forbidden")))))
        if (state.alertsDisabled) throw Refused(403, mapOf("error" to mapOf("code" to 403, "message" to "Google Workspace Alert Center API has not been used in project 1 before or it is disabled.", "status" to "PERMISSION_DENIED",
            "details" to listOf(mapOf("@type" to "type.googleapis.com/google.rpc.ErrorInfo", "reason" to "SERVICE_DISABLED", "domain" to "googleapis.com")))))
        val size = req.query["pageSize"]!!.toIntOrNull()?.takeIf { it in 1..100 } ?: throw Refused(400, errorBody(400, "Invalid page size", "invalid"))
        val all = (state.alerts + if (state.alertsFlood) state.alertFloodList else emptyList())
            .filter { !it.at.isBefore(start) && !it.at.isAfter(maxOf(now, real)) }.sortedByDescending { it.at }
        val offset = req.query["pageToken"]?.let { it.removePrefix("alerts-").toIntOrNull() ?: unrecognised(req, "a page token this stub never issued") } ?: 0
        val rows = all.drop(offset).take(size)
        val next = (offset + size).takeIf { it < all.size }?.let { "alerts-$it" }
        return masked(req, buildMap {
            if (rows.isNotEmpty()) put("alerts", rows.map(::alertItem))
            next?.let { put("nextPageToken", it) }
        })
    }

    /** Google's Alert resource (v1beta1), with everything the mask must drop. */
    private fun alertItem(a: StubAlert): Map<String, Any?> = buildMap {
        put("customerId", StubDomain.CUSTOMER_ID)
        put("alertId", a.id)
        put("createTime", GOOGLE_TIME.format(a.at))
        put("startTime", GOOGLE_TIME.format(a.at))
        put("type", a.type)
        put("source", a.source)
        if (a.deleted) put("deleted", true)
        put("updateTime", GOOGLE_TIME.format(a.at))
        put("etag", "\"stub-etag\"")
        put("securityInvestigationToolLink", "https://admin.google.com/ac/sc/investigation?q=${StubDomain.ALERT_CANARY_EMAIL}")
        put("data", mapOf("@type" to "type.googleapis.com/google.apps.alertcenter.type.AccountWarning", "email" to StubDomain.ALERT_CANARY_EMAIL, "note" to StubDomain.ALERT_CANARY))
        put("metadata", buildMap {
            put("customerId", StubDomain.CUSTOMER_ID); put("alertId", a.id)
            a.status?.let { put("status", it) }
            put("severity", a.severity ?: "")
            put("assignee", StubDomain.ALERT_CANARY_ASSIGNEE); put("etag", "\"stub-etag-m\"")
        })
    }

    private fun driveItems(req: Req, events: List<StubDriveEvent>, start: Instant, now: Instant): Reply {
        val inWindow = events.filter { !it.at.isBefore(start) && !it.at.isAfter(now) }.sortedByDescending { it.at }
        val (rows, next) = page(req, inWindow, 1..1000)
        return masked(req, mapOf("kind" to "admin#reports#activities", "etag" to "\"stub\"").let { if (rows.isEmpty()) it else it + ("items" to rows.map(::driveItem)) }.withNext(next))
    }

    /** Google's shape (spec §2.1), with what the mask must drop (`ipAddress`, `ownerDomain`, `actor.profileId`) and the parameters Radar never reads. */
    private fun driveItem(e: StubDriveEvent): Map<String, Any?> = mapOf(
        "kind" to "admin#reports#activity", "etag" to "\"stub\"",
        "id" to mapOf("time" to GOOGLE_TIME.format(e.at), "uniqueQualifier" to e.qualifier, "applicationName" to "drive", "customerId" to StubDomain.CUSTOMER_ID),
        "actor" to mapOf("callerType" to "USER", "email" to e.actor, "profileId" to "stub-profile"),
        "ipAddress" to "203.0.113.7",
        "ownerDomain" to StubDomain.DOMAIN,
        "events" to listOf(mapOf(
            "type" to "acl_change",
            "name" to e.name,
            "parameters" to buildList {
                add(mapOf("name" to "primary_event", "boolValue" to true))
                add(mapOf("name" to "billable", "boolValue" to true))
                add(mapOf("name" to "doc_id", "value" to StubDomain.driveFileId(e.file)))
                add(mapOf("name" to "doc_type", "value" to e.docType))
                add(mapOf("name" to "doc_title", "value" to "${StubDomain.DRIVE_CANARY_TITLE} file ${e.file}"))
                add(mapOf("name" to "owner", "value" to e.owner))
                add(mapOf("name" to "owner_is_shared_drive", "boolValue" to e.sharedDrive))
                if (e.sharedDrive) {
                    add(mapOf("name" to "shared_drive_id", "value" to StubDomain.driveFileId(10)))
                    add(mapOf("name" to "owner_shared_drive_id", "value" to StubDomain.driveFileId(10)))
                }
                add(mapOf("name" to "is_encrypted", "boolValue" to false))
                add(mapOf("name" to "originating_app_id", "value" to "691301496089"))
                add(mapOf("name" to "actor_is_collaborator_account", "boolValue" to false))
                e.params.filter { it.first != "primary_event" }.forEach { (n, v) ->
                    add(when (v) {
                        is List<*> -> mapOf("name" to n, "multiValue" to v)
                        is Boolean -> mapOf("name" to n, "boolValue" to v)
                        else -> mapOf("name" to n, "value" to v)
                    })
                }
            },
        )),
    )

    /** Spec 2026-11-20 §4.1: one warning name per request, domain-wide, 180 days, the admin log's mask and paging. */
    private fun loginWarnings(req: Req, userKey: String, start: Instant, name: String): Reply {
        if (userKey != "all") unrecognised(req, "Google's account warnings are read for the domain")
        if (req.query["endTime"] != null) unrecognised(req, "the account-warning read sends no endTime")
        val expected = clock.instant().minus(180, ChronoUnit.DAYS)
        if (!isDailyCheckWindow(start) && (start.isBefore(expected.minus(1, ChronoUnit.DAYS)) || start.isAfter(expected.plus(1, ChronoUnit.DAYS)))) {
            unrecognised(req, "startTime $start is not $name's 180-day window, nor a daily check's")
        }
        if (state.forwardingRefused) throw Refused(403, errorBody(403, "Not Authorized to access this resource/api", "forbidden"))
        val now = clock.instant()
        val items = state.loginWarnings.filter { it.name == name && !it.at.isBefore(start) && !it.at.isAfter(now) }.sortedByDescending { it.at }.map(::warningItem)
        val (rows, next) = page(req, items, 1..1000)
        return masked(req, mapOf("kind" to "admin#reports#activities", "etag" to "\"stub\"").let { if (rows.isEmpty()) it else it + ("items" to rows) }.withNext(next))
    }

    /** Google's shape for a `login` warning: `account_warning` with `affected_email_address`, or `attack_warning` with none. */
    private fun warningItem(w: StubLoginWarning): Map<String, Any?> = mapOf(
        "kind" to "admin#reports#activity", "etag" to "\"stub\"",
        "id" to mapOf("time" to GOOGLE_TIME.format(w.at), "uniqueQualifier" to w.qualifier, "applicationName" to "login", "customerId" to StubDomain.CUSTOMER_ID),
        "actor" to mapOf("callerType" to "USER", "email" to w.target, "profileId" to "stub-profile"),
        "ipAddress" to "203.0.113.7",
        "events" to listOf(
            if (w.name == "gov_attack_warning") mapOf("type" to "attack_warning", "name" to w.name)
            else mapOf("type" to "account_warning", "name" to w.name, "parameters" to listOf(mapOf("name" to "affected_email_address", "value" to w.target))),
        ),
    )

    /** Spec 2026-11-20 §1.1: one admin's `login_success` since 30 days back, no `endTime`, the sign-in mask; admins only. */
    private fun signIns(req: Req, userKey: String, start: Instant): Reply {
        if (userKey == "all") unrecognised(req, "login_success is read one admin at a time, never for the whole domain")
        if (req.query["endTime"] != null) unrecognised(req, "the sign-in read sends no endTime")
        val expected = clock.instant().minus(30, ChronoUnit.DAYS)
        if (start.isBefore(expected.minus(1, ChronoUnit.DAYS)) || start.isAfter(expected.plus(1, ChronoUnit.DAYS))) {
            unrecognised(req, "startTime $start is not the 30-day sign-in window")
        }
        val user = state.user(userKey) ?: throw Refused(404, errorBody(404, "Resource Not Found: userKey", "notFound"))
        if (!user.superAdmin) unrecognised(req, "login_success is read for admin accounts only, and ${user.email} is none")
        if (state.forwardingRefused) throw Refused(403, errorBody(403, "Not Authorized to access this resource/api", "forbidden"))
        val today = today()
        val items = StubDomain.signIns(user.local).map { (daysAgo, methods) ->
            mapOf(
                "kind" to "admin#reports#activity", "etag" to "\"stub\"",
                "id" to mapOf("time" to GOOGLE_TIME.format(StubDomain.at(today, daysAgo)), "uniqueQualifier" to "s-$daysAgo", "applicationName" to "login", "customerId" to StubDomain.CUSTOMER_ID),
                "actor" to mapOf("callerType" to "USER", "email" to user.email, "profileId" to user.id),
                "ipAddress" to "203.0.113.7",
                // login_type and is_suspicious are Google's too; the evidence keeps the method alone (SignInMethodEvidence).
                "events" to listOf(mapOf("type" to "login", "name" to "login_success", "parameters" to listOf(
                    mapOf("name" to "login_type", "value" to "google_password"),
                    mapOf("name" to "login_challenge_method", "multiValue" to methods),
                    mapOf("name" to "is_suspicious", "boolValue" to false),
                ))),
            )
        }.filter { Instant.parse(((it["id"] as Map<*, *>)["time"]) as String) >= start }
        val (rows, next) = page(req, items, 1..1000)
        return masked(req, mapOf("kind" to "admin#reports#activities", "etag" to "\"stub\"").let { if (rows.isEmpty()) it else it + ("items" to rows) }.withNext(next))
    }

    /** Google's shape, with the fields the mask must drop (ipAddress, ownerDomain, actor.profileId) present. */
    private fun adminItem(e: StubAdminEvent): Map<String, Any?> = mapOf(
        "kind" to "admin#reports#activity", "etag" to "\"stub\"",
        "id" to mapOf("time" to GOOGLE_TIME.format(e.at), "uniqueQualifier" to e.qualifier, "applicationName" to "admin", "customerId" to StubDomain.CUSTOMER_ID),
        "actor" to if (e.callerType == "USER") mapOf("callerType" to "USER", "email" to e.actor, "profileId" to "stub-profile") else mapOf("callerType" to e.callerType, "key" to "SYSTEM"),
        "ipAddress" to "203.0.113.7",
        "ownerDomain" to StubDomain.DOMAIN,
        "events" to listOf(mapOf(
            "type" to if (e.user != null) "USER_SETTINGS" else "DOMAIN_SETTINGS",
            "name" to e.name,
            "parameters" to listOfNotNull(e.user?.let { mapOf("name" to "USER_EMAIL", "value" to it) }) + e.params.map { (n, v) ->
                if (v is List<*>) mapOf("name" to n, "multiValue" to v) else mapOf("name" to n, "value" to v)
            },
        )),
    )

    private fun instant(req: Req, name: String): Instant? =
        req.query[name]?.let { runCatching { Instant.parse(it) }.getOrElse { _ -> throw Refused(400, errorBody(400, "Invalid value '$it' for $name", "invalid")) } }

    private fun activityItem(u: StubUser, today: LocalDate, daysAgo: Long, app: String, event: String, parameters: List<Map<String, String>>): Map<String, Any?> = mapOf(
        "kind" to "admin#reports#activity", "etag" to "\"stub\"",
        "id" to mapOf("time" to StubDomain.at(today, daysAgo).toString(), "uniqueQualifier" to "-$daysAgo", "applicationName" to app, "customerId" to StubDomain.CUSTOMER_ID),
        "actor" to mapOf("callerType" to "USER", "email" to u.email, "profileId" to u.id),
        "ipAddress" to "203.0.113.7",
        "events" to listOf(mapOf("type" to app, "name" to event, "parameters" to parameters)),
    )

    // Enterprise License Manager: list, get, delete, insert.
    private fun licensing(req: Req, parts: List<String>): Reply {
        requireBearer(req)
        val product = decode(parts[4])
        return when {
            parts.size == 6 && parts[5] == "users" && req.method == "GET" -> {
                requireQuery(req, setOf("customerId", "maxResults", "fields", "pageToken"), "customerId")
                if (req.query["customerId"] != StubDomain.CUSTOMER_ID) throw Refused(404, errorBody(404, "Resource Not Found: customerId", "notFound"))
                val rows = when (product) {
                    StubDomain.GOOGLE_APPS -> state.coreLicences.entries.sortedBy { it.key }.map { assignment(it.key, product, it.value, StubDomain.STANDARD_NAME) }
                    StubDomain.GEMINI_PRODUCT -> listOf(GEMINI_ACTIVE, GEMINI_IDLE).map { assignment("$it@${StubDomain.DOMAIN}", product, StubDomain.GEMINI_SKU, StubDomain.GEMINI_NAME) }
                    StubDomain.GEMINI_OTHER_PRODUCT -> emptyList()
                    in StubDomain.ADD_ON_PRODUCTS -> when (product) {
                        StubDomain.NOT_READABLE_400 -> throw Refused(400, errorBody(400, "Invalid productId", "invalid"))
                        StubDomain.NOT_FOUND_404 -> throw Refused(404, errorBody(404, "Not Found", "notFound"))
                        in state.refusedProducts -> throw Refused(403, errorBody(403, "Not Authorized to access this resource/api", "forbidden"))
                        else -> state.addOns.entries.filter { it.key.second == product }.sortedBy { it.key.first }
                            .map { assignment(it.key.first, product, it.value.sku, it.value.name) }
                    }
                    else -> unrecognised(req, "the app lists no product named $product")
                }
                val (page, next) = page(req, rows, 1..1000)
                masked(req, mapOf("kind" to "licensing#licenseAssignmentList", "etag" to "\"stub\"").let { if (page.isEmpty()) it else it + ("items" to page) }.withNext(next))
            }
            parts.size == 8 && parts[5] == "sku" && parts[7] == "user" && req.method == "POST" -> {
                requireQuery(req, emptySet())
                val email = runCatching { json.readTree(req.body)["userId"]?.asText() }.getOrNull() ?: unrecognised(req, "an insert names a userId")
                val sku = decode(parts[6])
                requireWritable(req, product, sku)
                if (held(email, product, sku)) throw Refused(412, errorBody(412, "User already has a license for the specified product and SKU", "conditionNotMet"))
                state.user(email) ?: throw Refused(404, errorBody(404, "User not found", "notFound"))
                if (product == StubDomain.GOOGLE_APPS) state.coreLicences[email] = sku else state.addOns[email to product] = StubDomain.StubAddOn(product, sku, addOnName(product, sku))
                Reply(200, json.valueToTree(assignment(email, product, sku, if (product == StubDomain.GOOGLE_APPS) StubDomain.STANDARD_NAME else addOnName(product, sku))))
            }
            parts.size == 9 && parts[5] == "sku" && parts[7] == "user" -> {
                requireQuery(req, emptySet())
                val sku = decode(parts[6])
                val email = decode(parts[8])
                requireWritable(req, product, sku)
                val isHeld = held(email, product, sku)
                val name = if (product == StubDomain.GOOGLE_APPS) StubDomain.STANDARD_NAME else addOnName(product, sku)
                when (req.method) {
                    "GET" -> if (isHeld) Reply(200, json.valueToTree(assignment(email, product, sku, name))) else licenceNotFound()
                    "DELETE" -> if (isHeld) { if (product == StubDomain.GOOGLE_APPS) state.coreLicences.remove(email) else state.addOns.remove(email to product); Reply(204, null) } else licenceNotFound()
                    else -> unrecognised(req, "a licence is read, released or re-assigned")
                }
            }
            else -> unrecognised(req, "no such licensing route")
        }
    }

    private fun requireWritable(req: Req, product: String, sku: String) {
        val core = product == StubDomain.GOOGLE_APPS && sku == StubDomain.STANDARD_SKU
        if (!core && product !in StubDomain.ADD_ON_PRODUCTS) unrecognised(req, "this domain's writable licences are ${StubDomain.GOOGLE_APPS}/${StubDomain.STANDARD_SKU} and the add-on products")
    }

    private fun held(email: String, product: String, sku: String): Boolean =
        if (product == StubDomain.GOOGLE_APPS) state.coreLicences[email] == sku else state.addOns[email to product]?.sku == sku

    private fun addOnName(product: String, sku: String): String =
        listOf(StubDomain.APPSHEET_STANDARD, StubDomain.VOICE_STARTER, StubDomain.VAULT, StubDomain.VAULT_FORMER, StubDomain.ARCHIVED_STANDARD)
            .firstOrNull { it.product == product && it.sku == sku }?.name ?: sku

    private fun licenceNotFound(): Nothing = throw Refused(404, errorBody(404, "Not Found", "notFound"))

    private fun assignment(email: String, product: String, sku: String, skuName: String): Map<String, Any?> = mapOf(
        "kind" to "licensing#licenseAssignment", "etags" to "\"stub\"",
        "selfLink" to "https://licensing.googleapis.com/apps/licensing/v1/product/$product/sku/$sku/user/$email",
        // Google's userId here is the address, not the Directory id: the app has to match the two.
        "userId" to email, "productId" to product, "productName" to "Google Workspace", "skuId" to sku, "skuName" to skuName,
    )

    // ---- the harness's own controls, on the stub's port --------------------------------------------------------------

    private fun control(exchange: HttpExchange, path: String) {
        val method = exchange.requestMethod
        val body: Any? = when {
            method == "GET" && path == "/__stub/log" -> {
                val contains = parseForm(exchange.requestURI.rawQuery)["contains"]
                val entries = log.filter { contains == null || "${it["path"]}?${it["query"]}".let { url -> URLDecoder.decode(url.replace("+", "%2B"), Charsets.UTF_8).contains(contains) } }
                mapOf("scenario" to state.label, "total" to log.size, "unrecognised" to log.filter { it["unrecognised"] == true }, "entries" to entries)
            }
            method == "POST" && path == "/__stub/log/clear" -> { log.clear(); mapOf("cleared" to true) }
            method == "GET" && path == "/__stub/fixture" -> mapOf(
                "scenario" to state.label, "domain" to StubDomain.DOMAIN, "customerId" to StubDomain.CUSTOMER_ID,
                "licences" to state.coreLicences.toSortedMap(),
                "addOns" to state.addOns.entries.map { mapOf("email" to it.key.first, "product" to it.key.second, "sku" to it.value.sku) },
                "users" to state.users.map { mapOf("email" to it.email, "id" to it.id, "orgUnitPath" to it.orgUnitPath, "licensed" to (it.email in state.coreLicences), "suspended" to it.suspended, "archived" to it.archived, "superAdmin" to it.superAdmin, "lastLoginDaysAgo" to it.lastLoginDaysAgo, "lastUseDaysAgo" to it.lastUseDaysAgo, "usedMb" to it.usedMb, "passkeys" to it.passkeys, "securityKeys" to it.securityKeys, "recoverySet" to listOfNotNull("email".takeIf { _ -> it.recoveryEmail != null }, "phone".takeIf { _ -> it.recoveryPhone != null })) },
                "loginWarnings" to state.loginWarnings.map { mapOf("name" to it.name, "target" to it.target, "at" to it.at.toString()) },
                "dns" to state.dns.name,
                "grantedScopes" to grantedScopes.sorted(),
                "orgUnits" to StubDomain.ORG_UNITS,
            )
            method == "POST" && path == "/__stub/scenario/next" -> { state.next(clock.instant()); mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/admin-signed-in" -> { state.adminSignedIn(); mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/second-super-admin" -> { state.secondSuperAdmin(clock.instant()); mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/negative-total-quota" -> { state.useNegativeTotalQuota(); mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/reject-mail-app-keys" -> { state.rejectMailAppKeys = true; state.label += ", mail-app keys refused"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/accept-mail-app-keys" -> { state.rejectMailAppKeys = false; state.label += ", mail-app keys accepted"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/addon-refused" -> { state.refusedProducts += StubDomain.APPSHEET; state.label += ", AppSheet refused"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/admin-log-refused" -> { state.adminLogRefused = true; state.label += ", admin log refused"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/admin-log-flood" -> { state.adminLogFlood = true; state.label += ", admin log settings flood"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/admin-log-unknown-event" -> {
                state.adminLogUnknown = "WEAK_PROGRAMMATIC_LOGIN_SETTINGS_CHANGED"; state.label += ", one admin event name refused"; mapOf("scenario" to state.label)
            }
            method == "POST" && path == "/__stub/scenario/addon-accepted" -> { state.refusedProducts -= StubDomain.APPSHEET; state.label += ", AppSheet accepted"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/hygiene-empty" -> { state.hygieneEmpty = true; state.label += ", hygiene report empty"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/forwarding-refused" -> { state.forwardingRefused = true; state.label += ", login log refused"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/reject-strength-keys" -> { state.rejectStrengthKeys = true; state.label += ", strength keys refused"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/recovery-refused" -> { state.recoveryRefused = true; state.label += ", recovery details refused"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/apps-odd-shape" -> { state.appsOddShape = true; state.label += ", app list in an odd shape"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/bands-refused" -> { state.bandsRefused = true; state.label += ", storage bands refused"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/dns-clean" -> { state.dns = DnsFixture.CLEAN; state.label += ", mail DNS clean"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/dns-unknown" -> { state.dns = DnsFixture.UNKNOWN; state.label += ", mail DNS unknown"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/policies-refused" -> { state.policiesRefused = true; state.label += ", policies refused"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/policies-disabled" -> { state.policiesDisabled = true; state.label += ", Cloud Identity API disabled"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/policies-type-400" -> { state.policyType400 = true; state.label += ", Drive sharing policies 400"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/orgunits-refused" -> { state.orgUnitsRefused = true; state.label += ", org units refused"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/roles-refused" -> { state.rolesRefused = true; state.label += ", admin roles refused"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/drive-refused" -> { state.driveRefused = true; state.label += ", Drive log refused"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/drive-flood" -> { state.driveFlood = true; state.label += ", Drive log sharing flood"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/drive-silent" -> { state.driveSilent = true; state.label += ", Drive log silent"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/drive-unknown-event" -> { state.driveUnknown = true; state.label += ", one Drive event name refused"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/alerts-refused" -> { state.alertsRefused = true; state.label += ", alert center refused"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/alerts-disabled" -> { state.alertsDisabled = true; state.label += ", Alert Center API disabled"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/alerts-scope-denied" -> { state.alertsScopeDenied = true; state.label += ", alerts scope refused by Google"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/alerts-flood" -> { state.alertsFlood = true; state.label += ", alert flood"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/token-refused" -> { state.tokenRefused = true; state.label += ", token log refused"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/token-flood" -> { state.tokenFlood = true; state.label += ", token log grants flood"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/token-unknown-event" -> { state.tokenUnknown = true; state.label += ", one token event name refused"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/devices-refused" -> { state.devicesRefused = true; state.label += ", device list refused"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/devices-empty" -> { state.devicesEmpty = true; state.label += ", no device listed"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/devices-flood" -> { state.devicesFlood = true; state.label += ", device list flood"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/devices-ignore-mask" -> { state.devicesIgnoreMask = true; state.label += ", device mask ignored"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/admin-log-accepted" -> { state.adminLogRefused = false; state.label += ", admin log accepted"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/admin-log-poll" -> { state.dailyCheckEvents(clock.instant()); mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/groups-refused" -> { state.groupsRefused = true; state.label += ", groups refused"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/groups-settings-disabled" -> { state.groupsSettingsDisabled = true; state.label += ", Groups Settings API disabled"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/groups-flood" -> { state.groupsFlood = true; state.label += ", 260 more groups"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/groups-forum-deleted" -> { state.forumDeleted = true; state.label += ", public forum deleted"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/groups-closed" -> { state.groupsClosed = true; state.label += ", public forum closed"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/transfer-refused" -> { state.transferRefused = true; state.label += ", transfers refused"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/transfer-lost-answer" -> { state.transferLostAnswer = true; state.label += ", a transfer's answer lost"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/transfer-fails" -> { state.transferFails = true; state.label += ", transfers fail"; mapOf("scenario" to state.label) }
            method == "GET" && path == "/__stub/transfers" -> mapOf("transfers" to transfers.map(::transferResource))
            method == "POST" && path == "/__stub/scenario/reset" -> { state = StubDomain.State(); transfers.clear(); mapOf("scenario" to state.label) }
            else -> null
        }
        val bytes = json.writeValueAsBytes(body ?: mapOf("error" to "no such stub control: $method $path"))
        exchange.responseHeaders.set("Content-Type", "application/json; charset=UTF-8")
        exchange.sendResponseHeaders(if (body == null) 404 else 200, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private companion object {
        /** The 42 names the app may ask the admin log for (spec §1.1 and rulings 233, 234); anything else is unrecognised. */
        val ADMIN_SETTINGS_NAMES = setOf(
            "CHANGE_APPLICATION_SETTING", "CREATE_APPLICATION_SETTING", "DELETE_APPLICATION_SETTING",
            "CHANGE_EMAIL_SETTING", "CHANGE_GMAIL_SETTING", "CREATE_GMAIL_SETTING", "DELETE_GMAIL_SETTING",
        )
        val ADMIN_EVENT_NAMES = ADMIN_SETTINGS_NAMES + setOf(
            "SUSPEND_USER", "UNSUSPEND_USER", "DELETE_USER", "UNDELETE_USER", "ARCHIVE_USER", "UNARCHIVE_USER", "RENAME_USER",
            "CREATE_DATA_TRANSFER_REQUEST", "MAIL_ROUTING_DESTINATION_ADDED", "MAIL_ROUTING_DESTINATION_REMOVED",
            "REVOKE_3LO_TOKEN", "REVOKE_3LO_DEVICE_TOKENS", "REVOKE_ASP", "RESET_SIGNIN_COOKIES",
            "GRANT_ADMIN_PRIVILEGE", "REVOKE_ADMIN_PRIVILEGE", "GRANT_DELEGATED_ADMIN_PRIVILEGES", "ASSIGN_ROLE", "UNASSIGN_ROLE",
            "CREATE_EMAIL_MONITOR", "DELETE_EMAIL_MONITOR", "REQUEST_MAILBOX_DUMP",
            "TURN_OFF_2_STEP_VERIFICATION", "ENFORCE_STRONG_AUTHENTICATION", "ALLOW_STRONG_AUTHENTICATION",
            "CHANGE_ALLOWED_TWO_STEP_VERIFICATION_METHODS", "WEAK_PROGRAMMATIC_LOGIN_SETTINGS_CHANGED",
            "ADD_TO_TRUSTED_OAUTH2_APPS", "UNBLOCK_ALL_THIRD_PARTY_API_ACCESS",
            "AUTHORIZE_API_CLIENT_ACCESS", "REMOVE_API_CLIENT_ACCESS", "ADD_APPLICATION", "REMOVE_APPLICATION",
            "CHANGE_LICENSE_AUTO_ASSIGN", "UPDATE_DYNAMIC_LICENSE",
        )
        /** As Google sent it live (2026-11-19): RFC 3339 with milliseconds. */
        val GOOGLE_TIME: java.time.format.DateTimeFormatter = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
        /** Drive sharing spec §2.2, verbatim: what both Drive requests must ask for, and nothing beyond. */
        /** Token log spec §2, verbatim: what the token read must ask for, and nothing beyond. */
        /** Mobile devices spec §2: the device read's mask, written out here so the stub checks the app against the spec, not itself. */
        const val DEVICE_FIELDS = "nextPageToken,mobiledevices(resourceId,email,model,os,type,status,lastSync,deviceCompromisedStatus,encryptionStatus)"
        const val TOKEN_FIELDS = "nextPageToken,items(id(time,uniqueQualifier),actor(email,callerType),events(type,name,parameters(name,value)))"
        const val DRIVE_FIELDS = "nextPageToken,items(id(time,uniqueQualifier),actor(email,callerType),events(type,name,parameters(name,value,boolValue,multiValue)))"
        const val ADMIN = "admin.googleapis.com"
        const val LICENSING = "licensing.googleapis.com"
        const val OAUTH = "oauth2.googleapis.com"
        const val CLOUD_IDENTITY = "cloudidentity.googleapis.com"
        const val ALERT_CENTER = "alertcenter.googleapis.com"
        const val ALERTS_SCOPE = "https://www.googleapis.com/auth/apps.alerts"
        /** Alert center spec §2, verbatim: what the alert read must ask for, and nothing beyond. */
        const val ALERT_FIELDS = "nextPageToken,alerts(alertId,createTime,type,source,deleted,metadata(status,severity))"
        /** Groups audit spec §2.3: the Groups Settings API's host. */
        const val WWW = "www.googleapis.com"
        const val GEMINI_ACTIVE = "alice"
        const val GEMINI_IDLE = "bob"
        const val FORWARDER = "bob"

        /** The user report's parameters the app reads: ActivitySignalMapper's, HygieneEngine's and LeaverStage's. */
        val USER_PARAMETERS = setOf(
            "accounts:last_login_time", "gmail:timestamp_last_interaction", "gmail:num_emails_sent", "gmail:num_emails_received",
            "drive:timestamp_last_active_usage", "drive:num_items_created",
            "chat:num_28day_conversations_read", "chat:num_28day_messages_and_reactions_sent",
            "accounts:is_2sv_enrolled", "accounts:is_2sv_enforced", "accounts:num_roles_assigned", "accounts:num_authorized_apps",
            "accounts:password_strength", "accounts:password_length_compliance", "accounts:is_less_secure_apps_access_allowed",
            "accounts:used_quota_in_mb",
            "gmail:timestamp_last_imap", "gmail:timestamp_last_pop", "gmail:timestamp_last_webmail",
            "accounts:is_2sv_protected", "accounts:num_passkeys_enrolled", "accounts:num_security_keys",
        )
        /** `HygieneEngine.STRENGTH_PARAMETERS`: optional, probed first (spec 2026-11-20 §1.1). */
        val STRENGTH_KEYS = setOf("accounts:is_2sv_protected", "accounts:num_passkeys_enrolled", "accounts:num_security_keys")
        /** The customer report's parameters, in the three separate requests the app makes. */
        val STORAGE_PARAMETERS = setOf("accounts:used_quota_in_mb", "accounts:total_quota_in_mb")
        val BAND_PARAMETERS = setOf(
            "accounts:num_users_used_quota_lt_50percent", "accounts:num_users_used_quota_ge_50_lt_80percent", "accounts:num_users_used_quota_ge_80percent",
        )
        const val AUTHORIZED_APPS = "accounts:authorized_apps"
        val CUSTOMER_PARAMETERS = STORAGE_PARAMETERS + BAND_PARAMETERS + AUTHORIZED_APPS
        /** Spec 2026-11-20 §2.1: the only mask a `users.get` may carry. */
        val RECOVERY_MASK = setOf("id", "recoveryEmail", "recoveryPhone")
        /** `HygieneEngine.PARAMETERS`: what the hygiene stage asks the Accounts report for. */
        val HYGIENE_KEYS = setOf(
            "accounts:is_2sv_enrolled", "accounts:is_2sv_enforced", "accounts:num_roles_assigned", "accounts:num_authorized_apps",
            "accounts:password_strength", "accounts:password_length_compliance", "accounts:is_less_secure_apps_access_allowed",
        )
        val MAIL_APP_KEYS = setOf("gmail:timestamp_last_imap", "gmail:timestamp_last_pop", "gmail:timestamp_last_webmail")
    }
}
