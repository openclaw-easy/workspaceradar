-- Audit B21: every foreign key to a seat or a scan now includes tenant_id, so the schema itself
-- refuses a row that names another tenant's seat or scan. The code already scopes every query
-- by tenant; this makes a bug that forgets to fail loudly instead of mixing two customers' data.
--
-- The composite key needs a matching unique constraint on the referenced side. The existing
-- single-column foreign keys are found in the catalogue rather than named here, so none is
-- missed whatever Postgres called it. ON DELETE CASCADE is kept, as before.

alter table seat add constraint seat_tenant_id_id_uk unique (tenant_id, id);
alter table scan_job add constraint scan_job_tenant_id_id_uk unique (tenant_id, id);

do $$
declare
    fk record;
begin
    for fk in
        select c.conname,
               c.conrelid::regclass as child,
               a.attname           as column_name,
               c.confrelid::regclass as parent
        from pg_constraint c
        join pg_attribute a on a.attrelid = c.conrelid and a.attnum = c.conkey[1]
        where c.contype = 'f'
          and array_length(c.conkey, 1) = 1
          and c.confrelid in ('seat'::regclass, 'scan_job'::regclass)
    loop
        execute format('alter table %s drop constraint %I', fk.child, fk.conname);
        execute format(
            'alter table %s add constraint %I foreign key (tenant_id, %I) references %s (tenant_id, id) on delete cascade',
            fk.child, fk.child || '_' || fk.column_name || '_tenant_fk', fk.column_name, fk.parent
        );
    end loop;
end
$$;
