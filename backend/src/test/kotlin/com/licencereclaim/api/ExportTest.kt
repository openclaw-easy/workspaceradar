package com.licencereclaim.api

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.ScanOrchestrator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.util.UUID

/**
 * `GET /api/v1/scans/{id}/seats.csv` (Task 18). Same real-Postgres, real-MockMvc style as
 * [ApiTest]: a fixture scan seeded via [ScanOrchestrator.runNow] against [FixtureDomain.client].
 */
@AutoConfigureMockMvc
class ExportTest(
    @Autowired val mockMvc: MockMvc,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val jdbc: JdbcClient,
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

    private fun runFixtureScan(domainTag: String): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-export-$domainTag", "export-$domainTag.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        return tenant.id to job.id
    }

    /** Splits one CSV line the way a real parser would: commas inside a quoted field do not
     *  split it, and a doubled quote inside a quoted field collapses to one literal quote. */
    private fun parseCsvLine(line: String): List<String> {
        val fields = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                inQuotes && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> {
                    current.append('"')
                    i++
                }
                c == '"' -> inQuotes = !inQuotes
                c == ',' && !inQuotes -> {
                    fields += current.toString()
                    current.clear()
                }
                else -> current.append(c)
            }
            i++
        }
        fields += current.toString()
        return fields
    }

    @Test
    fun `the CSV carries content type, filename and a comment header with status, snapshot date and plan`() {
        val (tenantId, jobId) = runFixtureScan("headers")

        val result = mockMvc.get("/api/v1/scans/$jobId/seats.csv") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect { status { isOk() } }
            .andReturn()

        assertThat(result.response.getHeader(HttpHeaders.CONTENT_TYPE)).isEqualTo("text/csv; charset=UTF-8")
        val disposition = result.response.getHeader(HttpHeaders.CONTENT_DISPOSITION)
        assertThat(disposition).contains("attachment")
        assertThat(disposition).contains(jobId.toString())

        val lines = result.response.contentAsString.split("\n")
        assertThat(lines[0]).isEqualTo("# status=COMPLETE snapshot_date=${FixtureDomain.SNAPSHOT_DATE} plan=UNKNOWN")
        assertThat(lines[1]).isEqualTo(
            "primary_email,org_unit_path,state,confidence,suspended,days_inactive," +
                "last_activity_at,sku_ids,monthly_licence_cost_minor,currency,provenance",
        )
    }

    @Test
    fun `the CSV has one data row per seat and money is the bare integer minor unit, never a decimal`() {
        val (tenantId, jobId) = runFixtureScan("rows")

        val result = mockMvc.get("/api/v1/scans/$jobId/seats.csv") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect { status { isOk() } }
            .andReturn()

        val dataLines = result.response.contentAsString.split("\n").drop(2).filter { it.isNotBlank() }
        assertThat(dataLines).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)

        // A Business Standard dormant seat costs 1380 minor units flat -- never "13.80" and
        // never a field with a decimal point at all.
        val dormantStandardRow = dataLines.first { it.startsWith("bs-dormant-0@fixture.example,") }
        val fields = parseCsvLine(dormantStandardRow)
        assertThat(fields[2]).isEqualTo("DORMANT")
        assertThat(fields[8]).isEqualTo("1380")
        assertThat(fields[9]).isEqualTo("EUR")
        assertThat(fields[10]).isEqualTo("LIST_PRICE_ESTIMATE")
        // The money field specifically -- never "13.80", never any decimal point -- even
        // though other fields on the row (the email domain) legitimately contain one.
        assertThat(fields[8]).doesNotContain(".")

        // An active seat has no savings_line row at all -- cost, currency and provenance are
        // blank fields, not a formatted zero.
        val activeRow = dataLines.first { it.startsWith("bs-active-0@fixture.example,") }
        val activeFields = parseCsvLine(activeRow)
        assertThat(activeFields[2]).isEqualTo("ACTIVE")
        assertThat(activeFields[8]).isEmpty()
        assertThat(activeFields[9]).isEmpty()
        assertThat(activeFields[10]).isEmpty()
    }

    @Test
    fun `a comma-bearing org unit path is quoted and does not shift later columns`() {
        val (tenantId, jobId) = runFixtureScan("comma")
        val dormantSeatId = jdbc.sql(
            "select id from seat where tenant_id = ? and primary_email = 'bs-dormant-0@fixture.example'",
        ).param(tenantId).query(UUID::class.java).single()
        jdbc.sql("update seat set org_unit_path = ? where tenant_id = ? and id = ?")
            .params("/Sales, EMEA \"HQ\"", tenantId, dormantSeatId).update()

        val result = mockMvc.get("/api/v1/scans/$jobId/seats.csv") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect { status { isOk() } }
            .andReturn()

        val dataLines = result.response.contentAsString.split("\n").drop(2).filter { it.isNotBlank() }
        val row = dataLines.first { it.startsWith("bs-dormant-0@fixture.example,") }

        // The raw line quotes the field and doubles the internal quote (RFC 4180).
        assertThat(row).contains("\"/Sales, EMEA \"\"HQ\"\"\"")

        val fields = parseCsvLine(row)
        // Exactly 11 columns survive parsing -- the embedded comma never split the row.
        assertThat(fields).hasSize(11)
        assertThat(fields[0]).isEqualTo("bs-dormant-0@fixture.example")
        assertThat(fields[1]).isEqualTo("/Sales, EMEA \"HQ\"")
        assertThat(fields[2]).isEqualTo("DORMANT")
        assertThat(fields[8]).isEqualTo("1380")
    }

    @Test
    fun `a PARTIAL job's CSV header says PARTIAL, so a detached file can't be mistaken for a confident export`() {
        seedPrices()
        val tenant = tenants.create("C-export-partial", "export-partial.test")

        val fullParameters = com.licencereclaim.google.ActivitySignalMapper().parameterNames()
        val usageByDate = FixtureDomain.sampleDates.associateWith { date ->
            FixtureDomain.client.getUserUsageReport(date, fullParameters).rows
        }
        val missingDate = FixtureDomain.SNAPSHOT_DATE.minusDays(60)
        val available = FixtureDomain.sampleDates.toSet() - missingDate
        val degraded = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = usageByDate, availableDates = available,
        )
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, degraded, FixtureDomain.TODAY)
        assertThat(job.status).isEqualTo(ScanStatus.PARTIAL)

        val result = mockMvc.get("/api/v1/scans/${job.id}/seats.csv") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect { status { isOk() } }
            .andReturn()

        assertThat(result.response.contentAsString.lineSequence().first()).startsWith("# status=PARTIAL")
    }

    @Test
    fun `a FAILED job's CSV request returns the failure, not an empty-looking file`() {
        seedPrices()
        val tenant = tenants.create("C-export-failed", "export-failed.test")
        val empty = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = emptyMap(),
        )
        val job = orchestrator.runNow(tenant.id, 90, empty, FixtureDomain.TODAY)
        assertThat(job.status).isEqualTo(ScanStatus.FAILED)

        mockMvc.get("/api/v1/scans/${job.id}/seats.csv") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect { status { isEqualTo(409) } }
    }

    @Test
    fun `tenant B gets 404 for tenant A's CSV`() {
        val (_, jobId) = runFixtureScan("cross-a")
        val tenantB = tenants.create("C-export-cross-b", "export-cross-b.test")

        mockMvc.get("/api/v1/scans/$jobId/seats.csv") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantB.id) }
            .andExpect { status { isNotFound() } }
    }

    @Test
    fun `an unknown scan id's CSV is 404`() {
        val tenant = tenants.create("C-export-unknown", "export-unknown.test")
        mockMvc.get("/api/v1/scans/${UUID.randomUUID()}/seats.csv") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect { status { isNotFound() } }
    }

    @Test
    fun `the CSV request with no authenticated tenant is 401`() {
        val jobId = UUID.randomUUID()
        mockMvc.get("/api/v1/scans/$jobId/seats.csv").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `a stale session -- tenant no longer exists -- gets 401, not 404, for the CSV`() {
        val ghostTenantId = UUID.randomUUID()
        val randomJobId = UUID.randomUUID()

        mockMvc.get("/api/v1/scans/$randomJobId/seats.csv") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, ghostTenantId) }
            .andExpect { status { isUnauthorized() } }
    }
}
