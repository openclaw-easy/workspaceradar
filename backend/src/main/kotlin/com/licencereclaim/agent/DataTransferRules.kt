package com.licencereclaim.agent

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime

/**
 * Data transfer spec (2026-11-21): the deterministic part of moving a suspended leaver's Drive files (and, if the admin ticks
 * it, their calendar events) to a colleague, through Google's Data Transfer API. What the request asks for, what Google's
 * answers mean, and how often its status is asked again. Pure: no Spring, no clock, no I/O ([com.licencereclaim.ArchitectureTest]).
 *
 * Every name and value here was read on developers.google.com on 2026-11-21 (spec §2): the `DataTransfer` resource, the
 * transfer parameters page (Drive and Docs `55656082996` with `PRIVACY_LEVEL` = `PRIVATE` / `SHARED`; Calendar `435070579839`
 * with `RELEASE_RESOURCES` = `TRUE`) and the discovery document (revision 20261117). Google documents no values for
 * `overallTransferStatusCode`: [statusOf] knows the ones the field is seen with and calls anything else [TransferStatus.UNRECOGNISED],
 * so an unknown answer can never read as done (ruling 1062).
 */
object DataTransferRules {
    /** Google Docs and Google Drive, as the transfer parameters page names it. */
    const val DRIVE_APP_ID = "55656082996"
    /** Google Calendar, as the same page names it. */
    const val CALENDAR_APP_ID = "435070579839"

    /** Ruling 1058: every file, private and shared: a leaver's private files are the ones nobody else can reach. */
    val DRIVE_PARAMS: Map<String, List<String>> = mapOf("PRIVACY_LEVEL" to listOf("PRIVATE", "SHARED"))
    /** Ruling 1059: rooms and resources of the future events are released to the new organiser. */
    val CALENDAR_PARAMS: Map<String, List<String>> = mapOf("RELEASE_RESOURCES" to listOf("TRUE"))

    /**
     * Ruling 1095 (M-11): an approved transfer that has not reached Google within this long (held for Google's permission, the rate
     * or a scan) expires, and the admin approves it again: an irreversible change does not run days later unattended.
     */
    val APPROVAL_LIFETIME: Duration = Duration.ofDays(2)

    /** Ruling 1066: how long after an unknown outcome the transfer list is read to settle it (Google lists a request at once). */
    val SETTLE_AFTER: Duration = Duration.ofMinutes(10)
    /** Ruling 1066: a transfer Google lists as requested up to this long before the claim started is still this action's (clock skew). */
    val SETTLE_SKEW: Duration = Duration.ofMinutes(5)

    private val json = ObjectMapper()

    /** One application of a request: its id and its parameters, in the order Google's example shows them. */
    data class TransferApplication(val applicationId: String, val params: Map<String, List<String>>)

    /** Ruling 1059: Drive always; Calendar only when the admin ticked it. */
    fun applications(includeCalendar: Boolean): List<TransferApplication> =
        listOfNotNull(TransferApplication(DRIVE_APP_ID, DRIVE_PARAMS), if (includeCalendar) TransferApplication(CALENDAR_APP_ID, CALENDAR_PARAMS) else null)

    /** The `transfers.insert` body: the `DataTransfer` resource with the two owners' immutable ids and the applications. */
    fun requestBody(oldOwnerUserId: String, newOwnerUserId: String, apps: List<TransferApplication>): Map<String, Any> = mapOf(
        "oldOwnerUserId" to oldOwnerUserId,
        "newOwnerUserId" to newOwnerUserId,
        "applicationDataTransfers" to apps.map { a ->
            mapOf("applicationId" to a.applicationId, "applicationTransferParams" to a.params.map { (k, v) -> mapOf("key" to k, "value" to v) })
        },
    )

    /** Where a transfer stands, as Radar says it. Only [COMPLETED] is done, and only Google's own `completed` makes it so. */
    enum class TransferStatus {
        /** Approved; Radar has not asked Google yet (held, or queued). */
        WAITING,
        /** Google accepted the request and has not said it started. */
        REQUESTED,
        IN_PROGRESS,
        COMPLETED,
        /** Google says the transfer failed. */
        FAILED,
        /** Radar did not ask Google: no `transfers.insert` was made (the action failed or was skipped before it, or never ran). */
        NOT_SENT,
        /** Ruling 1086: Google answered the request with a refusal (a 4xx); nothing was transferred. */
        REFUSED,
        /** Ruling 1086: the request may have reached Google, and Google's list of transfers, read afterwards, does not show it. */
        NOT_LISTED,
        /** The request may have reached Google and no answer came back; the transfer list settles it (ruling 1066). */
        UNCONFIRMED,
        /** Google answered with a status Radar does not know, or no longer knows the transfer. Never read as done. */
        UNRECOGNISED,
        /**
         * Ruling 1100 (R-1): [UNRESOLVED_AFTER] went by and Google never said the transfer ended. Final: it no longer holds a release
         * or blocks a new transfer; the admin checks the Admin console and may transfer again (the run's transfer-list check still
         * refuses a second request while Google lists one under way).
         */
        UNRESOLVED;

        /** Nothing more will change: no further status read. */
        val final: Boolean get() = this in FINAL
    }

    /** The statuses no read moves: Google's own end, or Radar's record that nothing (more) was asked. */
    val FINAL: Set<TransferStatus> = setOf(
        TransferStatus.COMPLETED, TransferStatus.FAILED, TransferStatus.NOT_SENT, TransferStatus.REFUSED, TransferStatus.NOT_LISTED, TransferStatus.UNRESOLVED,
    )

    /**
     * Ruling 1100 (R-1): how long a transfer may stay unfinished, from its request (or, never requested, its approval), before it is
     * closed [TransferStatus.UNRESOLVED]: the 14 days its status is read for ([nextCheck]). Google stops a Drive transfer at 36
     * hours, so a transfer still open after 14 days is one Radar cannot learn about any more.
     */
    val UNRESOLVED_AFTER: Duration = Duration.ofDays(14)

    /**
     * Rulings 1088, 1100: whether a transfer still stands in the way of another for the same leaver (and holds the leaver's release).
     * A final one does not; nor one whose status Radar does not know once its reads have ended ([nextCheck] said never, or Google no
     * longer lists it); nor any whose request ([since], or its approval) is [UNRESOLVED_AFTER] old, whatever it says. So none blocks
     * for ever. A second request is still refused while Google lists one under way (the run's transfer-list check).
     */
    fun blocksAnother(status: TransferStatus, nextCheckAt: Instant?, since: Instant, now: Instant): Boolean =
        !status.final && !(status == TransferStatus.UNRECOGNISED && nextCheckAt == null) && since.plus(UNRESOLVED_AFTER).isAfter(now)

    /** The application ids a request asked for. */
    fun applicationIds(includeCalendar: Boolean): Set<String> = applications(includeCalendar).map { it.applicationId }.toSet()

    /**
     * Ruling 1062: Google's `overallTransferStatusCode` (or an application's `applicationTransferStatus`), compared without case
     * or separators. `completed` and `failed` are final; `new` and `pending` are a request not yet started; `inProgress` is
     * under way. Anything else, or nothing, is [TransferStatus.UNRECOGNISED].
     */
    fun statusOf(code: String?): TransferStatus = when (code?.lowercase()?.replace("_", "")?.replace(" ", "")?.trim()) {
        "completed" -> TransferStatus.COMPLETED
        "failed" -> TransferStatus.FAILED
        "new", "pending" -> TransferStatus.REQUESTED
        "inprogress" -> TransferStatus.IN_PROGRESS
        else -> TransferStatus.UNRECOGNISED
    }

    /** One `DataTransfer` as Google answered it; any field may be missing in an answer we have not yet seen live. */
    data class ParsedTransfer(
        val id: String?,
        val oldOwnerUserId: String?,
        val newOwnerUserId: String?,
        val overall: String?,
        /** Each application's own status, by application id. */
        val apps: Map<String, String?>,
        val requestTime: Instant?,
    ) {
        val status: TransferStatus get() = statusOf(overall)

        /**
         * Ruling 1090: Radar's status for a transfer that asked for [requested] applications. Google's overall `completed` is
         * completed only when every requested application's own status is `completed` or absent; an application that says otherwise
         * makes it unknown (both codes are kept and shown). Every other overall code reads as [statusOf] reads it.
         */
        fun statusFor(requested: Set<String>): TransferStatus {
            val overallStatus = status
            if (overallStatus != TransferStatus.COMPLETED) return overallStatus
            val disagrees = requested.any { id -> apps[id]?.let { statusOf(it) != TransferStatus.COMPLETED } == true }
            return if (disagrees) TransferStatus.UNRECOGNISED else TransferStatus.COMPLETED
        }
    }

    /** A `DataTransfer` body, or null when it is not one (not JSON, not an object). */
    fun parseTransfer(body: String?): ParsedTransfer? = read(body)?.takeIf { it.isObject }?.let(::transferOf)

    private fun transferOf(n: JsonNode): ParsedTransfer = ParsedTransfer(
        id = n.text("id"),
        oldOwnerUserId = n.text("oldOwnerUserId"),
        newOwnerUserId = n.text("newOwnerUserId"),
        overall = n.text("overallTransferStatusCode"),
        apps = n.get("applicationDataTransfers")?.takeIf { it.isArray }?.mapNotNull { a ->
            // The resource types applicationId as an int64; JSON may carry it as a string or a number.
            val id = a.get("applicationId")?.takeIf { it.isTextual || it.isNumber }?.asText() ?: return@mapNotNull null
            id to a.text("applicationTransferStatus")
        }?.toMap().orEmpty(),
        requestTime = n.text("requestTime")?.let(::instantOf),
    )

    /** A `transfers.list` page: its transfers and whether Google says there are more. Null when the body is not one. */
    data class TransferPage(val transfers: List<ParsedTransfer>, val more: Boolean)

    fun parseList(body: String?): TransferPage? {
        val n = read(body)?.takeIf { it.isObject } ?: return null
        val rows = n.get("dataTransfers")
        // An empty list may come back with the field left out, as Google's list answers often do.
        if (rows != null && !rows.isArray) return null
        return TransferPage(rows?.filter { it.isObject }?.map(::transferOf).orEmpty(), !n.text("nextPageToken").isNullOrEmpty())
    }

    /** What the transfer list says before a new request (ruling 1055). */
    enum class ListCheck { CLEAR, IN_PROGRESS, TOO_MANY, UNREADABLE }

    /**
     * Ruling 1055: any transfer from this leaver that Google has not called completed or failed is under way (a status Radar does
     * not know counts as under way: when in doubt, nothing is sent). More than one page cannot be proven clear.
     */
    fun listCheck(status: Int?, body: String?): ListCheck {
        if (status != 200) return ListCheck.UNREADABLE
        val page = parseList(body) ?: return ListCheck.UNREADABLE
        if (page.transfers.any { !it.status.final }) return ListCheck.IN_PROGRESS
        return if (page.more) ListCheck.TOO_MANY else ListCheck.CLEAR
    }

    /** What `applications.list` says about the applications a request needs (ruling 1057). */
    enum class AppCheck { OK, DRIVE_MISSING, CALENDAR_MISSING, UNREADABLE }

    fun appCheck(status: Int?, body: String?, includeCalendar: Boolean): AppCheck {
        if (status != 200) return AppCheck.UNREADABLE
        val n = read(body)?.takeIf { it.isObject } ?: return AppCheck.UNREADABLE
        val apps = n.get("applications")?.takeIf { it.isArray } ?: return AppCheck.DRIVE_MISSING
        val ids = apps.mapNotNull { a -> a.get("id")?.takeIf { it.isTextual || it.isNumber }?.asText() }.toSet()
        return when {
            DRIVE_APP_ID !in ids -> AppCheck.DRIVE_MISSING
            includeCalendar && CALENDAR_APP_ID !in ids -> AppCheck.CALENDAR_MISSING
            else -> AppCheck.OK
        }
    }

    /** Which side of a transfer a Directory read is about. */
    enum class Party { SOURCE, RECIPIENT }

    /** What the fresh Directory read says about one side (ruling 1054). */
    enum class FreshParty { FINE, GONE, ADDRESS_CHANGED, SOURCE_NOT_SUSPENDED, SOURCE_ARCHIVED, RECIPIENT_NOT_ACTIVE, UNREADABLE }

    /**
     * Ruling 1054: the leaver must still be suspended; the recipient must be neither suspended nor archived (Google's own rule for
     * a new owner), both under the address the admin chose them by. A flag Google left out is not a "no": the read is unreadable
     * and nothing is sent.
     */
    fun party(party: Party, status: Int?, body: String?, expectedEmail: String): FreshParty {
        if (status == 404) return FreshParty.GONE
        if (status != 200) return FreshParty.UNREADABLE
        val user = read(body)?.takeIf { it.isObject } ?: return FreshParty.UNREADABLE
        val email = user.text("primaryEmail") ?: return FreshParty.UNREADABLE
        if (!email.trim().equals(expectedEmail.trim(), ignoreCase = true)) return FreshParty.ADDRESS_CHANGED
        val suspended = user.get("suspended")?.takeIf { it.isBoolean }?.booleanValue() ?: return FreshParty.UNREADABLE
        // Google leaves `archived` out for an account that is not archived; only an explicit true counts.
        val archived = user.get("archived")?.takeIf { it.isBoolean }?.booleanValue() ?: false
        return when (party) {
            // Ruling 1080 (N-6): an archived leaver is not offered, so one archived since the approval is not transferred either.
            Party.SOURCE -> when {
                archived -> FreshParty.SOURCE_ARCHIVED
                suspended -> FreshParty.FINE
                else -> FreshParty.SOURCE_NOT_SUSPENDED
            }
            Party.RECIPIENT -> if (suspended || archived) FreshParty.RECIPIENT_NOT_ACTIVE else FreshParty.FINE
        }
    }

    /**
     * Ruling 1053: what the newest finished scan says, before any Google call: the leaver suspended on it, the recipient on it and
     * neither suspended nor archived. [sourceSuspended] and [recipientSuspended] are null for an account the scan did not list.
     * Null: go on; otherwise the reason the transfer is skipped (at the claim) or refused (at the approval).
     */
    fun standing(sourceSuspended: Boolean?, recipientSuspended: Boolean?): String? = when {
        sourceSuspended != true -> SOURCE_NOT_SUSPENDED
        recipientSuspended != false -> RECIPIENT_NOT_ACTIVE
        else -> null
    }

    /**
     * The status the app shows for a transfer row whose proposal is in [state] with [hold] (ruling 1067): a row still waiting is
     * unconfirmed when its approval waits on an unknown outcome (a reaped claim records nothing on the row), and was never sent
     * when its approval ended without running (withdrawn, expired, handed back). Every other row says what it stores.
     */
    fun displayStatus(stored: TransferStatus, state: ProposalState?, hold: HoldReason?): TransferStatus = when {
        stored != TransferStatus.WAITING -> stored
        state == ProposalState.APPROVED && hold == HoldReason.UNKNOWN_OUTCOME -> TransferStatus.UNCONFIRMED
        state == ProposalState.APPROVED -> TransferStatus.WAITING
        // The evidence says Google accepted it, and the row's own update was lost: requested, never more (ruling 1067).
        state == ProposalState.EXECUTED -> TransferStatus.REQUESTED
        else -> TransferStatus.NOT_SENT
    }

    const val SOURCE_NOT_SUSPENDED = "SOURCE_NOT_SUSPENDED"
    const val RECIPIENT_NOT_ACTIVE = "RECIPIENT_NOT_ACTIVE"
    const val SOURCE_ARCHIVED = "SOURCE_ARCHIVED"
    /** Ruling 1089 (M-7): the claim was reaped while this run was still alive, so the request is not sent. */
    const val CLAIM_LOST = "CLAIM_LOST"
    /** The action's reason when the transfer list settled an unknown outcome as requested (ruling 1066). */
    const val SETTLED_BY_TRANSFER_LIST = "SETTLED_BY_TRANSFER_LIST"

    /**
     * Ruling 1063: when the status is asked again, from when Google accepted the request. Every 5 minutes for the first hour,
     * every 30 minutes up to two days (Google stops a Drive transfer that runs past 36 hours), every 6 hours up to 14 days,
     * then never: the last answer stays on the screen with its date.
     */
    fun nextCheck(requestedAt: Instant, now: Instant): Instant? {
        val age = Duration.between(requestedAt, now)
        return when {
            age < Duration.ofHours(1) -> now.plus(Duration.ofMinutes(5))
            age < Duration.ofDays(2) -> now.plus(Duration.ofMinutes(30))
            age < Duration.ofDays(14) -> now.plus(Duration.ofHours(6))
            else -> null
        }
    }

    /** What a transfer list read after an unknown outcome says about it (ruling 1066). */
    sealed interface Settlement {
        /** It is in the list: the request landed. */
        data class Found(val transfer: ParsedTransfer) : Settlement
        /** The whole list was read and it is not there. */
        data object NotListed : Settlement
        /** The list cannot tell (more pages, or a transfer to that recipient Radar cannot date): read again later. */
        data object Undecided : Settlement
    }

    /**
     * Ruling 1066, 1091: the transfer this action asked for, in a list read after an unknown outcome: the same recipient, requested
     * no earlier than [claimedAt] less [SETTLE_SKEW], and not a transfer Radar already holds under another approval ([knownIds],
     * N-7). Not found only when the list is all there is and no transfer to that recipient is undated: an undated one might be ours.
     */
    fun settle(page: TransferPage, newOwnerUserId: String, claimedAt: Instant, knownIds: Set<String> = emptySet()): Settlement {
        val toRecipient = page.transfers.filter { it.newOwnerUserId == newOwnerUserId && (it.id == null || it.id !in knownIds) }
        val found = toRecipient.filter { it.requestTime?.let { t -> !t.isBefore(claimedAt.minus(SETTLE_SKEW)) } == true }.maxByOrNull { it.requestTime!! }
        return when {
            found != null -> Settlement.Found(found)
            page.more || toRecipient.any { it.requestTime == null } -> Settlement.Undecided
            else -> Settlement.NotListed
        }
    }

    /** The transfer [settle] found, or null; kept for the status read's list fallback. */
    fun settledBy(page: TransferPage, newOwnerUserId: String, claimedAt: Instant, knownIds: Set<String> = emptySet()): ParsedTransfer? =
        (settle(page, newOwnerUserId, claimedAt, knownIds) as? Settlement.Found)?.transfer

    private fun read(body: String?): JsonNode? = try { body?.let { json.readTree(it) } } catch (e: Exception) { null }

    private fun JsonNode.text(field: String): String? = get(field)?.takeIf { it.isTextual }?.textValue()?.takeIf { it.isNotEmpty() }

    private fun instantOf(raw: String): Instant? = try { OffsetDateTime.parse(raw).toInstant() } catch (e: Exception) { null }
}
