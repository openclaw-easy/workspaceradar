package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.google.AppsState
import com.licencereclaim.google.AuthorizedApp
import com.licencereclaim.google.AuthorizedApps
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.RecoveryListing
import com.licencereclaim.google.RecoveryPresence
import com.licencereclaim.google.RecoveryState
import com.licencereclaim.google.SignInMethodListing
import com.licencereclaim.google.SignInMethods
import com.licencereclaim.google.SignInState
import com.licencereclaim.google.UsageReport
import com.licencereclaim.google.UsageReportRow
import com.licencereclaim.hygiene.HygieneEngine
import com.licencereclaim.hygiene.HygieneEngine.Companion.ADMIN_ROLES
import com.licencereclaim.hygiene.HygieneEngine.Companion.PASSKEYS_ENROLLED
import com.licencereclaim.hygiene.HygieneEngine.Companion.SECURITY_KEYS
import com.licencereclaim.hygiene.HygieneEngine.Companion.TWO_SV_ENROLLED
import com.licencereclaim.hygiene.HygieneEngine.Companion.TWO_SV_PROTECTED
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Spec 2026-11-20 §1.4, §2.2, §3.3, §7: the hygiene view's admin accounts, mail DNS and app list, end to end. */
class HygieneExtrasApiTest : ApiTestBase() {

    private fun row(id: String, vararg facts: Pair<String, String>) = UsageReportRow(id, mapOf(*facts))

    /** bp-active-0: super admin, a passkey. ent-active-0: delegated admin, 2SV, no key. bs-active-0: no admin. */
    private inner class ExtrasClient(private val apps: AuthorizedApps? = null) : GoogleWorkspaceClient by FixtureDomain.client {
        private val rows = listOf(
            row("bp-active-0", ADMIN_ROLES to "2", TWO_SV_ENROLLED to "true", TWO_SV_PROTECTED to "true", PASSKEYS_ENROLLED to "1", SECURITY_KEYS to "0"),
            row("ent-active-0", ADMIN_ROLES to "1", TWO_SV_ENROLLED to "true", TWO_SV_PROTECTED to "true", PASSKEYS_ENROLLED to "0", SECURITY_KEYS to "0"),
            row("bs-active-0", ADMIN_ROLES to "0", TWO_SV_ENROLLED to "false"),
        )

        override fun listUsers() = FixtureDomain.client.listUsers().map {
            when (it.id) {
                "bp-active-0" -> it.copy(isAdmin = true, isSuperAdmin = true)
                "ent-active-0" -> it.copy(isAdmin = true, isSuperAdmin = false)
                else -> it
            }
        }

        override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport {
            if (!parameters.containsAll(HygieneEngine.PARAMETERS)) return FixtureDomain.client.getUserUsageReport(date, parameters)
            return UsageReport(date, rows.map { r -> UsageReportRow(r.userId, r.parameters.filterKeys { it in parameters }) })
        }

        override fun getSignInMethods(userEmails: List<String>, start: Instant) = SignInMethodListing(
            userEmails.associate { e ->
                e.lowercase() to if (e.startsWith("ent-active-0")) {
                    SignInMethods(SignInState.READ, setOf("password", "idv_preregistered_phone"), Instant.parse("2026-06-10T08:00:00Z"))
                } else {
                    SignInMethods.UNREAD
                }
            },
            null,
        )

        override fun getRecoveryPresence(userIds: List<String>) =
            RecoveryListing(userIds.associateWith { RecoveryPresence(RecoveryState.READ, true, false) }, null)

        override fun getAuthorizedApps(date: LocalDate) = apps ?: AuthorizedApps(AppsState.READ, date, listOf(AuthorizedApp("Slack", 5), AuthorizedApp(null, 2)), false, null)
    }

    private fun scan(tag: String, client: GoogleWorkspaceClient): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-hx-$tag", "hx-$tag.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        return tenant.id to job.id
    }

    private fun view(tenantId: UUID, jobId: UUID): JsonNode = objectMapper.readTree(
        mockMvc.get("/api/v1/scans/$jobId/hygiene") { signedIn(tenantId) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString,
    )

    @Test
    fun `admin accounts show their protection, the second steps seen, and recovery for super admins only`() {
        val (tenantId, jobId) = scan("admins", ExtrasClient())
        val body = view(tenantId, jobId)
        assertThat(body["strengthRead"].asBoolean()).isTrue()
        assertThat(body["adminAccounts"]["state"].asText()).isEqualTo("READY")
        val admins = body["admins"]
        assertThat(admins.map { it["primaryEmail"].asText().substringBefore('@') }).containsExactly("bp-active-0", "ent-active-0")

        val superAdmin = admins.single { it["primaryEmail"].asText().startsWith("bp-active-0") }
        assertThat(superAdmin["superAdmin"].asBoolean()).isTrue()
        assertThat(superAdmin["protection"].asText()).isEqualTo("KEY")
        assertThat(superAdmin["signInState"].asText()).isEqualTo("UNREAD")
        assertThat(superAdmin["recoveryState"].asText()).isEqualTo("READ")
        assertThat(superAdmin["recoveryEmailSet"].asBoolean()).isTrue()
        assertThat(superAdmin["recoveryPhoneSet"].asBoolean()).isFalse()

        val delegated = admins.single { it["primaryEmail"].asText().startsWith("ent-active-0") }
        assertThat(delegated["superAdmin"].asBoolean()).isFalse()
        assertThat(delegated["protection"].asText()).isEqualTo("TWO_SV_NO_KEY")
        assertThat(delegated["signInState"].asText()).isEqualTo("READ")
        assertThat(delegated["signInMethods"].map { it.asText() }).containsExactly("idv_preregistered_phone", "password")
        assertThat(delegated["phoneCodeAt"].asText()).isEqualTo("2026-06-10T08:00:00Z")
        assertThat(delegated["recoveryState"].isNull).describedAs("not a super admin: not read").isTrue()
    }

    @Test
    fun `a listing-wide reason reaches the view even when the stage ran`() {
        // Ruling 473: the stage ran (fetched), but the sign-in listing as a whole could not: the reason is passed on and shown.
        val listingDown = object : GoogleWorkspaceClient by ExtrasClient() {
            override fun getSignInMethods(userEmails: List<String>, start: Instant) = SignInMethodListing.unavailable("NOT_SUPPORTED")
        }
        val (tenantId, jobId) = scan("reason", listingDown)
        val accounts = view(tenantId, jobId)["adminAccounts"]
        assertThat(accounts["state"].asText()).isEqualTo("READY")
        assertThat(accounts["unavailableReason"].asText()).isEqualTo("NOT_SUPPORTED")

        val (okTenant, okJob) = scan("noreason", ExtrasClient())
        assertThat(view(okTenant, okJob)["adminAccounts"]["unavailableReason"].isNull).isTrue()
    }

    @Test
    fun `refused strength keys leave every protection unknown but 2SV known off`() {
        val refusing = object : GoogleWorkspaceClient by ExtrasClient() {
            override fun probeUsageParameters(date: LocalDate, parameters: List<String>) = com.licencereclaim.google.ParameterProbe.REJECTED
        }
        val (tenantId, jobId) = scan("refused", refusing)
        val body = view(tenantId, jobId)
        assertThat(body["strengthRead"].asBoolean()).isFalse()
        assertThat(body["admins"].map { it["protection"].asText() }).containsOnly("UNKNOWN")
        assertThat(body["admins"].map { it["passkeysEnrolled"].isNull }).containsOnly(true)
    }

    @Test
    fun `mail DNS is shown with its own state, records and gaps, and unknown is never a gap`() {
        val (tenantId, jobId) = scan("dns", ExtrasClient())
        val unknown = view(tenantId, jobId)["mailDns"]
        assertThat(unknown["state"].asText()).describedAs("the test resolver answers unknown").isEqualTo("READY")
        assertThat(unknown["mx"].asText()).isEqualTo("UNKNOWN")
        assertThat(unknown["gaps"].size()).isZero()

        jdbc.sql(
            """update mail_dns_scan set mx_status = 'GOOGLE', spf_status = 'MULTIPLE', dmarc_status = 'NONE', dkim_status = 'NOT_AT_DEFAULT',
               details = '{"mx":["smtp.google.com"],"spf":["v=spf1 include:_spf.google.com ~all","v=spf1 -all"],"spfCount":2}'::jsonb
               where scan_job_id = ?""",
        ).param(jobId).update()
        val gaps = view(tenantId, jobId)["mailDns"]
        assertThat(gaps["domain"].asText()).isEqualTo("hx-dns.test")
        assertThat(gaps["mxHosts"].map { it.asText() }).containsExactly("smtp.google.com")
        assertThat(gaps["spfRecords"].size()).isEqualTo(2)
        assertThat(gaps["gaps"].map { it.asText() }).containsExactly("SPF_MULTIPLE", "DMARC_NONE")

        assertThat(gaps["omitted"].asBoolean()).describedAs("the records were kept").isFalse()

        // MailDnsStage's last resort: records too long for the column are dropped, the gaps kept. Said as such, never as no records.
        jdbc.sql("""update mail_dns_scan set details = '{"omitted":true,"gaps":["SPF_MULTIPLE","DMARC_NONE"],"spfCount":2}'::jsonb where scan_job_id = ?""")
            .param(jobId).update()
        val omitted = view(tenantId, jobId)["mailDns"]
        assertThat(omitted["omitted"].asBoolean()).isTrue()
        assertThat(omitted["spfRecords"].size()).isZero()
        assertThat(omitted["gaps"].map { it.asText() }).containsExactly("SPF_MULTIPLE", "DMARC_NONE")

        jdbc.sql("update mail_dns_scan set fetched = false, unavailable_reason = 'MAIL_DNS_STAGE_ERROR' where scan_job_id = ?").param(jobId).update()
        val failed = view(tenantId, jobId)["mailDns"]
        assertThat(failed["state"].asText()).isEqualTo("UNAVAILABLE")
        assertThat(failed["unavailableReason"].asText()).isEqualTo("MAIL_DNS_STAGE_ERROR")
        assertThat(failed["mx"].isNull).isTrue()
        assertThat(failed["gaps"].size()).isZero()
    }

    @Test
    fun `the app list names and counts apps, and an odd shape or none listed is said as such`() {
        val (tenantId, jobId) = scan("apps", ExtrasClient())
        val apps = view(tenantId, jobId)["apps"]
        assertThat(apps["state"].asText()).isEqualTo("READY")
        assertThat(apps["readState"].asText()).isEqualTo("READ")
        assertThat(apps["apps"].map { it["name"].takeUnless { n -> n.isNull }?.asText() to it["users"].asInt() }).containsExactly("Slack" to 5, null to 2)

        val (t2, j2) = scan("apps-none", ExtrasClient(AuthorizedApps(AppsState.NONE_LISTED, FixtureDomain.TODAY, emptyList(), false, null)))
        val none = view(t2, j2)["apps"]
        assertThat(none["state"].asText()).isEqualTo("READY")
        assertThat(none["readState"].asText()).isEqualTo("NONE_LISTED")
        assertThat(none["apps"].size()).isZero()

        val (t3, j3) = scan("apps-odd", ExtrasClient(AuthorizedApps.unavailable("UNREADABLE_SHAPE", AppsState.UNREADABLE)))
        val odd = view(t3, j3)["apps"]
        assertThat(odd["state"].asText()).describedAs("never \"no apps\"").isEqualTo("UNAVAILABLE")
        assertThat(odd["readState"].asText()).isEqualTo("UNREADABLE")
    }

    @Test
    fun `a running scan is pending everywhere, and a scan from before the stages is not recorded`() {
        val (tenantId, jobId) = scan("legacy", ExtrasClient())
        jdbc.sql("delete from admin_account_scan where scan_job_id = ?").param(jobId).update()
        jdbc.sql("delete from mail_dns_scan where scan_job_id = ?").param(jobId).update()
        jdbc.sql("delete from customer_report_scan where scan_job_id = ?").param(jobId).update()
        val legacy = view(tenantId, jobId)
        assertThat(legacy["adminAccounts"]["state"].asText()).isEqualTo("NOT_RECORDED")
        assertThat(legacy["mailDns"]["state"].asText()).isEqualTo("NOT_RECORDED")
        assertThat(legacy["apps"]["state"].asText()).isEqualTo("NOT_RECORDED")
        assertThat(legacy["admins"].map { it["signInState"].isNull }).describedAs("not asked").containsOnly(true)

        val running = jobs.create(tenantId, FixtureDomain.THRESHOLD_DAYS)
        val pending = view(tenantId, running.id)
        assertThat(listOf(pending["adminAccounts"]["state"], pending["mailDns"]["state"], pending["apps"]["state"]).map { it.asText() }).containsOnly("PENDING")
    }
}
