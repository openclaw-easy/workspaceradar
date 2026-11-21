package com.licencereclaim.scan

import com.licencereclaim.adminlog.AdminLogPollProperties
import com.licencereclaim.agent.AdminAlertService
import com.licencereclaim.agent.AgentMessageSender
import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.agent.BriefingComposer
import com.licencereclaim.agent.RoutineKind
import com.licencereclaim.billing.Entitlement
import com.licencereclaim.google.AdminLogListing
import com.licencereclaim.persistence.AdminLogRepository
import com.licencereclaim.persistence.AgentMessageRepository
import com.licencereclaim.persistence.AgentRoutineRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.PlatformTransactionManager
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Admin-log poll spec (2026-11-21) §4.3, rulings 869 to 876: the same-day alert, end to end through the daily read and the sender. */
class AdminAlertServiceTest : AdminLogPollTestBase() {
    @Autowired lateinit var routines: AgentRoutineRepository
    @Autowired lateinit var messages: AgentMessageRepository
    @Autowired lateinit var sender: AgentMessageSender
    @Autowired lateinit var alerts: AdminAlertService
    @Autowired lateinit var adminLogs: AdminLogRepository
    @Autowired lateinit var agentProps: AgentProperties
    @Autowired lateinit var composer: BriefingComposer
    @Autowired lateinit var txManager: ObjectProvider<PlatformTransactionManager>

    private fun alertsOf(t: UUID) = jdbc.sql("select period_key, subject, facts::text from agent_message where tenant_id = ? and routine_kind = 'ADMIN_ALERT' order by period_key")
        .param(t).query { rs, _ -> Triple(rs.getString(1), rs.getString(2), rs.getString(3)) }.list()

    private fun alerted(t: UUID) = jdbc.sql("select event_key from admin_log_event where tenant_id = ? and alerted_on is not null order by event_key")
        .param(t).query(String::class.java).list()

    private fun on(t: UUID) = routines.set(t, RoutineKind.ADMIN_ALERT, true, "admin@fixture.example", "admin@fixture.example", Instant.now())

    @Test
    fun `off by default, a high-risk event is stored and nothing is queued`() {
        val (t, _) = connectedScan("alert-off")
        val now = tomorrowAt(9)
        pollClients.listings[t] = AdminLogListing.allRead(listOf(event("ASSIGN_ROLE", now.minusSeconds(900), user = "bs-active-1@fixture.example")))
        assertThat(poller.runDue(now)[t]).isEqualTo(PollResult.STORED)
        assertThat(alertsOf(t)).isEmpty()
        assertThat(alerted(t)).isEmpty()
    }

    @Test
    fun `on, one alert a day, each event in one alert, sent to the routine's recipient with the template's words`() {
        val (t, j) = connectedScan("alert-on")
        on(t)
        val day1 = tomorrowAt(9)
        val grant = event("ASSIGN_ROLE", day1.minusSeconds(900), user = "bs-active-1@fixture.example", q = "g1")
        val routine = event("SUSPEND_USER", day1.minusSeconds(800), user = "bs-active-2@fixture.example")
        pollClients.listings[t] = AdminLogListing.allRead(listOf(grant, routine))
        assertThat(poller.runDue(day1)[t]).isEqualTo(PollResult.STORED)
        assertThat(alertsOf(t)).singleElement().satisfies({
            assertThat(it.second).isEqualTo("Same-day alert for api-alert-on.test: 1 account given admin rights")
            assertThat(it.third).contains("\"adminGrants\": 1").doesNotContain("\"bits\"").doesNotContain("@fixture.example")
        })
        assertThat(alerted(t)).containsExactly(grant.key)
        assertThat(alerts.maybeAlert(tenants.find(t)!!, day1.plusSeconds(60), j)).describedAs("at most one a day").isNull()

        assertThat(sender.sendDue()).isEqualTo(1)
        val sent = mail.sent.single()
        assertThat(sent.to).isEqualTo("admin@fixture.example")
        assertThat(sent.text).contains("Radar's daily check of Google's logs on", "1 account given admin rights", "Open Security: https://app.test/security")
            .doesNotContain("bs-active-1")
        assertThat(sent.headers).containsKey("List-Unsubscribe")

        // The next day: the grant is not alerted again; a new monitor is.
        val day2 = tomorrowAt(9, plusDays = 2)
        val monitor = event("CREATE_EMAIL_MONITOR", day2.minusSeconds(600), user = "bs-active-3@fixture.example")
        pollClients.listings[t] = AdminLogListing.allRead(listOf(grant, routine, monitor))
        assertThat(poller.runDue(day2)[t]).isEqualTo(PollResult.STORED)
        assertThat(alertsOf(t)).hasSize(2)
        assertThat(alertsOf(t).last().second).isEqualTo("Same-day alert for api-alert-on.test: 1 email monitor set up")
        assertThat(alerted(t)).containsExactlyInAnyOrder(grant.key, monitor.key)

        // A day with nothing new: no alert.
        assertThat(poller.runDue(tomorrowAt(9, plusDays = 3))[t]).isEqualTo(PollResult.STORED)
        assertThat(alertsOf(t)).hasSize(2)
    }

    @Test
    fun `an event a scan stored first is still alerted within 48 hours, and an older one never`() {
        val (t, j) = connectedScan("alert-scan-first")
        on(t)
        val now = tomorrowAt(9)
        val scanAt = jobs.find(t, j)!!.startedAt!!.plusSeconds(30)
        val fresh = com.licencereclaim.adminlog.AdminLogRows.row(event("REQUEST_MAILBOX_DUMP", scanAt, user = "bs-active-1@fixture.example"), null, j, scanAt, emptySet())
        val old = com.licencereclaim.adminlog.AdminLogRows.row(event("CREATE_EMAIL_MONITOR", now.minus(Duration.ofHours(49)), user = "bs-active-1@fixture.example"), null, j, scanAt, emptySet())
        jdbc.sql("update scan_job set status = 'ROSTER_READY' where id = ?").param(j).update()
        adminLogs.save(t, j, com.licencereclaim.persistence.AdminLogScanRecord(true, null, scanAt, com.licencereclaim.google.AdminLogEvents.NAMES.toSet(), emptySet(), emptySet(), 0), listOf(fresh, old))
        jdbc.sql("update scan_job set status = 'COMPLETE' where id = ?").param(j).update()
        assertThat(poller.runDue(now)[t]).isEqualTo(PollResult.STORED)
        assertThat(alertsOf(t).single().second).isEqualTo("Same-day alert for api-alert-scan-first.test: 1 mailbox export requested")
        assertThat(alerted(t)).containsExactly(fresh.key)
    }

    @Test
    fun `no alert for an unpaid tenant, with the flag off, or with the agent off`() {
        val (t, j) = connectedScan("alert-gates")
        on(t)
        val now = tomorrowAt(9)
        adminLogs.insertNew(t, listOf(com.licencereclaim.adminlog.AdminLogRows.row(event("ASSIGN_ROLE", now.minusSeconds(60), user = "x@fixture.example"), null, j, now, emptySet())))
        fun service(paid: Boolean, flag: Boolean) = AdminAlertService(
            agentProps, AdminLogPollProperties(enabled = flag), routines, messages, adminLogs, seats, composer, Entitlement { paid }, txManager,
        )
        val tenant = tenants.find(t)!!
        assertThat(service(paid = false, flag = true).maybeAlert(tenant, now, j)).isNull()
        assertThat(service(paid = true, flag = false).maybeAlert(tenant, now, j)).isNull()
        assertThat(alertsOf(t)).isEmpty()
        assertThat(service(paid = true, flag = true).maybeAlert(tenant, now, j)).isNotNull()
        routines.set(t, RoutineKind.ADMIN_ALERT, false, "admin@fixture.example", null, Instant.now())
        assertThat(service(paid = true, flag = true).maybeAlert(tenant, now.plus(Duration.ofDays(1)), j)).describedAs("switched off").isNull()
    }

    @Test
    fun `the sender drops an alert waiting over a day, one switched off or readdressed, and one queued while the flag is now off`() {
        val (t, j) = connectedScan("alert-sender")
        on(t)
        fun queue(day: String, createdAt: Instant) = messages.enqueue(
            tenantId = t, routineKind = RoutineKind.ADMIN_ALERT, periodKey = day, scanJobId = j, recipient = "admin@fixture.example",
            messageId = "<${UUID.randomUUID()}@app.test>", subject = "Same-day alert for x: 1 account given admin rights", facts = mapOf("k" to 1),
            text = "body", html = "<p>body</p>", writtenBy = com.licencereclaim.insight.WrittenBy.TEMPLATE, proposalIds = emptyList(), sample = false,
            createdAt = createdAt,
        )!!
        val old = queue("2026-01-01", Instant.now().minus(Duration.ofHours(25)))
        val fresh = queue("2026-01-02", Instant.now().minusSeconds(60))
        assertThat(sender.sendDue()).isEqualTo(1)
        assertThat(mail.sent.single().subject).isEqualTo("Same-day alert for x: 1 account given admin rights")
        assertThat(messages.find(t, old)!!.lastError).isEqualTo(AgentMessageSender.ALERT_TOO_OLD)
        assertThat(messages.find(t, fresh)!!.sentAt).isNotNull()

        val offSender = AgentMessageSender(
            agentProps, messages, routines, composer, tenants, ObjectProviderOf(mail), adminLogPoll = AdminLogPollProperties(enabled = false),
        )
        val third = queue("2026-01-03", Instant.now().minusSeconds(60))
        assertThat(offSender.sendDue()).isZero()
        assertThat(messages.find(t, third)!!.lastError).isEqualTo(AgentMessageSender.ADMIN_ALERTS_OFF)

        routines.set(t, RoutineKind.ADMIN_ALERT, false, "admin@fixture.example", null, Instant.now())
        val fourth = queue("2026-01-04", Instant.now().minusSeconds(60))
        assertThat(sender.sendDue()).isZero()
        assertThat(messages.find(t, fourth)!!.sentAt).isNull()
    }
}

/** A provider of one object, for a hand-built sender. */
class ObjectProviderOf<T : Any>(private val value: T) : ObjectProvider<T> {
    override fun getObject(vararg args: Any?): T = value
    override fun getObject(): T = value
    override fun getIfAvailable(): T = value
    override fun getIfUnique(): T = value
}
