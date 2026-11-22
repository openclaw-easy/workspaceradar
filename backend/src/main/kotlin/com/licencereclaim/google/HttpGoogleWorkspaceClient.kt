package com.licencereclaim.google

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.slf4j.LoggerFactory
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient
import org.springframework.web.util.UriUtils
import java.net.URI
import java.net.URLEncoder
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.format.DateTimeFormatter

/**
 * Receives Google's literal, unparsed response body for every HTTP response this client
 * gets -- success or failure, and once per page on a paginated call. This is separate from
 * the domain objects [GoogleWorkspaceClient] hands back: if the parser below is wrong, the
 * raw body is still there to show it, rather than corroborating the parser's own mistake
 * (Rule 9, "evidence before claims"). [com.licencereclaim.scan.ScanOrchestrator] wires it to
 * [com.licencereclaim.persistence.EvidenceRepository] for every live scan.
 */
fun interface RawResponseRecorder {
    fun record(api: String, endpoint: String, requestParamsJson: String, rawBody: String, httpStatus: Int)
}

/**
 * Talks to the three real Google endpoints this product ever reads from. Read-only: every
 * request is a GET, and [com.licencereclaim.ArchitectureTest] fails the build if that stops
 * being true.
 *
 * [adminBaseUrl] and [licensingBaseUrl] default to the real Google hosts but are constructor
 * parameters -- not hardcoded -- so tests can point them at a local MockWebServer instead.
 * [maxAttempts] and [baseBackoffMs] forward to [GoogleRetry.withBackoff]; tests shrink them
 * to keep retry/backoff tests fast without changing the retry logic itself.
 */
class HttpGoogleWorkspaceClient(
    private val restClient: RestClient,
    private val accessToken: () -> String,
    private val customerId: String,
    private val rawRecorder: RawResponseRecorder = RawResponseRecorder { _, _, _, _, _ -> },
    private val adminBaseUrl: String = DEFAULT_ADMIN_BASE_URL,
    private val licensingBaseUrl: String = DEFAULT_LICENSING_BASE_URL,
    private val maxAttempts: Int = GoogleRetry.DEFAULT_MAX_ATTEMPTS,
    private val baseBackoffMs: Long = GoogleRetry.DEFAULT_BASE_BACKOFF_MS,
    private val maxBackoffMs: Long = GoogleRetry.DEFAULT_MAX_BACKOFF_MS,
    private val maxRetryAfterMs: Long = GoogleRetry.DEFAULT_MAX_RETRY_AFTER_MS,
    /** The clock a future `endTime` is judged against (audit B24); a parameter so tests can fix it. */
    private val now: () -> Instant = Instant::now,
    /** The most pages any one listing may run to ([PageCursor]); a parameter so tests can reach it. */
    private val maxPages: Int = DEFAULT_MAX_PAGES,
    /** The Cloud Identity host of the Policy API (settings audit spec §1.2); a parameter so tests can point it elsewhere. */
    private val cloudIdentityBaseUrl: String = DEFAULT_CLOUD_IDENTITY_BASE_URL,
    /** How the Policy read waits between requests (ruling 373); a parameter so tests measure the waits without serving them. */
    private val sleeper: (Long) -> Unit = Thread::sleep,
    /**
     * Admin-log poll spec (2026-11-21), ruling 883: how long one [getAdminLogEvents] may run before every name not yet asked is
     * unread (`TIME_BUDGET`) without a request. Null (a scan's read): no limit beyond the retries.
     */
    private val adminLogBudget: java.time.Duration? = null,
    /** The Alert Center host (alert center spec 2026-11-21 §2); a parameter so tests can point it elsewhere. */
    private val alertCenterBaseUrl: String = DEFAULT_ALERT_CENTER_BASE_URL,
    /** Groups audit spec §2.3: the Groups Settings API's host; a parameter so tests can point it elsewhere. */
    private val groupsSettingsBaseUrl: String = DEFAULT_GROUPS_SETTINGS_BASE_URL,
) : GoogleWorkspaceClient {
    private val log = LoggerFactory.getLogger(HttpGoogleWorkspaceClient::class.java)

    private val json = ObjectMapper()

    /**
     * Every paged loop below follows `nextPageToken` through one of these (2026-10-10 audit).
     * Nothing stopped a server that repeated a token -- or never stopped handing out new ones --
     * from keeping a scan thread re-reading pages for ever. A repeated token, or more than
     * [maxPages] pages, fails that listing with a [PermanentGoogleException]: a core listing
     * then fails the scan loudly, an optional one is reported unavailable, like any other
     * unreadable response.
     */
    private inner class PageCursor(private val context: String) {
        private val seen = HashSet<String>()
        private var pages = 0

        /** Called once per page read, with that page's token; returns the token to fetch next. */
        fun next(token: String?): String? {
            pages++
            if (token == null) return null
            if (!seen.add(token)) throw PermanentGoogleException("Google $context repeated a nextPageToken; stopped rather than loop")
            if (pages >= maxPages) throw PermanentGoogleException("Google $context ran past $maxPages pages; stopped")
            return token
        }
    }

    override fun listUsers(): List<GoogleUser> {
        val users = mutableListOf<GoogleUser>()
        val cursor = PageCursor("directory.users.list")
        var pageToken: String? = null
        while (true) {
            val url = buildString {
                append("$adminBaseUrl/admin/directory/v1/users?customer=$customerId&maxResults=500&projection=basic")
                append("&fields=${queryValue(USER_FIELDS)}")
                if (pageToken != null) append("&pageToken=${queryValue(pageToken)}")
            }
            val requestParams = requestParamsOf("customer" to customerId, "pageToken" to pageToken)
            val body = fetch("directory", "users.list", requestParams, url)
            val page = parsePage("directory.users.list", body, "users", ::parseUser)
            users += page.items
            pageToken = cursor.next(page.nextPageToken)
            if (pageToken == null) return users
        }
    }

    override fun listLicenceAssignments(): List<LicenceAssignment> {
        val assignments = mutableListOf<LicenceAssignment>()
        for (productId in WORKSPACE_PRODUCT_IDS) {
            val cursor = PageCursor("licensing.licenseAssignments.listForProduct")
            var pageToken: String? = null
            while (true) {
                val url = buildString {
                    append("$licensingBaseUrl/apps/licensing/v1/product/$productId/users?customerId=$customerId&maxResults=100")
                        append("&fields=${queryValue(LICENCE_FIELDS)}")
                    if (pageToken != null) append("&pageToken=${queryValue(pageToken)}")
                }
                val requestParams = requestParamsOf("productId" to productId, "customerId" to customerId, "pageToken" to pageToken)
                val body = fetch("licensing", "licenseAssignments.listForProduct", requestParams, url)
                val page = parsePage("licensing.licenseAssignments.listForProduct", body, "items", ::parseLicenceAssignment)
                assignments += page.items
                pageToken = cursor.next(page.nextPageToken)
                if (pageToken == null) break
            }
        }
        return assignments
    }

    override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport {
        val rows = mutableListOf<UsageReportRow>()
        val cursor = PageCursor("reports.userUsageReport.get")
        var pageToken: String? = null
        val dateStr = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
        val paramsCsv = parameters.joinToString(",")
        var incomplete = false
        while (true) {
            // Only the FIRST page of a date may legitimately 404 ("data not landed yet") --
            // see fetchReportPage's isFirstPage handling (Review Focus 4 / fix round 1, Finding 1).
            val isFirstPage = pageToken == null
            val url = buildString {
                append("$adminBaseUrl/admin/reports/v1/usage/users/all/dates/$dateStr?parameters=$paramsCsv&maxResults=1000")
                if (pageToken != null) append("&pageToken=${queryValue(pageToken)}")
            }
            val requestParams = requestParamsOf("date" to dateStr, "parameters" to paramsCsv, "pageToken" to pageToken)
            when (val reportPage = fetchReportPage(requestParams, url, isFirstPage)) {
                is ReportPage.NotFound -> return UsageReport(date, rows, incomplete)
                is ReportPage.Data -> {
                    val page = parsePage("reports.userUsageReport.get", reportPage.body, "usageReports", ::parseUsageRow)
                    rows += page.items
                    incomplete = incomplete || hasAvailabilityWarning(reportPage.body)
                    pageToken = cursor.next(page.nextPageToken)
                    if (pageToken == null) return UsageReport(date, rows, incomplete)
                }
            }
        }
    }

    /**
     * `GET /usage/users/{userKey}/dates/{date}`, one request and no paging, with the 404 and partial-data handling of the
     * report above. Google's reference lists `parameters` for this method but does not spell out its use with a single
     * user, so an answer naming anyone else, or whose rows cannot be checked, is no answer: its literal body does not reach
     * the evidence, so no figure may come from it, the requested user's included (ruling 111).
     */
    override fun getSingleUserUsageReport(date: LocalDate, parameters: List<String>, userId: String): UsageReport {
        // "all" is Google's word for the whole domain, which is the one thing this method must never ask for.
        require(userId.isNotBlank() && !userId.equals(ALL_USERS, ignoreCase = true)) { "a one-user report names one user" }
        val dateStr = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
        val paramsCsv = parameters.joinToString(",")
        val url = "$adminBaseUrl/admin/reports/v1/usage/users/${UriUtils.encodePathSegment(userId, Charsets.UTF_8)}/dates/$dateStr?parameters=$paramsCsv"
        val requestParams = requestParamsOf("date" to dateStr, "parameters" to paramsCsv, "userId" to userId)
        // Checked once, as the evidence is written; a success ends the retries, so the last check is of the body returned.
        var onlyThisUser = false
        val page = fetchReportPage(requestParams, url, isFirstPage = true) { body ->
            onlyThisUser = isOnlyAbout(userId, body)
            if (onlyThisUser) body else NOT_ONLY_THIS_USER
        }
        return when (page) {
            is ReportPage.NotFound -> UsageReport(date, emptyList())
            is ReportPage.Data -> {
                // Parsed before the check is read: an answer that is not JSON throws, rather than reading as no data.
                val rows = parsePage("reports.userUsageReport.get", page.body, "usageReports", ::parseUsageRow).items
                if (onlyThisUser) UsageReport(date, rows, incomplete = hasAvailabilityWarning(page.body))
                else {
                    // Otherwise indistinguishable from a date not landed, which the caller walks back from: said once, naming nobody.
                    log.warn("reports.userUsageReport.get for one user on {} answered with {} rows not shown to be that user's alone: not kept, read as no data", dateStr, rows.size)
                    UsageReport(date, emptyList())
                }
            }
        }
    }

    /** Whether every row in [body] is [userId]'s. An answer with no rows names nobody. */
    private fun isOnlyAbout(userId: String, body: String): Boolean {
        val root = runCatching { json.readTree(body) }.getOrNull()?.takeIf { it.isObject } ?: return false
        val rows = root["usageReports"] ?: return true
        return rows.isArray && rows.all { it["entity"]?.get("profileId").textOrNull() == userId }
    }

    /**
     * One page of one row. The resolver used to call [getUserUsageReport] for this -- every page
     * of the report, each stored as evidence, for up to six candidate dates -- only to learn
     * whether the date had landed. The page is still recorded: it is what the snapshot date rests on.
     *
     * Asked with the scan's own [parameters] (2026-10-10 audit), so a partial-data warning on
     * any of them -- Gmail or Drive not landed yet while Accounts has -- is seen here, and the
     * resolver can prefer an older date that has fully landed.
     */
    override fun usageAvailability(date: LocalDate, parameters: List<String>): UsageAvailability {
        val dateStr = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
        val paramsCsv = parameters.joinToString(",")
        val url = "$adminBaseUrl/admin/reports/v1/usage/users/all/dates/$dateStr?maxResults=1&parameters=$paramsCsv"
        val requestParams = requestParamsOf("date" to dateStr, "parameters" to paramsCsv, "maxResults" to 1)
        return when (val page = fetchReportPage(requestParams, url, isFirstPage = true)) {
            is ReportPage.NotFound -> UsageAvailability.NONE
            is ReportPage.Data -> UsageReport(
                date,
                parsePage("reports.userUsageReport.get", page.body, "usageReports", ::parseUsageRow).items,
                incomplete = hasAvailabilityWarning(page.body),
            ).availability
        }
    }

    /**
     * One row of [parameters] for [date], asked only to learn whether Google accepts those names (ruling 164). The answer
     * is recorded like every other: it is what the scan's choice of signals rests on. Never throws.
     */
    override fun probeUsageParameters(date: LocalDate, parameters: List<String>): ParameterProbe {
        val dateStr = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
        val paramsCsv = parameters.joinToString(",")
        val url = "$adminBaseUrl/admin/reports/v1/usage/users/all/dates/$dateStr?maxResults=1&parameters=$paramsCsv"
        val requestParams = requestParamsOf("date" to dateStr, "parameters" to paramsCsv, "maxResults" to 1, "purpose" to "optional-parameters")
        return try {
            GoogleRetry.withBackoff(maxAttempts, baseBackoffMs, maxBackoffMs, maxRetryAfterMs) {
                val raw = performGet(url)
                recordRaw("reports", "userUsageReport.get", requestParams, raw)
                when {
                    raw.status in 200..299 -> if (answeredFor(raw.body)) ParameterProbe.ACCEPTED else ParameterProbe.NOT_LANDED
                    raw.status == 404 || isNotYetAvailable(raw) -> ParameterProbe.NOT_LANDED
                    isRetryable(raw) ->
                        throw RetryableGoogleException("Google reports.userUsageReport.get probe returned ${raw.status}", retryAfterMs = raw.retryAfterMs)
                    raw.status == 400 -> ParameterProbe.REJECTED
                    else -> ParameterProbe.UNAVAILABLE
                }
            }
        } catch (e: RetryableGoogleException) {
            ParameterProbe.UNAVAILABLE
        }
    }

    /** A 200 that answers for the parameters: rows, or no rows and no word that the date has not landed. */
    private fun answeredFor(body: String): Boolean {
        val root = runCatching { json.readTree(body) }.getOrNull()?.takeIf { it.isObject } ?: return false
        val rows = root["usageReports"]
        return (rows != null && rows.isArray && rows.size() > 0) || !hasAvailabilityWarning(body)
    }

    override fun listAiAddOnAssignments(): AiAddOnListing =
        try {
            val assignments = mutableListOf<LicenceAssignment>()
            for (productId in AI_ADD_ON_PRODUCT_IDS) {
                val cursor = PageCursor("licensing.aiAddOns.listForProduct")
                var pageToken: String? = null
                while (true) {
                    val url = buildString {
                        append("$licensingBaseUrl/apps/licensing/v1/product/$productId/users?customerId=$customerId&maxResults=100")
                        append("&fields=${queryValue(LICENCE_FIELDS)}")
                        if (pageToken != null) append("&pageToken=${queryValue(pageToken)}")
                    }
                    val requestParams = requestParamsOf("productId" to productId, "customerId" to customerId, "pageToken" to pageToken)
                    val body = when (val r = fetchOptional("licensing", "aiAddOns.listForProduct", requestParams, url)) {
                        is Optional.Unavailable -> return AiAddOnListing(emptyList(), fetched = false, unavailableReason = r.reason)
                        is Optional.Body -> r.body
                    }
                    val page = parsePage("licensing.aiAddOns.listForProduct", body, "items", ::parseLicenceAssignment)
                    assignments += page.items
                    pageToken = cursor.next(page.nextPageToken)
                    if (pageToken == null) break
                }
            }
            AiAddOnListing(assignments, fetched = true)
        } catch (e: RetryableGoogleException) {
            AiAddOnListing(emptyList(), fetched = false, unavailableReason = "TRANSIENT_ERROR")
        } catch (e: PermanentGoogleException) {
            AiAddOnListing(emptyList(), fetched = false, unavailableReason = "UNREADABLE_RESPONSE")
        }

    /**
     * Each product on its own (ruling 176): a per-product answer (400, 404, 403, a body that cannot be read) leaves that
     * product unread or not readable and the rest are still read. A transient failure is Licensing's, not one product's
     * (ruling 193): once one product has spent its retries, every product after it is unread without asking Google, so an
     * outage costs one retry budget, as the AI listing's does, not twelve.
     */
    override fun listAddOnAssignments(): AddOnListing {
        val assignments = mutableListOf<LicenceAssignment>()
        val read = linkedMapOf<String, AddOnRead>()
        val reasons = linkedMapOf<String, String>()
        var outage = false
        for (productId in AddOnProducts.IDS) {
            val outcome = if (outage) AddOnProductRead.Failed(AddOnRead.UNREAD, "TRANSIENT_ERROR") else try {
                listAddOnProduct(productId)
            } catch (e: RetryableGoogleException) {
                outage = true
                AddOnProductRead.Failed(AddOnRead.UNREAD, "TRANSIENT_ERROR")
            } catch (e: PermanentGoogleException) {
                AddOnProductRead.Failed(AddOnRead.UNREAD, "UNREADABLE_RESPONSE")
            }
            when (outcome) {
                is AddOnProductRead.Read -> { assignments += outcome.items; read[productId] = AddOnRead.READ }
                is AddOnProductRead.Failed -> { read[productId] = outcome.read; reasons[productId] = outcome.reason }
            }
        }
        return AddOnListing(assignments, read, reasons)
    }

    private sealed interface AddOnProductRead {
        data class Read(val items: List<LicenceAssignment>) : AddOnProductRead
        data class Failed(val read: AddOnRead, val reason: String) : AddOnProductRead
    }

    /**
     * One product, every page or nothing: a page that cannot be read discards the pages before it. Only a 400 or 404 on the
     * first page says the domain most likely has no such product; after a page was read the product exists, so it is unread.
     */
    private fun listAddOnProduct(productId: String): AddOnProductRead {
        val items = mutableListOf<LicenceAssignment>()
        val cursor = PageCursor("licensing.addOns.listForProduct")
        var pageToken: String? = null
        while (true) {
            val url = buildString {
                append("$licensingBaseUrl/apps/licensing/v1/product/${UriUtils.encodePathSegment(productId, Charsets.UTF_8)}/users?customerId=$customerId&maxResults=100")
                append("&fields=${queryValue(LICENCE_FIELDS)}")
                if (pageToken != null) append("&pageToken=${queryValue(pageToken)}")
            }
            val requestParams = requestParamsOf("productId" to productId, "customerId" to customerId, "pageToken" to pageToken)
            val body = when (val r = fetchOptional("licensing", "addOns.listForProduct", requestParams, url)) {
                is Optional.Unavailable -> {
                    val firstPage = pageToken == null
                    return AddOnProductRead.Failed(if (firstPage && r.reason in NOT_READABLE_FOR_DOMAIN) AddOnRead.NOT_READABLE else AddOnRead.UNREAD, r.reason)
                }
                is Optional.Body -> r.body
            }
            val page = parsePage("licensing.addOns.listForProduct", body, "items", ::parseLicenceAssignment)
            // Ruling T9: a real answer names the product asked; a stray row is never an add-on line.
            items += page.items.filter { it.productId == productId }
            pageToken = cursor.next(page.nextPageToken)
            if (pageToken == null) return AddOnProductRead.Read(items)
        }
    }

    /**
     * Spec 2026-11-19 (admin log) §1.2: each name on its own, from its group's start, up to now (no `endTime`). The ruling 193
     * pattern: a 401 or 403 means the scope is not granted, so every remaining name is unread without a request; the first
     * name that spends its retries makes every later one unread without a request; a 400 or 404 on a first page is not
     * readable; anything else leaves that name unread and the rest are still read.
     */
    override fun getAdminLogEvents(since: Map<AdminLogGroup, Instant>): AdminLogListing {
        val events = mutableListOf<AdminLogEvent>()
        val read = linkedMapOf<String, AdminLogRead>()
        val reasons = linkedMapOf<String, String>()
        var stop: String? = null
        val deadline = adminLogBudget?.let { now().plus(it) }
        for (spec in AdminLogEvents.ALL) {
            val start = since[spec.group]
            if (stop == null && deadline != null && now().isAfter(deadline)) stop = TIME_BUDGET
            val stopped = stop
            val outcome = when {
                stopped != null -> AdminLogNameRead.Failed(AdminLogRead.UNREAD, stopped)
                start == null -> AdminLogNameRead.Failed(AdminLogRead.UNREAD, "NO_WINDOW")
                else -> try {
                    listAdminLogName(spec, start, deadline)
                } catch (e: RetryableGoogleException) {
                    stop = "TRANSIENT_ERROR"
                    AdminLogNameRead.Failed(AdminLogRead.UNREAD, "TRANSIENT_ERROR")
                } catch (e: PermanentGoogleException) {
                    AdminLogNameRead.Failed(AdminLogRead.UNREAD, "UNREADABLE_RESPONSE")
                }
            }
            when (outcome) {
                is AdminLogNameRead.Read -> { events += outcome.events; read[spec.name] = AdminLogRead.READ }
                is AdminLogNameRead.Failed -> {
                    read[spec.name] = outcome.read
                    reasons[spec.name] = outcome.reason
                    if (outcome.reason == "PERMISSION_DENIED") stop = "PERMISSION_DENIED"
                    if (outcome.reason == TIME_BUDGET) stop = TIME_BUDGET
                }
            }
        }
        return AdminLogListing(events, read, reasons)
    }

    private sealed interface AdminLogNameRead {
        data class Read(val events: List<AdminLogEvent>) : AdminLogNameRead
        data class Failed(val read: AdminLogRead, val reason: String) : AdminLogNameRead
    }

    /** One name, every page or nothing: more than [MAX_ADMIN_LOG_PAGES] pages is `TOO_MANY_EVENTS`, since Google states no order. */
    private fun listAdminLogName(spec: AdminLogEventSpec, start: Instant, deadline: Instant? = null): AdminLogNameRead {
        val out = mutableListOf<AdminLogEvent>()
        // Spec 2026-11-20 §4.1: the name's own log; the admin names' endpoint is unchanged ("activities.list admin {name}").
        val endpoint = "activities.list ${spec.application.path} ${spec.name}"
        val cursor = PageCursor("reports.$endpoint")
        val startTime = start.truncatedTo(ChronoUnit.SECONDS).toString()
        var pageToken: String? = null
        var pages = 0
        while (true) {
            // Ruling 895: the budget is checked before every page too, so one long name cannot run far past it. A name cut short
            // is unread as a whole (spec 2026-11-19 §1.2), and the names after it are unread without a request.
            if (pageToken != null && deadline != null && now().isAfter(deadline)) return AdminLogNameRead.Failed(AdminLogRead.UNREAD, TIME_BUDGET)
            val url = buildString {
                append("$adminBaseUrl/admin/reports/v1/activity/users/all/applications/${spec.application.path}")
                append("?eventName=${queryValue(spec.name)}&startTime=${queryValue(startTime)}&maxResults=1000")
                append("&fields=${queryValue(ADMIN_LOG_FIELDS)}")
                if (pageToken != null) append("&pageToken=${queryValue(pageToken)}")
            }
            val requestParams = requestParamsOf("eventName" to spec.name, "startTime" to startTime, "pageToken" to pageToken)
            val body = when (val r = fetchOptional("reports", endpoint, requestParams, url) { AdminLogEvidence.rebuild(it, spec) }) {
                is Optional.Unavailable ->
                    // The same answer as a product the domain does not have: only a first page's 400/404 says anything about the name.
                    return AdminLogNameRead.Failed(
                        if (pageToken == null && r.reason in NOT_READABLE_FOR_DOMAIN) AdminLogRead.NOT_READABLE else AdminLogRead.UNREAD, r.reason,
                    )
                is Optional.Body -> r.body
            }
            // A 200 that is not a JSON object (`null`, `[]`, nothing) says nothing about the name: unknown, never "none".
            if (!runCatching { json.readTree(body).isObject }.getOrDefault(false)) {
                return AdminLogNameRead.Failed(AdminLogRead.UNREAD, "UNREADABLE_RESPONSE")
            }
            val page = parsePage("reports.$endpoint", body, "items") { parseAdminLogItem(it, spec) }
            out += page.items.flatten()
            pages++
            pageToken = cursor.next(page.nextPageToken)
            if (pageToken == null) return AdminLogNameRead.Read(out)
            if (pages >= MAX_ADMIN_LOG_PAGES) return AdminLogNameRead.Failed(AdminLogRead.UNREAD, "TOO_MANY_EVENTS")
        }
    }

    /** Rulings 201 and 202: only events of the requested name, indexed among themselves; a time that cannot be read fails the page. */
    private fun parseAdminLogItem(node: JsonNode, spec: AdminLogEventSpec): List<AdminLogEvent> {
        val id = node["id"]
        val at = AdminLogParameters.time(id?.get("time").textOrNull())
            ?: throw PermanentGoogleException("an admin log item without a readable id.time")
        val qualifier = id?.get("uniqueQualifier").textOrNull() ?: ""
        val actor = node["actor"]
        val actorEmail = actor?.get("email").textOrNull()?.trim()?.lowercase()
        val callerType = actor?.get("callerType").textOrNull()
        val matching = node["events"]?.takeIf { it.isArray }?.filter { it["name"].textOrNull() == spec.name }.orEmpty()
        return matching.mapIndexed { index, event ->
            val params = AdminLogEvidence.parameters(event)
            fun address(name: String) = params.firstOrNull { it.name == name }?.value?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            AdminLogEvent(
                key = "$at|$qualifier|${spec.name}|$index",
                name = spec.name, group = spec.group, at = at,
                actorEmail = actorEmail, actorCallerType = callerType,
                // Spec 2026-11-20 §4.1: the account the event is about; with no target parameter, the actor (gov_attack_warning).
                // A login warning whose parameter is absent names its actor too (§10 check 6: Google may use either); an admin
                // change without its target names nobody, since its actor is the admin who made it.
                userEmail = if (spec.application == LogApplication.LOGIN) spec.targetParameter?.let(::address) ?: actorEmail
                else spec.targetParameter?.let(::address) ?: actorEmail.takeIf { spec.targetParameter == null },
                destinationUserEmail = address("DESTINATION_USER_EMAIL"),
                renamedTo = if (spec.name == AdminLogEvents.RENAME_USER) address("NEW_VALUE") else null,
                details = AdminLogParameters.details(spec.name, params),
            )
        }
    }

    /**
     * Spec 2026-11-20 §1.1: each admin's `login_success` events from [start], one listing per admin, at most [MAX_SIGN_IN_PAGES]
     * pages. No `ipAddress`, no `actor`; the evidence keeps each event's time and method only ([SignInMethodEvidence.rebuild]).
     * The ruling 193 pattern: a 404 or 400 is that admin's; a 401/403, or one admin spending the retry budget, makes every
     * admin after it unread without a request.
     */
    override fun getSignInMethods(userEmails: List<String>, start: Instant): SignInMethodListing {
        val startTime = start.truncatedTo(ChronoUnit.SECONDS).toString()
        val out = linkedMapOf<String, SignInMethods>()
        var stopped = false
        for (email in userEmails.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()) {
            if (stopped) { out[email] = SignInMethods.UNREAD; continue }
            out[email] = try {
                when (val r = listSignIns(email, startTime)) {
                    is SignInRead.Read -> r.methods
                    is SignInRead.Stop -> { stopped = true; SignInMethods.UNREAD }
                    SignInRead.Unread -> SignInMethods.UNREAD
                }
            } catch (e: RetryableGoogleException) {
                stopped = true
                SignInMethods.UNREAD
            } catch (e: PermanentGoogleException) {
                SignInMethods.UNREAD
            }
        }
        return SignInMethodListing(out, null)
    }

    private sealed interface SignInRead {
        data class Read(val methods: SignInMethods) : SignInRead
        data object Unread : SignInRead
        data object Stop : SignInRead
    }

    private fun listSignIns(email: String, startTime: String): SignInRead {
        val endpoint = "activities.list login ${SignInMethodEvidence.EVENT}"
        val cursor = PageCursor("reports.$endpoint")
        val methods = linkedSetOf<String>()
        var phoneAt: Instant? = null
        var pageToken: String? = null
        var pages = 0
        while (true) {
            val url = buildString {
                append("$adminBaseUrl/admin/reports/v1/activity/users/${UriUtils.encodePathSegment(email, Charsets.UTF_8)}/applications/login")
                append("?eventName=${SignInMethodEvidence.EVENT}&startTime=${queryValue(startTime)}&maxResults=1000")
                append("&fields=${queryValue(SIGN_IN_FIELDS)}")
                if (pageToken != null) append("&pageToken=${queryValue(pageToken)}")
            }
            val requestParams = requestParamsOf("userKey" to email, "eventName" to SignInMethodEvidence.EVENT, "startTime" to startTime, "pageToken" to pageToken)
            val body = when (val r = fetchOptional("reports", endpoint, requestParams, url, redactForRecord = SignInMethodEvidence::rebuild)) {
                is Optional.Unavailable -> return if (r.reason == "PERMISSION_DENIED") SignInRead.Stop else SignInRead.Unread
                is Optional.Body -> r.body
            }
            val root = runCatching { json.readTree(body) }.getOrNull()?.takeIf { it.isObject } ?: return SignInRead.Unread
            for ((at, seen) in SignInMethodEvidence.signIns(root)) {
                methods += seen
                if (at != null && seen.any { it in SignInMethodEvidence.PHONE_METHODS }) phoneAt = maxOf(phoneAt ?: at, at)
            }
            pages++
            pageToken = cursor.next(root["nextPageToken"].textOrNull())
            if (pageToken == null) return SignInRead.Read(SignInMethods(SignInState.READ, methods, phoneAt))
            // Ruling 406: past the pages read, a method seen still counts and nothing is claimed absent.
            if (pages >= MAX_SIGN_IN_PAGES) return SignInRead.Read(SignInMethods(SignInState.PARTIAL, methods, phoneAt))
        }
    }

    /**
     * Spec 2026-11-20 §2.1, ruling 410: one `users.get` per super admin with the mask `id,recoveryEmail,recoveryPhone`; the
     * `users` listing's mask is never widened. The answer is reduced to presence here: the recorder receives
     * [RecoveryEvidence.rebuild]'s `[present]`/`[absent]` body (any other status, [RecoveryEvidence.errorBody]), and the parse
     * returns booleans. Nothing here logs a body or puts one in an exception. A 404 or 400 is that user's; a 401/403, or a spent
     * retry budget, or any [PermanentGoogleException], makes every user after it unread without a request; nothing is thrown.
     */
    override fun getRecoveryPresence(userIds: List<String>): RecoveryListing {
        val out = linkedMapOf<String, RecoveryPresence>()
        var stopped = false
        for (id in userIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()) {
            if (stopped) { out[id] = RecoveryPresence.UNREAD; continue }
            val url = "$adminBaseUrl/admin/directory/v1/users/${UriUtils.encodePathSegment(id, Charsets.UTF_8)}?fields=${queryValue(RECOVERY_FIELDS)}"
            val requestParams = requestParamsOf("userKey" to id, "fields" to RECOVERY_FIELDS)
            out[id] = try {
                GoogleRetry.withBackoff(maxAttempts, baseBackoffMs, maxBackoffMs, maxRetryAfterMs) {
                    val raw = performGet(url)
                    val ok = raw.status in 200..299
                    rawRecorder.record(
                        "directory", "users.get recovery", json.writeValueAsString(requestParams),
                        if (ok) RecoveryEvidence.rebuild(raw.body) else RecoveryEvidence.errorBody(raw.body), raw.status,
                    )
                    when {
                        ok -> RecoveryEvidence.presence(raw.body, id)
                        isRetryable(raw) -> throw RetryableGoogleException("Google directory.users.get recovery returned ${raw.status}", retryAfterMs = raw.retryAfterMs)
                        raw.status == 401 || raw.status == 403 -> { stopped = true; RecoveryPresence.UNREAD }
                        else -> RecoveryPresence.UNREAD
                    }
                }
            } catch (e: RetryableGoogleException) {
                stopped = true
                RecoveryPresence.UNREAD
            } catch (e: PermanentGoogleException) {
                // Ruling 486: never thrown out of here (a refused token, an unreadable answer), so the stage keeps the sign-ins it
                // already read. Every user after it is unread without a request, as after a 403.
                stopped = true
                RecoveryPresence.UNREAD
            }
        }
        return RecoveryListing(out, null)
    }

    /**
     * One user at a time (audit B9): `users/{email}`, following that user's own pages. The
     * domain-wide `users/all` read this replaced returned every Gemini event anyone made -- since
     * January 2025 every Business user has Gemini -- and stored every page as evidence. Events are
     * credited to the holder asked about, so an actor email Google leaves out loses nothing.
     *
     * **A holder Google cannot find is unread on their own** (2026-10-10 audit). A 404 or 400 on
     * one holder's log -- renamed or deleted since the licence listing -- used to make the whole
     * result unread, so every other holder went unjudged too. That holder now goes into
     * [GeminiActivity.unavailableUsers], with nothing kept from any page of theirs already read,
     * and the rest are still read. A refused permission or a transient failure is the domain's,
     * not one user's, and still makes the whole result unread.
     */
    override fun getGeminiActivity(start: Instant, end: Instant, userEmails: Collection<String>): GeminiActivity {
        fun unavailable(reason: String) =
            GeminiActivity(emptyMap(), fetched = false, windowStart = start, windowEnd = end, unavailableReason = reason)
        // A future endTime is never sent (audit B24): the window ends at the end of today, and
        // Google defaults a missing endTime to the time of the request, which is the same window.
        val sentEnd = end.takeUnless { it.isAfter(now()) }
        val endParam = sentEnd?.let { "&endTime=$it" } ?: ""
        return try {
            val byUser = mutableMapOf<String, GeminiUserActivity>()
            val unreadUsers = mutableSetOf<String>()
            holders@ for (email in userEmails.map { it.lowercase() }.distinct()) {
                var count = 0
                var latest: Instant? = null
                val cursor = PageCursor("reports.activities.list gemini_in_workspace_apps")
                var pageToken: String? = null
                while (true) {
                    val url = buildString {
                        append("$adminBaseUrl/admin/reports/v1/activity/users/${queryValue(email)}/applications/gemini_in_workspace_apps")
                        append("?startTime=$start$endParam&maxResults=1000&fields=${queryValue(GEMINI_ACTIVITY_FIELDS)}")
                        if (pageToken != null) append("&pageToken=${queryValue(pageToken)}")
                    }
                    val requestParams = requestParamsOf(
                        "userKey" to email, "startTime" to start.toString(), "endTime" to sentEnd?.toString(), "pageToken" to pageToken,
                    )
                    // A page that cannot be read never leaves a partial log behind as "fetched": that
                    // would turn it into confident "no activity" verdicts. This holder's 404/400 is
                    // theirs alone; any other refusal is the whole result's.
                    val body = when (val r = fetchOptional("reports", "activities.list gemini_in_workspace_apps", requestParams, url)) {
                        is Optional.Unavailable ->
                            if (r.reason in PER_USER_UNAVAILABLE) {
                                unreadUsers += email
                                continue@holders
                            } else {
                                return unavailable(r.reason)
                            }
                        is Optional.Body -> r.body
                    }
                    val page = parsePage("reports.activities.list", body, "items", ::parseActivityItem)
                    for (item in page.items) {
                        count += item.eventCount
                        latest = maxOf(latest ?: item.time, item.time)
                    }
                    pageToken = cursor.next(page.nextPageToken)
                    if (pageToken == null) break
                }
                if (count > 0) byUser[email] = GeminiUserActivity(count, latest!!)
            }
            GeminiActivity(byUser, fetched = true, windowStart = start, windowEnd = end, unavailableUsers = unreadUsers)
        } catch (e: RetryableGoogleException) {
            unavailable("TRANSIENT_ERROR")
        } catch (e: PermanentGoogleException) {
            unavailable("UNREADABLE_RESPONSE")
        }
    }

    override fun getMailForwardingEvents(start: Instant, end: Instant): ForwardingActivity {
        fun unavailable(reason: String) = ForwardingActivity.unavailable(start, end, reason)
        val sentEnd = end.takeUnless { it.isAfter(now()) }
        val endParam = sentEnd?.let { "&endTime=$it" } ?: ""
        return try {
            val events = mutableListOf<ForwardingEvent>()
            val cursor = PageCursor("reports.activities.list login")
            var pageToken: String? = null
            while (true) {
                val url = buildString {
                    append("$adminBaseUrl/admin/reports/v1/activity/users/all/applications/login")
                    append("?eventName=$FORWARDING_EVENT&startTime=$start$endParam&maxResults=1000")
                    append("&fields=${queryValue(FORWARDING_FIELDS)}")
                    if (pageToken != null) append("&pageToken=${queryValue(pageToken)}")
                }
                val requestParams = requestParamsOf(
                    "eventName" to FORWARDING_EVENT, "startTime" to start.toString(), "endTime" to sentEnd?.toString(),
                    "pageToken" to pageToken,
                )
                // The outside address belongs to someone who is not the customer's user: its local
                // part is blanked before the raw response is kept, so the evidence holds the domain
                // the finding names and nothing more.
                val body = when (val r = fetchOptional("reports", "activities.list login $FORWARDING_EVENT", requestParams, url, redactForRecord = ::redactForwardingAddresses)) {
                    is Optional.Unavailable -> return unavailable(r.reason)
                    is Optional.Body -> r.body
                }
                val page = parsePage("reports.activities.list", body, "items", ::parseForwardingItem)
                events += page.items.flatten()
                pageToken = cursor.next(page.nextPageToken)
                if (pageToken == null) break
            }
            ForwardingActivity(events, fetched = true, windowStart = start, windowEnd = end)
        } catch (e: RetryableGoogleException) {
            unavailable("TRANSIENT_ERROR")
        } catch (e: PermanentGoogleException) {
            unavailable("UNREADABLE_RESPONSE")
        }
    }

    override fun getCustomerStorage(date: LocalDate): CustomerStorage {
        val url = "$adminBaseUrl/admin/reports/v1/usage/dates/$date?parameters=${queryValue(STORAGE_PARAMETERS)}"
        return try {
            val body = when (val r = fetchOptional("reports", "customerUsageReports.get accounts", requestParamsOf("date" to date.toString()), url)) {
                is Optional.Unavailable -> return CustomerStorage(false, date, null, null, r.reason)
                is Optional.Body -> r.body
            }
            val root = json.readTree(body)
            val params = root["usageReports"]?.firstOrNull()?.get("parameters")
                ?: return CustomerStorage(false, date, null, null, "NO_REPORT_DATA")
            fun long(name: String): Long? = params.firstOrNull { it["name"].textOrNull() == name }
                ?.get("intValue")?.takeIf { !it.isNull }?.asText()?.toLongOrNull()
            val used = long("accounts:used_quota_in_mb") ?: return CustomerStorage(false, date, null, null, "NO_REPORT_DATA")
            // Google documents a negative total for some Business customers: that is no figure, and it must not cost the used one.
            CustomerStorage(true, date, used, long("accounts:total_quota_in_mb")?.takeIf { it >= 0 })
        } catch (e: RetryableGoogleException) {
            CustomerStorage(false, date, null, null, "TRANSIENT_ERROR")
        } catch (e: PermanentGoogleException) {
            CustomerStorage(false, date, null, null, "UNREADABLE_RESPONSE")
        } catch (e: com.fasterxml.jackson.core.JsonProcessingException) {
            CustomerStorage(false, date, null, null, "UNREADABLE_RESPONSE")
        }
    }

    /**
     * Spec 2026-11-20 §6: the three storage bands, on their own request. A band Google leaves out is unknown; none of the three is
     * no data for the date (the stage walks back). 400 or 404 is not readable; a refusal, an outage or an odd body is unread.
     */
    override fun getCustomerStorageBands(date: LocalDate): StorageBands =
        when (val r = readCustomerReport(date, BAND_PARAMETERS, "customerUsageReports.get accounts storage bands")) {
            is CustomerRead.Failed -> StorageBands.unavailable(r.reason, if (r.notReadable) ReadState.NOT_READABLE else ReadState.UNREAD, date)
            is CustomerRead.Params -> {
                fun band(name: String): Int? = r.params.firstOrNull { it["name"].textOrNull() == name }
                    ?.get("intValue")?.takeIf { !it.isNull }?.asText()?.trim()?.toIntOrNull()?.takeIf { it >= 0 }
                val (lt50, mid, ge80) = BAND_PARAMETERS.map(::band)
                if (lt50 == null && mid == null && ge80 == null) StorageBands.unavailable(NO_REPORT_DATA, date = date)
                else StorageBands(ReadState.READ, date, lt50, mid, ge80, null)
            }
        }

    /**
     * Spec 2026-11-20 §7, parsed defensively: no live payload has been seen. An entry counts when it has a non-negative whole
     * `num_users` (a number or a numeric string); its name is `client_name`, else `app_name`, cut to 200 characters, or null.
     * The parameter absent, not a list, or a list with entries none of which counts, is [AppsState.UNREADABLE], never "no
     * apps"; only a present, empty list is [AppsState.NONE_LISTED]. Google's client id is never read into the result.
     */
    override fun getAuthorizedApps(date: LocalDate): AuthorizedApps =
        when (val r = readCustomerReport(date, listOf(AUTHORIZED_APPS_PARAMETER), "customerUsageReports.get accounts authorized_apps")) {
            is CustomerRead.Failed -> AuthorizedApps.unavailable(
                r.reason,
                when {
                    r.notReadable -> AppsState.NOT_READABLE
                    r.reason == UNREADABLE_RESPONSE -> AppsState.UNREADABLE
                    else -> AppsState.UNREAD
                },
                date,
            )
            is CustomerRead.Params -> parseAuthorizedApps(date, r.params)
        }

    private fun parseAuthorizedApps(date: LocalDate, params: JsonNode): AuthorizedApps {
        val parameter = params.firstOrNull { it["name"].textOrNull() == AUTHORIZED_APPS_PARAMETER }
            ?: return AuthorizedApps.unavailable("PARAMETER_ABSENT", AppsState.UNREADABLE, date)
        val list = parameter["msgValue"]?.takeIf { it.isArray }
            ?: return AuthorizedApps.unavailable("NOT_A_LIST", AppsState.UNREADABLE, date)
        if (list.isEmpty) return AuthorizedApps(AppsState.NONE_LISTED, date, emptyList(), false, null)
        val apps = list.mapNotNull { entry ->
            if (!entry.isObject) return@mapNotNull null
            val users = wholeCount(entry["num_users"]) ?: return@mapNotNull null
            val name = (entry["client_name"].textOrNull() ?: entry["app_name"].textOrNull())?.trim()?.takeIf { it.isNotEmpty() }
            AuthorizedApp(name?.let(::cutName), users)
        }
        if (apps.isEmpty()) return AuthorizedApps.unavailable("NO_COUNTABLE_ENTRY", AppsState.UNREADABLE, date)
        val sorted = apps.sortedByDescending { it.users }
        return AuthorizedApps(AppsState.READ, date, sorted.take(AuthorizedApps.MAX_APPS), sorted.size > AuthorizedApps.MAX_APPS, null)
    }

    /** A non-negative whole number, sent as a JSON number or a string of digits; anything else is no count. */
    private fun wholeCount(node: JsonNode?): Int? = when {
        node == null || node.isNull -> null
        node.isIntegralNumber -> node.takeIf { it.canConvertToInt() }?.intValue()?.takeIf { it >= 0 }
        node.isTextual -> node.asText().trim().takeIf { it.matches(DIGITS) }?.toIntOrNull()
        else -> null
    }

    /** At most [AuthorizedApps.MAX_NAME] characters, never splitting a surrogate pair. */
    private fun cutName(name: String): String {
        if (name.length <= AuthorizedApps.MAX_NAME) return name
        val end = if (Character.isHighSurrogate(name[AuthorizedApps.MAX_NAME - 1])) AuthorizedApps.MAX_NAME - 1 else AuthorizedApps.MAX_NAME
        return name.substring(0, end)
    }

    /** A customer-report read: the first report's `parameters` list, or why there is none. */
    private sealed interface CustomerRead {
        data class Params(val params: JsonNode) : CustomerRead
        /** [notReadable]: Google answered 400 or 404, most likely because it does not offer these names to this domain. */
        data class Failed(val notReadable: Boolean, val reason: String) : CustomerRead
    }

    /**
     * `GET /usage/dates/{date}?parameters=…`, recorded raw like every customer report read. A 400 saying the date is not yet
     * available, a 200 with no report, or a report with no parameter list, is [NO_REPORT_DATA] (the caller walks back). Never throws.
     */
    private fun readCustomerReport(date: LocalDate, parameters: List<String>, endpoint: String): CustomerRead {
        val paramsCsv = parameters.joinToString(",")
        val url = "$adminBaseUrl/admin/reports/v1/usage/dates/$date?parameters=${queryValue(paramsCsv)}"
        val requestParams = requestParamsOf("date" to date.toString(), "parameters" to paramsCsv)
        return try {
            val answer = GoogleRetry.withBackoff(maxAttempts, baseBackoffMs, maxBackoffMs, maxRetryAfterMs) {
                val raw = performGet(url)
                recordRaw("reports", endpoint, requestParams, raw)
                when {
                    raw.status in 200..299 -> Optional.Body(raw.body)
                    isNotYetAvailable(raw) -> Optional.Unavailable(NO_REPORT_DATA)
                    isRetryable(raw) -> throw RetryableGoogleException("Google reports.$endpoint returned ${raw.status}", retryAfterMs = raw.retryAfterMs)
                    raw.status == 401 || raw.status == 403 -> Optional.Unavailable("PERMISSION_DENIED")
                    else -> Optional.Unavailable("HTTP_${raw.status}")
                }
            }
            val body = when (answer) {
                is Optional.Unavailable -> return CustomerRead.Failed(answer.reason in NOT_READABLE_FOR_DOMAIN, answer.reason)
                is Optional.Body -> answer.body
            }
            val root = runCatching { json.readTree(body) }.getOrNull()?.takeIf { it.isObject }
                ?: return CustomerRead.Failed(false, UNREADABLE_RESPONSE)
            val report = root["usageReports"]?.takeIf { it.isArray && !it.isEmpty }?.get(0)
                ?: return CustomerRead.Failed(false, NO_REPORT_DATA)
            val params = report["parameters"]?.takeIf { it.isArray } ?: return CustomerRead.Failed(false, NO_REPORT_DATA)
            CustomerRead.Params(params)
        } catch (e: RetryableGoogleException) {
            CustomerRead.Failed(false, "TRANSIENT_ERROR")
        }
    }

    override fun hasVaultActivity(start: Instant, end: Instant): Boolean? {
        val sentEnd = end.takeUnless { it.isAfter(now()) }
        val url = buildString {
            append("$adminBaseUrl/admin/reports/v1/activity/users/all/applications/vault")
            append("?startTime=$start${sentEnd?.let { "&endTime=$it" } ?: ""}&maxResults=1&fields=${queryValue("items(id/time)")}")
        }
        return try {
            val body = when (val r = fetchOptional("reports", "activities.list vault", requestParamsOf("startTime" to start.toString(), "endTime" to sentEnd?.toString()), url)) {
                is Optional.Unavailable -> return null
                is Optional.Body -> r.body
            }
            val items = json.readTree(body)["items"]
            items != null && items.isArray && items.size() > 0
        } catch (e: RetryableGoogleException) {
            null
        } catch (e: PermanentGoogleException) {
            null
        } catch (e: com.fasterxml.jackson.core.JsonProcessingException) {
            null
        }
    }

    private fun parseForwardingItem(node: JsonNode): List<ForwardingEvent> {
        val actor = node["actor"]?.get("email").textOrNull()?.lowercase() ?: return emptyList()
        val time = Instant.parse(node["id"]["time"].asText())
        return node["events"]?.filter { it["name"].textOrNull() == FORWARDING_EVENT }.orEmpty().mapNotNull { event ->
            val address = event["parameters"]?.firstOrNull { it["name"].textOrNull() == FORWARDING_PARAMETER }?.get("value").textOrNull()
            val domain = address?.substringAfterLast('@', "")?.lowercase()?.trim()?.takeIf { it.isNotEmpty() }
            domain?.let { ForwardingEvent(actor, it, time) }
        }
    }

    /** Keeps the domain of every forwarding destination in a raw body and blanks the rest. */
    private fun redactForwardingAddresses(body: String): String {
        val root = try { json.readTree(body) } catch (e: Exception) { return body }
        root["items"]?.forEach { item ->
            item["events"]?.forEach { event ->
                event["parameters"]?.forEach { p ->
                    if (p["name"].textOrNull() == FORWARDING_PARAMETER && p is com.fasterxml.jackson.databind.node.ObjectNode) {
                        val domain = p["value"].textOrNull()?.substringAfterLast('@', "") ?: ""
                        p.replace("value", com.fasterxml.jackson.databind.node.TextNode.valueOf(if (domain.isEmpty()) "***" else "***@$domain"))
                    }
                }
            }
        }
        return json.writeValueAsString(root)
    }

    /** A read the product can do without. 2xx is a body; 429/5xx/quota-403 is retried; any other status
     *  is reported as unavailable -- never thrown, and never mistaken for an empty result. */
    private sealed interface Optional {
        data class Body(val body: String) : Optional
        data class Unavailable(val reason: String) : Optional
    }

    private fun fetchOptional(
        api: String,
        endpoint: String,
        requestParams: Map<String, Any?>,
        url: String,
        /** The security reads only: a 403 for a token missing the scope is [SCOPE_INSUFFICIENT], not a refusal. */
        scopeAware: Boolean = false,
        redactForRecord: (String) -> String = { it },
    ): Optional =
        GoogleRetry.withBackoff(maxAttempts, baseBackoffMs, maxBackoffMs, maxRetryAfterMs) {
            val raw = performGet(url)
            recordRaw(api, endpoint, requestParams, if (raw.status in 200..299) raw.copy(body = redactForRecord(raw.body)) else raw)
            when {
                raw.status in 200..299 -> Optional.Body(raw.body)
                isRetryable(raw) ->
                    throw RetryableGoogleException("Google $api.$endpoint returned ${raw.status}", retryAfterMs = raw.retryAfterMs)
                scopeAware && raw.status == 403 && isScopeInsufficient(raw.body) -> Optional.Unavailable(SCOPE_INSUFFICIENT)
                raw.status == 401 || raw.status == 403 -> Optional.Unavailable("PERMISSION_DENIED")
                else -> Optional.Unavailable("HTTP_${raw.status}")
            }
        }

    // ---- the security reads (settings audit spec §1.2, §2) ----

    /**
     * `orgunits.list` once, every unit including the root (`type=ALL_INCLUDING_PARENT`), never a description (free text). No
     * paging exists on it. A listing without the root, or one that cannot be read, is unknown: no policy could be placed.
     */
    override fun getOrgUnits(): OrgUnitListing {
        val url = "$adminBaseUrl/admin/directory/v1/customer/$MY_CUSTOMER/orgunits?type=ALL_INCLUDING_PARENT&fields=${queryValue(ORG_UNIT_FIELDS)}"
        val requestParams = requestParamsOf("customerId" to MY_CUSTOMER, "type" to "ALL_INCLUDING_PARENT")
        return try {
            val body = when (val r = fetchOptional("directory", "orgunits.list", requestParams, url, scopeAware = true)) {
                is Optional.Unavailable -> return OrgUnitListing.unavailable(r.reason)
                is Optional.Body -> r.body
            }
            val root = json.readTree(body)?.takeIf { it.isObject } ?: return OrgUnitListing.unavailable("UNREADABLE_RESPONSE")
            val units = root["organizationUnits"]?.takeIf { it.isArray }?.map { n ->
                OrgUnit(
                    id = PolicySettings.normaliseOrgUnitId(n["orgUnitId"].textOrNull()) ?: throw PermanentGoogleException("an org unit without an id"),
                    path = n["orgUnitPath"].textOrNull() ?: throw PermanentGoogleException("an org unit without a path"),
                    parentId = PolicySettings.normaliseOrgUnitId(n["parentOrgUnitId"].textOrNull()),
                )
            }.orEmpty()
            if (units.none { it.path == "/" && it.parentId == null }) OrgUnitListing.unavailable("NO_ROOT") else OrgUnitListing(true, units)
        } catch (e: RetryableGoogleException) {
            OrgUnitListing.unavailable("TRANSIENT_ERROR")
        } catch (e: PermanentGoogleException) {
            OrgUnitListing.unavailable("UNREADABLE_RESPONSE")
        } catch (e: com.fasterxml.jackson.core.JsonProcessingException) {
            OrgUnitListing.unavailable("UNREADABLE_RESPONSE")
        }
    }

    /**
     * Rulings 372, 373, 388: one listing per type, in order. At least [POLICY_PACING_MS] between two requests (retries
     * included), the whole read stopped after [budget]: every type not finished is unread `TIME_BUDGET`. The admin-log
     * pattern for failures: a 401 or 403 stops every remaining type without a request (`PERMISSION_DENIED`, or
     * `SERVICE_DISABLED` when Google says the Cloud Identity API is off in our project, which is logged as our own error);
     * the first type to spend its retries makes the rest `TRANSIENT_ERROR`; a 400 or 404 on a first page is that type
     * not readable; anything else leaves that type unread and the rest are still read.
     */
    override fun getPolicies(types: List<String>, budget: Duration): PolicyListing {
        val pacer = PolicyPacer(now(), budget)
        val policies = mutableListOf<SettingPolicy>()
        val read = linkedMapOf<String, PolicyTypeRead>()
        val reasons = linkedMapOf<String, String>()
        var stop: String? = null
        for (type in types) {
            val stopped = stop
            val outcome = when {
                stopped != null -> PolicyTypeOutcome.Failed(PolicyTypeRead.UNREAD, stopped)
                pacer.spent() -> PolicyTypeOutcome.Failed(PolicyTypeRead.UNREAD, TIME_BUDGET)
                else -> try {
                    listPolicyType(type, pacer)
                } catch (e: RetryableGoogleException) {
                    stop = if (pacer.spent()) TIME_BUDGET else "TRANSIENT_ERROR"
                    PolicyTypeOutcome.Failed(PolicyTypeRead.UNREAD, stop!!)
                } catch (e: PolicyBudgetSpent) {
                    stop = TIME_BUDGET
                    PolicyTypeOutcome.Failed(PolicyTypeRead.UNREAD, TIME_BUDGET)
                } catch (e: PermanentGoogleException) {
                    PolicyTypeOutcome.Failed(PolicyTypeRead.UNREAD, "UNREADABLE_RESPONSE")
                }
            }
            when (outcome) {
                is PolicyTypeOutcome.Read -> { policies += outcome.policies; read[type] = PolicyTypeRead.READ }
                is PolicyTypeOutcome.Failed -> {
                    read[type] = outcome.read
                    reasons[type] = outcome.reason
                    if (outcome.reason == "PERMISSION_DENIED" || outcome.reason == SERVICE_DISABLED || outcome.reason == SCOPE_INSUFFICIENT) stop = outcome.reason
                    if (outcome.reason == SERVICE_DISABLED && stopped == null) {
                        log.error("the Cloud Identity API is not enabled in this app's Google Cloud project: no setting can be read until it is")
                    }
                }
            }
        }
        return PolicyListing(policies, read, reasons)
    }

    private sealed interface PolicyTypeOutcome {
        data class Read(val policies: List<SettingPolicy>) : PolicyTypeOutcome
        data class Failed(val read: PolicyTypeRead, val reason: String) : PolicyTypeOutcome
    }

    /** The Policy read's clock: the spacing between requests and the budget of the whole read. */
    private inner class PolicyPacer(private val start: Instant, private val budget: Duration) {
        private var last: Instant? = null

        fun spent(): Boolean = !now().isBefore(start.plus(budget))

        fun remainingMs(): Long = Duration.between(now(), start.plus(budget)).toMillis().coerceAtLeast(0)

        /** Waits until [POLICY_PACING_MS] after the previous request; refuses to start one past the budget. */
        fun beforeRequest() {
            last?.let { previous ->
                val wait = Duration.between(now(), previous.plusMillis(POLICY_PACING_MS)).toMillis()
                if (wait > 0) sleeper(wait)
            }
            if (spent()) throw PolicyBudgetSpent()
            last = now()
        }
    }

    private class PolicyBudgetSpent : RuntimeException("the policy read's time budget is spent")

    /** One type, every page or nothing; more than [MAX_POLICY_PAGES] pages is `TOO_MANY` (that type unread). */
    private fun listPolicyType(type: String, pacer: PolicyPacer): PolicyTypeOutcome {
        val out = mutableListOf<SettingPolicy>()
        val filter = PolicySettings.filterFor(type)
        val cursor = PageCursor("cloudidentity.policies.list")
        var pageToken: String? = null
        var pages = 0
        while (true) {
            val url = buildString {
                append("$cloudIdentityBaseUrl/v1/policies?pageSize=100&filter=${queryValue(filter)}&fields=${queryValue(POLICY_FIELDS)}")
                if (pageToken != null) append("&pageToken=${queryValue(pageToken)}")
            }
            val requestParams = requestParamsOf("filter" to filter, "pageSize" to 100, "pageToken" to pageToken)
            val body = when (val r = fetchPolicyPage(requestParams, url, pacer)) {
                is Optional.Unavailable -> return PolicyTypeOutcome.Failed(
                    if (pageToken == null && r.reason in NOT_READABLE_FOR_DOMAIN) PolicyTypeRead.NOT_READABLE else PolicyTypeRead.UNREAD, r.reason,
                )
                is Optional.Body -> r.body
            }
            if (!runCatching { json.readTree(body).isObject }.getOrDefault(false)) return PolicyTypeOutcome.Failed(PolicyTypeRead.UNREAD, "UNREADABLE_RESPONSE")
            val page = parsePage("cloudidentity.policies.list", body, "policies", ::parsePolicy)
            // A policy of another type than the one asked is never one of this type's (as an add-on of another product, ruling T9).
            out += page.items.filter { it.settingType == type }
            pages++
            pageToken = cursor.next(page.nextPageToken)
            if (pageToken == null) return PolicyTypeOutcome.Read(out)
            if (pages >= MAX_POLICY_PAGES) return PolicyTypeOutcome.Failed(PolicyTypeRead.UNREAD, "TOO_MANY")
        }
    }

    /** [fetchOptional] for the Policy API: paced inside the retry, so a retry waits its turn too, and bounded by the budget. */
    private fun fetchPolicyPage(requestParams: Map<String, Any?>, url: String, pacer: PolicyPacer): Optional =
        GoogleRetry.withBackoff(maxAttempts, baseBackoffMs, maxBackoffMs, maxRetryAfterMs, totalWaitBudgetMs = pacer.remainingMs()) {
            pacer.beforeRequest()
            val raw = performGet(url)
            recordRaw("cloudidentity", "policies.list", requestParams, raw)
            when {
                raw.status in 200..299 -> Optional.Body(raw.body)
                isRetryable(raw) -> throw RetryableGoogleException("Google cloudidentity.policies.list returned ${raw.status}", retryAfterMs = raw.retryAfterMs)
                (raw.status == 401 || raw.status == 403) && isServiceDisabled(raw.body) -> Optional.Unavailable(SERVICE_DISABLED)
                raw.status == 403 && isScopeInsufficient(raw.body) -> Optional.Unavailable(SCOPE_INSUFFICIENT)
                raw.status == 401 || raw.status == 403 -> Optional.Unavailable("PERMISSION_DENIED")
                else -> Optional.Unavailable("HTTP_${raw.status}")
            }
        }

    /**
     * Batch 1 review 1c: Google's word that the token lacks the scope (`ACCESS_TOKEN_SCOPE_INSUFFICIENT`, `insufficientPermissions`):
     * a token minted before a grant, not a refusal of the account, so never recorded as `PERMISSION_DENIED`.
     */
    private fun isScopeInsufficient(body: String): Boolean = errorReasons(body).any { it == "ACCESS_TOKEN_SCOPE_INSUFFICIENT" || it == "insufficientPermissions" }

    private fun errorReasons(body: String): List<String> {
        val error = runCatching { json.readTree(body)?.get("error") }.getOrNull() ?: return emptyList()
        return (error["errors"]?.takeIf { it.isArray }?.mapNotNull { it["reason"].textOrNull() }.orEmpty()) +
            (error["details"]?.takeIf { it.isArray }?.mapNotNull { it["reason"].textOrNull() }.orEmpty())
    }

    /** Google's word that the API is not enabled in the calling project: `SERVICE_DISABLED` or `accessNotConfigured`. */
    private fun isServiceDisabled(body: String): Boolean = errorReasons(body).any { it == SERVICE_DISABLED || it == "accessNotConfigured" }

    private fun parsePolicy(node: JsonNode): SettingPolicy {
        val setting = node["setting"]?.takeIf { it.isObject } ?: throw PermanentGoogleException("a policy without a setting")
        val type = setting["type"].textOrNull() ?: throw PermanentGoogleException("a policy without a setting type")
        val query = node["policyQuery"]
        return SettingPolicy(
            name = node["name"].textOrNull(),
            settingType = PolicySettings.stripPrefix(type),
            origin = node["type"].textOrNull(),
            orgUnitId = PolicySettings.normaliseOrgUnitId(query?.get("orgUnit").textOrNull()),
            group = query?.get("group").textOrNull(),
            query = query?.get("query").textOrNull(),
            sortOrder = query?.get("sortOrder")?.let { s -> if (s.isNumber) s.decimalValue() else s.textOrNull()?.toBigDecimalOrNull() },
            // Batch 1 review 3: a value Radar cannot read is no value, never "nothing set" (which would read as the defaults).
            value = (setting["value"]?.takeIf { it.isObject }?.let(::plain) as? Map<*, *>)?.entries?.associate { (k, v) -> k as String to v }
                ?: throw PermanentGoogleException("a policy without a readable value"),
        )
    }

    /** A JSON value as Kotlin's own types, object keys snake_case at every level (ruling 377). */
    private fun plain(node: JsonNode): Any? = when {
        node.isNull -> null
        node.isBoolean -> node.booleanValue()
        node.isNumber -> node.decimalValue()
        node.isTextual -> node.textValue()
        node.isArray -> node.map(::plain)
        node.isObject -> node.properties().associate { (k, v) -> PolicySettings.snakeCase(k) to plain(v) }
        else -> null
    }

    /**
     * Spec §2: `roles.list` and `roleAssignments.list` (no `userKey`, so every assignment), each paged to [MAX_ROLE_PAGES],
     * never privileges or descriptions (ruling 395). Both whole or neither: a listing missing half its roles would name the
     * wrong ones.
     */
    override fun getRoles(): RoleListing = try {
        val roles = listRolePages("roles.list", "roles", ROLE_FIELDS) { n ->
            AdminRole(
                roleId = n["roleId"].textOrNull() ?: throw PermanentGoogleException("a role without an id"),
                roleName = n["roleName"].textOrNull(),
                systemRole = n["isSystemRole"]?.takeIf { it.isBoolean }?.booleanValue(),
                superAdminRole = n["isSuperAdminRole"]?.takeIf { it.isBoolean }?.booleanValue(),
            )
        }
        val assignments = roles.items?.let {
            listRolePages("roleAssignments.list", "roleassignments", ROLE_ASSIGNMENT_FIELDS) { n ->
                AdminRoleAssignment(
                    assignmentId = n["roleAssignmentId"].textOrNull() ?: throw PermanentGoogleException("an assignment without an id"),
                    roleId = n["roleId"].textOrNull() ?: throw PermanentGoogleException("an assignment without a role"),
                    assignedTo = n["assignedTo"].textOrNull() ?: throw PermanentGoogleException("an assignment without an assignee"),
                    assigneeType = n["assigneeType"].textOrNull(),
                    scopeType = n["scopeType"].textOrNull(),
                    orgUnitId = PolicySettings.normaliseOrgUnitId(n["orgUnitId"].textOrNull()),
                    conditional = n["condition"].textOrNull() != null,
                    expiresAt = n["expirationDetails"]?.get("expireTime").textOrNull()?.let { Instant.parse(it) },
                )
            }
        }
        when {
            roles.items == null -> RoleListing.unavailable(roles.reason!!)
            assignments?.items == null -> RoleListing.unavailable(assignments?.reason ?: "UNREADABLE_RESPONSE")
            else -> RoleListing(true, roles.items, assignments.items)
        }
    } catch (e: RetryableGoogleException) {
        RoleListing.unavailable("TRANSIENT_ERROR")
    } catch (e: PermanentGoogleException) {
        RoleListing.unavailable("UNREADABLE_RESPONSE")
    }

    private data class RolePages<T>(val items: List<T>?, val reason: String? = null)

    private fun <T> listRolePages(endpoint: String, path: String, fields: String, parse: (JsonNode) -> T): RolePages<T> {
        val out = mutableListOf<T>()
        val cursor = PageCursor("directory.$endpoint")
        var pageToken: String? = null
        var pages = 0
        while (true) {
            val url = buildString {
                append("$adminBaseUrl/admin/directory/v1/customer/$MY_CUSTOMER/$path?maxResults=100&fields=${queryValue(fields)}")
                if (pageToken != null) append("&pageToken=${queryValue(pageToken)}")
            }
            val body = when (val r = fetchOptional("directory", endpoint, requestParamsOf("customer" to MY_CUSTOMER, "pageToken" to pageToken), url, scopeAware = true)) {
                is Optional.Unavailable -> return RolePages(null, r.reason)
                is Optional.Body -> r.body
            }
            if (!runCatching { json.readTree(body).isObject }.getOrDefault(false)) return RolePages(null, "UNREADABLE_RESPONSE")
            val page = parsePage("directory.$endpoint", body, "items", parse)
            out += page.items
            pages++
            pageToken = cursor.next(page.nextPageToken)
            if (pageToken == null) return RolePages(out)
            if (pages >= MAX_ROLE_PAGES) return RolePages(null, "TOO_MANY")
        }
    }

    // ---- the groups audit (groups audit spec 2026-11-21 §2) ----

    /**
     * Spec §2.1-§2.4, rulings 953-958: the group list (at most [GroupsRead.MAX_LIST_PAGES] pages), then for the first
     * [GroupsRead.MAX_GROUPS] groups the settings (only with [readSettings], one `groups.get` each) and then the direct members (at
     * most [GroupsRead.MAX_MEMBER_PAGES_PER_GROUP] pages a group, [GroupsRead.MAX_MEMBER_PAGES] in all). Every request is a GET; no
     * request (retries included) starts once [budget] is spent, and what was not read says why. A 401, or a 403 naming the scope or a
     * disabled API, stops every later request of its kind without asking. No member address leaves this method: each is reduced to
     * its id, role, type, status and domain before it is kept, and the recorded members body is rebuilt to those fields without
     * the id or the address (ruling 957). Error bodies are recorded as their code, status and reasons only.
     */
    override fun getGroupsAudit(budget: Duration, readSettings: Boolean): GroupsListing {
        val deadline = now().plus(budget)
        val listed = mutableListOf<GroupRead>()
        val cursor = PageCursor("directory.groups.list")
        var pageToken: String? = null
        var pages = 0
        var listReason: String? = null
        var listComplete = false
        try {
            while (true) {
                val url = buildString {
                    append("$adminBaseUrl/admin/directory/v1/groups?customer=$MY_CUSTOMER&maxResults=${GroupsRead.PAGE_SIZE}&fields=${queryValue(GroupsRead.GROUP_FIELDS)}")
                    if (pageToken != null) append("&pageToken=${queryValue(pageToken)}")
                }
                val params = requestParamsOf("customer" to MY_CUSTOMER, "maxResults" to GroupsRead.PAGE_SIZE, "pageToken" to pageToken)
                val body = when (val r = fetchGroupsPage("directory", "groups.list", params, url, deadline)) {
                    is Optional.Unavailable -> { listReason = r.reason; break }
                    is Optional.Body -> r.body
                }
                if (!runCatching { json.readTree(body).isObject }.getOrDefault(false)) { listReason = GroupsRead.UNREADABLE_RESPONSE; break }
                val page = parsePage("directory.groups.list", body, "groups", ::parseGroup)
                listed += page.items.filterNotNull()
                pages++
                pageToken = cursor.next(page.nextPageToken)
                if (pageToken == null) { listComplete = true; break }
                if (pages >= GroupsRead.MAX_LIST_PAGES) { listReason = GroupsRead.PAGE_CAP; break }
            }
        } catch (e: GroupsBudgetSpent) {
            listReason = GroupsRead.TIME_BUDGET
        } catch (e: RetryableGoogleException) {
            listReason = GroupsRead.TRANSIENT_ERROR
        } catch (e: PermanentGoogleException) {
            listReason = GroupsRead.UNREADABLE_RESPONSE
        }
        if (listed.isEmpty() && listReason != null) return GroupsListing.unavailable(listReason, readSettings)

        val distinct = listed.distinctBy { it.id }
        val examined = distinct.sortedBy { it.email }.take(GroupsRead.MAX_GROUPS).toMutableList()
        // Fix wave M-3 (ruling 979): settings and members group by group, so a slow settings call cannot starve every member read.
        var settingsStop: String? = if (readSettings) null else GroupsRead.NOT_GRANTED
        var membersStop: String? = null
        var memberPages = 0
        for (i in examined.indices) {
            var g = examined[i]
            if (readSettings) {
                if (settingsStop != null) {
                    g = g.copy(settingsReason = settingsStop)
                } else {
                    val outcome = groupSettings(g.email, deadline)
                    g = g.copy(settings = outcome.first, settingsReason = outcome.second)
                    if (outcome.second in GroupsRead.STOPS_ALL || outcome.second == GroupsRead.TIME_BUDGET || outcome.second == GroupsRead.TRANSIENT_ERROR) {
                        settingsStop = outcome.second
                        if (outcome.second == GroupsRead.SERVICE_DISABLED) log.error("the Groups Settings API is not enabled in this app's Google Cloud project: no group setting can be read until it is")
                    }
                }
            }
            if (membersStop != null) {
                g = g.copy(membersReason = membersStop)
            } else {
                val read = groupMembers(g.id, deadline, GroupsRead.MAX_MEMBER_PAGES - memberPages)
                memberPages += read.pages
                g = g.copy(members = read.members, membersRead = read.state, membersReason = read.reason)
                when {
                    read.reason in GroupsRead.STOPS_ALL || read.reason == GroupsRead.TIME_BUDGET || read.reason == GroupsRead.TRANSIENT_ERROR -> membersStop = read.reason
                    // Fix wave N-1: the cap stops only a group still to be read, never the last one.
                    memberPages >= GroupsRead.MAX_MEMBER_PAGES && i < examined.lastIndex -> membersStop = GroupsRead.PAGE_CAP
                }
            }
            examined[i] = g
        }
        return GroupsListing(
            distinct.size, listComplete, listReason, examined, readSettings, settingsStop, membersStop,
            listedIds = distinct.map { it.id }.toSet(), listedDomains = distinct.mapNotNull { GroupsEvidence.domainOf(it.email) }.toSet(),
            listedEmails = distinct.map { it.email }.toSet(),
        )
    }

    private class GroupsBudgetSpent : RuntimeException("the groups read's time budget is spent")

    /** A group from `groups.list`; one without an id or an address is not a group Radar can name (dropped, counted nowhere). */
    private fun parseGroup(n: JsonNode): GroupRead? {
        val id = n["id"].textOrNull() ?: return null
        val email = n["email"].textOrNull()?.trim()?.lowercase() ?: return null
        val count = n["directMembersCount"]?.let { c -> if (c.isNumber) c.asLong() else c.textOrNull()?.trim()?.toLongOrNull() }
        return GroupRead(id, email, n["name"].textOrNull()?.trim()?.take(GROUP_NAME_MAX), count?.takeIf { it in 0..Int.MAX_VALUE }?.toInt())
    }

    /** `groups.get` for one group, JSON, the six values only. A value of an unknown shape is null (unknown, never "closed"). */
    private fun groupSettings(email: String, deadline: Instant): Pair<GroupSettingsValues?, String?> = try {
        val url = "$groupsSettingsBaseUrl/groups/v1/groups/${queryValue(email)}?alt=json&fields=${queryValue(GroupsRead.SETTINGS_FIELDS)}"
        when (val r = fetchGroupsPage("groupssettings", "groups.get", requestParamsOf("groupUniqueId" to email), url, deadline)) {
            is Optional.Unavailable -> null to r.reason
            is Optional.Body -> {
                val node = runCatching { json.readTree(r.body) }.getOrNull()?.takeIf { it.isObject }
                if (node == null) null to GroupsRead.UNREADABLE_RESPONSE
                else {
                    fun word(name: String) = node[name]?.takeIf { it.isTextual }?.asText()?.trim()?.uppercase()?.takeIf { it.matches(SETTING_WORD) }
                    val external = when (node["allowExternalMembers"]?.let { if (it.isBoolean) it.booleanValue().toString() else it.textOrNull()?.trim()?.lowercase() }) {
                        "true" -> true
                        "false" -> false
                        else -> null
                    }
                    val values = GroupSettingsValues(word("whoCanJoin"), word("whoCanViewGroup"), word("whoCanViewMembership"), word("whoCanPostMessage"), external)
                    // Fix wave I-3 (ruling 980): the two values the finding rests on, or the settings are not read (never "closed").
                    // Re-review R-2 (ruling 995): "anyone can join" is decided by `allowExternalMembers` too, so without it the group is not read.
                    when {
                        values.whoCanJoin == null || values.whoCanViewGroup == null -> null to GroupsRead.UNREADABLE_RESPONSE
                        values.whoCanJoin == GroupsRead.ANYONE_CAN_JOIN && values.allowExternalMembers == null -> null to GroupsRead.UNREADABLE_RESPONSE
                        else -> values to null
                    }
                }
            }
        }
    } catch (e: GroupsBudgetSpent) {
        null to GroupsRead.TIME_BUDGET
    } catch (e: RetryableGoogleException) {
        null to GroupsRead.TRANSIENT_ERROR
    }

    private data class MembersRead(val members: List<GroupMember>, val state: GroupPartRead, val reason: String?, val pages: Int)

    /** One group's direct members, at most [pagesLeft] (and [GroupsRead.MAX_MEMBER_PAGES_PER_GROUP]) pages; a cut-short read is PARTIAL. */
    private fun groupMembers(groupId: String, deadline: Instant, pagesLeft: Int): MembersRead {
        val out = mutableListOf<GroupMember>()
        val cursor = PageCursor("directory.members.list")
        var pageToken: String? = null
        var pages = 0
        val cap = minOf(GroupsRead.MAX_MEMBER_PAGES_PER_GROUP, pagesLeft)
        fun cut(reason: String) = MembersRead(out, if (pages == 0) GroupPartRead.UNREAD else GroupPartRead.PARTIAL, reason, pages)
        if (cap <= 0) return cut(GroupsRead.PAGE_CAP)
        try {
            while (true) {
                val url = buildString {
                    append("$adminBaseUrl/admin/directory/v1/groups/${queryValue(groupId)}/members?maxResults=${GroupsRead.PAGE_SIZE}&fields=${queryValue(GroupsRead.MEMBER_FIELDS)}")
                    if (pageToken != null) append("&pageToken=${queryValue(pageToken)}")
                }
                val params = requestParamsOf("groupKey" to groupId, "maxResults" to GroupsRead.PAGE_SIZE, "pageToken" to pageToken)
                val body = when (val r = fetchGroupsPage("directory", "members.list", params, url, deadline, GroupsEvidence::members)) {
                    is Optional.Unavailable -> return cut(r.reason)
                    is Optional.Body -> r.body
                }
                if (!runCatching { json.readTree(body).isObject }.getOrDefault(false)) return cut(GroupsRead.UNREADABLE_RESPONSE)
                val page = parsePage("directory.members.list", body, "members", GroupsEvidence::member)
                out += page.items
                pages++
                pageToken = cursor.next(page.nextPageToken)
                if (pageToken == null) return MembersRead(out, GroupPartRead.READ, null, pages)
                if (pages >= cap) return cut(GroupsRead.PAGE_CAP)
            }
        } catch (e: GroupsBudgetSpent) {
            return cut(GroupsRead.TIME_BUDGET)
        } catch (e: RetryableGoogleException) {
            return cut(GroupsRead.TRANSIENT_ERROR)
        } catch (e: PermanentGoogleException) {
            return cut(GroupsRead.UNREADABLE_RESPONSE)
        }
    }

    /**
     * One page of the groups read: retried as every optional read is, inside the read's budget (no attempt starts past
     * [deadline]). A 2xx body is recorded as [forRecord] rebuilds it, any other status as its code, status and reasons only.
     */
    private fun fetchGroupsPage(
        api: String, endpoint: String, requestParams: Map<String, Any?>, url: String, deadline: Instant, forRecord: (String) -> String = { it },
    ): Optional =
        GoogleRetry.withBackoff(
            maxAttempts, baseBackoffMs, maxBackoffMs, maxRetryAfterMs,
            // Fix wave M-3 (ruling 979): one call's retries wait at most a few seconds, so one bad group cannot spend the read.
            totalWaitBudgetMs = minOf(Duration.between(now(), deadline).toMillis().coerceAtLeast(0), GroupsRead.MAX_RETRY_WAIT_MS),
        ) {
            if (!now().isBefore(deadline)) throw GroupsBudgetSpent()
            val raw = performGet(url)
            val ok = raw.status in 200..299
            recordRaw(api, endpoint, requestParams, raw.copy(body = if (ok) forRecord(raw.body) else DriveSharingEvidence.errorBody(raw.body)))
            when {
                ok -> Optional.Body(raw.body)
                isRetryable(raw) -> throw RetryableGoogleException("Google $api.$endpoint returned ${raw.status}", retryAfterMs = raw.retryAfterMs)
                (raw.status == 401 || raw.status == 403) && isServiceDisabled(raw.body) -> Optional.Unavailable(GroupsRead.SERVICE_DISABLED)
                raw.status == 403 && isScopeInsufficient(raw.body) -> Optional.Unavailable(GroupsRead.SCOPE_INSUFFICIENT)
                raw.status == 401 || raw.status == 403 -> Optional.Unavailable(GroupsRead.PERMISSION_DENIED)
                else -> Optional.Unavailable("HTTP_${raw.status}")
            }
        }

    // ---- the Drive log (drive sharing spec 2026-11-21 §2) ----

    /**
     * Spec §2.1-§2.2, rulings 652-655: the eight names in order, one request each, from [start] with no `endTime`. At most
     * [DriveSharingRead.MAX_PAGES_PER_NAME] pages a name and [DriveSharingRead.MAX_PAGES] a read, and no request (retries
     * included) is started once [budget] is spent; a name cut short is PARTIAL, a name never started UNREAD (`PAGE_CAP`,
     * `TIME_BUDGET`). A 401, or a 403 naming the scope, is `PERMISSION_DENIED` and every later name is unread without a request.
     * Any other 403, or a 400/404, on the first name's first page is the whole read refused: only Google's status and reason code
     * are kept. A 400/404 on a later name's first page is that name NOT_READABLE. The first name to spend its retries makes every
     * later one unread (`TRANSIENT_ERROR`). Every recorded body is rebuilt first ([DriveSharingEvidence]); no Google body reaches
     * an exception message or a log line. Then the coverage probe (§3.4), inside the same budget.
     */
    override fun getDriveSharingEvents(
        start: Instant, budget: Duration, probeEmails: (Set<String>) -> List<String>, ownDomains: Set<String>,
    ): DriveSharingListing {
        val deadline = now().plus(budget)
        val startTime = start.truncatedTo(ChronoUnit.SECONDS).toString()
        val own = ownDomains.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        // The call's one map from `doc_id` to its ordinal: ids live here, for this call, and nowhere else (spec §4.1).
        val refs = HashMap<String, String>()
        val events = mutableListOf<DriveEvent>()
        val read = linkedMapOf<String, DriveNameRead>()
        val reasons = linkedMapOf<String, String>()
        val pagesByName = linkedMapOf<String, Int>()
        var stop: String? = null
        var refused: String? = null
        var totalPages = 0
        for ((index, name) in DriveLogEvents.NAMES.withIndex()) {
            val stopped = stop
            if (stopped != null) {
                read[name] = DriveNameRead.UNREAD
                reasons[name] = stopped
                continue
            }
            val outcome = readDriveName(name, startTime, deadline, refs, own, first = index == 0, pagesLeft = DriveSharingRead.MAX_PAGES - totalPages)
            if (outcome.refused != null) {
                refused = outcome.refused
                DriveLogEvents.NAMES.forEach { read[it] = DriveNameRead.UNREAD; reasons[it] = DriveSharingRead.REFUSED }
                events.clear()
                break
            }
            events += outcome.events
            totalPages += outcome.pages
            pagesByName[name] = outcome.pages
            read[name] = outcome.read
            outcome.reason?.let { reasons[name] = it }
            stop = outcome.stop
        }
        val probes = if (refused != null || (stop != null && stop in NO_PROBE_AFTER) || read.values.none { it == DriveNameRead.READ || it == DriveNameRead.PARTIAL }) {
            emptyMap()
        } else {
            probe(events, probeEmails, startTime, deadline)
        }
        return DriveSharingListing(events.toList(), read, reasons, refused, probes, pagesByName)
    }

    private data class DriveNameOutcome(
        val read: DriveNameRead, val reason: String?, val events: List<DriveEvent>, val pages: Int, val stop: String? = null, val refused: String? = null,
    )

    private class LogBudgetSpent : RuntimeException("the log read's time budget is spent")

    private sealed interface LogPage {
        data class Body(val body: String) : LogPage
        data class Failed(val status: Int, val reasons: List<String>) : LogPage
    }

    private fun spent(deadline: Instant): Boolean = !now().isBefore(deadline)

    private fun readDriveName(
        name: String, startTime: String, deadline: Instant, refs: MutableMap<String, String>, own: Set<String>, first: Boolean, pagesLeft: Int,
    ): DriveNameOutcome {
        val endpoint = "activities.list drive $name"
        val out = mutableListOf<DriveEvent>()
        val tokens = HashSet<String>()
        var pageToken: String? = null
        var pages = 0
        /** Cut short: what was read counts (PARTIAL), or nothing was (UNREAD). */
        fun cut(reason: String, stop: String? = null) =
            DriveNameOutcome(if (pages > 0) DriveNameRead.PARTIAL else DriveNameRead.UNREAD, reason, out, pages, stop)
        val kept: (JsonNode) -> Boolean = { node ->
            val e = DriveSharingEvidence.eventOf(node, name, "", Instant.EPOCH, null, null, null)
            com.licencereclaim.drive.DriveClassifier.classify(e, own) != null && countedOwner(e, own)
        }
        while (true) {
            if (pages >= DriveSharingRead.MAX_PAGES_PER_NAME) return cut(DriveSharingRead.NAME_PAGE_CAP)
            if (pages >= pagesLeft) return cut(DriveSharingRead.PAGE_CAP, DriveSharingRead.PAGE_CAP)
            if (spent(deadline)) return cut(DriveSharingRead.TIME_BUDGET, DriveSharingRead.TIME_BUDGET)
            val url = buildString {
                append("$adminBaseUrl/admin/reports/v1/activity/users/all/applications/drive")
                append("?eventName=${queryValue(name)}&startTime=${queryValue(startTime)}&maxResults=${DriveSharingRead.PAGE_SIZE}")
                append("&fields=${queryValue(DriveSharingRead.FIELDS)}")
                if (pageToken != null) append("&pageToken=${queryValue(pageToken)}")
            }
            val requestParams = requestParamsOf(
                "eventName" to name, "startTime" to startTime, "maxResults" to DriveSharingRead.PAGE_SIZE, "pageToken" to pageToken,
            )
            val page = try {
                fetchLogPage(endpoint, requestParams, url, deadline) { DriveSharingEvidence.rebuild(it, name, refs, own, kept) }
            } catch (e: LogBudgetSpent) {
                return cut(DriveSharingRead.TIME_BUDGET, DriveSharingRead.TIME_BUDGET)
            } catch (e: RetryableGoogleException) {
                val reason = if (spent(deadline)) DriveSharingRead.TIME_BUDGET else DriveSharingRead.TRANSIENT_ERROR
                return cut(reason, reason)
            } catch (e: PermanentGoogleException) {
                return cut(DriveSharingRead.UNREADABLE_RESPONSE)
            }
            when (page) {
                is LogPage.Failed -> {
                    val scope = page.status == 401 || (page.status == 403 && page.reasons.any { it in SCOPE_REASONS })
                    return when {
                        scope -> cut(DriveSharingRead.PERMISSION_DENIED, DriveSharingRead.PERMISSION_DENIED)
                        first && pages == 0 && page.status in REFUSING_STATUSES ->
                            DriveNameOutcome(DriveNameRead.UNREAD, DriveSharingRead.REFUSED, emptyList(), 0,
                                refused = "HTTP_${page.status}" + (page.reasons.firstOrNull()?.let { ":$it" } ?: ""))
                        // Ruling 688: a later refusal is the read refused from there on, as the admin log's 403 is.
                        page.status == 403 -> cut(DriveSharingRead.PERMISSION_DENIED, DriveSharingRead.PERMISSION_DENIED)
                        pages == 0 && page.status in NOT_READABLE_STATUSES -> DriveNameOutcome(DriveNameRead.NOT_READABLE, "HTTP_${page.status}", out, 0)
                        else -> cut("HTTP_${page.status}")
                    }
                }
                is LogPage.Body -> {
                    val root = runCatching { json.readTree(page.body) }.getOrNull()?.takeIf { it.isObject }
                        ?: return cut(DriveSharingRead.UNREADABLE_RESPONSE)
                    val parsed = runCatching { DriveSharingEvidence.events(root, name, refs) }.getOrNull()
                        ?: return cut(DriveSharingRead.UNREADABLE_RESPONSE)
                    out += parsed
                    pages++
                    val next = root["nextPageToken"].textOrNull() ?: return DriveNameOutcome(DriveNameRead.READ, null, out, pages)
                    if (!tokens.add(next)) return cut(DriveSharingRead.UNREADABLE_RESPONSE)
                    pageToken = next
                }
            }
        }
    }

    /** Spec §2.3: an event on a file owned outside the tenant's own domains is someone else's, never counted nor kept. */
    private fun countedOwner(e: DriveEvent, own: Set<String>): Boolean {
        if (e.ownerIsSharedDrive || e.owner == null || e.name == DriveLogEvents.MEMBERSHIP) return true
        val domain = AdminLogParameters.domainOf(e.owner) ?: return true
        return domain in own
    }

    /**
     * Spec §3.4: one page of each chosen seat's own Drive events (`users/{email}`, at most [DriveSharingRead.PROBE_RESULTS]),
     * inside the read's budget, at most [DriveSharingRead.MAX_PROBES]. Only the event times and whether the file was the seat's
     * own are recorded. A 401/403 or a spent retry budget makes every later probe unread without a request.
     */
    private fun probe(events: List<DriveEvent>, probeEmails: (Set<String>) -> List<String>, startTime: String, deadline: Instant): Map<String, ProbeResult> {
        val owners = events.filter { !it.ownerIsSharedDrive }.mapNotNull { it.owner }.toSet()
        val asked = probeEmails(owners).map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        val out = linkedMapOf<String, ProbeResult>()
        var stop: String? = null
        for ((i, email) in asked.withIndex()) {
            val stopped = stop
            out[email] = when {
                i >= DriveSharingRead.MAX_PROBES -> ProbeResult.unread(DriveSharingRead.PROBE_CAP)
                stopped != null -> ProbeResult.unread(stopped)
                spent(deadline) -> ProbeResult.unread(DriveSharingRead.TIME_BUDGET).also { stop = DriveSharingRead.TIME_BUDGET }
                else -> {
                    val url = buildString {
                        append("$adminBaseUrl/admin/reports/v1/activity/users/${UriUtils.encodePathSegment(email, Charsets.UTF_8)}/applications/drive")
                        append("?startTime=${queryValue(startTime)}&maxResults=${DriveSharingRead.PROBE_RESULTS}&fields=${queryValue(DriveSharingRead.FIELDS)}")
                    }
                    val requestParams = requestParamsOf("userKey" to email, "startTime" to startTime, "maxResults" to DriveSharingRead.PROBE_RESULTS)
                    try {
                        when (val page = fetchLogPage("activities.list drive probe", requestParams, url, deadline) { DriveSharingEvidence.rebuildProbe(it, email) }) {
                            is LogPage.Body -> {
                                val root = runCatching { json.readTree(page.body) }.getOrNull()?.takeIf { it.isObject }
                                val own = root?.let { DriveSharingEvidence.ownFileSeen(it, email) }
                                when {
                                    root == null -> ProbeResult.unread(DriveSharingRead.UNREADABLE_RESPONSE)
                                    own == true -> ProbeResult(true, true, null)
                                    // Ruling 701 (Batch A review 4): one page of a longer answer without an own file proves nothing either way.
                                    !root["nextPageToken"].textOrNull().isNullOrBlank() -> ProbeResult.unread(DriveSharingRead.PROBE_INCOMPLETE)
                                    else -> ProbeResult(true, false, null)
                                }
                            }
                            is LogPage.Failed -> {
                                if (page.status == 401 || page.status == 403) stop = DriveSharingRead.PERMISSION_DENIED
                                ProbeResult.unread(if (page.status == 401 || page.status == 403) DriveSharingRead.PERMISSION_DENIED else "HTTP_${page.status}")
                            }
                        }
                    } catch (e: LogBudgetSpent) {
                        stop = DriveSharingRead.TIME_BUDGET
                        ProbeResult.unread(DriveSharingRead.TIME_BUDGET)
                    } catch (e: RetryableGoogleException) {
                        stop = if (spent(deadline)) DriveSharingRead.TIME_BUDGET else DriveSharingRead.TRANSIENT_ERROR
                        ProbeResult.unread(stop!!)
                    } catch (e: PermanentGoogleException) {
                        ProbeResult.unread(DriveSharingRead.UNREADABLE_RESPONSE)
                    }
                }
            }
        }
        return out
    }

    /**
     * Token log spec §2: the token read, the Drive read's pattern without its coverage probe. Each of [TokenLogEvents.NAMES] on
     * its own, from [start] up to now, at most [TokenLogRead.MAX_PAGES_PER_NAME] pages a name and [TokenLogRead.MAX_PAGES] in
     * all, no request started past [budget]. A cut-short name is PARTIAL with its events kept (ruling 805). Failures: ruling 806.
     * Every recorded body is rebuilt first ([TokenLogEvidence]); addresses become per-call ordinals as each page is parsed, so
     * none leaves this method; no Google body reaches an exception message or a log line.
     */
    override fun getTokenLogEvents(start: Instant, budget: Duration): TokenLogListing {
        val deadline = now().plus(budget)
        val startTime = start.truncatedTo(ChronoUnit.SECONDS).toString()
        val people = HashMap<String, String>()
        val events = mutableListOf<TokenEvent>()
        val read = linkedMapOf<String, TokenNameRead>()
        val reasons = linkedMapOf<String, String>()
        val pagesByName = linkedMapOf<String, Int>()
        var stop: String? = null
        var totalPages = 0
        for ((index, name) in TokenLogEvents.NAMES.withIndex()) {
            val stopped = stop
            if (stopped != null) {
                read[name] = TokenNameRead.UNREAD
                reasons[name] = stopped
                continue
            }
            val outcome = readTokenName(name, startTime, deadline, people, first = index == 0, pagesLeft = TokenLogRead.MAX_PAGES - totalPages)
            if (outcome.refused != null) {
                TokenLogEvents.NAMES.forEach { read[it] = TokenNameRead.UNREAD; reasons[it] = TokenLogRead.REFUSED }
                return TokenLogListing(emptyList(), read, reasons, outcome.refused, mapOf(name to 0))
            }
            events += outcome.events
            totalPages += outcome.pages
            pagesByName[name] = outcome.pages
            read[name] = outcome.read
            outcome.reason?.let { reasons[name] = it }
            stop = outcome.stop
        }
        // Ruling 202's key: a page that repeats an event never counts it twice.
        return TokenLogListing(events.distinctBy { it.key }, read, reasons, null, pagesByName)
    }

    private data class TokenNameOutcome(
        val read: TokenNameRead, val reason: String?, val events: List<TokenEvent>, val pages: Int, val stop: String? = null, val refused: String? = null,
    )

    private fun readTokenName(name: String, startTime: String, deadline: Instant, people: MutableMap<String, String>, first: Boolean, pagesLeft: Int): TokenNameOutcome {
        val endpoint = "activities.list token $name"
        val out = mutableListOf<TokenEvent>()
        val tokens = HashSet<String>()
        var pageToken: String? = null
        var pages = 0
        fun cut(reason: String, stop: String? = null) =
            TokenNameOutcome(if (pages > 0) TokenNameRead.PARTIAL else TokenNameRead.UNREAD, reason, out, pages, stop)
        while (true) {
            if (pages >= TokenLogRead.MAX_PAGES_PER_NAME) return cut(TokenLogRead.NAME_PAGE_CAP)
            if (pages >= pagesLeft) return cut(TokenLogRead.PAGE_CAP, TokenLogRead.PAGE_CAP)
            if (spent(deadline)) return cut(TokenLogRead.TIME_BUDGET, TokenLogRead.TIME_BUDGET)
            val url = buildString {
                append("$adminBaseUrl/admin/reports/v1/activity/users/all/applications/token")
                append("?eventName=${queryValue(name)}&startTime=${queryValue(startTime)}&maxResults=${TokenLogRead.PAGE_SIZE}")
                append("&fields=${queryValue(TokenLogRead.FIELDS)}")
                if (pageToken != null) append("&pageToken=${queryValue(pageToken)}")
            }
            val requestParams = requestParamsOf(
                "eventName" to name, "startTime" to startTime, "maxResults" to TokenLogRead.PAGE_SIZE, "pageToken" to pageToken,
            )
            val page = try {
                fetchLogPage(endpoint, requestParams, url, deadline) { TokenLogEvidence.rebuild(it, name, people) }
            } catch (e: LogBudgetSpent) {
                return cut(TokenLogRead.TIME_BUDGET, TokenLogRead.TIME_BUDGET)
            } catch (e: RetryableGoogleException) {
                val reason = if (spent(deadline)) TokenLogRead.TIME_BUDGET else TokenLogRead.TRANSIENT_ERROR
                return cut(reason, reason)
            } catch (e: PermanentGoogleException) {
                return cut(TokenLogRead.UNREADABLE_RESPONSE)
            }
            when (page) {
                is LogPage.Failed -> {
                    val scope = page.status == 401 || (page.status == 403 && page.reasons.any { it in SCOPE_REASONS })
                    return when {
                        scope -> cut(TokenLogRead.PERMISSION_DENIED, TokenLogRead.PERMISSION_DENIED)
                        // Ruling 829 (review M2): only a 403 on the first name's first page refuses the whole read. A 400 or 404 there is
                        // that name not offered (it may be `request` alone, which Education lacks), and the other names are still asked.
                        first && pages == 0 && page.status == 403 ->
                            TokenNameOutcome(TokenNameRead.UNREAD, TokenLogRead.REFUSED, emptyList(), 0,
                                refused = "HTTP_${page.status}" + (page.reasons.firstOrNull()?.let { ":$it" } ?: ""))
                        page.status == 403 -> cut(TokenLogRead.PERMISSION_DENIED, TokenLogRead.PERMISSION_DENIED)
                        pages == 0 && page.status in NOT_READABLE_STATUSES -> TokenNameOutcome(TokenNameRead.NOT_READABLE, "HTTP_${page.status}", out, 0)
                        else -> cut("HTTP_${page.status}")
                    }
                }
                is LogPage.Body -> {
                    val root = runCatching { json.readTree(page.body) }.getOrNull()?.takeIf { it.isObject }
                        ?: return cut(TokenLogRead.UNREADABLE_RESPONSE)
                    val parsed = runCatching { TokenLogEvidence.events(root, name, people, page = pages) }.getOrNull()
                        ?: return cut(TokenLogRead.UNREADABLE_RESPONSE)
                    out += parsed
                    pages++
                    val next = root["nextPageToken"].textOrNull() ?: return TokenNameOutcome(TokenNameRead.READ, null, out, pages)
                    if (!tokens.add(next)) return cut(TokenLogRead.UNREADABLE_RESPONSE)
                    pageToken = next
                }
            }
        }
    }

    /**
     * Alert center spec (2026-11-21) §2: Google's alerts created in the 30 days from [start], newest first, through `alerts.list`
     * only (ruling 902): `GET /v1beta1/alerts` with the spec's filter, order and mask, at most [AlertCenterRead.MAX_PAGES] pages
     * and no request started past [budget]. No `customerId`: Google infers it from the caller (ruling 905). Every recorded body is
     * rebuilt first ([AlertCenterEvidence.rebuild]), so no alert's `data` or assignee reaches the evidence. Failures: ruling 906.
     */
    override fun getAlerts(start: Instant, budget: Duration): AlertListing {
        val deadline = now().plus(budget)
        val filter = "createTime >= \"${start.truncatedTo(ChronoUnit.SECONDS)}\""
        val alerts = mutableListOf<GoogleAlert>()
        val tokens = HashSet<String>()
        var pageToken: String? = null
        var pages = 0
        var deleted = 0
        fun cut(reason: String) = AlertListing(if (pages > 0) AlertRead.PARTIAL else AlertRead.UNREAD, reason, alerts.distinctBy { it.alertId }, pages, deletedSkipped = deleted)
        while (true) {
            if (pages >= AlertCenterRead.MAX_PAGES) return cut(AlertCenterRead.PAGE_CAP)
            if (spent(deadline)) return cut(AlertCenterRead.TIME_BUDGET)
            val url = buildString {
                append("$alertCenterBaseUrl/v1beta1/alerts?pageSize=${AlertCenterRead.PAGE_SIZE}")
                append("&filter=${queryValue(filter)}&orderBy=${queryValue(ALERT_ORDER)}&fields=${queryValue(AlertCenterRead.FIELDS)}")
                if (pageToken != null) append("&pageToken=${queryValue(pageToken)}")
            }
            val requestParams = requestParamsOf("pageSize" to AlertCenterRead.PAGE_SIZE, "filter" to filter, "orderBy" to ALERT_ORDER, "pageToken" to pageToken)
            val page = try {
                fetchLogPage("alerts.list", requestParams, url, deadline, "alertcenter", AlertCenterEvidence::rebuild)
            } catch (e: LogBudgetSpent) {
                return cut(AlertCenterRead.TIME_BUDGET)
            } catch (e: RetryableGoogleException) {
                return cut(if (spent(deadline)) AlertCenterRead.TIME_BUDGET else AlertCenterRead.TRANSIENT_ERROR)
            } catch (e: PermanentGoogleException) {
                return cut(AlertCenterRead.UNREADABLE_RESPONSE)
            }
            when (page) {
                is LogPage.Failed -> {
                    val scope = page.status == 401 || (page.status == 403 && page.reasons.any { it in SCOPE_REASONS })
                    val disabled = page.status == 403 && page.reasons.any { it == SERVICE_DISABLED || it == "accessNotConfigured" }
                    val code = "HTTP_${page.status}" + (page.reasons.firstOrNull { it in SCOPE_REASONS }?.let { ":$it" } ?: "")
                    return when {
                        // Ruling 924 (review I-2): Google's own "not allowed", as the Drive and token reads store it, with its code;
                        // never NOT_GRANTED, which is the stage's "asked nothing" alone.
                        scope -> cut(AlertCenterRead.PERMISSION_DENIED).copy(refused = code)
                        disabled -> cut(AlertCenterRead.API_DISABLED)
                        pages == 0 && page.status == 403 -> AlertListing(
                            AlertRead.REFUSED, AlertCenterRead.REFUSED, emptyList(), 0,
                            refused = "HTTP_${page.status}" + (page.reasons.firstOrNull()?.let { ":$it" } ?: ""),
                        )
                        page.status == 403 -> cut(AlertCenterRead.PERMISSION_DENIED)
                        pages == 0 && page.status in NOT_READABLE_STATUSES -> AlertListing(AlertRead.NOT_READABLE, "HTTP_${page.status}", emptyList(), 0)
                        else -> cut("HTTP_${page.status}")
                    }
                }
                is LogPage.Body -> {
                    val root = runCatching { json.readTree(page.body) }.getOrNull()?.takeIf { it.isObject }
                        ?: return cut(AlertCenterRead.UNREADABLE_RESPONSE)
                    val (parsed, gone) = AlertCenterEvidence.alerts(root) ?: return cut(AlertCenterRead.UNREADABLE_RESPONSE)
                    alerts += parsed
                    deleted += gone
                    pages++
                    val next = root["nextPageToken"].textOrNull()
                        ?: return AlertListing(AlertRead.READ, null, alerts.distinctBy { it.alertId }, pages, deletedSkipped = deleted)
                    if (!tokens.add(next)) return cut(AlertCenterRead.UNREADABLE_RESPONSE)
                    pageToken = next
                }
            }
        }
    }

    /**
     * One audit-log page (the Drive and token reads, ruling 826), retried as every optional read is, but inside the read's budget:
     * no attempt starts past [deadline], and no wait runs past it. A 2xx body is recorded as [forRecord] rebuilds it; any other
     * status as [DriveSharingEvidence.errorBody] keeps it (code, status and reasons only), so no echoed field reaches the evidence.
     */
    private fun fetchLogPage(
        endpoint: String, requestParams: Map<String, Any?>, url: String, deadline: Instant, api: String = "reports", forRecord: (String) -> String,
    ): LogPage =
        GoogleRetry.withBackoff(
            maxAttempts, baseBackoffMs, maxBackoffMs, maxRetryAfterMs,
            totalWaitBudgetMs = Duration.between(now(), deadline).toMillis().coerceAtLeast(0),
        ) {
            if (spent(deadline)) throw LogBudgetSpent()
            val raw = performGet(url)
            val ok = raw.status in 200..299
            recordRaw(api, endpoint, requestParams, raw.copy(body = if (ok) forRecord(raw.body) else DriveSharingEvidence.errorBody(raw.body)))
            when {
                ok -> LogPage.Body(raw.body)
                isRetryable(raw) -> throw RetryableGoogleException("Google $api.$endpoint returned ${raw.status}", retryAfterMs = raw.retryAfterMs)
                else -> LogPage.Failed(raw.status, DriveSharingEvidence.errorReasons(raw.body))
            }
        }

    // ---- phones and tablets (mobile devices spec 2026-11-21 §2) ----

    /**
     * Spec §2, rulings 1002-1007: `mobiledevices.list` with the mask, page by page, at most [MobileDeviceRead.MAX_PAGES] pages and
     * no request started once [budget] is spent. A 401, or a 403 naming the scope, is `PERMISSION_DENIED`; any other 403 is
     * `REFUSED:HTTP_403:{reason}`; a 400 or 404 `NOT_READABLE`; retries spent `TRANSIENT_ERROR`; a body Radar cannot read
     * `UNREADABLE_RESPONSE`. On the first page each is the read UNREAD; on a later page it is PARTIAL with what was read. A device
     * seen twice (by `resourceId`) is counted once. Every recorded body is rebuilt first ([MobileDeviceParsing.forRecord]); an
     * error body keeps codes only. Never throws for Google's answers. GET only: no device is ever approved, blocked, wiped or
     * deleted (ruling 1017).
     */
    override fun getMobileDevices(budget: Duration, ownAddresses: Set<String>): MobileDeviceListing {
        val deadline = now().plus(budget)
        val devices = LinkedHashMap<String, MobileDevice>()
        val unkeyed = mutableListOf<MobileDevice>()
        val tokens = HashSet<String>()
        var pageToken: String? = null
        var pages = 0
        fun stop(reason: String) =
            if (pages == 0) MobileDeviceListing.unavailable(reason)
            else MobileDeviceListing(MobileDeviceReadState.PARTIAL, devices.values + unkeyed, reason, pages)
        while (true) {
            if (pages >= MobileDeviceRead.MAX_PAGES) return stop(MobileDeviceRead.PAGE_CAP)
            if (spent(deadline)) return stop(MobileDeviceRead.TIME_BUDGET)
            val url = buildString {
                append("$adminBaseUrl/admin/directory/v1/customer/$MY_CUSTOMER/devices/mobile?projection=${MobileDeviceRead.PROJECTION}")
                append("&maxResults=${MobileDeviceRead.PAGE_SIZE}&fields=${queryValue(MobileDeviceRead.FIELDS)}")
                if (pageToken != null) append("&pageToken=${queryValue(pageToken)}")
            }
            val requestParams = requestParamsOf(
                "customerId" to MY_CUSTOMER, "projection" to MobileDeviceRead.PROJECTION, "maxResults" to MobileDeviceRead.PAGE_SIZE,
                "fields" to MobileDeviceRead.FIELDS, "pageToken" to pageToken,
            )
            val page = try {
                fetchLogPage("mobiledevices.list", requestParams, url, deadline, api = "directory") { MobileDeviceParsing.forRecord(json, it, ownAddresses) }
            } catch (e: LogBudgetSpent) {
                return stop(MobileDeviceRead.TIME_BUDGET)
            } catch (e: RetryableGoogleException) {
                return stop(if (spent(deadline)) MobileDeviceRead.TIME_BUDGET else MobileDeviceRead.TRANSIENT_ERROR)
            }
            val body = when (page) {
                is LogPage.Failed -> {
                    val scope = page.reasons.any { it == "ACCESS_TOKEN_SCOPE_INSUFFICIENT" || it == "insufficientPermissions" }
                    return stop(
                        when {
                            page.status == 401 || (page.status == 403 && scope) -> MobileDeviceRead.PERMISSION_DENIED
                            page.status == 403 -> "${MobileDeviceRead.REFUSED}:HTTP_403:${page.reasons.firstOrNull() ?: "none"}".take(120)
                            page.status == 400 || page.status == 404 -> MobileDeviceRead.NOT_READABLE
                            else -> "HTTP_${page.status}"
                        },
                    )
                }
                is LogPage.Body -> page.body
            }
            val root = runCatching { json.readTree(body) }.getOrNull()?.takeIf { it.isObject } ?: return stop(MobileDeviceRead.UNREADABLE_RESPONSE)
            val items = root["mobiledevices"]
            if (items != null && !items.isArray) return stop(MobileDeviceRead.UNREADABLE_RESPONSE)
            val parsed = runCatching { items?.filter { it.isObject }?.map(MobileDeviceParsing::device).orEmpty() }.getOrNull()
                ?: return stop(MobileDeviceRead.UNREADABLE_RESPONSE)
            pages++
            for (d in parsed) {
                val id = d.resourceId
                if (id == null) unkeyed += d else devices.putIfAbsent(id, d)
            }
            val next = root["nextPageToken"]?.takeIf { it.isTextual }?.asText()?.takeIf { it.isNotEmpty() }
                ?: return MobileDeviceListing(MobileDeviceReadState.READ, devices.values + unkeyed, null, pages)
            if (!tokens.add(next)) return stop(MobileDeviceRead.REPEATED_TOKEN)
            pageToken = next
        }
    }

    // ---- HTTP + retry plumbing ----

    private fun fetch(api: String, endpoint: String, requestParams: Map<String, Any?>, url: String): String =
        GoogleRetry.withBackoff(maxAttempts, baseBackoffMs, maxBackoffMs, maxRetryAfterMs) {
            val raw = performGet(url)
            recordRaw(api, endpoint, requestParams, raw)
            classify(api, endpoint, raw)
        }

    private sealed interface ReportPage {
        data class Data(val body: String) : ReportPage
        data object NotFound : ReportPage
    }

    private fun fetchReportPage(requestParams: Map<String, Any?>, url: String, isFirstPage: Boolean, forRecord: (String) -> String = { it }): ReportPage =
        GoogleRetry.withBackoff(maxAttempts, baseBackoffMs, maxBackoffMs, maxRetryAfterMs) {
            val raw = performGet(url)
            recordRaw("reports", "userUsageReport.get", requestParams, if (raw.status in 200..299) raw.copy(body = forRecord(raw.body)) else raw)
            when {
                raw.status in 200..299 -> ReportPage.Data(raw.body)
                // Google returns 404 for a date whose usage data has not landed yet -- that is
                // the "data has not landed" case SnapshotDateResolver depends on, and it must
                // never be allowed to look like an error (it isn't retried either: the date
                // won't suddenly exist a moment later). But that meaning only holds on page 1:
                // a 404 on page 2+ is only reachable because page 1 already returned a
                // nextPageToken, which proves the date DOES have data. Treating that 404 as
                // "not landed" would silently truncate the report into a partial one that
                // looks complete -- the same false-dormancy failure this task exists to
                // prevent, through a different door (fix round 1, Finding 1).
                raw.status == 404 && isFirstPage -> ReportPage.NotFound
                // What Google actually sends for a date that has not landed: a 400 reading
                // "Data for dates later than YYYY-MM-DD is not yet available. Please check back
                // later" -- not a 404. As a permanent error it failed the whole scan on the
                // resolver's very first probe instead of moving on to an older date. Same
                // first-page-only rule as the 404, for the same reason.
                isFirstPage && isNotYetAvailable(raw) -> ReportPage.NotFound
                isRetryable(raw) ->
                    throw RetryableGoogleException("Google reports.userUsageReport.get returned ${raw.status}", retryAfterMs = raw.retryAfterMs)
                else -> throw permanentFailure("reports", "userUsageReport.get", raw)
            }
        }

    private fun classify(api: String, endpoint: String, raw: RawResponse): String = when {
        raw.status in 200..299 -> raw.body
        isRetryable(raw) ->
            throw RetryableGoogleException("Google $api.$endpoint returned ${raw.status}", retryAfterMs = raw.retryAfterMs)
        else -> throw permanentFailure(api, endpoint, raw)
    }

    /**
     * A core read's non-retryable failure. A 401, or a 403 [isRetryable] did not already claim as
     * a quota limit, is the granted permission gone ([GooglePermissionDeniedException], so the scan
     * says "reconnect"); anything else stays a plain [PermanentGoogleException].
     */
    private fun permanentFailure(api: String, endpoint: String, raw: RawResponse): PermanentGoogleException {
        val message = "Google $api.$endpoint returned ${raw.status}${errorReason(raw.body)}"
        return if (raw.status == 401 || raw.status == 403) GooglePermissionDeniedException(message) else PermanentGoogleException(message)
    }

    /** Percent-encodes an opaque value Google handed us (a page token may carry `+`, `/`,
     *  `=`), so it goes back exactly as received. */
    private fun queryValue(value: String): String = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

    /** [retryAfterMs]: Google's `Retry-After`, in seconds or as an HTTP date, when it sent one. */
    private data class RawResponse(val status: Int, val body: String, val retryAfterMs: Long? = null)

    /**
     * 429 and 5xx, and a 403 whose reason is a quota limit: the Admin SDK reports rate and
     * quota exhaustion as 403 (`userRateLimitExceeded`, `rateLimitExceeded`, `quotaExceeded`),
     * and treating those as a permission refusal would fail a scan -- or ask the admin for a
     * permission they already granted -- over a burst that clears on its own.
     */
    private fun isRetryable(raw: RawResponse): Boolean =
        raw.status == 429 || raw.status >= 500 || (raw.status == 403 && isRateLimit(raw.body))

    /**
     * Google's machine-readable reason for an error (`error.errors[].reason`, else
     * `error.status`), for the exception message -- never the body itself. Error bodies can
     * name users by email, and this message is logged and stored as the job's failure
     * detail. The full body is already kept as raw evidence ([recordRaw]), which is where it
     * belongs and where its retention is defined.
     */
    private fun errorReason(body: String): String {
        val error = try {
            json.readTree(body)?.get("error")
        } catch (e: Exception) {
            null
        } ?: return ""
        val reason = error["errors"]?.takeIf { it.isArray }?.firstNotNullOfOrNull { it["reason"].textOrNull() }
            ?: error["status"].textOrNull()
        return reason?.takeIf { it.matches(ERROR_REASON) }?.let { " ($it)" } ?: ""
    }

    private fun isNotYetAvailable(raw: RawResponse): Boolean {
        if (raw.status != 400) return false
        val message = try {
            json.readTree(raw.body)?.get("error")?.get("message").textOrNull()
        } catch (e: Exception) {
            null
        } ?: return false
        return message.contains("not yet available", ignoreCase = true)
    }

    private fun isRateLimit(body: String): Boolean = isGoogleRateLimit(json, body)

    /**
     * A connection reset, read timeout or other socket-level failure surfaces from
     * [RestClient] as [ResourceAccessException], not an HTTP status -- so it can't reach
     * [classify]/[fetchReportPage]'s status-based branching at all. Left unclassified, it
     * would abort the call on the first blip instead of retrying, even though transient IO is
     * the most common failure in a long paginated Reports scan (fix round 1, Finding 2).
     * Re-thrown as [RetryableGoogleException] here so it enters the same retry path as a 5xx.
     */
    private fun performGet(url: String): RawResponse =
        try {
            restClient.get()
                // A built URI, not a template string: every value in [url] is already encoded
                // (see [queryValue]), and a String would be expanded as a template -- a `{` in
                // an opaque page token read as a variable -- and encoded a second time.
                .uri(URI.create(url))
                .header("Authorization", "Bearer ${accessToken()}")
                .exchange { _, response ->
                    RawResponse(
                        response.statusCode.value(),
                        response.body.readBytes().toString(Charsets.UTF_8),
                        retryAfterMs(response.headers.getFirst("Retry-After")),
                    )
                } ?: RawResponse(0, "")
        } catch (e: ResourceAccessException) {
            throw RetryableGoogleException("Google request failed: ${e.message}", e)
        }

    private fun retryAfterMs(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        header.trim().toLongOrNull()?.let { return (it * 1000).coerceAtLeast(0) }
        return runCatching {
            java.time.Duration.between(now(), java.time.ZonedDateTime.parse(header.trim(), java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant())
                .toMillis().coerceAtLeast(0)
        }.getOrNull()
    }

    /** Never swallowed: a recorder failure propagates out of the call that triggered it. */
    private fun recordRaw(api: String, endpoint: String, requestParams: Map<String, Any?>, raw: RawResponse) {
        rawRecorder.record(api, endpoint, json.writeValueAsString(requestParams), asRecordableJson(raw.body), raw.status)
    }

    /**
     * `scan_evidence.response_body` is `jsonb not null`, and every insert casts the recorded
     * string with `?::jsonb` -- but Google's literal body is not always valid JSON. A 502/503
     * from Google's front end is routinely an HTML error page, and [performGet]'s `?:
     * RawResponse(0, "")` fallback for a null exchange result yields the empty string; either
     * one, recorded as-is, fails that `::jsonb` cast with a [org.springframework.dao.DataAccessException].
     * That exception is not a [RetryableGoogleException], so [GoogleRetry] does not retry it --
     * turning exactly the transient failure the retry logic exists for into a hard `SCAN_ERROR`,
     * and losing the evidence row Rule 9 wants for it in the process. If [body] does not parse
     * as JSON, it is wrapped as `{"raw": "<body>"}` instead (Jackson escapes it correctly) --
     * still the real, literal evidence an operator needs for a 502, now safe to insert. The
     * real HTTP status is always recorded either way; only this JSON-safety wrapping is new.
     */
    private fun asRecordableJson(body: String): String {
        // Jackson's readTree does NOT throw for blank/empty input -- it returns a
        // MissingNode, not Kotlin/Java null and not a parse exception, so the empty-body case
        // (performGet's `?: RawResponse(0, "")` fallback, or simply a 5xx with no body at
        // all) must be checked via isMissingNode explicitly. An empty string is not valid
        // JSON either way (`''::jsonb` fails the same as an HTML body does) -- both paths
        // must route through the same wrapping below.
        val parsed = try {
            json.readTree(body)
        } catch (e: Exception) {
            null
        }
        return if (parsed != null && !parsed.isMissingNode) body else json.writeValueAsString(mapOf("raw" to body))
    }

    private fun requestParamsOf(vararg pairs: Pair<String, Any?>): Map<String, Any?> =
        pairs.filter { it.second != null }.toMap()

    // ---- response parsing ----

    private data class ParsedPage<T>(val items: List<T>, val nextPageToken: String?)

    /**
     * Parses one page's array field into domain objects, guarded against two separate
     * failure modes (fix round 1, Findings 2 and 6):
     *
     *  - [arrayField] present but not a JSON array (an unexpected response shape) is treated
     *    as an empty page, the same way the usage-report path already treated a non-array
     *    `usageReports` -- rather than iterating an object's values and crashing with an
     *    unclassified NPE.
     *  - Anything else that goes wrong while parsing -- an unparseable body, a required field
     *    missing, a timestamp that doesn't parse -- is caught and reported as
     *    [PermanentGoogleException] rather than escaping as a raw [NullPointerException],
     *    [com.fasterxml.jackson.core.JsonProcessingException] or
     *    [java.time.format.DateTimeParseException]. It is never retried: retrying the same
     *    malformed body would just fail the same way again.
     */
    private fun <T> parsePage(context: String, body: String, arrayField: String, parseItem: (JsonNode) -> T): ParsedPage<T> =
        try {
            val node = json.readTree(body)
            val arrayNode = node[arrayField]
            val items = if (arrayNode != null && arrayNode.isArray) arrayNode.map(parseItem) else emptyList()
            ParsedPage(items, node["nextPageToken"].textOrNull())
        } catch (e: RetryableGoogleException) {
            throw e
        } catch (e: PermanentGoogleException) {
            throw e
        } catch (e: Exception) {
            throw PermanentGoogleException("Failed to parse Google response for $context: ${e.message}", e)
        }

    /** Google's `warnings` entry saying a date's data has only partly landed, or not at all. */
    private fun hasAvailabilityWarning(body: String): Boolean {
        val warnings = json.readTree(body)["warnings"]?.takeIf { it.isArray } ?: return false
        return warnings.any { it["code"].textOrNull() in DATA_AVAILABILITY_WARNINGS }
    }

    private fun parseUser(node: JsonNode): GoogleUser =
        GoogleUser(
            id = node["id"].asText(),
            primaryEmail = node["primaryEmail"].asText(),
            suspended = node["suspended"]?.takeIf { !it.isNull }?.asBoolean() ?: false,
            archived = node["archived"]?.takeIf { !it.isNull }?.asBoolean() ?: false,
            orgUnitPath = node["orgUnitPath"].textOrNull() ?: "/",
            creationTime = Instant.parse(node["creationTime"].asText()),
            // Never signed in is 1970-01-01, not an absent field: see GoogleTimes.kt.
            lastLoginTime = node["lastLoginTime"].textOrNull()?.let { Instant.parse(it).orNullIfNever() },
            isAdmin = adminStatus(node),
            isSuperAdmin = node["isAdmin"]?.takeIf { it.isBoolean }?.booleanValue(),
            agreedToTerms = node["agreedToTerms"]?.takeIf { it.isBoolean }?.booleanValue(),
            changePasswordAtNextLogin = node["changePasswordAtNextLogin"]?.takeIf { it.isBoolean }?.booleanValue(),
        )

    /** Either kind of admin is an admin; "not an admin" needs Google to have said no to both. */
    private fun adminStatus(node: JsonNode): Boolean? {
        fun flag(name: String) = node[name]?.takeIf { it.isBoolean }?.booleanValue()
        val superAdmin = flag("isAdmin")
        val delegated = flag("isDelegatedAdmin")
        return when {
            superAdmin == true || delegated == true -> true
            superAdmin == false && delegated == false -> false
            else -> null
        }
    }

    private fun parseLicenceAssignment(node: JsonNode): LicenceAssignment =
        LicenceAssignment(
            userId = node["userId"].asText(),
            productId = node["productId"].asText(),
            skuId = node["skuId"].asText(),
            skuName = node["skuName"].textOrNull() ?: node["skuId"].asText(),
        )

    private fun parseUsageRow(node: JsonNode): UsageReportRow {
        val entity = node["entity"]
        val userId = entity?.get("profileId").textOrNull() ?: entity?.get("userEmail").textOrNull() ?: ""
        val params = linkedMapOf<String, String?>()
        node["parameters"]?.forEach { p ->
            val name = p["name"].textOrNull() ?: return@forEach
            params[name] = p["datetimeValue"].textOrNull()
                ?: p["intValue"].textOrNull()
                ?: p["stringValue"].textOrNull()
                ?: p["boolValue"].textOrNull()
        }
        return UsageReportRow(userId, params)
    }

    private data class ActivityItem(val time: Instant, val eventCount: Int)

    private fun parseActivityItem(node: JsonNode): ActivityItem =
        ActivityItem(
            time = Instant.parse(node["id"]["time"].asText()),
            // One activity record can carry several events; an item with none still records use.
            eventCount = node["events"]?.takeIf { it.isArray }?.size()?.coerceAtLeast(1) ?: 1,
        )

    private fun JsonNode?.textOrNull(): String? = this?.takeIf { !it.isNull }?.asText()?.takeIf { it.isNotBlank() }

    companion object {

        /*
         * Field masks (pre-launch audit 2026-10-02, data minimisation). Every raw body is stored
         * as evidence and served back by the evidence endpoint, so what Google returns is what we
         * keep. Each mask is exactly what the matching parser reads plus `nextPageToken` -- widen
         * it in the same change that teaches the parser a new field, never otherwise.
         *
         *  - Users: `projection=full` with no mask stored phone numbers, postal and recovery
         *    addresses and custom schema fields, none of which the product reads.
         *  - Gemini log: the event's time and each event's `name` (the parser only counts
         *    events); drops `ipAddress`, `actor` and the event parameters.
         *  - Licences: the four fields [parseLicenceAssignment] reads.
         *
         * The usage report gets no mask: `parameters=` already limits it to the activity
         * parameters asked for, what is left (entity ids, `warnings`) is all read, and a mask
         * that dropped a parameter by mistake would turn real activity into a false dormant
         * verdict without failing anything.
         */
        private const val USER_FIELDS =
            "nextPageToken,users(id,primaryEmail,suspended,archived,orgUnitPath,creationTime,lastLoginTime,isAdmin,isDelegatedAdmin,agreedToTerms,changePasswordAtNextLogin)"
        private const val GEMINI_ACTIVITY_FIELDS = "nextPageToken,items(id/time,events/name)"
        private const val STORAGE_PARAMETERS = "accounts:used_quota_in_mb,accounts:total_quota_in_mb"
        private const val FORWARDING_EVENT = "email_forwarding_out_of_domain"
        private const val FORWARDING_PARAMETER = "email_forwarding_destination_address"
        private const val ALL_USERS = "all"
        private const val NOT_ONLY_THIS_USER = """{"omitted":"this answer could not be shown to name only the user asked about, so it was not kept"}"""
        private const val FORWARDING_FIELDS = "nextPageToken,items(id/time,actor/email,events(name,parameters(name,value)))"
        /** Spec 2026-11-19 (admin log) §1.2, verbatim: no `ipAddress`, `ownerDomain`, `resourceDetails` or `actor.profileId`. */
        const val ADMIN_LOG_FIELDS =
            "nextPageToken,items(id(time,uniqueQualifier),actor(email,callerType),events(type,name,parameters(name,value,multiValue,boolValue,intValue)))"
        /** Spec 2026-11-20 §1.1, verbatim: no `ipAddress`, no `actor`. */
        const val SIGN_IN_FIELDS = "nextPageToken,items(id/time,events(name,parameters(name,value,multiValue)))"
        /** Ruling 406: past this many pages an admin's sign-ins are PARTIAL. */
        const val MAX_SIGN_IN_PAGES = 3
        /** Spec 2026-11-20 §2.1: the one `users.get` mask for recovery; the `users` listing's mask stays as it is. */
        const val RECOVERY_FIELDS = "id,recoveryEmail,recoveryPhone"
        /** A name that needs more pages than this is unread on the scan (`TOO_MANY_EVENTS`). */
        const val MAX_ADMIN_LOG_PAGES = 5
        private const val LICENCE_FIELDS = "nextPageToken,items(userId,productId,skuId,skuName)"
        private val DATA_AVAILABILITY_WARNINGS = setOf("PARTIAL_DATA_AVAILABLE", "DATA_NOT_AVAILABLE")
        /** Optional-read outcomes that are about the one user asked for (unknown or invalid key). */
        private val PER_USER_UNAVAILABLE = setOf("HTTP_404", "HTTP_400")

        /** Spec 2026-11-20 §6: the customer report's storage bands, in the order [StorageBands] holds them. */
        val BAND_PARAMETERS = listOf(
            "accounts:num_users_used_quota_lt_50percent", "accounts:num_users_used_quota_ge_50_lt_80percent", "accounts:num_users_used_quota_ge_80percent",
        )
        const val AUTHORIZED_APPS_PARAMETER = "accounts:authorized_apps"
        private const val NO_REPORT_DATA = "NO_REPORT_DATA"
        private const val UNREADABLE_RESPONSE = "UNREADABLE_RESPONSE"
        private val DIGITS = Regex("[0-9]{1,9}")

        /** Spec 2026-11-19 §3: Licensing's answer for a product the domain most likely does not have; recorded, never shown as an error. */
        private val NOT_READABLE_FOR_DOMAIN = setOf("HTTP_400", "HTTP_404")
        /** Far beyond any real domain (5M users at 500 a page); only a runaway listing reaches it. */
        const val DEFAULT_MAX_PAGES = 10_000

        /** A Google error reason or status is a bare identifier; anything else is not echoed. */
        private val ERROR_REASON = Regex("[A-Za-z_]{1,64}")

        /**
         * The Enterprise License Manager exposes exactly one Google Workspace product --
         * every edition (Business Standard, Business Plus, Enterprise Standard, ...) is a
         * SKU under this single product id, not a separate product (this is why
         * [FixtureDomain] assigns "Google-Apps" as the productId for every seat regardless
         * of SKU). The loop in [listLicenceAssignments] exists because the API is shaped
         * "per product", not because there is a second product id to add here.
         */
        private val WORKSPACE_PRODUCT_IDS = listOf("Google-Apps")

        /**
         * Paid AI add-ons are NOT Workspace editions: they live under their own products in the
         * Licensing API (read from Google's product table, 2026-09-25) -- `101047` "Gemini"
         * (SKUs incl. `1010470009` AI Expanded Access, Gemini Meet, Gemini Security) and
         * `101068` "Gemini Business". They are read by [listAiAddOnAssignments], separately
         * from the core licences, so they can never alter the licence scan or its figure. AI
         * seats are identified by product, and shown by Google's own `skuName`, rather than by
         * a SKU table maintained here that could go stale.
         */
        val AI_ADD_ON_PRODUCT_IDS = listOf("101047", "101068")

        /** Real Google hosts -- the defaults every production caller gets. Exposed so
         *  [com.licencereclaim.scan.ScanOrchestrator.buildHttpClient] can fall back to the
         *  same values explicitly, rather than duplicating these literals, when its own
         *  caller doesn't override them (only a test pointed at a local server does). */
        const val DEFAULT_ADMIN_BASE_URL = "https://admin.googleapis.com"
        const val DEFAULT_LICENSING_BASE_URL = "https://licensing.googleapis.com"
        const val DEFAULT_CLOUD_IDENTITY_BASE_URL = "https://cloudidentity.googleapis.com"
        /** Alert center spec (2026-11-21) §2: the Alert Center API's host. Only `GET /v1beta1/alerts` is ever sent there (ruling 902). */
        const val DEFAULT_ALERT_CENTER_BASE_URL = "https://alertcenter.googleapis.com"
        /** Groups audit spec §2.3: the Groups Settings API lives on the general host (`/groups/v1/groups/{email}`). */
        const val DEFAULT_GROUPS_SETTINGS_BASE_URL = "https://www.googleapis.com"
        /** Groups audit spec §3: a group's display name is cut to this (Google allows 75). */
        const val GROUP_NAME_MAX = 120
        /** A Groups Settings value as documented (upper-case words and underscores); anything else is unknown (ruling 958). */
        val SETTING_WORD = Regex("[A-Z_]{1,64}")

        /** Settings audit spec §1.2, §2, verbatim: the masks of the three security reads (never a description or a privilege). */
        const val ORG_UNIT_FIELDS = "organizationUnits(orgUnitId,orgUnitPath,parentOrgUnitId)"
        const val POLICY_FIELDS = "nextPageToken,policies(name,policyQuery(orgUnit,group,query,sortOrder),setting(type,value),type)"
        const val ROLE_FIELDS = "nextPageToken,items(roleId,roleName,isSystemRole,isSuperAdminRole)"
        const val ROLE_ASSIGNMENT_FIELDS = "nextPageToken,items(roleAssignmentId,roleId,assignedTo,assigneeType,scopeType,orgUnitId,condition,expirationDetails)"
        /** Ruling 373: Google allows one Policy query per second per customer, across every project. */
        const val POLICY_PACING_MS = 1_100L
        const val MAX_POLICY_PAGES = 5
        const val MAX_ROLE_PAGES = 20
        const val TIME_BUDGET = "TIME_BUDGET"
        const val SERVICE_DISABLED = "SERVICE_DISABLED"
        const val SCOPE_INSUFFICIENT = "SCOPE_INSUFFICIENT"
        private const val MY_CUSTOMER = "my_customer"
        /** Spec §2.2: Google's word that the token lacks the scope, not a refusal of the domain. */
        private val SCOPE_REASONS = setOf("insufficientPermissions", "ACCESS_TOKEN_SCOPE_INSUFFICIENT")
        /** Spec §2.2: on the first name's first page, the read refused as a whole. */
        private val REFUSING_STATUSES = setOf(400, 403, 404)
        private val NOT_READABLE_STATUSES = setOf(400, 404)
        /** Ruling 904: the newest first, so a read cut short keeps the most recent alerts. */
        private const val ALERT_ORDER = "createTime desc"
        /** After these the coverage probe is not asked: the scope is gone, Google is failing, or the time is spent. */
        private val NO_PROBE_AFTER = setOf(DriveSharingRead.PERMISSION_DENIED, DriveSharingRead.TRANSIENT_ERROR, DriveSharingRead.TIME_BUDGET)
    }
}
