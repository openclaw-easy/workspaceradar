-- Batch 4, feature 4: account hygiene facts from the Accounts usage report, which the product
-- already reads under admin.reports.usage.readonly (no new scope).
--
-- Tenant-scoped with ON DELETE CASCADE, so disconnect removes them. Every fact column is
-- nullable, and null means unknown: Google did not report it. It is never read as compliant.

create table hygiene_scan (
    scan_job_id        uuid primary key references scan_job(id) on delete cascade,
    tenant_id          uuid    not null references tenant(id) on delete cascade,
    -- False when the report could not be read or was empty; then there are no seat rows, and the
    -- view says "could not check" rather than showing an empty, clean-looking list.
    fetched            boolean not null,
    unavailable_reason text,
    report_date        date
);
create index hygiene_scan_tenant_idx on hygiene_scan (tenant_id);

create table seat_hygiene (
    scan_job_id                 uuid    not null references scan_job(id) on delete cascade,
    seat_id                     uuid    not null references seat(id) on delete cascade,
    tenant_id                   uuid    not null references tenant(id) on delete cascade,
    in_report                   boolean not null,
    two_sv_enrolled             boolean,
    two_sv_enforced             boolean,
    admin_roles                 int,
    authorized_apps             int,
    -- Google's own labels, verbatim. Interpreted at read time (HygieneEngine), so a label we do
    -- not recognise today is still on record.
    password_strength           text,
    password_length_compliance  text,
    less_secure_apps_allowed    boolean,
    primary key (scan_job_id, seat_id)
);
create index seat_hygiene_tenant_idx on seat_hygiene (tenant_id);
