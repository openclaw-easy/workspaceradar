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

    private companion object {
        const val SELECT = """select id, google_customer_id, primary_domain, currency,
                                     plan_type, renewal_date from tenant"""
    }
}
