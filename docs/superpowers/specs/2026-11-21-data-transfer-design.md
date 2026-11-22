# Transfer a leaver's Drive and calendar, as an approved step (research item #19)

Branch `data-transfer-2026-11`, behind `DATA_TRANSFER_ENABLED` (default off) and `AGENT_ACTIONS_ENABLED`. Rulings 1050 to 1104
in [`docs/decisions/2026-11-21-data-transfer-rulings.md`](../../decisions/2026-11-21-data-transfer-rulings.md). Extends the
leaver checklist (#6, [admin-log spec](2026-11-19-admin-log-design.md) §3) and the approved-action path
([agent spec](2026-10-28-workspace-agent-design.md) §4, [step 2 rulings](../../decisions/2026-10-31-agent-step2-rulings.md)).

**This is the fourth Google write.** Until now Radar's only writes were release, re-assign and set suspended. This one moves
ownership of a person's files and **cannot be undone**. It lives in `google/write/` beside the other three, runs only through
`ActionExecutor` for one approval, after fresh reads, with every Google call kept verbatim in `action_evidence`.
`ArchitectureTest` now pins exactly four mutating calls.

## 0. Google's documentation this rests on (fetched 2026-11-21)

| What | Where | What it says |
|---|---|---|
| `DataTransfer` resource | developers.google.com/workspace/admin/data-transfer/reference/rest/v1/transfers | `id`, `oldOwnerUserId`, `newOwnerUserId`, `applicationDataTransfers[]` (`applicationId` int64, `applicationTransferParams[]`, `applicationTransferStatus`), `overallTransferStatusCode`, `requestTime`, all read-only but the owners and applications |
| `transfers.insert` | …/rest/v1/transfers/insert | `POST https://admin.googleapis.com/admin/datatransfer/v1/transfers`, body a `DataTransfer`, scope `admin.datatransfer` only |
| `transfers.get` | …/rest/v1/transfers/get | `GET …/transfers/{dataTransferId}`, scope `admin.datatransfer` or `.readonly` |
| `transfers.list` | …/rest/v1/transfers/list | `GET …/transfers`, `customerId`, `maxResults` (default 100), `newOwnerUserId`, `oldOwnerUserId`, `pageToken`, `status` |
| `applications.list` | …/rest/v1/applications/list | `GET …/applications`, `customerId`, `maxResults`, `pageToken`; "applications that support data transfer and are also installed for the customer" |
| `ApplicationTransferParam` | …/rest/v1/ApplicationTransferParam | `{ key, value[] }` |
| Transfer parameters | …/data-transfer/v1/parameters | Drive and Docs `55656082996`: `PRIVACY_LEVEL` = `PRIVATE` / `SHARED` (default `SHARED`; both for every file). Calendar `435070579839`: `RELEASE_RESOURCES` = `TRUE`; "only future, non-private events with at least one guest or resource, on the primary calendar". The page warns it "might not be up to date" and points to `applications.list` |
| Discovery document | admin.googleapis.com/$discovery/rest?version=datatransfer_v1 (revision 20261117) | the two scopes: `admin.datatransfer` "View and manage data transfers", `admin.datatransfer.readonly` |
| Transfer Drive files as an admin | support.google.com/a/answer/1247799 | to: in the organisation, **active, not suspended, archived or deleted**, enough storage, Drive on. From: in the organisation, not on litigation hold, not deleted. Google advises suspending the source first. Files arrive in a transfer folder in the new owner's My Drive. "If a transfer takes longer than 36 hours, it's unsuccessful and will stop." The previous owner can still edit transferred files. |
| Cancel or transfer events before deleting a user | support.google.com/a/answer/7400733 | transferring a primary calendar: "**All private events are canceled.** Past events don't transfer. Secondary calendars and their events don't transfer." Litigation hold: none transfer |

**Not documented anywhere fetched:** the values of `overallTransferStatusCode` / `applicationTransferStatus` (ruling 1062), and
whether a transfer still works once the source's licence is removed (ruling 1071). Both are live checks (§11).

## 1. What the admin sees

- **People → Leavers**, a suspended leaver's **Data transfer** step: under the admin log's line, Radar's own transfer (a status
  chip and one sentence: to whom, what, where it stands, when last checked) and **Transfer files…** while one can be approved
  (ruling 1050). A deleted leaver gets nothing: Google cannot transfer from a deleted user without a restore (ruling 1079).
- **The dialog** ("Transfer {email}'s files?"): what moves ("every file this person owns in My Drive, private and shared"),
  **"This cannot be undone. Radar cannot move the files back."** in bold, the recipient picker (active accounts on the newest
  scan, no suggestion: ruling 1051), "Also transfer their future calendar events" (off by default, with Google's own caveat that
  private events are cancelled: ruling 1059), a required "I understand this cannot be undone." box (ruling 1060), the order
  advice "Transfer before you release their licence" (ruling 1071), and the permission note when the scope is not held.
  The button is **Transfer files**; nothing is stored until it is pressed with a recipient and the box ticked.
- **After:** the step's chip goes Waiting to start → Requested → In progress → Completed / Failed, from Google's own answers
  (§4.4). Green only on Google's `completed`. Waiting for Google's permission links to it; a transfer only waiting can be
  **Withdrawn**. No Undo anywhere (ruling 1061).
- **Activity → Actions:** the row "Asked Google to transfer the files" with the transfer's status in place of "Done", Details
  showing every Google call (the leaver's read, the recipient's, the applications list, the transfer list, the request, and any
  later list read that settled it). Undo is never offered.
- **A release of the same seat** is held (`TRANSFER_UNFINISHED`) while its transfer is not over, however it was approved, and runs
  on its own once Google says the transfer ended, or at the latest 14 days after it was requested (ruling 1100); its approval dialog
  says so beforehand (ruling 1093, replacing 1071's warning). A scheduled release held past its `run_by` ends `SCHEDULE_MISSED` and
  waits for the admin's new date (R-3). A release after a transfer closed `UNRESOLVED` says to check the Admin console first.

Not in Home's cards, Approve all, the weekly's proposals, the email's approve links or Activity's Proposals tab (ruling 1073).

## 2. The approval (§3.2 in code: `DataTransferService.request`)

Under the tenant lock, in order: actions on and the gate on for the tenant (`ACTIONS_UNAVAILABLE`), not a replaced admin
(`SIGN_IN_AGAIN`), paid (402), both seats exist, recipient is not the leaver, a finished scan exists (`NO_SCAN`), the leaver is
suspended on it (`NOT_A_LEAVER`), the recipient is on it and neither suspended nor archived (`RECIPIENT_NOT_ELIGIBLE`), no other
transfer of this leaver is waiting, asked for, under way or unconfirmed (`IN_PROGRESS`, ruling 1055). Then one
`agent_proposal` row of kind `TRANSFER_DATA`, inserted **already APPROVED** by the admin who pressed the button (as an undo is;
ruling 1078), key `TRANSFER_DATA|{seat}||` (one open per leaver), no finding, no figure, expiry **2 days** (ruling 1095: an approval
that has not reached Google by then lapses, and the row says when), and its `data_transfer`
row with the recipient and the calendar choice. The runner is woken after the commit. The generic approve, approve-all and the
signed email link refuse a transfer (`NOT_APPROVABLE`, ruling 1064). A transfer cannot be scheduled (ruling 1075).

## 3. Flags, grant and preview

| Flag | Default | Gates |
|---|---|---|
| `DATA_TRANSFER_ENABLED` (`licencereclaim.data-transfer.enabled`) | false | everything below, for every tenant |
| `DATA_TRANSFER_PREVIEW_CUSTOMER_IDS` (`licencereclaim.data-transfer.preview-customer-ids`) | empty | the same, for the listed Google customer ids only |
| `AGENT_ACTIONS_ENABLED` | (on in production) | required as well: `FeatureGates.dataTransfer(t) = actionsEnabled && (flag || t in preview)` (ruling 1070) |

Off for a tenant: no `dataTransfer` on any leaver, the two endpoints 404, `/oauth2/grant?feature=DATA_TRANSFER` 404, an approval
left from when it was on is skipped `DATA_TRANSFER_OFF` with no Google call, no status is read and no unknown is settled.
`DataTransferOffTest` pins it, and that every page reads as before (no new JSON key).

**Grant (ruling 1072):** `GrantFeature.DATA_TRANSFER` = `https://www.googleapis.com/auth/admin.datatransfer`, asked
incrementally at the first approval (the dialog's answer carries the grant URL back to `/people#leaver-{seat}`), never at
connect. Without it the approval is held `SCOPE_REQUIRED`; an `EXTENDED` grant wakes the runner. The read-only variant is not
asked for as well: the write scope covers `get` and `list`.

## 4. The run (`ActionExecutor`)

### 4.1 The claim
As every approval: approved and unexpired, not unknown, paid, a scan at most 8 days old, then `judgeTransfer` on that scan
(gate, both seats, the leaver suspended and the recipient active on it, no other unfinished transfer: rulings 1053, 1055), the
daily rate (a transfer counts), the scope. A skip ends it `SKIPPED_CHANGED` with its reason and no call; its row `NOT_SENT`.

### 4.2 Not judged by a finding
A transfer rests on no finding: releasing the licence (which resolves `SUSPENDED_STILL_LICENSED`) does not end it. The admin-role
block of releases does not apply: a suspended admin's files may be transferred (ruling 1084).

### 4.3 The five calls
1. `users.get` of the leaver by Google id, mask `id,primaryEmail,suspended,archived`: 404 `USER_GONE`, another address
   `USER_ADDRESS_CHANGED`, not suspended `SOURCE_NOT_SUSPENDED` (skips); unreadable: FAILED, nothing sent (ruling 1054).
2. The same for the recipient: `RECIPIENT_GONE`, `RECIPIENT_ADDRESS_CHANGED`, suspended or archived `RECIPIENT_NOT_ACTIVE`.
3. `applications.list` (`maxResults=100`): Drive's id must be listed (`DRIVE_NOT_TRANSFERABLE`), Calendar's when asked for
   (`CALENDAR_NOT_TRANSFERABLE`); unreadable FAILED (ruling 1057).
4. `transfers.list?oldOwnerUserId=` (`maxResults=100`): any transfer Google has not called `completed` or `failed` (an unknown
   status counts as under way) skips `TRANSFER_IN_PROGRESS`; a second page cannot be proven clear, `PRECHECK_TOO_MANY_TRANSFERS`
   (ruling 1055). This is the row's precheck.
5. `transfers.insert` with `{oldOwnerUserId, newOwnerUserId, applicationDataTransfers}`: Drive with `PRIVACY_LEVEL`
   `[PRIVATE, SHARED]` (ruling 1058), Calendar with `RELEASE_RESOURCES` `[TRUE]` when ticked. 2xx DONE (Google accepted, never
   "transferred"), 4xx FAILED, 5xx or no answer UNKNOWN_OUTCOME and held. The writer retries only what provably never left.

Evidence: identity = call 1, precheck = call 4, write = call 5, `more_calls` (V54) = calls 2 and 3 (and later a settling read).
The claim timeout is per kind: 60 minutes for a transfer (five calls' worst case is 22.5 minutes and the reaper needs twice that),
30 for every other action as before (rulings 1068, 1087). Right before call 5 the run checks its claim is still its own; a claim the
reaper already took ends `CLAIM_LOST` with nothing sent (ruling 1089). An archived leaver is skipped `SOURCE_ARCHIVED` (N-6).
The transfer row is then written apart from the evidence: Google accepted it, its id and first status; a 4xx `REFUSED`; no request
made `NOT_SENT`; no answer `UNCONFIRMED` (ruling 1086). A row whose update was lost is rebuilt by the poll (ruling 1092).

### 4.4 Where it stands (`refreshTransfers`, the poll)
`DataTransferPoller` runs every 2 minutes (`agent.transfer-poll-interval-ms`), on its own thread with a running guard and a
five-minute round budget, never on the shared scheduler thread (ruling 1094), and does nothing while no tenant can have the feature.
It reads only: for each transfer due, `transfers.get`
by its id (or the leaver's list when Google's first answer gave none), and stores Radar's status, Google's codes verbatim and the
answer. Due: every 5 minutes for the first hour, every 30 up to two days, every 6 hours up to 14 days, then never (ruling 1063).
Status mapping (ruling 1062): `completed` COMPLETED (only when every requested application's own status agrees, ruling 1090),
`failed` FAILED, `new`/`pending` REQUESTED, `inProgress` IN_PROGRESS, anything else UNRECOGNISED. A later read with no code did not
answer and only defers. A 404 is UNRECOGNISED with no code and ends the reads. A final row is never moved back; an UNRECOGNISED row
whose reads ended no longer blocks its leaver (ruling 1088). **No unfinished transfer blocks for ever (ruling 1100):** 14 days after
its request (or approval) it stops blocking and holding, and the poll closes it `UNRESOLVED` (final; an approval still open on it
ends FAILED). Only a row whose proposal is approved or executed is closed; one left waiting by a withdrawn, lapsed or skipped
approval keeps saying "Not sent" (ruling 1104). A row that cannot be read for want of the permission offers the grant (ruling 1102). A lapsed approval is expired where
it is read, never left to the weekly scan (ruling 1101). A weekly scan is not used: a week is too long to say "requested".

### 4.5 An unknown request (`settleUnknownTransfers`, ruling 1066)
Never resent, and a scan does not settle it (`settleUnknown` excludes the kind: a scan measures nothing a transfer changes). At
least 10 minutes after it ended, the poll reads the leaver's transfer list: a transfer to the same recipient requested no
earlier than the claim less 5 minutes, and not an id Radar holds under another approval, means it landed (DONE
`SETTLED_BY_TRANSFER_LIST`, proposal EXECUTED, its id kept); none on a one-page list that dates every transfer to that recipient
means Google does not list it (FAILED `UNKNOWN_OUTCOME_UNSETTLED`, proposal FAILED, the row `NOT_LISTED`, the admin may approve
again); a list that did not answer, has more pages, or holds an undated transfer to that recipient settles nothing yet (ruling 1091). Google's original answer stays on the row; the list read is appended.

## 5. Storage (V54, expand-only)

### 5.1 `data_transfer`, one row per approved transfer
Tenant, proposal (PK with tenant), source and recipient seat ids, `include_calendar`, `status` (WAITING, REQUESTED, IN_PROGRESS,
COMPLETED, FAILED, NOT_SENT, REFUSED, NOT_LISTED, UNCONFIRMED, UNRECOGNISED), the action id, Google's transfer id, Google's
overall, Drive and Calendar status codes (short), Google's last status answer verbatim (a `transfers.get`, the request's own
answer, or the leaver's `transfers.list` page when the status was read through the list), requested, checked,
next-check and finished times. No file, folder, event or calendar name: Google's answers name the users by Google id, the
applications by id, and statuses. Cascades from its proposal, from either seat and from the tenant. Seats it names are kept by
retention while it exists (`SEAT_REFERENCES`).

### 5.2 `action_evidence.more_calls`
A jsonb array of `{endpoint, verb, request, status, response}` for a transfer's calls beyond the three slots. Null elsewhere.
Kept and pruned with its row (365 days).

### 5.3 Rolling back past V54
An older build reads a proposal's kind with `ProposalKind.valueOf`, which throws on `TRANSFER_DATA`, so every list that met one
would fail. `infra/lightsail/rollback-data-transfer.sql` first keeps every transfer's action, proposal and transfer row whole in
`rollback_data_transfer_evidence` (Rule 8), then deletes them; safe to run twice (`RollbackDataTransferTest`). `deploy.sh` names it
on a rollback. Turning the flag off is the first rollback and needs none of it, but leaves the rows (ruling 1076).

## 6. Words (§7 in the code: `transferCopy.ts`, `ProposalText.transfer`)
The proposal's stored explanation has no address: "Approved by you. Google moves every file this person owns in My Drive,
private and shared, to the colleague you chose[, and their future calendar events that have a guest or a room; their private
events are cancelled]. It cannot be undone." The recipient is shown from its own row (ruling 1083). The action's title is
"Asked Google to transfer the files" when Google accepted, "Transfer of the files" otherwise, the same in the CSV
(`ActionText`, the shared fixture).

## 7. Briefing, Home, Ask Radar
No new briefing part, Home line or Ask chip (ruling 1074): the step belongs where the admin offboards (the checklist), and its
status is followed there and in Activity. A failed or unconfirmed transfer is counted in the weekly's "did not go through" as any
action is. The checklist's admin-log line ("Transfer … requested on …; the log does not show whether it finished") stays: Radar
now shows its own transfers' outcome beside it (ruling 1082).

## 8. API
- `GET /api/v1/agent/transfers/options?seatId=` → `{unavailable, recipients[{seatId,email}], needsGrant, paid}`; 404 when off.
- `GET /api/v1/agent/transfers?seatId=` → the leaver's `{offer, latest?}`, which the row polls for about a minute after an approval
  or a return from Google (ruling 1098); 404 when off.
- `POST /api/v1/agent/transfers` `{seatId, recipientSeatId, includeCalendar, confirmed}` → 200 `{transfer, grantUrl}`; 400
  `SEAT_REQUIRED` / `RECIPIENT_REQUIRED` / `CONFIRMATION_REQUIRED`; 402; 404; 409 `{reason}`; 404 when off.
- Leaver DTO `dataTransfer: {offer, latest?}`, action DTO `transfer` and (one action) `moreCalls`, release proposal
  `transferUnfinished: true`, each absent while off.

## 9. E2E (docs/E2E.md step 21)
`E2E_DATA_TRANSFER` (default on), poll by hand with `POST /__e2e/transfers/run`. The stub serves `applications.list`,
`transfers.list`, `transfers.insert` and `transfers.get` under the Data Transfer scope (403 without it), checks Google's rules for
a new owner and every application and parameter, and moves a transfer `new` → `inProgress` (first read) → `completed` (second)
or `failed` (`scenario/transfer-fails`). `scenario/transfer-refused` answers the insert 400; `scenario/transfer-lost-answer` stores
the transfer and answers 503. `GET /__stub/transfers` lists what it holds.

## 10. Google submission (for the owner's consolidated submission; nothing saved in the console yet)

> **Consolidated 2026-11-22** into [`docs/OAUTH-VERIFICATION.md`](../../OAUTH-VERIFICATION.md), "Fourth submission", with the other three wave-2 features' scopes and one combined film; that section wins where this one differs.

- **Scope:** `https://www.googleapis.com/auth/admin.datatransfer` (Admin SDK Data Transfer API; sensitive, not restricted).
- **Cloud Console:** enable the **Admin SDK API** (already enabled: the Data Transfer API is part of it, `admin.googleapis.com`);
  add the scope to the OAuth consent screen's data access list; check the console labels it sensitive, not restricted.
- **Justification to paste:**
  > WorkspaceRadar helps a Google Workspace administrator offboard people who have left. On the leaver checklist, for a
  > suspended account, the administrator can choose a colleague and approve the transfer of the leaver's Google Drive files
  > (and, if they tick it, their future calendar events) to that colleague. The app uses the Data Transfer API only for that:
  > applications.list to confirm Drive and Calendar can be transferred in the domain, transfers.list to make sure no transfer
  > from that person is already under way, transfers.insert once for the transfer the administrator approved, and transfers.get
  > to show its status until Google reports it complete. Nothing is transferred without the administrator choosing the
  > recipient and confirming that it cannot be undone. The app never reads file contents or names; it stores only Google's
  > transfer id and status. The scope is requested only when the administrator approves their first transfer, never at sign-in.
- **Film shot list:**
  1. People → Leavers, a suspended test user's checklist open at Data transfer, the "Transfer files…" button.
  2. The dialog: the "cannot be undone" sentence, choosing a colleague, the calendar box and its caveat, ticking the
     acknowledgement, pressing Transfer files.
  3. Google's incremental consent screen showing only "View and manage data transfers between users in your organization",
     allowing it, back on People.
  4. The step showing Requested, then (after a minute) In progress / Completed; Activity → Actions, Details with the request and
     Google's answer.
  5. The Admin console's Data transfers page (or the colleague's My Drive transfer folder) showing the same transfer.

## 11. Live checks before the flag goes on (the owner's, on the owner's tenant, test users only)

1. **APIs Explorer, `applications.list`** with no `customerId`: 200, Drive `55656082996` and Calendar `435070579839` listed, their
   `transferParams` as documented. (If `customerId` turns out required, it is `my_customer` or the stored customer id: a ruling.)
2. **A transfer of a suspended test user to Demo User** (Drive only) from a preview build: `transfers.insert` 200; the
   `overallTransferStatusCode` values seen on the way (record them; ruling 1062's mapping is the guess); `transfers.get` to
   `completed`; the files in Demo User's My Drive transfer folder.
3. **The licence question (ruling 1071):** a suspended test user whose licence was released first, then transferred: does it
   complete? The answer becomes a ruling: if it fails, the release warning becomes a block.
4. **Calendar:** the same with the calendar ticked, on a test user with one future event with a guest and one private event:
   confirm the private one is cancelled and the other moves, as Google says.
5. **The transfer list after a request (ruling 1091):** right after check 2's insert, `transfers.list?oldOwnerUserId=`: how soon the
   new transfer appears, and whether it carries `requestTime` and `newOwnerUserId` (the 10-minute settle and its match rest on it).
6. Then `DATA_TRANSFER_PREVIEW_CUSTOMER_IDS` for the owner's customer id, the film, the submission, and only after Google's
   verification `DATA_TRANSFER_ENABLED=true`.

## Decided against
- **Radar proposing transfers as cards.** A card cannot be approved without a recipient, would need a special path through
  Approve all, the weekly and the email, and the checklist already says "No transfer requested" (ruling 1050).
- **Suggesting a recipient** (the manager, from the Directory's `relations`). Not read today; who inherits a person's files is
  the admin's decision, and a wrong suggestion one click from an irreversible change is the worst default (ruling 1051).
- **Approving from the email.** It cannot choose a recipient (ruling 1064).
- **Scheduling a transfer.** A date adds nothing a transfer needs and a stale recipient choice weeks later (ruling 1075).
- **Skipping a release while the transfer runs.** It is held instead, and runs once the transfer is over (ruling 1093).
- **Shared drives, Looker Studio (Data Studio `810260081642`), secondary calendars.** Not what item #19 asks (ruling 1059).
- **Transferring from an archived or deleted account.** Deleted needs a restore; archived is a different offboarding (rulings
  1079, 1080).
- **Keeping the poll on the weekly scan.** A week of "requested" is not a status.
