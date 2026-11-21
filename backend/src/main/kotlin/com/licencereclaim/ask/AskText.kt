package com.licencereclaim.ask

import com.licencereclaim.adminlog.LeaverSummary
import com.licencereclaim.ai.NotJudgedReason
import com.licencereclaim.history.BankedRealisation
import com.licencereclaim.money.Currency
import com.licencereclaim.money.MoneyText
import com.licencereclaim.savings.BusinessEdition
import com.licencereclaim.savings.EditionCaveat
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
        AskQuestion.DRIVE_SHARED_OUTSIDE -> "Whose files were made public or shared outside the domain?"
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
    /** Ruling 349: the agent's hook has not reconciled the scan's findings, so a finding-derived "none" would be a guess. */
    fun notReconciled(agent: String) = "$agent has not finished its checks on this scan yet; ask again in a minute."
    /**
     * Ruling 348: a sum that covers only some of the listed licences names them (as rulings 309 and 320 do), and the rest are
     * counted: "{u} … no known price and … not in the figure."
     */
    fun pricedLicencesCost(priced: Int, money: String, prov: String) =
        "The $priced ${pl(priced, "licence", "licences")} with a price ${pl(priced, "costs", "cost")} $money a month $prov."
    /** Ruling 317's note, for any answer: a licence priced in another currency is never summed with the tenant's. */
    fun otherCurrency(count: Int, currencies: List<Currency>, tenant: Currency, agent: String) =
        "$count of them ${pl(count, "is", "are")} priced in ${currencies.joinToString(", ")}, not in $tenant, so $agent leaves ${pl(count, "it", "them")} out of any sum."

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
    /** Final review 1b: never "every account was used": an account created inside the window is ACTIVE without any use. */
    const val NO_IDLE_SEAT = "No seat holding a licence is idle on this scan."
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
    /** Final review 1a: People's never-used filter covers accounts in use (ACTIVE, not suspended) only; idle ones are counted as idle. */
    fun neverUsedNone(agent: String) = "No account in use holds a licence that nobody has used in the 30 days or more since $agent first saw it."
    fun neverUsedUnpriced(count: Int, agent: String) =
        "$count ${pl(count, "licence has", "licences have")} no known price, so $agent shows no figure."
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

    // ---- CHEAPER_EDITION ----

    fun edition(e: BusinessEdition): String = when (e) {
        BusinessEdition.STARTER -> "Business Starter"
        BusinessEdition.STANDARD -> "Business Standard"
        BusinessEdition.PLUS -> "Business Plus"
    }

    fun editionSaves(current: String, target: String, money: String, prov: String) =
        "Moving the whole domain from $current to $target would save about $money a month $prov."
    fun editionStorageFacts(used: String, target: String, pool: String, seats: Int) =
        "Your domain uses $used of storage; $target includes $pool for $seats ${pl(seats, "user", "users")}."
    const val NO_VAULT_USE = "Nobody used Vault in the last six months."

    /** `editionCopy`'s `when` (lib/edition.ts), the same three sentences; [renewal] only when it is today or later (ruling 316). */
    fun editionWhen(realisation: BankedRealisation, target: String, renewal: LocalDate?): String = when (realisation) {
        BankedRealisation.NOW -> "Moving the whole domain to $target would save this from your next bill."
        BankedRealisation.AT_RENEWAL ->
            "On your annual plan you can move to $target at renewal${renewal?.let { " on ${date(it)}" } ?: ""}, if you choose it when you renew."
        else -> "On Flexible you could move to $target now; on an annual plan, at renewal, if you choose it when you renew."
    }

    fun editionKept(kept: Int, counted: Int) =
        "The saving counts the $kept ${pl(kept, "seat", "seats")} left once the $counted already counted as idle or as shared mailboxes are removed."
    /** Ruling 315: a storage verdict judged over fewer seats than the domain holds says so. */
    fun editionJudgedOver(kept: Int, counted: Int) =
        "It was judged over the $kept ${pl(kept, "seat", "seats")} left once the $counted already counted as idle or as shared mailboxes are removed."
    const val CHECK_BEFORE_SWITCH = "Check before you switch:"

    /** Verbatim from lib/edition.ts's CAVEAT_TEXT; `EditionAddOnAnswersTest` reads that file and fails if they differ. */
    fun caveat(c: EditionCaveat): String = when (c) {
        EditionCaveat.NO_MEET_RECORDING -> "Nobody needs to record Meet calls (Starter can't)."
        EditionCaveat.MEETINGS_OVER_100 -> "No meeting has more than 100 people (Starter's limit)."
        EditionCaveat.MEETINGS_OVER_150 -> "No meeting has more than 150 people (Standard's limit)."
        EditionCaveat.NO_NOISE_CANCELLATION -> "You can do without Meet's noise cancellation."
    }

    /** Ruling 321: neutral, since the engine also gives no saving for a mixed declared/list pair it cannot bound, not only for a missing price. */
    fun editionNoPrice(target: String, agent: String) =
        "The whole domain would fit $target's storage, but $agent cannot work out a saving from the prices it has for the two editions. Enter your rates for both in Settings to see one."
    fun editionStorage(used: String, kept: Int, current: String) =
        "Your domain uses $used of storage, more than a cheaper Business edition holds for $kept ${pl(kept, "user", "users")} with 20% to spare, so $current stays."
    const val VAULT_IN_USE = "Someone used Vault in the last six months, and Vault needs Business Plus, so Plus stays."
    fun notCheaper(agent: String) = "A smaller edition would fit your storage, but it is not cheaper at the prices $agent has for your licences."
    fun storageUnknown(agent: String) = "$agent could not read the domain's storage on this scan, so it cannot tell whether a smaller edition fits."
    fun vaultUnknown(agent: String) = "$agent could not check Vault use on this scan, and leaving Plus depends on it."
    fun noBusinessEdition(agent: String) = "Your domain is not on a Business edition, so $agent does not compare editions."
    const val MIXED_EDITIONS = "Your accounts are on more than one edition, so the question is not about one edition for the whole domain."
    const val CHEAPEST = "Your domain is on Business Starter, the cheapest Business edition."
    const val ALL_COUNTED = "Every seat is already counted as idle or as a shared mailbox, so no edition saving is left to count."
    const val SEE_EDITION_CARD = "See the edition card"

    // ---- GEMINI_NO_ACTIVITY ----

    const val GEMINI_LOCKED = "Gemini licence use is part of the paid plan."
    const val UPGRADE = "Upgrade"
    const val SEE_AI_SEATS = "See AI seats"
    fun geminiUnread(agent: String) = "$agent could not read the Gemini licences on this scan."
    fun geminiActivityUnread(agent: String) = "$agent could not read Gemini activity on this scan, so it judges no one."
    fun noGemini(agent: String) = "$agent found no Gemini add-on licence on your accounts."
    fun geminiIdle(count: Int, holders: Int, since: String) =
        "$count of $holders ${pl(holders, "person", "people")} with a Gemini licence ${pl(holders, "shows", "show")} no Gemini activity in Workspace apps since $since."
    fun geminiAllActive(holders: Int, since: String) =
        "All $holders ${pl(holders, "person", "people")} with a Gemini licence ${pl(holders, "shows", "show")} Gemini activity in Workspace apps since $since."
    fun geminiJudgedActive(judged: Int, agent: String) =
        "Of the $judged ${pl(judged, "person", "people")} with a Gemini licence $agent could judge, all show Gemini activity in Workspace apps."
    fun geminiNoneJudged(holders: Int, agent: String) =
        "$agent could not judge any of the $holders ${pl(holders, "person", "people")} with a Gemini licence yet."
    fun theirLicencesCost(count: Int, money: String, prov: String) =
        "${pl(count, "Their licence costs", "Their licences cost")} $money a month $prov."
    /** Ruling 320: the screen's own sum, of the priced idle licences only, and named as such. */
    fun pricedPartCost(priced: Int, money: String, prov: String) =
        "The $priced with a price ${pl(priced, "costs", "cost")} $money a month $prov."
    fun geminiUnpricedPart(count: Int, skuNames: List<String>) =
        "$count ${pl(count, "has", "have")} no price set; enter what you pay for ${skuNames.joinToString(", ")} in Settings to see what ${pl(count, "it costs", "they cost")}."
    fun geminiUnpriced(skuNames: List<String>) =
        "No price is set for ${skuNames.joinToString(", ")}; enter what you pay in Settings to see what they cost."
    /** Ruling 317: a licence priced in another currency is never summed with the tenant's, and the answer says it is left out. */
    const val NOTEBOOKLM = "NotebookLM and the Gemini app are not in this log."
    fun notJudgedReason(r: NotJudgedReason, agent: String): String = when (r) {
        NotJudgedReason.FIRST_OBSERVATION -> "$agent saw the licence for the first time on this scan"
        NotJudgedReason.ASSIGNED_RECENTLY -> "the licence was assigned recently"
        NotJudgedReason.ACCOUNT_TOO_NEW -> "the account is new"
        NotJudgedReason.ACTIVITY_UNAVAILABLE -> "the activity could not be read"
    }
    /** Ruling 319: with no reason recorded, the sentence ends at "yet". */
    fun geminiNotJudged(count: Int, reasons: List<String>) =
        "$count ${pl(count, "is", "are")} not judged yet" + (if (reasons.isEmpty()) "." else ": ${reasons.joinToString("; ")}.")

    // ---- ADDONS_ON_IDLE ----

    const val ADDONS_NOT_READ = "This scan did not read add-on licences."
    fun addOnsUnread(agent: String) = "$agent could not read add-on licences on this scan."
    fun addOnsSit(count: Int) = "$count add-on ${pl(count, "licence sits", "licences sit")} on suspended, archived or unused accounts."
    fun theyCost(count: Int, money: String, prov: String) = "${pl(count, "It costs", "They cost")} $money a month $prov."
    const val SET_PRICE_FOR_EACH = "Set a price for each in Settings to see what they cost."
    const val NO_ADDONS_ON_IDLE = "No add-on licence sits on a suspended, archived or unused account."
    fun noAddOnsAmongRead(agent: String) =
        "$agent found no add-on licence on a suspended, archived or unused account among the products it could read."
    fun addOnsCouldNotRead(products: List<String>) =
        "Could not read on this scan: ${products.joinToString(", ")}. Add-ons of those kinds may be missing here, or out of date."
    const val ADDONS_INVENTORY = "Archived User and Vault Former Employee licences are meant for such accounts and are not counted."
    const val SET_PRICES = "Set prices in Settings"
    const val NO_RECORDED_ACTIVITY = "no recorded activity"

    // ---- LEAVERS ----

    fun leavers(count: Int, suspended: Int, gone: Int): String {
        val parts = listOfNotNull(
            if (suspended > 0) "$suspended suspended and still licensed" else null,
            if (gone > 0) "$gone gone since the last scan" else null,
        )
        return "$count ${pl(count, "leaver", "leavers")}: ${parts.joinToString(", ")}."
    }
    const val NO_LEAVERS = "No suspended account still holds a licence, and no account has gone since the last scan."
    fun noLeaversFirstScan(agent: String) = "No suspended account still holds a licence. This is the first scan, so $agent cannot yet tell who has gone."
    /** Ruling 350: People lists suspended licensed accounts the leaver findings do not name, so "No suspended account …" would be false. */
    fun suspendedNotLeavers(count: Int, agent: String) =
        "$count suspended ${pl(count, "account still holds a licence", "accounts still hold licences")}, but $agent has not counted " +
            "${pl(count, "it as a leaver", "them as leavers")} on this scan, so it cannot say yet who has left."
    const val LEAVERS_LOG_NOT_READ = "Google's admin log was not read on this scan, so the offboarding steps are not shown."
    const val LEAVERS_LOG_UNREAD = "Google's admin log could not be read on this scan, so the offboarding steps could not be checked."
    /** Ruling 221, as People's `leaverSummaryText` says it. */
    fun leaverSummary(s: LeaverSummary) = "${s.seen} of ${s.total} steps seen in Google's admin log" + if (s.unknown > 0) "; ${s.unknown} could not be checked" else ""
    fun deletedOn(d: LocalDate) = "deleted on ${date(d)}"
    fun goneAfter(d: LocalDate) = "gone after ${date(d)}"
    const val GONE = "gone"
    /** Ruling 322: where a leaver count comes from when People shows no Leavers section on the scan. */
    const val LEAVER_SOURCE = "the directory and licences"

    // ---- JOINED_LEFT ----

    fun firstScan(agent: String, domain: String) =
        "This is $agent's first scan of $domain, so there is nothing to compare with yet. Ask again after the next scan."
    fun joinedLeft(previous: LocalDate, joined: Int, gone: Int): String {
        if (joined == 0 && gone == 0) return "Since the scan of ${date(previous)}, no account joined or left the directory."
        val a = if (joined == 0) "none joined" else "$joined ${pl(joined, "account", "accounts")} joined"
        val g = if (gone == 0) "none gone" else "$gone ${pl(gone, "account", "accounts")} gone"
        return "Since the scan of ${date(previous)}: $a, $g."
    }
    fun goneItem(deleted: LocalDate?) = "gone" + (deleted?.let { ", deleted on ${date(it)}" } ?: "")
    fun joinedItem(created: LocalDate?) = "joined" + (created?.let { ", created ${date(it)}" } ?: "")
    const val SEE_PEOPLE = "See People"

    // ---- LAST_LOGIN_WRONG ----

    fun lastLoginWrong(count: Int, threshold: Int) =
        "$count ${pl(count, "person is", "people are")} in use although their last sign-in is more than $threshold days old, or not recorded. " +
            "Judged by last sign-in alone, as most tools do, they would look inactive."
    fun readsMore(agent: String) = "$agent reads what people do in Gmail, Drive, Chat and mail apps, not only sign-ins."
    fun allSignedIn(agent: String, threshold: Int) = "Everyone $agent judged active has also signed in within $threshold days."

    // ---- ADMINS_NO_2SV, WHO_ADMINS (spec §1.4) ----

    fun hygieneUnread(agent: String, what: String) = "$agent could not read Google's account report on this scan, so it cannot say who $what."
    const val USES_2SV = "uses 2-step verification"
    const val HOLDS_ADMIN_ROLE = "holds an admin role"
    /** Final review 6: [date] is Google's report date, null when Google gave none; then no date is named, never the scan's. */
    private fun of(date: String?) = date?.let { " of $it" } ?: ""
    private fun report(date: String?) = "(Google's account report${of(date)})"
    fun adminsWithout2sv(count: Int, admins: Int, date: String?) =
        "$count of $admins admin ${pl(admins, "account", "accounts")} ${pl(count, "has", "have")} no 2-step verification ${report(date)}."
    fun allAdmins2sv(admins: Int, date: String?) = "Every admin account uses 2-step verification: $admins of $admins ${report(date)}."
    fun reportedAdmins2sv(reported: Int, date: String?) =
        "Of the $reported admin ${pl(reported, "account", "accounts")} Google reported on, all use 2-step verification ${report(date)}."
    /** Ruling 326: what a report naming no admin shows; never "every" over none. */
    fun noAdminShown(date: String?) = "Google's account report${of(date)} shows no account with an admin role."
    fun adminsUnreported(count: Int) = "For $count admin ${pl(count, "account", "accounts")}, Google's report did not say."
    fun roleUnreported(count: Int) = "Google did not say whether $count ${pl(count, "account holds", "accounts hold")} an admin role."
    /** Ruling 337: every admin unreported is unknown, never "all use" over none reported. */
    fun adminsAllUnreported(admins: Int, date: String?) =
        "Google's report${of(date)} did not say whether the $admins admin ${pl(admins, "account uses", "accounts use")} 2-step verification."
    /** Ruling 299; ruling 338: a report listing no active account says only that, never "each" over none. */
    fun domainWide2sv(active: Int, without: Int, unknown: Int, date: String?): String =
        if (active == 0) "Google's report${of(date)} lists no active accounts."
        else if (without == 0 && unknown == 0) "Across all $active active accounts, each uses 2-step verification."
        else "Across all $active active accounts, $without ${pl(without, "has", "have")} none." + if (unknown > 0) " Google did not say for $unknown of them." else ""
    fun notEnforced(count: Int) = "Google reports it is not enforced for $count of them."
    /** Ruling 340: the figures count the complement of the Security cards they name ("{yes} of {known}"), within what Google reported. */
    const val ADMINS_2SV_COMPLEMENT = "Security, Admins with 2-step verification: the admins reported without it"
    const val ENROLLED_2SV_COMPLEMENT = "Security, Enrolled in 2-step verification: the active accounts reported without it"
    const val SEE_HYGIENE = "See account hygiene"
    const val OPEN_2SV_CONSOLE = "Open 2-step verification in the Admin console"
    const val OPEN_ROLES_CONSOLE = "Open admin roles in the Admin console"
    const val SUPER_ADMIN_ITEM = "super admin"
    const val ADMIN_ROLE_ITEM = "admin role"
    /** Ruling 325 (the ledger's T8 ruling): it names the report's date, as every hygiene answer does (spec §1.4). */
    fun admins(admins: Int, supers: Int, date: String?) =
        "$admins ${pl(admins, "account holds", "accounts hold")} an admin role, $supers of them super ${pl(supers, "admin", "admins")} ${report(date)}."
    /** Ruling 327: Security's admin list shows these too, so the answer says why its count leaves them out. */
    fun inactiveAdmins(count: Int) =
        "$count suspended or archived ${pl(count, "account also holds", "accounts also hold")} an admin role; " +
            "${pl(count, "it cannot", "they cannot")} sign in, so ${pl(count, "it is", "they are")} not counted."
    /** Ruling 349: before the hook reconciled the scan, the finding-derived parts of `WHO_ADMINS` are not said. */
    fun adminFindingsPending(agent: String) =
        "$agent has not finished its checks on this scan yet, so this answer does not say which roles are new or whether one account alone " +
            "can administer everything; ask again in a minute."
    /** Settings audit spec §2 (ruling 510) verbatim; [groups] counts the distinct groups of the scan (ruling 540). */
    fun groupAdmins(agent: String, groups: Int) =
        "$groups ${pl(groups, "group holds", "groups hold")} an admin role: everyone in ${pl(groups, "it", "them")} is an admin, and $agent cannot see who that is."
    const val SOLE_SUPER_ADMIN = "Only one account can administer everything. If it is locked out, Google support is the only way back."
    fun lastSignedIn(d: LocalDate) = "last signed in ${date(d)}"
    fun newAdmin(grantedOn: LocalDate?) = "new since the last scan" + (grantedOn?.let { ", given on ${date(it)}" } ?: "")

    // ---- FORWARDING_OUTSIDE ----

    fun forwardingUnread(agent: String) =
        "$agent could not read Google's sign-in log on this scan, so it cannot say whether anyone forwards mail outside your domain."
    fun forwarding(people: Int, since: String) =
        "$people ${pl(people, "person", "people")} turned on automatic forwarding to an address outside your domain since $since. " +
            "The log shows when it was turned on, not whether it is still on."
    fun noForwarding(since: String) = "Nobody turned on forwarding to an outside address since $since."
    const val FORWARDING_ROUTING = "Mail routing an admin set up is in the admin log: ask \"Was anyone's mail exported, monitored or rerouted?\""
    fun forwardingItem(domain: String, on: String) = "to $domain · turned on $on"
    const val SEE_FORWARDING = "See forwarding"

    // ---- DRIVE_SHARED_OUTSIDE (Drive sharing spec §6.5, §3.5, §5) ----

    const val SEE_DRIVE = "See Drive sharing"
    fun driveSharers(people: Int, atLeast: Boolean) =
        "${if (atLeast) "At least $people" else "$people"} ${pl(people, "person", "people")} made files public or shared them outside the domain in the last 30 days (Google's Drive log)."
    const val NO_DRIVE_SHARING = "No files were made public or shared outside the domain in the last 30 days, as far as Google's Drive log shows."
    /** Ruling 718: the PARTIAL "none", which may not begin "No". */
    fun driveNoneSeen(agent: String) =
        "Google's Drive log, as far as $agent could read it, shows no file made public or shared outside the domain in the last 30 days."
    fun drivePartial(agent: String, kinds: List<String>) =
        "Google's Drive log had more sharing events than $agent reads in one scan, or part of it could not be read (${kinds.joinToString(", ")}). " +
            "The counts here are what $agent read: there may be more."
    fun driveNotCovered(skus: String, agent: String) =
        "Accounts on $skus are not covered: Google's Drive log shows none of their own files' activity, though they used Drive. " +
            "Files they own may have been shared without $agent seeing it."
    fun driveUnchecked(skus: String, agent: String) =
        "Accounts on $skus could not be checked on this scan: files they own may have been shared without $agent seeing it."
    /** Final review 10 (ruling 753): accounts on no licence the coverage names (none, or one past the 40 kept). */
    fun driveUncoveredAccounts(n: Int, agent: String) = if (n == 1) {
        "1 account could not be checked on this scan, since it holds no licence $agent could check: files it owns may have been shared without $agent seeing it."
    } else {
        "$n accounts could not be checked on this scan, since they hold no licence $agent could check: files they own may have been shared without $agent seeing it."
    }
    fun driveRefused(reason: String?, agent: String) =
        "Google did not return its Drive log for your domain${reason?.let { " (Google's answer: $it)" } ?: ""}. Your edition may not include it, " +
            "or the connected admin may not be allowed to see Drive reports. $agent cannot say whether files were shared."
    const val DRIVE_UNREAD = "Google's Drive log could not be read on this scan, so no sharing is shown. That does not mean there was none."
    fun driveOff(agent: String) = "$agent does not read Google's Drive log for this domain."
    fun driveHistory(windowStart: LocalDate) =
        "The log shows sharing changes, not everything that is shared: a file shared before ${date(windowStart)} is not counted."
    const val DRIVE_SOURCE = "Security, Files shared outside your domain"
    const val DRIVE_SHARED_BY_NOBODY_NAMED = "Files in shared drives, changed by someone outside your domain or not named"
    fun driveUnmatched(agent: String) = "Accounts $agent has no record of"
    /** Spec §3.4, ruling 725: "none seen" with its reason, for SKUs nobody on whom used Drive in the window. */
    fun driveNoSignal(skus: String) = "None seen for accounts on $skus: nobody on them used Drive in the last 30 days."
    fun driveSharedBy(actor: String) = "Files in shared drives, changed by $actor"
    /** Spec §5's words for one row's counts, each only above zero; [least] is "at least " on a PARTIAL read. */
    fun driveRow(
        public: Int, published: Int, link: Int, outside: Int, fileDomains: List<String>, moreFile: Int, members: Int,
        memberDomains: List<String>, moreMember: Int, restricted: Int, least: String,
    ): String {
        fun shown(domains: List<String>, more: Int): String {
            val named = domains.map { if (it in com.licencereclaim.drive.DriveSharingView.PERSONAL_DOMAINS) "$it (personal Google accounts)" else it }
            return named.joinToString(", ") + if (more > 0) " and $more more" else ""
        }
        val bits = listOfNotNull(
            public.takeIf { it > 0 }?.let { "$least$it public on the web" },
            published.takeIf { it > 0 }?.let { "$least$it published to the web" },
            link.takeIf { it > 0 }?.let { "$least$it shareable with anyone who has the link" },
            outside.takeIf { it > 0 }?.let { "$least$it shared outside" + if (fileDomains.isNotEmpty()) " with ${shown(fileDomains, moreFile)}" else "" },
            members.takeIf { it > 0 }?.let { m ->
                "added $least$m outside ${pl(m, "person", "people")} to shared drives" + if (memberDomains.isNotEmpty()) " (${shown(memberDomains, moreMember)})" else ""
            },
            restricted.takeIf { it > 0 }?.let { "$it since restricted again" },
        )
        return bits.joinToString(" · ")
    }

    // ---- ADMIN_CHANGES, MAIL_ACCESS (spec §1.5) ----

    const val ADMIN_LOG_NOT_READ = "This scan did not read Google's admin log."
    fun adminLogUnread(agent: String) =
        "Google's admin log could not be read on this scan, so $agent cannot say what changed. That does not mean nothing did."
    const val IN_FIRST_LOOK = "in the 7 days before this scan"
    fun noChanges(agent: String, since: String) = "No admin changes of the kinds $agent reads $since."
    fun noChangesInReadPart(agent: String, since: String) = "$agent found no admin changes $since in the part of the log it could read."
    /** Ruling 331: changes a person made that none of the lead's bits counts. */
    fun uncountedChanges(since: String) = "Google's admin log shows changes a person made $since, none of them of the kinds the weekly briefing counts."
    const val SEE_ADMIN_CHANGES = "See admin changes"
    fun mailAccess(since: String, exports: Int, monitors: Int, routed: Int): String {
        val bits = listOfNotNull(
            if (exports > 0) "$exports mailbox ${pl(exports, "export", "exports")} requested" else null,
            if (monitors > 0) "$monitors email ${pl(monitors, "monitor", "monitors")} set up" else null,
            if (routed > 0) "mail of $routed ${pl(routed, "account", "accounts")} routed to another address" else null,
        )
        return "Google's admin log since $since shows ${bits.joinToString(", ")}."
    }
    fun noMailAccess(since: String) = "No mailbox export, email monitor or mail routing is in Google's admin log since $since."
    fun noMailAccessInReadPart(agent: String, since: String) = "$agent found none since $since in the part of the log it could read."
    /** Ruling 332: only removals are in the log, so the answer lists them without a set-up to count. */
    fun mailAccessRemovalsOnly(since: String) = "Google's admin log since $since shows only email monitors or mail routes being removed."
    const val MAIL_ACCESS_PARTIAL = "Part of the log could not be read on this scan, so some of these may be missing."
    const val DELEGATION_NOTE = "Gmail delegation and a person's own forwarding are not in the admin log."
}
