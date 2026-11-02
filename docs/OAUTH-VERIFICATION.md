# Google OAuth verification: submission material

Drafted 2026-10-05 for the Verification Center of GCP project `workspaceradar`
([`GOOGLE-SETUP.md`](GOOGLE-SETUP.md) §2 step 7). Every claim below is traced to the code; if a
Google call changes in `HttpGoogleWorkspaceClient.kt`, re-check this file.

**Branding: verified and published 2026-10-05** (consent screen shows WorkspaceRadar's name and
links). **Data access: submitted 2026-11-02, under review.** All five sensitive scopes, including
`admin.directory.user`, are on the consent screen with their justifications saved. Video, unlisted:
https://www.youtube.com/watch?v=VIDEO_ID_REMOVED ("As recorded" below).

**Order Google enforces:** branding verification first (Branding → "Verify branding"), then data
access. Branding review reads the home page and privacy policy, so the legal pages must be out of
draft first (`docs/legal/README.md`).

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

## Other fields

- **App homepage:** `https://workspaceradar.com/` · **Privacy:** `/privacy` · **Terms:** `/terms`
- **Authorised domain:** `workspaceradar.com`, verified in Search Console (2026-10-05).
- **Contact for Google's reviewers:** the developer contact email on the Branding page.
