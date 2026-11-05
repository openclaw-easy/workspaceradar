# New findings from the admin pain point research (2026-11-05)

Owner's request, 2026-11-05: build the features recommended in `reports/Google Workspace admin pain
points.md` and make the copy fixes. Design decisions are delegated (bar: robustness and correctness;
where dormancy, prices or evidence are touched, the conservative option wins). Scopes, spend and legal
text stay the owner's. Branch `agent-findings-2026-11`. Nothing deploys without the owner.

**No new scope, no change to the OAuth consent screen, no new audit log.** Everything reads the Directory and
the usage reports the app already holds. An optional read never fails a scan, and unknown stays unknown.

## Decided against, and why

- **External-sharing counts (report item 5): not built.** Google's reference for the customer Drive report
  describes `num_owned_items_with_visibility_*_added` as items with a create, upload, untrash or ownership event,
  and `_delta` as a net change in owned items. Neither says a file's sharing changed, so "3 files went public this
  week" would be a claim the data does not support (Rule 9). The Drive audit log could say it, but that is a fourth
  log beyond the justification saved with Google, which is the owner's call.
- **Leaver check, stage 2 (admin audit log): not built**, same reason.
- **Keep, archive or delete comparison: not built.** It needs an admin-declared Archived User price nobody has
  entered, and Google publishes none.

## 1. Copy fixes

**Annual release sentence** (`ProposalText.release`, annual branch). It promises a saving at renewal and names no step.
Google renews a commitment for the user accounts on that day, and the reduction needs an explicit choice. New sentence:

> Releasing it frees the seat for the next hire now. It lowers the bill only at renewal{ on D}, by up to X CUR a month,
> and only if you choose "Auto-renew my contract with fewer licenses" under Billing. Google renews for the user accounts
> you have that day, so a released account that still exists may still count: check before renewal.

The unknown-plan branch says the same in short: "...at renewal on an annual plan, if you renew for fewer licenses."
Whether an unlicensed account counts at renewal is unverified, so the sentence says "may".

**Two more renewal sentences**, the same over-promise: `BriefingTemplate.qualifier` says "can apply only at renewal on D, if you
renew for fewer licences", and `lib/banked.ts` says "from your renewal, if you renew for fewer licences". `BriefingValidator`
and `BriefValidator` reject model text that ties a saving to renewal without that condition. The same condition, each in its own
short form, is on `ReportHtml`, the savings label, the email's proposal line, the dashboard brief's template and the screens' figures. An edition move keeps every seat, so
there the condition is "if you choose it when you renew".

**"Shared inbox"** (`frontend/src/lib/mailbox.ts`): Google now uses that name for a feature that may use a licence.
Say "A Google Group with a Collaborative Inbox". The finding itself is unchanged; a licensed seat running Google's new
feature could still match, which is why its text keeps "Check who reads it first".

**Competitor claim** (`CLAUDE.md` §5): note that SysCloud's help pages put "no competitor joins activity to cost" in
doubt, and that it must not be published. The claim is not on any public page of ours.

## 2. Renewal reminder

`RENEWAL_COUNTDOWN` exists in the scheduler but is not offered, because it would send the weekly text under another
name. Give it content of its own and offer it.

- **Offered** in Settings beside the other routines, opt-in. Unavailable unless the plan is `ANNUAL_COMMITMENT` and a
  future renewal date is declared (new reason `NOT_ANNUAL`, plus the existing two), since a Flexible plan has nothing to renew.
- **Thresholds 90, 30 and 16 days** (were 90, 30, 7). Reducing needs time, and the terms mention notice.
- **Content:** a lead above the usual briefing: the date, never "tomorrow" or "in N days", since the sender can retry for up to
  7 days; what the renewal planner's figure could save (`realisableAtRenewalMinor`, tagged as the briefing tags it); and the step:
  choose "Auto-renew my contract with fewer licenses" and bring the user count down before it renews. No model wording:
  template text, added by code.
- **A stale scan:** the date and the step need no scan, so the countdown goes as a fixed notice with no figure, once per threshold:
  the date, the days counted from the date of the reminder, the step, and how old the scan is.
- **With the weekly briefing:** both on one day would say nearly the same, so a countdown waits for the next day when the briefing
  opens or went that day. It stays due and goes under whichever threshold that day has. Never held on the renewal day, and a
  stale notice is never held.
- **Too late:** a countdown still waiting once its renewal date has passed is dropped and recorded (`RENEWAL_DATE_PASSED`), not sent.

## 3. Super admin continuity

- Keep `GoogleUser.isAdmin` as it is. Add `isSuperAdmin: Boolean?` from the Directory's `isAdmin` flag alone.
- `seat_hygiene` gains `super_admin` and, only for a super admin, `last_sign_in_at` (both nullable).
- `SOLE_SUPER_ADMIN` (DOMAIN): exactly one active account is a super admin and the flag is known for every active
  seat. Unknown for any seat means no claim, and it resolves nothing either (not seen is not gone), unless two known
  super admins settle it. Suspended and archived accounts do not count, since they cannot sign in.
- `SUPER_ADMIN_NOT_SIGNING_IN` (SEAT): an active super admin whose known last sign-in is over 90 days old. A null
  sign-in is no claim, and it does not resolve that seat's finding. The connected admin signing in through OAuth may not
  move `lastLoginTime`, so the copy asks to test the sign-in and never to remove the account.
- Both join `HYGIENE_KINDS`: a scan that could not read the report neither finds nor resolves them.
- Each raises a REVIEW proposal to `CONSOLE_ROLES`, once per finding, on the scan that found it. Sentences:
  - "Only one account can administer this domain. If it is locked out, Google support is the only way back: add a second super admin and keep its recovery details current."
  - "This super admin has not signed in since D. Test that the sign-in and 2-step verification still work, so the account is there when you need it."

## 4. Storage check before a release

A release shrinks the pooled storage on Business editions. The approval never looked.

- `StorageCheck` (pure): given `usedMb`, the domain's single Business edition, its seat count and the N releases of that edition
  open or being proposed on that scan, this one among them, the pool after them is `poolMbPerUser × (seats − N)`. Tight when
  `usedMb > 90%` of that. More than one edition, an unknown edition, no usage figure or no seats: no claim. Never reads Google's
  `total_quota_in_mb`, which Google documents as negative for some customers.
- Adds a sentence to a release proposal (rules and admin-made alike), and never blocks it:
  - N = 1: "Check storage first: the domain uses about U GB, and without this licence the pool is about P GB."
  - N > 1: "Check storage first: the domain uses about U GB, and if every proposed licence is released the pool is about P GB."
- Each scan judges again, so a change in N or in the usage updates or removes the sentence on every open release.

## 5. Leaver check

- `LeaverStage`, optional and isolated like the others: only when the roster has suspended seats that **hold a licence**, and
  **only those**. Nothing would read any other figure: a suspended seat with no licence is never proposed on, and an archived
  account gets no verdict. Who holds a licence comes from the roster the scan already has, with no new Google call. Holdings
  that are empty, or that do not name a seat by its Directory id, read nothing rather than guess.
- **Read per user, never the whole domain:** `GET /admin/reports/v1/usage/users/{id}/dates/{date}?parameters=accounts:used_quota_in_mb`,
  one request per seat. Reading everyone's storage to use a few figures, and keeping it in `scan_evidence` for 30 days, is not
  acceptable. Google's reference lists `parameters` for this method without spelling out its use with a single user, so an
  unexpected answer degrades to unknown, and an answer naming anyone else does not reach the evidence.
- The first such seat finds the landed date, stepping back up to 5 days as `HygieneStage` does. Each other seat is read once,
  on that date. At most **200 seats per scan**, lowest id first; the rest are unknown. Stored in `seat_leaver_storage`, with the
  scan. A seat with no row or no usable figure is unknown. One failed call loses only that seat's figure.
- `SUSPENDED_STILL_LICENSED` details gain `usedMb`. Its release sentence gains, when storage is known:
  "It holds about S GB. Before deleting the account, transfer its Drive files: Google lets you restore a deleted user for 20 days."
- `USER_GONE`: details gain `goneAfter`, the previous finished scan's start date, and its review sentence becomes:
  "This account is no longer in the directory; it went after D. If it was deleted and its Drive files were not transferred,
  Google lets you restore it for 20 days, so act by E at the latest; after that the window may have closed. Check its mail too."
  E is **D + 19**: a user deleted just after the scan on D can be restored until the same hour on D + 20, so D + 19 is the last
  whole day safe to name. The sentence does not depend on today, so it stays true however long it is stored.
- The copy never says data was lost or a transfer was missed: no log is read here, so neither is known.

## 6. Third-party app list

- `GoogleWorkspaceClient.getAuthorizedApps(date)`: the customer report's `accounts:authorized_apps`, a separate request.
  Google documents it as a `message` listing apps with users per app, with no example, and nobody has seen a live payload,
  so parse defensively: `msgValue` entries with a name (`client_name`) and a count (`num_users`); anything else is
  "could not read", never an empty list. Up to 2 days back, as `EditionStage` does.
- Stored per scan in `authorized_app` (name, users; at most 500 rows, names cut to 200 characters), with a scan record of
  whether it was read. Names only, no people.
- Shown on the Security screen: apps by users, an "AI tool" label from our own list, which the screen says is ours. Not in
  emails, not a finding: no signal here says an app is bad.

## Evidence, privacy and legal

New data kept: storage of suspended accounts holding a licence, and the domain's app names with user counts. `docs/DATA-INVENTORY.md`
changes with the code. **Privacy policy wording is drafted on this branch and needs the owner's approval before any deploy.**
Both new reads sit under `admin.reports.usage.readonly`, but the justification saved with Google names neither: flagged to
the owner, and nothing is saved in the console.

## What must be checked live after a deploy

A scan on the owner's domain: the app payload's real shape, per-user storage for a suspended account (that `parameters` works with a single user, and that Google answers for a suspended one), the sole super admin
finding, and `lastLoginTime` for the connected admin. Annual-plan behaviour cannot be checked there.
