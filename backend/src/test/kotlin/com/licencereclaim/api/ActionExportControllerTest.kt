package com.licencereclaim.api

import com.licencereclaim.agent.ActionsTestBase
import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.agent.ProposalCandidate
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.Realisable
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.billing.PaidFeature
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** `GET /api/v1/agent/actions.csv` (spec 2026-11-20 §5, Review Focus 5), with actions on. */
class ActionExportControllerTest : ActionsTestBase() {
    @Autowired lateinit var proposalRepo: ProposalRepository
    @Autowired lateinit var actionRepo: com.licencereclaim.persistence.ActionRepository

    private val path = "/api/v1/agent/actions.csv"

    private fun tenantWithSeat(tag: String): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-ax-$tag", "ax-$tag.test")
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val seat = seats.emails(tenant.id).entries.first { it.value.startsWith("bs-dormant-0@") }.key
        return tenant.id to seat
    }

    private fun proposal(tenantId: UUID, seat: UUID): UUID {
        val now = Instant.now()
// A key of its own: the scan's agent hook may already have proposed this seat's real licence.
        val cand = ProposalCandidate(ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat, "test-${UUID.randomUUID()}", emptyList(), 1260, Currency.EUR,
            PriceProvenance.LIST_PRICE_ESTIMATE, Realisable.NOW, "x")
        return proposalRepo.insertAll(tenantId, listOf(cand), now, now.plus(Duration.ofDays(14))).single()
    }

    private fun action(tenantId: UUID, proposalId: UUID, seat: UUID, at: Instant, reason: String? = "HTTP_403", approvedBy: String? = "admin@x.test"): UUID {
        val id = UUID.randomUUID()
        jdbc.sql(
            """insert into action_evidence (id, tenant_id, proposal_id, kind, subject_id, sku_id, outcome, reason, approved_by, approved_at, started_at, finished_at,
                                            precheck_endpoint, precheck_verb, precheck_request, precheck_status, precheck_response,
                                            write_endpoint, write_verb, write_request, write_status, write_response)
               values (?, ?, ?, 'RELEASE_LICENCE', ?, '1010020027', 'DONE', ?, ?, ?, ?, ?,
                       'licensing.get', 'GET', '{}'::jsonb, 200, '{"secret":"google-body"}'::jsonb,
                       'licensing.delete', 'DELETE', '{}'::jsonb, 204, '{"secret":"google-body"}'::jsonb)""",
        ).params(id, tenantId, proposalId, seat, reason, approvedBy, Timestamp.from(at), Timestamp.from(at), Timestamp.from(at.plusSeconds(1))).update()
        return id
    }

    private fun get(tenantId: UUID?) = mockMvc.get(path) { if (tenantId != null) signedIn(tenantId) }.andReturn().response

    @Test
    fun `the file is the tenant's own actions, newest first, with every text column neutralised and no Google body`() {
        val (a, seatA) = tenantWithSeat("a")
        val (b, seatB) = tenantWithSeat("b")
        val pa = proposal(a, seatA)
        val t0 = Instant.parse("2026-11-03T09:30:00Z")
        val older = action(a, pa, seatA, t0, reason = "=HYPERLINK(\"http://evil.example\",\"x\")", approvedBy = "@admin@x.test")
        val newer = action(a, pa, seatA, t0.plusSeconds(3600), reason = "said, \"no\"\nthen", approvedBy = "+admin")
        val other = action(b, proposal(b, seatB), seatB, t0, reason = "other-tenant")

        val r = get(a)
        assertThat(r.status).isEqualTo(200)
        assertThat(r.contentType).isEqualTo("text/csv; charset=UTF-8")
        assertThat(r.getHeader("Content-Disposition")).isEqualTo("attachment; filename=\"workspaceradar-actions-${Instant.now().atZone(ZoneOffset.UTC).toLocalDate()}.csv\"")
        assertThat(r.getHeader("Cache-Control")).isEqualTo("no-store")
        val body = String(r.contentAsByteArray, Charsets.UTF_8)
        assertThat(body).startsWith("\uFEFF\"# WorkspaceRadar action log for ax-a.test, exported ")
        assertThat(body).contains("'=HYPERLINK(").contains(",'@admin@x.test,").contains(",'+admin,").contains("\"said, \"\"no\"\"\nthen\"")
        assertThat(body.indexOf(newer.toString())).describedAs("newest first").isLessThan(body.indexOf(older.toString()))
        assertThat(body).contains(",Released the 1010020027 licence,bs-dormant-0@fixture.example,").contains(",12.60,EUR,DONE,").contains(",200,204,")
        assertThat(body).describedAs("another tenant's actions are unreachable").doesNotContain(other.toString()).doesNotContain("other-tenant")
        assertThat(body).describedAs("Google's bodies stay in Activity").doesNotContain("google-body")
        // Ruling 491: the export reads only the columns it writes; Google's bodies are never loaded for it.
        val row = actionRepo.export(a, 10).single { it.id == newer }
        assertThat(row.precheckStatus to row.writeStatus).isEqualTo(200 to 204)
        assertThat(com.licencereclaim.persistence.ActionExportRow::class.java.declaredFields.map { it.name })
            .noneMatch { it.contains("request", ignoreCase = true) || it.contains("response", ignoreCase = true) || it.contains("identity", ignoreCase = true) }

        val empty = String(get(tenants.create("C-ax-empty", "ax-empty.test").id).contentAsByteArray, Charsets.UTF_8)
        assertThat(empty.removePrefix("\uFEFF").split("\r\n").filter { it.isNotEmpty() }).hasSize(2)
    }

    @Test
    fun `past 10 000 actions the newest 10 000 are kept and the file says so`() {
        val (t, seat) = tenantWithSeat("cap")
        val p = proposal(t, seat)
        jdbc.sql(
            """insert into action_evidence (id, tenant_id, proposal_id, kind, subject_id, sku_id, outcome, started_at, finished_at)
               select gen_random_uuid(), ?, ?, 'RELEASE_LICENCE', ?, '1010020027', 'FAILED', now() - (n || ' seconds')::interval, now()
               from generate_series(1, 10001) n""",
        ).params(t, p, seat).update()
        val body = String(get(t).contentAsByteArray, Charsets.UTF_8).removePrefix("\uFEFF")
        val lines = body.split("\r\n").filter { it.isNotEmpty() }
        assertThat(lines).hasSize(2 + ActionExportController.MAX_ROWS + 1)
        assertThat(lines.last()).isEqualTo("# truncated: the newest 10000 of 10001 actions")
    }

    @Test
    fun `no session is a 401, and the export is not a paid feature`() {
        assertThat(get(null).status).isEqualTo(401)
        val method = ActionExportController::class.java.methods.single { it.name == "actionsCsv" }
        assertThat(method.isAnnotationPresent(PaidFeature::class.java)).describedAs("ruling 426: the domain's own record, never gated").isFalse()
    }
}

/** With actions off there is nothing to export: 404, as `/actions`. */
class ActionExportOffTest : AgentTestBase() {
    @Test
    fun `with actions off the export is a 404`() {
        val tenant = tenants.create("C-ax-off", "ax-off.test")
        assertThat(mockMvc.get("/api/v1/agent/actions.csv") { signedIn(tenant.id) }.andReturn().response.status).isEqualTo(404)
    }
}
