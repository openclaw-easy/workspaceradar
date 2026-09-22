package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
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
        val first = prices.listPrices(Currency.EUR, LocalDate.of(2026, 9, 22))
        val again = prices.listPrices(Currency.EUR, LocalDate.of(2026, 9, 22))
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
     * Task 19 fix round 2: `scan_job.sampled_dates`/`fetched_dates` persist the facts
     * [com.licencereclaim.scan.ReclamationCalculator.calculate] actually computed, so
     * `GET /api/v1/seats/{id}/signals` reads them instead of re-deriving or inferring them.
     */
    @Test
    fun `sampled and fetched dates round trip through scan_job, null until recorded`() {
        val tenant = tenants.create("C-sample-dates", "sample-dates.test")
        val job = jobs.create(tenant.id, 90)
        assertThat(job.sampledDates).isNull()
        assertThat(job.fetchedDates).isNull()

        val sampled = listOf(
            LocalDate.of(2026, 9, 16), LocalDate.of(2026, 8, 17),
            LocalDate.of(2026, 7, 18), LocalDate.of(2026, 6, 19),
        )
        val fetched = sampled - LocalDate.of(2026, 7, 18)
        jobs.saveSampleDates(tenant.id, job.id, sampled, fetched)

        val reloaded = jobs.find(tenant.id, job.id)!!
        assertThat(reloaded.sampledDates).containsExactlyInAnyOrderElementsOf(sampled)
        assertThat(reloaded.fetchedDates).containsExactlyInAnyOrderElementsOf(fetched)
    }

    @Test
    fun `a tenant cannot record sample dates on another tenant's job`() {
        val a = tenants.create("C-sample-dates-a", "sample-dates-a.test")
        val b = tenants.create("C-sample-dates-b", "sample-dates-b.test")
        val job = jobs.create(a.id, 90)

        assertThatThrownBy {
            jobs.saveSampleDates(b.id, job.id, listOf(LocalDate.of(2026, 9, 16)), listOf(LocalDate.of(2026, 9, 16)))
        }.isInstanceOf(TenantMismatchException::class.java)

        assertThat(jobs.find(a.id, job.id)!!.sampledDates).isNull()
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
        jobs.markFinished(tenant.id, job.id, ScanStatus.COMPLETE, LocalDate.of(2026, 9, 16))
        val done = jobs.find(tenant.id, job.id)!!
        assertThat(done.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(done.usageSnapshotDate).isEqualTo(LocalDate.of(2026, 9, 16))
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
}
