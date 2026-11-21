package com.licencereclaim.agent

import com.licencereclaim.mail.OutgoingEmail
import com.licencereclaim.money.MoneyText
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SavingsLabels
import java.time.LocalDate
import java.util.UUID

data class BriefingText(val headline: String, val leads: Map<BriefingPart, String>)

/** The briefing without a model: always correct, used when AI is off, fails or is rejected (spec §3.1). */
object BriefingTemplate {
    const val CLEAN_HEADLINE = "Nothing needs your attention"

    const val QUIET_HEADLINE_PREFIX = "A quiet week on"

    fun write(f: BriefingFacts): BriefingText {
        if (f.quiet) return BriefingText("$QUIET_HEADLINE_PREFIX ${f.primaryDomain}", emptyMap())
        val parts = f.parts()
        // A scan that could not judge every seat cannot say nothing needs attention (Rule 9).
        val quiet = if (f.partlyJudged) partlyJudgedHeadline(f) else CLEAN_HEADLINE
        if (parts.isEmpty()) return BriefingText(quiet, emptyMap())
        // Seats the admin has already asked me to ignore are not news: the headline moves on, the lead still gives the figure.
        val nag = !f.idle.empty && f.idle.count != f.idleIgnored
        val headline = when {
            nag && f.idle.monthlyMinor != null -> "${money(f.idle.monthlyMinor, f)} a month on ${idleInHeadline(f)}"
            nag -> idleInHeadline(f)
            f.proposals.isNotEmpty() -> "${openProposals(f)} ${if (openProposals(f) == 1) "thing" else "things"} to decide"
            !f.changes.empty -> "What changed on ${f.primaryDomain}"
            !f.watch.empty -> "Worth keeping an eye on"
            !f.done.empty -> "What I did on ${f.primaryDomain}"
            // Never "Nothing needs your attention" over security changes, even when every idle seat is ignored.
            !f.adminLog.empty -> adminLogHeadline(f.primaryDomain)
            !f.flagged.empty -> flaggedHeadline(f.primaryDomain)
            !f.drive.empty -> driveHeadline(f.primaryDomain)
            !f.alerts.empty -> alertsHeadline(f.primaryDomain)
            // Scheduled actions spec §5.6: never "Nothing needs your attention" over a schedule waiting for the admin (ruling 650).
            !f.scheduled.empty -> scheduledHeadline(f)
            else -> quiet
        }
        return BriefingText(headline, parts.associateWith { lead(it, f) })
    }

    fun lead(part: BriefingPart, f: BriefingFacts): String = when (part) {
        BriefingPart.NUMBER -> {
            val ignored = if (f.idleIgnored > 0) ", ${f.idleIgnored} of them you've asked me to ignore" else ""
            val base = "You're paying " + (f.idle.monthlyMinor?.let { "${money(it, f)} a month for " } ?: "for ") + idleInLead(f) + "$ignored."
            val unpriced = if (f.idle.unpricedCount > 0) " ${f.idle.unpricedCount} of them ${if (f.idle.unpricedCount == 1) "holds" else "hold"} a licence we could not price." else ""
            "$base$unpriced ${qualifier(f)}"
        }
        BriefingPart.DONE -> {
            val d = f.done
            val since = "Since " + (d.since?.format(SavingsLabels.dayMonth) ?: "the last briefing") + ","
            val released = d.released.count.takeIf { it > 0 }?.let { n ->
                val unpriced = d.released.unpricedCount
                // A figure only for the whole count: a subtotal beside an unpriced release would read as the total (Rule 3).
                "I released ${licences(n)} you approved" + when {
                    d.statedMonthlyMinor() != null -> {
                        // Ruling 197: released add-ons are stated apart, in their own terms; the plan's qualifier covers the rest.
                        val addOns = d.releasedAddOns.count
                        val addOnMinor = d.releasedAddOns.monthlyMinor?.takeIf { addOns > 0 }
                        val workspace = (d.statedMonthlyMinor()!! - (addOnMinor ?: 0)).takeIf { n > addOns }
                        " (${BriefingEmail.releaseSum(workspace, addOnMinor, addOns, f.currency, BriefingEmail.planTiming(f.planType))})."
                    }
                    unpriced >= n -> "; we could not price ${if (n == 1) "it" else "them"}."
                    unpriced > 0 -> "; $unpriced of them we could not price."
                    else -> "."
                }
            }
            val undo = d.undoUntil?.let { "You can undo ${if (d.released.count == 1) "it" else "each"} in the app until ${it.format(SavingsLabels.dayMonth)}." }
            val undone = d.undone.takeIf { it > 0 }?.let { "I undid ${if (it == 1) "1 change" else "$it changes"} you asked me to." }
            val failed = d.notThrough.takeIf { it > 0 }?.let { "${if (it == 1) "1 approved change" else "$it approved changes"} did not go through; Activity says why." }
            "$since " + listOfNotNull(released, undo, undone, failed).joinToString(" ")
        }
        BriefingPart.SCHEDULED -> scheduledLead(f.scheduled)
        BriefingPart.CHANGES -> {
            val c = f.changes
            val bits = listOfNotNull(
                c.becameDormant.count.takeIf { it > 0 }?.let { "${seats(it)} became inactive" },
                c.returnedToActivity.takeIf { it > 0 }?.let { "${seats(it)} returned to activity" },
                c.nowCountedActive.takeIf { it > 0 }?.let { "${seats(it)} now counted as active: ${if (it == 1) "reads" else "read"} mail in a mail app" },
                c.released.count.takeIf { it > 0 }?.let { "${licences(it)} released" },
                c.newUsers.takeIf { it > 0 }?.let { "$it new ${if (it == 1) "user" else "users"}" },
                c.usersGone.takeIf { it > 0 }?.let { "$it ${if (it == 1) "user" else "users"} gone" },
                c.newAdminRoles.takeIf { it > 0 }?.let { "$it new admin ${if (it == 1) "role" else "roles"}" },
                c.newOutsideForwarding.takeIf { it > 0 }?.let { "$it ${if (it == 1) "account" else "accounts"} started forwarding mail outside the domain" },
            )
            "Since " + (f.previousScanOn?.let { "the scan on ${it.format(SavingsLabels.longDate)}" } ?: "last time") + ": " + bits.joinToString(", ") + "."
        }
        BriefingPart.ADMIN_LOG -> adminLogLead(f.adminLog)
        BriefingPart.FLAGGED -> flaggedLead(f.flagged)
        BriefingPart.DRIVE_SHARING -> driveLead(f.drive)
        BriefingPart.ALERT_CENTER -> alertsLead(f.alerts)
        BriefingPart.PROPOSE -> {
            val total = openProposals(f)
            val waiting = if (total == 1) "1 proposal is waiting" else "$total proposals are waiting"
            // The email lists the biggest few; the count says how many more wait in the app.
            val listed = when {
                total <= f.proposals.size -> ""
                f.proposals.size == 1 -> "; here is the biggest"
                else -> "; here are the ${f.proposals.size} biggest"
            }
            "$waiting for your decision$listed. Nothing happens until you approve one${if (f.approveFromEmail) "" else " in the app"}."
        }
        BriefingPart.WATCH -> {
            val w = f.watch
            val bits = listOfNotNull(
                w.atRiskBeforeRenewal.count.takeIf { it > 0 }?.let { "${seats(it)} likely unused by renewal" },
                w.neverUsedInGrace.takeIf { it > 0 }?.let { n ->
                    "${licences(n)} never used" + w.neverUsedNeverSignedIn.takeIf { it > 0 }
                        ?.let { m -> " (${if (m == 1) "1 seat was" else "$m seats were"} never signed in to)" }.orEmpty()
                },
                w.withoutTwoSv.takeIf { it > 0 }?.let { "$it ${if (it == 1) "account" else "accounts"} without 2-step verification" },
                w.adminRoles.takeIf { it > 0 }?.let { "$it admin ${if (it == 1) "role" else "roles"}" },
            )
            "Worth watching: " + bits.joinToString(", ") + "." + (renewalNote(f)?.let { " $it" } ?: "")
        }
    }

    /** Ruling 650: the headline when scheduled approvals are the only thing to say. */
    fun scheduledHeadline(f: BriefingFacts) = "Scheduled ${if (f.scheduled.allReleases) "releases" else "changes"} on ${f.primaryDomain}"

    /** "Tuesday 15 December": the day a scheduled approval is due, as spec §5.6 writes it. */
    val SCHEDULED_DAY: java.time.format.DateTimeFormatter = java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM", java.util.Locale.UK)

    /**
     * Scheduled actions spec §5.6, verbatim: "Coming up: {2} releases scheduled this week, the first on {Tuesday 15 December}."
     * (one: "..., on {date}."), then for each hold the admin must act on, "{1} scheduled release is waiting for you: {the hold in a
     * few words}." Counts and dates only, never a figure. The template's alone: not in [MODEL_PARTS].
     */
    fun scheduledLead(s: BriefingScheduled): String {
        val noun = if (s.allReleases) "release" else "change"
        fun things(n: Int) = "$n $noun${if (n == 1) "" else "s"}"
        fun waiting(n: Int, one: String, many: String) =
            "${n} scheduled $noun${if (n == 1) " is" else "s are"} waiting for you: ${if (n == 1) one else many}."
        val coming = s.firstDue?.takeIf { s.dueThisWeek > 0 }?.let { d ->
            "Coming up: ${things(s.dueThisWeek)} scheduled this week, ${if (s.dueThisWeek == 1) "on" else "the first on"} ${d.format(SCHEDULED_DAY)}."
        }
        return listOfNotNull(
            coming,
            s.missed.takeIf { it > 0 }?.let { waiting(it, "it could not run on its date", "they could not run on their dates") },
            s.planChanged.takeIf { it > 0 }?.let {
                waiting(it, "your plan or renewal date changed, so its date needs confirming", "your plan or renewal date changed, so their dates need confirming")
            },
            s.notPaid.takeIf { it > 0 }?.let {
                waiting(it, "your plan has ended, so it runs only if the plan is renewed in time", "your plan has ended, so they run only if the plan is renewed in time")
            },
        ).joinToString(" ")
    }

    /** Spec §5.6: with names in email on, at most this many rows are named, then "and {N} more". */
    const val MAX_SCHEDULED_LINES = 5

    /** Spec 2026-11-19 (admin log) §2.2, verbatim: the headline when the admin log is the only thing to say. */
    fun adminLogHeadline(domain: String) = "Admin changes on $domain"

    /** Spec 2026-11-19 (admin log) §2.2, verbatim, and rulings 211, 233, 234. */
    const val ADMIN_LOG_PARTIAL = "Part of the log could not be read on this scan."
    const val ADMIN_LOG_UNREAD = "Google's admin log could not be read on this scan."
    const val AUTO_LICENSING_WARNING = "While automatic licensing is on, Google can give a released licence to someone else."

    /**
     * "In Google's admin log since {D}: {bits}." or, on a first look, "... in the 7 days before this scan: {bits}.", then the
     * automatic-licensing warning and the partly-read note. Bits in the spec's order, each only above zero.
     */
    fun adminLogLead(a: BriefingAdminLog): String {
        val head = a.since?.takeUnless { a.firstLook }?.let { "In Google's admin log since ${it.format(SavingsLabels.longDate)}" }
            ?: "In Google's admin log in the 7 days before this scan"
        val warning = if (a.autoLicensing > 0) " $AUTO_LICENSING_WARNING" else ""
        val partial = if (a.incomplete) " $ADMIN_LOG_PARTIAL" else ""
        return "$head: ${adminLogBits(a).joinToString(", ")}.$warning$partial"
    }

    /** The `ADMIN_LOG` lead's bits (spec 2026-11-19 §2.2), in its order, each only above zero; shared by Home's daily-check line. */
    fun adminLogBits(a: BriefingAdminLog): List<String> {
        fun n(k: Int, one: String, many: String) = if (k == 1) one else many
        return listOfNotNull(
            a.autoLicensing.takeIf { it > 0 }?.let { "automatic licensing changed for $it ${n(it, "product", "products")}" },
            a.emailMonitors.takeIf { it > 0 }?.let { "$it email ${n(it, "monitor", "monitors")} set up" },
            a.mailboxExports.takeIf { it > 0 }?.let { "$it mailbox ${n(it, "export", "exports")} requested" },
            a.adminGrants.takeIf { it > 0 }?.let { "$it ${n(it, "account", "accounts")} given admin rights" },
            a.apiClientsDelegated.takeIf { it > 0 }?.let { "domain-wide access given to $it API ${n(it, "client", "clients")}" },
            a.twoSvOff.takeIf { it > 0 }?.let { "2-step verification turned off for $it ${n(it, "account", "accounts")}" },
            a.signInSettings.takeIf { it > 0 }?.let { "$it sign-in or app access ${n(it, "setting", "settings")} changed" },
            a.appsInstalled.takeIf { it > 0 }?.let { "$it Marketplace ${n(it, "app", "apps")} installed" },
            a.suspended.takeIf { it > 0 }?.let { "$it ${n(it, "account", "accounts")} suspended" },
            // Ruling 211: "1 deleted" only right after the suspensions, whose "accounts" it shares.
            a.deleted.takeIf { it > 0 }?.let { if (a.suspended > 0) "$it deleted" else "$it ${n(it, "account", "accounts")} deleted" },
            a.transfers.takeIf { it > 0 }?.let { "$it data ${n(it, "transfer", "transfers")} requested" },
            a.appSettings.takeIf { it > 0 }?.let { "$it app ${n(it, "setting", "settings")} changed in ${a.apps} ${n(a.apps, "app", "apps")}" },
        )
    }

    const val DAILY_CHECK_PARTIAL = "Part of the log could not be read on the daily check."

    /**
     * Admin-log poll spec (2026-11-21) §4.2, ruling 868: Home's line for what the daily read found since [scanOn], in the
     * briefing's bits. Null when there is nothing to say.
     */
    fun dailyCheckLead(a: BriefingAdminLog, g: BriefingFlagged, scanOn: LocalDate): String? {
        val admin = adminLogBits(a)
        val flagged = flaggedBits(g)
        if (admin.isEmpty() && flagged.isEmpty()) return null
        val since = "Since the scan on ${scanOn.format(SavingsLabels.longDate)}, Radar's daily check found"
        val sentences = listOfNotNull(
            admin.takeIf { it.isNotEmpty() }?.let { "$since in Google's admin log: ${it.joinToString(", ")}." },
            flagged.takeIf { it.isNotEmpty() }?.let {
                if (admin.isEmpty()) "$since that Google flagged in its sign-in log: ${it.joinToString(", ")}." else "Google flagged in its sign-in log: ${it.joinToString(", ")}."
            },
            DAILY_CHECK_PARTIAL.takeIf { a.incomplete || g.incomplete },
        )
        return sentences.joinToString(" ")
    }

    /** Spec 2026-11-20 §4.2, verbatim: the headline when Google's warnings are the only thing to say. */
    fun flaggedHeadline(domain: String) = "Google's account warnings on $domain"

    const val FLAGGED_PARTIAL = "Part of the sign-in log could not be read on this scan."

    /**
     * Spec 2026-11-20 §4.2, verbatim: "In case you missed it, Google flagged in its sign-in log since {D}: {bits}. The Admin
     * console's alert center and the account's page have the details." On a first look, "in the 7 days before this scan". Bits in
     * the spec's order, each only above zero; then the partly-read note.
     */
    fun flaggedLead(g: BriefingFlagged): String {
        val head = g.since?.takeUnless { g.firstLook }?.let { "In case you missed it, Google flagged in its sign-in log since ${it.format(SavingsLabels.longDate)}" }
            ?: "In case you missed it, Google flagged in its sign-in log in the 7 days before this scan"
        val partial = if (g.incomplete) " $FLAGGED_PARTIAL" else ""
        return "$head: ${flaggedBits(g).joinToString(", ")}. The Admin console's alert center and the account's page have the details.$partial"
    }

    /** The `FLAGGED` lead's bits (spec 2026-11-20 §4.2), in its order, each only above zero; shared by Home's daily-check line. */
    fun flaggedBits(g: BriefingFlagged): List<String> {
        fun accounts(k: Int) = "$k ${if (k == 1) "account" else "accounts"}"
        return listOfNotNull(
            g.passwordLeak.takeIf { it > 0 }?.let { "${accounts(it)} disabled after a password leak" },
            g.hijacked.takeIf { it > 0 }?.let { "${accounts(it)} disabled as hijacked" },
            g.spam.takeIf { it > 0 }?.let { "${accounts(it)} disabled for spam" },
            g.otherDisabled.takeIf { it > 0 }?.let { "${accounts(it)} disabled for another reason" },
            g.govAttack.takeIf { it > 0 }?.let { "a possible government-backed attack on ${accounts(it)}" },
            g.suspicious.takeIf { it > 0 }?.let { "suspicious sign-ins on ${accounts(it)}" },
            g.suspiciousSession.takeIf { it > 0 }?.let { "${accounts(it)} signed out over a suspicious session" },
        )
    }

    /** Alert center spec §5.2, verbatim: the headline when Google's alerts are the only thing to say. */
    fun alertsHeadline(domain: String) = "Google's alerts on $domain"

    const val ALERTS_PARTIAL = "Part of the alert list could not be read on this scan, so there may be more."
    const val ALERTS_UNREAD = "Google's alert center was not available on this scan."

    /**
     * Spec §5.2, verbatim: "In Google's alert center since {D}: {n} new alerts of {k} types, {h} of high severity. Open the alert
     * center in the Admin console for the details." On a first look, "in the 30 days before this scan". Counts only (ruling 911).
     */
    fun alertsLead(a: BriefingAlerts): String {
        val head = a.since?.takeUnless { a.firstLook }?.let { "In Google's alert center since ${it.format(SavingsLabels.longDate)}" }
            ?: "In Google's alert center in the 30 days before this scan"
        // Review N-7: a first look counts the window, so it says "alerts", not "new alerts".
        val count = (if (a.partial) "at least " else "") + "${a.alerts} ${if (a.firstLook) "" else "new "}${if (a.alerts == 1) "alert" else "alerts"}" +
            (if (a.types > 1) " of ${a.types} types" else "")
        val high = a.high.takeIf { it > 0 }?.let { ", $it of high severity" }.orEmpty()
        return "$head: $count$high. Open the alert center in the Admin console for the details." + (if (a.partial) " $ALERTS_PARTIAL" else "")
    }

    /** Drive sharing spec §6.3, verbatim: the headline when the Drive log is the only thing to say. */
    fun driveHeadline(domain: String) = "Files shared outside $domain"

    /** Spec §3.5's briefing sentences, verbatim; [driveUnchecked] is ruling 708's, for SKUs that could not be checked. */
    const val DRIVE_PARTIAL = "Part of the Drive log could not be read on this scan, so there may be more."
    const val DRIVE_UNREAD = "Google's Drive log was not available on this scan."
    fun driveSilent(skus: String) = "Google's Drive log shows nothing for accounts on $skus, so their files are not counted."
    fun driveUnchecked(skus: String) = "Google's Drive log could not be checked for accounts on $skus on this scan, so their files may not be counted."

    /**
     * Spec §6.3, verbatim: "In Google's Drive log since {D}: {bits}." or, on a first look, "in the 7 days before this scan", then
     * the partly-read and not-covered sentences. Counts only: no person and no outside domain (ruling 671). Bits in the spec's
     * order, each only above zero; the first file bit carries the noun (ruling 706).
     */
    fun driveLead(d: BriefingDrive): String {
        var noun = true
        fun files(k: Int): String = "$k" + if (noun) " ${if (k == 1) "file" else "files"}".also { noun = false } else ""
        val bits = listOfNotNull(
            d.public.takeIf { it > 0 }?.let { "${files(it)} made public on the web" },
            d.published.takeIf { it > 0 }?.let { "${files(it)} published to the web" },
            d.link.takeIf { it > 0 }?.let { "${files(it)} shared with anyone who has the link" },
            d.outside.takeIf { it > 0 }?.let { n ->
                "${files(n)} shared with people outside your domain" +
                    d.outsideDomains.takeIf { it > 0 }?.let { k -> " ($k ${if (k == 1) "domain" else "domains"})" }.orEmpty()
            },
            d.members.takeIf { it > 0 }?.let { "$it outside ${if (it == 1) "person" else "people"} added to shared drives" },
        )
        val head = d.since?.takeUnless { d.firstLook }?.let { "In Google's Drive log since ${it.format(SavingsLabels.longDate)}" }
            ?: "In Google's Drive log in the 7 days before this scan"
        val notes = listOfNotNull(
            DRIVE_PARTIAL.takeIf { d.incomplete },
            d.silentSkus.takeIf { it.isNotEmpty() }?.let { driveSilent(skuList(it)) },
            d.unreadSkus.takeIf { it.isNotEmpty() }?.let { driveUnchecked(skuList(it)) },
        )
        return "$head: ${bits.joinToString(", ")}." + notes.joinToString("") { " $it" }
    }

    private fun skuList(names: List<String>) = if (names.size <= 1) names.joinToString("") else names.dropLast(1).joinToString(", ") + " and " + names.last()

    /** The parts the model may write: never PROPOSE, whose count moves with every decision. */
    val MODEL_PARTS = setOf(BriefingPart.NUMBER, BriefingPart.CHANGES, BriefingPart.WATCH)

    /** Said after the model's NUMBER lead by code, never by the model: "You've asked me to ignore 3 of them." */
    fun ignoredNote(f: BriefingFacts): String? =
        if (f.idleIgnored > 0) "You've asked me to ignore ${f.idleIgnored} of them." else null

    /** Said after the WATCH lead by code, never by the model, whose words are kept for days: "Renewal in 40 days." */
    fun renewalNote(f: BriefingFacts): String? = f.watch.daysToRenewal?.let { "Renewal in ${days(it)}." }

    /**
     * The full text for [f] from model words written for [f]'s [BriefingFacts.stable] facts: the
     * model's headline and NUMBER, CHANGES and WATCH leads, the ignored note after the NUMBER lead,
     * the countdown after the WATCH lead, and the template's PROPOSE lead, so its count always matches the proposals listed. A part the
     * model's text lacks gets the template's lead.
     */
    fun complete(f: BriefingFacts, model: BriefingText): BriefingText =
        BriefingText(
            model.headline,
            f.parts().associateWith { part ->
                val written = model.leads[part]?.takeIf { part in MODEL_PARTS }
                when {
                    written == null -> lead(part, f)
                    part == BriefingPart.NUMBER -> listOfNotNull(written, ignoredNote(f)).joinToString(" ")
                    part == BriefingPart.WATCH -> listOfNotNull(written, renewalNote(f)).joinToString(" ")
                    else -> written
                }
            },
        )

    /**
     * Said by code right under the scan's date, outside the model's words: how much of the domain this scan could not
     * judge (the dashboard's "could not judge" and "judged on incomplete evidence"). Null when it judged every seat.
     */
    fun coverageNote(f: BriefingFacts): String? {
        val coverage = when {
            f.unknownSeats > 0 && f.degradedSeats > 0 ->
                "I could not judge ${seats(f.unknownSeats)} on this scan and ${f.degradedSeats} more ${if (f.degradedSeats == 1) "is" else "are"} judged on incomplete evidence"
            f.unknownSeats > 0 -> "I could not judge ${seats(f.unknownSeats)} on this scan"
            f.degradedSeats > 0 -> "${seats(f.degradedSeats)} on this scan ${if (f.degradedSeats == 1) "is" else "are"} judged on incomplete evidence"
            else -> return null
        }
        return "$coverage, so what I say here may change after the next one."
    }

    /**
     * What the renewal countdown says above the usual briefing: the date, what the renewal planner's figure could save, and
     * the step Google needs, since a commitment otherwise renews for the accounts held that day. The date alone and never
     * "tomorrow" or "in N days": the words are frozen when queued and the sender may retry for days. Template text added by
     * code, never the model's. Null unless the frozen facts state an annual plan with a renewal ahead.
     */
    fun renewalLead(f: BriefingFacts): String? {
        val date = f.renewalDate?.takeIf { RoutineScheduler.hasRenewal(f.planType) } ?: return null
        f.watch.daysToRenewal ?: return null
        val figure = f.realisableAtRenewalMinor?.takeIf { it > 0 }?.let {
            " Releasing what I found could save up to ${money(it, f)} a month from that day${if (f.figureEstimated) " (estimate)" else ""}."
        } ?: ""
        return "Your annual plan renews on ${date.format(SavingsLabels.longDate)}.$figure ${renewalStep()}"
    }

    /** The step that lowers the bill at a renewal: every countdown says it, in these words. */
    fun renewalStep() = "To lower the bill, choose ${ProposalText.REDUCE_AT_RENEWAL} under Billing and bring your user count down before it renews."

    private fun partlyJudgedHeadline(f: BriefingFacts) =
        if (f.unknownSeats > 0) "I could not judge ${seats(f.unknownSeats)} on this scan"
        else "${seats(f.degradedSeats)} judged on incomplete evidence"

    /**
     * The seats behind the figure. A suspended seat counts as idle however recently it was used (the dormancy rules:
     * suspended is already reclaimable), so "nobody has used" and "no activity" are said only of the others.
     */
    private fun idleInHeadline(f: BriefingFacts): String {
        val inactive = f.idle.count - f.idleSuspended
        return when {
            f.idleSuspended == 0 -> "${seats(f.idle.count)} nobody has used in ${days(f.thresholdDays.toLong())}"
            inactive == 0 -> "${f.idle.count} suspended ${if (f.idle.count == 1) "seat" else "seats"}"
            else -> "${seats(f.idle.count)}: $inactive unused in ${days(f.thresholdDays.toLong())}, ${f.idleSuspended} suspended"
        }
    }

    private fun idleInLead(f: BriefingFacts): String {
        val inactive = f.idle.count - f.idleSuspended
        return when {
            f.idleSuspended == 0 -> "${seats(f.idle.count)} with no activity in ${days(f.thresholdDays.toLong())}"
            inactive == 0 -> "${f.idle.count} suspended ${if (f.idle.count == 1) "seat" else "seats"}"
            else -> "${seats(f.idle.count)}: $inactive with no activity in ${days(f.thresholdDays.toLong())} and ${f.idleSuspended} suspended"
        }
    }

    /** The dashboard's realisability wording, from the same labels (CLAUDE.md Risk 1). */
    fun qualifier(f: BriefingFacts): String = when (f.planType) {
        PlanType.FLEXIBLE -> "On the Flexible plan that saving starts the cycle after the licences are released."
        PlanType.ANNUAL_COMMITMENT -> "On an annual plan the saving can apply only at renewal" + (f.renewalDate?.let { " on ${it.format(SavingsLabels.longDate)}" } ?: "") + "${SavingsLabels.IF_FEWER}; releasing earlier frees the seats for new hires."
        PlanType.UNKNOWN -> "If you're on the Flexible plan the saving starts next cycle; on an annual plan, at renewal ${SavingsLabels.RENEW_FOR_FEWER}. Declare your plan in Settings to see which."
    }

    /** Every open proposal, never fewer than the lines listed. */
    private fun openProposals(f: BriefingFacts) = maxOf(f.openProposalCount, f.proposals.size)

    private fun money(minor: Long, f: BriefingFacts) = "${MoneyText.grouped(minor)} ${f.currency}"
    private fun days(n: Long) = "$n ${if (n == 1L) "day" else "days"}"
    private fun seats(n: Int) = "$n ${if (n == 1) "seat" else "seats"}"
    private fun licences(n: Int) = "$n ${if (n == 1) "licence" else "licences"}"
}

/** The briefing as an email. Pure. */
object BriefingEmail {
    data class Links(
        val home: String, val proposal: (UUID) -> String, val unsubscribe: String, val settings: String,
        /** A signed confirm page for one proposal; null when the email carries none. */
        val confirm: ((UUID) -> String)? = null,
        val batch: BatchLink? = null,
        /** Names are off: say once how to approve from the email. */
        val namesHint: Boolean = false,
    )

    /**
     * [monthlyMinor] is the whole batch's figure; [addOnMonthlyMinor] the part of it on [addOns] add-on releases, stated apart
     * from the plan's qualifier (ruling 197).
     */
    data class BatchLink(
        val url: String, val count: Int, val monthlyMinor: Long?, val currency: com.licencereclaim.money.Currency,
        val addOnMonthlyMinor: Long? = null, val addOns: Int = 0,
    )

    /** One paragraph; [link] is printed under it, labelled [linkLabel]. */
    data class Line(val text: String, val link: String? = null, val linkLabel: String = "Review in the app")

    /** [routine] picks the subject and the "why you're getting this" line; the body is the briefing's either way, under the renewal countdown's own lead. */
    fun render(
        f: BriefingFacts, text: BriefingText, labels: Map<UUID, String>, links: Links, agentName: String, recipient: String,
        routine: RoutineKind = RoutineKind.WEEKLY_BRIEFING,
    ): OutgoingEmail {
        val lines = mutableListOf<Line>()
        val renewalLead = BriefingTemplate.renewalLead(f).takeIf { routine == RoutineKind.RENEWAL_COUNTDOWN && !f.sample }
        // A renewal with a step to take is not "nothing needs your attention": the countdown's own name stands in.
        val headline = if (renewalLead != null && text.headline == BriefingTemplate.CLEAN_HEADLINE) subjectPrefix(f, routine) else text.headline
        lines += Line(headline)
        // Fixed, outside the model's words: the reader must know how old the figures are.
        lines += Line(scanLine(f.scanOn))
        BriefingTemplate.coverageNote(f)?.let { lines += Line(it) }
        // Spec §2.2: said only when the scan before read the log (BriefingAdminLog.unreadWhole), so a scope never granted is not repeated weekly.
        if (f.adminLog.unreadWhole) lines += Line(BriefingTemplate.ADMIN_LOG_UNREAD)
        // Drive sharing spec §3.5: likewise, only when the scan before read the Drive log.
        if (f.drive.unreadWhole) lines += Line(BriefingTemplate.DRIVE_UNREAD)
        // Alert center spec §5.2: likewise, only when the scan before read the alerts.
        if (f.alerts.unreadWhole) lines += Line(BriefingTemplate.ALERTS_UNREAD)
        if (f.quiet) return assemble(quietLines(f, lines, links), whyLine(f, routine), links, agentName, recipient, subject(f, headline, routine))
        renewalLead?.let { lines += Line(it) }
        for (part in f.parts()) {
            lines += Line(text.leads[part] ?: BriefingTemplate.lead(part, f))
            if (part == BriefingPart.PROPOSE) {
                f.proposals.forEachIndexed { i, p ->
                    val label = labels[p.id]?.let { "$it: " } ?: ""
                    val figure = p.monthlyMinor?.let {
                        val timing = timing(p.realisable, p.addOn)?.let { t -> ", $t" } ?: ""
                        " (${MoneyText.grouped(it)} ${p.currency ?: f.currency} a month$timing)"
                    } ?: ""
                    val confirm = links.confirm?.takeIf { p.kind.approvableByLink }?.invoke(p.id)
                    lines += Line("${i + 1}. $label${p.description}$figure", confirm ?: links.proposal(p.id), if (confirm != null) "Approve or decline" else "Review in the app")
                }
                links.batch?.let { b ->
                    // Ruling 197: the add-on releases' part of the figure is stated apart from the plan's qualifier.
                    val addOnMinor = b.addOnMonthlyMinor?.takeIf { b.addOns > 0 }
                    val figure = b.monthlyMinor?.let {
                        val workspace = (it - (addOnMinor ?: 0)).takeIf { b.count > b.addOns }
                        " (${releaseSum(workspace, addOnMinor, b.addOns, b.currency, planTiming(f.planType))})"
                    } ?: ""
                    lines += Line("Approve all ${b.count} licence releases$figure", b.url, "Open")
                }
                if (links.namesHint) lines += Line("To approve straight from this email, turn on names in email in Settings.", links.settings, "Settings")
            }
            // Spec §5.6: one line per row only with names in email on (labels by proposal id, never in the facts); counts only otherwise.
            // A held row says it waits for the admin; a suspension is named as one (Batch B review).
            if (part == BriefingPart.SCHEDULED && f.scheduled.rows.any { it.id in labels }) {
                val rows = f.scheduled.rows
                rows.take(BriefingTemplate.MAX_SCHEDULED_LINES).forEach { r ->
                    val what = if (r.kind == ProposalKind.SUSPEND_USER) "suspension" else r.skuName ?: "a licence"
                    val waits = if (r.held) " (waiting for you)" else ""
                    lines += Line("${labels[r.id] ?: "an account no longer in the directory"}: $what on ${r.on.format(BriefingTemplate.SCHEDULED_DAY)}$waits")
                }
                if (rows.size > BriefingTemplate.MAX_SCHEDULED_LINES) lines += Line("and ${rows.size - BriefingTemplate.MAX_SCHEDULED_LINES} more", links.home, "Open the app")
            }
        }
        // The DONE figure is a sum of the proposals' own figures, so a list price can feed it when the scan's does not.
        if (f.figureEstimated || f.done.statedFigureEstimated()) lines += Line(SavingsLabels.listPriceNote(f.planType))
        return assemble(lines, whyLine(f, routine), links, agentName, recipient, subject(f, headline, routine))
    }

    /**
     * When a proposal's monthly figure can be saved, under the declared plan: the words the email and the confirm page
     * share. Null when it is now (the confirm page says so itself) or never.
     */
    fun timing(realisable: Realisable, addOn: Boolean = false): String? = when {
        // Ruling 197: an add-on is billed on a plan of its own, which the app does not know; never the Workspace plan's words.
        addOn && realisable != Realisable.NONE -> ADDON_TIMING
        realisable == Realisable.AT_RENEWAL -> "at renewal ${SavingsLabels.RENEW_FOR_FEWER}"
        realisable == Realisable.UNKNOWN_PLAN -> "if you're on the Flexible plan"
        else -> null
    }

    /** Ruling 197: what one add-on release's figure depends on, and several's. */
    const val ADDON_TIMING = "if the add-on is billed flexibly"
    const val ADDONS_TIMING = "if the add-ons are billed flexibly"

    /**
     * A sum of releases in words, inside its brackets or after "Together:": the Workspace releases' [workspaceMinor] with the
     * plan's [timing] (null on the Flexible plan, as [planTiming] gives it), and the [addOns] add-on releases' [addOnMinor]
     * stated apart, in their own terms (ruling 197). [workspaceMinor] null: all of them are add-ons; [addOns] 0: none is, and
     * the words are what a sum of releases always said.
     */
    fun releaseSum(workspaceMinor: Long?, addOnMinor: Long?, addOns: Int, currency: com.licencereclaim.money.Currency, timing: String?): String {
        fun amount(minor: Long) = "${MoneyText.grouped(minor)} $currency a month"
        val workspace = workspaceMinor?.let { amount(it) + (timing?.let { t -> ", $t" } ?: "") }
        val addOn = addOnMinor?.takeIf { addOns > 0 }?.let(::amount)
        return when {
            addOn == null -> workspace ?: ""
            workspace == null -> "$addOn, ${if (addOns == 1) ADDON_TIMING else ADDONS_TIMING}"
            else -> "$workspace, plus $addOn on ${if (addOns == 1) "an add-on, if it is" else "add-ons, if they are"} billed flexibly"
        }
    }

    /**
     * When a sum of releases saves its monthly figure under the declared [planType], in the single lines' words ([timing]):
     * for the batch line, the confirm page's total and the DONE figure (CLAUDE.md Risk 1). Null on the Flexible plan.
     */
    fun planTiming(planType: PlanType): String? = timing(ProposalRules.realisable(planType, 0L))

    private fun whyLine(f: BriefingFacts, routine: RoutineKind): String {
        return if (f.sample) {
            "This is the one sample briefing I send after a first scan of ${f.primaryDomain}. You can turn the weekly briefing on or off in Settings."
        } else if (f.cameOnWithSubscription && routine == RoutineKind.WEEKLY_BRIEFING) {
            "You're getting this because the weekly briefing came on with your subscription for ${f.primaryDomain}."
        } else {
            "You're getting this because " + when (routine) {
                RoutineKind.WEEKLY_BRIEFING -> "the weekly briefing"
                RoutineKind.CHANGES -> "change emails"
                RoutineKind.MONTHLY_SAVINGS_STATEMENT -> "the monthly savings statement"
                RoutineKind.RENEWAL_COUNTDOWN -> "the renewal countdown"
                RoutineKind.ADMIN_ALERT -> "same-day security alerts"
            } + " ${if (routine == RoutineKind.CHANGES || routine == RoutineKind.ADMIN_ALERT) "are" else "is"} on for ${f.primaryDomain}."
        }
    }

    /** A quiet week: the headline, the scan, the coverage note, what has not changed and what still waits. */
    private fun quietLines(f: BriefingFacts, lines: MutableList<Line>, links: Links): List<Line> {
        lines += Line("Nothing changed since ${(f.quietSince ?: f.scanOn).format(SavingsLabels.dayMonth)}.")
        val open = maxOf(f.openProposalCount, f.proposals.size)
        if (open > 0) {
            val worth = f.openProposalsMonthlyMinor?.let { " worth ${MoneyText.grouped(it)} ${f.currency} a month" } ?: ""
            lines += Line("$open ${if (open == 1) "proposal" else "proposals"}$worth ${if (open == 1) "is" else "are"} still waiting in the app.", links.home)
        }
        return lines
    }

    fun scanLine(scanOn: LocalDate) = "From the scan of ${scanOn.format(SavingsLabels.longDate)}."

    fun pausedSubject(domain: String) = "Weekly rescans are paused for $domain"

    /**
     * Sent once instead of a weekly briefing whose latest scan is too old to speak from: says how
     * old it is and what restarts the briefing. Fixed text, no figures.
     */
    fun pausedNotice(domain: String, scanOn: LocalDate, links: Links, agentName: String, recipient: String): OutgoingEmail {
        val lines = listOf(
            Line(pausedSubject(domain)),
            Line("The latest scan of $domain is from ${scanOn.format(SavingsLabels.longDate)}. Weekly rescans pause after 90 days without a visit to the app, " +
                "when they are switched off on the History page, or when Google stops accepting the connection. " +
                "Open the app to run a scan, and I'll pick the weekly briefing up from the next one."),
        )
        val why = "You're getting this because the weekly briefing is on for $domain."
        return assemble(lines, why, links, agentName, recipient, pausedSubject(domain))
    }

    /** Admin-log poll spec (2026-11-21) §4.3, verbatim: the alert's subject. */
    fun adminAlertSubject(f: com.licencereclaim.adminlog.AdminAlertFacts): String {
        val bits = f.bits
        val total = f.adminGrants + f.twoSvOffAdmins + f.emailMonitors + f.mailboxExports + f.apiClients + f.hijacked + f.passwordLeak + f.govAttack
        return "Same-day alert for ${f.primaryDomain}: " + if (bits.size == 1) bits.single() else "$total high-risk changes"
    }

    /**
     * Spec §4.3, verbatim, template only and counts only (ruling 875): the same-day security alert. [security] is the app's
     * Security screen, where the admin sees who and when.
     */
    fun adminAlert(f: com.licencereclaim.adminlog.AdminAlertFacts, links: Links, security: String, agentName: String, recipient: String): OutgoingEmail {
        val lines = listOf(
            Line("High-risk changes on ${f.primaryDomain}"),
            // Ruling 890: the events may have been stored by a scan; the check is when Radar looked, not who found them.
            Line("At Radar's daily check on ${f.checkedOn.format(SavingsLabels.longDate)}, Google's logs show: ${f.bits.joinToString(", ")}."),
            Line("If you did not expect this, check it now. Security in the app has the details.", security, "Open Security"),
            Line("The Admin console's alert center and the account's page have Google's details."),
        )
        val why = "You're getting this because same-day security alerts are on for ${f.primaryDomain}. Radar sends at most one a day."
        return assemble(lines, why, links, agentName, recipient, adminAlertSubject(f))
    }

    fun renewalSubject(domain: String) = "Your renewal countdown for $domain"

    /**
     * The renewal countdown when there is no scan fit to speak from: the date, how far off it is counted from a date
     * given, and the step. All of that needs no scan, so a reminder is never lost to an old one. Fixed text, no figures.
     * Why there is none is said as it is: the scan is too old to quote ([stale]), or fresh but without a savings figure.
     * [scanOn] null: a scan with no start time, so no date is claimed for it.
     */
    fun renewalNotice(domain: String, renewalDate: LocalDate, today: LocalDate, scanOn: LocalDate?, links: Links, agentName: String, recipient: String, stale: Boolean): OutgoingEmail {
        val left = java.time.temporal.ChronoUnit.DAYS.between(today, renewalDate)
        val written = today.format(SavingsLabels.longDate)
        val counted = when {
            left <= 0 -> "the date of this reminder"
            left == 1L -> "1 day after $written, the date of this reminder"
            else -> "$left days after $written, the date of this reminder"
        }
        val scanDate = scanOn?.format(SavingsLabels.longDate)
        val why = when {
            stale && scanDate != null -> "The latest scan of $domain is from $scanDate, too old to quote figures from"
            stale -> "The latest scan of $domain is too old to quote figures from"
            scanDate != null -> "The latest scan of $domain, from $scanDate, has no savings figure to quote"
            else -> "The latest scan of $domain has no savings figure to quote"
        }
        val lines = listOf(
            Line(renewalSubject(domain)),
            Line("Your annual plan renews on ${renewalDate.format(SavingsLabels.longDate)}, $counted."),
            Line(BriefingTemplate.renewalStep()),
            Line("$why, so this reminder has none. Open the app to run a scan."),
        )
        return assemble(lines, "You're getting this because the renewal countdown is on for $domain.", links, agentName, recipient, renewalSubject(domain))
    }

    private fun assemble(lines: List<Line>, why: String, links: Links, agentName: String, recipient: String, subject: String): OutgoingEmail {
        val promise = "I change nothing without your approval, and I log every change."
        val body = buildString {
            lines.forEach { (t, l, label) -> append(t).append("\n"); if (l != null) append("  $label: $l\n"); append("\n") }
            append("Open the app: ${links.home}\n\n\u2014 $agentName\n\n$why\n$promise\nSettings: ${links.settings}\nStop these emails: ${links.unsubscribe}\n")
        }
        val html = buildString {
            append("<!DOCTYPE html><html lang=\"en-GB\"><body style=\"font-family:Arial,Helvetica,sans-serif;font-size:15px;color:#1a1a1a;line-height:1.5\">")
            lines.forEachIndexed { i, (t, l, label) ->
                if (i == 0) append("<h2 style=\"font-size:18px\">${esc(t)}</h2>")
                else append("<p>${esc(t)}${if (l != null) " <a href=\"${esc(l)}\">${esc(label)}</a>" else ""}</p>")
            }
            append("<p><a href=\"${esc(links.home)}\">Open the app</a></p><p>\u2014 ${esc(agentName)}</p><hr style=\"border:0;border-top:1px solid #ddd\"/>")
            append("<p style=\"font-size:12px;color:#666\">${esc(why)}<br/>${esc(promise)}<br/><a href=\"${esc(links.settings)}\" style=\"color:#666\">Settings</a> · <a href=\"${esc(links.unsubscribe)}\" style=\"color:#666\">Stop these emails</a></p></body></html>")
        }
        return OutgoingEmail(
            to = recipient,
            subject = subject,
            text = body, html = html,
            headers = mapOf("List-Unsubscribe" to "<${links.unsubscribe}>", "List-Unsubscribe-Post" to "List-Unsubscribe=One-Click"),
        )
    }

    private fun subjectPrefix(f: BriefingFacts, routine: RoutineKind) = when {
        f.sample -> "A first look at ${f.primaryDomain}"
        routine == RoutineKind.CHANGES -> "What changed on ${f.primaryDomain}"
        routine == RoutineKind.MONTHLY_SAVINGS_STATEMENT -> "Your monthly savings statement for ${f.primaryDomain}"
        routine == RoutineKind.RENEWAL_COUNTDOWN -> renewalSubject(f.primaryDomain)
        else -> "Your weekly briefing for ${f.primaryDomain}"
    }

    fun subject(f: BriefingFacts, headline: String, routine: RoutineKind = RoutineKind.WEEKLY_BRIEFING): String {
        val prefix = subjectPrefix(f, routine)
        // Ruling 247: a change email about admin changes names the domain once, not "What changed on X: Admin changes on X".
        if (routine == RoutineKind.CHANGES && !f.sample && !f.quiet && headline == BriefingTemplate.adminLogHeadline(f.primaryDomain)) return "$prefix: admin changes"
        // Spec 2026-11-20 §4.2: likewise for Google's warnings alone.
        if (routine == RoutineKind.CHANGES && !f.sample && !f.quiet && headline == BriefingTemplate.flaggedHeadline(f.primaryDomain)) return "$prefix: Google's account warnings"
        // Drive sharing spec §6.3: likewise for the Drive log alone.
        if (routine == RoutineKind.CHANGES && !f.sample && !f.quiet && headline == BriefingTemplate.driveHeadline(f.primaryDomain)) return "$prefix: Drive sharing"
        // Alert center spec §5.2: likewise for Google's alerts alone.
        if (routine == RoutineKind.CHANGES && !f.sample && !f.quiet && headline == BriefingTemplate.alertsHeadline(f.primaryDomain)) return "$prefix: Google's alerts"
        // A headline that is the prefix itself (the changes-only template, a countdown with nothing else to say): say it once.
        return if (headline == prefix || f.quiet) headline else "$prefix: $headline"
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}

/** Proposals an email link may approve. Suspensions stay off (ruling 91); widen only with them. */
val ProposalKind.approvableByLink: Boolean get() = this == ProposalKind.RELEASE_LICENCE
