# Phones and tablets: the mobile device inventory (2026-11-21)

Research item #22 of `reports/Competitor feature gap analysis.md`, "Mobile device inventory". Design decisions are the
owner's delegation to me; the bar is robustness and correctness. Branch `mobile-devices-2026-11`. Rulings 1000 to 1040
(`docs/decisions/2026-11-21-mobile-devices-rulings.md`). Migration V53. E2E step 20. Nothing deploys without the owner, and
the flag stays off until Google has verified the scope and the live checks in §10 are done.

**One new sensitive read scope, asked incrementally; no Google write.** `admin.directory.device.mobile.readonly`, asked from
Security at the moment the admin wants the section (never at connect, Rule 4). Radar calls `mobiledevices.list` only. It never
calls `mobiledevices.action` (approve, block, wipe) or `mobiledevices.delete`, and `ArchitectureTest` fails the build if a
source names either (ruling 1017). The writes in `google/write/` are unchanged by this feature (three when written; the data transfer is the fourth). An optional read never fails a scan,
unknown is never "none", nothing here is a use signal (Rule 2), and no savings figure moves.

## Google's documentation this rests on (fetched 2026-11-21)

| What | Where |
|---|---|
| `GET https://admin.googleapis.com/admin/directory/v1/customer/{customerId}/devices/mobile`; `my_customer` allowed; `maxResults` "Max allowed value is 100" (default 100, minimum 1); `pageToken`; `projection` `BASIC` ("Includes only the basic metadata fields (e.g., deviceId, model, status, type, and status)") or `FULL` ("Includes all metadata fields"); `orderBy`, `sortOrder`, `query`; response `kind`, `etag`, `mobiledevices[]`, `nextPageToken`; scopes `admin.directory.device.mobile`, `…mobile.action`, `…mobile.readonly` | [mobiledevices.list](https://developers.google.com/workspace/admin/directory/reference/rest/v1/mobiledevices/list), and the Directory discovery document (`admin.googleapis.com/$discovery/rest?version=directory_v1`), same day |
| The resource: `resourceId` ("The unique ID the API service uses to identify the mobile device"), `deviceId`, `name[]`, `email[]` ("The list of the owner's email addresses"), `model`, `os`, `type` ("The type of mobile device"), `status` ("The device's status"), `lastSync` ("Date and time the device was last synchronized with the policy settings", ISO 8601), `firstSync`, `deviceCompromisedStatus` ("The compromised device status"), `encryptionStatus`, `devicePasswordStatus`, `privilege`, and identifiers Radar never asks for: `hardwareId`, `imei`, `meid`, `serialNumber`, `wifiMacAddress`, `networkOperator`, `otherAccountsInfo[]`, `applications[]`, `userAgent`, `buildNumber`, `kernelVersion`, `basebandVersion`, `bootloaderVersion`, `defaultLanguage` | [MobileDevice](https://developers.google.com/workspace/admin/directory/reference/rest/v1/mobiledevices) |
| No enum values are documented for `status`, `type`, `deviceCompromisedStatus` or `encryptionStatus`. The search operators name them: `status:approved`, `status:pending`, `status:account_wiped`; `type:android`, `type:googlesync`, `type:ios`; `compromised_status:compromised / uncompromised / undetected`; `encryption_status:encrypted / not_encrypted / unsupported`; `management_type:advanced / basic` | [Search operators](https://developers.google.com/workspace/admin/directory/v1/search-operators) |
| The guide's example item: `"type": "ANDROID"`, `"status": "APPROVED"`, `"lastSync": "2013-06-05T17:30:04.325Z"`, `"email": ["sales@example.com"]`; `action` takes `{"action": "approve"}`; delete removes a device | [Manage mobile devices](https://developers.google.com/workspace/admin/directory/v1/guides/manage-mobile-devices) |
| "By default, your organization has basic mobile management turned on"; Business Starter is among the editions with basic management | [Set up basic mobile device management](https://knowledge.workspace.google.com/admin/devices/set-up-basic-mobile-device-management) |
| Turning mobile management off: you "can't apply policies or manage devices", and devices "aren't listed in the Admin console"; for Android, unmanaged devices "can still access work data" but "you don't see devices in the devices list" | [Stop managing mobile devices](https://knowledge.workspace.google.com/admin/devices/stop-managing-mobile-devices-for-your-organization) |

**What the documentation does not settle** (each a live check, §10): the payload's spelling of each value (`IOS_SYNC` or
`IOS`; `"Compromise detected"` or `COMPROMISED`; `"Not Encrypted"` or `NOT_ENCRYPTED`); whether `BASIC` carries `lastSync`,
`email`, `os`, `deviceCompromisedStatus` and `encryptionStatus`; what the list answers with management off (Google's help says
the console lists nothing, so an empty list is expected, not an error); whether a deleted user's devices stay listed.

## 1. What the admin gets

A section on Security, **"Phones and tablets"**, anchor `#phones`, after the app requests. Tied to the licence story first:

1. **Leavers' phones** (finding `DEVICE_ON_LEAVER`, one REVIEW per seat): a suspended or archived account that Google still
   lists on a phone or tablet whose account was not wiped. A suspended account stops syncing, but what the phone already holds
   (mail, files, contacts) stays on it until the account is wiped from it. Radar names the device and its last sync; it never
   offers to wipe or block it: the review links the Admin console (ruling 1012, 1015).
2. **Phones Google marks compromised** (finding `DEVICE_COMPROMISED`, one REVIEW per seat): an active account with a device
   Google reports as rooted or jailbroken and not wiped (ruling 1013).
3. **Not synced for 90 days or more**, **waiting for approval**, **not encrypted**: shown as counts and filters in the section,
   no finding (ruling 1014). A stale entry is console tidying, approval is the console's own workflow, and encryption is not
   reported for many devices.
4. **A count per person** on People, beside the seat ("2 phones or tablets"), only when the count is above zero and the read
   was made; never "0" (ruling 1018); wiped devices are not counted (review N-3).
5. **The leaver checklist** (People) says what the read saw for a leaver it lists ("Google lists 1 phone or tablet for this
   account that was not wiped."), and no longer that devices are not read (ruling 1032). Its leavers are the seats with an open
   `SUSPENDED_STILL_LICENSED` or `USER_GONE` finding; the device finding's leaver is any suspended or archived seat, licensed or
   not (ruling 1012), so a device finding can name a seat that has no checklist.

Not built: a briefing part, an Ask Radar chip, a Home line (ruling 1019). Admin seats are not excluded (ruling 1025). The findings reach Home's lists, the briefing's
finding counts and Activity the way every finding does.

## 2. The read (`google/MobileDevices.kt`, `HttpGoogleWorkspaceClient.getMobileDevices`)

`GET {admin}/admin/directory/v1/customer/my_customer/devices/mobile?projection=FULL&maxResults=100&fields=…&pageToken=…`

- **Mask (ruling 1002, 1003):** `nextPageToken,mobiledevices(resourceId,email,model,os,type,status,lastSync,deviceCompromisedStatus,encryptionStatus)`.
  `FULL` because `BASIC` is documented only as "e.g., deviceId, model, status, type" and promises neither the last sync nor the
  compromised and encryption flags; the `fields` mask then makes the answer narrower than `BASIC` on the wire: Google never sends
  Radar an IMEI, MEID, serial number, MAC address, phone operator, other account names, app list or `deviceId`.
- **Bounds (ruling 1006):** 100 a page, at most 30 pages (3,000 devices) and 60 seconds; no request is started once the budget is
  spent. A repeated page token stops the read. A read stopped by a bound after its first page is `PARTIAL`: what it read is
  kept and every count says "at least".
- **Failures (ruling 1007):** a 403 that names the scope (`ACCESS_TOKEN_SCOPE_INSUFFICIENT`, `insufficientPermissions`) or a 401
  is `PERMISSION_DENIED`; any other 403 is `REFUSED` with Google's status and reason code only (an admin without the mobile
  privilege, the API off in our project: `SERVICE_DISABLED`); a 400 or 404 is `NOT_READABLE`; retries spent is
  `TRANSIENT_ERROR`; a body Radar cannot parse is `UNREADABLE_RESPONSE`. Each on the first page fails the read; on a later page it
  makes it `PARTIAL`. No Google body reaches a log line or an exception message.
- **Parsing (ruling 1009):** every field optional. `lastSync` parsed as an offset date-time, else absent. Duplicates of one
  `resourceId` within a read are counted once; `resourceId` stays in memory and is never stored or recorded (ruling 1004).
- **Normalised values (ruling 1009):** letters only, lower case, then:
  - type: contains `android` → ANDROID; `ios` → IOS; `googlesync` → GOOGLE_SYNC; `windows` → WINDOWS; else OTHER.
  - status: `approved` → APPROVED; `pending` (any) → PENDING; `blocked` → BLOCKED; `wiping`, `accountwiping` → WIPING;
    `wiped`, `accountwiped` → WIPED; `unprovisioned` → UNPROVISIONED; else UNKNOWN.
  - compromised: `nocompromise…`, `uncompromised`, `notcompromised` → NOT_COMPROMISED; `compromisedetected`, `compromised` →
    COMPROMISED; else (`undetected`, absent, anything else) UNKNOWN.
  - encryption: `notencrypted`, `unencrypted` → NOT_ENCRYPTED; `encrypted` → ENCRYPTED; `unsupported` → UNSUPPORTED; else UNKNOWN.
  - model, os: control characters removed, trimmed, cut to 80 characters; empty is absent (ruling 1026).
- **Evidence (ruling 1003):** each page's body is rebuilt before it is recorded: only `kind`, `nextPageToken` and, per device,
  the eight masked fields but `resourceId`. If Google ignored the mask, nothing outside the allow-list is recorded. An owner
  address that is none of the scan's users is recorded as `***@domain` (ruling 1028, found on the harness walk).

## 3. Matching to seats (ruling 1005)

A device's `email[]` is lower-cased and matched to the scan's roster by primary address. A device matched to two seats counts
for each. A device whose addresses match no seat (an address outside the roster, a deleted account) is counted on the scan row
as `unmatched_devices`: no row, no address kept. The seat's account state at the read (ACTIVE, SUSPENDED, ARCHIVED) is
stored on the row, from the roster the scan read, so the finding needs no later join.

## 4. Storage: V53, expand-only

- `mobile_device_scan` (one row per scan the stage ran for): `status` (READ, PARTIAL, NOT_GRANTED, FAILED), `reason` (a code,
  at most 120 characters), `read_at`, `devices_seen`, `pages`, `unmatched_devices`.
- `mobile_device_seen` (one row per matched device and seat): `seat_id`, `account_state`, `device_type`, `model`, `os`,
  `status`, `last_sync_at`, `compromised`, `encryption`. No resource id, no address, no name, no identifier (ruling 1010).
- Both follow their scan: disconnect, retention and a failed scan's cleanup remove them (`ScanResultRepository.deleteResults`).
  No separate prune (ruling 1011).

## 5. Findings and reviews

- `DEVICE_ON_LEAVER`, SEAT, no figure: the seat is SUSPENDED or ARCHIVED on the row, and at least one of its devices has a
  known status that is not WIPING or WIPED. Details: `devices` (that count), `lastSyncOn` (the latest sync among them, in the
  tenant's zone, absent when none has one), `models` (up to three), `state`, `atLeast` (a PARTIAL read).
- `DEVICE_COMPROMISED`, SEAT, no figure: the seat is ACTIVE and at least one device is COMPROMISED with a status that is not
  WIPING or WIPED. Details: `devices`, `models`, `lastSyncOn`, `atLeast`.
- **Unknown keeps open (ruling 1016):** a scan whose device read is not READ (no row, NOT_GRANTED, PARTIAL, REFUSED, FAILED), a
  READ that listed no device at all (mobile management off, ruling 1008), or one in which no device matched a seat (ruling 1029),
  cannot resolve either kind: both are in `unavailableKinds`. Per seat, a device of UNKNOWN status keeps that seat's leaver finding open (ruling
  1030); a device of UNKNOWN status or compromised flag keeps a compromised finding open only when it could be one the finding
  counted, by model (ruling 1038). A PARTIAL read still raises and
  updates from what it read.
- **Reviews (ruling 1015):** one SEAT REVIEW per open finding, raised once per finding, rewritten each scan, linking
  `https://admin.google.com/ac/devices/list?category=mobile` (ruling 1024). Text (`ProposalText.deviceOnLeaver`), leaver:
  "Google still lists 1 phone or tablet (Pixel 7) for {address}, a suspended account, and the account was not wiped from it. It
  last synced on {day}. The account no longer syncs, but what the device already holds, such as mail and files, stays on it
  until the account is wiped. In the Admin console, open Devices, then Mobile devices, find the device and choose Wipe account
  if it should not keep work data. Radar never wipes or blocks a device." Compromised (`ProposalText.deviceCompromised`):
  "Google reports 1 device (Galaxy S9) of {address} as compromised: rooted or jailbroken, so the phone's own protections may be
  off. … you can block it or wipe the account there. Radar never wipes or blocks a device."
- Gate off: both kinds hidden everywhere (`SettingsVisibility`), never resolved, as Drive's.

## 6. Interface

`GET /api/v1/scans/{jobId}/mobile-devices`: 401 without a session, 404 for another tenant's scan, 409 for a FAILED one,
`{state: OFF}` with the gate off. The grant link is `/oauth2/grant?feature=DEVICES_READ&return=/security?grant=DEVICES_READ#phones`
(the marker keeps the return trip's notice to this section). States: `OFF`, `OFFER` (scope not held: "Allow Radar to read phones and tablets"),
`WAITING` (scope held, this scan has no row or read without it: "Radar reads them on your next scan"), `PENDING` (scan
running), `READ`, `PARTIAL`, `REFUSED`, `FAILED`. Rows: address, account state, type, model, OS, status, last sync day,
compromised, encryption, `stale` (no sync for 90 days at the read), `reviewId`. Counts: devices, people, leavers' devices,
compromised, pending, stale, not encrypted, unmatched. The empty READ says: "Google lists no phones or tablets for your
domain. Google lists a device only while mobile management is on in the Admin console (basic management is on by default),
so this is not proof that none syncs work data." (ruling 1008).

Security's section (`MobileDevicesSection`, after the app requests): a summary line, the facts that need acting on, a filter
(Needs a look / Suspended or archived people / Not synced for 90 days / Waiting for approval / All devices; it opens on "Needs a
look" when something does), a table whose status and last-sync columns fold under the device at phone width, 25 rows then "Show
all". The device kinds are offered to mute in Settings only with the read on. `GET /api/v1/session`
carries `mobileDevicesEnabled`. People: `SeatPageDto.devices` (count per seat on the page) and `devicesRead`.

## 7. Flags, grant and preview

| Flag | Default | Gates |
|---|---|---|
| `MOBILE_DEVICES_ENABLED` (`licencereclaim.mobile-devices.enabled`) | false | the section, the `DEVICES_READ` grant, the stage's request, both kinds and their reviews, People's count |
| `MOBILE_DEVICES_PREVIEW_CUSTOMER_IDS` (`licencereclaim.mobile-devices.preview-customer-ids`) | empty | the same, for the listed Google customer ids only |

`FeatureGates.mobileDevices(tenant)` is the only reader (`ArchitectureTest`). `/oauth2/grant?feature=DEVICES_READ` asks for
`SENSITIVE` plus the scope with `include_granted_scopes=true`; 404 while the gate is off. A grant that adds the scope starts a
scan at once under the free-scan rule (ruling 1020, as `SECURITY_READ`), and a grant made during a scan asks for one more scan
when it finishes. Off: no request, no row, no section, `OFF`, hidden kinds, no count; the scan is what it was (parity test).

## 8. E2E stub (step 20)

`GoogleStub` serves `customer/my_customer/devices/mobile` (GET only, the device scope on the token, `projection=FULL`, at most
100 a page, exactly the spec's mask, applied as Google does) and refuses any single device's path, any action and any non-GET.
`StubDomain.devices`: `leaver@` (suspended) a Pixel 7 approved and an iPad Air `ACCOUNT_WIPED`; `small@` (suspended) a Galaxy
A54 `WIPED`; `bob@` a Galaxy S9 "Compromise detected", "Not Encrypted"; `alice@` an iPhone 15; `dave@` a Moto G last synced 120
days back; `carol@` a Pixel 8 `PENDING` with no encryption status; one device for `contractor@devices-outside.example` (no seat).
Every item also carries a canary IMEI, MEID, hardware id, serial number, device id, resource id prefix, MAC, carrier, other
account and app list, which the mask drops and `/__e2e/status`'s `deviceSecretStored` searches every table for. `scenario/next`
wipes `leaver@`'s Pixel; `devices-refused` (403 `forbidden`), `devices-empty` (no device), `devices-flood` (3,050 more: 31
pages), `devices-ignore-mask` (every field sent whatever the mask). `E2E_MOBILE_DEVICES=false` starts the server with the flag
off. The first scan has no device scope (the harness connects with the connect scopes); the walk grants it through the consent
stand-in.

## 9. Privacy

Kept per device: the seat, its account state, type, model, OS, status, last sync, compromised and encryption flags. Never kept,
recorded or logged: IMEI, MEID, serial number, MAC or Wi-Fi/Bluetooth addresses, phone number, network operator, device account
names, app list, Google's device ids. `DATA-INVENTORY.md`, the privacy policy and the DPA name the new scope, the read and the two
tables (dated 2026-11-21; re-date them on the day it ships).

## 10. Google submission (for the consolidated request)

> **Consolidated 2026-11-22** into [`docs/OAUTH-VERIFICATION.md`](../../OAUTH-VERIFICATION.md), "Fourth submission", with the other three wave-2 features' scopes and one combined film; that section wins where this one differs.

**Scope:** `https://www.googleapis.com/auth/admin.directory.device.mobile.readonly` (incremental, not requested at connect).

**Justification text (paste as is):**
> Used only when the administrator opens "Phones and tablets" on the Security screen and allows it. WorkspaceRadar lists the
> domain's mobile devices with the Directory API (`mobiledevices.list`, read-only, with a field mask) to show which phones and
> tablets still hold the work account of a suspended or archived user, which ones Google reports as compromised, and which
> have not synced for 90 days, next to each user's licence. It reads only each device's type, model, operating system, status,
> last sync time, compromised and encryption status and owner address, and Google's id for the device, used in memory only to
> count it once and never stored. It never reads IMEI, serial number, MAC address, phone
> number or installed apps, and it never approves, blocks, wipes or deletes a device: the administrator does that in the Admin
> console. The read-only scope is the narrowest that permits `mobiledevices.list`.

**Cloud Console:** no new API (the Admin SDK API is already enabled). Data Access → add the scope → check it is listed under
"sensitive", not "restricted"; if it is restricted, stop.

**Film (shot list):**
1. Security → "Phones and tablets" → "Allow Radar to read phones and tablets" → Google's additional-access screen listing the
   one scope with the client id readable → Allow → back on Security, the scan runs.
2. The section: the summary, the leaver's phone, the compromised chip; Admin console → Devices → Mobile devices beside it, the
   same device and its last sync.
3. The leaver's review on Home → its console link opens Devices; the narration says Radar never wipes or blocks.
4. People: the "2 phones or tablets" line beside the leaver's seat.
5. myaccount.google.com/permissions: WorkspaceRadar's access, the mobile device permission listed (Radar's own Settings card
   lists the settings read and the write permission only).

**Live checks on the owner's tenant before switching on** (APIs Explorer, read-only, `customerId=my_customer`):
1. `mobiledevices.list` with `projection=BASIC` and then `FULL`: which of `lastSync`, `email`, `os`, `deviceCompromisedStatus`,
   `encryptionStatus` each carries (if `BASIC` carries all, ruling 1002 changes the projection to `BASIC`).
2. The payload's spelling of `type`, `status`, `deviceCompromisedStatus`, `encryptionStatus` on the owner's phone.
3. With the mask of §2: the answer holds nothing else.
4. The console link of ruling 1024 opens the mobile device list.
5. Demo User suspended with a phone signed in: does the phone stay listed, with which status and last sync?

## Decided against

- **Wiping, blocking, approving or deleting** a device from Radar (the brief; Rule 8 would allow it with approval, but the scope
  would be the write one and the harm of a wrong wipe is not undoable).
- **Storing `resourceId`** for history or "new device" findings: not needed by any finding (ruling 1004).
- **A finding for stale, pending or unencrypted devices** (ruling 1014).
- **The leaver checklist's own Devices step**: the finding and the section say it; the checklist's "Not visible to Radar" line
  still lists devices for tenants without the read. A follow-up when the feature is on (ruling 1027).
- **Chrome OS devices** (`chromeosdevices`, another scope): not asked for.

## What is uncertain

The value spellings (§10 check 2) and `BASIC`'s fields (check 1); whether a suspended user's device stays listed and how its
status reads (check 5); the console URL (check 4). Each is parsed defensively: an unrecognised value is UNKNOWN, never counted
for or against a finding.
