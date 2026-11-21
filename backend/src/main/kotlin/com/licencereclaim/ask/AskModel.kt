package com.licencereclaim.ask

import com.licencereclaim.money.Currency
import com.licencereclaim.savings.PlanType
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Spec 2026-11-20 §1: the four groups the chips are shown in, in this order. */
enum class AskGroup { LICENCES, PEOPLE, SECURITY, ADMIN_CHANGES }

/** Spec §1: the fixed questions of v1. A question is a value: the free-text step (§4.2) would choose among these. */
enum class AskQuestion(val group: AskGroup, val starred: Boolean = false, val paid: Boolean = false) {
    SAVINGS_WHEN(AskGroup.LICENCES, starred = true),
    SUSPENDED_LICENSED(AskGroup.LICENCES),
    NEVER_USED(AskGroup.LICENCES),
    CHEAPER_EDITION(AskGroup.LICENCES),
    GEMINI_NO_ACTIVITY(AskGroup.LICENCES, paid = true),
    ADDONS_ON_IDLE(AskGroup.LICENCES),
    PAID_UNASSIGNED(AskGroup.LICENCES),
    LEAVERS(AskGroup.PEOPLE, starred = true),
    JOINED_LEFT(AskGroup.PEOPLE),
    LAST_LOGIN_WRONG(AskGroup.PEOPLE),
    ADMINS_NO_2SV(AskGroup.SECURITY, starred = true),
    WHO_ADMINS(AskGroup.SECURITY),
    FORWARDING_OUTSIDE(AskGroup.SECURITY),
    DRIVE_SHARED_OUTSIDE(AskGroup.SECURITY),
    ADMIN_CHANGES(AskGroup.ADMIN_CHANGES, starred = true),
    MAIL_ACCESS(AskGroup.ADMIN_CHANGES);

    /** Spec §1's "Related", in its order. */
    val related: List<AskQuestion> get() = RELATED.getValue(this)

    companion object {
        /** The controller's parse: an id that is no question is a 404, never Spring's enum error (spec §3). */
        fun parse(id: String): AskQuestion? = entries.firstOrNull { it.name == id }

        /**
         * Drive sharing spec §7.2: the questions that do not exist for a tenant while their gate is off. Not offered as a chip or
         * a related question, and the controller answers 404 for them, as for an unknown id.
         */
        fun hidden(driveSharing: Boolean): Set<AskQuestion> = if (driveSharing) emptySet() else setOf(DRIVE_SHARED_OUTSIDE)

        private val RELATED: Map<AskQuestion, List<AskQuestion>> by lazy {
            mapOf(
                SAVINGS_WHEN to listOf(SUSPENDED_LICENSED, NEVER_USED, CHEAPER_EDITION, PAID_UNASSIGNED),
                SUSPENDED_LICENSED to listOf(LEAVERS, SAVINGS_WHEN),
                NEVER_USED to listOf(SAVINGS_WHEN),
                CHEAPER_EDITION to listOf(SAVINGS_WHEN),
                GEMINI_NO_ACTIVITY to listOf(ADDONS_ON_IDLE),
                ADDONS_ON_IDLE to listOf(SUSPENDED_LICENSED, GEMINI_NO_ACTIVITY),
                PAID_UNASSIGNED to listOf(SAVINGS_WHEN),
                LEAVERS to listOf(SUSPENDED_LICENSED, JOINED_LEFT),
                JOINED_LEFT to listOf(LEAVERS),
                LAST_LOGIN_WRONG to listOf(SAVINGS_WHEN),
                ADMINS_NO_2SV to listOf(WHO_ADMINS),
                WHO_ADMINS to listOf(ADMINS_NO_2SV, ADMIN_CHANGES),
                FORWARDING_OUTSIDE to listOf(MAIL_ACCESS, DRIVE_SHARED_OUTSIDE),
                DRIVE_SHARED_OUTSIDE to listOf(FORWARDING_OUTSIDE),
                ADMIN_CHANGES to listOf(WHO_ADMINS, MAIL_ACCESS),
                MAIL_ACCESS to listOf(FORWARDING_OUTSIDE, ADMIN_CHANGES),
            )
        }
    }
}

enum class AskState { ANSWERED, PARTIAL, UNKNOWN, NOT_YET, LOCKED }

enum class AskUnit { COUNT, MONEY_MONTHLY }

/** Spec §1.1: counts are MEASURED (or ADMIN_DECLARED, a count the admin entered); money carries the price's provenance. */
enum class AskProvenance { MEASURED, ADMIN_DECLARED, LIST_PRICE_ESTIMATE, UNPRICED }

enum class AskStepKind { PEOPLE, SECURITY, SETTINGS, HOME, CONSOLE, PROPOSAL, APPROVE_ALL, UPGRADE }

/**
 * One figure an answer states (Rule 3, Rule 9). [parts]: money only, the amount per provenance it adds up. [label] is the
 * provenance as the app words it ("counted", "your rate", …); [line] is the counting disclosure's "{value} · {label} · {source}".
 */
data class AskFigure(
    val value: Long,
    val unit: AskUnit,
    val currency: Currency?,
    val provenance: AskProvenance,
    val parts: Map<AskProvenance, Long>,
    val source: String,
    val label: String,
    val line: String,
)

/** One listed seat or event. [href]: where [label] links (a People anchor); [proposalId]: the open proposal it opens through `/p/{id}`. */
data class AskItem(
    val label: String,
    val detail: String = "",
    val seatId: UUID? = null,
    val href: String? = null,
    val proposalId: UUID? = null,
    val proposalLabel: String? = null,
)

data class AskStep(val kind: AskStepKind, val label: String, val href: String? = null, val proposalIds: List<UUID> = emptyList())

/** What a question comes to on one scan. Every word is [AskText]'s; [items] are at most [AskAnswers.MAX_ITEMS], [moreCount] the rest. */
data class AskAnswer(
    val question: AskQuestion,
    val state: AskState,
    val sentence: String,
    val notes: List<String>,
    val figures: List<AskFigure>,
    val items: List<AskItem>,
    val moreCount: Int,
    val listHref: String?,
    val listLabel: String?,
    val itemsHeading: String?,
    val next: List<AskStep>,
)

/** The scan an answer is about (the tenant's newest finished one), in the tenant's terms. Built by [AskService.scanOf]. */
data class AskScan(
    val jobId: UUID,
    val startedAt: Instant,
    /** The scan's start, as a date in the tenant's zone, as Home shows it. */
    val scanOn: LocalDate,
    val ageDays: Long,
    /** Older than [com.licencereclaim.agent.RoutineScheduler.STALE_AFTER]. */
    val stale: Boolean,
    val thresholdDays: Int,
    val zone: ZoneId,
    val today: LocalDate,
    val currency: Currency,
    val planType: PlanType,
    val renewalDate: LocalDate?,
    val domain: String,
    /** The persona's name: "Radar" in production (ruling 275). */
    val agent: String,
    val actionsEnabled: Boolean,
)
