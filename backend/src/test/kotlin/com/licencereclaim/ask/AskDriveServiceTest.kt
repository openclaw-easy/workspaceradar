package com.licencereclaim.ask

import com.licencereclaim.agent.DriveOnTestBase
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.DriveOwnerKind
import com.licencereclaim.persistence.SkuCoverage
import com.licencereclaim.scan.ReclamationCalculator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/** Ruling 334's ceiling for `DRIVE_SHARED_OUTSIDE` with the gate on: its measured statements plus 2, on the fixture domain. */
class AskDriveServiceTest : DriveOnTestBase() {
    @Autowired lateinit var ask: AskService

    @Test
    fun `the Drive answer reads Security's rows within its statement ceiling, and honestly`() {
        val (t, j) = runFixtureScan("ask-drive-on")
        val alice = ReclamationCalculator.seatIdFor(t, "bs-active-0")
        seedDrive(t, j, coverage = mapOf(FixtureDomain.SKU_STANDARD to SkuCoverage.SILENT), owners = listOf(
            OwnerSeed(DriveOwnerKind.SEAT, alice, public = 1), OwnerSeed(DriveOwnerKind.UNMATCHED, null, link = 1),
        ))
        val tenant = tenants.find(t)!!
        val job = jobs.find(t, j)!!
        assertThat(ask.hiddenQuestions(tenant)).isEmpty()
        ask.answer(tenant, job, AskQuestion.DRIVE_SHARED_OUTSIDE)
        val (a, statements) = StatementCounter.counting { ask.answer(tenant, job, AskQuestion.DRIVE_SHARED_OUTSIDE) }
        AskFixtures.honest(a)
        assertThat(a.state).isEqualTo(AskState.PARTIAL)
        assertThat(a.items).hasSize(2)
        assertThat(statements).describedAs("scan, owners, addresses, SKU names, open proposals and findings").isLessThanOrEqualTo(MEASURED_ON + 2)
        // Every other question still answers honestly with the gate on.
        AskQuestion.entries.forEach { AskFixtures.honest(ask.answer(tenant, job, it)) }
    }

    private companion object {
        /** Measured on 2026-11-21 (ruling 719); update consciously. */
        const val MEASURED_ON = 6
    }
}
