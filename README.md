# WorkspaceRadar

> **Open-source release (December 2026), MIT License.** WorkspaceRadar ran as a hosted Google
> Workspace Marketplace app at workspaceradar.com from October 2026; the hosted service is winding
> down, and this repository is its complete source and history: the Kotlin/Spring Boot backend,
> the React frontend, the Flyway schema, the deployment scripts, and every spec, decision record
> and work note it was built from. See [LICENSE](LICENSE) and [NOTICE](NOTICE) (fonts, badges and
> the legal pages keep their own terms).
>
> **To run your own copy** you need your own Google Cloud project and OAuth client with the
> Admin SDK, Reports and Enterprise License Manager APIs enabled ([docs/GOOGLE-SETUP.md](docs/GOOGLE-SETUP.md)),
> your own operator details in [docs/legal/operator.properties](docs/legal/operator.properties),
> and your own GA4 measurement id in `frontend/src/lib/analytics.ts` (a placeholder,
> `G-XXXXXXXXXX`, ships; the browser loads it only after a visitor accepts the consent banner).
> Billing, the agent and every optional Google scope are off unless you switch them on; the
> configuration table below says how.
>
> **About the docs.** They are kept as written while the product was live. Personal details and
> account identifiers were replaced with placeholders before publication: `OWNER` for a GitHub
> account, `Max Mustermann` / `Musterstraße 1` for the operator, `123456789012` for the AWS
> account, documentation IP ranges (`203.0.113.0/24`, `198.51.100.0/24`) for servers, and
> `…_EXAMPLE…` for Stripe and Google identifiers. The repository and code packages still use the
> working name `licence-reclamation`.

Google Workspace licence reclamation: finds licences nobody is using and what they cost, at
[workspaceradar.com](https://workspaceradar.com) (live since 2026-10-05). The product was
called "Licence Reclamation" until 2026-10-04, then "WorkspaceCost" for a day; the repo and the code
packages keep the old name.

A self-serve Google Workspace Marketplace app that finds genuinely inactive licences and shows
the admin the exact euro savings from removing them. Since 2026-10-28 it is being reshaped into
an AI agent for the Workspace admin that watches the domain, briefs by email, proposes actions
with their euro effect and acts only on explicit approval; steps 1 and 2 (approved actions) are
built, off by default in the code, and switched on in production since 2026-10-31 ("Deploying the
agent" below). See `CLAUDE.md` for the product contract,
`docs/superpowers/specs/2026-09-21-licence-reclamation-design.md` for the technical design and
`docs/superpowers/specs/2026-10-28-workspace-agent-design.md` for the agent.

This file is release-readiness documentation: how to actually run the thing, and what is
honestly not done yet. `docs/STATUS.md` is where current work is picked up.

## Prerequisites

- JDK 21 (the backend's Gradle toolchain pins this explicitly)
- Docker, for local Postgres (`docker-compose.yml`) **and** for the backend's Testcontainers-based
  test suite — `./gradlew test` will fail without a running Docker daemon
- Node.js + npm, for the frontend (`frontend/package.json` pins Vite 8 / Vitest 5 / TS ~6.0)
- A Google Cloud project with OAuth credentials, **only if** you intend to complete a real OAuth
  round trip against Google. Nothing else in this repo needs one — see "Driving the whole path"
  below.

## Backend

```
docker compose up -d          # from the repo root — starts Postgres on localhost:5433
cd backend
# bootRun activates the `dev` profile, which defaults the database to the compose Postgres
# (localhost:5433, postgres/postgres) and the OAuth redirect to localhost:8080.
export LR_TOKEN_KEY=$(python3 -c "import secrets,base64;print(base64.b64encode(secrets.token_bytes(32)).decode())")
export GOOGLE_CLIENT_ID=...        # only needed for a real OAuth round trip
export GOOGLE_CLIENT_SECRET=...    # only needed for a real OAuth round trip
./gradlew bootRun
```

On a fresh database Flyway applies every migration in
`backend/src/main/resources/db/migration` at boot: V1 through V29 today (`V1__init` through
`V29__agent_actions`).

Run the test suite (backend, from `backend/`):

```
./gradlew test jacocoTestCoverageVerification
```

All passing (current count in `docs/STATUS.md` §0), with line coverage enforced at 80%
minimum by `jacocoTestCoverageVerification` (wired into `./gradlew check`). Needs Docker — `PostgresTestBase`
starts a `postgres:16-alpine` Testcontainer per JVM run, independent of the `docker-compose.yml`
instance used for `bootRun` above; both can run at once since Testcontainers picks its own port.

### Scheduled work

Five schedulers run inside the app on a fixed delay; none needs configuring for local use:

| Sweep | Interval | What it does |
|---|---|---|
| `StaleJobReaper` | 5 min | Marks scans stuck in flight for 30 min as `FAILED` (`SCAN_ABANDONED`) |
| `RetentionScheduler` | daily | Deletes `scan_evidence` older than 30 days. Deletes scans older than 12 months, except each tenant's two latest COMPLETE scans, its newest scan and any in flight. Deletes `seat` rows no kept scan refers to and not seen for 12 months. Disconnects (revoke, then delete) any tenant no admin has opened for 12 months. Deletes AI brief attempts older than 2 days. The agent's records: blanks the body of an `agent_message` after 30 days and deletes the row after 365; deletes findings resolved, and proposals decided, more than 365 days ago. The first sweep runs 15 min after start. See `docs/decisions/2026-09-27-scan-history-retention.md` |
| `MonitoringScheduler` | hourly (`monitoring.sweep-interval-ms`) | Rescans each connected tenant whose last scan is older than `monitoring.interval` (default `P7D`), unless they switched it off, a scan is in flight, or no admin has opened the app for `monitoring.idle-pause` (default `P90D`; `GET /api/v1/session` records each visit). It uses the stored refresh token, so it calls Google without anyone clicking. |
| `AgentMessageSender` | 5 min | Sends the agent's queued emails through SES (at least once, up to 8 attempts with back-off, given up after 7 days; a routine switched off or unsubscribed since is not sent). Does nothing unless `AGENT_ENABLED=true`. |
| `RoutineScheduler` | 15 min (`agent.sweep-interval-ms`) | Queues each due routine email: the weekly briefing (Monday 07:00 in the tenant's zone), the monthly statement and the renewal countdown. `CHANGES` and the sample briefing are queued after a scan instead (`AgentScanHook`). Does nothing unless `AGENT_ENABLED=true`. |

Scans run on a pool of 4 threads (`AsyncConfig`); scheduled rescans have their own single thread.
On shutdown, scans still running after `scan.shutdown-grace` (default `PT60S`) are marked
`FAILED` with `SCAN_ABANDONED`, so the admin's next visit starts a fresh one
(`ScanOrchestrator.failUnfinishedScansOnShutdown`).

### Backend environment variables

Since the 2026-09-27 audit (B17), `application.yml` gives the database and the OAuth redirect
**no defaults**: a deployed jar missing one of them fails at startup. The defaults below apply
only under the `dev` profile (`application-dev.yml`), which `./gradlew bootRun` activates unless
`SPRING_PROFILES_ACTIVE` is already set.

| Variable | Default (dev profile only) | What happens if unset |
|---|---|---|
| `DB_URL` | `jdbc:postgresql://localhost:5433/licencereclaim` | Outside `dev`: **the app fails to start.** Under `dev`, it points at the compose Postgres, which binds **5433** so it never collides with an unrelated local Postgres. |
| `DB_USER` | `postgres` | Outside `dev`: fails to start. |
| `DB_PASSWORD` | `postgres` | Outside `dev`: fails to start. |
| `LR_TOKEN_KEY` | *(empty)* | **The app fails to start.** `SecurityConfig.tokenCipher` constructs `TokenCipher` eagerly at context refresh; an empty key throws `IllegalArgumentException: Empty key` out of `SecretKeySpec`, which Spring reports as a `BeanCreationException` and the process exits non-zero. Observed directly: running `bootRun` with this unset produces exactly that stack trace, not a degraded or silent mode. Must be a base64-encoded 32-byte AES key. |
| `GOOGLE_CLIENT_ID` | *(empty)* | The app **boots fine** — nothing validates this at startup. `GET /oauth2/authorize` still 302s, but the `Location` header carries `client_id=` (empty), which Google's real consent screen would reject. Only matters once you actually try a live OAuth round trip. |
| `GOOGLE_CLIENT_SECRET` | *(empty)* | Same: boots fine, only matters at real token exchange (`/oauth2/callback`), which would fail against Google with an empty secret. |
| `GOOGLE_REDIRECT_URI` | `http://localhost:8080/oauth2/callback` | Outside `dev`: fails to start. Must match whatever is registered in the Google Cloud OAuth client for a real round trip. |
| `LR_TOKEN_KEY_ID` | `1` | The id stored beside each encrypted refresh token (audit B16). Change it together with `LR_TOKEN_KEY` when rotating. |
| `LR_RETIRED_TOKEN_KEYS` | *(empty)* | Keys that tokens may still be encrypted under after a rotation, as `id:base64`, comma-separated. A token under a key listed nowhere cannot be read, and that tenant must reconnect. |
| `AI_ENABLED` | `false` | With AI on, `AWS_REGION` must be `eu-west-1` — the app refuses to start otherwise. Credentials come from the standard AWS chain: an access key in `.env` on Lightsail, the task role on ECS. |
| `AI_MODEL` | `anthropic.claude-opus-5` | The Bedrock model id used for the AI-written brief. |
| `AGENT_ENABLED` | `false` | The agent ([spec](docs/superpowers/specs/2026-10-28-workspace-agent-design.md) §9). Off: no finding is produced, nothing is scheduled, queued or sent, no SES client exists for it, and the agent's API answers 404 and its screens are hidden. On: `AWS_REGION` must be `eu-west-1`, and `AGENT_FROM`, an `https` `APP_BASE_URL`, `AGENT_LINK_KEY` and `AGENT_NAME` must be set, or the app refuses to start (`AgentProperties`). |
| `AGENT_ACTIONS_ENABLED` | `false` | Step 2: approved actions (release a licence, suspend a user, and their undo). Requires `AGENT_ENABLED=true`. Off: Approve is refused (`ACTIONS_UNAVAILABLE`), no runner sweeps, the `/actions` endpoints answer 404 and no Google write is made. On: see "Deploying the agent", step 9 first. |
| `AGENT_SUSPENSIONS_ENABLED` | `false` | Suspending and unsuspending users, the only use of `admin.directory.user`. Off: nothing proposes, approves or runs a suspension, and `/oauth2/grant` is 404. Stays off until Google has verified that scope (`docs/OAUTH-VERIFICATION.md`). |
| `AGENT_FROM` | *(empty)* | The sender, e.g. `radar@<product domain>`. Must be a verified SES identity in `eu-west-1`. |
| `AGENT_NAME` | *(empty)* | The agent's name: the sender's display name and the signature on every email and in the app. The owner chooses it. |
| `AGENT_LINK_KEY` | *(empty)* | Base64 HMAC key, at least 32 bytes, that signs unsubscribe links (and, from step 3, approval links). Rotating it breaks the links in emails already sent. A secret: put it in Secrets Manager with `put-secret.sh`. |
| `AGENT_SWEEP_INTERVAL_MS` | `900000` | How often `RoutineScheduler` looks for due routines. |
| `AGENT_ACTION_SWEEP_INTERVAL_MS` | `60000` | How often `ActionRunner` looks for approvals that have not run (recovery after a restart, holds that may have cleared) and reaps a claim left running for over 10 minutes as `UNKNOWN_OUTCOME`. The compose file does not pass it through; add it there to change it. Only runs when `AGENT_ACTIONS_ENABLED=true`. |
| `APP_BASE_URL` | *(empty)* | Where the app is served (`https://…`), for the links in the agent's emails, and where Stripe sends the payer back (Checkout success and cancel, and the billing portal return). |
| `CONTACT_ENABLED` | `false` | The contact form at `/contact`. Off: the page renders, but a message is refused as unavailable. On: `AWS_REGION` must be `eu-west-1` and the two below must be set, or the app refuses to start. Not switched on live yet; SES is ready since 2026-10-31 (domain verified, out of the sandbox). |
| `CONTACT_FROM` | *(empty)* | The sender. Must be a verified SES identity in `eu-west-1`. |
| `CONTACT_FORWARD_TO` | *(empty)* | The operator's mailbox the messages are forwarded to. Never stored, never committed. |
| `GA4_MEASUREMENT_ID` | *(empty)* | Server-side funnel events to Google Analytics 4 (Measurement Protocol, `analytics/`): anonymous, no script, no cookie. Off unless both this and `GA4_API_SECRET` are set. |
| `GA4_API_SECRET` | *(empty)* | See `GA4_MEASUREMENT_ID`. |
| `BILLING_ENABLED` | `false` | Billing (`billing/`, [spec](docs/superpowers/specs/2026-10-10-billing-design.md)). Off: everyone is paid and nothing reaches Stripe. On: applies only from `BILLING_CHARGES_FROM`; startup fails unless the Stripe key, the webhook secret, `APP_BASE_URL` and the charges date are set and the four price lookup keys resolve. |
| `BILLING_CHARGES_FROM` | *(empty)* | `YYYY-MM-DD`, the day charges may start, at least 30 days after the new terms were published. Until then the dashboard shows the notice banner. |
| `STRIPE_SECRET_KEY` | *(empty)* | A Stripe secret or restricted key (`sk_…`/`rk_…`). Test-mode keys locally, live keys only on the server. Never committed. |
| `STRIPE_WEBHOOK_SECRET` | *(empty)* | The `whsec_…` of the `/stripe/webhook` endpoint. Without it (and the key) the webhook answers 404. |
| `BILLING_COMP_CUSTOMER_IDS` | *(empty)* | Google customer ids that are always paid, comma-separated: the owner's domain, the Google reviewer's demo. |
| `BILLING_PREVIEW_CUSTOMER_IDS` | *(empty)* | Google customer ids that see billing as on while it is dark, for a real test-mode checkout on the live site. |

Tuning properties, all with working defaults in code (none is in `application.yml`). Set one as
an environment variable in Spring's relaxed form, dots to underscores and dashes dropped, e.g.
`SCAN_FORCECOOLDOWN=PT5M`:

| Property | Default | What it does |
|---|---|---|
| `scan.reuse-window` | `PT30M` | A scan request with the same threshold reuses a job this recent (known gap 4). |
| `scan.force-cooldown` | `PT10M` | Minimum gap between forced (`force: true`) scans per tenant; sooner answers 429 with `Retry-After`. |
| `scan.daily-manual-scans` | `50` | Manual scans per tenant per day before 429. Scheduled rescans are not counted. |
| `scan.shutdown-grace` | `PT60S` | How long running scans may finish on shutdown before they are marked abandoned. |
| `monitoring.interval` / `monitoring.idle-pause` / `monitoring.sweep-interval-ms` | `P7D` / `P90D` / `3600000` | See `MonitoringScheduler` above. |
| `monitoring.transient-retry` / `monitoring.max-per-sweep` | `PT6H` / `10` | How soon a scheduled scan that failed for a reason other than the grant is retried; how many scans one sweep may start. |
| `contact.per-address-per-hour` / `contact.per-day` | `5` / `50` | Contact form messages accepted per client address per hour, and in total per day. |
| `licencereclaim.list-prices.seed-on-startup` | `true` | See known gap 1. |
| `licencereclaim.business-zone` | `Europe/Berlin` | The time zone that dates a business day. |

### Sessions and security

- The session cookie is `__Host-SESSION` (Secure, HttpOnly, `SameSite=Lax`, no Domain
  attribute), which assumes HTTPS in front of the app.
- A session is created only by a successful OAuth callback; `/api` requests never create one.
  It expires 12 hours after sign-in regardless of activity (`MAX_SESSION_AGE` in
  `api/SessionSupport.kt`). Sessions live in Postgres (Spring Session JDBC, `V26__spring_session.sql`),
  so a deploy or restart signs nobody out; Spring Session deletes expired rows itself.
- The OAuth flow uses PKCE (S256). A failed callback redirects to `/?connect_error=<code>`,
  which the Connect screen explains. A grant we refuse, and a grant replaced by another admin of
  the same domain, is revoked at Google.
- `SameOriginWriteFilter` refuses cross-origin POST/PUT/DELETE. `SecurityHeadersFilter` sets
  the security headers and the CSP, and every `/api` response carries `Cache-Control: no-store`.
- The signed-out start page is the only document whose CSP allows Google Analytics' hosts; it
  loads gtag.js only after the visitor accepts the consent banner. Because `/` gets a different
  policy signed in and signed out, it is served with `Cache-Control: no-cache` and `Vary: Cookie`.

### Deploying

`Dockerfile` (repo root) builds the whole product as one image.

**Live since 2026-10-05: one Amazon Lightsail instance in `eu-west-1`** (`infra/lightsail/`, about
€15 a month with the domains). Docker Compose runs the image with Postgres 16 and Caddy (HTTPS from
Let's Encrypt). Release by pushing a `v*` tag or running the Deploy workflow on `master` (either
deploys over SSH), or by hand:
- Deploy with `LIGHTSAIL_HOST=… ./infra/lightsail/deploy.sh`. It ships the image over SSH.
- Runbook, costs, safeguards and the move back:
  [`infra/lightsail/README.md`](infra/lightsail/README.md).

`infra/aws/` (ECS Fargate + RDS + load balancer, via CloudFormation) was deployed and deleted the
same day for cost. It's kept for moving back once paid usage needs a managed database
([`infra/aws/README.md`](infra/aws/README.md)). `infra/aws/tests/hosting_parity_test.py` keeps the
two setups giving the app the same settings.

`deploy.sh` checks `/actuator/health/liveness` after a deploy. Health (with its liveness and
readiness probes) is the only actuator endpoint exposed, with no detail shown. The server shuts
down gracefully and trusts `X-Forwarded-*` from the proxy in front of it, Caddy or a load balancer
(`forward-headers-strategy: native`).

### Database migrations and rolling deploys

On ECS, a deploy replaces the running task with a new one, and for a minute or two both run.
Flyway migrates when the new one starts, so **the old release runs against the new schema**. On
Lightsail the old container stops first, but a rollback still runs an older release against the
newer schema, so the rule holds on both:

1. **Expand**: add, never remove. A new column is nullable or has a default; a rename is a new
   column, written by both paths, backfilled.
2. Ship, and wait until no running release reads the old thing.
3. **Contract** in a later migration, which starts with `-- contract-migration: <why it is safe now>`.

`MigrationSafetyTest` fails the build on a drop, rename, type change or `set not null` in any
migration after V13 that is not marked this way. Never edit a migration that has shipped: Flyway
refuses to start on a changed checksum.

### Deploying AI insights

1. Give the app AWS credentials allowed `bedrock-mantle:CreateInference` on
   `anthropic.claude-opus-5` in `eu-west-1`. On Lightsail (no instance role): an IAM user limited
   to that, with its keys in the instance's `.env` as `AWS_ACCESS_KEY_ID` /
   `AWS_SECRET_ACCESS_KEY`, plus the same names in the compose file. On ECS: the task role.
2. Set zero data retention for the region once:
   `curl -X PUT https://bedrock-mantle.eu-west-1.api.aws/v1/data_retention -H "x-api-key: $BEDROCK_API_KEY" -H "Content-Type: application/json" -d '{"mode":"none"}'`.
3. Set `AI_ENABLED=true`.

### Deploying the agent

Agent step 1 ([spec](docs/superpowers/specs/2026-10-28-workspace-agent-design.md) §11) ships dark.
Off, no agent feature runs; the navigation is renamed (Home, People, Activity) and the change-digest
email no longer exists. **Live state:** steps 1–8 below were done on 2026-10-31 (the owner ran
`infra/lightsail/turn-on-agent.sh`, which does step 3's keys and steps 4, 5 and 7 in one run, for
the IAM user `workspaceradar-agent` made beforehand; name Radar, sender
`radar@workspaceradar.com`; the sample briefing arrived), and step 9's flag the same evening
(`turn-on-agent.sh --actions`); see step 9 for what is still open. To switch it on (*owner* steps
are never done by Claude):

1. *Owner:* choose the agent's name.
2. *Owner:* SES in `eu-west-1`: verify the domain (Easy DKIM; `infra/aws/README.md`, "Contact
   form", step 1) and the sender address, and request **production access**. In the sandbox SES
   sends only to verified addresses, so a customer's admin would never receive a briefing.
3. *Owner:* an IAM user limited to `ses:SendEmail` on that identity, plus
   `bedrock-mantle:CreateInference` on `anthropic.claude-opus-5` if the briefing's wording should
   come from Bedrock. On Lightsail its keys go in `.env` as `AWS_ACCESS_KEY_ID` /
   `AWS_SECRET_ACCESS_KEY` (the compose file passes them through); on ECS, the task role.
4. The link key, into Secrets Manager first and never printed:
   `head -c 32 /dev/urandom | base64 | ./infra/lightsail/put-secret.sh AGENT_LINK_KEY`, then into
   the instance's `.env` with `LIGHTSAIL_HOST=… ./infra/lightsail/sync-agent-key.sh`, then
   `./infra/lightsail/check-secret-sync.sh` (it compares this key too).
5. In the instance's `.env`: `AGENT_FROM=` the verified sender (e.g. `radar@workspaceradar.com`)
   and `AGENT_NAME=` the chosen name. The compose file (`infra/lightsail/docker-compose.yml`)
   passes `AGENT_ENABLED`, `AGENT_ACTIONS_ENABLED`, `AGENT_FROM`, `AGENT_NAME`, `AGENT_LINK_KEY`,
   `AI_ENABLED`, `AI_MODEL`, `AWS_REGION` and the AWS keys through from `.env`, each defaulting
   off or empty; `APP_BASE_URL` is already set there. On ECS, the same names are in
   `template.yaml` (`infra/aws/README.md`, "Turning on AI insights or the agent later"); the
   hosting parity test keeps the two in step.
6. Optional: `AI_ENABLED=true` after "Deploying AI insights" (zero data retention first). Without
   it the briefing is the template, which is complete on its own; the model never receives a
   name or an email address (`BriefingPrivacyTest`).
7. Set `AGENT_ENABLED=true` and restart the app. Startup refuses an incomplete set.
8. Check on the owner's domain: run a scan, confirm the sample briefing arrives at the connecting
   admin's address with a working unsubscribe link, then switch the weekly briefing on in
   Settings and confirm Home shows the same figure as the email.

9. **Approved actions (step 2), after the agent is on and working.** `AGENT_ACTIONS_ENABLED` stays
   `false` until all of this is done:
   1. *Owner:* `https://www.googleapis.com/auth/admin.directory.user` is on the GCP consent screen
      (`docs/GOOGLE-SETUP.md`) and in the verification submission (`docs/OAUTH-VERIFICATION.md`),
      and the demo video shows the incremental consent step. Suspending a user needs it;
      releasing a licence does not (`apps.licensing`, held since connect). Connect asks for the
      same seven scopes as before; the eighth is requested only when an admin first approves a
      suspension.
   2. Deploy the release that contains V28 and V29 (expand-only apart from V28's unique index,
      which is contract-marked).
   3. Set `AGENT_ACTIONS_ENABLED=true` in the instance's `.env` and restart. Startup refuses it
      without `AGENT_ENABLED=true`. `AGENT_ACTION_SWEEP_INTERVAL_MS` (default 60 s) is the runner's
      sweep.
   4. *First live action, on the owner's own domain, against a test user:* approve a release;
      check the Activity screen's **Actions** tab shows it with both Google calls, and read the
      row: `select outcome, precheck_status, write_status, write_endpoint, approved_by from
      action_evidence order by started_at desc limit 1;` (expect `DONE`, a 200 read, a 200 or 204
      write). Check the licence is gone in the Admin console, then **Undo** it and check the
      second row (`REASSIGN_LICENCE`, `undo_of_action_id` set). For a suspension, approve it, take
      the consent round trip, and check `oauth_credential` now lists the new scope.
   5. Rollback is the flag: set it back to `false` and restart. Approvals that have not
      run are not executed while it is off, and nothing is written.

   **Live state, 2026-10-31:** 9.2 and 9.3 are done (V28 and V29 deployed with 84986d6;
   `AGENT_ACTIONS_ENABLED=true`). Of 9.1, the scope is on the consent screen (filed sensitive) and
   in the verification submission; the flag went on before the demo video. The incremental grant
   ran live on the owner's tenant and is stored. 9.4 is not done: the domain has no test user, so
   no Google write has run live.

   **Update, 2026-11-02:** the video is recorded and the verification submitted, under review
   (`docs/OAUTH-VERIFICATION.md`). It shows the incremental consent from Settings, not from an
   approved suspension, since nothing on the domain can be proposed yet.

### Deploying billing

Billing ([spec](docs/superpowers/specs/2026-10-10-billing-design.md)) ships dark. It is switched on
in this order; *owner* steps are never done by Claude:

1. *Owner:* the WorkspaceRadar Stripe account, Managed Payments on and its terms accepted, the CLI
   logged in as `--project-name workspaceradar`. Test-mode products, the four prices and the portal
   configuration exist (spec §10).
2. Deploy with billing dark. The deploy publishes the new terms.
3. *Owner:* a restricted test-mode key (permissions: Customers write, Checkout Sessions write,
   Subscriptions write, Prices read, Customer portal write) into Secrets Manager:
   `read -rs V && printf '%s' "$V" | ./infra/lightsail/put-secret.sh STRIPE_SECRET_KEY; unset V`.
4. The webhook endpoint and its secret (Task 14 of the billing plan has the exact commands), then
   `BILLING_CHARGES_FROM=<publication date + at least 30 days> LIGHTSAIL_HOST=203.0.113.10 ./infra/lightsail/sync-billing.sh`.
   The notice banner runs from now until that day.
5. One real test-mode checkout in the browser, with the owner's domain in
   `BILLING_PREVIEW_CUSTOMER_IDS`.
6. *Owner:* live mode: the same products, prices (same lookup keys) and portal configuration, a live
   webhook endpoint and a live restricted key, each into Secrets Manager, then `sync-billing.sh`.
   Before that, the test-mode rows go: `truncate billing_account, stripe_event` once, with the
   owner's approval, and the preview list is emptied.
7. On or after the charges date: `BILLING_ENABLED=true LIGHTSAIL_HOST=203.0.113.10 ./infra/lightsail/sync-billing.sh`.
   Setting it earlier changes nothing until `BILLING_CHARGES_FROM`.

**Live state, 2026-11-02:** steps 1, 2 and 6 are done, and 3–5 were replaced by one real EUR 5
checkout on the owner's domain (the owner skipped test mode). The live objects were created in the
Dashboard: Stripe's Shell is read-only in live mode and the CLI's live key can only read.
`infra/lightsail/set-stripe-live.sh` does the secret part of step 6 with hidden prompts, and checks the
key against the live prices before storing anything: wrong prices stop the app starting, and a key
Stripe refuses leaves it running with an ERROR in the log and nobody able to check out. Step 7 is due
on or after 2026-11-15.

## Frontend

```
cd frontend
npm install    # if node_modules isn't already present
npm run dev    # dev server on :5173
```

`vite.config.ts` proxies `/api`, `/oauth2`, `/agent` (the email unsubscribe pages), the legal pages (`/privacy`, `/terms`,
`/support`, `/dpa`, `/impressum`) and `/contact` to `http://localhost:8080` in dev — that's what
lets the dev server talk to a locally running backend without a CORS story; it has no effect on
a production build.

Production build:

```
npm run build   # tsc -b && vite build -> frontend/dist/
```

`dist/index.html` carries the crawlable static landing page. Each signed-in screen — Dashboard,
Seats, AI seats, History, Security and Settings — is its own lazily loaded chunk, so a visitor
who never signs in downloads none of them. `npx vite preview` serves the build.

`bootJar` copies the bundle into the jar's `static/` (known gap 3), and the jar serves UI, API
and OAuth callback on one origin. The dev proxy is dev-only.

Frontend test suite:

```
npx vitest run --coverage
```

All passing (current count in `docs/STATUS.md` §0), with lines, statements, branches and
functions each enforced at 80% minimum by the `thresholds` block in `vite.config.ts`.

## Driving the whole path

The app has no built-in "fixture mode" you can flip on for a live `bootRun` instance — the
production `GoogleWorkspaceClient` bean is always `HttpGoogleWorkspaceClient`, which calls real
Google APIs, and a real session is only ever created by a real OAuth callback
(`OAuthController.callback`, which needs a real Google `code`). Both are gated on real Google
OAuth credentials and a real (or Workspace-trial) admin consenting.

For a live instance a person or a browser can use, there is `scripts/e2e-server.sh`: the real app and the real
frontend bundle on localhost with only Google stubbed, from test-only sources that no jar contains. See [docs/E2E.md](docs/E2E.md).

What **was** driven and observed, end to end, against `FixtureDomain` (the same fixture domain
Batch 2 built expected-savings-to-the-cent assertions against), using real `MockMvc` HTTP
requests against a real Postgres (via `PostgresTestBase`'s Testcontainers instance) — session
seeded directly into the test's `HttpSession`, exactly the way `ApiTest` already does, in place of
a real OAuth round trip:

1. **Session** — `GET /api/v1/session` → `200`, tenant/admin/domain/currency/plan.
2. **Scan, polled live** — `ScanOrchestrator.start(...)` fired async (the same call path
   `ScanController.createScan` uses), then `GET /api/v1/scans/{id}` polled in a loop against the
   real background executor. Observed statuses in order: `QUEUED` → `ROSTER_READY` (seat count
   316, committed monthly 5,334.20 EUR, before dormancy has run) → `COMPLETE` (snapshot date
   populated) — the two-stage paint, watched actually happen, not asserted after the fact.
3. **Savings** — `GET /api/v1/scans/{id}/savings` → `200`, `realisableNow` = 91,690 minor units
   (916.90 EUR), matching the fixture's known expected figure.
4. **Seats** — `GET /api/v1/scans/{id}/seats?size=5` → `200`, paginated seat rows with state/
   confidence/cost.
5. **Evidence drawer** — `GET /api/v1/seats/{id}/evidence` → `200`, real recorded Directory/
   Licensing/Reports response bodies (via `RecordingGoogleWorkspaceClient`) behind the seat's
   verdict; `GET /api/v1/seats/{id}/signals` → `200`, the per-date sampled/fetched/signal
   breakdown.
6. **CSV export** — `GET /api/v1/scans/{id}/seats.csv` → `200`,
   `Content-Type: text/csv; charset=UTF-8`, `Content-Disposition: attachment; filename="scan-...-seats.csv"`,
   leading `# status=... snapshot_date=... plan=...` comment line present.

Endpoints added since that 2026-09-23 run — AI seats, history and monitoring, the renewal plan,
hygiene (which also carries mail forwarded outside the domain), the AI brief, the PDF report,
shared mailboxes, edition fit, and the Settings endpoints for prices, unassigned seats and
commitments — were not part of it. They are
exercised the same way, through real `MockMvc` requests against real Postgres and a real scan of
the fixture domain, in the `*ApiTest` classes under `backend/src/test/.../api/` (`AiSeatsApiTest`,
`HistoryApiTest`, `RenewalPlanApiTest`, `HygieneApiTest`, `ForwardingApiTest`,
`SharedMailboxApiTest`, `EditionFitApiTest` and others) and `SettingsTest`. The frontend screens for the same path (Connect → Dashboard → Seats → EvidenceDrawer
→ Settings/CSV) are exercised in the frontend's own test suite (`Dashboard.test.tsx`,
`Seats.test.tsx`, `EvidenceDrawer.test.tsx`, `SeatTable.test.tsx`) against a mocked `fetch`, not
against a live backend in this pass — no manual browser click-through was performed.

**The first live Google OAuth round trip ran on 2026-10-05**, on the owner's own Workspace
domain: connect, Directory, Licensing and Reports were all reached. The scan then stopped
correctly on "no usage data", since the domain was one day old. **A live scan has since finished**
(seen 2026-11-02: the scan of 2 November, partial, one active seat).

## The OAuth entry point (verified on the wire)

```
curl -i --max-redirs 0 http://localhost:8080/oauth2/authorize
```

Observed response (2026-09-26, locally, with a test client id):

```
HTTP/1.1 302
Location: https://accounts.google.com/o/oauth2/v2/auth?client_id=test-client-id.apps.googleusercontent.com&redirect_uri=http://localhost:8080/oauth2/callback&response_type=code&scope=https://www.googleapis.com/auth/admin.directory.user.readonly%20https://www.googleapis.com/auth/admin.reports.usage.readonly%20https://www.googleapis.com/auth/admin.reports.audit.readonly%20https://www.googleapis.com/auth/apps.licensing%20openid%20email%20profile&access_type=offline&prompt=consent&state=...
```

Seven scopes, zero restricted content scopes:

1. `https://www.googleapis.com/auth/admin.directory.user.readonly`
2. `https://www.googleapis.com/auth/admin.reports.usage.readonly`
3. `https://www.googleapis.com/auth/admin.reports.audit.readonly` — for the Gemini activity log
   behind the AI seats view, and the login log's out-of-domain forwarding events. Optional
   (`OAuthScopes.OPTIONAL`): an admin who refuses it still connects. The Google Cloud console
   lists it as sensitive, not restricted (checked 2026-10-05).
4. `https://www.googleapis.com/auth/apps.licensing`
5. `openid`
6. `email`
7. `profile`

The URL now also carries `code_challenge=...&code_challenge_method=S256` (PKCE,
`GoogleOAuthService`), added after the capture above.

**Off since 2026-11-03:** with `AGENT_SUSPENSIONS_ENABLED` at its default `false`, `/oauth2/grant` answers 404 and the app never asks for the scope below (`docs/OAUTH-VERIFICATION.md`, "Second submission").

An eighth scope, `https://www.googleapis.com/auth/admin.directory.user` (agent step 2,
`OAuthScopes.DIRECTORY_WRITE`), is never in this URL: it is asked incrementally through
`/oauth2/grant` the first time an admin approves a suspension. It is on the consent screen since
2026-10-31, and the console files it as sensitive, not restricted.

Plus `access_type=offline` and `prompt=consent`, both present. No Gmail/Drive/Calendar *content*
scope anywhere in the URL — this is what keeps the product out of Google's annual CASA
assessment tier ($500–$4,500/yr; CLAUDE.md §3). Do not add one without an explicit budget
decision.

## Known gaps

This is a release note, not a marketing page — these are the things that are genuinely not done.
Items marked closed are kept for the decisions they record, and so their numbers stay stable.

1. **`sku_price` now ships a seeded list-price table — but only for three SKUs, in one
   currency.** This gap is *narrowed*, not closed, and the remaining shape of it
   matters more than the part that is done.

   **What now works.** `ListPriceSeeder` loads
   `backend/src/main/resources/pricing/google-workspace-list-prices.csv` into `sku_price` at
   startup, idempotently. Google's published **standard, annual-commitment, EUR** rates for
   Business Starter, Business Standard and Business Plus are in that file, first captured on
   2026-09-23 and confirmed as the annual-commitment column on 2026-10-02 from
   `workspace.google.com/intl/en_ie/pricing.html` (earlier docs wrongly called them
   flexible-plan rates; migration V14 relabels any row seeded under that label). Since
   2026-10-10 the file also holds Google's **Flexible** EUR rates, read off the same page by a
   person with the Annual toggle off, and `sku_price.plan` (migration V20) says which plan each
   row is for. A `FLEXIBLE` tenant is priced at the Flexible rows; `ANNUAL_COMMITMENT` and
   `UNKNOWN` tenants at the annual rows, the lower figure. Every row carries its page, plan and
   capture date in its `source` column, so any figure on screen can be walked back to a
   published number (Rule 9). Disable with `licencereclaim.list-prices.seed-on-startup=false`.

   **What is still missing, and none of it is a coding task:**
   - **Enterprise and Frontline SKUs have no published per-seat price at all** — Google says
     "contact sales". Seats on them stay `UNPRICED`, which the product counts and displays as
     its own category. That is deliberate: a guess here would produce a number that *looks*
     real, which Rule 3 exists to prevent.
   - **EUR only.** Google's pricing page is geo-localised; a figure seen from one region does
     not hold in another. A second currency must come from that region's own published page.
     *Note 2026-09-30:* an admin can now declare their invoice currency on Settings
     (`PUT /api/v1/tenant/currency`), which reprices every kept figure. With no list price in
     that currency, seats show as unpriced until the admin enters rates, and committed spend
     is shown as absent (null), not zero, when nothing could be priced (`RosterStage`).
   - **A tenant that has not declared its plan is priced at the annual rate.** If it is on
     Flexible, that understates its cost and saving — the safe direction — and the dashboard,
     the PDF report and the weekly briefing say so (`SavingsLabels.listPriceNote` / `listPriceNote` in
     `lib/copy.ts`). A Flexible tenant on a SKU with no Flexible row is unpriced, never shown
     the annual figure as its own. The admin's per-SKU override (Settings → `ADMIN_DECLARED`)
     takes precedence over either plan's rate.
   - **Every Flexible row needs an annual twin.** A release from before V20 reads every row
     whatever its plan and takes the latest `effective_from`, then the greatest `source`. So each
     Flexible row needs an annual row with the same SKU, currency and date whose `source` sorts
     after it, or that release would price annual tenants at the Flexible rate during a deploy
     or after a rollback. `ListPriceSeeder` refuses to start otherwise; the CSV header explains.
   - **Google reprices.** Re-capture and add a row with a later `effective_from` rather than
     editing one in place, so a historical scan still explains the figure it showed.

   **Before launch, someone with commercial knowledge should check these six numbers against
   a real Google invoice.** They were researched, not invented — but a published list price and
   what a given customer actually pays are different things, and only the second one makes the
   savings figure true for that customer.

   **The admin override works end to end.** An admin can declare a real rate per SKU on the
   Settings screen (`PUT /api/v1/tenant/prices/{skuId}`), which marks that SKU
   `ADMIN_DECLARED` everywhere its cost is shown. That flow told the admin to take "the SKU id
   from your seat list" while the seat table rendered no SKU id anywhere — so the only route
   around this gap was itself broken. The seats table now has a SKU id column, and the two
   halves meet.

2. **Closed 2026-09-23: the parked `StaleJobReaper` race.** Both failure paths -- the
   reaper's sweep and `ScanOrchestrator.failJob` -- now go through `scan/ScanFailureWriter.kt`,
   which marks the job `FAILED` *first* and deletes its `scan_evidence`/result rows only once
   the guarded `UPDATE` has actually claimed the row, both inside one `@Transactional` unit.
   The invariant the old ordering protected still holds: if the delete throws, the mark rolls
   back with it and the job is left in flight for the next sweep, so neither half is ever
   observable alone.

   Worth naming plainly, because it changed a documented guarantee: three existing tests
   asserted that a *failing delete* still left the job `FAILED`. That is precisely the
   `FAILED`-with-orphaned-results state the ordering exists to prevent, so the guarantee they
   encoded was self-contradictory rather than merely different. They now assert the rollback,
   and the reason they existed -- one job's failure must not abort the sweep for every job
   after it -- is kept as a test of its own. `ScanFailureWriterTest` pins the outcome of the
   interleave directly: an already-terminal job keeps every one of its evidence rows.

3. **Closed 2026-09-23: the frontend bundle is served by the backend.**
   `backend/build.gradle.kts` now builds `frontend/dist` and copies it
   into the jar's `static/` directory, which Spring Boot serves at `/` with no controller and
   no new dependency. There is now a single runnable artifact.

   Attached to `bootJar`/`bootRun` **only**, never to `processResources` or `check`: wiring it
   into the resource step would make `./gradlew test` -- and therefore CI, and every
   backend-only edit -- depend on Node being installed and a full npm build running first. The
   release artifact needs the UI; the test run does not. `-PskipFrontend` produces a
   backend-only jar.

   Verified by running it, not by trusting the build: `java -jar` on the packaged jar serves
   `GET /` as 200 `text/html` with `<title>` naming the product, its hashed JS and CSS
   assets as 200, `GET /api/v1/session` as 401 and `GET /oauth2/authorize` as 302 -- UI, API
   and OAuth on one origin. (The first attempt at this check produced a 200 from an unrelated
   app already holding port 8080; the title is what caught it. A status code alone would have
   confirmed the wrong thing.)

4. **Closed 2026-09-23: a page load no longer starts a fresh full-domain scan.**
   `POST /api/v1/scans` now reuses the tenant's most recent job for the **same
   `thresholdDays`** when that job is either still in flight, or finished successfully
   (`COMPLETE`/`PARTIAL`) within a 30-minute window -- `scan.reuse-window`, configurable. The
   response carries `reused: true` when it did, so a UI can say "your scan from 16:42" rather
   than implying it just ran.

   The design questions this gap was parked on, answered explicitly rather than by default:
   - *What counts as the same scan?* Same tenant, same threshold. A different threshold is a
     different question and always earns a new scan.
   - *How long does a completed scan stay viewable before a new one is warranted?* 30 minutes,
     matching `StaleJobReaper.STALE_AFTER` so the two windows cannot disagree.
   - *What should a second tab see while the first tab's scan is still running?* The same job
     id, polling the same run -- never a second scan racing the first.
   - **`FAILED` is never reused**, so a retry after a failure actually retries.
   - **`force: true`** opts out entirely: an admin who has just corrected a licence assignment
     in the Admin console wants to see that change, not the answer from six minutes ago.

5. **A live scan has finished only on the owner's one-user domain.** The OAuth round trip ran live
   on 2026-10-05 (connect, token exchange, Directory, Licensing and Reports), but the domain was a
   day old, so that scan stopped by design. By 2026-11-02 a scan had finished, partial, with one
   active seat, so no dormant seat has been measured live. See "Driving the whole path" above for
   what was exercised instead.

6. **Closed 2026-10-05: the Gemini activity scope is classified.** The Google Cloud console
   lists `admin.reports.audit.readonly` as sensitive, not restricted, so Rule 1 doesn't apply.

7. **Weekly rescans run without a click.** They are on by default for every connected tenant,
   use the stored refresh token, and each one adds a full scan's worth of per-user rows. Those
   are kept for 12 months (`RetentionScheduler` above;
   `docs/decisions/2026-09-27-scan-history-retention.md`). The admin can switch rescans off on
   the History screen.
