package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.dormancy.ActivitySignal
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.dormancy.DormancyVerdict
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricedLicence
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Regression coverage for [ScanResultRepository]. This is the largest and most intricate file
 * in Task 11 -- the delete-then-insert replace semantics, the UNPRICED/Money round trip and the
 * batched activity insert all need a surviving net, not a throwaway check deleted before commit.
 */
class ScanResultRepositoryTest(
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val seats: SeatRepository,
    @Autowired val results: ScanResultRepository,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {

    private fun user(id: String) = GoogleUser(
        id = id, primaryEmail = "$id@t.test", suspended = false, archived = false,
        orgUnitPath = "/", creationTime = Instant.parse("2024-01-01T00:00:00Z"), lastLoginTime = null,
    )

    @Test
    fun `a rerun of saveLicences shrinks the saved set instead of leaving stale rows`() {
        val tenant = tenants.create("C-lic-shrink", "lic-shrink.test")
        val job = jobs.create(tenant.id, 90)
        val seatId = seats.upsertAll(tenant.id, listOf(user("u1"))).getValue("u1")

        results.saveLicences(
            tenant.id, job.id, mapOf("u1" to seatId),
            listOf(
                LicenceAssignment("u1", "prod", "sku-a", "SKU A"),
                LicenceAssignment("u1", "prod", "sku-b", "SKU B"),
                LicenceAssignment("u1", "prod", "sku-c", "SKU C"),
            ),
        )
        assertThat(countSeatLicences(job.id)).isEqualTo(3)

        results.saveLicences(
            tenant.id, job.id, mapOf("u1" to seatId),
            listOf(LicenceAssignment("u1", "prod", "sku-a", "SKU A"), LicenceAssignment("u1", "prod", "sku-b", "SKU B")),
        )
        assertThat(countSeatLicences(job.id)).isEqualTo(2)
    }

    @Test
    fun `an UNPRICED savings line round trips without violating PricedLicence's invariant`() {
        val tenant = tenants.create("C-unpriced", "unpriced.test")
        val job = jobs.create(tenant.id, 90)
        val seatId = seats.upsertAll(tenant.id, listOf(user("u1"))).getValue("u1")

        results.saveSavingsLines(
            tenant.id, job.id,
            listOf(PricedLicence(seatId, "sku-a", null, PriceProvenance.UNPRICED)),
            realisableNow = true,
        )

        val lines = results.savingsLines(tenant.id, job.id)
        assertThat(lines).hasSize(1)
        val line = lines.single()
        assertThat(line.provenance).isEqualTo(PriceProvenance.UNPRICED)
        assertThat(line.monthlyAmount).isNull()

        // A rerun that now prices the same line must replace, not add to, the previous row.
        results.saveSavingsLines(
            tenant.id, job.id,
            listOf(PricedLicence(seatId, "sku-a", Money(500, Currency.EUR), PriceProvenance.LIST_PRICE_ESTIMATE)),
            realisableNow = false,
        )
        val after = results.savingsLines(tenant.id, job.id)
        assertThat(after).hasSize(1)
        assertThat(after.single().monthlyAmount).isEqualTo(Money(500, Currency.EUR))
        assertThat(after.single().provenance).isEqualTo(PriceProvenance.LIST_PRICE_ESTIMATE)
    }

    @Test
    fun `a verdict with no observed activity round trips as null, not zero`() {
        val tenant = tenants.create("C-null-verdict", "null-verdict.test")
        val job = jobs.create(tenant.id, 90)
        val seatId = seats.upsertAll(tenant.id, listOf(user("u1"))).getValue("u1")

        results.saveVerdicts(
            tenant.id, job.id,
            listOf(
                DormancyVerdict(
                    seatId = seatId,
                    state = DormancyState.UNKNOWN,
                    lastActivityAt = null,
                    daysInactive = null,
                    thresholdDays = 90,
                    determiningSignal = null,
                    confidence = Confidence.DEGRADED,
                    suspended = false,
                ),
            ),
        )

        val verdict = results.verdicts(tenant.id, job.id).single()
        assertThat(verdict.lastActivityAt).isNull()
        assertThat(verdict.daysInactive).isNull()
        assertThat(verdict.determiningSignal).isNull()
    }

    @Test
    fun `one tenant cannot read another tenant's verdicts or savings lines`() {
        val a = tenants.create("C-iso-a", "iso-a.test")
        val b = tenants.create("C-iso-b", "iso-b.test")
        val job = jobs.create(a.id, 90)
        val seatId = seats.upsertAll(a.id, listOf(user("u1"))).getValue("u1")

        results.saveVerdicts(
            a.id, job.id,
            listOf(DormancyVerdict(seatId, DormancyState.DORMANT, null, 40, 90, "last_login", Confidence.HIGH, false)),
        )
        results.saveSavingsLines(
            a.id, job.id,
            listOf(PricedLicence(seatId, "sku-a", Money(500, Currency.EUR), PriceProvenance.LIST_PRICE_ESTIMATE)),
            realisableNow = true,
        )

        assertThat(results.verdicts(a.id, job.id)).hasSize(1)
        assertThat(results.savingsLines(a.id, job.id)).hasSize(1)
        assertThat(results.verdicts(b.id, job.id)).isEmpty()
        assertThat(results.savingsLines(b.id, job.id)).isEmpty()
    }

    @Test
    fun `saveActivity batches a realistic volume of signals without a per-row round trip failure`() {
        val tenant = tenants.create("C-activity-batch", "activity-batch.test")
        val job = jobs.create(tenant.id, 90)
        val userIds = (1..40).map { "u$it" }
        val seatIds = seats.upsertAll(tenant.id, userIds.map(::user))

        val reportDates = listOf(
            LocalDate.of(2026, 9, 16), LocalDate.of(2026, 8, 17),
            LocalDate.of(2026, 7, 18), LocalDate.of(2026, 6, 19),
        )
        val signalKeys = listOf(
            "accounts:last_login_time", "gmail:last_interaction_time", "gmail:num_emails_sent",
            "drive:last_interaction_time", "calendar:last_interaction_time", "meet:last_interaction_time",
        )
        val signalsBySeat = seatIds.values.associateWith { seatId ->
            reportDates.flatMap { date -> signalKeys.map { key -> ActivitySignal(key, date, Instant.parse("2026-09-01T00:00:00Z")) } }
        }
        val expectedRows = userIds.size * reportDates.size * signalKeys.size // 960

        results.saveActivity(tenant.id, job.id, signalsBySeat)

        val persisted = jdbc.sql("select count(*) from seat_activity where tenant_id = ? and scan_job_id = ?")
            .params(tenant.id, job.id).query(Int::class.java).single()
        assertThat(persisted).isEqualTo(expectedRows)

        // Rerun with half the seats: must replace, not accumulate.
        val shrunk = signalsBySeat.entries.take(20).associate { it.key to it.value }
        results.saveActivity(tenant.id, job.id, shrunk)
        val afterShrink = jdbc.sql("select count(*) from seat_activity where tenant_id = ? and scan_job_id = ?")
            .params(tenant.id, job.id).query(Int::class.java).single()
        assertThat(afterShrink).isEqualTo(20 * reportDates.size * signalKeys.size)
    }

    private fun countSeatLicences(jobId: UUID): Int =
        jdbc.sql("select count(*) from seat_licence where scan_job_id = ?")
            .param(jobId).query(Int::class.java).single()

    // ---- seatRows / seatRowCount (Task 17: GET /api/v1/scans/{id}/seats) ----

    private fun verdict(seatId: UUID, state: DormancyState, confidence: Confidence = Confidence.HIGH) = DormancyVerdict(
        seatId = seatId, state = state, lastActivityAt = null, daysInactive = 100,
        thresholdDays = 90, determiningSignal = null, confidence = confidence, suspended = false,
    )

    @Test
    fun `seatRows joins verdict to seat identity, sku ids and the priced savings total`() {
        val tenant = tenants.create("C-seatrows", "seatrows.test")
        val job = jobs.create(tenant.id, 90)
        val seatIds = seats.upsertAll(tenant.id, listOf(user("a"), user("b")))
        val seatA = seatIds.getValue("a")
        val seatB = seatIds.getValue("b")

        results.saveLicences(
            tenant.id, job.id, seatIds,
            listOf(LicenceAssignment("a", "prod", "sku-1", "SKU 1"), LicenceAssignment("a", "prod", "sku-2", "SKU 2")),
        )
        results.saveVerdicts(tenant.id, job.id, listOf(verdict(seatA, DormancyState.DORMANT), verdict(seatB, DormancyState.ACTIVE)))
        results.saveSavingsLines(
            tenant.id, job.id,
            listOf(
                PricedLicence(seatA, "sku-1", Money(1000, Currency.EUR), PriceProvenance.LIST_PRICE_ESTIMATE),
                PricedLicence(seatA, "sku-2", Money(500, Currency.EUR), PriceProvenance.LIST_PRICE_ESTIMATE),
            ),
            realisableNow = true,
        )

        val rows = results.seatRows(tenant.id, job.id, state = null, limit = 10, offset = 0)
        assertThat(rows).hasSize(2)
        val rowA = rows.single { it.seatId == seatA }
        assertThat(rowA.primaryEmail).isEqualTo("a@t.test")
        assertThat(rowA.state).isEqualTo(DormancyState.DORMANT)
        assertThat(rowA.skuIds).containsExactlyInAnyOrder("sku-1", "sku-2")
        assertThat(rowA.monthlyAmountMinor).isEqualTo(1500L)
        assertThat(rowA.provenance).isEqualTo(PriceProvenance.LIST_PRICE_ESTIMATE)
        assertThat(rowA.unpricedSkuCount).isZero()

        val rowB = rows.single { it.seatId == seatB }
        assertThat(rowB.state).isEqualTo(DormancyState.ACTIVE)
        assertThat(rowB.skuIds).isEmpty()
        assertThat(rowB.monthlyAmountMinor).isNull()
        assertThat(rowB.provenance).isNull()
        // An ACTIVE seat has no savings_line rows at all -- nothing was omitted, so this is
        // 0, not null and not a fabricated non-zero count.
        assertThat(rowB.unpricedSkuCount).isZero()
    }

    /**
     * Item 10 of the batch-2 fix wave: before [SeatRow.unpricedSkuCount] existed, a seat with
     * one priced and one unpriced licence served a [SeatRow.monthlyAmountMinor] that summed
     * only the priced line, with [SeatRow.provenance] reading as a clean
     * [PriceProvenance.LIST_PRICE_ESTIMATE] and no signal that a second licence on the same
     * seat was silently excluded from that total.
     */
    @Test
    fun `a seat with one priced and one unpriced licence reports the omission via unpricedSkuCount`() {
        val tenant = tenants.create("C-seatrows-partial-price", "seatrows-partial-price.test")
        val job = jobs.create(tenant.id, 90)
        val seatIds = seats.upsertAll(tenant.id, listOf(user("a")))
        val seatA = seatIds.getValue("a")

        results.saveLicences(
            tenant.id, job.id, seatIds,
            listOf(LicenceAssignment("a", "prod", "sku-priced", "Priced"), LicenceAssignment("a", "prod", "sku-unpriced", "Unpriced")),
        )
        results.saveVerdicts(tenant.id, job.id, listOf(verdict(seatA, DormancyState.DORMANT)))
        results.saveSavingsLines(
            tenant.id, job.id,
            listOf(
                PricedLicence(seatA, "sku-priced", Money(1000, Currency.EUR), PriceProvenance.LIST_PRICE_ESTIMATE),
                PricedLicence(seatA, "sku-unpriced", null, PriceProvenance.UNPRICED),
            ),
            realisableNow = true,
        )

        val row = results.seatRows(tenant.id, job.id, state = null, limit = 10, offset = 0).single()
        // The priced line's total and provenance are still served -- this is additive
        // information, not a change to what was already correct.
        assertThat(row.monthlyAmountMinor).isEqualTo(1000L)
        assertThat(row.provenance).isEqualTo(PriceProvenance.LIST_PRICE_ESTIMATE)
        assertThat(row.unpricedSkuCount).isEqualTo(1)
    }

    @Test
    fun `seatRows and seatRowCount filter by state`() {
        val tenant = tenants.create("C-seatrows-filter", "seatrows-filter.test")
        val job = jobs.create(tenant.id, 90)
        val seatIds = seats.upsertAll(tenant.id, listOf(user("a"), user("b"), user("c")))
        results.saveVerdicts(
            tenant.id, job.id,
            listOf(
                verdict(seatIds.getValue("a"), DormancyState.DORMANT),
                verdict(seatIds.getValue("b"), DormancyState.DORMANT),
                verdict(seatIds.getValue("c"), DormancyState.ACTIVE),
            ),
        )

        assertThat(results.seatRowCount(tenant.id, job.id, DormancyState.DORMANT)).isEqualTo(2)
        assertThat(results.seatRowCount(tenant.id, job.id, DormancyState.ACTIVE)).isEqualTo(1)
        assertThat(results.seatRowCount(tenant.id, job.id, null)).isEqualTo(3)
        assertThat(results.seatRows(tenant.id, job.id, DormancyState.DORMANT, 10, 0)).hasSize(2)
            .allSatisfy { assertThat(it.state).isEqualTo(DormancyState.DORMANT) }
    }

    /** The brief's "suspended, still licensed" link: only seats with a licence to release (2026-10-25 audit). */
    @Test
    fun `seatRows filter on holding a licence, and holdsLicence agrees per seat`() {
        val tenant = tenants.create("C-seatrows-licensed", "seatrows-licensed.test")
        val job = jobs.create(tenant.id, 90)
        val seatIds = seats.upsertAll(tenant.id, listOf(user("a"), user("b")))
        results.saveLicences(tenant.id, job.id, seatIds, listOf(LicenceAssignment("a", "prod", "sku-a", "SKU A")))
        results.saveVerdicts(
            tenant.id, job.id,
            listOf(
                verdict(seatIds.getValue("a"), DormancyState.DORMANT).copy(suspended = true),
                verdict(seatIds.getValue("b"), DormancyState.DORMANT).copy(suspended = true),
            ),
        )

        assertThat(results.seatRowCount(tenant.id, job.id, DormancyState.DORMANT, suspended = true)).isEqualTo(2)
        assertThat(results.seatRowCount(tenant.id, job.id, DormancyState.DORMANT, suspended = true, licensed = true)).isEqualTo(1)
        assertThat(results.seatRows(tenant.id, job.id, DormancyState.DORMANT, 10, 0, suspended = true, licensed = true).map { it.seatId })
            .containsExactly(seatIds.getValue("a"))
        assertThat(results.seatRows(tenant.id, job.id, DormancyState.DORMANT, 10, 0, licensed = false).map { it.seatId })
            .containsExactly(seatIds.getValue("b"))
        assertThat(results.holdsLicence(tenant.id, job.id, seatIds.getValue("a"))).isTrue()
        assertThat(results.holdsLicence(tenant.id, job.id, seatIds.getValue("b"))).isFalse()
        assertThat(results.licenceProductId(tenant.id, job.id, seatIds.getValue("a"), "sku-a")).isEqualTo("prod")
        assertThat(results.licenceProductId(tenant.id, job.id, seatIds.getValue("a"), "sku-other")).isNull()
        assertThat(results.licenceProductId(tenant.id, job.id, seatIds.getValue("b"), "sku-a")).isNull()
    }

    @Test
    fun `seatRows pagination is stable -- no row repeated or dropped across pages`() {
        val tenant = tenants.create("C-seatrows-page", "seatrows-page.test")
        val job = jobs.create(tenant.id, 90)
        val userIds = (1..25).map { "u%02d".format(it) }
        val seatIds = seats.upsertAll(tenant.id, userIds.map(::user))
        results.saveVerdicts(tenant.id, job.id, seatIds.values.map { verdict(it, DormancyState.DORMANT) })

        val page0 = results.seatRows(tenant.id, job.id, null, limit = 10, offset = 0)
        val page1 = results.seatRows(tenant.id, job.id, null, limit = 10, offset = 10)
        val page2 = results.seatRows(tenant.id, job.id, null, limit = 10, offset = 20)

        val allIds = (page0 + page1 + page2).map { it.seatId }
        assertThat(page0).hasSize(10)
        assertThat(page1).hasSize(10)
        assertThat(page2).hasSize(5)
        assertThat(allIds).containsExactlyInAnyOrderElementsOf(seatIds.values)
        assertThat(allIds.toSet()).hasSize(25) // no duplicate across pages
        assertThat(page0.map { it.primaryEmail }).isSorted()
    }

    @Test
    fun `latestJobIdForSeat resolves the most recent job that judged this seat, not merely the most recent job`() {
        val tenant = tenants.create("C-latest-seat-job", "latest-seat-job.test")
        val seatId = seats.upsertAll(tenant.id, listOf(user("a"))).getValue("a")

        val olderJob = jobs.create(tenant.id, 90)
        results.saveVerdicts(tenant.id, olderJob.id, listOf(verdict(seatId, DormancyState.DORMANT)))

        // A newer job exists but never reached stage 2 -- no verdict for this seat in it.
        val newerRosterOnlyJob = jobs.create(tenant.id, 90)

        assertThat(results.latestJobIdForSeat(tenant.id, seatId)).isEqualTo(olderJob.id)
        assertThat(newerRosterOnlyJob.id).isNotEqualTo(olderJob.id)
    }

    @Test
    fun `latestJobIdForSeat is null for a seat never judged`() {
        val tenant = tenants.create("C-no-verdict-seat", "no-verdict-seat.test")
        val seatId = seats.upsertAll(tenant.id, listOf(user("a"))).getValue("a")
        assertThat(results.latestJobIdForSeat(tenant.id, seatId)).isNull()
    }

    // ---- saveSampleDates (Task 19 fix round 3) ----

    @Test
    fun `sampled and fetched dates round trip through scan_job`() {
        val tenant = tenants.create("C-sample-dates-round", "sample-dates-round.test")
        val job = jobs.create(tenant.id, 90)

        val sampled = listOf(
            LocalDate.of(2026, 9, 16), LocalDate.of(2026, 8, 17),
            LocalDate.of(2026, 7, 18), LocalDate.of(2026, 6, 19),
        )
        val fetched = sampled - LocalDate.of(2026, 7, 18)
        val partial = listOf(LocalDate.of(2026, 9, 16))
        results.saveSampleDates(tenant.id, job.id, sampled, fetched, partial)

        val reloaded = jobs.find(tenant.id, job.id)!!
        assertThat(reloaded.sampledDates).containsExactlyInAnyOrderElementsOf(sampled)
        assertThat(reloaded.fetchedDates).containsExactlyInAnyOrderElementsOf(fetched)
        assertThat(reloaded.partialDates).containsExactlyElementsOf(partial)
    }

    @Test
    fun `a job whose dates were never saved has no partial dates either`() {
        val tenant = tenants.create("C-sample-dates-none", "sample-dates-none.test")
        val job = jobs.create(tenant.id, 90)
        assertThat(jobs.find(tenant.id, job.id)!!.partialDates).isNull()
    }

    /** A partly landed date is one Google returned rows for, so it must have been fetched. */
    @Test
    fun `saveSampleDates rejects a partial date that was not fetched`() {
        val tenant = tenants.create("C-sample-dates-partial", "sample-dates-partial.test")
        val job = jobs.create(tenant.id, 90)
        val sampled = listOf(LocalDate.of(2026, 9, 16), LocalDate.of(2026, 8, 17))

        assertThatThrownBy {
            results.saveSampleDates(tenant.id, job.id, sampled, listOf(LocalDate.of(2026, 9, 16)), listOf(LocalDate.of(2026, 8, 17)))
        }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(jobs.find(tenant.id, job.id)!!.sampledDates).isNull()
    }

    @Test
    fun `a tenant cannot record sample dates on another tenant's job`() {
        val a = tenants.create("C-sample-dates-a", "sample-dates-a.test")
        val b = tenants.create("C-sample-dates-b", "sample-dates-b.test")
        val job = jobs.create(a.id, 90)

        assertThatThrownBy {
            results.saveSampleDates(b.id, job.id, listOf(LocalDate.of(2026, 9, 16)), listOf(LocalDate.of(2026, 9, 16)), emptyList())
        }.isInstanceOf(TenantMismatchException::class.java)

        assertThat(jobs.find(a.id, job.id)!!.sampledDates).isNull()
    }

    /** `fetched ⊆ sampled` is part of what `PARTIAL` means -- see [DormancyEngine][com.licencereclaim.dormancy.DormancyEngine]'s
     *  own `complete = completeDates.containsAll(sampledDates)` check. Guarded here so a future
     *  second caller of [ScanResultRepository.saveSampleDates] cannot violate that relationship
     *  silently; today [com.licencereclaim.scan.DormancyStage] is the only caller and always
     *  passes a subset, but the guard does not depend on that staying true. */
    @Test
    fun `saveSampleDates rejects a fetchedDates entry absent from sampledDates`() {
        val tenant = tenants.create("C-sample-dates-subset", "sample-dates-subset.test")
        val job = jobs.create(tenant.id, 90)
        val sampled = listOf(LocalDate.of(2026, 9, 16), LocalDate.of(2026, 8, 17))
        val fetchedWithExtra = sampled + LocalDate.of(2026, 7, 18)

        assertThatThrownBy { results.saveSampleDates(tenant.id, job.id, sampled, fetchedWithExtra, emptyList()) }
            .isInstanceOf(IllegalArgumentException::class.java)

        // Rejected before any write -- the row stays untouched, not partially written.
        assertThat(jobs.find(tenant.id, job.id)!!.sampledDates).isNull()
    }
}
