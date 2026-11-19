package com.licencereclaim.agent

import com.licencereclaim.google.AdminLogEvent
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.google.AdminLogListing
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get
import java.time.Duration
import java.time.Instant

/** Spec §2.2, §2.4 end to end: a scan's admin log reaches the briefing's facts and Home's "What changed". */
class AdminLogBriefingFlowTest : AgentTestBase() {
    @Autowired lateinit var composer: BriefingComposer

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

        // Two fixture scans can run within one second, and a read is timed to the second: move the first read an hour back,
        // as other tests backdate started_at, so the second always has it as P (pre-flight ruling on T6).
        jdbc.sql("update admin_log_scan set window_end = window_end - interval '1 hour' where tenant_id = ? and scan_job_id = ?").params(tenant.id, first.id).update()
        jdbc.sql("update admin_log_event set first_seen_at = first_seen_at - interval '1 hour' where tenant_id = ? and first_scan_job_id = ?").params(tenant.id, first.id).update()

        val second = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, clientWith(suspend), FixtureDomain.TODAY)
        assertThat(composer.factsFor(tenants.find(tenant.id)!!, jobs.find(tenant.id, second.id)!!, sample = false)!!.adminLog.empty).isTrue()
    }
}
