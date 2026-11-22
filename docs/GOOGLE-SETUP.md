# Google Cloud and Marketplace setup

The Google side of a launch, in order. The server side is
[`infra/lightsail/README.md`](../infra/lightsail/README.md) (live since 2026-10-05).
The live domain is `workspaceradar.com`.
`app.example.com` stands for the product domain throughout.

**State on 2026-10-06:** §1 and §2 steps 1–6 are done, in the Google Cloud project
**`workspaceradar`** (display name WorkspaceRadar, owned by the owner's Google account; not the
unrelated project). Done:
- The three APIs are enabled.
- Audience External; branding links point at `workspaceradar.com`, the authorised domain.
- `workspaceradar.com` is verified in Search Console as a Domain property (TXT record
  `google-site-verification=…` at the apex in Route 53; keep it, or verification lapses).
- The seven scopes are added. Google files the four admin scopes, including
  `admin.reports.audit.readonly`, as **sensitive**; **none is restricted**, so Rule 1 holds. The
  eighth, `admin.directory.user`, was added on 2026-10-31, also sensitive.
- Web client "WorkspaceRadar" (`000000000000-exampleclientid.apps.googleusercontent.com`)
  with redirect URI `https://workspaceradar.com/oauth2/callback`. Its values are in Secrets
  Manager and on the instance (`sync-google-client.sh`, `check-secret-sync.sh` green), and
  `/oauth2/authorize` redirects to Google with that client ID.
- Publishing status **In production** (step 6). Branding verification passed and was published;
  the legal pages are final.
- The first live connect (§4) ran on 2026-10-05 on `workspaceradar.com` itself (Business Starter
  trial, billed from 19 October), as `admin@workspaceradar.com`. `users.list`,
  `licenseAssignments.listForProduct` and `userUsageReport.get` all answered; the scan then
  stopped correctly on "no usage data", because the domain was a day old.

**2026-11-03:** `admin.directory.user` comes off the consent screen and the verification when the new video is saved, and suspensions are off, until a separate review of that scope, dropped for now by the owner on 2026-11-05 ([OAUTH-VERIFICATION.md](OAUTH-VERIFICATION.md), "Second submission").

**State on 2026-10-31:** the eighth scope, `admin.directory.user` (agent step 2), is on the
consent screen; the console files it as sensitive, and the justification for all five sensitive
scopes is saved. Approved actions are on in production, and the incremental grant of that scope
ran live on `workspaceradar.com`.

**State on 2026-11-02:** step 7 is **submitted and under review**, with the demo video
(`OAUTH-VERIFICATION.md`, "As recorded and submitted"). A live scan has finished (partial).

**State on 2026-11-05:** step 7 is **approved** for the four sensitive scopes requested at connect, so the
unverified-app warning and the 100-user cap no longer apply to them. `admin.directory.user` is not verified.

**Still open:** the rest of §4; then §3.

## 1. The Google Cloud project

1. In the project that owns the OAuth client, enable three APIs (APIs & Services → Library):
   - **Admin SDK API** (`admin.googleapis.com`): Directory and Reports.
   - **Enterprise License Manager API** (`licensing.googleapis.com`).
   - **Google Workspace Marketplace SDK** (`appsmarket-component.googleapis.com`).

   Docs: <https://support.google.com/googleapi/answer/6158841>,
   <https://developers.google.com/workspace/marketplace/enable-configure-sdk>.

## 2. The OAuth consent screen

Console → Google Auth Platform (formerly "OAuth consent screen"). Docs:
<https://developers.google.com/workspace/guides/configure-oauth-consent>.

1. **Audience: External.** Customers are other Workspace domains.
2. **Branding:** the app name, a support email, and on the product domain:
   - home page `https://app.example.com/`
   - privacy policy `https://app.example.com/privacy`
   - terms of service `https://app.example.com/terms`

   Google reviews those pages. They are final since 2026-10-05 (`docs/legal/README.md`).
3. **Authorized domain:** `example.com`, verified in Google Search Console by the same Google
   account that owns the project (<https://support.google.com/webmasters/answer/9008080>).
4. **Data access (scopes):** add exactly the seven scopes the code requests, copied from
   `backend/src/main/kotlin/com/licencereclaim/auth/OAuthScopes.kt`:
   ```
   https://www.googleapis.com/auth/admin.directory.user.readonly
   https://www.googleapis.com/auth/admin.reports.usage.readonly
   https://www.googleapis.com/auth/admin.reports.audit.readonly
   https://www.googleapis.com/auth/apps.licensing
   openid
   email
   profile
   ```
   Once approved actions (agent step 2) are to go on, add an eighth, **incremental; not requested
   at connect** (the app asks for it only when an admin first approves a suspension):
   ```
   https://www.googleapis.com/auth/admin.directory.user
   ```
   It is a write scope on the Directory API (it sets a user's `suspended` flag and nothing else);
   `OAuthScopes.DIRECTORY_WRITE`. Add it to the consent screen and the verification submission
   before `AGENT_ACTIONS_ENABLED=true` (`OAUTH-VERIFICATION.md`). Google's list of restricted scopes
   (checked 2026-09-27) contains no `admin.*` scope, so it should be sensitive like the other four,
   but **confirm it in the console's scope picker**; a restricted answer would be a budget decision
   (CLAUDE.md Rule 1), not a technical one. **Done 2026-10-31:** added in project `workspaceradar`;
   the Data access page lists it under "Your sensitive scopes", and the restricted list is empty.
   The console may list `email` and `profile` by their long names
   (`https://www.googleapis.com/auth/userinfo.email`, `.../userinfo.profile`). They are the same
   scopes, and the code accepts both forms.
   **Confirmed 2026-10-05:** the console lists `admin.reports.audit.readonly` (and the other three
   admin scopes) as *sensitive*, not *restricted*, so CLAUDE.md Rule 1 doesn't apply.
5. **Credentials:** the OAuth client (Web application) gets the authorized redirect URI
   `https://app.example.com/oauth2/callback`, i.e. `https://workspaceradar.com/oauth2/callback`.
   Its ID and secret go into Secrets Manager (`licence-reclamation/app`) first, then into the
   instance's `.env`. Then run `infra/lightsail/check-secret-sync.sh` (`infra/lightsail/README.md`,
   "Common tasks").
6. **Publishing status: "In production", BEFORE onboarding anyone, including the trial
   domain.** In "Testing", refresh tokens expire after 7 days
   (<https://developers.google.com/identity/protocols/oauth2#expiration>, "Refresh token
   expiration"). Every connected domain's weekly rescan would then fail with `AUTH_FAILED`, and
   its admin would have to connect again.
7. **Verification** (submission text and video script: [`OAUTH-VERIFICATION.md`](OAUTH-VERIFICATION.md)). Until the app is verified, Google shows an "unverified app" warning on the
   consent screen, and the app is capped at 100 users
   (<https://support.google.com/cloud/answer/7454865>). Submitting needs
   (<https://support.google.com/cloud/answer/13463073>):
   - a demo video showing the consent screen, with the client ID visible, and then each scope in
     use in the app;
   - a written justification for every sensitive scope: what feature uses it, and why a
     narrower scope would not do. `apps.licensing` is Google's only licensing scope; the only
     mutating calls are the four in `google/write/` (the fourth, a data transfer, since 2026-11-21 under its own
     `admin.datatransfer` scope), each run for a proposal the admin approved (`ArchitectureTest` allow-lists exactly those). The incremental `admin.directory.user` is
     justified in `OAUTH-VERIFICATION.md`.

## 3. The Marketplace SDK

**Listing live since 2026-11-10:** https://workspace.google.com/marketplace/app/workspaceradar/914438602226 (rejected once on
2026-11-06 for missing ™ marks and test credentials; `progress.md`). Visibility is Public and locked. Any later change to the
Store Listing goes through Google's review again.

Console → Google Workspace Marketplace SDK → App configuration. Docs:
<https://developers.google.com/workspace/marketplace/enable-configure-sdk>.

1. **App visibility: decide before saving.** Google: *"Once you choose a visibility option and
   save the App Configuration page, you can't change your selection later."* The product needs
   **Public**.
2. **Installation settings: Admin Only Install.** The scopes read the whole domain, so only an
   admin can grant them.
3. **App integration: Web app**, with Universal Navigation URL `https://app.example.com/`.
4. **OAuth scopes:** the same seven as step 2.4, identically. Do **not** list `admin.directory.user`:
   it is off the consent screen and not verified (2026-11-05). A scope list that differs from the
   consent screen's is a review failure.
5. **Developer information**, then the store listing. The listing also needs the terms, privacy
   and support URLs (`/terms`, `/privacy`, `/support`).

## 4. First live connect checklist (the trial domain)

Do this with a Workspace trial domain, after the stack is deployed and step 2.6 is done. Keep
every raw response you look at (item 5): CLAUDE.md Rule 9.

**State on 2026-10-06:** item 1's connect works, but its first scan stopped on "no usage data"
(see the top). Items 2–5 are still to do, after the rescan around 2026-10-09.

1. **A full connect works.** From `https://app.example.com/`, connect as the trial domain's super
   admin, accept the consent screen, and land on the dashboard with a first scan. Check the log
   for `AUTH_FAILED` or a partial-scope warning.
2. **Every usage parameter name is accepted.** The scan asks the Reports API for all of these in
   one request (`ActivitySignalMapper.DEFAULT_SIGNALS`), and one name Google rejects fails the
   whole request with a 400:
   ```
   accounts:last_login_time
   gmail:timestamp_last_interaction
   gmail:num_emails_sent
   gmail:num_emails_received        (read for the shared-mailbox check; not a dormancy signal since 2026-10-10)
   drive:timestamp_last_active_usage
   drive:num_items_created
   chat:num_28day_conversations_read
   chat:num_28day_messages_and_reactions_sent
   ```
   Request each one **on its own**, once, with the admin's token, using
   [`userUsageReport.get`](https://developers.google.com/workspace/admin/reports/v1/reference/userUsageReport/get)
   (`/admin/reports/v1/usage/users/all/dates/<a date 3-4 days ago>?parameters=<name>&maxResults=5`).
   **`accounts:last_login_time` is the one most at risk.** Google's docs contradict themselves:
   the Accounts parameter page
   ([users-accounts](https://developers.google.com/workspace/admin/reports/v1/reference/usage-ref-appendix-a/users-accounts),
   read 2026-10-03) lists `timestamp_last_login` and no `last_login_time`, while other pages use
   `last_login_time`. Whichever name answers, the code must use that one.
3. **SSO logins.** On a domain that signs in through Okta or Entra, users may never have a Google
   login, so they have no login signal and can be judged dormant on mail and Drive alone. Ask for
   `accounts:last_sso_time` and `accounts:timestamp_last_sso` (the name on the page above) the
   same way. Whichever exists is a candidate signal to add; until then, say so to SSO customers.
4. **Licences not read today.** Only the `Google-Apps` product (every Workspace edition) and the
   Gemini add-ons (`101047`, `101068`) are read. **Archived User (`101034`) and Google Voice
   (`101033`) licences are not**, so their cost is in no figure. Note whether the trial domain has
   any (Licensing API, `product/<id>/users`), to decide whether they are worth adding.
5. **Keep the evidence.** Save the raw JSON of each response above, with date, request URL and
   the trial domain's name, under a private folder outside the repository (it names real users).
   It is the proof of which names work, and the baseline if Google changes them.
