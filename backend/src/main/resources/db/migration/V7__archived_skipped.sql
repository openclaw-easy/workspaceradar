-- Audit B6: archived users are excluded from the dormancy judgement (releasing an Archived User
-- licence deletes the retained data, so it is never a saving). The count skipped is kept on the
-- scan so the Seats screen can say so, rather than leaving them silently missing. Null for a
-- scan whose roster stage has not run, or that ran before this column existed.
alter table scan_job add column archived_skipped_count int check (archived_skipped_count >= 0);
