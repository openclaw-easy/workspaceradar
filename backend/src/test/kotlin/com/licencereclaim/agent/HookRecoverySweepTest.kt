package com.licencereclaim.agent

import com.licencereclaim.persistence.ScanJob
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.util.UUID

/** Ruling 571: a latest finished scan whose hook never committed is reconciled again by the sweep, and nothing else is. */
class HookRecoverySweepTest : AgentTestBase() {
    @Autowired lateinit var sweep: HookRecoverySweep
    @Autowired lateinit var hook: AgentScanHook

    private fun marker(t: UUID, j: UUID) = jobs.find(t, j)!!.agentReconciledAt

    /** A fixture scan as if its hook had failed: no marker, finished [minutesAgo]. */
    private fun unreconciled(tag: String, minutesAgo: Int): Pair<UUID, UUID> {
        val (t, j) = runFixtureScan(tag)
        jdbc.sql("update scan_job set agent_reconciled_at = null, finished_at = now() - make_interval(mins => ?) where id = ?").params(minutesAgo, j).update()
        return t to j
    }

    @Test
    fun `a latest scan whose hook failed is marked by the sweep, one finished under five minutes ago is left alone`() {
        val (old, oldJob) = unreconciled("sweep-old", minutesAgo = 10)
        val (recent, recentJob) = unreconciled("sweep-recent", minutesAgo = 2)
        assertThat(sweep.recover()).contains(oldJob).doesNotContain(recentJob)
        assertThat(marker(old, oldJob)).isNotNull()
        assertThat(marker(recent, recentJob)).isNull()
        assertThat(sweep.recover()).describedAs("a marked scan is not run again").doesNotContain(oldJob)
    }

    @Test
    fun `a tenant with a scan in flight is left alone, and so is an older scan behind a newer finished one`() {
        val (busy, busyJob) = unreconciled("sweep-busy", minutesAgo = 10)
        val inFlight = jobs.create(busy, 90)
        val (older, olderJob) = unreconciled("sweep-older", minutesAgo = 60)
        // A newer finished scan, marked: the older one is never reconciled after it.
        val newer = jobs.create(older, 90)
        jdbc.sql("update scan_job set status = 'COMPLETE', finished_at = now() - interval '6 minutes', agent_reconciled_at = now() where id = ?").param(newer.id).update()
        val ran = sweep.recover()
        assertThat(ran).doesNotContain(busyJob, inFlight.id, olderJob, newer.id)
        assertThat(marker(busy, busyJob)).isNull()
        assertThat(marker(busy, inFlight.id)).isNull()
        assertThat(marker(older, olderJob)).isNull()
    }

    @Test
    fun `a recovery of a scan that is no longer the latest writes nothing`() {
        val (t, olderJob) = unreconciled("sweep-superseded", minutesAgo = 60)
        val before = findings.open(t).map { it.id to it.lastScanJobId }
        val newer = jobs.create(t, 90)
        jdbc.sql("update scan_job set status = 'COMPLETE', finished_at = now() - interval '6 minutes', agent_reconciled_at = now() where id = ?").param(newer.id).update()
        assertThat(hook.recover(t, jobs.find(t, olderJob)!!)).isNull()
        assertThat(marker(t, olderJob)).isNull()
        assertThat(findings.open(t).map { it.id to it.lastScanJobId }).isEqualTo(before)
    }

    @Autowired lateinit var findings: com.licencereclaim.persistence.FindingRepository

    @Test
    fun `one tenant's failure never stops the others`() {
        val (bad, badJob) = unreconciled("sweep-bad", minutesAgo = 10)
        val (good, goodJob) = unreconciled("sweep-good", minutesAgo = 10)
        val throwing = object : HookRecoverySweep(agentProps(), jobs, hook) {
            override fun recoverOne(job: ScanJob): Boolean = if (job.tenantId == bad) throw IllegalStateException("boom") else super.recoverOne(job)
        }
        assertThat(throwing.recover()).contains(goodJob).doesNotContain(badJob)
        assertThat(marker(good, goodJob)).isNotNull()
        assertThat(marker(bad, badJob)).isNull()
    }

    @Autowired lateinit var props: AgentProperties
    private fun agentProps() = props
}
