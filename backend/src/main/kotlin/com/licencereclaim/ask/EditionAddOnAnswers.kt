package com.licencereclaim.ask

import com.licencereclaim.agent.AddOnWatchFacts
import com.licencereclaim.agent.AddOnWatchLine
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.ai.AiSeatVerdict
import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.persistence.AddOnScanRecord
import com.licencereclaim.persistence.AiScanRecord
import com.licencereclaim.persistence.AiSeatRecord
import com.licencereclaim.savings.BusinessEdition
import com.licencereclaim.savings.EditionFit
import com.licencereclaim.savings.EditionFitState
import java.time.ZoneOffset
import java.util.UUID

/** [scan]: the scan's `ai_scan` row; [seats]: its `ai_seat` rows, read only when the assignments were fetched. */
data class GeminiInputs(val scan: AiScanRecord?, val seats: List<AiSeatRecord>)

/** [scan]: the scan's `addon_scan` row; [watch]: Home's add-on rule ([com.licencereclaim.agent.AddOnWatch]). */
data class AddOnInputs(
    val scan: AddOnScanRecord?,
    val watch: AddOnWatchFacts,
    val emails: Map<UUID, String>,
    val proposals: OpenProposals,
    /** Ruling 349: the agent's hook reconciled the scan's findings, which the watch lines are. */
    val reconciled: Boolean = true,
)

/** Spec 2026-11-20 §1.2: the edition card's verdict, the AI seat view, and the add-ons on idle accounts. Pure. */
object EditionAddOnAnswers {
    /** `EditionFitEngine`'s reasons (checked 2026-11-20); any other is unknown, and `AskService` logs it. */
    val EDITION_REASONS = setOf(
        "STORAGE", "VAULT_IN_USE", "NOT_CHEAPER", "STORAGE_UNKNOWN", "VAULT_UNKNOWN", "MIXED_EDITIONS", "CHEAPEST", "NO_BUSINESS_EDITION", "ALL_COUNTED",
    )

    const val EDITION_CARD = "/home#edition-fit"
    const val AI_SEATS = "/people/ai"
    const val LICENCES_SETTINGS = "/settings#licences"
    /** Where Home's add-on watch line links (`findingHref("ADDON_ON_IDLE_SEAT")`). */
    const val PEOPLE = "/people"

    fun cheaperEdition(s: AskScan, fit: EditionFit?): AskAnswer {
        val q = AskQuestion.CHEAPER_EDITION
        // A scan from before the check has no edition facts: nothing to judge.
        fit ?: return AskAnswers.unjudgeable(q, s)
        fun said(sentence: String, notes: List<String> = emptyList()) = AskAnswers.answer(q, AskState.ANSWERED, sentence, notes)
        fun unknown(sentence: String) = AskAnswers.answer(q, AskState.UNKNOWN, sentence)
        val current = fit.current?.let(AskText::edition)
        return when (fit.state) {
            EditionFitState.RECOMMENDED -> recommended(s, fit)
            EditionFitState.FITS_CURRENT -> when (fit.reason) {
                "STORAGE" -> if (fit.usedMb != null && current != null) {
                    // Ruling 315: the fit is judged over the kept seats (ruling 278); fewer than the domain's are named.
                    val counted = fit.seats - fit.keptSeats
                    said(
                        AskText.editionStorage(StorageText.format(fit.usedMb), fit.keptSeats, current),
                        if (counted > 0) listOf(AskText.editionJudgedOver(fit.keptSeats, counted)) else emptyList(),
                    )
                } else {
                    AskAnswers.unjudgeable(q, s)
                }
                "VAULT_IN_USE" -> said(AskText.VAULT_IN_USE)
                "NOT_CHEAPER" -> said(AskText.notCheaper(s.agent))
                else -> AskAnswers.unjudgeable(q, s)
            }
            EditionFitState.NOT_JUDGED -> when (fit.reason) {
                "STORAGE_UNKNOWN" -> unknown(AskText.storageUnknown(s.agent))
                "VAULT_UNKNOWN" -> unknown(AskText.vaultUnknown(s.agent))
                else -> AskAnswers.unjudgeable(q, s)
            }
            EditionFitState.NOT_APPLICABLE -> when (fit.reason) {
                "NO_BUSINESS_EDITION" -> said(AskText.noBusinessEdition(s.agent))
                "MIXED_EDITIONS" -> said(AskText.MIXED_EDITIONS)
                "CHEAPEST" -> said(AskText.CHEAPEST)
                "ALL_COUNTED" -> said(AskText.ALL_COUNTED)
                else -> AskAnswers.unjudgeable(q, s)
            }
        }
    }

    private fun recommended(s: AskScan, fit: EditionFit): AskAnswer {
        val q = AskQuestion.CHEAPER_EDITION
        val current = fit.current ?: return AskAnswers.unjudgeable(q, s)
        val targetEdition = fit.target ?: return AskAnswers.unjudgeable(q, s)
        val target = AskText.edition(targetEdition)
        // Ruling 279: the card is on Home only when it recommends.
        val card = AskStep(AskStepKind.HOME, AskText.SEE_EDITION_CARD, EDITION_CARD)
        val items = fit.caveats.map { AskItem(AskText.caveat(it)) }
        val saving = fit.monthlySavingMinor
        val provenance = AskAnswers.provenanceOf(fit.provenance)
        if (saving == null || provenance == null) {
            return AskAnswers.answer(q, AskState.ANSWERED, AskText.editionNoPrice(target, s.agent), items = items, next = listOf(card), itemsHeading = AskText.CHECK_BEFORE_SWITCH)
        }
        // EditionFitService prices both editions in the tenant's currency only, so the saving is in it.
        val parts = mapOf(provenance to saving)
        // Ruling 316: a renewal date already passed is no date, as SAVINGS_WHEN's note words it (ruling 307).
        val renewal = s.renewalDate?.takeIf { !it.isBefore(s.today) }
        val notes = buildList {
            if (fit.usedMb != null && fit.targetPoolMb != null) {
                add(AskText.editionStorageFacts(StorageText.format(fit.usedMb), target, StorageText.format(fit.targetPoolMb), fit.seats))
            }
            if (current == BusinessEdition.PLUS && fit.vaultUsed == false) add(AskText.NO_VAULT_USE)
            add(AskText.editionWhen(fit.realisation, target, renewal))
            if (fit.keptSeats < fit.seats) add(AskText.editionKept(fit.keptSeats, fit.seats - fit.keptSeats))
        }
        return AskAnswers.answer(
            q, AskState.ANSWERED, AskText.editionSaves(AskText.edition(current), target, AskText.money(saving, s.currency), AskText.prov(parts.keys)), notes,
            listOfNotNull(AskAnswers.money(parts, s.currency, AskText.source("the edition card", s.scanOn))), items, next = listOf(card),
            itemsHeading = AskText.CHECK_BEFORE_SWITCH,
        )
    }

    /** The AI seat view is paid (`@PaidFeature`): a free tenant gets this, and nothing of its domain (spec §3). */
    fun geminiLocked(): AskAnswer = AskAnswers.answer(
        AskQuestion.GEMINI_NO_ACTIVITY, AskState.LOCKED, AskText.GEMINI_LOCKED, next = listOf(AskStep(AskStepKind.UPGRADE, AskText.UPGRADE)),
    )

    fun gemini(s: AskScan, i: GeminiInputs): AskAnswer {
        val q = AskQuestion.GEMINI_NO_ACTIVITY
        val seeAi = AskStep(AskStepKind.PEOPLE, AskText.SEE_AI_SEATS, AI_SEATS)
        val scan = i.scan
        if (scan == null || !scan.assignmentsFetched) return AskAnswers.answer(q, AskState.UNKNOWN, AskText.geminiUnread(s.agent), next = listOf(seeAi))
        val holders = i.seats.size
        // Ruling 297: no holder is a fact of the listing, whatever the log.
        if (holders == 0) return AskAnswers.answer(q, AskState.ANSWERED, AskText.noGemini(s.agent), next = listOf(seeAi))
        val windowStart = scan.windowStart
        if (scan.activityFetched == false || windowStart == null) {
            return AskAnswers.answer(q, AskState.UNKNOWN, AskText.geminiActivityUnread(s.agent), next = listOf(seeAi))
        }
        // Ruling 318: the window is in UTC days (AiSeatEngine.window) and the AI seats screen shows its start so; the answer names
        // the same day, an exception to "dates in the tenant's zone", or a tenant west of UTC reads a day that was never read.
        val since = AskText.date(windowStart.atZone(ZoneOffset.UTC).toLocalDate())
        val idle = i.seats.filter { it.verdict == AiSeatVerdict.NO_ACTIVITY_IN_APPS }
        val notJudged = i.seats.filter { it.verdict == AiSeatVerdict.NOT_JUDGED }
        val sentence = when {
            idle.isNotEmpty() -> AskText.geminiIdle(idle.size, holders, since)
            notJudged.isEmpty() -> AskText.geminiAllActive(holders, since)
            notJudged.size == holders -> AskText.geminiNoneJudged(holders, s.agent)
            else -> AskText.geminiJudgedActive(holders - notJudged.size, s.agent)
        }
        fun priced(r: AiSeatRecord) = r.monthlyAmountMinor != null && r.currency == s.currency
        val notes = mutableListOf<String>()
        // Ruling 320: as the AI seats screen sums them, the priced idle licences only (in the tenant's currency, ruling 317), and the
        // sentence names which licences the sum covers; the unpriced are counted, never summed as zero.
        val pricedIdle = idle.filter(::priced)
        val parts = AskAnswers.parts(pricedIdle.map { AskAnswers.Priced(it.monthlyAmountMinor, it.currency, it.provenance) }, s.currency)
        val unpriced = idle.filter { it.monthlyAmountMinor == null }
        val unpricedNames = unpriced.map { it.skuName }.distinct().sorted()
        if (parts.isNotEmpty()) {
            val money = AskText.money(parts.values.sum(), s.currency)
            notes += if (pricedIdle.size == idle.size) AskText.theirLicencesCost(idle.size, money, AskText.prov(parts.keys))
            else AskText.pricedPartCost(pricedIdle.size, money, AskText.prov(parts.keys))
            if (unpriced.isNotEmpty()) notes += AskText.geminiUnpricedPart(unpriced.size, unpricedNames)
        } else if (unpriced.isNotEmpty()) {
            notes += AskText.geminiUnpriced(unpricedNames)
        }
        // Ruling 317: priced, but in another currency than the tenant's: never converted, and said.
        val foreign = idle.filter { it.monthlyAmountMinor != null && it.currency != s.currency }
        if (foreign.isNotEmpty()) {
            notes += AskText.otherCurrency(foreign.size, foreign.map { it.currency }.distinct().sortedBy { it.name }, s.currency, s.agent)
        }
        notes += AskText.NOTEBOOKLM
        if (notJudged.isNotEmpty()) {
            notes += AskText.geminiNotJudged(notJudged.size, notJudged.mapNotNull { it.notJudgedReason }.distinct().map { AskText.notJudgedReason(it, s.agent) })
        }
        val items = idle.sortedBy { it.primaryEmail }.map { r ->
            AskItem(
                label = r.primaryEmail,
                // Each licence's price in the currency it is in (ruling 317).
                detail = listOf(r.skuName, r.monthlyAmountMinor?.let { AskText.perMonth(it, r.currency) } ?: AskText.NO_PRICE_SET).joinToString(" · "),
                seatId = r.seatId,
            )
        }
        return AskAnswers.answer(
            q, if (notJudged.isNotEmpty()) AskState.PARTIAL else AskState.ANSWERED, sentence, notes,
            listOfNotNull(
                AskAnswers.count(idle.size, "person", "people", AskText.source("People, AI seats", s.scanOn)),
                AskAnswers.money(parts, s.currency, AskText.source("People, AI seats", s.scanOn)),
            ),
            items, AI_SEATS, AskText.SEE_AI_SEATS, listOf(seeAi),
        )
    }

    fun addOnsOnIdle(s: AskScan, i: AddOnInputs): AskAnswer {
        val q = AskQuestion.ADDONS_ON_IDLE
        val scan = i.scan ?: return AskAnswers.answer(q, AskState.UNKNOWN, AskText.ADDONS_NOT_READ)
        if (!scan.fetched) return AskAnswers.answer(q, AskState.UNKNOWN, AskText.addOnsUnread(s.agent))
        // Ruling 314: refused or failed products are named, as People names them; a 400 or 404 is silent but bars a bare "none".
        val unread = scan.unreadProducts.map(AddOnProducts::name).distinct().sorted()
        val lines = i.watch.lines
        val count = lines.size
        // Ruling 349: the watch lines are the hook's findings; none is said only once it has reconciled this scan.
        if (count == 0 && !i.reconciled) return AskAnswers.answer(q, AskState.UNKNOWN, AskText.notReconciled(s.agent))
        val sentence = when {
            count > 0 -> AskText.addOnsSit(count)
            unread.isEmpty() && scan.notReadableProducts.isEmpty() -> AskText.NO_ADDONS_ON_IDLE
            else -> AskText.noAddOnsAmongRead(s.agent)
        }
        // Home's watch line's own figure (ruling 189): every line priced, in the tenant's currency, or none.
        val sum = i.watch.monthlyMinor
        val parts = if (sum == null) emptyMap() else AskAnswers.parts(lines.map { AskAnswers.Priced(it.monthlyMinor, s.currency, it.provenance) }, s.currency)
        val notes = mutableListOf<String>()
        if (count > 0) notes += if (sum != null) AskText.theyCost(count, AskText.money(sum, s.currency), AskText.prov(parts.keys)) else AskText.SET_PRICE_FOR_EACH
        if (unread.isNotEmpty()) notes += AskText.addOnsCouldNotRead(unread)
        notes += AskText.ADDONS_INVENTORY
        val items = lines.sortedWith(compareByDescending<AddOnWatchLine> { it.monthlyMinor ?: -1L }.thenBy { it.finding.subjectId?.let(i.emails::get).orEmpty() })
            .mapNotNull { l ->
                val f = l.finding
                val seat = f.subjectId ?: return@mapNotNull null
                val email = i.emails[seat] ?: return@mapNotNull null
                val sku = f.skuId.orEmpty()
                val holder = when (f.details["holder"]) {
                    "SUSPENDED" -> AskText.SUSPENDED
                    "ARCHIVED" -> AskText.ARCHIVED
                    else -> (f.details["daysInactive"] as? Number)?.toInt()?.let(AskText::noActivityFor) ?: AskText.NO_RECORDED_ACTIVITY
                }
                val release = i.proposals.addOnRelease(seat, sku)
                val review = if (release == null) i.proposals.review(seat, FindingKind.ADDON_ON_IDLE_SEAT, sku) else null
                AskItem(
                    label = email,
                    detail = listOfNotNull(
                        f.details["skuName"] as? String ?: sku,
                        holder,
                        // AddOnWatch prices in the tenant's currency only.
                        l.monthlyMinor?.let { AskText.perMonth(it, s.currency) } ?: AskText.NO_PRICE_SET,
                        if (f.lastScanJobId != s.jobId) AskText.lastSeenOn(f.lastSeenAt.atZone(s.zone).toLocalDate()) else null,
                    ).joinToString(" · "),
                    seatId = seat,
                    proposalId = (release ?: review)?.id,
                    proposalLabel = when {
                        release != null -> AskText.REVIEW_RELEASE
                        review != null -> AskText.REVIEW
                        else -> null
                    },
                )
            }
        // Ruling 308: only add-on releases in the tenant's currency go behind the button, as Home sums them.
        val releases = i.proposals.addOnReleases().filter { it.currency == s.currency }
        val next = listOf(
            AskAnswers.approveStep(releases, s, addOn = true),
            if (lines.any { it.monthlyMinor == null }) AskStep(AskStepKind.SETTINGS, AskText.SET_PRICES, LICENCES_SETTINGS) else null,
        )
        return AskAnswers.answer(
            q, if (unread.isNotEmpty()) AskState.PARTIAL else AskState.ANSWERED, sentence, notes,
            listOfNotNull(
                AskAnswers.count(count, "add-on licence", "add-on licences", AskText.source("Home, add-ons on idle accounts", s.scanOn)),
                AskAnswers.money(parts, s.currency, AskText.source("Home, add-ons on idle accounts", s.scanOn)),
            ),
            // Ruling 352: Home's add-on line opens People, where each seat's add-on chips are listed; the "and k more" goes there.
            items, if (count > 0) PEOPLE else null, if (count > 0) AskText.SEE_PEOPLE else null, next,
        )
    }
}
