-- Whether a queued message's body names seats, so the sender can take the names out if the admin switches
-- them off before it goes (expand-only: an older instance inserting without it leaves false).
alter table agent_message add column names_seats boolean not null default false;
