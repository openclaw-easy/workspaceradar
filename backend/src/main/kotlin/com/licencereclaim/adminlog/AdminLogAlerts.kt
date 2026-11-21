package com.licencereclaim.adminlog

import com.fasterxml.jackson.annotation.JsonIgnore
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.persistence.AdminLogActorKind
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogTargetKind
import java.time.Duration
import java.time.LocalDate
import java.util.UUID

/**
 * Admin-log poll spec (2026-11-21) §4.3: what a same-day alert says, counts only (ruling 875): no address, name, app or client
 * name. Frozen in the alert's `agent_message.facts`, with the Google event keys it counted ([eventKeys]), so the record shows
 * which events an alert was about.
 */
data class AdminAlertFacts(
    val primaryDomain: String,
    val checkedOn: LocalDate,
    val adminGrants: Int = 0,
    val twoSvOffAdmins: Int = 0,
    val emailMonitors: Int = 0,
    val mailboxExports: Int = 0,
    val apiClients: Int = 0,
    val hijacked: Int = 0,
    val passwordLeak: Int = 0,
    val govAttack: Int = 0,
    val eventKeys: List<String> = emptyList(),
) {
    @get:JsonIgnore val bits: List<String> get() = AdminLogAlerts.bits(this)
    @get:JsonIgnore val empty: Boolean get() = bits.isEmpty()
}

/** Spec §4.3: the fixed high-risk list (ruling 870), the candidates' window (ruling 873) and the counting. Pure. */
object AdminLogAlerts {
    const val TWO_SV_OFF = "TURN_OFF_2_STEP_VERIFICATION"
    const val EMAIL_MONITOR = "CREATE_EMAIL_MONITOR"
    const val MAILBOX_EXPORT = "REQUEST_MAILBOX_DUMP"
    const val API_CLIENT = "AUTHORIZE_API_CLIENT_ACCESS"

    /** Every name an alert can count: nothing else is ever a candidate. */
    val NAMES: Set<String> = AdminLogEvents.GRANTS + setOf(TWO_SV_OFF, EMAIL_MONITOR, MAILBOX_EXPORT, API_CLIENT) +
        setOf(GoogleFlagged.HIJACKED, GoogleFlagged.PASSWORD_LEAK, GoogleFlagged.GOV_ATTACK)

    /** Ruling 873: an event is a candidate for this long after it occurred; one missed day is tolerated. */
    val WINDOW: Duration = Duration.ofHours(48)

    /**
     * The facts for [candidates] (the stored, never-alerted events of [NAMES] in the window), with [adminSeats] the seats the
     * Directory lists as admin. Rulings 871, 872: an automated admin-log event is not counted, Google's warnings always are, and
     * 2-step off counts only on a seat known to be an admin (or one given admin rights in this same alert). Only the counted
     * events' keys are kept, so the rest stay candidates no longer than the window.
     */
    fun facts(primaryDomain: String, checkedOn: LocalDate, candidates: List<AdminLogEventRow>, adminSeats: Set<UUID>): AdminAlertFacts {
        val events = candidates.filter { it.name in NAMES }
            .filter { it.name in AdminLogEvents.LOGIN_NAMES || it.actorKind != AdminLogActorKind.SYSTEM }
            .distinctBy { it.key }
        val grants = events.filter { it.name in AdminLogEvents.GRANTS }
        val granted = grants.mapNotNull { seatOf(it) }.toSet()
        val twoSv = events.filter { it.name == TWO_SV_OFF && seatOf(it)?.let { s -> s in adminSeats || s in granted } == true }
        val monitors = events.filter { it.name == EMAIL_MONITOR }
        val exports = events.filter { it.name == MAILBOX_EXPORT }
        val clients = events.filter { it.name == API_CLIENT }
        fun warnings(name: String) = events.filter { it.name == name }
        val counted = grants + twoSv + monitors + exports + clients +
            warnings(GoogleFlagged.HIJACKED) + warnings(GoogleFlagged.PASSWORD_LEAK) + warnings(GoogleFlagged.GOV_ATTACK)
        return AdminAlertFacts(
            primaryDomain = primaryDomain,
            checkedOn = checkedOn,
            adminGrants = targets(grants),
            twoSvOffAdmins = twoSv.mapNotNull { seatOf(it) }.toSet().size,
            emailMonitors = monitors.size,
            mailboxExports = exports.size,
            apiClients = clients.map { (it.details["client"] as? String)?.lowercase() ?: it.key }.toSet().size,
            hijacked = warnings(GoogleFlagged.HIJACKED).map(GoogleFlagged::account).toSet().size,
            passwordLeak = warnings(GoogleFlagged.PASSWORD_LEAK).map(GoogleFlagged::account).toSet().size,
            govAttack = warnings(GoogleFlagged.GOV_ATTACK).map(GoogleFlagged::account).toSet().size,
            eventKeys = counted.map { it.key }.distinct().sorted(),
        )
    }

    private fun seatOf(e: AdminLogEventRow): UUID? = e.targetSeatId?.takeIf { e.targetKind == AdminLogTargetKind.SEAT }

    /** Distinct seats, plus each event whose target is not a seat Radar knows, as the briefing counts (AdminLogNews). */
    private fun targets(events: List<AdminLogEventRow>): Int =
        events.mapNotNull(::seatOf).toSet().size + events.count { seatOf(it) == null }

    /** Spec §4.3's bits, verbatim, in its order, each only above zero. */
    fun bits(f: AdminAlertFacts): List<String> {
        fun n(k: Int, one: String, many: String) = if (k == 1) one else many
        fun accounts(k: Int) = "$k ${n(k, "account", "accounts")}"
        return listOfNotNull(
            f.adminGrants.takeIf { it > 0 }?.let { "${accounts(it)} given admin rights" },
            f.twoSvOffAdmins.takeIf { it > 0 }?.let { "2-step verification turned off for $it admin ${n(it, "account", "accounts")}" },
            f.emailMonitors.takeIf { it > 0 }?.let { "$it email ${n(it, "monitor", "monitors")} set up" },
            f.mailboxExports.takeIf { it > 0 }?.let { "$it mailbox ${n(it, "export", "exports")} requested" },
            f.apiClients.takeIf { it > 0 }?.let { "domain-wide access given to $it API ${n(it, "client", "clients")}" },
            f.hijacked.takeIf { it > 0 }?.let { "${accounts(it)} disabled by Google as hijacked" },
            f.passwordLeak.takeIf { it > 0 }?.let { "${accounts(it)} disabled by Google after a password leak" },
            f.govAttack.takeIf { it > 0 }?.let { "a possible government-backed attack on ${accounts(it)}" },
        )
    }
}
