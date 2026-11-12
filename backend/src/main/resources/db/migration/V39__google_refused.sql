-- Billing audit 2026-11-12, finding 1 (scan/WithdrawnGrantBilling). Expand-only.
-- Since when Google has refused the domain's grant at every daily check of a paying domain; null once it accepts it.
alter table tenant add column google_refused_since timestamptz;
-- Billing was ended because of that refusal, and the connecting admin has not been told yet (a failed send is retried).
alter table tenant add column grant_loss_notice_pending boolean not null default false;
