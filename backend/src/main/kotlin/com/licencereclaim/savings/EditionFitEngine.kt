package com.licencereclaim.savings

import com.licencereclaim.history.BankedRealisation
import com.licencereclaim.pricing.PriceProvenance

/**
 * The three self-serve Business editions, cheapest first, with Google's pooled storage per user
 * (workspace.google.com pricing page, checked 2026-10-05: 30 GB, 2 TB, 5 TB).
 */
enum class BusinessEdition(val skuId: String, val poolMbPerUser: Long) {
    STARTER("1010020027", 30L * 1024),
    STANDARD("1010020028", 2L * 1024 * 1024),
    PLUS("1010020025", 5L * 1024 * 1024);

    companion object {
        fun ofSku(skuId: String): BusinessEdition? = entries.firstOrNull { it.skuId == skuId }
    }
}

enum class EditionFitState { RECOMMENDED, FITS_CURRENT, NOT_JUDGED, NOT_APPLICABLE }

/** What the cheaper edition lacks that the product cannot measure: said, never assumed away. */
enum class EditionCaveat { NO_MEET_RECORDING, MEETINGS_OVER_100, MEETINGS_OVER_150, NO_NOISE_CANCELLATION }

data class EditionFit(
    val state: EditionFitState,
    /** Why: STORAGE, VAULT_IN_USE, NOT_CHEAPER, STORAGE_UNKNOWN, VAULT_UNKNOWN, MIXED_EDITIONS, CHEAPEST, NO_BUSINESS_EDITION. */
    val reason: String?,
    val current: BusinessEdition?,
    val target: BusinessEdition?,
    val seats: Int,
    val usedMb: Long?,
    val targetPoolMb: Long?,
    val vaultUsed: Boolean?,
    /** (current price - target price) x seats a month; null when either is unpriced or nothing is recommended. */
    val monthlySavingMinor: Long?,
    val provenance: PriceProvenance?,
    val realisation: BankedRealisation,
    val caveats: List<EditionCaveat>,
)

/**
 * Pure. Is the whole domain on a bigger Business edition than it needs (docs/FEATURES.md, feature
 * 15)? Editions cannot be mixed self-serve, so the question is about the whole domain: the
 * cheapest cheaper edition whose pooled storage still leaves [HEADROOM] of room, and -- leaving
 * Plus -- no Vault use. What can't be measured (Meet recording, meeting size) is returned as
 * caveats, never assumed away; anything unknown is NOT_JUDGED, never a recommendation.
 */
class EditionFitEngine {

    fun assess(
        seatsByEdition: Map<BusinessEdition, Int>,
        usedMb: Long?,
        vaultUsed: Boolean?,
        prices: Map<BusinessEdition, Pair<Long?, PriceProvenance>>,
        planType: PlanType,
    ): EditionFit {
        val realisation = when (planType) {
            PlanType.FLEXIBLE -> BankedRealisation.NOW
            PlanType.ANNUAL_COMMITMENT -> BankedRealisation.AT_RENEWAL
            PlanType.UNKNOWN -> BankedRealisation.DEPENDS_ON_PLAN
        }
        val held = seatsByEdition.filterValues { it > 0 }
        fun result(state: EditionFitState, reason: String?, current: BusinessEdition? = null, seats: Int = 0) =
            EditionFit(state, reason, current, null, seats, usedMb, null, vaultUsed, null, null, realisation, emptyList())

        if (held.isEmpty()) return result(EditionFitState.NOT_APPLICABLE, "NO_BUSINESS_EDITION")
        if (held.size > 1) return result(EditionFitState.NOT_APPLICABLE, "MIXED_EDITIONS", seats = held.values.sum())
        val (current, seats) = held.entries.single().toPair()
        if (current == BusinessEdition.STARTER) return result(EditionFitState.NOT_APPLICABLE, "CHEAPEST", current, seats)
        if (usedMb == null) return result(EditionFitState.NOT_JUDGED, "STORAGE_UNKNOWN", current, seats)
        if (current == BusinessEdition.PLUS) {
            if (vaultUsed == null) return result(EditionFitState.NOT_JUDGED, "VAULT_UNKNOWN", current, seats)
            if (vaultUsed) return result(EditionFitState.FITS_CURRENT, "VAULT_IN_USE", current, seats)
        }

        val cheaper = BusinessEdition.entries.filter { it.ordinal < current.ordinal }
        val fitting = cheaper.filter { usedMb <= (it.poolMbPerUser * seats * HEADROOM).toLong() }
        val target = fitting.firstOrNull() ?: return result(EditionFitState.FITS_CURRENT, "STORAGE", current, seats)

        val (currentPrice, currentProv) = prices[current] ?: (null to PriceProvenance.UNPRICED)
        val (targetPrice, targetProv) = prices[target] ?: (null to PriceProvenance.UNPRICED)
        if (currentPrice != null && targetPrice != null && targetPrice >= currentPrice) {
            return result(EditionFitState.FITS_CURRENT, "NOT_CHEAPER", current, seats)
        }
        val saving = if (currentPrice != null && targetPrice != null) (currentPrice - targetPrice) * seats else null
        val provenance = saving?.let {
            if (currentProv == PriceProvenance.ADMIN_DECLARED && targetProv == PriceProvenance.ADMIN_DECLARED) {
                PriceProvenance.ADMIN_DECLARED
            } else {
                PriceProvenance.LIST_PRICE_ESTIMATE
            }
        }
        return EditionFit(
            state = EditionFitState.RECOMMENDED,
            reason = null,
            current = current,
            target = target,
            seats = seats,
            usedMb = usedMb,
            targetPoolMb = target.poolMbPerUser * seats,
            vaultUsed = vaultUsed,
            monthlySavingMinor = saving,
            provenance = provenance,
            realisation = realisation,
            caveats = caveatsFor(target),
        )
    }

    private fun caveatsFor(target: BusinessEdition): List<EditionCaveat> = when (target) {
        BusinessEdition.STARTER -> listOf(EditionCaveat.NO_MEET_RECORDING, EditionCaveat.MEETINGS_OVER_100, EditionCaveat.NO_NOISE_CANCELLATION)
        BusinessEdition.STANDARD -> listOf(EditionCaveat.MEETINGS_OVER_150)
        BusinessEdition.PLUS -> emptyList()
    }

    companion object {
        /** The cheaper pool must hold today's storage with 20 % to spare. */
        const val HEADROOM = 0.8
    }
}
