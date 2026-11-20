package com.licencereclaim.google

import java.time.Instant
import java.time.LocalDate

data class GoogleUser(
    val id: String,
    val primaryEmail: String,
    val suspended: Boolean,
    val archived: Boolean,
    val orgUnitPath: String,
    val creationTime: Instant,
    val lastLoginTime: Instant?,
    /** Directory's `isAdmin` (super admin) or `isDelegatedAdmin`: true if either is, false only when
     *  Google said no to both, null when it sent neither. Read because the usage report's
     *  `accounts:num_roles_assigned` can be missing (live scan, 2026-10-13: a super admin showed as
     *  "no admin known" on the Security screen). */
    val isAdmin: Boolean? = null,
    /** Directory's `isAdmin` flag alone: a delegated admin is not one. Null when Google did not send it. */
    val isSuperAdmin: Boolean? = null,
    /** Spec 2026-11-19 §2: Directory's `agreedToTerms`; false is Google's word that nobody completed a first sign-in. Null when not sent. */
    val agreedToTerms: Boolean? = null,
    /** Directory's `changePasswordAtNextLogin`. Never used alone: an admin can set it on an account in daily use. Null when not sent. */
    val changePasswordAtNextLogin: Boolean? = null,
)

/** From the Enterprise License Manager. Carries SKU identity only -- there is no price
 *  field in this API, which is why pricing is resolved separately (spec section 2.1). */
data class LicenceAssignment(
    val userId: String,
    val productId: String,
    val skuId: String,
    val skuName: String,
)

data class UsageReportRow(val userId: String, val parameters: Map<String, String?>)

/**
 * How much of one date's usage data Google has published. Google returns no rows for a date whose
 * data has not landed ([NONE]), and rows plus a `PARTIAL_DATA_AVAILABLE` / `DATA_NOT_AVAILABLE`
 * warning for a date where some applications have landed and others not ([PARTIAL]).
 *
 * A [PARTIAL] date is real data with a gap in it: activity it shows happened, but the absence of
 * activity proves nothing, because the missing application may hold it. Live scan, 2026-10-13: a
 * new domain's Gmail stayed "not available right now" on every date for a week, so a rule that
 * treated PARTIAL as NONE failed every scan of that domain.
 */
enum class UsageAvailability { NONE, PARTIAL, COMPLETE }

/**
 * What Google made of a one-row request for some usage parameters on one date ([GoogleWorkspaceClient.probeUsageParameters],
 * spec 2026-11-19 §1). [NOT_LANDED] says nothing about the names: the date had no data to answer with.
 */
enum class ParameterProbe { ACCEPTED, REJECTED, NOT_LANDED, UNAVAILABLE }

/**
 * [incomplete] is true when Google flagged the date as only partly landed (see [UsageAvailability]).
 * Its rows are still real: [ReclamationCalculator][com.licencereclaim.scan.ReclamationCalculator]
 * counts the activity in them, and never reads a missing activity in them as idleness.
 */
data class UsageReport(val date: LocalDate, val rows: List<UsageReportRow>, val incomplete: Boolean = false) {
    val availability: UsageAvailability get() = when {
        rows.isEmpty() -> UsageAvailability.NONE
        incomplete -> UsageAvailability.PARTIAL
        else -> UsageAvailability.COMPLETE
    }

    /** Every application landed: the absence of a user or of a signal is itself a fact. */
    val hasData: Boolean get() = availability == UsageAvailability.COMPLETE
}

/**
 * Who holds a paid AI add-on (Gemini products `101047`/`101068`), read separately from the core
 * Workspace licences so that a domain without any AI product -- or a failure reading one -- can
 * never disturb the licence scan or its savings figure.
 *
 * [fetched] is false when the listing could not be read (permission refused, an unexpected
 * status). **`fetched = false` must never be read as "this domain has no AI seats"**: that is
 * exactly the absence-of-data-read-as-a-finding mistake the rest of the product refuses to make.
 */
data class AiAddOnListing(
    val assignments: List<LicenceAssignment>,
    val fetched: Boolean,
    val unavailableReason: String? = null,
)

/** How one add-on product's listing went (ruling 176). */
enum class AddOnRead { READ, NOT_READABLE, UNREAD }

/**
 * The add-on licence assignments of every product in [AddOnProducts] (spec 2026-11-19 §3), read one product at a time.
 * A product [AddOnRead.NOT_READABLE] (Google answered 400 or 404: most likely the domain has none) or [AddOnRead.UNREAD]
 * (refused, failed or not understood) is unknown on this read, never "none", and none of its assignments is here.
 */
data class AddOnListing(
    val assignments: List<LicenceAssignment>,
    val readByProduct: Map<String, AddOnRead>,
    val reasonByProduct: Map<String, String> = emptyMap(),
) {
    val unreadProducts: Set<String> get() = readByProduct.filterValues { it == AddOnRead.UNREAD }.keys
    val notReadableProducts: Set<String> get() = readByProduct.filterValues { it == AddOnRead.NOT_READABLE }.keys

    companion object {
        fun unavailable(reason: String) =
            AddOnListing(emptyList(), AddOnProducts.IDS.associateWith { AddOnRead.UNREAD }, AddOnProducts.IDS.associateWith { reason })
    }
}

/** How one admin-log event name's listing went (spec 2026-11-19 admin log §1.2, ruling 193's pattern). */
enum class AdminLogRead { READ, NOT_READABLE, UNREAD }

/**
 * One event from Google's `admin` audit log, of a name in [AdminLogEvents]. [key] is Google's own identity
 * (`{id.time}|{id.uniqueQualifier}|{name}|{index}`, rulings 201 and 202). Addresses are lower-cased; [details] is already the
 * whitelist ([AdminLogParameters.details]). [renamedTo] is `RENAME_USER`'s `NEW_VALUE`, only for that event.
 */
data class AdminLogEvent(
    val key: String,
    val name: String,
    val group: AdminLogGroup,
    val at: Instant,
    val actorEmail: String?,
    val actorCallerType: String?,
    val userEmail: String?,
    val destinationUserEmail: String?,
    val renamedTo: String?,
    val details: Map<String, Any> = emptyMap(),
)

/**
 * The admin log as one scan read it, name by name. A name [AdminLogRead.NOT_READABLE] (400 or 404 on its first page) or
 * [AdminLogRead.UNREAD] (refused, failed, too many events, not understood) is unknown on this read, never "none", and none
 * of its events is here.
 */
data class AdminLogListing(
    val events: List<AdminLogEvent>,
    val readByName: Map<String, AdminLogRead>,
    val reasonByName: Map<String, String> = emptyMap(),
) {
    val readNames: Set<String> get() = readByName.filterValues { it == AdminLogRead.READ }.keys
    val unreadNames: Set<String> get() = readByName.filterValues { it == AdminLogRead.UNREAD }.keys
    val notReadableNames: Set<String> get() = readByName.filterValues { it == AdminLogRead.NOT_READABLE }.keys

    companion object {
        fun unavailable(reason: String) = AdminLogListing(
            emptyList(), AdminLogEvents.NAMES.associateWith { AdminLogRead.UNREAD }, AdminLogEvents.NAMES.associateWith { reason },
        )

        fun allRead(events: List<AdminLogEvent>) = AdminLogListing(events, AdminLogEvents.NAMES.associateWith { AdminLogRead.READ })
    }
}

/** One user's Gemini-in-Workspace-apps activity over a window: how many events, and the latest. */
data class GeminiUserActivity(val eventCount: Int, val lastActivityAt: Instant)

/**
 * Per-user Gemini activity in Workspace apps over `[windowStart, windowEnd)`, keyed by the
 * user's email lower-cased. Same honesty rule as [AiAddOnListing]: [fetched] false means we do
 * not know, never that nobody used Gemini.
 *
 * Coverage limit, stated wherever this is shown: the source log is Gemini *inside Workspace
 * apps*. Use of products it does not cover (e.g. NotebookLM, the standalone Gemini app) is
 * invisible here, so "no events" means "no Gemini activity in Workspace apps", not "unused".
 *
 * [unavailableUsers] (lower-cased emails, 2026-10-10 audit): holders whose own log could not be
 * read while the rest were. The same honesty rule, per holder: absent from [byUserEmail] means
 * nothing to them -- never "no activity".
 */
data class GeminiActivity(
    val byUserEmail: Map<String, GeminiUserActivity>,
    val fetched: Boolean,
    val windowStart: Instant,
    val windowEnd: Instant,
    val unavailableReason: String? = null,
    val unavailableUsers: Set<String> = emptySet(),
)

/**
 * A user turned on forwarding of their mail to an address outside the domain (Reports API, login
 * audit log, `email_forwarding_out_of_domain`). Only the destination's domain is kept: the outside
 * address belongs to someone who is not the customer's user, and the domain is all the finding needs.
 * Google logs the switch being turned on, not off, so this says forwarding was set up, not that it
 * is still running.
 */
data class ForwardingEvent(val actorEmail: String, val destinationDomain: String, val at: Instant)

/** The forwarding audit read for one window. [fetched] false means "could not check", never "none". */
data class ForwardingActivity(
    val events: List<ForwardingEvent>,
    val fetched: Boolean,
    val windowStart: Instant,
    val windowEnd: Instant,
    val unavailableReason: String? = null,
) {
    companion object {
        fun unavailable(start: Instant, end: Instant, reason: String) = ForwardingActivity(emptyList(), false, start, end, reason)
    }
}

/**
 * The domain's pooled storage on one report date (customer usage report, `accounts:` family):
 * [usedMb] is the total across users and shared drives, [totalMb] the pool the domain has. A
 * read that found no data for the date is [fetched] false -- "unknown", never zero.
 */
data class CustomerStorage(
    val fetched: Boolean,
    val reportDate: java.time.LocalDate?,
    val usedMb: Long?,
    val totalMb: Long?,
    val unavailableReason: String? = null,
)

/**
 * Re-keys licence assignments from what Google's Licensing API names a holder by -- their
 * current primary email, in whatever case it chooses -- to the Directory user id every seat,
 * activity row and price line in this product is keyed by. Done once, where the assignments
 * enter the pipeline, so nothing downstream has to know Licensing speaks a different key.
 *
 * Matched on the email case-insensitively, then on the Directory id (an older record, or a
 * test double, may already carry the id). An assignment that matches neither is returned
 * unchanged; [matchedToDirectory] is the form that separates those out.
 */
fun List<LicenceAssignment>.keyedByDirectoryId(users: List<GoogleUser>): List<LicenceAssignment> {
    val idByEmail = users.associate { it.primaryEmail.lowercase() to it.id }
    val ids = users.mapTo(HashSet()) { it.id }
    return map { assignment ->
        val id = idByEmail[assignment.userId.lowercase()]
            ?: assignment.userId.takeIf { it in ids }
            ?: return@map assignment
        assignment.copy(userId = id)
    }
}

/** [matched] re-keyed to Directory ids; [unmatched] as Licensing sent them, naming no Directory user. */
data class DirectoryMatch(val matched: List<LicenceAssignment>, val unmatched: List<LicenceAssignment>)

/**
 * [keyedByDirectoryId], split (2026-10-10 audit). Licensing lags Directory after a rename or a
 * delete, so a licence can name an address no Directory user has any more. Failing the whole scan
 * over one such licence -- the old behaviour -- left the admin with no figure at all; the caller
 * now leaves [DirectoryMatch.unmatched] out (never priced, never judged) and records them.
 */
fun List<LicenceAssignment>.matchedToDirectory(users: List<GoogleUser>): DirectoryMatch {
    val ids = users.mapTo(HashSet()) { it.id }
    val (matched, unmatched) = keyedByDirectoryId(users).zip(this).partition { (keyed, _) -> keyed.userId in ids }
    return DirectoryMatch(matched.map { it.first }, unmatched.map { it.second })
}

/**
 * Spec 2026-11-20 §1.1: how one admin's `login_success` listing went. [PARTIAL]: more pages than Radar reads, so a method seen
 * counts and nothing is claimed absent. [UNREAD]: refused, failed or not understood.
 */
enum class SignInState { READ, PARTIAL, UNREAD }

/** Spec 2026-11-20 §2.1: [READ] only for a 200 whose `id` is the one asked; anything else is [UNREAD], never "not set". */
enum class RecoveryState { READ, UNREAD }

/** Spec 2026-11-20 §6: the storage bands' read. [NOT_READABLE]: Google answered 400 or 404. */
enum class ReadState { READ, UNREAD, NOT_READABLE }

/**
 * Spec 2026-11-20 §7: the app list's read. [NONE_LISTED] only for a present, empty list; [UNREADABLE] for any shape Radar cannot
 * count (ruling 434), unknown and never "no apps".
 */
enum class AppsState { READ, NONE_LISTED, UNREADABLE, UNREAD, NOT_READABLE }

/**
 * Spec 2026-11-20 §6: Google's count of users by how much of their storage quota they used, on [reportDate]. Domain counts
 * only: nobody's own figure. A null band is unknown; [state] [ReadState.READ] needs at least one band.
 */
data class StorageBands(
    val state: ReadState,
    val reportDate: LocalDate?,
    val lt50: Int?,
    val ge50lt80: Int?,
    val ge80: Int?,
    val reason: String?,
) {
    companion object {
        fun unavailable(reason: String, state: ReadState = ReadState.UNREAD, date: LocalDate? = null) =
            StorageBands(state, date, null, null, null, reason)
    }
}

/** One third-party app Google lists: its name (null when Google gives none, cut to 200 characters) and its user count. */
data class AuthorizedApp(val name: String?, val users: Int)

/**
 * Spec 2026-11-20 §7: the customer report's `accounts:authorized_apps`, parsed defensively (no live payload has been seen).
 * [apps] are at most [MAX_APPS], highest user count first; [truncated] when Google listed more. Google's client id is never here.
 */
data class AuthorizedApps(
    val state: AppsState,
    val reportDate: LocalDate?,
    val apps: List<AuthorizedApp>,
    val truncated: Boolean,
    val reason: String?,
) {
    companion object {
        const val MAX_APPS = 500
        const val MAX_NAME = 200

        fun unavailable(reason: String, state: AppsState = AppsState.UNREAD, date: LocalDate? = null) =
            AuthorizedApps(state, date, emptyList(), false, reason)
    }
}

/**
 * Spec 2026-11-20 §1.1: one admin's `login_success` events over the window. [methods]: the distinct `login_challenge_method`
 * values seen (each `[a-z_]{1,40}`), and nothing else of the sign-ins; [phoneCodeAt]: the latest sign-in with a phone code.
 * [SignInState.PARTIAL]: more pages than read; a method seen counts, none is claimed absent.
 */
data class SignInMethods(val state: SignInState, val methods: Set<String>, val phoneCodeAt: Instant?) {
    companion object {
        val UNREAD = SignInMethods(SignInState.UNREAD, emptySet(), null)
    }
}

/**
 * Per admin asked, keyed by the address lower-cased. An address asked but absent here is unread, never "no second step".
 * [unavailableReason]: why the listing as a whole could not run (then the map is empty).
 */
data class SignInMethodListing(val byEmail: Map<String, SignInMethods>, val unavailableReason: String?) {
    companion object {
        fun unavailable(reason: String) = SignInMethodListing(emptyMap(), reason)
    }
}

/**
 * Spec 2026-11-20 §2.1: whether a super admin's recovery email and phone are set, reduced from Google's answer inside the
 * client before anything else sees it. The value itself is never here, nor anywhere else. Booleans only with [RecoveryState.READ].
 */
data class RecoveryPresence(val state: RecoveryState, val emailSet: Boolean?, val phoneSet: Boolean?) {
    companion object {
        val UNREAD = RecoveryPresence(RecoveryState.UNREAD, null, null)
    }
}

/** Per super admin asked, keyed by Google user id. An id asked but absent here is unread, never "not set". */
data class RecoveryListing(val byUserId: Map<String, RecoveryPresence>, val unavailableReason: String?) {
    companion object {
        fun unavailable(reason: String) = RecoveryListing(emptyMap(), reason)
    }
}
