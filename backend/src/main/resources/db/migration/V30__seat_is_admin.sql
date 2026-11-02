-- Agent spec §4.2: the Directory's isAdmin / isDelegatedAdmin as the roster read them, stored the way
-- `archived` is, so a dormant admin is protected even when the hygiene report could not be read.
-- Null: not read yet (a seat last seen before this column), or Google sent neither flag. Expand-only.
alter table seat add column is_admin boolean;
