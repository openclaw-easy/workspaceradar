package com.licencereclaim.persistence

import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.agent.BriefingFixtures
import com.licencereclaim.agent.RoutineKind
import com.licencereclaim.agent.RoutineVia
import com.licencereclaim.insight.WrittenBy
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.util.UUID

class AgentStep3aRepositoryTest : AgentTestBase() {
    @Autowired lateinit var routines: AgentRoutineRepository
    @Autowired lateinit var messages: AgentMessageRepository

    private val now = Instant.parse("2026-11-07T08:00:00Z")

    private fun tenant(tag: String) = tenants.create("C-s3a-$tag", "$tag.s3a.test")

    private fun enqueue(
        t: Tenant, period: String, kind: RoutineKind = RoutineKind.WEEKLY_BRIEFING, sample: Boolean = false,
        id: UUID = UUID.randomUUID(), batch: List<UUID> = emptyList(),
    ): UUID? = messages.enqueue(
        t.id, kind, period, null, "admin@${t.primaryDomain}", "<${UUID.randomUUID()}@workspaceradar.test>",
        "Subject $period", BriefingFixtures.priced(), "plain", "<p>html</p>", WrittenBy.TEMPLATE, emptyList(), sample,
        id = id, batchProposalIds = batch,
    )

    @Test
    fun `enableIfAbsent inserts once and never touches an existing row`() {
        val a = tenant("eia")
        assertThat(routines.enableIfAbsent(a.id, RoutineKind.WEEKLY_BRIEFING, "x@a.test", null, now, RoutineVia.UPGRADE)).isTrue()
        val row = routines.find(a.id, RoutineKind.WEEKLY_BRIEFING)!!
        assertThat(row.via).isEqualTo(RoutineVia.UPGRADE); assertThat(row.enabled).isTrue()
        assertThat(routines.enableIfAbsent(a.id, RoutineKind.WEEKLY_BRIEFING, "y@a.test", null, now, RoutineVia.UPGRADE)).isFalse()

        val b = tenant("eib")
        routines.set(b.id, RoutineKind.WEEKLY_BRIEFING, false, "x@b.test", "x@b.test", now)
        assertThat(routines.enableIfAbsent(b.id, RoutineKind.WEEKLY_BRIEFING, "x@b.test", null, now, RoutineVia.UPGRADE)).isFalse()
        val off = routines.find(b.id, RoutineKind.WEEKLY_BRIEFING)!!
        assertThat(off.enabled).isFalse(); assertThat(off.via).isEqualTo(RoutineVia.APP)
    }

    @Test
    fun `set keeps APP as the via and never overwrites an UPGRADE row's via`() {
        val a = tenant("via")
        routines.set(a.id, RoutineKind.CHANGES, true, "x@a.test", "x@a.test", now)
        assertThat(routines.find(a.id, RoutineKind.CHANGES)!!.via).isEqualTo(RoutineVia.APP)
        routines.enableIfAbsent(a.id, RoutineKind.WEEKLY_BRIEFING, "x@a.test", null, now, RoutineVia.UPGRADE)
        routines.set(a.id, RoutineKind.WEEKLY_BRIEFING, false, "x@a.test", "x@a.test", now)
        assertThat(routines.find(a.id, RoutineKind.WEEKLY_BRIEFING)!!.via).isEqualTo(RoutineVia.UPGRADE)
    }

    @Test
    fun `enqueue with a fixed id and a batch`() {
        val t = tenant("enq")
        val fixed = UUID.randomUUID(); val p1 = UUID.randomUUID(); val p2 = UUID.randomUUID()
        assertThat(enqueue(t, "2026-W45", id = fixed, batch = listOf(p1, p2))).isEqualTo(fixed)
        assertThat(messages.find(t.id, fixed)!!.batchProposalIds).containsExactly(p1, p2)
        assertThat(messages.findById(fixed)!!.tenantId).isEqualTo(t.id)
        assertThat(messages.findById(UUID.randomUUID())).isNull()
        val plain = enqueue(t, "2026-W46")!!
        assertThat(messages.find(t.id, plain)!!.batchProposalIds).isEmpty()
    }

    @Test
    fun `markSent stores the SES message id`() {
        val t = tenant("ms")
        val id = enqueue(t, "2026-W45")!!; val id2 = enqueue(t, "2026-W46")!!
        messages.markSent(id, "0102abc"); messages.markSent(id2, null)
        assertThat(messages.find(t.id, id)!!.sentMessageId).isEqualTo("<0102abc@eu-west-1.amazonses.com>")
        assertThat(messages.find(t.id, id2)!!.sentMessageId).isNull()
    }

    @Test
    fun `lastBriefingSentAt ignores the sample, the paused notice and other routines`() {
        val t = tenant("lb")
        assertThat(messages.lastBriefingSentAt(t.id)).isNull()
        val sample = enqueue(t, "sample", sample = true)!!
        val paused = enqueue(t, "paused|2026-W40")!!
        val changes = enqueue(t, "2026-W41", kind = RoutineKind.CHANGES)!!
        val real = enqueue(t, "2026-W42")!!
        listOf(sample, paused, changes, real).forEach { messages.markSent(it, "p") }
        jdbc.sql("update agent_message set sent_at = ? where id = ?").params(java.sql.Timestamp.from(now.plusSeconds(500)), sample).update()
        jdbc.sql("update agent_message set sent_at = ? where id = ?").params(java.sql.Timestamp.from(now.plusSeconds(400)), paused).update()
        jdbc.sql("update agent_message set sent_at = ? where id = ?").params(java.sql.Timestamp.from(now.plusSeconds(300)), changes).update()
        jdbc.sql("update agent_message set sent_at = ? where id = ?").params(java.sql.Timestamp.from(now), real).update()
        assertThat(messages.lastBriefingSentAt(t.id)).isEqualTo(now)
    }

    @Test
    fun `lastBriefingQueuedAt is the compose time of the latest real weekly that went out`() {
        val t = tenant("lq")
        assertThat(messages.lastBriefingQueuedAt(t.id)).isNull()
        fun at(period: String, created: Instant, sample: Boolean = false, kind: RoutineKind = RoutineKind.WEEKLY_BRIEFING) = messages.enqueue(
            t.id, kind, period, null, "admin@${t.primaryDomain}", "<${UUID.randomUUID()}@workspaceradar.test>",
            "Subject $period", BriefingFixtures.priced(), "plain", "<p>html</p>", WrittenBy.TEMPLATE, emptyList(), sample, createdAt = created,
        )!!
        val sent = at("2026-W42", now)
        val later = listOf(
            at("sample", now.plusSeconds(100), sample = true), at("paused|2026-W43", now.plusSeconds(200)),
            at("2026-W43", now.plusSeconds(300), kind = RoutineKind.CHANGES),
        )
        (later + sent).forEach { messages.markSent(it, "p") }
        // Queued, not sent yet: not the previous briefing.
        at("2026-W44", now.plusSeconds(400))
        // Sent long after it was composed: the compose time is what counts.
        jdbc.sql("update agent_message set sent_at = ? where id = ?").params(java.sql.Timestamp.from(now.plusSeconds(3600)), sent).update()
        assertThat(messages.lastBriefingQueuedAt(t.id)).isEqualTo(now)
        // Without a time given, the row is stamped by the database.
        assertThat(messages.find(t.id, enqueue(t, "2026-W50")!!)!!.createdAt).isNotNull()
    }

    @Test
    fun `markProfileAnswered round-trips through tenants find`() {
        val t = tenant("pa")
        assertThat(tenants.find(t.id)!!.profileAnsweredAt).isNull()
        tenants.markProfileAnswered(t.id, now)
        assertThat(tenants.find(t.id)!!.profileAnsweredAt).isEqualTo(now)
    }
}
