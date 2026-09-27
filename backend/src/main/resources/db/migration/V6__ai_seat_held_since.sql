-- Audit B1: when our scans first saw a seat hold an AI add-on. The Licensing API gives no
-- assignment date, so this is the only lower bound on one. NULL means the seat already held it
-- at the tenant's first AI scan, so it predates our first look by an unknown amount. Carried
-- forward scan to scan by AiSeatStage.
alter table ai_seat add column held_since timestamptz;
