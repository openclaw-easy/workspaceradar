-- contract-migration: a unique index on agent_proposal (tenant_id, id), whose id is already the primary key, can refuse no write the running release makes; it exists only so action_evidence (V29) can carry the V9 composite foreign key.
create unique index agent_proposal_tenant_id_id_uk on agent_proposal (tenant_id, id);
