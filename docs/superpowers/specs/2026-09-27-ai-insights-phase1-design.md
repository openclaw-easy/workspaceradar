# AI insights, Phase 1: design

**Status: APPROVED 2026-09-27**, including hosting in `eu-west-1`. Built and merged to `master`
2026-09-28 (`docs/FEATURES.md` feature 17); `AI_ENABLED=false` at launch. The implementation
plan (`docs/superpowers/plans/2026-09-27-ai-insights-phase1.md`) was deleted on 2026-10-06
once executed; it is in git history.

---

## 1. Why, and the principle

**Goal (the user's words: "all of the above"):**
- **A.** Make "AI-powered" credible on the Marketplace listing and in AI-search answers.
- **B.** Let the admin act in minutes instead of reading tables.
- **C.** Give sharper answers than a snapshot does.

**Principle: code computes, AI explains.**
- Every euro figure, verdict and date is produced by deterministic code, exactly as today
  (CLAUDE.md Rules 3 and 9).
- A language model only writes wording around facts that were already computed, and its
  output is checked before anyone sees it.
- This is what makes the AI claim defensible rather than "AI-washing". It also keeps the
  product's actual wedge, which is traceable figures.

**Platform:**
- AWS Bedrock, called in the same EU region the app is hosted in. CLAUDE.md §2 records the
  AWS and Bedrock decision.
- AWS is already the hosting sub-processor, so model inference adds no new company that
  handles customer data.

**Phase 1 builds four things:**

| # | Feature | Uses a model? | Serves |
|---|---|---|---|
| 1 | Per-seat "why" | No, a template | B |
| 2 | At-risk seats | No, arithmetic on stored data | C |
| 3 | Never-used new licences | No, a query | C, B |
| 4 | Action brief | **Yes**, Bedrock writes the wording | A, B |

**Out of scope:**
- Phase 2: Ask your licences, the renewal memo, the spend forecast, the rest of the change
  alerts.
- Phase 3: benchmark and public index.
- Never: any model use of per-person data in Phase 1.
- Never: any feature that changes a licence (Rule 8), and any content scope (Rule 1).

---

## 2. Feature definitions

### 2.1 Per-seat "why" (`SeatExplainer`)

- **What it is:** one or two plain sentences built by a template from data already on the
  seat. That data is the verdict, days inactive, the determining signal, the latest activity
  per app (from the signals the evidence endpoint already serves), the last sign-in time and
  suspension.
- **Examples:**
  - *"No email sent or received since 3 June, and Drive unused since 14 May. The last sign-in
    was 3 days ago, so a tool that only checks sign-ins would call this seat active."*
  - *"Suspended in Google Workspace, and still holding a Business Standard licence."*
  - *"Couldn't be judged: Google returned no usage report for this person."*
- **Mentions of a sign-in-based tool** appear only when the seat is one of the existing
  "last login misleading" cases (`lastLoginMisleading`, §5f of STATUS).
- **Where it shows:**
  - as a `why` string on each seat in `GET /api/v1/scans/{id}/seats`;
  - in `GET /api/v1/seats/{id}/evidence`;
  - at the top of the evidence panel, and as the table row's tooltip.
- **No model call.** A template is exact, free and testable, and a model adds nothing here.
- The template never uses a pronoun for the person. It says "this person" or omits the
  subject.

### 2.2 At-risk seats (`AtRiskProjector`)

**A seat is at risk when all of these hold on the viewed scan:**
- verdict `ACTIVE` with confidence `HIGH`;
- `last_activity_at` is not null;
- the last activity is **more than 30 days** before the scan's snapshot date (`AT_RISK_AFTER`
  = 30 days).

**Projection:**
- `projectedDormantOn = last_activity_at + threshold_days`, using the scan's own threshold.
- **`beforeRenewal`** is true when a renewal date is declared, is still in the future, and
  `projectedDormantOn <= renewalDate`. It is false when no renewal date is declared, and the
  UI then says "add your renewal date to see whether this matters".

**Labelling and exclusions:**
- It's always shown as a **projection**, in the form "Becomes inactive on {date} unless this
  person uses Workspace again".
- It is **never** a verdict, never in the savings figure, and never in `savings_line`.
- A seat whose projected date has already passed can't be ACTIVE, so by construction there
  is no overlap with DORMANT.

**Where it shows:**
- The seats endpoint gains an `atRisk` object (`projectedDormantOn`, `beforeRenewal`) and a
  filter `atRisk=true`.
- The Seats screen shows a chip.
- The renewal planner gets a separate group, "Likely unused by renewal", with its own
  subtotal that is **explicitly not** added to the plan's releasable total.

**No new data is needed:** `dormancy_verdict.last_activity_at` and `threshold_days` already
hold everything. This replaces the earlier "activity trending down" idea. Counts aren't stored
per scan, since `ActivitySignalMapper` reduces them to a date, and weekly single-day counts
would be noisy anyway.

### 2.3 Never-used new licences (`NeverUsedDetector`)

**A (seat, SKU) pair is flagged when all of these hold on the viewed scan:**
- the pair is licensed on this scan (`seat_licence`);
- the pair was **first seen** in the earliest kept scan that holds it, at least **30 days**
  before this scan's start (`NEVER_USED_AFTER` = 30 days). "First seen" means the minimum
  `scan_job.started_at` over `seat_licence` rows for the pair;
- the seat has **no recorded activity at all** on this scan: every `seat_activity.last_active_at`
  is null, and so is `dormancy_verdict.last_activity_at`;
- the seat is not suspended. Suspended seats are already covered as DORMANT.

**Why it matters:** these seats are hidden today. The dormancy engine counts an account
younger than the threshold as ACTIVE (`accounts:creation_time`), so a licence bought for a hire
who never started looks fine for up to 90 days.

**What it can't see:** with 12-month retention, "first seen" can't go back further than the
oldest kept scan. That's fine, because anything older than that is well past the grace period
and is judged DORMANT by the normal rule.

**Where it shows:**
- a filter `neverUsed=true` on the seats endpoint;
- a dashboard action (§2.4);
- a line in the History screen's latest-change panel.

### 2.4 Action brief

**`BriefFactsBuilder` produces up to 5 ranked actions from the viewed scan.** Each action is
one of these kinds:

| Kind | Source | Figure |
|---|---|---|
| `SUSPENDED_STILL_LICENSED` | DORMANT verdicts with `suspended = true` | count, monthly sum of their `savings_line` |
| `DORMANT_ENABLED` | the other DORMANT verdicts | count, monthly sum |
| `UNUSED_AI_ADDONS` | `ai_seat` with `NO_ACTIVITY_IN_APPS` | count, monthly sum where priced |
| `NEVER_USED_LICENCES` | §2.3 | count, monthly sum where priced |
| `AT_RISK_BEFORE_RENEWAL` | §2.2 with `beforeRenewal` | count, monthly sum, **marked as a projection** |
| `ADMINS_WITHOUT_2SV` | `seat_hygiene`: `admin_roles > 0` and `two_sv_enrolled = false` | count |
| `DECLARE_PLAN` | `tenant.plan_type = UNKNOWN` | none |
| `PRICE_MISSING` | SKUs on the roster with `UNPRICED` provenance | count of seats |
| `SCAN_INCOMPLETE` | the scan is PARTIAL | none |

Each action carries:
- `id`, a stable string such as `a1` to `a5`;
- `kind`;
- `figures[]`, each with a value, a unit (`COUNT` or `MONEY_MONTHLY`, with currency) and a
  provenance (`MEASURED`, `LIST_PRICE_ESTIMATE`, `ADMIN_DECLARED`, `PROJECTION`);
- `link`, the screen plus filter the action opens.

**Ranking** is deterministic and documented in code:
1. `ADMINS_WITHOUT_2SV` comes first when present: it's a security exposure, whatever the money.
2. Money actions follow, by monthly sum, descending.
3. `SCAN_INCOMPLETE` and the missing-input actions (`DECLARE_PLAN`, `PRICE_MISSING`) come last.
4. Within equal rank, the kind order in the table above breaks ties.
5. Kinds with a zero count are dropped.

**Money totals follow the existing rules.** When the plan type is unknown or annual, the
realisable-now vs at-renewal distinction (D1) is carried in the facts as the flag
`realisableAtRenewalOnly`, so the wording can't promise "now".

**`BriefWriter` turns the facts into text:**
- a `headline` of at most 120 characters;
- for each action, a `title` (at most 80 characters) and a `body` (at most 280 characters).

**The dashboard card shows:**
- the headline;
- one row per action: the title, the body, **figure chips rendered from `figures[]`, never
  parsed from text**, and the link;
- a footer. When the AI wrote it: *"Written by AI from your scan results. Figures are
  computed, not generated."* When the template wrote it: *"Summary of your scan results."*

**A clean domain** (no actions) gets a fixed message, *"Nothing needs doing this week"*, and
no model call.

---

## 3. Architecture

**New package: `com.licencereclaim.insight`.**

| Unit | Kind | Depends on |
|---|---|---|
| `SeatExplainer` | pure | seat verdict + signals DTO data |
| `AtRiskProjector` | pure | verdict row, threshold, renewal date |
| `NeverUsedDetector` | repository query (in `ScanResultRepository` or a new `InsightRepository`) | `seat_licence`, `scan_job`, `seat_activity`, `dormancy_verdict` |
| `BriefFacts`, `BriefFactsBuilder` | pure over loaded data | the above, `savings_line`, `ai_seat`, `seat_hygiene`, `tenant` |
| `BriefWriter` (interface) | | |
| `TemplateBriefWriter` | pure | `BriefFacts` |
| `BedrockBriefWriter` | Anthropic Java SDK, Bedrock backend | `BriefFacts`, config |
| `BriefValidator` | pure | `BriefFacts`, writer output |
| `BriefService` | orchestration | builder, writers, validator, `BriefRepository`, cap |
| `BriefRepository` | persistence | table `scan_brief` |

### 3.1 Bedrock call

*Verified 2026-09-27 against AWS's Opus 5 model card and Anthropic's "Claude in Amazon Bedrock"
page (sources in §8).*

- **Client:** Anthropic's official Java SDK (it works from Kotlin):
  - Gradle artifacts `com.anthropic:anthropic-java` and `com.anthropic:anthropic-java-bedrock`,
    both at the same version (2.65.0 at the time of writing).
  - Client construction:
    `AnthropicOkHttpClient.builder().backend(BedrockMantleBackend.fromEnv()).build()`, with
    `BedrockMantleBackend` from `com.anthropic.bedrock.backends`. This is Anthropic's
    recommended path for new code, and it sends the same Messages API request body as the
    first-party API.
  - Credentials come from the standard AWS chain, which includes the ECS task role. No keys in
    config.
- **Endpoint and region: `bedrock-mantle` in `eu-west-1` (Ireland), in-region.**
  - Endpoint: `https://bedrock-mantle.eu-west-1.api.aws/anthropic/v1/messages`.
  - For Opus 5, Mantle offers **in-region only** routing, in two EU regions: `eu-west-1` and
    `eu-north-1`. Every request is processed in that one region, which is a stronger
    residency statement than a cross-region profile.
  - The app is hosted in `eu-west-1` too (decided 2026-09-27), so the database and the model sit
    in one region.
  - Regional endpoints carry a 10% price premium over the global endpoint, which is
    negligible at one call per scan. **Never** use the `global.` profile: it routes worldwide.
  - Alternative, if hosting ends up elsewhere in the EU: `bedrock-runtime` with the EU geo
    profile `eu.anthropic.claude-opus-5`. It keeps data within EU regions, but it goes through
    the SDK's older `BedrockBackend` (InvokeModel) path.
  - Set by `ai.bedrock.region`.
- **Model:** `ai.model`, default `anthropic.claude-opus-5` (**Claude Opus 5, confirmed by the
  user 2026-09-27**). Switching to `anthropic.claude-sonnet-5` or `anthropic.claude-haiku-4-5`
  is a config change.
- **Request:**
  - one system prompt, fixed and versioned in code (`PROMPT_VERSION`);
  - one user message holding the `BriefFacts` as JSON;
  - **one tool, `write_brief`**, whose `input_schema` is `{headline, actions:[{id, title,
    body}]}`, forced with `tool_choice: {type: "tool", name: "write_brief"}`.
    - Opus 5 accepts a forced tool choice. Opus 5.5 and Fable 5.1 reject it, so moving to
      either means switching to `auto` plus a prompt instruction.
    - **Structured outputs and strict tool use are not supported on Bedrock for Opus 5**
      (AWS model card, both endpoints; Anthropic's Bedrock page lists them as unsupported).
      So the schema isn't enforced by the API, and `BriefValidator` does all the checking
      (§3.2). It already rejects any mismatch.
  - Adaptive thinking stays at its default. `stop_reason` is checked before the tool input is
    read, and a `refusal` or `max_tokens` falls back to the template.
  - `max_tokens` around 2,000.

  The system prompt says:
  - Use only numbers present in the facts, written as given.
  - Never promise savings "now" when `realisableAtRenewalOnly` is set.
  - Say "projected" for `PROJECTION` figures.
  - No names, and no advice to delete accounts: removing a licence is the admin's choice
    (Rule 8).
- **What is sent: aggregate facts only.** Counts, money sums with currency and provenance,
  dates, SKU display names, plan type and renewal date. **Never** an email, a name, a Google
  user id, an org-unit path or a seat id. A test enforces this (§5).

### 3.2 Validation (`BriefValidator`)

The model's output is rejected, and the template is used instead, if any of these hold:
- no `write_brief` tool call, or a tool input that doesn't match the schema. The API doesn't
  enforce the schema on Bedrock (§3.1), so this check carries the whole schema guarantee;
- an action id not in the facts, a missing action, or a duplicate action;
- any length limit exceeded;
- **any number in an action's `title` or `body` that is not one of that action's figures.**
  - Money is compared after normalising the separators and currency symbol, so "1,200 €",
    "€1,200" and "EUR 1,200.00" all match 1200.00 EUR.
  - Counts are compared as integers.
  - Dates in the facts are allowed as written.
  - Numbers in the `headline` must belong to some action's figures.
- anything shaped like an email address;
- the word "now" (or "this month") on an action whose facts set `realisableAtRenewalOnly`.

The reason for a rejection is logged, never the text. It's also counted by a metric
(`brief_rejected{reason}`) so prompt drift is visible.

### 3.3 Storage and regeneration

- **New table `scan_brief`:**
  - `scan_job_id` (primary key, references `scan_job`, on delete cascade);
  - `tenant_id` (with the same tenant-scoped foreign key pattern as V9);
  - `facts_hash`, `facts_json`, `text_json`;
  - `written_by` (`AI` or `TEMPLATE`);
  - `model_id` (nullable), `prompt_version`, `created_at`.
- **Retention:** 12-month scan retention deletes a brief with its scan. `DisconnectTest`'s
  every-tenant-table check covers the new table automatically.
- **`GET /api/v1/scans/{id}/brief`:**
  - Builds the facts, which is cheap and deterministic.
  - If a stored brief has the same `facts_hash`, it returns that.
  - Otherwise it generates one, stores it and returns it. Facts change after a price override,
    a plan change or a re-price.
  - Generation happens on the request, with a timeout of about 8 seconds. The card loads by
    itself, so the rest of the dashboard never waits.
- **Per-tenant cap:** at most `ai.daily-generations-per-tenant` (default 20) AI generations per
  tenant per UTC day, counted from `scan_brief` rows plus rejections. Beyond the cap, the
  template is used.
- **Retry after failure:** after a Bedrock failure, the brief is stored as TEMPLATE with the
  current hash. The next request more than 15 minutes later tries the AI again. The stored row
  records the failure time, in a column `ai_retry_after`.

### 3.4 Configuration

- `ai.enabled`: default **false**. When false, the template is always used and no AWS client
  is created. This covers local dev, tests and any environment without AWS.
- `ai.bedrock.region`, `ai.model`, `ai.timeout` (default `PT8S`) and
  `ai.daily-generations-per-tenant` (default 20).
- The README's environment table gains these.

### 3.5 Guards

- **`ArchitectureTest`:** only files under `insight/` may reference the Anthropic SDK or a
  Bedrock host. Its existing Google read-only guard is unchanged.
- **Rule 8:** the brief's `link`s open read-only screens. No action performs a change.

---

## 4. Failure handling

| Case | Behaviour |
|---|---|
| `ai.enabled=false` or not configured | Template, footer "Summary of your scan results" |
| Bedrock error, timeout or throttling | Template now, and the AI is retried after 15 minutes. No error is shown to the admin. |
| Output rejected by the validator | Template. The reason is logged and counted. |
| Daily cap reached | Template until the next UTC day |
| Scan PARTIAL | Brief built from the completed parts, plus `SCAN_INCOMPLETE` |
| Scan FAILED, or still in flight | 404 for the brief (as the other per-scan endpoints do), and the card is hidden |
| No actions | Fixed "Nothing needs doing this week", no model call |

---

## 5. Testing

Everything except the network call is deterministic and tested normally. No test calls
Bedrock.

1. **`SeatExplainerTest`:**
   - each verdict and signal shape;
   - the sign-in-misleading sentence only for `lastLoginMisleading` seats;
   - UNKNOWN wording;
   - no pronouns.
2. **`AtRiskProjectorTest`:**
   - the 30-day boundary: exactly 30 is not at risk, 31 is;
   - projected date equal to the renewal date counts as before renewal;
   - no renewal date;
   - a renewal date in the past;
   - DEGRADED confidence excluded.
3. **`NeverUsedDetector` tests**, repository-level against Postgres:
   - a hire in the grace period with no activity, first seen 31 days ago, is flagged;
   - first seen 29 days ago is not;
   - any activity at all is not flagged;
   - a suspended seat is not flagged;
   - "first seen" survives an older scan being pruned.
4. **`BriefFactsBuilderTest`:**
   - ranking order and tie-breaks;
   - zero counts dropped;
   - the cap at 5;
   - the `realisableAtRenewalOnly` flag for UNKNOWN and annual plans;
   - PROJECTION provenance on the at-risk action.
5. **`BriefValidatorTest`**, one test per rejection reason:
   - an invented number;
   - a correct number on the wrong action;
   - "1.200" vs "1,200" vs "€1,200.00" normalisation, both accepted and rejected;
   - a missing, duplicate or unknown id;
   - an email address;
   - over-length text;
   - "now" with `realisableAtRenewalOnly`.

   A correct output passes.
6. **`BriefServiceTest`** with a fake writer:
   - a good response is stored as AI;
   - an error, timeout or rejection falls back to the template;
   - retry after 15 minutes;
   - the cap is enforced;
   - an unchanged hash reuses the stored brief;
   - a price override changes the hash and regenerates;
   - `ai.enabled=false` never calls the writer.
7. **Privacy test:** it builds the exact Bedrock request body for the fixture domain (312 seats)
   and asserts it contains no email address, no Google user id, no org-unit path and no seat
   UUID. This is the test that keeps §3.1's promise true.
8. **API tests:**
   - `/brief`, including 404 for a FAILED scan and tenant isolation;
   - the seats endpoint's new `why`, `atRisk`, `atRisk=true` and `neverUsed=true`;
   - the renewal plan's separate at-risk group, not added to the releasable total.
9. **Frontend tests:**
   - the brief card renders figure chips from `figures[]` even when the text says something
     else;
   - the footer follows `writtenBy`;
   - the card loading or failing doesn't block the dashboard;
   - "why" in the panel and the tooltip;
   - the at-risk chip and filter;
   - the renewal group subtotal is labelled as not included.
10. **Manual, once an AWS account exists:**
    - one real call confirms the model ID, EU routing and the structured-output shape;
    - the result is recorded in `docs/STATUS.md`.

Coverage gates stay at 80% on both builds.

---

## 6. Documentation changes that ship with it

- **`docs/DATA-INVENTORY.md`:** `scan_brief` (no personal data); §4 "Who it goes to" gains
  Amazon Bedrock, receiving aggregate figures only.
- **`docs/legal/privacy-policy.md` §6 and the DPA Annex 3:** Amazon Bedrock as part of AWS, in
  `eu-west-1`, receiving aggregate figures only. What AWS documents, verified 2026-09-27:
  - By default, Bedrock does not store model inputs or outputs.
  - No operators of the service can access model input or output.
  - Model providers, Anthropic included, have no access to prompts or completions.
  - The storage exceptions for abuse detection name Claude Fable 5 and 5.1, not Opus 5.

  Wording for the policy: *"The AI summary is generated by Amazon Bedrock in the EU (Ireland)
  from aggregate figures only. No names or email addresses are sent. Amazon Bedrock does not
  store the request or use it to train models, and Anthropic, the model's maker, has no access
  to it."*
- **Deployment step, recorded in README:** set the Bedrock account data-retention mode in
  `eu-west-1` to `none` (the `PUT /v1/data_retention` call on the Mantle endpoint). That makes
  zero retention an enforced setting rather than a default. If Opus 5 ever required retention,
  requests would fail loudly instead of retaining silently.
- **`README.md`:** the `ai.*` settings.
- **`docs/STATUS.md` and `docs/progress.md`**, as usual.

---

## 7. Cost

- One model call per scan whose facts are new. Repeat views reuse the stored brief.
- Weekly monitoring means about 52 calls per tenant per year, plus a few after price or plan
  changes, with a hard ceiling of 20 per tenant per day.
- The input is a few thousand tokens at most, and the output is about 1,000.
- No per-seat calls: nothing in Phase 1 scales with domain size.

---

## 8. Open items: resolved 2026-09-27

1. **SDK:** `com.anthropic:anthropic-java` plus `com.anthropic:anthropic-java-bedrock` (2.65.0),
   using `BedrockMantleBackend`. Pin whichever version is current at build time, keeping both
   the same.
2. **Model and routing:** `anthropic.claude-opus-5` on `bedrock-mantle`, in-region in
   `eu-west-1`. There's also `eu-north-1`, and the geo profile `eu.anthropic.claude-opus-5` on
   `bedrock-runtime` as a fallback.
3. **Data handling:** Bedrock is zero-retention and zero-operator-access by default, and
   providers have no access. Opus 5 is not among the models retained for abuse detection.
   This is enforced with account retention mode `none` (§6).
4. **Model:** Claude Opus 5, confirmed by the user.

**New finding that changed the design:** structured outputs are **not** available for Opus 5 on
Bedrock. The brief uses a forced tool call instead, and validation is ours (§3.1, §3.2).

**Still to check once an AWS account exists:**
- one real call from `eu-west-1`;
- that the account retention mode `none` is accepted with Opus 5;
- the forced-tool response shape.

Record them in `docs/STATUS.md`.

Sources:
- AWS, [Claude Opus 5 model card](https://docs.aws.amazon.com/bedrock/latest/userguide/model-card-anthropic-claude-opus-5.html)
- Anthropic, [Claude in Amazon Bedrock](https://platform.claude.com/docs/en/build-with-claude/claude-in-amazon-bedrock)
- AWS, [Data protection](https://docs.aws.amazon.com/bedrock/latest/userguide/data-protection.html),
  [Data retention](https://docs.aws.amazon.com/bedrock/latest/userguide/data-retention.html) and
  [Abuse detection](https://docs.aws.amazon.com/bedrock/latest/userguide/abuse-detection.html)
