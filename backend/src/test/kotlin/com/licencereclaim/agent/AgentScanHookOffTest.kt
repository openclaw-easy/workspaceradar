package com.licencereclaim.agent

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.persistence.FindingRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

class AgentScanHookOffTest : ApiTestBase() {
    @Autowired lateinit var findings: FindingRepository
    @Autowired lateinit var sweep: HookRecoverySweep

    @Test
    fun `with the agent off nothing is written`() {
        val (tenantId, jobId) = runFixtureScan("off")
        assertThat(findings.open(tenantId)).isEmpty()
        // Ruling 570: nor is the marker that the hook reconciled the scan.
        assertThat(jobs.find(tenantId, jobId)!!.agentReconciledAt).isNull()
        // Ruling 571: and the recovery sweep does nothing, however long ago the scan finished.
        jdbc.sql("update scan_job set finished_at = now() - interval '1 day' where id = ?").param(jobId).update()
        assertThat(sweep.recover()).isEmpty()
        assertThat(jobs.find(tenantId, jobId)!!.agentReconciledAt).isNull()
    }
}
