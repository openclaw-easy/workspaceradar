package com.licencereclaim.scan

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.PostgresTestBase
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.RecordingGoogleWorkspaceClient
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient

/**
 * Regression coverage for [DormancyStage]. Pinned to [FixtureDomain]'s known-correct 316-seat
 * composition: 60 dormant seats, 91_690 minor (916.90 EUR) of it priced (see that object's
 * KDoc for the arithmetic).
 *
 * [DormancyStage] no longer wraps or fetches the roster itself (Task 15 fix round 2, finding
 * 1) -- that is [ScanOrchestrator]'s job in the shipped path. Tests here that call the stage
 * directly reproduce that composition explicitly: run [RosterStage] first and pass its
 * [RosterResult.roster] straight into [DormancyStage.run].
 */
class DormancyStageTest(
    @Autowired val dormancyStage: DormancyStage,
    @Autowired val rosterStage: RosterStage,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val results: ScanResultRepository,
    @Autowired val prices: SkuPriceRepository,
    @Autowired val evidence: EvidenceRepository,
    @Autowired val objectMapper: ObjectMapper,
    @Autowired val jdbc: JdbcClient,
    @Autowired val orchestrator: ScanOrchestrator,
) : PostgresTestBase() {

    private fun seedPrices() {
        FixtureDomain.listPrices.forEach { price ->
            jdbc.sql(
                """insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from)
                   values (?, ?, ?, ?, ?)
                   on conflict (sku_id, currency, effective_from, source) do nothing""",
            ).params(
                price.skuId, price.monthlyPrice.currency.name, price.monthlyPrice.minorUnits,
                price.source, price.effectiveFrom,
            ).update()
        }
    }

    @Test
    fun `the fixture domain persists a 916_90 EUR figure end to end`() {
        seedPrices()
        val tenant = tenants.create("C-dormancy-fixture", "dormancy-fixture.test")
        val job = jobs.create(tenant.id, FixtureDomain.THRESHOLD_DAYS)
        val rosterResult = rosterStage.run(tenant, job, FixtureDomain.client, FixtureDomain.TODAY)

        val result = dormancyStage.run(tenant, job, FixtureDomain.client, FixtureDomain.TODAY, rosterResult.roster)

        assertThat(result.snapshotDate).isEqualTo(FixtureDomain.SNAPSHOT_DATE)
        assertThat(result.fetchedDates).containsExactlyInAnyOrderElementsOf(result.sampledDates)

        val lines = results.savingsLines(tenant.id, job.id)
        val dormantTotal = lines.filter { it.monthlyAmount != null }
            .fold(Money.zero(Currency.EUR)) { acc, l -> acc + l.monthlyAmount!! }
        assertThat(dormantTotal).isEqualTo(Money(FixtureDomain.EXPECTED_REALISABLE_MINOR, Currency.EUR))

        val verdicts = results.verdicts(tenant.id, job.id)
        assertThat(verdicts).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
    }

    @Test
    fun `a domain whose every sampled report is empty raises rather than persisting verdicts`() {
        val empty = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = emptyMap(),
        )
        val tenant = tenants.create("C-dormancy-empty", "dormancy-empty.test")
        val job = jobs.create(tenant.id, FixtureDomain.THRESHOLD_DAYS)
        val rosterResult = rosterStage.run(tenant, job, empty, FixtureDomain.TODAY)

        assertThatThrownBy { dormancyStage.run(tenant, job, empty, FixtureDomain.TODAY, rosterResult.roster) }
            .isInstanceOf(com.licencereclaim.google.NoUsageDataException::class.java)

        assertThat(results.verdicts(tenant.id, job.id)).isEmpty()
    }

    @Test
    fun `a missed sample date degrades confidence instead of failing`() {
        seedPrices()
        val fullParameters = ActivitySignalMapper().parameterNames()
        val usageByDate = FixtureDomain.sampleDates.associateWith { date ->
            FixtureDomain.client.getUserUsageReport(date, fullParameters).rows
        }
        val available = FixtureDomain.sampleDates.toSet() - FixtureDomain.sampleDates[2]
        val degraded = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = usageByDate,
            availableDates = available,
        )
        val tenant = tenants.create("C-dormancy-partial", "dormancy-partial.test")
        val job = jobs.create(tenant.id, FixtureDomain.THRESHOLD_DAYS)
        val rosterResult = rosterStage.run(tenant, job, degraded, FixtureDomain.TODAY)

        val result = dormancyStage.run(tenant, job, degraded, FixtureDomain.TODAY, rosterResult.roster)

        assertThat(result.fetchedDates.containsAll(result.sampledDates)).isFalse()
        val verdicts = results.verdicts(tenant.id, job.id)
        assertThat(verdicts).anySatisfy { assertThat(it.confidence).isEqualTo(Confidence.DEGRADED) }
    }

    @Test
    fun `re-running the stage overwrites its own rows and nothing else`() {
        seedPrices()
        val tenant = tenants.create("C-dormancy-rerun", "dormancy-rerun.test")
        val job = jobs.create(tenant.id, FixtureDomain.THRESHOLD_DAYS)
        val rosterResult = rosterStage.run(tenant, job, FixtureDomain.client, FixtureDomain.TODAY)

        dormancyStage.run(tenant, job, FixtureDomain.client, FixtureDomain.TODAY, rosterResult.roster)
        val firstVerdictCount = results.verdicts(tenant.id, job.id).size
        val firstActivityCount = countActivity(job.id)

        dormancyStage.run(tenant, job, FixtureDomain.client, FixtureDomain.TODAY, rosterResult.roster)
        val secondVerdictCount = results.verdicts(tenant.id, job.id).size
        val secondActivityCount = countActivity(job.id)

        assertThat(secondVerdictCount).isEqualTo(firstVerdictCount)
        assertThat(secondActivityCount).isEqualTo(firstActivityCount)
        assertThat(firstVerdictCount).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
    }

    /**
     * Wraps the client manually before calling either stage, reproducing exactly what
     * [ScanOrchestrator.runPipeline] does -- wrap once, hand the same wrapped instance to
     * both stages -- since [DormancyStage] itself no longer wraps anything.
     */
    @Test
    fun `evidence is recorded for the usage reports`() {
        seedPrices()
        val tenant = tenants.create("C-dormancy-evidence", "dormancy-evidence.test")
        val job = jobs.create(tenant.id, FixtureDomain.THRESHOLD_DAYS)
        val recording = RecordingGoogleWorkspaceClient(FixtureDomain.client, evidence, tenant.id, job.id, objectMapper)
        val rosterResult = rosterStage.run(tenant, job, recording, FixtureDomain.TODAY)

        dormancyStage.run(tenant, job, recording, FixtureDomain.TODAY, rosterResult.roster)

        val apis = evidence.all(tenant.id, job.id).map { it.api }
        assertThat(apis).contains("reports")
    }

    @Test
    fun `a domain whose Google refuses the mail-app keys still finishes, reads without them and says so`() {
        seedPrices()
        val tenant = tenants.create("C-dorm-reject", "dorm-reject.test")
        val full = ActivitySignalMapper().parameterNames()
        val refusing = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, full).rows },
            rejectedParameters = ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS.toSet(),
        )
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, refusing, FixtureDomain.TODAY)

        assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(job.optionalSignalsDropped).isTrue()
        assertThat(refusing.reportDates).isNotEmpty()
        assertThat(results.savingsLines(tenant.id, job.id).sumOf { it.monthlyAmount?.minorUnits ?: 0L })
            .isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR)
    }

    @Test
    fun `a domain that accepts them records them read, and the first scan is no change of signal set`() {
        seedPrices()
        val tenant = tenants.create("C-dorm-accept", "dorm-accept.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        assertThat(job.optionalSignalsDropped).isFalse()
        assertThat(job.signalSetChanged).isFalse()
    }

    @Test
    fun `reading the keys after a scan that dropped them is a change of signal set, and the scan after that is not`() {
        seedPrices()
        val tenant = tenants.create("C-dorm-change", "dorm-change.test")
        val full = ActivitySignalMapper().parameterNames()
        val usage = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, full).rows }
        val users = FixtureDomain.client.listUsers()
        val licences = FixtureDomain.client.listLicenceAssignments()
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS,
            FakeGoogleWorkspaceClient(users, licences, usage, rejectedParameters = ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS.toSet()), FixtureDomain.TODAY)
        val second = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FakeGoogleWorkspaceClient(users, licences, usage), FixtureDomain.TODAY)
        val third = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FakeGoogleWorkspaceClient(users, licences, usage), FixtureDomain.TODAY)
        assertThat(second.signalSetChanged).isTrue()
        assertThat(third.signalSetChanged).isFalse()
    }

    private fun countActivity(jobId: java.util.UUID): Int =
        jdbc.sql("select count(*) from seat_activity where scan_job_id = ?")
            .param(jobId).query(Int::class.java).single()
}
