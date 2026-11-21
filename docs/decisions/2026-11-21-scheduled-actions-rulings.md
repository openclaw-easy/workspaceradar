# Scheduled approved actions — rulings, preserved

Should-have item 14 of `reports/Competitor feature gap analysis.md`
([spec](../superpowers/specs/2026-11-21-scheduled-actions-design.md); plan `docs/superpowers/plans/2026-11-21-scheduled-actions.md`),
on branch `scheduled-actions-2026-11`. Numbered from 600 so they never clash with a parallel branch's record (the hook
marker's ended at 571). One line each, with what each costs if wrong. Read them before changing the matching code: several
look wrong until you know why. The format follows [the hygiene extras record](2026-11-20-hygiene-extras-rulings.md).

## Decisions made in design

### The model

600. **A schedule is an approval with a date, not a new state.** `state` stays `APPROVED`; `due_at` in the future keeps it out of `pendingApprovals`. Every existing rule about approved rows (withdrawal, the replaced admin's return, expiry, the unknown-outcome guards, retention) then applies unchanged. Costs if wrong: an `APPROVED` row that has not run reads as "waiting" in a place that does not know about schedules; the Home split (615) and the DTO's `schedule` are the guard.
601. **Only what can be approved today can be scheduled, and no eligibility rule moves.** Releases (Workspace and releasable add-ons) and, while ruling 91 is lifted, suspensions. The finding, `HIGH` confidence, the price and `writeBlocker` are the same; the executor judges them again on the day. Costs if wrong: none known; a narrower feature than the gap list's "leaver's last day" (602).
602. **No release on a still-active person's last day.** It would be the first write resting on no measured finding, and on the day the executor cannot tell "the last day has come" from "still working" (activity is expected; reports lag 1–5 days), so `SEAT_ACTIVE` would have to be waived. The offboarding order suspend → transfer → release is covered once the account is suspended. Left to the owner. Costs if wrong: an admin who wants it must suspend first, or come back after the last day.
603. **Due at 06:00 local on the chosen date, in the tenant's zone at scheduling.** Before the working day, with the undo at hand; a Monday run is in that day's 07:00 briefing. 06:00 avoids the night-time clock changes, and a test sweeps every zone to prove it. Costs if wrong: a leaver who works an early shift on a release date loses access at 06:00; the release date is the admin's.
604. **`due_at` does not follow a later time-zone change.** It is the instant that was approved; the card shows the zone it was scheduled in. Costs if wrong: an admin who corrects the zone sees the old zone's 06:00 on existing schedules, and can change the date.

### The window

605. **Earliest tomorrow; latest the day before renewal (annual), 90 days (otherwise), never past 366 days; 50 per date, 200 waiting.** After the renewal an annual plan pays for the seat for another year (CLAUDE.md §6 risk 1); on Flexible each month waited is billed, so a date months out is an intention, not one change; 50 is the daily rate and 200 the page Home reads. Costs if wrong: an admin wanting a date beyond 90 days on Flexible schedules it later.
606. **A run window of 72 hours, cut at the renewal for annual schedules; past it, `SCHEDULE_MISSED`, never a late run.** The date is part of what was approved; 72 hours rides out a weekend outage, a failed scan the next rescan repairs, or the daily rate. Stored as `run_by` at scheduling, so a renewal date edited later does not stretch it (609 holds instead). Costs if wrong: a schedule missed by a long outage waits for one click.
607. **No leaver date is suggested.** Radar holds no future last day; the dates it knows (suspension, deletion, transfer requested) are past, so they mean "now", and an offset from one would guess the admin's policy. Shown as context only. Costs if wrong: the admin types a date the app could have offered.
608. **On Flexible and Unknown, a chosen date says what waiting costs.** "Until then the licence stays assigned and is billed as now (about X a month)." Conservative on money: the delay is the admin's, and its price is said before they choose it. Costs if wrong: a sentence.

### Execution

609. **A plan type change, or an annual renewal date change, holds the schedule `PLAN_CHANGED`; a currency or price change does not.** The first two change when the saving lands, which is what the admin weighed; a price change changes only the figure's size. Held, not skipped: the release is still valid. Set at once by `OpenProposalFigures.figuresChanged` and checked again at the claim. Costs if wrong: an admin who corrects a renewal date by a day confirms each schedule again.
610. **The paid check moves to the claim, for every approval but an undo.** Approve checks paid at the click; a scheduled run can be months later, and a held immediate approval up to 14 days. `NOT_PAID` is re-evaluated each sweep. Undo stays unpaid (ruling 16). Costs if wrong: an approval held for a scan when the plan lapses no longer runs after it, where it did before; the admin renews or withdraws.
611. **A schedule ends only through the executor, so always with an evidence row.** `skipWhoseFindingResolved` and `skipProposedOnSeats` leave scheduled rows out; each scan's `preflightScheduled` runs the claim's own skip judgement (one function, `skipReason`) and records a `SKIPPED_CHANGED` row with no Google call. The admin hears a schedule will not happen when the reason appears, and Activity shows it. Costs if wrong: a preflight skip row in the action log for an action that never reached Google; its reason and empty calls say so, and the daily rate does not count it.
612. **`SCHEDULE_MISSED` is checked before `SCAN_STALE`, and both wait-for-the-admin holds leave the runner's queries.** A missed date needs no scan; `SCHEDULE_MISSED` and `PLAN_CHANGED` are excluded from `pendingApprovals` like `UNKNOWN_OUTCOME`, so they do not queue their tenant every minute. Costs if wrong: none known.

### Changing it

613. **Changing the date is paid like approving; withdrawing is never paid; the first approval's `decided_*` stay.** A new date is a decision about a change. `scheduled_at` records the latest date decision; no second "by" is stored, because only the approving admin can reach the row (a replaced admin is refused, ruling 37; another admin's approvals are returned, ruling 38). Costs if wrong: a lapsed domain cannot move a date, only withdraw.
614. **A returned approval loses its schedule.** `returnApprovalsOfReplacedAdmin` clears the seven columns and gives 14 days from now: the new admin never chose the date. Costs if wrong: the new admin schedules it again.
615. **Home splits `/proposals?state=APPROVED` by `schedule`, with no new `HomeDto` field.** As ruling 69 chose the list over a DTO field. Costs if wrong: none known.
616. **Email approvals stay immediate.** The confirm page is a no-script server form built for one click; a date field there needs validation and the plan sentences the app already shows. The page says when a row is already scheduled. Costs if wrong: a scheduling admin opens the app, one link away.
617. **Run now clears the schedule; the evidence of what ran then has none.** What ran was an immediate approval, and the row should not claim a date it ignored. Costs if wrong: the audit trail does not show that a date was once set; `scheduled_at` on the proposal is cleared too.
618. **Only a row that has a schedule can be rescheduled.** Turning a held immediate approval into a scheduled one would be a second meaning of the same endpoint; withdraw and approve again with a date. Costs if wrong: one extra click.

### Around it

619. **The renewal planner offers "Schedule these releases for {renewal − 7}" through the existing Approve-all dialog.** That is the feature-3 extension; the planner lists seats, the dialog lists the proposals on them, so the admin still sees exactly what is approved (ruling 6). Costs if wrong: none known.
620. **The briefing's `SCHEDULED` part is the template's only; there is no reminder email.** Not in `MODEL_PARTS`; names only with names in email on; at most five lines. A day-before email would be a new message kind with its own unsubscribe meaning. Costs if wrong: an admin with the weekly briefing off learns of a run from Home and Done recently, not in advance by email.
621. **No new feature flag.** Scheduling is part of approving, behind `AGENT_ACTIONS_ENABLED`. Costs if wrong: deploying it switches it on in production with the merge; the e2e step and the live check (spec §10.3) come first.
622. **V47, renumbered if another branch merges a V47 first.** Flyway refuses two files of one version. Costs if wrong: a renumber at merge time, nothing at run time.

## Rulings made during execution

623. **`MigrationSafetyTest` reads a check on new columns as additive, under two conditions.** V47's check is an `add constraint`, which the guard counted as destructive, though the release still running never writes the seven columns. The guard now drops an `add constraint ... check (...)` from its reading only when every word of the check names a column the same file adds to that table (or is `and`/`or`/`not`/`is`/`null`; a literal refuses), and one top-level `or` branch is a conjunction of `x is null`: then every row the old release writes passes. Any other check still counts, with a test for each shape. Costs if wrong: a check that fails the old release's writes ships; the two conditions are what rule that out, and `ProposalRepositoryTest` inserts a row with none of the columns.
624. **A reschedule clears every hold, not only the three new ones.** The row is `EXPIRABLE_APPROVED`, so never `UNKNOWN_OUTCOME`; `SCAN_STALE`, `RATE_LIMITED` and `SCOPE_REQUIRED` are re-judged by the claim on the day, and one left on a row moved to a later date would describe a moment that is no longer the one approved. Costs if wrong: none known; the claim sets a hold again if it still applies.
625. **A returned approval gets "14 days from now" only if it had a schedule.** Spec §4.3's expiry is there because a scheduled row's `expires_at` is counted from the end of its window, possibly months out; an immediate approval keeps the expiry it has today, so ruling 38's behaviour is unchanged. Costs if wrong: none known.
