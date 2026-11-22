package com.licencereclaim.google

import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/**
 * Every Google read the product makes. Read-only by construction: no method on this
 * interface mutates anything. Rule 8 (CLAUDE.md): we change nothing without the admin's explicit
 * approval of that specific change, and every change is traceable to the approval and to Google's
 * response. Today no Google write exists; step 2 adds the allow-listed write package
 * (`google/write/`, agent spec §4.6), never this interface.
 */
interface GoogleWorkspaceClient {
    fun listUsers(): List<GoogleUser>
    fun listLicenceAssignments(): List<LicenceAssignment>
    fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport

    /**
     * One user's usage report for [date], in one request, never the whole domain: for a figure that is needed for a few
     * users and is nobody else's business, so that neither we nor the evidence ever hold it for the rest. Only that user's
     * row comes back. No default on purpose: every client has to answer this itself, and none can fall back to the
     * all-users report. Rows empty or [UsageReport.incomplete] mean what they mean for [getUserUsageReport].
     */
    fun getSingleUserUsageReport(date: LocalDate, parameters: List<String>, userId: String): UsageReport

    /**
     * How much usage data Google has for [date], from a single one-row page (audit B10). The
     * same classification as [UsageReport.availability]. [parameters] are the ones the scan will
     * then ask for (2026-10-10 audit): Accounts data lands before Gmail/Drive's, so probing one
     * Accounts parameter called a date complete whose full report Google then flagged partial.
     */
    fun usageAvailability(date: LocalDate, parameters: List<String>): UsageAvailability

    /**
     * Whether Google accepts [parameters] in a user usage request for [date] (spec 2026-11-19 §1), from a one-row page.
     * A client that cannot ask answers [ParameterProbe.ACCEPTED]: the scan then reads exactly what it would without the guard.
     */
    fun probeUsageParameters(date: LocalDate, parameters: List<String>): ParameterProbe = ParameterProbe.ACCEPTED

    /** Paid AI add-on assignments. Never throws for a readable-but-refused listing: it reports
     *  `fetched = false` instead, so the core scan is never failed by the AI view. */
    fun listAiAddOnAssignments(): AiAddOnListing

    /**
     * Every other licence product's assignments (spec 2026-11-19 §3). Optional like the AI listing: never throws, and a
     * client that cannot read it says every product is unread.
     */
    fun listAddOnAssignments(): AddOnListing = AddOnListing.unavailable("NOT_SUPPORTED")

    /**
     * Spec 2026-11-19 (admin log) §1: the 42 event names of [AdminLogEvents], each read on its own from [since] for its group
     * up to now. Optional like the add-on listing: never throws, and a client that cannot read it says every name is unread.
     */
    fun getAdminLogEvents(since: Map<AdminLogGroup, Instant>): AdminLogListing = AdminLogListing.unavailable("NOT_SUPPORTED")

    /**
     * Spec 2026-11-20 §1.1: each of [userEmails]' (admins only, capped by the caller) `login_success` events from [start], for
     * the second-step methods they used. Optional: never throws; a client that cannot read it says every admin is unread.
     */
    fun getSignInMethods(userEmails: List<String>, start: Instant): SignInMethodListing = SignInMethodListing.unavailable("NOT_SUPPORTED")

    /**
     * Spec 2026-11-20 §2.1: for each of [userIds] (super admins only, capped by the caller), whether a recovery email and phone
     * are set, reduced to presence inside the client. Optional: never throws; a client that cannot read it says unread.
     */
    fun getRecoveryPresence(userIds: List<String>): RecoveryListing = RecoveryListing.unavailable("NOT_SUPPORTED")

    /** Gemini-in-Workspace-apps activity over `[start, end)` for [userEmails] only -- the add-on
     *  holders being judged, never the whole domain (audit B9). Same contract as
     *  [listAiAddOnAssignments]: unavailability is reported, not thrown. */
    fun getGeminiActivity(start: Instant, end: Instant, userEmails: Collection<String>): GeminiActivity

    /**
     * Who turned on forwarding of their mail to an outside address in [start]..[end] (feature 14).
     * Optional like the Gemini log: a client that can't read it says "could not check".
     */
    fun getMailForwardingEvents(start: Instant, end: Instant): ForwardingActivity =
        ForwardingActivity.unavailable(start, end, "NOT_SUPPORTED")

    /**
     * Spec 2026-11-20 §6: the customer report's three storage bands for [date], a request of its own so a refused name cannot
     * cost the edition check. Optional: never throws; a client that cannot ask says unread.
     */
    fun getCustomerStorageBands(date: LocalDate): StorageBands = StorageBands.unavailable("NOT_SUPPORTED")

    /** Spec 2026-11-20 §7: the customer report's third-party app list for [date], a request of its own. Optional, never throws. */
    fun getAuthorizedApps(date: LocalDate): AuthorizedApps = AuthorizedApps.unavailable("NOT_SUPPORTED")

    /** The domain's pooled storage on [date] (feature 15). Optional: unknown is never zero. */
    fun getCustomerStorage(date: LocalDate): CustomerStorage = CustomerStorage(false, null, null, null, "NOT_SUPPORTED")

    /**
     * Whether anyone used Google Vault in [start]..[end] (feature 15: Vault is a Business Plus
     * feature). Null when it could not be checked -- never read as "no".
     */
    fun hasVaultActivity(start: Instant, end: Instant): Boolean? = null

    /**
     * Settings audit spec §1.2: every organisational unit, the root included. Optional: never throws, and a client that
     * cannot read it says so; without it no setting can be placed, so the settings are unknown (ruling 371).
     */
    fun getOrgUnits(): OrgUnitListing = OrgUnitListing.unavailable("NOT_SUPPORTED")

    /**
     * Settings audit spec §1.2: the Cloud Identity policies of [types] (of [PolicySettings.TYPES]), one listing per type, paced
     * and stopped after [budget] (ruling 373). Optional: never throws; a type not read is unread, never "nothing set".
     */
    fun getPolicies(types: List<String>, budget: Duration): PolicyListing = PolicyListing.unavailable(types, "NOT_SUPPORTED")

    /** Settings audit spec §2: the admin roles and who holds them. Optional: never throws; unread is unknown. */
    fun getRoles(): RoleListing = RoleListing.unavailable("NOT_SUPPORTED")

    /**
     * Drive sharing spec (2026-11-21) §2.1-§2.2: the eight names of [DriveLogEvents], each read on its own from [start] up to now,
     * the whole read stopped after [budget] (no request started past it). Then the coverage probe (§3.4): [probeEmails] is given
     * the owner addresses the main read saw (lower-cased, shared drive items left out) and answers which seats to ask about; at
     * most [DriveSharingRead.MAX_PROBES] are. [ownDomains]: the tenant's own domains, for what the evidence keeps verbatim (§4.3).
     * Optional: never throws for Google's answers, and a client that cannot read it says every name is unread.
     */
    fun getDriveSharingEvents(
        start: Instant, budget: Duration, probeEmails: (Set<String>) -> List<String>, ownDomains: Set<String>,
    ): DriveSharingListing = DriveSharingListing.unavailable(DriveSharingRead.NOT_SUPPORTED)

    /**
     * Token log spec (2026-11-21) §2: the three names of [TokenLogEvents], each read on its own from [start] up to now, inside
     * [budget]. Optional: the default answers UNREAD `NOT_SUPPORTED` and never throws.
     */
    fun getTokenLogEvents(start: Instant, budget: Duration): TokenLogListing = TokenLogListing.unavailable(TokenLogRead.NOT_SUPPORTED)

    /**
     * Alert center spec (2026-11-21) §2: Google's alerts created since [start], through `alerts.list` only, inside [budget].
     * Optional: the default answers UNREAD `NOT_SUPPORTED` and never throws. There is no method to delete, restore or change an
     * alert anywhere in Radar (ruling 902).
     */
    fun getAlerts(start: Instant, budget: Duration): AlertListing = AlertListing.unavailable(AlertCenterRead.NOT_SUPPORTED)

    /**
     * Mobile devices spec (2026-11-21) §2: the domain's phones and tablets from Directory `mobiledevices.list`, read-only, masked to
     * [MobileDeviceRead.FIELDS], inside [budget]. Optional: never throws for Google's answers; the default answers UNREAD
     * `NOT_SUPPORTED`. [ownAddresses]: the scan's users (lower-cased); any other owner address reaches the evidence only as
     * `***@domain` (ruling 1028).
     */
    fun getMobileDevices(budget: Duration, ownAddresses: Set<String> = emptySet()): MobileDeviceListing =
        MobileDeviceListing.unavailable(MobileDeviceRead.NOT_SUPPORTED)

    /**
     * Groups audit spec (2026-11-21) §2: the groups, their direct members and (with [readSettings]) their settings, capped and inside
     * [budget]. Optional: the default answers unread `NOT_SUPPORTED` and never throws. Never writes: the Groups Settings scope is
     * Google's "view and manage", and Radar only calls `groups.get` (ruling 951).
     */
    fun getGroupsAudit(budget: Duration, readSettings: Boolean): GroupsListing = GroupsListing.unavailable(GroupsRead.NOT_SUPPORTED, readSettings)
}
