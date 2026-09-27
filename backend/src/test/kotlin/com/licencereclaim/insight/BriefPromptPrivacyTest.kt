package com.licencereclaim.insight

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.ScanOrchestrator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.util.UUID

/** Everything sent to Bedrock for the 312-seat fixture holds no personal data (spec §3.1). */
class BriefPromptPrivacyTest(
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val loader: BriefInputsLoader,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {

    @Test
    fun `the Bedrock request carries no email, Google id, org unit or seat id`() {
        val t = tenants.create("C-privacy", "privacy.test")
        val job = orchestrator.runNow(t.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val facts = BriefFactsBuilder.build(loader.load(tenants.find(t.id)!!, jobs.find(t.id, job.id)!!))
        val sent = BriefPrompt.SYSTEM + BriefPrompt.userMessage(facts)

        assertThat(facts.actions).describedAs("guard: the fixture must produce a non-empty brief").isNotEmpty
        val seats = jdbc.sql("select id, google_user_id, primary_email, org_unit_path from seat where tenant_id = ?")
            .param(t.id).query { rs, _ -> listOf(rs.getObject("id", UUID::class.java).toString(), rs.getString(2), rs.getString(3), rs.getString(4)) }
            .list()
        assertThat(seats).hasSizeGreaterThan(300)
        // Six characters or more: a short token (say a two-digit Google id) could collide with a
        // legitimate figure like "12" without being a leak.
        val forbidden = seats.flatten().filter { it.length >= 6 }.toSet()
        forbidden.forEach { assertThat(sent).describedAs("leaked: $it").doesNotContain(it) }
        assertThat(sent).doesNotContainPattern("[^\\s@\"]+@[^\\s@\"]+\\.[a-z]+")
    }
}
