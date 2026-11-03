-- Whether a queued message's body names seats, so the sender can take the names out if the admin switches
-- them off before it goes (expand-only: an older instance inserting without it leaves false).
alter table agent_message add column names_seats boolean not null default false;
-- A message queued before this column may name seats if its domain has ever had names on, switched off since or not.
-- A row marked here that names nobody only costs the template's words in place of the model's, if names are off at send.
update agent_message m set names_seats = true
  from tenant t
 where t.id = m.tenant_id and m.sent_at is null and t.names_in_email_set_at is not null;
