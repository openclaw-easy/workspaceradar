# Google OAuth verification: submission material

Drafted 2026-10-05 for the Verification Center of GCP project `workspaceradar`
([`GOOGLE-SETUP.md`](GOOGLE-SETUP.md) §2 step 7). Every claim below is traced to the code; if a
Google call changes in `HttpGoogleWorkspaceClient.kt`, re-check this file.

**Branding: verified and published 2026-10-05** (consent screen shows WorkspaceRadar's name and
links). **Data access: submitted 2026-11-02, under review.** All five sensitive scopes, including
`admin.directory.user`, are on the consent screen with their justifications saved. Video, unlisted:
https://www.youtube.com/watch?v=VIDEO_ID_REMOVED ("As recorded" below).

**2026-11-03: Google answered, and asked for a new video.** The first one showed no change reaching
Google, and Google wants each write shown landing in the Admin console. A real suspension cannot be
filmed before about 6 December (below), so the owner chose to **split the scope**:
`admin.directory.user` leaves this review (still on the console until the new video is saved), suspensions
are off in production (`AGENT_SUSPENSIONS_ENABLED`, default `false`) and come back with a second review in December. See
"Second submission" below. Until then the fifth scope section here describes December's submission.

**2026-11-03, evening: resubmitted.** New video, unlisted on the ViralMint channel: https://www.youtube.com/watch?v=VIDEO_ID_REMOVED. The console now holds four sensitive scopes, the new justification and that link (one save, checked after reload), and the Verification Centre says "under review". The reply went from owner@example.com on Google's thread at 21:16 CET. Waiting for Google.

**Order Google enforces:** branding verification first (Branding → "Verify branding"), then data
access. Branding review reads the home page and privacy policy, so the legal pages must be out of
draft first (`docs/legal/README.md`).

**2026-11-05: APPROVED.** Google's email approves project 914438602226 for `admin.directory.user.readonly`, `admin.reports.audit.readonly`, `admin.reports.usage.readonly` and `apps.licensing`; the Verification Center says "Your app's data access has been verified." `admin.directory.user` is not in the approval: suspensions stay off until a review of it passes.

**Conditions in Google's email:** any new scope, or any change to the OAuth consent screen configuration, needs a new verification request, so check with this file before saving anything there. Keep the project's Owner and Editor accounts current so Google's mail arrives.

**Storage read, held for the next request (2026-11-10).** The leaver check reads one suspended, still-licensed user's
storage (`userUsageReport.get` with `parameters=accounts:used_quota_in_mb`, proven live 2026-11-08) under the already
verified `admin.reports.usage.readonly`, so it needs no new approval. The submitted justification does not name it. It
was not added on 2026-11-10: the Data Access page has one shared justification box and a video field, and a save there
would most likely open a new verification request for a just-listed app. Add this to the `admin.reports.usage.readonly`
text with the next request Google needs: "…and, for a suspended account that still holds a licence, that one user's
storage use (accounts:used_quota_in_mb), so the administrator knows how much data the account holds before releasing its
licence."

**Admin log read, held for the next request (2026-11-19, owner's decision).** The admin changes and leaver checklist read a
fixed list of 42 `admin` audit-log events under the already verified `admin.reports.audit.readonly`, so they need no new
approval. With the next scope request, replace the `admin.reports.audit.readonly` text below with:

> Optional features read the Reports API activity logs (`activities.list`), which the usage scope cannot read: (1) for
> Gemini add-on licences, the `gemini_in_workspace_apps` log, to show whether each licensed user uses Gemini; (2) the
> `login` log's `email_forwarding_out_of_domain` event, to warn the administrator about forwarding to an outside address
> (only the outside domain is kept); (3) the `vault` log, only to learn whether anyone used Google Vault recently; (4) a
> fixed list of `admin` log events, each requested by name: account suspension, deletion, archiving and renaming;
> offboarding steps (data transfer requests, mail routing, token revocation); admin privilege and role grants; email
> monitors and mailbox exports; 2-step verification and app access settings; apps given domain-wide access and
> Marketplace apps installed or removed; automatic licence assignment; and application setting changes. They show the
> administrator what changed in the Admin console this week and which offboarding steps each departing user has had.
> Kept: the event, its time, who made it and the account it concerns, plus a few short facts it needs (app, Gmail and email
> setting names, never their values; the short on/off or level value of sign-in and licensing settings; app, API client,
> product and licence names; an access scope count and, if short, the scope list; the allowed 2-step verification method; an email monitor's end date; the org unit a setting applies to; whether a role is the super admin role). Outside destination
> addresses are reduced to their domain, no IP address or search query is kept, and Google's raw response is kept for
> 30 days with the same cuts (the administrator and the account named are kept as Google wrote them). If an administrator declines
> the scope, the app still works and says it could not check.

**Hygiene extras, held for the next request (2026-11-20; the owner's decision of 2026-11-19 covers it).** Admin sign-in
strength, super admin recovery, Google's account warnings, storage-use counts and the app list read only under the three
already verified scopes (spec `docs/superpowers/specs/2026-11-20-hygiene-extras-design.md` §9); mail DNS reads public DNS and
needs no scope. No new scope, no consent-screen change, so nothing is saved in the console now. With the next scope request:

- **`admin.reports.audit.readonly`**, add to the text above, after item (4): "(5) the `login` log's account warning events
  and, for admin accounts only, which second sign-in step their successful sign-ins used, to show Google's warnings and how
  admin accounts are protected."
- **`admin.reports.usage.readonly`**, add after its account facts: "…2-step verification protection and enrolled passkey and
  security key counts; the domain's storage-use band counts and its list of third-party apps with user counts".
- **`admin.directory.user.readonly`**, add after its field list: "…and, for super admins only, whether a recovery email and
  phone are set (presence only, the values are never stored)".

**Drive sharing, held for the next request (2026-11-21; the owner's decision of 2026-11-19 covers it).** Security's "Files
shared outside your domain" reads the `drive` audit log under the already verified `admin.reports.audit.readonly` (spec
`docs/superpowers/specs/2026-11-21-drive-sharing-design.md` §8). **No new scope, no Drive scope, no consent-screen change**, so
nothing is saved in the console now; the feature ships off (`DRIVE_SHARING_ENABLED`). With the next scope request:

- **`admin.reports.audit.readonly`**, add to the text above, after item (5): "(6) the `drive` log's sharing events (link sharing
  changes, user sharing changes, publish to the web, shared drive membership), each requested by name for the last 30 days, to show
  the administrator whose files were made public or shared outside the domain; only counts per file owner, outside domains and
  dates are kept, never file names, identifiers or contents, and a few users' own Drive events are read to tell whether the edition
  logs them."

**Token log, held for the next request (2026-11-21; the owner's decision of 2026-11-19 covers it).** Security's "App requests
and recent access changes" reads the `token` audit log under the already verified `admin.reports.audit.readonly` (spec
`docs/superpowers/specs/2026-11-21-token-log-design.md`). **No new scope, no consent-screen change**, so nothing is saved in the
console now; the feature ships off (`TOKEN_LOG_ENABLED`). With the next scope request:

- **`admin.reports.audit.readonly`**, add to the text above, after item (6): "(7) the `token` log's app access request, grant and
  revoke events, each requested by name for the last 30 days, to show the administrator which apps users asked for and which apps
  were given or removed access; only counts per app, the app's name and client ID and dates are kept, never who asked or the
  permissions requested."

**Third submission (settings audit, three read scopes): drafted 2026-11-20, not submitted.** See "Third submission" below:
scopes, texts, console steps, the first preview run, rolling back and the film.

**December suspension review: dropped for now, owner's decision 2026-11-05.** Text below about December describes that plan. To revive it: a non-admin test user at least 30 days old, a scan with complete usage reports, the film, `AGENT_SUSPENSIONS_ENABLED=true`, and the suspension copy restored (`docs/legal/README.md`).

## Scope justifications (paste one per sensitive scope)

The scan only reads: `HttpGoogleWorkspaceClient` issues `GET` requests, and `ArchitectureTest`
fails the build if a file both names a Google API host and makes a write call, except the
allow-listed `google/write/` package (agent step 2, from 2026-10-31), which makes exactly four
calls and only for a proposal the administrator approved: remove a licence assignment, assign a
licence (the undo), set a user's `suspended` flag, and (since 2026-11-21, behind `DATA_TRANSFER_ENABLED` and under its own
scope, "Fourth submission" below) insert a data transfer. Data is fetched only when the connected
administrator starts a scan or the weekly rescan runs.

Sections 1–4 below are what the app asks for at connect (unchanged). The fifth,
`admin.directory.user`, is requested later and only when needed; it is submitted together with
them (on the consent screen, justification saved, 2026-10-31). Approved actions
(`AGENT_ACTIONS_ENABLED`) are on in production since 2026-10-31, ahead of the verification.

**`admin.directory.user.readonly`**
> WorkspaceRadar lists the users of the administrator's own domain (Directory API `users.list`,
> basic projection) to know which accounts exist, their suspension state and organisational unit,
> and to resolve the domain's customer ID from the signed-in admin (`users.get`). This is the
> population every licence and activity figure is computed over. It is the read-only directory
> scope; we never create, change or delete users.

**`admin.reports.usage.readonly`**
> The core feature decides whether a licensed user is genuinely inactive from Admin SDK Reports
> **user usage reports** (`userUsageReport.get`: sign-in, Gmail, Drive and Chat activity counts
> and timestamps), not from last-login time alone. The edition-fit check also reads the domain's
> pooled storage from the **customer usage report** (`customerUsageReports.get`, used and total
> quota). Those reports are only readable with this scope. We read aggregated counters and dates,
> never message, file or event content.

**`admin.reports.audit.readonly`**
> Three optional features read the Reports API activity logs (`activities.list`), which the usage
> scope above cannot read: (1) for Gemini add-on licences, the `gemini_in_workspace_apps` log, to
> show whether each licensed user actually uses Gemini; (2) the `login` log's
> `email_forwarding_out_of_domain` event, to warn the administrator who turned on forwarding of
> their mail to an outside address (only the outside domain is kept, never the address); (3) the
> `vault` log, only to learn whether anyone used Google Vault recently, since Vault is what
> Business Plus adds and the edition-fit check must not suggest a cheaper edition that lacks it.
> If an administrator declines the scope, the app still works: Gemini seats are "not judged", the
> forwarding check says it could not check, and a Business Plus domain's edition fit is "not judged".

**`apps.licensing`**
> The Enterprise License Manager API (`licenseAssignments.listForProduct`) tells us which SKU
> each user is assigned, which is what turns an inactive user into a concrete cost figure. This
> is Google's only licensing scope; Google documents it as read/write. The scan only calls the
> list method. Beyond it, WorkspaceRadar removes a licence assignment (`licenseAssignments.delete`),
> or puts one back (`licenseAssignments.insert`, the undo), only when the administrator approves
> that specific change in the app; each call is preceded by a fresh read of the assignment and is
> logged with Google's response, and no licence is ever removed automatically.

**`admin.directory.user`** (incremental; not requested at connect)
> Used only to set a user's `suspended` flag (Directory API `users.update`) when the administrator
> approves a suspension proposal in the app, or approves lifting one. It is requested
> incrementally at that moment, from a signed-in session and only for the account that connected
> the domain, and the app works fully without it (licence releases use `apps.licensing`). Every
> call is preceded by a fresh read of the user and logged with Google's response; no other user
> field is written, and no user is created or deleted.

**Why narrower scopes won't do:** each is already the narrowest Google offers for that data (the
directory scope is the `.readonly` variant; Reports usage and audit are separate read-only
scopes; licensing has no read-only variant). Setting `suspended` needs a Directory user write
scope; `admin.directory.user` is the narrowest that permits it.

## Demo video script (unlisted YouTube link)

Google wants: the full consent flow in English, the **client ID visible in the browser address
bar** on the consent screen, then each sensitive scope being used in the app.

1. Open `https://workspaceradar.com`, show the landing text, click **Connect Google Workspace**.
2. On Google's screen, zoom the address bar so `client_id=000000000000-exampleclientid.apps.googleusercontent.com`
   is readable. Sign in as a **Workspace super admin**.
3. Show the consent screen listing all permissions; grant them.
4. Back in the app, start a scan and wait for it to finish.
5. Show, naming the scope out loud or in a caption for each:
   - the user list / seat table (Directory: `admin.directory.user.readonly`);
   - a user flagged inactive with its activity evidence (Reports usage: `admin.reports.usage.readonly`);
   - the SKU and euro figure per seat (Licensing: `apps.licensing`);
   - the edition-fit result, which uses the domain's storage (Reports usage) and Vault use (Reports audit);
   - the Gemini/AI seat view and the Security screen's forwarding warning (Reports audit: `admin.reports.audit.readonly`).
6. **Incremental consent for the write scope** (record this with a test user on the demo
   domain): on Home, open a suspension proposal and press Approve. The dialog states what changes
   and what it saves; confirm. The card says it is waiting for Google's permission to suspend
   users and offers a link; follow it. Google's consent screen asks for `admin.directory.user`
   alone (the earlier permissions are already granted). Show the client ID in the address bar
   again, grant it, land back on Home, where the waiting approval runs, and show the user as suspended in
   the Admin console and the Activity screen's **Actions** tab listing Google's request and
   response. Then press **Undo** and show the user active again.
7. Show Settings → disconnect, to show the grant is revoked.

### As recorded and submitted (2026-11-02)

3:13, 1080p, English narration and captions, browser area only. Unlisted on the owner's ViralMint
channel, because `admin@workspaceradar.com` has no YouTube channel. The script above is what was
planned; this is what the video contains.

- **Shown:** the landing page and Connect; Google's account chooser (other accounts blurred); the
  unverified-app warning; the consent screen and, later, the "wants additional access" screen for
  `admin.directory.user` alone, each with the client ID enlarged; Home, People, AI seats, Security
  and Activity from the scan of 2 November; Settings, with "Permission to suspend users" going from
  "not yet" to "granted"; the Disconnect section, not confirmed.
- **Not shown, against the script:**
  - Step 4, a scan running: the screens show a finished scan.
  - Step 5: a user flagged inactive (the only user is the active admin), and the edition-fit result.
  - Step 5: a forwarding warning. Security shows that nobody turned forwarding on.
  - Step 6: a real suspension, the Admin console, Google's request and response, and Undo. The
    incremental consent was started from Settings, because a suspension needs a non-admin seat
    dormant for at least 30 days and the domain has one user, its admin. No Google write has run.
  - Step 7: confirming Disconnect, which would delete the domain's data. The narration says what it does.
- **Edited:** the opening was filmed separately and joined to the main take, the two consent screens
  are held as freeze frames so they can be read, waits are cut, and the extension's debugging bar and
  the tab strip are cropped out. The grant was revoked and granted again for the recording.

**Additional info sent with the submission:**
> The demo domain has a single admin account. The app only proposes a suspension for a non-admin
> account that has been dormant for the admin's threshold (30 days at least), so the video shows the
> incremental consent and grant for admin.directory.user, and no live suspension runs. We can provide
> a further recording on request.

**Questionnaire:** "No" to personal, internal, development and WordPress Gmail SMTP use; both
acknowledgements ticked, with the owner's approval (the requirements, and CASA if restricted scopes
are ever requested; none are).

**If Google asks for more:** add a test user now (about €0.27 a day on Flexible), so the seat is old
enough from early December at the lowest threshold, 30 days. A scan at that threshold must then have
complete usage reports: a suspension proposal needs a HIGH-confidence dormant finding, and the scans
so far are partial. Then film the approved suspension, the Admin console, the Activity **Actions**
tab and Undo, as in step 6. That would be the first live Google write. Sooner, and without
`admin.directory.user`: suspending the test user by hand raises a release proposal straight away,
which films a licence release and Undo through `apps.licensing`.

## Second submission (scopes: four, video and reply to do)

**Google's reply of 2026-11-03, in short:** every requested scope's full function on film; for a
write, the change reflected in the source account; the consent screen with every scope expanded
("Show all services" if obscured); requested scopes exactly matching the console; test credentials
if access needs them; and do not run unverified scopes on production traffic.

**Why December for suspensions.** `ProposalRules` proposes a suspension only on a HIGH-confidence
`DORMANT_SEAT`. `DormancyEngine` rule 2 treats a seat created inside the 30-day minimum window as
active, and usage reports lag by a few days, so a user created on 3 November qualifies around
6 December, and only if that scan's sampled usage reports are all complete. Scans so far have been
partial, so check this before relying on the date. Editing the verdict in a staging copy was
rejected: it would show Google a dormancy verdict the app never reached.

**What suspended-by-hand gives today.** `DormancyEngine` rule 1 makes a suspended seat HIGH
confidence at once, which raises `SUSPENDED_STILL_LICENSED` and a release proposal.

### Video script

**Automatic licensing must be off on the demo domain.** The rehearsal of 3 November failed with Google's 400
"...the product has auto-assigned feature enabled" (ruling 92). Done on 3 November: free Cloud Identity added, which opened Licence
settings, then automatic licensing off. The rehearsal then passed. The failed row stays in Activity → Actions and can be seen on film:
it is true, and the narration says what it was. The Admin console shows a release only after about two minutes, so wait before filming it.

**A suspended account cannot sign in**, so the test user's Gmail forwarding setting cannot be filmed once the account is suspended.
Captured before suspending, as a still.

Prerequisite: suspensions off in production (done, `28e417b`), the grant revoked at
myaccount.google.com/permissions so the consent screen is shown in full. The console can still list
`admin.directory.user` while filming: the consent screen shows what the app requests. Test user: suspended by
hand, licensed, with forwarding to an outside address turned on and already in the login log.

1. Landing page, **Connect Google Workspace**.
2. Google's screen: client ID readable in the address bar; the consent screen with every scope
   expanded and readable; grant.
3. `admin.directory.user.readonly`: People lists the domain's users, with suspension state and
   organisational unit; the Admin console's user list beside it.
4. `admin.reports.usage.readonly`: a seat's evidence drawer, with Google's usage dates for the admin
   and the verdict for each seat; the edition-fit result if the domain shows one.
5. `apps.licensing`, read: the SKU and euro figure per seat.
6. `apps.licensing`, write: on Home, the release proposal for the test user; **Approve**; confirm.
   Admin console: the licence is gone. Activity → Actions: Google's request and response.
   **Undo**. Admin console: the licence is back.
7. `admin.reports.audit.readonly`: Security shows who forwards outside the domain; the test user's
   Gmail forwarding setting beside it. AI seats and the edition fit's Vault line, saying plainly what
   they show on a domain without those products.

### As recorded and submitted for the second submission (2026-11-03)

4:23, 1080p, English narration (edge-tts `en-US-AndrewNeural`) and captions. Only the Chrome window was captured, by window, at about 7 frames a second. `~/Desktop/WorkspaceRadar-OAuth-demo-v2.mp4`. The uploaded copy was recompressed to fit the 10 MB browser upload limit; the client ID was checked and stays readable.

- **Shown, one take:** landing page, account chooser, unverified warning, consent screen with all four scopes and the client ID in the address bar, a scan running, Home's proposal, People, the Admin console's user list, a seat's usage evidence, licence and cost per seat, the release (Admin console before, approval dialog, Google's request and 204, Admin console after), the undo (dialog, Google's 200, Admin console after), Security's forwarding warning, AI seats.
- **Edited:** waits cut; the re-verification prompt for the Admin console cut; tab strip, debugging bar and Chrome profile picture removed; the owner's other accounts and the forwarding address blurred; the client ID enlarged in a box; the chooser and consent screen held as freeze frames so they can be read. Security and AI seats were filmed before the undo and appear after it.
- **Not live footage:** the Gmail forwarding setting is a still taken before the test user was suspended, and the narration says so. The closing shot reuses the landing page.
- **Done by hand before filming, and said in the narration:** the test user was suspended in the Admin console. The owner clicked Connect, the consent tick boxes and Continue during the take.
- **Visible on film, and explained:** the failed release (automatic licensing was on) and the earlier rehearsal in Activity → Actions.
- **Not shown:** a Gemini or Vault result, because the domain holds neither; the narration says so. Suspensions and `admin.directory.user`: not requested in this review.

### Console change, once, with the new video

Saving on the Data access page warns that it updates the request under review and "may require
previously verified information to be reviewed again". So make one save, after the owner has approved
the video: remove `admin.directory.user`, paste the justification below, paste the new YouTube link. Then
send the reply. Tried and cancelled on 2026-11-03: saving earlier would have left the rejected video on
the request.

> WorkspaceRadar finds the Google Workspace licences nobody uses in the administrator's own domain and
> prices them. admin.directory.user.readonly: lists the domain's users with org unit and suspension state;
> the population every figure is computed over. admin.reports.usage.readonly: per-user usage reports
> (sign-ins, Gmail, Drive, Chat activity) over 90 days, which decide whether a seat is idle, since last
> sign-in alone cannot; and the domain's pooled storage for the edition-fit check.
> admin.reports.audit.readonly: three activity logs the usage scope cannot read: Gemini use by add-on
> holders, out-of-domain mail forwarding events, and whether Vault was used. apps.licensing: Google's only
> licensing scope; which SKU each user holds, and, only when the administrator approves that specific
> proposal in the app, releasing or re-assigning one licence. No narrower scope exists for any of these.

### Reply to Google (the draft; what was sent differs as below)

> Hello, thank you for the review.
>
> New demonstration video, covering the OAuth consent flow and the app's functionality:
> VIDEO_LINK
>
> Scope change: we no longer request https://www.googleapis.com/auth/admin.directory.user in this
> verification. We removed it from the Google Cloud Console and switched the feature that used it
> off in production. We may submit it separately later. The scopes for this review are
> admin.directory.user.readonly, apps.licensing, admin.reports.usage.readonly and
> admin.reports.audit.readonly, plus openid, email and profile.
>
> The video shows, for each scope: the consent screen with all scopes expanded and the client ID
> visible; the directory list; usage-based inactivity evidence; licence and cost per seat; a licence
> released from the app on the administrator's approval, the change visible in the Admin console,
> and the same change undone and visible again; and the out-of-domain forwarding warning read from
> the audit log, with the setting shown in the user's Gmail.
>
> Two uses of admin.reports.audit.readonly cannot be shown producing a result on our demo domain,
> because it holds neither product: per-user Gemini activity needs a Gemini add-on licence, and the
> Vault check applies only to Business Plus. The video shows those screens as they appear without them.
>
> Test credentials: the app has no local login. It signs in with Google and only a Workspace super
> administrator can connect, because the reports it reads are available only to one. Any super
> administrator of any Workspace domain can connect at https://workspaceradar.com with no payment or
> sign-up, by choosing Connect Google Workspace. Our demo domain is also our company's live domain, so
> we would rather not publish a super administrator login for it; if you need an account on it, please
> say so and we will arrange one.
>
> Steps: open https://workspaceradar.com, choose Connect Google Workspace, sign in and grant access.
> A scan starts; People, Home, Activity and Security then show the results. Approving a release works
> on a domain with a suspended or long-inactive licensed user and automatic licensing turned off, since
> Google refuses to remove a licence while it is on; a new domain has nothing to approve yet, and the video
> shows the approval. PAID_SENTENCE
>
> Regards, WorkspaceRadar

**As sent on 2026-11-03**, approved word for word by the owner, with the link filled and four changes: "all scopes readable" for "all scopes expanded" (the screen has nothing to expand); a sentence explaining the failed release visible in Activity; the Vault sentence says the check does not appear on this edition; and the steps add the Cloud Identity note and "Approving is free until 14 November and part of the paid plan after that; if you need to test it later, tell us the domain and we will enable it." If a reviewer names a domain, add it to `BILLING_COMP_CUSTOMER_IDS`.

For a later reply, replace PAID_SENTENCE. Up to 14 November (`BILLING_ENABLED` off) every domain but the
owner's may approve free, so delete it. From 15 November, approving needs the paid plan: say "Approving a
change needs the paid plan." Check the owner's domain too: its test subscription is cancelled and ends on 2
December, so December's suspension film needs it renewed or the domain in `BILLING_COMP_CUSTOMER_IDS`.

## Third submission (settings audit; drafted 2026-11-20, not submitted)

**What it asks for.** The three read scopes of the settings audit and admin roles
([spec](superpowers/specs/2026-11-20-settings-audit-design.md) §7, branch `settings-audit-2026-11`, not deployed).
`admin.directory.user` is **not** in it: the archive action was dropped (ruling 513), and suspensions stay off (ruling 91).
The held storage and admin-log texts (above) go into the same save, so one save and one video cover all of it (ruling 506).

| | Scopes |
|---|---|
| Added (incremental, asked only from Security, never at connect) | `https://www.googleapis.com/auth/cloud-identity.policies.readonly`, `https://www.googleapis.com/auth/admin.directory.orgunit.readonly`, `https://www.googleapis.com/auth/admin.directory.rolemanagement.readonly` |
| Kept (verified 2026-11-05) | `admin.directory.user.readonly`, `admin.reports.usage.readonly`, `admin.reports.audit.readonly`, `apps.licensing`, `openid`, `email`, `profile` |
| Not requested | `admin.directory.user` (archive dropped, suspensions off); any Gmail, Drive or Calendar content scope (CLAUDE.md §3) |

All three are asked in one incremental consent (`GET /oauth2/grant?feature=SECURITY_READ`, `GoogleOAuthService.grantUrl`:
the connect set plus the three, `include_granted_scopes=true`, `login_hint`), from a signed-in session, by the account that
connected the domain. The Connect screen and `OAuthScopes.SENSITIVE` are unchanged, so an admin who never opens the settings
check is never asked. Off for a domain (`SECURITY_READS_ENABLED`, `SECURITY_READS_PREVIEW_CUSTOMER_IDS`), the offer, the
grant and every one of these calls do not exist.

### What the code calls (checked against `HttpGoogleWorkspaceClient` on 2026-11-20)

| Scope | Call | Parameters and fields |
|---|---|---|
| `admin.directory.orgunit.readonly` | `GET admin.googleapis.com/admin/directory/v1/customer/my_customer/orgunits` | `type=ALL_INCLUDING_PARENT`, `fields=organizationUnits(orgUnitId,orgUnitPath,parentOrgUnitId)`; once per scan; no description |
| `cloud-identity.policies.readonly` | `GET cloudidentity.googleapis.com/v1/policies` | one request per setting type, ten types: `filter=setting.type.matches('^(settings/)?{type}$')`, `pageSize=100`, `fields=nextPageToken,policies(name,policyQuery(orgUnit,group,query,sortOrder),setting(type,value),type)`, `pageToken` followed to 5 pages; at least 1.1 s apart, stopped after 90 s; `customer` left to its default (the caller's own) |
| `admin.directory.rolemanagement.readonly` | `GET …/customer/my_customer/roles` and `…/roleassignments` | `maxResults=100`, paged to 20 pages; roles `fields=nextPageToken,items(roleId,roleName,isSystemRole,isSuperAdminRole)`; assignments `fields=nextPageToken,items(roleAssignmentId,roleId,assignedTo,assigneeType,scopeType,orgUnitId,condition,expirationDetails)`, no `userKey`; never privileges or descriptions |

The ten setting types (`google/PolicySettings.kt`): `security.two_step_verification_enrollment`,
`security.two_step_verification_enforcement`, `security.two_step_verification_enforcement_factor`, `gmail.auto_forwarding`,
`gmail.imap_access`, `gmail.pop_access`, `api_controls.unconfigured_third_party_apps`, `drive_and_docs.external_sharing`,
`workspace_marketplace.apps_access_options`, `workspace_marketplace.apps_allowlist`. Nothing is written: none of the ten is
"Mutate supported", and `ArchitectureTest` allow-lists exactly four Google writes, all in `google/write/` and none under these
scopes (three when this was drafted; the fourth, a data transfer, since 2026-11-21).

### Justification per scope (the long form; paste where the console asks per scope)

**`cloud-identity.policies.readonly`**

> Used only when the administrator opens the settings check on the Security screen and allows it. WorkspaceRadar lists
> ten Admin console settings with the Cloud Identity Policy API (policies.list, one setting type per request): 2-step
> verification enrollment, enforcement and allowed methods; Gmail automatic forwarding, IMAP and POP access; access for
> unconfigured third-party apps; Drive external sharing; and Marketplace app access and allowlist. It shows, per
> organisational unit, which of them leave the domain exposed, with a link to the Admin console setting. It reads
> nothing else and changes no setting. The read-only scope is the narrowest that permits policies.list.

**`admin.directory.orgunit.readonly`** (asked together with the one above)

> Lists the domain's organisational units (orgunits.list: id, path, parent only) so that each setting read with the
> Policy API, which names units by id, can be shown for the unit's path and for the users in it. Read-only; no unit is
> created, changed or deleted.

**`admin.directory.rolemanagement.readonly`** (asked together with the two above)

> Lists the domain's admin roles and role assignments (roles.list: id, name, whether system or super admin role;
> roleAssignments.list: who holds which role, for the whole domain or one unit, and until when), so the Security screen
> shows who can administer the domain and how, including roles held through a group. Privileges and descriptions are
> not requested. Read-only.

### The one combined box (Data Access; replaces the text saved on 2026-11-03)

> WorkspaceRadar finds the Google Workspace licences nobody uses in the administrator's own domain, prices them, and checks
> how exposed the domain's settings leave it. admin.directory.user.readonly: lists the domain's users with org unit and
> suspension state; the population every figure is computed over. admin.reports.usage.readonly: per-user usage reports
> (sign-ins, Gmail, Drive, Chat activity) over 90 days, which decide whether a seat is idle, since last sign-in alone
> cannot; the domain's pooled storage for the edition-fit check; and, for a suspended account that still holds a licence,
> that one user's storage use (accounts:used_quota_in_mb), so the administrator knows how much data it holds before
> releasing its licence. admin.reports.audit.readonly: activity logs the usage scope cannot read: Gemini use by add-on
> holders, out-of-domain mail forwarding events (only the outside domain is kept), whether Vault was used, and a fixed
> list of admin log events requested by name (account suspension, deletion and renaming, offboarding steps, admin role
> grants, email monitors and mailbox exports, sign-in and app access settings, licence auto-assignment, app setting
> changes, names only, never values), to show what changed in the Admin console and each leaver's offboarding steps.
> apps.licensing: Google's only licensing scope; which SKU each user holds, and, only when the administrator approves that
> specific proposal in the app, releasing or re-assigning one licence. Asked only when the administrator opens the
> settings check on the Security screen and allows it: cloud-identity.policies.readonly lists ten Admin console settings
> (2-step verification, Gmail forwarding, IMAP and POP, third-party app access, Drive sharing, Marketplace apps), one type
> per request, to show per organisational unit which leave the domain exposed; admin.directory.orgunit.readonly lists the
> units (id, path, parent) so each setting can be placed; admin.directory.rolemanagement.readonly lists admin roles and
> their assignments (no privileges or descriptions) to show who can administer the domain, including through a group.
> All read-only except apps.licensing; no setting, unit or role is changed. No narrower scope exists for any of these.

If the box refuses its length, keep the first five sentences as saved on 2026-11-03 plus the storage clause and the last
three sentences, and paste the long forms above where the console asks per scope.

### Console steps (the owner, Google Cloud project `workspaceradar`)

1. APIs & Services → Library → **Cloud Identity API** → Enable. (Admin SDK API is already on.) Without it every Policy
   request answers 403 `SERVICE_DISABLED`, which the app logs as ERROR and shows as "could not read".
2. Google Auth Platform → Data Access → Add or remove scopes → paste the three added scopes → Update. **Each must be listed
   as sensitive**; if one is listed as restricted, stop (CLAUDE.md §3) and tell me. **Do not save yet.**
3. Leave the Marketplace SDK's App Configuration scopes as they are: they are what an admin install grants, and the new
   scopes are asked at the moment of use.
4. Run the first preview run (below) and film (below).
5. After the video is uploaded (unlisted): **one save** on Data Access with the combined box and the video link.
6. Verification Center: submit; reply on Google's thread with the reply below.
7. On approval: production `.env` gets `SECURITY_READS_ENABLED=true` and an empty `SECURITY_READS_PREVIEW_CUSTOMER_IDS`,
   then the Deploy workflow (the owner's dispatch). Update this file's status lines and `docs/STATUS.md`.

### First preview run (before filming; owner's domain only)

Deploy the branch with `SECURITY_READS_PREVIEW_CUSTOMER_IDS` set in the instance's `.env` to the owner's Google customer id
(never in the repo; `docker-compose.yml` passes it through, default empty) and `SECURITY_READS_ENABLED=false`. Google allows
unverified scopes for the developer's own testing; do not run them on any customer's domain before approval (Google's
reply of 2026-11-03). Then, on Security, "Allow Radar to read settings", grant, and when the scan finishes check:

1. **Google accepts the anchored per-type filter** (unverified live: the 2026-11-20 probe used an empty filter).
   `select read_types, unread_types, not_readable_types from security_read_scan order by read_at desc limit 1;` and
   `select request_params->>'filter', http_status from scan_evidence where api = 'cloudidentity' order by fetched_at desc limit 12;`.
   Every type in `read_types`, statuses 200: go on. **Every type in `not_readable_types` with 400s: the filter is refused.**
   Do not film; build ruling 562's fallback first (one unfiltered paged listing, `pageSize=100`, at most 5 pages, the same
   pacing and 90 s budget, kept client-side to the ten types), then repeat this run.
2. Spec §6.1 items 7 to 10, read off the evidence rows: whether `allowedForwardingDestination` is present when forwarding was
   never limited (absent reads "Could not tell", never fine); what "Allow users to access any third-party apps" looks like in
   `unconfigured_third_party_apps` (a later ruling may judge it; until then shown only); `roleAssignments` page size, whether a
   group-held role sets `isDelegatedAdmin`, and the system role names returned (`RoleMatcher.SYSTEM_NAMES`).
3. No `TIME_BUDGET` or `TRANSIENT_ERROR` among the unread types' reasons, and the 429 count in `scan_evidence`
   (`http_status = 429`) is small; one Policy query per second per customer is Google's limit across every project. The
   reasons are not stored (`security_read_scan` keeps only which types were unread): read them off the app's log, the INFO
   line `security reads for scan {job} tenant {tenant}: orgUnits=… settings=… roles=…; read n of 10 types; unread reasons
   {type=REASON, …}; org units reason …; roles reason …` that `SecurityReadStage.run` writes once per scan (ids and Google's reason codes only), with
   `docker compose logs app | grep 'security reads for scan'`.
4. **A boolean set to false is in the evidence.** Before the scan, in a test OU (`/Demo`), turn one boolean setting off (for
   example IMAP access, `enableImapAccess`). In that scan's `cloudidentity` evidence row
   (`select response_body from scan_evidence where api = 'cloudidentity' and endpoint = 'policies.list' and http_status = 200
   and response_body::text like '%gmail.imap_access%' order by fetched_at desc limit 1;`) the policy for `/Demo` must carry
   the key with `false`. If Google omits a false value instead, the reducer reads the missing key as the documented default
   (IMAP on), so a unit closed by the admin would read "on": stop and write a ruling before filming.
5. **The org units were read, root included.** `select org_units from security_read_scan order by read_at desc limit 1;` is
   `READ`, and `select path, parent_id from org_unit_seen where scan_job_id = '{job}' order by path;` holds the root as path
   `/` with no parent (`parent_id` null), every other unit with one. A listing without such a root is refused as a whole
   (`org_units` `FAILED`, the log line's "org units reason NO_ROOT"), and then no setting is placed (ruling 520): Security
   reads "could not read your settings". Stop and look at the raw `orgunits.list` evidence row before filming.
6. Security's table against the Admin console: forwarding and 2-step verification for `/Demo` and the root match.
7. Item 11: each new scope's label in step 2 above (sensitive).

### Rolling back past this release

The release before it reads `agent_finding.kind` with `FindingKind.valueOf`, so after any scan on this release that raised one
of the new kinds, a rolled-back build throws in `findings.open()` (Home, Activity, the agent's scan hook). Before starting the
older build, on the production database:

```sql
delete from agent_proposal where kind = 'REVIEW' and split_part(proposal_key, '|', 4) in
  ('SETTING_2SV_NOT_ENFORCED', 'SETTING_FORWARDING_OUTSIDE', 'SETTING_MAIL_APPS_UNUSED', 'SETTING_DRIVE_PUBLIC_LINKS',
   'SETTING_MARKETPLACE_ANY_APP', 'ADMIN_ROLE_VIA_GROUP');
delete from agent_finding where kind in
  ('SETTING_2SV_NOT_ENFORCED', 'SETTING_FORWARDING_OUTSIDE', 'SETTING_MAIL_APPS_UNUSED', 'SETTING_DRIVE_PUBLIC_LINKS',
   'SETTING_MARKETPLACE_ANY_APP', 'ADMIN_ROLE_VIA_GROUP');
delete from spring_session_attributes where attribute_name = 'oauth_grants';
```

- The REVIEW proposals' `kind` is an old value, but they rest on the deleted findings and their keys name the new kinds;
  deleting them keeps the older build from showing reviews about nothing. No new `ProposalKind`, briefing part or Ask
  question was added.
- `oauth_grants` holds a pending grant's `GrantMark`, which now carries a `GrantFeature` the older build has no class for, so
  a session with one would fail to load; deleting the attribute only drops a grant someone has not finished.
- The four V45 tables (`security_read_scan`, `org_unit_seen`, `setting_verdict`, `role_assignment_seen`) are harmless to
  leave: the older build never reads them, and Flyway ignores a migration newer than its own (`*:future`). The read scopes
  stored on `oauth_credential.granted_scopes` are harmless too (only checked by name).
- The same note belongs in the deploy notes: [spec §7.2](superpowers/specs/2026-11-20-settings-audit-design.md).

### The film (shot list; the owner records)

Prerequisites: the first preview run passed; the grant revoked at myaccount.google.com/permissions, so every consent screen
shows in full; a sub-OU `/Demo` with forwarding limited to internal addresses and 2-step enforcement off, holding the
non-admin test user; optionally a Help Desk role for the test user scoped to `/Demo`, removed after filming. No archive and
no suspension: neither is in this request.

1. Landing → Connect → client id readable in the address bar → consent with every scope readable → grant.
2. Home after the scan.
3. The four verified scopes again, briefly (the save may re-review them): People and the Admin console's user list; a
   seat's usage evidence; licence and cost per seat; Security's forwarding warning.
4. **Settings, org units:** Security → "Check your Admin console settings" → "Allow Radar to read settings" → Google's
   additional-access screen listing exactly the three scopes, the client id in the address bar → grant → back on Security,
   the scan runs → each check with its units. The Admin console beside it: the Organizational units page (the same units);
   Gmail → End user access → automatic forwarding for `/Demo` and for the root, matching Radar's two rows; 2-step verification
   for `/Demo`. Change one value in the console (for example forwarding in `/Demo`), rescan, show Radar's row change.
5. **Roles:** Security's admin list with role names and "Admin roles"; the Admin console's Admin roles page beside it.
6. Settings → Permissions ("Read settings, org units and admin roles: allowed"); the Disconnect section, not confirmed.

### Reply to Google (draft)

> Hello,
>
> We are adding three read-only scopes to project 914438602226 for a settings check on the app's Security screen:
> https://www.googleapis.com/auth/cloud-identity.policies.readonly, https://www.googleapis.com/auth/admin.directory.orgunit.readonly
> and https://www.googleapis.com/auth/admin.directory.rolemanagement.readonly. They are requested incrementally, only when
> an administrator opens that check and allows it; the consent screen at connect is unchanged. Nothing is written with them.
> The four scopes verified on 5 November are unchanged; the justification now also names the storage read and the admin log
> events the app reads under scopes already verified.
>
> Demonstration video: VIDEO_LINK. It shows the consent flow with the client ID visible, the additional-access screen for
> the three scopes, each setting as the app shows it beside the same setting in the Admin console, a change made in the
> Admin console and seen by the app after a rescan, and the admin roles beside the Admin console's roles page.
>
> Test access is as before: any super administrator of a Workspace domain can connect at https://workspaceradar.com; the
> settings check is on the Security screen. PAID_SENTENCE
>
> Regards, WorkspaceRadar

PAID_SENTENCE: the settings check needs no paid plan (the reads run on the scan the grant starts, ruling 516: a free domain
whose free scan is used reads them on its next scan); say so, or delete it.

## Fourth submission (planned after 26 Nov; wave 2: alerts, groups, phones and tablets, data transfers)

**State on 2026-11-22.** The four features are merged to `master` (2918125e) and deployed 2026-11-22, each flag off, the owner's
tenant in each preview list. **Nothing is saved in the console yet:** the five scopes below are not on the consent screen, so every
grant for them fails at Google (`invalid_scope`) and the app says "Google did not offer this permission" (final review N-1). The
owner adds them after the Product Hunt launch on 26 Nov, so the consent screen does not change during the launch. Consolidated on
2026-11-22 from the four specs' "Google submission" sections (alert center §10, groups audit §9, mobile devices §10, data transfer
§10); this section wins where they differ. The brief for it said "six scopes"; the four features add **five**.

**Combine with the third submission if it is still unsent.** The settings audit's three scopes ("Third submission" above) are also
not saved. One Data Access save and one video can cover both (ruling 506's reasoning: every save opens a review): add all eight
scopes, paste both sets of justifications, and film both shot lists in one take.

| | Scopes |
|---|---|
| Added (incremental, never at connect) | `https://www.googleapis.com/auth/apps.alerts` (Security, "Google's alerts"); `https://www.googleapis.com/auth/admin.directory.device.mobile.readonly` (Security, "Phones and tablets"); `https://www.googleapis.com/auth/admin.directory.group.readonly` and `https://www.googleapis.com/auth/apps.groups.settings` (Security, "Groups", one consent); `https://www.googleapis.com/auth/admin.datatransfer` (asked when the administrator approves their first transfer of a suspended leaver's files) |
| Kept (verified 2026-11-05) | `admin.directory.user.readonly`, `admin.reports.usage.readonly`, `admin.reports.audit.readonly`, `apps.licensing`, `openid`, `email`, `profile` |
| Not requested | `admin.directory.user` (suspensions off, ruling 91); any Gmail, Drive or Calendar content scope (CLAUDE.md §3) |

Each is asked by `GET /oauth2/grant?feature=…` (`ALERT_CENTER`, `DEVICES_READ`, `GROUPS_READ`, `DATA_TRANSFER`), the connect set
plus the feature's scopes, `include_granted_scopes=true`, from a signed-in session by the account that connected the domain, and
only while the feature's flag or preview list is on for that domain (otherwise the grant endpoint is a 404). None is restricted;
`apps.alerts`, `apps.groups.settings` and `admin.datatransfer` are worded by Google as "see and delete" or "view and manage".

### APIs to enable (Google Cloud project `workspaceradar`)

- **Google Workspace Alert Center API** (`alertcenter.googleapis.com`): **enabled 2026-11-22.**
- **Groups Settings API** (`groupssettings.googleapis.com`): **enabled 2026-11-22.**
- **Admin SDK API** (`admin.googleapis.com`): already on; it serves Directory's groups and mobile devices and the Data Transfer API.
- (The third submission's **Cloud Identity API**, if that one is combined with this.)

### What the code calls

| Scope | Calls (all in `HttpGoogleWorkspaceClient` and `google/write/`) |
|---|---|
| `apps.alerts` | `alerts.list` only (`GET alertcenter.googleapis.com/v1beta1/alerts`), once a scan, `filter=createTime >= …` 30 days, `orderBy=createTime desc`, `pageSize=100`, `fields=nextPageToken,alerts(alertId,createTime,type,source,deleted,metadata(status,severity))`, at most 5 pages. Never `get`, `delete`, `undelete`, `batchDelete`, `batchUndelete`, `feedback` or `settings` (`ArchitectureTest`) |
| `admin.directory.device.mobile.readonly` | `mobiledevices.list` only, once a scan, `projection=FULL`, `fields=nextPageToken,mobiledevices(resourceId,email,model,os,type,status,lastSync,deviceCompromisedStatus,encryptionStatus)`, at most 30 pages of 100. Never `mobiledevices.action` or `delete` (`ArchitectureTest`) |
| `admin.directory.group.readonly` | `groups.list` (`fields=nextPageToken,groups(id,email,name,directMembersCount)`) and `members.list` (`fields=nextPageToken,members(id,email,role,type)`) for the first 200 groups |
| `apps.groups.settings` | `groups.get` of the Groups Settings API only, `fields=email,whoCanJoin,whoCanViewGroup,whoCanViewMembership,whoCanPostMessage,allowExternalMembers`. Never `groups.update` or `groups.patch` (`ArchitectureTest`) |
| `admin.datatransfer` | `applications.list`, `transfers.list` (the leaver's earlier transfers), **`transfers.insert` once per transfer an administrator approved** (the fourth Google write, `google/write/`, run only by `ActionExecutor` for an approved proposal, recorded in `action_evidence`; it cannot be undone), and `transfers.get` until Google reports it finished |

`ArchitectureTest` allow-lists exactly four Google writes, all in `google/write/`: release a licence, re-assign it, set
`suspended` (off in production), and the data transfer.

### Justification per scope (paste where the console asks per scope)

**`apps.alerts`**

> WorkspaceRadar shows a Google Workspace administrator the alerts Google's alert center raised for their own domain in the last
> 30 days (for example a leaked password, a suspicious sign-in, a compromised device or a domain data export), counted by type with
> their severity and status, on the app's Security page and as a count in the weekly email the administrator subscribes to. The app
> calls only alerts.list, with a field mask that leaves out each alert's details and assignee; it stores each alert's identifier,
> type, source, creation time, status and severity, never the people or devices an alert names. It never deletes, restores or changes an
> alert. Google offers no read-only scope for alerts, so apps.alerts is the narrowest one available. The permission is requested
> only when the administrator presses "Allow Radar to read Google's alerts" on the Security page, never at sign-in.

**`admin.directory.device.mobile.readonly`**

> Used only when the administrator opens "Phones and tablets" on the Security screen and allows it. WorkspaceRadar lists the
> domain's mobile devices with the Directory API (`mobiledevices.list`, read-only, with a field mask) to show which phones and
> tablets still hold the work account of a suspended or archived user, which ones Google reports as compromised, and which
> have not synced for 90 days, next to each user's licence. It reads only each device's type, model, operating system, status,
> last sync time, compromised and encryption status and owner address, and Google's id for the device, used in memory only to
> count it once and never stored. It never reads IMEI, serial number, MAC address, phone
> number or installed apps, and it never approves, blocks, wipes or deletes a device: the administrator does that in the Admin
> console. The read-only scope is the narrowest that permits `mobiledevices.list`.

**`admin.directory.group.readonly` and `apps.groups.settings`** (one consent; paste under each)

> WorkspaceRadar helps Google Workspace administrators audit their domain; with this permission it only reads. With admin.directory.group.readonly it lists the
> domain's groups (address, name, member count) and each group's direct members (role, type and the domain of each address) to show
> the administrator which groups have members outside the domain and which are owned only by suspended or archived users. With
> apps.groups.settings it calls only groups.get, to read six settings of each group (who can join, who can view the group and its
> membership, who can post, whether outside members are allowed), to show which groups anyone on the internet can join or read.
> Google offers no read-only scope for group settings; the app never calls groups.update or groups.patch, which a build-time test
> enforces, and the app's screen tells the administrator so before Google's consent screen. Member addresses are not stored: only
> counts and outside domains, and suspended users are matched to the administrator's own accounts. Both scopes are requested only
> when the administrator presses "Allow in Google" in the app's Security screen.

**`admin.datatransfer`**

> WorkspaceRadar helps a Google Workspace administrator offboard people who have left. On the leaver checklist, for a
> suspended account, the administrator can choose a colleague and approve the transfer of the leaver's Google Drive files
> (and, if they tick it, their future calendar events) to that colleague. The app uses the Data Transfer API only for that:
> applications.list to confirm Drive and Calendar can be transferred in the domain, transfers.list to make sure no transfer
> from that person is already under way, transfers.insert once for the transfer the administrator approved, and transfers.get
> to show its status until Google reports it complete. Nothing is transferred without the administrator choosing the
> recipient and confirming that it cannot be undone. The app never reads file contents or names; it keeps Google's request
> and answer for each call it makes (the transfer id, the two accounts' ids and the status), as the record of the administrator's approval. The scope is requested only when the administrator approves their first transfer, never at sign-in.

### The combined box (Data Access): sentences to add

Append to the box saved on 2026-11-03 (or to the third submission's combined box, if it goes in the same save):

> Asked only when the administrator allows each on the Security screen, never at sign-in: apps.alerts lists Google's own alerts
> for the domain (alerts.list only, no alert details or assignee; Google offers no read-only alert scope, and the app never deletes
> or changes an alert); admin.directory.device.mobile.readonly lists the domain's phones and tablets (mobiledevices.list only, no
> device identifier kept; the app never wipes, blocks or approves a device); admin.directory.group.readonly and
> apps.groups.settings list the groups, their direct members (role, type and address domain only) and six settings of each, to show
> groups open to the internet or to outside members (groups.get only; the app never changes a group). Asked only when the
> administrator approves the first transfer of a suspended leaver's files to a colleague: admin.datatransfer, used only for the
> transfers the administrator approved (transfers.insert once each) and to show where they stand. No narrower scope exists for any
> of these.

### Console steps (the owner, after 26 Nov)

1. The two APIs above are enabled (done 2026-11-22). Admin SDK API is on.
2. Google Auth Platform → Data Access → Add or remove scopes → paste the five scopes (and the third submission's three, if
   combined) → Update. **Each must be listed as sensitive**; if one is listed as restricted, stop (CLAUDE.md §3). **Do not save
   yet.** Adding them is what stops `invalid_scope`: from then on the grants reach Google's screen (unverified, for the
   developer's own domain only).
3. Leave the Marketplace SDK's App Configuration scopes as they are (an admin install grants the connect set; these are asked at
   the moment of use).
4. The live checks of each spec on the owner's tenant, test users only: alert center §9 (check 1, the gate, first: Google's
   guide says a service account may be required), groups audit §8, mobile devices §10, data transfer §11. A failed gate keeps that
   feature off and out of the save.
5. Film (below), upload unlisted.
6. **One save** on Data Access with the justifications, the combined box and the video link; submit in the Verification Center
   and reply on Google's thread (below).
7. On approval, per feature: the flag `=true` in the instance's `.env` and its preview list emptied, then deploy. Update this file,
   `docs/STATUS.md` §0 and `CLAUDE.md`.

### The film (combined shot list; the owner records)

Prerequisites: every earlier grant revoked at myaccount.google.com/permissions, so each consent screen shows in full; the four
preview lists holding the owner's customer id; a suspended, still-licensed test user with a phone signed in (for the device and
transfer shots) and an active test colleague to receive the files; one test group open to the internet, one with an outside
member, one owned only by the suspended test user; a recent alert in the alert center if there is one. The client id readable in
the address bar on every Google screen.

1. Landing → Connect → consent with every connect scope readable → Home after the scan (the verified scopes, briefly).
2. **Alerts.** Security → "Google's alerts": the offer quoting "See and delete your domain's alerts" and saying Radar only reads →
   "Allow Radar to read Google's alerts" → Google's additional-access screen with the `apps.alerts` line → Continue → back on
   Security, "Permission granted.", the scan runs → the table by type, severity, status and latest day, the summary line → "Open the
   alert center in the Admin console": the same alerts in Google's console → Home's "What changed" (or the weekly email) with the
   counts-only alert line.
3. **Phones and tablets.** Security → "Phones and tablets" → "Allow Radar to read phones and tablets" → Google's screen listing the
   one scope → Allow → the scan runs → the summary, the leaver's phone, the compromised chip; Admin console → Devices → Mobile
   devices beside it, the same device and its last sync → the leaver's review on Home, its console link opens Devices; the
   narration says Radar never wipes or blocks → People: the device count beside the leaver's seat.
4. **Groups.** Security → "Groups": the offer's sentence about "view and manage" in view → "Allow in Google" → Google's screen with
   both scopes → allow → "Permission granted.", the scan, then "Groups": the open group's chip, the partner group's outside domain,
   the group owned by the suspended test user → Home's three reviews ("Review which groups …"), "Open Admin console" opens the Admin console's
   Groups page → in the Admin console, make the open test group invited-only, rescan, that finding gone.
5. **Data transfer.** People → Leavers → the suspended test user's checklist at Data transfer → "Transfer files…" → the dialog:
   the "cannot be undone" sentence, choosing the colleague, the calendar box and its caveat, ticking the acknowledgement →
   "Transfer files" → Google's incremental screen showing only "View and manage data transfers between users in your
   organization" → allow → back on People ("Permission granted.") → the step shows Requested, then In progress or Completed →
   Activity → Actions → Details with the request and Google's answer → the Admin console's Data transfers page (or the colleague's
   My Drive transfer folder) showing the same transfer.
6. myaccount.google.com/permissions: WorkspaceRadar's access, the new permissions listed; Radar's Settings → Permissions.

(If combined with the third submission, its shots 4 to 6 go between 1 and 2 here.)

### Reply to Google (draft)

> Hello,
>
> We are adding five scopes to project 914438602226, each requested incrementally, only when an administrator uses the feature;
> the consent screen at connect is unchanged: https://www.googleapis.com/auth/apps.alerts (Google's alert list, listed only),
> https://www.googleapis.com/auth/admin.directory.device.mobile.readonly (the mobile device list, read only),
> https://www.googleapis.com/auth/admin.directory.group.readonly and https://www.googleapis.com/auth/apps.groups.settings (groups,
> their members and settings, read only), and https://www.googleapis.com/auth/admin.datatransfer (a transfer of a suspended
> leaver's Drive files, and optionally future calendar events, to a colleague, made only for the transfer the administrator
> approved). Nothing is deleted or changed with the first four. The four scopes verified on 5 November are unchanged.
>
> Demonstration video: VIDEO_LINK. It shows the consent flow with the client ID visible, each additional-access screen, each
> feature in the app beside the same data in the Admin console, a group changed in the Admin console and seen by the app after a
> rescan, and a transfer approved in the app and shown on the Admin console's Data transfers page.
>
> Test access is as before: any super administrator of a Workspace domain can connect at https://workspaceradar.com. PAID_SENTENCE
>
> Regards, WorkspaceRadar

PAID_SENTENCE: the three reads need no paid plan; approving a transfer does ("Approving a transfer needs the paid plan; tell us
the domain and we will enable it", then add it to `BILLING_COMP_CUSTOMER_IDS`). Each feature is also behind its preview list
until approval: a reviewer's domain must be added to the four `*_PREVIEW_CUSTOMER_IDS` lists for the test, and taken out after.

## Other fields

- **App homepage:** `https://workspaceradar.com/` · **Privacy:** `/privacy` · **Terms:** `/terms`
- **Authorised domain:** `workspaceradar.com`, verified in Search Console (2026-10-05).
- **Contact for Google's reviewers:** the developer contact email on the Branding page.
