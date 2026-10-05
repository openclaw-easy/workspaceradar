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
    ) = engine.assess(seats, usedMb, vaultUsed, p, plan)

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
    }

    @Test
    fun `a declared price that makes the cheaper edition no cheaper claims no saving`() {
        val f = fit(mapOf(STANDARD to 10), usedMb = 10 * gb, p = prices + (STANDARD to (600L to PriceProvenance.ADMIN_DECLARED)))

        assertThat(f.state).isEqualTo(EditionFitState.FITS_CURRENT)
        assertThat(f.reason).isEqualTo("NOT_CHEAPER")
    }
}
