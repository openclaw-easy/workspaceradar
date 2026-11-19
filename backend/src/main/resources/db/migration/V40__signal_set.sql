-- Spec 2026-11-19 §1 (mail-client use). Expand-only: one nullable column, one with a default.
-- Whether this scan read the optional mail-app usage parameters: false read them, true Google refused them and the scan
-- read without them, null a scan from before they existed (which did not read them either).
alter table scan_job add column optional_signals_dropped boolean;
-- This scan read a different signal set from the finished scan before it, in either direction; a scan from before this
-- column counts as not having read them. The history reports what moved only because the measure changed apart, once.
alter table scan_job add column signal_set_changed boolean not null default false;
