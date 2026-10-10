-- Which Google Workspace plan a list price is for (CLAUDE.md Rule 3, spec §9). Until now every
-- sku_price row was read as an annual-commitment rate; from 2026-10-10 the table also holds
-- Google's published Flexible rates, and a FLEXIBLE tenant is priced at those.
--
-- Expand-only (README, "Database migrations and rolling deploys"):
--   * a new column with a default, so every existing row is ANNUAL -- which is what it is -- and
--     every insert an older release makes (its seeder names no plan) is ANNUAL too;
--   * the primary key (sku_id, currency, effective_from, source) is NOT changed: a Flexible row
--     carries its own `source`, which names its plan, so it never collides with an annual one.
--
-- A release from before this migration does not know the column and reads every row whatever
-- its plan, picking the latest effective_from and breaking ties on the greatest `source`. It
-- must still price every tenant at the ANNUAL rate. That is not left to luck: ListPriceSeeder
-- refuses (and so fails startup on) any Flexible row that lacks an annual row for the same SKU,
-- currency and effective_from whose source sorts after it, so the old pick always lands on
-- the annual row. ListPriceSeederTest replays the old query and pick to prove it.
alter table sku_price
    add column if not exists plan text not null default 'ANNUAL'
        check (plan in ('ANNUAL', 'FLEXIBLE'));
