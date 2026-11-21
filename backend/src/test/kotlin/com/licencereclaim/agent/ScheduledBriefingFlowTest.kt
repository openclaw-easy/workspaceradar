package com.licencereclaim.agent

import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.savings.SavingsLabels
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/** Scheduled actions spec §5.6 end to end: a waiting schedule reaches the weekly briefing, named only with names in email on, never the sample. */
class ScheduledBriefingFlowTest : ActionsTestBase() {
    @Autowired lateinit var composer: BriefingComposer
    @Autowired lateinit var proposals: ProposalRepository
    @Autowired lateinit var credentials: CredentialRepository

    private val day = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.UK)

    private fun staged(tag: String, names: Boolean): Pair<UUID, Proposal> {
        seedPrices()
        val admin = "admin@sched-brief-$tag.test"
        val tenant = tenants.create("C-sched-brief-$tag", "sched-brief-$tag.test")
        credentials.save(tenant.id, admin, "refresh-$tag", OAuthScopes.SENSITIVE)
        if (names) tenants.setNamesInEmail(tenant.id, true, admin)
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val seat = seatIdByEmailPrefix(tenant.id, "bs-dormant-0@")
        val p = proposals.openForSeat(tenant.id, seat).first { it.kind == ProposalKind.RELEASE_LICENCE }
        val t = tenants.find(tenant.id)!!
        val now = Instant.now()
        val s = ScheduleRules.schedule(ScheduleRules.today(t, now).plusDays(2), t, now)
        assertThat(proposals.approveScheduled(tenant.id, p.id, admin, DecisionChannel.APP, now, s, ScheduleRules.expiresAt(s))).isTrue()
        jdbc.sql("delete from agent_message where tenant_id = ?").param(tenant.id).update()
        return tenant.id to proposals.find(tenant.id, p.id)!!
    }

    private fun compose(t: UUID, sample: Boolean = false): String {
        composer.compose(tenants.find(t)!!, jobs.latestFinished(t)!!, RoutineKind.WEEKLY_BRIEFING, if (sample) "sample" else "2026-W48", "admin@x.test", sample)
        return jdbc.sql("select rendered_text from agent_message where tenant_id = ? order by created_at desc limit 1").param(t).query(String::class.java).single()
    }

    @Test
    fun `a release scheduled this week is coming up in the weekly, its address and SKU named only with names on`() {
        val (t, p) = staged("names", names = true)
        val date = p.schedule!!.scheduledFor.format(day)
        val address = seats.emails(t)[p.subjectId]!!
        val sku = results.skuNamesForTenant(t)[p.skuId] ?: p.skuId
        val text = compose(t)
        assertThat(text).contains("Coming up: 1 release scheduled this week, on $date.").contains("$address: $sku on $date")
        assertThat(writer.calls).isEmpty()

        val (u, q) = staged("nonames", names = false)
        val unnamed = compose(u)
        assertThat(unnamed).contains("Coming up: 1 release scheduled this week, on ${q.schedule!!.scheduledFor.format(day)}.")
            .doesNotContain(seats.emails(u)[q.subjectId]!!)
        assertThat(compose(u, sample = true)).describedAs("the sample never has it").doesNotContain("Coming up")
        assertThat(SavingsLabels.longDate).isNotNull()
    }
}
