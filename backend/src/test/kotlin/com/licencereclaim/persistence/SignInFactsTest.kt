package com.licencereclaim.persistence

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.google.UsageReportRow
import com.licencereclaim.scan.ReclamationCalculator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** Spec 2026-11-19 §2 (ruling 171): the Directory's two booleans, kept per scan on the verdict, null when not sent. */
class SignInFactsTest : ApiTestBase() {
    private fun user(id: String, agreed: Boolean?, changePassword: Boolean?) =
        GoogleUser(id, "$id@signin.test", false, false, "/", Instant.parse("2020-01-01T00:00:00Z"), null,
            agreedToTerms = agreed, changePasswordAtNextLogin = changePassword)

    @Test
    fun `each verdict keeps the booleans its scan read, and whether the seat showed any use`() {
        seedPrices()
        val tenant = tenants.create("C-signin", "signin.test")
        val users = listOf(user("u-new", false, true), user("u-used", false, false), user("u-old", true, false), user("u-silent", null, null))
        val licences = users.map { LicenceAssignment(it.primaryEmail, "Google-Apps", FixtureDomain.SKU_STANDARD, "Business Standard") }
        val usage = FixtureDomain.sampleDates.associateWith { date ->
            users.map { u ->
                UsageReportRow(u.id, if (u.id == "u-used" && date == FixtureDomain.SNAPSHOT_DATE) mapOf("drive:timestamp_last_active_usage" to "2026-09-10T08:00:00Z")
                    else mapOf("gmail:num_emails_received" to "5"))
            }
        }
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FakeGoogleWorkspaceClient(users, licences, usage), FixtureDomain.TODAY)

        val facts = results.signInFacts(tenant.id, job.id)
        fun of(id: String) = facts[ReclamationCalculator.seatIdFor(tenant.id, id)]
        assertThat(of("u-new")).isEqualTo(SignInFact(agreedToTerms = false, changePasswordAtNextLogin = true, anyUseSignal = false))
        assertThat(of("u-new")!!.neverSignedIn).isTrue()
        assertThat(of("u-new")!!.firstPasswordNeverSet).isTrue()
        assertThat(of("u-used")!!.neverSignedIn).describedAs("activity wins").isFalse()
        assertThat(of("u-used")!!.contradiction).isTrue()
        assertThat(of("u-old")!!.neverSignedIn).isFalse()
        assertThat(of("u-silent")).describedAs("nothing sent, nothing known").isNull()
    }

    @Test
    fun `a later roster's values do not rewrite an earlier scan's`() {
        seedPrices()
        val tenant = tenants.create("C-signin-snap", "signin-snap.test")
        val usage = FixtureDomain.sampleDates.associateWith { listOf(UsageReportRow("u1", mapOf("gmail:num_emails_received" to "5"))) }
        fun scan(agreed: Boolean) = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS,
            FakeGoogleWorkspaceClient(listOf(user("u1", agreed, false)), listOf(LicenceAssignment("u1@signin.test", "Google-Apps", FixtureDomain.SKU_STANDARD, "BS")), usage),
            FixtureDomain.TODAY)
        val first = scan(agreed = false)
        scan(agreed = true)
        assertThat(results.signInFacts(tenant.id, first.id).values.single().agreedToTerms).isFalse()
    }
}
