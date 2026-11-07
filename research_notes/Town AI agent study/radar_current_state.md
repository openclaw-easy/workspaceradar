# Radar, the WorkspaceRadar agent: current state (master, 2026-11-07)

Scope: codebase and docs research only (no web). "Source" links are repository paths, relative to the repo root, with line numbers where useful. Where docs and code disagree, it says so.

## Steps 1–2 as built: what Radar does today

### Takeaway
Radar is a deterministic agent layer on top of the scan pipeline. Code produces findings and proposals. Routines send a weekly briefing (plus change and renewal emails), and an admin approves releases in the app, which then execute against Google with verbatim evidence and an undo. In production today the email is always the template (AI is off), approvals happen only in the app (no email buttons, no replies), and suspensions are off, so the only live write is licence release/re-assign.

### Cited Findings

**Status and flags**
- Step 1 (findings, proposals, routines, weekly and sample briefing by SES, Home, Activity, agent Settings, Postgres sessions) was built 2026-10-28 and has been on in production since 2026-10-31 (`AGENT_ENABLED=true`, name "Radar", sender `radar@workspaceradar.com`). The code default is `false`. — [docs/STATUS.md §0](docs/STATUS.md)
- Step 2 (approved actions) was built, merged and deployed 2026-10-31 and has been on since that evening (`AGENT_ACTIONS_ENABLED=true`, which needs `AGENT_ENABLED`). — [docs/STATUS.md §0](docs/STATUS.md); startup check `require(enabled || !actionsEnabled)` — [AgentProperties.kt:37](backend/src/main/kotlin/com/licencereclaim/agent/AgentProperties.kt)
- `AGENT_SUSPENSIONS_ENABLED` (default false) gates every use of the write scope `admin.directory.user`. With it off, rules and admin requests answer `SUSPENSIONS_OFF`, approve and undo refuse, and `/oauth2/grant` returns 404. It is off because Google has not verified that scope, and the owner dropped that review on 2026-11-05. — [step-2 rulings, ruling 91](docs/decisions/2026-10-31-agent-step2-rulings.md); [AgentProperties.kt:28-32](backend/src/main/kotlin/com/licencereclaim/agent/AgentProperties.kt); [docs/STATUS.md §0](docs/STATUS.md)
- `AI_ENABLED=false` in production. The instance's only AWS credentials are limited to `ses:SendEmail`, and Bedrock zero data retention has not been requested. "With AI off, the dashboard brief and the agent's briefing are the template." — [docs/STATUS.md §0 "Switched off on purpose", §2 lines 187-190](docs/STATUS.md). **Docs/code note:** CLAUDE.md says "Bedrock may reword it". That is true of the code path, but no live email is model-written today.
- The spec plans `AGENT_INBOUND_ENABLED` (step 3) and `AGENT_CHAT_ENABLED` (step 4). Neither exists in code: no property, poller or chat route (grep of `backend/src/main` finds no "inbound" or "chat-enabled"). — [spec §9](docs/superpowers/specs/2026-10-28-workspace-agent-design.md); [AgentProperties.kt](backend/src/main/kotlin/com/licencereclaim/agent/AgentProperties.kt)
- The persona name and sender come from env (`agent.name`, `agent.from`), defaulting to "Radar" and `radar@<domain>` in the turn-on script. The spec's sender was `agent@workspaceradar.com`. — [AgentProperties.kt:17-21](backend/src/main/kotlin/com/licencereclaim/agent/AgentProperties.kt); [infra/lightsail/turn-on-agent.sh:18,27-28](infra/lightsail/turn-on-agent.sh); [spec §3.3](docs/superpowers/specs/2026-10-28-workspace-agent-design.md)

**Findings (what Radar knows)**
- There are 16 finding kinds in code: `DORMANT_SEAT, SUSPENDED_STILL_LICENSED, NEVER_USED_LICENCE, AT_RISK_BEFORE_RENEWAL, UNUSED_AI_ADDON, UNASSIGNED_SEAT, SHARED_MAILBOX_ON_PAID_SEAT, EDITION_OVERSIZED, MAIL_FORWARDED_OUTSIDE, NO_2SV, ADMIN_ROLE, THIRD_PARTY_APP, NEW_USER, USER_GONE, SOLE_SUPER_ADMIN, SUPER_ADMIN_NOT_SIGNING_IN`. The last two were added 2026-11-05. — [AgentModel.kt:10-13](backend/src/main/kotlin/com/licencereclaim/agent/AgentModel.kt); [2026-11-05 findings spec §3](docs/superpowers/specs/2026-11-05-agent-findings-design.md)
- Seven kinds carry a euro figure. Only `DORMANT_SEAT` and `SUSPENDED_STILL_LICENSED` may be summed (the dashboard's idle figure), so no seat is counted twice. — [AgentModel.kt:19-25](backend/src/main/kotlin/com/licencereclaim/agent/AgentModel.kt); [step-1 ruling 3](docs/decisions/2026-10-28-agent-step1-rulings.md)
- Findings are produced after every finished scan by pure producers over stored results. Each has a stable key across scans, a figure with a provenance tag, HIGH/DEGRADED confidence, `admin_state` OPEN/SNOOZED/IGNORED, and is resolved only by code when a later scan no longer shows it. "The model never creates, resolves or changes a finding." — [spec §2.1](docs/superpowers/specs/2026-10-28-workspace-agent-design.md)
- Added 2026-11-05: a storage check before a release (a warning sentence when the pooled storage would be over 90% used after the releases, never a block), and a leaver check (per-user storage read for suspended seats that hold a licence, plus `USER_GONE` copy naming Google's 20-day restore window). The third-party app list was deferred; external-sharing counts were decided against. — [2026-11-05 findings spec §4-6, "Decided against"](docs/superpowers/specs/2026-11-05-agent-findings-design.md); [StorageCheck.kt](backend/src/main/kotlin/com/licencereclaim/agent/StorageCheck.kt); [docs/STATUS.md §0](docs/STATUS.md)

**Proposals (what Radar wants to do)**
- Kinds: `RELEASE_LICENCE, SUSPEND_USER, UNSUSPEND_USER, REASSIGN_LICENCE, REVIEW`. States: `PROPOSED → APPROVED → EXECUTED/FAILED/SKIPPED_CHANGED`, or `DECLINED/EXPIRED`. Channels: `APP, EMAIL_REPLY, SIGNED_LINK`. Only APP is reachable today. — [AgentModel.kt:87-91](backend/src/main/kotlin/com/licencereclaim/agent/AgentModel.kt)
- Rules create releases (one per licence, priced, HIGH confidence, not an admin, no activity) and suspensions (dormant seats only) from idle findings. `REVIEW` proposals (Admin console deep link, closed by "I did this" and confirmed by the next scan) come from `NO_2SV` (domain, when not enforced), new `ADMIN_ROLE`, `MAIL_FORWARDED_OUTSIDE`, `USER_GONE`, `SOLE_SUPER_ADMIN` and `SUPER_ADMIN_NOT_SIGNING_IN`. — [ProposalRules.kt:100-155](backend/src/main/kotlin/com/licencereclaim/agent/ProposalRules.kt); [spec §4.1-4.2](docs/superpowers/specs/2026-10-28-workspace-agent-design.md)
- The other money findings (never used, unassigned, shared mailbox, edition oversized, unused AI add-on) are listed and counted but, in the rules read, raise no proposal. — [ProposalRules.kt:100-155](backend/src/main/kotlin/com/licencereclaim/agent/ProposalRules.kt) (inference from the code read; not exhaustively verified)
- Proposals expire after 14 days. A declined key is not re-proposed for 90 days. One open proposal is allowed per (kind, subject, SKU). — [ProposalRules.kt:44-45](backend/src/main/kotlin/com/licencereclaim/agent/ProposalRules.kt); [spec §2.2](docs/superpowers/specs/2026-10-28-workspace-agent-design.md)
- Admins can also create proposals themselves from a "propose" menu on People rows (`created_via = ADMIN`). Nothing executes from the table. — [spec §5.3](docs/superpowers/specs/2026-10-28-workspace-agent-design.md); [AgentModel.kt:91](backend/src/main/kotlin/com/licencereclaim/agent/AgentModel.kt); `POST /proposals` [AgentController.kt:252](backend/src/main/kotlin/com/licencereclaim/api/AgentController.kt)
- Every open release is rewritten on each scan and on each plan, currency or price change, or withdrawn when it has no price left. An APPROVED row keeps what was approved. — [step-2 ruling 61](docs/decisions/2026-10-31-agent-step2-rulings.md)
- The explanation sentence is always template text, never the model's. Annual-plan wording (since 2026-11-05) says the saving comes only at renewal and only if the admin chooses "Auto-renew my contract with fewer licenses". — [spec §2.2](docs/superpowers/specs/2026-10-28-workspace-agent-design.md); [2026-11-05 spec §1](docs/superpowers/specs/2026-11-05-agent-findings-design.md)

**Routines and email**
- Routine kinds in code: `WEEKLY_BRIEFING, RENEWAL_COUNTDOWN, CHANGES, MONTHLY_SAVINGS_STATEMENT`. Offered (switchable) are `WEEKLY_BRIEFING, RENEWAL_COUNTDOWN, CHANGES`. — [AgentModel.kt:152](backend/src/main/kotlin/com/licencereclaim/agent/AgentModel.kt); `SUPPORTED_ROUTINES` [AgentController.kt:622](backend/src/main/kotlin/com/licencereclaim/api/AgentController.kt). **Docs/code mismatch:** STATUS §4 and FEATURES still say the API lists only WEEKLY_BRIEFING and CHANGES ([docs/STATUS.md:296-297, 311-314](docs/STATUS.md)). The renewal countdown was offered on 2026-11-05.
- Cadence. Weekly: Monday, from 07:00 in the tenant's zone. Renewal countdown: at 90, 30 and 16 days before a declared renewal, annual plans only (the spec said 90/30/7). Changes: after a scheduled rescan that created or resolved a finding, suppressed when the weekly opens within 24 h. Scheduler sweep every 15 min. — [RoutineClock.kt:19,22,48](backend/src/main/kotlin/com/licencereclaim/agent/RoutineClock.kt); [ChangesRoutine.kt:43-47](backend/src/main/kotlin/com/licencereclaim/agent/ChangesRoutine.kt); [AgentProperties.kt:23](backend/src/main/kotlin/com/licencereclaim/agent/AgentProperties.kt); [2026-11-05 spec §2](docs/superpowers/specs/2026-11-05-agent-findings-design.md)
- Routines are off until the admin switches one on; switching on is paid (402 for free tenants). Auto-enabling the weekly on upgrade was planned and is not built. — [step-1 ruling 16](docs/decisions/2026-10-28-agent-step1-rulings.md); [AgentController.kt:405](backend/src/main/kotlin/com/licencereclaim/api/AgentController.kt); [docs/STATUS.md:301](docs/STATUS.md)
- When the scan is older than 14 days, a fixed "rescans are paused" notice is sent and weeklies stop. — [step-1 ruling 11](docs/decisions/2026-10-28-agent-step1-rulings.md); [RoutineScheduler.kt:99](backend/src/main/kotlin/com/licencereclaim/agent/RoutineScheduler.kt)
- Weekly briefing structure: a headline (also the subject), "From the scan of {date}", a coverage note when seats were unjudged, then up to four parts. NUMBER: "You're paying X EUR a month for N seats…" plus the plan qualifier and the unpriced count. CHANGES since the previous scan. PROPOSE: up to five proposals, biggest first, ending "Nothing happens until you approve one in the app." WATCH: at-risk, never used, no 2SV, admin roles, plus a renewal countdown. — [BriefingTemplate.kt:16-75, 110-122](backend/src/main/kotlin/com/licencereclaim/agent/BriefingTemplate.kt); [spec §3.1](docs/superpowers/specs/2026-10-28-workspace-agent-design.md)
- Each proposal line in the email links only "Review in the app". The headers carry `List-Unsubscribe` and one-click unsubscribe. — [BriefingTemplate.kt:285,292,301](backend/src/main/kotlin/com/licencereclaim/agent/BriefingTemplate.kt). **Docs/code mismatch:** spec §3.1 describes *Approve* / *Not this one* buttons and "or just reply to this email". Those are step 3 and not built.
- Names in email: a per-tenant setting, default off. Off, seats are anonymous and every button opens the app. On, proposal lines name the seat. The switch records who and when. A queued message is re-rendered without names if names were switched off meanwhile. — [spec §3.7](docs/superpowers/specs/2026-10-28-workspace-agent-design.md); [V24__agent_core.sql:6-8](backend/src/main/resources/db/migration/V24__agent_core.sql); [BriefingComposer.kt:158](backend/src/main/kotlin/com/licencereclaim/agent/BriefingComposer.kt); [step-2 ruling 67](docs/decisions/2026-10-31-agent-step2-rulings.md)
- What the model may write (when `AI_ENABLED`): only the headline and the NUMBER, CHANGES and WATCH leads, never PROPOSE. One call per message, keyed on a stable facts hash, capped at 20 generations per tenant per day, with Claude Opus 5 on Bedrock in eu-west-1. The model never receives seat addresses. — [BriefingTemplate.kt:77-78](backend/src/main/kotlin/com/licencereclaim/agent/BriefingTemplate.kt); [step-1 ruling 13](docs/decisions/2026-10-28-agent-step1-rulings.md); [application.yml:153-155](backend/src/main/resources/application.yml); [spec §3.1](docs/superpowers/specs/2026-10-28-workspace-agent-design.md)
- The validator (`BriefingValidator`) rejects any of these, and the template goes out instead:
  - a PROPOSE lead, a missing part or an extra part
  - a headline over 120 characters or a lead over 320
  - blank text or a line break
  - an email address
  - "all clear" while seats are unjudged
  - number words
  - a foreign currency
  - any number not derived from the facts, or a count written as an amount
  - yearly or other-period wording
  - "now" on an annual-only plan
  - a renewal saving without the condition
  - omitting the unpriced count

  — [BriefingValidator.kt:17-50](backend/src/main/kotlin/com/licencereclaim/agent/BriefingValidator.kt)
- Sample briefing: one free sample per tenant, after the admin's own manual scan, to the OAuth admin address. It never names a seat and is never sent once any routine has existed. This is the zero-friction first touch. The first live one arrived 2026-10-31. — [SampleBriefing.kt](backend/src/main/kotlin/com/licencereclaim/agent/SampleBriefing.kt); [step-2 ruling 64](docs/decisions/2026-10-31-agent-step2-rulings.md); [docs/STATUS.md §0](docs/STATUS.md)
- `MONTHLY_SAVINGS_STATEMENT` (banked savings plus PDF) is not offered. The briefing's "what I did" line is not built; "Done recently" on Home is the only summary of actions. — [step-2 ruling 68](docs/decisions/2026-10-31-agent-step2-rulings.md); [docs/STATUS.md:303](docs/STATUS.md)

**Signed links**
- The only signed links built are unsubscribe links: HMAC-SHA256 over `agent-unsubscribe|tenant|recipient`, using a purpose string so that "step 3's approval links share the key". Approval links (`/a/{token}`) do not exist; the frontend routes are `/home, /people, /people/ai, /activity, /security, /settings, /p/:id`. — [AgentTokens.kt](backend/src/main/kotlin/com/licencereclaim/agent/AgentTokens.kt); [AgentUnsubscribeController.kt:41,56](backend/src/main/kotlin/com/licencereclaim/api/AgentUnsubscribeController.kt); [frontend/src/App.tsx:479-560](frontend/src/App.tsx); [FEATURES.md:348-349](docs/FEATURES.md)
- The RFC 5322 `Message-ID` is stored on every `agent_message` but not sent as a header. It is meant for step-3 reply matching. — [BriefingComposer.kt:183](backend/src/main/kotlin/com/licencereclaim/agent/BriefingComposer.kt); [docs/STATUS.md:310](docs/STATUS.md)

**App surfaces**
- Home shows:
  - the agent's lead paragraph (same facts and validator as the email; never waits on the model)
  - proposal cards with Approve, Not this one (optional reason, "Don't raise this again" checkbox), Snooze 7 days, I did this (REVIEW) and Show evidence
  - Approve all releases
  - What changed, the watch list and Done recently

  — [spec §5.2](docs/superpowers/specs/2026-10-28-workspace-agent-design.md); [ProposalCard.tsx:95,392-433](frontend/src/screens/ProposalCard.tsx); [ApproveAll.tsx:241](frontend/src/screens/ApproveAll.tsx); [step-1 ruling 15](docs/decisions/2026-10-28-agent-step1-rulings.md)
- Activity has tabs for emails sent (with rendered text, "Written by AI" label), proposals (open and decided) and actions (evidence, outcome, undo). It keeps 365 days. — [spec §5.3](docs/superpowers/specs/2026-10-28-workspace-agent-design.md); [FEATURES.md:340-345](docs/FEATURES.md); Activity.tsx strings
- The agent's Settings cover:
  - routines (on/off, recipient)
  - names in email
  - time zone (IANA; default Europe/Berlin)
  - "What I've been told" (the preference list, each rule deletable)
  - whether approved actions are on, and the suspend-permission state

  — [AgentSettings.tsx strings](frontend/src/screens/AgentSettings.tsx); [AgentDto.kt:201](backend/src/main/kotlin/com/licencereclaim/api/dto/AgentDto.kt)
- API surface: `/home, /proposals (GET/POST), /proposals/{id}/decision, /proposals/approve-all, /actions, /actions/{id}/undo, /findings, /findings/{id}/state, /routines, /activity, /preferences, /settings`. — [AgentController.kt:136-510](backend/src/main/kotlin/com/licencereclaim/api/AgentController.kt)

**Approvals, execution, evidence, undo**
- Approval is paid-only. Approve stores `APPROVED`, and `ActionRunner` executes asynchronously on a one-thread executor plus a 60 s sweep. "Approve all" sends an explicit id list (up to 200) and runs sequentially, stopping at the first FAILED. — [step-2 rulings 1, 6, 75](docs/decisions/2026-10-31-agent-step2-rulings.md)
- Before each write, `ActionExecutor` checks under a tenant lock: the approval is unexpired; the newest scan is no more than 8 days old and still carries the finding; fresh Google reads show the licence still assigned, or the user still unsuspended and not an admin; the scope is held. A mismatch gives `SKIPPED_CHANGED`. Holds are `SCOPE_REQUIRED/RATE_LIMITED/SCAN_STALE/UNKNOWN_OUTCOME`. There is a cap of 50 actions per tenant per day. — [spec §4.3](docs/superpowers/specs/2026-10-28-workspace-agent-design.md); [ActionModel.kt:6-12](backend/src/main/kotlin/com/licencereclaim/agent/ActionModel.kt); [ActionRules.kt:14](backend/src/main/kotlin/com/licencereclaim/agent/ActionRules.kt); [step-2 ruling 35](docs/decisions/2026-10-31-agent-step2-rulings.md)
- The only Google writes are in `google/write/` (`releaseLicence`, `reassignLicence`, `setSuspended`). `ArchitectureTest` allow-lists exactly those three and enforces a single caller (`ActionExecutor`). A write that may have reached Google is never retried (`UNKNOWN_OUTCOME`) and is settled by the next scan. — [spec §4.6](docs/superpowers/specs/2026-10-28-workspace-agent-design.md); [step-2 rulings 30, 31, 70](docs/decisions/2026-10-31-agent-step2-rulings.md)
- `action_evidence` keeps Google's request and response verbatim, per call, for 365 days. — [spec §2.3](docs/superpowers/specs/2026-10-28-workspace-agent-design.md)
- Undo is its own proposal (`REASSIGN_LICENCE` / `UNSUSPEND_USER`), created and approved in one click after a confirm dialog, offered for 14 days, and never paid-gated. — [step-2 rulings 5, 16, 41](docs/decisions/2026-10-31-agent-step2-rulings.md)
- First live write, 2026-11-03: a release and its undo on a test user. The first attempt failed with HTTP 400 because automatic licensing was on; the app now names that cause (`AUTO_LICENSING_ON`). Google writes have only ever run on a test user. — [step-2 rulings 92, 94](docs/decisions/2026-10-31-agent-step2-rulings.md); [docs/STATUS.md §0](docs/STATUS.md)

### Inferences
- Against Town's "routines by email / propose then act / persona / reply-by-email / conversation", Radar today covers routines by email (fixed set, not user-defined), propose-then-act (in-app only) and the persona (one fixed name and sender). Reply-by-email, email approval buttons and conversation are absent.
- Radar's actions are narrow: one write type is live (licence release/re-assign). Everything else is a `REVIEW` hand-off to the Admin console.

### Gaps
- I did not trace every finding kind to the proposal rules to confirm which money findings raise proposals. The read of lines 100-155 suggests only idle seats do.
- I did not verify which Activity tabs exist in the live deploy, only in code and docs.

## Memory and preference learning

### Takeaway
Radar "learns" only through explicit, visible, deletable rules and row states. There is no model memory. The code is narrower than the spec: only ignore rules exist as preferences, while snooze, names-in-email and time zone live on other rows or columns, and quiet hours and language do not exist.

### Cited Findings
- The spec states the principle: "What the agent has learned, explicitly… every row visible and deletable in Settings… No model memory exists." Kinds in the spec: `IGNORE_SEAT, IGNORE_OU, IGNORE_KIND, SNOOZE, QUIET_HOURS, LANGUAGE, NAMES_IN_EMAIL`. — [spec §2.5](docs/superpowers/specs/2026-10-28-workspace-agent-design.md)
- Code: `enum class PreferenceKind { IGNORE_SEAT, IGNORE_OU, IGNORE_KIND }`, each with a reason, `createdAt` and `createdBy`. — [AgentModel.kt:153-163](backend/src/main/kotlin/com/licencereclaim/agent/AgentModel.kt). Names-in-email and time zone are `tenant` columns ([V24__agent_core.sql:4-8](backend/src/main/resources/db/migration/V24__agent_core.sql)). Snooze is `snoozed_until` on a finding or proposal ([ProposalDecisionService.kt:77-80](backend/src/main/kotlin/com/licencereclaim/agent/ProposalDecisionService.kt)). Quiet hours and German are not built ([FEATURES.md](docs/FEATURES.md) "English only", "No quiet hours"; [docs/STATUS.md:318](docs/STATUS.md)).
- How the rules are used:
  - "Not this one" with "never" on a release or suspension writes `IGNORE_SEAT` and withdraws that seat's other open proposals; on a `REVIEW` it marks the findings `IGNORED`.
  - A plain decline cools down for 90 days.

  — [step-1 ruling 14](docs/decisions/2026-10-28-agent-step1-rulings.md); [ProposalRules.kt:45](backend/src/main/kotlin/com/licencereclaim/agent/ProposalRules.kt)
- Ignored items flow into the briefing:
  - The idle count says "N of them you've asked me to ignore", and the headline stops nagging once all idle seats are ignored.
  - Ignored kinds leave the watch list and changes.
  - Ignored seats leave the licence lines but not the security counts.

  — [BriefingTemplate.kt:22-36,80-82](backend/src/main/kotlin/com/licencereclaim/agent/BriefingTemplate.kt); [step-2 ruling 57](docs/decisions/2026-10-31-agent-step2-rulings.md)
- The decline dialog asks "Why not? (optional) … It helps me propose better next time." — [frontend/src/screens/ProposalCard.tsx / AgentSettings.tsx strings](frontend/src/screens/ProposalCard.tsx). In the code read, no logic learns from the free-text reason; it is stored. (Inference from the code read.)
- Admin-declared facts the agent uses: plan type (Flexible / annual / unknown), renewal date, currency, price overrides and time zone. These drive realisability wording, re-pricing of open proposals and the renewal countdown. — [step-2 ruling 61](docs/decisions/2026-10-31-agent-step2-rulings.md); [CLAUDE.md §9](CLAUDE.md); [RoutineClock.kt](backend/src/main/kotlin/com/licencereclaim/agent/RoutineClock.kt)

### Inferences
- Compared with Town's "learns how you work", Radar's learning is a rules table plus declared settings. It is deliberately transparent, and nothing about a person reaches a model.

### Gaps
- I did not find any use of decline reasons beyond storage and display.

## Step 3 (email replies) and step 4 (conversation): designed vs open

### Takeaway
Both steps are designed in the agent spec and not started in code. Step 3 is SES inbound to S3, a poller, and model classification of the reply into APPROVE/DECLINE/SNOOZE/QUESTION/UNCLEAR, with code doing every check, plus signed approval links. Step 4 is a tool-using chat on Bedrock (read tools plus `draft_proposal` and `set_preference`, nothing that executes), gated on Bedrock zero data retention because people's names would reach the prompt for the first time.

### Cited Findings
- Rollout table. Step 3: inbound replies, flag `AGENT_INBOUND_ENABLED`, gate "SES receiving set up". Step 4: conversation, flag `AGENT_CHAT_ENABLED`, gate "Bedrock ZDR confirmed". — [spec §11](docs/superpowers/specs/2026-10-28-workspace-agent-design.md)
- Inbound design:
  - SES receives mail in eu-west-1 and stores it in S3 (SSE-S3, 7-day lifecycle). `InboundMailPoller` runs every minute, batch 20, at-least-once.
  - A reply is accepted only if `In-Reply-To`/`References` names one of our message ids and `From` equals that message's recipient; otherwise it is deleted unread.
  - The quoted original is stripped. The first 4,000 characters, plus the message's proposals, go to the model as a forced tool call.
  - Code checks that ids belong to the message and that proposals are still PROPOSED; ambiguity produces a plain yes/no question.
  - `QUESTION` is answered by the chat engine, or by a link to the app until it exists.
  - Raw replies are kept 30 days in `agent_reply` (V26 in the spec; the number is now taken).

  — [spec §3.5, §8](docs/superpowers/specs/2026-10-28-workspace-agent-design.md)
- Security constraint: with names-in-email off (the default), an `APPROVE` reply is answered with an app link and never applied. Reply approvals and signed links work only with names on. — [spec §3.7](docs/superpowers/specs/2026-10-28-workspace-agent-design.md)
- Signed approval links: HMAC over `tenant|proposal|verb|expires`. `GET` shows a signed-out confirm page, `POST` executes, and `GET` never executes. Expired, decided or foreign tokens say so. These were moved to step 3. — [spec §3.4](docs/superpowers/specs/2026-10-28-workspace-agent-design.md); [step-2 ruling 10](docs/decisions/2026-10-31-agent-step2-rulings.md)
- Conversation design:
  - `/chat` and email QUESTION replies share one engine.
  - Read tools are `findings, seats, seat_evidence, history, proposals, prices_and_plan, settings`. Write tools are `draft_proposal` (the admin still approves) and `set_preference`. "No tool that executes anything."
  - Every figure must appear in that turn's tool results, or it is replaced with "see the dashboard".
  - Limits: 20 turns per tenant per day (paid), 8 s of tool time per turn, conversations kept 30 days.
  - Custom plain-language routines come later, as the model turning a sentence into a saved routine definition that the deterministic engine runs.

  — [spec §6](docs/superpowers/specs/2026-10-28-workspace-agent-design.md)
- Model-use table: reply classification gets the admin's own words only; conversation gets names, with ZDR required. All calls go through the `insight/` client (eu-west-1, Mantle, 8 s, no retries). — [spec §7](docs/superpowers/specs/2026-10-28-workspace-agent-design.md)
- Owner prerequisites still open:
  - an inbound rule set and S3 bucket, and IAM rights for receive, S3 and Bedrock invoke (the current IAM user is `ses:SendEmail` only)
  - a Bedrock ZDR request (not done)
  - legal text for replies and chat

  — [spec §11 "Outside code"](docs/superpowers/specs/2026-10-28-workspace-agent-design.md); [docs/STATUS.md §0, lines 187-190](docs/STATUS.md)
- Prerequisite code not yet present: sending the `Message-ID` header, the `/a/{token}` route and the `/chat` route. — [docs/STATUS.md:310](docs/STATUS.md); [frontend/src/App.tsx:479-560](frontend/src/App.tsx)
- Out of scope by design: automatic actions of any kind, per-tenant agent names, a model that decides what to propose, Slack/Chat/mobile surfaces, and reading mail, calendar or Drive. — [spec §12](docs/superpowers/specs/2026-10-28-workspace-agent-design.md)

### Inferences
- Step 3 depends on AI being switched on (classification needs Bedrock), which is currently off in production. It also needs names-in-email on for approvals to work by reply, which is off by default for privacy reasons.

### Gaps
- No implementation plan exists for steps 3 or 4. `docs/superpowers/plans/` has only the step-1 and step-2 plans.
- I found no record of how the spec's open questions will be settled: German/quiet hours, finance-contact recipients and their confirmation flow, and how the `QUESTION` fallback reads.

## Hard constraints that limit borrowing from Town

### Takeaway
Radar's world is limited to the sensitive, free-review Admin SDK scopes. The model only explains. Every change needs approval of that specific change, plus evidence. Suspensions are off for lack of verification. The price is EUR 5 / 15 a month, so per-tenant model spend must stay small.

### Cited Findings
- No restricted (content) scope without an explicit budget decision, so there is no reading of mail, calendar or Drive (CASA costs $500–4,500 a year). The spec says this is what Town does that "we cannot and do not". — [CLAUDE.md §3, Rule 1](CLAUDE.md); [spec §1](docs/superpowers/specs/2026-10-28-workspace-agent-design.md)
- "Code computes, code decides, the model explains and converses." The model can execute nothing, and its output is validated before anyone sees it. — [spec §1](docs/superpowers/specs/2026-10-28-workspace-agent-design.md); [CLAUDE.md §1](CLAUDE.md)
- Rule 8: nothing changes without the admin's explicit approval of that specific change, traceable to the approval and to Google's response. Removing a licence is never the default and never automatic. — [CLAUDE.md §8](CLAUDE.md)
- Rule 9: evidence before claims. It is extended to actions via `action_evidence`, and it is why external-sharing counts and an all-clear on partial scans are refused. — [CLAUDE.md §8](CLAUDE.md); [2026-11-05 spec, "Decided against"](docs/superpowers/specs/2026-11-05-agent-findings-design.md); [step-2 ruling 60](docs/decisions/2026-10-31-agent-step2-rulings.md)
- Scopes:
  - Verification is approved for four sensitive scopes (2026-11-05): `admin.directory.user.readonly`, `admin.reports.audit.readonly`, `admin.reports.usage.readonly` and `apps.licensing`.
  - The write scope `admin.directory.user` is not verified, so suspensions are off.
  - Any new scope or consent-screen change needs a new verification.

  — [docs/STATUS.md §0](docs/STATUS.md); [reports/Google Workspace admin pain points.md, "What 'no new Google review' means"](reports/Google%20Workspace%20admin%20pain%20points.md); [auth/OAuthScopes.kt:14-41](backend/src/main/kotlin/com/licencereclaim/auth/OAuthScopes.kt)
- Pricing is unchanged by the agent. The agent is the paid tier, and the one-off number stays free. Paid is EUR 5 / 15 a month (EUR 50 / 150 a year), with the small tier at 25 licensed users or fewer. Billing opens to everyone from 2026-11-15. — [spec §1 decision 7](docs/superpowers/specs/2026-10-28-workspace-agent-design.md); [docs/STATUS.md §0 Billing](docs/STATUS.md); [BillingModel.kt:21-25](backend/src/main/kotlin/com/licencereclaim/billing/BillingModel.kt)
- Zero-friction onboarding: nothing asks for an email address, and the first email goes out only as the one sample after the first scan or after the admin switches a routine on. — [spec §3.6](docs/superpowers/specs/2026-10-28-workspace-agent-design.md); [CLAUDE.md §4](CLAUDE.md)
- Privacy: names in email default off, and the briefing model input has no names (`BriefingPrivacyTest`). ZDR is needed before names reach a prompt. — [spec §3.7](docs/superpowers/specs/2026-10-28-workspace-agent-design.md); [docs/STATUS.md:187-190](docs/STATUS.md)
- Practical write constraint: Google refuses releases when automatic licensing is on, which is the default for single-edition domains. Some domains must add Cloud Identity Free to change it. — [step-2 rulings 92, 94](docs/decisions/2026-10-31-agent-step2-rulings.md)

### Inferences
- Town-style open-ended autonomy, inbox/calendar awareness and model-chosen actions are excluded by design rather than simply unbuilt. The borrowable parts are the interaction patterns (channels, cadence, persona, conversation), not the scope of action.
- At EUR 5 a month, the spec's cost controls (one model call per message, 20 chat turns a day) are load-bearing.

### Gaps
- None of these sources gives Bedrock cost per briefing or per chat turn.

## 2026-11-05 admin pain points the agent could address

### Takeaway
The research ranked six features. Four shipped as Radar findings or routines (leaver check stage 1, super-admin continuity, renewal reminder, storage check). Two were decided against (sharing counts) or deferred (app list). The loudest pains (Shared Drive and external-sharing inventory, mailbox delegation) sit behind restricted scopes and are ruled out.

### Cited Findings
- Ranking:
  1. Leaver check (suspended seats billed in full; 20-day restore window)
  2. Super-admin continuity (lockouts; the strongest first-hand evidence)
  3. Renewal reminder (annual lock-in; Google requires "Auto-renew my contract with fewer licenses")
  4. Storage check before a release
  5. External-sharing counts
  6. Third-party app list with AI labels

  — [reports/Google Workspace admin pain points.md, "Six features ranked"](reports/Google%20Workspace%20admin%20pain%20points.md)
- Built 2026-11-05: renewal countdown offered, super admin continuity, storage check, leaver check (per-user storage for suspended licensed seats; `USER_GONE` "act by" date). Not built: the app list (deferred), external-sharing counts, leaver stage 2 (admin audit log, which is outside the saved verification text), and the keep/archive/delete comparison. — [docs/STATUS.md §0 (2026-11-05)](docs/STATUS.md); [2026-11-05 findings spec](docs/superpowers/specs/2026-11-05-agent-findings-design.md)
- "Do not build": a Shared Drive or file-permission inventory (needs restricted `drive.metadata.readonly`), mailbox delegate and forwarding-settings listings, signatures (Gmail settings scopes), an account-takeover digest, Gmail delivery logs, paid DMARC and a bill forecast. — [pain points report, "What not to build"](reports/Google%20Workspace%20admin%20pain%20points.md)
- Review signal: no Marketplace review in the sample of 65 credits a tool with cutting licence spend. The report argues for "a recurring reason to return" over more ways to find idle seats. — [pain points report](reports/Google%20Workspace%20admin%20pain%20points.md)
- The surviving differentiator per the report: "a low published flat price, release by approval from inside the product, undo, and Google's response kept as evidence". SysCloud puts the "activity joined to cost" uniqueness in doubt, so it must not be published. Google's Gemini "Admin assist" is noted as an entrant. — [pain points report, Flag 2](reports/Google%20Workspace%20admin%20pain%20points.md); [CLAUDE.md §5](CLAUDE.md)
- Evidence limits: there is no Reddit data, only one post is in the target size range, and nothing on willingness to pay. — [pain points report, "Limitations"](reports/Google%20Workspace%20admin%20pain%20points.md)

### Inferences
- Pains still open that a Town-like conversation or reply could serve without new scopes include "show me the list" questions over data already held: who is suspended, what renews when, who forwards outside. These map onto step-4 read tools. Offboarding deadlines (the 20-day window) suit a time-triggered routine better than the weekly one, but the weekly scan cadence limits precision (the report notes stage 1 can date a deletion only "between two scans").

### Gaps
- The report's "verify first" items (live leaver storage read, annual-plan renewal behaviour, shared-inbox licensing) are unconfirmed. MEMORY flags the storage read on the Demo User as due from 2026-11-08.

## Docs vs code discrepancies (summary)
- The spec header says "Nothing in it is built" ([spec:3-4](docs/superpowers/specs/2026-10-28-workspace-agent-design.md)). That is stale: steps 1–2 are built and live.
- Renewal countdown thresholds: the spec says 90/30/7 (§2.4); the code uses 90/30/16 ([RoutineClock.kt:22](backend/src/main/kotlin/com/licencereclaim/agent/RoutineClock.kt)).
- STATUS and FEATURES say only WEEKLY_BRIEFING and CHANGES are offered ([STATUS.md:296-297,311-314](docs/STATUS.md)). The code also offers RENEWAL_COUNTDOWN ([AgentController.kt:622](backend/src/main/kotlin/com/licencereclaim/api/AgentController.kt)).
- Preferences: the spec lists 7 kinds; the code has 3 ([AgentModel.kt:153](backend/src/main/kotlin/com/licencereclaim/agent/AgentModel.kt)).
- Email: the spec describes Approve / Not this one buttons and "reply to this email"; the code has only "Review in the app" ([BriefingTemplate.kt:285,292](backend/src/main/kotlin/com/licencereclaim/agent/BriefingTemplate.kt)).
- Weekly briefing: the spec says it is "on for paid tenants"; the code requires opt-in, and auto-enable on upgrade is unbuilt ([step-1 ruling 16](docs/decisions/2026-10-28-agent-step1-rulings.md)).
- Sender: the spec says `agent@`; the live sender is `radar@` ([turn-on-agent.sh:27](infra/lightsail/turn-on-agent.sh)).
- CLAUDE.md §1 says the app "releases the licence or suspends the user". Suspensions are off in production (ruling 91), and CLAUDE.md notes this elsewhere.
- CLAUDE.md says Bedrock "may reword" the briefing; `AI_ENABLED=false` in production ([STATUS.md §0](docs/STATUS.md)).
