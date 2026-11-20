package com.licencereclaim.persistence

import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.ListPricePlan
import com.licencereclaim.pricing.PriceOverride
import com.licencereclaim.pricing.SkuPrice
import com.licencereclaim.savings.PlanType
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
     * The list prices that apply to a tenant on [planType], in [currency], as of [asOf].
     *
     * **Which plan's rows** ([pricePlanFor]): a tenant that declared FLEXIBLE gets Google's
     * Flexible rows; every other tenant -- ANNUAL_COMMITMENT, and UNKNOWN too -- gets the annual
     * rows, the lower figure, so a saving is never overstated for a tenant whose plan we do not
     * know. There is no fallback across plans: a SKU with no Flexible row is UNPRICED for a
     * Flexible tenant (an em dash, its own counted category), never an annual figure presented
     * as theirs. Every caller -- the scan stages, every repricing, Settings, edition fit, the
     * brief -- comes through here, so none of them can price a tenant at the other plan's rate.
     *
     * Deterministic order (see Review Focus 5): without `order by effective_from, source` the
     * resolved price would depend on Postgres's row order and the headline figure would stop
     * being reproducible between runs.
     */
    fun listPrices(currency: Currency, planType: PlanType, asOf: LocalDate): List<SkuPrice> =
        jdbc.sql(
            """select sku_id, currency, monthly_list_price_minor, source, effective_from, plan
               from sku_price
               where currency = ? and plan = ? and effective_from <= ?
               order by effective_from, source""",
        ).params(currency.name, pricePlanFor(planType).name, asOf).query { rs, _ ->
            SkuPrice(
                skuId = rs.getString("sku_id"),
                monthlyPrice = Money(
                    rs.getLong("monthly_list_price_minor"),
                    Currency.valueOf(rs.getString("currency").trim()),
                ),
                source = rs.getString("source"),
                effectiveFrom = rs.getDate("effective_from").toLocalDate(),
                plan = ListPricePlan.valueOf(rs.getString("plan")),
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

    /** Google's name for every SKU any kept scan saw, licence or AI add-on. */
    fun skuNamesSeen(tenantId: UUID): Map<String, String> =
        jdbc.sql(
            """select sku_id, max(sku_name) as sku_name from (
                 select sku_id, sku_name from seat_licence where tenant_id = ?
                 union all select sku_id, sku_name from ai_seat where tenant_id = ?
                 union all select sku_id, sku_name from addon_licence where tenant_id = ?) s
               group by sku_id""",
        ).params(tenantId, tenantId, tenantId).query { rs, _ -> rs.getString("sku_id") to rs.getString("sku_name") }.list().toMap()

    /** Seats per SKU the admin says they pay for (paid but unassigned seats). */
    fun commitments(tenantId: UUID): Map<String, Int> =
        jdbc.sql("select sku_id, committed_seats from tenant_sku_commitment where tenant_id = ?")
            .param(tenantId)
            .query { rs, _ -> rs.getString("sku_id") to rs.getInt("committed_seats") }
            .list().toMap()

    fun upsertCommitment(tenantId: UUID, skuId: String, seats: Int) {
        jdbc.sql(
            """insert into tenant_sku_commitment (tenant_id, sku_id, committed_seats, declared_at)
               values (?, ?, ?, now())
               on conflict (tenant_id, sku_id) do update set
                 committed_seats = excluded.committed_seats, declared_at = excluded.declared_at""",
        ).params(tenantId, skuId, seats).update()
    }

    fun deleteCommitment(tenantId: UUID, skuId: String) {
        jdbc.sql("delete from tenant_sku_commitment where tenant_id = ? and sku_id = ?").params(tenantId, skuId).update()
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
     * The SKUs the domain holds, by Google's name, with how many seats hold each: from the latest
     * scan that recorded licences, plus the AI add-ons the latest AI view recorded (they are kept
     * apart, in `ai_seat`), plus the add-ons READ on the newest finished scan's add-on read (ruling 274: never an older
     * scan's counts). What Settings lists for the admin to price.
     */
    fun domainSkus(tenantId: UUID): List<DomainSku> =
        jdbc.sql(
            """with lic as (
                 select sl.sku_id, max(sl.sku_name) as sku_name, count(distinct sl.seat_id) as seats
                 from seat_licence sl
                 where sl.tenant_id = ? and sl.scan_job_id = (
                   select j.id from scan_job j
                   where j.tenant_id = ? and exists (select 1 from seat_licence x where x.scan_job_id = j.id)
                   order by j.started_at desc limit 1)
                 group by sl.sku_id),
               ai as (
                 select a.sku_id, max(a.sku_name) as sku_name, count(distinct a.seat_id) as seats
                 from ai_seat a
                 where a.tenant_id = ? and a.scan_job_id = (
                   select j.id from scan_job j
                   where j.tenant_id = ? and exists (select 1 from ai_seat x where x.scan_job_id = j.id)
                   order by j.started_at desc limit 1)
                 group by a.sku_id),
               addon as (
                 select o.sku_id, max(o.sku_name) as sku_name, count(distinct o.seat_id) as seats
                 from addon_licence o
                 join addon_scan a on a.scan_job_id = o.scan_job_id and a.tenant_id = o.tenant_id
                 where o.tenant_id = ? and o.scan_job_id = (${AddOnRepository.LATEST_ADDON_SCAN})
                   and a.fetched
                   and not (o.product_id = any(coalesce(a.unread_products, '{}'::text[])))
                   and not (o.product_id = any(coalesce(a.not_readable_products, '{}'::text[])))
                 group by o.sku_id)
               select sku_id, sku_name, seats from lic
               union all
               select sku_id, sku_name, seats from ai where sku_id not in (select sku_id from lic)
               union all
               select sku_id, sku_name, seats from addon where sku_id not in (select sku_id from lic) and sku_id not in (select sku_id from ai)
               order by seats desc, sku_id""",
        ).params(tenantId, tenantId, tenantId, tenantId, tenantId, tenantId).query { rs, _ ->
            DomainSku(rs.getString("sku_id"), rs.getString("sku_name"), rs.getInt("seats"))
        }.list()

    /**
     * Ruling 228 (and the T12 pre-flight ruling): the one rule for which Archived User SKUs Settings offers. The Archived
     * User SKU of each Workspace edition held in the latest scan that recorded licences (the scan [domainSkus] lists).
     * Priceable, never a seat count; read by Settings' list, the add-on-only check and [isKnownSku] alike.
     */
    fun archivedUserOptions(tenantId: UUID): Set<String> =
        jdbc.sql(
            """select distinct sl.sku_id from seat_licence sl
               where sl.tenant_id = ? and sl.scan_job_id = (
                 select j.id from scan_job j
                 where j.tenant_id = ? and exists (select 1 from seat_licence x where x.scan_job_id = j.id)
                 order by j.started_at desc limit 1)""",
        ).params(tenantId, tenantId).query(String::class.java).list()
            .mapNotNull { AddOnProducts.ARCHIVED_USER_SKU_FOR[it] }.toSet()

    /**
     * SKUs this tenant's seats hold only as an add-on (`addon_licence`): not on the list-price table, not a Workspace
     * licence, not an AI add-on. The add-on read is optional and per product, so its seat counts are not a measured
     * "assigned" an unassigned-seat figure may rest on (ruling 184, as amended by final review I2): no seat count is
     * accepted for them and none is used.
     */
    fun addOnOnlySkus(tenantId: UUID): Set<String> =
        jdbc.sql(
            """select distinct o.sku_id from addon_licence o
               where o.tenant_id = ?
                 and not exists (select 1 from sku_price p where p.sku_id = o.sku_id)
                 and not exists (select 1 from seat_licence l where l.tenant_id = o.tenant_id and l.sku_id = o.sku_id)
                 and not exists (select 1 from ai_seat a where a.tenant_id = o.tenant_id and a.sku_id = o.sku_id)""",
        ).params(tenantId).query(String::class.java).set() + archivedUserOptions(tenantId)

    /**
     * Whether [skuId] is one an override may name (audit B19): on our list-price table, or held
     * by one of this tenant's seats as a licence or an AI add-on in any scan we kept. Anything
     * else is not a SKU this product will ever price, and an unbounded row per tenant besides.
     */
    fun isKnownSku(tenantId: UUID, skuId: String): Boolean =
        jdbc.sql(
            """select exists (select 1 from sku_price where sku_id = ?)
                   or exists (select 1 from seat_licence where tenant_id = ? and sku_id = ?)
                   or exists (select 1 from ai_seat where tenant_id = ? and sku_id = ?)
                   or exists (select 1 from addon_licence where tenant_id = ? and sku_id = ?)""",
        ).params(skuId, tenantId, skuId, tenantId, skuId, tenantId, skuId).query(Boolean::class.java).single() ||
            skuId in archivedUserOptions(tenantId)
}

/**
 * The list-price plan a tenant is priced at: Flexible rows only for a tenant that declared
 * FLEXIBLE; annual rows for everyone else, UNKNOWN included -- the lower, conservative figure.
 */
fun pricePlanFor(planType: PlanType): ListPricePlan =
    if (planType == PlanType.FLEXIBLE) ListPricePlan.FLEXIBLE else ListPricePlan.ANNUAL

/** A SKU the domain holds, as Settings lists it. */
data class DomainSku(val skuId: String, val skuName: String, val seatCount: Int)
