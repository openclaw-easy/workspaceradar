-- Mail forwarded outside the domain (docs/FEATURES.md, feature 14), from the login audit log's
-- email_forwarding_out_of_domain events. Only the destination's DOMAIN is kept, never the outside
-- address, which belongs to someone who is not the customer's user. Both tables hang off their
-- scan through the tenant-scoped foreign key (V9 rule), so retention and disconnect delete them.
create table forwarding_scan (
    scan_job_id        uuid primary key,
    tenant_id          uuid        not null references tenant(id) on delete cascade,
    -- False when the log could not be read: the view says "could not check", never "nobody".
    fetched            boolean     not null,
    unavailable_reason text,
    window_start       timestamptz not null,
    window_end         timestamptz not null,
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index forwarding_scan_tenant_idx on forwarding_scan (tenant_id);

create table mail_forwarding (
    scan_job_id        uuid        not null,
    tenant_id          uuid        not null references tenant(id) on delete cascade,
    actor_email        text        not null,
    destination_domain text        not null,
    -- The latest time in the window this user turned forwarding on to this domain.
    turned_on_at       timestamptz not null,
    primary key (scan_job_id, actor_email, destination_domain),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index mail_forwarding_tenant_idx on mail_forwarding (tenant_id);
