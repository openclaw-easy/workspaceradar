package com.licencereclaim.google

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.persistence.EvidenceRepository
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Wraps any [GoogleWorkspaceClient] and writes each call's request and response to
 * scan_evidence, so a figure shown to an admin can be traced back to the exact responses
 * that produced it (Rule 9). The delegate is unaware; the calculator is unchanged.
 *
 * Read-only like everything else here: this decorator adds no method the interface lacks.
 *
 * [json] must be Spring's autoconfigured [ObjectMapper] (or one configured the same way),
 * not a bare `ObjectMapper()` -- a vanilla mapper defaults
 * `SerializationFeature.WRITE_DATES_AS_TIMESTAMPS` to `true`, which would write
 * [GoogleUser.creationTime] / `lastLoginTime` as epoch numbers and [UsageReport.date] as a
 * `[2026, 9, 16]` array rather than an ISO-8601 string -- unreadable evidence for the human
 * this table exists to serve. There is deliberately no self-built default here: an earlier
 * version of this class built its own `ObjectMapper().findAndRegisterModules()`, which
 * registers the JSR-310 module but does not disable timestamp writing, so it silently
 * produced exactly that unreadable output. Taking [json] as a mandatory parameter forces
 * every call site to supply a correctly configured mapper rather than risk resurrecting that
 * default by accident.
 *
 * What is recorded as the "response" is the mapped domain object ([List] of [GoogleUser],
 * [List] of [LicenceAssignment], [UsageReport]) -- our parsed view of what Google returned,
 * not the raw HTTP body, and the `http_status` is a hardcoded `200`, because
 * [GoogleWorkspaceClient] surfaces neither. Live scans do not use this decorator: the
 * orchestrator wires [HttpGoogleWorkspaceClient]'s [RawResponseRecorder], which stores the
 * literal body and status of every response. This decorator serves the fixture-driven tests
 * and any client that is not the HTTP one.
 */
class RecordingGoogleWorkspaceClient(
    private val delegate: GoogleWorkspaceClient,
    private val evidence: EvidenceRepository,
    private val tenantId: UUID,
    private val scanJobId: UUID,
    private val json: ObjectMapper,
    /** Runs after every recorded response: the scan's heartbeat (audit B13). May throw to stop it. */
    private val afterRecord: () -> Unit = {},
) : GoogleWorkspaceClient {

    override fun listUsers(): List<GoogleUser> =
        delegate.listUsers().also { record("directory", "users.list", emptyMap<String, Any>(), it) }

    override fun listLicenceAssignments(): List<LicenceAssignment> =
        delegate.listLicenceAssignments()
            .also { record("licensing", "licenseAssignments.listForProduct", emptyMap<String, Any>(), it) }

    override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport =
        delegate.getUserUsageReport(date, parameters)
            .also {
                record(
                    "reports", "userUsageReport.get",
                    mapOf("date" to date.toString(), "parameters" to parameters), it,
                )
            }

    /** Only that user's row is recorded or returned, whatever the delegate answered: the evidence holds nobody else's figure. */
    override fun getSingleUserUsageReport(date: LocalDate, parameters: List<String>, userId: String): UsageReport =
        delegate.getSingleUserUsageReport(date, parameters, userId)
            .let { it.copy(rows = it.rows.filter { row -> row.userId == userId }) }
            .also {
                record(
                    "reports", "userUsageReport.get one user",
                    mapOf("date" to date.toString(), "parameters" to parameters, "userId" to userId), it,
                )
            }

    override fun listAiAddOnAssignments(): AiAddOnListing =
        delegate.listAiAddOnAssignments()
            .also { record("licensing", "aiAddOns.listForProduct", emptyMap<String, Any>(), it) }

    override fun listAddOnAssignments(): AddOnListing =
        delegate.listAddOnAssignments()
            .also { record("licensing", "addOns.listForProduct", emptyMap<String, Any>(), it) }

    /** Spec correction 7: without this the interface default would answer for every fake-driven scan. */
    override fun getAdminLogEvents(since: Map<AdminLogGroup, Instant>): AdminLogListing =
        delegate.getAdminLogEvents(since)
            .also { record("reports", "activities.list admin", since.entries.associate { it.key.name to it.value.toString() }, it) }

    /** The parsed view only: the methods seen and the phone-code time, nothing else of anyone's sign-ins. */
    override fun getSignInMethods(userEmails: List<String>, start: Instant): SignInMethodListing =
        delegate.getSignInMethods(userEmails, start)
            .also { record("reports", "activities.list login login_success", mapOf("users" to userEmails.size, "startTime" to start.toString()), it) }

    /** The parsed view only: presence as booleans, never a recovery value (spec 2026-11-20 §2.1). */
    override fun getRecoveryPresence(userIds: List<String>): RecoveryListing =
        delegate.getRecoveryPresence(userIds)
            .also { record("directory", "users.get recovery", mapOf("userIds" to userIds), it) }

    /** Settings audit spec §1.2: without these the interface defaults would answer for every fake-driven scan. */
    override fun getOrgUnits(): OrgUnitListing =
        delegate.getOrgUnits().also { record("directory", "orgunits.list", mapOf("type" to "ALL_INCLUDING_PARENT"), it) }

    override fun getPolicies(types: List<String>, budget: java.time.Duration): PolicyListing =
        delegate.getPolicies(types, budget).also { record("cloudidentity", "policies.list", mapOf("types" to types), it) }

    override fun getRoles(): RoleListing =
        delegate.getRoles().also { record("directory", "roles.list roleAssignments.list", emptyMap<String, Any>(), it) }

    /**
     * Drive sharing spec §4.1: the parsed view's codes and counts only, never an event. Without this the interface default would
     * answer for every fake-driven scan.
     */
    override fun getDriveSharingEvents(
        start: Instant, budget: java.time.Duration, probeEmails: (Set<String>) -> List<String>, ownDomains: Set<String>,
    ): DriveSharingListing =
        delegate.getDriveSharingEvents(start, budget, probeEmails, ownDomains).also { l ->
            record(
                "reports", "activities.list drive", mapOf("startTime" to start.toString(), "names" to DriveLogEvents.NAMES),
                mapOf(
                    "readByName" to l.readByName.mapValues { it.value.name }, "reasonByName" to l.reasonByName, "refused" to l.refused,
                    "eventsByName" to l.events.groupingBy { it.name }.eachCount(), "probes" to l.coverageEvents.size,
                    "probesWithOwnFile" to l.coverageEvents.values.count { it.ownFileSeen },
                ),
            )
        }

    /** Groups audit spec §3.2: the parsed view's counts and codes only, never a member. */
    override fun getGroupsAudit(budget: java.time.Duration, readSettings: Boolean): GroupsListing =
        delegate.getGroupsAudit(budget, readSettings).also { l ->
            record(
                "directory", "groups.list members.list groupssettings.get", mapOf("readSettings" to readSettings),
                mapOf(
                    "listed" to l.listed, "listComplete" to l.listComplete, "listReason" to l.listReason, "examined" to l.groups.size,
                    "settingsRead" to l.groups.count { it.settings != null }, "membersRead" to l.groups.groupingBy { it.membersRead.name }.eachCount(),
                    "settingsStop" to l.settingsStop, "membersStop" to l.membersStop,
                ),
            )
        }

    /** Token log spec §4: the parsed view's codes and counts only, never an event, an app or a person. */
    override fun getTokenLogEvents(start: Instant, budget: java.time.Duration): TokenLogListing =
        delegate.getTokenLogEvents(start, budget).also { l ->
            record(
                "reports", "activities.list token", mapOf("startTime" to start.toString(), "names" to TokenLogEvents.NAMES),
                mapOf(
                    "readByName" to l.readByName.mapValues { it.value.name }, "reasonByName" to l.reasonByName, "refused" to l.refused,
                    "eventsByName" to l.events.groupingBy { it.name }.eachCount(),
                ),
            )
        }

    /** Alert center spec §4.3: the parsed view's state, codes and counts only, never an alert's id, type or date. */
    override fun getAlerts(start: Instant, budget: java.time.Duration): AlertListing =
        delegate.getAlerts(start, budget).also { l ->
            record(
                "alertcenter", "alerts.list", mapOf("startTime" to start.toString()),
                mapOf("read" to l.read.name, "reason" to l.reason, "refused" to l.refused, "alerts" to l.alerts.size, "pages" to l.pages),
            )
        }

    /** Mobile devices spec §2: the parsed view's state, reason and counts only, never a device or an address. */
    override fun getMobileDevices(budget: java.time.Duration, ownAddresses: Set<String>): MobileDeviceListing =
        delegate.getMobileDevices(budget, ownAddresses).also { l ->
            record(
                "directory", "mobiledevices.list", mapOf("projection" to MobileDeviceRead.PROJECTION, "fields" to MobileDeviceRead.FIELDS),
                mapOf("state" to l.state.name, "reason" to l.reason, "pages" to l.pages, "devices" to l.devices.size),
            )
        }

    override fun usageAvailability(date: LocalDate, parameters: List<String>): UsageAvailability =
        delegate.usageAvailability(date, parameters)
            .also {
                record(
                    "reports", "userUsageReport.get probe",
                    mapOf("date" to date.toString(), "parameters" to parameters, "maxResults" to 1), it,
                )
            }

    override fun probeUsageParameters(date: LocalDate, parameters: List<String>): ParameterProbe =
        delegate.probeUsageParameters(date, parameters)
            .also {
                record(
                    "reports", "userUsageReport.get optional-parameters probe",
                    mapOf("date" to date.toString(), "parameters" to parameters, "maxResults" to 1), mapOf("outcome" to it.name),
                )
            }

    override fun getGeminiActivity(start: Instant, end: Instant, userEmails: Collection<String>): GeminiActivity =
        delegate.getGeminiActivity(start, end, userEmails)
            .also {
                record(
                    "reports", "activities.list gemini_in_workspace_apps",
                    mapOf("startTime" to start.toString(), "endTime" to end.toString()), it,
                )
            }

    override fun getMailForwardingEvents(start: Instant, end: Instant): ForwardingActivity =
        delegate.getMailForwardingEvents(start, end)
            .also {
                record(
                    "reports", "activities.list login email_forwarding_out_of_domain",
                    mapOf("startTime" to start.toString(), "endTime" to end.toString()), it,
                )
            }

    override fun getCustomerStorage(date: LocalDate): CustomerStorage =
        delegate.getCustomerStorage(date)
            .also { record("reports", "customerUsageReports.get accounts", mapOf("date" to date.toString()), it) }

    override fun getCustomerStorageBands(date: LocalDate): StorageBands =
        delegate.getCustomerStorageBands(date)
            .also { record("reports", "customerUsageReports.get accounts storage bands", mapOf("date" to date.toString()), it) }

    override fun getAuthorizedApps(date: LocalDate): AuthorizedApps =
        delegate.getAuthorizedApps(date)
            .also { record("reports", "customerUsageReports.get accounts authorized_apps", mapOf("date" to date.toString()), it) }

    override fun hasVaultActivity(start: Instant, end: Instant): Boolean? =
        delegate.hasVaultActivity(start, end)
            .also {
                record("reports", "activities.list vault", mapOf("startTime" to start.toString(), "endTime" to end.toString()), mapOf("used" to it))
            }

    private fun record(api: String, endpoint: String, params: Any, response: Any) {
        evidence.record(
            tenantId, scanJobId, api, endpoint,
            json.writeValueAsString(params), json.writeValueAsString(response), 200,
        )
        afterRecord()
    }
}
