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
}
