# The local end-to-end harness

The owner's rule: every change is verified end to end before it deploys. This starts the **real app** on localhost, with
only Google stood in for, so that a person or a browser can use it. Nothing here is in `src/main` or in the production jar.

## Run it

```
scripts/e2e-server.sh            # foreground, through Gradle (same as: cd backend && ./gradlew e2eServer); Ctrl-C stops it
scripts/e2e-server.sh start      # detached from the shell and from Gradle; returns once the port answers
scripts/e2e-server.sh status
scripts/e2e-server.sh stop
```

Needs Docker (see the gotchas in the project memory if a pull hangs) and Node, since it builds the frontend. Ports are 8080 for
the app and 8089 for the stub; `E2E_PORT` and `E2E_STUB_PORT` change them. Every start is a fresh, empty database.
The detached form logs to `backend/build/e2e/server.log`. Restart it after changing code: it runs the classes it started with.

| | |
|---|---|
| Sign in | `http://localhost:8080/__e2e/login` (takes `?next=/home`), as `admin@e2e.example` |
| The app | `http://localhost:8080/` |
| Status, and anything refused on its way out | `GET http://localhost:8080/__e2e/status` |
| Captured mail and the outbox | `GET http://localhost:8080/__e2e/mail`; one body to open: `/__e2e/mail/{n}.html` |
| Run the routine sweep and the sender now | `POST http://localhost:8080/__e2e/routines/run` |
| Move the clock | `POST http://localhost:8080/__e2e/clock?date=2027-01-15[&time=09:00]`; with no date, back to real time |
| Every request Google would have seen | `GET http://localhost:8089/__stub/log[?contains=used_quota]`; `POST /__stub/log/clear` |
| The fixture as it stands, with ids | `GET http://localhost:8089/__stub/fixture` |
| Scenario | `POST http://localhost:8089/__stub/scenario/{next,admin-signed-in,second-super-admin,negative-total-quota,reject-mail-app-keys,accept-mail-app-keys,addon-refused,admin-log-refused,admin-log-flood,admin-log-unknown-event,reset}` |

A second scan needs `{"force":true}`: the app's 30-minute reuse window stands, because the frontend asks for a scan on every
load. The Rescan button sends it; from curl: `curl -b jar -X POST localhost:8080/api/v1/scans -H 'Content-Type: application/json' -d '{"force":true}'`.

## What is real and what is not

**Real:** Spring Boot and every bean and scheduler of `LicenceReclaimApplication`; Postgres 16 (Testcontainers) through Flyway;
the production frontend bundle (`frontend/dist` via `copyFrontend`, and startup fails without it); `HttpGoogleWorkspaceClient`,
`HttpGoogleWorkspaceWriter`, `GoogleOAuthService`'s token refresh and revoke, with their real Google URLs; Spring Session in
Postgres; the list-price seeder; the entitlement rules (billing on and charging, domain complimentary); the real
`AgentMessageSender` up to its last call.

**Stood in for:**

| What | By | How |
|---|---|---|
| Google | `GoogleStub`, a JDK `HttpServer` on loopback | `GoogleHostRouter`, added to every `RestClient.Builder` by a `RestClientCustomizer`, re-targets a request built for `admin`, `licensing` or `oauth2.googleapis.com` at the stub, path and query untouched. The host asked for travels in a header, and the stub refuses a path sent to the wrong one |
| OAuth consent | `GET /__e2e/login` | Provisions through the real `TenantProvisioner`, and seeds the session attributes `OAuthController.callback` sets. `/oauth2/authorize` redirects here, so Connect never reaches Google |
| SES | `CapturingMailSender` | `MailConfig` steps aside for it, by its own `@ConditionalOnMissingBean` |
| Stripe | `NoStripeGateway` (`@Primary`) | Answers the four published prices at startup; every other call throws |
| Bedrock | Nothing | `AI_ENABLED` is off, so every briefing is template text. Model wording is not exercised |

**Deviations from production settings**, all passed as properties on the command line, which outrank the environment:
the session cookie is `E2E-SESSION`, not `Secure`, since a browser refuses a `__Host-` cookie on http; `agent.app-base-url` is
`https://localhost:8080` because `AgentProperties` insists on https, so a captured mail's links need `http` (`/__e2e/mail/{n}.html`
rewrites them); `scan.force-cooldown` is zero. The app's own `wr_app` marker cookie stays `Secure`: Chrome and Firefox accept that on
`localhost`, Safari does not, so use one of those two.

**The guards:** the app and the stub bind to 127.0.0.1. Any `RestClient` request to another host is refused. Any DNS lookup but
this machine's is refused, for the whole JVM, whatever library asks (`LocalhostOnlyResolverProvider`). Each refusal goes to stderr
and into `outboundRefused` in `/__e2e/status`, which must be empty. The DNS guard is checked at every start, and the server refuses to run without it. Links a browser follows to `admin.google.com`, and Google
Analytics if you accept the signed-out page's consent banner, are the browser's own and not caught.

**The stub fails visibly.** Every route, parameter and body is checked; `fields` masks are applied as Google applies them. Anything
else gets a 400 in Google's error shape, a line on stderr, and an entry under `unrecognised` in `/__stub/log`. **Look at that list:**
optional reads degrade quietly in the product, so a wrong URL on one looks like a scan that knows a little less. Suspending has
no route, on purpose: it is off. Answers follow Google's documented shapes as far as this repo knows them. It is a stand-in, so
what only live Google can settle stays on the spec's "checked live" list: the stub answering a one-user `parameters` request proves
our request and parsing, not that Google answers it the same way.

The clock moves what reads the `Clock` bean. `Instant.now()` in the app, and Postgres's `now()` (a scan's start, the sessions), stay
on real time, so moving the clock 15 days forward makes the newest scan stale for good: a rescan is still stamped with real time.

## The fixture: `e2e.example`, customer `C0e2eexample`

All on Business Standard (`1010020028`). `GET /__stub/fixture` shows the current state and the ids.

| Account | Id ends | State | Why it is there |
|---|---|---|---|
| `admin@` | 01 | Sole super admin, licensed, in daily use; Directory last login 100 days old | `SOLE_SUPER_ADMIN`, `SUPER_ADMIN_NOT_SIGNING_IN`, never proposed on |
| `alice@` | 02 | Active; Gemini add-on, used; 2 authorised apps; the largest storage (about 4,100 GB) | Add-on in use, `THIRD_PARTY_APP` |
| `bob@` | 03 | Active; Gemini add-on, unused; forwards mail to `agency-outside.example` | `MAIL_FORWARDED_OUTSIDE`; the add-on is "not judged" on a first scan, then `UNUSED_AI_ADDON` |
| `carol@` | 04 | Active; IMAP answered with Google's "never" (the sentinel), otherwise in daily use | The pool. `scenario/second-super-admin` makes her a super admin |
| `dave@` | 05 | Active only by IMAP (no web Gmail, writes nothing); Directory last login 100 days old | Mail-app use counts: ACTIVE and "not signed in recently"; with `scenario/reject-mail-app-keys`, DORMANT |
| `erin@` | 06 | Active, no 2-step | `NO_2SV`. `scenario/next` removes her: `USER_GONE` |
| `dormant1@`, `dormant2@` | 07, 08 | Licensed, last use 120 and 150 days ago, mail still arriving | `DORMANT_SEAT`, HIGH confidence, a release |
| `leaver@` | 09 | Suspended, licensed, 12 GB (12,288 MB) | `SUSPENDED_STILL_LICENSED`, "It holds about 12 GB" |
| `small@` | 10 | Suspended, licensed, 300 MB | The same, "less than 1 GB" |
| `nolicence@` | 11 | Suspended, no licence | No finding, no storage read |
| `archived@` | 12 | Archived | No verdict, no storage read |
| `info@` | 13 | Licensed, reads mail, creates nothing | `SHARED_MAILBOX_ON_PAID_SEAT` |
| `ghost@` | 14 | Licensed, created 1000 days ago, never signed in, first password never set | `DORMANT_SEAT` with "Nobody has ever signed in to this account …, and its first password was never set." on its release |
| `newhire@` | 15 | Licensed, created 10 days ago, never signed in | No finding (inside the window); People's Never signed in tag |

**Add-ons.** `dormant1@` and `bob@` hold AppSheet Enterprise Standard (`101038`); `leaver@` Google Voice Starter; `small@` Google Vault; `nolicence@` Vault Former Employee; `archived@` an Archived User licence (`1010340006`). Licensing answers 400 for `101005` and 404 for `101040` (the products the domain does not have); every other product lists its holders or nothing.

**Admin log** (anchored to the day the stub's state was made, 09:30 UTC; the numbers are days back): `admin@` suspends `leaver@` (40),
requests a transfer of "Drive and Docs" to `alice@` and routes `leaver@`'s mail to `alice@` (39), revokes a token (38); suspends `small@`
(50) and requests an export of her mailbox with a search query (45); sets up an email monitor on `bob@` to
`audit.outside.example` (3); turns off `erin@`'s 2-step verification (2); `small.old@` loses admin privileges (65) and is
renamed `small@` (55); `former@`, no seat, is suspended (20) and, automated, unsuspended (19); `reseller@partner.example`
enforces 2-step verification (20); automatic licensing is turned off (10); a Marketplace app is installed (15); six Gmail
setting changes yesterday, one with an address as its value, and two copies of them Google logs too (ruling 235): Spam filter again
for another edition (`GMAIL`), and Approved senders again as a `CHANGE_EMAIL_SETTING` at the same second; both count once.
`scenario/next` adds `DELETE_USER` for `erin@`; `second-super-admin` adds `ASSIGN_ROLE` (`_SEED_ADMIN_ROLE`) for `carol@`. The window of an event is its group's: 180 days, settings 35.

The domain uses about 14,868 GB. With 13 seats at 2 TB the pool is 26,624 GB, and after the 5 proposed releases 16,384 GB: tight, so each release carries the storage sentence. Reports have landed up to three days back; nearer dates answer `DATA_NOT_AVAILABLE`. Landed dates are complete, so
verdicts are HIGH confidence.

## Checklist for each release

Start it, sign in, and with the browser's console and network panes open:

1. **The scan.** Connect screen to `/__e2e/login`, the first scan runs, Home shows the euro figure. It finishes COMPLETE.
   Home's "What changed" carries the admin log's first-look line (only on this first scan: a first look reads 7 days back):
   "In Google's admin log in the 7 days before this scan: 1 email monitor set up, 2-step verification turned off for 1 account,
   4 app settings changed in 1 app." with "See admin changes".
2. **The stub's log.** `unrecognised` is empty. `/__e2e/status` has an empty `outboundRefused`. No console errors, no failed
   requests, no CSP violations.
3. **Storage reads.** `/__stub/log?contains=used_quota` shows one request each for `leaver`'s and `small`'s ids, with `/users/all/` in
   none of them, and none for `nolicence` or `archived`.
4. **Each screen.** Home, People, People/AI, Activity, Security, Settings: figures agree, each with its provenance tag, and the plan's
   wording (no plan declared, then Flexible, then Annual with a renewal date in Settings; rescan and read the sentences after each).
5. **A release and its undo.** Approve one on `/p/{id}`. The log shows the Directory read, the licence read and the `DELETE`; Activity
   shows Google's answer. Undo it: `POST` to `.../user`, and the licence is back in `/__stub/fixture`. Proposals to suspend do not
   appear, and no `PUT` ever reaches the stub.
6. **The second scan.** `POST /__stub/scenario/next`, force a rescan: `USER_GONE` for `erin@` with its dated sentence:
   "This account was deleted on {today} (Google's admin log) …".
   - The briefing facts on Home say "… since {the previous scan's date}: 1 account deleted."; People lists `erin@` as gone,
     "Deleted on {today}", "Restore by {today + 19}: 19 days left." Move the clock to that day (`/__e2e/clock?date=…`), reload
     People: "today is the last whole day"; a day later: "The window may have closed on …". Put the clock back (no date).
   - `admin-signed-in` and `second-super-admin`, rescan: the two super admin findings resolve; erin's `USER_GONE` resolves too
     (she is no longer in the Directory, so read her People line before this rescan); carol's admin role review reads
     "This account was given an admin role on {today} (Google's admin log)."
   - One more rescan with nothing new: no admin log line on Home.
7. **The renewal countdown.** Annual plan, renewal date 90 days out, switch it on in Settings, `POST /__e2e/routines/run`, read
   `/__e2e/mail`. Then 30 and 16 days (by the date, or by the clock), a Monday with the weekly briefing on (held to the next day),
   a stale scan (the fixed notice) and a date passed before sending (`lastError` is `RENEWAL_DATE_PASSED` in the outbox).
8. **Whatever this release changed**, driven by hand, and a stub row added if the fixture cannot reach it.

If it reveals a bug: fix it in `src/main`, never by bending the stub, unless the stub is what misread Google.
9. **Licence signals (spec 2026-11-19).**
   - `/__stub/log?contains=timestamp_last_imap`: probes of the three mail-app keys alone with `maxResults=1` before the first
     resolver probe (two: the newest candidate date has not landed in the stub), then the keys in every report request. `dave@` is ACTIVE ("Last used Mail app (IMAP)"), his drawer shows
     the key with "Mail app (IMAP)" beside it and no "could not be read" line; `carol@`'s IMAP "never" counts as no use, not as an error.
   - `POST /__stub/scenario/reject-mail-app-keys`, force a rescan: the scan finishes COMPLETE; the log shows the 400 on the probe
     and no report request naming the keys; `dave@` is DORMANT; his drawer says "Mail-app use (IMAP, POP, web) could not be read
     on this scan." Then `accept-mail-app-keys`, rescan: Home's "What changed" says "1 seat now counted as active: reads mail in a
     mail app", not "returned to activity"; History lists him under "Now counted as active"; one more rescan says neither.
   - `ghost@`'s release on `/p/{id}` carries the never-signed-in sentence with the password clause; People's "Never signed in"
     filter lists `ghost@` and `newhire@` and nobody else.
   - `/__stub/log?contains=/product/`: one listing per add-on product (twelve), plus `Google-Apps`, `101047` and `101068`.
     People shows AppSheet on `dormant1@` and `bob@`, an "Archived accounts" section with `archived@` and `nolicence@`, and no
     "could not read" line (400 and 404 are silent). Home's profile says "1 archived account on Google Workspace Business
     Standard - Archived User".
   - Activity: `ADDON_ON_IDLE_SEAT` for `dormant1@` (AppSheet, unpriced), `leaver@` (Voice) and `small@` (Vault); reviews for
     Voice and Vault with their sentences; no finding for `bob@`, `nolicence@` or `archived@`. Set a price for
     AppSheet Enterprise Standard in Settings, force a rescan: a release of it on `dormant1@`; approve it: the log shows the
     Directory read, `GET` and `DELETE` on `/product/101038/sku/1010380002/user/dormant1@e2e.example`; undo: a `POST` puts it
     back in `/__stub/fixture`.
   - `POST /__stub/scenario/addon-refused`, rescan: People says "Could not read on this scan: AppSheet"; the AppSheet finding
     stays open and an open AppSheet release is not withdrawn.

10. **Admin log (spec 2026-11-19 admin log).** Walk it after steps 1 to 9: by now `erin@` is deleted and `carol@` is a super admin, so
   today's two events (the deletion, the role given to carol) sit above everything below. Do not repeat `scenario/next` or
   `second-super-admin`; step 6 has used them.
   - `POST /__stub/log/clear`, force one rescan, then `/__stub/log?contains=applications/admin`: 42 requests, each with `eventName=`
     and no `endTime`; settings names start 35 days back, the rest 180; `unrecognised` empty.
   - Security, "Admin changes" (30 days), newest first by day: yesterday's Gmail row reads "admin@e2e.example changed 4 Gmail settings"
     and opens to "Autoforwarding changed (changed 3 times)" and three more lines ("Spam filter changed" once, no "Approved senders
     list"), no value anywhere; `CHANGE_APPLICATION_SETTING`
     in small type and "Google's response" opening JSON with no `NEW_VALUE`. Already in this view: the reseller ("an admin at
     partner.example", 20 days), `former@` suspended ("an account Radar has no record of", 20), its unsuspension marked "automatic"
     (19), the Marketplace app (15) and automatic licensing turned off (10). "Show 6 months" adds only what is older than 30 days: the
     leaver's four steps (suspended 40, transfer and mail routing 39, token revoked 38), small@'s suspension (50) and mailbox export
     (45), the rename ("changed small@e2e.example's address", 55) and "removed admin privileges from small@e2e.example" (65).
   - small@'s evidence drawer: the `REQUEST_MAILBOX_DUMP` response names her, and holds no `SEARCH_QUERY_FOR_DUMP`.
   - People, "Leavers": `leaver@` "4 of 4 steps seen"; `small@` "1 of 4", with "Mailbox export requested on …" and storage
     "less than 1 GB"; each Not seen line names the date the log was read from; only the Mail line adds that a Gmail routing rule, a group or a delegate would not show in the log.
   - Archived User: `leaver@`'s and `small@`'s reviews say "Google publishes no Archived User price." and "Your domain already has
     1 account on Archived User licences". Settings lists `1010340006` with the add-ons (archived@ holds one, so it is not repeated
     under "Optional: what an Archived User licence costs you"); set a rate below the list price there, e.g. 4.00, force a rescan:
     both reviews now say "With the price you entered, that is 4.00 EUR a month instead of … EUR (list price)."
   - `POST /__stub/scenario/admin-log-unknown-event`, rescan: Security says "Part of Google's admin log could not be read on this scan
     (sign-in protection)". `reset`, `POST /__stub/log/clear`, then `admin-log-flood`, rescan: the log shows five pages of `CHANGE_APPLICATION_SETTING` and no
     sixth; Security names "app settings". `reset`, clear the log again, then `admin-log-refused`, rescan: one admin request; Security says "Google's admin
     log could not be read on this scan, so no admin changes are shown. That does not mean there were none."; the scan is COMPLETE.
     `reset` after. (`reset` rebuilds the fixture, so `erin@` and the log's anchor day start over.)
   - `/__e2e/status`: `outboundRefused` empty.
