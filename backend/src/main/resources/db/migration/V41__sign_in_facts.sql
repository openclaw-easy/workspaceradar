-- Spec 2026-11-19 §2 (accounts nobody ever signed in to). Expand-only: four nullable columns.
-- The Directory's agreedToTerms (false: Google says nobody has completed a first sign-in) and changePasswordAtNextLogin.
-- Null: Google did not send it, read as unknown. On seat, the latest roster's values; on dormancy_verdict, the values the
-- roster of that scan read (copied in ScanResultRepository.saveVerdicts, as last_login_time is since V18).
alter table seat add column agreed_to_terms boolean;
alter table seat add column change_password_at_next_login boolean;
alter table dormancy_verdict add column agreed_to_terms boolean;
alter table dormancy_verdict add column change_password_at_next_login boolean;
