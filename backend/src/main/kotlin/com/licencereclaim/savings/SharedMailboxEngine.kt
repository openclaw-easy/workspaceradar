package com.licencereclaim.savings

import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.history.BankedRealisation
import com.licencereclaim.pricing.PriceProvenance
import java.util.UUID

/**
 * One seat as the shared-mailbox check sees it, from a scan's stored verdict and activity: which
 * count signals were read on any sampled date ([signalsFetched]) and which showed activity on at
 * least one ([signalsActive]), plus what its licences cost a month.
 */
data class MailboxSeat(
    val seatId: UUID,
    val primaryEmail: String,
    val state: DormancyState,
    val suspended: Boolean,
    val signalsFetched: Set<String>,
    val signalsActive: Set<String>,
    val monthlyMinor: Long?,
    val provenance: PriceProvenance,
)

data class SharedMailboxes(
    val candidates: List<MailboxSeat>,
    val monthlyMinor: Long?,
    val unpricedCount: Int,
    val byProvenance: Map<PriceProvenance, Long>,
    val realisation: BankedRealisation,
)

/**
 * Pure. Paid seats that look like a shared role mailbox (docs/FEATURES.md, feature 16): an address
 * named for a role (info@, office@, buchhaltung@ ...) that receives mail but, on every sampled
 * date, created no Drive file and sent no Chat message -- the shape of an inbox several people
 * read, not of a person's account. Such an inbox can be a free Google Group with a Collaborative Inbox,
 * or an alias on someone's account.
 *
 * Only ACTIVE seats: a dormant one is already in the idle-seat figure, so nothing is counted
 * twice. A suggestion, never a verdict: who reads the inbox is in Gmail's delegation settings,
 * which only a restricted scope can see (CLAUDE.md Rule 1), so the admin confirms.
 */
class SharedMailboxEngine {

    fun find(seats: List<MailboxSeat>, planType: PlanType): SharedMailboxes {
        val candidates = seats.filter { s ->
            s.state == DormancyState.ACTIVE && !s.suspended &&
                isRoleAddress(s.primaryEmail) &&
                RECEIVED in s.signalsActive &&
                DRIVE_CREATED in s.signalsFetched && DRIVE_CREATED !in s.signalsActive &&
                CHAT_SENT in s.signalsFetched && CHAT_SENT !in s.signalsActive
        }.sortedWith(compareByDescending<MailboxSeat> { it.monthlyMinor ?: -1 }.thenBy { it.primaryEmail.lowercase() })
        val priced = candidates.filter { it.monthlyMinor != null }
        return SharedMailboxes(
            candidates = candidates,
            monthlyMinor = priced.takeIf { it.isNotEmpty() }?.sumOf { it.monthlyMinor!! },
            unpricedCount = candidates.size - priced.size,
            byProvenance = priced.groupBy { it.provenance }.mapValues { (_, ss) -> ss.sumOf { it.monthlyMinor!! } },
            realisation = when (planType) {
                PlanType.FLEXIBLE -> BankedRealisation.NOW
                PlanType.ANNUAL_COMMITMENT -> BankedRealisation.AT_RENEWAL
                PlanType.UNKNOWN -> BankedRealisation.DEPENDS_ON_PLAN
            },
        )
    }

    companion object {
        const val RECEIVED = "gmail:num_emails_received"
        const val DRIVE_CREATED = "drive:num_items_created"
        const val CHAT_SENT = "chat:num_28day_messages_and_reactions_sent"

        /**
         * Role names in English and German. "admin" is deliberately absent: it is as often a real
         * person's account (the one who set the domain up) as a shared inbox.
         */
        val ROLE_WORDS = setOf(
            "info", "infos", "office", "contact", "kontakt", "hello", "hallo", "hi", "mail", "post",
            "sales", "vertrieb", "verkauf", "support", "help", "helpdesk", "hilfe", "service", "kundenservice",
            "billing", "invoice", "invoices", "rechnung", "rechnungen", "buchhaltung", "accounting", "accounts",
            "finance", "finanzen", "jobs", "career", "careers", "karriere", "bewerbung", "hr", "team",
            "marketing", "press", "presse", "media", "orders", "order", "bestellung", "shop", "booking",
            "reservations", "events", "news", "newsletter", "webmaster", "postmaster", "noreply", "no-reply",
            "privacy", "datenschutz", "legal", "recht", "security", "it", "einkauf", "purchasing", "procurement",
        )

        /** The whole local part is a role word, optionally followed by a separator or digits ("sales-de", "info2"). */
        fun isRoleAddress(email: String): Boolean {
            val local = email.substringBefore('@').lowercase()
            if (local in ROLE_WORDS) return true
            val m = Regex("^([a-z-]+?)(?:[._-][a-z]{2}|\\d+)$").find(local) ?: return false
            return m.groupValues[1] in ROLE_WORDS
        }
    }
}
