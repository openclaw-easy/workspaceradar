package com.licencereclaim.ask

import com.licencereclaim.money.Currency
import com.licencereclaim.money.MoneyText
import com.licencereclaim.savings.SavingsLabels
import java.time.LocalDate

/**
 * Spec 2026-11-20 §1: every word an answer says, and the questions' own (ruling 281). Template text only: no model writes
 * here, and nothing here is read back as a figure. [agent] in a sentence is the persona's name (spec §5, ruling 275).
 */
object AskText {
    fun question(q: AskQuestion): String = when (q) {
        AskQuestion.SAVINGS_WHEN -> "What can I save, and when?"
        AskQuestion.SUSPENDED_LICENSED -> "Which suspended accounts still hold a licence?"
        AskQuestion.NEVER_USED -> "Which licences were never used?"
        AskQuestion.CHEAPER_EDITION -> "Would a cheaper edition fit the whole domain?"
        AskQuestion.GEMINI_NO_ACTIVITY -> "Who has Gemini but no Gemini activity?"
        AskQuestion.ADDONS_ON_IDLE -> "Which add-ons sit on unused accounts?"
        AskQuestion.PAID_UNASSIGNED -> "Am I paying for licences nobody holds?"
        AskQuestion.LEAVERS -> "Who has left, and what is still to do?"
        AskQuestion.JOINED_LEFT -> "Who joined or left since the last scan?"
        AskQuestion.LAST_LOGIN_WRONG -> "Who looks inactive by last sign-in but is working?"
        AskQuestion.ADMINS_NO_2SV -> "Which admins have no 2-step verification?"
        AskQuestion.WHO_ADMINS -> "Who can administer the domain?"
        AskQuestion.FORWARDING_OUTSIDE -> "Whose mail is forwarded outside the domain?"
        AskQuestion.ADMIN_CHANGES -> "What changed in the Admin console since the last scan?"
        AskQuestion.MAIL_ACCESS -> "Was anyone's mail exported, monitored or rerouted?"
    }

    fun group(g: AskGroup): String = when (g) {
        AskGroup.LICENCES -> "Licences and money"
        AskGroup.PEOPLE -> "People and leavers"
        AskGroup.SECURITY -> "Security"
        AskGroup.ADMIN_CHANGES -> "Admin changes"
    }

    // ---- shared ----

    fun pl(count: Int, one: String, many: String): String = if (count == 1) one else many
    fun pl(count: Long, one: String, many: String): String = if (count == 1L) one else many

    fun money(minor: Long, currency: Currency): String = "${MoneyText.grouped(minor)} $currency"
    fun perMonth(minor: Long, currency: Currency): String = "${money(minor, currency)} a month"
    fun date(d: LocalDate): String = d.format(SavingsLabels.longDate)
    fun source(where: String, scanOn: LocalDate): String = "$where, scan of ${date(scanOn)}"

    /** "{prov}" (spec §1.1): whose prices a money sentence rests on. */
    fun prov(parts: Set<AskProvenance>): String = when {
        AskProvenance.ADMIN_DECLARED in parts && AskProvenance.LIST_PRICE_ESTIMATE in parts -> "at your rates and Google's list prices"
        AskProvenance.LIST_PRICE_ESTIMATE in parts -> "at Google's list prices"
        else -> "at your rates"
    }

    /** A figure's provenance chip (spec §2.2, §5); "you entered" for a count the admin declared (ruling 298). */
    fun label(provenance: AskProvenance, parts: Set<AskProvenance>): String = when {
        AskProvenance.ADMIN_DECLARED in parts && AskProvenance.LIST_PRICE_ESTIMATE in parts -> "your rates and list prices"
        provenance == AskProvenance.LIST_PRICE_ESTIMATE -> "list price"
        provenance == AskProvenance.ADMIN_DECLARED && parts.isNotEmpty() -> "your rate"
        provenance == AskProvenance.ADMIN_DECLARED -> "you entered"
        provenance == AskProvenance.UNPRICED -> "no price"
        else -> "counted"
    }

    /** Spec §1.1: how every answer ends. */
    fun footer(scanOn: LocalDate, ageDays: Long, stale: Boolean): String =
        "From the scan of ${date(scanOn)}." + if (stale) " This scan is $ageDays days old: run a scan to refresh." else ""

    fun unjudgeable(agent: String) = "$agent cannot judge this on this scan."

    // Spec §5's item and button words.
    const val REVIEW_RELEASE = "Review the release"
    const val REVIEW = "Review"
    const val ARCHIVED_USER_INSTEAD = "Archived User instead"

    fun reviewReleases(count: Int, addOn: Boolean): String = when {
        count > AskAnswers.MAX_APPROVE -> "Review the first ${AskAnswers.MAX_APPROVE} releases"
        addOn -> "Review the $count add-on ${pl(count, "release", "releases")}"
        else -> "Review the $count ${pl(count, "release", "releases")}"
    }

    fun seeReleases(count: Int): String = "See the $count ${pl(count, "release", "releases")}"

    const val NO_PRICE_KNOWN = "no price known"
    const val NO_PRICE_SET = "no price set"
    const val SUSPENDED = "suspended"
    const val ARCHIVED = "archived"
    fun noActivityFor(days: Int) = "no activity for $days days"
    fun lastSeenOn(d: LocalDate) = "last seen on the scan of ${date(d)}"
    const val SEE_IN_PEOPLE = "See them in People"
    const val OPEN_LEAVERS = "Open the leaver checklist"
}
