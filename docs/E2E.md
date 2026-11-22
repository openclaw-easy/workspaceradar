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
`E2E_SECURITY_READS=false scripts/e2e-server.sh start` runs it with the settings audit off (`licencereclaim.security-reads.enabled=false`),
for the flag-off regression walk (step 13); unset or `true` it is on, anything else refuses to start. The banner says which.
`E2E_DRIVE_SHARING=false` does the same for the Drive sharing read (`licencereclaim.drive-sharing.enabled`, step 15).
`E2E_TOKEN_LOG=false` does the same for the token log read (`licencereclaim.token-log.enabled`, step 16).
`E2E_GROUPS_AUDIT=false` does the same for the groups audit (`licencereclaim.groups-audit.enabled`, step 19).
`E2E_ADMIN_LOG_POLL=false` does the same for the daily admin-log read (`licencereclaim.admin-log-poll.enabled`, step 17). Its sweep
waits a day in the harness: `POST /__e2e/admin-log-poll/run` runs it, then the sender, at the harness's clock.
`E2E_ALERT_CENTER=false` does the same for Google's alerts (`licencereclaim.alert-center.enabled`, step 18).
`E2E_DATA_TRANSFER=false` does the same for data transfers (`licencereclaim.data-transfer.enabled`, step 21). Its poll waits a day in
the harness: `POST /__e2e/transfers/run` runs it at the harness's clock and lists every transfer row.
The detached form logs to `backend/build/e2e/server.log`. Restart it after changing code: it runs the classes it started with.

| | |
|---|---|
| Sign in | `http://localhost:8080/__e2e/login` (takes `?next=/home`), as `admin@e2e.example` |
| The app | `http://localhost:8080/` |
| Status, and anything refused on its way out | `GET http://localhost:8080/__e2e/status` |
| Captured mail and the outbox | `GET http://localhost:8080/__e2e/mail`; one body to open: `/__e2e/mail/{n}.html` |
| Run the routine sweep and the sender now | `POST http://localhost:8080/__e2e/routines/run` |
| Run the daily admin-log read and the sender now | `POST http://localhost:8080/__e2e/admin-log-poll/run` (each tenant's result and the `admin_log_poll` row) |
| Move the clock | `POST http://localhost:8080/__e2e/clock?date=2027-01-15[&time=09:00]` (the time is UTC); with no date, back to real time |
| Every request Google would have seen | `GET http://localhost:8089/__stub/log[?contains=used_quota]`; `POST /__stub/log/clear` |
| The fixture as it stands, with ids | `GET http://localhost:8089/__stub/fixture` |
| Scenario | `POST http://localhost:8089/__stub/scenario/{next,admin-signed-in,second-super-admin,negative-total-quota,reject-mail-app-keys,accept-mail-app-keys,addon-refused,addon-accepted,admin-log-refused,admin-log-flood,admin-log-unknown-event,hygiene-empty,forwarding-refused,reject-strength-keys,recovery-refused,apps-odd-shape,bands-refused,dns-clean,dns-unknown,policies-refused,policies-disabled,policies-type-400,orgunits-refused,roles-refused,drive-refused,drive-flood,drive-silent,drive-unknown-event,token-refused,token-flood,token-unknown-event,admin-log-poll,admin-log-accepted,groups-refused,groups-settings-disabled,groups-flood,groups-closed,groups-forum-deleted,reset}` |
| Google's consent screen for an incremental grant | `http://localhost:8080/__e2e/consent` (the app sends you there; `&untick=<scope>` answers at once, for curl) |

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
| Google | `GoogleStub`, a JDK `HttpServer` on loopback | `GoogleHostRouter`, added to every `RestClient.Builder` by a `RestClientCustomizer`, re-targets a request built for `admin`, `licensing`, `cloudidentity` or `oauth2.googleapis.com` at the stub, path and query untouched. The host asked for travels in a header, and the stub refuses a path sent to the wrong one |
| OAuth consent | `GET /__e2e/login` | Provisions through the real `TenantProvisioner`, and seeds the session attributes `OAuthController.callback` sets. `/oauth2/authorize` redirects here, so Connect never reaches Google |
| An incremental grant's consent | `GET /__e2e/consent` | `licencereclaim.oauth.authorization-endpoint` points `GoogleOAuthService.grantUrl` here. It checks the client, redirect URI and S256 challenge, shows a box per scope not yet held, and returns to the real `/oauth2/callback` with a code; the real exchange, customer-id read and `extendGrant` follow. The stub keeps the client's grant: each access token carries what was held when it was issued, and the three security reads refuse a token without their scope (Google's 403 `ACCESS_TOKEN_SCOPE_INSUFFICIENT`) |
| SES | `CapturingMailSender` | `MailConfig` steps aside for it, by its own `@ConditionalOnMissingBean` |
| Stripe | `NoStripeGateway` (`@Primary`) | Answers the four published prices at startup; every other call throws |
| Bedrock | Nothing | `AI_ENABLED` is off, so every briefing is template text. Model wording is not exercised |
| Public DNS (mail authentication) | `FixtureDnsResolver`, a singleton registered before the context starts | `DnsJavaResolver` steps aside by its own `@ConditionalOnMissingBean`. It answers only `e2e.example`'s four names, from the stub's state (`scenario/dns-clean`, `dns-unknown`, `reset`); any other name is unknown and listed in `dnsUnrecognised` on `/__e2e/status`, which must be empty |

**Deviations from production settings**, all passed as properties on the command line, which outrank the environment:
`licencereclaim.security-reads.enabled=true` unless `E2E_SECURITY_READS=false` (off in production until Google verifies the read scopes) and the grant's consent
screen at `/__e2e/consent`; `licencereclaim.drive-sharing.enabled=true` unless `E2E_DRIVE_SHARING=false` (off in production until the owner's live
checks, Drive sharing spec §9); `licencereclaim.groups-audit.enabled=true` unless `E2E_GROUPS_AUDIT=false` (off in production until the owner's live
checks and Google's review, groups audit spec §8), with `www.googleapis.com` routed to the stub for the Groups Settings API only; the session cookie is `E2E-SESSION`, not `Secure`, since a browser refuses a `__Host-` cookie on http; `agent.app-base-url` is
`https://localhost:8080` because `AgentProperties` insists on https, so a captured mail's links need `http` (`/__e2e/mail/{n}.html`
rewrites them); `scan.force-cooldown` is zero. The app's own `wr_app` marker cookie stays `Secure`: Chrome and Firefox accept that on
`localhost`, Safari does not, so use one of those two.

**The guards:** the app and the stub bind to 127.0.0.1. Any `RestClient` request to another host is refused. Any DNS lookup but
this machine's is refused, for the whole JVM, whatever library asks (`LocalhostOnlyResolverProvider`). Each refusal goes to stderr
and into `outboundRefused` in `/__e2e/status`, which must be empty. The DNS guard is checked at every start, and the server refuses to run without it: `org.dnsjava.spi.enable` must be
unset (dnsjava's own JVM resolver provider stays inert), the first `InetAddressResolverProvider` on the classpath must be the
guard, and a lookup of a `.invalid` name must be refused by it. dnsjava sends UDP straight to a resolver's address, which no JVM
resolver sees, so after the context starts the server also checks that the only `MailDnsResolver` bean is `FixtureDnsResolver`
and that `MailDnsStage` holds that one, and exits otherwise. Links a browser follows to `admin.google.com`, and Google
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
| `admin@` | 01 | Sole super admin, licensed, in daily use; Directory last login 100 days old; one passkey, signs in with it (2 days ago); recovery email and phone both set, to the fake `admin.recovery@recovery-fixture.example` and `+15550100100` | `SOLE_SUPER_ADMIN`, `SUPER_ADMIN_NOT_SIGNING_IN`, never proposed on; the admin table's "Passkey or security key" and "Email and phone set"; `recoveryValueStored` |
| `alice@` | 02 | Active; Gemini add-on, used; 2 authorised apps; the largest storage (about 4,100 GB) | Add-on in use, `THIRD_PARTY_APP`; `scenario/next` adds Google's `gov_attack_warning` on her |
| `bob@` | 03 | Active; Gemini add-on, unused; forwards mail to `agency-outside.example`; Google flagged a suspicious sign-in 4 days ago | `MAIL_FORWARDED_OUTSIDE`; the add-on is "not judged" on a first scan, then `UNUSED_AI_ADDON`; "Flagged by Google" and the first look's `FLAGGED` bit |
| `carol@` | 04 | Active; IMAP answered with Google's "never" (the sentinel), otherwise in daily use; 2-step on, no passkey or key, no recovery details; signs in with a password and a code sent to a phone (6 days ago) | The pool. `scenario/second-super-admin` makes her a super admin: then `ADMIN_NO_PASSKEY` (with the phone-code date) and `SUPER_ADMIN_NO_RECOVERY` |
| `dave@` | 05 | Active only by IMAP (no web Gmail, writes nothing); Directory last login 100 days old | Mail-app use counts: ACTIVE and "not signed in recently"; with `scenario/reject-mail-app-keys`, DORMANT |
| `erin@` | 06 | Active, no 2-step | `NO_2SV`. `scenario/next` removes her: `USER_GONE` |
| `dormant1@`, `dormant2@` | 07, 08 | Licensed, last use 120 and 150 days ago, mail still arriving | `DORMANT_SEAT`, HIGH confidence, a release |
| `leaver@` | 09 | Suspended, licensed, 12 GB (12,288 MB) | `SUSPENDED_STILL_LICENSED`, "It holds about 12 GB" |
| `small@` | 10 | Suspended, licensed, 300 MB; Google disabled her after a password leak 20 days ago | The same, "less than 1 GB"; "Flagged by Google" (her suspension is in the admin log, so the leaver line keeps "Suspended on …") |
| `nolicence@` | 11 | Suspended, no licence | No finding, no storage read |
| `archived@` | 12 | Archived | No verdict, no storage read |
| `info@` | 13 | Licensed, reads mail, creates nothing | `SHARED_MAILBOX_ON_PAID_SEAT` |
| `ghost@` | 14 | Licensed, created 1000 days ago, never signed in, first password never set | `DORMANT_SEAT` with "Nobody has ever signed in to this account …, and its first password was never set." on its release |
| `newhire@` | 15 | Licensed, created 10 days ago, never signed in | No finding (inside the window); People's Never signed in tag |

**Organisational units** (settings audit spec §6.2): `/` (root), `/Sales`, `/Sales/EU`, `/Leavers`. `bob@` is in `/Sales`, `alice@` in
`/Sales/EU`, `info@`, `leaver@` and `small@` in `/Leavers`, everyone else at the root. **Policies:** automatic forwarding to any address at
the root, to the domain only in `/Sales`; 2-step verification enforced only in `/Sales` (from 300 days before the fixture was made); IMAP
off in `/Sales`, on in `/Leavers`, not set at the root (`dave@` uses it); POP off at the root; third-party apps "sign-in only" at the root;
Marketplace limited to a list of two apps at the root; Drive left to Google's defaults except `/Sales/EU` and `/Leavers`, where one policy
with no `orgUnit` and a query of two unit clauses joined by `||` allows no sharing outside the domain (ruling 537); 2-step verification
also enforced in `/Leavers` for Business Standard licences only, a licence-conditioned rule that covers part of the unit (rulings 514, 565).
Ruling 559 has the mail-apps layout. **Admin roles:** `admin@` Super Admin;
`carol@` Help Desk Admin for `/Sales`, expiring 14 days after the stub's clock; a group holding User Management Admin; a custom role
"Billing contact" held by a user id the Directory does not list. The Directory's admin flags are as above (carol@ is not flagged), so steps 1
to 11 read as before.

**Groups** (groups audit spec §7, step 19): `everyone@` (everyone in the domain, no owner), `public-forum@` (anyone can join and read, outside members allowed; owner
`admin@`), `partners@` (outside members allowed: three canary outsiders at `partner.example` and `vendor.example`, and `leaver@`; owner
`bob@`), `old-project@` (owned only by `leaver@`, `archived@` a member), `support@` (anyone can send it mail; owner `carol@`), `staff-club@` (anyone can join, outside members not allowed; owner `dave@`).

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

**Hygiene extras (spec 2026-11-20 §10).** The Accounts report answers the three strength keys (passkeys and security keys 0
unless the table says otherwise; `is_2sv_protected` as 2-step); `scenario/reject-strength-keys` answers them 400. The `login` log
answers the ten account warnings (180 days, anchored as the admin log) and `login_success` per admin (30 days), and refuses any
other `eventName` but forwarding, a `login_success` read for an account that is no admin, and a domain-wide one;
`forwarding-refused` refuses the whole `login` log (warnings and sign-ins too). A `users.get` naming a recovery field must ask
`fields=id,recoveryEmail,recoveryPhone` and nothing beyond, for a super admin only (`recovery-refused`: 403); every other mask
drops the recovery keys. The customer report's storage figures, its three band counts (from each user's storage against 2 TB:
9 under 50 %, 1 from 50 to 80 %, 5 at 80 % or more on the first scan) and `accounts:authorized_apps` (Zoom for Google Workspace 3,
Slack 2, Calendly 1, with Google's `client_id`, a count sent as a string and as a number, one name under `app_name`) are three
separate requests, and the stub refuses a request that mixes them; `bands-refused` answers the bands 400, `apps-odd-shape` sends
entries nothing can count. DNS for `e2e.example`: MX `smtp.google.com`, SPF `v=spf1 include:_spf.google.com ~all` beside a
verification record, no DMARC, no DKIM under `google` (one gap: DMARC); `dns-clean` adds DMARC `p=none` and a DKIM key;
`dns-unknown` answers every query SERVFAIL. `reset` puts all of it back.

**Drive log (Drive sharing spec 2026-11-21 §9)**, anchored as the admin log (days back). `alice@` makes a doc public on the web (5;
a visibility and an access-scope event, one file), makes a folder shareable with anyone who has the link (3), and two
`_hierarchy_reconciled` children follow, hers and `bob@`'s; `bob@` shares a sheet with `client@partner-outside.example` (10,
`visibility_change external`, `multiValue` values) and a doc with `someone@gmail.com` (9), and a doc with `carol@` (8, internal: not
counted); `carol@` publishes a doc to the web (12); `dave@` makes a file shareable with anyone who has the link (20) and restricts it again
(19); `admin@` adds `contractor@agency-outside.example` to the shared drive `CANARY-SHARED-DRIVE` (8), and `alice@` makes a file in it
shareable with anyone who has the link (6); `alice@` changes a file owned by `owner@other-company.example` (7, not counted); one event 40
days back, outside every window. Every event carries the canary title `CANARY-TITLE-7f3a…`, a `doc_id` starting `CANARYDOCID7f3a`
(one per file), the parameters Radar never reads, and, for shared drive items, the drive's name as `owner`. The stub answers one of the
eight names per request (domain-wide, newest first, paged at the request's `maxResults`), or the coverage probe (`users/{seat}`, no
`eventName`, `maxResults` at most 100, one page: that seat's own actions); both must send the spec's mask exactly, no `endTime`, and a
`startTime` 30 days back (a minute's slack). Anything else is unrecognised. `scenario/next` adds `bob@` making a file public, now.
`drive-refused`: 403 `forbidden` on every Drive request; `drive-flood`: `change_user_access` serves 11,500 more internal shares (12
pages); `drive-silent`: every name and every probe answers no events, while the seats used Drive; `drive-unknown-event`: 400 on
`change_document_access_scope_hierarchy_reconciled` (name 7). `/__e2e/status`'s `driveSecretStored` searches every table, evidence
included, for the canaries and the three outside addresses: it must be false. The usage report's `drive:timestamp_last_active_usage`
puts every seat that writes inside the window, so the probe has seats to choose from when the main read proves nothing.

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
     stays open, and no new AppSheet release is proposed (ruling 273): Home and Activity's proposals show none, and the undone one stays
     `EXECUTED`. Settings lists AppSheet Enterprise Standard with "—" for its seats, "Not seen on the latest scan: Google's list of
     AppSheet licences could not be read. Your rate is kept." under its name, and the rate set above (ruling 274).
     `POST /__stub/scenario/addon-accepted`, rescan: the row is back with its seat count, and a release of it is proposed again.

10. **Admin log (spec 2026-11-19 admin log).** Walk it after steps 1 to 9: by now `erin@` is deleted and `carol@` is a super admin, so
   today's two events (the deletion, the role given to carol) sit above everything below. Do not repeat `scenario/next` or
   `second-super-admin`; step 6 has used them.
   - `POST /__stub/log/clear`, force one rescan, then `/__stub/log?contains=applications/admin`: 42 requests, each with `eventName=`
     and no `endTime`; settings names start 35 days back, the rest 180; `unrecognised` empty.
   - Security, "Admin changes" (30 days), newest first by day: yesterday's Gmail row reads "admin@e2e.example changed 4 Gmail settings"
     and opens to "Autoforwarding changed (changed 3 times)" and three more lines ("Spam filter changed" once, "Approved senders changed"
     once: its second event, at the same second as a `CHANGE_EMAIL_SETTING`, counts once), no value anywhere; `CHANGE_APPLICATION_SETTING`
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

11. **Ask Radar (spec 2026-11-20).** Walk it last, on a fresh start (ruling 294): `scripts/e2e-server.sh stop`, `start`, sign in at
   `/__e2e/login?next=/home`; the first scan runs. Where a figure is named below, it is the one the screen it links to shows.
   The sentences are the ones in `AskText.kt` at the time of writing (rulings 307 to 345); a mismatch means read the code, not the doc.
   From curl, a question is `GET /api/v1/agent/ask/{QUESTION}?jobId={id}` (without `jobId` it is a 400 `JOB_ID_REQUIRED`); the
   scan's id is in `GET /api/v1/scans` (there is no `/latest`).
   - `POST /__stub/log/clear`. Home shows "Ask Radar" under the lead with four chips and "All {n} questions" beside its heading (n counts every question shown, 16 with every gate on). Press each, then
     "All {n} questions" and each of the others: `/__stub/log` stays at `total: 0`, `/__e2e/status` has an empty
     `outboundRefused`, no console error. Reload: the strip is still expanded. On a phone width the chips wrap, with no sideways scroll.
   - On this first scan:
     - "What can I save, and when?": "5 idle seats cost {Home's figure} a month at Google's list prices.", then "When you save it
       depends on your plan: from the next billing cycle on Flexible, at renewal on an annual plan. Tell Radar your plan in Settings.";
       dormant1@, dormant2@, ghost@, leaver@, small@; "Review the 5 releases" opens Approve all listing those five, and Cancel
       approves nothing (no `approve-all` request). "See the idle seats" lists five under People's "Idle (dormant, holds a licence)".
     - "Which suspended accounts still hold a licence?": "2 suspended accounts still hold licences." with leaver@ and small@, not
       nolicence@; "See them in People" lists the same two.
     - "Which licences were never used?": "Not yet", "Radar calls a licence never used only after it has watched it for 30 days. It
       first saw your licences on {today}, so it can answer from {today + 30}."
     - "Would a cheaper edition fit the whole domain?": "Your domain uses 14.5 TB of storage, more than a cheaper Business edition
       holds for {n} users with 20% to spare, so Business Standard stays."
     - "Who has Gemini but no Gemini activity?": "Partly checked"; "Of the 1 person with a Gemini licence Radar could judge, all show
       Gemini activity in Workspace apps." and "1 is not judged yet: Radar saw the licence for the first time on this scan."
     - "Which add-ons sit on unused accounts?": "3 add-on licences sit on suspended, archived or unused accounts." with dormant1@
       (AppSheet), leaver@ (Voice), small@ (Vault); "Set a price for each in Settings to see what they cost."; not "Partly checked"
       (Licensing's 400 and 404 for products the domain lacks are silent, ruling 305).
     - "Am I paying for licences nobody holds?": "Not yet", "Google tells Radar who holds a licence, not how many you pay for. …",
       with "Enter your seats" opening Settings at the licence list.
     - "Who has left, and what is still to do?": "2 leavers: 2 suspended and still licensed."; leaver@ "suspended · 4 of 4 steps seen in
       Google's admin log", small@ "… 1 of 4 …"; each address opens its People entry.
     - "Who joined or left since the last scan?": "Not yet", "This is Radar's first scan of e2e.example, so there is nothing to
       compare with yet. Ask again after the next scan."
     - "Who looks inactive by last sign-in but is working?": admin@ and dave@, each with People's own sentence.
     - "Which admins have no 2-step verification?": "Every admin account uses 2-step verification: 1 of 1 (Google's account report
       of {date})." and "Across all {k} active accounts, 1 has none."; "See account hygiene" opens Security at the hygiene table.
     - "Who can administer the domain?": "1 account holds an admin role, 1 of them super admin (Google's account report of {date}).",
       admin@ "super admin", "Only one account can administer everything. If it is locked out, Google support is the only way back.",
       and "Review".
     - "Whose mail is forwarded outside the domain?": "1 person turned on automatic forwarding to an address outside your domain
       since {date}. …"; bob@ "to agency-outside.example · turned on {date}"; "See forwarding" opens Security there.
     - "What changed in the Admin console since the last scan?": the first-look wording ("in the 7 days before this scan"); "See admin
       changes" opens Security there. Times in the items carry the full month, as Security's do.
     - "Was anyone's mail exported, monitored or rerouted?": "Google's admin log since {date} shows 1 mailbox export requested, 1 email
       monitor set up, mail of 1 account routed to another address."; bob@'s monitor, small@'s export and leaver@'s routing among the items.
     - An "Ask next" chip asks its question; Escape inside a card closes it and gives focus back to its chip; "How this was counted"
       lists each figure with its provenance and source.
   - `POST /__stub/scenario/next`, force a rescan: "Who joined or left …" reads "Since the scan of {today}: none joined, 1 account
     gone." with erin@ "gone, deleted on {today}"; "Who has left …" adds her with "Restore by {today + 19}: 19 days left.". Open
     `/home?ask=SAVINGS_WHEN` in the address bar: the answer opens scrolled into view, and focus does not move.
   - Settings: a rate for Business Standard, then Annual with a renewal date ahead; rescan: "What can I save …" reads "… at your rates."
     and "On your annual plan the bill drops only at renewal on {date}, if you renew for fewer licences.", and "See the renewal plan"
     scrolls to Home's renewal plan.
   - `hygiene-empty`, rescan: the two admin questions read "Could not check" and "Radar could not read Google's account report on this
     scan, so it cannot say who uses 2-step verification." (who holds an admin role, for the other), never "Every". `reset`,
     `forwarding-refused`, rescan: the forwarding question "Could not check", "Radar could not read Google's sign-in log on this scan,
     so it cannot say whether anyone forwards mail outside your domain." `reset`, `admin-log-refused`, rescan: the two admin-log
     questions "Could not check", "Google's admin log could not be read on this scan, so Radar cannot say what changed. That does not
     mean nothing did."; "Who has left …" "Partly checked" with "Google's admin log could not be read on this scan, so the offboarding
     steps could not be checked." and no step counts. `reset`, `addon-refused`, rescan: "Which add-ons …" "Partly checked" with "Could
     not read on this scan: AppSheet. Add-ons of those kinds may be missing here, or out of date.", and dormant1@'s AppSheet item ends
     "· last seen on the scan of {date}". `reset` after.
   - A stale answer: open an answer; in a second tab force a rescan and wait for it to finish; back in the first tab press another
     chip: "A newer scan has finished. Reload to ask about it." with Reload, which shows the new scan.
   - `/__e2e/status`: `outboundRefused` empty.

12. **Hygiene extras (spec 2026-11-20).** Walk it on a fresh start, like step 11: `scripts/e2e-server.sh stop`, `start` (the
   start-up checks above must pass; the banner names `FixtureDnsResolver`), sign in at `/__e2e/login?next=/home`; the first scan
   runs. The words below are the shipped copy (`frontend/src/lib/hygieneCopy.ts`, `ProposalText` in `ProposalRules.kt`,
   `GoogleFlagged.kt`, `BriefingTemplate.flaggedLead`) at the time of writing; a mismatch means read the code, not the doc. What stays
   stubbed: Google (the stub's answers follow Google's documents; the spec's six live checks settle the rest) and DNS
   (`FixtureDnsResolver`; no query leaves the machine).
   - **The requests.** `/__stub/log`: `unrecognised` empty. `?contains=applications/login` lists the ten account-warning names, each
     once with `eventName=`, a 180-day `startTime` and no `endTime` (52 audit names with the 42 of `?contains=applications/admin`),
     the forwarding read, and exactly one `login_success`, on `users/admin@e2e.example/` with a 30-day `startTime`.
     `?contains=recoveryEmail`: exactly one request, `users/…01?fields=id,recoveryEmail,recoveryPhone`, for the one super admin.
     `?contains=num_passkeys_enrolled`: the probe(s) with `maxResults=1`, then the Accounts report naming the three keys.
     `?contains=num_users_used_quota` and `?contains=authorized_apps`: one request each, apart from the storage figures' own.
   - **`/__e2e/status`:** `recoveryValueStored` is **false** (neither the fake number nor the address is in any table or evidence
     row), `dnsQueries` 4 (MX and TXT `e2e.example`, TXT `_dmarc.e2e.example`, TXT `google._domainkey.e2e.example`),
     `dnsUnrecognised` and `outboundRefused` empty.
   - **Security**, headings in order: Flagged by Google, Admin changes, Forwarding, Account hygiene (with Admin accounts at its
     end), Mail authentication, Apps with access to your users' data.
     - *Flagged by Google:* "Google's own warnings from its sign-in log. Google also emails super admins about most of these; this
       is the list in one place, not an incident response tool." Newest first: "{4 days ago}: Google flagged a suspicious sign-in to
       bob@e2e.example." with `suspicious_login` in small type, then "{20 days ago}: Google disabled small@e2e.example after a
       password leak." with `account_disabled_password_leak`. (The API's `sentence` has no final period; the screen adds it.) "Show 6 months" (its accessible name "Show 6 months of Google's
       warnings") shows the same two. Neither appears under Admin changes.
     - *Admin accounts:* one row, admin@e2e.example, "Super admin", "Passkey or security key", "Passkey", "Email and phone set";
       under it "From Google's account report of {date} and its sign-in log. Radar cannot see whether a phone code comes by text
       or by call, and keys are counted as enrolled, not as used." No recovery value anywhere on the page or in its responses
       (network pane).
     - *Mail authentication:* e2e.example; "MX: Google (smtp.google.com)"; "SPF: names Google" with
       `v=spf1 include:_spf.google.com ~all` under it (not the verification record); "DMARC: no policy published." with a "Gap" chip;
       "DKIM: no key under Google's default selector "google". If you chose another prefix when you set up DKIM, Radar cannot see
       it."; "Checked in public DNS on {today}. Radar reads these records; it does not check that mail actually passes them."
     - *Apps:* Zoom for Google Workspace 3, Slack 2, Calendly 1, and "From Google's report of {date}. How many users gave each app
       access, never who." No `client_id` on the page or in the hygiene response (it is in the raw evidence only).
   - **Activity and Home.** A `MAIL_DNS_GAP` finding (Home's chip "1 domain with gaps in its mail DNS") and its review: "e2e.example
     publishes no DMARC policy. These are public DNS records, set where your domain's DNS is hosted, not in the Admin console."
     Its link reads "Read Google's guide" and opens Google's DMARC page. No `ADMIN_NO_PASSKEY` or `SUPER_ADMIN_NO_RECOVERY` yet
     (admin@ has a passkey and both recovery details). The evidence drawer lists four rows labelled "Public DNS", with no HTTP
     status. Home's storage line, above the edition card: "Storage: the domain uses about 14.5 TB of its 26 TB pool (55 %). 5 of 15
     users have used 80 % or more of their storage quota (Google's count of {date})." The edition card itself is unchanged
     (Business Standard stays) and has no storage caveat.
   - **The second scan.** In Settings, switch on the weekly briefing. `POST /__stub/scenario/second-super-admin`, then
     `POST /__stub/scenario/next`, force a rescan:
     - Admin accounts adds carol@e2e.example: "Super admin", "2-step verification, no key", "Code sent to a phone" (the password is
       the first step, so it is not listed), "Neither set". Activity: her `ADMIN_NO_PASSKEY` review, "This admin account has no
       passkey or security key, so its second sign-in step can be phished. It signed in with a code sent to a phone on {6 days
       ago}. Ask its owner to add a passkey under their Google Account's security settings, and consider requiring security keys
       for admin accounts.", with the note that the passkey is added in the owner's own Google Account; and her
       `SUPER_ADMIN_NO_RECOVERY` review, "Google shows no recovery email or recovery phone on this super admin account. If its
       password or second step is lost, getting back in needs another super admin or Google support. Add both, and keep them
       current." `?contains=login_success` now shows one more request, for carol@; `?contains=recoveryEmail` one for her id (…04).
     - Flagged by Google adds, on top: "{today}: Google warned that alice@e2e.example might have been targeted by a
       government-backed attack." (`gov_attack_warning`).
     - Home, under "What changed": "In case you missed it, Google flagged in its sign-in log since {the first scan's date}: a
       possible government-backed attack on 1 account. The Admin console's alert center and the account's page have the details."
       with "See Google's warnings" (to Security), beside the other lines (ruling 490); no address in it.
     - The email: the change email is not the way here, since the `CHANGES` routine sends only after a *scheduled* scan and the
       harness's are all manual. Move the clock to the next Monday (`POST /__e2e/clock?date=2026-11-23&time=09:00` when walking in
       the week of 20 November 2026), `POST /__e2e/routines/run`, then `/__e2e/mail`: the weekly briefing carries the same "In case
       you missed it, …" line, and names nobody unless names in email are on.
     - Force a third rescan with nothing new, move the clock to the Monday after (`2026-11-30`), run the routines again: the
       weekly reads "A quiet week" and carries no "In case you missed it" line. Put the clock back (`POST /__e2e/clock` with no date).
   - **The scenarios**, each after `POST /__stub/scenario/reset` and a forced rescan of its own (`reset` brings `erin@` back and
     makes `carol@` an ordinary account again). `reset` rebuilds the stub only and clears nothing in the app: Google's warnings
     the app has stored stay, as Google's events do, and the stub stamps `gov_attack_warning` with the time it is asked, so after
     `next` and `reset` a rescan lists it twice. The two rows of Flagged by Google described above need a fresh start.
     - `dns-clean`: "DMARC: monitoring only (p=none), from e2e.example" with the record under it, "DKIM: a key under Google's
       default selector "google"", no "Gap" chip; the `MAIL_DNS_GAP` finding resolves and its review leaves Home. The DKIM
       evidence row shows `[key, N characters]`, never the key.
     - `dns-unknown` (after a `reset` and a rescan that finds the gap again): four "Could not look up MX/SPF/DMARC/DKIM on this
       scan." lines, each with an "Unknown" chip; the `MAIL_DNS_GAP` finding stays open; `dnsUnrecognised` stays empty. Its review
       is reworded, never stating the old fact as current (ruling 482): "e2e.example's DMARC policy could not be looked up on the scan
       of {today}; it was last seen missing on {the day of the rescan before}. These are public DNS records, …". `reset` and a rescan
       state the gap again ("e2e.example publishes no DMARC policy. …"), the same review, not a second one.
     - `reject-strength-keys`: the scan is COMPLETE; the log shows the 400 on the strength probe and no report request naming the
       keys; above the admin table "Google's report on this scan did not include passkeys and security keys, so sign-in
       protection is "Unknown" unless Google says 2-step verification is off."; admin@ reads "Unknown"; the rest of the hygiene
       table is as before.
     - `recovery-refused`: one recovery request, answered 403; admin@'s Recovery reads "Could not check"; no recovery finding is
       raised or resolved by it.
     - `bands-refused`: the band request answered 400; no storage line on Home (the pool alone is under 80 %); the edition card is
       unchanged.
     - `apps-odd-shape`: "Could not read Google's app list on this scan.", never "Google lists no third-party apps with access."
     - `forwarding-refused` (the whole `login` log 403): Flagged by Google says "Google's sign-in log could not be read on this
       scan, so no warnings are shown. That does not mean there were none."; admin@'s second steps read "Could not check".
     `reset` after.
   - **The CSV.** Approve a release on `/p/{id}` and undo it (step 5). Activity, Actions: "Download CSV" downloads
     `workspaceradar-actions-{today}.csv`. Open it in a spreadsheet: the first line "# WorkspaceRadar action log for e2e.example,
     exported {time}. Google's full request and response for each action are under Activity > Actions > Details.", then the 17
     columns from `started_at` to `proposal_id`, the undo first (newest), amounts as decimals (`12.60`, not minor units), accents
     intact, no JSON body in any cell. On a fresh start with no action the link is not shown.
   - `/__e2e/status`: `outboundRefused` and `dnsUnrecognised` empty, `recoveryValueStored` false.

13. **Settings audit and admin roles (spec 2026-11-20 settings audit).** Archive is not built (ruling 513): no archive item, route or step.
   Walk it on a fresh start (`scripts/e2e-server.sh stop`, `start`), signed in at `/__e2e/login?next=/security`; the first scan runs. The
   sentences are the ones in `SecurityReadController`, `ProposalText.settings*`, `AskText` and `frontend/src/lib/securityCopy.ts` at the time
   of writing (rulings 529 to 562); a mismatch means read the code, not the doc.
   - Before any grant: `/__stub/log?contains=/policies` and `?contains=orgunits` are empty (the scopes are not held, so nothing is asked;
     `contains` matches the request's path and query, never the host).
     Security shows "Check your Admin console settings", the offer text ("Radar can check six settings … Radar only reads them and changes
     nothing.") and "Allow Radar to read settings"; no "Admin roles" list. Settings, Approved actions, "Permissions": "Read settings, org units
     and admin roles: not yet" with "Allow in Google".
   - **A partial grant first.** `POST /__stub/log/clear`. Press "Allow Radar to read settings": the address is `/__e2e/consent?...`, listing
     the three read scopes with a box each. Untick `admin.directory.rolemanagement.readonly`, press Continue. Back on
     `/security?grant_error=partial#settings-audit` with "Google stored the permission without part of what Radar asked for. The settings section says what Radar
     may not see; allow it again and leave every box ticked." (focused, `role="status"`), and a scan running: "Radar reads your settings on the
     scan now running." with the progress bar. When it finishes: the table, and "Radar was not allowed to see admin roles." with "Allow"; the
     "Admin roles" section says the same, "Radar was not allowed to see admin roles." with "Allow" (ruling 564), lists nobody, and never
     shows the "Radar can check six settings" offer; the hygiene table shows no role names. Settings: "Read settings, org units and admin roles: partly". The stub log has
     the code's exchange (`POST /token`; token bodies are never logged), the Directory read of `admin@` the exchange makes, `orgunits` and
     the Policy listings, and no `roles` or `roleassignments` request. `/__stub/fixture`'s `grantedScopes` lists the two read scopes granted.
   - **Allow again**, every box ticked (the page now lists only the roles scope). Back on `/security?granted=1#settings-audit` with
     "Permission granted." and the next scan. From
     here on the full read:
   - `/__stub/log?contains=/policies` (after `POST /__stub/log/clear` before the rescan, or read the newest entries): the scan that first
     reads them makes thirteen requests, each `filter=setting.type.matches('^(settings/)?{one type}$')` for one of the ten types,
     `pageSize=100`; the second Policy request of a fixture state is a `429`, retried after its `Retry-After`. That is once per fixture
     state: a later rescan makes twelve, with no 429, until a `scenario/reset` (or a restart) re-arms it. `gmail.auto_forwarding` and
     `gmail.imap_access` come in two pages each, the second with `pageToken=` (ruling 561). Each request's `at` is about 1.1 s after the
     one before (the app's pacing; the retry after the 429 waits its `Retry-After`, 1 s, plus that pacing). One `orgunits` request with
     `type=ALL_INCLUDING_PARENT`, before the first policy one; `roles` and `roleassignments` with `maxResults=100`. `unrecognised` empty.
   - Security, "Admin console settings", "From the scan of {date}.", one heading per check:
     - **Automatic forwarding:** Risky for "/ (the top-level organisational unit)" ("Set in the Admin console · Forwarding allowed to any
       address"), `/Leavers` (inherited) and `/Sales` ("Seen in Google's sign-in log": bob@ forwards outside though `/Sales` allows the domain
       only, ruling 376); Fine for `/Sales/EU` ("Set in the Admin console · Forwarding allowed to your own domain only").
     - **2-step verification:** Risky at the root and in `/Leavers` ("Google's default · Not enforced · methods: any method"); `/Leavers` also
       says "1 group or licence rule also applies to some people here.": its licence-conditioned enforcement covers part of the unit, so it
       never makes the unit Fine (ruling 514). Fine in `/Sales` and `/Sales/EU` ("Set in the Admin console · Enforced from {date 300 days
       back} · methods: any method").
     - **Mail apps (IMAP and POP):** Fine at the root, "Seen in Google's usage report · IMAP on · POP off" (dave@'s IMAP use, read by the
       stage from this scan's own usage report); Fine in `/Sales` and `/Sales/EU`
       ("Set in the Admin console · IMAP off · POP off") and `/Leavers` ("Set in the Admin console · IMAP on · POP off"), with "See the
       suggestion" for the check.
     - **Third-party app access:** "Could not tell" at every unit, "Google says: sign-in only · Radar shows this setting but does not judge it
       yet."; no review.
     - **Drive sharing:** Risky at the root and in `/Sales`, "Google's default · Sharing outside your domain allowed · files can be shared with
       anyone who has the link"; Fine in `/Leavers` and `/Sales/EU`, "Set in the Admin console · No sharing outside your domain": the
       two-unit `||` policy is each unit's own value (ruling 537), not a rule for part of it, so no "group or licence rule" line there.
     - **Marketplace apps:** Fine at all four, "Set in the Admin console · People can install listed apps only · 2 apps on the list"; no review.
     - Every unit holds an active seat, so no "empty units" line. "Open in Admin console" opens in a new tab; nothing reads "Fine" for an
       unknown.
   - Home (and Activity's proposals), REVIEWs with no figure, each linked from its check:
     - "2-step verification is not enforced for {n} people in the top-level organisational unit and /Leavers. 1 of them have not turned it on
       (Google's account report). Enforcing it makes every account there use a second step to sign in." ({n}: the active seats there, erin@
       the one without 2-step).
     - "People in the top-level organisational unit, /Leavers and /Sales can forward their mail automatically to any address outside your
       domain. Limiting forwarding to your own domain keeps a leaver's or a hijacked account's mail from flowing out unseen."
     - "IMAP is on in /Leavers, but nobody there used a mail app with it in the last {days} days. Turning it off removes a way to reach those
       mailboxes that nobody uses." (not the root: dave@ uses it; not `/Sales`: off there)
     - "Files in the top-level organisational unit and /Sales can be shared with anyone who has the link, including people outside your
       domain. If that is not intended, limit sharing in the Admin console." (not `/Leavers` or `/Sales/EU`: the two-unit policy closes them)
     - "1 group holds admin roles (User Management Admin). Anyone added to that group becomes an admin without an admin role appearing on
       their account. Open the role in the Admin console to see which group."
     - No Marketplace review.
   - Security, account hygiene: `admin@`'s row lists "Super Admin" under its role count. Under it, "Admin roles": the group sentence "1 group
     holds an admin role: everyone in it is an admin, and Radar cannot see who that is.", then "admin@e2e.example: Super Admin", "an account
     Radar has no record of: Billing contact", "carol@e2e.example: Help Desk Admin for /Sales, until {today + 14}", "a group: User Management
     Admin". Settings, "Permissions": "allowed".
   - Ask Radar, "Who can administer the domain?": "1 account holds an admin role, 1 of them super admin (Google's account report of {date})."
     (carol@ is not a Directory admin, ruling 535), admin@ "Super Admin · last signed in {date}", the notes "Only one account can administer
     everything. …" and "1 group holds an admin role: everyone in it is an admin, and Radar cannot see who that is.", and a "Review" step for
     the group review.
   - **Each scenario**, then force a rescan, read Security, then `POST /__stub/scenario/reset`:
     - `policies-refused`: one Policy request (a 403), none after it; "Google refused to show Radar your settings. Only a super administrator
       can read them: admin@e2e.example may no longer be one. Nothing is shown as fine."; the open settings reviews stay as they were (a
       blind scan neither raises nor resolves, ruling 381).
     - `policies-disabled`: one Policy request (403 `SERVICE_DISABLED`); the app's log has the ERROR line "the Cloud Identity API is not
       enabled in this app's Google Cloud project"; Security: "Radar could not read your settings on this scan. That does not mean they are
       fine."
     - `policies-type-400`: every type is listed, Drive's answers 400; Drive sharing reads "Could not read this setting on this scan.", the
       other five checks are shown, and the Drive review stays open, unchanged.
     - `orgunits-refused`: one `orgunits` request (403) and no Policy request (ruling 520); "Google refused to show Radar your settings. …
       Nothing is shown as fine.", no "Grant again".
     - `roles-refused`: "Admin roles" says "Google refused to show Radar your admin roles. Nothing is shown as complete."; the hygiene table
       shows no role names; the group review stays open; Ask's answer has no group note.
   - `/__e2e/status`: `outboundRefused` empty; `/__stub/log`: `unrecognised` empty.
   - **The flag off** (regression, on its own start: `scripts/e2e-server.sh stop`, then `E2E_SECURITY_READS=false scripts/e2e-server.sh start`;
     the banner says "Security reads: off"): the first scan finishes as in step 1; `/api/v1/security/settings`, `/api/v1/security/roles`
     and `/oauth2/grant?feature=SECURITY_READ` answer 404; the session's `securityReadsEnabled` is false; `/__stub/log?contains=/policies`,
     `?contains=orgunits` and `?contains=/roles` are empty (plain `roles` also matches the usage report's `accounts:num_roles_assigned` parameter); Security has no settings section and no "Admin roles"; Home's chips, the
     proposals, findings and the briefing hold no settings kind; Settings offers no settings kind to mute and has no "Permissions" read
     line; Ask's "Who can administer the domain?" reads as step 11. Then stop it and start again without the variable.
   - **What stays stubbed:** Google's consent screen (the stand-in shows only the scopes and returns a code; the real one also shows the client
     id and the app's name), the Policy API's answers (shapes from Google's reference and the 2026-11-20 live probe: `settings/` prefix,
     camelCase values, `orgUnits/{id}`), whether Google accepts the anchored filter (first preview run, docs/OAUTH-VERIFICATION.md), role
     names and assignment shapes, and the 429's timing.

14. **Scheduled approved actions (spec 2026-11-21 §10.2).** Walk it on a fresh start (`scripts/e2e-server.sh stop`, `start`),
   signed in at `/__e2e/login?next=/home`; the first scan runs. The words below are the shipped copy (`frontend/src/lib/scheduleCopy.ts`,
   in the first person; `BriefingTemplate.scheduledLead`; `AgentLinkController`) at the time of writing. If they don't match, read
   the code, not the doc. The dates are those of the walk on 2026-11-21 (renewal 2026-12-21); use your own.
   - **How the clock works here.** `POST /__e2e/clock?date=…&time=…` takes **UTC**: 06:00 in Berlin is 05:00 UTC in winter, so
     `time=05:01` is one minute past due. The executor, the decision service and the routines follow the clock. The scan hook
     (`Instant.now()`) and Postgres's `now()` stay on real time, so a few days forward keeps the newest scan under 8 days old.
     In the harness, then, a preflight skip's evidence row and an action's `finishedAt` carry real time. In production the two
     are the same. The action sweep runs every 60 seconds, so wait for a state rather than a fixed time.
   - From curl, the calls the dialog makes: `POST /api/v1/agent/proposals/{id}/decision` with
     `{"decision":"APPROVE","scheduledFor":"2026-12-14"}`; `PUT /api/v1/agent/proposals/{id}/schedule` with `{"scheduledFor":"…"}`
     or `{"scheduledFor":null}` (Run now; `{}` is a 400 `SCHEDULED_FOR_REQUIRED`, ruling 632); `GET /api/v1/agent/schedule-options`.
     On the decision and on approve-all, `"scheduledFor":""`, `" "` or `"tomorrow"` is a 400 `SCHEDULED_FOR_INVALID` and the row
     stays `PROPOSED` (ruling 653); only a missing key or `null` approves it now.
     Writes need `-H 'Origin: http://localhost:8080'`.
   1. **Schedule for the week before renewal.** In Settings set the plan to Annual with a renewal date 30 days out. `schedule-options`
      gives `earliest` tomorrow, `latest` the day before renewal, `latestReason` `RENEWAL` and `beforeRenewal` renewal − 7. Below
      the list, the renewal plan shows "Schedule these releases for {renewal − 7}". Open `dormant1@`'s release on `/p/{id}` and
      press Approve. The When group offers "Now" (chosen), "The week before renewal (Monday 14 December 2026)" and "On a date".
      Choosing the renewal option adds "I'll release this licence on Monday 14 December 2026 at 06:00 (Europe/Berlin). Until then
      nothing changes, and you can change the date or withdraw it. On the day it runs only if the account is still idle, the
      licence is still assigned, and your plan and renewal date are as they are now." and "The seat is paid until 21 December
      2026 either way. Lower your licence count for the renewal in the Admin console.". The button reads "Schedule release".
      - After you schedule it, the card shows "Scheduled · 14 Dec 2026" and "I'll release this on Monday 14 December 2026 at 06:00
        (Europe/Berlin).", with the figure "…, as priced when you scheduled it", plus Change date, Run now and Withdraw approval.
      - Home lists the card under "Scheduled" ("You approved these for a later date. Nothing changes until then; …"). The renewal
        plan's row says "Release scheduled for 14 Dec 2026".
      - The proposal's `schedule` has `dueAt` 05:00Z and `runBy` 72 hours later. `expiresAt` is `runBy` + 14 days. After one sweep,
        `/__stub/log` still has `total: 0`.
   2. **Run at the due time.** Change the date to tomorrow (`decidedAt` stays; `scheduledAt` moves). Move the clock to tomorrow
      04:59 UTC and wait one sweep: nothing reaches the stub. Move it to 05:01 UTC: within a minute the log shows
      `POST /token`, `GET /admin/directory/v1/users/…07`, the licence `GET` and the `DELETE` (204). The proposal is `EXECUTED`.
      - Activity, Actions: "Scheduled for {date}, 06:00 (Europe/Berlin); date set {date}" under "Approved by".
      - The action CSV's last column `scheduled_for` holds the date.
      - Undo works as in step 5 (the licence `GET` answers 404, then the `POST` re-assigns), and the undo carries no date.
   3. **A missed date, then Run now.** Schedule `dormant2@` for tomorrow, move the clock four days on (past `runBy`), and clear
      the stub log. After one sweep the proposal is held `SCHEDULE_MISSED`, and the card says "This was due on {date} and could
      not run by {runBy date}, 06:00 (Europe/Berlin). Nothing changed. Pick a new date, run it now, or withdraw it." The stub log
      stays at `total: 0`. Run now (the card asks first) runs it within seconds: the identity `GET`, the licence `GET` and the
      `DELETE`. Its evidence row has no `scheduledFor` (ruling 617) but a `runNowAt`, and Activity says "Run now on {date}" in the
      list, in the action's detail and in Home's Done recently (ruling 657).
   4. **A plan change.** Schedule `ghost@` for a date a few weeks out, then switch the plan to Flexible in Settings. The card says
      "Your plan or renewal date changed after you scheduled this. Nothing will change until you confirm the date again."
      (`holdReason` `PLAN_CHANGED`). Change date ("Change the date") opens on the row's own date, with the window "From … to …
      (90 days from today)" and "Until then the licence stays assigned and is billed as now (about {figure} a month)."; the
      button reads "Confirm date". The cost-of-waiting figure is the Flexible one (`currentFigure` on the held row; the row's own
      `monthlyMinor` is still the annual one until then). Confirm it: the hold goes, nothing reaches the stub, and the proposal's
      `monthlyMinor`, `realisable` (`NOW`) and sentence are now Flexible's: the approval records the re-priced figure (ruling 659).
      While it was held the card left out "I'll release this on …" (ruling 654).
   5. **A preflight skip.** `POST /__stub/scenario/reject-mail-app-keys`, force a rescan: `dave@` is dormant and his release is
      proposed. Schedule it a week out. `accept-mail-app-keys`, clear the stub log, force a rescan. The proposal is
      `SKIPPED_CHANGED`. Activity's Actions has a row for it: `SKIPPED_CHANGED`, reason `FINDING_RESOLVED`, the schedule, and no
      Google call (no identity read of `…05`, no write in the log). The next weekly says "Since {date}, 1 approved change did not
      go through; Activity says why." Home's Done recently should show the row as "Not done: …" (not read on this walk).
   6. **The weekly briefing and the confirm page.**
      - Set up: in Settings switch on names in email and the weekly briefing. Change one schedule to a date in the coming week.
        Approve one more release for tomorrow. Then move the clock to the next Monday 06:05 UTC, past that one's `runBy`. Wait for
        its `SCHEDULE_MISSED`, then `POST /__e2e/routines/run`.
      - `/__e2e/mail`, the newest weekly: "Coming up: 1 release scheduled this week, on Thursday 3 December. 1 scheduled release
        is waiting for you: it could not run on its date."
      - Then the named lines, held first: "small@e2e.example: Google Workspace Business Standard on Friday 27 November (waiting
        for you)", then "ghost@e2e.example: Google Workspace Business Standard on Thursday 3 December" (ruling 651).
      - With names off the part gives the counts only (pinned by `BriefingTemplateTest`; not walked).
      - In the app, schedule `leaver@`, whose approve link that email carries. Then open the link (`/agent/a?t=…`, from the
        mail's text): "Already approved for 2 December 2026. Change the date in the app." with "Open the app" and no form.
      - The batch link lists her under "Already decided" with "Approved on {day}; scheduled for 2 December 2026."
   7. **Withdraw.** "Withdraw approval" on a scheduled row (the app sends `{"decision":"DECLINE","reason":"Approval withdrawn"}`,
      ruling 76): `DECLINED`, `schedule` null on the DTO (ruling 639), and nothing reaches the stub. A later `PUT …/schedule` is a 409 `ALREADY_DECIDED`.
   8. **The rollback SQL against the harness database** (spec, "Rolling back past this release"). With one row scheduled and
      one held `SCHEDULE_MISSED`, find the container (`docker ps`, image `postgres:16-alpine`) and run the older build's
      pending query: `select … from agent_proposal where state = 'APPROVED' and expires_at > now() and (hold_reason is null or
      hold_reason <> 'UNKNOWN_OUTCOME')`. It lists both rows, which an older build would run within a minute.
      - Run `docker exec -i <id> psql -U test -d test -v ON_ERROR_STOP=1 -1 < infra/lightsail/rollback-past-v47.sql`. It
        answers `UPDATE 2`, `UPDATE 0`; a second run answers `UPDATE 0` twice.
      - The same query then lists nothing. Both rows are `PROPOSED` with no decision, no schedule and 14 days to live. No
        `hold_reason` is outside the older enum. Executed, declined and skipped rows keep their columns, and so do the evidence
        rows (an older build never reads them).
      - The spec's queued-weekly query (with `sent_at is null` dropped) finds the weekly of step 6, and no other message.
      - The app here keeps running, which a real rollback does not (step 1 there stops it). That is harmless here because no
        row was due.
      - Not simulated: starting an older build on this database. The harness always starts on an empty one.
   9. **Put the clock back** (`POST /__e2e/clock` with no date). `/__stub/log`: `unrecognised` empty. `/__e2e/status`:
      `outboundRefused` empty. The server log has no `ERROR` line.
   - **What stays stubbed:** `NOT_PAID` (the harness domain is complimentary) and the 50-per-date and 200-waiting caps (the
     fixture has 15 seats). Both are unit tests (`ActionExecutorScheduleTest`, `ProposalDecisionServiceTest`). The 06:00 run on
     Google itself is the live check of spec §10.3.

15. **Drive sharing (spec 2026-11-21 Drive sharing).** Walk it on a fresh start (`scripts/e2e-server.sh stop`, `start`; the banner says "Drive
   sharing: on"), signed in at `/__e2e/login?next=/security`; the first scan runs. The sentences are the ones in `ProposalText.drivePublic`,
   `BriefingTemplate.driveLead`, `AskText` and `frontend/src/lib/driveSharing.ts` at the time of writing (rulings 650 to 739); a mismatch
   means read the code, not the doc.
   - `/__stub/log?contains=applications/drive`: 8 requests, one per name in spec §2.1's order, each `eventName={name}`, `maxResults=1000`,
     `startTime` 30 days before the scan; no request without `eventName`, and no probe (`users/{email}/applications/drive`): the main read
     saw Business Standard owners, so the SKU is LOGGED. The app's log has one `drive sharing for scan` line, with names, states, page and
     event counts, `coverage {1010020028=LOGGED}`, `outsideOwnerEvents=1`, `probes={}`, and no address, domain, title or id.
   - Security, "Files shared outside your domain" (after "Mail forwarded outside your domain"), its border red. Rows, in this order:
     - `alice@e2e.example`: 1 public, 2 anyone with the link, "1 of them through a folder", "including 1 folder: what is inside it is
       shared too", "See the suggestion";
     - `bob@e2e.example`: 1 anyone with the link, 2 shared outside "with gmail.com (personal Google accounts), partner-outside.example",
       "1 of them through a folder", "See the suggestion";
     - "Files in shared drives, changed by alice@e2e.example": 1 anyone with the link, "See the suggestion" (her one review);
     - `carol@e2e.example`: 0 public "+1 published", "See the suggestion";
     - `dave@e2e.example`: 1 anyone with the link, "1 since restricted again", no suggestion;
     - "Files in shared drives, changed by admin@e2e.example": all 0, "Added 1 outside person to shared drives (agency-outside.example)".

     Nothing for `other-company.example`. Each row's When reads "Changes from {first} to {last}" (or "Changes on {day}"), restrictions
     included: `dave@`'s ends on the day of his restriction (rulings 747, 749). Under the list, "To find a file, open Reporting, then
     Audit and investigation, then Drive log events … a file shared before {the window's first day} is not counted …" and "Open the
     Admin console" (a new tab). No "not covered" or "None seen" line; "2 accounts could not be checked on this scan, since they hold no
     licence Radar could check: files they own may have been shared without Radar seeing it." (`nolicence@` and `archived@`,
     `uncoveredAccounts: 2`, ruling 753).
   - Home: the chip "3 people with files open to anyone" (to `/security#drive-sharing`); "What changed" has "In Google's Drive log in the 7
     days before this scan: 1 file made public on the web, 4 shared with anyone who has the link." with "See Drive sharing". Three REVIEWs,
     no figure, console link `https://admin.google.com/`, none for `dave@`:
     - `alice@`: "Google's Drive log showed that from {her first} to {her last} this account, in its own files and in shared drives, made 1
       file public on the web and made 3 shareable with anyone who has the link (1 of them through a folder). Anyone with the link, or anyone
       on the web for a public or published file, can open them without signing in, unless their sharing was changed since in a way the
       log did not show. Radar never sees file names and changes no sharing. To
       find them, open Reporting, then Audit and investigation, then Drive log events in the Admin console, and filter by owner, then by
       actor, alice@e2e.example from … to …. If a file should not be open to anyone, ask its owner to set its sharing to Restricted, or
       change it yourself from the log's results."
     - `bob@`: "… this account made 1 file shareable with anyone who has the link (1 of them through a folder). … can open it without
       signing in, unless its sharing was changed since in a way the log did not show. … filter by owner bob@e2e.example from … to …."
       Each review is dated by the open-to-anyone changes only (ruling 747): `bob@`'s outside shares do not move its dates.
     - `carol@`: "Google's Drive log showed that on {12 days back} this account published 1 file to the web. …"
   - Ask Radar, "Whose files were made public or shared outside the domain?": PARTIAL (the two accounts on no licence, ruling 753), "At
     least 5 people made files public or shared them outside the domain in the last 30 days (Google's Drive log).", with the same
     "2 accounts could not be checked …" note, one item per row in §5's words ("1 public on the web · 2 shareable with anyone
     who has the link", "… · 2 shared outside with gmail.com (personal Google accounts), partner-outside.example", "added 1 outside person
     to shared drives (agency-outside.example)"), each with its review.
   - `POST /__stub/scenario/next`, force a rescan: Home's line reads "In Google's Drive log since {today}: 1 file made public on the web.",
     and `bob@`'s row has 1 public. Force a third: no Drive line (nothing new).
   - **Each scenario**, then force a rescan, read Security and Ask, then `POST /__stub/scenario/reset`:
     - `drive-refused`: one Drive request (`publish_change`, 403) and none after it; "Google did not return its Drive log for your domain
       (Google's answer: 403 forbidden). Your edition may not include it, or the connected admin may not be allowed to see Drive reports.
       Radar cannot say whether files were shared."; no rows; Ask UNKNOWN with the same sentence; the three findings stay open.
     - `drive-flood`: `change_user_access` asked 10 times, every other name once; "Google's Drive log had more sharing events than Radar
       reads in one scan, or part of it could not be read (sharing with people outside your domain). The counts below are what Radar read:
       there may be more."; every count "at least"; the rows as above; Ask PARTIAL, "At least 5 people …".
     - `drive-silent`: 8 requests and 3 probes (`users/{seat}/applications/drive`, `maxResults=100`), each answering nothing; the log line
       has `coverage {1010020028=SILENT}` and `probes={NONE_OWN=3}`; Security has no rows, "Google's Drive log, as far as Radar could read it,
       shows no file made public, published or shared outside your domain in the last 30 days." and "Accounts on Google Workspace Business
       Standard are not covered: Google's Drive log shows none of their own files' activity, though they used Drive. Files they own may have
       been shared without Radar seeing it."; never "No files were made public"; the three findings stay open and each review adds "This
       scan could not check this account's files again, so Radar cannot say whether they are still open." (`alice@`'s; "…whether it is
       still open." for `bob@` and `carol@`, one file each, ruling 750)
     - `drive-unknown-event`: name 7 answers 400, the rest 200; Security's PARTIAL sentence names "(changes through folders)"; the rows as
       above, "at least".
   - `/__e2e/status`: `driveSecretStored` false, `outboundRefused` empty; `/__stub/log`: `unrecognised` empty. No canary
     (`CANARY`, `client@partner-outside`, `someone@gmail`, `contractor@agency`) in `backend/build/e2e/server.log` or in any API answer
     (Home, Security's endpoint, Ask, proposals, findings, the scan).
   - **The flag off** (regression, on its own start: `scripts/e2e-server.sh stop`, then `E2E_DRIVE_SHARING=false scripts/e2e-server.sh
     start`; the banner says "Drive sharing: off"): the first scan finishes as in step 1; `/__stub/log?contains=applications/drive` is
     empty; `/api/v1/scans/{id}/drive-sharing` answers `{"state":"OFF", …}`; the session's `driveSharingEnabled` is false;
     `/api/v1/agent/ask/DRIVE_SHARED_OUTSIDE` answers 404; Home has no Drive chip, line or Ask chip; Security has no section; Settings
     offers no Drive kind to mute; `drive_sharing_scan`, `drive_sharing_owner` and the Drive evidence are empty and the log has no `drive
     sharing for scan` line. Then stop it and start again without the variable.
   - **What stays stubbed:** Google's Drive log itself. Every answer above is the shape spec §2.1 and Google's reference describe, not one
     seen live: whether Business Starter gets the log at all (live check 1, the gate), which events a link change writes, `owner` for a
     shared drive item, `id.time`'s format, and the error a domain without the log gets (spec §9, checks 1 to 10) are the owner's live
     checks, before the flag goes on.
16. **Token log (spec 2026-11-21 token log).** Walk it on a fresh start (`scripts/e2e-server.sh stop`, `start`; the banner says "Token
   log: on"), signed in at `/__e2e/login?next=/security#app-requests`; the first scan runs. The sentences are the ones in
   `frontend/src/lib/tokenLog.ts` at the time of writing (rulings 800 to 826); a mismatch means read the code, not the doc. Days are
   counted back from the day the harness started.
   - `/__stub/log?contains=applications/token`: 3 requests, `eventName=request`, `revoke`, `authorize` in that order, each
     `maxResults=1000`, `startTime` 30 days before the scan, the spec's mask, no `endTime`. The app's log has one `token log for scan`
     line with names, states, pages and event counts (`request=READ/1p/4`, `revoke=READ/1p/2`, `authorize=READ/1p/4`), `apps=5
     unattributed=1`, and no address, app name or client ID.
   - The section's first line under the intro: "From {window start} to {today}, the day of this scan." (ruling 833).
   - Security, "App requests and recent access changes", right after "Apps with access to your users' data". "Apps people asked for":
     Miro (`Client ID: 444-miro.apps.googleusercontent.com`), "2 people (3 requests)" under "How many asked", last asked 1 day back; Notion (no client ID),
     "1 person", 6 days back. Nothing for "Old App" (40 days back, outside the window). Under it, "Radar cannot see whether a request was
     answered. … look under Apps pending review."
   - "Access given or removed", most recent first: Calendly, "1 person, last on {5 days back}" and "On {2 days back}"; Zoom for Google
     Workspace, "2 people, last on {3 days back}"; Slack, removed "On {7 days back}" (the admin removed it: no people count, ruling
     810). Under the table, "Google's token log also has 1 change of access that named no app." (carol@'s grant with no app, ruling
     830), then "This shows changes, not which apps are in use …". Neither part says "Nobody …".
   - `POST /__stub/scenario/next`, force a rescan: Miro appears first under "Access given or removed", "1 person, last on {today}".
   - **Each scenario**, then force a rescan, read Security, then `POST /__stub/scenario/reset`:
     - `token-refused`: one token request (`request`, 403) and none after it; "Google did not return its token log for your domain
       (Google's answer: 403 forbidden). …"; no table, never "Nobody asked".
     - `token-flood`: `authorize` asked 5 times (the name cap), the others once; "Access given or removed" has "Google's token log had
       more changes than Radar reads in one scan. …" and Zoom's "at least {n} people"; requests as above, not "at least".
     - `token-unknown-event`: `revoke` answers 400; "Access removed could not be read from Google's token log on this scan. …"; Slack is
       gone, Calendly shows only the access given; requests as above.
   - `/__e2e/status`: `tokenSecretStored` false (no canary scope anywhere, no address in the token tables or the token evidence),
     `outboundRefused` empty; `/__stub/log`: `unrecognised` empty. The canary scope (`CANARY-token-scope`) is in no API answer and not in
     `backend/build/e2e/server.log`.
   - **The flag off** (regression, on its own start: `scripts/e2e-server.sh stop`, then `E2E_TOKEN_LOG=false scripts/e2e-server.sh
     start`; the banner says "Token log: off"): the first scan finishes as in step 1; `/__stub/log?contains=applications/token` is
     empty; `/api/v1/scans/{id}/token-log` answers `{"state":"OFF", …}`; the session's `tokenLogEnabled` is false; Security has no
     section; `token_log_scan`, `token_log_app` and the token evidence are empty and the log has no `token log for scan` line. Then stop
     it and start again without the variable.
   - **What stays stubbed:** Google's token log itself. Every answer above is the shape Google's reference describes, not one seen
     live: whether Business editions get `request` events, who the actor of a request and a removal is, whether `authorize` lists
     Google's own clients, and `id.time`'s format are the owner's live checks (spec §8), before the flag goes on.

17. **The daily admin-log read and same-day alerts (spec 2026-11-21 admin-log poll).** Walk it on a fresh start (the banner says "Daily
   admin-log read: on"), signed in at `/__e2e/login`; the first scan runs. Sentences are those of `BriefingTemplate.dailyCheckLead`,
   `BriefingEmail.adminAlert`, `AdminLogCopy.ts` and `lib/agent.ts` at the time of writing (rulings 850 to 878); a mismatch means read
   the code, not the doc. `POST /__stub/log/clear` before each read, so each count below is that read's alone.
   1. **A day with nothing new, the alert off** (real time, after 07:00 Berlin). `POST /__e2e/admin-log-poll/run`: the tenant `STORED`,
      the row's `storedOn` today, 52 names read, `readFrom` one hour before the scan's start. Security's "Admin changes" opens with
      "Since this scan" and "Nothing new since this scan." (ruling 888); Home has no daily-check line. `/__stub/log?contains=applications/`: 52 requests
      (42 `admin`, 10 `login`), each one `eventName`, that `startTime`, no `endTime`; `unrecognised` empty. Run again: `NOT_DUE` and no
      request (one call set a day). No alert in `/__e2e/mail`.
   2. **Switch the alert on:** Settings lists "Same-day security alerts", off (`GET /api/v1/agent/routines` has `ADMIN_ALERT`,
      `enabled: false`); switch it on (`PUT /api/v1/agent/routines/ADMIN_ALERT {"enabled":true}`): `recipient` the signed-in admin,
      `nextRunAt` null.
   3. **The next morning, high-risk events.** `POST /__e2e/clock?date={tomorrow}&time=07:30` (08:30 Berlin), `POST
      /__stub/scenario/admin-log-poll` (twenty minutes before the clock: a super admin made of `bob@`, 2-step verification off for
      `admin@`, an email monitor on `alice@` to `audit.outside.example`, `dave@` suspended, Google disabling `carol@` as hijacked), then run
      the read: `STORED`, 52 requests, and one captured mail, to `admin@e2e.example`, subject "Same-day alert for e2e.example: 4 high-risk
      changes", body "At Radar's daily check on {tomorrow}, Google's logs show: 1 account given admin rights, 2-step verification turned
      off for 1 admin account, 1 email monitor set up, 1 account disabled by Google as hijacked." and "If you did not expect this, check
      it now. Security in the app has the details." with "Open Security", the why-line
      "… same-day security alerts are on for e2e.example. Radar sends at most one a day." and `List-Unsubscribe`. No address of a person
      in it; `dave@`'s suspension is not in it. The four high-risk rows have `alerted_on` set; `dave@`'s has not.
      - Home: "What changed" has "Since the scan on {today}, Radar's daily check found in Google's admin log: 1 email monitor set up, 1
        account given admin rights, 2-step verification turned off for 1 account, 1 account suspended. Google flagged in its sign-in log:
        1 account disabled as hijacked." with "See admin changes" (to `/security#admin-changes`). The scan's own admin-log line is
        unchanged.
      - Security, "Admin changes": "Since this scan", "From Radar's daily check of Google's logs on {tomorrow} at 08:30. The next scan adds
        these to the list below.", four rows ("admin@e2e.example made bob@e2e.example a super admin", "… turned off 2-step verification
        for admin@e2e.example", "… set up an email monitor copying alice@e2e.example's mail to an address at audit.outside.example",
        "… suspended dave@e2e.example"), no "Google's response" link. "Flagged by Google": "Since this scan" with "Google disabled
        carol@e2e.example as hijacked". The scan's own lists below are unchanged.
      - Run again: `NOT_DUE`, no request, no second mail.
   4. **A day whose read fails keeps the day before** (rulings 880, 883): move the clock a day on, `POST /__stub/scenario/admin-log-refused`,
      run: `DISCARDED`, `unavailableReason` `NOTHING_READ`, one request (the first name's 403; every later name unread without one).
      Security still shows the four rows, with "The latest daily check could not finish. These are from the one before."; Home's line
      is unchanged. Then `POST /__stub/scenario/admin-log-accepted`.
   5. **The day after, the alert off.** Switch it off, move the clock a day on, `scenario/admin-log-poll` again, run: `STORED`, 52
      requests, no mail. Home's line now has "2 email monitors set up" (the rest the same: one account each).
   6. **The next scan counts each event once.** Force a rescan: Home has no daily-check line, and its admin-log line reads "In Google's
      admin log since {today}: 2 email monitors set up, 1 account given admin rights, 2-step verification turned off for 1 account, 1
      account suspended."; the flagged line "In case you missed it, Google flagged in its sign-in log since {today}: 1 account disabled as
      hijacked. …". Neither scan's Security answer has `sinceScan`. Force a third scan: no admin-log or flagged line (nothing new).
   7. `/__e2e/status`: `outboundRefused` empty; `/__stub/log`: `unrecognised` empty; the server log has one `admin-log poll for tenant`
      line per read (outcome, counts, `matched`) and no `ERROR` line; `scan_evidence` has 52 `daily check …` rows per read, none with
      the monitor's outside local part.
   8. **The rollback SQL** against the harness database (`docker ps`, image `postgres:16-alpine`): `docker exec -i <id> psql -U test -d
      test -v ON_ERROR_STOP=1 -1 < infra/lightsail/rollback-admin-log-poll.sql` answers `DELETE 1` twice (the alert and its routine),
      a second run `DELETE 0` twice; `admin_log_poll` keeps its row.
   - **The flag off** (on its own start: `scripts/e2e-server.sh stop`, then `E2E_ADMIN_LOG_POLL=false scripts/e2e-server.sh start`; the
     banner says "Daily admin-log read: off"): after the first scan, with the clock moved and `scenario/admin-log-poll` added, the run
     answers `results: {}` and `polls: []`; no request reaches the stub; the routines are the three of before and `PUT
     …/routines/ADMIN_ALERT` is a 404; Home has no `dailyCheckLine` key, and neither Security answer a `sinceScan` key; no alert in the
     outbox; no `admin-log poll` line in the log.
   - **What stays stubbed:** Google, and the mail (captured by `CapturingMailSender`, never sent). Whether Google accepts a short
     `startTime` for every name, and what a live day's read and alert look like, are the spec's §6 live checks.

18. **Google's alerts (spec 2026-11-21 alert center).** Walk it on a fresh start (`scripts/e2e-server.sh stop`, `start`; the banner says
   "Google's alerts: on"), signed in at `/__e2e/login?next=/security#google-alerts`. The sentences are the ones in
   `frontend/src/lib/alertCenter.ts` at the time of writing (rulings 900 to 932); a mismatch means read the code, not the doc. Walked
   on 2026-11-21 (again after the review's fix wave) with `E2E_PORT=8480 E2E_STUB_PORT=8489`, by curl against the endpoints.
   **Owed before a deploy (ruling 931):** the same walk in a browser, light and dark and at phone width, including the grant's return
   trip (the notice takes the focus, the page scrolls to `#google-alerts`).
   1. The first scan runs without `apps.alerts`: `/__stub/log?contains=v1beta1` is empty, the server log has `alert center for scan …
      read=UNREAD reason=NOT_GRANTED`, and `/api/v1/scans/{id}/alert-center` answers `OFFER`. Security shows the offer quoting
      "See and delete your domain's alerts" and the one button "Allow Radar to read Google's alerts".
   2. The button: `/oauth2/grant?feature=ALERT_CENTER&return=%2Fsecurity%3Fgrant%3DALERT_CENTER%23google-alerts` goes to the consent
      stand-in listing `apps.alerts` alone as new (`&untick=nothing` answers at once for curl); the callback returns to
      `/security?grant=ALERT_CENTER&granted=1#google-alerts` and a scan starts by itself (ruling 918).
   3. That scan: one request, `GET alertcenter.googleapis.com /v1beta1/alerts` with `pageSize=100`, `filter=createTime >= "{30 days
      back}"`, `orderBy=createTime desc` and the mask `nextPageToken,alerts(alertId,createTime,type,source,deleted,metadata(status,severity))`,
      no `customerId`, 200. The endpoint answers `READ`, `total` 7, `high` 2, `open` 4, six groups: Leaked password and Government
      attack warning (HIGH, `ACCOUNT_WARNING`: the harness's login log read their names), Suspicious activity (2, MEDIUM, 1 open 1
      closed), Users password changed (MEDIUM, **no marker**: no other part reports it, ruling 923), User granted Admin privilege (LOW,
      status not given, `ADMIN_CHANGE`), Apps outage (severity not given, closed). Nothing for the deleted data export or the alert 40
      days back.
   4. Home's `alertsLine`: "In Google's alert center in the 30 days before this scan: 4 alerts of 3 types. Open the alert center in the
      Admin console for the details." (the marked rows are left out; the password change is counted).
   5. `POST /__stub/scenario/next`, force a rescan: the export appears as a seventh group (HIGH); Home: "In Google's alert center since
      {today}: 1 new alert, 1 of high severity. …". Force one more: Home has no `alertsLine` key (nothing new, ruling 925).
   6. **Each scenario**, then force a rescan, read the endpoint, then `POST /__stub/scenario/reset`:
      - `alerts-refused`: one request (403) and none after it; `REFUSED`, `refusedReason` `HTTP_403:forbidden`, no groups.
      - `alerts-disabled`: one request (403 `SERVICE_DISABLED`); `UNREAD`, `reason` `API_DISABLED`, no groups.
      - `alerts-scope-denied`: one request (403 `insufficientPermissions`); `NOT_ALLOWED`, `refusedReason`
        `HTTP_403:insufficientPermissions`, no groups; Security offers "Allow it again" (ruling 924).
      - `alerts-flood`: five requests (the page cap), all 200; `PARTIAL`, `reason` `PAGE_CAP`, `total` 499 (500 read, the deleted one
        not counted).
   7. `/__e2e/status`: `alertSecretStored` false (no alert's `data`, assignee or investigation link anywhere), `outboundRefused` empty;
      `/__stub/log`: `unrecognised` empty; the canaries (`CANARY-alert-data`, `canary.victim@outside.example`, `canary.assignee@`) are
      not in `backend/build/e2e/server.log`.
   - **The flag off** (on its own start: `scripts/e2e-server.sh stop`, then `E2E_ALERT_CENTER=false scripts/e2e-server.sh start`; the
     banner says "Google's alerts: off"): the first scan finishes as in step 1; no `v1beta1` request reaches the stub; the endpoint
     answers `{"state":"OFF", …}` with `consoleUrl` null; the session has no `alertCenterEnabled` key and Home no `alertsLine` key
     (ruling 928); `/oauth2/grant?feature=ALERT_CENTER` is 404; no `alert center for scan` line in the log.
   - **What stays stubbed:** Google's Alert Center. Whether a user OAuth grant reaches the API at all (Google's guide asks for a service
     account), what `pageSize` and `fields` Google accepts, and whether `metadata` comes with the list, are the spec's §9 live checks.

19. **Groups (spec 2026-11-21 groups audit).** Walk it on a fresh start (`scripts/e2e-server.sh stop`, `start`; the banner says "Groups
   audit: on"), signed in at `/__e2e/login?next=/security#groups`; the first scan runs without the groups scopes. The sentences are the
   ones in `frontend/src/lib/groupsCopy.ts` and `GroupsAuditController` at the time of writing (rulings 950 to 999). Walked on
   2026-11-21 with ports 8580/8589, again after the fix wave, by curl against the endpoints (Security's screen through its Vitest suite, not in a browser).
   - Before the grant: Security's "Check your groups" with the offer ("… Google calls the settings permission "view and manage", because
     it has no read-only version. Radar only reads them and changes nothing.") and "Allow in Google". `/__stub/log?contains=groups` is
     empty: no groups request without the scope. `groups_audit_scan` has one row, `NOT_GRANTED` three times.
   - "Allow in Google": the consent stand-in lists exactly `admin.directory.group.readonly` and `apps.groups.settings`; allow. Back on
     `/security?grant=GROUPS_READ&granted=1#groups` (the marker taken out of the address): "Permission granted." in the groups section
     only (the settings section shows no notice); a scan starts at once.
   - `/__stub/log?contains=groups`: one `groups.list` (`customer=my_customer`, `maxResults=200`, the mask), then group by group a
     `groups.get` on host `www.googleapis.com` (`alt=json`, the six-field mask) and a `members.list` (`members(id,email,role,type)`), six
     of each, all GETs, all 200. The app's log has one `groups audit for scan` line (`list=READ settings=READ members=READ listed=6
     complete=true examined=6 … open=1 outside=1 leaverOwned=1`) with no address.
   - Security, "Groups": "Radar looked at all 6 groups."; first `public-forum@` ("Anyone on the internet can join", "Anyone on the
     internet can read it"), then `old-project@` ("Owned only by suspended or archived accounts", "Suspended or archived, still in it:
     archived@e2e.example, leaver@e2e.example."), then `partners@` ("3 outside members", "1 suspended or archived account still in it",
     "Outside members from partner.example, vendor.example."), then `everyone@` ("No owner"), `staff-club@` ("Anyone can join (outside
     members not allowed)", no finding) and `support@` ("Anyone can send it mail").
     "See the reviews on Home" (to `/home`), "Open Groups in the Admin console"; no button.
   - Home: three reviews ("1 group lets anyone on the internet join or read the conversations: public-forum@e2e.example. …", "1 group has
     members outside your domain: partners@e2e.example. 3 outside members in all (from partner.example, vendor.example). …", "1 group is
     owned only by suspended or archived accounts: old-project@e2e.example. …"), titled "Review which groups …", each "Open Admin console" to
     `https://admin.google.com/ac/groups`.
   - **Each scenario**, then force a rescan, read Security, then `POST /__stub/scenario/reset`:
     - `groups-closed`: the forum invited-only; the open-to-internet finding and its review resolve; the other two stay.
     - `groups-settings-disabled`: one `groups.get` (403 `accessNotConfigured`) and none after it; the members still read; the section
       is PARTIAL with "It read none of their settings. The rest is unknown, not fine." and every row "Settings not read"; the
       open-to-internet finding stays open (not resolved) and its review ends "This scan could not check these groups again."; the
       server log has the `ERROR` line about the Groups Settings API.
     - `groups-flood`: "Radar looked at the first 200 of 266 groups, by address."; 200 settings and 200 members requests; the first 200
       by address are all `bulk-*`, so the fixture groups are not examined; all three findings stay open, each review now ending "Radar
       could not check 1 of them again on this scan." (ruling 978).
     - `groups-flood`, rescan, then `groups-forum-deleted` (flood still on), rescan: the open-to-internet finding, which carried
       `public-forum@`, resolves (ruling 994: the complete list no longer has it). Then reset.
     - `groups-refused`: one `groups.list` (403) and nothing after it; "Google refused to show Radar your groups. …"; findings kept open,
       each review ending "This scan could not check these groups again." (after `groups-flood`, that sentence replaces "Radar could
       not check 1 of them again", and the outside-members review names the group with no count: ruling 993).
   - `/__e2e/status`: `groupsSecretStored` false (no outside address or id in any table, no address in the members evidence),
     `outboundRefused` empty; `/__stub/log`: `unrecognised` empty, no write.
   - **The rollback SQL** against the harness database: `docker exec -i <id> psql -U test -d test -v ON_ERROR_STOP=1 -1 <
     infra/lightsail/rollback-groups-audit.sql` answers `DELETE n` twice (every groups review, then every groups finding, resolved ones
     too: 4 and 4 after the walk above), a second run `DELETE 0` twice; `groups_audit_group` keeps its rows.
   - **The flag off** (on its own start: `E2E_GROUPS_AUDIT=false scripts/e2e-server.sh start`; the banner says "Groups audit: off"): the
     first scan finishes as in step 1; `/__stub/log?contains=groups` is empty; `/api/v1/security/groups` and
     `/oauth2/grant?feature=GROUPS_READ` answer 404; the session's `groupsAuditEnabled` is false; Security has no "Groups"; both groups
     tables are empty and the log has no `groups audit for scan` line.
   - **What stays stubbed:** Google's Groups APIs. Every answer is the documented shape, not one seen live: the spec §8 live checks
     come before the flag goes on.

20. **Phones and tablets (spec 2026-11-21 mobile devices).** Walk it on a fresh start (`scripts/e2e-server.sh stop`, `start`; the
   banner says "Mobile devices: on"), signed in at `/__e2e/login?next=/security#phones`; run the first scan. The sentences are the
   ones in `frontend/src/lib/mobileDevices.ts` and `ProposalText.deviceOnLeaver` / `deviceCompromised` (rulings 1000 to 1040); a
   mismatch means read the code, not the doc. Days are counted back from the day the harness started. Walked on 2026-11-21 (ports
   8680/8689) with the results below.
   - **Before the grant.** The first scan's token has no device scope: `/__stub/log?contains=devices/mobile` has no entry, the app's
     log has `mobile devices for scan … status=NOT_GRANTED, no request`, and `/api/v1/scans/{id}/mobile-devices` answers `OFFER`
     with `grantUrl` `/oauth2/grant?feature=DEVICES_READ&return=%2Fsecurity%3Fgrant%3DDEVICES_READ%23phones`. Security's "Phones and
     tablets" (last on the page) offers "Allow Radar to read phones and tablets"; People has no device line.
   - **The grant.** Press it (from curl: follow `/oauth2/grant?feature=DEVICES_READ…`, then the consent stand-in with `&untick=none`):
     the stand-in lists only `admin.directory.device.mobile.readonly`; the callback returns to
     `/security?grant=DEVICES_READ&granted=1#phones` ("Permission granted." in this section only, the marker then taken out of the
     address); the server log has `credential extended to 8 scope(s) for DEVICES_READ` and `scan … started after a security-read
     grant` (ruling 1020; the starter's wording is shared).
   - **The read.** One request per scan: `GET /admin/directory/v1/customer/my_customer/devices/mobile?projection=FULL&maxResults=100&fields=`
     the spec's mask. The app's log: `status=READ reason=null pages=1 devices=8 rows=7 unmatched=1`, no address or model.
   - **Security.** `counts`: 7 devices, 6 people, 1 on leavers, 1 compromised, 1 pending, 1 stale, 1 not encrypted, 1 unmatched:
     "7 phones or tablets for 6 people, read on {today}." and one fact line each. Order: `leaver@` Pixel 7 (APPROVED, "Suspended
     account, not wiped", a review), `bob@` Galaxy S9 (compromised, not encrypted, a review), `carol@` Pixel 8 (waiting for
     approval), `dave@` Moto G (last sync 120 days back, stale), `alice@` iPhone 15, `leaver@` iPad Air (Wiped), `small@` Galaxy A54
     (Wiped). The list opens on "Needs a look" (the first three); no button but "Show".
   - **Findings and reviews.** Home's `findingCounts` has `DEVICE_ON_LEAVER` 1 and `DEVICE_COMPROMISED` 1; two REVIEW proposals, no
     figure, `reviewUrl` `https://admin.google.com/ac/devices/list?category=mobile`, starting "Google still lists 1 phone or tablet
     (Pixel 7) for leaver@e2e.example, a suspended account, …" and "Google reports 1 device (Galaxy S9) of bob@e2e.example as
     compromised …", both ending "Radar never wipes or blocks a device."
   - **People** (`/seats`, both pages): `devicesRead` `READ`; `leaver@`, `alice@`, `bob@`, `carol@`, `dave@` 1 each (wiped devices are
     not counted, so not `small@`, and `leaver@`'s iPad not); nobody else. `leaver@`'s checklist ends "Google lists 1 phone or tablet
     for this account that was not wiped." and "Groups, Gmail delegates and files shared with others are not in what Radar reads.
     Phones and tablets are on the Security screen. …" (ruling 1032).
   - `POST /__stub/scenario/next`, force a rescan: `leaver@`'s Pixel is WIPED, `onLeavers` 0, `DEVICE_ON_LEAVER` resolved and its
     review gone, `leaver@` has no People line and the checklist only the second sentence; `bob@`'s stays.
   - **Each scenario**, then force a rescan (wait on the job the POST returns), read the endpoint and Home, then
     `POST /__stub/scenario/reset`:
     - `devices-refused`: one request, 403; `REFUSED`, reason `REFUSED:HTTP_403:forbidden`, no rows; both findings kept open.
     - `devices-empty`: one request; `READ`, every count 0 and `devicesSeen` 0 (the section's "Google lists no phones or tablets …
       not proof …"); both findings kept open (an empty list resolves nothing, ruling 1016); the seat page has no `devices` key.
     - `devices-flood`: 30 requests (the page cap); `PARTIAL`, reason `PAGE_CAP`, `atLeast` true, 2,999 devices for 7 people
       ("At least …"); both findings kept open and updated.
     - `devices-ignore-mask`: Google sends every field; the answer is the first read's, and `deviceSecretStored` stays false.
   - `/__e2e/status`: `deviceSecretStored` false (no IMEI, serial, device or resource id, carrier, other account, app or outside
     address in any table or evidence row, and no address in the device tables; the walk first found the outside address in the
     evidence, fixed by ruling 1028), `outboundRefused` empty; `/__stub/log`: `unrecognised` empty; none of the canaries is in an
     API answer or in `backend/build/e2e/server.log`, which has no `ERROR` line.
   - **The rollback SQL** against the harness database (`docker ps`, image `postgres:16-alpine`; the container whose schema has
     `mobile_device_seen`): `docker exec -i <id> psql -U test -d test -v ON_ERROR_STOP=1 -1 < infra/lightsail/rollback-mobile-devices.sql`
     answered `DELETE 3`, `DELETE 3`, `DELETE 0` (reviews, findings, grant marks); a second run `DELETE 0` three times; the device
     rows stay.
   - **The flag off** (on its own start: `scripts/e2e-server.sh stop`, then `E2E_MOBILE_DEVICES=false scripts/e2e-server.sh start`;
     the banner says "Mobile devices: off"): the first scan finishes COMPLETE; no device request reaches the stub;
     `/api/v1/scans/{id}/mobile-devices` answers `{"state":"OFF", …}`; `/oauth2/grant?feature=DEVICES_READ` is a 404; the session's
     `mobileDevicesEnabled` is false; People's `devices` is empty and `devicesRead` null; `mobile_device_scan`, `mobile_device_seen`
     and the device evidence are empty and the log has no `mobile devices for scan` line. Then stop it and start again without the
     variable.
   - **What stays stubbed:** Google's mobile device list itself. The value spellings, which fields `BASIC` carries, whether a
     suspended user's phone stays listed, and the console link are the owner's live checks (spec §10), before the flag goes on.
     Security's screen was checked through its endpoint and the Vitest suite, not in a browser.

**Wave 2 final review fixes, walked 2026-11-22** (branch `wave2-fixes-2026-11`, ports 8180/8189, by curl, a script against the
endpoints; 43 checks with all four features on, 15 with all four off, all passing; no `ERROR` line, `outboundRefused` empty, no
`*SecretStored`). With them on: each grant's return for a closed screen (`grant_error=cancelled`), Google's own error
(`/oauth2/callback?state=…&error=invalid_scope` → `grant_error=not_offered`), and for the transfer an unticked box (`partial`)
and an allowed one (`granted=1`), every return marked (`?grant=ALERT_CENTER`, `GROUPS_READ`, `DEVICES_READ`, `DATA_TRANSFER`);
no transfer request before the permission, one `transfers.insert` after. "Allow again" after Google refused the read starts a
scan (the log's `started after a read grant`): alerts after `scenario/alerts-scope-denied`, groups after `scenario/groups-refused`,
devices after the latest `mobile_device_scan` row was set to `REFUSED`/`PERMISSION_DENIED` in the harness database (no stub
scenario gives that code); after a read that was not refused it starts nothing. Each rollback file, run after a pending grant of its
own feature was left in the session, deletes that session's `oauth_grants` (its last `DELETE 1`; the alert file `DELETE 0`, `DELETE 1`
after the walk; groups `DELETE 3`, `DELETE 3`, `DELETE 1`; devices `DELETE 2`, `DELETE 2`, `DELETE 1`; transfers `CREATE TABLE`, three
`INSERT 0 1`, `DELETE 1` twice, `UPDATE 0`, `DELETE 1`), a second run changes nothing, and the session still answers. All four off:
both scan endpoints `OFF`, groups and transfer options 404, the four grants 404, no `dataTransfer` key, no alert, group, device or
data transfer request in the stub log after a rescan, the session's flags false. **Not walked in a browser** (the People notice and
the dialog's back/forward-cache path are covered by Vitest only); what stays stubbed: Google.

21. **Data transfers (spec 2026-11-21 data transfer).** Walk it on a fresh start (the banner says "Data transfers: on"), signed in at
   `/__e2e/login`, after the first scan. Words are `transferCopy.ts`'s and `ProposalText.transfer`'s at the time of writing (rulings
   1050 to 1085); a mismatch means read the code, not the doc. `POST /__stub/log/clear` before each part. Walked 2026-11-21, again after the review's fix wave.
   1. **The offer.** `GET /api/v1/scans/{job}/seats`: `leaver@` and `small@` (both suspended) carry `dataTransfer: {"offer": true}`.
      `GET /api/v1/agent/transfers/options?seatId={leaver}`: `unavailable` null, `needsGrant` true, `paid` true, 11 recipients
      (admin, alice, bob, carol, dave, dormant1, dormant2, erin, ghost, info, newhire), no suspended or archived account, not the
      leaver. People → Leavers → `leaver@` → Data transfer shows "Transfer files…"; the dialog's button stays disabled until a
      colleague is chosen and "I understand this cannot be undone." is ticked.
   2. **Refusals.** `POST /api/v1/agent/transfers` without `confirmed`: 400 `CONFIRMATION_REQUIRED`; to `small@` (suspended): 409
      `RECIPIENT_NOT_ELIGIBLE`. Nothing reaches the stub.
   3. **Approve without the scope.** To `alice@`, calendar ticked: 200, `transfer.status` `WAITING`, `grantUrl`
      `/oauth2/grant?feature=DATA_TRANSFER&return=%2Fpeople%3Fgrant%3DDATA_TRANSFER%23leaver-{leaver}` (marked since ruling 1105); the checklist then says `holdReason`
      `SCOPE_REQUIRED`, `offer` false; no Data Transfer request in the stub log.
   4. **The grant runs it.** Follow the grant URL: the consent stand-in asks the connect set plus `admin.datatransfer`; allow it; back at
      `/people?grant=DATA_TRANSFER&granted=1#leaver-{leaver}` (the row shows "Permission granted." and takes the parameters out of the
      address; a closed screen returns `grant_error=cancelled`, an unticked box `partial`, any other OAuth error `not_offered`, each
      with its notice and "Allow in Google" kept, and no read of the row, ruling 1105). The stub log then shows, in order, the two `users.get` with
      `fields=id,primaryEmail,suspended,archived` (the leaver `…09`, alice `…02`), `applications?maxResults=100`,
      `transfers?oldOwnerUserId=…09&maxResults=100`, and one `POST /admin/datatransfer/v1/transfers` whose body is exactly the two ids,
      Drive with `PRIVACY_LEVEL` `["PRIVATE","SHARED"]` and Calendar with `RELEASE_RESOURCES` `["TRUE"]`. The checklist: `REQUESTED`,
      `googleStatus` `new`. Activity → Actions: "Asked Google to transfer the files", chip "Requested", no Undo (`undoable` false;
      `POST …/actions/{id}/undo` 409 `NOT_UNDOABLE`); `GET /actions/{id}`: identity the leaver's read, precheck the transfer list, write
      the insert, `moreCalls` alice's read and the applications list. `GET /api/v1/agent/transfers?seatId={leaver}` answers the same
      row (the page follows it for about a minute after an approval or a return from Google).
   5. **Where it stands.** `POST /__e2e/transfers/run` at once: `tenantsRead` 0 (not due). `POST /__e2e/clock?date={today}&time={now+7
      min}`, run: `IN_PROGRESS`, `inProgress`; clock 45 minutes on, run: `COMPLETED`, `finishedAt` set, `nextCheckAt` null; a day on,
      run: `tenantsRead` 0, no request (a final status is not read again). Two `transfers/stub-transfer-1` reads in all. The checklist
      offers the transfer again; `leaver@`'s release has no `transferUnfinished`.
   6. **A lost answer** (`POST /__e2e/clock` to reset, `scenario/transfer-lost-answer`): approve `small@` to `alice@`: the insert is
      503, the row `UNCONFIRMED`, `small@`'s release proposal has `transferUnfinished: true`, a second approval for `small@` is 409
      `IN_PROGRESS`. Approve `small@`'s release: it is held `TRANSFER_UNFINISHED` and no `DELETE` reaches the stub. Run the poll at
      once: nothing settles (too soon). Clock 30 minutes on, run: the transfer list is read once, the action DONE
      `SETTLED_BY_TRANSFER_LIST`, the row `REQUESTED` with `stub-transfer-2`; no second insert. Move the clock an hour on and run the
      poll twice more: `IN_PROGRESS`, then `COMPLETED`; within a minute the held release runs (`EXECUTED`, one `DELETE` in the stub log).
      (Move the clock with both `date` and `time`: a time past midnight on today's date goes backwards.)
   7. **Refused and failed.** `scenario/transfer-refused`, approve `leaver@` to `bob@`: the action FAILED `HTTP_400`, the row `REFUSED`
      with `reason` `HTTP_400` (never "nothing was asked"), the checklist offers it again. `scenario/reset`, `scenario/transfer-fails`, approve `leaver@` to `alice@`, poll twice with the clock
      moved: `IN_PROGRESS`, then `FAILED` with `finishedAt` set, never "Completed".
   8. **Lapsed and unresolved** (rulings 1100, 1101), walked 2026-11-22: approve `leaver@` before the permission is granted (held
      `SCOPE_REQUIRED`), then in the harness database (the container whose `data_transfer` table exists) set its proposal's
      `expires_at` to a minute ago: within a minute the runner's sweep makes it `EXPIRED`, with no scan; the leaver endpoint answers
      `offer: true`, `NOT_SENT`, `reason` `LAPSED` ("The approval lapsed before it could run."). Approve again, grant, let it reach
      `IN_PROGRESS`, approve `leaver@`'s release: held `TRANSFER_UNFINISHED`. Age the `IN_PROGRESS` row by 15 days (`created_at`,
      `requested_at`) and run the poll: the row `UNRESOLVED` with no next read, its proposal still `EXECUTED`, the checklist offers a
      transfer again, and within a minute the held release runs (one `DELETE`). `GET /api/v1/agent/transfers?seatId={random uuid}` is 404.
      F-1 (ruling 1104), walked 2026-11-22: a transfer approved for `small@` and withdrawn, then aged 15 days with the rest, stays
      `WAITING` in the table (`DECLINED` proposal) after the poll and reads `NOT_SENT`; only the executed one became `UNRESOLVED`.
   9. `/__e2e/status`: `outboundRefused` empty; `/__stub/log`: `unrecognised` empty; no `ERROR` line in the server log.
   10. **The rollback SQL** against the harness database (the container whose `data_transfer` table exists): `docker exec -i <id> psql
      -U test -d test -v ON_ERROR_STOP=1 -1 < infra/lightsail/rollback-data-transfer.sql` answers one `INSERT` per transfer action, proposal and
      row walked (a lapsed approval has a proposal and a row but no action: 3, 4, 4 on the 2026-11-22 walk), the same two `DELETE`s and
      `UPDATE 0` (no release still held); a second run `INSERT 0 0`, `DELETE 0` and `UPDATE 0`; `rollback_data_transfer_evidence` keeps one row per row it copied, for each
      source.
   - **The flag off** (on its own start, `E2E_DATA_TRANSFER=false`; the banner says "Data transfers: off"): after the first scan the
     seats page has no `dataTransfer` key; `options` and `POST /transfers` 404; `/oauth2/grant?feature=DATA_TRANSFER` 404; no
     `transferUnfinished`; `/__e2e/transfers/run` reads nothing and lists no row; no Data Transfer request in the stub log.
   - **What stays stubbed:** Google. Google's real status words (the stub uses `new`, `inProgress`, `completed`, `failed`, ruling 1062),
     whether a transfer works without the licence, and the calendar's private-event cancelling are the spec's §11 live checks. The
     dialog was checked through its endpoints and the Vitest suite, not in a browser.
