# Billing: design

**Status: APPROVED 2026-10-10** (the owner: "do everything as you recommend", then asked for the Stripe
setup to go ahead). The owner chose on 2026-10-10 to keep
the 2026-10-05 prices and split (option A) and to take every other recommendation in this file.
Decisions from 2026-10-05 are in `docs/progress.md`, "billing decisions so far".

---

## 1. Why, and the principles

**Goal:** WorkspaceRadar earns money, self-serve, without breaking the wedge.

- **The number stays free** (CLAUDE.md §4, Rule 4). Connecting, the first scan, the savings
  figure and the seat list never ask for a card, an email or a plan. Every upgrade prompt
  appears only *after* the admin has seen their number.
- **Self-serve only** (Rule 5). Upgrade, change and cancel happen without talking to anyone.
- **Do not over-charge** (owner, 2026-10-05: "we want more payers"). When in doubt the code
  picks the cheaper tier, keeps a price until renewal, and keeps paid features through
  Stripe's retry period.
- **No data is taken away.** Ending a subscription stops future paid work; it never deletes or
  hides what the admin already has.

**Success:** an admin goes from the dashboard to paid in about a minute; nobody is ever billed
for a domain they disconnected; every subscription state shown in the app is traceable to a
Stripe object (the billing version of Rule 9).

## 2. What is free and what is paid

| | Free | Paid |
|---|---|---|
| Connect, scan, savings number, seat list, evidence drawer, brief | ✓ | ✓ |
| Renewal planner, Security (forwarding, shared mailboxes), edition fit, unassigned seats, price overrides, currency, plan type | ✓ | ✓ |
| Scans | one **completed** scan per rolling 30 days | any time (existing rate limits) |
| Weekly rescans with the weekly briefing, approved actions | – | ✓ |
| History (screen, never-used trend, savings banked card) | – | ✓ |
| AI seats view | – | ✓ |
| Exports: seat CSV, renewal-plan CSV, savings report PDF | – | ✓ |

- A scan that ends `FAILED`, `ABANDONED` or `SCAN_SUPERSEDED` does not use up the free scan;
  `COMPLETE` and `PARTIAL` do. The free limit counts `MANUAL` scans only (free tenants have no
  `SCHEDULED` ones).
- "Savings banked" needs two scans, so it is paid by construction; it sits with History.
- A free tenant sees a locked feature as a short card ("Part of WorkspaceRadar Paid: weekly
  rescans with the weekly briefing, approved actions, history, AI seats and exports. €5 a month
  for your domain.") with one Upgrade
  button. Never a modal, never on the Connect screen (`Connect.test.tsx` keeps asserting that).

## 3. Prices and tiers

Four Stripe prices, looked up by **lookup key** (no price ids in config):

| Lookup key | Tier | Interval | Amount |
|---|---|---|---|
| `wr_small_month` | Small, ≤ 25 licensed users | month | €5.00 |
| `wr_small_year` | Small | year | €50.00 |
| `wr_business_month` | Business, 26+ | month | €15.00 |
| `wr_business_year` | Business | year | €150.00 |

All EUR, tax behaviour as Managed Payments requires, product tax code `txcd_10103001`.

- **Licensed users** = distinct seats holding at least one licence in the tenant's latest
  `COMPLETE` or `PARTIAL` scan (`count(distinct seat_id)` over `seat_licence`), suspended ones
  included, since Google bills them too. A new query, `ScanResultRepository.licensedUserCount`.
- Upgrade is offered only once such a scan exists, so the tier is always known at checkout.
- **Tier changes take effect at renewal.** After each scan of a paid tenant, if the computed tier
  differs from the subscription's, the subscription item's price is switched with
  `proration_behavior=none`: the current period keeps its price, the next invoice uses the new
  one. Applies both ways (a shrinking domain gets cheaper too).
- The Plan card states it: "From {date}: €15 a month, 26 licensed users." Stripe's price is already
  the next period's by then, so `billing_account.period_price_lookup_key` (V33) keeps what this
  period was billed at, and moves on with a new subscription or a new period end (2026-11-02).

## 4. Architecture

New package `com.licencereclaim.billing`, using the official `stripe-java` SDK.

### 4.1 Data (one migration, expand-only)

```
billing_account (
  google_customer_id      text primary key,       -- NOT a FK to tenant: survives disconnect
  stripe_customer_id      text not null unique,
  stripe_subscription_id  text unique,
  status                  text,                   -- Stripe's subscription status, verbatim
  price_lookup_key        text,
  current_period_end      timestamptz,
  cancel_at_period_end    boolean not null default false,
  stripe_synced_at        timestamptz not null    -- the Stripe object's state we last stored
)
stripe_event (id text primary key, type text not null, received_at timestamptz not null)
```

Keyed by Google customer id because disconnect deletes the `tenant` row and everything under
it (`DisconnectService`), while a Stripe subscription lives on. A reconnect of the same Google
customer finds its subscription again. `stripe_event` makes webhooks idempotent; rows older
than 30 days are pruned by `RetentionScheduler`.

Owner decision 2026-10-10: an ended `billing_account` of a domain that is not connected is deleted 30 days after its subscription ended (`RetentionScheduler.pruneEndedBillingAccounts`); a connected domain keeps its row, so a free tenant can still find its Stripe customer.

No personal data is stored: Stripe collects the payer's email and card itself, as merchant of
record. We send Stripe only the Google customer id (as `client_reference_id` and metadata) and
the primary domain (as the customer's name, so the receipt says which domain it is for).

### 4.2 Entitlement

`BillingService.isPaid(tenant): Boolean`, the one place every gate asks.

- Billing **disabled** (`BILLING_ENABLED=false`, the default): everyone is paid. This is
  today's behaviour, so the code can ship dark and be switched on after the notice period (§7).
- Otherwise paid when the account's `status` is `active`, `trialing` or `past_due`
  (`past_due` = Stripe is still retrying the card), **or** `canceled` with
  `current_period_end` in the future.
- Stripe keeps `current_period_end` on a cancelled subscription whether or not that period was paid,
  and a failed renewal has already moved it a whole period on. So an end over money is stored as
  ended: `cancellation_details.reason` `payment_failed` or `payment_disputed` stores `ended_at`, and
  anything that was `incomplete`, `past_due`, `unpaid` or `paused` when it was cancelled stores the time
  we saw it end (2026-11-02). A stored `canceled` is final.
- Free for `unpaid`, `incomplete`, `incomplete_expired`, `canceled` past the period end, or no
  account.
- `BILLING_COMP_CUSTOMER_IDS` (comma-separated Google customer ids): always paid. For the
  owner's own domain and the Google reviewer's demo; no UI.

### 4.3 Gates

- **API:** paid endpoints (History, AI seats, the three exports) answer **402** with
  `{ "reason": "PAID_FEATURE" }` for a free tenant. A small interceptor keyed by a
  `@PaidFeature` annotation on the handler, so a new endpoint opts in visibly.
- **Manual scans:** `ScanController` answers **402** `{ "reason": "FREE_SCAN_USED",
  "nextFreeScanAt": … }` for a free tenant whose last completed manual scan is under 30 days
  old. Checked before the existing rate limits.
- **Weekly rescans:** `TenantRepository.dueForMonitoring` stays as is; `MonitoringScheduler`
  skips tenants that are not paid, so the briefing's rescans stop with them.
- The frontend reads `GET /api/v1/billing` (below) once per session view and renders locked
  cards; the 402 is the backstop, not the UX.

### 4.4 Endpoints

| Endpoint | Auth | Does |
|---|---|---|
| `GET /api/v1/billing` | session | `{ enabled, paid, tier, licensedUsers, status, interval, currentPeriodEnd, cancelAtPeriodEnd, nextFreeScanAt, prices }` |
| `POST /api/v1/billing/checkout` `{ interval: MONTH \| YEAR }` | session | Creates a Checkout Session (`mode=subscription`, `managed_payments[enabled]=true`, the tier's price, `client_reference_id` = Google customer id, success/cancel back to Settings) and returns its URL. 409 `{ reason }`: `ALREADY_PAID` (a paid status), `SUBSCRIPTION_NEEDS_ATTENTION` (`unpaid` or `paused`, fixed in the portal; or `incomplete` with no open session, or one Stripe still lists after its session was expired, which clears within 23 hours; never a second plan), `NO_SCAN_YET`. An `incomplete` with an open session is a declined card: the same price returns that session, another expires it first (2026-11-02). |
| `POST /api/v1/billing/manage` | session | Returns the URL where the payer manages the subscription (§4.6). |
| `POST /stripe/webhook` | Stripe signature | §4.5 |

The webhook path is outside `/api` and needs no session. `SameOriginWriteFilter` already lets
a request with neither `Sec-Fetch-Site` nor `Origin` through; the signature is the authority,
as the HMAC token is for unsubscribe.

### 4.5 Webhooks

Events: `checkout.session.completed`, `customer.subscription.created`, `.updated`, `.deleted`.

1. Read the raw body; verify `Stripe-Signature` with `Webhook.constructEvent` (5-minute
   tolerance). Bad signature → 400, logged without the body.
2. Insert the event id into `stripe_event`; a duplicate → 200 and stop.
3. **Re-fetch the subscription from Stripe** and store that, rather than trusting the event's
   snapshot. Events can arrive out of order; the fetched object is current by definition.
4. 200. Any failure → 500, so Stripe retries (it does for 3 days).

Stripe stops after those 3 days, so a daily sweep (`RetentionScheduler.refreshStaleSubscriptions`)
re-fetches every subscription stored as live whose `current_period_end` has passed (2026-11-02). When
the stored subscription ends, a paying one Stripe still holds for that customer takes its place.

A checkout completes in the browser before the webhook may arrive, so the success page polls
`GET /api/v1/billing` for a few seconds and also triggers a direct sync of that Checkout
Session (`POST /api/v1/billing/checkout/{sessionId}/sync`, same code path as step 3, only for
a session whose `client_reference_id` is the caller's own customer id).

### 4.6 Managing and cancelling

**Resolved 2026-10-10** from Stripe's Managed Payments docs ("How it works"): customers can always
manage subscriptions on link.com, and the merchant may *also* offer the customer portal; it is the
only way they can change the card on a Managed Payments subscription (the API cannot set
`default_payment_method`). So `/billing/manage` returns a **customer portal session** URL, and
Settings mentions link.com as the other place. The portal configuration exists (§10): cancel at
period end with a reason, update the card, invoices, email/address/VAT id; plan switching off,
since the server picks the tier.

### 4.7 Disconnect and abandonment

- On disconnect (by the admin, or the 365-day abandonment sweep), if the Google customer has an
  active subscription, set `cancel_at_period_end=true` at Stripe. The admin is leaving; billing
  them further would be over-charging. The disconnect dialog says so: "Your paid plan ends on
  {date}; you won't be charged again."
- `past_due` and `unpaid` are cancelled at once instead (`DELETE /v1/subscriptions/{id}`), even if
  already set to end: left live, Stripe could still collect the open invoice after that promise. The
  dialog says "ends now". `incomplete` is left alone: Stripe lets it change only its metadata and
  default source, it can't charge by itself, and it expires within 23 hours. An open Checkout Session is
  expired, so a tab left open can't start a subscription for a domain that has gone. One subscription
  refusing doesn't stop the others (2026-11-02).
- **Every** live subscription of the domain's Stripe customer is set to end, asked of Stripe, not
  only the stored one: a lost webhook leaves none stored, and two tabs that both paid leave one
  unstored (final review, 2026-10-10). A second live subscription is logged as a warning when it
  is first stored, so the owner can refund one.
- A Stripe failure here does not block the disconnect (the Google revoke and data deletion are
  the promise); it is logged and retried by a daily sweep that asks Stripe about the customer of
  every account whose Google customer has no tenant row, whatever its stored status. An ended
  account of a gone domain is deleted 30 days after its period only once Stripe confirms its
  customer has no live subscription left.
- **Removed at Google instead (2026-11-12, billing audit).** An admin who removes or blocks the app
  in the Google Admin console never reaches the disconnect, and a paying domain is never swept as
  abandoned, so it was charged for ever. `scan/WithdrawnGrantBilling` asks Google daily for a token
  for every domain billing would still charge (live and not set to end, or overdue). Only
  `invalid_grant` counts; an outage or our own client's error changes nothing, and an accepted grant
  clears the clock (`tenant.google_refused_since`). Refused at every check over 7 days and again on
  the day (unless most paying domains are refused at once, which points at our own OAuth app: then
  nothing ends and it is logged at error): billing ends exactly as above (`BillingService.endForWithdrawnGrant`), the domain and its
  data stay, and the connecting admin gets one email (`tenant.grant_loss_notice_pending`, retried
  until SES accepts it; not sent if the plan was renewed since). Not covered on purpose: a 403 on a
  scan (the connecting admin lost the role), which a reconnect by another admin fixes.

## 5. Frontend

- **Settings → Plan** section: free or paid, tier and why ("18 licensed users, so Small"),
  monthly/yearly choice with both prices, Upgrade; when paid, renewal date, "ends on" when
  cancelled, Manage button.
- **Locked states** for History, AI seats, the export buttons, and the scan button once the free
  scan is used ("Your next free scan is on 9 November. Paid scans any time.").
- **Return from Checkout:** Settings with `?checkout=success` shows "Payment received, your
  plan is being activated" until `paid` turns true.
- Copy follows the app's rules: no pronoun for people, currency always stated.

## 6. Configuration and secrets

`BILLING_ENABLED`, `STRIPE_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET`, `BILLING_COMP_CUSTOMER_IDS`.
When enabled, startup fails if a key is not set, or if Stripe answers with a wrong price set: a
lookup key missing, or one not in EUR, not every 1 month/year, not tax-inclusive, or not exactly
500 / 5000 / 1500 / 15000 minor units (as `ContactProperties.requireComplete` does). A call that fails
does not stop the app: it resolves the prices on first use, asking again at most once a minute (final
review, 2026-10-10). Stripe not answering at all is logged as a warning. **A key Stripe refuses (401,
403) is one of those failures, not a startup failure** (corrected 2026-11-02): it is logged at ERROR
with the status, the app serves and paying domains keep their plan, and nobody can check out until
it is fixed. Keys go to Secrets Manager `licence-reclamation/app`
first, then `.env` on the instance via a `sync-billing.sh` modelled on `sync-analytics.sh`, and
`docker-compose.yml` passes them through. Test-mode keys locally; live keys only on the server.

## 7. Legal and rollout

Billing ships **dark** (`BILLING_ENABLED=false`), then:

1. Update Terms §4 (fees, tiers, renewal, cancellation, no refunds for a partial period beyond
   what the law and Stripe's MoR terms give), the "while the service is free" liability line,
   the privacy policy (Stripe as merchant of record, what we send it), and the FAQ copies in
   `frontend/index.html` and `llms.txt`. Stripe receives no Workspace data, so it is not a
   sub-processor under the DPA; the privacy policy still names it.
2. The terms promise **30 days' notice in the app** before charging: a dismissible banner on
   the dashboard from the day the new terms are published.
3. Owner's steps (never done by Claude): create the separate WorkspaceRadar Stripe account,
   enable Managed Payments and accept its terms, `stripe login` the CLI to it.
4. Test mode end to end (products, prices, webhook endpoint, `stripe listen`, `stripe trigger`),
   then live mode products and webhook, then `BILLING_ENABLED=true` on or after day 30.

GA4 funnel (existing allow-listed server events): `checkout_started`, `subscription_started`,
`subscription_ended`, with tier and interval only.

## 8. Testing

- Entitlement: every Stripe status × billing on/off × comp list, as a pure table test.
- Gates: each `@PaidFeature` endpoint 402s free and 200s paid; an architecture test fails if a
  History/AI-seats/export handler lacks the annotation.
- Free scan: completed, partial, failed, superseded, 29 vs 31 days.
- Webhook: valid and invalid signatures, duplicate event, out-of-order events (the re-fetch
  wins), Stripe down → 500.
- Stripe calls go through one `StripeGateway` interface; tests use a fake, plus a
  MockWebServer test of the real gateway's requests (`managed_payments`, `proration_behavior`,
  lookup keys).
- Tier: 25 vs 26 licensed users; a tier change after a scan switches the price with no
  proration.
- Disconnect cancels at period end; a Stripe failure doesn't block the disconnect.
- Frontend: Plan section in each state, locked cards, the success polling, Connect still free
  of payment words.
- Live, before switching on: one real test-mode checkout through Managed Payments in the browser.

## 9. Not in this version

Coupons, trials, seat-based pricing, invoices inside the app (Stripe sends them), currencies
other than EUR, billing through the Marketplace itself (we bill directly; the listing links to
our own checkout), refunds tooling.

## 10. Stripe setup (test mode, done 2026-10-10 with the CLI)

Account **WorkspaceRadar** `acct_EXAMPLE0000000001` (DE, EUR; details submitted, charges
enabled), created by the owner; CLI profile `workspaceradar`. Managed Payments is on: a test
Checkout Session with `managed_payments[enabled]=true` was created, then expired.

| Object | Id (test mode) |
|---|---|
| Product WorkspaceRadar Small (`metadata.tier=SMALL`, tax code `txcd_10103001`) | `prod_EXAMPLE0000000011` |
| Product WorkspaceRadar Business (`metadata.tier=BUSINESS`, same tax code) | `prod_EXAMPLE0000000010` |
| `wr_small_month` €5.00 | `price_EXAMPLE0000000002` |
| `wr_small_year` €50.00 | `price_EXAMPLE0000000003` |
| `wr_business_month` €15.00 | `price_EXAMPLE0000000004` |
| `wr_business_year` €150.00 | `price_EXAMPLE0000000005` |
| Customer portal configuration (default) | `bpc_EXAMPLE0000000000` |

- Prices are **tax-inclusive**: €5 is what the admin pays (owner: "do not over-charge").
- Managed Payments turns on Adaptive Pricing: a payer outside the euro area sees a converted
  local price at checkout; we still charge and record EUR.
- **Test mode has no webhook endpoint:** the owner skipped test mode. Live mode came next:

**Live mode, created 2026-11-02 in the Dashboard** (also in Secrets Manager as `STRIPE_LIVE_CATALOG`):

| Object | Id (live mode) |
|---|---|
| Product WorkspaceRadar Small (`metadata.tier=SMALL`, tax code `txcd_10103001`) | `prod_EXAMPLE0000000012` |
| Product WorkspaceRadar Business (`metadata.tier=BUSINESS`, same tax code) | `prod_EXAMPLE0000000013` |
| `wr_small_month` €5.00 | `price_EXAMPLE0000000006` |
| `wr_small_year` €50.00 | `price_EXAMPLE0000000007` |
| `wr_business_month` €15.00 | `price_EXAMPLE0000000008` |
| `wr_business_year` €150.00 | `price_EXAMPLE0000000009` |
| Customer portal configuration (default) | `bpc_EXAMPLE0000000000` |
| Webhook `https://workspaceradar.com/stripe/webhook`, API `2026-09-30.endive`, the four events | `we_EXAMPLE0000000000` |

Differences from test mode: the portal keeps Stripe's default cancellation reasons, and its Terms
and Privacy links come from the business details. The restricted key `workspaceradar-production`
holds Customers, Checkout Sessions, Subscriptions and Customer Portal write, and Prices read.
- **Ending a subscription:** the portal sets `cancel_at` to the period end and leaves
  `cancel_at_period_end` false (seen live, 2026-11-02). The app treats either as ending.
- **Dashboard only (owner):** branding (icon on the Desktop as `workspaceradar-stripe-icon.png`,
  colours `#4F46E5` / `#7C3AED`), Checkout settings → terms and privacy links, and the support
  email in business details (Stripe escalates Link support cases to it).

