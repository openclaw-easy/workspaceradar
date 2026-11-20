package com.licencereclaim.google

import java.time.Instant
import java.time.LocalDate

/**
 * Fixture-driven implementation. [availableDates] models Google's reporting lag: a request
 * for a date outside it returns an empty report, exactly as the real API does. [partialDates]
 * models Google's partial-data warning: rows come back, flagged as only partly landed.
 */
class FakeGoogleWorkspaceClient(
    private val users: List<GoogleUser>,
    private val licences: List<LicenceAssignment>,
    private val usageByDate: Map<LocalDate, List<UsageReportRow>>,
    private val availableDates: Set<LocalDate> = usageByDate.keys,
    /** Paid AI add-on assignments. Defaults to a successfully read, empty listing -- a domain
     *  with no AI product -- so every existing construction keeps its meaning. */
    private val aiAddOns: AiAddOnListing = AiAddOnListing(emptyList(), fetched = true),
    /** Gemini-in-Workspace-apps events as (user email, time). */
    private val geminiEvents: List<Pair<String, Instant>> = emptyList(),
    /** False simulates a tenant who has not granted the activity-report permission. */
    private val geminiActivityAvailable: Boolean = true,
    /** Out-of-domain forwarding turned on, as the login audit log reports it. Null simulates a
     *  log that could not be read. Defaults to a read log with nobody forwarding. */
    private val forwardingEvents: List<ForwardingEvent>? = emptyList(),
    private val partialDates: Set<LocalDate> = emptySet(),
    /** False simulates a hygiene report Google has no data for: the hygiene stage records "could not check". */
    private val hygieneAvailable: Boolean = true,
    /** Parameters this domain's Google refuses: a probe naming one is REJECTED on a landed date, and a report naming one throws, as Google's 400 does. */
    private val rejectedParameters: Set<String> = emptySet(),
    /** Spec 2026-11-19 §3: the add-on listing. Defaults to every product read and empty: a domain with no add-on. */
    private val addOns: AddOnListing = AddOnListing(emptyList(), AddOnProducts.IDS.associateWith { AddOnRead.READ }),
    /** Spec 2026-11-19 (admin log): the admin log. Defaults to every name read and empty: a domain whose admins changed nothing. */
    private val adminLog: AdminLogListing = AdminLogListing.allRead(emptyList()),
    /** Settings audit spec §1.2: the org units. Defaults to unknown: a scan with the reads on and no fixture of them. */
    private val orgUnits: OrgUnitListing = OrgUnitListing.unavailable("NOT_SUPPORTED"),
    /** The policies, every asked type read; null: the Policy API's default answer, every type unread. */
    private val policies: List<SettingPolicy>? = null,
    private val roles: RoleListing = RoleListing.unavailable("NOT_SUPPORTED"),
) : GoogleWorkspaceClient {

    /** How many times each security read was asked: a gate that is off must leave these at zero. */
    var orgUnitReads = 0
    var policyReads = 0
    var roleReads = 0

    override fun getOrgUnits(): OrgUnitListing = orgUnits.also { orgUnitReads++ }

    override fun getPolicies(types: List<String>, budget: java.time.Duration): PolicyListing {
        policyReads++
        val read = policies ?: return PolicyListing.unavailable(types, "NOT_SUPPORTED")
        return PolicyListing(read.filter { it.settingType in types }, types.associateWith { PolicyTypeRead.READ })
    }

    override fun getRoles(): RoleListing = roles.also { roleReads++ }

    override fun getMailForwardingEvents(start: Instant, end: Instant): ForwardingActivity =
        forwardingEvents?.let { es -> ForwardingActivity(es.filter { it.at >= start && it.at < end }, fetched = true, windowStart = start, windowEnd = end) }
            ?: ForwardingActivity.unavailable(start, end, "HTTP_403")

    /** Every date asked about, by a probe or a full report. */
    val requestedDates: MutableList<LocalDate> = mutableListOf()
    val probedDates: MutableList<LocalDate> = mutableListOf()
    val reportDates: MutableList<LocalDate> = mutableListOf()

    override fun listUsers(): List<GoogleUser> = users

    override fun listLicenceAssignments(): List<LicenceAssignment> = licences

    /** The parameter list each probe asked for, in order. */
    val probedParameters: MutableList<List<String>> = mutableListOf()

    override fun usageAvailability(date: LocalDate, parameters: List<String>): UsageAvailability {
        refuseRejected(parameters)
        requestedDates += date
        probedDates += date
        probedParameters += parameters
        val rows = if (date in availableDates) usageByDate[date].orEmpty() else emptyList()
        return UsageReport(date, rows, incomplete = date in partialDates).availability
    }

    override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport {
        refuseRejected(parameters)
        requestedDates += date
        reportDates += date
        if (date !in availableDates) return UsageReport(date, emptyList())
        if (!hygieneAvailable && parameters.containsAll(com.licencereclaim.hygiene.HygieneEngine.PARAMETERS)) return UsageReport(date, emptyList())
        val rows = usageByDate[date].orEmpty().map { row ->
            UsageReportRow(row.userId, row.parameters.filterKeys { it in parameters })
        }
        return UsageReport(date, rows, incomplete = date in partialDates)
    }

    /** Each probe asked for: the date and the parameters. */
    val probes: MutableList<Pair<LocalDate, List<String>>> = mutableListOf()

    override fun probeUsageParameters(date: LocalDate, parameters: List<String>): ParameterProbe {
        probes += date to parameters
        if (date !in availableDates) return ParameterProbe.NOT_LANDED
        return if (parameters.any { it in rejectedParameters }) ParameterProbe.REJECTED else ParameterProbe.ACCEPTED
    }

    private fun refuseRejected(parameters: List<String>) {
        if (parameters.any { it in rejectedParameters }) throw PermanentGoogleException("Google reports.userUsageReport.get returned 400")
    }

    /** Each one-user report asked for: the date, the parameters and the user. */
    val singleUserReports: MutableList<Triple<LocalDate, List<String>, String>> = mutableListOf()

    override fun getSingleUserUsageReport(date: LocalDate, parameters: List<String>, userId: String): UsageReport {
        singleUserReports += Triple(date, parameters, userId)
        if (date !in availableDates) return UsageReport(date, emptyList())
        val rows = usageByDate[date].orEmpty().filter { it.userId == userId }.map { row ->
            UsageReportRow(row.userId, row.parameters.filterKeys { it in parameters })
        }
        return UsageReport(date, rows, incomplete = date in partialDates)
    }

    override fun listAiAddOnAssignments(): AiAddOnListing = aiAddOns
    override fun listAddOnAssignments(): AddOnListing = addOns

    /** Each `since` the admin-log read was asked with. */
    val adminLogAsked: MutableList<Map<AdminLogGroup, Instant>> = mutableListOf()

    override fun getAdminLogEvents(since: Map<AdminLogGroup, Instant>): AdminLogListing {
        adminLogAsked += since
        return adminLog.copy(events = adminLog.events.filter { e -> since[e.group]?.let { !e.at.isBefore(it) } ?: false })
    }

    override fun getGeminiActivity(start: Instant, end: Instant, userEmails: Collection<String>): GeminiActivity {
        if (!geminiActivityAvailable) {
            return GeminiActivity(emptyMap(), fetched = false, windowStart = start, windowEnd = end, unavailableReason = "PERMISSION_DENIED")
        }
        val asked = userEmails.mapTo(HashSet()) { it.lowercase() }
        val byUser = geminiEvents
            .filter { (email, at) -> email.lowercase() in asked && !at.isBefore(start) && at.isBefore(end) }
            .groupBy({ it.first.lowercase() }, { it.second })
            .mapValues { (_, times) -> GeminiUserActivity(times.size, times.max()) }
        return GeminiActivity(byUser, fetched = true, windowStart = start, windowEnd = end)
    }
}
