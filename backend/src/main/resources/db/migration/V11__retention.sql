-- Retention (docs/decisions/2026-09-27-scan-history-retention.md): when an admin last opened
-- the app. Weekly monitoring pauses after 90 days of nobody coming back, and the domain is
-- disconnected after 12 months. Existing tenants start their idle clock now.
alter table tenant add column last_admin_seen_at timestamptz not null default now();
