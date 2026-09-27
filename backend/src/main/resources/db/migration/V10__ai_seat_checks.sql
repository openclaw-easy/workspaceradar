-- Audit B22: ai_seat gets the invariants savings_line has had since V1, so the database cannot
-- hold an AI seat state the domain forbids (AiSeatVerdict, NotJudgedReason, PricedLicence).
alter table ai_seat add constraint ai_seat_verdict_ck
    check (verdict in ('IN_USE', 'NO_ACTIVITY_IN_APPS', 'NOT_JUDGED'));
alter table ai_seat add constraint ai_seat_provenance_ck
    check (price_provenance in ('ADMIN_DECLARED', 'LIST_PRICE_ESTIMATE', 'UNPRICED'));
-- An amount is present exactly when the add-on is priced.
alter table ai_seat add constraint ai_seat_amount_matches_provenance_ck
    check ((monthly_amount_minor is null) = (price_provenance = 'UNPRICED'));
-- A reason exactly when the seat was not judged, and only a reason the engine can give.
alter table ai_seat add constraint ai_seat_reason_matches_verdict_ck
    check ((not_judged_reason is null) = (verdict <> 'NOT_JUDGED')
           and (not_judged_reason is null
                or not_judged_reason in ('ACTIVITY_UNAVAILABLE', 'ACCOUNT_TOO_NEW', 'FIRST_OBSERVATION', 'ASSIGNED_RECENTLY')));

-- V3 added this beside V1's scan_job_tenant_idx on (tenant_id, started_at desc), which serves
-- the same lookups in either direction. Two identical indexes only double the write cost.
drop index if exists scan_job_tenant_started_idx;
