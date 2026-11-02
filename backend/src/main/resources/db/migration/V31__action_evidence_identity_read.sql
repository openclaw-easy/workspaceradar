-- Agent spec §4.3: a licence write addresses the user by email, so a Directory read by the user's
-- immutable Google id comes first, to see that the address still names the person the admin approved
-- acting on. That read is kept beside the precondition read and the write, verbatim, in its own
-- columns: the row then says which Google call answered what. Null on an action with no such read
-- (a suspension's one read is its precondition read) or that stopped before it. Expand-only.
alter table action_evidence add column identity_endpoint text;
alter table action_evidence add column identity_verb text;
alter table action_evidence add column identity_request jsonb;
alter table action_evidence add column identity_status int;
alter table action_evidence add column identity_response jsonb;
