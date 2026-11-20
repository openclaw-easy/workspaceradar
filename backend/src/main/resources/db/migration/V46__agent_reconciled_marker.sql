-- Ruling 570 (Ask Radar rulings): when the agent's hook (AgentScanHook) finished reconciling this scan's findings, written in the
-- hook's own transaction. Null while it has not, and after a failed hook until HookRecoverySweep (ruling 571) reconciles the
-- scan. Expand-only: one nullable column; the release still running during a deploy never reads it, and a rollback to it
-- ignores the column.
alter table scan_job add column agent_reconciled_at timestamptz;

-- Backfill for scans finished before this release, whose hook could not write the marker: a scan a finding names (created, last
-- seen or resolved on it) was reconciled; each tenant's latest finished scan is marked too, which a clean domain leaves no
-- finding on. A latest scan may predate the agent; marking it equals the old 5-minute grace (ruling 570).
-- Dated with the scan's own finish: the hook ran right after it.
update scan_job j
   set agent_reconciled_at = coalesce(j.finished_at, j.started_at)
 where j.status in ('COMPLETE', 'PARTIAL')
   and (exists (select 1 from agent_finding f
                 where f.tenant_id = j.tenant_id
                   and (f.first_scan_job_id = j.id or f.last_scan_job_id = j.id or f.resolved_by_scan_job_id = j.id))
        or j.id in (select distinct on (tenant_id) id from scan_job
                     where status in ('COMPLETE', 'PARTIAL')
                     order by tenant_id, started_at desc));
