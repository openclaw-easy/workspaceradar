package com.licencereclaim.insight

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.persistence.SeatRow
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What [SeatExplainer] needs about one seat. [latestByApp] and [stillReceivesMail] are filled
 *  only where the per-signal trail is loaded (the evidence panel); list rows leave them empty. */
data class SeatExplanationInput(
    val state: DormancyState,
    val confidence: Confidence,
    val suspended: Boolean,
    val lastActivityAt: Instant?,
    val determiningSignal: String?,
    val lastLoginMisleading: Boolean,
    val latestByApp: Map<String, Instant?> = emptyMap(),
    /** Mail arrived on a sampled date. Not use (2026-10-10 audit), but it matters before removing. */
    val stillReceivesMail: Boolean = false,
    /** The seat held at least one licence in this scan. A suspended seat without one has nothing
     *  to release, and must not be described as still holding a licence (2026-10-25 audit). */
    val holdsLicence: Boolean = true,
)

/**
 * The per-seat "why" (AI insights spec §2.1). A template, not a model: exact, free and testable.
 * Never uses a pronoun for the person.
 */
object SeatExplainer {
    const val CREATION_SIGNAL = "accounts:creation_time"
    private const val SIGN_IN = "Google (sign-in)"
    private val DATE = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH).withZone(ZoneOffset.UTC)

    /** Ruling 288: the "why" of one People row, the one builder People's rows and Ask Radar's `LAST_LOGIN_WRONG` read. */
    fun explain(row: SeatRow): String = explain(
        SeatExplanationInput(row.state, row.confidence, row.suspended, row.lastActivityAt, row.determiningSignal, row.lastLoginMisleading, holdsLicence = row.skuIds.isNotEmpty()),
    )

    fun explain(input: SeatExplanationInput): String {
        val main = when {
            input.suspended && input.holdsLicence -> "Suspended in Google Workspace, and still holding a licence."
            input.suspended -> "Suspended in Google Workspace, with no licence left to release."
            // Covers every UNKNOWN cause: no report for this person, the newest report not fetched,
            // or Google flagging it as only partly landed (live scan, 2026-10-13).
            input.state == DormancyState.UNKNOWN ->
                "Couldn't be judged: Google's recent usage data for this person is missing or incomplete, " +
                    "and missing data is never counted as inactivity."
            input.determiningSignal == CREATION_SIGNAL ->
                "A new account, created within the inactivity threshold, so it isn't judged yet."
            input.state == DormancyState.ACTIVE -> active(input)
            else -> dormant(input)
        }
        val perApp = perApp(input.latestByApp)
        val degraded = input.confidence == Confidence.DEGRADED && input.state != DormancyState.UNKNOWN
        return listOf(main, perApp, mailWarning(input)).filter { it.isNotEmpty() }.joinToString(" ") +
            if (degraded) " Some reports were missing or incomplete, so this is less certain." else ""
    }

    /**
     * Received mail stopped counting as use (2026-10-10 audit), so a role inbox like info@ that
     * nobody signs in to is now an idle seat. Removing its licence would stop that mail arriving,
     * so an idle seat that still receives mail says so (Rule 8: the admin decides, informed).
     */
    private fun mailWarning(i: SeatExplanationInput): String =
        if (i.stillReceivesMail && i.state == DormancyState.DORMANT && !i.suspended) {
            "Mail still arrives at this address: before removing the licence, keep it reachable " +
                "(an alias, a Google Group or forwarding), or that mail stops arriving."
        } else {
            ""
        }

    /** Spec 2026-11-19 §1: the mail-app signals by the names an admin uses. */
    val MAIL_APP_LABELS: Map<String, String> = mapOf(
        "gmail:timestamp_last_imap" to "Mail app (IMAP)",
        "gmail:timestamp_last_pop" to "Mail app (POP)",
        "gmail:timestamp_last_webmail" to "Gmail on the web",
    )

    fun appOf(signalKey: String?): String = MAIL_APP_LABELS[signalKey] ?: when (signalKey?.substringBefore(':')) {
        "gmail" -> "Gmail"
        "drive" -> "Drive"
        "chat" -> "Chat"
        "accounts" -> SIGN_IN
        else -> "Workspace"
    }

    private fun active(i: SeatExplanationInput): String {
        val base = i.lastActivityAt?.let { "Last used ${appOf(i.determiningSignal)} on ${DATE.format(it)}." } ?: "In use."
        return if (!i.lastLoginMisleading) base else
            "$base The last sign-in is older than the threshold, so a tool that only checks sign-ins would call this seat inactive."
    }

    private fun dormant(i: SeatExplanationInput): String =
        i.lastActivityAt?.let { "No activity since ${DATE.format(it)} (last seen in ${appOf(i.determiningSignal)})." }
            ?: "No recorded activity in any app we check."

    /** Apps only: a sign-in isn't usage in this product (Rule 2), so it is never listed here. */
    private fun perApp(latest: Map<String, Instant?>): String {
        val apps = latest.filterKeys { it != SIGN_IN }
        if (apps.isEmpty()) return ""
        val parts = apps.entries.sortedBy { it.key }.map { (app, at) -> "$app ${at?.let(DATE::format) ?: "never"}" }
        return "Last used: ${parts.joinToString(", ")}."
    }
}
