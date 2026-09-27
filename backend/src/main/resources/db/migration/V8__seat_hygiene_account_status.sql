-- Audit B7: whether each account was suspended or archived at the scan, recorded with the facts
-- rather than joined from `seat` at read time (which holds only the latest state). Such accounts
-- cannot sign in, so they are shown but left out of every hygiene tally.
alter table seat_hygiene add column suspended boolean not null default false;
alter table seat_hygiene add column archived boolean not null default false;
