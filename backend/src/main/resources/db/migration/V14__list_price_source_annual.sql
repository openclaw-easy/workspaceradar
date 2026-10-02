-- Data only: corrects a provenance label, changes no schema and no price (CLAUDE.md Rules 3, 9).
--
-- The three seeded EUR list prices (Business Starter/Standard/Plus) were labelled as Google's
-- flexible-plan rates. On 2026-10-02 they were confirmed to be the ANNUAL-commitment rates on
-- https://workspace.google.com/intl/en_ie/pricing.html. ListPriceSeeder now writes the new
-- label; this relabels any row a database seeded before that change, so the database never
-- holds the same price twice, once under a label that is wrong. Amounts and effective_from are
-- untouched. On a fresh database it matches no rows.
--
-- The release still running during a deploy reads `source` only as a tie-break and as text,
-- so a relabelled row is still a row it can price with.
update sku_price
   set source = 'workspace.google.com/intl/en_ie/pricing.html:annual-commitment-standard:EUR:2026-10-02'
 where source = 'workspace.google.com/pricing.html:flexible-standard:EUR:2026-09-23'
   and not exists (
       select 1 from sku_price already
        where already.sku_id = sku_price.sku_id
          and already.currency = sku_price.currency
          and already.effective_from = sku_price.effective_from
          and already.source = 'workspace.google.com/intl/en_ie/pricing.html:annual-commitment-standard:EUR:2026-10-02'
   );

-- If both labels exist for the same price (the new seeder ran before this migration, which
-- Flyway's ordering should prevent), the wrongly-labelled duplicate is the one to go.
delete from sku_price
 where source = 'workspace.google.com/pricing.html:flexible-standard:EUR:2026-09-23';
