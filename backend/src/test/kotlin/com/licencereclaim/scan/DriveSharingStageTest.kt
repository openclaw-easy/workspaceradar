package com.licencereclaim.scan

import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.google.DriveEvent
import com.licencereclaim.google.DriveLogEvents
import com.licencereclaim.google.DriveNameRead
import com.licencereclaim.google.DriveSharingListing
import com.licencereclaim.google.DriveSharingRead
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.google.ProbeResult
import com.licencereclaim.persistence.DriveOwnerKind
import com.licencereclaim.persistence.DriveSharingRepository
import com.licencereclaim.persistence.DriveUse
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SkuCoverage
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.task.SyncTaskExecutor
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Drive sharing spec §3.4 and §7: coverage per SKU (LOGGED from the main read, SILENT, NO_SIGNAL, the probe cap), the read's
 * states as stored, the stage isolated from the scan, and the flag off meaning no request and no row.
 */
class DriveSharingStageTest : ApiTestBase() {
    @Autowired lateinit var repo: DriveSharingRepository
    @Autowired lateinit var agentProps: AgentProperties
    @Autowired lateinit var evidence: EvidenceRepository
    @Autowired lateinit var dormancyStage: DormancyStage
    @Autowired lateinit var failures: ScanFailureWriter
    @Autowired lateinit var aiSeatStage: AiSeatStage
    @Autowired lateinit var hygieneStage: HygieneStage
    @Autowired lateinit var forwardingStage: ForwardingStage
    @Autowired lateinit var editionStage: EditionStage
    @Autowired lateinit var leaverStage: LeaverStage
    @Autowired lateinit var addOnStage: AddOnStage
    @Autowired lateinit var adminLogStage: AdminLogStage
    @Autowired lateinit var adminAccountStage: AdminAccountStage
    @Autowired lateinit var mailDnsStage: MailDnsStage
    @Autowired lateinit var customerReportStage: CustomerReportStage
    @Autowired lateinit var recompute: SavingsRecomputeService
    @Autowired lateinit var securityReadStage: SecurityReadStage

    private val now: Instant = Instant.now().truncatedTo(ChronoUnit.SECONDS)
    private val skuA = "1010020027"
    private val skuB = "1010020020"
    private val skuC = "1010020025"

    private fun stage(on: Boolean = true) = DriveSharingStage(repo, seats, FeatureGates(agentProps, driveSharingEnabled = on), Clock.fixed(now, ZoneOffset.UTC))

    private fun user(local: String, domain: String) = GoogleUser(
        "g-$local", "$local@$domain", false, false, "/", Instant.parse("2024-01-01T00:00:00Z"), null,
    )

    /** A client that answers the Drive read with [listing] (its probes answered by [probe]) and counts the calls. */
    private class DriveOnly(
        private val events: List<DriveEvent> = emptyList(),
        private val read: Map<String, DriveNameRead> = DriveLogEvents.NAMES.associateWith { DriveNameRead.READ },
        private val refused: String? = null,
        private val probe: (String) -> ProbeResult? = { ProbeResult(true, false, null) },
        private val probeCap: Int = DriveSharingRead.MAX_PROBES,
    ) : GoogleWorkspaceClient by FixtureDomain.client {
        val calls = AtomicInteger()
        var asked: List<String> = emptyList()
        var givenOwners: Set<String> = emptySet()
        override fun getDriveSharingEvents(start: Instant, budget: Duration, probeEmails: (Set<String>) -> List<String>, ownDomains: Set<String>): DriveSharingListing {
            calls.incrementAndGet()
            if (refused != null) return DriveSharingListing(emptyList(), DriveLogEvents.NAMES.associateWith { DriveNameRead.UNREAD }, DriveLogEvents.NAMES.associateWith { DriveSharingRead.REFUSED }, refused, emptyMap())
            givenOwners = events.mapNotNull { it.owner }.toSet()
            asked = probeEmails(givenOwners)
            val probes = asked.take(probeCap).mapNotNull { e -> probe(e)?.let { e to it } }.toMap()
            return DriveSharingListing(events, read, read.filterValues { it != DriveNameRead.READ }.mapValues { "X" }, null, probes)
        }
    }

    private fun link(owner: String, at: Instant, file: String = owner) =
        DriveEvent("$at|q|${DriveLogEvents.VISIBILITY}|$owner", DriveLogEvents.VISIBILITY, at, owner, "USER", file, "document", owner, false, mapOf("new_value" to "people_with_link"))

    private data class Domain(val tenant: com.licencereclaim.persistence.Tenant, val users: Map<String, GoogleUser>, val roster: Roster) {
        fun seat(local: String) = ReclamationCalculator.seatIdFor(tenant.id, users.getValue(local).id)
        /** Every seat's Drive use read, [active] the ones that used Drive. */
        fun use(active: Map<UUID, Instant>) = DriveUse(active, users.keys.map(::seat).toSet())
    }

    private fun domain(tag: String, bySku: Map<String, List<String>>, unlicensed: List<String> = emptyList()): Domain {
        val t = tenants.create("C-ds-$tag", "$tag.test")
        val users = (bySku.values.flatten() + unlicensed).associateWith { user(it, "$tag.test") }
        seats.upsertAll(t.id, users.values.toList())
        val licences = bySku.flatMap { (sku, locals) -> locals.map { LicenceAssignment(users.getValue(it).id, "Google-Apps", sku, sku) } }
        return Domain(t, users, Roster(users.values.toList(), licences))
    }

    @Test
    fun `an SKU whose owners the main read saw is LOGGED with no probe, and the rest are probed, SILENT or NO_SIGNAL`() {
        val d = domain("cov", mapOf(skuA to listOf("a1", "a2"), skuB to listOf("b1", "b2", "b3", "b4"), skuC to listOf("c1")))
        val job = jobs.create(d.tenant.id, 90)
        val active = mapOf(
            d.seat("a2") to now.minus(Duration.ofDays(1)),
            d.seat("b1") to now.minus(Duration.ofDays(3)), d.seat("b2") to now.minus(Duration.ofDays(1)),
            d.seat("b3") to now.minus(Duration.ofDays(2)), d.seat("b4") to now.minus(Duration.ofDays(5)),
            // Outside the window: no candidate.
            d.seat("c1") to now.minus(Duration.ofDays(40)),
        )
        val client = DriveOnly(events = listOf(link("a1@cov.test", now.minus(Duration.ofDays(2)))))
        stage().run(d.tenant, job, client, d.roster, d.use(active))

        assertThat(client.givenOwners).containsExactly("a1@cov.test")
        assertThat(client.asked).describedAs("three seats of B, latest Drive use first; none of A or C").containsExactly("b2@cov.test", "b3@cov.test", "b1@cov.test")
        val scan = repo.scan(d.tenant.id, job.id)!!
        assertThat(scan.coverage).containsExactlyInAnyOrderEntriesOf(mapOf(skuA to SkuCoverage.LOGGED, skuB to SkuCoverage.SILENT, skuC to SkuCoverage.NO_SIGNAL))
        assertThat(scan.news.notCovered).containsExactly(skuB)
        assertThat(scan.fetched).isTrue()
        assertThat(scan.read).containsExactlyInAnyOrderElementsOf(DriveLogEvents.NAMES)
        assertThat(scan.windowEnd).isEqualTo(now)
        assertThat(scan.windowStart).isEqualTo(job.startedAt!!.truncatedTo(ChronoUnit.SECONDS).minus(Duration.ofDays(30)))
        assertThat(scan.news.firstLook).isTrue()
        assertThat(scan.news.link).isEqualTo(1)
        assertThat(repo.owners(d.tenant.id, job.id).single().let { it.kind to it.seatId }).isEqualTo(DriveOwnerKind.SEAT to d.seat("a1"))
    }

    @Test
    fun `accounts on no licence, or on a SKU past the coverage cap, are counted as not covered, never dropped (final review 10)`() {
        val d = domain("nosku", mapOf(skuA to listOf("a1")), unlicensed = listOf("u1", "u2"))
        val job = jobs.create(d.tenant.id, 90)
        stage().run(d.tenant, job, DriveOnly(events = listOf(link("a1@nosku.test", now.minus(Duration.ofDays(2))))), d.roster, d.use(emptyMap()))
        val scan = repo.scan(d.tenant.id, job.id)!!
        assertThat(scan.coverage).containsExactlyEntriesOf(mapOf(skuA to SkuCoverage.LOGGED))
        assertThat(scan.uncoveredSeats).isEqualTo(2)

        val many = (1..42).associate { "sku-%02d".format(it) to listOf("m$it") }
        val m = domain("manysku", many)
        val job2 = jobs.create(m.tenant.id, 90)
        stage().run(m.tenant, job2, DriveOnly(), m.roster, m.use(emptyMap()))
        val scan2 = repo.scan(m.tenant.id, job2.id)!!
        assertThat(scan2.coverage).hasSize(DriveSharingRepository.MAX_COVERAGE_SKUS).doesNotContainKeys("sku-41", "sku-42")
        assertThat(scan2.uncoveredSeats).describedAs("the seats of the two SKUs past the cap").isEqualTo(2)
    }

    @Test
    fun `a probe that sees the seat's own file makes the SKU LOGGED, a failed or missing one leaves it UNREAD, never SILENT`() {
        val d = domain("probe", mapOf(skuA to listOf("a1"), skuB to listOf("b1", "b2"), skuC to listOf("c1")))
        val job = jobs.create(d.tenant.id, 90)
        val active = listOf("a1", "b1", "b2", "c1").associate { d.seat(it) to now.minus(Duration.ofDays(1)) }
        val client = DriveOnly(probe = { e ->
            when (e) {
                "a1@probe.test" -> ProbeResult(true, true, null)
                "b1@probe.test" -> ProbeResult(true, false, null)
                "b2@probe.test" -> ProbeResult.unread("HTTP_404")
                else -> null
            }
        })
        stage().run(d.tenant, job, client, d.roster, d.use(active))
        assertThat(repo.scan(d.tenant.id, job.id)!!.coverage)
            .containsExactlyInAnyOrderEntriesOf(mapOf(skuA to SkuCoverage.LOGGED, skuB to SkuCoverage.UNREAD, skuC to SkuCoverage.UNREAD))
    }

    @Test
    fun `a SKU nobody on it was seen using Drive is NO_SIGNAL only when every seat's Drive use was read, else UNREAD (Batch A review 1)`() {
        val d = domain("signal", mapOf(skuA to listOf("a1", "a2"), skuB to listOf("b1")))
        val job = jobs.create(d.tenant.id, 90)
        // a2's Drive key was not read on a fully landed date; b1's was, and shows no use.
        val use = DriveUse(emptyMap(), setOf(d.seat("a1"), d.seat("b1")))
        val client = DriveOnly()
        stage().run(d.tenant, job, client, d.roster, use)
        assertThat(client.asked).isEmpty()
        assertThat(repo.scan(d.tenant.id, job.id)!!.coverage)
            .containsExactlyInAnyOrderEntriesOf(mapOf(skuA to SkuCoverage.UNREAD, skuB to SkuCoverage.NO_SIGNAL))
        assertThat(repo.scan(d.tenant.id, job.id)!!.news.notCovered).containsExactly(skuA)
    }

    @Test
    fun `at most three seats a SKU are offered to the probe, and what the nine-probe cap leaves unasked is UNREAD`() {
        val skus = listOf("s1", "s2", "s3", "s4")
        val d = domain("cap", skus.associateWith { s -> (1..4).map { "$s-u$it" } })
        val job = jobs.create(d.tenant.id, 90)
        val active = d.users.keys.associate { d.seat(it) to now.minus(Duration.ofDays(1)) }
        val client = DriveOnly()
        stage().run(d.tenant, job, client, d.roster, d.use(active))
        assertThat(client.asked).hasSize(12)
        assertThat(client.asked.groupingBy { it.substringBefore("-") }.eachCount().values).containsOnly(3)
        val coverage = repo.scan(d.tenant.id, job.id)!!.coverage
        assertThat(coverage.filterValues { it == SkuCoverage.SILENT }.keys).containsExactlyInAnyOrder("s1", "s2", "s3")
        assertThat(coverage["s4"]).isEqualTo(SkuCoverage.UNREAD)
    }

    @Test
    fun `a refused read is stored as not fetched with Google's code, no owner and every SKU unread`() {
        val d = domain("refused", mapOf(skuA to listOf("a1")))
        val job = jobs.create(d.tenant.id, 90)
        stage().run(d.tenant, job, DriveOnly(refused = "HTTP_403:forbidden"), d.roster, DriveUse.NONE)
        val scan = repo.scan(d.tenant.id, job.id)!!
        assertThat(scan.fetched).isFalse()
        assertThat(scan.unavailableReason).isEqualTo("REFUSED:HTTP_403:forbidden")
        assertThat(scan.unread).containsExactlyInAnyOrderElementsOf(DriveLogEvents.NAMES)
        assertThat(scan.coverage).containsExactlyEntriesOf(mapOf(skuA to SkuCoverage.UNREAD))
        assertThat(repo.owners(d.tenant.id, job.id)).isEmpty()
    }

    @Test
    fun `a partial read keeps its counts and says which names were cut short, and a second scan measures against the first`() {
        val d = domain("partial", mapOf(skuA to listOf("a1")))
        val first = jobs.create(d.tenant.id, 90)
        val read = DriveLogEvents.NAMES.associateWith { DriveNameRead.READ } + (DriveLogEvents.USER_ACCESS to DriveNameRead.PARTIAL) +
            (DriveLogEvents.USER_ACCESS_HR to DriveNameRead.NOT_READABLE)
        stage().run(d.tenant, first, DriveOnly(events = listOf(link("a1@partial.test", now.minus(Duration.ofDays(1)))), read = read), d.roster, DriveUse.NONE)
        val scan = repo.scan(d.tenant.id, first.id)!!
        assertThat(scan.fetched).isTrue()
        assertThat(scan.partial).containsExactly(DriveLogEvents.USER_ACCESS)
        assertThat(scan.notReadable).containsExactly(DriveLogEvents.USER_ACCESS_HR)
        assertThat(scan.news.incomplete).isTrue()
        assertThat(repo.owners(d.tenant.id, first.id).single().linkFiles).isEqualTo(1)

        jobs.markFinished(d.tenant.id, first.id, ScanStatus.COMPLETE, LocalDate.now())
        jdbc.sql("update scan_job set started_at = ? where id = ?").params(java.sql.Timestamp.from(now.minus(Duration.ofDays(2))), first.id).update()
        val second = jobs.create(d.tenant.id, 90)
        val later = DriveSharingStage(repo, seats, FeatureGates(agentProps, driveSharingEnabled = true), Clock.fixed(now.plus(Duration.ofDays(1)), ZoneOffset.UTC))
        later.run(d.tenant, second, DriveOnly(events = listOf(link("a1@partial.test", now.minus(Duration.ofDays(1))))), d.roster, DriveUse.NONE)
        val again = repo.scan(d.tenant.id, second.id)!!.news
        assertThat(again.firstLook).isFalse()
        assertThat(again.since).describedAs("the first read left a name not readable: its 7 days are the earliest start").isEqualTo(now.plus(Duration.ofDays(1)).minus(Duration.ofDays(7)))
        assertThat(again.link).describedAs("said once, on the first scan").isZero()
    }

    @Test
    fun `with the flag off the stage asks nothing and stores nothing`() {
        val d = domain("off", mapOf(skuA to listOf("a1")))
        val job = jobs.create(d.tenant.id, 90)
        val client = DriveOnly()
        val off = stage(on = false)
        assertThat(off.enabled(d.tenant)).isFalse()
        off.run(d.tenant, job, client, d.roster, d.use(mapOf(d.seat("a1") to now)))
        off.recordUnavailable(d.tenant, job, DriveSharingStage.STAGE_ERROR)
        assertThat(off.driveUse(d.tenant, job)).isEqualTo(DriveUse.NONE)
        assertThat(client.calls.get()).isZero()
        assertThat(repo.scan(d.tenant.id, job.id)).isNull()
    }

    @Test
    fun `Spring hands the scan orchestrator the Drive stage, off by default`() {
        val field = ScanOrchestrator::class.java.getDeclaredField("driveSharing").apply { isAccessible = true }
        val wired = field.get(orchestrator) as DriveSharingStage?
        assertThat(wired).isNotNull()
        assertThat(wired!!.enabled(tenants.create("C-ds-wired", "ds-wired.test"))).describedAs("DRIVE_SHARING_ENABLED unset").isFalse()
    }

    private fun orchestrator(drive: DriveSharingStage?) = ScanOrchestrator(
        tenants, jobs, results, evidence, objectMapper, rosterStage, dormancyStage, SyncTaskExecutor(), SyncTaskExecutor(),
        failures, aiSeatStage, hygieneStage, forwardingStage, editionStage, leaverStage, addOnStage, adminLogStage, adminAccountStage,
        mailDnsStage, customerReportStage, recompute, securityReadStage, Duration.ofSeconds(60), driveSharing = drive,
    )

    @Test
    fun `a Drive read that throws leaves the scan finished, with the read stored as unknown`() {
        seedPrices()
        val t = tenants.create("C-ds-throws", "ds-throws.test")
        val throwing = object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun getDriveSharingEvents(start: Instant, budget: Duration, probeEmails: (Set<String>) -> List<String>, ownDomains: Set<String>): DriveSharingListing =
                throw IllegalStateException("simulated bug in the Drive read")
        }
        val job = orchestrator(stage()).runNow(t.id, FixtureDomain.THRESHOLD_DAYS, throwing, FixtureDomain.TODAY)
        assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(results.verdicts(t.id, job.id)).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
        val scan = repo.scan(t.id, job.id)!!
        assertThat(scan.fetched).isFalse()
        assertThat(scan.unavailableReason).isEqualTo(DriveSharingStage.STAGE_ERROR)
        assertThat(scan.unread).containsExactlyInAnyOrderElementsOf(DriveLogEvents.NAMES)
    }

    @Test
    fun `with the flag off a scan is what it was without the stage, with no request, no row, the same evidence and figures`() {
        seedPrices()
        fun scan(tag: String, drive: DriveSharingStage?): Triple<UUID, UUID, DriveOnly> {
            val t = tenants.create("C-ds-parity-$tag", "ds-parity-$tag.test")
            val client = DriveOnly()
            val job = orchestrator(drive).runNow(t.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
            assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
            return Triple(t.id, job.id, client)
        }
        val (tNone, jNone, _) = scan("none", null)
        val (tOff, jOff, offClient) = scan("off", stage(on = false))
        val (tOn, jOn, onClient) = scan("on", stage(on = true))

        assertThat(offClient.calls.get()).isZero()
        assertThat(onClient.calls.get()).isOne()
        // Each tenant has its own domain name, which its DNS evidence names; nothing else may differ.
        fun same(text: String) = text.replace(Regex("ds-parity-(none|off|on)\\.test"), "D")
        fun endpoints(t: UUID, j: UUID) = evidence.all(t, j).map { it.api to same(it.endpoint) }.sortedBy { "${it.first} ${it.second}" }
        assertThat(endpoints(tOff, jOff)).isEqualTo(endpoints(tNone, jNone))
        assertThat(endpoints(tOn, jOn) - endpoints(tNone, jNone).toSet()).containsExactly("reports" to "activities.list drive")
        fun bodies(t: UUID, j: UUID) = evidence.all(t, j).map { same(it.responseBody) }.sorted()
        assertThat(bodies(tOff, jOff)).isEqualTo(bodies(tNone, jNone))
        assertThat(results.verdicts(tOff, jOff).map { it.state }.sorted()).isEqualTo(results.verdicts(tNone, jNone).map { it.state }.sorted())
        assertThat(jobs.find(tOff, jOff)!!.status).isEqualTo(jobs.find(tNone, jNone)!!.status)
        listOf("drive_sharing_scan", "drive_sharing_owner").forEach { table ->
            assertThat(jdbc.sql("select count(*) from $table where tenant_id in (?, ?)").params(tNone, tOff).query(Int::class.java).single()).describedAs(table).isZero()
        }
        assertThat(repo.scan(tOn, jOn)).isNotNull()
        // Batch A review 6, Rule 2: with the flag on, the verdicts and the savings are exactly those of a scan without the stage.
        fun verdicts(t: UUID, j: UUID) = results.verdicts(t, j).map { Triple(it.state, it.daysInactive, it.determiningSignal) }.sortedBy { it.toString() }
        fun savings(t: UUID, j: UUID) = results.savingsLines(t, j).let { ls -> ls.size to ls.sumOf { it.monthlyAmount?.minorUnits ?: 0L } }
        assertThat(verdicts(tOn, jOn)).isEqualTo(verdicts(tNone, jNone))
        assertThat(savings(tOn, jOn)).isEqualTo(savings(tNone, jNone))
        assertThat(savings(tNone, jNone).second).describedAs("the fixture has savings to compare").isPositive()
        assertThat(jobs.find(tOn, jOn)!!.status).isEqualTo(jobs.find(tNone, jNone)!!.status)
    }
}
