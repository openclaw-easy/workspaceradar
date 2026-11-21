# WorkspaceRadar as an agent: design

**Date:** 2026-10-28 · **Status:** design approved in chat section by section (2026-10-28);
written spec awaiting the owner's review. Steps 1 and 2 are built and live since 2026-10-31; step 3 is redesigned in `2026-11-07-agent-step3-design.md`.

This spec reshapes the product. It supersedes the framing of
[`2026-09-21-licence-reclamation-design.md`](2026-09-21-licence-reclamation-design.md) (the
engines and schema it describes stay) and extends
[`2026-09-27-ai-insights-phase1-design.md`](2026-09-27-ai-insights-phase1-design.md) (its
principle stays) and [`2026-09-28-change-digest-email-design.md`](2026-09-28-change-digest-email-design.md)
(its outbox is generalised, its digest becomes one routine). `CLAUDE.md` is rewritten when
step 1 ships (§11).

---

## 1. Why

WorkspaceRadar today is a reporting tool: an admin connects, reads tables, and leaves. The
owner's direction (2026-10-28): the product becomes an **AI agent for the Google Workspace
admin**, in the mould of Town (town.com), whose users each get a personal agent that "learns how
you work, then gets to work": scheduled routines that arrive by email, actions it proposes and
executes once approved, and a conversation instead of a dashboard.

What Town does that we take: routines on a schedule, a briefing in the inbox, "asks before
anything important goes out", a persona, reply-by-email. What Town does that we cannot and do
not: read the admin's mail, calendar or files (restricted scopes, CASA cost; CLAUDE.md §3).
Our agent's world is what the sensitive, free-review Admin SDK scopes expose: users, licences,
usage activity, security hygiene, forwarding, storage, plus the prices and dates the admin
declares.

**Decisions taken with the owner on 2026-10-28, in order:**

| # | Decision | Chosen |
|---|---|---|
| 1 | Agent core | Routines by email first, then a conversation |
| 2 | Scope of the agent's job | The admin's whole routine job (licences, joiners and leavers, suspended-still-licensed, 2SV, admin roles, third-party apps, outside forwarding, storage), with cost attached wherever it applies |
| 3 | Autonomy | Propose, then act on the admin's explicit approval of that specific change; never without |
| 4 | Spend | AWS Bedrock and Amazon SES both on, pay-per-use |
| 5 | Return channel | Reply to the agent's email (SES inbound) and in-app; signed links as the fallback |
| 6 | Persona | One fixed agent name for the product, with its own sender address |
| 7 | Pricing | Unchanged (EUR 5 / 15 a month by size): the agent is the paid tier, the one-off number stays free |
| 8 | Approach | A deterministic agent layer; the model writes words and holds the conversation |

**Principle, carried over and extended: code computes, code decides, the model explains and
converses.** Every figure, verdict, finding and proposal comes from deterministic code. A model
writes wording around facts already computed, classifies replies, and answers questions from
tool results. Its output is validated before anyone sees it, and it can execute nothing.

---

## 2. The agent model

Five concepts. The scan pipeline is unchanged and is the agent's senses.

### 2.1 Finding

What the agent knows. Produced after every finished scan by one producer per existing feature,
from stored results only, in a post-scan hook next to the digest hook in `ScanOrchestrator`.

| Field | Meaning |
|---|---|
| `kind` | one of the kinds below |
| `subject_type`, `subject_id` | `SEAT` (a `seat.id`) or `DOMAIN` |
| `key` | stable identity of the situation (`kind` + subject + SKU where relevant), so one situation is one finding across scans |
| `monthly_minor`, `currency`, `provenance` | the figure and its tag (`MEASURED` / `LIST_PRICE_ESTIMATE` / `ADMIN_DECLARED`), null when unpriced |
| `confidence` | `HIGH` / `DEGRADED`, from the underlying verdict |
| `first_seen_at`, `last_seen_at`, `last_scan_job_id` | when and by which scan |
| `resolved_at`, `resolved_by_scan_job_id` | set by code when a later finished scan no longer shows it |
| `admin_state` | `OPEN` / `SNOOZED` (`snoozed_until`) / `IGNORED` (`ignore_reason`) |
| `details jsonb` | kind-specific facts (days inactive, the determining signal, the outside domain, the role name) |

Kinds and their producers (all exist today as features; the producer is a thin pure function
over each feature's stored rows):

| Kind | Source feature | Figure |
|---|---|---|
| `DORMANT_SEAT` | dormancy verdict `DORMANT`, not suspended | the seat's `savings_line` |
| `SUSPENDED_STILL_LICENSED` | dormancy verdict `DORMANT`, suspended | same |
| `NEVER_USED_LICENCE` | `NeverUsedDetector` | priced licence cost |
| `AT_RISK_BEFORE_RENEWAL` | `AtRiskProjector` with `beforeRenewal` | projection, flagged as such |
| `UNUSED_AI_ADDON` | `ai_seat` `NO_ACTIVITY_IN_APPS` | add-on cost where declared |
| `UNASSIGNED_SEAT` | paid-but-unassigned (feature 13) | per-seat price |
| `SHARED_MAILBOX_ON_PAID_SEAT` | feature 16 | the seat's price |
| `EDITION_OVERSIZED` | edition fit (feature 15), domain-level | the per-seat difference × seats |
| `MAIL_FORWARDED_OUTSIDE` | feature 14 | none |
| `NO_2SV` | hygiene | none |
| `ADMIN_ROLE` | hygiene `is_admin` | none |
| `THIRD_PARTY_APP` | hygiene | none |
| `NEW_USER` | seat present in this scan, absent in the previous finished one | none |
| `USER_GONE` | the reverse | the licence value that stopped being billed, if any |

Rules:
- A finding is resolved by code only. The model never creates, resolves or changes a finding.
- `UNKNOWN` verdicts and unpriced seats produce findings only where the kind is not about
  money (`NO_2SV` etc.); a `DORMANT_SEAT` finding on an unpriced seat is kept with a null
  figure and shown, never summed.
- A `DEGRADED` finding is listed but never proposed on (§4.2).
- Ignored findings never reappear in any message. Snoozed ones reappear after the date.
- `NEW_USER` / `USER_GONE` need two finished scans; the first scan of a tenant produces neither.

### 2.2 Proposal

What the agent wants to do. Created by code rules (§4.2) over one or more findings.

| Field | Meaning |
|---|---|
| `kind` | `RELEASE_LICENCE`, `SUSPEND_USER`, `UNSUSPEND_USER`, `REASSIGN_LICENCE` (the undo), `REVIEW` |
| `finding_ids` | the findings it acts on |
| `subject_type`, `subject_id`, `sku_id` | what it touches |
| `monthly_minor`, `currency`, `provenance`, `realisable` | the figure and whether it is realisable `NOW`, `AT_RENEWAL` or `NONE` |
| `explanation` | the template sentence (never the model's) |
| `state` | `PROPOSED` → `APPROVED` → `EXECUTED` / `FAILED` / `SKIPPED_CHANGED`; or `DECLINED` / `EXPIRED` |
| `created_at`, `expires_at` (14 days), `decided_at`, `decided_by`, `decided_via` (`APP` / `EMAIL_REPLY` / `SIGNED_LINK`), `decline_reason` |
| `review_url` | for `REVIEW`: the Admin console page |
| `done_declared_at` | for `REVIEW`: the admin's "I did this" |

A proposal is unique per open (`kind`, subject, SKU): the rule engine never creates a second
while one is `PROPOSED` or `APPROVED`. A declined proposal is not re-proposed for 90 days;
declining with "never" writes an ignore preference instead.

### 2.3 Action

What the agent did. One Google write per row.

| Field | Meaning |
|---|---|
| `proposal_id` | the approval it rests on |
| `endpoint`, `verb`, `request jsonb`, `response_status`, `response jsonb` | the call, verbatim |
| `outcome` | `DONE` / `FAILED` / `UNKNOWN_OUTCOME` / `SKIPPED_CHANGED` |
| `started_at`, `finished_at` | |

Stored in `action_evidence`, kept 365 days, shown on the seat and in the Activity view. Rule 9
extends to actions: every change traces to its approval and to Google's answer.

### 2.4 Routine and Message

A routine is a named schedule per tenant; a message is one delivery.

| Routine | Default | When | Content |
|---|---|---|---|
| `WEEKLY_BRIEFING` | on at the first paid subscription (2026-11-07 spec §1.1); one free sample after the first scan | Monday 07:00 in the tenant's zone | §3.1 |
| `RENEWAL_COUNTDOWN` | on when a renewal date is declared | 90, 30, 16 days before renewal (`RoutineClock.kt:22`) | the renewal planner's ordered list, one bulk release proposal |
| `CHANGES` | on for paid tenants | after a scheduled scan that produced a new finding or resolved one; suppressed within 2 days of a weekly briefing | the diff |
| `MONTHLY_SAVINGS_STATEMENT` | off | the 1st, 07:00 | banked savings, PDF attached |

`agent_message` generalises `digest_outbox`: `routine_kind`, `channel` (`EMAIL`), `recipient`,
`message_id` (RFC 5322, ours), `facts jsonb` frozen at queue time, `rendered_text`,
`rendered_html`, `proposal_ids`, delivery state (`created_at`, `last_attempt_at`, `attempts`,
`sent_at`, `last_error`, `provider_message_id`). Same at-least-once sender, same claim-with-skip-
locked, same back-off and unsubscribe headers as the digest. `digest_outbox` and the two digest
columns on `tenant` are migrated into it and dropped (expand-only: new tables first, the
drop in a later release).

Tenant zone: a new `tenant.time_zone` (IANA). Our scopes do not expose the customer's
locale, so the admin sets it in Settings; until then `BusinessCalendar`'s zone (`Europe/Berlin`)
applies.

### 2.5 Preference

What the agent has learned, explicitly. A small table, every row visible and deletable in
Settings: `IGNORE_SEAT`, `IGNORE_OU`, `IGNORE_KIND` (the three built kinds, `PreferenceKind`).
**Not built:** `SNOOZE` (a date on the proposal instead), `QUIET_HOURS`, `LANGUAGE` (`en` / `de`).
`NAMES_IN_EMAIL` (§3.7) is a tenant setting, not a preference row. Each row has `created_at`, `created_via`, and
the reason the admin gave.
No model memory exists. Nothing about a person leaves the tenant through a preference.

---

## 3. Routines in detail

### 3.1 The weekly briefing

*Superseded in part by `2026-11-07-agent-step3-design.md` (§1: what I did, quiet week, upgrade).*

Four parts in a fixed order; an empty part is omitted.

1. **The number.** "You're paying EUR 54 a month for 4 seats nobody has used in 90 days", then
   the realisability qualifier exactly as the dashboard states it: this month on `FLEXIBLE`;
   at renewal, with the date, on `ANNUAL_COMMITMENT`; both, qualified, on `UNKNOWN`. Same source
   as the dashboard (`SavingsReader`), same `atRenewalQualifier` copy.
2. **What changed since last week.** New dormant, returned to activity, licences released, new
   users, users gone, new admin roles, new outside forwarding. Counts and figures from the
   finding table's diff between the two briefings' scans, not from the model.
3. **What I propose.** Up to five open proposals, biggest figure first, each with the figure and
   the template sentence. How a proposal is identified depends on the tenant's
   `names_in_email` setting (§3.7): with it off, the seat is described without its address
   ("1 Business Standard seat, no activity for 94 days") and the only button is *Review in the
   app*; with it on, the line names the seat and carries *Approve* and *Not this one* (§3.4),
   then "or just reply to this email".
4. **Watch list.** At-risk before renewal, never-used licences still in their grace period, 2SV
   gaps, admin-role count. One line each, with the countdown where one exists.

Facts are serialised as a `BriefingFacts` JSON (counts, figures, kinds, dates, plan, currency,
and seat addresses only where §3.7 allows them in the rendered text; **the model never
receives them**), rendered by a template that ships complete as the fallback.
With `ai.enabled`, one model call rewrites the headline and each part's lead sentence under
the existing `BriefValidator` rules (no figure absent from the facts, no "now" on an annual
plan, no names, no number words, no yearly wording, the unpriced count mentioned). A rejected
rewrite means the template goes out. One call per message: cost scales with tenants, not seats.

### 3.2 Other routines

- `RENEWAL_COUNTDOWN` reuses `RenewalPlanController`'s ordering. Its bulk proposal lists every
  seat it covers; approving it creates one `RELEASE_LICENCE` proposal per seat, all `APPROVED`,
  executed one by one (§4.3).
- `CHANGES` replaces the digest, with the digest's trigger conditions (scheduled scan,
  `COMPLETE` or `PARTIAL`, threshold unchanged) plus: at least one finding created or resolved
  by this scan.
- `MONTHLY_SAVINGS_STATEMENT` renders `BankedSavingsCalculator`'s result and attaches the
  existing savings report PDF.

### 3.3 Sending

Sender: `Radar <radar@workspaceradar.com>`, name fixed in `copy.ts` and the backend's
`AgentPersona` constant (one place each, pinned equal by a test as the landing copy is). The
name is "Radar" (chosen by the owner); the spec's "the agent" means it.
Every message carries `Message-Id`, `List-Unsubscribe` and `List-Unsubscribe-Post`. Unsubscribe
turns every routine off for that recipient and is honoured before any send.

Recipient: the signed-in admin's OAuth email when they switch a routine on. Another address
(a finance contact) may be added and receives nothing until it confirms by signed link.

### 3.4 Signed links

*Superseded by `2026-11-07-agent-step3-design.md` §2 (a server-rendered confirm page, `/agent/a?t=`).*

Each button is a link signed like the unsubscribe token: HMAC-SHA256 over
`tenant | proposal | verb | expires`, key from the environment. `GET` renders a signed-out page
that shows the proposal (the named seat, figure, effect under the declared plan) and one
confirm button; `POST` with the token is the explicit click. Signed links exist only when
`names_in_email` is on (§3.7); otherwise buttons go to the app. Expired, already-decided or foreign tokens
say so and link to the app. A signed-in admin landing on the link is sent to the proposal
in-app instead. Links never execute on `GET`.

### 3.5 Inbound replies

*Superseded by `2026-11-07-agent-step3-design.md` §3 (step 3b, Reply-To token matching).*

SES receives mail for the agent's address in `eu-west-1`, stores it in an S3 bucket (SSE-S3,
7-day lifecycle), and the app polls the bucket every minute (`InboundMailPoller`, batch 20,
delete after processing, at-least-once). Matching:

1. `In-Reply-To` or `References` must name one of our `agent_message.message_id`s;
2. the `From` address must equal that message's `recipient`;
3. otherwise the mail is deleted unread and counted.

The quoted original is stripped; the admin's text (first 4,000 characters) and the message's
proposals (ids, kinds, subjects, figures) go to the model, which returns, by forced tool call,
one of `APPROVE` (proposal ids), `DECLINE` (ids, reason), `SNOOZE` (ids, days), `QUESTION`
(text), `UNCLEAR`. Post-processing is code: ids must be in the message; `APPROVE` and `DECLINE`
apply only to proposals still `PROPOSED`; anything partial or ambiguous becomes a reply asking
for a plain yes or no per proposal; `QUESTION` is answered by the conversation engine (§6)
when built, and until then by a reply pointing at the app. Executing from a reply still
requires the proposal to have been in the message replied to. The raw reply, the
classification and the outcome are kept 30 days on `agent_reply`.

### 3.6 Zero-friction guard

The first screen does not change. Nothing asks for an email address. The first email goes to
the OAuth address only after the admin switches a routine on, except the single free sample
briefing after the first finished scan, which carries the unsubscribe link and happens once per
tenant (`tenant.sample_briefing_sent_at`). The sample never names a seat.

### 3.7 Names in email: a per-tenant setting

The digest's rule was that no employee address leaves the app in an email. An approval,
though, must be of a named seat: nobody should approve "release 3 licences" blind. The two
cannot both hold in one email, so the tenant chooses, in Settings, default **off**:

- **off:** emails carry counts, figures and anonymous seat descriptions; every proposal button
  opens the app (`/p/{id}`, sign-in required), where the name is shown before confirm. Email
  replies can ask questions, snooze and decline, but an `APPROVE` in a reply is answered with
  a link to the app, never applied.
- **on:** emails name the seat on each proposal line; signed links (§3.4) and reply approvals
  (§3.5) work. Switching it on is recorded (`agent_preference`, `NAMES_IN_EMAIL`, who and when)
  and the privacy policy describes both modes.

`REVIEW` and domain-level proposals (`EDITION_OVERSIZED`, `NO_2SV` enforcement) carry no
person, so their links work in both modes.

---

## 4. Proposals and actions

### 4.1 Catalogue (V1)

| Kind | Google call | Scope | Effect on money |
|---|---|---|---|
| `RELEASE_LICENCE` | `DELETE licensing.googleapis.com/apps/licensing/v1/product/{p}/sku/{s}/user/{u}` | `apps.licensing`, already held | `FLEXIBLE`: bill drops next cycle. `ANNUAL_COMMITMENT`: seat stays paid until renewal, free for the next hire. `UNKNOWN`: both, qualified. The proposal says which. |
| `SUSPEND_USER` | `PUT admin.googleapis.com/admin/directory/v1/users/{id}` body `{"suspended": true}` | `admin.directory.user`, **new** | none; offered as the safe first step on dormant seats and on outside-forwarding findings |
| `UNSUSPEND_USER` | same, `false` | same | none; the undo |
| `REASSIGN_LICENCE` | `POST .../product/{p}/sku/{s}/user` body `{"userId": u}` | `apps.licensing` | the undo for a release, offered for 14 days |
| `REVIEW` | none | none | "do this in the Admin console": enforce 2SV, remove an admin role, transfer Drive, remove an outside forward, with the console deep link; closed by "I did this", confirmed by the next scan |

Drive transfer and password resets stay `REVIEW` in V1: more scopes, and no figure.

### 4.2 Eligibility (pure, `ProposalRules`)

A `RELEASE_LICENCE` or `SUSPEND_USER` proposal needs all of:
- a `DORMANT_SEAT` or `SUSPENDED_STILL_LICENSED` finding (`SUSPEND_USER` only on the former),
  `HIGH` confidence, on the newest finished scan;
- `admin_state = OPEN`, no matching ignore preference;
- the seat is not the signed-in admin, not any admin (`seat_hygiene.is_admin`), not a seat with
  any activity inside the window;
- for `RELEASE_LICENCE`: a priced licence (unpriced seats are listed, never proposed), and no
  open proposal of the same kind on the same (seat, SKU).

`REVIEW` proposals come from `NO_2SV` (domain-level, when enforcement is off), `ADMIN_ROLE`
(new since last scan), `MAIL_FORWARDED_OUTSIDE`, and `USER_GONE` ("check this person's Drive
ownership and forwarding in the console"; our scopes cannot see either, and the proposal says
so rather than claiming anything).

### 4.3 Execution (`ActionExecutor`, the only caller of the writer)

Before each call, under the tenant's advisory lock:
1. the proposal is `APPROVED` and not expired;
2. the newest finished scan started at most 8 days ago and still carries the finding;
3. a fresh read confirms the precondition: the licence is still assigned (`listLicenceAssignments`
   for that user) or the user is still unsuspended (`GET users/{id}`);
4. the credential has the scope the action needs; otherwise the incremental grant is
   requested first (§4.5) and the action waits.

A mismatch marks the action `SKIPPED_CHANGED` with the reason, and the admin is told. Calls run
one at a time per tenant, with the read path's retry policy on connection errors **but never
after the request may have left**: a timeout or 5xx after sending is `UNKNOWN_OUTCOME`, no
retry, and the next scan settles it from what the write changes, as that scan measured it (the
licence still assigned or not, the user suspended or not; rulings record 2026-10-31, 23; the Activity view says so).
Bulk approvals execute sequentially and stop on the first `FAILED`, leaving the rest `APPROVED`
for the admin to retry.

Rate: at most 50 actions per tenant per day; above that, `APPROVED` proposals wait and the
admin is told.

*(Amended 2026-11-21, [scheduled actions spec](2026-11-21-scheduled-actions-design.md) §3: an approval may carry a date. It is not
pending before its `due_at` (06:00 local), and the claim inserts four checks: past its 72-hour window → `SCHEDULE_MISSED`, a
changed plan or annual renewal date → `PLAN_CHANGED`, a lapsed paid plan → `NOT_PAID` (every approval but an undo), each held for
the admin. Each scan before the date judges a scheduled row with the claim's own skip rule, with no Google call.)*

### 4.4 Undo

`REASSIGN_LICENCE` is offered on an executed release for 14 days from the Activity view, as its
own proposal with its own approval. Suspension undoes by `UNSUSPEND_USER`. A failed undo is
reported, never retried silently. *(Amended 2026-11-02, ruling 41: a release is blocked only by a later
action on the same SKU; a suspension's undo closes for good once a later scan shows the seat
unsuspended; an undo is never held for a stale scan.)*

### 4.5 Scopes

The Connect screen requests exactly today's seven scopes. `admin.directory.user` is requested
**incrementally** (`include_granted_scopes=true`) the first time an admin approves a
`SUSPEND_USER` proposal: the app explains why on the way, Google asks for that one scope, the
proposal executes on return. Releasing licences never needs a new grant. Both sets go on the
verified app's scope list; `OAuthScopeTest` pins both (connect set unchanged; full set = connect
set + the directory write scope; still no restricted scope). The granted set is already stored
on `oauth_credential.granted_scopes` and is checked before any write.

### 4.6 The build guard, rewritten

`ArchitectureTest` keeps deny-by-default for every package except the new `google/write/`,
which holds `GoogleWorkspaceWriter` (three methods: `releaseLicence`, `reassignLicence`,
`setSuspended`) and `HttpGoogleWorkspaceWriter`. Two new tests:
- **allow-list:** inside `google/write/`, exactly the three endpoint path templates and verbs
  above appear, and nothing else mutating;
- **single caller:** `GoogleWorkspaceWriter` is referenced from `ActionExecutor` and the write
  package only.

The "no HTTP verb chosen at runtime" rule stays. `RecordingGoogleWorkspaceClient`'s pattern is
reused so every write is captured verbatim into `action_evidence`.

### 4.7 Rules rewritten

- **Rule 8** becomes: *We change nothing without the admin's explicit approval of that specific
  change, and every change is traceable to the approval and to Google's response.* Removing a
  licence is never the default and never automatic.
- Every other rule stays as written. Rule 1 (no restricted scope) and Rule 2 (activity, not
  last-login) are unchanged by this spec; the new write scope is sensitive, not restricted.
- The read-only wording in the digest, the Security screen, the Connect screen, the privacy
  policy and the KDoc of `GoogleWorkspaceClient` and `ArchitectureTest` changes to the new rule.

---

## 5. The app

### 5.1 Shell

react-router replaces the `view` state in `App.tsx`. Destinations: `/home`, `/people`,
`/security`, `/activity`, `/settings`, `/chat` (phase two), plus `/p/{proposalId}` (deep link
from email, redirects into `/home` with the card opened), `/a/{token}` (signed link page,
signed-out). Unauthenticated users see `Connect` for every path except `/a/{token}` and the
public pages. `?view=` is honoured for one release as a redirect, then dropped.

### 5.2 Home

1. **The agent's lead:** one paragraph, same facts and validator as the briefing, with the number
   and the provenance chip inline. The savings hero becomes this paragraph.
2. **Proposals:** cards with subject, figure, template sentence, *Approve*, *Not this one*, *Show
   evidence* (the existing drawer). Approving a release shows the plan effect before confirm.
   "Approve all releases" lists exactly what it covers. Approve, routines and chat sit behind the
   existing `PaidFeature` gate; free tenants see the cards.
3. **What changed** since the previous finished scan, each line opening `/people` filtered.
4. **Watch list** with countdowns.
5. **Scan status**, snapshot date, confidence, as today.

### 5.3 The rest

- **People:** `SeatTable` and `AiSeats` with finding chips, the per-seat *why*, and a *propose*
  menu per row (release, suspend) that creates a proposal; nothing executes from the table.
- **Security:** the hygiene facts plus `REVIEW` proposals with console links and "I did this".
- **Activity (new):** every message sent (with its rendered text) and every action (with its
  evidence and outcome), undo where available, 365 days.
- **Settings:** routines (on/off, recipient, confirm), names in email (§3.7, default off), time
  zone, quiet hours, the preference list, plus everything there today.
- **Connect:** same single action, same objection copy; the promise reads: watches, briefs and
  proposes; changes nothing without your approval; logs every change. `index.html` and
  `landing.test.tsx` follow.

### 5.4 Sessions

Spring Session JDBC (`V24__spring_session.sql` with Spring's PostgreSQL schema) replaces the
in-memory store; the `persistent` servlet setting and `SessionPersistenceTest` go. Deploys stop
signing admins out; approval links reach a signed-in admin in-app.

---

## 6. The conversation (phase two)

`/chat` and email `QUESTION` replies share one engine. The model has **read tools** scoped to
the tenant by the server: `findings`, `seats` (with filters), `seat_evidence`, `history`,
`proposals`, `prices_and_plan`, `settings`. It has two **write tools**: `draft_proposal`
(creates a `PROPOSED` row the admin still approves in the UI or by reply) and `set_preference`
(snooze or ignore, reason echoed back). It has no tool that executes anything.

Every figure in an answer must appear in a tool result from that turn; the validator replaces
any other figure with "see the dashboard". Names of people are now in a prompt for the first
time: Bedrock zero data retention is a precondition, the Security screen says so, and
`DATA-INVENTORY.md` lists it. Limits: 20 turns per tenant per day (paid), 8 seconds of tool
time per turn, conversations kept 30 days. Custom plain-language routines come after this, as
the model turning a sentence into a saved routine definition that the deterministic engine runs.

---

## 7. Model use, summarised

| Use | Input | Output | Validation | Per-person data |
|---|---|---|---|---|
| Briefing wording | `BriefingFacts` | headline and lead sentences | `BriefValidator` rules | none |
| Reply classification | admin's text, the message's proposals | forced tool call | ids ⊂ message, state checks, ambiguity → ask | the admin's own words only |
| Conversation | question, tool results | answer, optional draft proposal | figures ⊂ tool results | yes (names), ZDR required |

All calls through the existing `insight/` client (`AiConfig`: eu-west-1, Mantle endpoint, no
`global.` ids, `maxRetries(0)`, 8 s). The SDK stays confined to `insight/` by `ArchitectureTest`.

---

## 8. Data (migrations, expand-only)

*Superseded in part by `2026-11-07-agent-step3-design.md` §8 (V38 for 3a).*

- `V24__spring_session.sql`
- `V25__agent_core.sql`: `agent_finding`, `agent_proposal`, `agent_preference`, `agent_routine`,
  `agent_message`, `action_evidence`, `tenant.time_zone`, `tenant.sample_briefing_sent_at`
- a later migration (V26 is taken): `agent_reply`
- later: drop `digest_outbox`, `tenant.digest_recipient`, `tenant.digest_opted_in_at` once
  nothing reads them

Every table is tenant-scoped with the V9 composite-FK rule and an indexed `tenant_id`.
Retention: findings resolved more than 365 days ago, messages and replies older than 30 days
(messages keep a row without the rendered body for the Activity view, 365 days), proposals
decided more than 365 days ago.

---

## 9. Configuration

`AGENT_ENABLED` (default false) gates the post-scan producer, the routine scheduler, the
senders, the poller and the UI's agent surfaces; off, the app behaves as today. Sub-flags:
`AGENT_ACTIONS_ENABLED` (step 2), `AGENT_INBOUND_ENABLED` (step 3), `AGENT_CHAT_ENABLED` (step
4). `AI_ENABLED`, `AWS_REGION=eu-west-1`, `AGENT_FROM`, `AGENT_INBOUND_BUCKET`,
`AGENT_LINK_KEY` (HMAC). Startup refuses an inconsistent set, as `digest` does today.

---

## 10. Testing

- Producers, `ProposalRules`, the diff, the renderer and the reply post-processing are pure and
  tested against `FixtureDomain` (the 316-seat domain): a pinned set of findings and proposals
  with cent-exact figures, and a second fixture scan to test the diff and resolution.
- `HttpGoogleWorkspaceWriter`: MockWebServer contract tests for the three endpoints, plus
  `ActionExecutor` tests for: stale scan refused, changed seat skipped, ambiguous response
  recorded as `UNKNOWN_OUTCOME` and never retried, missing scope triggers the incremental grant.
- `ArchitectureTest`: the allow-list and single-caller tests; the existing deny rule proven
  still to fail on a mutating call outside `google/write/`.
- Inbound: recorded raw emails (plain, HTML, quoted, forwarded, wrong sender, foreign
  `In-Reply-To`) through the poller to a classification and outcome.
- Signed links: tamper, expiry, replay, `GET` never executes.
- Frontend: each route and deep link, proposal card states, the paid gate, the Connect copy
  pinned to `index.html`.
- Both 80% coverage gates stay.

---

## 11. Rollout

*Step 3 is superseded by `2026-11-07-agent-step3-design.md` §9 (3a then 3b).*

| Step | Ships | Flag | Gate |
|---|---|---|---|
| 1 | Findings, proposals (created, not executable), routines, weekly briefing by template, Home, Activity (messages), Settings, DB sessions, Bedrock wording, SES sending, the sample briefing | `AGENT_ENABLED` | CLAUDE.md rewritten; SES verified |
| 2 | `ActionExecutor`, release and reassign, suspend with incremental scope, allow-list guard, undo, Activity (actions) | `AGENT_ACTIONS_ENABLED` | the first completed live scan on the owner's domain, for the demo |
| 3 | Inbound replies | `AGENT_INBOUND_ENABLED` | SES receiving set up |
| 4 | Conversation | `AGENT_CHAT_ENABLED` | Bedrock ZDR confirmed |

Each step is its own implementation plan and deploy.

**Outside code (owner):**
- Google: the directory write scope on the verified app's scope list; the verification video
  re-recorded with the incremental consent step; scope justifications in `OAUTH-VERIFICATION.md`
  redone; Marketplace listing copy.
- AWS: SES domain and sender verification, inbound rule set and S3 bucket, an IAM user scoped to
  SES send/receive, that bucket and Bedrock invoke, the Bedrock zero-data-retention request.
- Legal: privacy policy, DPA and `DATA-INVENTORY.md` gain findings, proposals, actions,
  messages, replies and chat; terms gain "actions you approve".
- The agent's name.

---

## 12. Out of scope

Reading mail, calendar or Drive content (restricted scopes). Automatic actions of any kind.
Drive transfer, password reset, OU moves, group changes (later catalogue entries, each with its
own scope decision). Slack, Google Chat and mobile surfaces. Per-tenant agent names. A model
that decides what to propose.
