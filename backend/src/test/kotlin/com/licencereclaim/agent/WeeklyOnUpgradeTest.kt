package com.licencereclaim.agent

import com.licencereclaim.billing.Entitlement
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.persistence.ScanJobRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant

/** Spec 2026-11-07 §1.1: the weekly briefing comes on once, at the first paid subscription, never over an explicit off. */
class WeeklyOnUpgradeTest : AgentTestBase() {
    @Autowired lateinit var props: AgentProperties
    @Autowired lateinit var routines: AgentRoutineRepository
    @Autowired lateinit var scanJobs: ScanJobRepository

    private val subscribed = object : Entitlement {
        override fun isPaid(tenant: com.licencereclaim.persistence.Tenant) = true
        override fun paidBySubscription(tenant: com.licencereclaim.persistence.Tenant) = true
    }

    private fun upgrade(entitlement: Entitlement) =
        WeeklyOnUpgrade(props, entitlement, RoutineSwitch(props, routines, scanJobs, entitlement))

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
            override fun isPaid(tenant: com.licencereclaim.persistence.Tenant) = true
            override fun paidBySubscription(tenant: com.licencereclaim.persistence.Tenant): Boolean = error("boom")
        }

        assertThat(upgrade(broken).maybeEnable(tenants.find(tenantId)!!, "admin@x.test")).isFalse()
    }
}
