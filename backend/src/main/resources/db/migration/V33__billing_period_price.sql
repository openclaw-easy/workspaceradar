-- The price the current period was billed at (billing spec §3, Plan card). Expand-only (README,
-- "Database migrations and rolling deploys"): one nullable column, which the running release ignores.
--
-- price_lookup_key is what Stripe holds now, and BillingService.syncTier switches that straight after
-- a scan, with proration_behavior=none: it is the next period's price, not this one's. No API call
-- can answer what this period cost without reading invoices, which the restricted key can't. Null on
-- a row not stored since this migration; the first store fills it.
alter table billing_account add column period_price_lookup_key text;
