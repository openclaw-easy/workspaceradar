package e2e

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.agent.AgentMessageSender
import com.licencereclaim.agent.RoutineScheduler
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.auth.TenantProvisioner
import com.licencereclaim.auth.TokenResponse
import com.licencereclaim.billing.StripeGateway
import com.licencereclaim.billing.StripePrice
import com.licencereclaim.mail.MailSender
import com.licencereclaim.mail.OutgoingEmail
import jakarta.servlet.Filter
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.web.ServerProperties
import org.springframework.boot.web.client.RestClientCustomizer
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList

/** Keeps every email the real sender hands over, instead of SES. */
class CapturingMailSender : MailSender {
    val sent = CopyOnWriteArrayList<Pair<Instant, OutgoingEmail>>()

    override fun send(email: OutgoingEmail): String {
        sent += Instant.now() to email
        return "e2e-capture-${sent.size}"
    }
}

/**
 * What PriceCatalog asks at startup, answered with the published prices, so billing can be on. Nothing else: the seeded domain is
 * complimentary and never checks out, and anything else throws, as the real gateway does with no key.
 */
class NoStripeGateway : StripeGateway by StripeGateway.UNCONFIGURED {
    override fun prices(lookupKeys: List<String>): List<StripePrice> = listOf(
        StripePrice("price_small_month", "wr_small_month", 500, "eur", "month", 1, "inclusive"),
        StripePrice("price_small_year", "wr_small_year", 5000, "eur", "year", 1, "inclusive"),
        StripePrice("price_business_month", "wr_business_month", 1500, "eur", "month", 1, "inclusive"),
        StripePrice("price_business_year", "wr_business_year", 15000, "eur", "year", 1, "inclusive"),
    )
}

@Configuration(proxyBeanMethods = false)
@Import(E2eController::class)
class E2eConfig {
    /** Every RestClient the app builds, the shared one and the writer's, goes through the router. */
    @Bean
    fun googleRouting(@Value("\${e2e.stub-url}") stubUrl: String): RestClientCustomizer =
        RestClientCustomizer { it.requestInterceptor(GoogleHostRouter(stubUrl)) }

    @Bean
    @Primary
    fun noStripeGateway(): StripeGateway = NoStripeGateway()

    /**
     * A signed-out "Connect" click would otherwise send the browser to the real accounts.google.com with a fake client id. Here it
     * lands on the fixture sign-in instead. And the fixture's own routes answer only to this machine, on top of the server's
     * loopback bind.
     */
    @Bean
    fun fixtureGuard(): FilterRegistrationBean<Filter> {
        val filter = Filter { request, response, chain ->
            val http = request as HttpServletRequest
            val out = response as HttpServletResponse
            when {
                !isLocal(http) -> out.sendError(403, "the E2E harness answers only on localhost")
                http.requestURI == "/oauth2/authorize" -> out.sendRedirect("/__e2e/login")
                else -> chain.doFilter(request, response)
            }
        }
        return FilterRegistrationBean(filter).apply { addUrlPatterns("/__e2e/*", "/oauth2/authorize") }
    }

    private fun isLocal(request: HttpServletRequest): Boolean {
        val host = request.serverName
        return request.remoteAddr in LOOPBACK && (host == "localhost" || host == "127.0.0.1")
    }

    private companion object {
        val LOOPBACK = setOf("127.0.0.1", "::1", "0:0:0:0:0:0:0:1")
    }
}

/** The fixture's own routes. Local only (see [E2eConfig.fixtureGuard]), and none of them exists in a jar. */
@RestController
class E2eController(
    private val provisioner: TenantProvisioner,
    private val server: ServerProperties,
    private val routines: RoutineScheduler,
    private val sender: AgentMessageSender,
    private val poller: com.licencereclaim.scan.AdminLogPoller,
    private val transferPoller: com.licencereclaim.agent.DataTransferPoller,
    private val mail: CapturingMailSender,
    private val clock: Clock,
    private val jdbc: JdbcClient,
    private val json: ObjectMapper,
    private val dns: FixtureDnsResolver,
    private val stub: GoogleStub,
    @Value("\${e2e.stub-url}") private val stubUrl: String,
    @Value("\${licencereclaim.oauth.client-id}") private val clientId: String,
    @Value("\${licencereclaim.oauth.redirect-uri}") private val redirectUri: String,
) {
    /**
     * A session as `OAuthController.callback` leaves it, and a tenant as `TenantProvisioner` leaves it after Google's answer, with a
     * refresh token the stub honours. Takes no credentials: it is a local fixture.
     */
    @GetMapping("/__e2e/login")
    fun login(@RequestParam(required = false) next: String?, request: HttpServletRequest, response: HttpServletResponse) {
        val tenant = provisioner.provision(
            TokenResponse(
                accessToken = "unused", refreshToken = StubDomain.REFRESH_TOKEN, googleCustomerId = StubDomain.CUSTOMER_ID,
                adminEmail = StubDomain.ADMIN_EMAIL, primaryDomain = StubDomain.DOMAIN, grantedScopes = OAuthScopes.SENSITIVE,
            ),
        )
        val session = request.getSession(true)
        request.changeSessionId()
        server.servlet.session.timeout?.let { session.maxInactiveInterval = it.seconds.toInt() }
        session.setAttribute(OAuthController.TENANT_ATTRIBUTE, tenant.id)
        session.setAttribute(OAuthController.ADMIN_EMAIL_ATTRIBUTE, StubDomain.ADMIN_EMAIL)
        session.setAttribute(OAuthController.SIGNED_IN_AT_ATTRIBUTE, Instant.now())
        response.sendRedirect(next?.takeIf { it.startsWith("/") && !it.startsWith("//") } ?: "/")
    }

    /**
     * Google's consent screen, stood in for (settings audit spec §6.2): `GoogleOAuthService.grantUrl` sends the incremental
     * grant here. It checks what Google checks (the client, the redirect URI, a code flow with an S256 challenge), lists the
     * scopes the client does not hold yet with a box each, and returns to the real `/oauth2/callback` with a code for what was
     * left ticked, plus everything already held (`include_granted_scopes`). `?untick=` (comma-separated, a full scope or its
     * last part) answers at once without the page, for curl; Cancel returns Google's `access_denied`.
     */
    @GetMapping("/__e2e/consent", produces = [MediaType.TEXT_HTML_VALUE])
    fun consent(
        @RequestParam("client_id") client: String,
        @RequestParam("redirect_uri") redirect: String,
        @RequestParam("response_type") responseType: String,
        @RequestParam scope: String,
        @RequestParam state: String,
        @RequestParam("code_challenge") challenge: String,
        @RequestParam("code_challenge_method") method: String,
        @RequestParam(required = false) untick: String?,
        @RequestParam(required = false) decided: String?,
        @RequestParam(name = "grant", required = false) ticked: List<String>?,
        @RequestParam(required = false) cancel: String?,
    ): ResponseEntity<String> {
        if (client != clientId || redirect != redirectUri || responseType != "code" || method != "S256") {
            return ResponseEntity.badRequest().body("<p>Error 400: invalid_request (client, redirect URI or code flow is not what this app registered)</p>")
        }
        val asked = scope.split(' ').filter { it.isNotBlank() }.toSet()
        val held = stub.granted()
        fun back(query: String): ResponseEntity<String> =
            ResponseEntity.status(302).location(java.net.URI.create("$redirect?state=${enc(state)}&$query")).build()
        if (cancel != null) return back("error=access_denied")
        val chosen: Set<String>? = when {
            decided != null -> held + (ticked.orEmpty().toSet() intersect asked)
            untick != null -> {
                val off = untick.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                held + asked.filterNot { s -> off.any { s == it || s.endsWith("/$it") } }
            }
            else -> null
        }
        if (chosen != null) return back("code=${enc(stub.issueCode(chosen, challenge, redirect))}&scope=${enc(chosen.joinToString(" "))}")
        val new = asked - held
        val hidden = mapOf("client_id" to client, "redirect_uri" to redirect, "response_type" to responseType, "scope" to scope, "state" to state,
            "code_challenge" to challenge, "code_challenge_method" to method, "decided" to "1")
        val html = buildString {
            append("<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"><title>E2E consent stand-in</title></head><body>")
            append("<h1>WorkspaceRadar wants additional access to your Google Account</h1><p>Signed in as ${esc(StubDomain.ADMIN_EMAIL)} (E2E stand-in for Google).</p>")
            append("<form method=\"get\" action=\"/__e2e/consent\">")
            hidden.forEach { (k, v) -> append("<input type=\"hidden\" name=\"${esc(k)}\" value=\"${esc(v)}\">") }
            append("<ul>")
            new.sorted().forEach { s -> append("<li><label><input type=\"checkbox\" name=\"grant\" value=\"${esc(s)}\" checked> ${esc(s)}</label></li>") }
            append("</ul><p>Already allowed: ${held.size} permission(s).</p>")
            append("<button type=\"submit\">Continue</button> <button type=\"submit\" name=\"cancel\" value=\"1\">Cancel</button></form></body></html>")
        }
        return ResponseEntity.ok(html)
    }

    private fun enc(v: String) = java.net.URLEncoder.encode(v, Charsets.UTF_8)

    private fun esc(v: String) = v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    @GetMapping("/__e2e/status")
    fun status(): Map<String, Any?> = mapOf(
        "clock" to clock.instant().toString(),
        "stub" to stubUrl,
        "outboundRefused" to OutboundGuard.violations,
        "mailCaptured" to mail.sent.size,
        // Spec 2026-11-20 §10: must be false. The fixture's fake recovery number or address in any table or evidence row.
        "recoveryValueStored" to recoveryValueStored(),
        // Drive sharing spec §9: must be false. A file's canary title or id, the canary shared drive name, or an outside person's address.
        "driveSecretStored" to driveSecretStored(),
        // Token log spec §7: must be false. The canary scope anywhere, or any address in the token tables or the token evidence.
        "tokenSecretStored" to tokenSecretStored(),
        // Alert center spec §8: must be false. An alert's data, its assignee or the canary address anywhere in the schema.
        "alertSecretStored" to alertSecretStored(),
        // Mobile devices spec §8: must be false. A device's IMEI, serial, device id, resource id, carrier or other account, or the
        // outside address, anywhere; or any address in the device tables.
        "deviceSecretStored" to deviceSecretStored(),
        // Groups audit spec §7: must be false. An outside member's address or id anywhere, or any member address in the groups
        // tables or the members evidence (only the domain's own leavers are matched, and kept as seat ids).
        "groupsSecretStored" to groupsSecretStored(),
        "dnsQueries" to dns.queries.size,
        "dnsUnrecognised" to dns.unrecognised,
    )

    /**
     * Every table of the app's schema, each row as text, searched for `admin@`'s fake recovery number (its digits, so a form
     * without the `+` counts too) and address. Recovery is presence only (spec 2026-11-20 §2.1): neither may ever be kept.
     */
    private fun recoveryValueStored(): Boolean {
        val tables = jdbc.sql(
            "select table_name from information_schema.tables where table_schema = current_schema() and table_type = 'BASE TABLE'",
        ).query(String::class.java).list()
        val digits = "%" + StubDomain.RECOVERY_PHONE.filter(Char::isDigit) + "%"
        val address = "%" + StubDomain.RECOVERY_EMAIL + "%"
        return tables.any { table ->
            jdbc.sql("""select exists (select 1 from "${table.replace("\"", "\"\"")}" r where r::text ilike ? or r::text ilike ?)""")
                .params(digits, address).query(Boolean::class.java).single()
        }
    }

    /**
     * Every table of the app's schema, each row as text, searched for the Drive fixture's canaries: any file's title or id (the
     * shared prefix of each), the shared drive's name, and the three outside people's addresses (only their domains may be kept).
     * Radar keeps no file name, id or shared drive name anywhere (Drive sharing spec §4.1), and the evidence rows are tables too.
     */
    private fun deviceSecretStored(): Boolean {
        val tables = jdbc.sql(
            "select table_name from information_schema.tables where table_schema = current_schema() and table_type = 'BASE TABLE'",
        ).query(String::class.java).list()
        val needles = listOf(
            StubDomain.DEVICE_CANARY_IMEI, StubDomain.DEVICE_CANARY_SERIAL, StubDomain.DEVICE_CANARY_DEVICE_ID, StubDomain.DEVICE_CANARY_RESOURCE,
            StubDomain.DEVICE_CANARY_CARRIER, StubDomain.DEVICE_CANARY_ACCOUNT, StubDomain.DEVICE_OUTSIDE, "com.canary.app",
        ).map { "%$it%" }
        val clause = needles.joinToString(" or ") { "r::text ilike ?" }
        val anywhere = tables.any { table ->
            jdbc.sql("""select exists (select 1 from "${table.replace("\"", "\"\"")}" r where $clause)""")
                .params(needles).query(Boolean::class.java).single()
        }
        val addressInTables = listOf("mobile_device_scan", "mobile_device_seen").filter { it in tables }.any { table ->
            jdbc.sql("select exists (select 1 from $table r where r::text like '%@%')").query(Boolean::class.java).single()
        }
        return anywhere || addressInTables
    }

    private fun driveSecretStored(): Boolean {
        val tables = jdbc.sql(
            "select table_name from information_schema.tables where table_schema = current_schema() and table_type = 'BASE TABLE'",
        ).query(String::class.java).list()
        val needles = (listOf(StubDomain.DRIVE_CANARY_TITLE, StubDomain.DRIVE_CANARY_ID, StubDomain.DRIVE_CANARY_SHARED_DRIVE) + StubDomain.DRIVE_OUTSIDE_PEOPLE)
            .map { "%$it%" }
        val clause = needles.joinToString(" or ") { "r::text ilike ?" }
        return tables.any { table ->
            jdbc.sql("""select exists (select 1 from "${table.replace("\"", "\"\"")}" r where $clause)""")
                .params(needles).query(Boolean::class.java).single()
        }
    }

    /**
     * Token log spec §4 (rulings 809, 819): every table searched for the canary scope Google sends on each token event, and the token
     * tables and the token evidence rows for any address at all (people are counted, never kept, and the evidence keeps ordinals).
     */
    private fun tokenSecretStored(): Boolean {
        val tables = jdbc.sql(
            "select table_name from information_schema.tables where table_schema = current_schema() and table_type = 'BASE TABLE'",
        ).query(String::class.java).list()
        val scope = "%${StubDomain.TOKEN_CANARY_SCOPE}%"
        val scopeStored = tables.any { table ->
            jdbc.sql("""select exists (select 1 from "${table.replace("\"", "\"\"")}" r where r::text ilike ?)""")
                .params(scope).query(Boolean::class.java).single()
        }
        val addressInTables = listOf("token_log_scan", "token_log_app").filter { it in tables }.any { table ->
            jdbc.sql("select exists (select 1 from $table r where r::text like '%@%')").query(Boolean::class.java).single()
        }
        val addressInEvidence = jdbc.sql(
            "select exists (select 1 from scan_evidence where endpoint like 'activities.list token%' and (response_body::text like '%@%' or request_params::text like '%@%'))",
        ).query(Boolean::class.java).single()
        return scopeStored || addressInTables || addressInEvidence
    }

    /** Alert center spec §4 (ruling 908): every table searched for the canaries Google sends in each alert's data and metadata. */
    private fun alertSecretStored(): Boolean {
        val tables = jdbc.sql(
            "select table_name from information_schema.tables where table_schema = current_schema() and table_type = 'BASE TABLE'",
        ).query(String::class.java).list()
        val needles = listOf(StubDomain.ALERT_CANARY, StubDomain.ALERT_CANARY_EMAIL, StubDomain.ALERT_CANARY_ASSIGNEE).map { "%$it%" }
        val clause = needles.joinToString(" or ") { "r::text ilike ?" }
        return tables.any { table ->
            jdbc.sql("""select exists (select 1 from "${table.replace("\"", "\"\"")}" r where $clause)""")
                .params(needles).query(Boolean::class.java).single()
        }
    }

    private fun groupsSecretStored(): Boolean {
        val tables = jdbc.sql(
            "select table_name from information_schema.tables where table_schema = current_schema() and table_type = 'BASE TABLE'",
        ).query(String::class.java).list()
        val needles = (StubDomain.GROUPS_OUTSIDE_PEOPLE + StubDomain.GROUPS_OUTSIDE_IDS).map { "%$it%" }
        val clause = needles.joinToString(" or ") { "r::text ilike ?" }
        val outsideStored = tables.any { table ->
            jdbc.sql("""select exists (select 1 from "${table.replace("\"", "\"\"")}" r where $clause)""").params(needles).query(Boolean::class.java).single()
        }
        val memberAddressInEvidence = jdbc.sql(
            "select exists (select 1 from scan_evidence where endpoint = 'members.list' and response_body::text like '%@%')",
        ).query(Boolean::class.java).single()
        val memberAddressInScanRow = "groups_audit_scan" in tables &&
            // absent_groups (ruling 994) holds group addresses, organisation data: everything else on the row must hold no address.
            jdbc.sql("select exists (select 1 from groups_audit_scan r where (to_jsonb(r) - 'absent_groups')::text like '%@%')").query(Boolean::class.java).single()
        return outsideStored || memberAddressInEvidence || memberAddressInScanRow
    }

    /** What reached the sender's hand, and the outbox behind it: a dropped message shows here with its reason. */
    @GetMapping("/__e2e/mail")
    fun mailbox(): Map<String, Any?> = mapOf(
        "captured" to mail.sent.mapIndexed { index, (at, email) ->
            mapOf(
                "index" to index, "at" to at.toString(), "to" to email.to, "from" to email.from, "subject" to email.subject,
                "text" to email.text, "html" to email.html, "headers" to email.headers, "view" to "/__e2e/mail/$index.html",
            )
        },
        "outbox" to jdbc.sql(
            """select routine_kind as "routineKind", period_key as "periodKey", recipient, subject, sample, attempts,
                      created_at::text as "createdAt", sent_at::text as "sentAt", last_error as "lastError"
               from agent_message order by created_at""",
        ).query().listOfRows(),
    )

    /** One captured HTML body with its links turned to http, so a person can open it and follow them. */
    @GetMapping("/__e2e/mail/{index}.html", produces = [MediaType.TEXT_HTML_VALUE])
    fun mailHtml(@PathVariable index: Int): ResponseEntity<String> {
        val email = mail.sent.getOrNull(index)?.second ?: return ResponseEntity.notFound().build()
        return ResponseEntity.ok(email.html.replace("https://localhost:", "http://localhost:"))
    }

    /** The routine sweep and the sender, now, at the harness's clock, instead of on their timers. */
    @PostMapping("/__e2e/routines/run")
    fun runRoutines(): Map<String, Any?> {
        val queued = routines.runDue(clock.instant())
        val sent = sender.sendDue()
        return mapOf("clock" to clock.instant().toString(), "queued" to queued, "sent" to sent)
    }

    /**
     * Admin-log poll spec (2026-11-21): the daily read's sweep and then the sender, now, at the harness's clock, instead of on
     * their timers (docs/E2E.md step 17). Each tenant's result, and the poll row as stored.
     */
    @PostMapping("/__e2e/admin-log-poll/run")
    fun runAdminLogPoll(): Map<String, Any?> {
        val results = poller.runDue(clock.instant())
        val sent = sender.sendDue()
        val rows = jdbc.sql(
            """select poll_date::text as "pollDate", base_scan_job_id::text as "baseScanJobId", stored_on::text as "storedOn", unavailable_reason as "unavailableReason",
                      read_from::text as "readFrom", window_end::text as "windowEnd", cardinality(read_events) as "read",
                      unread_events as "unread", not_readable_events as "notReadable" from admin_log_poll""",
        ).query().listOfRows().map { r -> r.mapValues { (_, v) -> (v as? java.sql.Array)?.let { (it.array as Array<*>).toList() } ?: v } }
        return mapOf("clock" to clock.instant().toString(), "results" to results.mapKeys { it.key.toString() }, "sent" to sent, "polls" to rows)
    }

    /**
     * Data transfer spec (2026-11-21) §9: the transfer poll, now, at the harness's clock, instead of on its two-minute timer (docs/E2E.md
     * step 21). How many tenants it read, and every transfer row as stored (codes and dates only).
     */
    @PostMapping("/__e2e/transfers/run")
    fun runTransferPoll(): Map<String, Any?> {
        val read = transferPoller.runDue()
        val rows = jdbc.sql(
            """select proposal_id::text as "proposalId", status, google_transfer_id as "googleTransferId", google_status as "googleStatus",
                      drive_status as "driveStatus", calendar_status as "calendarStatus", include_calendar as "includeCalendar",
                      requested_at::text as "requestedAt", checked_at::text as "checkedAt", next_check_at::text as "nextCheckAt",
                      finished_at::text as "finishedAt" from data_transfer order by created_at""",
        ).query().listOfRows()
        return mapOf("clock" to clock.instant().toString(), "tenantsRead" to read, "transfers" to rows)
    }

    /** Moves the [Clock] bean; see [MutableClock] for what it does and does not move. The default time is past every routine's 07:00. */
    @PostMapping("/__e2e/clock")
    fun moveClock(@RequestParam(required = false) date: LocalDate?, @RequestParam(required = false) time: LocalTime?): Map<String, Any?> {
        val mutable = clock as MutableClock
        if (date == null) mutable.reset() else mutable.moveTo(date.atTime(time ?: LocalTime.of(9, 0)).toInstant(ZoneOffset.UTC))
        return mapOf("clock" to clock.instant().toString(), "movedFromRealTime" to (date != null))
    }
}
