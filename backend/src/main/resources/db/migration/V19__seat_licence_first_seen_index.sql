-- Never-used licences (ScanResultRepository.NEVER_USED_LICENCE) look up when a (seat, SKU) pair
-- was first seen, across every scan of the tenant. Only (scan_job_id) and (tenant_id) were
-- indexed, so that subquery scanned all of a tenant's licence rows once per seat. Expand-only:
-- a new non-unique index, which a release from before this migration never notices.
create index if not exists seat_licence_tenant_seat_sku_idx on seat_licence (tenant_id, seat_id, sku_id);
