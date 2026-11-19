package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/** The two per-endpoint reads the admin log's evidence view uses (ruling 218). */
class EvidenceRepositoryTest(
    @Autowired val evidence: EvidenceRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
) : PostgresTestBase() {
    private val suspend = "activities.list admin SUSPEND_USER"

    @Test
    fun `endpointsLike matches the prefix literally, in this tenant's job only`() {
        val t = tenants.create("C-ev-1", "ev-1.test").id
        val j = jobs.create(t, 90).id
        val other = tenants.create("C-ev-2", "ev-2.test").id
        val otherJob = jobs.create(other, 90).id
        evidence.record(t, j, "reports", suspend, "{}", "{}", 200)
        evidence.record(t, j, "reports", suspend, "{}", "{}", 200)
        evidence.record(t, j, "reports", "activities.list admin SUSPENDXUSER", "{}", "{}", 200)
        evidence.record(t, j, "reports", "activities.list login", "{}", "{}", 200)
        evidence.record(other, otherJob, "reports", "activities.list admin DELETE_USER", "{}", "{}", 200)

        assertThat(evidence.endpointsLike(t, j, "activities.list admin "))
            .containsExactlyInAnyOrder(suspend, "activities.list admin SUSPENDXUSER")
        // '_' is a LIKE wildcard; the prefix match must not treat it as one.
        assertThat(evidence.endpointsLike(t, j, "activities.list admin SUSPEND_")).containsExactly(suspend)
        assertThat(evidence.endpointsLike(other, j, "activities.list admin ")).isEmpty()
        assertThat(evidence.endpointsLike(t, otherJob, "activities.list admin ")).isEmpty()
    }

    @Test
    fun `forEndpoint returns one endpoint's rows of this tenant's job, in the order all uses`() {
        val t = tenants.create("C-ev-3", "ev-3.test").id
        val j = jobs.create(t, 90).id
        val other = tenants.create("C-ev-4", "ev-4.test").id
        val otherJob = jobs.create(other, 90).id
        evidence.record(t, j, "reports", suspend, "{}", """{"page":1}""", 200)
        evidence.record(t, j, "reports", "activities.list admin SUSPENDXUSER", "{}", "{}", 200)
        evidence.record(t, j, "reports", "$suspend ", "{}", "{}", 200)
        evidence.record(t, j, "reports", suspend, "{}", """{"page":2}""", 200)
        evidence.record(other, otherJob, "reports", suspend, "{}", "{}", 200)

        val rows = evidence.forEndpoint(t, j, suspend)
        assertThat(rows.map { it.endpoint }).containsOnly(suspend)
        assertThat(rows).containsExactlyElementsOf(evidence.all(t, j).filter { it.endpoint == suspend })
        assertThat(rows).hasSize(2)
        assertThat(evidence.forEndpoint(t, otherJob, suspend)).isEmpty()
        assertThat(evidence.forEndpoint(other, j, suspend)).isEmpty()
    }
}
