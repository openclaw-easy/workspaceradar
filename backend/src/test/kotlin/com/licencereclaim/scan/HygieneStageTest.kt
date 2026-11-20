package com.licencereclaim.scan

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.ParameterProbe
import com.licencereclaim.google.PermanentGoogleException
import com.licencereclaim.google.UsageReport
import com.licencereclaim.google.UsageReportRow
import com.licencereclaim.hygiene.HygieneEngine
import com.licencereclaim.persistence.HygieneRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Instant
import java.time.LocalDate

/** Spec 2026-11-20 §1.1, Review Focus 2: the strength keys are asked only when Google takes them, and never cost the report. */
class HygieneStageTest(
    @Autowired val stage: HygieneStage,
    @Autowired val repo: HygieneRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val seats: SeatRepository,
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {
    private val date = LocalDate.of(2026, 11, 17)
    private val users = listOf("admin", "carol").map {
        GoogleUser("g-$it", "$it@x.test", false, false, "/", Instant.parse("2024-01-01T00:00:00Z"), null, isAdmin = true)
    }
    private val base = mapOf(HygieneEngine.TWO_SV_ENROLLED to "true", HygieneEngine.ADMIN_ROLES to "1")
    private val strength = mapOf(
        "g-admin" to mapOf(HygieneEngine.TWO_SV_PROTECTED to "true", HygieneEngine.PASSKEYS_ENROLLED to "1", HygieneEngine.SECURITY_KEYS to "0"),
        // carol: Google sent no passkey count, so it is unknown, never zero.
        "g-carol" to mapOf(HygieneEngine.TWO_SV_PROTECTED to "true", HygieneEngine.SECURITY_KEYS to "0"),
    )

    /** Answers the hygiene report from its rows, honouring the parameters asked, as Google does. */
    private open inner class Client(private val rejectStrength: Boolean, private val probe: ParameterProbe? = null) : GoogleWorkspaceClient by FixtureDomain.client {
        val asked = mutableListOf<List<String>>()
        override fun probeUsageParameters(date: LocalDate, parameters: List<String>): ParameterProbe =
            probe ?: if (rejectStrength && parameters.any { it in HygieneEngine.STRENGTH_PARAMETERS }) ParameterProbe.REJECTED else ParameterProbe.ACCEPTED

        override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport {
            asked += parameters
            if (rejectStrength && parameters.any { it in HygieneEngine.STRENGTH_PARAMETERS }) throw PermanentGoogleException("Google reports.userUsageReport.get returned 400")
            val rows = users.map { u -> UsageReportRow(u.id, (base + strength[u.id].orEmpty()).filterKeys { it in parameters }) }
            return UsageReport(date, rows)
        }
    }

    private fun run(tag: String, client: GoogleWorkspaceClient): Pair<java.util.UUID, java.util.UUID> {
        val t = tenants.create("C-hs-$tag", "hs-$tag.test").id
        seats.upsertAll(t, users)
        val job = jobs.create(t, 90)
        stage.run(tenants.find(t)!!, job, client, date, Roster(users, emptyList()))
        return t to job.id
    }

    @Test
    fun `accepted keys fill the three columns, and a value Google left out stays unknown`() {
        val client = Client(rejectStrength = false)
        val (t, j) = run("accepted", client)

        assertThat(client.asked).containsExactly(HygieneEngine.PARAMETERS + HygieneEngine.STRENGTH_PARAMETERS)
        assertThat(repo.scan(t, j)!!.strengthRead).isTrue()
        val byEmail = repo.seats(t, j).associateBy { it.seatId }
        val admin = byEmail[ReclamationCalculator.seatIdFor(t, "g-admin")]!!
        val carol = byEmail[ReclamationCalculator.seatIdFor(t, "g-carol")]!!
        assertThat(listOf(admin.twoSvProtected, admin.passkeysEnrolled, admin.securityKeys)).containsExactly(true, 1, 0)
        assertThat(carol.passkeysEnrolled).isNull()
        assertThat(carol.securityKeys).isZero()
    }

    @Test
    fun `refused keys on a landed date leave the report exactly as without them, and say so`() {
        val refused = Client(rejectStrength = true)
        val (t, j) = run("refused", refused)
        val (tw, jw) = run("without", object : Client(rejectStrength = false) {
            override fun probeUsageParameters(date: LocalDate, parameters: List<String>) = ParameterProbe.REJECTED
        })

        assertThat(refused.asked).containsExactly(HygieneEngine.PARAMETERS)
        assertThat(repo.scan(t, j)!!.strengthRead).isFalse()
        assertThat(repo.scan(t, j)!!.fetched).isTrue()
        fun stripped(tenant: java.util.UUID, job: java.util.UUID) = repo.seats(tenant, job).map { it.copy(seatId = ReclamationCalculator.seatIdFor(java.util.UUID(0, 0), "x")) }
        assertThat(stripped(t, j)).hasSize(2).containsExactlyInAnyOrderElementsOf(stripped(tw, jw))
        assertThat(repo.seats(t, j)).allSatisfy { assertThat(listOf(it.twoSvProtected, it.passkeysEnrolled, it.securityKeys)).containsOnlyNulls() }
    }

    @Test
    fun `keys kept over an unavailable probe but refused by the report are dropped, and the report is still read`() {
        val client = Client(rejectStrength = true, probe = ParameterProbe.UNAVAILABLE)
        val (t, j) = run("fallback", client)

        assertThat(client.asked).containsExactly(HygieneEngine.PARAMETERS + HygieneEngine.STRENGTH_PARAMETERS, HygieneEngine.PARAMETERS)
        assertThat(repo.scan(t, j)!!.fetched).isTrue()
        assertThat(repo.scan(t, j)!!.strengthRead).isFalse()
        assertThat(repo.seats(t, j)).hasSize(2).allSatisfy { assertThat(it.twoSvEnrolled).isTrue() }
    }

    @Test
    fun `a whole scan whose Google refuses the keys finishes COMPLETE with its hygiene read`() {
        FixtureDomain.listPrices.forEach { price ->
            jdbc.sql(
                """insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from) values (?, ?, ?, ?, ?)
                   on conflict (sku_id, currency, effective_from, source) do nothing""",
            ).params(price.skuId, price.monthlyPrice.currency.name, price.monthlyPrice.minorUnits, price.source, price.effectiveFrom).update()
        }
        val refusing = object : GoogleWorkspaceClient by FixtureDomain.client {
            fun names(p: List<String>) = p.any { it in HygieneEngine.STRENGTH_PARAMETERS }
            override fun probeUsageParameters(date: LocalDate, parameters: List<String>) =
                if (names(parameters)) ParameterProbe.REJECTED else FixtureDomain.client.probeUsageParameters(date, parameters)
            override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport {
                if (names(parameters)) throw PermanentGoogleException("Google reports.userUsageReport.get returned 400")
                return FixtureDomain.client.getUserUsageReport(date, parameters)
            }
        }
        val tenant = tenants.create("C-hs-scan", "hs-scan.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, refusing, FixtureDomain.TODAY)

        assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(repo.scan(tenant.id, job.id)!!.fetched).isTrue()
        assertThat(repo.scan(tenant.id, job.id)!!.strengthRead).isFalse()
    }
}
