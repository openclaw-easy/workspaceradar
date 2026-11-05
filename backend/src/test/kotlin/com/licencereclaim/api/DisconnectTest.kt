package com.licencereclaim.api

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.auth.GoogleOAuthService
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.ScanOrchestrator
import com.licencereclaim.signedInAttributes
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.mock.mockito.SpyBean
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import java.util.UUID

/**
 * `DELETE /api/v1/tenant`. The point of this endpoint is that data is really gone, so that is
 * checked directly against the database -- table by table -- rather than inferred from a 200.
 */
@AutoConfigureMockMvc
class DisconnectTest(
    @Autowired val mockMvc: MockMvc,
    @Autowired val tenants: TenantRepository,
    @Autowired val credentials: CredentialRepository,
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {

    /** Spied, never called for real: a test must not revoke a token at the real Google. */
    @SpyBean
    lateinit var oauth: GoogleOAuthService

    @SpyBean
    lateinit var tenantRepository: TenantRepository

    private fun seedPrices() {
        FixtureDomain.listPrices.forEach { price ->
            jdbc.sql(
                """insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from)
                   values (?, ?, ?, ?, ?) on conflict do nothing""",
            ).params(price.skuId, price.monthlyPrice.currency.name, price.monthlyPrice.minorUnits, price.source, price.effectiveFrom)
                .update()
        }
    }

    /** A tenant with everything a real one accumulates: a credential, a full scan, evidence,
     *  verdicts, savings lines and a price override. */
    private fun populatedTenant(tag: String): UUID {
        seedPrices()
        val tenant = tenants.create("C-disconnect-$tag", "disconnect-$tag.test")
        credentials.save(tenant.id, "admin@disconnect-$tag.test", "refresh-$tag", listOf("scope"))
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        jdbc.sql(
            """insert into tenant_sku_price_override (tenant_id, sku_id, currency, monthly_price_minor, declared_by)
               values (?, '1010020028', 'EUR', 1200, 'admin@disconnect.test')""",
        ).param(tenant.id).update()
        jdbc.sql("insert into tenant_sku_commitment (tenant_id, sku_id, committed_seats) values (?, '1010020027', 160)")
            .param(tenant.id).update()
        return tenant.id
    }

    /**
     * Every table that has a `tenant_id` column, asked of the database itself. A table added
     * later -- without `on delete cascade` -- is picked up here automatically and fails the
     * test, instead of silently keeping a disconnected customer's data.
     */
    private fun tenantScopedTables(): List<String> =
        jdbc.sql(
            """select table_name from information_schema.columns
               where table_schema = 'public' and column_name = 'tenant_id'
               order by table_name""",
        ).query(String::class.java).list()

    private fun rowsFor(table: String, tenantId: UUID): Int =
        jdbc.sql("select count(*) from $table where tenant_id = ?").param(tenantId).query(Int::class.java).single()

    @Test
    fun `disconnecting deletes every row held about the domain, in every tenant-scoped table`() {
        doReturn(true).whenever(oauth).revoke(any())
        val tenantId = populatedTenant("all")
        val tables = tenantScopedTables()

        // Guard the guard: the check is only meaningful if the tables really held data first.
        assertThat(tables).describedAs("schema scan found no tenant-scoped tables").hasSizeGreaterThan(5)
        val populated = tables.filter { rowsFor(it, tenantId) > 0 }
        assertThat(populated).describedAs("tables holding this tenant's data before disconnect")
            .contains("oauth_credential", "seat", "seat_activity", "dormancy_verdict", "scan_evidence", "savings_line", "seat_leaver_storage")

        val session = MockHttpSession().apply { signedInAttributes(tenantId).forEach(::setAttribute) }
        mockMvc.delete("/api/v1/tenant") { this.session = session }
            .andExpect {
                status { isOk() }
                jsonPath("$.revokedAtGoogle") { value(true) }
                jsonPath("$.dataDeleted") { value(true) }
            }

        val leftovers = tables.associateWith { rowsFor(it, tenantId) }.filterValues { it > 0 }
        assertThat(leftovers).describedAs("rows left behind after disconnect").isEmpty()
        assertThat(tenants.find(tenantId)).isNull()
    }

    @Test
    fun `disconnecting one domain leaves every other domain's data exactly as it was`() {
        doReturn(true).whenever(oauth).revoke(any())
        val leaving = populatedTenant("leaving")
        val staying = populatedTenant("staying")
        val before = tenantScopedTables().associateWith { rowsFor(it, staying) }

        val session = MockHttpSession().apply { signedInAttributes(leaving).forEach(::setAttribute) }
        mockMvc.delete("/api/v1/tenant") { this.session = session }.andExpect { status { isOk() } }

        assertThat(tenantScopedTables().associateWith { rowsFor(it, staying) }).isEqualTo(before)
        assertThat(tenants.find(staying)).isNotNull()
    }

    @Test
    fun `the grant is revoked BEFORE the data is deleted -- the other order makes revoking impossible`() {
        doReturn(true).whenever(oauth).revoke(any())
        val tenantId = populatedTenant("order")

        val session = MockHttpSession().apply { signedInAttributes(tenantId).forEach(::setAttribute) }
        mockMvc.delete("/api/v1/tenant") { this.session = session }.andExpect { status { isOk() } }

        // Deleting first would destroy the refresh token revoke needs, and leave the app still
        // authorised in the customer's Admin console.
        inOrder(oauth, tenantRepository) {
            verify(oauth).revoke(tenantId)
            verify(tenantRepository).delete(tenantId)
        }
    }

    @Test
    fun `a Google that will not confirm the revoke still gets the data deleted, and says so`() {
        doReturn(false).whenever(oauth).revoke(any())
        val tenantId = populatedTenant("norevoke")

        val session = MockHttpSession().apply { signedInAttributes(tenantId).forEach(::setAttribute) }
        mockMvc.delete("/api/v1/tenant") { this.session = session }
            .andExpect {
                status { isOk() }
                // Reported honestly, so the UI can tell the admin to remove the app themselves.
                jsonPath("$.revokedAtGoogle") { value(false) }
                jsonPath("$.dataDeleted") { value(true) }
            }

        assertThat(tenantScopedTables().associateWith { rowsFor(it, tenantId) }.filterValues { it > 0 }).isEmpty()
    }

    @Test
    fun `the session is ended, so it cannot go on answering as a domain that no longer exists`() {
        doReturn(true).whenever(oauth).revoke(any())
        val tenantId = populatedTenant("session")
        val session = MockHttpSession().apply { signedInAttributes(tenantId).forEach(::setAttribute) }

        mockMvc.delete("/api/v1/tenant") { this.session = session }.andExpect { status { isOk() } }

        assertThat(storedSessions()).isZero() // ended in the store, not just on the mock
    }

    @Test
    fun `disconnecting with no session is a 401 and deletes nothing`() {
        val tenantId = populatedTenant("anon")
        val before = tenantScopedTables().associateWith { rowsFor(it, tenantId) }

        mockMvc.delete("/api/v1/tenant").andExpect { status { isUnauthorized() } }

        assertThat(tenantScopedTables().associateWith { rowsFor(it, tenantId) }).isEqualTo(before)
    }

    private fun storedSessions(): Int = jdbc.sql("select count(*) from spring_session").query(Int::class.java).single()
}
