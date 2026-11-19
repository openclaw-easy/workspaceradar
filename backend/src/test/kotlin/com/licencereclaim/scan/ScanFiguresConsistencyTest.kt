package com.licencereclaim.scan

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.google.UsageReport
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.AiScanRecord
import com.licencereclaim.persistence.AiSeatRepository
import com.licencereclaim.persistence.EditionScanRecord
import com.licencereclaim.persistence.EditionScanRepository
import com.licencereclaim.persistence.ForwardingRepository
import com.licencereclaim.persistence.ForwardingRow
import com.licencereclaim.persistence.ForwardingScanRecord
import com.licencereclaim.persistence.HygieneRepository
import com.licencereclaim.persistence.HygieneScanRecord
import com.licencereclaim.persistence.JobNoLongerInFlightException
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.ScanTrigger
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricedLicence
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Audit 2026-10-10, findings 2, 3, 4, 5 and 7: every figure a scan stores stays the one that scan
 * measured, in the currency it was computed in (CLAUDE.md Rule 9), whatever ran beside it.
 */
class ScanFiguresConsistencyTest(
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val results: ScanResultRepository,
    @Autowired val seats: SeatRepository,
    @Autowired val prices: SkuPriceRepository,
    @Autowired val recompute: SavingsRecomputeService,
    @Autowired val failures: ScanFailureWriter,
    @Autowired val aiSeats: AiSeatRepository,
    @Autowired val hygiene: HygieneRepository,
    @Autowired val forwarding: ForwardingRepository,
    @Autowired val adminLogs: com.licencereclaim.persistence.AdminLogRepository,
    @Autowired val editions: EditionScanRepository,
    @Autowired val leaverStorage: com.licencereclaim.persistence.LeaverStorageRepository,
    @Autowired val transactions: TransactionTemplate,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {

    private fun seedPrices() {
        FixtureDomain.listPrices.forEach { price ->
            jdbc.sql(
                """insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from)
                   values (?, ?, ?, ?, ?)
                   on conflict (sku_id, currency, effective_from, source) do nothing""",
            ).params(price.skuId, price.monthlyPrice.currency.name, price.monthlyPrice.minorUnits, price.source, price.effectiveFrom).update()
        }
    }

    private fun scan(tenantId: UUID, client: GoogleWorkspaceClient = FixtureDomain.client) =
        orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)

    private fun count(table: String, jobId: UUID) =
        jdbc.sql("select count(*) from $table where scan_job_id = ?").param(jobId).query(Int::class.java).single()

    // --- Finding 2: a scan's last-login comparison is that scan's, not the latest roster's ---

    @Test
    fun `an older scan's last-login figures do not move when a later roster rewrites the seats`() {
        seedPrices()
        val tenant = tenants.create("C-fig-login", "fig-login.test")
        val job = scan(tenant.id)
        val count = results.lastLoginMisleadingCount(tenant.id, job.id)
        assertThat(count).isPositive()

        // What any later roster stage does -- even one whose scan then fails.
        jdbc.sql("update seat set last_login_time = now() where tenant_id = ?").param(tenant.id).update()

        assertThat(results.lastLoginMisleadingCount(tenant.id, job.id)).isEqualTo(count)
        assertThat(results.seatRowCount(tenant.id, job.id, null, lastLoginMisleadingOnly = true)).isEqualTo(count)
        assertThat(results.seatRows(tenant.id, job.id, null, 500, 0).count { it.lastLoginMisleading }).isEqualTo(count)
    }

    @Test
    fun `a verdict written before the snapshot existed still falls back to the seat's own value`() {
        seedPrices()
        val tenant = tenants.create("C-fig-login-old", "fig-login-old.test")
        val job = scan(tenant.id)
        assertThat(results.lastLoginMisleadingCount(tenant.id, job.id)).isPositive()
        // As a release from before V18 wrote it.
        jdbc.sql("update dormancy_verdict set last_login_time = null, last_login_captured = false where scan_job_id = ?").param(job.id).update()
        jdbc.sql("update seat set last_login_time = now() where tenant_id = ?").param(tenant.id).update()

        assertThat(results.lastLoginMisleadingCount(tenant.id, job.id)).isZero()
    }

    // --- Finding 3: currency change, price override and a scan's own repricing are serialised ---

    @Test
    fun `a currency change waits for a scan being created, then refuses because it is in flight`() {
        val tenant = tenants.create("C-fig-lock", "fig-lock.test")
        val created = CountDownLatch(1)
        val release = CountDownLatch(1)
        val creator = CompletableFuture.runAsync {
            transactions.executeWithoutResult {
                jobs.createIfIdle(tenant.id, 90, ScanTrigger.MANUAL)
                created.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        assertThat(created.await(10, TimeUnit.SECONDS)).isTrue()

        val change = CompletableFuture.supplyAsync { recompute.changeCurrency(tenant.id, Currency.USD) }
        assertThatThrownBy { change.get(500, TimeUnit.MILLISECONDS) }
            .describedAs("must wait for the tenant lock the scan's creation holds")
            .isInstanceOf(TimeoutException::class.java)
        release.countDown()
        creator.get(10, TimeUnit.SECONDS)

        assertThat(change.get(10, TimeUnit.SECONDS)).describedAs("the scan that blocked it").isNotNull()
        assertThat(tenants.find(tenant.id)!!.currency).isEqualTo(Currency.EUR)
    }

    @Test
    fun `a scan whose tenant changed currency under it publishes every figure in the new currency`() {
        seedPrices()
        val tenant = tenants.create("C-fig-cur", "fig-cur.test")
        // A change that slipped past the lock (as before this fix): the scan priced in EUR.
        val switching = object : GoogleWorkspaceClient by FixtureDomain.client {
            var switched = false
            override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport {
                if (!switched) {
                    switched = true
                    jdbc.sql("update tenant set currency = 'USD' where id = ?").param(tenant.id).update()
                }
                return FixtureDomain.client.getUserUsageReport(date, parameters)
            }
        }

        val job = scan(tenant.id, switching)

        assertThat(job.status).isIn(ScanStatus.COMPLETE, ScanStatus.PARTIAL)
        val lines = results.savingsLines(tenant.id, job.id)
        assertThat(lines).isNotEmpty()
        // No USD list price exists, so nothing may carry an amount: an EUR amount under a USD label is the bug.
        assertThat(lines).allSatisfy { assertThat(it.monthlyAmount).isNull() }
        assertThat(jdbc.sql("select distinct currency from savings_line where scan_job_id = ?").param(job.id).query(String::class.java).list().map { it.trim() })
            .containsExactly("USD")
        assertThat(job.committedMonthlyMinor).isNull()
    }

    @Test
    fun `a price override is checked against the currency read under the lock`() {
        val tenant = tenants.create("C-fig-override", "fig-override.test")
        assertThat(recompute.changeCurrency(tenant.id, Currency.USD)).isNull()

        // The controller read EUR before the change landed.
        assertThatThrownBy { recompute.applyPriceOverride(tenant.id, FixtureDomain.listPrices.first().skuId, Money(500, Currency.EUR), "admin@t.test") }
            .isInstanceOf(PriceCurrencyMismatchException::class.java)
        assertThat(prices.overrides(tenant.id)).isEmpty()
    }

    // --- Finding 4: a FAILED scan's committed figure follows the currency too ---

    @Test
    fun `a failed scan's committed spend is repriced when the currency changes`() {
        seedPrices()
        val tenant = tenants.create("C-fig-failed", "fig-failed.test")
        val noUsage = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(), usageByDate = emptyMap(),
        )
        val failed = scan(tenant.id, noUsage)
        assertThat(failed.status).isEqualTo(ScanStatus.FAILED)
        assertThat(failed.committedMonthlyMinor).isNotNull()

        assertThat(recompute.changeCurrency(tenant.id, Currency.USD)).isNull()

        val after = jobs.find(tenant.id, failed.id)!!
        assertThat(after.committedMonthlyMinor).describedAs("no USD price: unknown, never the EUR figure").isNull()
        assertThat(after.unpricedSeatCount).isEqualTo(after.seatCount)
    }

    // --- Finding 5: optional stages never write behind a terminal job, and failure clears them ---

    @Test
    fun `optional stages refuse to write once the job has failed`() {
        val tenant = tenants.create("C-fig-late", "fig-late.test")
        val job = jobs.create(tenant.id, 90)
        failures.failAndClear(tenant.id, job.id, StaleJobReaper.ERROR_CODE, "reaped by the test")
        val now = Instant.now()

        assertThatThrownBy { aiSeats.save(tenant.id, job.id, AiScanRecord(false, null, "X", null, null, false, 0), emptyList()) }
            .isInstanceOf(JobNoLongerInFlightException::class.java)
        assertThatThrownBy { hygiene.save(tenant.id, job.id, HygieneScanRecord(false, "X", null), emptyList()) }
            .isInstanceOf(JobNoLongerInFlightException::class.java)
        assertThatThrownBy { forwarding.save(tenant.id, job.id, ForwardingScanRecord(false, "X", now, now), emptyList()) }
            .isInstanceOf(JobNoLongerInFlightException::class.java)
        assertThatThrownBy { editions.save(tenant.id, job.id, EditionScanRecord(false, null, null, null, "X", null)) }
            .isInstanceOf(JobNoLongerInFlightException::class.java)
        assertThatThrownBy { leaverStorage.save(tenant.id, job.id, LocalDate.of(2026, 9, 1), emptyMap()) }
            .isInstanceOf(JobNoLongerInFlightException::class.java)
        assertThatThrownBy {
            adminLogs.save(tenant.id, job.id, com.licencereclaim.persistence.AdminLogScanRecord(false, "X", now, emptySet(), emptySet(), emptySet(), 0), emptyList())
        }.isInstanceOf(JobNoLongerInFlightException::class.java)
        // Stage 1's licence save too (2026-10-25 audit: it was the one save without the lock).
        assertThatThrownBy { results.saveLicences(tenant.id, job.id, emptyMap(), emptyList()) }
            .isInstanceOf(JobNoLongerInFlightException::class.java)

        listOf("ai_scan", "hygiene_scan", "forwarding_scan", "edition_scan", "admin_log_scan").forEach {
            assertThat(count(it, job.id)).describedAs(it).isZero()
        }
    }

    @Test
    fun `failing a job clears its leaver storage rows`() {
        val tenant = tenants.create("C-fig-leaver", "fig-leaver.test")
        val job = scan(tenant.id)
        assertThat(count("seat_leaver_storage", job.id)).isEqualTo(5)
        jdbc.sql("update scan_job set status = 'ROSTER_READY' where id = ?").param(job.id).update()

        assertThat(failures.failAndClear(tenant.id, job.id, "SCAN_ERROR", null)).isTrue()

        assertThat(count("seat_leaver_storage", job.id)).isZero()
    }

    @Test
    fun `failing a job clears the forwarding and edition rows too`() {
        val tenant = tenants.create("C-fig-clear", "fig-clear.test")
        val job = jobs.create(tenant.id, 90)
        val now = Instant.now()
        forwarding.save(tenant.id, job.id, ForwardingScanRecord(true, null, now, now), listOf(ForwardingRow("a@t.test", "out.test", now)))
        editions.save(tenant.id, job.id, EditionScanRecord(true, LocalDate.of(2026, 9, 1), 1, 2, null, false))
        listOf("forwarding_scan", "mail_forwarding", "edition_scan").forEach { assertThat(count(it, job.id)).describedAs(it).isOne() }

        assertThat(failures.failAndClear(tenant.id, job.id, "SCAN_ERROR", null)).isTrue()

        listOf("forwarding_scan", "mail_forwarding", "edition_scan").forEach { assertThat(count(it, job.id)).describedAs(it).isZero() }
    }

    // --- Finding 7: one (user, SKU) listed twice by the Licensing API ---

    @Test
    fun `a licence listed twice is stored once`() {
        val tenant = tenants.create("C-fig-dup", "fig-dup.test")
        val job = jobs.create(tenant.id, 90)
        val user = GoogleUser("u1", "u1@t.test", false, false, "/", Instant.parse("2024-01-01T00:00:00Z"), null)
        val seatId = seats.upsertAll(tenant.id, listOf(user)).getValue("u1")
        val licence = LicenceAssignment("u1", "prod", "sku-a", "SKU A")

        results.saveLicences(tenant.id, job.id, mapOf("u1" to seatId), listOf(licence, licence))
        results.saveSavingsLines(
            tenant.id, job.id,
            List(2) { PricedLicence(seatId, "sku-a", Money(500, Currency.EUR), PriceProvenance.LIST_PRICE_ESTIMATE) },
            realisableNow = true,
        )

        assertThat(count("seat_licence", job.id)).isOne()
        assertThat(count("savings_line", job.id)).isOne()
    }

    @Test
    fun `a scan whose Licensing pages repeat a licence completes with the same figures`() {
        seedPrices()
        val baseline = scan(tenants.create("C-fig-dup-base", "fig-dup-base.test").id)
        val tenant = tenants.create("C-fig-dup-run", "fig-dup-run.test")
        val repeating = object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun listLicenceAssignments() = FixtureDomain.client.listLicenceAssignments().let { it + it }
        }

        val job = scan(tenant.id, repeating)

        assertThat(job.status).isEqualTo(baseline.status)
        assertThat(job.committedMonthlyMinor).isEqualTo(baseline.committedMonthlyMinor)
        assertThat(results.savingsLines(tenant.id, job.id).mapNotNull { it.monthlyAmount?.minorUnits }.sum())
            .isEqualTo(results.savingsLines(baseline.tenantId, baseline.id).mapNotNull { it.monthlyAmount?.minorUnits }.sum())
        assertThat(results.verdicts(tenant.id, job.id).count { it.state == DormancyState.DORMANT })
            .isEqualTo(results.verdicts(baseline.tenantId, baseline.id).count { it.state == DormancyState.DORMANT })
    }
}
