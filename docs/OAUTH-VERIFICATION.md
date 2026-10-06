# Google OAuth verification: submission material

Drafted 2026-10-05 for the Verification Center of GCP project `workspaceradar`
([`GOOGLE-SETUP.md`](GOOGLE-SETUP.md) §2 step 7). Every claim below is traced to the code; if a
Google call changes in `HttpGoogleWorkspaceClient.kt`, re-check this file.

**Branding: verified and published 2026-10-05** (consent screen shows WorkspaceRadar's name and
links). **Data access: not submitted yet**; it needs the demo video below, which needs a
completed scan. The first live connect (2026-10-05, `admin@workspaceradar.com`) reached every API,
but the domain was a day old, so the scan stopped on "no usage data". The rescan is due around
2026-10-09; record the video after it.

**Order Google enforces:** branding verification first (Branding → "Verify branding"), then data
access. Branding review reads the home page and privacy policy, so the legal pages must be out of
draft first (`docs/legal/README.md`).

## Scope justifications (paste one per sensitive scope)

All four are read-only in use: the code never calls a mutating Google endpoint, and
`ArchitectureTest` fails the build if a file both names a Google API host and makes a write call.
Data is fetched only when the connected administrator starts a scan or the weekly rescan runs.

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
> is Google's only licensing scope; Google documents it as read/write, but WorkspaceRadar only
> calls the list method and never assigns, changes or removes a licence. Removing a licence is
> always done by the administrator in the Google Admin console.

**Why narrower scopes won't do:** each is already the narrowest Google offers for that data (the
directory scope is the `.readonly` variant; Reports usage and audit are separate read-only
scopes; licensing has no read-only variant).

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
6. Show Settings → disconnect, to show the grant is revoked.

## Other fields

- **App homepage:** `https://workspaceradar.com/` · **Privacy:** `/privacy` · **Terms:** `/terms`
- **Authorised domain:** `workspaceradar.com`, verified in Search Console (2026-10-05).
- **Contact for Google's reviewers:** the developer contact email on the Branding page.
