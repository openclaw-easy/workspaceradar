package com.licencereclaim.google

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate

/**
 * One contract, two implementations. Anything asserted here must hold for the fake the
 * tests rely on and for the HTTP client that talks to Google, or the fixture stops
 * predicting production behaviour.
 */
abstract class GoogleClientContractTest {

    abstract fun client(): GoogleWorkspaceClient
    abstract fun knownDateWithData(): LocalDate
    abstract fun knownDateWithoutData(): LocalDate

    @Test
    fun `lists users with the fields the pipeline needs`() {
        val users = client().listUsers()
        assertThat(users).isNotEmpty()
        assertThat(users).allSatisfy {
            assertThat(it.id).isNotBlank()
            assertThat(it.primaryEmail).contains("@")
        }
    }

    @Test
    fun `lists licence assignments carrying a sku`() {
        val assignments = client().listLicenceAssignments()
        assertThat(assignments).isNotEmpty()
        assertThat(assignments).allSatisfy {
            assertThat(it.skuId).isNotBlank()
            assertThat(it.userId).isNotBlank()
        }
    }

    @Test
    fun `a date with data reports hasData`() {
        assertThat(client().getUserUsageReport(knownDateWithData(), listOf("accounts:last_login_time")).hasData).isTrue()
    }

    @Test
    fun `a date without data returns an empty report rather than throwing`() {
        val report = client().getUserUsageReport(knownDateWithoutData(), listOf("accounts:last_login_time"))
        assertThat(report.hasData).isFalse()
        assertThat(report.rows).isEmpty()
    }
}

class FakeGoogleClientContractTest : GoogleClientContractTest() {
    override fun client() = FixtureDomain.client
    override fun knownDateWithData() = FixtureDomain.SNAPSHOT_DATE
    override fun knownDateWithoutData() = FixtureDomain.SNAPSHOT_DATE.minusDays(7)
}
