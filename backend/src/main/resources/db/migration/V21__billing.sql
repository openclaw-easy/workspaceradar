-- Billing (docs/superpowers/specs/2026-10-10-billing-design.md §4.1). Expand-only (README,
-- "Database migrations and rolling deploys"): two new tables; nothing existing changes.
--
-- billing_account is keyed by the Google customer id and is deliberately NOT a foreign key to
-- tenant: disconnecting deletes the tenant row and everything under it (DisconnectService), while
-- a Stripe subscription lives on until its period ends. A reconnect of the same Google customer
-- finds it again. No personal data: Stripe, as merchant of record, holds the payer's email and card.
create table billing_account (
    google_customer_id     text primary key,
    stripe_customer_id     text        not null unique,
    stripe_subscription_id text unique,
    status                 text,
    price_lookup_key       text,
    current_period_end     timestamptz,
    cancel_at_period_end   boolean     not null default false,
    stripe_synced_at       timestamptz not null
);

-- One row per Stripe event id, so a redelivered webhook is answered 200 and not processed again.
-- Pruned after 30 days by RetentionScheduler.pruneStripeEvents.
create table stripe_event (
    id          text primary key,
    type        text        not null,
    received_at timestamptz not null
);
create index stripe_event_received_idx on stripe_event (received_at);
