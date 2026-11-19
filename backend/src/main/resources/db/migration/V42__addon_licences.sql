-- Spec 2026-11-19 §3 (every licence product). Expand-only: two new tables.
-- Disconnect removes them with the tenant; a pruned scan or seat takes its rows (V9's tenant-scoped keys).

-- One row per scan: whether the add-on read ran (fetched), and which products it could not read. Unread: refused, failed
-- or not understood. Not readable: Google answered 400 or 404, most likely because the domain has none. A product in
-- either list is unknown on that scan, never "none".
create table addon_scan (
    scan_job_id           uuid    not null primary key,
    tenant_id             uuid    not null references tenant(id) on delete cascade,
    fetched               boolean not null,
    unread_products       text[]  not null default '{}',
    not_readable_products text[]  not null default '{}',
    unmatched_assignments int     not null default 0,
    unavailable_reason    text,
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index addon_scan_tenant_idx on addon_scan (tenant_id);

-- One row per (seat, add-on SKU) a scan read: Google's product, SKU and name, and the price it is costed at. No list price
-- is seeded for these products (Rule 3), so a row is ADMIN_DECLARED or UNPRICED unless one is added later.
create table addon_licence (
    scan_job_id          uuid    not null,
    seat_id              uuid    not null,
    tenant_id            uuid    not null references tenant(id) on delete cascade,
    product_id           text    not null,
    sku_id               text    not null,
    sku_name             text    not null,
    monthly_amount_minor bigint  check (monthly_amount_minor >= 0),
    currency             char(3) not null,
    price_provenance     text    not null,
    primary key (scan_job_id, seat_id, sku_id),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade,
    foreign key (tenant_id, seat_id) references seat (tenant_id, id) on delete cascade,
    constraint addon_licence_provenance_ck check (price_provenance in ('ADMIN_DECLARED', 'LIST_PRICE_ESTIMATE', 'UNPRICED')),
    constraint addon_licence_amount_matches_provenance_ck check ((monthly_amount_minor is null) = (price_provenance = 'UNPRICED'))
);
create index addon_licence_tenant_idx on addon_licence (tenant_id);
