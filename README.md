# Google Workspace Licence Reclamation

A self-serve Google Workspace Marketplace app that finds genuinely inactive licences and shows
the admin the exact euro savings from removing them. See `CLAUDE.md` for the product contract
and `docs/superpowers/specs/2026-09-21-licence-reclamation-design.md` for the technical design.

This file is release-readiness documentation (Task 27): how to actually run the thing, and what
is honestly not done yet. Every claim below was observed by running the commands, not inferred
from the test suite alone — see `.superpowers/sdd/2026-09-22-batch3-frontend/task-27-report.md`
for the pasted, raw output this file summarises.

## Prerequisites

- JDK 21 (the backend's Gradle toolchain pins this explicitly)
- Docker, for local Postgres (`docker-compose.yml`) **and** for the backend's Testcontainers-based
  test suite — `./gradlew test` will fail without a running Docker daemon
- Node.js + npm, for the frontend (`frontend/package.json` pins Vite 8 / Vitest 5 / TS ~6.0)
- A Google Cloud project with OAuth credentials, **only if** you intend to complete a real OAuth
  round trip against Google. Nothing else in this repo needs one — see "What has and hasn't been
  driven live" below.

## Backend

```
cd backend
docker compose up -d          # from the repo root — starts Postgres on localhost:5433
export DB_URL="jdbc:postgresql://localhost:5433/licencereclaim"
export DB_USER=postgres
export DB_PASSWORD=postgres
export LR_TOKEN_KEY=$(python3 -c "import secrets,base64;print(base64.b64encode(secrets.token_bytes(32)).decode())")
export GOOGLE_CLIENT_ID=...        # only needed for a real OAuth round trip
export GOOGLE_CLIENT_SECRET=...    # only needed for a real OAuth round trip
./gradlew bootRun
```

Observed boot (2026-09-23, against a freshly created database): Flyway applies one migration
(`V1__init.sql`), creating 11 application tables plus its own `flyway_schema_history` — **12
tables total**, confirmed with `\dt` against the running container. Tomcat starts on port 8080
and the app reports:

```
Started LicenceReclaimApplicationKt in 1.591 seconds (process running for 1.742)
```

Run the test suite (backend, from `backend/`):

```
./gradlew test jacocoTestCoverageVerification
```

285 tests, all passing; line coverage 98.81%, enforced at 80% minimum by
`jacocoTestCoverageVerification` (wired into `./gradlew check`). Needs Docker — `PostgresTestBase`
starts a `postgres:16-alpine` Testcontainer per JVM run, independent of the `docker-compose.yml`
instance used for `bootRun` above; both can run at once since Testcontainers picks its own port.

### Backend environment variables

| Variable | Default | What happens if unset |
|---|---|---|
| `DB_URL` | `jdbc:postgresql://localhost:5432/licencereclaim` | Connects to whatever is listening on the default — will fail to boot (connection refused) if nothing is there. The `docker-compose.yml` here binds Postgres to **5433**, not 5432, specifically so it never collides with an unrelated local Postgres; set `DB_URL` to point at 5433 or change the compose file's port mapping. |
| `DB_USER` | `postgres` | Matches the compose file's default; harmless to leave unset for local dev. |
| `DB_PASSWORD` | `postgres` | Same. |
| `LR_TOKEN_KEY` | *(empty)* | **The app fails to start.** `SecurityConfig.tokenCipher` constructs `TokenCipher` eagerly at context refresh; an empty key throws `IllegalArgumentException: Empty key` out of `SecretKeySpec`, which Spring reports as a `BeanCreationException` and the process exits non-zero. Observed directly: running `bootRun` with this unset produces exactly that stack trace, not a degraded or silent mode. Must be a base64-encoded 32-byte AES key. |
| `GOOGLE_CLIENT_ID` | *(empty)* | The app **boots fine** — nothing validates this at startup. `GET /oauth2/authorize` still 302s, but the `Location` header carries `client_id=` (empty), which Google's real consent screen would reject. Only matters once you actually try a live OAuth round trip. |
| `GOOGLE_CLIENT_SECRET` | *(empty)* | Same: boots fine, only matters at real token exchange (`/oauth2/callback`), which would fail against Google with an empty secret. |
| `GOOGLE_REDIRECT_URI` | `http://localhost:8080/oauth2/callback` | Fine for local dev against the backend's own default port; must match whatever is registered in the Google Cloud OAuth client for a real round trip. |

## Frontend

```
cd frontend
npm install    # if node_modules isn't already present
npm run dev    # dev server on :5173
```

`vite.config.ts` proxies `/api` and `/oauth2` to `http://localhost:8080` in dev — that's what
lets the dev server talk to a locally running backend without a CORS story; it has no effect on
a production build. Observed dev-proxy config, verbatim:

```ts
server: {
  proxy: {
    '/api': 'http://localhost:8080',
    '/oauth2': 'http://localhost:8080',
  },
},
```

Production build:

```
npm run build   # tsc -b && vite build -> frontend/dist/
```

Observed output: `dist/index.html` (1.11 kB), `dist/assets/index-*.css` (11.14 kB), and
`dist/assets/index-*.js` (249.73 kB, 76.41 kB gzipped). Confirmed servable with
`npx vite preview` — `GET /` returned `200` with the real built `index.html`.

**Known gap, not one of the two named below but found while verifying this step:** nothing in
`backend/build.gradle.kts` or `backend/src/main/resources` currently copies `frontend/dist` into
a location Spring Boot serves as static content (there is no `src/main/resources/static`
directory). `vite.config.ts` used to assert that same-origin production serving as fact; its
comment now says plainly that the proxy is a dev-only story and points back at this gap — for
now, running the built frontend against the backend means serving `frontend/dist` with a
separate static file server (e.g. `vite preview`, or any static host) and relying on that
server's own means of forwarding `/api` and `/oauth2` to the backend (there is no dev-proxy
equivalent in production).

Frontend test suite:

```
npx vitest run --coverage
```

156 tests, all passing; line coverage 99.45% (statements 96.31%, branches 89.65%, functions
98.97%), enforced at 80% minimum by the `thresholds` block in `vite.config.ts`.

## Driving the whole path

The app has no built-in "fixture mode" you can flip on for a live `bootRun` instance — the
production `GoogleWorkspaceClient` bean is always `HttpGoogleWorkspaceClient`, which calls real
Google APIs, and a real session is only ever created by a real OAuth callback
(`OAuthController.callback`, which needs a real Google `code`). Both are gated on real Google
OAuth credentials and a real (or Workspace-trial) admin consenting, neither of which is available
here.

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

The full raw output of that run (every response body, not paraphrased) is pasted into the Task
27 report. The frontend screens for the same path (Connect → Dashboard → Seats → EvidenceDrawer
→ Settings/CSV) are exercised in the frontend's own test suite (`Dashboard.test.tsx`,
`Seats.test.tsx`, `EvidenceDrawer.test.tsx`, `SeatTable.test.tsx`) against a mocked `fetch`, not
against a live backend in this pass — no manual browser click-through was performed.

**No live Google OAuth round trip has been performed.** `GET /oauth2/authorize` was confirmed on
the wire (see below); the callback leg, token exchange, and a real scan against a real Workspace
domain were not, because that needs a real Google Cloud OAuth client and a consenting admin,
neither available here.

## The OAuth entry point (verified on the wire)

```
curl -i --max-redirs 0 http://localhost:8080/oauth2/authorize
```

Observed response:

```
HTTP/1.1 302
Location: https://accounts.google.com/o/oauth2/v2/auth?client_id=test-client-id.apps.googleusercontent.com&redirect_uri=http://localhost:8080/oauth2/callback&response_type=code&scope=https://www.googleapis.com/auth/admin.directory.user.readonly%20https://www.googleapis.com/auth/admin.reports.usage.readonly%20https://www.googleapis.com/auth/apps.licensing%20openid%20email%20profile&access_type=offline&prompt=consent&state=...
```

Six scopes, all sensitive-tier, zero restricted content scopes:

1. `https://www.googleapis.com/auth/admin.directory.user.readonly`
2. `https://www.googleapis.com/auth/admin.reports.usage.readonly`
3. `https://www.googleapis.com/auth/apps.licensing`
4. `openid`
5. `email`
6. `profile`

Plus `access_type=offline` and `prompt=consent`, both present. No Gmail/Drive/Calendar *content*
scope anywhere in the URL — this is what keeps the product out of Google's annual CASA
assessment tier ($500–$4,500/yr; CLAUDE.md §3). Do not add one without an explicit budget
decision.

## Known gaps

This is a release note, not a marketing page — these are the things that are genuinely not done.

1. **`sku_price` has no seed data.** The migration creates the table; nothing populates it. A
   fresh deploy returns `null` (rendered as an em dash, never a fabricated 0.00) for every
   figure until real list prices exist. This is deliberate, not an oversight: CLAUDE.md Rule 3
   requires every price to be a real, traceable number (`MEASURED` / `LIST_PRICE_ESTIMATE` /
   `ADMIN_DECLARED`), never an assumed flat per-seat rate — inventing plausible-looking prices
   here would be worse than leaving the table empty, because it would produce a number that
   *looks* real. Compiling real Workspace list prices per SKU per currency (including the
   Jan 2025 Gemini bundling, ~+$2/seat) is research, not engineering, and is launch-gating.

   **The documented workaround now works end to end.** An admin can declare a real rate per SKU
   on the Settings screen (`PUT /api/v1/tenant/prices/{skuId}`), which marks that SKU
   `ADMIN_DECLARED` everywhere its cost is shown. That flow told the admin to take "the SKU id
   from your seat list" while the seat table rendered no SKU id anywhere — so the only route
   around this gap was itself broken. The seats table now has a SKU id column, and the two
   halves meet.

2. **The parked `StaleJobReaper` race.** `StaleJobReaper.reapStaleJobs()` (backend, `scan/
   StaleJobReaper.kt`) deletes a job's `scan_evidence`/result rows *before* it marks the job
   `FAILED`, guarded by `ScanJobRepository.markFailed`'s conditional `UPDATE ... where status in
   (QUEUED, ROSTER_READY)`. That guard stops the reaper from ever *flipping* a job that
   genuinely finished in the same window — but it does not stop the delete that already ran a
   moment earlier: a millisecond interleave against a 30-minute-old still-running job could
   strip a `COMPLETE` job's result rows even though the job itself is correctly left `COMPLETE`
   (the status update is correctly rejected; the deletion that preceded it is not undone). This
   is far narrower than the bug the batch-2 fix wave replaced (an unconditional mark), but it is
   real. The fix — mark first, delete only after a successful guarded update — inverts the
   delete-before-mark ordering used everywhere else in this codebase for a different, load-
   bearing reason (never leaving a `FAILED` job with a stray complete-looking result set behind
   it), so it needs a deliberate decision, not a quick patch. Left parked, as recorded in
   `docs/STATUS.md` §5b, going into this batch.

3. **Frontend production bundle is not wired to be served by the backend.** See "Frontend" above
   — nothing in `backend/build.gradle.kts` copies `frontend/dist` into a location Spring Boot
   serves as static content. Found while verifying Task 27, not one of the two gaps named in
   that task's brief, but worth carrying forward.

4. **Every page load starts a fresh full-domain scan.** `App` POSTs `/api/v1/scans` on mount
   and `ScanController.createScan` has no idempotency of any kind, so every reload and every
   new tab kicks off another full scan against Google's Directory, Reports and Licensing APIs
   for the same domain. That is real quota exposure on a large tenant. It is left parked
   deliberately, not overlooked: resuming or de-duplicating a scan needs design decisions this
   codebase has not made — what counts as "the same scan" (same tenant? same threshold? within
   what window?), how long a completed scan stays viewable before a new one is warranted, and
   what a second tab should see while the first tab's scan is still running. That is a feature,
   not a merge-time patch.

5. **No live Google OAuth round trip has been performed against this code.** The redirect leg
   is verified on the wire (above); the callback, token exchange and a real scan against a real
   Workspace domain are not — see "Driving the whole path" above for exactly what was and
   wasn't exercised instead.
