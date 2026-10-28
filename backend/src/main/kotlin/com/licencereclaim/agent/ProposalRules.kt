package com.licencereclaim.agent

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.money.Currency
import com.licencereclaim.money.MoneyText
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SavingsLabels
import java.time.LocalDate
import java.util.UUID

/** What [ProposalRules] needs beyond the findings themselves. All of it is stored data. */
data class ProposalContext(
    val findings: List<Finding>,
    val planType: PlanType,
    val renewalDate: LocalDate?,
    /** Seats holding an admin role on this scan: never proposed on (spec §4.2). */
    val adminSeats: Set<UUID>,
    /** The seat of the admin whose credential we hold, if it is on the roster. */
    val connectedAdminSeat: UUID?,
    val ignoredSeats: Set<UUID>,
    val ignoredKinds: Set<FindingKind>,
    /** Keys of proposals already PROPOSED or APPROVED. */
    val openProposalKeys: Set<String>,
    /** Keys declined within [ProposalRules.DECLINE_COOLDOWN_DAYS]. */
    val recentlyDeclinedKeys: Set<String>,
    val suspendedSeats: Set<UUID>,
    /** Seats with any activity inside the window on this scan (an ACTIVE verdict). */
    val activeSeats: Set<UUID>,
    /** Seats judged DEGRADED on this scan: the scan could not see enough, so nothing is proposed on them. */
    val degradedSeats: Set<UUID>,
    val skuNames: Map<String, String>,
    /** No earlier finished scan exists: "new since last scan" has no meaning. */
    val firstScan: Boolean,
    val thisScanJobId: UUID,
    val today: LocalDate,
)

/** Pure (spec §4.2). Code decides what is proposed; the model never does. */
object ProposalRules {
    const val EXPIRES_AFTER_DAYS = 14L
    const val DECLINE_COOLDOWN_DAYS = 90L
    const val CONSOLE_2SV = "https://admin.google.com/ac/security/2sv"
    const val CONSOLE_ROLES = "https://admin.google.com/ac/roles"
    const val CONSOLE_USERS = "https://admin.google.com/ac/users"

    fun propose(c: ProposalContext): List<ProposalCandidate> {
        val out = mutableListOf<ProposalCandidate>()
        val open = c.findings.filter { it.open && it.adminState == AdminState.OPEN && it.kind !in c.ignoredKinds }
        fun eligibleSeat(f: Finding) =
            f.subjectId != null && f.confidence == Confidence.HIGH && f.subjectId !in c.adminSeats &&
                f.subjectId != c.connectedAdminSeat && f.subjectId !in c.ignoredSeats && f.subjectId !in c.activeSeats && f.subjectId !in c.degradedSeats
        fun fresh(cand: ProposalCandidate) = cand.key !in c.openProposalKeys && cand.key !in c.recentlyDeclinedKeys && out.none { it.key == cand.key }

        for (f in open.filter { it.kind == FindingKind.DORMANT_SEAT || it.kind == FindingKind.SUSPENDED_STILL_LICENSED }) {
            if (!eligibleSeat(f)) continue
            val seat = f.subjectId!!
            val currency = f.currency
            if (currency != null) for (line in releasableLines(f)) {
                val cand = ProposalCandidate(
                    ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat, line.skuId, listOf(f.id),
                    line.monthlyMinor, currency, line.provenance, realisable(c, line.monthlyMinor),
                    ProposalText.release(f, c.skuNames[line.skuId] ?: line.skuId, line.monthlyMinor, currency, c),
                )
                if (fresh(cand)) out += cand
            }
            if (f.kind == FindingKind.DORMANT_SEAT && seat !in c.suspendedSeats) {
                val cand = ProposalCandidate(ProposalKind.SUSPEND_USER, SubjectType.SEAT, seat, null, listOf(f.id), null, null, null, Realisable.NONE, ProposalText.suspend(f))
                if (fresh(cand)) out += cand
            }
        }

        val no2sv = open.filter { it.kind == FindingKind.NO_2SV && it.details["enforced"] == false }
        if (no2sv.isNotEmpty()) {
            val cand = ProposalCandidate(ProposalKind.REVIEW, SubjectType.DOMAIN, null, null, no2sv.map { it.id }, null, null, null, Realisable.NONE,
                ProposalText.twoSv(no2sv.size), CONSOLE_2SV, FindingKind.NO_2SV)
            if (fresh(cand)) out += cand
        }
        if (!c.firstScan) {
            for (f in open.filter { it.kind == FindingKind.ADMIN_ROLE && it.firstScanJobId == c.thisScanJobId }) {
                val cand = ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, f.subjectId, null, listOf(f.id), null, null, null, Realisable.NONE, ProposalText.newAdmin(), CONSOLE_ROLES, FindingKind.ADMIN_ROLE)
                if (fresh(cand)) out += cand
            }
        }
        for (f in open.filter { it.kind == FindingKind.MAIL_FORWARDED_OUTSIDE }) {
            val cand = ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, f.subjectId, null, listOf(f.id), null, null, null, Realisable.NONE,
                ProposalText.forwarding(f.details["destinationDomain"]?.toString() ?: "an outside domain"), CONSOLE_USERS, FindingKind.MAIL_FORWARDED_OUTSIDE)
            if (fresh(cand)) out += cand
        }
        for (f in open.filter { it.kind == FindingKind.USER_GONE }) {
            val cand = ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, f.subjectId, null, listOf(f.id), null, null, null, Realisable.NONE, ProposalText.userGone(), CONSOLE_USERS, FindingKind.USER_GONE)
            if (fresh(cand)) out += cand
        }
        return out
    }

    private class Line(val skuId: String, val monthlyMinor: Long, val provenance: PriceProvenance?)

    /** The seat's licence lines that carry a figure; a line without one is listed, never proposed. */
    private fun releasableLines(f: Finding): List<Line> =
        (f.details["lines"] as? List<*>).orEmpty().mapNotNull { raw ->
            val m = raw as? Map<*, *> ?: return@mapNotNull null
            val sku = m["skuId"] as? String ?: return@mapNotNull null
            val minor = (m["monthlyMinor"] as? Number)?.toLong() ?: return@mapNotNull null
            val prov = (m["provenance"] as? String)?.let { name -> PriceProvenance.entries.firstOrNull { it.name == name } }
            Line(sku, minor, prov)
        }

    private fun realisable(c: ProposalContext, minor: Long?): Realisable = realisable(c.planType, minor)

    /** When a release of a licence worth [minor] a month saves it, on [planType]. */
    fun realisable(planType: PlanType, minor: Long?): Realisable = when {
        minor == null -> Realisable.NONE
        planType == PlanType.FLEXIBLE -> Realisable.NOW
        planType == PlanType.ANNUAL_COMMITMENT -> Realisable.AT_RENEWAL
        else -> Realisable.UNKNOWN_PLAN
    }
}

/** The template sentences (spec §2.2: never the model's). Pronoun-free; names no person. */
object ProposalText {
    fun release(f: Finding, skuName: String, minor: Long, currency: Currency, c: ProposalContext): String =
        release(f.kind == FindingKind.SUSPENDED_STILL_LICENSED, f.details["daysInactive"]?.toString(), skuName, minor, currency, c.planType, c.renewalDate)

    /** The release sentence from its facts alone; [minor] null when the licence has no price. */
    fun release(suspended: Boolean, days: String?, skuName: String, minor: Long?, currency: Currency, planType: PlanType, renewalDate: LocalDate?): String {
        val why = when {
            suspended -> "This account is suspended and still holds a $skuName licence."
            days != null -> "No activity for ${plural(days)}. This seat holds a $skuName licence."
            else -> "No recorded activity. This seat holds a $skuName licence."
        }
        val effect = when {
            minor == null -> "No price is known for this licence, so no saving is shown. Enter what you pay in Settings to see one."
            planType == PlanType.FLEXIBLE -> "Releasing it saves ${MoneyText.grouped(minor)} $currency a month from the next billing cycle."
            planType == PlanType.ANNUAL_COMMITMENT -> {
                val when_ = renewalDate?.let { " on ${it.format(SavingsLabels.longDate)}" } ?: ""
                "Releasing it frees the seat for the next hire now and saves ${MoneyText.grouped(minor)} $currency a month at renewal$when_."
            }
            else -> "Releasing it saves ${MoneyText.grouped(minor)} $currency a month: from the next cycle if you're on the Flexible plan, at renewal on an annual plan."
        }
        return "$why $effect"
    }

    private fun plural(days: String) = if (days == "1") "1 day" else "$days days"

    fun suspend(f: Finding): String = suspend(f.details["daysInactive"]?.toString())

    fun suspend(days: String?): String {
        return (days?.let { "No activity for ${plural(it)}. " } ?: "No recorded activity. ") +
            "Suspending the account is the safe first step: nothing is deleted, sign-in is blocked, and the licence stays until you release it."
    }

    fun twoSv(count: Int) =
        "$count ${if (count == 1) "account has" else "accounts have"} no 2-step verification, and it is not enforced for the domain. Enforcement is set in the Admin console."

    fun newAdmin() = "This account was given an admin role since the last scan. Check that it is intended."

    fun forwarding(domain: String) = "Mail from this account is forwarded to $domain, outside your domain. Check whether that is intended."

    fun userGone() = "This account is no longer in the directory. Check that its Drive files were transferred and its mail is handled."
}
