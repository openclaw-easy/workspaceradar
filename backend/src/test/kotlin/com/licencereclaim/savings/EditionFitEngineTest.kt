package com.licencereclaim.savings

import com.licencereclaim.history.BankedRealisation
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.BusinessEdition.PLUS
import com.licencereclaim.savings.BusinessEdition.STANDARD
import com.licencereclaim.savings.BusinessEdition.STARTER
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class EditionFitEngineTest {

    private val engine = EditionFitEngine()
    private val list = PriceProvenance.LIST_PRICE_ESTIMATE
    private val prices = mapOf(STARTER to (680L to list), STANDARD to (1360L to list), PLUS to (2110L to list))
    private val gb = 1024L

    private fun fit(
        seats: Map<BusinessEdition, Int>,
        usedMb: Long?,
        vaultUsed: Boolean? = false,
        plan: PlanType = PlanType.FLEXIBLE,
        p: Map<BusinessEdition, Pair<Long?, PriceProvenance>> = prices,
        listPrices: Map<BusinessEdition, Long> = mapOf(STARTER to 680L, STANDARD to 1360L, PLUS to 2110L),
        alreadyCounted: Int = 0,
    ) = engine.assess(seats, usedMb, vaultUsed, p, listPrices, plan, alreadyCounted)

    @Test
    fun `a Standard domain using little storage fits Starter, and the saving is the price gap times its seats`() {
        // 40 seats on Starter pool 40 x 30 GB = 1200 GB; using 160 GB leaves plenty of headroom.
        val f = fit(mapOf(STANDARD to 40), usedMb = 160 * gb)

        assertThat(f.state).isEqualTo(EditionFitState.RECOMMENDED)
        assertThat(f.current).isEqualTo(STANDARD)
        assertThat(f.target).isEqualTo(STARTER)
        assertThat(f.seats).isEqualTo(40)
        assertThat(f.monthlySavingMinor).isEqualTo(40 * (1360L - 680))
        assertThat(f.targetPoolMb).isEqualTo(40 * 30 * gb)
        assertThat(f.realisation).isEqualTo(BankedRealisation.NOW)
        // What Starter lacks and we can't measure is said, not hidden.
        assertThat(f.caveats).contains(EditionCaveat.NO_MEET_RECORDING, EditionCaveat.MEETINGS_OVER_100)
    }

    @Test
    fun `storage above 80 percent of the cheaper pool keeps the current edition`() {
        // Starter pool for 10 seats = 300 GB; 250 GB is over 80 % of it.
        val f = fit(mapOf(STANDARD to 10), usedMb = 250 * gb)

        assertThat(f.state).isEqualTo(EditionFitState.FITS_CURRENT)
        assertThat(f.reason).isEqualTo("STORAGE")
        assertThat(f.monthlySavingMinor).isNull()
    }

    @Test
    fun `Plus picks the cheapest edition that fits, Starter before Standard`() {
        val f = fit(mapOf(PLUS to 20), usedMb = 50 * gb)

        assertThat(f.target).isEqualTo(STARTER)
        assertThat(f.monthlySavingMinor).isEqualTo(20 * (2110L - 680))
    }

    @Test
    fun `Plus whose storage only fits Standard is pointed at Standard`() {
        // 20 seats: Starter pool 600 GB (too small for 2 TB used), Standard pool 40 TB.
        val f = fit(mapOf(PLUS to 20), usedMb = 2048 * gb)

        assertThat(f.target).isEqualTo(STANDARD)
        assertThat(f.caveats).contains(EditionCaveat.MEETINGS_OVER_150).doesNotContain(EditionCaveat.NO_MEET_RECORDING)
    }

    @Test
    fun `Vault in use keeps Plus, whatever the storage`() {
        val f = fit(mapOf(PLUS to 20), usedMb = 10 * gb, vaultUsed = true)

        assertThat(f.state).isEqualTo(EditionFitState.FITS_CURRENT)
        assertThat(f.reason).isEqualTo("VAULT_IN_USE")
    }

    @Test
    fun `Plus with Vault unknown is not judged rather than guessed`() {
        val f = fit(mapOf(PLUS to 20), usedMb = 10 * gb, vaultUsed = null)

        assertThat(f.state).isEqualTo(EditionFitState.NOT_JUDGED)
        assertThat(f.reason).isEqualTo("VAULT_UNKNOWN")
    }

    @Test
    fun `unknown storage is not judged -- never 'fits'`() {
        val f = fit(mapOf(STANDARD to 40), usedMb = null)

        assertThat(f.state).isEqualTo(EditionFitState.NOT_JUDGED)
        assertThat(f.reason).isEqualTo("STORAGE_UNKNOWN")
    }

    @Test
    fun `Starter is already the cheapest`() {
        assertThat(fit(mapOf(STARTER to 12), usedMb = 10 * gb).state).isEqualTo(EditionFitState.NOT_APPLICABLE)
    }

    @Test
    fun `mixed editions are not judged, since moving between them needs Google sales`() {
        val f = fit(mapOf(STANDARD to 30, PLUS to 4), usedMb = 10 * gb)

        assertThat(f.state).isEqualTo(EditionFitState.NOT_APPLICABLE)
        assertThat(f.reason).isEqualTo("MIXED_EDITIONS")
    }

    @Test
    fun `a domain with no Business edition is not applicable`() {
        assertThat(fit(emptyMap(), usedMb = 10 * gb).reason).isEqualTo("NO_BUSINESS_EDITION")
    }

    @Test
    fun `on an annual plan the saving comes at renewal`() {
        assertThat(fit(mapOf(STANDARD to 40), usedMb = 10 * gb, plan = PlanType.ANNUAL_COMMITMENT).realisation)
            .isEqualTo(BankedRealisation.AT_RENEWAL)
    }

    @Test
    fun `an unpriced edition still gets the recommendation, but no money figure`() {
        val f = fit(mapOf(STANDARD to 40), usedMb = 10 * gb, p = prices + (STANDARD to (null to PriceProvenance.UNPRICED)))

        assertThat(f.state).isEqualTo(EditionFitState.RECOMMENDED)
        assertThat(f.monthlySavingMinor).isNull()
    }

    @Test
    fun `declared prices on both editions make the figure admin-declared, a list price anywhere an estimate`() {
        val declared = PriceProvenance.ADMIN_DECLARED
        val both = fit(mapOf(STANDARD to 10), usedMb = 10 * gb, p = mapOf(STARTER to (700L to declared), STANDARD to (1300L to declared), PLUS to (2110L to list)))
        assertThat(both.provenance).isEqualTo(declared)
        assertThat(both.monthlySavingMinor).isEqualTo(10 * 600L)

        val mixed = fit(mapOf(STANDARD to 10), usedMb = 10 * gb, p = prices + (STANDARD to (1300L to declared)))
        assertThat(mixed.provenance).isEqualTo(list)
        // A declared rate below the list price (a discount) against the target's list price errs low.
        assertThat(mixed.monthlySavingMinor).isEqualTo(10 * (1300L - 680))
    }

    @Test
    fun `a declared Flexible rate is never set against the target's annual list price`() {
        // Standard declared at a Flexible 16.32, Starter only known at its annual list 6.80. The
        // gap 16.32 - 6.80 would overstate: Starter on Flexible costs more than 6.80 too. The
        // like-for-like gap is the two list prices, which errs low for a Flexible tenant.
        val f = fit(mapOf(STANDARD to 10), usedMb = 10 * gb, p = prices + (STANDARD to (1632L to PriceProvenance.ADMIN_DECLARED)))

        assertThat(f.state).isEqualTo(EditionFitState.RECOMMENDED)
        assertThat(f.monthlySavingMinor).isEqualTo(10 * (1360L - 680))
        assertThat(f.provenance).isEqualTo(list)
    }

    @Test
    fun `on any plan a declared current rate above its list price is not subtracted from a list price`() {
        val f = fit(
            mapOf(STANDARD to 10), usedMb = 10 * gb, plan = PlanType.ANNUAL_COMMITMENT,
            p = prices + (STANDARD to (1500L to PriceProvenance.ADMIN_DECLARED)),
        )

        assertThat(f.monthlySavingMinor).isEqualTo(10 * (1360L - 680))
    }

    @Test
    fun `a declared target rate below its list price is not subtracted from a list price`() {
        // The current edition at list, the target at a discounted declared rate: the discount
        // would likely apply to the current edition too, so the target is taken at its list price.
        val f = fit(mapOf(STANDARD to 10), usedMb = 10 * gb, p = prices + (STARTER to (500L to PriceProvenance.ADMIN_DECLARED)))

        assertThat(f.monthlySavingMinor).isEqualTo(10 * (1360L - 680))
        assertThat(f.provenance).isEqualTo(list)
    }

    @Test
    fun `mixed bases with a list price missing leave the saving unpriced, never a guess`() {
        val f = fit(
            mapOf(STANDARD to 10), usedMb = 10 * gb,
            p = prices + (STANDARD to (1632L to PriceProvenance.ADMIN_DECLARED)),
            listPrices = mapOf(STARTER to 680L),
        )

        assertThat(f.state).isEqualTo(EditionFitState.RECOMMENDED)
        assertThat(f.monthlySavingMinor).isNull()
        assertThat(f.provenance).isNull()
    }

    @Test
    fun `seats already counted in full elsewhere are left out of the saving and the storage fit`() {
        // 40 Standard seats, 10 of them dormant (already in the dormant total in full): the edition
        // saving is over the 30 that would remain, so the two figures can be added.
        val f = fit(mapOf(STANDARD to 40), usedMb = 160 * gb, alreadyCounted = 10)

        assertThat(f.state).isEqualTo(EditionFitState.RECOMMENDED)
        assertThat(f.seats).isEqualTo(40)
        assertThat(f.keptSeats).isEqualTo(30)
        assertThat(f.monthlySavingMinor).isEqualTo(30 * (1360L - 680))
        assertThat(f.targetPoolMb).isEqualTo(40 * 30 * gb)
    }

    @Test
    fun `an edition that stays says over how many kept seats it was judged (ruling 278)`() {
        // 40 Standard seats, 10 counted elsewhere: Starter for the 30 kept pools 900 GB, 80 % is 720 GB; 1,000 GB does not fit.
        val f = fit(mapOf(STANDARD to 40), usedMb = 1000 * gb, alreadyCounted = 10)
        assertThat(f.state).isEqualTo(EditionFitState.FITS_CURRENT)
        assertThat(f.reason).isEqualTo("STORAGE")
        assertThat(f.seats).isEqualTo(40)
        assertThat(f.keptSeats).isEqualTo(30)
    }

    @Test
    fun `storage that only fits the cheaper pool with the counted seats still in it is no fit`() {
        // Starter for 40 seats pools 1200 GB (80 % = 960 GB); for the 20 kept, 600 GB (80 % = 480 GB).
        val f = fit(mapOf(STANDARD to 40), usedMb = 700 * gb, alreadyCounted = 20)

        assertThat(f.state).isEqualTo(EditionFitState.FITS_CURRENT)
        assertThat(f.reason).isEqualTo("STORAGE")
    }

    @Test
    fun `when every seat is already counted there is no edition saving to add`() {
        val f = fit(mapOf(STANDARD to 5), usedMb = 10 * gb, alreadyCounted = 5)

        assertThat(f.state).isEqualTo(EditionFitState.NOT_APPLICABLE)
        assertThat(f.reason).isEqualTo("ALL_COUNTED")
        assertThat(f.monthlySavingMinor).isNull()
    }

    @Test
    fun `a declared price that makes the cheaper edition no cheaper claims no saving`() {
        val f = fit(mapOf(STANDARD to 10), usedMb = 10 * gb, p = prices + (STANDARD to (600L to PriceProvenance.ADMIN_DECLARED)))

        assertThat(f.state).isEqualTo(EditionFitState.FITS_CURRENT)
        assertThat(f.reason).isEqualTo("NOT_CHEAPER")
    }
}
