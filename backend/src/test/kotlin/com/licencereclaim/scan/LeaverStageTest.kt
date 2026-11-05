package com.licencereclaim.scan

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.google.UsageReport
import com.licencereclaim.google.UsageReportRow
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.JobNoLongerInFlightException
import com.licencereclaim.persistence.LeaverStorageRepository
import com.licencereclaim.persistence.ScanStatus
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Spec 2026-11-05 §5: the storage of accounts that cannot sign in, read apart from everything else, and unknown stays unknown. */
class LeaverStageTest : ApiTestBase() {
    @Autowired lateinit var storage: LeaverStorageRepository
    @Autowired lateinit var evidence: EvidenceRepository

    private val snapshot = FixtureDomain.SNAPSHOT_DATE

    /** An enabled, a suspended and an archived account, all licensed, in a domain the scan can read. */
    private fun domain(suspended: Boolean = true, archived: Boolean = true): FakeGoogleWorkspaceClient {
        val users = listOf(
            user("u-active"),
            user("u-suspended", suspended = suspended),
            user("u-archived", archived = archived),
        )
        val licences = users.map { LicenceAssignment(it.primaryEmail, "Google-Apps", FixtureDomain.SKU_STANDARD, FixtureDomain.SKU_STANDARD) }
        val usage = FixtureDomain.sampleDates.associateWith { users.map { u -> UsageReportRow(u.id, mapOf("accounts:last_login_time" to null)) } }
        return FakeGoogleWorkspaceClient(users, licences, usage)
    }

    private fun user(id: String, suspended: Boolean = false, archived: Boolean = false) =
        GoogleUser(id, "$id@fixture.example", suspended, archived, "/", Instant.parse("2020-01-01T00:00:00Z"), null)

    /** [domain], with the storage report answered by [report] and every request for it counted. */
    private class Storage(
        val domain: GoogleWorkspaceClient,
        val report: (LocalDate) -> UsageReport,
    ) : GoogleWorkspaceClient by domain {
        val requested = mutableListOf<Pair<LocalDate, List<String>>>()

        override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport {
            if ("accounts:used_quota_in_mb" !in parameters) return domain.getUserUsageReport(date, parameters)
            requested += date to parameters
            return report(date)
        }
    }

    private fun quota(vararg rows: Pair<String, String?>, on: LocalDate = snapshot, incomplete: Boolean = false) =
        UsageReport(on, rows.map { (id, mb) -> UsageReportRow(id, mapOf("accounts:used_quota_in_mb" to mb)) }, incomplete)

    private fun scan(tag: String, client: GoogleWorkspaceClient): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-leaver-$tag", "leaver-$tag.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        assertThat(job.status).isIn(ScanStatus.COMPLETE, ScanStatus.PARTIAL)
        return tenant.id to job.id
    }

    private fun stored(tenantId: UUID, jobId: UUID, prefix: String): Long? =
        storage.usedMbBySeat(tenantId, jobId)[seatIdByPrefix(tenantId, prefix)]

    private fun seatIdByPrefix(tenantId: UUID, prefix: String): UUID =
        seats.emails(tenantId).entries.single { it.value.startsWith(prefix) }.key

    @Test
    fun `a domain with no suspended or archived seat makes no call`() {
        val client = Storage(domain(suspended = false, archived = false)) { quota("u-active" to "5") }
        val (tenantId, jobId) = scan("none", client)
        assertThat(client.requested).isEmpty()
        assertThat(storage.usedMbBySeat(tenantId, jobId)).isEmpty()
    }

    @Test
    fun `one separate request for the storage alone, on the snapshot date, stored only for suspended and archived seats`() {
        val client = Storage(domain()) { quota("u-active" to "111", "u-suspended" to "2048", "u-archived" to "4096", on = it) }
        val (tenantId, jobId) = scan("read", client)

        assertThat(client.requested).containsExactly(snapshot to listOf("accounts:used_quota_in_mb"))
        assertThat(stored(tenantId, jobId, "u-suspended@")).isEqualTo(2048L)
        assertThat(stored(tenantId, jobId, "u-archived@")).isEqualTo(4096L)
        assertThat(storage.usedMbBySeat(tenantId, jobId)).hasSize(2)
        assertThat(storage.usedMbBySeat(tenantId, jobId)).doesNotContainKey(seatIdByPrefix(tenantId, "u-active@"))
        assertThat(jdbc.sql("select count(*) from seat_leaver_storage where scan_job_id = ? and report_date = ?").params(jobId, snapshot).query(Int::class.java).single()).isEqualTo(2)
    }

    @Test
    fun `only a suspended seat, or only an archived one, is reason enough to ask`() {
        val onlySuspended = Storage(domain(archived = false)) { quota("u-suspended" to "1", on = it) }
        scan("only-suspended", onlySuspended)
        assertThat(onlySuspended.requested).hasSize(1)

        val onlyArchived = Storage(domain(suspended = false)) { quota("u-archived" to "1", on = it) }
        scan("only-archived", onlyArchived)
        assertThat(onlyArchived.requested).hasSize(1)
    }

    @Test
    fun `the read is recorded as evidence`() {
        val client = Storage(domain()) { quota("u-suspended" to "2048", on = it) }
        val (tenantId, jobId) = scan("evidence", client)
        assertThat(evidence.all(tenantId, jobId).map { it.requestParams }).anyMatch { it.contains("accounts:used_quota_in_mb") && !it.contains("accounts:last_login_time") }
    }

    @Test
    fun `a partial report is never read, the stage steps back to the last complete day`() {
        val complete = snapshot.minusDays(2)
        val client = Storage(domain()) { date ->
            when {
                date.isAfter(complete) -> quota("u-suspended" to "999", "u-archived" to "999", on = date, incomplete = true)
                else -> quota("u-suspended" to "2048", on = date)
            }
        }
        val (tenantId, jobId) = scan("partial", client)

        assertThat(client.requested.map { it.first }).containsExactly(snapshot, snapshot.minusDays(1), complete)
        assertThat(stored(tenantId, jobId, "u-suspended@")).isEqualTo(2048L)
        assertThat(stored(tenantId, jobId, "u-archived@")).isNull()
        assertThat(jdbc.sql("select report_date from seat_leaver_storage where scan_job_id = ?").param(jobId).query(LocalDate::class.java).single()).isEqualTo(complete)
    }

    @Test
    fun `an empty report steps back too, and five days back is the last try, nothing is stored and the scan is unmoved`() {
        val client = Storage(domain()) { date -> if (date == snapshot.minusDays(6)) quota("u-suspended" to "1", on = date) else UsageReport(date, emptyList()) }
        val (tenantId, jobId) = scan("no-report", client)

        assertThat(client.requested.map { it.first }).containsExactlyElementsOf((0L..5L).map { snapshot.minusDays(it) })
        assertThat(storage.usedMbBySeat(tenantId, jobId)).isEmpty()
    }

    @Test
    fun `a seat missing from the report, null, non-numeric or negative is unknown, and zero is a known zero`() {
        val users = listOf(user("u-active")) + listOf("gone", "null", "word", "decimal", "negative", "zero", "good").map { user("s-$it", suspended = true) }
        val licences = users.map { LicenceAssignment(it.primaryEmail, "Google-Apps", FixtureDomain.SKU_STANDARD, FixtureDomain.SKU_STANDARD) }
        val usage = FixtureDomain.sampleDates.associateWith { users.map { u -> UsageReportRow(u.id, mapOf("accounts:last_login_time" to null)) } }
        val client = Storage(FakeGoogleWorkspaceClient(users, licences, usage)) { date ->
            quota("s-null" to null, "s-word" to "lots", "s-decimal" to "1.5", "s-negative" to "-1", "s-zero" to "0", "s-good" to " 7 ", "u-active" to "3", on = date)
        }
        val (tenantId, jobId) = scan("values", client)

        val known = storage.usedMbBySeat(tenantId, jobId)
        assertThat(known).containsOnlyKeys(seatIdByPrefix(tenantId, "s-zero@"), seatIdByPrefix(tenantId, "s-good@"))
        assertThat(known[seatIdByPrefix(tenantId, "s-zero@")]).isZero()
        assertThat(known[seatIdByPrefix(tenantId, "s-good@")]).isEqualTo(7L)
    }

    @Test
    fun `the stage throwing fails nothing, the scan finishes as it would have, with no storage rows`() {
        val without = scan("baseline", domain())
        val client = Storage(domain()) { throw IllegalStateException("simulated bug in the storage read") }
        val (tenantId, jobId) = scan("throws", client)

        assertThat(client.requested).hasSize(1)
        assertThat(storage.usedMbBySeat(tenantId, jobId)).isEmpty()
        assertThat(jobs.find(tenantId, jobId)!!.status).isEqualTo(jobs.find(without.first, without.second)!!.status)
        assertThat(results.verdicts(tenantId, jobId)).hasSameSizeAs(results.verdicts(without.first, without.second))
    }

    @Test
    fun `a job reaped during the read stops as any other stage does`() {
        val tenant = tenants.create("C-leaver-reaped", "leaver-reaped.test")
        val job = jobs.create(tenant.id, 90)
        jobs.markFailed(tenant.id, job.id, "SCAN_REAPED", "by the test")
        assertThatThrownBy { storage.save(tenant.id, job.id, snapshot, emptyMap()) }.isInstanceOf(JobNoLongerInFlightException::class.java)
    }
}
