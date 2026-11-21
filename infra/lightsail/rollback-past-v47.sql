-- Run BEFORE starting any build older than V47 (scheduled approved actions, ruling 641), with the app stopped, in one
-- transaction (psql's -1). Safe to run again: a second run changes nothing. Tested as written by RollbackPastV47Test.
--
-- Why: the older build's runner has no idea of `due_at`, so it would release every waiting scheduled approval within a
-- minute, and it reads `hold_reason` with HoldReason.valueOf, which throws on NOT_PAID, PLAN_CHANGED and SCHEDULE_MISSED.
-- And the older build never checks the plan is paid at run time, so an approval held NOT_PAID would run on a lapsed plan.
--
-- 1. Every approval that is only waiting and has a schedule or one of the three new holds goes back to PROPOSED, as
--    returnApprovalsOfReplacedAdmin does (ruling 38): decision cleared, the seven schedule columns and a Run-now moment
--    (`run_now_at`, ruling 662) cleared, 14 days to live.
--    The admin approves again on the older build, which asks for payment at the click. A claim in flight or an unknown
--    outcome is left to the older build's reaper and its next scan, as every release leaves them.
update agent_proposal p set
    state = 'PROPOSED', decided_at = null, decided_by = null, decided_via = null,
    decline_reason = null, snoozed_until = null, hold_reason = null,
    expires_at = now() + interval '14 days',
    scheduled_for = null, scheduled_zone = null, due_at = null, run_by = null,
    scheduled_plan = null, scheduled_renewal = null, scheduled_at = null, run_now_at = null
 where state = 'APPROVED' and undo_of_action_id is null
   and (scheduled_for is not null or hold_reason in ('NOT_PAID', 'PLAN_CHANGED', 'SCHEDULE_MISSED'))
   and hold_reason is distinct from 'UNKNOWN_OUTCOME'
   and not exists (select 1 from action_evidence a where a.tenant_id = p.tenant_id and a.proposal_id = p.id
                     and a.outcome in ('RUNNING', 'UNKNOWN_OUTCOME'));

-- 2. No row of any state keeps a hold the older build cannot read.
update agent_proposal set hold_reason = null where hold_reason in ('NOT_PAID', 'PLAN_CHANGED', 'SCHEDULE_MISSED');
