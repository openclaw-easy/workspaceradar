package com.licencereclaim.google

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.web.client.RestClient
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Receives Google's literal, unparsed response body for every HTTP response this client
 * gets -- success or failure, and once per page on a paginated call. This is separate from
 * the domain objects [GoogleWorkspaceClient] hands back: if the parser below is wrong, the
 * raw body is still there to show it, rather than corroborating the parser's own mistake
 * (Rule 9, "evidence before claims"). A later task wires this to [com.licencereclaim.persistence.EvidenceRepository].
 */
fun interface RawResponseRecorder {
    fun record(api: String, endpoint: String, requestParamsJson: String, rawBody: String, httpStatus: Int)
}

/**
 * Talks to the three real Google endpoints this product ever reads from. Read-only: every
 * request is a GET, and [com.licencereclaim.ArchitectureTest] fails the build if that stops
 * being true for the two resource hosts below.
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
    private val adminBaseUrl: String = "https://admin.googleapis.com",
    private val licensingBaseUrl: String = "https://licensing.googleapis.com",
    private val maxAttempts: Int = 5,
    private val baseBackoffMs: Long = 250L,
) : GoogleWorkspaceClient {

    private val json = ObjectMapper()

    override fun listUsers(): List<GoogleUser> {
        val users = mutableListOf<GoogleUser>()
        var pageToken: String? = null
        while (true) {
            val url = buildString {
                append("$adminBaseUrl/admin/directory/v1/users?customer=$customerId&maxResults=500&projection=full")
                if (pageToken != null) append("&pageToken=$pageToken")
            }
            val requestParams = requestParamsOf("customer" to customerId, "pageToken" to pageToken)
            val body = fetch("directory", "users.list", requestParams, url)
            val node = json.readTree(body)
            node["users"]?.forEach { users += parseUser(it) }
            pageToken = node["nextPageToken"].textOrNull()
            if (pageToken == null) return users
        }
    }

    override fun listLicenceAssignments(): List<LicenceAssignment> {
        val assignments = mutableListOf<LicenceAssignment>()
        for (productId in WORKSPACE_PRODUCT_IDS) {
            var pageToken: String? = null
            while (true) {
                val url = buildString {
                    append("$licensingBaseUrl/apps/licensing/v1/product/$productId/users?customerId=$customerId&maxResults=100")
                    if (pageToken != null) append("&pageToken=$pageToken")
                }
                val requestParams = requestParamsOf("productId" to productId, "customerId" to customerId, "pageToken" to pageToken)
                val body = fetch("licensing", "licenseAssignments.listForProduct", requestParams, url)
                val node = json.readTree(body)
                node["items"]?.forEach { assignments += parseLicenceAssignment(it) }
                pageToken = node["nextPageToken"].textOrNull()
                if (pageToken == null) break
            }
        }
        return assignments
    }

    override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport {
        val rows = mutableListOf<UsageReportRow>()
        var pageToken: String? = null
        val dateStr = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
        val paramsCsv = parameters.joinToString(",")
        while (true) {
            val url = buildString {
                append("$adminBaseUrl/admin/reports/v1/usage/users/all/dates/$dateStr?parameters=$paramsCsv&maxResults=1000")
                if (pageToken != null) append("&pageToken=$pageToken")
            }
            val requestParams = requestParamsOf("date" to dateStr, "parameters" to paramsCsv, "pageToken" to pageToken)
            when (val page = fetchReportPage(requestParams, url)) {
                is ReportPage.NotFound -> return UsageReport(date, rows)
                is ReportPage.Data -> {
                    val node = json.readTree(page.body)
                    val reports = node["usageReports"]
                    if (reports != null && reports.isArray) {
                        reports.forEach { rows += parseUsageRow(it) }
                    }
                    pageToken = node["nextPageToken"].textOrNull()
                    if (pageToken == null) return UsageReport(date, rows)
                }
            }
        }
    }

    // ---- HTTP + retry plumbing ----

    private fun fetch(api: String, endpoint: String, requestParams: Map<String, Any?>, url: String): String =
        GoogleRetry.withBackoff(maxAttempts, baseBackoffMs) {
            val raw = performGet(url)
            recordRaw(api, endpoint, requestParams, raw)
            classify(api, endpoint, raw)
        }

    private sealed interface ReportPage {
        data class Data(val body: String) : ReportPage
        data object NotFound : ReportPage
    }

    private fun fetchReportPage(requestParams: Map<String, Any?>, url: String): ReportPage =
        GoogleRetry.withBackoff(maxAttempts, baseBackoffMs) {
            val raw = performGet(url)
            recordRaw("reports", "userUsageReport.get", requestParams, raw)
            when {
                raw.status in 200..299 -> ReportPage.Data(raw.body)
                // Google returns 404 for a date whose usage data has not landed yet -- that
                // is the "data has not landed" case SnapshotDateResolver depends on, and it
                // must never be allowed to look like an error (it isn't retried either: the
                // date won't suddenly exist a moment later).
                raw.status == 404 -> ReportPage.NotFound
                raw.status == 429 || raw.status >= 500 ->
                    throw RetryableGoogleException("Google reports.userUsageReport.get returned ${raw.status}")
                else ->
                    throw PermanentGoogleException("Google reports.userUsageReport.get returned ${raw.status}: ${raw.body}")
            }
        }

    private fun classify(api: String, endpoint: String, raw: RawResponse): String = when {
        raw.status in 200..299 -> raw.body
        raw.status == 429 || raw.status >= 500 ->
            throw RetryableGoogleException("Google $api.$endpoint returned ${raw.status}")
        else ->
            throw PermanentGoogleException("Google $api.$endpoint returned ${raw.status}: ${raw.body}")
    }

    private data class RawResponse(val status: Int, val body: String)

    private fun performGet(url: String): RawResponse =
        restClient.get()
            .uri(url)
            .header("Authorization", "Bearer ${accessToken()}")
            .exchange { _, response ->
                RawResponse(response.statusCode.value(), response.body.readBytes().toString(Charsets.UTF_8))
            } ?: RawResponse(0, "")

    /** Never swallowed: a recorder failure propagates out of the call that triggered it. */
    private fun recordRaw(api: String, endpoint: String, requestParams: Map<String, Any?>, raw: RawResponse) {
        rawRecorder.record(api, endpoint, json.writeValueAsString(requestParams), raw.body, raw.status)
    }

    private fun requestParamsOf(vararg pairs: Pair<String, Any?>): Map<String, Any?> =
        pairs.filter { it.second != null }.toMap()

    // ---- response parsing ----

    private fun parseUser(node: JsonNode): GoogleUser =
        GoogleUser(
            id = node["id"].asText(),
            primaryEmail = node["primaryEmail"].asText(),
            suspended = node["suspended"]?.takeIf { !it.isNull }?.asBoolean() ?: false,
            archived = node["archived"]?.takeIf { !it.isNull }?.asBoolean() ?: false,
            orgUnitPath = node["orgUnitPath"].textOrNull() ?: "/",
            creationTime = Instant.parse(node["creationTime"].asText()),
            lastLoginTime = node["lastLoginTime"].textOrNull()?.let { Instant.parse(it) },
        )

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

    private fun JsonNode?.textOrNull(): String? = this?.takeIf { !it.isNull }?.asText()?.takeIf { it.isNotBlank() }

    companion object {
        /**
         * The Enterprise License Manager exposes exactly one Google Workspace product --
         * every edition (Business Standard, Business Plus, Enterprise Standard, ...) is a
         * SKU under this single product id, not a separate product (this is why
         * [FixtureDomain] assigns "Google-Apps" as the productId for every seat regardless
         * of SKU). The loop in [listLicenceAssignments] exists because the API is shaped
         * "per product", not because there is a second product id to add here.
         */
        private val WORKSPACE_PRODUCT_IDS = listOf("Google-Apps")
    }
}
