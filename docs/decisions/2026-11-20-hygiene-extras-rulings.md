# Hygiene extras — rulings, preserved

Should-have items 9, 10, 11, 12, 13, 15 and 17 of `reports/Competitor feature gap analysis.md`
([spec](../superpowers/specs/2026-11-20-hygiene-extras-design.md); plan `docs/superpowers/plans/2026-11-20-hygiene-extras.md`),
on branch `hygiene-extras-2026-11`. Numbered from 400 so they never clash with the parallel item-8 record (369 onwards). The
format follows [the Ask Radar record](2026-11-20-ask-radar-rulings.md).

## Scope of the batch

400. **The batch is 9, 10, 11, 12, 13, 15 and 17; 14 and 16 wait.** #9 fits: the customer report's `accounts:authorized_apps` sits under the held `admin.reports.usage.readonly` and its design (11-05 §6) is S. #14 (scheduled actions) is M and touches the executor; #16 (Drive sharing) is M–L on a high-volume log. Costs if wrong: the two wait for their own specs.
401. **One migration, V44; whichever branch merges second renumbers.** The item-8 branch may add a migration too, and Flyway refuses two files of one version. Costs if wrong: a renumber at merge time, nothing at run time, since neither is deployed.
402. **Google's account warnings ride the admin-log plumbing, partitioned by application.** `AdminLogEventSpec` gains `application`, and every existing consumer reads `AdminLogEvents.ADMIN_NAMES`, so a login event is never an "admin change" and an unread login name never makes the admin log "partly unread". Reusing it gives the per-name read, failure rules, dedupe, retention, rename chain and "new on S" for free. Costs if wrong: a consumer missed in the switch shows a login warning in the admin timeline; `AdminLogPartitionTest` is the guard.

## Admin sign-in strength (#10)

403. **The strength keys are optional, behind the probe.** A rejected parameter fails a whole usage request with a 400, and the hygiene report would then be lost with it. The mail-app guard's date walk is reused. Costs if wrong: none known; a refusal only hides the new columns.
404. **`ADMIN_NO_PASSKEY` needs both counts known to be zero and 2SV not known off.** An admin without 2SV already has `NO_2SV`; two cards for one account would bury the more serious one. Unknown counts are no claim and keep an open finding open. Costs if wrong: an admin with a key Google does not count gets a card asking for one.
405. **Enrolled keys are a fact about protection, not use.** Google counts passkeys and keys as enrolled; the copy says so and never says the admin signs in with them. Costs if wrong: none.
406. **The phone-code fact comes from `login_success`, per admin, capped.** No usage parameter names enrolled methods. At most 25 admins, lowest seat id first, 30 days, 3 pages: an SMB has a handful, and a cap keeps one huge domain from spending the scan. A partial read keeps what it saw (a seen method is positive evidence) and claims nothing absent. Costs if wrong: admins past 25 show "Could not check".
407. **Only `idv_preregistered_phone` and `idv_any_phone` are called "a code sent to a phone" until the live check.** Google lists the values without describing them; Radar cannot tell text from call, and says so. Other values are shown as Google's name. Costs if wrong: a phone code under another name is shown as "Other (Google: …)" rather than in words.
408. **No SMS finding.** A phone code used is not proof nothing better is enrolled; it is a sentence on `ADMIN_NO_PASSKEY`. Costs if wrong: an admin with a key who also uses phone codes gets no prompt about them.

## Super admin recovery (#11)

409. **Recovery is read per super admin with `users.get`, never by widening the users listing.** The listing would fetch every user's recovery phone into memory and evidence to use a few booleans. At most 20 super admins. Costs if wrong: super admins past 20 are unknown.
410. **The value is reduced to presence inside the client, before it is recorded.** `RecoveryEvidence.rebuild` writes `[present]`/`[absent]` into the evidence body; the parse returns booleans; nothing logs the body. This is also the account-wide rule that the owner's phone number is never published or stored anywhere. Costs if wrong: none acceptable; `RecoveryPrivacyTest` and the e2e `recoveryValueStored` flag are the guards.
411. **Absent means "not set" only in a 200 for the id asked.** Google omits empty fields, but any other answer could hide them. Costs if wrong: if Google hides the fields from some callers, a false finding; live check 3 settles it before deploy.
412. **A finding only when both recovery email and phone are absent.** Either one is a route back in; asking for both is advice, shown on Security, not an open situation. Costs if wrong: a super admin with only an old phone gets no card.

## Mail DNS (#12)

413. **Only the primary domain, through `IDN.toASCII`.** Secondary domains and aliases would multiply queries for one hygiene finding. Costs if wrong: a secondary domain with no DMARC goes unmentioned.
414. **dnsjava behind an interface, on the system resolver; no DoH.** dnsjava separates NXDOMAIN, NODATA and SERVFAIL, retries truncated answers over TCP and takes a per-query timeout; JNDI blurs failures into exceptions. A DoH provider would be a new recipient of customers' domain names; the Lightsail resolver is AWS's, already the sub-processor. 3 s and 2 attempts per query, 15 s per stage. Costs if wrong: a new dependency to keep current.
415. **NXDOMAIN and NODATA are "none"; everything else is unknown.** Those two are the authoritative answer that nothing exists; SERVFAIL, refused, a timeout or an exception say nothing. Costs if wrong: none.
416. **DKIM is never a gap.** Only Google's default selector is checked, and the prefix can be changed; "not found there" is all Radar knows. Costs if wrong: a domain with DKIM off is shown "not under the default selector", never told it is missing.
417. **Gaps are definite failures only.** SPF none, several, or `+all`; DMARC none, several, or no valid `p=`; no MX. A non-Google MX (a filter), `p=none` (Google's own starting advice), `?all` and an SPF that names Google only through another include are shown, not gaps. Costs if wrong: a weak but valid set-up gets no card.
418. **DMARC walks up the labels to the first answer.** A subdomain inherits its organisational domain's policy (RFC 7489); without the public suffix list, walking up while two labels remain reaches it and stops before a bare suffix. An unknown answer before any record makes the whole status unknown. Costs if wrong: a public suffix that published `_dmarc` (none known) would be read as the policy.
419. **`MAIL_DNS_GAP` resolves only when MX, SPF and DMARC were all answered with no gap.** Unknown is never "fixed". Costs if wrong: a stale card while the resolver fails.
420. **DNS evidence goes in `scan_evidence` as `api = 'dns'`, `http_status = 0`, the DKIM key replaced by its length.** Rule 9 needs the records the finding came from; 0 is "not HTTP", and the drawer shows no status for it. The key is long and says nothing the status does not. Costs if wrong: the drawer must not render "HTTP 0"; the plan covers it.
421. **e2e replaces the resolver, and refuses to run with the real one.** dnsjava sends UDP to the resolver's address directly, so the JVM-wide localhost DNS guard would not see it. Costs if wrong: none; the start-up check is the guard.
422. **The review links Google's help page for the first gap.** The fix is at the DNS host, not in the Admin console; the card labels such a link "Read Google's guide". Costs if wrong: none.

## Google's account warnings (#13)

423. **The ten `account_warning`/`attack_warning` names, kept 180 days.** The events are rare and Google keeps them six months; the leaver checklist can then say Google disabled an account even when it happened months ago. Costs if wrong: a few more rows than a 35-day window.
424. **A template-only part `FLAGGED` after `ADMIN_LOG`, counting distinct accounts, automated callers included.** "In case you missed it" places it after the admin's own changes; every one of these events is Google's, so the admin log's automated-caller exclusion does not apply. Not a finding: a warning is a past fact, and Alert Center and Google's emails already alert. Costs if wrong: a week's only warning is read after the admin changes.
425. **Google's disablement fills the leaver checklist's gap.** Where the suspension step said "Google may have suspended it", a matched `account_disabled_*` event now says when and why. Costs if wrong: none.

## Action log CSV (#15)

426. **Not a paid feature; 404 when actions are off.** It is the domain's own record of changes made to it, like undo, which is never gated; with actions off there is nothing to export and `/actions` answers 404 too. Costs if wrong: free tenants (who cannot approve, so have no rows) get an empty file.
427. **No Google bodies in the file, but their HTTP statuses and the action id.** JSON in a cell breaks spreadsheets past 32 767 characters and carries more than the list shows; the id leads to the verbatim calls in Activity. Costs if wrong: an auditor needs one click per action for the raw call.
428. **Every row in retention, capped at 10 000 with a truncation line; UTF-8 with BOM, CRLF, UTC times, decimal amounts.** A spreadsheet should open it without an import wizard; the cap bounds memory. Costs if wrong: a domain past 10 000 actions in a year exports the newest only, and says so.

## Storage pressure (#17)

429. **Google's band counts, never a per-user storage read.** The customer report counts users by storage use; reading `used_quota_in_percentage` per user would hold everyone's figure to print one number (the 11-05 leaver rule). A request of its own, so a refused name cannot cost the edition check. Costs if wrong: no list of who is near full.
430. **"80 % or more", following the parameter name `ge_80percent`.** Google's description says "more than 80%"; the boundary is one percentage point and the name is the API's contract. Costs if wrong: a user at exactly 80 % may or may not be counted, as Google decides.
431. **The pool line uses `StorageCheck`'s pool with exactly one Business edition, never `total_quota_in_mb`.** The same reasoning as 11-05 §4: Google documents a negative total for some customers. Costs if wrong: no pool line on mixed editions.
432. **Not a finding, no proposal, not in email.** Full storage is a capacity fact; the release proposals already carry the storage check. Costs if wrong: none.

## Third-party apps (#9)

433. **No "AI tool" label, and no `client_id` kept.** Our own list would go stale and imply a judgement nothing in the data supports; the name and count are what the screen needs. Costs if wrong: an admin looks up which apps are AI tools themselves.
434. **`NONE_LISTED` only for a present, empty list; every odd shape is `UNREADABLE`.** Nobody has seen the live payload, and "no apps" from a parse failure would be a false all-clear. Costs if wrong: a real empty answer in another shape reads "Could not read".

## Build and governance

435. **The three new stages run after `AdminLogStage`, each in its own try/catch.** The `AiSeatStage` pattern: none writes a verdict, a figure or a price, so their order matters only for isolation. Costs if wrong: none.
436. **The justification wording is held, not saved.** The owner's 2026-11-19 decision: reads under held scopes go ahead, and the saved text is updated with the next scope request, since a save may reopen review. Costs if wrong: Google's saved text understates the audit and usage reads until then.
437. **No new Ask Radar chips in this batch.** The chips answer from stored scan data; these facts can join them once they have run live. Costs if wrong: "which admins have no passkey" is one screen away instead of one chip.

## Build (Batch A)

438. **A check constraint dropped and re-added under its own name, in one file, passes `MigrationSafetyTest`.** V44 widens `admin_log_event_group_ck` by `GOOGLE_FLAGGED`, and the guard flagged every `add constraint`. The allowance is narrow: a `check`, same table, same name, dropped earlier in the same file; a unique, a foreign key, or a check under a new name still fails. The guard cannot prove the new check is wider; the review of each such file does. Costs if wrong: a narrowed check slips past the guard, and the running release's writes fail mid-deploy.
439. **`customer_report_scan` keeps a report date per read, and `authorized_app` is keyed by rank.** The bands and the app list are separate requests, each walking back up to 2 days on its own, so one `report_date` could name the wrong day for one of them. Apps can share a name or have none, so `(scan_job_id, app_rank)` is the key, rank 0 the highest user count. Costs if wrong: none; two columns instead of one.
440. **`admin_account_scan` counts both caps: `admins_over_cap` and `super_admins_over_cap`.** The spec named the first only; super admins past 20 are as unknown as admins past 25, and the screen needs to say so. Costs if wrong: a column the UI does not use.
441. **A scan failed while finishing loses its new reads in `ScanResultRepository.deleteResults`, which `ScanFailureWriter.failAndClear` already calls.** That is where every other per-scan table is cleared; `ScanFailureWriter` itself is unchanged. Costs if wrong: none.
442. **The strength-key probe walks back from the report date, keeps the keys on a blip, and `HygieneStage` falls back if Google refuses them after all.** `probeNames` walks as many dates as `select` (six), from the hygiene report's own date back, and keeps the keys on an unavailable answer or no landed date, as `select` does. So that a kept-on-a-blip key can never cost the report, a report naming them that fails with a 400 (any non-permission `PermanentGoogleException`) is asked again without them, and `strength_read` is false. Costs if wrong: one extra request on a day Google's probe answer and report answer disagree.
443. **`admin_log_scan.unmatched_targets` counts admin names only.** The leaver checklist reads it ("an unmatched target and no event: unknown"); a login warning about an account no seat matches must not turn a leaver's steps to "Could not check". The flagged view (Batch B) counts its own unmatched targets from its rows. Costs if wrong: none for the admin log; the flagged view cannot read a stored count.
444. **A recovery key Google sends blank reads as not set; one in any other shape makes that super admin unknown; error bodies keep only Google's code and reasons.** The spec names present-with-a-value and absent; a blank string is the closest to absent, and a non-text value says nothing. A 4xx body could echo a field, so `users.get recovery` records `RecoveryEvidence.errorBody` (code, status, reason identifiers) for every non-2xx answer, not Google's literal body. Costs if wrong: a super admin whose recovery Google reports as `""` gets the card; an operator sees less of a refused answer.
445. **The partition is applied where the admin log is read, not where it is stored.** `AdminLogRepository.scan` keeps the read of all 52 names (the flagged view needs it); `AdminLogScanRecord.admin` narrows it to the 42 admin names, and `AdminLogReader` (every consumer goes through it) and `AdminLogController` read only that. The admin-log evidence endpoint answers 404 for a login name. Costs if wrong: a new consumer reading `AdminLogRepository.scan` directly would see login names; `AdminLogPartitionTest` covers the current ones.
446. **`AdminAccountStage` asks nobody when the domain has no active admin (or super admin), and still records its read.** Asking Google with an empty list would spend a request to learn nothing. "Active" is not suspended and not archived, as the hygiene tallies count. Costs if wrong: none.
