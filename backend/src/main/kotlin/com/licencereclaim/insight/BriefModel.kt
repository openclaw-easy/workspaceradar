package com.licencereclaim.insight

import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.AiSeatRecord
import com.licencereclaim.pricing.PricedLicence
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SeatSavings
import java.time.LocalDate

/** Every kind of action the brief can surface, in the fixed tie-break order used when ranking. */
enum class BriefActionKind {
    SUSPENDED_STILL_LICENSED, DORMANT_ENABLED, UNUSED_AI_ADDONS, NEVER_USED_LICENCES,
    AT_RISK_BEFORE_RENEWAL, ADMINS_WITHOUT_2SV, DECLARE_PLAN, PRICE_MISSING, SCAN_INCOMPLETE
}

/** What a [BriefFigure]'s [BriefFigure.value] counts. */
enum class FigureUnit { COUNT, MONEY_MONTHLY }

/** Where a [BriefFigure]'s value came from (Rule 3 / Rule 9). */
enum class FigureProvenance { MEASURED, LIST_PRICE_ESTIMATE, ADMIN_DECLARED, PROJECTION }

/** One number in a brief action. [value] is the count, or minor units for money; [display] is
 *  exactly what the template writes and the model is told to copy. */
data class BriefFigure(val value: Long, val unit: FigureUnit, val currency: Currency?, val provenance: FigureProvenance, val display: String)

/** Where a brief action's "view" link opens, and the seat-list filter it applies, if any. */
data class BriefLink(val view: String, val seatsFilter: String? = null)

/** One ranked action in the brief, worded by later tasks but never invented by them.
 *  [unpricedSeats] is how many of a money action's counted seats hold a licence we could not
 *  price, so its money figure leaves them out (wholly or in part); the text must say so. */
data class BriefAction(
    val id: String,
    val kind: BriefActionKind,
    val figures: List<BriefFigure>,
    val link: BriefLink?,
    val unpricedSeats: Int = 0,
)

/**
 * Aggregate only: no field may ever hold an email, a Google id, an org unit or a seat id (spec
 * §3.1; enforced by `BriefPromptPrivacyTest`).
 */
data class BriefFacts(
    val currency: Currency,
    val planType: PlanType,
    val renewalDate: LocalDate?,
    val realisableAtRenewalOnly: Boolean,
    val actions: List<BriefAction>,
)

/** One action's rendered text, keyed to the [BriefAction.id] it was written for. */
data class BriefActionText(val id: String, val title: String, val body: String)

/** A brief's rendered text: a template result, or a model result pending [BriefValidator]. */
data class BriefText(val headline: String, val actions: List<BriefActionText>)

/** Who produced a [BriefText] (spec §3.2); drives the footer copy. */
enum class WrittenBy { AI, TEMPLATE }

/** Turns [BriefFacts] into words. Implemented by [TemplateBriefWriter], and by
 *  [BedrockBriefWriter], whose output must still pass [BriefValidator]. */
fun interface BriefWriter { fun write(facts: BriefFacts): BriefText }

/** Why [BriefValidator] rejected a model-written [BriefText]; any rejection falls back to the template. */
enum class RejectReason { UNKNOWN_ID, MISSING_ID, DUPLICATE_ID, TOO_LONG, UNKNOWN_NUMBER, EMAIL, PROMISES_NOW, WRONG_CURRENCY, NOT_MONTHLY, UNPRICED_NOT_SAID, BLANK_OR_BROKEN, CLAIMS_ALL_CLEAR, RENEWAL_SAVING_NOT_CONDITIONAL }

/** Everything [BriefFactsBuilder] needs to build and rank one tenant's brief. */
data class BriefInputs(
    val currency: Currency,
    val planType: PlanType,
    val renewalDate: LocalDate?,
    val scanPartial: Boolean,
    val seatSavings: List<SeatSavings>,
    val aiSeats: List<AiSeatRecord>,
    val neverUsed: List<List<PricedLicence>>,
    val atRiskBeforeRenewal: List<List<PricedLicence>>,
    val adminsWithout2sv: Int,
    val unpricedSeatCount: Int,
)
