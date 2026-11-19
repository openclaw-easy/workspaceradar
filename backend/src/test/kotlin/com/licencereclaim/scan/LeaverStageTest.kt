package com.licencereclaim.scan

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleCredentialRejectedException
import com.licencereclaim.google.GooglePermissionDeniedException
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
import kotlin.random.Random

/** Spec 2026-11-05 §5: the storage of suspended accounts, read one user at a time, and unknown stays unknown. */
class LeaverStageTest : ApiTestBase() {
    @Autowired lateinit var storage: LeaverStorageRepository
    @Autowired lateinit var evidence: EvidenceRepository
    @Autowired lateinit var stage: LeaverStage

    private val snapshot = FixtureDomain.SNAPSHOT_DATE
    private val quotaParam = "accounts:used_quota_in_mb"

    private fun user(id: String, suspended: Boolean = false, archived: Boolean = false) =
        GoogleUser(id, "$id@fixture.example", suspended, archived, "/", Instant.parse("2020-01-01T00:00:00Z"), null)

    private fun licence(u: GoogleUser, name: String = u.primaryEmail) = LicenceAssignment(name, "Google-Apps", FixtureDomain.SKU_STANDARD, FixtureDomain.SKU_STANDARD)

    /** [users], all licensed but for [unlicensed], in a domain the scan can read. */
    private fun domain(users: List<GoogleUser>, unlicensed: Set<String> = emptySet()): FakeGoogleWorkspaceClient {
        val licences = users.filter { it.id !in unlicensed }.map { licence(it) }
        val usage = FixtureDomain.sampleDates.associateWith { users.map { u -> UsageReportRow(u.id, mapOf("accounts:last_login_time" to null)) } }
        return FakeGoogleWorkspaceClient(users, licences, usage)
    }

    private val mixed = listOf(user("u-active"), user("u-suspended", suspended = true), user("u-archived", archived = true))

    /** [domain], with each one-user report answered by [answer], every request counted, and the all-users report watched. */
    private class Storage(val domain: GoogleWorkspaceClient, val answer: (LocalDate, String) -> UsageReport) : GoogleWorkspaceClient by domain {
        val asked = mutableListOf<Pair<LocalDate, String>>()
        val parameters = mutableSetOf<List<String>>()
        val allUsersAskedForStorage = mutableListOf<LocalDate>()

        override fun getSingleUserUsageReport(date: LocalDate, parameters: List<String>, userId: String): UsageReport {
            asked += date to userId
            this.parameters += parameters
            return answer(date, userId)
        }

        override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport {
            if ("accounts:used_quota_in_mb" in parameters) allUsersAskedForStorage += date
            return domain.getUserUsageReport(date, parameters)
        }
    }

    private fun figure(date: LocalDate, id: String, mb: String?, incomplete: Boolean = false) =
        UsageReport(date, listOf(UsageReportRow(id, mapOf(quotaParam to mb))), incomplete)

    private fun scan(tag: String, client: GoogleWorkspaceClient): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-leaver-$tag", "leaver-$tag.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        assertThat(job.status).isIn(ScanStatus.COMPLETE, ScanStatus.PARTIAL)
        return tenant.id to job.id
    }

    private fun seat(tenantId: UUID, prefix: String): UUID = seats.emails(tenantId).entries.single { it.value.startsWith(prefix) }.key

    private fun known(tenantId: UUID, jobId: UUID): Map<String, Long> {
        val emails = seats.emails(tenantId)
        return storage.usedMbBySeat(tenantId, jobId).mapKeys { (id, _) -> emails.getValue(id).substringBefore('@') }
    }

    private fun suspended(vararg ids: String) = ids.map { user(it, suspended = true) }

    @Test
    fun `a domain with no suspended seat makes no call, an archived seat being no reason to ask`() {
        val client = Storage(domain(listOf(user("u-active"), user("u-archived", archived = true)))) { d, id -> figure(d, id, "5") }
        val (tenantId, jobId) = scan("none", client)
        assertThat(client.asked).isEmpty()
        assertThat(client.allUsersAskedForStorage).isEmpty()
        assertThat(storage.usedMbBySeat(tenantId, jobId)).isEmpty()
        assertThat(storage.reportDate(tenantId, jobId)).describedAs("no figure stored, no report date").isNull()
    }

    @Test
    fun `only the suspended seat is asked about, for its storage alone, on the snapshot date`() {
        val client = Storage(domain(mixed)) { d, id -> figure(d, id, "2048") }
        val (tenantId, jobId) = scan("read", client)

        assertThat(client.asked).containsExactly(snapshot to "u-suspended")
        assertThat(client.parameters).containsExactly(listOf(quotaParam))
        assertThat(known(tenantId, jobId)).containsExactly(entry("u-suspended", 2048L))
        assertThat(jdbc.sql("select count(*) from seat_leaver_storage where scan_job_id = ? and report_date = ?").params(jobId, snapshot).query(Int::class.java).single()).isEqualTo(1)
    }

    @Test
    fun `a suspended seat with no licence makes no storage request and stores no row`() {
        val client = Storage(domain(mixed + suspended("s-unlicensed"), unlicensed = setOf("s-unlicensed"))) { d, id -> figure(d, id, "2048") }
        val (tenantId, jobId) = scan("unlicensed", client)

        assertThat(client.asked).containsExactly(snapshot to "u-suspended")
        assertThat(client.allUsersAskedForStorage).isEmpty()
        assertThat(known(tenantId, jobId)).containsOnly(entry("u-suspended", 2048L))
    }

    @Test
    fun `a domain whose only suspended seats hold no licence makes no call at all`() {
        val users = listOf(user("u-active")) + suspended("s-a", "s-b")
        val client = Storage(domain(users, unlicensed = setOf("s-a", "s-b"))) { d, id -> figure(d, id, "2048") }
        val (tenantId, jobId) = scan("none-licensed", client)

        assertThat(client.asked).isEmpty()
        assertThat(storage.usedMbBySeat(tenantId, jobId)).isEmpty()
    }

    @Test
    fun `holdings that are missing, or that do not name a seat by its id, read nothing rather than guess`() {
        val tenant = tenants.create("C-leaver-unclear", "leaver-unclear.test")
        val job = jobs.create(tenant.id, 90)
        val users = suspended("s-a")
        val client = Storage(domain(users)) { d, id -> figure(d, id, "2048") }

        stage.run(tenant, job, client, snapshot, Roster(users, emptyList()))
        // As Licensing names people, before the roster stage has matched them to the Directory.
        stage.run(tenant, job, client, snapshot, Roster(users, listOf(licence(users.single()), licence(users.single(), "S-A"))))

        assertThat(client.asked).isEmpty()
        assertThat(storage.usedMbBySeat(tenant.id, job.id)).isEmpty()
    }

    @Test
    fun `the cap counts only seats that would be read, so unlicensed seats cannot crowd out licensed ones`() {
        val unlicensed = (0 until 250).map { "a-%03d".format(it) }
        val licensed = suspended("z-licensed")
        val client = Storage(domain(unlicensed.map { user(it, suspended = true) } + licensed, unlicensed = unlicensed.toSet())) { d, id -> figure(d, id, "1") }
        scan("crowd", client)

        assertThat(client.asked).containsExactly(snapshot to "z-licensed")
    }

    @Test
    fun `an account both suspended and archived is archived, and is not asked about`() {
        val client = Storage(domain(listOf(user("u-active"), user("both", suspended = true, archived = true)))) { d, id -> figure(d, id, "1") }
        scan("both", client)
        assertThat(client.asked).isEmpty()
    }

    @Test
    fun `the all-users report is never asked for storage, and the evidence holds no figure for anyone not asked about`() {
        val client = Storage(domain(mixed)) { d, id -> figure(d, id, "2048") }
        val (tenantId, jobId) = scan("evidence", client)

        assertThat(client.allUsersAskedForStorage).isEmpty()
        val withStorage = evidence.all(tenantId, jobId).filter { it.requestParams.contains(quotaParam) }
        assertThat(withStorage).hasSize(1)
        assertThat(withStorage.single().requestParams).contains("u-suspended")
        assertThat(withStorage.single().responseBody).contains("u-suspended").contains("2048").doesNotContain("u-active").doesNotContain("u-archived")
        assertThat(evidence.all(tenantId, jobId).filter { it.responseBody.contains(quotaParam) }).hasSize(1)
    }

    @Test
    fun `the first seat finds the landed date, and each other seat is read once, on that date`() {
        val complete = snapshot.minusDays(2)
        val client = Storage(domain(suspended("s-a", "s-b", "s-c") + user("u-active"))) { d, id ->
            if (d.isAfter(complete)) figure(d, id, "999", incomplete = true) else figure(d, id, "2048")
        }
        val (tenantId, jobId) = scan("partial", client)

        assertThat(client.asked).containsExactly(
            snapshot to "s-a", snapshot.minusDays(1) to "s-a", complete to "s-a", complete to "s-b", complete to "s-c",
        )
        assertThat(known(tenantId, jobId)).containsOnly(entry("s-a", 2048L), entry("s-b", 2048L), entry("s-c", 2048L))
        assertThat(jdbc.sql("select distinct report_date from seat_leaver_storage where scan_job_id = ?").param(jobId).query(LocalDate::class.java).single()).isEqualTo(complete)
        assertThat(storage.reportDate(tenantId, jobId)).isEqualTo(complete)
    }

    @Test
    fun `a partial or empty answer for a later seat on the landed date is unknown, and is not stepped back for`() {
        val client = Storage(domain(suspended("s-a", "s-b", "s-c"))) { d, id ->
            when (id) {
                "s-a" -> figure(d, id, "1")
                "s-b" -> figure(d, id, "999", incomplete = true)
                else -> UsageReport(d, emptyList())
            }
        }
        val (tenantId, jobId) = scan("later-partial", client)

        assertThat(client.asked).containsExactly(snapshot to "s-a", snapshot to "s-b", snapshot to "s-c")
        assertThat(known(tenantId, jobId)).containsOnly(entry("s-a", 1L))
    }

    @Test
    fun `five days back is the last try for a seat, and nothing lands means nothing stored`() {
        val client = Storage(domain(suspended("s-a"))) { d, id -> if (d == snapshot.minusDays(6)) figure(d, id, "1") else UsageReport(d, emptyList()) }
        val (tenantId, jobId) = scan("no-report", client)

        assertThat(client.asked.map { it.first }).containsExactlyElementsOf((0L..5L).map { snapshot.minusDays(it) })
        assertThat(storage.usedMbBySeat(tenantId, jobId)).isEmpty()
    }

    @Test
    fun `a first seat Google has no row for hands over to the next, and the search stops after three`() {
        val handsOver = Storage(domain(suspended("s-a", "s-b"))) { d, id -> if (id == "s-a") UsageReport(d, emptyList()) else figure(d, id, "7") }
        val (tenantId, jobId) = scan("handover", handsOver)
        assertThat(handsOver.asked.count { it.second == "s-a" }).isEqualTo(6)
        assertThat(known(tenantId, jobId)).containsOnly(entry("s-b", 7L))

        val nothing = Storage(domain(suspended("s-a", "s-b", "s-c", "s-d"))) { d, _ -> UsageReport(d, emptyList()) }
        scan("handover-none", nothing)
        assertThat(nothing.asked).hasSize(18)
        assertThat(nothing.asked.map { it.second }).doesNotContain("s-d")
    }

    @Test
    fun `no row, null, a word, a decimal, a negative or another user's row is unknown, and zero is a known zero`() {
        val ids = listOf("a-good", "b-gone", "c-null", "d-word", "e-decimal", "f-negative", "g-zero", "h-spaces", "i-someone-else")
        val answers = mapOf("a-good" to "7", "c-null" to null, "d-word" to "lots", "e-decimal" to "1.5", "f-negative" to "-1", "g-zero" to "0", "h-spaces" to " 9 ")
        val client = Storage(domain(ids.map { user(it, suspended = true) } + user("u-active"))) { d, id ->
            when (id) {
                "b-gone" -> UsageReport(d, emptyList())
                "i-someone-else" -> figure(d, "u-active", "3")
                else -> figure(d, id, answers[id])
            }
        }
        val (tenantId, jobId) = scan("values", client)

        assertThat(known(tenantId, jobId)).containsOnly(entry("a-good", 7L), entry("g-zero", 0L), entry("h-spaces", 9L))
    }

    @Test
    fun `one seat's failed call loses nobody else's figure`() {
        val client = Storage(domain(suspended("s-a", "s-b", "s-c"))) { d, id ->
            if (id == "s-b") throw GooglePermissionDeniedException("simulated refusal") else figure(d, id, "5")
        }
        val (tenantId, jobId) = scan("one-fails", client)

        assertThat(client.asked.map { it.second }).containsExactly("s-a", "s-b", "s-c")
        assertThat(known(tenantId, jobId)).containsOnly(entry("s-a", 5L), entry("s-c", 5L))
    }

    @Test
    fun `a first seat whose call fails hands over to the next`() {
        val client = Storage(domain(suspended("s-a", "s-b", "s-c"))) { d, id ->
            if (id == "s-a") throw IllegalStateException("simulated failure") else figure(d, id, "5")
        }
        val (tenantId, jobId) = scan("first-fails", client)

        assertThat(client.asked.count { it.second == "s-a" }).describedAs("not asked again").isEqualTo(1)
        assertThat(known(tenantId, jobId)).containsOnly(entry("s-b", 5L), entry("s-c", 5L))
    }

    @Test
    fun `three failures in a row stop the reads, and what was read is kept`() {
        val client = Storage(domain(suspended("s-a", "s-b", "s-c", "s-d", "s-e", "s-f"))) { d, id ->
            if (id == "s-a") figure(d, id, "5") else throw IllegalStateException("simulated outage")
        }
        val (tenantId, jobId) = scan("outage", client)

        assertThat(client.asked.map { it.second }).containsExactly("s-a", "s-b", "s-c", "s-d")
        assertThat(known(tenantId, jobId)).containsOnly(entry("s-a", 5L))
    }

    @Test
    fun `a failure that is not in a row does not count toward stopping`() {
        val client = Storage(domain(suspended("s-a", "s-b", "s-c", "s-d", "s-e", "s-f"))) { d, id ->
            if (id in setOf("s-b", "s-c", "s-e", "s-f")) throw IllegalStateException("simulated failure") else figure(d, id, "5")
        }
        val (tenantId, jobId) = scan("gaps", client)

        assertThat(client.asked).hasSize(6)
        assertThat(known(tenantId, jobId)).containsOnly(entry("s-a", 5L), entry("s-d", 5L))
    }

    @Test
    fun `a refused credential stops the reads at once, keeps what was read, and fails nothing`() {
        val client = Storage(domain(suspended("s-a", "s-b", "s-c"))) { d, id ->
            if (id == "s-b") throw GoogleCredentialRejectedException("simulated") else figure(d, id, "5")
        }
        val (tenantId, jobId) = scan("credential", client)

        assertThat(client.asked.map { it.second }).containsExactly("s-a", "s-b")
        assertThat(known(tenantId, jobId)).containsOnly(entry("s-a", 5L))
    }

    @Test
    fun `a job reaped mid-stage stops the stage and saves nothing, unlike any other failure`() {
        val tenant = tenants.create("C-leaver-reaped", "leaver-reaped.test")
        val job = jobs.create(tenant.id, 90)
        val users = suspended("s-a", "s-b", "s-c")
        val client = Storage(domain(users)) { d, id ->
            if (id == "s-b") throw JobNoLongerInFlightException(job.id) else figure(d, id, "5")
        }

        assertThatThrownBy { stage.run(tenant, job, client, snapshot, held(users)) }.isInstanceOf(JobNoLongerInFlightException::class.java)

        assertThat(client.asked.map { it.second }).describedAs("no call after it").containsExactly("s-a", "s-b")
        assertThat(storage.usedMbBySeat(tenant.id, job.id)).isEmpty()
    }

    @Test
    fun `a reaped job stops even the search for a landed date`() {
        val tenant = tenants.create("C-leaver-reaped-probe", "leaver-reaped-probe.test")
        val job = jobs.create(tenant.id, 90)
        val users = suspended("s-a", "s-b")
        val client = Storage(domain(users)) { _, _ -> throw JobNoLongerInFlightException(job.id) }

        assertThatThrownBy { stage.run(tenant, job, client, snapshot, held(users)) }.isInstanceOf(JobNoLongerInFlightException::class.java)
        assertThat(client.asked).hasSize(1)
    }

    @Test
    fun `at most 200 seats are read, in a stable order whatever order Google lists them in, and the rest are unknown`() {
        val ids = (0 until 205).map { "s-%03d".format(it) }
        val client = Storage(domain(ids.shuffled(Random(7)).map { user(it, suspended = true) } + user("u-active"))) { d, id -> figure(d, id, "1") }
        val (tenantId, jobId) = scan("cap", client)

        assertThat(client.asked.map { it.second }).containsExactlyElementsOf(ids.take(200))
        assertThat(known(tenantId, jobId).keys).containsExactlyInAnyOrderElementsOf(ids.take(200))
    }

    /** [users] each holding a licence, named as the roster stage leaves it: by the Directory's id. */
    private fun held(users: List<GoogleUser>) = Roster(users, users.map { licence(it, it.id) })

    private fun entry(k: String, v: Long) = java.util.Map.entry(k, v)
}
