package com.licencereclaim.agent

import com.licencereclaim.persistence.AiScanRecord
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.BusinessEdition.PLUS
import com.licencereclaim.savings.BusinessEdition.STANDARD
import com.licencereclaim.savings.BusinessEdition.STARTER
import com.licencereclaim.savings.EditionFitEngine
import com.licencereclaim.savings.EditionFitState
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Which kinds a scan could not see, so their open findings stay open (spec §2.1: not seen is not gone). */
class FindingInputsLoaderTest {
    private val engine = EditionFitEngine()
    private val list = PriceProvenance.LIST_PRICE_ESTIMATE
    private val prices = mapOf(STARTER to (680L to list), STANDARD to (1360L to list), PLUS to (2110L to list))
    private val listPrices = mapOf(STARTER to 680L, STANDARD to 1360L, PLUS to 2110L)
    private val gb = 1024L

    private fun edition(usedMb: Long?, vaultUsed: Boolean?) =
        engine.assess(mapOf(PLUS to 20), usedMb, vaultUsed, prices, listPrices, PlanType.FLEXIBLE, 0)

    private val aiRead = AiScanRecord(true, true, null, null, null, false, 0)

    private fun kinds(hygiene: Boolean = true, forwarding: Boolean = true, ai: AiScanRecord? = aiRead, edition: com.licencereclaim.savings.EditionFit? = edition(10 * gb, false)) =
        FindingInputsLoader.unavailableKinds(hygiene, forwarding, ai, edition)

    @Test
    fun `a scan that read everything and judged the edition sees every kind`() {
        assertThat(edition(10 * gb, false).state).isNotEqualTo(EditionFitState.NOT_JUDGED)
        assertThat(kinds()).isEmpty()
    }

    @Test
    fun `an unjudged edition keeps its finding, as does a scan with no edition assessment`() {
        val unjudged = edition(10 * gb, vaultUsed = null)
        assertThat(unjudged.state).isEqualTo(EditionFitState.NOT_JUDGED)
        assertThat(kinds(edition = unjudged)).containsExactly(FindingKind.EDITION_OVERSIZED)
        assertThat(kinds(edition = edition(null, false))).containsExactly(FindingKind.EDITION_OVERSIZED)
        assertThat(kinds(edition = null)).containsExactly(FindingKind.EDITION_OVERSIZED)
    }

    @Test
    fun `an unknown super admin flag keeps the sole super admin kind, and only that`() {
        assertThat(FindingInputsLoader.unavailableKinds(true, true, aiRead, edition(10 * gb, false), superAdminFlagUnknown = true))
            .containsExactly(FindingKind.SOLE_SUPER_ADMIN)
    }

    @Test
    fun `each stage that could not fetch keeps its own kinds only`() {
        // Ruling 452: without the hygiene rows' Directory flags, a super admin past the recovery cap cannot be told from an ordinary account.
        assertThat(kinds(hygiene = false)).containsExactlyInAnyOrderElementsOf(FindingKind.HYGIENE_KINDS + FindingKind.SUPER_ADMIN_NO_RECOVERY)
        assertThat(kinds(forwarding = false)).containsExactly(FindingKind.MAIL_FORWARDED_OUTSIDE)
        assertThat(kinds(ai = null)).containsExactly(FindingKind.UNUSED_AI_ADDON)
        assertThat(kinds(ai = aiRead.copy(assignmentsFetched = false))).containsExactly(FindingKind.UNUSED_AI_ADDON)
        assertThat(kinds(ai = aiRead.copy(activityFetched = false))).containsExactly(FindingKind.UNUSED_AI_ADDON)
        // No AI holders: nothing to ask about, so a read with no activity call still sees the kind.
        assertThat(kinds(ai = aiRead.copy(activityFetched = null))).isEmpty()
    }

    @Test
    fun `incomplete usage evidence keeps the never-used findings, and only those`() {
        assertThat(FindingInputsLoader.unavailableKinds(true, true, aiRead, edition(10 * gb, false), usageEvidenceComplete = false))
            .containsExactly(FindingKind.NEVER_USED_LICENCE)
    }

    @Test
    fun `a scan whose add-on read did not run can neither find nor resolve add-on findings`() {
        assertThat(FindingInputsLoader.unavailableKinds(true, true, null, null, addOnFetched = false)).contains(FindingKind.ADDON_ON_IDLE_SEAT)
        assertThat(FindingInputsLoader.unavailableKinds(true, true, null, null, addOnFetched = true)).doesNotContain(FindingKind.ADDON_ON_IDLE_SEAT)
    }
}
