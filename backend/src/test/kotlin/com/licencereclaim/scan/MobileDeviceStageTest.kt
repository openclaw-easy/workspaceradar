package com.licencereclaim.scan

import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.google.DeviceCompromised
import com.licencereclaim.google.DeviceEncryption
import com.licencereclaim.google.DeviceStatus
import com.licencereclaim.google.DeviceType
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.MobileDevice
import com.licencereclaim.google.MobileDeviceListing
import com.licencereclaim.google.MobileDeviceRead
import com.licencereclaim.google.MobileDeviceReadState
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.DeviceAccountState
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.MobileDeviceRepository
import com.licencereclaim.persistence.MobileDeviceScanStatus
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.Tenant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.task.SyncTaskExecutor
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Mobile devices spec §2-§4, rulings 1001, 1005, 1007, 1020, 1022: the read as stored, the stage isolated, the flag off. */
class MobileDeviceStageTest : ApiTestBase() {
    @Autowired lateinit var repo: MobileDeviceRepository
    @Autowired lateinit var credentials: CredentialRepository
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

    private fun stage(on: Boolean = true, preview: String = "") =
        MobileDeviceStage(repo, FeatureGates(agentProps, mobileDevicesEnabled = on, mobileDevicesPreviewCustomerIds = preview), credentials, Clock.fixed(now, ZoneOffset.UTC))

    private fun device(vararg emails: String, status: DeviceStatus = DeviceStatus.APPROVED, id: String? = emails.firstOrNull(), compromised: DeviceCompromised = DeviceCompromised.NOT_COMPROMISED) =
        MobileDevice(id, emails.toList(), DeviceType.ANDROID, "Pixel 8", "Android 15", status, now.minus(Duration.ofDays(3)), compromised, DeviceEncryption.ENCRYPTED)

    private class DevicesOnly(private val listing: MobileDeviceListing) : GoogleWorkspaceClient by FixtureDomain.client {
        val calls = AtomicInteger()
        var own: Set<String> = emptySet()
        override fun getMobileDevices(budget: Duration, ownAddresses: Set<String>): MobileDeviceListing {
            calls.incrementAndGet()
            own = ownAddresses
            assertThat(budget).isEqualTo(MobileDeviceRead.BUDGET)
            return listing
        }
    }

    private fun email(id: String) = "$id@fixture.example"
    private fun seat(t: UUID, id: String) = ReclamationCalculator.seatIdFor(t, id)
    private fun roster(): Roster = Roster(FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments())

    private fun tenant(tag: String, grant: Boolean = true): Tenant {
        val t = tenants.create("C-md-$tag", "md-$tag.test")
        credentials.save(t.id, "admin@md-$tag.test", "rt", OAuthScopes.SENSITIVE + if (grant) listOf(OAuthScopes.DEVICES_READ) else emptyList())
        return t
    }

    @Test
    fun `a read matches devices to seats with their state, counts the unmatched, and stores nothing that names a device`() {
        val t = tenant("match")
        val job = jobs.create(t.id, 90)
        val listing = MobileDeviceListing(
            MobileDeviceReadState.READ,
            listOf(
                device(email("bs-suspended-0")),
                device(email("bs-active-0").uppercase(), compromised = DeviceCompromised.COMPROMISED),
                device(email("bs-active-1"), email("bs-active-2"), id = "shared"),
                device("someone@elsewhere.example", id = "outside"),
            ),
            pages = 1,
        )
        val client = DevicesOnly(listing)
        stage().run(t, job, client, roster())
        assertThat(client.own).describedAs("the scan's users, for what the evidence keeps verbatim").contains(email("bs-active-0")).hasSize(roster().users.size)
        val scan = repo.scan(t.id, job.id)!!
        assertThat(scan.status).isEqualTo(MobileDeviceScanStatus.READ)
        assertThat(scan.devicesSeen).isEqualTo(4)
        assertThat(scan.unmatchedDevices).isOne()
        val rows = repo.devices(t.id, job.id)
        assertThat(rows.map { it.seatId to it.accountState }).containsExactlyInAnyOrder(
            seat(t.id, "bs-suspended-0") to DeviceAccountState.SUSPENDED,
            seat(t.id, "bs-active-0") to DeviceAccountState.ACTIVE,
            seat(t.id, "bs-active-1") to DeviceAccountState.ACTIVE,
            seat(t.id, "bs-active-2") to DeviceAccountState.ACTIVE,
        )
        assertThat(rows.single { it.seatId == seat(t.id, "bs-active-0") }.compromised).isEqualTo(DeviceCompromised.COMPROMISED)
        assertThat(repo.countsBySeat(t.id, job.id, listOf(seat(t.id, "bs-active-1"), seat(t.id, "bs-dormant-0")))).isEqualTo(mapOf(seat(t.id, "bs-active-1") to 1))
        val columns = jdbc.sql("select column_name from information_schema.columns where table_name = 'mobile_device_seen'").query(String::class.java).list()
        assertThat(columns).doesNotContain("email", "resource_id", "device_id", "imei", "serial_number", "name")
        val stored = jdbc.sql("select row_to_json(d)::text from mobile_device_seen d where tenant_id = ?").param(t.id).query(String::class.java).list().joinToString()
        assertThat(stored).doesNotContain("fixture.example", "elsewhere", "shared", "outside")
    }

    @Test
    fun `without the scope on the scan's token the stage stores NOT_GRANTED and asks Google nothing`() {
        val t = tenant("nogrant", grant = false)
        val job = jobs.create(t.id, 90)
        val client = DevicesOnly(MobileDeviceListing(MobileDeviceReadState.READ, listOf(device(email("bs-active-0")))))
        stage().run(t, job, client, roster())
        assertThat(client.calls.get()).isZero()
        assertThat(repo.scan(t.id, job.id)!!.status).isEqualTo(MobileDeviceScanStatus.NOT_GRANTED)
        assertThat(repo.devices(t.id, job.id)).isEmpty()
    }

    @Test
    fun `ruling 1007 - a refusal is REFUSED, other unread is FAILED, a stopped read is PARTIAL with its rows`() {
        val t = tenant("states")
        fun run(listing: MobileDeviceListing): Pair<MobileDeviceScanStatus, Int> {
            val job = jobs.create(t.id, 90)
            stage().run(t, job, DevicesOnly(listing), roster())
            return repo.scan(t.id, job.id)!!.status to repo.devices(t.id, job.id).size
        }
        assertThat(run(MobileDeviceListing.unavailable(MobileDeviceRead.PERMISSION_DENIED))).isEqualTo(MobileDeviceScanStatus.REFUSED to 0)
        assertThat(run(MobileDeviceListing.unavailable("REFUSED:HTTP_403:forbidden"))).isEqualTo(MobileDeviceScanStatus.REFUSED to 0)
        assertThat(run(MobileDeviceListing.unavailable(MobileDeviceRead.TRANSIENT_ERROR))).isEqualTo(MobileDeviceScanStatus.FAILED to 0)
        assertThat(run(MobileDeviceListing.unavailable(MobileDeviceRead.NOT_READABLE))).isEqualTo(MobileDeviceScanStatus.FAILED to 0)
        assertThat(run(MobileDeviceListing(MobileDeviceReadState.PARTIAL, listOf(device(email("bs-active-0"))), MobileDeviceRead.PAGE_CAP, 30)))
            .isEqualTo(MobileDeviceScanStatus.PARTIAL to 1)
    }

    @Test
    fun `the preview list turns the read on for the listed customer only`() {
        val listed = tenant("preview-a")
        val other = tenant("preview-b")
        val s = stage(on = false, preview = " C-md-preview-a , ")
        assertThat(s.enabled(listed)).isTrue()
        assertThat(s.enabled(other)).isFalse()
        val job = jobs.create(other.id, 90)
        val client = DevicesOnly(MobileDeviceListing(MobileDeviceReadState.READ, emptyList()))
        s.run(other, job, client, roster())
        assertThat(client.calls.get()).isZero()
        assertThat(repo.scan(other.id, job.id)).isNull()
    }

    @Test
    fun `ruling 1020 - a grant made after the scan's start is noticed, one held at the start is not`() {
        val t = tenant("since", grant = false)
        val atStart = stage().scopesAtStart(t)!!
        assertThat(stage().grantedSince(t, atStart)).isFalse()
        credentials.save(t.id, "admin@md-since.test", "rt", OAuthScopes.SENSITIVE + OAuthScopes.DEVICES_READ)
        assertThat(stage().grantedSince(t, atStart)).isTrue()
        assertThat(stage().grantedSince(t, stage().scopesAtStart(t)!!)).isFalse()
        assertThat(stage(on = false).scopesAtStart(t)).isNull()
        assertThat(stage(on = false).grantedSince(t, atStart)).isFalse()
    }

    @Test
    fun `Spring hands the scan orchestrator the device stage, off by default`() {
        val field = ScanOrchestrator::class.java.getDeclaredField("mobileDevices").apply { isAccessible = true }
        val wired = field.get(orchestrator) as MobileDeviceStage?
        assertThat(wired).isNotNull()
        assertThat(wired!!.enabled(tenants.create("C-md-wired", "md-wired.test"))).describedAs("MOBILE_DEVICES_ENABLED unset").isFalse()
    }

    private fun orchestrator(devices: MobileDeviceStage?) = ScanOrchestrator(
        tenants, jobs, results, evidence, objectMapper, rosterStage, dormancyStage, SyncTaskExecutor(), SyncTaskExecutor(),
        failures, aiSeatStage, hygieneStage, forwardingStage, editionStage, leaverStage, addOnStage, adminLogStage, adminAccountStage,
        mailDnsStage, customerReportStage, recompute, securityReadStage, Duration.ofSeconds(60), mobileDevices = devices,
    )

    @Test
    fun `a device read that throws leaves the scan finished, with the read stored as failed`() {
        seedPrices()
        val t = tenant("throws")
        val throwing = object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun getMobileDevices(budget: Duration, ownAddresses: Set<String>): MobileDeviceListing = throw IllegalStateException("simulated bug in the device read")
        }
        val job = orchestrator(stage()).runNow(t.id, FixtureDomain.THRESHOLD_DAYS, throwing, FixtureDomain.TODAY)
        assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(results.verdicts(t.id, job.id)).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
        val scan = repo.scan(t.id, job.id)!!
        assertThat(scan.status).isEqualTo(MobileDeviceScanStatus.FAILED)
        assertThat(scan.reason).isEqualTo(MobileDeviceStage.STAGE_ERROR)
    }

    @Test
    fun `ruling 1001 - with the flag off a scan is what it was without the stage, with no request, no row, the same evidence and figures`() {
        seedPrices()
        fun scan(tag: String, devices: MobileDeviceStage?): Triple<UUID, UUID, DevicesOnly> {
            val t = tenant("parity-$tag")
            val client = DevicesOnly(MobileDeviceListing(MobileDeviceReadState.READ, listOf(device(email("bs-suspended-0"))), pages = 1))
            val job = orchestrator(devices).runNow(t.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
            assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
            return Triple(t.id, job.id, client)
        }
        val (tNone, jNone, _) = scan("none", null)
        val (tOff, jOff, offClient) = scan("off", stage(on = false))
        val (tOn, jOn, onClient) = scan("on", stage(on = true))

        assertThat(offClient.calls.get()).isZero()
        assertThat(onClient.calls.get()).isOne()
        fun same(text: String) = text.replace(Regex("md-parity-(none|off|on)\\.test"), "D")
        fun endpoints(t: UUID, j: UUID) = evidence.all(t, j).map { it.api to same(it.endpoint) }.sortedBy { "${it.first} ${it.second}" }
        assertThat(endpoints(tOff, jOff)).isEqualTo(endpoints(tNone, jNone))
        assertThat(endpoints(tOn, jOn) - endpoints(tNone, jNone).toSet()).containsExactly("directory" to "mobiledevices.list")
        fun bodies(t: UUID, j: UUID) = evidence.all(t, j).map { same(it.responseBody) }.sorted()
        assertThat(bodies(tOff, jOff)).isEqualTo(bodies(tNone, jNone))
        MobileDeviceRepository.TABLES.forEach { table ->
            assertThat(jdbc.sql("select count(*) from $table where tenant_id in (?, ?)").params(tNone, tOff).query(Int::class.java).single()).describedAs(table).isZero()
        }
        assertThat(repo.devices(tOn, jOn)).hasSize(1)
        fun verdicts(t: UUID, j: UUID) = results.verdicts(t, j).map { Triple(it.state, it.daysInactive, it.determiningSignal) }.sortedBy { it.toString() }
        fun savings(t: UUID, j: UUID) = results.savingsLines(t, j).let { ls -> ls.size to ls.sumOf { it.monthlyAmount?.minorUnits ?: 0L } }
        assertThat(verdicts(tOff, jOff)).isEqualTo(verdicts(tNone, jNone))
        assertThat(verdicts(tOn, jOn)).isEqualTo(verdicts(tNone, jNone))
        assertThat(savings(tOn, jOn)).isEqualTo(savings(tNone, jNone))
        assertThat(jobs.find(tOn, jOn)!!.status).isEqualTo(jobs.find(tNone, jNone)!!.status)
    }
}
