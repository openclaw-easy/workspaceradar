package com.licencereclaim.adminlog

import com.licencereclaim.agent.BriefingFlagged
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogScanRecord
import com.licencereclaim.persistence.AdminLogTargetKind
import com.licencereclaim.persistence.EarlierAdminLogRead
import java.time.ZoneId

/**
 * Spec 2026-11-20 §4.2, §4.3: Google's own account warnings from its `login` log, "in case you missed it". Pure. Not a finding
 * and no proposal: a warning is a past fact. Every one of these is Google's, so automated callers are counted (ruling 424).
 */
object GoogleFlagged {
    const val PASSWORD_LEAK = "account_disabled_password_leak"
    const val HIJACKED = "account_disabled_hijacked"
    const val GENERIC = "account_disabled_generic"
    val SPAM = setOf("account_disabled_spamming", "account_disabled_spamming_through_relay")
    const val GOV_ATTACK = "gov_attack_warning"
    const val SESSION = "user_signed_out_due_to_suspicious_session_cookie"

    /**
     * Who a warning is about, for counting distinct accounts: the own-domain address it kept (ruling 456), matched to a seat or
     * not, so a seat-matched warning and an unmatched one about the same address count once (ruling 492); else the seat when
     * matched; else the event itself, since nothing tells two such events apart.
     */
    fun account(e: AdminLogEventRow): String {
        (e.details[AdminLogEvents.TARGET_EMAIL] as? String)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { return "address:$it" }
        return if (e.targetKind == AdminLogTargetKind.SEAT && e.targetSeatId != null) "seat:${e.targetSeatId}" else "event:${e.key}"
    }

    /**
     * The briefing's FLAGGED facts for [scan] (its `login` partition, [AdminLogScanRecord.login]) from [news], what is new on it
     * ([AdminLogNews.newOn]). Nothing when the scan read none of the names: nothing is claimed for them.
     */
    fun briefing(scan: AdminLogScanRecord?, news: List<AdminLogEventRow>, earlier: List<EarlierAdminLogRead>, zone: ZoneId): BriefingFlagged {
        if (scan == null || scan.wholeLogUnread) return BriefingFlagged.NONE
        val warnings = news.filter { it.name in AdminLogEvents.LOGIN_NAMES && it.name in scan.readEvents }
        fun accounts(names: Set<String>) = warnings.filter { it.name in names }.map(::account).toSet().size
        val firstLook = scan.readEvents.none { AdminLogNews.previousEnd(it, earlier, scan.windowEnd) != null }
        val since = scan.readEvents.minOfOrNull { AdminLogNews.coveredFrom(it, scan, earlier) }
        return BriefingFlagged(
            passwordLeak = accounts(setOf(PASSWORD_LEAK)),
            hijacked = accounts(setOf(HIJACKED)),
            spam = accounts(SPAM),
            otherDisabled = accounts(setOf(GENERIC)),
            govAttack = accounts(setOf(GOV_ATTACK)),
            suspicious = accounts(AdminLogEvents.FLAGGED_SUSPICIOUS),
            suspiciousSession = accounts(setOf(SESSION)),
            since = if (firstLook) null else since?.atZone(zone)?.toLocalDate(),
            firstLook = firstLook,
            incomplete = (scan.unreadEvents + scan.notReadableEvents).any { it in AdminLogEvents.LOGIN_NAMES },
        )
    }

    /** Spec §4.3, verbatim: a Security row's words for [name] about [target] (an address, or "an account"); null for no warning name. */
    fun sentence(name: String, target: String): String? = when (name) {
        PASSWORD_LEAK -> "Google disabled $target after a password leak"
        HIJACKED -> "Google disabled $target as hijacked"
        in SPAM -> "Google disabled $target for spam"
        GENERIC -> "Google disabled $target"
        GOV_ATTACK -> "Google warned that $target might have been targeted by a government-backed attack"
        in AdminLogEvents.FLAGGED_SUSPICIOUS -> "Google flagged a suspicious sign-in to $target"
        SESSION -> "Google signed $target out over a suspicious session"
        else -> null
    }

    /** Spec §4.3's leaver line, ruling 460: the reason a disabled account's warning gives, in the briefing's words; null for any other name. */
    fun disabledReason(name: String): String? = when (name) {
        PASSWORD_LEAK -> "after a password leak"
        HIJACKED -> "as hijacked"
        in SPAM -> "for spam"
        GENERIC -> "for another reason"
        else -> null
    }
}
