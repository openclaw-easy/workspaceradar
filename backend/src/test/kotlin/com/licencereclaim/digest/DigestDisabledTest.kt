package com.licencereclaim.digest

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.LicenceAssignment
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put

/**
 * The default: `digest.enabled=false`. Nothing is queued, no mail client exists, the switch is
 * not offered, and unsubscribe links are refused (there is no key to check them with).
 */
class DigestDisabledTest : ApiTestBase() {

    @Autowired lateinit var enqueuer: DigestEnqueuer
    @Autowired lateinit var sender: DigestSender
    @Autowired lateinit var mailSender: ObjectProvider<MailSender>

    @Test
    fun `no mail client exists and nothing is queued, even for a tenant with a recipient`() {
        assertThat(mailSender.ifAvailable).isNull()

        seedPrices()
        val tenant = tenants.create("C-digest-disabled", "digest-disabled.test")
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        tenants.setDigestRecipient(tenant.id, "admin@digest-disabled.test")
        val released = object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun listLicenceAssignments(): List<LicenceAssignment> =
                FixtureDomain.client.listLicenceAssignments().filterNot { it.userId.startsWith("bs-dormant-0@") }
        }
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, released, FixtureDomain.TODAY)
        jdbc.sql("update scan_job set trigger = 'SCHEDULED' where id = ?").param(job.id).update()

        assertThat(enqueuer.afterScan(tenant.id, jobs.find(tenant.id, job.id)!!)).isFalse()
        assertThat(sender.sendDue()).isZero()
    }

    @Test
    fun `the switch is not offered and cannot be turned on, but can always be turned off`() {
        val tenant = tenants.create("C-digest-disabled-ui", "digest-disabled-ui.test")
        tenants.setDigestRecipient(tenant.id, "admin@digest-disabled-ui.test")

        val history = objectMapper.readTree(
            mockMvc.get("/api/v1/history") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
                .andReturn().response.contentAsString,
        )
        assertThat(history["digestAvailable"].asBoolean()).isFalse()
        assertThat(history["digestRecipient"].isNull).isTrue()

        mockMvc.put("/api/v1/tenant/digest") {
            sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id)
            sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "admin@digest-disabled-ui.test")
            contentType = MediaType.APPLICATION_JSON
            content = """{"enabled": true}"""
        }.andExpect {
            status { isEqualTo(409) }
            jsonPath("$.error") { value("DIGEST_UNAVAILABLE") }
        }

        mockMvc.put("/api/v1/tenant/digest") {
            sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = """{"enabled": false}"""
        }.andExpect { status { isNoContent() } }
        assertThat(tenants.find(tenant.id)!!.digestRecipient).isNull()
    }

    @Test
    fun `unsubscribe links are refused when there is no key to check them`() {
        mockMvc.get("/digest/unsubscribe") { param("t", "anything.sig") }.andExpect { status { isBadRequest() } }
    }
}
