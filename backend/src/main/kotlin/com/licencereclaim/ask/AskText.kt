package com.licencereclaim.ask

import com.licencereclaim.money.Currency
import com.licencereclaim.money.MoneyText
import com.licencereclaim.savings.PlanType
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
    /** A seat's figure that leaves out a licence with no known price ([com.licencereclaim.persistence.SeatRow.unpricedSkuCount], ruling 309). */
    const val PART_PRICED = "(part priced)"
    fun seatPerMonth(minor: Long, currency: Currency, unpricedSkus: Int): String =
        perMonth(minor, currency) + if (unpricedSkus > 0) " $PART_PRICED" else ""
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

    // ---- SAVINGS_WHEN ----

    fun idleCost(count: Int, money: String, prov: String) = "$count idle ${pl(count, "seat costs", "seats cost")} $money a month $prov."
    fun idleUnpriced(count: Int, agent: String) = "$count idle ${pl(count, "seat holds a licence", "seats hold licences")} with no known price, so $agent shows no figure."
    fun idleUnpricedPart(count: Int) = "$count of them ${pl(count, "holds", "hold")} a licence with no known price, so the figure leaves ${pl(count, "it", "them")} out."
    fun idleIgnored(count: Int, agent: String) = "You asked $agent to leave $count of them alone; they are still in the figure."
    fun noIdleSeat(threshold: Int) = "No seat is idle: every account holding a licence was used in the last $threshold days."
    fun noIdleAmongJudged(agent: String) = "$agent found no idle seat among the accounts it could judge."
    fun unjudged(count: Int) = "$count ${pl(count, "seat", "seats")} could not be judged on this scan and ${pl(count, "is", "are")} not counted."

    /** When the idle figure is saved, on the plan declared; [renewal] only when it is today or later. */
    fun savingsWhen(plan: PlanType, renewal: LocalDate?, agent: String): String = when {
        plan == PlanType.FLEXIBLE -> "On the Flexible plan, releasing them saves that from the next billing cycle."
        plan == PlanType.ANNUAL_COMMITMENT && renewal != null ->
            "On your annual plan the bill drops only at renewal on ${date(renewal)}, if you renew for fewer licences."
        plan == PlanType.ANNUAL_COMMITMENT ->
            "On your annual plan the bill drops only at renewal, if you renew for fewer licences. Enter your renewal date in Settings to see when."
        else -> "When you save it depends on your plan: from the next billing cycle on Flexible, at renewal on an annual plan. Tell $agent your plan in Settings."
    }

    const val SEE_IDLE = "See the idle seats"
    const val SEE_RENEWAL_PLAN = "See the renewal plan"
    const val SET_PLAN = "Set your plan"

    // ---- SUSPENDED_LICENSED ----

    fun suspendedHold(count: Int) =
        if (count == 1) "1 suspended account still holds a licence." else "$count suspended accounts still hold licences."
    fun together(count: Int, money: String, prov: String) = "${if (count == 1) "It costs" else "Together they cost"} $money a month $prov."
    /** Ruling 309: when some were used lately, the figure names the accounts it covers (theirs have no savings line). */
    fun notUsedLatelyCost(count: Int, money: String, prov: String) = "The $count not used lately ${pl(count, "costs", "cost")} $money a month $prov."
    /** [outOfFigure]: a figure is shown, and these accounts' licences are not in it (ruling 309). */
    fun suspendedUsed(count: Int, threshold: Int, agent: String, outOfFigure: Boolean = false) =
        "$count of them ${pl(count, "was", "were")} used in the last $threshold days, so $agent proposes no release for ${pl(count, "it", "them")} yet" +
            (if (outOfFigure) ", and ${pl(count, "its", "their")} licences are not in the figure." else ".")
    fun holdUnpriced(count: Int) = "$count ${pl(count, "holds", "hold")} a licence with no known price."
    const val NO_SUSPENDED_LICENSED = "No suspended account holds a licence."
    fun usedInLast(threshold: Int) = "used in the last $threshold days"

    // ---- NEVER_USED ----

    fun neverUsedNotYet(agent: String, firstSeen: LocalDate, from: LocalDate) =
        "$agent calls a licence never used only after it has watched it for 30 days. It first saw your licences on ${date(firstSeen)}, so it can answer from ${date(from)}."
    fun neverUsedUnknown(agent: String) =
        "Some of this scan's usage reports were incomplete, so $agent cannot tell which licences were never used. The next complete scan will."
    fun neverUsedSome(count: Int, agent: String) =
        "$count ${pl(count, "account holds a licence", "accounts hold licences")} that nobody has used in the 30 days or more since $agent first saw ${pl(count, "it", "them")}."
    fun neverUsedNone(agent: String) = "Every licence $agent has watched for 30 days or more has been used."
    fun monthly(money: String, prov: String) = "$money a month $prov."
    fun neverSignedIn(count: Int) = "Nobody has ever signed in to $count of them."
    fun idleInstead(threshold: Int) = "Accounts unused for more than $threshold days are counted as idle instead."
    fun licensedSince(d: LocalDate) = "licensed since ${date(d)}"
    const val NEVER_SIGNED_IN_ITEM = "never signed in"

    // ---- PAID_UNASSIGNED ----

    fun unassignedNotYet(agent: String) =
        "Google tells $agent who holds a licence, not how many you pay for. Enter the seats on your invoice in Settings and $agent will compare."
    const val ENTER_SEATS = "Enter your seats"
    const val CHECK_SEAT_COUNTS = "Check your seat counts"
    fun allAssigned(paid: Int, held: Int) = "Every licence you declared is assigned: $paid paid, $held held."
    fun assignedToNoOne(count: Int, paid: Boolean) =
        "$count ${if (paid) "paid " else ""}${pl(count, "licence is", "licences are")} assigned to no one."
    fun atRenewal(count: Int, money: String, prov: String, renewal: LocalDate?) =
        "$count paid ${pl(count, "licence is", "licences are")} assigned to no one: $money a month $prov that you can drop at renewal" +
            (renewal?.let { " on ${date(it)}" } ?: "") + ", if you renew for fewer licences."
    const val NOT_BILLED = "On the Flexible plan Google bills per user, so a licence assigned to no one costs nothing."
    fun dependsOnPlan(count: Int, money: String?, prov: String) =
        "$count paid ${pl(count, "licence is", "licences are")} assigned to no one. Whether ${pl(count, "it costs", "they cost")} you anything depends on your plan" +
            (money?.let { ": nothing on Flexible, $it a month $prov on an annual plan until renewal." } ?: ".")
    fun unassignedUnpriced(count: Int) =
        "$count ${pl(count, "licence has", "licences have")} no known price and ${pl(count, "is", "are")} not in the figure."
    const val ADDONS_NOT_COMPARED = "Add-on licences are not compared."
    fun unassignedLine(name: String, committed: Int, assigned: Int) = "$name: you pay for $committed, $assigned assigned"
}
