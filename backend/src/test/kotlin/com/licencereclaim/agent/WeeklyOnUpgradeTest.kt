package com.licencereclaim.agent

import com.licencereclaim.billing.Entitlement
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.Tenant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant

/** Spec 2026-11-07 §1.1: the weekly briefing comes on once, at the first paid subscription, never over an explicit off. */
class WeeklyOnUpgradeTest : AgentTestBase() {
    @Autowired lateinit var props: AgentProperties
    @Autowired lateinit var routines: AgentRoutineRepository
    @Autowired lateinit var scanJobs: ScanJobRepository
    @Autowired lateinit var credentials: com.licencereclaim.persistence.CredentialRepository

    private val subscribed = object : Entitlement {
        override fun isPaid(tenant: Tenant) = true
        override fun paidBySubscription(tenant: Tenant) = true
    }

    private fun upgrade(entitlement: Entitlement) =
        WeeklyOnUpgrade(props, entitlement, RoutineSwitch(props, routines, scanJobs, entitlement), credentials)

    @Test
    fun `the first paid subscription switches the weekly on for the admin who paid`() {
        val (tenantId, _) = runFixtureScan("upgrade-first")
        val tenant = tenants.find(tenantId)!!

        assertThat(upgrade(subscribed).maybeEnable(tenant, "Admin@X.test")).isTrue()

        val row = routines.find(tenantId, RoutineKind.WEEKLY_BRIEFING)!!
        assertThat(row.enabled).isTrue()
        assertThat(row.recipient).isEqualTo("admin@x.test")
        assertThat(row.via).isEqualTo(RoutineVia.UPGRADE)
        // A second call finds the row and does nothing.
        assertThat(upgrade(subscribed).maybeEnable(tenant, "other@x.test")).isFalse()
        assertThat(routines.find(tenantId, RoutineKind.WEEKLY_BRIEFING)!!.recipient).isEqualTo("admin@x.test")
    }

    @Test
    fun `a session of a replaced admin switches nothing on, and the connected admin's is addressed to the connected address`() {
        val (tenantId, _) = runFixtureScan("upgrade-replaced")
        credentials.save(tenantId, "Current@X.test", "refresh", listOf("scope"))
        val tenant = tenants.find(tenantId)!!

        assertThat(upgrade(subscribed).maybeEnable(tenant, "earlier@x.test")).isFalse()
        assertThat(routines.find(tenantId, RoutineKind.WEEKLY_BRIEFING)).isNull()

        assertThat(upgrade(subscribed).maybeEnable(tenant, " current@x.TEST ")).isTrue()
        assertThat(routines.find(tenantId, RoutineKind.WEEKLY_BRIEFING)!!.recipient).isEqualTo("current@x.test")
    }

    @Test
    fun `switched on again in the app after an upgrade's row was switched off, the row is the app's`() {
        val (tenantId, _) = runFixtureScan("upgrade-then-app")
        val tenant = tenants.find(tenantId)!!
        val switch = RoutineSwitch(props, routines, scanJobs, subscribed)
        assertThat(upgrade(subscribed).maybeEnable(tenant, "admin@x.test")).isTrue()
        assertThat(routines.find(tenantId, RoutineKind.WEEKLY_BRIEFING)!!.via).isEqualTo(RoutineVia.UPGRADE)

        switch.set(tenant, RoutineKind.WEEKLY_BRIEFING, false, "admin@x.test")
        assertThat(routines.find(tenantId, RoutineKind.WEEKLY_BRIEFING)!!.via).describedAs("an off keeps how it came on").isEqualTo(RoutineVia.UPGRADE)

        switch.set(tenant, RoutineKind.WEEKLY_BRIEFING, true, "admin@x.test")
        val row = routines.find(tenantId, RoutineKind.WEEKLY_BRIEFING)!!
        assertThat(row.enabled).isTrue()
        assertThat(row.via).isEqualTo(RoutineVia.APP)
    }

    @Test
    fun `an explicit off wins`() {
        val (tenantId, _) = runFixtureScan("upgrade-off")
        routines.set(tenantId, RoutineKind.WEEKLY_BRIEFING, false, "admin@x.test", "admin@x.test", Instant.now())

        assertThat(upgrade(subscribed).maybeEnable(tenants.find(tenantId)!!, "admin@x.test")).isFalse()

        assertThat(routines.find(tenantId, RoutineKind.WEEKLY_BRIEFING)!!.enabled).isFalse()
    }

    @Test
    fun `billing off switches nothing on`() {
        val (tenantId, _) = runFixtureScan("upgrade-billing-off")

        assertThat(upgrade(Entitlement.EVERYONE).maybeEnable(tenants.find(tenantId)!!, "admin@x.test")).isFalse()

        assertThat(routines.find(tenantId, RoutineKind.WEEKLY_BRIEFING)).isNull()
    }

    @Test
    fun `without the admin's address nothing is switched on`() {
        val (tenantId, _) = runFixtureScan("upgrade-no-email")

        assertThat(upgrade(subscribed).maybeEnable(tenants.find(tenantId)!!, null)).isFalse()
        assertThat(upgrade(subscribed).maybeEnable(tenants.find(tenantId)!!, "  ")).isFalse()

        assertThat(routines.find(tenantId, RoutineKind.WEEKLY_BRIEFING)).isNull()
    }

    @Test
    fun `a failure is swallowed, not thrown`() {
        val (tenantId, _) = runFixtureScan("upgrade-throws")
        val broken = object : Entitlement {
            override fun isPaid(tenant: Tenant) = true
            override fun paidBySubscription(tenant: Tenant): Boolean = error("boom")
        }

        assertThat(upgrade(broken).maybeEnable(tenants.find(tenantId)!!, "admin@x.test")).isFalse()
    }

    @Test
    fun `an existing row ends the question before billing is consulted`() {
        val (tenantId, _) = runFixtureScan("upgrade-cheap")
        routines.set(tenantId, RoutineKind.WEEKLY_BRIEFING, false, "admin@x.test", "admin@x.test", Instant.now())
        var asked = 0
        val counting = object : Entitlement {
            override fun isPaid(tenant: Tenant) = true
            override fun paidBySubscription(tenant: Tenant): Boolean { asked++; return true }
        }

        assertThat(upgrade(counting).maybeEnable(tenants.find(tenantId)!!, "admin@x.test")).isFalse()

        assertThat(asked).isZero()
    }

    @Autowired lateinit var composer: BriefingComposer
    @Autowired lateinit var messages: com.licencereclaim.persistence.AgentMessageRepository

    private fun composed(tenantId: java.util.UUID, jobId: java.util.UUID, kind: RoutineKind, period: String, sample: Boolean = false): String {
        val tenant = tenants.find(tenantId)!!
        val id = (composer.compose(tenant, scanJobs.find(tenantId, jobId)!!, kind, period, "admin@x.test", sample) as ComposeResult.Queued).id
        val text = jdbc.sql("select rendered_text from agent_message where id = ?").param(id).query(String::class.java).single()
        if (!sample) messages.markSent(id, "ses-$period")
        return text
    }

    private fun line(domain: String) = "You're getting this because the weekly briefing came on with your subscription for $domain."

    @Test
    fun `the first weekly after an upgrade says why it came, the second does not`() {
        val (tenantId, jobId) = runFixtureScan("upgrade-why")
        val domain = tenants.find(tenantId)!!.primaryDomain
        assertThat(upgrade(subscribed).maybeEnable(tenants.find(tenantId)!!, "admin@x.test")).isTrue()

        assertThat(composed(tenantId, jobId, RoutineKind.WEEKLY_BRIEFING, "2026-W45")).contains(line(domain))
        assertThat(composed(tenantId, jobId, RoutineKind.WEEKLY_BRIEFING, "2026-W46")).doesNotContain("came on with your subscription")
    }

    @Test
    fun `an app-enabled weekly, the sample and a changes email never say it`() {
        val (tenantId, jobId) = runFixtureScan("upgrade-never")
        routines.set(tenantId, RoutineKind.WEEKLY_BRIEFING, true, "admin@x.test", "admin@x.test", Instant.now())
        assertThat(composed(tenantId, jobId, RoutineKind.WEEKLY_BRIEFING, "2026-W45")).doesNotContain("came on with your subscription")

        val (upTenant, upJob) = runFixtureScan("upgrade-never2")
        assertThat(upgrade(subscribed).maybeEnable(tenants.find(upTenant)!!, "admin@x.test")).isTrue()
        assertThat(composed(upTenant, upJob, RoutineKind.WEEKLY_BRIEFING, "sample", sample = true)).doesNotContain("came on with your subscription")
        assertThat(composed(upTenant, upJob, RoutineKind.CHANGES, "job-$upJob")).doesNotContain("came on with your subscription")
    }
}
