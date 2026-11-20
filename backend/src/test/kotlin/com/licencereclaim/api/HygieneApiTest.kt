package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.UsageReport
import com.licencereclaim.google.UsageReportRow
import com.licencereclaim.hygiene.HygieneEngine
import com.licencereclaim.hygiene.HygieneEngine.Companion.ADMIN_ROLES
import com.licencereclaim.hygiene.HygieneEngine.Companion.AUTHORIZED_APPS
import com.licencereclaim.hygiene.HygieneEngine.Companion.LESS_SECURE_APPS
import com.licencereclaim.hygiene.HygieneEngine.Companion.PASSWORD_LENGTH_COMPLIANCE
import com.licencereclaim.hygiene.HygieneEngine.Companion.PASSWORD_STRENGTH
import com.licencereclaim.hygiene.HygieneEngine.Companion.TWO_SV_ENFORCED
import com.licencereclaim.hygiene.HygieneEngine.Companion.TWO_SV_ENROLLED
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.scan.HygieneStage
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get
import java.time.LocalDate
import java.util.UUID

/** `GET /api/v1/scans/{id}/hygiene` (docs/FEATURES.md, Batch 4 feature 4), end to end. */
class HygieneApiTest : ApiTestBase() {

    /** Every fixture account but the 5 suspended ones: what the tallies count (B7). */
    private val ACTIVE_ACCOUNTS = FixtureDomain.EXPECTED_TOTAL_SEATS - 5

    private fun row(id: String, vararg facts: Pair<String, String>) = UsageReportRow(id, mapOf(*facts))

    private val hygieneRows = listOf(
        row("bp-active-0", ADMIN_ROLES to "2", TWO_SV_ENROLLED to "false", TWO_SV_ENFORCED to "false", AUTHORIZED_APPS to "4",
            PASSWORD_STRENGTH to "WEAK", PASSWORD_LENGTH_COMPLIANCE to "NON_COMPLIANT", LESS_SECURE_APPS to "true"),
        row("ent-active-0", ADMIN_ROLES to "1", TWO_SV_ENROLLED to "true", TWO_SV_ENFORCED to "true", AUTHORIZED_APPS to "0",
            PASSWORD_STRENGTH to "STRONG", PASSWORD_LENGTH_COMPLIANCE to "COMPLIANT", LESS_SECURE_APPS to "false"),
        row("bs-active-0", ADMIN_ROLES to "0", TWO_SV_ENROLLED to "true", PASSWORD_STRENGTH to "STRONG"),
        // Reported, but with a label Google's docs never promised: kept verbatim, counted unknown.
        row("bs-active-1", ADMIN_ROLES to "0", PASSWORD_STRENGTH to "MEDIUM"),
    )

    private inner class HygieneClient(
        private val rows: List<UsageReportRow> = hygieneRows,
        private val throwOnHygiene: Boolean = false,
        /** Dates whose Accounts data Google flags as only partly landed. */
        private val partialOn: (LocalDate) -> Boolean = { false },
    ) : GoogleWorkspaceClient by FixtureDomain.client {
        val hygieneRequests = mutableListOf<Pair<LocalDate, List<String>>>()

        override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport {
            if (!parameters.containsAll(HygieneEngine.PARAMETERS)) return FixtureDomain.client.getUserUsageReport(date, parameters)
            hygieneRequests += date to parameters
            if (throwOnHygiene) throw IllegalStateException("simulated bug in the hygiene stage")
            return UsageReport(date, rows, incomplete = partialOn(date))
        }
    }

    private fun scan(tag: String, client: GoogleWorkspaceClient): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-hyg-$tag", "hyg-$tag.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        return tenant.id to job.id
    }

    private fun view(tenantId: UUID, jobId: UUID): JsonNode = objectMapper.readTree(
        mockMvc.get("/api/v1/scans/$jobId/hygiene") { signedIn(tenantId) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString,
    )

    private fun JsonNode.seat(prefix: String) = this["seats"].single { it["primaryEmail"].asText().startsWith(prefix) }

    private fun tally(node: JsonNode) = Triple(node["yes"].asInt(), node["no"].asInt(), node["unknown"].asInt())

    private fun assertSavingsUnchanged(tenantId: UUID, jobId: UUID) {
        mockMvc.get("/api/v1/scans/$jobId/savings") { signedIn(tenantId) }
            .andExpect { jsonPath("$.realisableNow.minorUnits") { value(FixtureDomain.EXPECTED_REALISABLE_MINOR.toInt()) } }
    }

    /** B7: an account that cannot sign in is shown, marked, and kept out of the counts. */
    @Test
    fun `suspended and archived accounts are marked and left out of the tallies`() {
        val weak = arrayOf(ADMIN_ROLES to "0", TWO_SV_ENROLLED to "false", PASSWORD_STRENGTH to "WEAK")
        val archiving = object : GoogleWorkspaceClient by HygieneClient(
            listOf(row("bs-suspended-0", *weak), row("bs-dormant-0", *weak), row("bs-active-0", *weak)),
        ) {
            override fun listUsers() = FixtureDomain.client.listUsers().map {
                if (it.primaryEmail.startsWith("bs-dormant-0@")) it.copy(archived = true) else it
            }
        }
        val (tenantId, jobId) = scan("inactive", archiving)
        val body = view(tenantId, jobId)

        assertThat(body.seat("bs-suspended-0@")["suspended"].asBoolean()).isTrue()
        assertThat(body.seat("bs-dormant-0@")["archived"].asBoolean()).isTrue()
        assertThat(body.seat("bs-active-0@")["suspended"].asBoolean()).isFalse()
        val summary = body["summary"]
        assertThat(summary["twoSvEnrolled"]["no"].asInt()).describedAs("only the active account").isEqualTo(1)
        assertThat(summary["suspendedCount"].asInt()).isEqualTo(5)
        assertThat(summary["archivedCount"].asInt()).isEqualTo(1)
    }

    @Test
    fun `each seat's facts are read on the scan's snapshot date, with admins and their 2SV counted`() {
        val client = HygieneClient()
        val (tenantId, jobId) = scan("facts", client)
        val body = view(tenantId, jobId)
        val snapshot = jobs.find(tenantId, jobId)!!.usageSnapshotDate!!

        // One request, for exactly the seven parameters and the three accepted strength keys, on the date the verdicts were measured.
        assertThat(client.hygieneRequests).containsExactly(snapshot to HygieneEngine.PARAMETERS + HygieneEngine.STRENGTH_PARAMETERS)
        assertThat(body["state"].asText()).isEqualTo("READY")
        assertThat(body["reportDate"].asText()).isEqualTo(snapshot.toString())
        assertThat(body["seats"]).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)

        val summary = body["summary"]
        // The fixture's 5 suspended accounts are listed but not tallied (B7).
        assertThat(summary["seatCount"].asInt()).isEqualTo(ACTIVE_ACCOUNTS)
        assertThat(tally(summary["admins"])).isEqualTo(Triple(2, 2, ACTIVE_ACCOUNTS - 4))
        assertThat(tally(summary["adminsTwoSvEnrolled"])).isEqualTo(Triple(1, 1, 0))
        assertThat(tally(summary["twoSvEnrolled"])).isEqualTo(Triple(2, 1, ACTIVE_ACCOUNTS - 3))
        assertThat(tally(summary["strongPassword"])).isEqualTo(Triple(2, 1, ACTIVE_ACCOUNTS - 3))
        assertThat(tally(summary["lessSecureAppsAllowed"])).isEqualTo(Triple(1, 1, ACTIVE_ACCOUNTS - 2))
        assertThat(summary["totalAuthorizedApps"].asInt()).isEqualTo(4)

        val admin = body.seat("bp-active-0@")
        assertThat(admin["adminRoles"].asInt()).isEqualTo(2)
        assertThat(admin["twoSvEnrolled"].asBoolean()).isFalse()
        assertThat(admin["passwordStrength"].asText()).isEqualTo("WEAK")
        assertThat(admin["passwordLengthCompliant"].asBoolean()).isFalse()
        assertThat(admin["lessSecureAppsAllowed"].asBoolean()).isTrue()

        val odd = body.seat("bs-active-1@")
        assertThat(odd["passwordStrength"].isNull).isTrue()
        assertThat(odd["passwordStrengthRaw"].asText()).isEqualTo("MEDIUM")

        val absent = body.seat("bs-dormant-0@")
        assertThat(absent["inReport"].asBoolean()).isFalse()
        assertThat(absent["twoSvEnrolled"].isNull).describedAs("unknown, never compliant").isTrue()
        assertThat(absent["adminRoles"].isNull).isTrue()
        assertThat(absent["admin"].isNull).describedAs("neither the Directory nor the report said").isTrue()
        assertThat(admin["admin"].asBoolean()).describedAs("from the report's role count").isTrue()
    }

    /** Live scan, 2026-10-13: Accounts data stayed partial on the snapshot, and the Security screen read "could not check". */
    @Test
    fun `when the snapshot's Accounts data is partial, the latest complete day is read and named`() {
        val snapshot = FixtureDomain.SNAPSHOT_DATE
        val client = HygieneClient(partialOn = { it >= snapshot.minusDays(1) })
        val (tenantId, jobId) = scan("partial-accounts", client)
        val body = view(tenantId, jobId)

        assertThat(client.hygieneRequests.map { it.first })
            .containsExactly(snapshot, snapshot.minusDays(1), snapshot.minusDays(2))
        assertThat(body["state"].asText()).isEqualTo("READY")
        assertThat(body["reportDate"].asText()).isEqualTo(snapshot.minusDays(2).toString())
        assertThat(body["seats"]).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
    }

    @Test
    fun `when no recent day is complete, the screen says it could not check, after a bounded search`() {
        val client = HygieneClient(partialOn = { true })
        val (tenantId, jobId) = scan("all-partial-accounts", client)
        val body = view(tenantId, jobId)

        assertThat(client.hygieneRequests).hasSize(HygieneStage.MAX_DAYS_BACK.toInt() + 1)
        assertThat(body["state"].asText()).isEqualTo("UNAVAILABLE")
        assertThat(body["seats"]).isEmpty()
        assertSavingsUnchanged(tenantId, jobId)
    }

    /** Live scan, 2026-10-13: the report left out the role count, and the super admin vanished. */
    @Test
    fun `an admin the Directory names is saved and shown as one, even when the report says nothing about them`() {
        val directoryAdmin = object : GoogleWorkspaceClient by HygieneClient() {
            override fun listUsers() = FixtureDomain.client.listUsers().map {
                if (it.primaryEmail.startsWith("bs-dormant-0@")) it.copy(isAdmin = true) else it
            }
        }
        val (tenantId, jobId) = scan("directory-admin", directoryAdmin)
        val body = view(tenantId, jobId)

        val named = body.seat("bs-dormant-0@")
        assertThat(named["inReport"].asBoolean()).isFalse()
        assertThat(named["adminRoles"].isNull).isTrue()
        assertThat(named["admin"].asBoolean()).isTrue()
        // One more known admin than the report alone gives (2), and one fewer unknown; 2SV unknown for them.
        assertThat(tally(body["summary"]["admins"])).isEqualTo(Triple(3, 2, ACTIVE_ACCOUNTS - 5))
        assertThat(tally(body["summary"]["adminsTwoSvEnrolled"])).isEqualTo(Triple(1, 1, 1))
    }

    @Test
    fun `a report without the hygiene fields leaves every fact unknown, never compliant`() {
        // The plain fixture answers with its own activity parameters and none of the hygiene ones.
        val (tenantId, jobId) = scan("absent", FixtureDomain.client)
        val summary = view(tenantId, jobId)["summary"]
        listOf("twoSvEnrolled", "twoSvEnforced", "admins", "strongPassword", "passwordLengthCompliant", "lessSecureAppsAllowed")
            .forEach { fact ->
                assertThat(tally(summary[fact])).describedAs(fact).isEqualTo(Triple(0, 0, ACTIVE_ACCOUNTS))
            }
    }

    @Test
    fun `an empty report is UNAVAILABLE, not a clean bill of health, and the scan still completes`() {
        val (tenantId, jobId) = scan("empty", HygieneClient(rows = emptyList()))
        val body = view(tenantId, jobId)
        assertThat(body["status"].asText()).isEqualTo("COMPLETE")
        assertThat(body["state"].asText()).isEqualTo("UNAVAILABLE")
        assertThat(body["unavailableReason"].asText()).isEqualTo("NO_REPORT_DATA")
        assertThat(body["summary"].isNull).isTrue()
        assertThat(body["seats"]).isEmpty()
        assertSavingsUnchanged(tenantId, jobId)
    }

    @Test
    fun `a bug in the hygiene stage is recorded and cannot fail the licence scan`() {
        val (tenantId, jobId) = scan("throws", HygieneClient(throwOnHygiene = true))
        assertThat(jobs.find(tenantId, jobId)!!.status).isEqualTo(ScanStatus.COMPLETE)
        val body = view(tenantId, jobId)
        assertThat(body["state"].asText()).isEqualTo("UNAVAILABLE")
        assertThat(body["unavailableReason"].asText()).isEqualTo("HYGIENE_STAGE_ERROR")
        assertSavingsUnchanged(tenantId, jobId)
    }

    @Test
    fun `a scan from before this view is NOT_RECORDED, and a running one is PENDING`() {
        val (tenantId, jobId) = scan("legacy", HygieneClient())
        jdbc.sql("delete from seat_hygiene where scan_job_id = ?").param(jobId).update()
        jdbc.sql("delete from hygiene_scan where scan_job_id = ?").param(jobId).update()
        assertThat(view(tenantId, jobId)["state"].asText()).isEqualTo("NOT_RECORDED")

        val running = jobs.create(tenantId, FixtureDomain.THRESHOLD_DAYS)
        assertThat(view(tenantId, running.id)["state"].asText()).isEqualTo("PENDING")
    }

    @Test
    fun `a FAILED scan is a 409, an unknown session a 401, and another tenant's scan a 404`() {
        val (tenantId, jobId) = scan("guards", HygieneClient())
        mockMvc.get("/api/v1/scans/$jobId/hygiene").andExpect { status { isUnauthorized() } }

        val other = tenants.create("C-hyg-other", "hyg-other.test")
        mockMvc.get("/api/v1/scans/$jobId/hygiene") { signedIn(other.id) }
            .andExpect { status { isNotFound() } }

        val failed = jobs.create(tenantId, FixtureDomain.THRESHOLD_DAYS)
        jobs.markFailed(tenantId, failed.id, "NO_USAGE_DATA", null)
        mockMvc.get("/api/v1/scans/${failed.id}/hygiene") { signedIn(tenantId) }
            .andExpect { status { isEqualTo(409) } }
    }
}
