-- Agent step 3a (spec docs/superpowers/specs/2026-11-07-agent-step3-design.md §8). Expand-only.
-- How a routine came on: by the admin in the app, or with the first paid subscription (§1.1).
alter table agent_routine add column set_via text not null default 'APP'
    check (set_via in ('APP', 'UPGRADE'));
-- The release proposals one "approve all" link in this message covers, frozen at queue time (§2.1).
alter table agent_message add column batch_proposal_ids uuid[] not null default '{}';
-- The Message-ID the recipient actually sees: SES replaces ours (§2.4).
alter table agent_message add column sent_message_id text;
-- When the admin answered or dismissed "your domain as I see it" (§3).
alter table tenant add column profile_answered_at timestamptz;
