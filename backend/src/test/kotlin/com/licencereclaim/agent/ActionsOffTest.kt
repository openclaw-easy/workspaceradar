package com.licencereclaim.agent

import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.write.FakeGoogleWorkspaceWriter
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ProposalRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.time.Instant

/** The agent on, actions off (the default): an approval is recorded and then left alone. */
@Import(FakeWriterConfig::class)
class ActionsOffTest : AgentTestBase() {
    @Autowired lateinit var proposals: ProposalRepository
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var writer: FakeGoogleWorkspaceWriter
    @Autowired lateinit var executor: ActionExecutor

    @Test
    fun `an approved proposal is left alone by a scan and by the executor, and Google sees no call`() {
        seedPrices()
        val tenant = tenants.create("C-off", "off.test")
        credentials.save(tenant.id, "admin@off.test", "refresh-off", OAuthScopes.SENSITIVE)
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val seat = seatIdByEmailPrefix(tenant.id, "bs-dormant-0@")
        val p = proposals.open(tenant.id, Instant.now(), FixtureDomain.TODAY).first { it.subjectId == seat && it.kind == ProposalKind.RELEASE_LICENCE }
        assertThat(proposals.decide(tenant.id, p.id, ProposalState.APPROVED, "admin@x.test", DecisionChannel.APP, null, null, Instant.now())).isTrue()

        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)

        assertThat(executor.runPending(tenant.id)).isEmpty()
        assertThat(executor.execute(tenants.find(tenant.id)!!, p.id)).isNull()
        assertThat(proposals.find(tenant.id, p.id)!!.state).isEqualTo(ProposalState.APPROVED)
        assertThat(writer.calls).isEmpty()
    }
}
