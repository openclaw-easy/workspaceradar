package com.licencereclaim.agent

import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ProposalRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** The weekly briefing's signed confirm links, with actions on. */
class ConfirmLinksFlowTest : ActionsTestBase() {
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var routines: AgentRoutineRepository
    @Autowired lateinit var proposalsRepo: ProposalRepository
    @Autowired lateinit var composer: BriefingComposer
    @Autowired lateinit var decisions: ProposalDecisionService

    private val tokens = AgentTokens(AGENT_TEST_KEY)

    private fun weekly(tag: String, names: Boolean): UUID {
        seedPrices()
        val tenant = tenants.create("C-links-$tag", "links-$tag.test")
        credentials.save(tenant.id, "admin@links-$tag.test", "refresh-$tag", OAuthScopes.SENSITIVE)
        if (names) tenants.setNamesInEmail(tenant.id, true, "admin@links-$tag.test")
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        jdbc.sql("delete from agent_message where tenant_id = ?").param(tenant.id).update()
        val job = jobs.latestFinished(tenant.id)!!
        composer.compose(tenants.find(tenant.id)!!, job, RoutineKind.WEEKLY_BRIEFING, "2026-W45", "admin@links-$tag.test", sample = false)
        return tenant.id
    }

    private fun row(tenantId: UUID) =
        jdbc.sql("select * from agent_message where tenant_id = ?").param(tenantId).query().listOfRows().single()

    private fun tokensIn(text: String) = Regex("agent/a\\?t=([^\\s\"&]+)").findAll(text).map { URLDecoder.decode(it.groupValues[1], StandardCharsets.UTF_8) }.toList()

    @Test
    fun `names on - the weekly email carries confirm links whose token names this message`() {
        val tenantId = weekly("on", names = true)
        val r = row(tenantId)
        val found = tokensIn(r["rendered_text"] as String)
        assertThat(found).isNotEmpty()
        val open = proposalsRepo.open(tenantId, Instant.now(), FixtureDomain.TODAY).map { it.id }
        val claims = found.map { tokens.readLink(it)!! }
        val ones = claims.filter { it.target is LinkTarget.One }
        assertThat(ones).isNotEmpty()
        ones.forEach {
            assertThat(it.tenantId).isEqualTo(tenantId)
            assertThat(it.messageId).isEqualTo(r["id"])
            assertThat((it.target as LinkTarget.One).proposalId).isIn(open)
            assertThat(Duration.between(Instant.now().plus(AgentTokens.LINK_VALIDITY), it.expires).abs()).isLessThan(Duration.ofMinutes(1))
        }
        assertThat(r["rendered_text"] as String).contains("Nothing happens until you approve one.").contains("1. ")
    }

    @Test
    fun `names on, two or more open releases - the batch is frozen on the message`() {
        val tenantId = weekly("batch", names = true)
        val r = row(tenantId)
        @Suppress("UNCHECKED_CAST")
        val frozen = (r["batch_proposal_ids"] as java.sql.Array).array.let { (it as Array<UUID>).toList() }
        val releases = proposalsRepo.open(tenantId, Instant.now(), FixtureDomain.TODAY).filter { it.kind == ProposalKind.RELEASE_LICENCE }
        assertThat(releases.size).isGreaterThanOrEqualTo(2)
        assertThat(frozen).hasSize(minOf(releases.size, BriefingComposer.MAX_BATCH))
        assertThat(frozen).containsExactlyInAnyOrderElementsOf(releases.sortedByDescending { it.monthlyMinor ?: -1L }.take(BriefingComposer.MAX_BATCH).map { it.id })
        assertThat(releases.first { it.id == frozen.first() }.monthlyMinor ?: -1L).isEqualTo(releases.maxOf { it.monthlyMinor ?: -1L })
        val batch = tokensIn(r["rendered_text"] as String).map { tokens.readLink(it)!! }.single { it.target == LinkTarget.Batch }
        assertThat(batch.messageId).isEqualTo(r["id"])
        assertThat(r["rendered_text"] as String).containsPattern("Approve all \\d+ licence releases")
    }

    @Test
    fun `names off - no confirm link, no batch, the hint`() {
        val tenantId = weekly("off", names = false)
        val r = row(tenantId)
        assertThat(r["rendered_text"] as String).doesNotContain("agent/a?t=").contains("turn on names in email in Settings.")
        assertThat(r["rendered_html"] as String).doesNotContain("agent/a?t=")
        assertThat((r["batch_proposal_ids"] as java.sql.Array).array as Array<*>).isEmpty()
    }

    @Test
    fun `the sample never carries links`() {
        seedPrices()
        val tenant = tenants.create("C-links-sample", "links-sample.test")
        credentials.save(tenant.id, "admin@links-sample.test", "r", OAuthScopes.SENSITIVE)
        tenants.setNamesInEmail(tenant.id, true, "admin@links-sample.test")
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        jdbc.sql("delete from agent_message where tenant_id = ?").param(tenant.id).update()
        composer.compose(tenants.find(tenant.id)!!, jobs.latestFinished(tenant.id)!!, RoutineKind.WEEKLY_BRIEFING, "sample", "admin@links-sample.test", sample = true)
        val r = row(tenant.id)
        assertThat(r["rendered_text"] as String).doesNotContain("agent/a?t=").doesNotContain("turn on names")
    }

    @Test
    fun `an approval through a link is stored as SIGNED_LINK`() {
        seedPrices()
        val tenant = tenants.create("C-links-chan", "links-chan.test")
        credentials.save(tenant.id, "admin@links-chan.test", "r", OAuthScopes.SENSITIVE)
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val t = tenants.find(tenant.id)!!
        val open = proposalsRepo.open(tenant.id, Instant.now(), FixtureDomain.TODAY).filter { it.kind == ProposalKind.RELEASE_LICENCE }
        val (a, b, c) = open
        decisions.approve(t, a.id, "admin@links-chan.test", DecisionChannel.SIGNED_LINK)
        decisions.approveAll(t, listOf(b.id), "admin@links-chan.test", DecisionChannel.SIGNED_LINK)
        decisions.decide(t, c.id, ProposalDecision.DECLINE, null, 0, false, "admin@links-chan.test", DecisionChannel.SIGNED_LINK)
        listOf(a, b, c).forEach { assertThat(proposalsRepo.find(tenant.id, it.id)!!.decidedVia).isEqualTo(DecisionChannel.SIGNED_LINK) }
    }
}
