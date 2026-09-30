package com.licencereclaim.persistence

import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.PriceOverride
import com.licencereclaim.pricing.SkuPrice
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.LocalDate
import java.util.UUID

/**
 * List prices are maintained data, not tenant data -- see [listPrices]. Overrides are
 * per-tenant admin-declared rates, kept in a separate table (spec section 2.3).
 */
@Repository
class SkuPriceRepository(private val jdbc: JdbcClient) {

    /**
     * Deterministic order (see Review Focus 5): without `order by effective_from, source` the
     * resolved price would depend on Postgres's row order and the headline figure would stop
     * being reproducible between runs.
     */
    fun listPrices(currency: Currency, asOf: LocalDate): List<SkuPrice> =
        jdbc.sql(
            """select sku_id, currency, monthly_list_price_minor, source, effective_from
               from sku_price
               where currency = ? and effective_from <= ?
               order by effective_from, source""",
        ).params(currency.name, asOf).query { rs, _ ->
            SkuPrice(
                skuId = rs.getString("sku_id"),
                monthlyPrice = Money(
                    rs.getLong("monthly_list_price_minor"),
                    Currency.valueOf(rs.getString("currency").trim()),
                ),
                source = rs.getString("source"),
                effectiveFrom = rs.getDate("effective_from").toLocalDate(),
            )
        }.list()

    fun overrides(tenantId: UUID): Map<String, PriceOverride> =
        jdbc.sql(
            """select sku_id, currency, monthly_price_minor
               from tenant_sku_price_override
               where tenant_id = ?""",
        ).param(tenantId).query { rs, _ ->
            PriceOverride(
                skuId = rs.getString("sku_id"),
                monthlyPrice = Money(
                    rs.getLong("monthly_price_minor"),
                    Currency.valueOf(rs.getString("currency").trim()),
                ),
            )
        }.list().associateBy { it.skuId }

    fun upsertOverride(tenantId: UUID, skuId: String, money: Money, declaredBy: String) {
        jdbc.sql(
            """insert into tenant_sku_price_override
               (tenant_id, sku_id, currency, monthly_price_minor, declared_by, declared_at)
               values (?, ?, ?, ?, ?, now())
               on conflict (tenant_id, sku_id) do update set
                 currency = excluded.currency,
                 monthly_price_minor = excluded.monthly_price_minor,
                 declared_by = excluded.declared_by,
                 declared_at = excluded.declared_at""",
        ).params(tenantId, skuId, money.currency.name, money.minorUnits, declaredBy).update()
    }

    /** Drops every declared price not in [currency]: a rate in another currency no longer applies. */
    fun deleteOverridesNotIn(tenantId: UUID, currency: Currency): Int =
        jdbc.sql("delete from tenant_sku_price_override where tenant_id = ? and currency <> ?")
            .params(tenantId, currency.name).update()

    /** Withdraws a declared price (audit B20); the SKU falls back to the list price, if any. */
    fun deleteOverride(tenantId: UUID, skuId: String) {
        jdbc.sql("delete from tenant_sku_price_override where tenant_id = ? and sku_id = ?").params(tenantId, skuId).update()
    }

    /**
     * Whether [skuId] is one an override may name (audit B19): on our list-price table, or held
     * by one of this tenant's seats as a licence or an AI add-on in any scan we kept. Anything
     * else is not a SKU this product will ever price, and an unbounded row per tenant besides.
     */
    fun isKnownSku(tenantId: UUID, skuId: String): Boolean =
        jdbc.sql(
            """select exists (select 1 from sku_price where sku_id = ?)
                   or exists (select 1 from seat_licence where tenant_id = ? and sku_id = ?)
                   or exists (select 1 from ai_seat where tenant_id = ? and sku_id = ?)""",
        ).params(skuId, tenantId, skuId, tenantId, skuId).query(Boolean::class.java).single()
}
