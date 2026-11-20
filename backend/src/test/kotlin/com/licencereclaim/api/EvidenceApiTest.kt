package com.licencereclaim.api

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.PostgresTestBase
import com.licencereclaim.api.dto.ScanCreateRequestDto
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.dormancy.DormancyEngine
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.savings.PlanType
import com.licencereclaim.scan.RosterStage
import com.licencereclaim.scan.ScanOrchestrator
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** `GET /api/v1/seats/{id}/evidence`: per-seat evidence by default, the whole-job bundle behind `?scope=job`, and the identifier matching behind it. Shared setup and helpers: [ApiTestBase]. */
class EvidenceApiTest : ApiTestBase() {

    /**
     * Fix round 2, finding 2: strengthened beyond `rows.length() > 0` -- asserts the bundle
     * actually contains every API kind a scan calls (directory, licensing, reports) and that
     * paging through it with a small page size neither repeats nor drops a row, so the bundle
     * and the pagination are each verified rather than merely "non-empty".
     */
    @Test
    fun `evidence with scope=job returns the whole scan's paginated bundle, covering every API kind`() {
        val (tenantId, _) = runFixtureScan("evidence")
        val seatId = anySeatId(tenantId)
        val pageSize = 2
        val seenIds = mutableSetOf<String>()
        val seenApis = mutableListOf<String>()
        val seenEndpoints = mutableListOf<String>()
        var page = 0
        var totalCount = -1

        while (true) {
            val result = mockMvc.get("/api/v1/seats/$seatId/evidence") {
                signedIn(tenantId)
                param("page", page.toString())
                param("size", pageSize.toString())
                param("scope", "job")
            }.andExpect { status { isOk() } }.andReturn()

            val body = objectMapper.readTree(result.response.contentAsString)
            assertThat(body["seatId"].asText()).isEqualTo(seatId.toString())
            assertThat(body["scopedToSeat"].asBoolean()).isFalse()
            totalCount = body["totalCount"].asInt()
            val rows = body["rows"].toList()
            if (rows.isEmpty()) break
            assertThat(rows.size).isLessThanOrEqualTo(pageSize)
            val ids = rows.map { it["id"].asText() }
            assertThat(seenIds).doesNotContainAnyElementsOf(ids)
            seenIds += ids
            rows.forEach { seenApis += it["api"].asText(); seenEndpoints += it["endpoint"].asText() }
            page++
        }

        // users.list and each licensing listing (the core Google-Apps one, the separate AI add-on
        // one and the other add-on products', spec 2026-11-19 §3) are a single, unpaginated call in
        // the fake client, so they are counted by endpoint -- "licensing" as an api covers all three. The fixture holds no AI add-on, so
        // the Gemini activity log is never read. "reports" appears at least once per sampled date -- SnapshotDateResolver's own probe
        // calls (also recorded, also "reports") mean it can legitimately be more than that, so
        // this asserts a floor, not an exact count.
        // "dns": the mail DNS check's four public lookups (spec 2026-11-20 §3.3), answered offline in the test suite.
        assertThat(seenApis.toSet()).containsExactlyInAnyOrder("directory", "licensing", "reports", "dns")
        assertThat(seenApis.count { it == "dns" }).isEqualTo(4)
        assertThat(seenApis.count { it == "directory" }).isEqualTo(1)
        assertThat(seenEndpoints.count { it == "licenseAssignments.listForProduct" }).isEqualTo(1)
        assertThat(seenEndpoints.count { it == "aiAddOns.listForProduct" }).isEqualTo(1)
        assertThat(seenEndpoints.count { it == "addOns.listForProduct" }).isEqualTo(1)
        assertThat(seenApis.count { it == "licensing" }).isEqualTo(3)
        assertThat(seenEndpoints).doesNotContain("activities.list gemini_in_workspace_apps")
        assertThat(seenApis.count { it == "reports" }).isGreaterThanOrEqualTo(FixtureDomain.sampleDates.size)
        assertThat(seenIds).hasSize(totalCount)
    }

    @Test
    fun `an unknown seat's evidence has no usage report in it -- the literal record of Google never reporting on it`() {
        val (tenantId, _) = runFixtureScan("evidence-unknown")
        val seatId = seatIdByEmailPrefix(tenantId, "bs-unknown-")

        val mine = evidenceRows(tenantId, seatId, "seat")
        val whole = evidenceRows(tenantId, seatId, "job")

        // It is on the roster and holds a licence, so those two responses name it...
        assertThat(mine.map { it["api"].asText() }).containsExactlyInAnyOrder("directory", "licensing")
        // ...and not one usage report does. This is the difference that matters: under the old
        // whole-job view an admin saw dozens of report rows here and could not tell that none of
        // them mentioned this person.
        assertThat(mine.none { it["api"].asText() == "reports" }).isTrue()
        assertThat(whole.count { it["api"].asText() == "reports" }).isGreaterThan(0)
        assertThat(mine.size).isLessThan(whole.size)
    }

    @Test
    fun `an active seat's evidence is exactly the responses that name it, and every one of them does`() {
        val (tenantId, _) = runFixtureScan("evidence-active")
        val seatId = seatIdByEmailPrefix(tenantId, "bp-active-")
        val email = emailOf(tenantId, seatId)

        val mine = evidenceRows(tenantId, seatId, "seat")
        val whole = evidenceRows(tenantId, seatId, "job")

        assertThat(mine.map { it["api"].asText() }.toSet()).containsExactlyInAnyOrder("directory", "licensing", "reports")
        // Exactly the subset of the whole bundle that mentions this address -- computed here
        // independently of the SQL, so the filter is checked against an oracle rather than
        // against itself.
        val googleId = googleIdOf(tenantId, seatId)
        val expected = whole.filter { names(it, email, googleId) }.map { it["id"].asText() }.toSet()
        // Guard the oracle: it must actually find rows, or "equals expected" passes vacuously.
        assertThat(expected).describedAs("oracle matched nothing -- it is broken, not the filter").isNotEmpty()
        assertThat(expected.size).describedAs("oracle must be selective, not match every row").isLessThan(whole.size)
        assertThat(mine.map { it["id"].asText() }.toSet()).isEqualTo(expected)
    }

    @Test
    fun `one seat's identifiers never match inside another's`() {
        // The first version of this test ran only against the fixture's bulk responses -- and
        // every one of those names BOTH bp-active-1 and bp-active-10, so a substring false
        // positive changed nothing and the test passed with the quoting removed entirely. It
        // could not fail when the thing it was named for broke.
        //
        // So this plants a response that names ONLY bp-active-10. The collision it guards is the
        // id, not the address: "bp-active-1@" is not a substring of "bp-active-10@", but the id
        // "bp-active-1" is a substring of "bp-active-10" -- exactly as a real numeric Google id
        // 1234 sits inside 12345.
        val (tenantId, jobId) = runFixtureScan("evidence-substring")
        val one = seatIdByEmailPrefix(tenantId, "bp-active-1@")
        val ten = seatIdByEmailPrefix(tenantId, "bp-active-10@")
        val onlyTen = UUID.randomUUID()
        jdbc.sql(
            """insert into scan_evidence (id, tenant_id, scan_job_id, api, endpoint, request_params, response_body, http_status)
               values (?, ?, ?, 'directory', 'users.get', '{}'::jsonb, cast(? as jsonb), 200)""",
        ).params(
            onlyTen, tenantId, jobId,
            """{"id": "${googleIdOf(tenantId, ten)}", "primaryEmail": "${emailOf(tenantId, ten)}"}""",
        ).update()

        val idsOne = evidenceRows(tenantId, one, "seat").map { it["id"].asText() }
        val idsTen = evidenceRows(tenantId, ten, "seat").map { it["id"].asText() }

        assertThat(idsTen).describedAs("the planted row names bp-active-10, so it must be there").contains(onlyTen.toString())
        assertThat(idsOne).describedAs("bp-active-1 must not match inside bp-active-10").doesNotContain(onlyTen.toString())
    }

    @Test
    fun `an unrecognised scope is a 400, not a silent fallback to the whole job`() {
        val (tenantId, _) = runFixtureScan("evidence-badscope")
        mockMvc.get("/api/v1/seats/${anySeatId(tenantId)}/evidence") {
            signedIn(tenantId)
            param("scope", "everything")
        }.andExpect { status { isBadRequest() } }
    }

    @Test
    fun `tenant B gets 404 for tenant A's seat evidence`() {
        val (tenantId, _) = runFixtureScan("evidence-cross-a")
        val seatId = anySeatId(tenantId)
        val tenantB = tenants.create("C-evidence-cross-b", "evidence-cross-b.test")

        mockMvc.get("/api/v1/seats/$seatId/evidence") { signedIn(tenantB.id) }
            .andExpect { status { isNotFound() } }
    }

    @Test
    fun `evidence for an unknown seat id is 404`() {
        val tenant = tenants.create("C-evidence-unknown", "evidence-unknown.test")
        mockMvc.get("/api/v1/seats/${UUID.randomUUID()}/evidence") { signedIn(tenant.id) }
            .andExpect { status { isNotFound() } }
    }

    /**
     * Distinct from the case above: the seat id itself is real (it exists, under this
     * tenant), but no scan has ever judged it -- [ScanResultRepository.latestJobIdForSeat]
     * resolves to nothing. [SeatController.evidenceForSeat]'s own KDoc says this returns 200
     * with an empty bundle rather than 404, because there is nothing wrong with the request --
     * a domain freshly connected but not yet scanned looks exactly like this.
     */
    @Test
    fun `evidence for a seat that exists but has never been scanned is 200 with an empty bundle, not 404`() {
        val tenant = tenants.create("C-evidence-no-scan", "evidence-no-scan.test")
        val seatId = seatWithNoScanHistory(tenant.id)

        mockMvc.get("/api/v1/seats/$seatId/evidence") { signedIn(tenant.id) }
            .andExpect {
                status { isOk() }
                jsonPath("$.seatId") { value(seatId.toString()) }
                jsonPath("$.jobId") { value(null) }
                jsonPath("$.totalCount") { value(0) }
                jsonPath("$.rows") { isEmpty() }
            }
    }
}
