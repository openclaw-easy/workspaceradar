# Scheduled approved actions: release on a date (2026-11-21)

Should-have item 14 of the prioritized build list in `reports/Competitor feature gap analysis.md`: "Scheduled approved
actions: release on date D (a leaver's last day, the week before renewal)". It extends `docs/FEATURES.md` feature 20
(approved actions) and feature 3 (the renewal planner). The competitors' versions are GAT Flow's "Delay workflow" step and
Florbs' wait-N-days. Design decisions were delegated to me by the owner. The bar is robustness and correctness, and on money
and on Rule 8 the conservative option wins. Branch `scheduled-actions-2026-11`. Nothing deploys without the owner.

**What does not change.** No new OAuth scope, no change to the consent screen, never a restricted scope. No new Google
write: `ArchitectureTest`'s three writes and its single-caller guard are unchanged, and `ActionExecutor` is still the only
code that reaches the writer. Nothing here is a use signal (Rule 2), and no verdict, price or savings total moves.

**Rule 8, stated for this feature.** A scheduled action is one specific change (this licence, on this seat) that the admin
approved, with the date as part of the approval. When the date comes, it runs only if the world still matches what was
approved: the same checks as an approval run today, plus three more (the plan is still paid, the plan and renewal date are
the ones it was scheduled under, and the time is still inside its window). Anything else holds it or skips it, with the
reason shown. Every run, and every skip, is an `action_evidence` row that carries the scheduled date beside the approval
and Google's answer.

**Migration:** one expand-only file, **V47** (`V47__scheduled_actions.sql`); V46 is the newest on master. If another branch
merges a V47 first, this one renumbers before it merges. Rulings start at **600**
(`docs/decisions/2026-11-21-scheduled-actions-rulings.md`).

## 1. What "scheduled" means

### 1.1 An approval with a date

A scheduled action is an ordinary approval (`state = APPROVED`) whose `due_at` is in the future. Nothing about it reaches
Google before `due_at`: the executor's queries leave out rows that are not due yet (§3.1). At `due_at` the 60-second action
sweep finds it and runs it through `ActionExecutor.claim` like any other approval. There is **no new state**: the
proposal's life stays `PROPOSED → APPROVED → EXECUTED / FAILED / SKIPPED_CHANGED`, or `DECLINED` / `EXPIRED` (ruling 600).

What can be scheduled is exactly what can be approved today:

- `RELEASE_LICENCE`, Workspace licences and releasable add-ons alike, whether the rules or the admin (People's Propose
  menu) made it.
- `SUSPEND_USER`, only while `AGENT_SUSPENSIONS_ENABLED` is on. It is off (ruling 91), so in practice only releases.
- **Not** an undo (`REASSIGN_LICENCE`, `UNSUSPEND_USER`): an undo puts back what the app changed and should run now.
  **Not** a `REVIEW`: it has no write.

No eligibility rule changes. A scheduled release needs the same open, `HIGH`-confidence dormancy or suspended-still-licensed
finding a release needs today, and the executor judges it again on the day (§3; ruling 601). Releasing the licence of a person who is
still working, before their last day, is **not** in this design (§10 and ruling 602; the one question for the owner).

### 1.2 The date, the time and the zone

The admin picks a **date**, `scheduled_for`. The zone is the tenant's (`tenant.time_zone`, Europe/Berlin until set) at the
moment of scheduling, stored as `scheduled_zone`. The action is due at **06:00 local time** on that date:
`due_at = ZonedDateTime.of(scheduled_for, 06:00, scheduled_zone).toInstant()` (ruling 603).

- 06:00 puts the release before the working day, so the admin sees it in the morning with the undo at hand. A Monday
  06:00 run is also counted by that day's 07:00 weekly briefing in "What I did".
- Clock changes are made at night (the EU at 01:00 UTC, North America at 02:00 local), so 06:00 should not land in a gap
  or an overlap. `ScheduleRulesTest` checks that rather than trusting it: for every zone `ZoneId.getAvailableZoneIds()`
  lists, over the next two years of its rules, it prints any zone whose 06:00 falls in a transition, and pins the fallback
  on that zone. The fallback is the `java.time` rule: a gap moves the time forward by the gap's length, an overlap takes
  the earlier offset. Either way `due_at` is one instant and the action runs once.
- `due_at` is fixed once stored. Changing the tenant's time zone in Settings afterwards does not move it: the card keeps
  showing the date and zone it was scheduled in (ruling 604).

### 1.3 How early, how late, how many

All dates are computed in the tenant's zone at the moment of scheduling (`today` = the local date now).

| Limit | Value | Why |
|---|---|---|
| Earliest date | `today + 1` | Today is what "Now" means |
| Latest date, `ANNUAL_COMMITMENT` with a renewal date after `today + 1` | the renewal date − 1 day | A release after the renewal date pays for the seat for another year (CLAUDE.md §6 risk 1) |
| Latest date, otherwise | `today + 90` | On Flexible every month waited is billed; a date further out is a standing intention, not one approved change |
| Absolute latest | `today + 366` | Bounds a wrong declared renewal date |
| `ANNUAL_COMMITMENT` with a renewal date that has passed, is today or is tomorrow | no date (`RENEWAL_DATE_PASSED`, 409; ruling 643) | No date is left before the renewal, and the declared date is most likely stale: "The renewal date has passed or is tomorrow; update it in Settings." |
| Scheduled actions due on one date, per tenant | 50 | The executor's daily rate (`ActionRules.MAX_PER_DAY`); a 51st would be held `RATE_LIMITED` past its day |
| Scheduled actions waiting, per tenant | 200 | `MAX_BULK` and the 200-row page Home and Activity read (rulings 69, 75) |

A date outside the window is refused (`DATE_OUT_OF_RANGE`, 400) and the dialog never offers one. A date that is full is
refused per proposal (`SCHEDULE_FULL`, 409) (ruling 605).

### 1.4 The run window and the expiry

Each scheduled row stores `run_by`, the latest moment it may still run:

- `run_by = due_at + 72 hours` (absolute hours, not local ones);
- for an `ANNUAL_COMMITMENT` tenant whose renewal date (at scheduling) is after `scheduled_for`: the earlier of that and
  00:00 local on the renewal date. A release scheduled "before renewal" never runs on or after it.

72 hours carries a schedule over a weekend outage, a failed weekly scan that the next scheduled rescan repairs, or the daily
rate. Past `run_by` the row is held `SCHEDULE_MISSED` and waits for the admin (§4): it never runs late by itself, because
"on 15 December" stops being what was approved some days later, and on an annual plan "before renewal" stops being true at
the renewal date (ruling 606).

`expires_at` on a scheduled row is `run_by + 14 days` (the proposal's usual lifetime, counted from the end of its window).
Ruling 7 then expires a missed row nobody rescheduled, which frees its key so the rules may propose it again.

## 2. Suggested dates

The Approve dialog offers at most three choices, and **Now** is the default.

1. **Now.** Today's behaviour, unchanged.
2. **The week before renewal**, `renewal date − 7 days`. Offered only when all hold: the plan is `ANNUAL_COMMITMENT`, a
   renewal date is declared, the proposal's figure is realisable `AT_RENEWAL` under that plan, and `renewal − 7 ≥ today + 1`.
   Why it is worth having: on an annual plan the seat is paid until renewal whether the licence is assigned or not (agent
   spec 2026-10-28 §4.1). Releasing the week before renewal costs nothing extra, lets the account keep its mailbox and files as long as
   possible (Google warns that removing a licence can lose data, ruling 93), and leaves a week to lower the licence count
   for the renewal in the Admin console, which the app cannot do. The sentence says exactly that (§5.1).
3. **On a date**: a date field bounded by §1.3.

**A leaver's last day is not suggested** (ruling 607). Radar knows no future last day: Google holds none, and nothing the app
reads carries one. The dates it does know are in the past: the admin log's suspension date (V43), a deletion date, the
leaver checklist's "transfer requested". A past date means "now", and any offset from it (30 days after suspension, say)
would be a guess at the admin's own policy. So a suspended leaver's card shows "Suspended on {date} (Google's admin log)."
when the log has it, as context beside the date field, and suggests nothing.

On `FLEXIBLE` or `UNKNOWN` plans a chosen date carries one more sentence, because waiting costs money there: "Until then the
licence stays assigned and is billed as now (about {figure} a month)." (`UNKNOWN`: "may be billed as now"). No figure, no
sentence (ruling 608).

## 3. Execution at the due time

### 3.1 Which rows the executor sees

`ProposalRepository.pendingApprovals` and `tenantsWithPendingApprovals` gain two conditions:

- `(due_at is null or due_at <= now)`: a scheduled row is invisible to the runner until it is due;
- `hold_reason not in ('UNKNOWN_OUTCOME', 'SCHEDULE_MISSED', 'PLAN_CHANGED')`: the two new holds wait for the admin, not
  for the next sweep, so a missed schedule does not queue its tenant every minute (ruling 612).

Order: `coalesce(due_at, decided_at), decided_at, id`. Rows due together run in the order the admin approved them, and
approve-all's microsecond spacing (ruling 10) still orders a bulk schedule.

There is no new scheduler. The existing sweep (`AGENT_ACTION_SWEEP_INTERVAL_MS`, 60 s) picks a row up within a minute of
`due_at`, and after a restart within a minute of the process coming back.

### 3.2 The checks, in order

`ActionExecutor.claim` keeps its order and inserts four checks. The new ones are in bold; the others are today's.

1. Not `APPROVED`, or held `UNKNOWN_OUTCOME`, or an unknown action exists → nothing (rulings 21, 26).
2. Past `expires_at` → `EXPIRED` (ruling 7).
3. A `REVIEW` → nothing.
4. **Scheduled and `now ≥ run_by` → hold `SCHEDULE_MISSED`.** Before the scan check, because a missed date needs no scan to
   be missed, and a row stuck behind a stale scan past its window should say "missed", not "waiting for a scan".
5. **Not an undo, and `Entitlement.isPaid(tenant)` is false → hold `NOT_PAID`.** Re-evaluated on every sweep, so a renewed
   plan clears it inside the window. This applies to every approval, not only scheduled ones: an approval held for a scope
   or a scan can wait up to 14 days today, and it should not run on a plan that has since lapsed either. Undo stays
   unpaid (ruling 16) (ruling 610). Before the scan's age (ruling 655): a lapsed plan has no rescans, so "run a scan" would hide
   the hold the admin can act on, and the briefing counts `NOT_PAID`. The entitlement is read once per sweep, and a row held
   for it builds no context (ruling 656).
6. Not an undo, and the newest finished scan started more than 8 days ago → hold `SCAN_STALE`.
7. The skips (`SUSPENSIONS_OFF`, `SEAT_GONE`, `FINDING_RESOLVED`, `ProposalRules.writeBlocker`, `PRODUCT_UNKNOWN`,
   `SEAT_NOT_ELIGIBLE`) → `SKIPPED_CHANGED` with an evidence row, as today.
8. **Scheduled, and the tenant's plan type differs from `scheduled_plan`, or the plan is `ANNUAL_COMMITMENT` and the renewal
   date differs from `scheduled_renewal` → hold `PLAN_CHANGED`.** The money effect the admin approved is no longer the one
   that would happen. The release itself is still valid, so it waits for the admin to confirm the date rather than being
   skipped (ruling 609).
9. Rate (`RATE_LIMITED`), then scope (`SCOPE_REQUIRED`), then the hold cleared and the claim, as today.

Outside the lock nothing changes: the identity read by Google id, the licence or user read, then the one write, each
verbatim in the evidence row. "Fresh read before write" holds at the due time exactly as it holds now.

The claim copies the schedule onto the evidence row (`scheduled_for`, `scheduled_zone`, `due_at`, `scheduled_at`), so the row
keeps it after the proposal is pruned (Rule 8), and the moment of a Run now (`run_now_at`, ruling 657).

### 3.3 A scan before the date

A scheduled release can wait for months. Each scan between approval and due date judges it again, so the admin hears that
a schedule will not happen when the reason appears, not on the day:

- `skipWhoseFindingResolved` and `skipProposedOnSeats` leave out every row with `scheduled_for` set (ruling 611).
- After them, under the tenant lock the scan hook already holds, `ActionExecutor.preflightScheduled(tenant, job, now)`
  runs step 6's skip judgement on every scheduled row not yet claimed (due or not). It makes no Google call. A skip is
  recorded as the claim records one: an `action_evidence` row with outcome `SKIPPED_CHANGED`, its reason and the schedule,
  and the proposal `SKIPPED_CHANGED`. So a schedule only ends through the executor, and its end is always on Activity's
  Actions tab and in Home's Done recently ("Not done: …").
- A preflight skip row does not count toward the daily rate (`countSince` counts only rows that called Google, as today).
- The step-6 judgement is one function (`ActionExecutor.skipReason`), called by `claim` and by `preflightScheduled`, so the
  two cannot drift (ruling 34's "one function", extended).

The figures are not touched: `OpenProposalFigures` leaves `APPROVED` rows alone (ruling 61), and a scheduled card shows its
figure as approved, labelled "as priced when you scheduled it".

### 3.4 A plan change before the date

`OpenProposalFigures.figuresChanged` already runs under the tenant lock on every plan, renewal-date, currency or price
change. It also sets `PLAN_CHANGED` on every scheduled row that is only waiting and whose `scheduled_plan` /
`scheduled_renewal` no longer match the tenant (same rule as §3.2 step 8), so Home and the briefing say so at once. Step 8
stays at the claim as a guard: a plan written some other way is caught on the day. A currency or price change alone does
not hold (ruling 609).

### 3.5 Failure modes

| What happens | Effect |
|---|---|
| The server is down at `due_at` | The first sweep after start runs it, if before `run_by`; after `run_by`, `SCHEDULE_MISSED` |
| Actions switched off (`AGENT_ACTIONS_ENABLED=false`) over the due time | Nothing runs while off; switched on before `run_by`, it runs; after, `SCHEDULE_MISSED` |
| The newest scan is older than 8 days on the day | `SCAN_STALE` until a scan lands, inside the window; else `SCHEDULE_MISSED` |
| The finding resolved (the person used the account again) | Skipped at the first scan that shows it (§3.3): `FINDING_RESOLVED`, with evidence |
| The seat became an admin, the connected admin, active or not judgeable | Skipped at the first scan (§3.3) |
| The seat was deleted | The next scan no longer judges it, so its dormancy finding resolves → skipped at that scan; between scans, the identity read on the day answers 404 → `USER_GONE`, nothing written |
| The address was reused or renamed | Identity read on the day → `USER_ADDRESS_CHANGED`, nothing written (ruling 35) |
| Someone released the licence in the console | `skipReleasesOfLicencesGone` leaves approved rows alone (ruling 42); the licence read on the day finds nothing → `LICENCE_NOT_ASSIGNED`, nothing written |
| Automatic licensing turned on | Google refuses the `DELETE` → `AUTO_LICENSING_ON`, as today (ruling 92) |
| The plan lapsed | `NOT_PAID` until paid again inside the window; else `SCHEDULE_MISSED` |
| The plan type or (annual) renewal date changed | `PLAN_CHANGED` at once (§3.4), waits for the admin |
| Another admin connected | Returned to `PROPOSED` with its schedule cleared (§4.3) |
| The admin said "leave this seat / unit / kind alone" | Withdrawn, as any waiting approval (ruling 36) |
| 51 actions due on one day | Refused at scheduling (`SCHEDULE_FULL`); an immediate approval the same day can still push one into `RATE_LIMITED`, which clears inside the 72 hours |
| Google does not answer the write | `UNKNOWN_OUTCOME`, settled by the next scan, as today |
| DST change on the night before | `due_at` is an instant computed once; 06:00 is outside the transitions (§1.2) |

## 4. Changing the date, running now, withdrawing

### 4.1 Change the date, or run now

`PUT /api/v1/agent/proposals/{id}/schedule {scheduledFor: "2026-12-15" | null}`. `null` means **Run now**.

- Allowed on a row with a schedule that is only waiting (`EXPIRABLE_APPROVED`: no `RUNNING` claim, no unknown outcome),
  under the tenant lock the claim also takes, so one wins whole (ruling 36's reasoning).
- The gates are approve's: actions on, the suspension gate for a suspension, not a replaced admin (`SIGN_IN_AGAIN`), paid
  (402). Choosing a date is a decision about a change, so it is paid like approving one. Withdrawing is not (ruling 613).
- A date is validated by §1.3 against today and the tenant's plan **now**. The row is re-snapshotted: `scheduled_for`,
  `scheduled_zone`, `due_at`, `run_by`, `scheduled_plan`, `scheduled_renewal`, `scheduled_at`, `expires_at`. Any of
  `SCHEDULE_MISSED`, `PLAN_CHANGED` or `NOT_PAID` is cleared; the executor judges it again on the day.
- **Run now** clears every schedule column, sets `expires_at = now + 14 days`, clears the same holds, and calls
  `runner.runSoon`. The evidence row then carries no schedule: what ran is an immediate approval (ruling 617). It keeps the
  moment of the Run now (`run_now_at` on the proposal and the evidence row), and Activity says "Run now on {date}" (ruling 657).
- A date decided again (or Run now) on a row whose plan changed since it was scheduled re-prices the row at the plan now, so the
  approval records the figure that decision was made on; while it is held, the proposal carries `currentFigure`, and the
  dialog says what waiting costs on it (ruling 659).
- `decided_at` and `decided_by` stay the first approval's; `scheduled_at` records the latest date decision. The admin who
  changes the date is always the one who approved (a replaced admin is refused, and ruling 38 returns another admin's
  approvals), so no second "by" is stored (ruling 613).
- Confirming a `PLAN_CHANGED` row with its own date is a reschedule to the same date, allowed while that date is still
  ≥ tomorrow; otherwise the admin picks another date or Run now.

Only a row that already has a schedule can be rescheduled. Turning a held immediate approval into a scheduled one is not
offered: withdraw it and approve again with a date (ruling 618).

### 4.2 Withdraw

Unchanged: `decide(DECLINE)` → `withdrawApproval` while only waiting, reason "Approval withdrawn", the 90-day cool-down
(rulings 36, 76). Never paid.

### 4.3 Another admin connects

`returnApprovalsOfReplacedAdmin` (ruling 38) also clears the seven schedule columns and sets
`expires_at = now + 14 days` on what it returns to `PROPOSED`: the new admin never chose that date, and a returned row is an
ordinary open proposal again, priced again by `figures.refresh` (ruling 82) (ruling 614).

## 5. What the admin sees

### 5.1 The Approve dialog

Under the plan-effect sentence the dialog already shows, a **When** group (radio buttons):

- "Now" (default);
- "The week before renewal ({Tuesday 1 June 2027})", only under §2's conditions;
- "On a date" with a date field, `min`/`max` from `GET /api/v1/agent/schedule-options`.

With a date chosen, the explanation reads:

> Radar releases this licence on {Tuesday 15 December 2026} at 06:00 ({Europe/Berlin}). Until then nothing changes, and you
> can change the date or withdraw it. On the day it runs only if the account is still idle, the licence is still assigned,
> and your plan and renewal date are as they are now.

On the renewal suggestion, one more sentence: "The seat is paid until {renewal date} either way. Lower your licence count
for the renewal in the Admin console." On Flexible or Unknown, §2's cost-of-waiting sentence. The button reads "Schedule
release" instead of "Approve".

### 5.2 A scheduled card

Wherever an `APPROVED` card shows (Home, `/p/{id}`, Activity's Proposals tab):

- a chip "Scheduled · {15 Dec 2026}" and the line "Radar releases this on {Tuesday 15 December 2026} at 06:00
  ({Europe/Berlin})." with the figure "as priced when you scheduled it". The line is left out while the row waits for the admin
  (`SCHEDULE_MISSED`, `PLAN_CHANGED`, `NOT_PAID`) or actions are off, and reads "This was due on {date} at {time}." once
  `due_at` has passed (ruling 654);
- **Change date** (the same When group, minus Now), **Run now**, **Withdraw approval** (when `withdrawable`);
- a suspended leaver's "Suspended on {date} (Google's admin log)." when known (§2).

The three new holds, worded:

| Hold | Card text |
|---|---|
| `SCHEDULE_MISSED` | "This was due on {date} and could not run by {run_by date and time}. Nothing changed. Pick a new date, run it now, or withdraw it." |
| `PLAN_CHANGED` | "Your plan or renewal date changed after you scheduled this. Nothing will change until you confirm the date again." |
| `NOT_PAID` | "Approved actions are part of the paid plan, and this domain's plan has ended. It runs on its date if the plan is renewed before {run_by date}." |

### 5.3 Home

A **Scheduled** section after the pending approvals (ruling 69's section): scheduled rows that are neither run nor
skipped, soonest first, ten then "Show all". Held ones come first, with their hold. Home already reads
`/proposals?state=APPROVED`; it splits the rows by `schedule != null`, so it needs no new field (ruling 615). Done recently
shows a scheduled run or preflight skip as any other action, with "scheduled for {date}" after its title.

### 5.4 Activity and the CSV

- The Proposals tab's `APPROVED` rows carry the chip.
- The Actions tab and an action's detail show "Scheduled for {15 Dec 2026, 06:00 (Europe/Berlin)}; date set {21 Nov
  2026}" beside "Approved by {email} on {date}".
- The action log CSV (`GET /api/v1/agent/actions.csv`) gains one column at the end, `scheduled_for` (ISO date, empty when
  not scheduled). The frontend shares the column list through the existing fixture.

### 5.5 The renewal planner (feature 3)

- A planner row whose (seat, SKU) has a waiting scheduled release says "Release scheduled for {date}".
- Under the list, for an annual tenant with a renewal date and at least one open release among the planner's seats:
  **Schedule these releases for {renewal − 7}**. It opens the existing Approve-all dialog listing those open releases, with
  "The week before renewal" chosen. It is shown only when §2's conditions hold for that date (ruling 619).
- The planner's CSV gains `scheduled_for` as well.

### 5.6 The weekly briefing

A part **`SCHEDULED`** between `DONE` and `CHANGES`, by the template only (not in `MODEL_PARTS`; `stable()` drops it, as it
drops other code parts):

- "Coming up: {2} releases scheduled this week, the first on {Tuesday 15 December}." for rows due within 7 days of the send;
- "{1} scheduled release is waiting for you: {its hold in a few words}." for every held scheduled row;
- with names in email on, one line per row ("{address}: {SKU name} on {date}"), at most five, then "and {N} more";
  with names off, counts only. Never a figure that is not the row's own.

A week whose only news is this part is not a quiet week. The sample briefing never has it. There is no separate reminder
email the day before (§10; ruling 620).

### 5.7 The email confirm page (step 3a)

Email approvals stay **immediate**: the confirm page offers no date (ruling 616). Its `GET` for a row that has since been
scheduled says "Already approved for {date}. Change the date in the app." with the app link. The batch page reports such a
row as refused, "already scheduled for {date}". The email's own proposal list shows only `PROPOSED` rows, so a scheduled one
never appears there with a button.

## 6. Approve all with a date

`POST /proposals/approve-all {ids, scheduledFor?}`: one date for the whole list.

- A date outside §1.3's window is a 400 for the call (`DATE_OUT_OF_RANGE`); nothing is approved.
- Each id is judged as today, plus `SCHEDULE_FULL` once the date's 50 or the tenant's 200 is reached, in list order. The
  rest are approved, scheduled, dated a microsecond apart (ruling 10).
- `NOT_SCHEDULABLE` for an id whose kind cannot be scheduled (§1.1).
- The dialog offers "The week before renewal" only when every listed proposal meets §2; otherwise Now and On a date.
- Execution on the day: sequential, stopping at the first `FAILED`, as today (ruling 6).

## 7. Data: V47

```sql
alter table agent_proposal
    add column scheduled_for     date,
    add column scheduled_zone    text,
    add column due_at            timestamptz,
    add column run_by            timestamptz,
    add column scheduled_plan    text,
    add column scheduled_renewal date,
    add column scheduled_at      timestamptz,
    add constraint agent_proposal_schedule_ck check (
        (scheduled_for is null and scheduled_zone is null and due_at is null and run_by is null
             and scheduled_plan is null and scheduled_renewal is null and scheduled_at is null)
        or (scheduled_for is not null and scheduled_zone is not null and due_at is not null and run_by is not null
             and scheduled_plan is not null and scheduled_at is not null and run_by > due_at)
    );
create index agent_proposal_due_idx on agent_proposal (due_at) where state = 'APPROVED' and due_at is not null;
alter table agent_proposal add column run_now_at timestamptz;   -- ruling 657

alter table action_evidence
    add column scheduled_for  date,
    add column scheduled_zone text,
    add column due_at         timestamptz,
    add column scheduled_at   timestamptz,
    add column run_now_at     timestamptz;                     -- ruling 657
```

`scheduled_renewal` stays nullable inside a schedule (a Flexible tenant has none). `hold_reason` is plain text (V29), so the
three new values need no constraint change. Expand-only: nullable columns, one added check that every existing row passes,
one partial index (`MigrationSafetyTest`).

`HoldReason` gains `NOT_PAID`, `PLAN_CHANGED`, `SCHEDULE_MISSED`. `Proposal` gains `schedule: Schedule?`
(`data class Schedule(val scheduledFor: LocalDate, val zone: ZoneId, val dueAt: Instant, val runBy: Instant, val plan: PlanType,
val renewal: LocalDate?, val scheduledAt: Instant)`). `ActionRecord` gains the four evidence fields as `scheduled: ActionSchedule?`.

Retention is unchanged: an `APPROVED` row is never pruned (`pruneDecidedBefore` skips it), an expired one goes 365 days later,
and the evidence row 365 days after it finished.

## 8. API

| Endpoint | Change |
|---|---|
| `POST /proposals/{id}/decision` | `DecisionRequestDto` gains `scheduledFor`, read only with `APPROVE`: absent or `null` is now, an ISO date string a date, anything else (`""`, `" "`, a word, a number) a 400 `SCHEDULED_FOR_INVALID` with nothing approved (ruling 653). Refusals `DATE_OUT_OF_RANGE` (400), `SCHEDULE_FULL`, `NOT_SCHEDULABLE` (409) |
| `POST /proposals/approve-all` | `ApproveAllRequestDto` gains `scheduledFor` (§6), read as approve reads it (ruling 653) |
| `PUT /proposals/{id}/schedule` | **new**: `{scheduledFor: LocalDate?}` (§4.1); 204, or the refusals above plus `ALREADY_DECIDED` / `NOT_SCHEDULED` (409), 402, 404 with actions off |
| `GET /schedule-options` | **new**: `ScheduleOptionsDto(today, earliest, latest, latestReason: "RENEWAL" \| "NINETY_DAYS" \| "YEAR", beforeRenewal: LocalDate?, zone, dueTime: "06:00")`; 404 with actions off; 409 `RENEWAL_DATE_PASSED` when no date is left (ruling 643), which every dated approval and date change also answers |
| `ProposalDto` | gains `schedule: ScheduleDto?` (`scheduledFor`, `zone`, `dueAt`, `runBy`, `scheduledAt`), `suspendedOn: LocalDate?` (admin log, when known) and `currentFigure` (a waiting schedule whose plan changed: its figure under the plan now, ruling 659) |
| `ActionDto` | gains `scheduledFor`, `scheduledZone`, `dueAt`, `scheduledAt`, `runNowAt` (ruling 657) |
| `HomeDto` | unchanged (§5.3) |

All under `/api/v1/agent`. Writes pass `CurrentAdminGuard` (ruling 37) like every other write.

## 9. Privacy

No new personal data category. The schedule columns are dates, a zone, a plan type and times. No new email address is stored:
the decider is already `decided_by` / `approved_by`. `docs/DATA-INVENTORY.md` gains one sentence on each of the
`agent_proposal` and `action_evidence` rows ("the date an approved action is scheduled for, the zone and time it is due, and
when the date was set (V47)"), and the re-checked line at the top. The privacy policy and the DPA describe approvals and
evidence in general terms that already cover a date; they are re-read, and changed only if a sentence says approving runs at
once. No public copy says that today (ruling 79 checked), but the support page, `llms.txt` and the landing FAQ gain one
sentence: "You can also schedule an approved release for a later date, such as the week before your renewal."

## 10. Testing

### 10.1 Unit and integration

- `ScheduleRulesTest` (pure): the window for each plan (annual with a renewal date, annual without, Flexible, Unknown, a
  renewal date already past, renewal tomorrow), `due_at` at 06:00 on Europe/Berlin's DST Sundays, the every-zone transition sweep of §1.2,
  `run_by` both ways, the renewal suggestion's four conditions, `expires_at`.
- `ProposalDecisionServiceTest`: approve with a date stores the schedule and does not wake the runner; out of range 400;
  the 51st on one date and the 201st waiting are `SCHEDULE_FULL`; undo and review are `NOT_SCHEDULABLE`; free 402;
  reschedule re-snapshots and clears the three holds; Run now clears the schedule and runs; a replaced admin is refused;
  a row with a `RUNNING` claim is not rescheduled.
- `ActionExecutorTest`: not due → not pending; due → runs with both reads and the write, and the evidence row carries the
  schedule; `SCHEDULE_MISSED` before `SCAN_STALE`; `PLAN_CHANGED` on a plan or annual renewal change and not on a currency
  change; `NOT_PAID` on a scheduled and on an immediate approval, never on an undo; missed and plan-changed rows do not
  queue their tenant; `preflightScheduled` skips on a resolved finding, a gone seat, an admin seat, with an evidence row and
  no Google call, and leaves a still-valid row alone.
- `AgentScanHookTest`: a scheduled row survives `skipWhoseFindingResolved` and is ended by the preflight instead.
- `ProposalRepositoryTest`: the pending order; `returnApprovalsOfReplacedAdmin` clears the schedule; V47's check refuses a
  half-written schedule.
- `BriefingTemplateTest`: the `SCHEDULED` part's lines, names on and off, the five-line cap, the held line, not quiet.
- `AgentLinkControllerTest`: the confirm page's "Already approved for {date}".
- Frontend: `ApproveDialog.test.tsx` (the When group, each sentence, the renewal choice offered and not), `ProposalCard`
  (chip, the three holds, Change date / Run now), Home's Scheduled section, `ActionsTab` (the scheduled line), the CSV
  column fixture, `RenewalPlan` (the label and the button).

### 10.2 The local harness (`docs/E2E.md`, new step 14)

The `MutableClock` (`/__e2e/clock`) moves the executor's and the decision service's clock. Postgres's `now()` and the scan's
start stay on real time, so moving forward a few days keeps the newest scan fresh (it stays under 8 days).

1. Settings: Annual, renewal date 30 days out. Open a release on `/p/{id}`: the dialog offers "The week before renewal" with
   that date; schedule it. The card says "Scheduled"; `/__stub/log` shows no `DELETE`; Home's Scheduled section lists it.
2. Change the date to tomorrow. Move the clock to tomorrow 06:01 (`/__e2e/clock?date=…&time=06:01`), wait one sweep: the log
   shows the identity `GET`, the licence `GET` and the `DELETE`; Activity's Actions tab says "Scheduled for …". Undo works.
3. Schedule another for tomorrow, move the clock four days on: the card says it was missed, and nothing reached the stub.
   Run now: it runs.
4. Schedule a third, switch the plan to Flexible in Settings: the card says the plan changed, the dialog's Flexible
   sentence shows on Change date. Confirm a date: the hold goes.
5. `POST /__stub/scenario/reject-mail-app-keys`, rescan, schedule `dave@`'s release; `accept-mail-app-keys`, rescan: Done
   recently says it was not done because the account is in use, with an evidence row and no Google call.
6. A Monday (`/__e2e/clock?date=<next Monday>&time=07:05`) with the weekly briefing on and a release scheduled that week:
   `/__e2e/mail` shows "Coming up". The approve link of a since-scheduled proposal shows "Already approved for {date}".
7. Put the clock back (`POST /__e2e/clock`).

Stubbed: `NOT_PAID` (the harness domain is complimentary) and the per-day cap (the fixture has too few seats). Both are unit
tests.

### 10.3 Live checks before turning it on

None needs Google beyond what step 2 already proved: the writes are the same three calls. One check on the owner's tenant
after deploy: schedule a release on a test seat for the next day and see it run at 06:00 Berlin time with automatic
licensing off (ruling 92), then undo it.

## 11. Rollout

No feature flag of its own (ruling 621): scheduling is part of approving, behind `AGENT_ACTIONS_ENABLED` like approving. With actions off
the new endpoints answer 404 and approve with a date is refused `ACTIONS_UNAVAILABLE`, as approve is. Deploy after
`scripts/e2e-server.sh` and step 14 (owner's rule), with the owner's dispatch.

### Rolling back past this release

Added after the Batch A review (ruling 641). A build older than V47 must never start on a database this release has written,
until `infra/lightsail/rollback-past-v47.sql` has run:

- the older runner's `pendingApprovals` has no `due_at` condition, so it would release **every waiting scheduled approval
  within a minute**: changes the admin approved for a later date, run early, and on an annual plan possibly in a month that
  pays for the seat anyway (Rule 8, CLAUDE.md §6 risk 1);
- it reads `hold_reason` with `HoldReason.valueOf`, which throws on `NOT_PAID`, `PLAN_CHANGED` and `SCHEDULE_MISSED`;
- it never checks the plan is paid at run time, so an approval held `NOT_PAID` would run on a lapsed plan.

The file returns every approval that is only waiting and has a schedule or one of the three holds to `PROPOSED` (decision and
the seven schedule columns cleared, 14 days to live, as ruling 38 returns a replaced admin's approvals), leaves a claim in
flight or an unknown outcome to the older build's reaper and scan, and clears the three holds on any other row. It holds no
transaction control of its own and is safe to run again; `RollbackPastV47Test` runs it as written. The order:

1. `ssh ubuntu@<host> 'cd /opt/workspaceradar && docker compose stop app'` (nothing can schedule or run meanwhile);
2. `ssh ubuntu@<host> 'cd /opt/workspaceradar && docker compose exec -T db psql -U "$(grep ^DB_USER= .env | cut -d= -f2)" -d licencereclaim -v ON_ERROR_STOP=1 -1' < infra/lightsail/rollback-past-v47.sql`;
3. run the Deploy workflow on the older tag.

The cost: every waiting schedule is lost, and the admin approves again on the older build (with a date, once this release is
back). Stated beside ruling 600 in ruling 641.

**A weekly briefing queued but not sent** (Batch B review). The file changes proposals only, never `agent_message`. A weekly
queued before step 1 and not yet sent keeps the body it was rendered with, and its frozen facts keep their `scheduled` part
(an older build ignores the unknown field when it renders again). So it may still say "Coming up: … scheduled this week" or
name a row for a schedule the file has just returned to a proposal. Nothing runs because of it: the line is text, and the row
is now `PROPOSED`. A sweep sends a queued row within minutes, so this is rare. Before step 3, find any such row with
`select id, tenant_id, created_at from agent_message where sent_at is null and routine_kind = 'WEEKLY_BRIEFING' and jsonb_array_length(coalesce(facts->'scheduled'->'rows', '[]'::jsonb)) > 0`
(the part's rows are every row it counts, so an empty part has none).
If one is listed and the owner prefers no stale line, the row can be deleted, so that week sends no weekly. Otherwise it is
sent as it stands. The cost if left: one email says something is coming up that will not happen. The admin's Home shows the
row as a proposal again.

**`deploy.sh`'s automatic rollback.** When a new image does not become healthy, `deploy.sh` starts the image `.env` named
before it. On **this release's first deploy** that image predates V47. It is safe there only because the new image never
became healthy, so it served no request and nobody could schedule anything; but its action sweep may have run, so run step 2
above once after an automatic rollback on the first deploy (it changes nothing if nothing was scheduled or held). On every
later deploy the automatic rollback lands on this release or a newer one, which knows the columns. A **manual** rollback to an
older tag, once this release has been live, always needs the three steps. `deploy.sh` says so on every automatic rollback: it
cannot tell the two images' migrations apart, so it prints a line pointing at `rollback-past-v47.sql` each time (ruling 660).

## Decided against

- **Releasing a still-active person's licence on their last day.** It would be the first write resting on no measured
  finding (an undo rests on its own action), and on the day nothing can confirm the reason: the person is expected to be
  active until then, and the usage reports lag one to five days, so the executor's `SEAT_ACTIVE` blocker would have to be
  switched off for it. The usual offboarding order (suspend on the last day, transfer, then release) is covered: once the
  account is suspended, the next scan's suspended-still-licensed finding makes the release proposable, and it can be
  scheduled. **This is the question for the owner.**
- **A suggested leaver date from the admin log**, or from Google's 20-day restore window: a guess at the admin's own policy.
- **A date on the email confirm page**: a no-script server page with a date field, its validation and plan sentences, for a
  path built to be one click. The app is one link away.
- **A reminder email the day before**: one more kind of mail and unsubscribe semantics. The weekly briefing's `SCHEDULED`
  part and Home say what is coming.
- **Running a missed schedule late without asking**, and an open-ended window. The date is part of what was approved.
- **A rescan triggered before the due date**: quota, and paid tenants have weekly rescans; a stale scan holds and says so.
- **Recurring schedules or standing rules** ("release every suspended seat after 30 days"): they conflict with Rule 8's
  per-change approval and are an owner decision (gap analysis, "Don't build").
- **A time of day chosen by the admin**: the date is the decision; 06:00 is one fixed, explained time.
- **Moving schedules when the tenant's time zone changes**: `due_at` is what was approved.
- **Scheduling an undo or a review**: an undo should run now; a review has no write.
