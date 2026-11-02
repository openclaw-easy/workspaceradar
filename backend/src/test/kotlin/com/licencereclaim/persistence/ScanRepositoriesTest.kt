package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Instant
import java.time.LocalDate

class ScanRepositoriesTest(
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val seats: SeatRepository,
    @Autowired val prices: SkuPriceRepository,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {

    private fun user(id: String, suspended: Boolean = false) = GoogleUser(
        id = id, primaryEmail = "$id@t.test", suspended = suspended, archived = false,
        orgUnitPath = "/", creationTime = Instant.parse("2024-01-01T00:00:00Z"), lastLoginTime = null,
    )

    @Test
    fun `a second scan upserts seats rather than colliding`() {
        val tenant = tenants.create("C-second", "second.test")
        val first = seats.upsertAll(tenant.id, listOf(user("u1"), user("u2")))
        val second = seats.upsertAll(tenant.id, listOf(user("u1", suspended = true), user("u2")))
        assertThat(second).containsExactlyInAnyOrderEntriesOf(first)
        assertThat(seats.count(tenant.id)).isEqualTo(2)
        val suspended = jdbc.sql("select suspended from seat where tenant_id = ? and google_user_id = 'u1'")
            .param(tenant.id).query(Boolean::class.java).single()
        assertThat(suspended).isTrue()
    }

    @Test
    fun `the Directory's admin flag is kept on the seat, Google's no lifts it, silence does not`() {
        val tenant = tenants.create("C-isadmin", "isadmin.test")
        val ids = seats.upsertAll(tenant.id, listOf(user("u1").copy(isAdmin = true), user("u2")))
        assertThat(seats.adminSeatIds(tenant.id)).containsExactly(ids.getValue("u1"))
        seats.upsertAll(tenant.id, listOf(user("u1"), user("u2").copy(isAdmin = true)))
        assertThat(seats.adminSeatIds(tenant.id)).describedAs("a roster naming neither flag does not un-protect u1").containsExactlyInAnyOrder(ids.getValue("u1"), ids.getValue("u2"))
        seats.upsertAll(tenant.id, listOf(user("u1").copy(isAdmin = false)))
        assertThat(seats.adminSeatIds(tenant.id)).containsExactly(ids.getValue("u2"))
    }

    @Test
    fun `a seat id is the deterministic id the calculator derives`() {
        val tenant = tenants.create("C-det", "det.test")
        val ids = seats.upsertAll(tenant.id, listOf(user("u-stable")))
        assertThat(ids["u-stable"])
            .isEqualTo(com.licencereclaim.scan.ReclamationCalculator.seatIdFor(tenant.id, "u-stable"))
    }

    @Test
    fun `SeatRepository find is tenant-scoped`() {
        val a = tenants.create("C-seat-find-a", "seat-find-a.test")
        val b = tenants.create("C-seat-find-b", "seat-find-b.test")
        val seatId = seats.upsertAll(a.id, listOf(user("u1"))).getValue("u1")

        val found = seats.find(a.id, seatId)
        assertThat(found).isNotNull()
        assertThat(found!!.primaryEmail).isEqualTo("u1@t.test")
        assertThat(seats.find(b.id, seatId)).isNull()
    }

    @Test
    fun `one tenant cannot read another tenant's scan job`() {
        val a = tenants.create("C-a", "a.test")
        val b = tenants.create("C-b", "b.test")
        val job = jobs.create(a.id, 90)
        assertThat(jobs.find(a.id, job.id)).isNotNull()
        assertThat(jobs.find(b.id, job.id)).isNull()
    }

    @Test
    fun `list prices come back in a deterministic order`() {
        jdbc.sql(
            """insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from)
               values ('sku', 'EUR', 1600, 'source-b', date '2025-01-01'),
                      ('sku', 'EUR', 1500, 'source-a', date '2025-01-01')""",
        ).update()
        val first = prices.listPrices(Currency.EUR, PlanType.UNKNOWN, LocalDate.of(2026, 9, 22))
        val again = prices.listPrices(Currency.EUR, PlanType.UNKNOWN, LocalDate.of(2026, 9, 22))
        assertThat(first.map { it.source }).isEqualTo(again.map { it.source })
        assertThat(first.map { it.source }).isSorted()
    }

    @Test
    fun `an override round trips as admin declared money`() {
        val tenant = tenants.create("C-ovr", "ovr.test")
        prices.upsertOverride(tenant.id, "sku", Money(1000, Currency.EUR), "admin@ovr.test")
        assertThat(prices.overrides(tenant.id)["sku"]?.monthlyPrice).isEqualTo(Money(1000, Currency.EUR))
    }

    /**
     * Task 19 fix round 3: `scan_job.sampled_dates`/`fetched_dates` are null until
     * [ScanResultRepository.saveSampleDates] writes them, inside the same transaction as the
     * verdicts they describe -- see that method's KDoc, and
     * [com.licencereclaim.scan.DormancyStageAtomicityTest] for the round-trip and atomicity
     * coverage now that the write lives there rather than on this repository. An earlier round
     * of this fix put a `ScanJobRepository.saveSampleDates` mutator here, as a second, later,
     * independent commit -- removed, not deprecated, once that was identified as reopening the
     * exact bug this task closes (see the task report's fix-3 section).
     */
    @Test
    fun `sampled and fetched dates are null until a scan actually records them`() {
        val tenant = tenants.create("C-sample-dates", "sample-dates.test")
        val job = jobs.create(tenant.id, 90)
        assertThat(job.sampledDates).isNull()
        assertThat(job.fetchedDates).isNull()
    }

    @Test
    fun `job status transitions are recorded`() {
        val tenant = tenants.create("C-status", "status.test")
        val job = jobs.create(tenant.id, 90)
        assertThat(job.status).isEqualTo(ScanStatus.QUEUED)
        jobs.markRosterReady(tenant.id, job.id, seatCount = 2, committedMonthlyMinor = 3450, unpricedSeatCount = 0)
        val rosterReady = jobs.find(tenant.id, job.id)!!
        assertThat(rosterReady.status).isEqualTo(ScanStatus.ROSTER_READY)
        assertThat(rosterReady.seatCount).isEqualTo(2)
        assertThat(rosterReady.committedMonthlyMinor).isEqualTo(3450)
        assertThat(rosterReady.unpricedSeatCount).isEqualTo(0)
        assertThat(jobs.markFinished(tenant.id, job.id, ScanStatus.COMPLETE, LocalDate.of(2026, 9, 16))).isTrue()
        val done = jobs.find(tenant.id, job.id)!!
        assertThat(done.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(done.usageSnapshotDate).isEqualTo(LocalDate.of(2026, 9, 16))
        // A job already out of the in-flight statuses is not finished again: the caller must not
        // announce it (2026-10-25 audit: the digest and funnel step followed a declined mark).
        assertThat(jobs.markFinished(tenant.id, job.id, ScanStatus.PARTIAL, LocalDate.of(2026, 9, 17))).isFalse()
        assertThat(jobs.find(tenant.id, job.id)!!.status).isEqualTo(ScanStatus.COMPLETE)
        // The roster figures persist past ROSTER_READY -- stage 2 finishing the job does not
        // clear them.
        assertThat(done.seatCount).isEqualTo(2)
    }

    /**
     * A cross-tenant mutation must throw [TenantMismatchException] specifically, never a bare
     * [IllegalArgumentException] -- [com.licencereclaim.api.ApiExceptionHandler] maps the two
     * to different HTTP outcomes (404 vs. 400) by exception *type*, not by matching this
     * exception's message, precisely so a later, entirely reasonable rewording of that message
     * cannot silently turn a cross-tenant mutation into a leaking 400. See
     * [TenantMismatchException]'s own KDoc.
     */
    @Test
    fun `a tenant cannot mark another tenant's job ready, finished or failed`() {
        val a = tenants.create("C-status-a", "status-a.test")
        val b = tenants.create("C-status-b", "status-b.test")
        val job = jobs.create(a.id, 90)

        assertThatThrownBy {
            jobs.markRosterReady(b.id, job.id, seatCount = 1, committedMonthlyMinor = 0, unpricedSeatCount = 0)
        }.isInstanceOf(TenantMismatchException::class.java).isNotInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { jobs.markFinished(b.id, job.id, ScanStatus.COMPLETE, LocalDate.of(2026, 9, 16)) }
            .isInstanceOf(TenantMismatchException::class.java).isNotInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { jobs.markFailed(b.id, job.id, "NO_USAGE_DATA", null) }
            .isInstanceOf(TenantMismatchException::class.java).isNotInstanceOf(IllegalArgumentException::class.java)

        val thrown = catchThrowable { jobs.markFinished(b.id, job.id, ScanStatus.COMPLETE, LocalDate.of(2026, 9, 16)) }
        assertThat(thrown).isInstanceOf(TenantMismatchException::class.java)
        val mismatch = thrown as TenantMismatchException
        assertThat(mismatch.jobId).isEqualTo(job.id)
        assertThat(mismatch.tenantId).isEqualTo(b.id)

        assertThat(jobs.find(a.id, job.id)!!.status).isEqualTo(ScanStatus.QUEUED)
    }

    // ---- reusableJob: the quota guard behind POST /api/v1/scans ----

    private fun ScanJobRepository.reusableNow(tenantId: java.util.UUID, thresholdDays: Int = 90) =
        reusableJob(tenantId, thresholdDays, Instant.now().minusSeconds(1800))

    @Test
    fun `an in-flight job is reused rather than scanned again`() {
        val tenant = tenants.create("C-reuse-inflight", "reuse-inflight.test")
        val job = jobs.create(tenant.id, 90)

        assertThat(jobs.reusableNow(tenant.id)?.id).isEqualTo(job.id)

        jobs.markRosterReady(tenant.id, job.id, seatCount = 2, committedMonthlyMinor = 100, unpricedSeatCount = 0)
        assertThat(jobs.reusableNow(tenant.id)?.id)
            .describedAs("ROSTER_READY is still in flight, so still reusable")
            .isEqualTo(job.id)
    }

    @Test
    fun `a different threshold is a different question and is never reused`() {
        val tenant = tenants.create("C-reuse-threshold", "reuse-threshold.test")
        jobs.create(tenant.id, 90)
        assertThat(jobs.reusableNow(tenant.id, thresholdDays = 30)).isNull()
        assertThat(jobs.reusableNow(tenant.id, thresholdDays = 90)).isNotNull()
    }

    @Test
    fun `a failed job is never reused, so a retry actually retries`() {
        val tenant = tenants.create("C-reuse-failed", "reuse-failed.test")
        val job = jobs.create(tenant.id, 90)
        jobs.markFailed(tenant.id, job.id, "SCAN_REJECTED", null)

        assertThat(jobs.find(tenant.id, job.id)!!.status).isEqualTo(ScanStatus.FAILED)
        assertThat(jobs.reusableNow(tenant.id)).isNull()
    }

    @Test
    fun `a complete job inside the window is reused and outside it is not`() {
        val tenant = tenants.create("C-reuse-window", "reuse-window.test")
        val job = jobs.create(tenant.id, 90)
        jobs.markRosterReady(tenant.id, job.id, seatCount = 1, committedMonthlyMinor = 0, unpricedSeatCount = 0)
        jobs.markFinished(tenant.id, job.id, ScanStatus.COMPLETE, LocalDate.of(2026, 9, 16))

        assertThat(jobs.reusableNow(tenant.id)?.id)
            .describedAs("finished seconds ago -- inside any sane window")
            .isEqualTo(job.id)

        jobs.backdateStartedAt(job.id, Instant.now().minusSeconds(3600))
        assertThat(jobs.reusableNow(tenant.id))
            .describedAs("an hour old, window is 30 minutes -- the tenant earns a fresh scan")
            .isNull()
    }

    @Test
    fun `a partial job is reused -- re-scanning does not bring the missing days back`() {
        val tenant = tenants.create("C-reuse-partial", "reuse-partial.test")
        val job = jobs.create(tenant.id, 90)
        jobs.markRosterReady(tenant.id, job.id, seatCount = 1, committedMonthlyMinor = 0, unpricedSeatCount = 0)
        jobs.markFinished(tenant.id, job.id, ScanStatus.PARTIAL, LocalDate.of(2026, 9, 16))

        assertThat(jobs.reusableNow(tenant.id)?.id).isEqualTo(job.id)
    }

    @Test
    fun `reuse never crosses a tenant boundary`() {
        val a = tenants.create("C-reuse-a", "reuse-a.test")
        val b = tenants.create("C-reuse-b", "reuse-b.test")
        jobs.create(a.id, 90)

        assertThat(jobs.reusableNow(a.id)).isNotNull()
        assertThat(jobs.reusableNow(b.id))
            .describedAs("tenant B has no job of its own and must never be handed tenant A's")
            .isNull()
    }

    @Test
    fun `the most recent reusable job wins when a tenant has several`() {
        val tenant = tenants.create("C-reuse-recent", "reuse-recent.test")
        val older = jobs.create(tenant.id, 90)
        jobs.backdateStartedAt(older.id, Instant.now().minusSeconds(600))
        val newer = jobs.create(tenant.id, 90)

        assertThat(jobs.reusableNow(tenant.id)?.id).isEqualTo(newer.id)
    }
}
