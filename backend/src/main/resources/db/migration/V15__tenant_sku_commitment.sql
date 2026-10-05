-- Paid but unassigned seats (docs/FEATURES.md, feature 13). How many licences of a SKU the admin
-- says they pay for, from their Google invoice: no API a direct customer may call returns it.
-- Only the count and when it was set -- no admin email, unlike a price override: nothing here
-- needs attribution. Deleted with the tenant by disconnect (on delete cascade).
create table tenant_sku_commitment (
    tenant_id      uuid        not null references tenant(id) on delete cascade,
    sku_id         text        not null,
    committed_seats int        not null check (committed_seats >= 0 and committed_seats <= 100000),
    declared_at    timestamptz not null default now(),
    primary key (tenant_id, sku_id)
);
