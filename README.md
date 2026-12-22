<p align="center">
  <img src="frontend/public/logo.svg" width="76" height="76" alt="WorkspaceRadar logo">
</p>

<h1 align="center">WorkspaceRadar</h1>

<p align="center">
  <strong>An AI agent that watches your Google Workspace for wasted licences and security gaps.</strong><br>
  It judges idle seats by real activity (not last sign-in), prices every licence in euros,<br>
  and changes nothing without your approval of that specific change.
</p>

<p align="center">
  <a href="https://github.com/openclaw-easy/workspaceradar/actions/workflows/ci.yml"><img src="https://github.com/openclaw-easy/workspaceradar/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue.svg" alt="MIT License"></a>
  <img src="https://img.shields.io/badge/Kotlin-Spring%20Boot%203-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin and Spring Boot">
  <img src="https://img.shields.io/badge/React-TypeScript%20%2B%20MUI-149ECA?logo=react&logoColor=white" alt="React, TypeScript and MUI">
  <img src="https://img.shields.io/badge/PostgreSQL-16-4169E1?logo=postgresql&logoColor=white" alt="PostgreSQL 16">
</p>

<p align="center">
  <a href="#try-it-in-five-minutes-no-google-account-needed">Try it</a> ·
  <a href="#what-it-does">What it does</a> ·
  <a href="#how-it-works">How it works</a> ·
  <a href="#self-hosting">Self-hosting</a> ·
  <a href="docs/OPERATIONS.md">Operations guide</a> ·
  <a href="#project-status">Status</a>
</p>

<p align="center">
  <img src="docs/images/home.webp" alt="Home: the monthly cost of idle seats, Ask Radar's questions, and release proposals waiting for approval" width="900">
</p>

---

Google Workspace bills every licence, used or not. People leave and keep their seat, shared
inboxes sit on paid licences, and the Admin console's "last sign-in" says nothing about whether
anyone still reads that mail or opens that Drive.

WorkspaceRadar connects to a Workspace domain with read-only Google scopes and reads Google's own
**Admin SDK Reports usage data**. That means Gmail, mail apps such as Outlook (IMAP/POP), Drive,
Chat and sign-ins, on four report dates over 90 days. It joins that activity to each seat's
**licence SKU and price**, and turns the result into a number, the evidence behind it, and a
short list of proposals. You approve the ones you want, and the agent makes exactly that change
through Google's API, with Google's request and response kept verbatim.

It ran as a hosted Google Workspace Marketplace app from October to December 2026. **This
repository is its complete source and history, released under the MIT License.**

## Try it in five minutes (no Google account needed)

The repository ships a local harness that runs the **real app**, with the real backend, Postgres
and frontend, against a **stub Google** serving a made-up domain, `e2e.example`. Nothing leaves
your machine.

You need JDK 21, Docker (running) and Node.js. Then:

```bash
git clone https://github.com/openclaw-easy/workspaceradar.git
cd workspaceradar
scripts/e2e-server.sh start        # builds the frontend and backend, then starts both (first run takes a few minutes)
```

Open **http://localhost:8080/__e2e/login?next=/home**. You're signed in as `admin@e2e.example`, and
the first scan runs while the page loads. Then try:

- **Show evidence** on a proposal: the activity signals, report by report, behind the verdict.
- **Approve** a release, then open **Activity → Actions → Details** to see the exact Google calls.
- `curl -X POST localhost:8080/__e2e/routines/run`, then open http://localhost:8080/__e2e/mail
  to read the briefing email the agent would have sent.

`scripts/e2e-server.sh stop` stops it. Ports are 8080 and 8089; set `E2E_PORT` and `E2E_STUB_PORT`
if those are taken. [docs/E2E.md](docs/E2E.md) lists everything else the harness can do: scenarios,
moving the clock, and the log of every request the stub Google received.

## What it does

### Finds the licences you pay for and nobody uses

| Finding | How it's decided |
|---|---|
| **Idle seats** | No Gmail, IMAP/POP, Drive, Chat or sign-in activity in Google's usage reports for the threshold (default 90 days), suspended accounts included |
| **Licences never used** | Assigned to someone who has never used them |
| **Seats going quiet** | Still active, but last activity more than a month old: shown before the renewal |
| **Paid but unassigned** | Seats on the invoice that sit on no one (the admin enters how many they pay for) |
| **A plan bigger than you need** | Whether the whole domain fits a cheaper Business edition, judged from its real pooled storage |
| **Shared mailboxes on paid seats** | `info@` and `office@` inboxes that receive mail but never create a file |
| **Unused Gemini add-ons** | Paid AI seats with no Gemini activity in Workspace apps |

Every figure is priced per **resolved SKU**: Google's published list price (annual or Flexible
plan), or your own rate when you enter one, and each figure is tagged with where it came from
(`MEASURED`, `LIST_PRICE_ESTIMATE`, `ADMIN_DECLARED`). Savings are split into *realisable now*
(Flexible plan) and *realisable at renewal* (annual commitment), so the number never promises
what your contract can't deliver this month.

<p align="center">
  <img src="docs/images/people.webp" alt="People: every seat with its state, days inactive, last activity, licence and monthly cost" width="49%">
  <img src="docs/images/evidence.webp" alt="Evidence drawer: the Reports API signals, report date by report date, behind a dormant verdict" width="49%">
</p>

### Flags security gaps

Admins without 2-step verification, a domain that only one account can administer, weak
passwords, third-party apps people have authorised, mail forwarded outside the domain, and
Google's own warnings from the sign-in log. Each comes with the step to take in the Admin
console. Optional reads, each behind its own flag and its own extra scope, asked only when the admin
turns it on: an audit of six Admin console settings, Google's alert center, groups open to the
internet, and phones and tablets.

### Proposes, and acts only on your approval

- **Proposals with their euro effect.** Release a licence, or a review step with a link to the
  Admin console. Releases are proposed only for priced, high-confidence, non-admin seats.
- **One approval, one change.** Approve one proposal or an explicitly listed set. Before each
  write the agent re-reads the seat from Google and skips the action if anything changed.
- **Everything is on the record.** Google's request and response are kept verbatim with who
  approved and when; a release can be undone for 14 days, or scheduled for a later date such as
  the week before renewal.
- **Rules it remembers.** Never propose this seat or this org unit; ignore this kind of finding.

<p align="center">
  <img src="docs/images/action-details.webp" alt="An approved release on Activity: the read before the change and Google's verbatim response" width="49%">
  <img src="docs/images/security.webp" alt="Security: account hygiene, Google's sign-in warnings and Google's alerts" width="49%">
</p>

### Briefs you by email

A weekly briefing (Monday morning, in the admin's time zone) with the number, what changed, what it
proposes and what it did; a renewal countdown 90, 30 and 16 days before an annual plan renews; and
**Ask Radar**, 16 fixed questions ("What can I save, and when?", "Who has left, and what is still
to do?") answered on Home from the scan's own figures.

<p align="center">
  <img src="docs/images/briefing-email.webp" alt="The sample briefing email after a first scan" width="640">
</p>

## How it works

```mermaid
flowchart LR
    admin([Workspace admin]) -->|browser| ui[React + MUI<br/>single-page app]
    ui -->|/api| app

    subgraph app [Spring Boot backend]
        direction TB
        scan[Scan pipeline<br/>roster → dormancy → pricing<br/>→ hygiene, security, AI seats …]
        agent[Agent<br/>findings → proposals → briefings]
        exec[ActionExecutor<br/>runs approved proposals only]
        scan --> agent --> exec
    end

    app <--> db[(PostgreSQL<br/>Flyway)]
    scan -->|read-only scopes| google[Google Admin SDK<br/>Directory · Reports · Licensing]
    exec -->|4 allow-listed writes| google
    agent -.->|optional| ses[Amazon SES<br/>email]
    agent -.->|optional| bedrock[AWS Bedrock<br/>rewords headlines only]
```

A few rules shape the whole code base:

- **Activity, not last sign-in.** Dormancy comes from the Reports API's usage reports, sampled on
  four dates over the window. A sign-in is one signal among Gmail, IMAP/POP, Drive and Chat, not
  the whole answer.
- **Code computes, code decides, the model explains.** Every figure, finding and proposal comes from
  deterministic code in `agent/`. A model (Bedrock, only when `AI_ENABLED`) may reword the briefing's
  headline and opening sentences under a validator, and can execute nothing.
- **Four writes, and a test that fails on a fifth.** The only mutating Google calls live in
  `google/write/`: release a licence, re-assign it on undo, set a user's suspended flag, and
  transfer a leaver's Drive files. `ArchitectureTest` fails the build if any other mutating call
  appears, or if anything but `ActionExecutor` makes one.
- **No content scopes.** Directory, Reports and Licensing only. No Gmail, Drive or Calendar
  *content* scope, which keeps the app out of Google's restricted-scope security assessment.
- **Evidence before claims.** Each verdict keeps the Google responses that produced it, which is
  what the evidence drawer shows.

The scan is a pipeline of stages in `backend/.../scan/` (`RosterStage`, `DormancyStage`,
`EditionStage`, `HygieneStage`, `ForwardingStage`, `AiSeatStage`, and more): each reads what it
needs from Google and writes its own tables, and a scan that could not read everything is marked
partial and says what is missing.

### Tech stack

| Layer | Technology |
|---|---|
| Backend | Kotlin, Spring Boot 3, Spring Session JDBC, Flyway; 54 migrations |
| Database | PostgreSQL 16 (Testcontainers in tests) |
| Frontend | React, TypeScript, MUI v9, Vite; light and dark themes; IBM Plex, self-hosted |
| Google APIs | Admin SDK Directory and Reports, Enterprise License Manager; optionally Data Transfer, Alert Center, Groups Settings, Cloud Identity policies |
| Email and AI | Amazon SES; AWS Bedrock (optional, off by default) |
| Billing | Stripe (optional, off by default) |
| Hosting | One Docker image (`Dockerfile`); scripts for Amazon Lightsail with Caddy (`infra/lightsail/`) and an ECS Fargate + RDS CloudFormation template (`infra/aws/`) |

### Tests

- **Backend:** more than 3,200 tests against a real Postgres (Testcontainers), with an 80% line-coverage
  gate (`./gradlew check` in `backend/`; needs Docker).
- **Frontend:** more than 1,700 Vitest tests, with 80% gates on lines, branches, functions and
  statements (`npx vitest run --coverage` in `frontend/`).
- **Guard tests:** `ArchitectureTest` (the four Google writes), `MigrationSafetyTest` (no destructive
  migration without a marked contract step) and `BriefingPrivacyTest` (the model never receives a
  name or an email address).
- **End to end:** the harness above, used before every production deploy.

## Self-hosting

WorkspaceRadar runs as one container next to Postgres. To point it at a real Workspace domain:

1. **Create a Google Cloud project** with the Admin SDK API and the Enterprise License Manager API
   enabled, and an OAuth client of type *Web application* whose redirect URI is
   `https://<your host>/oauth2/callback`. [docs/GOOGLE-SETUP.md](docs/GOOGLE-SETUP.md) walks through
   the consent screen and scopes. If the app only ever connects to your own organisation, choose the
   **Internal** user type: Google does not verify internal apps.
2. **Set the environment:** `DB_URL`, `DB_USER`, `DB_PASSWORD`, `LR_TOKEN_KEY` (a base64 32-byte key
   that encrypts the stored refresh tokens), `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` and
   `GOOGLE_REDIRECT_URI`. The app refuses to start without the database, the token key or the
   redirect URI.
3. **Build and run:** `docker build -t workspaceradar .`, then run the image behind HTTPS (the session
   cookie is `__Host-` prefixed). `infra/lightsail/` has a working Docker Compose setup with Caddy.
4. **Replace the operator details** in `docs/legal/operator.properties` (they're placeholders) before
   you serve the legal pages, and set your own GA4 id in `frontend/src/lib/analytics.ts`, or leave the
   `G-XXXXXXXXXX` placeholder. It loads only after a visitor accepts the consent banner.

Everything beyond the free scan is **off unless you switch it on**: the agent (`AGENT_ENABLED`),
approved actions (`AGENT_ACTIONS_ENABLED`), AI wording (`AI_ENABLED`), billing (`BILLING_ENABLED`;
off means every domain gets every feature), the contact form, and each optional Google read. The
[operations guide](docs/OPERATIONS.md) lists every variable and the order to switch things on in.

For local development without Docker images: `docker compose up -d` (Postgres on port 5433), then
`./gradlew bootRun` in `backend/` and `npm run dev` in `frontend/` (Vite proxies the API to port 8080).

## Repository map

```
backend/            Kotlin + Spring Boot: scan pipeline, agent, API, Flyway migrations, tests
  src/e2e/          the local end-to-end harness and the stub Google (never in the production jar)
frontend/           React + TypeScript + MUI single-page app, and the static landing page
infra/lightsail/    one-instance deployment: Docker Compose, Caddy, deploy and secret scripts
infra/aws/          ECS Fargate + RDS CloudFormation template, kept for scaling up
scripts/            e2e-server.sh and helpers
docs/               specs, decision records, operations guide, legal pages
```

## How it was built

WorkspaceRadar was built by one person with [Claude Code](https://claude.com/claude-code) over
three months, and its paper trail is published with it:

- [`CLAUDE.md`](CLAUDE.md): the product contract and the rules the code keeps
- [`docs/superpowers/specs/`](docs/superpowers/specs/): 22 design specs, starting with the
  [V1 design](docs/superpowers/specs/2026-09-21-licence-reclamation-design.md) and the
  [agent design](docs/superpowers/specs/2026-10-28-workspace-agent-design.md)
- [`docs/decisions/`](docs/decisions/): the rulings made while building each feature, numbered and cited from the code
- [`docs/FEATURES.md`](docs/FEATURES.md): every feature, the reason for it, and its deliberate limits
- [`docs/STATUS.md`](docs/STATUS.md) and [`docs/progress.md`](docs/progress.md): where work stood, day by day
- [`docs/OAUTH-VERIFICATION.md`](docs/OAUTH-VERIFICATION.md): getting the app through Google's verification

## Project status

The hosted service at workspaceradar.com is winding down, and the code is no longer actively
developed. Issues and pull requests are welcome, but answers may be slow. Know these limits
before relying on it:

- **List prices ship for three SKUs, in EUR only** (Business Starter, Standard and Plus, annual and
  Flexible). Other editions and currencies show as unpriced until you enter your own rate in Settings.
- **Live use was small.** The full path ran against real Google APIs on a one-person domain, and
  Google's app verification was approved for the four scopes asked at connect. No dormant seat was
  ever measured on a real domain; the large fixtures are tests.
- **Calendar and Meet aren't in Google's usage reports,** so someone who only joins meetings can look
  idle. The evidence drawer says so, and nothing is released without a person approving it.
- **Several features never ran in production:** suspensions, data transfers, and the optional
  reads (settings audit, Google's alerts, groups audit, phones and tablets) were built and tested
  but stayed off on the hosted service.

More in the [operations guide's known gaps](docs/OPERATIONS.md#known-gaps).

## About the history

The full git history is published. The docs were kept as written while the product was live, so
they talk about deployments, customers and decisions in the present tense of the time. Before
publication, personal details and account identifiers were replaced with placeholders: `OWNER`
for a GitHub account, `Max Mustermann` / `Musterstraße 1` for the operator, `123456789012` for the
AWS account, documentation IP ranges (`203.0.113.0/24`, `198.51.100.0/24`) for servers, and
`…_EXAMPLE…` for Stripe and Google identifiers. The repository and the Kotlin packages keep the
working name `licence-reclamation`.

## License

[MIT](LICENSE). Third-party parts keep their own terms, listed in [NOTICE](NOTICE): the IBM Plex fonts
(SIL OFL), the Gradle wrapper (Apache 2.0), and the Google Workspace Marketplace and SaaSHub badges
(their owners' trademarks). The name "WorkspaceRadar" isn't licensed with the code, so a fork should
use its own name.

WorkspaceRadar is not affiliated with or endorsed by Google. Google Workspace is a trademark of Google LLC.
