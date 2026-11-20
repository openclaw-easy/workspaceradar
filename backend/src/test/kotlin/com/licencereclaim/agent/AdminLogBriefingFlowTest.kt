package com.licencereclaim.agent

import com.licencereclaim.billing.Entitlement
import com.licencereclaim.google.AdminLogEvent
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.google.AdminLogListing
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.persistence.ScanTrigger
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/** Spec §2.2, §2.4 end to end: a scan's admin log reaches the briefing's facts and Home's "What changed". */
class AdminLogBriefingFlowTest : AgentTestBase() {
    @Autowired lateinit var composer: BriefingComposer
    @Autowired lateinit var routines: AgentRoutineRepository

    private fun suspension(): AdminLogEvent {
        val at = Instant.now().minus(Duration.ofDays(2))
        val target = FixtureDomain.client.listUsers().first { it.primaryEmail.startsWith("bs-active-3@") }.primaryEmail
        return AdminLogEvent("$at|q|SUSPEND_USER|0", "SUSPEND_USER", AdminLogGroup.ACCOUNTS, at, null, "USER", target, null, null)
    }

    private fun changeRows(tenantId: java.util.UUID) =
        jdbc.sql("select subject from agent_message where tenant_id = ? and routine_kind = 'CHANGES'").param(tenantId).query(String::class.java).list()

    private fun clientWith(vararg events: AdminLogEvent): GoogleWorkspaceClient = object : GoogleWorkspaceClient by FixtureDomain.client {
        override fun getAdminLogEvents(since: Map<AdminLogGroup, Instant>) = AdminLogListing.allRead(events.toList())
    }

    @Test
    fun `a suspension in the log is in the facts and on Home, and the next scan with nothing new says nothing`() {
        seedPrices()
        val tenant = tenants.create("C-alb-1", "alb-1.test")
        val at = Instant.now().minus(Duration.ofDays(2))
        val target = FixtureDomain.client.listUsers().first { it.primaryEmail.startsWith("bs-active-3@") }.primaryEmail
        val suspend = AdminLogEvent("$at|q|SUSPEND_USER|0", "SUSPEND_USER", AdminLogGroup.ACCOUNTS, at, null, "USER", target, null, null)
        val first = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, clientWith(suspend), FixtureDomain.TODAY)

        val facts = composer.factsFor(tenants.find(tenant.id)!!, jobs.find(tenant.id, first.id)!!, sample = false)!!
        assertThat(facts.adminLog.suspended).isEqualTo(1)
        assertThat(facts.adminLog.firstLook).isTrue()
        val home = objectMapper.readTree(mockMvc.get("/api/v1/agent/home") { signedIn(tenant.id) }.andReturn().response.contentAsString)
        assertThat(home["adminLogLine"].asText()).isEqualTo("In Google's admin log in the 7 days before this scan: 1 account suspended.")
        assertThat(home["flaggedLine"].isNull).describedAs("no warning, no line").isTrue()

        // Two fixture scans can run within one second, and a read is timed to the second: move the first read an hour back,
        // as other tests backdate started_at, so the second always has it as P (pre-flight ruling on T6).
        jdbc.sql("update admin_log_scan set window_end = window_end - interval '1 hour' where tenant_id = ? and scan_job_id = ?").params(tenant.id, first.id).update()
        jdbc.sql("update admin_log_event set first_seen_at = first_seen_at - interval '1 hour' where tenant_id = ? and first_scan_job_id = ?").params(tenant.id, first.id).update()

        val second = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, clientWith(suspend), FixtureDomain.TODAY)
        assertThat(composer.factsFor(tenants.find(tenant.id)!!, jobs.find(tenant.id, second.id)!!, sample = false)!!.adminLog.empty).isTrue()
    }

    @Test
    fun `Google's warning reaches the facts once, never the admin log part, and never the sample`() {
        seedPrices()
        val tenant = tenants.create("C-alb-gf", "alb-gf.test")
        val at = Instant.now().minus(Duration.ofDays(2))
        val target = FixtureDomain.client.listUsers().first { it.primaryEmail.startsWith("bs-active-3@") }.primaryEmail
        val warning = AdminLogEvent("$at|w|suspicious_login|0", "suspicious_login", AdminLogGroup.GOOGLE_FLAGGED, at, target, null, target, null, null)
        val first = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, clientWith(warning), FixtureDomain.TODAY)

        val facts = composer.factsFor(tenants.find(tenant.id)!!, jobs.find(tenant.id, first.id)!!, sample = false)!!
        assertThat(facts.flagged).isEqualTo(BriefingFlagged(suspicious = 1, firstLook = true))
        assertThat(facts.adminLog.empty).describedAs("a warning is not an admin change").isTrue()
        assertThat(BriefingTemplate.write(facts).leads[BriefingPart.FLAGGED]).startsWith("In case you missed it, Google flagged in its sign-in log in the 7 days before this scan")
        assertThat(composer.factsFor(tenants.find(tenant.id)!!, jobs.find(tenant.id, first.id)!!, sample = true)!!.flagged.empty)
            .describedAs("ruling 459: the sample carries none").isTrue()
        // Ruling 490: Home says it beside the other parts, in the briefing's words (counts, no address), not only as a lead.
        val home = objectMapper.readTree(mockMvc.get("/api/v1/agent/home") { signedIn(tenant.id) }.andReturn().response.contentAsString)
        assertThat(home["lead"]["text"].asText()).describedAs("another part leads").doesNotContain("In case you missed it")
        assertThat(home["flaggedLine"].asText()).isEqualTo(
            "In case you missed it, Google flagged in its sign-in log in the 7 days before this scan: suspicious sign-ins on 1 account. " +
                "The Admin console's alert center and the account's page have the details.",
        ).doesNotContain(target)

        jdbc.sql("update admin_log_scan set window_end = window_end - interval '1 hour' where tenant_id = ? and scan_job_id = ?").params(tenant.id, first.id).update()
        jdbc.sql("update admin_log_event set first_seen_at = first_seen_at - interval '1 hour' where tenant_id = ? and first_scan_job_id = ?").params(tenant.id, first.id).update()
        val second = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, clientWith(warning), FixtureDomain.TODAY)
        assertThat(composer.factsFor(tenants.find(tenant.id)!!, jobs.find(tenant.id, second.id)!!, sample = false)!!.flagged.empty).describedAs("new once").isTrue()
    }

    @Test
    fun `a scheduled scan with admin changes alone sends a change email, and one with none sends nothing`() {
        seedPrices()
        // Saturday 31 October 2026: the weekly briefing is off anyway, so nothing defers to it.
        val saturday = ChangesRoutine(routines, composer, Entitlement.EVERYONE, Clock.fixed(Instant.parse("2026-10-31T09:00:00Z"), ZoneOffset.UTC))
        val nothingMoved = AfterScanResult(emptyList(), emptyList(), emptyList())

        val withLog = tenants.create("C-alb-2", "alb-2.test")
        val job = orchestrator.runNow(withLog.id, FixtureDomain.THRESHOLD_DAYS, clientWith(suspension()), FixtureDomain.TODAY)
        jdbc.sql("delete from agent_message where tenant_id = ?").param(withLog.id).update()
        routines.set(withLog.id, RoutineKind.CHANGES, true, "admin@alb-2.test", "admin@alb-2.test", Instant.now())
        saturday.scanReconciled(tenants.find(withLog.id)!!, job.copy(trigger = ScanTrigger.SCHEDULED), nothingMoved)
        assertThat(changeRows(withLog.id)).hasSize(1)

        val without = tenants.create("C-alb-3", "alb-3.test")
        val quiet = orchestrator.runNow(without.id, FixtureDomain.THRESHOLD_DAYS, clientWith(), FixtureDomain.TODAY)
        jdbc.sql("delete from agent_message where tenant_id = ?").param(without.id).update()
        routines.set(without.id, RoutineKind.CHANGES, true, "admin@alb-3.test", "admin@alb-3.test", Instant.now())
        saturday.scanReconciled(tenants.find(without.id)!!, quiet.copy(trigger = ScanTrigger.SCHEDULED), nothingMoved)
        assertThat(changeRows(without.id)).isEmpty()
    }

    @Test
    fun `Home heads with the admin changes when every idle seat is ignored and nothing waits`() {
        seedPrices()
        val tenant = tenants.create("C-alb-4", "alb-4.test")
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, clientWith(suspension()), FixtureDomain.TODAY)
        jdbc.sql("update agent_finding set admin_state = 'IGNORED' where tenant_id = ?").param(tenant.id).update()
        jdbc.sql("update agent_proposal set state = 'DECLINED', decided_at = now() where tenant_id = ? and state = 'PROPOSED'").param(tenant.id).update()

        val home = objectMapper.readTree(mockMvc.get("/api/v1/agent/home") { signedIn(tenant.id) }.andReturn().response.contentAsString)
        assertThat(home["lead"]["headline"].asText()).isEqualTo("Admin changes on alb-4.test")
        assertThat(home["adminLogLine"].asText()).isEqualTo("In Google's admin log in the 7 days before this scan: 1 account suspended.")
    }
}
