package com.licencereclaim.digest

import com.licencereclaim.mail.MailSender
import com.licencereclaim.mail.OutgoingEmail
import com.licencereclaim.mail.MailSendFailed
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.persistence.DigestOutboxRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.ScanTrigger
import com.licencereclaim.scan.ScanOrchestrator.StartOutcome
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.never
import org.mockito.kotlin.reset
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.mock.mockito.MockBean
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.sql.Timestamp
import java.time.Instant
import java.util.Base64
import java.util.UUID

/**
 * The change digest end to end with `digest.enabled=true`: real scans of the fixture domain,
 * the real orchestrator hook, outbox, sender, settings switch and unsubscribe pages. Only the
 * SES client is replaced, by a mock [MailSender] (which also keeps [com.licencereclaim.mail.MailConfig] from building
 * a real one).
 */
@TestPropertySource(
    properties = [
        "digest.enabled=true",
        "digest.from=changes@app.test",
        "digest.app-base-url=https://app.test",
        "digest.unsubscribe-key=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=",
    ],
)
class DigestFlowTest : ApiTestBase() {

    @MockBean lateinit var mail: MailSender
    @Autowired lateinit var enqueuer: DigestEnqueuer
    @Autowired lateinit var sender: DigestSender
    @Autowired lateinit var outbox: DigestOutboxRepository

    private val tokens = UnsubscribeTokens("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=")

    /** Two dormant Standard seats lose their licence (13.80 EUR each at fixture prices). */
    private val afterTwoReleased = object : GoogleWorkspaceClient by FixtureDomain.client {
        override fun listLicenceAssignments(): List<LicenceAssignment> =
            FixtureDomain.client.listLicenceAssignments().filterNot { it.userId.substringBefore("@") in setOf("bs-dormant-0", "bs-dormant-1") }
    }

    @BeforeEach
    fun resetMail() {
        reset(mail)
        whenever(mail.send(any())).thenReturn("ses-message-1")
    }

    private fun outboxRows(tenantId: UUID): List<Map<String, Any?>> =
        jdbc.sql("select * from digest_outbox where tenant_id = ?").param(tenantId).query().listOfRows()

    /** A tenant with one manual scan behind it and change emails on for [recipient]. */
    private fun tenantWithFirstScan(tag: String, recipient: String? = "admin@example.test"): UUID {
        seedPrices()
        val tenant = tenants.create("C-digest-$tag", "digest-$tag.test")
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        tenants.setDigestRecipient(tenant.id, recipient)
        return tenant.id
    }

    /** A second scan, run synchronously, then marked as the weekly sweep's. */
    private fun scheduledSecondScan(tenantId: UUID, client: GoogleWorkspaceClient = afterTwoReleased): ScanJob {
        val job = orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        jdbc.sql("update scan_job set trigger = 'SCHEDULED' where id = ?").param(job.id).update()
        return jobs.find(tenantId, job.id)!!
    }

    @Test
    fun `a scheduled scan that releases licences queues one digest, and the sender delivers it`() {
        val tenantId = tenantWithFirstScan("e2e")

        // The real path: the monitoring sweep's entry point, on its own executor.
        val started = orchestrator.startIfIdle(tenantId, FixtureDomain.THRESHOLD_DAYS, ScanTrigger.SCHEDULED, { afterTwoReleased }, FixtureDomain.TODAY)
        val jobId = (started as StartOutcome.Started).job.id
        awaitTerminal(tenantId, jobId)
        val deadline = System.currentTimeMillis() + 10_000
        while (outboxRows(tenantId).isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(50)

        val rows = outboxRows(tenantId)
        assertThat(rows).hasSize(1)
        assertThat(rows.single()["scan_job_id"]).isEqualTo(jobId)
        assertThat(rows.single()["recipient"]).isEqualTo("admin@example.test")

        assertThat(sender.sendDue()).isEqualTo(1)
        val sent = argumentCaptor<OutgoingEmail>()
        verify(mail).send(sent.capture())
        val email = sent.firstValue
        assertThat(email.to).isEqualTo("admin@example.test")
        assertThat(email.subject).isEqualTo("2 licences released on digest-e2e.test")
        assertThat(email.text).contains("2 licences were released from dormant seats — they cost 27.60 EUR a month* while idle.")
        // Counts and amounts only: no seat's email address is ever in a digest.
        assertThat(email.text).doesNotContain("@fixture.example")
        assertThat(email.html).doesNotContain("@fixture.example")
        assertThat(email.headers["List-Unsubscribe"]).startsWith("<https://app.test/digest/unsubscribe?t=")

        val after = outboxRows(tenantId).single()
        assertThat(after["sent_at"]).isNotNull()
        assertThat(after["provider_message_id"]).isEqualTo("ses-message-1")
        assertThat(sender.sendDue()).isZero()
    }

    @Test
    fun `queueing twice for one scan still queues one digest`() {
        val tenantId = tenantWithFirstScan("idempotent")
        val job = scheduledSecondScan(tenantId)
        // runNow's own hook saw a MANUAL job; now the job is SCHEDULED, queue it by hand twice.
        assertThat(outboxRows(tenantId)).isEmpty()
        assertThat(enqueuer.afterScan(tenantId, job)).isTrue()
        assertThat(enqueuer.afterScan(tenantId, job)).isFalse()
        assertThat(outboxRows(tenantId)).hasSize(1)
    }

    @Test
    fun `no digest for a manual scan, a tenant who never switched it on, or a scan with nothing new`() {
        val manual = tenantWithFirstScan("manual")
        orchestrator.runNow(manual, FixtureDomain.THRESHOLD_DAYS, afterTwoReleased, FixtureDomain.TODAY)
        assertThat(outboxRows(manual)).isEmpty()

        val off = tenantWithFirstScan("off", recipient = null)
        assertThat(enqueuer.afterScan(off, scheduledSecondScan(off))).isFalse()

        val quiet = tenantWithFirstScan("quiet")
        assertThat(enqueuer.afterScan(quiet, scheduledSecondScan(quiet, FixtureDomain.client))).isFalse()
        assertThat(outboxRows(off) + outboxRows(quiet)).isEmpty()
    }

    @Test
    fun `a scan that is no longer the latest change does not queue a digest`() {
        val tenantId = tenantWithFirstScan("superseded")
        val older = scheduledSecondScan(tenantId)
        orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, afterTwoReleased, FixtureDomain.TODAY)
        assertThat(enqueuer.afterScan(tenantId, older)).isFalse()
    }

    @Test
    fun `switching change emails off after a digest was queued stops it being sent`() {
        val tenantId = tenantWithFirstScan("switched-off")
        enqueuer.afterScan(tenantId, scheduledSecondScan(tenantId))
        tenants.setDigestRecipient(tenantId, null)

        assertThat(sender.sendDue()).isZero()
        verify(mail, never()).send(any())
        val row = outboxRows(tenantId).single()
        assertThat(row["last_error"]).isEqualTo("RECIPIENT_CHANGED")
        assertThat(row["sent_at"]).isNull()
        assertThat(sender.sendDue()).isZero()
    }

    @Test
    fun `a failed send is recorded and retried later, not straight away`() {
        val tenantId = tenantWithFirstScan("fails")
        enqueuer.afterScan(tenantId, scheduledSecondScan(tenantId))
        whenever(mail.send(any())).thenThrow(MailSendFailed("SES Throttling (HTTP 400)"))

        assertThat(sender.sendDue()).isZero()
        val row = outboxRows(tenantId).single()
        assertThat(row["attempts"]).isEqualTo(1)
        assertThat(row["last_error"]).isEqualTo("MailSendFailed: SES Throttling (HTTP 400)")
        assertThat(sender.sendDue()).isZero()

        // Half an hour later it is due again, and goes.
        jdbc.sql("update digest_outbox set last_attempt_at = now() - interval '31 minutes' where tenant_id = ?").param(tenantId).update()
        reset(mail)
        whenever(mail.send(any())).thenReturn("ses-message-2")
        assertThat(sender.sendDue()).isEqualTo(1)
        assertThat(outboxRows(tenantId).single()["attempts"]).isEqualTo(2)
    }

    /** DATA-INVENTORY gap 6: a failure whose message carries the address must not put it in
     *  the logs (kept 30 days) or in digest_outbox.last_error. Only the exception type goes. */
    @Test
    fun `an unexpected failure that names the recipient keeps the address out of the logs and the outbox`() {
        val tenantId = tenantWithFirstScan("leaky")
        enqueuer.afterScan(tenantId, scheduledSecondScan(tenantId))
        whenever(mail.send(any())).thenThrow(IllegalStateException("could not deliver to admin@example.test", RuntimeException("admin@example.test")))
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        val originalLevel = root.level
        root.level = Level.TRACE
        root.addAppender(appender)

        try {
            assertThat(sender.sendDue()).isZero()
        } finally {
            root.detachAppender(appender)
            root.level = originalLevel
        }

        assertThat(outboxRows(tenantId).single()["last_error"]).isEqualTo("IllegalStateException")
        val logged = appender.list.joinToString("\n") { event ->
            event.formattedMessage + generateSequence(event.throwableProxy) { it.cause }.joinToString { it.message.orEmpty() }
        }
        assertThat(logged).contains("IllegalStateException").doesNotContain("admin@example.test")
    }

    @Test
    fun `one unreadable queued row fails alone, and the rest of the batch still goes`() {
        val tenantId = tenantWithFirstScan("unreadable")
        val job = scheduledSecondScan(tenantId)
        enqueuer.afterScan(tenantId, job)
        // A row written by an older build whose facts no longer parse.
        val broken = orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, afterTwoReleased, FixtureDomain.TODAY)
        jdbc.sql("insert into digest_outbox (id, tenant_id, scan_job_id, recipient, facts) values (?, ?, ?, ?, '{\"renamed\": 1}'::jsonb)")
            .params(UUID.randomUUID(), tenantId, broken.id, "admin@example.test").update()

        assertThat(sender.sendDue()).isEqualTo(1)
        val rows = outboxRows(tenantId).associateBy { it["scan_job_id"] }
        assertThat(rows[job.id]!!["sent_at"]).isNotNull()
        assertThat(rows[broken.id]!!["sent_at"]).isNull()
        assertThat(rows[broken.id]!!["last_error"] as String).isNotBlank()
    }

    @Test
    fun `a digest older than a week is never sent, and old rows are pruned`() {
        val tenantId = tenantWithFirstScan("stale")
        enqueuer.afterScan(tenantId, scheduledSecondScan(tenantId))
        jdbc.sql("update digest_outbox set created_at = ? where tenant_id = ?")
            .params(Timestamp.from(Instant.now().minusSeconds(8 * 86_400)), tenantId).update()
        assertThat(sender.sendDue()).isZero()

        jdbc.sql("update digest_outbox set created_at = ? where tenant_id = ?")
            .params(Timestamp.from(Instant.now().minusSeconds(31 * 86_400)), tenantId).update()
        sender.sweep()
        assertThat(outboxRows(tenantId)).isEmpty()
    }

    @Test
    fun `the switch sends to the signed-in admin, is shown on History, and switches off`() {
        seedPrices()
        val tenant = tenants.create("C-digest-switch", "digest-switch.test")

        mockMvc.put("/api/v1/tenant/digest") {
            signedIn(tenant.id)
            sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "second-admin@digest-switch.test")
            contentType = MediaType.APPLICATION_JSON
            content = """{"enabled": true}"""
        }.andExpect { status { isNoContent() } }
        assertThat(tenants.find(tenant.id)!!.digestRecipient).isEqualTo("second-admin@digest-switch.test")
        assertThat(tenants.find(tenant.id)!!.digestOptedInAt).isNotNull()

        val history = objectMapper.readTree(
            mockMvc.get("/api/v1/history") { signedIn(tenant.id) }
                .andReturn().response.contentAsString,
        )
        assertThat(history["digestAvailable"].asBoolean()).isTrue()
        assertThat(history["digestRecipient"].asText()).isEqualTo("second-admin@digest-switch.test")

        mockMvc.put("/api/v1/tenant/digest") {
            signedIn(tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = """{"enabled": false}"""
        }.andExpect { status { isNoContent() } }
        assertThat(tenants.find(tenant.id)!!.digestRecipient).isNull()
        assertThat(tenants.find(tenant.id)!!.digestOptedInAt).isNull()
    }

    @Test
    fun `a session that does not know its admin must sign in again rather than guess an address`() {
        val tenant = tenants.create("C-digest-noadmin", "digest-noadmin.test")
        mockMvc.put("/api/v1/tenant/digest") {
            signedIn(tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = """{"enabled": true}"""
        }.andExpect {
            status { isEqualTo(409) }
            jsonPath("$.error") { value("SIGN_IN_AGAIN") }
        }
        assertThat(tenants.find(tenant.id)!!.digestRecipient).isNull()

        mockMvc.put("/api/v1/tenant/digest") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"enabled": true}"""
        }.andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `the unsubscribe link asks first, then stops the emails with one POST`() {
        val tenant = tenants.create("C-digest-unsub", "digest-unsub.test")
        tenants.setDigestRecipient(tenant.id, "admin@digest-unsub.test")
        val token = tokens.issue(tenant.id, "admin@digest-unsub.test")

        val page = mockMvc.get("/digest/unsubscribe") { param("t", token) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString
        assertThat(page).contains("<form method=\"post\"")
        // A GET, such as a mail scanner following the link, changes nothing.
        assertThat(tenants.find(tenant.id)!!.digestRecipient).isEqualTo("admin@digest-unsub.test")
        val action = Regex("action=\"([^\"]+)\"").find(page)!!.groupValues[1]
        assertThat(URLDecoder.decode(action.substringAfter("t="), StandardCharsets.UTF_8)).isEqualTo(token)

        // RFC 8058 one-click: the mail client POSTs this body to the List-Unsubscribe URL.
        mockMvc.post("/digest/unsubscribe") {
            param("t", token)
            contentType = MediaType.APPLICATION_FORM_URLENCODED
            content = "List-Unsubscribe=One-Click"
        }.andExpect { status { isOk() } }
        assertThat(tenants.find(tenant.id)!!.digestRecipient).isNull()
    }

    @Test
    fun `an earlier recipient's link cannot switch off a newer recipient's emails`() {
        val tenant = tenants.create("C-digest-old", "digest-old.test")
        val oldLink = tokens.issue(tenant.id, "old@digest-old.test")
        tenants.setDigestRecipient(tenant.id, "new@digest-old.test")

        mockMvc.post("/digest/unsubscribe") { param("t", oldLink) }.andExpect { status { isOk() } }
        assertThat(tenants.find(tenant.id)!!.digestRecipient).isEqualTo("new@digest-old.test")
    }

    @Test
    fun `a malformed link says so and changes nothing`() {
        mockMvc.get("/digest/unsubscribe") { param("t", "garbage") }.andExpect { status { isBadRequest() } }
        mockMvc.get("/digest/unsubscribe").andExpect { status { isBadRequest() } }
        mockMvc.post("/digest/unsubscribe") { param("t", "garbage") }.andExpect { status { isBadRequest() } }
        val unknownTenant = Base64.getUrlEncoder().withoutPadding().encodeToString(UUID.randomUUID().toString().toByteArray()) + ".sig"
        mockMvc.post("/digest/unsubscribe") { param("t", unknownTenant) }.andExpect { status { isOk() } }
    }

    @Test
    fun `a FAILED job never queues, and a PARTIAL one queues like a complete one`() {
        val tenantId = tenantWithFirstScan("status")
        val job = scheduledSecondScan(tenantId)
        assertThat(enqueuer.afterScan(tenantId, job.copy(status = ScanStatus.FAILED))).isFalse()
        assertThat(outboxRows(tenantId)).isEmpty()
        // Since 2026-10-13 History compares PARTIAL scans, with their gaps kept out of the change.
        assertThat(enqueuer.afterScan(tenantId, job.copy(status = ScanStatus.PARTIAL))).isTrue()
        assertThat(outboxRows(tenantId)).hasSize(1)
    }
}
