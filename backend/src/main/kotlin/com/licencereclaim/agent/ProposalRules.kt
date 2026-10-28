package com.licencereclaim.agent

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.money.Currency
import com.licencereclaim.money.MoneyText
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
                f.subjectId != c.connectedAdminSeat && f.subjectId !in c.ignoredSeats && f.subjectId !in c.activeSeats
        fun fresh(cand: ProposalCandidate) = cand.key !in c.openProposalKeys && cand.key !in c.recentlyDeclinedKeys

        for (f in open.filter { it.kind == FindingKind.DORMANT_SEAT || it.kind == FindingKind.SUSPENDED_STILL_LICENSED }) {
            if (!eligibleSeat(f)) continue
            val seat = f.subjectId!!
            @Suppress("UNCHECKED_CAST")
            val skus = (f.details["skuIds"] as? List<String>).orEmpty()
            val single = skus.size == 1
            for (sku in skus) {
                if (f.monthlyMinor == null && single) break  // unpriced: listed, never released (spec §4.2)
                val minor = if (single) f.monthlyMinor else null
                val cand = ProposalCandidate(
                    ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat, sku, listOf(f.id),
                    minor, minor?.let { f.currency }, minor?.let { f.provenance }, realisable(c, minor),
                    ProposalText.release(f, sku, c.skuNames[sku] ?: sku, minor, f.currency, c),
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
                ProposalText.twoSv(no2sv.size), CONSOLE_2SV)
            if (fresh(cand)) out += cand
        }
        if (!c.firstScan) {
            for (f in open.filter { it.kind == FindingKind.ADMIN_ROLE && it.firstScanJobId == c.thisScanJobId }) {
                val cand = ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, f.subjectId, null, listOf(f.id), null, null, null, Realisable.NONE, ProposalText.newAdmin(), CONSOLE_ROLES)
                if (fresh(cand)) out += cand
            }
        }
        for (f in open.filter { it.kind == FindingKind.MAIL_FORWARDED_OUTSIDE }) {
            val cand = ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, f.subjectId, null, listOf(f.id), null, null, null, Realisable.NONE,
                ProposalText.forwarding(f.details["destinationDomain"]?.toString() ?: "an outside domain"), CONSOLE_USERS)
            if (fresh(cand)) out += cand
        }
        for (f in open.filter { it.kind == FindingKind.USER_GONE }) {
            val cand = ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, f.subjectId, null, listOf(f.id), null, null, null, Realisable.NONE, ProposalText.userGone(), CONSOLE_USERS)
            if (fresh(cand)) out += cand
        }
        return out
    }

    private fun realisable(c: ProposalContext, minor: Long?): Realisable = when {
        minor == null -> Realisable.NONE
        c.planType == PlanType.FLEXIBLE -> Realisable.NOW
        c.planType == PlanType.ANNUAL_COMMITMENT -> Realisable.AT_RENEWAL
        else -> Realisable.UNKNOWN_PLAN
    }
}

/** The template sentences (spec §2.2: never the model's). Pronoun-free; names no person. */
object ProposalText {
    fun release(f: Finding, skuId: String, skuName: String, minor: Long?, currency: Currency?, c: ProposalContext): String {
        val days = f.details["daysInactive"]?.toString()
        val why = when {
            f.kind == FindingKind.SUSPENDED_STILL_LICENSED -> "This account is suspended and still holds a $skuName licence."
            days != null -> "No activity for $days days. This seat holds a $skuName licence."
            else -> "No recorded activity. This seat holds a $skuName licence."
        }
        val effect = when {
            minor == null || currency == null -> "We could not price this licence; enter its price in Settings to see the saving."
            c.planType == PlanType.FLEXIBLE -> "Releasing it saves ${MoneyText.grouped(minor)} $currency a month from the next billing cycle."
            c.planType == PlanType.ANNUAL_COMMITMENT -> {
                val when_ = c.renewalDate?.let { " on ${it.format(SavingsLabels.longDate)}" } ?: ""
                "Releasing it frees the seat for the next hire now and saves ${MoneyText.grouped(minor)} $currency a month at renewal$when_."
            }
            else -> "Releasing it saves ${MoneyText.grouped(minor)} $currency a month: from the next cycle if you're on the Flexible plan, at renewal on an annual plan."
        }
        return "$why $effect"
    }

    fun suspend(f: Finding): String {
        val days = f.details["daysInactive"]?.toString()
        return (days?.let { "No activity for $it days. " } ?: "No recorded activity. ") +
            "Suspending the account is the safe first step: nothing is deleted, sign-in is blocked, and the licence stays until you release it."
    }

    fun twoSv(count: Int) =
        "$count ${if (count == 1) "account has" else "accounts have"} no 2-step verification, and it is not enforced for the domain. Enforcement is set in the Admin console."

    fun newAdmin() = "This account was given an admin role since the last scan. Check that it is intended."

    fun forwarding(domain: String) = "Mail from this account is forwarded to $domain, outside your domain. Check whether that is intended."

    fun userGone() = "This account is no longer in the directory. Check that its Drive files were transferred and its mail is handled."
}
