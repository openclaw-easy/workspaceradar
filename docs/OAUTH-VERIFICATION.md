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

**December suspension review: dropped for now, owner's decision 2026-11-05.** Text below about December describes that plan. To revive it: a non-admin test user at least 30 days old, a scan with complete usage reports, the film, `AGENT_SUSPENSIONS_ENABLED=true`, and the suspension copy restored (`docs/legal/README.md`).

## Scope justifications (paste one per sensitive scope)

The scan only reads: `HttpGoogleWorkspaceClient` issues `GET` requests, and `ArchitectureTest`
fails the build if a file both names a Google API host and makes a write call, except the
allow-listed `google/write/` package (agent step 2, from 2026-10-31), which makes exactly three
calls and only for a proposal the administrator approved: remove a licence assignment, assign a
licence (the undo), and set a user's `suspended` flag. Data is fetched only when the connected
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

## Other fields

- **App homepage:** `https://workspaceradar.com/` · **Privacy:** `/privacy` · **Terms:** `/terms`
- **Authorised domain:** `workspaceradar.com`, verified in Search Console (2026-10-05).
- **Contact for Google's reviewers:** the developer contact email on the Branding page.
