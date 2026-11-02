-- Agent spec §4.4: a suspension can be undone only while it is the suspension this app made. The first
-- scan that shows the seat unsuspended again closes that for good: anyone may suspend the seat later,
-- and Undo must not reverse their suspension. Stored on the row, because scans are pruned and the
-- verdict that showed it goes with them. Null: still open. Expand-only.
alter table action_evidence add column undo_closed_at timestamptz;
