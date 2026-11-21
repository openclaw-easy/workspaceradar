-- Scheduled approved actions (docs/superpowers/specs/2026-11-21-scheduled-actions-design.md §7; rulings 600-622). Expand-only:
-- nullable columns, one check every existing row passes (all seven columns null), one partial index. The release still running
-- during a deploy never writes these columns, so every row it writes has them all null and passes the check (ruling 623).

-- A schedule is an approval with a date (ruling 600): `scheduled_for` in `scheduled_zone`, due at `due_at` (06:00 local, ruling
-- 603), never run at or after `run_by` (ruling 606), under the plan and renewal date it was approved for (ruling 609), the date
-- decision made at `scheduled_at`. All seven are set together or not at all.
alter table agent_proposal
    add column scheduled_for     date,
    add column scheduled_zone    text,
    add column due_at            timestamptz,
    add column run_by            timestamptz,
    add column scheduled_plan    text,
    add column scheduled_renewal date,
    add column scheduled_at      timestamptz,
    add constraint agent_proposal_schedule_ck check (
        (scheduled_for is null and scheduled_zone is null and due_at is null and run_by is null
             and scheduled_plan is null and scheduled_renewal is null and scheduled_at is null)
        or (scheduled_for is not null and scheduled_zone is not null and due_at is not null and run_by is not null
             and scheduled_plan is not null and scheduled_at is not null and run_by > due_at)
    );
create index agent_proposal_due_idx on agent_proposal (due_at) where state = 'APPROVED' and due_at is not null;

-- When the admin chose Run now on a scheduled approval (ruling 657): the schedule is cleared (ruling 617), and this keeps the
-- moment the date was overridden. Set only by a Run now; cleared when the approval is returned to a new admin.
alter table agent_proposal add column run_now_at timestamptz;

-- The schedule an action ran (or was skipped) under, copied by the claim, so the evidence keeps it after the proposal is pruned
-- (Rule 8). Null for an immediate approval and for Run now (ruling 617).
alter table action_evidence
    add column scheduled_for  date,
    add column scheduled_zone text,
    add column due_at         timestamptz,
    add column scheduled_at   timestamptz,
    -- The proposal's `run_now_at`, copied by the claim (ruling 657): the action ran at once on a date the admin overrode.
    add column run_now_at     timestamptz;
