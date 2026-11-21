# Ask Radar: questions answered from the stored scan, and two add-on follow-ups (2026-11-20)

Owner's request, 2026-11-20: must-have 7 of `reports/Competitor feature gap analysis.md`, "Ask Radar (read-only)": question
chips over stored scan data, answers computed by code, each answer one click from a proposal; free text with a model only
later, and only if the owner turns AI on. Plus two follow-up fixes from the last release's e2e walk (§0). Design decisions
are the owner's delegation to me; the bar is robustness and correctness, and where dormancy, prices or evidence are touched
the conservative option wins. Branch `ask-radar-2026-11`. Nothing deploys without the owner.

**No Google call, no new OAuth scope, never a restricted scope, no new paid service, no model.** Every answer is computed by
deterministic code from rows a finished scan already stored, through the readers the screens already use, so an answer and
the screen it links to cannot disagree. Nothing new is read from Google and nothing new is stored. `AI_ENABLED` stays off,
and the feature is complete without it. No new Google write: an answer can only open the existing proposal cards and the
existing Approve all dialog, whose confirm and gates are unchanged, and `ArchitectureTest`'s write allow-list is unchanged.

Rulings made while planning and building continue the record at 273
(`docs/decisions/2026-11-20-ask-radar-rulings.md`); §0's two decisions are recorded there as rulings 273 and 274.

**What this rests on.** The research's two failure modes (`research_notes/Competitor feature gap analysis/ai_admin_agents.md`
§5): an agent that only talks ("not able to take action", Torii's Eko on G2) and a chat slower than clicking (Topedia on
Microsoft's Admin agent, ten minutes for a phone-number change). And the pattern that fits "code computes, code decides, the
model explains": Tako's "a wrong answer is worse than no answer", the query run by code and the raw result returned. So v1
is a fixed set of questions whose answers are counted, not predicted; every answer that names seats links to the exact list
it counted, and every answer that has something to approve opens it.

## 0. Two follow-ups from the 2026-11-19 e2e walk

### 0.1 No new add-on release while its product is unread (ruling 273)

**The defect.** E2E step 9: an AppSheet release on `dormant1@` is approved, runs and is undone. Then `scenario/addon-refused`
and a rescan. AppSheet's listing is unread on that scan, so `AgentScanHook` keeps the `ADDON_ON_IDLE_SEAT` finding open
(`keepOpen`, its `productId` in `addOnUnreadProducts`) with the details of the scan that last read it. The undone release is
`EXECUTED` (its undo is a separate `REASSIGN_LICENCE` row), so its key is in neither `openProposalKeys` nor
`recentlyDeclinedKeys`, and `ProposalRules.propose`'s `ADDON_ON_IDLE_SEAT` loop raises a new release on the same finding: a
proposal resting on a licence no read on this scan has seen. Ruling 181 holds an *approval* whose product is unread
(`PRODUCT_UNKNOWN` at the executor); nothing stopped the *raising*.

**Decision.** A release of a `RELEASABLE` add-on is raised only when its product was **READ on the scan the rules run for**.

- `ProposalContext` gains `addOnProductsRead: Set<String>? = null`: the product ids of `AddOnProducts.IDS` that the scan's
  `addon_scan` row, when `fetched`, lists in neither `unread_products` nor `not_readable_products`. A scan with no
  `addon_scan` row, or one not fetched, reads none. **Null (the default, and every context but the scan hook's) raises no
  add-on release**, as `archivedUser` null raises no Archived User review: only `ProposalContexts.build` supplies it, from the
  same `addOns.scan(tenant.id, job.id)` read `archivedUserFacts` already makes (read once, passed to both).
- In `ProposalRules.propose`, the `AddOnTreatment.RELEASABLE` branch gains, first:
  `if (productId !in c.addOnProductsRead.orEmpty()) continue`.
- NOT_READABLE counts as unread here, as it does for `keepOpen`: a 400 or 404 says nothing about this seat's licence.
- **Unchanged:** an open (PROPOSED or APPROVED) add-on release is not withdrawn by an unread scan (ruling 181, E2E step 9's
  "an open AppSheet release is not withdrawn"); the executor still skips an approval whose product is unknown
  (`PRODUCT_UNKNOWN`). The add-on `REVIEW` branch needs no guard: it is raised only on the scan that created the finding
  (`firstScanJobId == thisScanJobId`), and a finding is created only from a read listing. `ProposalDecisionService.create`
  cannot make an add-on release (it requires a SKU in `seat_licence`).
- Once a scan reads the product again, a licence that is back on the seat (the undo) keeps the finding open and the release
  is raised again, as for every release after an undo: the measured state is the reason. Whether an undone release should
  get a cool-down like a decline is not decided here (see "What is uncertain").

Costs if wrong: an add-on release the admin would want waits until a scan reads its product again.

### 0.2 A declared add-on price stays visible while its product is unread (ruling 274)

**The defect.** `SkuPriceRepository.domainSkus` takes add-on SKUs from "the newest scan that has any `addon_licence` row". On
`addon-refused`, that scan holds Voice and Vault but no AppSheet, so AppSheet Enterprise Standard leaves Settings' price list,
and with it the rate the admin declared for it. The rate is still stored and still prices every kept line, so the admin can
neither see nor change a price that is in use. The same happens to an unpriced add-on whose open finding (kept open while
unread) says "set a price in Settings". And when the newest add-on read failed as a whole, the CTE falls back to an older
scan's rows and shows their seat counts as current.

**Decision.**

1. `domainSkus`' add-on part reads **the newest finished scan that has an `addon_scan` row** (fetched or not, ordered by
   `started_at` as the other parts are) and lists only the products READ on it (not in `unread_products` or
   `not_readable_products`; nothing when not fetched). A count from an older scan is never shown as the current one.
2. `DomainLicenceService.licences` appends, after the held, committed-but-not-held and Archived User rows, one row for each
   SKU not already listed that **has a declared price** (`prices.overrides`) **or is the SKU of an open
   `ADDON_ON_IDLE_SEAT` finding**. Such a row has `seenOnLatestScan = false`, a `notSeen` reason, `listPrice` and
   `declaredPrice` as resolved for any row, `committedSeats = null`, `addOn` from `addOnOnlySkus`, and
   `seatsDeclarable = false` (a seat count needs a measured assignment). `seatCount` is sent as 0 and never shown.
   - `PRODUCT_UNREAD` when the SKU's product (the newest `addon_licence` row of that SKU in any kept scan) is unread or not
     readable on the add-on scan of point 1, or that scan's add-on read was not fetched; `NOT_HELD` otherwise.
   - The name: `skuNamesSeen`, else the SKU id.
3. These rows carry no seat count, so they never enter `unassigned` (whose rows need `committedSeats`), and nothing sums them.
   `isKnownSku` is unchanged: it already accepts any SKU a kept scan saw. A row whose SKU it refuses (every scan that saw it
   pruned) offers the rate dialog's remove action only.
4. `TenantSkuPriceDto` gains `seenOnLatestScan: Boolean = true` and `notSeen: String?` (`PRODUCT_UNREAD` | `NOT_HELD`).
   `SkuPriceList` shows "—" in the Seats column for such a row, and under its name, verbatim:
   - `PRODUCT_UNREAD`: "Not seen on the latest scan: Google's list of {product name} licences could not be read." followed,
     when a rate is declared, by " Your rate is kept."
   - `NOT_HELD`: "Not seen on the latest scan." followed, when a rate is declared, by " Your rate is kept." (a NOT_HELD row
     can also come from an open add-on finding with no rate, or an override in a previous currency).

   `{product name}` is `AddOnProducts.name(productId)`, e.g. "AppSheet".

Costs if wrong: an extra row in Settings for a SKU the domain may have dropped, until the admin removes its rate.

**Tests.** `ProposalRulesTest`: a RELEASABLE finding with its product unread, not readable, or a null set raises no release;
read, it does; the review path is unchanged. An integration test: approve, run and undo an add-on release, then reconcile a
scan whose `addon_scan` lists the product unread: no new PROPOSED row of that key; the next scan that reads it raises one.
`SkuPriceRepositoryTest`: the newest add-on scan with AppSheet unread lists no AppSheet; with the read not fetched, no add-on
row and no fall-back to an older scan. `DomainLicenceServiceTest`: a declared AppSheet rate and an open finding's unpriced
SKU each give a not-seen row with its reason; `unassigned` is unchanged. `SkuPriceList.test.tsx`: the dash and both lines.
E2E: §6.

## 1. The questions (v1: 15 chips in four groups)

### 1.1 Rules every answer follows

- **One scan.** An answer is about scan S, the tenant's newest finished (COMPLETE or PARTIAL) scan, which is the scan Home
  shows. The request names S (§3); another scan is refused, so a finding last seen on a later scan can never make an older
  scan's answer read "none".
- **Same reader as the screen.** A list answer counts with the very query its link opens (`ScanResultRepository.seatRowCount`
  and `seatRows` with the People filter's parameters, `LeaverChecklistService.forScan`, `AdminLogTimeline`, the hygiene
  rows), so "4 accounts" opens a list of 4 (the brief's link rule, Rule 9). A figure is the one the screen shows
  (`SavingsReader`, `EditionFitService`, `DomainLicenceService`, `AgentController`'s add-on rule).
- **Unknown is never "none".** "No", "nobody", "every" and a zero are said only from a source that was read on S and
  complete for the question. A source unread, refused, partial, not recorded (a scan before its migration) or not yet
  possible (too early) gives `UNKNOWN`, `PARTIAL` or `NOT_YET`, and the sentence says which part could not be read.
  `AskTextTest` fails if an `UNKNOWN`, `PARTIAL` or `NOT_YET` answer's sentence starts with "No ", "Nobody", "None" or
  "Every".
- **A finding not seen on S** (kept open because its stage could not read on S) is listed with "last seen on the scan of
  {D}", never as current.
- **Figures and provenance (Rule 3, Rule 9).** Every figure is an `AskFigure`: value, unit (`COUNT` or `MONEY_MONTHLY`),
  currency, provenance and source. Counts are `MEASURED`. Money is `ADMIN_DECLARED` when every priced part is the admin's
  rate, `LIST_PRICE_ESTIMATE` when any part is a list price (the conservative label), and the answer's money parts are kept
  per provenance (`parts`). An `UNPRICED` licence is never summed; the sentence counts it. A sum is never made across
  currencies: only figures in the tenant's currency are summed, as Home does. In the sentence the provenance reads:
  `{prov}` = "at your rates", "at Google's list prices" or "at your rates and Google's list prices".
- **Items** are capped at 5, in a stated deterministic order; the answer says how many more there are and links the full list.
- **One click on.** Each item that has an open proposal (`ProposalRepository.openForSeats`) carries its id; an answer whose
  items have open releases offers "Review the {n} releases", which opens the existing Approve all dialog (§2.3).
- **Money in sentences** is `MoneyText.grouped(minor)` + " " + currency; dates are `SavingsLabels.longDate` in the tenant's zone;
  plurals are written as "{account/accounts}" below and resolved by count.
- **Every answer ends** with "From the scan of {S date}." and, when S is older than `RoutineScheduler.STALE_AFTER` (14 days),
  " This scan is {n} days old: run a scan to refresh."

### 1.2 Licences and money

#### `SAVINGS_WHEN` — "What can I save, and when?" (starred)

- **Source:** `SavingsReader.read(tenant, S).summary`, exactly as `BriefingFactsBuilder` builds Home's number: count =
  `licensedDormantSeatCount`; money = `realisableNow ?: realisableAtRenewal`; unpriced = `unpricedDormantSeatCount`;
  estimated when `byProvenance[LIST_PRICE_ESTIMATE] > 0`. Ignored count: open `IDLE_KINDS` findings holding a licence that
  the admin snoozed or ignored (the briefing's `idleIgnored` rule). Not judged: `unknownSeatCount`.
- **ANSWERED (count > 0):** "{n} idle {seat/seats} cost {X} a month {prov}." Then by plan:
  - FLEXIBLE: "On the Flexible plan, releasing them saves that from the next billing cycle."
  - ANNUAL_COMMITMENT with a future renewal date: "On your annual plan the bill drops only at renewal on {date}, if you renew
    for fewer licences."
  - ANNUAL_COMMITMENT without one: "On your annual plan the bill drops only at renewal, if you renew for fewer licences. Enter
    your renewal date in Settings to see when."
  - UNKNOWN: "When you save it depends on your plan: from the next billing cycle on Flexible, at renewal on an annual plan.
    Tell Radar your plan in Settings."

  Then, each only when above zero: "{u} of them hold a licence with no known price, so the figure leaves them out." "You
  asked Radar to leave {k} of them alone; they are still in the figure." When every idle seat is unpriced, the first
  sentence is "{n} idle {seat/seats} hold licences with no known price, so Radar shows no figure." and the plan sentence is
  left out.
- **ANSWERED (count = 0, nothing unjudged):** "No seat holding a licence is idle on this scan." (ruling 347: an account created inside the window is never idle, so "every account was used" over-claimed)
- **PARTIAL:** unjudged > 0 adds "{j} {seat/seats} could not be judged on this scan and are not counted." With count 0 the
  first sentence is "Radar found no idle seat among the accounts it could judge."
- **Items:** idle seats by monthly figure, highest first, then address; each "{email} · {X} a month · suspended" or
  "· no activity for {d} days", or "· no price known".
- **Next:** "Review the {r} releases" (open `RELEASE_LICENCE` proposals resting on `IDLE_KINDS` findings, not add-on
  releases (`AddOnRelease`), in the tenant's currency); "See the idle seats" → `/people?filter=IDLE` (§2.4); for an annual
  plan with a renewal date, "See the renewal plan" → `/home#renewal-plan`; otherwise "Set your plan" → `/settings#plan`.
- **Related:** `SUSPENDED_LICENSED`, `NEVER_USED`, `CHEAPER_EDITION`, `PAID_UNASSIGNED`.

#### `SUSPENDED_LICENSED` — "Which suspended accounts still hold a licence?"

- **Source:** `seatRowCount`/`seatRows(S, suspended = true, licensed = true)` (no state), the People filter
  `SUSPENDED_LICENSED` (§2.4). Of those, DORMANT ones carry `savings_line` figures; a suspended seat used inside the window is
  ACTIVE and has none (ruling 186's case).
- **ANSWERED (n > 0):** "{n} suspended {account still holds a licence/accounts still hold licences}." When priced: "Together
  they cost {X} a month {prov}." Then, each when above zero: "{a} of them {was/were} used in the last {T} days, so Radar
  proposes no release for {it/them} yet." "{u} hold a licence with no known price."
- **ANSWERED (n = 0):** "No suspended account holds a licence."
- **Items:** by figure, highest first, then address: "{email} · {SKU name} · {X} a month", with "· used in the last {T}
  days" for an ACTIVE one; its open release, else its open Archived User review.
- **Next:** "Review the {r} releases"; "Open the leaver checklist" → `/people#leavers`; "See them in People" →
  `/people?filter=SUSPENDED_LICENSED`.
- **Related:** `LEAVERS`, `SAVINGS_WHEN`.

#### `NEVER_USED` — "Which licences were never used?"

- **Source:** `seatRowCount`/`seatRows(S, neverUsedOnly = true)` (People's `NEVER_USED`: ACTIVE seats inside the window with no
  use at all, holding a licence first seen 30+ days before S). Never signed in: those rows' `neverSignedIn`. Money: open
  `NEVER_USED_LICENCE` findings with `lastScanJobId == S`, summed when priced in the tenant's currency.
- **NOT_YET**, when no (seat, SKU) of the tenant was first seen 720 hours or more before S started (the predicate's own
  bound): "Radar calls a licence never used only after it has watched it for 30 days. It first saw your licences on {D}, so
  it can answer from {D + 30}."
- **UNKNOWN**, when `usageEvidenceComplete(S)` is false: "Some of this scan's usage reports were incomplete, so Radar cannot
  tell which licences were never used. The next complete scan will."
- **ANSWERED (n > 0):** "{n} {account holds a licence/accounts hold licences} that nobody has used in the 30 days or more
  since Radar first saw {it/them}." When priced: "{X} a month {prov}." When k > 0: "Nobody has ever signed in to {k} of
  them." Always: "Accounts unused for more than {T} days are counted as idle instead."
- **ANSWERED (n = 0):** "No account in use holds a licence that nobody has used in the 30 days or more since Radar first saw it." (ruling 347; the idle note always follows)
- **Items:** by address: "{email} · {SKU names} · licensed since {first seen date}", "· never signed in" when so.
- **Next:** "See them in People" → `/people?filter=NEVER_USED`. No proposal: the rules propose only on idle seats, and a
  licence inside the window may belong to someone about to start.
- **Related:** `SAVINGS_WHEN`.

#### `CHEAPER_EDITION` — "Would a cheaper edition fit the whole domain?"

- **Source:** `EditionFitService.assess(tenant, S.id)`, the Home card's figure (feature 15). The question is about the whole
  domain because Business editions cannot be mixed (`docs/FEATURES.md` §5); there is no per-user version (Decided against).
- **ANSWERED, RECOMMENDED:** "Moving the whole domain from {current} to {target} would save about {X} a month {prov}." Then the
  card's facts: "Your domain uses {used} of storage; {target} includes {pool} for {seats} users." (and, from Plus, "Nobody
  used Vault in the last six months."), then the plan's timing as the card says it (`editionCopy`'s `when`, the same three
  sentences, built on the server). When `keptSeats < seats`: "The saving counts the {kept} seats left once the {c} already
  counted as idle or as shared mailboxes are removed." Items: the caveats, verbatim from `lib/edition.ts`, headed "Check
  before you switch:". RECOMMENDED without a figure (one of the two editions unpriced): "The whole domain would fit
  {target}'s storage, but no price is known for one of the two editions, so Radar shows no saving. Enter your rates in
  Settings to see one."
- **ANSWERED, FITS_CURRENT** (the engine then sends no target): STORAGE: "Your domain uses {used} of storage, more than a
  cheaper Business edition holds for {kept} users with 20% to spare, so {current} stays." VAULT_IN_USE: "Someone used Vault
  in the last six months, and Vault needs Business Plus, so Plus stays." NOT_CHEAPER: "A smaller edition would fit your
  storage, but it is not cheaper at the prices Radar has for your licences."
- **UNKNOWN, NOT_JUDGED:** STORAGE_UNKNOWN: "Radar could not read the domain's storage on this scan, so it cannot tell whether
  a smaller edition fits." VAULT_UNKNOWN: "Radar could not check Vault use on this scan, and leaving Plus depends on it."
- **ANSWERED, NOT_APPLICABLE:** NO_BUSINESS_EDITION: "Your domain is not on a Business edition, so Radar does not compare
  editions." MIXED_EDITIONS: "Your accounts are on more than one edition, so the question is not about one edition for the
  whole domain." CHEAPEST: "Your domain is on Business Starter, the cheapest Business edition." ALL_COUNTED: "Every seat is
  already counted as idle or as a shared mailbox, so no edition saving is left to count."
- The state and reason pairs are `EditionFitEngine`'s (checked 2026-11-20). A reason code not in this list is UNKNOWN with
  "Radar cannot judge this on this scan." and is logged.
- **Next:** "See the edition card" → `/home#edition-fit`. No proposal: changing edition is not an action Radar takes.
- **Related:** `SAVINGS_WHEN`.

#### `GEMINI_NO_ACTIVITY` — "Who has Gemini but no Gemini activity?" (paid)

- **Paid:** the AI seats screen is `@PaidFeature`, so for a free tenant the answer is `LOCKED` and carries no data: "Gemini
  licence use is part of the paid plan." with "Upgrade" (the existing upgrade flow).
- **Source:** `AiSeatRepository.scan`/`seats(S)`. FEATURES §1's limits hold: "no Gemini activity in Workspace apps", never
  "unused".
- **UNKNOWN:** no `ai_scan` row or `assignments_fetched` false: "Radar could not read the Gemini licences on this scan."
  `activity_fetched` false: "Radar could not read Gemini activity on this scan, so it judges no one."
- **ANSWERED (holders = 0):** "Radar found no Gemini add-on licence on your accounts."
- **ANSWERED (n > 0):** "{n} of {m} people with a Gemini licence show no Gemini activity in Workspace apps since {window
  start}." **ANSWERED (n = 0, all judged):** "All {m} people with a Gemini licence show Gemini activity in Workspace apps since
  {window start}." With n = 0 and some not judged (PARTIAL), the first sentence is "Of the {m − j} people with a Gemini licence
  Radar could judge, all show Gemini activity in Workspace apps." When n > 0 and priced: "Their licences cost {X} a month {prov}." else "No price is set for {SKU name}; enter what you pay in Settings
  to see what they cost." Always: "NotebookLM and the Gemini app are not in this log." **PARTIAL** when some are `NOT_JUDGED`:
  "{j} {is/are} not judged yet: {reason}" (`FIRST_OBSERVATION`: "Radar saw the licence for the first time on this scan";
  `ASSIGNED_RECENTLY`: "the licence was assigned recently"; `ACCOUNT_TOO_NEW`: "the account is new"; `ACTIVITY_UNAVAILABLE`:
  "the activity could not be read").
- **Items:** `NO_ACTIVITY_IN_APPS` seats by address: "{email} · {SKU name} · {price or 'no price set'}".
- **Next:** "See AI seats" → `/people/ai`. No proposal (the rules make none for `UNUSED_AI_ADDON`).
- **Related:** `ADDONS_ON_IDLE`.

#### `ADDONS_ON_IDLE` — "Which add-ons sit on unused accounts?"

- **Source:** open `ADDON_ON_IDLE_SEAT` findings, with Home's exclusions (OPEN admin state, kind not ignored, seat not
  ignored: `AgentController.addOnWatchLine`), and `addon_scan` of S. Priced as now (`DomainLicenceService.skuPrices`, ruling
  196); the sum only when every finding's SKU is priced in the tenant's currency (ruling 189: a partial sum understates).
- **UNKNOWN:** no `addon_scan` row: "This scan did not read add-on licences." Not fetched: "Radar could not read add-on
  licences on this scan."
- **ANSWERED (n > 0):** "{n} add-on {licence sits/licences sit} on suspended, archived or unused accounts." All priced: "They
  cost {X} a month {prov}." Else: "Set a price for each in Settings to see what they cost."
- **ANSWERED (n = 0, every product read):** "No add-on licence sits on a suspended, archived or unused account."
- **PARTIAL** (some products unread or not readable on S): adds "Could not read on this scan: {product names}. Add-ons of those
  kinds may be missing here, or out of date." With n = 0 the first sentence is "Radar found no add-on licence on a
  suspended, archived or unused account among the products it could read."
- Always: "Archived User and Vault Former Employee licences are meant for such accounts and are not counted."
- **Items:** by figure, highest first, then address: "{email} · {SKU name} · suspended / archived / no activity for {d}
  days · {price or 'no price set'}", "· last seen on the scan of {D}" for a finding not seen on S; its open release or review.
- **Next:** "Review the {r} add-on releases" (open releases `AddOnRelease` marks); "Set prices in Settings" →
  `/settings#licences` when any is unpriced.
- **Related:** `SUSPENDED_LICENSED`, `GEMINI_NO_ACTIVITY`.

#### `PAID_UNASSIGNED` — "Am I paying for licences nobody holds?"

- **Source:** `DomainLicenceService.unassigned(tenant)`: the admin's declared seats per SKU (`ADMIN_DECLARED`) against the
  assigned seats of the newest licence scan (`MEASURED`), add-on SKUs left out (ruling 184).
- **NOT_YET** (no seat count declared): "Google tells Radar who holds a licence, not how many you pay for. Enter the seats on
  your invoice in Settings and Radar will compare." Next: "Enter your seats" → `/settings#licences`.
- **ANSWERED** by `realisation`:
  - AT_RENEWAL, u > 0: "{u} paid {licence is/licences are} assigned to no one: {X} a month {prov} that you can drop at renewal{ on
    {date}}, if you renew for fewer licences."
  - NOT_BILLED: "On the Flexible plan Google bills per user, so a licence assigned to no one costs nothing." (with u > 0
    first: "{u} {licence is/licences are} assigned to no one.")
  - DEPENDS_ON_PLAN, u > 0: "{u} paid {licence is/licences are} assigned to no one. Whether {it costs/they cost} you anything
    depends on your plan: nothing on Flexible, {X} a month {prov} on an annual plan until renewal."
  - u = 0: "Every licence you declared is assigned: {c} paid, {a} held."
  - Unpriced lines: "{k} {licence has/licences have} no known price and {is/are} not in the figure."
  - Always: "Add-on licences are not compared."
- **Items:** per SKU with a declared count: "{SKU name}: you pay for {c}, {a} assigned".
- **Next:** "Check your seat counts" → `/settings#licences`.
- **Related:** `SAVINGS_WHEN`.

### 1.3 People and leavers

#### `LEAVERS` — "Who has left, and what is still to do?" (starred)

- **Source:** open `SUSPENDED_STILL_LICENSED` and `USER_GONE` findings last seen on S (the leaver set of ruling 220), and their
  checklists from `LeaverChecklistService.forScan(tenant, S)` with the summary of ruling 221.
- **ANSWERED (n > 0):** "{n} {leaver/leavers}: {s} suspended and still licensed, {g} gone since the last scan." (a part at 0 is
  left out). Items, suspended first, then gone, each by address: "{email} · suspended · {summary}" or "{email} · deleted on
  {D} · {summary}" (or "· gone after {goneAfter}" without a deletion date), with `{summary}` = ruling 221's "{k} of 4 steps
  seen in Google's admin log", "; {u} could not be checked" when so; and, for a deletion seen, the restore line from the
  checklist ("Restore by {E}: {N} days left." and its two variants). Each item links `/people#leaver-{seatId}` and its open
  release, Archived User review or departed-account review.
- **PARTIAL** (n > 0 only: the leaver set comes from the findings, not the log, so n = 0 stays a true answer): when S has no
  `admin_log_scan` row (ruling 267) or the whole log is unread, the items carry no step summary and the answer adds "Google's admin log was not read on this scan, so the offboarding steps are not shown." (not read) or
  "Google's admin log could not be read on this scan, so the offboarding steps could not be checked." (unread).
- **ANSWERED (n = 0):** "No suspended account still holds a licence, and no account has gone since the last scan." On S with no
  earlier finished scan: "No suspended account still holds a licence. This is the first scan, so Radar cannot yet tell who has
  gone."
- **Next:** "Open the leaver checklist" → `/people#leavers`; "Review the {r} releases" (the items' open releases).
- **Related:** `SUSPENDED_LICENSED`, `JOINED_LEFT`.

#### `JOINED_LEFT` — "Who joined or left since the last scan?"

- **Source:** `FindingRepository.createdByScan(tenant, S)` of kinds `NEW_USER` and `USER_GONE` (a returning account is not
  new; an archived one is not gone: `FindingProducers`' rules). P = the previous finished scan (`finishedOldestFirst`).
- **NOT_YET** (no P): "This is Radar's first scan of {domain}, so there is nothing to compare with yet. Ask again after the next
  scan."
- **ANSWERED:** "Since the scan of {P date}: {a} {account/accounts} joined, {g} {account/accounts} gone." (a part at 0 reads
  "none joined" / "none gone"; both 0: "Since the scan of {P date}, no account joined or left the directory."). The roster is
  read on every finished scan, so this is never unknown on S.
- **Items:** gone first, then joined, by address: "{email} · gone{, deleted on {D}}" or "{email} · joined, created {creation
  date}". A gone item links its review and `/people#leaver-{seatId}`.
- **Next:** "See People" → `/people`.
- **Related:** `LEAVERS`.

#### `LAST_LOGIN_WRONG` — "Who looks inactive by last sign-in but is working?"

- **Source:** `seatRowCount`/`seatRows(S, lastLoginMisleadingOnly = true)`, People's `MISSED_BY_LAST_LOGIN` (ACTIVE, and a last
  sign-in older than the threshold or none recorded). The detail is `SeatExplainer`'s sentence for the seat, the same text
  People shows.
- **ANSWERED (n > 0):** "{n} {person is/people are} in use although their last sign-in is more than {T} days old, or not
  recorded. Judged by last sign-in alone, as most tools do, they would look inactive." Then: "Radar reads what people
  do in Gmail, Drive, Chat and mail apps, not only sign-ins."
- **ANSWERED (n = 0):** "Everyone Radar judged active has also signed in within {T} days."
- **Items:** by address: "{email} · {SeatExplainer sentence}".
- **Next:** "See them in People" → `/people?filter=MISSED_BY_LAST_LOGIN`. Nothing to approve: it is a reason not to.
- **Related:** `SAVINGS_WHEN`.

### 1.4 Security

The hygiene answers read `HygieneRepository.scan`/`seats(S)` and count only active accounts (not suspended, not archived, in
the report), as `HygieneEngine.summarise` does. Not READY (`NOT_RECORDED`, `UNAVAILABLE`) is UNKNOWN: "Radar could not read
Google's account report on this scan, so it cannot say who {uses 2-step verification/holds an admin role}." Every hygiene
answer names its date: "(Google's account report of {reportDate})".

#### `ADMINS_NO_2SV` — "Which admins have no 2-step verification?" (starred)

- **Counted:** admins = `admin == true`; without 2SV = `twoSvEnrolled == false`; unknown = admins with `twoSvEnrolled == null`;
  unknown status = active accounts with `admin == null`.
- **ANSWERED (n > 0):** "{n} of {a} admin {account has/accounts have} no 2-step verification (Google's account report of {date})."
- **ANSWERED (n = 0, none unknown):** "Every admin account uses 2-step verification: {a} of {a} (Google's account report of {date})."
- **PARTIAL:** "For {u} admin {account/accounts}, Google's report did not say." / "Google did not say whether {v} {account
  holds/accounts hold} an admin role." With n = 0 the first sentence is "Of the {a − u} admin accounts Google reported on,
  all use 2-step verification."
- Then, domain-wide, from the same rows: "Across all {k} active accounts, {m} {has/have} none." and, when any of them has
  `twoSvEnforced == false`, "Google reports it is not enforced for {e} of them."
- **Items:** admins without 2SV, super admins first, then by address: "{email} · super admin" / "· admin role".
- **Next:** the open `NO_2SV` domain review, if any ("Review"); "See account hygiene" → `/security#account-hygiene`; "Open
  2-step verification in the Admin console" → `ProposalRules.CONSOLE_2SV`.
- **Related:** `WHO_ADMINS`.

#### `WHO_ADMINS` — "Who can administer the domain?"

- **Counted:** active accounts with `admin == true`; super admins = `superAdmin == true`; the super admins' `lastSignInAt`; open
  `SOLE_SUPER_ADMIN`, `SUPER_ADMIN_NOT_SIGNING_IN` and `ADMIN_ROLE` (`newSinceLastScan`, with `grantedOn`) findings.
- **ANSWERED:** "{a} {account holds/accounts hold} an admin role, {s} of them super {admin/admins}." When `SOLE_SUPER_ADMIN` is
  open: "Only one account can administer everything. If it is locked out, Google support is the only way back." When unknown
  status > 0: "Google did not say whether {v} {account holds/accounts hold} an admin role." (PARTIAL).
- **Items:** super admins first, then by address: "{email} · super admin{ · last signed in {date}}" / "{email} · admin role{ ·
  new since the last scan{, given on {grantedOn}}}". A super admin's sign-in date is shown only when Google gave one; never
  "never".
- **Next:** the open reviews on those findings; "Open admin roles in the Admin console" → `ProposalRules.CONSOLE_ROLES`.
- **Related:** `ADMINS_NO_2SV`, `ADMIN_CHANGES`.

#### `FORWARDING_OUTSIDE` — "Whose mail is forwarded outside the domain?"

- **Source:** `ForwardingRepository.scan`/`rows(S)` (feature 14: forwarding turned on in the 180-day window; only the outside
  domain is kept).
- **UNKNOWN:** no row or not fetched: "Radar could not read Google's sign-in log on this scan, so it cannot say whether anyone
  forwards mail outside your domain."
- **ANSWERED (n > 0):** "{n} {person/people} turned on automatic forwarding to an address outside your domain since {window
  start}. The log shows when it was turned on, not whether it is still on."
- **ANSWERED (n = 0):** "Nobody turned on forwarding to an outside address since {window start}." (the Security card's words).
- Always: "Mail routing an admin set up is in the admin log: ask \"Was anyone's mail exported, monitored or rerouted?\""
- **Items:** by date, newest first: "{email} · to {domain} · turned on {date}"; its open forwarding review.
- **Next:** "See forwarding" → `/security#forwarding`.
- **Related:** `MAIL_ACCESS`.

### 1.5 Admin changes

Both read Google's admin log through `AdminLogReader` (spec 2026-11-19 admin log). No `admin_log_scan` row on S (ruling 267):
UNKNOWN, "This scan did not read Google's admin log." The whole log unread: UNKNOWN, "Google's admin log could not be read on
this scan, so Radar cannot say what changed. That does not mean nothing did."

#### `ADMIN_CHANGES` — "What changed in the Admin console since the last scan?" (starred)

- **Source:** `AdminLogReader.briefing(tenant, S)` (the facts of "new on S", ruling 199 and 245) and `newOn(tenant, S)` for
  the items, through `AdminLogTimeline.build`.
- **ANSWERED:** the `ADMIN_LOG` lead sentence exactly as Home's `adminLogLine` and the email say it ("In Google's admin log
  since {D}: {bits}." or the first-look form), from the same `BriefingAdminLog`; the plan extracts that sentence into a
  function of `BriefingAdminLog` and the zone if it needs more today. With the part empty: "No admin changes of the kinds Radar
  reads since {D}." (first look: "in the 7 days before this scan").
- **PARTIAL** (`incomplete`): adds "Part of the log could not be read on this scan." With the part empty the first sentence is
  "Radar found no admin changes since {D} in the part of the log it could read."
- **Items:** the newest 5 timeline rows built from the new events made by a person (`actor_kind` not `SYSTEM`, ruling 231),
  newest first: "{time, tenant zone, d MMM HH:mm} · {timeline sentence}". Settings rows are the timeline's grouped row.
- **Next:** "See admin changes" → `/security#admin-changes`; `/security?adminLog=full#admin-changes` (the 6-month view) when a listed change is 30 days or more before the read's end (ruling 366).
- **Related:** `WHO_ADMINS`, `MAIL_ACCESS`.

#### `MAIL_ACCESS` — "Was anyone's mail exported, monitored or rerouted?"

- **Source:** S's admin-log view, names `CREATE_EMAIL_MONITOR`, `DELETE_EMAIL_MONITOR`, `REQUEST_MAILBOX_DUMP`,
  `MAIL_ROUTING_DESTINATION_ADDED`, `MAIL_ROUTING_DESTINATION_REMOVED` (180-day groups), W = ruling 269's "since" (the later of
  the scan's window start and today − 180 days).
- **ANSWERED (n > 0):** "Google's admin log since {W} shows {bits}." with bits, each when above zero, joined with ", ": "{e}
  mailbox {export/exports} requested", "{m} email {monitor/monitors} set up", "mail of {r} {account/accounts} routed to another
  address". Then: "Gmail delegation and a person's own forwarding are not in the admin log."
- **ANSWERED (n = 0, every name and `RENAME_USER` read):** "No mailbox export, email monitor or mail routing is in Google's admin
  log since {W}." and the delegation sentence.
- **PARTIAL** (any of these names, or `RENAME_USER`, unread): "Part of the log could not be read on this scan, so some of these
  may be missing." With n = 0 the first sentence is "Radar found none since {W} in the part of the log it could read."
- **Items:** newest first, the timeline sentences of these events ("admin@… requested an export of small@…'s mailbox"), with
  monitor removals and route removals shown as the timeline shows them.
- **Next:** "See admin changes" → `/security?adminLog=full#admin-changes`, the 6-month view the count is of (ruling 366); also the list's link.
- **Related:** `FORWARDING_OUTSIDE`, `ADMIN_CHANGES`.

## 2. Where it lives, and how it is used

### 2.1 A section on Home, under the lead

Ask Radar is part of the agent, so it exists only with `AGENT_ENABLED` (off, the section is absent and the endpoint is 404, as
every agent route). It is a section of Home, directly under the agent's lead card and above the proposals: the lead says what
Radar noticed, the chips are what an admin asks next, and the proposals stay one scroll below. Not its own screen or a sixth
navigation item: a separate place to go is the "slower than clicking" failure, and every answer's detail already has a home
(People, Security, Settings, the cards on Home) that the answer links to.

- **Collapsed** (the default): heading "Ask {agent name}" (or "Ask your agent" when unnamed), the intro line, the four starred
  chips in one row (wrapping on a phone), and a "More questions" button.
- **"More questions"** expands, in place, all 15 chips in their four groups, each group under its own heading (§5). The state is
  remembered per browser (`localStorage`, wrapped in try/catch; without it, collapsed).
- **A chip asks.** No typing in v1. The pressed chip is marked (`aria-pressed="true"`) and the answer card opens directly under
  the chips. Pressing another chip replaces the answer; pressing the open one again closes it.
- **Deep link:** `/home?ask={QUESTION_ID}` opens Home with that answer (the chip strip expands if the question is not starred),
  scrolled into view. A chip press updates the address with `replace`, as People's filter does, so reload and back work.

### 2.2 The answer card

In order: the question as the card's heading; a state icon with text for UNKNOWN, PARTIAL, NOT_YET and LOCKED (an info icon,
never the error colour: not knowing is not a fault); the sentence; each money figure's provenance as a chip after the sentence
("your rate", "list price", "your rates and list prices", "counted"), the same words the app uses elsewhere; the notes; the
items (up to 5) with each one's links; "and {k} more" with the full list's link; the next-step buttons; "How this was counted"
(a disclosure listing each figure with its provenance and source, e.g. "5 seats · counted · People, Idle, scan of 19 November
2026"; "72.00 EUR a month · list price · the idle figure, scan of 19 November 2026"); the footer "From the scan of {date}.";
the related questions as chips; and a close button.

While loading: a skeleton under the chips (`aria-busy`). A failed request: "Radar couldn't answer right now." with "Try again".
A 409 (§3): "A newer scan has finished. Reload to ask about it." with "Reload".

### 2.3 One click from acting, through the existing flow only

- An item's proposal opens through `/p/{id}` (the existing route: Home brings that card into view).
- "Review the {n} releases" (only with `AGENT_ACTIONS_ENABLED`) loads exactly the answer's proposal ids through
  `GET /api/v1/agent/proposals/{id}` and opens the existing `ApproveAllDialog` with those still `PROPOSED` (at most 200, the
  endpoint's cap; the button then says "Review the first 200 releases"). The dialog's list, total, plan wording, paid gate and
  confirm are unchanged; nothing is approved by the chip or the card. With actions off, the button is "See the {n}
  releases" and scrolls to the proposals.
- A REVIEW opens its card, where "I did this" is the existing control.

### 2.4 People filters the answers link to

Two filters join People's "More" menu so that a count and its list are the same seats:

| Value | Label | Request |
|---|---|---|
| `IDLE` | "Idle (dormant, holds a licence)" | `state=DORMANT&licensed=true` |
| `SUSPENDED_LICENSED` | "Suspended, still licensed" | `suspended=true&licensed=true` |

Both use parameters `SeatController` already takes; no backend change. The existing `DORMANT_SUSPENDED` stays (it is the
brief's and is narrower: dormant only).

Anchors the answers link to: Security gains section ids `account-hygiene`, `forwarding` and `admin-changes`; Home's cards
`edition-fit` and `renewal-plan`; Settings `plan` and `licences`. Each screen scrolls to the hash on mount and on `hashchange`,
as `Leavers` does (ruling 272), and only once the section is rendered.

### 2.5 Accessibility

- The section is a `section` labelled by its heading (h2). Groups are h3. Chips are buttons (MUI `Chip` with `clickable`,
  `component="button"`), in reading order, with `aria-pressed`; "More questions" has `aria-expanded` and `aria-controls`.
- The answer card is a `region` labelled by its heading (the question). When an answer arrives after a press, focus moves to
  that heading (`tabIndex=-1`); on a deep link it is scrolled into view without moving focus. A polite live region announces
  "Answer ready." or the failure text; the sentence itself is not announced twice.
- Every state and provenance is text, never colour alone. Links that leave the app (the Admin console) open in a new tab and
  say so in visually hidden text, as the timeline does. Escape closes the card when focus is inside it, and returns focus to
  its chip.
- Touch targets at least 44 px; chips wrap within the 16 px phone gutter, no horizontal scroll. Light and dark from the theme
  tokens; reduced motion: no expand animation (`usePrefersReducedMotion`).
- The copy is plain sentences of the app's register; no figure is an image.

## 3. API

**One parameterised endpoint**, under the agent's base so `AgentApiGuard` covers it:

```
GET /api/v1/agent/ask/{question}?jobId={uuid}   →  200 AskAnswerDto
```

- `{question}` is an `AskQuestion` id (§1); an unknown id is 404 (parsed by the controller, never Spring's 400 enum error).
- `jobId` is required: the scan Home shows. 404 if it is not the tenant's or not finished (as `/home?jobId=`). 409
  `{ "reason": "NOT_LATEST_SCAN", "latestJobId": … }` if a newer scan of the tenant has finished since: answers are only about
  the newest finished scan (§1.1).
- **Tenant scoping:** the tenant comes from the session (`http.tenantId()`) and nothing else; every repository call takes it.
  No session: 401.
- **Paid:** not `@PaidFeature`. `GEMINI_NO_ACTIVITY` answers `LOCKED` for a free tenant (billing's `isPaid`), with no items, no
  figures and no counts in the body.
- **The question list** rides on `HomeDto` (`ask: List<AskQuestionDto>`: id, group, text, starred, locked), so the chips cost no
  request and their words live in one place (`ask/AskText.kt`).

```
AskAnswerDto(
  question, jobId, scanOn, scanAgeDays,
  state: ANSWERED | PARTIAL | UNKNOWN | NOT_YET | LOCKED,
  sentence: String,                 // template text, never the model's
  notes: List<String>,
  figures: List<AskFigureDto>,      // value, unit COUNT|MONEY_MONTHLY, currency?, provenance MEASURED|LIST_PRICE_ESTIMATE|ADMIN_DECLARED|UNPRICED, parts?, source
  items: List<AskItemDto>,          // label, detail, seatId?, proposalId?, proposalKind?, href?
  moreCount: Int, listHref: String?,
  next: List<AskStepDto>,           // kind PEOPLE|SECURITY|SETTINGS|HOME|CONSOLE|PROPOSAL|APPROVE_ALL|UPGRADE, label, href?, proposalIds
  related: List<AskQuestion>,
)
```

**Why one endpoint:** one guard, one tenant check, one DTO and one test matrix; a question is a value, so the free-text step
(§4.2) chooses among the same values. Per-question endpoints would duplicate the scoping and the scan rule 15 times.

**Code.** Package `com.licencereclaim.ask`: `AskQuestion` (the enum: id, group, starred, paid, related), `AskText` (every
sentence of §1 and §5, the one place for copy), `AskAnswers` (pure: one function per question from its loaded inputs to an
`AskAnswer`, like `FindingProducers`), and `AskService` (loads each question's inputs through the existing readers and
repositories, then calls `AskAnswers`). `api/AskController.kt` maps it. Each answered question is logged once at INFO:
`ask answered question={ID} state={STATE} tenant={tenantId}` (the demand signal the owner's AI decision needs; ids and an
enum only, within what the logs already hold).

**No Google call, enforced.** `ArchitectureTest` gains a rule: nothing in `com.licencereclaim.ask` or `AskController` depends on
`GoogleWorkspaceClient`, `google.write`, `ActionExecutor`, any `insight` Bedrock class, or a repository method that writes
(the plan lists the read methods it uses). `AskServiceTest` runs every question with a `GoogleWorkspaceClient` that throws.

**Caching: none.** Every answer is computed on request from stored rows. A cache would be a second copy that a price change, a
plan change, an ignore rule or a decided proposal makes wrong between scans; the answers read all four. The browser keeps the
open answer only; pressing the chip again asks again.

**Performance bound.** Stored data only. Each answer runs at most eight queries, each keyed by `(tenant_id, scan_job_id)` or
the tenant, on existing indexes; list answers sort in memory over at most the domain's seats on S (Business plans cap at 300
users), and send 5. Budget: p95 under 300 ms on a 300-seat domain, checked in the integration test against the e2e fixture
scaled to 300 seats. No new index is expected; the plan adds one only if that test misses the budget.

## 4. What v1 does not do

### 4.1 Not in v1

- **No typing, no free text, no model.** `AI_ENABLED` is not read by this feature; the words are `AskText`'s.
- **No action from the answer itself.** Asking creates no proposal, decides none and writes nothing. The card opens the existing
  cards and the existing Approve all dialog; every gate (actions flag, paid, scope, fresh read, rate, stale scan) stays where it is.
- **No question with parameters** (an org unit, a threshold, a date range): each chip is one fixed question.
- **No per-app usage question** ("Plus seats with no Drive use in 60 days"): see "Decided against".
- **No history or trend question** (History is its own paid screen), no export of an answer, no answer by email, no saved
  question or routine.
- **Nothing Radar does not read:** groups, devices, Gmail delegates, file sharing. An answer says when that is the missing part.

### 4.2 How free text plugs in later, behind `AI_ENABLED`

Only if the owner turns AI on, and only as **routing**, the Tako pattern:

1. A text box appears under the chips only when `AI_ENABLED` and a new flag `AGENT_ASK_TEXT_ENABLED` are both on.
2. `POST /api/v1/agent/ask/route {text}` (paid, under the existing daily AI cap per tenant) sends Bedrock the admin's text and
   the catalogue of question texts, and nothing about the domain. The model must answer with one forced tool call,
   `choose_question(id)`, where `id` is an `AskQuestion` or `NONE`. Code checks it is in the catalogue.
3. The server then runs the same `AskAnswers` function and returns the same `AskAnswerDto`. The model writes no sentence and no
   figure, so there is nothing for a validator to check; if answers were ever reworded, it would be under a validator that
   allows only the answer's own figures (as `BriefingValidator` does), a separate decision.
4. `NONE`, a timeout, any error or the cap: "I can answer these questions:" and the chips. Never an open chat that cannot act.
5. Parameters (an org unit, a threshold) would come only here, as closed values the code validates, each a new spec.

The admin's text can name a person, so it is personal data in a prompt: this step falls under the agent spec's conversation
precondition (§6 and §11: Bedrock zero data retention confirmed) and needs the owner's decision on the spend. The text is not
stored. Until then, nothing in v1 depends on it.

## 5. Copy, verbatim

Answer sentences are in §1. The rest:

| Where | Text |
|---|---|
| Section heading | "Ask {agent name}" (no name: "Ask your agent") |
| Intro | "Answers come from your latest scan, counted by code. Nothing changes until you approve it." |
| Expand / collapse | "More questions" / "Fewer questions" |
| Group headings | "Licences and money", "People and leavers", "Security", "Admin changes" |
| Starred chips | `SAVINGS_WHEN`, `LEAVERS`, `ADMINS_NO_2SV`, `ADMIN_CHANGES` |
| State labels (beside the icon) | UNKNOWN "Could not check"; PARTIAL "Partly checked"; NOT_YET "Not yet"; LOCKED "Paid plan" |
| More items | "and {k} more" (the link: the answer's list link label) |
| Counting disclosure | "How this was counted" |
| Source line in it | "{value} · {counted / your rate / list price / your rates and list prices / no price} · {source}" |
| Provenance chips | "counted", "your rate", "list price", "your rates and list prices" |
| Item proposal links | release: "Review the release"; review: "Review"; Archived User review: "Archived User instead"; add-on release: "Review the release" |
| Approve-all button | "Review the {n} releases" / "Review the {n} add-on releases"; over 200: "Review the first 200 releases"; actions off: "See the {n} releases" |
| Console links | the link text in §1; visually hidden " (opens in a new tab)" |
| Footer | "From the scan of {date}." |
| Stale | "This scan is {n} days old: run a scan to refresh." |
| Related | heading "Ask next" |
| Close | button "Close", `aria-label` "Close the answer" |
| Loading | `aria-label` "Loading the answer" |
| Live region | "Answer ready." |
| Failure | "Radar couldn't answer right now." + "Try again" (with a named agent: "{name} couldn't answer right now.") |
| 409 | "A newer scan has finished. Reload to ask about it." + "Reload" |
| LOCKED | "Gemini licence use is part of the paid plan." + "Upgrade" |

"Radar" in §1's sentences is `AgentProperties.agentName`, "Radar" in production; the e2e and an unnamed agent read "your agent"
where the name stands alone ("Your agent couldn't answer right now.").

## 6. Testing, the stub, and what stays stubbed

**Unit** (`AskAnswersTest`, pure): every question in every state it has (§1), the zero case only from a read source, the
NOT_YET boundaries (`NEVER_USED` at 719 and 720 hours; `JOINED_LEFT` on a first scan), plural forms, the provenance word for
declared, list and mixed figures, no sum across currencies, the 5-item cap and its order, items not seen on S labelled with
their date. `AskTextTest`: no `UNKNOWN`, `PARTIAL` or `NOT_YET` sentence starts with "No ", "Nobody", "None" or "Every"; every
sentence of §1 and §5 is present once in `AskText`; the hygiene vocabulary test (no alarm words) covers it.

**Integration** (Postgres, Testcontainers): for each People-backed question, the answer's count equals `seatRowCount` of its
linked filter on the same scan, and its money equals `SavingsReader`'s, `EditionFitService`'s or `DomainLicenceService`'s
figure (Rule 9); `SAVINGS_WHEN` equals Home's `number`. The performance budget (§3) on 300 seats.

**Controller:** 401 without a session; another tenant's job 404; an unfinished job 404; a stale job id 409; an unknown question
404; agent off 404; `GEMINI_NO_ACTIVITY` LOCKED for a free tenant with no counts in the body; no Google client call
(`AskServiceTest`) and the `ArchitectureTest` rule.

**Frontend:** the strip, expand and its stored state, keyboard order, `aria-pressed`, focus on arrival, Escape, the deep link,
each state's label and icon text, provenance chips, items and "and {k} more", the approve-all button opening `ApproveAllDialog`
with exactly the answer's ids and no approval without its confirm, the 409 and failure texts, the two People filters' requests,
the hash anchors; light and dark snapshots.

**The e2e stub needs no new Google route:** Ask Radar calls nothing. It gains two scenarios so the unknown paths can be walked:
`hygiene-empty` (the Accounts usage report asked for the hygiene parameters answers with no rows and Google's partial-data
warning on every date, so `HygieneStage` records `NO_REPORT_DATA`) and `forwarding-refused` (403 on `applications/login`).

`docs/E2E.md` gains **step 11**, walked after step 10 (so the fixture is as step 10 leaves it, after its last `reset`, and a
fresh first scan has been forced):

- `POST /__stub/log/clear`, then ask all 15 chips from Home: `/__stub/log` stays at `total: 0`; `/__e2e/status` clean; no
  console error.
- Expected on the fixture's first scan: `SAVINGS_WHEN` 5 idle seats with Home's figure and "at Google's list prices", the plan
  sentence for no plan declared, `dormant1@`, `dormant2@`, `ghost@`, `leaver@`, `small@` as items, "Review the 5 releases"
  opening the dialog with those five; `SUSPENDED_LICENSED` `leaver@` and `small@` (not `nolicence@`), and People's new filter
  listing the same two; `NEVER_USED` NOT_YET with today's date + 30 (the clock does not move a scan's start, so its ANSWERED
  path is covered by the integration test only); `CHEAPER_EDITION` the storage reason; `GEMINI_NO_ACTIVITY` PARTIAL, `bob@`
  not judged yet ("Radar saw the licence for the first time on this scan"); `ADDONS_ON_IDLE` `dormant1@` AppSheet, `leaver@`
  Voice, `small@` Vault, "Set a price for each in Settings"; `PAID_UNASSIGNED` NOT_YET; `LEAVERS` `leaver@` "4 of 4 steps
  seen", `small@` "1 of 4"; `JOINED_LEFT` NOT_YET; `LAST_LOGIN_WRONG` `admin@` and `dave@`; `ADMINS_NO_2SV` "Every admin
  account uses 2-step verification: 1 of 1" and "Across all … active accounts, 1 has none"; `WHO_ADMINS` `admin@`, super
  admin, the sole-super-admin sentence and its review; `FORWARDING_OUTSIDE` `bob@` to `agency-outside.example`;
  `ADMIN_CHANGES` step 1's first-look sentence; `MAIL_ACCESS` `bob@`'s monitor, `small@`'s export, `leaver@`'s routing.
- `scenario/next`, force a rescan: `JOINED_LEFT` "1 account gone" with `erin@`, deleted today; `LEAVERS` adds her with the
  restore line; `SAVINGS_WHEN` deep link `/home?ask=SAVINGS_WHEN` opens and focuses nothing, scrolled into view.
- Set Business Standard's rate in Settings and an annual plan with a renewal date, rescan: `SAVINGS_WHEN` reads "at your
  rates" and the renewal sentence, with "See the renewal plan".
- `hygiene-empty`, rescan: `ADMINS_NO_2SV` and `WHO_ADMINS` UNKNOWN, "Could not check", no "Every". `reset`, then
  `forwarding-refused`, rescan: `FORWARDING_OUTSIDE` UNKNOWN. `reset`, then `admin-log-refused`, rescan: `ADMIN_CHANGES` and
  `MAIL_ACCESS` UNKNOWN, `LEAVERS` PARTIAL without step summaries. `reset`, then `addon-refused`, rescan: `ADDONS_ON_IDLE`
  PARTIAL naming AppSheet, the AppSheet item "last seen on the scan of …". `reset` after.
- A stale answer: press a chip, run a scan from another tab, press it again: the 409 text and Reload.

**Step 9 gains §0's checks**, after "undo: a `POST` puts it back": `addon-refused`, rescan: no new AppSheet release on Home or
in Activity's proposals (the undone one stays `EXECUTED`), the AppSheet finding open; Settings lists AppSheet Enterprise
Standard with "—" seats and "Not seen on the latest scan: Google's list of AppSheet licences could not be read. Your rate is
kept." and the rate set earlier. `reset`, rescan: the AppSheet row is back with its seat count, and a release of it is
proposed again.

**Stays stubbed, said plainly:** nothing Google-side is new, so no live check is needed for Ask Radar; the answers' correctness
on live data rests on the stored rows the existing features already proved live. Model routing (§4.2) is not built and not
exercised.

## 7. Privacy, the data inventory and the legal pages

**No change.** Ask Radar reads nothing new from Google and stores nothing: no table, no column, no migration, no evidence row, no
answer kept. The answers show the domain's own accounts to its signed-in admin, as People and Security already do, and contain
nothing those screens do not. No model is called and no new recipient receives anything. The one log line per answer holds an
enum, the question id and the tenant id, which `docs/DATA-INVENTORY.md`'s "What the application logs contain" already covers.
So `docs/DATA-INVENTORY.md`, the privacy policy, the DPA and `docs/OAUTH-VERIFICATION.md` are unchanged. §0 changes which stored
rows Settings shows, not what is stored. Free text (§4.2) would change this and is its own decision.

**Amended after the merge (ruling 570): one column.** V46 adds `scan_job.agent_reconciled_at`, a timestamp the agent's hook
writes when it has reconciled a scan's findings; Ask's finding-derived "none" waits for it. It holds no personal data (the
`scan_job` row in `docs/DATA-INVENTORY.md` names it with the scan's other timestamps) and is deleted with its scan.

**Deploy notes.** Expand-only: the release still running during a deploy ignores the column. V46 backfills it from
`finished_at` for finished scans a finding names and for each tenant's latest finished scan (ruling 570: the latest is marked
whether or not the hook ran on it, which answers it as ruling 360's grace already did). **Deploy with no scan in flight**
(`select count(*) from scan_job where status in ('QUEUED', 'ROSTER_READY')` is 0): a scan the old release finishes after V46
ran gets no marker. Should one slip through, `HookRecoverySweep` (ruling 571) reconciles it within minutes. **Rollback** to the
release before is harmless: it never reads the column, so nothing it does depends on it; scans it finishes get no marker, and
after rolling forward again those read "not finished" on `LEAVERS`, `JOINED_LEFT`, `ADDONS_ON_IDLE` and `WHO_ADMINS`' note
until the sweep reconciles them (unless they left an open finding), which never states a wrong "none".

## Decided against

- **Per-app usage questions** ("Business Plus seats with no Drive use in 60 days", the report's example). The dormancy engine
  judges an account from all its signals with confidence and complete-date rules; an absence of one app's signal is not a
  verdict it has made, some per-app timestamps cover only a recent window, and Business editions cannot be mixed per user
  (`docs/FEATURES.md` §5), so the answer could not be acted on. The actionable form is `CHEAPER_EDITION`.
- **Its own screen or navigation item.** Slower than the chip on Home, and the details live on existing screens.
- **One endpoint per question; a server cache; stored answers.** §3.
- **Model wording of answers**, even with AI on: the sentences are already plain, and wording is where a figure could drift.
- **A shared-mailbox, renewal-plan or banked-savings chip in v1.** Their cards on Home already answer them in place; the renewal
  plan is linked from `SAVINGS_WHEN`. Candidates for v2 if the log shows the chips are used.
- **"Everyone without 2-step verification" as its own chip.** It is `ADMINS_NO_2SV`'s second sentence and Security's table.
- **Answering about an older scan.** Findings are current state; an older scan's answer would mix them (§1.1).
- **Emailing an answer, or routing email replies to it now.** Step 3b (replies) is dropped for the freeze; if it returns, a reply
  can route to the same `AskQuestion` values.
- **Withdrawing an open add-on release on an unread scan (§0.1)** or a cool-down after an undo: ruling 181 already holds the
  approval, and a cool-down is a product decision of its own.

## What is uncertain

- §0.2's point 1 changes which scan Settings takes add-on SKUs from (the newest with an `addon_scan` row, read products only).
  It is the "proper fix" ruling 184 named, but it also means a whole add-on read that failed on the newest scan empties the
  add-on part of the list (bar declared and open-finding SKUs, shown as not seen) instead of showing an older scan's counts.
  I judged that the correct side; it is visible to an admin, so it is named here.
- The e2e expectations in §6 are derived from the fixture table in `docs/E2E.md`, not from a run; the walker corrects the
  checklist where the fixture says otherwise, never the code to fit the checklist.
- `JOINED_LEFT` relies on `createdByScan` for `NEW_USER` and `USER_GONE`; a `USER_GONE` resolves on the next scan (ruling 220),
  so the answer is right on S and gone by S+1, as intended.
- Re-proposing a release after its undo (on a scan that reads the product) is today's behaviour for every release, Workspace
  and add-on alike; an admin who undid a release may not want it proposed again next week. Not changed here.
- The 300 ms budget is a target from the fixture scaled to 300 seats, not a measurement on the live instance.
