package com.licencereclaim.google

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class FixtureDomainTest {

    @Test
    fun `the fixture has the documented shape`() {
        assertThat(FixtureDomain.client.listUsers()).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
        assertThat(FixtureDomain.client.listLicenceAssignments()).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
    }

    @Test
    fun `every sampled date returns data`() {
        FixtureDomain.sampleDates.forEach { date ->
            assertThat(FixtureDomain.client.getUserUsageReport(date, listOf("accounts:last_login_time")).hasData)
                .`as`("report for %s", date).isTrue()
        }
    }
}
