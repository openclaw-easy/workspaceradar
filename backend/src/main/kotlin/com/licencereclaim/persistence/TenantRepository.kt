package com.licencereclaim.persistence

import com.licencereclaim.money.Currency
import com.licencereclaim.savings.PlanType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.LocalDate
import java.util.UUID

data class Tenant(
    val id: UUID,
    val googleCustomerId: String,
    val primaryDomain: String,
    val currency: Currency,
    val planType: PlanType,
    val renewalDate: LocalDate?,
)

@Repository
class TenantRepository(private val jdbc: JdbcClient) {

    fun create(googleCustomerId: String, primaryDomain: String): Tenant {
        val id = UUID.randomUUID()
        jdbc.sql(
            """insert into tenant (id, google_customer_id, primary_domain) values (?, ?, ?)
               on conflict (google_customer_id) do nothing""",
        ).params(id, googleCustomerId, primaryDomain).update()
        return findByGoogleCustomerId(googleCustomerId)!!
    }

    fun findByGoogleCustomerId(googleCustomerId: String): Tenant? =
        jdbc.sql("$SELECT where google_customer_id = ?").param(googleCustomerId).query(::map).optional().orElse(null)

    fun find(tenantId: UUID): Tenant? =
        jdbc.sql("$SELECT where id = ?").param(tenantId).query(::map).optional().orElse(null)

    fun updatePlan(tenantId: UUID, planType: PlanType, renewalDate: LocalDate?) {
        jdbc.sql(
            """update tenant set plan_type = ?, renewal_date = ?, plan_declared_at = now()
               where id = ?""",
        ).params(planType.name, renewalDate, tenantId).update()
    }

    private fun map(rs: java.sql.ResultSet, @Suppress("UNUSED_PARAMETER") rowNum: Int) = Tenant(
        id = rs.getObject("id", UUID::class.java),
        googleCustomerId = rs.getString("google_customer_id"),
        primaryDomain = rs.getString("primary_domain"),
        currency = Currency.valueOf(rs.getString("currency").trim()),
        planType = PlanType.valueOf(rs.getString("plan_type")),
        renewalDate = rs.getDate("renewal_date")?.toLocalDate(),
    )

    /**
     * Deletes the tenant and -- through `on delete cascade` on every tenant-scoped table -- every
     * row this product holds about that domain: the encrypted refresh token, the roster, every
     * seat's activity and verdict, the savings lines, the raw evidence and the price overrides.
     * `docs/DATA-INVENTORY.md` lists those tables; `DisconnectTest` checks each one is empty
     * afterwards rather than trusting the cascade declarations to have been written everywhere.
     *
     * Returns whether a row was deleted, so a second call is a harmless no-op rather than an
     * error -- a double-submitted disconnect must not look like a failure to the admin.
     */
    fun delete(tenantId: UUID): Boolean =
        jdbc.sql("delete from tenant where id = ?").param(tenantId).update() > 0

    private companion object {
        const val SELECT = """select id, google_customer_id, primary_domain, currency,
                                     plan_type, renewal_date from tenant"""
    }
}
