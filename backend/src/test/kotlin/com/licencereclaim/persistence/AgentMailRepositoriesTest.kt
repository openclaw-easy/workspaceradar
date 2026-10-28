package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.agent.BriefingFacts
import com.licencereclaim.agent.BriefingFixtures
import com.licencereclaim.agent.BriefingPart
import com.licencereclaim.agent.BriefingText
import com.licencereclaim.agent.RoutineKind
import com.licencereclaim.insight.WrittenBy
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Duration
import java.time.Instant
import java.util.UUID

class AgentMailRepositoriesTest : PostgresTestBase() {
    @Autowired lateinit var tenants: TenantRepository
    @Autowired lateinit var jobs: ScanJobRepository
    @Autowired lateinit var routines: AgentRoutineRepository
    @Autowired lateinit var messages: AgentMessageRepository
    @Autowired lateinit var briefings: AgentBriefingRepository
    @Autowired lateinit var jdbc: JdbcClient

    private val now = Instant.parse("2026-10-28T08:00:00Z")

    private fun tenant(tag: String) = tenants.create("C-$tag", "$tag.test")

    private fun enqueue(t: Tenant, period: String, recipient: String = "admin@${t.primaryDomain}", facts: BriefingFacts = BriefingFixtures.priced(), job: UUID? = jobs.create(t.id, 90).id): UUID? =
        messages.enqueue(
            t.id, RoutineKind.WEEKLY_BRIEFING, period, job, recipient, "<${UUID.randomUUID()}@workspaceradar.test>",
            "Subject $period", facts, "plain body", "<p>html body</p>", WrittenBy.TEMPLATE, listOf(UUID.randomUUID()), false,
        )

    private fun claim(retryAfter: Duration = Duration.ofMinutes(30)) =
        messages.claimDue(10, maxAttempts = 8, maxAge = Duration.ofDays(7), retryAfter = retryAfter)

    @Test
    fun `routines upsert, keep the recipient when disabled, and enabledOfKind spans tenants`() {
        val a = tenant("ra"); val b = tenant("rb")
        routines.set(a.id, RoutineKind.WEEKLY_BRIEFING, true, "x@a.test", "x@a.test", now)
        routines.set(b.id, RoutineKind.WEEKLY_BRIEFING, true, "y@b.test", "y@b.test", now)
        routines.set(b.id, RoutineKind.CHANGES, true, "y@b.test", "y@b.test", now)
        assertThat(routines.enabledOfKind(RoutineKind.WEEKLY_BRIEFING).map { it.tenantId }).containsExactlyInAnyOrder(a.id, b.id)
        // Postgres orders uuids as unsigned bytes, i.e. by their lowercase hex text; compare the same way.
        assertThat(routines.enabledOfKind(RoutineKind.WEEKLY_BRIEFING).map { it.tenantId.toString() }).isSorted()
        assertThat(routines.enabledOfKind(RoutineKind.RENEWAL_COUNTDOWN)).isEmpty()

        routines.set(a.id, RoutineKind.WEEKLY_BRIEFING, false, "x@a.test", "x@a.test", now.plusSeconds(10))
        val off = routines.find(a.id, RoutineKind.WEEKLY_BRIEFING)!!
        assertThat(off.enabled).isFalse(); assertThat(off.recipient).isEqualTo("x@a.test")
        assertThat(off.enabledAt).isEqualTo(now)
        assertThat(routines.enabledOfKind(RoutineKind.WEEKLY_BRIEFING).map { it.tenantId }).containsExactly(b.id)

        routines.set(a.id, RoutineKind.WEEKLY_BRIEFING, true, "x@a.test", "new@a.test", now.plusSeconds(20))
        val on = routines.find(a.id, RoutineKind.WEEKLY_BRIEFING)!!
        assertThat(on.enabled).isTrue(); assertThat(on.enabledBy).isEqualTo("new@a.test"); assertThat(on.enabledAt).isEqualTo(now.plusSeconds(20))
        assertThat(routines.list(a.id)).hasSize(1)
        assertThat(routines.list(b.id)).hasSize(2)
        assertThat(routines.find(a.id, RoutineKind.CHANGES)).isNull()
    }

    @Test
    fun `markRun records the period and time`() {
        val t = tenant("run")
        routines.set(t.id, RoutineKind.WEEKLY_BRIEFING, true, "x@run.test", "x@run.test", now)
        routines.markRun(t.id, RoutineKind.WEEKLY_BRIEFING, "2026-W44", now.plusSeconds(5))
        val r = routines.find(t.id, RoutineKind.WEEKLY_BRIEFING)!!
        assertThat(r.lastPeriod).isEqualTo("2026-W44"); assertThat(r.lastRunAt).isEqualTo(now.plusSeconds(5))
    }

    @Test
    fun `disableAllFor touches only that recipient's enabled rows in that tenant`() {
        val a = tenant("da"); val b = tenant("db")
        routines.set(a.id, RoutineKind.WEEKLY_BRIEFING, true, "gone@a.test", "gone@a.test", now)
        routines.set(a.id, RoutineKind.CHANGES, true, "gone@a.test", "gone@a.test", now)
        routines.set(a.id, RoutineKind.RENEWAL_COUNTDOWN, true, "other@a.test", "other@a.test", now)
        routines.set(b.id, RoutineKind.WEEKLY_BRIEFING, true, "gone@a.test", "gone@a.test", now)

        assertThat(routines.disableAllFor(a.id, "Gone@A.test")).describedAs("case is ignored").isEqualTo(2)
        assertThat(routines.list(a.id).associate { it.kind to it.enabled })
            .containsEntry(RoutineKind.WEEKLY_BRIEFING, false).containsEntry(RoutineKind.CHANGES, false)
            .containsEntry(RoutineKind.RENEWAL_COUNTDOWN, true)
        assertThat(routines.find(b.id, RoutineKind.WEEKLY_BRIEFING)!!.enabled).isTrue()
        assertThat(routines.disableAllFor(a.id, "gone@a.test")).isZero()
    }

    @Test
    fun `enqueue stores the facts and returns null for the same period a second time`() {
        val t = tenant("enq")
        val facts = BriefingFixtures.everything()
        val id = enqueue(t, "2026-W44", facts = facts)
        assertThat(id).isNotNull()
        assertThat(enqueue(t, "2026-W44")).isNull()
        assertThat(enqueue(t, "2026-W45")).isNotNull()
        assertThat(jdbc.sql("select count(*) from agent_message where tenant_id = ?").param(t.id).query(Int::class.java).single()).isEqualTo(2)
        // The facts jsonb round-trips through the app's mapper (LocalDate and enums included).
        assertThat(messages.parseFacts(messages.find(t.id, id!!)!!)).isEqualTo(facts)
        // The same period for another tenant is a different message.
        assertThat(enqueue(tenant("enq2"), "2026-W44")).isNotNull()
    }

    @Test
    fun `claimDue claims once and not again within the back-off`() {
        val t = tenant("claim")
        val id = enqueue(t, "2026-W44")!!
        val first = claim()
        assertThat(first.map { it.id }).containsExactly(id)
        assertThat(first.single().attempts).isEqualTo(1)
        assertThat(claim()).isEmpty()
        jdbc.sql("update agent_message set last_attempt_at = now() - interval '31 minutes' where id = ?").param(id).update()
        assertThat(claim().single().attempts).isEqualTo(2)
    }

    /** Ported from the change digest's outbox (2026-10-25 audit): attempts spread over days, not the first hours of an outage. */
    @Test
    fun `the wait between attempts doubles after each failure`() {
        val id = enqueue(tenant("backoff"), "2026-W44")!!
        fun minutesAgo(m: Long) = jdbc.sql("update agent_message set last_attempt_at = now() - (? * interval '1 minute') where id = ?").params(m, id).update()
        assertThat(claim().map { it.id }).describedAs("first attempt: due at once").contains(id)
        minutesAgo(29); assertThat(claim().map { it.id }).describedAs("second attempt waits 30 minutes").doesNotContain(id)
        minutesAgo(31); assertThat(claim().map { it.id }).contains(id)
        minutesAgo(31); assertThat(claim().map { it.id }).describedAs("third attempt waits an hour").doesNotContain(id)
        minutesAgo(61); assertThat(claim().map { it.id }).contains(id)
        minutesAgo(61); assertThat(claim().map { it.id }).describedAs("fourth attempt waits two hours").doesNotContain(id)
        minutesAgo(121); assertThat(claim().map { it.id }).contains(id)
    }

    @Test
    fun `claimDue skips sent, exhausted, skipped and too-old rows`() {
        val t = tenant("skip")
        val sent = enqueue(t, "p1")!!; val skipped = enqueue(t, "p2")!!; val old = enqueue(t, "p3")!!; val live = enqueue(t, "p4")!!
        val exhausted = enqueue(t, "p5")!!
        jdbc.sql("update agent_message set attempts = 8 where id = ?").param(exhausted).update()
        messages.markSent(sent, "prov-1")
        messages.markSkipped(skipped, "recipient opted out")
        jdbc.sql("update agent_message set created_at = now() - interval '8 days' where id = ?").param(old).update()
        assertThat(claim().map { it.id }).containsExactly(live)
        assertThat(jdbc.sql("select last_error from agent_message where id = ?").param(skipped).query(String::class.java).single()).isEqualTo("recipient opted out")
    }

    @Test
    fun `markFailed records the error truncated, and markSent clears it`() {
        val t = tenant("fail")
        val id = enqueue(t, "p1")!!
        messages.markFailed(id, "x".repeat(900))
        assertThat(messages.find(t.id, id)!!.lastError).hasSize(500)
        messages.markSent(id, "prov")
        val m = messages.find(t.id, id)!!
        assertThat(m.lastError).isNull(); assertThat(m.sentAt).isNotNull()
    }

    @Test
    fun `lastSentAt is null until markSent and is per tenant and kind`() {
        val t = tenant("last"); val other = tenant("last2")
        val id = enqueue(t, "p1")!!
        enqueue(other, "p1")
        assertThat(messages.lastSentAt(t.id, RoutineKind.WEEKLY_BRIEFING)).isNull()
        messages.markSent(id, null)
        assertThat(messages.lastSentAt(t.id, RoutineKind.WEEKLY_BRIEFING)).isNotNull()
        assertThat(messages.lastSentAt(t.id, RoutineKind.CHANGES)).isNull()
        assertThat(messages.lastSentAt(other.id, RoutineKind.WEEKLY_BRIEFING)).isNull()
    }

    @Test
    fun `page lists newest first without bodies and find includes them, scoped to the tenant`() {
        val t = tenant("page"); val other = tenant("page2")
        val older = enqueue(t, "p1")!!; val newer = enqueue(t, "p2")!!
        jdbc.sql("update agent_message set created_at = now() - interval '1 day' where id = ?").param(older).update()
        enqueue(other, "p1")

        val page = messages.page(t.id, 0, 10)
        assertThat(page.map { it.id }).containsExactly(newer, older)
        assertThat(page).allSatisfy { assertThat(it.renderedText).isEmpty(); assertThat(it.renderedHtml).isEmpty() }
        assertThat(messages.page(t.id, 1, 1).map { it.id }).containsExactly(older)

        val full = messages.find(t.id, newer)!!
        assertThat(full.renderedText).isEqualTo("plain body"); assertThat(full.renderedHtml).isEqualTo("<p>html body</p>")
        assertThat(full.subject).isEqualTo("Subject p2"); assertThat(full.writtenBy).isEqualTo(WrittenBy.TEMPLATE)
        assertThat(full.proposalIds).hasSize(1)
        assertThat(messages.find(other.id, newer)).isNull()
    }

    @Test
    fun `pruneBodiesOlderThan blanks old bodies but keeps the row, and pruneOlderThan deletes`() {
        val t = tenant("prune")
        val old = enqueue(t, "p1")!!; val fresh = enqueue(t, "p2")!!
        jdbc.sql("update agent_message set created_at = now() - interval '40 days' where id = ?").param(old).update()
        assertThat(messages.pruneBodiesOlderThan(Duration.ofDays(30))).isEqualTo(1)
        val kept = messages.find(t.id, old)!!
        assertThat(kept.renderedText).isEmpty(); assertThat(kept.renderedHtml).isEmpty(); assertThat(kept.subject).isEqualTo("Subject p1")
        assertThat(messages.find(t.id, fresh)!!.renderedText).isEqualTo("plain body")
        assertThat(messages.pruneBodiesOlderThan(Duration.ofDays(30))).isZero()

        jdbc.sql("update agent_message set created_at = now() - interval '400 days' where id = ?").param(old).update()
        assertThat(messages.pruneOlderThan(Duration.ofDays(365))).isEqualTo(1)
        assertThat(messages.find(t.id, old)).isNull(); assertThat(messages.find(t.id, fresh)).isNotNull()
    }

    private fun stored(job: UUID, hash: String, by: WrittenBy, headline: String = "h", retry: Instant? = null) =
        StoredBriefing(job, hash, BriefingText(headline, mapOf(BriefingPart.NUMBER to "lead")), by, if (by == WrittenBy.AI) "model-x" else null, "v1", now, retry)

    @Test
    fun `briefing round-trips, is tenant scoped, and a template never replaces AI text for the same hash`() {
        val t = tenant("brief"); val other = tenant("brief2")
        val job = jobs.create(t.id, 90).id
        assertThat(briefings.find(t.id, job)).isNull()

        assertThat(briefings.save(t.id, stored(job, "h1", WrittenBy.AI, "ai"))).isTrue()
        val got = briefings.find(t.id, job)!!
        assertThat(got.text).isEqualTo(BriefingText("ai", mapOf(BriefingPart.NUMBER to "lead")))
        assertThat(got.writtenBy).isEqualTo(WrittenBy.AI); assertThat(got.model).isEqualTo("model-x"); assertThat(got.generatedAt).isEqualTo(now)
        assertThat(briefings.find(other.id, job)).isNull()

        assertThat(briefings.save(t.id, stored(job, "h1", WrittenBy.TEMPLATE, "tpl"))).isFalse()
        assertThat(briefings.find(t.id, job)!!.text.headline).isEqualTo("ai")

        // Different facts: the AI text describes stale figures, so the template replaces it.
        assertThat(briefings.save(t.id, stored(job, "h2", WrittenBy.TEMPLATE, "tpl2", now.plusSeconds(60)))).isTrue()
        val replaced = briefings.find(t.id, job)!!
        assertThat(replaced.text.headline).isEqualTo("tpl2"); assertThat(replaced.aiRetryAfter).isEqualTo(now.plusSeconds(60))
        // AI replaces template for the same hash.
        assertThat(briefings.save(t.id, stored(job, "h2", WrittenBy.AI, "ai2"))).isTrue()
        assertThat(briefings.find(t.id, job)!!.text.headline).isEqualTo("ai2")
    }
}
