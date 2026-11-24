# Project Status — pick-up notes

**Last updated:** 2026-11-22 (Google's alerts, the groups audit, phones and tablets and data transfers merged to `master` (2918125e) and deployed 2026-11-22, all four flags off, the owner's tenant in each preview list; the final review's fixes on branch `wave2-fixes-2026-11`, not merged, not deployed, §0; before that, 2026-11-21: Drive sharing built on branch `drive-sharing-2026-11`, not deployed, off, and scheduled approved actions built on branch `scheduled-actions-2026-11`, not deployed, both merged to `master` on 2026-11-21 (Drive sharing's migration renumbered V48), §0; before that, 2026-11-20: the hygiene extras built on branch `hygiene-extras-2026-11`, not merged and not deployed, §0; before that, 2026-11-10: the Marketplace listing approved and live; the site links it, not yet deployed; before that, 2026-11-08: agent step 3a built on branch `agent-step3a`, not merged and not deployed: the weekly briefing on at the first paid subscription, "what I did", the quiet week, approval from the email by a signed confirm page, the domain profile on Home; final review's fix wave done, rulings 135 to 162. Production runs `master`: agent and approved actions on since 2026-10-31, first live Google write 2026-11-03, data-access verification approved 2026-11-05) · **Repo:** https://github.com/OWNER/workspace-licence-reclamation
(private, branch `master`)

This file is the **current state**. What happened each day, and why, is in
[`progress.md`](progress.md). Where an older doc disagrees with this one, this one wins.

---

## 0. Where it stands

**2026-11-22: Google's alerts, the groups audit, phones and tablets and data transfers merged to `master` (2918125e) and deployed
2026-11-22 (V51 to V54 live).** In production all four flags are off (`ALERT_CENTER_ENABLED`, `GROUPS_AUDIT_ENABLED`,
`MOBILE_DEVICES_ENABLED`, `DATA_TRANSFER_ENABLED`), and the owner's tenant is in each preview list (`ALERT_CENTER_PREVIEW_CUSTOMER_IDS`,
`GROUPS_AUDIT_PREVIEW_CUSTOMER_IDS`, `MOBILE_DEVICES_PREVIEW_CUSTOMER_IDS`, `DATA_TRANSFER_PREVIEW_CUSTOMER_IDS`, set in the instance's
`.env` only), so only the owner's domain sees the three Security sections and the leaver transfer. **The five new scopes are not on
Google's consent screen yet** (`apps.alerts`, `admin.directory.device.mobile.readonly`, `admin.directory.group.readonly`,
`apps.groups.settings`, `admin.datatransfer`): every one of these grants fails at Google with `invalid_scope` until the owner adds
them, after the Product Hunt launch on 26 Nov, with the "Fourth submission" package in `docs/OAUTH-VERIFICATION.md` (the Alert Center
API and the Groups Settings API are already enabled in the Cloud project, 2026-11-22). Until then a transfer approved on the owner's
domain waits for the permission and lapses after two days, and holds that leaver's release meanwhile (ruling 1093).
**Final review** of master 2918125e (2026-11-22): no Important finding; its six Minors and seven Nits are fixed on branch
`wave2-fixes-2026-11` (not merged, not deployed; rulings 937 to 939, 1041, 1105 to 1110, groups 1150 to 1151): the transfer grant's
return to People says what happened and keeps "Allow in Google" after a failed return, the transfer dialog is never left busy after
the trip to Google, "Allow again" after Google refused the device or groups read starts a scan, every rollback clears its own grant
marks, the DPA's Annex 2 names all five permissions (revised 2026-11-22), and Google's own OAuth errors are no longer read as "the
screen was closed".

**2026-11-21: Google's alerts (research item #18) built on branch `alert-center-2026-11`, behind `ALERT_CENTER_ENABLED` (off); merged and deployed 2026-11-22 (above)**
(and `ALERT_CENTER_PREVIEW_CUSTOMER_IDS`; spec `docs/superpowers/specs/2026-11-21-alert-center-design.md`, rulings 900 to 922, FEATURES §27).
New sensitive scope `apps.alerts`, asked from Security only, not on the consent screen, not verified; `alerts.list` only. Migration V51;
rollback past it needs `infra/lightsail/rollback-alert-center.sql`. Walked on the harness (`docs/E2E.md` step 18, on and off). **Before
the flag goes on:** spec §9's live checks, check 1 first (Google's guide says a service account is required).

**2026-11-21: groups audit (research item #20) built on branch `groups-audit-2026-11`, behind `GROUPS_AUDIT_ENABLED` (off); merged and deployed 2026-11-22 (above)**
(and `GROUPS_AUDIT_PREVIEW_CUSTOMER_IDS`, the owner's tenant only since 2026-11-22; spec `docs/superpowers/specs/2026-11-21-groups-audit-design.md`, rulings 950 to 999,
FEATURES §29, migration V52, rollback SQL `infra/lightsail/rollback-groups-audit.sql`, E2E step 19; final review fix wave done, rulings 977 to 999). Two new sensitive scopes, not yet on the
consent screen nor verified (the submission package is `docs/OAUTH-VERIFICATION.md`, "Fourth submission"); the Groups Settings API is enabled in the Cloud project (2026-11-22).

**2026-11-21: phones and tablets (research item #22) built on branch `mobile-devices-2026-11`, behind `MOBILE_DEVICES_ENABLED` (off); merged and deployed 2026-11-22 (above)**
(spec `docs/superpowers/specs/2026-11-21-mobile-devices-design.md`, rulings 1000 to 1040, FEATURES §28). One new optional read-only
scope (`admin.directory.device.mobile.readonly`, asked from Security), migration V53, e2e step 20. Before the flag goes on: the scope on
the consent screen and in Google's review (spec §10, the "Google submission" section), the live checks there, then
`MOBILE_DEVICES_PREVIEW_CUSTOMER_IDS` for the owner's domain first. Walked on the local harness (`docs/E2E.md` step 20, flag on and off,
every scenario, the rollback SQL); what stayed stubbed: Google.
**2026-11-21: data transfers built on branch `data-transfer-2026-11`, behind `DATA_TRANSFER_ENABLED` (off); merged and deployed 2026-11-22 (above)** (research
item #19; spec `docs/superpowers/specs/2026-11-21-data-transfer-design.md`, rulings 1050 to 1104, FEATURES §30). From the leaver
checklist, for a suspended leaver, the admin chooses a colleague and approves moving their Drive files (and, if ticked, future
calendar events); **the fourth Google write** (`transfers.insert`), which cannot be undone, under one new sensitive scope
`admin.datatransfer` asked at the first approval. `ArchitectureTest` now allow-lists exactly four writes. Also needs
`AGENT_ACTIONS_ENABLED`; `DATA_TRANSFER_PREVIEW_CUSTOMER_IDS` for the owner's film. Migration V54 (rollback past it:
`infra/lightsail/rollback-data-transfer.sql`). A transfer's claim timeout is 60 minutes, every other action's still 30. A release
of a seat whose transfer is not over is held until it is. Review fix wave done (rulings 1086 to 1099); re-review fixes (1100 to 1103): no unfinished transfer blocks or holds past 14 days,
and a lapsed approval is expired where it is read. Before the flag goes on: spec §11's live checks,
then Google's verification of the scope (spec §10, for the consolidated submission).

**2026-11-21: token log merged to master and deployed 2026-11-21 (9352ac9), `TOKEN_LOG_ENABLED` ON in production since 2026-11-21** (live check 2026-11-21 in the APIs Explorer on the owner's tenant: `authorize`, `request` and `revoke` all answer 200 on Business Starter; `request` returns `{}` (no events), `id.time` is RFC 3339 with `uniqueQualifier` set, `app_name`, `client_id` and `client_type` present; Google's own clients such as APIs Explorer do appear under `authorize`, so watch the first live table for noise; checks 2 and 3 (actors of a request and a removal) still open) (research
item #21; spec `docs/superpowers/specs/2026-11-21-token-log-design.md`, rulings 800 to 838 in
`docs/decisions/2026-11-21-token-log-rulings.md`, 827 to 836 the review fix wave, FEATURES §25). Google's `token` audit log under the held, verified
`admin.reports.audit.readonly` (`request`, `revoke`, `authorize`, 30 days): **no new scope, no consent-screen change, no Google
write**. Security's "App requests and recent access changes", after the app list: apps people asked for (people, requests, last day,
client ID) and access given or removed. Not a finding, not in the briefing (ruling 813). "Still pulling data" is not built: Google
writes API-call events only on some Enterprise and Education editions (ruling 802). People are counted, never kept; no scope kept.
Migration V49 (expand-only). **No rollback SQL needed**
(ruling 818). Data inventory, privacy policy and DPA updated and dated 2026-11-21 (re-date them if it ships later). Walked on the
local harness (`docs/E2E.md` step 16, flag on and off). **Before the flag goes on:**
spec §8's live checks on the owner's tenant in the APIs Explorer, check 1 first (does `applicationName=token` answer on
Business Starter); then `TOKEN_LOG_ENABLED=true` in the instance's `.env`.
**2026-11-21: daily admin-log poll merged to master and deployed 2026-11-21 (9352ac9), `ADMIN_LOG_POLL_ENABLED` ON in production since 2026-11-21** (live check 2026-11-21: `applicationName=admin` with a one-day `startTime` answers 200; the same-day alert stays off until switched on in Settings; the inbox check with Demo User given and removed an admin role is still open)
(research item #24; spec `docs/superpowers/specs/2026-11-21-admin-log-poll-design.md`, rulings 850 to 878 in
`docs/decisions/2026-11-21-admin-log-poll-rulings.md`, FEATURES §26). Once a tenant-local day at 07:00, the same `admin` and `login`
names a scan reads, over a short window, under the held audit scope: no new scope, no Google write. Security's "Since this scan"
rows, Home's daily-check line, and an opt-in "Same-day security alerts" routine (default off, at most one email a day, counts only).
The weekly briefing still counts every event once, on the next scan. Migration V50 (after the token log's V49).
Final review's fix wave done (rulings 879 to 894): the read's own time, the last stored read kept apart from today's claim,
provisional rows the next scan repairs, its own thread and time budget, the alert unavailable without weekly rescans or the audit
permission; privacy policy, DPA and support page name the daily read and the alert (dated 2026-11-21).
- **Before the flag goes on, the owner's:** the spec §6 live checks (a short
  `startTime` accepted; one day's read on the owner's tenant with Demo User given and removed an admin role; the alert in the inbox),
  then `ADMIN_LOG_POLL_ENABLED=true` in the instance's `.env`.
- **Rolling back past V50** once an alert routine was switched on: `infra/lightsail/rollback-admin-log-poll.sql` first, with the app
  stopped (`RollbackAdminLogPollTest`). Turning the flag off is the first rollback and needs no SQL.

**2026-11-21: scheduled approved actions (should-have item 14) built on branch `scheduled-actions-2026-11`, merged to master 2026-11-21 (deploy follows), not
deployed** (spec `docs/superpowers/specs/2026-11-21-scheduled-actions-design.md`, plan `docs/superpowers/plans/2026-11-21-scheduled-actions.md`,
rulings 600 to 652 in `docs/decisions/2026-11-21-scheduled-actions-rulings.md`, feature register §20 "Scheduled approvals" and §3).
An approval may carry a date. It runs at 06:00 in the tenant's zone through the same executor, fresh reads and evidence row. It is
held for the admin when the date is missed, the plan or annual renewal date changed, or the paid plan lapsed. Each scan before
the date ends it when the finding resolves. Home has a Scheduled section, the card has Change date / Run now / Withdraw, Activity
and the action CSV carry the date, the renewal planner offers "Schedule these releases for {renewal − 7}", and the weekly has a
`SCHEDULED` part. Migration V47 (expand-only; renumber if another branch merges a V47 first). No new scope, no new Google write,
no new flag (behind `AGENT_ACTIONS_ENABLED`). The data inventory and the support page are dated 2026-11-21 (re-date them if it
ships later); `llms.txt` has the sentence.
- **The landing FAQ sentence of spec §9 is not yet in `frontend/index.html`.** It was held because the frontend was under
  review. When it is added, bump `SitemapController.HOME_UPDATED` and keep `landing.test.tsx` green.
- **E2E:** `docs/E2E.md` step 14 was walked on 2026-11-21 with steps 1–2, and the rollback SQL was run against the harness
  database. Stubbed: `NOT_PAID` (the harness domain is complimentary) and the 50-per-date cap; both are unit-tested.
- **Before the owner deploys:** `scripts/e2e-server.sh` with step 14, then the live check of spec §10.3. Schedule a release on a
  test seat for the next day and watch it run at 06:00 Berlin with automatic licensing off; then undo it.
- **Ruling 602 is the owner's question:** a release on a still-active person's last day is not built.
- **Rolling back past V47** needs `infra/lightsail/rollback-past-v47.sql` first, with the app stopped. Without it the older
  build releases every waiting scheduled approval within a minute. See the spec's "Rolling back past this release" (ruling 641),
  which also covers a weekly queued but not yet sent (ruling 652).

**2026-11-21: files shared outside the domain (should-have #16) built on branch `drive-sharing-2026-11`, merged to master 2026-11-21 (deployed off), not
deployed, off** (`DRIVE_SHARING_ENABLED`, default false, passed through `docker-compose.yml` and the ECS template; spec
`docs/superpowers/specs/2026-11-21-drive-sharing-design.md`, rulings 650 to 739 in `docs/decisions/2026-11-21-drive-sharing-rulings.md`,
FEATURES §24). Google's `drive` audit log under the held, verified `admin.reports.audit.readonly`: **no new scope, no Drive scope,
no consent-screen change, no Google write**. Security's "Files shared outside your domain", Home's line and chip, the
counts-only `DRIVE_SHARING` briefing part, Ask Radar's chip, and `DRIVE_FILES_PUBLIC` with one REVIEW per seat with files still
open to anyone. Migration V48 (expand-only; written as V47, renumbered with its test and its E2E step, now 15, since #14, scheduled actions, merged first).
No file name, file id or shared drive name is kept anywhere (`DriveSharingPrivacyTest`; the harness's `driveSecretStored`).
Privacy policy, DPA and data inventory updated and dated 2026-11-21 (re-date them if the release ships later); the held
justification is item (6) in `OAUTH-VERIFICATION.md`, nothing saved in the console. **Walked on the local harness on 2026-11-21**
(`docs/E2E.md` steps 1, 2 and 15 (then numbered 14), flag on and off, every scenario): 8 Drive requests and no probe on the fixture, the rows,
reviews, Home line and Ask answer as step 15 says, `scenario/next`'s line on the second scan and none on the third, `drive-refused`
REFUSED with findings kept open, `drive-flood` PARTIAL (10 pages, "at least"), `drive-silent` SILENT with 3 probes and the
findings kept open, `drive-unknown-event` NOT_READABLE; `driveSecretStored` false (and true for a planted canary), no canary in
the server log or any API answer; flag off: no Drive request, no row, `OFF`, Ask 404, session false. Security's screen was
checked through its endpoint and the Vitest suite, not in a browser. **What stayed stubbed: Google.** **Before the flag goes on,
the owner's:** merge after review, deploy with the flag off, then spec §9's live checks on the owner's tenant in the APIs
Explorer, **check 1 first and as the gate** (does `applicationName=drive` answer on Business Starter, and for a Starter user's
own file); their answers become rulings, and only then `DRIVE_SHARING_ENABLED=true` in the instance's `.env`.
**Live check 1, 2026-11-21 (partial):** `applicationName=drive` (no event name, 30 days) answers 200 on Business Starter, but `{}`: no event at all. Not yet known whether Starter logs Drive sharing or nobody shared anything; next, the owner shares a test file "anyone with the link" and the read is repeated. The flag stays off.
**Rolling back past this release** after a scan with the flag on: the older build reads `agent_finding.kind` with
`FindingKind.valueOf` (it throws on `DRIVE_FILES_PUBLIC` in `findings.open()`: Home, Activity, the scan hook) and
`agent_briefing.text`'s `leads` as a map keyed by `BriefingPart` (it throws on `DRIVE_SHARING`). Before starting the older build,
on the production database:

```sql
begin;
delete from agent_finding where kind = 'DRIVE_FILES_PUBLIC';
delete from agent_proposal where kind = 'REVIEW' and split_part(proposal_key, '|', 4) = 'DRIVE_FILES_PUBLIC';
delete from agent_briefing where text -> 'leads' ? 'DRIVE_SHARING';
commit;
```

(Checked on a database migrated V1 to V48.) `agent_message.facts` with a `drive` field parses in the older build (unknown
properties are ignored), a Drive mute in `agent_preference` is skipped (`runCatching`), and V48's two tables are never read by
it; V48 is not undone. Turning the flag off is the first rollback and needs no SQL: the kind and its reviews are hidden, not
resolved.

**2026-11-20: hygiene extras built on branch `hygiene-extras-2026-11`, not merged, not deployed** (should-haves 9, 10, 11, 12,
13, 15, 17; spec `docs/superpowers/specs/2026-11-20-hygiene-extras-design.md`, rulings 400 to 492 in
`docs/decisions/2026-11-20-hygiene-extras-rulings.md`, feature register §4, §15, §20). Security gains the admin accounts table
(sign-in protection, second steps used, super admin recovery presence), mail authentication (MX, SPF, DMARC, DKIM from public DNS),
"Flagged by Google" (the `login` log's ten account warnings) and the app list; Home the storage line; Activity the action log as
CSV; three findings (`ADMIN_NO_PASSKEY`, `SUPER_ADMIN_NO_RECOVERY`, `MAIL_DNS_GAP`) with their reviews and the `FLAGGED` briefing
part. Migration V44 (expand-only; renumber if the item-8 branch merges first). No new scope, no new Google write; the held
justification wording is in `OAUTH-VERIFICATION.md`. Privacy policy, DPA and data inventory updated and dated 2026-11-20: if the
release ships on a later day, re-date them. **Before the owner deploys:** `scripts/e2e-server.sh` and `docs/E2E.md` step 12
(walked on 2026-11-20 after the final fix wave, rulings 482 to 492; what stays stubbed there: Google, and DNS through
`FixtureDnsResolver`), then the six live checks on the owner's tenant (§3), presence only for recovery. The final wave fixed a
start-up defect no test or harness could see: production never created its DNS resolver (ruling 488). Live check 3 (whether
`users.get` returns the recovery keys under the read-only scope) gates the deploy; the evidence now records `keysReturned`. Rolling back after a scan on this release needs the rows in the spec's
"Rollback" note deleted first.

**2026-11-20: settings audit and admin roles built on branch `settings-audit-2026-11`, not merged or deployed, off by
default** (`SECURITY_READS_ENABLED`, `SECURITY_READS_PREVIEW_CUSTOMER_IDS`, both passed through `docker-compose.yml` and the
ECS template with off/empty defaults; FEATURES §23). Three new read-only scopes, asked only from Security; not yet in front of
Google. The archive action was dropped by the owner (ruling 513). Next, the owner's: merge after the final review, then
`docs/OAUTH-VERIFICATION.md` "Third submission": enable the Cloud Identity API, add the scopes (check each is sensitive), the
first preview run on the owner's domain with the preview id in `.env` (it confirms Google accepts the anchored filter), the
film, one save, submit. A rollback past this release needs the SQL in that section first.

**2026-11-10: the Marketplace listing is approved and live** (https://workspace.google.com/marketplace/app/workspaceradar/914438602226). Reviewer account deleted, Demo User's licence released
again. The storage-read justification is held, not saved: why in `OAUTH-VERIFICATION.md` and `progress.md`. The site's link
to the listing (sameAs, `llms.txt`, a landing-page link) is merged to `master` and checked end to end, but **not deployed**:
run the Deploy workflow.

**2026-11-07: agent step 3a built on branch `agent-step3a`, not yet merged or deployed** (spec `docs/superpowers/specs/2026-11-07-agent-step3-design.md`, rulings 135 to 162 in `docs/decisions/2026-11-07-agent-step3a-rulings.md`; 152 to 162 are the final review's fix wave of 2026-11-08). The weekly briefing switches on at the first paid subscription (never with billing off, never complimentary, never over an explicit off); "What I did" part; a one-line quiet week; numbered proposal lines with signed confirm links and an "approve all N releases" batch link (names in email on only); the confirm page `/agent/a?t=` (GET reads, POST decides through every approval gate); "Your domain as I see it" card with three questions on Home; the upgrade notice. The renewal countdown is offered (90, 30, 16 days). Step 3b (replies by email) is designed, not built. Verified end to end on the local harness (`task-10-report.md` in `.superpowers/sdd/2026-11-07-agent-step3a/`); the upgrade auto-enable is covered by tests only, as the harness domain is complimentary.

**2026-11-07: dark scheme live (90c45a5, Deploy run 42386965822).** Light or dark by the visitor's system setting, no toggle, across the app, `index.html`, the guides, legal pages and unsubscribe page; held to WCAG AA by tests and by an end-to-end contrast sweep (`progress.md`, 2026-11-07). Deployed before the Marketplace verdict on the owner's word: a reviewer with a dark system setting sees it. The directory badges show on the landing page only, not in the signed-in app (same day).

**2026-11-05: new findings merged** (spec `docs/superpowers/specs/2026-11-05-agent-findings-design.md`, rulings 95 to 134): renewal condition in all copy, renewal countdown offered, super admin continuity, storage check before a release, leaver check read per suspended licensed account. A negative storage total from Google no longer costs a scan its storage figure. Not built: third-party app list (deferred), external-sharing counts (Google's counters do not show sharing changes). Verified locally with `scripts/e2e-server.sh` (`docs/E2E.md`), which is now required before every deploy. Not yet checked against real Google: the spec's last section.

**2026-11-05: Google approved the data-access verification** for `admin.directory.user.readonly`, `admin.reports.audit.readonly`, `admin.reports.usage.readonly` and `apps.licensing` (email, and the Verification Center says verified). The warning screen and the 100-user cap are gone; the Connect screen's note about them is removed. `admin.directory.user` is not verified and suspensions stay off; the owner dropped the December review of it for now, on 2026-11-05, and it can be submitted later with a new 30-day-old test user. Text below that says "under review" or "unverified" is older than this. Next: the Marketplace listing (§1 item 3).

**2026-11-03: Google asked for a new verification video.** `admin.directory.user` is split out of this review and suspensions are off (`AGENT_SUSPENSIONS_ENABLED`, default `false`, ruling 91) until a separate review of that scope, dropped for now by the owner on 2026-11-05 (§0, 2026-11-05). Plan, video script and draft reply: [`OAUTH-VERIFICATION.md`](OAUTH-VERIFICATION.md), "Second submission". Below, text about suspending describes the feature as built.

**Live since 2026-10-05 at https://workspaceradar.com**, on one Lightsail instance in eu-west-1
(~€15 a month with the domains).

- **Hosting:** `infra/lightsail/README.md` is the runbook. Instance `workspaceradar-web`
  (`small_3_0`, eu-west-1a, static IP 203.0.113.10) runs Docker Compose: the app image,
  Postgres 16 and Caddy (Let's Encrypt; `workspace-radar.com` 301-redirects to it).
  - Data, secrets (`.env`) and certificate keys are on an 8 GB attached disk, encrypted at rest.
  - Daily snapshots kept 7 days; logs in the journal kept 30 days; SSH open only from the owner's IP.
  - Alerting emails the owner: Lightsail alarms (status check, CPU credits) and a Route 53 HTTPS
    health check with the CloudWatch alarm `workspaceradar-site-down` (us-east-1).
  - The ECS/RDS stack (`infra/aws/`) was deployed and deleted the same day, for cost, database
    and final snapshot included. It is kept as a template; the bootstrap stack (OIDC roles, ECR)
    still exists.
- **Deploy:** push a `v*` tag, or *Actions → Deploy → Run workflow* on `master`; both deploy to
  Lightsail over SSH. By hand: `LIGHTSAIL_HOST=203.0.113.10 ./infra/lightsail/deploy.sh`.
  Migrations after V13 must be expand-only (`README.md`, "Database migrations and rolling deploys").
- **Agent step 1: built 2026-10-28, deployed dark the same day, on in production since
  2026-10-31** (`AGENT_ENABLED=true` on the instance, agent name Radar, sender
  `radar@workspaceradar.com`; the code default stays `false`: off, no agent feature runs; either
  way the navigation is renamed (Home, People, Activity) and the change-digest email no longer
  exists). Spec `docs/superpowers/specs/2026-10-28-workspace-agent-design.md`, plan
  `docs/superpowers/plans/2026-10-28-agent-step1.md`, feature 19 in [`FEATURES.md`](FEATURES.md),
  rulings in `docs/decisions/2026-10-28-agent-step1-rulings.md`. Findings, proposals, routines,
  the weekly and sample briefing by email (SES), Home, Activity, the agent's Settings, Postgres
  sessions. Migrations V24
  (agent core), V25 (contract: the change digest dropped), V26 (Spring Session), V27 (contract: the
  two digest tenant columns dropped, 2026-10-31). The owner turned it on with
  `infra/lightsail/turn-on-agent.sh` (§1 item 5); the first email, the sample briefing, arrived on
  2026-10-31. Steps 3–4 (email replies, conversation) are not built.
- **Agent step 2: built 2026-10-31, merged and deployed the same day, on in production since that
  evening** (`AGENT_ACTIONS_ENABLED=true` on the instance, which needs `AGENT_ENABLED=true`; the
  code default stays `false`). Branch `agent-step-2` was fast-forward merged to master (84986d6)
  and deployed (Deploy run 41206418475; V27, V28 and V29 applied); the follow-ups (rulings 21–26,
  branch `agent-step-2-followups`) merged as c5b2f45 and deployed (run 41214795442, green). Plan `docs/superpowers/plans/2026-10-31-agent-step2-actions.md`, feature 20
  in [`FEATURES.md`](FEATURES.md), rulings in `docs/decisions/2026-10-31-agent-step2-rulings.md`.
  Approving a proposal (paid) now runs it: `ActionExecutor` checks the approval, the scan's age,
  a fresh read of the seat and the scope, then writes; the only Google writes are in
  `google/write/` (release, re-assign, set suspended), pinned by `ArchitectureTest`; each attempt
  is an `action_evidence` row with Google's calls verbatim; undo, approve all, Done recently, the
  Activity Actions tab; `admin.directory.user` requested incrementally (`/oauth2/grant`) for
  suspensions only. Migrations **V28** (contract-marked unique index on `agent_proposal`) and
  **V29** (`action_evidence`; `agent_proposal.hold_reason`, `undo_of_action_id`). The incremental
  grant of `admin.directory.user` was made live on the owner's tenant on 2026-10-31 and stored.
  **The first live Google write ran on 2026-11-03**: a release and its undo on a test user, confirmed in the Admin console. Automatic licensing has to be off (rulings 92, 93).
- **Built and deployed:** the V1 (Batches 1–3), the four growth features (AI seats, history with
  weekly rescans, renewal planner, Security screen), AI insights Phase 1, the savings report PDF,
  the change digest email (deleted 2026-10-28 with agent step 1; the agent's `CHANGES` routine
  replaces it), billing currency, the 2026-10-05 money and security features (savings
  banked, paid-but-unassigned seats, mail forwarded outside the domain, edition fit, shared role
  mailboxes), the legal pages, Impressum and contact form, and GA4 analytics (server-side funnel
  events plus a consent banner on the start page). [`FEATURES.md`](FEATURES.md) has what each does.
- **Switched off on purpose:** AI insights (`AI_ENABLED=false`; the instance's only AWS
  credentials, since 2026-10-31, are the IAM user `workspaceradar-agent`'s, limited to
  `ses:SendEmail`) and the contact form (`CONTACT_ENABLED=false`; SES is ready since 2026-10-31,
  but `turn-on-agent.sh` does not touch the form and it has not been switched on). With AI off,
  the dashboard brief and the agent's briefing are the template, which is complete on its own.
- **Billing (Stripe Managed Payments): live for the owner's domain only since 2026-11-02; on for everyone from 2026-11-15, once `BILLING_ENABLED=true`.** Spec
  `docs/superpowers/specs/2026-10-10-billing-design.md`, plan `docs/superpowers/plans/2026-10-10-billing.md`.
  Free: one full scan every 30 days; WorkspaceRadar Paid (EUR 5 / 15 a month, EUR 50 / 150 a year,
  by size) unlocks scans any time, weekly rescans, history, AI seats and exports. Link is the
  merchant of record; new terms, privacy policy and FAQ published 2026-10-10. Deployed by hand as
  `4028967` (GitHub Actions budget ran out): health UP, migration V21 applied, `/stripe/webhook`
  404 (no secret yet). `BILLING_CHARGES_FROM=2026-11-15` is set on the instance, so the in-app
  notice banner runs from 2026-10-10; no charge is possible before 2026-11-15, and only once
  `BILLING_ENABLED=true`. The owner skipped Stripe test mode (2026-10-10); the test-mode objects
  from the spec's section 10 still exist there, unused. **Verified live on 2026-11-02** with one real
  EUR 5 checkout on the owner's domain (§1 item 4).
- **Google:** GCP project `workspaceradar`; seven scopes asked at connect, plus the write scope
  `admin.directory.user` (asked incrementally, for a suspension only) on the consent screen since
  2026-10-31: eight in all, none restricted (`admin.reports.audit.readonly` confirmed sensitive in
  the console on 2026-10-05, `admin.directory.user` on 2026-10-31); consent screen
  **In production, unverified** (warning screen, 100-user cap); branding verified. The data-access
  verification was **submitted on 2026-11-02 and is under review** (§1 item 2). The **first
  live OAuth round trip** ran on 2026-10-05 against the owner's domain: directory, licensing and
  Reports all answered, and the scan stopped correctly on "no usage data" (the domain was a day
  old). **A live scan has since finished:** on 2026-11-02 Home showed "the scan of 2 November 2026"
  (0 of 1 idle seats, 8.10 EUR a month) and People a partial scan, measured 29 Oct (some usage
  reports missing or incomplete, no verdict depending on them). No dormant seat has been measured
  live: the domain has one user, its admin.
- **Legal pages:** final since 2026-10-05, not lawyer-reviewed (defaults listed in
  `docs/legal/README.md`). Served at `/privacy`, `/terms`, `/support`, `/dpa`, `/impressum`.
- **Prices:** `sku_price` is seeded for Business Starter, Standard and Plus in EUR, at both of
  Google's published rates since 2026-10-10: annual-commitment (6.80 / 13.60 / 21.10) and Flexible
  (8.10 / 16.20 / 25.30), each row tagged with its plan (`sku_price.plan`, migration V20) and a
  source naming page, plan and capture date. A Flexible tenant is priced at the Flexible rates;
  annual and undeclared tenants at the annual ones (the lower figure). Changing the declared plan
  reprices every kept scan, like a currency change. Enterprise, Frontline, AI add-ons and USD/GBP
  stay unpriced until an admin enters a rate.
- **Tests (2026-11-03, counted locally):** backend **1,789** (182 classes),
  frontend **985** (55 files), both green with the 80% coverage gates, and every
  check in CI's infrastructure job. CI runs the same on every push.
- **The 2026-11-02 review's fixes** (`progress.md`, 2026-11-03; rulings 33 to 90 in
  `docs/decisions/2026-10-31-agent-step2-rulings.md`). Migrations **V30** (`seat.is_admin`), **V31** and
  **V32** (`action_evidence`: the identity read, `undo_closed_at`), **V33**
  (`billing_account.period_price_lookup_key`), **V34** (`tenant.abandon_warned_at`), **V35**
  (`agent_message.names_seats`), all expand-only. **Google writes have run live only on a test user (2026-11-03);** the billing changes have not met a real declined card, overdue invoice or lost webhook.
- **2026-10-10 audit fixes** are merged and **deployed** (`30ba5ec`, CI and the deploy's smoke
  test green; `progress.md`, 2026-10-10). Includes migration V18 (expand-only). Behaviour change: mail
  received no longer counts as use.

## 1. Next, in order

0. **The review's fixes are live: deployed 2026-11-03 as `70d15e5`** (backend 1,777 tests, frontend 980; Deploy run 41565308962).
   **Verified in production that day:** the open redirect is closed (`/%5Cevil.example/` answers 400, `/%09/...` and `/%0A/...` 404, `//evil.example/` stays on the site); health UP; the webhook answers a bad signature 400 and delivered a real Stripe event 200; the legal pages, `llms.txt` and landing copy are the new ones; Home, People, AI seats, Activity, Security and Settings load with no alert beyond the billing notice and no console error; a real cancelled subscription reads "Ends on 2 December 2026; no further charge." Stripe's failed-payment setting ends in **cancel the subscription**. A real Directory answer on the domain carries `isAdmin` and `isDelegatedAdmin`, so ruling 35's assumption holds for `users.list`.
   **Not verified live, and only reachable with a test user:** any Google write (release, suspend, undo), the writer's HTTP/2 path against Google, a held approval and Withdraw, a replaced admin. Those are proven by tests and a stubbed browser only. Also unseen live: un-cancelling in the portal, a declined card in Checkout (ruling 45's premise), a renewal, a failed payment, a tier change.
   **Owner:** turn the contact form on (`infra/lightsail/README.md`, "Turn on the contact form"; a remote write the agent is not allowed to make), and consider Stripe's "Send emails about upcoming renewals", which is off and matters when a domain's tier changes at renewal. Known gap, on purpose: renaming the connected admin (ruling 44).
1. ~~**The first completed live scan.**~~ **Done by 2026-11-02:** Home shows the scan of 2 November,
   partial (§0). A dormant seat with a figure has still not been measured live. History: rescanned
   2026-10-10: still stopped on "no usage data",
   correctly. Google returned rows for 5–7 Oct, but every date carries a `PARTIAL_DATA_AVAILABLE`
   warning for Gmail ("not available right now"), and a partly landed date is not data. The
   domain is five days old; retry in a few days. The same scan's raw evidence answered the
   timestamp question and found a real bug, fixed the same day: Google returns the Gmail
   interaction as `gmail:last_interaction_time` (an RFC 3339 `datetimeValue`), not the documented
   integer `gmail:timestamp_last_interaction`, which the mapper then never saw
   (`progress.md`, 2026-10-10 "first live Reports answer"). Optional: one or two unused trial
   users, so the demo shows a dormant seat with a figure; remove them before the Workspace trial
   bills on **19 Oct**.
2. **Google's verification: APPROVED, seen 2026-11-05 (§0).** History: submitted 2026-11-02, under review. Verification Center: "Your app's
   data access is under review". Approval removes the unverified-app warning and the 100-user cap.
   Video, unlisted, on the owner's ViralMint channel because `admin@` has no YouTube channel:
   https://www.youtube.com/watch?v=VIDEO_ID_REMOVED. What it shows and leaves out is in `OAUTH-VERIFICATION.md`.
   **Next:** watch `owner@example.com` and `contact@workspaceradar.com` for Google's reply. It
   may ask to see a real suspension: that needs a test user at least 30 days old (the lowest
   threshold), so early December at the earliest if one is added now, and a scan with complete
   usage reports, since the proposal needs a HIGH-confidence finding and scans so far are partial
   (`OAUTH-VERIFICATION.md`). After approval: the
   Marketplace listing (item 3), and the Workspace subscription decision.
3. **The Marketplace listing: LIVE since 2026-11-10** (https://workspace.google.com/marketplace/app/workspaceradar/914438602226). Done.
4. **Billing: one switch left.** On or after 2026-11-15, run
   `BILLING_ENABLED=true LIGHTSAIL_HOST=203.0.113.10 ./infra/lightsail/sync-billing.sh`, and empty
   `BILLING_PREVIEW_CUSTOMER_IDS` if it is no longer wanted. Until then only the owner's domain can buy.
   **Done 2026-11-02:** the live products, prices, customer portal, webhook and business details
   (spec §10, IDs also in Secrets Manager as `STRIPE_LIVE_CATALOG`); the key, webhook secret and
   preview list stored by the owner with `infra/lightsail/set-stripe-live.sh`; one real EUR 5 checkout
   on the owner's domain, refunded, and the subscription cancelled from the portal (it ends
   2026-12-02, no further charge; the domain then drops to free).
   **Found by that test:** the portal cancels by setting `cancel_at` and leaves `cancel_at_period_end`
   false, so the app said "Renews on" for a cancelled subscription. Fixed in `StripeSdkGateway`.
   Sessions live in Postgres (Spring Session JDBC, V26), so a deploy no longer signs admins out.
5. ~~**SES** and switching the agent on.~~ **Done 2026-10-31.** The `workspaceradar.com` identity
   in SES `eu-west-1` is verified (Easy DKIM; the three `_domainkey` CNAMEs went into the Route 53
   zone `Z0EXAMPLEHOSTEDZONE0` with the owner's permission, change batch
   `infra/lightsail/ses-dkim-workspaceradar.json`), and AWS moved the account out of the sandbox
   the same hour (50,000 emails a day). The IAM user `workspaceradar-agent`
   is scoped to `ses:SendEmail` on the domain identity. The owner ran
   `LIGHTSAIL_HOST=203.0.113.10 ./infra/lightsail/turn-on-agent.sh` (link key and the user's
   access key into Secrets Manager, then `.env` and a restart): **the agent is LIVE**
   (`AGENT_ENABLED=true`, name Radar, sender `radar@workspaceradar.com`; secrets in sync; Home
   shows the agent panel with a REVIEW proposal; the sample briefing arrived; the weekly briefing
   routine is on for `admin@workspaceradar.com`). **Actions on the same evening**
   (`turn-on-agent.sh --actions`): Settings shows "Approved actions: on", and the incremental grant
   of `admin.directory.user` was made live from the Settings link (Google's "additional access"
   screen listed the one new scope; back on Settings: "Permission granted", "Permission to suspend
   users: granted"). Not yet done: a real Google write (item 6; the first live action needs a seat
   the agent would propose for, and the owner chose not to add a paid test user yet). The
   **contact form** stays off: SES is ready, but it needs `CONTACT_ENABLED=true` and
   `CONTACT_FORWARD_TO` in `.env` and a restart (`infra/lightsail/README.md`, "Common tasks"),
   which `turn-on-agent.sh` does not do.
6. **Turning on the agent and its actions (owner; spec §11, steps 1 and 2): done 2026-10-31,
   except the first live action.**
   - ~~**The agent's name**, **SES** (domain, sender, production access), **IAM**, **the `AGENT_*`
     variables**.~~ **Done 2026-10-31** (item 5): `AGENT_NAME=Radar`,
     `AGENT_FROM=radar@workspaceradar.com`, the IAM user `workspaceradar-agent`, `AGENT_LINK_KEY`
     in Secrets Manager and `.env`, `AGENT_ENABLED=true`.
   - **Bedrock zero data retention**, only if `AI_ENABLED=true` is wanted (README, "Deploying AI
     insights"); not done, AI stays off. The briefing's model input has no names
     (`BriefingPrivacyTest`); ZDR is a hard precondition for step 4 (conversation), where names
     reach a prompt. The agent user's policy would also need `bedrock-mantle:CreateInference`.
   - **Legal:** the privacy policy and terms describe the agent's emails and records since
     2026-10-28. On 2026-10-31 the privacy policy (scope table, retention row), terms §1, support
     and the DPA were reworded for step 2: they state the approval promise, the write scope, the
     logging and the 365-day retention, true with actions off and on. Not lawyer-reviewed (the
     owner decided on 2026-10-31 there will be no lawyer review). **Done 2026-10-31 (late):** the
     DPA's Annex 1 lists the agent's records, `action_evidence` and the agent's emails, Annex 2 the
     change-only-on-approval measure, Annex 3 SES as a service of the existing AWS sub-processor;
     terms §4 lists approved actions as paid (`docs/legal/README.md`).
   - **Approved actions (step 2, `AGENT_ACTIONS_ENABLED`, 2026-10-31):**
     - ~~*Merge and deploy.*~~ **Done 2026-10-31:** 84986d6 (Deploy run 41206418475, V27–V29
       applied), then the follow-ups c5b2f45 (run 41214795442).
     - ~~*Rule 1 check first:* confirm that Google files `admin.directory.user` as sensitive, not
       restricted.~~ **Done 2026-10-31:** the console's Data access page sorts it under "Your
       sensitive scopes"; the restricted list stays empty. No budget decision.
     - ~~*The consent screen:* add `https://www.googleapis.com/auth/admin.directory.user`.~~ **Done
       2026-10-31** in project `workspaceradar`, with the justification for all five sensitive
       scopes saved on the same page ("Data access changes saved").
     - ~~*The verification submission.*~~ **Submitted 2026-11-02** (item 2). The video shows the
       incremental consent from Settings, not from an approved suspension: nothing on the domain
       can be proposed yet. The scopes asked at connect are unchanged.
     - ~~*The open-data repo* mirrors `llms.txt`.~~ **Corrected 2026-10-31:** it never did; the
       "read-only" claim lived in the llms-txt-hub listing,
       reworded to the approval promise the same day (a8446c7).
     - ~~*Then* `AGENT_ACTIONS_ENABLED=true`.~~ **Done 2026-10-31** (`turn-on-agent.sh --actions`),
       before the demo video; the incremental grant was made live and stored (item 5). For the
       video on 2026-11-02 the grant was revoked and granted again on camera; it is stored.
     - *The first live action:* on the owner's own domain, against a test user. Check the `action_evidence` row and the Activity
       Actions tab, then undo it. **Not done:** the domain has no test user yet.
7. ~~Next release: contract migration dropping `tenant.digest_recipient` / `tenant.digest_opted_in_at`.~~
   **Done 2026-10-31:** V27 (`-- contract-migration:`) drops both; d7f2d95 was live and read
   neither, so `deploy.sh`'s rollback image is safe against the new schema.

## 2. Needs the owner (nothing here is code)

- **Gmail for business guide pair, 2026-11-10** (branch `guide-gmail-for-business`, not merged or deployed):
  `/gmail-for-business-pricing` and `/de/gmail-business-kosten`, for 16 Gmail-pricing queries that reached
  only the pricing guide (107 impressions, positions 70 to 92, `docs/SEO-KEYWORDS.md`). Re-check those
  queries two to three weeks after it is deployed.
- **Search Console review 2026-11-03** (`docs/SEO-REVIEW-2026-11-03.md`): 1,746 impressions and 5 clicks
  in the first month, impressions 3.6× between the two halves, average position 57 → 33. It added the
  Archived User guide pair, worked team-cost examples and a Gmail-for-business section on the pricing
  pages, and retitled the DE licence-management page. Owner decisions left in its §5: GBP/USD price
  rows (a person must read Google's UK/US pages), an Archived User price from the owner's own Admin
  console, a Dutch page. Re-check the queries it names in two to three weeks.
- **Bing, checked 2026-11-03 in Bing Webmaster Tools** (`docs/SEO-REVIEW-2026-11-03.md` §7): still
  zero indexed URLs after 18 days, 1 impression. Its URL Inspection showed why: Bing renders the
  JavaScript, obeys robots.txt for the page's own requests, and `Disallow: /api/` made the session
  call fail, so the start page it rendered was the "can't reach the service" alert with no H1.
  Fixed the same evening twice over: `Allow: /api/v1/session` (pinned by `frontend/src/robots.test.ts`),
  and `App` now renders Connect at once for a browser not marked signed in (`wr_app`) and keeps it
  however the session call fails, so the rendered start page no longer depends on that call;
  all 16 URLs submitted by hand, sitemap resubmitted. Re-check in a week:
  Site Explorer should list pages, and the Live URL test of `/` should report no missing H1.
- **SEO/GEO, from the audit of 2026-10-16** (`docs/SEO-GEO-AUDIT-2026-10-16.md`), checked 2026-11-02:
  Bing Webmaster Tools is set up (sitemap accepted; IndexNow pinged on every deploy). `/microsoft-365-license-optimization` is indexed by
  Google; indexing of `/support` was requested on 2026-11-02. Still open: the remaining free
  directory profiles (AlternativeTo is queued; Capterra/GetApp, Crunchbase not started). Findly and
  SaaSHub are live and in `sameAs` (seven entries, both copies, pinned by `GuideTest` to
  `frontend/index.html`). Everything on-site from that audit shipped the same day.
- **Off-site copy is out of date (owner, needs each site's login):** the SaaSHub and Findly listings
  still say the app is read-only and never changes a licence, untrue since approved actions went
  live. The Wikidata description is fine.

- Keep `LR_TOKEN_KEY` from Secrets Manager in a password manager, if not done yet.
- ~~ICANN's domain verification.~~ **Done:** reachability status DONE, domain active, auto-renewing
  to 2027-10-05 (checked 2026-11-02).
- ~~Google's Cloud data processing terms.~~ **Done:** accepted by `admin@workspaceradar.com` on
  2026-10-05, per the Admin console.
- The seeded prices **checked against a real invoice**: Business Starter Flexible matches (the Admin
  console's ledger charged EUR 3.39 for 13 days of October and 0.54 for 2 of November, so 8.10 a
  month; checked 2026-11-02, the ledger and not the PDF invoice, so VAT treatment is unchecked).
  Annual rates and Standard and Plus are unchecked: the domain has neither.
- A trademark search for "WorkspaceRadar": TMview shows no marks containing `WorkspaceRadar` or
  `Workspace Radar` (2026-11-02). That is not clearance: exact-text only, no similar marks, and no
  separate USPTO search.
- How long contact messages are kept (the legal pages are not lawyer-reviewed, and will not be:
  the owner's decision of 2026-10-31).
- Whether to turn on AI insights. If yes: zero data retention, then `AI_ENABLED=true`
  (README, "Deploying AI insights"), then the live checks in §3.
- Dependabot: the backend and frontend minor/patch groups were merged and deployed on
  2026-10-10 (Kotlin 2.0 → 2.4 needs `-Xannotation-default-target=first-only`, see
  `build.gradle.kts`). Nine major upgrades stay open (Spring Boot 4, Postgres 18, TypeScript 7,
  Gradle 9, Node 26, Java 25, Mockito-Kotlin 6, MockWebServer 5, @types/node 26); take them one
  at a time, not in a release rush.

## 3. Never verified live

- **Bedrock** has never been called. Once AI is on: one real call from `eu-west-1` returning
  `writtenBy: AI`; account retention mode `none` accepted for Opus 5; the forced-tool response
  shape (`stop_reason` is `tool_use`, the input parses); credential lookup within the 8 s timeout
  (mainly matters after a move back to ECS; Lightsail uses static keys).
- ~~**SES** has never sent a message.~~ **Sent 2026-10-31:** the agent's sample briefing arrived
  at the owner's domain. The contact form has never sent one (it is off).
- ~~**A completed scan** against real Google.~~ **Done by 2026-11-02**, partial (§0). A dormant seat
  with a figure has not been measured live.
- **The hygiene extras (2026-11-20, spec §10), before deploy:** (1) the three strength parameters for the owner's admin and
  `is_2sv_protected` against `is_2sv_enrolled`; (2) `login_success` carrying `login_challenge_method` as `multiValue` or
  `value`, and which value a phone code gives; (3) `users.get` with `fields=id,recoveryEmail,recoveryPhone` returning the keys
  when set and omitting them when not (presence only; nobody copies the reply); (4) the real shape of `accounts:authorized_apps`
  and the band parameters' presence; (5) the Lightsail resolver's answers for `workspaceradar.com` against a public lookup;
  (6) whether `account_*` warnings name the user in `affected_email_address` or `actor.email`.
- **A real Google write.** The step 2 writes (`DELETE` and `POST` on `apps/licensing/v1`, `PUT` of
  `suspended` on the Directory API) and the two precondition reads have run only against
  MockWebServer contract tests (§1 item 6). The incremental consent round trip (`/oauth2/grant`)
  did run live on 2026-10-31 on the owner's tenant, and the grant is stored. The fourth write, a data transfer
  (`transfers.insert`, 2026-11-21), has never run live: its scope is not on the consent screen yet (data transfer spec §11).
- ~~**Stripe**: nothing live yet.~~ **Done 2026-11-02:** a real checkout, webhook delivery, portal
  cancellation and refund ran live on the owner's domain (§1 item 4). Not yet seen live: a renewal, a
  failed payment, a tier change at renewal, and a customer other than the owner.

Known and accepted: the History screen's never-used line appears only once a second scan exists
(the dashboard brief shows the same seats from the first scan).

## 4. Optional code backlog

The deferred AI-insights minors (triaged 2026-09-27) were all closed on 2026-10-10: the missing
tests added, the tidiness items fixed, migration V19 (an index for the never-used lookup), and
the frontend lint warnings cleared (`progress.md`, 2026-10-10). Nothing code-side is open.

**Agent step 2, follow-ups (2026-10-31)**
- The renewal countdown's and the monthly statement's own bodies (the API still lists only
  `WEEKLY_BRIEFING` and `CHANGES`).
- Auto-enabling the weekly briefing on upgrade to Paid (ruling #16 of step 1).
- The briefing's "what I did" line: Done recently on Home is the only place actions are summarised.
- Signed approval links and reply-by-email (step 3); the conversation (step 4).
- No rescan after an action (quota): a finding stays until the next scan resolves it.
- The sweep interval `AGENT_ACTION_SWEEP_INTERVAL_MS` is not passed through the compose file;
  add it there if it ever needs changing.

**Agent step 1, known and accepted (2026-10-28)**
- The `Message-ID` is stored on every `agent_message`; SES overwrites it, so 3a records `sent_message_id` and 3b matches replies by a Reply-To token.
- (Step 1 note, out of date: the renewal countdown is offered since 2026-11-05, `AgentController.SUPPORTED_ROUTINES`; the monthly statement is not.) The API once listed
  and switched only `WEEKLY_BRIEFING` and `CHANGES`, since
  both would send the weekly briefing's body under another name. The scheduler's code for them
  stays; their own bodies are step 2.
- Routines stay off until the admin switches one on (ruling #16); auto-enabling the weekly
  briefing on upgrade to Paid is step 2.
- Names in email default to off. German (`LANGUAGE`) and quiet hours are not built.
- ~~The "read-only" wording ("today the app only reads") in the FAQ, JSON-LD, meta descriptions,
  `llms.txt`, the guides and the legal pages.~~ **Done 2026-10-31** with step 2: every such claim
  now states the approval promise, true with actions off and on (including the DPA and
  `docs/legal/support.md`); the llms-txt-hub listing that called the app read-only is reworded too
  (§1 item 6).
- A local dev database migrated before the V26→V25 rename (Task 10) needs a reset
  (`docker compose down -v` in the repo root, then start again).
- Background briefing generation (Bedrock) shares the scan executor; a dedicated single thread
  may be worth it once AI wording is on.
- "New admin role" and "started forwarding" are judged against the previous finished scan only:
  after a scan that could not read the hygiene report or the forwarding log, the next one claims
  nothing as new (it has nothing to compare with), even where an older scan could have answered.

**Behaviour to watch once Bedrock is live, not fix now**
- AI wording like "no one" or "two-factor" is rejected as a number word, and the brief falls
  back to the template. Watch the rejection rate.

---

## 5. The API findings — read this before touching the code

These came from primary sources at design time (2026-09-21). They are the reason the design looks
the way it does. Do not re-research them; do not design around them from memory.

### 5.1 No Google API exposes what a customer pays

`licenseAssignments` returns `userId`, `productId`, `skuId`, `skuName`, `productName`.
**There is no price field.** The Reseller API `subscriptions.get` *does* return plan type,
seat count and `isCommitmentPlan` — but requires **reseller** credentials. A direct customer
cannot call it against their own domain.

→ Pricing is split: SKU-per-seat and dormancy are **measured**; price is **supplied** from a
maintained list-price table with an admin override. Every figure carries a provenance tag:
`MEASURED` / `LIST_PRICE_ESTIMATE` / `ADMIN_DECLARED`.

→ Same wall means **plan type is admin-declared**, not discoverable.

### 5.2 Activity data is laggy, bounded and windowed

- **Lag:** Accounts report 1–5 days · Gmail/Drive/Calendar 1–3 days · Login events near real time
- **Retention:** ~6 months (the documented 450-day query window is misleading — the data is not there)
- **Window:** `gmail:timestamp_last_interaction` and siblings report interaction only within the
  **preceding 30 days**

→ The freshest usable usage date is roughly `today − 5`, **never `today`**. A scan that asks for
yesterday gets an empty response. **This is the single most likely way a scan silently
reports every seat as dormant** — the spec spends a dedicated guard test on it.

→ A threshold longer than 30 days requires **sampling several report dates** (`S`, `S−30`,
`S−60`…). This sampling is the actual mechanism of the differentiator.

→ ~180 days is the practical maximum threshold.

### 5.3 Sources

- [Licensing API reference](https://developers.google.com/workspace/admin/licensing/reference/rest) ·
  [LicenseAssignment fields](https://googleapis.dev/java/google-api-services-licensing/latest/com/google/api/services/licensing/model/LicenseAssignment.html)
- [Reseller subscriptions.get](https://developers.google.com/workspace/admin/reseller/reference/rest/v1/subscriptions/get)
- [Reports data retention & lag times](https://knowledge.workspace.google.com/admin/reports/data-retention-and-lag-times)
- [Users Usage Report guide](https://developers.google.com/admin-sdk/reports/v1/guides/manage-usage-users) ·
  [Gmail usage parameters](https://developers.google.com/admin-sdk/reports/v1/reference/usage-ref-appendix-a/users-gmail)

---

## 6. What is in the repo

| Path | What it is |
|---|---|
| `CLAUDE.md` | The product contract and rules. |
| `docs/IDEA.md` | The original research record. |
| `docs/superpowers/specs/` | Designs: the V1 (`2026-09-21-licence-reclamation-design.md`), AI insights Phase 1, savings report PDF, change digest email (deleted), billing, and the agent (`2026-10-28-workspace-agent-design.md`). |
| `docs/FEATURES.md` | What is built, feature by feature, with the deliberate limits. Code comments cite its feature numbers. |
| `docs/decisions/` | Rulings from the backend and frontend batches, and the scan-history retention decision. **Read these before changing a guard or a copy string**: several guards look wrong until you read why. |
| `docs/DATA-INVENTORY.md` | What is stored, where, for how long and why: the factual basis of the privacy policy. |
| `docs/legal/` | Privacy policy, terms, support page, DPA and Impressum, served by the app. Operator details in `operator.properties`. |
| `docs/GOOGLE-SETUP.md` | Google Cloud, consent screen and Marketplace SDK setup. |
| `docs/OAUTH-VERIFICATION.md` | Scope justifications and the demo video script for Google's verification. |
| `docs/SEO-KEYWORDS.md` | Keyword research, the domain decision and the content plan. |
| `docs/progress.md` | Dated history of each day's work. |
| `README.md` | How to run it, the environment variables, the scheduled sweeps, the known gaps, and the expand/contract rule for migrations. |
| `Dockerfile`, `docker-compose.yml` | The production image (base images from ECR Public); local Postgres. |
| `infra/lightsail/` | **The live hosting**: compose file, `Caddyfile`, setup and deploy scripts, and the runbook. |
| `infra/aws/` | The ECS Fargate + RDS CloudFormation, kept for a move back; `bootstrap.yaml` (GitHub OIDC, roles, ECR) is still deployed. |
| `.github/` | CI (backend, frontend, infrastructure, image), the Deploy workflow (Lightsail over SSH), Dependabot. |
| `backend/` | Kotlin + Spring Boot, Flyway migrations V1–V29, JaCoCo gate at 0.80 lines. |
| `frontend/` | React + TypeScript + Vite + MUI, Vitest coverage gate at 80 on four metrics. |

## 7. Environment facts

- GitHub Actions: the owner raised the budget on 2026-10-10; before that, jobs were refused once a month's included minutes ran out.
- AWS account **`123456789012`**, shared with other products (ViralMint, another project,
  another project; their stacks are in `us-east-1` and `eu-central-1`). The local CLI runs as the
  IAM user `local-admin-user`; its default region is `us-east-1`, so pass `--region eu-west-1`.
- AI: Bedrock, Claude Opus 5, in `eu-west-1`
  ([spec](superpowers/specs/2026-09-27-ai-insights-phase1-design.md)).
- Google Workspace on `workspaceradar.com`: Business Starter trial (billing from 19 Oct),
  `admin@` super admin, `contact@` alias; MX, SPF, DKIM and DMARC in Route 53.
- Toolchain: JDK 21, Kotlin 2.0.21, Gradle 8.10, Node + Vite 8 / Vitest 5, Postgres via
  `docker-compose.yml`. Backend tests need Docker running (Testcontainers); if a backend build
  fails dramatically, check the Docker daemon before debugging the test.
- Both coverage gates fail the build below 80%; do not lower them to make a build pass.
