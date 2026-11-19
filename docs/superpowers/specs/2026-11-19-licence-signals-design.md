# Mail-client use, never-claimed accounts and every licence product (2026-11-19)

Owner's request, 2026-11-19, after `reports/Competitor feature gap analysis.md`: "we want to have most of the
features, you can start with 1 to 3, then the rest. you can make decisions for me, and yes, we can request more
rights." This spec is must-haves 1 to 3 of that report. Design decisions are the owner's delegation to me; the bar
is robustness and correctness, and where dormancy, prices or evidence are touched the conservative option wins.

**No new scope, no new audit log, no change to the consent screen.** Everything below reads the Directory, the user
usage report and the Licensing API under scopes the app already holds and Google already verified. An optional read
never fails a scan, unknown stays unknown, and the headline idle figure does not move except where §1 corrects it.

## 1. Mail-client readers count as active (EXTENDS Batch 1 task 3, the dormancy engine)

**The defect.** The dormancy signals are `accounts:last_login_time`, `gmail:timestamp_last_interaction`, two Gmail
and Drive counts and Chat's 28-day counts (`ActivitySignalMapper.DEFAULT_SIGNALS`). Google's Gmail parameter page
lists `timestamp_last_imap`, `timestamp_last_pop` and `timestamp_last_webmail` separately and does not say whether
`timestamp_last_interaction` includes IMAP or POP. A person who reads mail only in Outlook or Apple Mail, and sends
nothing, can therefore have no use signal and be judged DORMANT, which is the over-claim Rule 2 exists to prevent.

**Change.** Three new `TimestampSignal`s, all counting as use:

| Key (documented) | Alias (the form Google returned for `timestamp_last_interaction` live, 2026-10-10) |
|---|---|
| `gmail:timestamp_last_imap` | `gmail:last_imap_time` |
| `gmail:timestamp_last_pop` | `gmail:last_pop_time` |
| `gmail:timestamp_last_webmail` | `gmail:last_webmail_time` |

Not added: `gmail:timestamp_last_access`. Google says mail delivery can move it, so it is not the person doing
anything (the same reason `num_emails_received` is passive). Each timestamp covers only the last 30 days; the
minimum threshold is 30 days, so a value present is always inside the window, and absence proves nothing, exactly
as for the existing timestamps. The integer-unit handling (`fromEpochInteger`) and the "never" sentinel apply.

**Guard against a rejected name.** A parameter Google does not accept fails the whole usage request with a 400,
which the client may read as "date not landed" and walk back until the scan fails. The three keys are marked
*optional* (`SignalSpec.optional`). Before the snapshot date is resolved, one probe asks a one-row page of the
newest candidate date for the optional keys only. A 400 that is not Google's known "data not landed" answer drops
the optional keys for this scan; anything else (200, 404, the not-landed 400, a transient error) keeps them. A
dropped set is logged once and recorded on the scan (`scan_job.optional_signals_dropped`), and the evidence
drawer's coverage line says "Mail-app use (IMAP, POP, web) could not be read on this scan". Without the keys the
scan behaves exactly as it does today, so the guard can only stop a regression, never cause one.

**Effect on the figure.** A seat that turns ACTIVE through these signals leaves the idle figure: the figure goes
down where it was wrong. The weekly CHANGES routine must not report that as "N seats became active" in a way that
reads as people coming back: the first scan that carries the new keys records `signal_set_changed`, and a seat
whose verdict flips on that scan only because of a new key is reported once as "now counted as active: reads mail
in a mail app", not as a return.

**UI.** Labels: "Mail app (IMAP)", "Mail app (POP)", "Gmail on the web". The Connect screen, landing page and any
guide that lists what counts as use add "mail apps such as Outlook (IMAP/POP)" (the landing copy and its test copy
change together, `landing.test.tsx`).

## 2. Accounts nobody ever signed in to (EXTENDS feature 17, never-used licences)

**What exists.** `NEVER_USED_LICENCE` already finds a seat with no use signal in any report of a complete usage
window whose licence was first seen 30+ days ago. `DORMANT_SEAT` covers older seats.

**Change.** The Directory read adds `agreedToTerms` and `changePasswordAtNextLogin` (`USER_FIELDS`), stored per seat
per scan as nullable columns (null: Google did not send it, read as unknown). `agreedToTerms = false` is Google's own
statement that nobody has completed a first sign-in.

- **Supporting fact, never a verdict.** It never makes a seat DORMANT and never prices anything on its own. If any
  use signal exists for the seat, the activity wins and the fact is not shown (a contradiction is logged, by seat
  id only).
- On `DORMANT_SEAT` and `NEVER_USED_LICENCE` findings and their proposals, details gain `neverSignedIn: true` and the
  sentence "Nobody has ever signed in to this account (Google: first sign-in never completed)." When
  `changePasswordAtNextLogin` is also true: "…and its first password was never set."
- **People:** a "Never signed in" tag and filter, for any licensed, unsuspended, unarchived seat whose
  `agreedToTerms` is false, including one inside the dormancy window, which gets no finding (it may be a hire who
  starts next week) but is visible.
- **Briefing:** the never-used line says how many of those seats were never signed in to at all.

`changePasswordAtNextLogin` alone is not used: an admin can set it on an account that is in daily use.

## 3. Every licence product (EXTENDS Batch 2 task 14 and feature 1)

**What exists.** The roster reads product `Google-Apps`; the AI stage reads `101047` and `101068`. Every other
licence a seat holds is invisible.

**Read.** A new optional client method `listAddOnAssignments(): AddOnListing` reads, per product, the products in
Google's table (checked 2026-11-19, developers.google.com/workspace/admin/licensing/v1/how-tos/products):

| Product | Id | Treatment |
|---|---|---|
| Archived User | `101034` | inventory only (it is meant for archived accounts) |
| Google Vault | `Google-Vault` | REVIEW only (SKU `Google-Vault-Former-Employee` is inventory only) |
| Google Voice | `101033` | REVIEW only |
| AppSheet, AppSheet User Pass | `101038`, `101054` | releasable |
| Cloud Identity Premium | `101005` | releasable |
| Chrome Enterprise Premium | `101040` | releasable |
| Google Meet Global Dialing | `101036` | releasable |
| Assured Controls | `101039` | REVIEW only |
| Google Chat Interoperability | `101052` | releasable |
| Colab | `101050` | releasable |
| Additional Storage | `101043` | inventory only (pooled storage, not a person's) |

Education and Cloud Identity Free products are not read: the buyer is a Business domain.

Each product is isolated: a transient error or a 403 on one marks that product unread and the rest are kept. A 400
or 404 on one product is read as "not readable for this domain" (the domain most likely has none), recorded, and
never shown as an error or as "you have none": the UI lists only what was found and never claims an absence.
Assignments are matched to Directory ids as the roster's are (`matchedToDirectory`); unmatched ones are counted.

**Stage.** `AddOnStage`, run after the roster in `ScanOrchestrator` inside its own try/catch like `AiSeatStage`, so
it can never fail a scan or move the savings figure. Stored per scan: `addon_scan` (fetched, unread products) and
`addon_licence` (seat, product, SKU, Google's `skuName`, price, provenance).

**Price.** No list price is seeded: Google's prices for these products vary by edition, region and contract, and a
third-party figure would break Rule 3's provenance. An admin can declare a monthly price per add-on SKU in
Settings (the existing per-SKU override, `ADMIN_DECLARED`); otherwise the line is unpriced and says "set a price in
Settings to see what it costs".

**Finding `ADDON_ON_IDLE_SEAT`** (seat, SKU; carries a figure when priced, not in `IDLE_KINDS`, so the headline idle
figure is unchanged): an add-on held by a seat that is suspended, archived or DORMANT on this scan, except the
inventory-only products. Its proposal depends on the product:

- **Releasable:** an approved release of that add-on licence through the existing `releaseLicence(productId, skuId,
  user)` write (after a fresh read of the assignment, with undo by `reassignLicence`, evidence as today). No new
  Google endpoint, so `ArchitectureTest` is unchanged; `ActionRules` must accept these product ids.
- **REVIEW only** (Vault, Voice, Assured Controls): a REVIEW proposal with an Admin console link and the reason:
  Vault: "Vault may be what keeps this person's data under a retention rule or hold; check before removing it."
  Voice: "Removing Voice releases the phone number; move the number first if it is still needed."

**Archived inventory.** Home's domain profile and People show archived accounts with their Archived User SKU
("3 archived accounts on Business Standard – Archived User"), and Vault Former Employee seats. No finding.

**Settings and People.** The price-override list includes every add-on SKU found. A People row shows its add-on
chips.

## What is checked live, not by the stub

The e2e stub validates every parameter and product, so it is extended for all of the above, but it cannot prove
Google's names.

**Checked 2026-11-19** (APIs Explorer, owner's admin account, `admin.reports.usage.readonly` only, users/all on
2026-11-15): 200 for `gmail:timestamp_last_interaction,gmail:timestamp_last_imap,gmail:timestamp_last_pop,
gmail:timestamp_last_webmail`. Google answered `gmail:last_interaction_time` and `gmail:last_webmail_time` as
`datetimeValue`; no IMAP or POP row (nobody used them), so the aliases `gmail:last_imap_time` and
`gmail:last_pop_time` follow the confirmed pattern but are unproven. Google's reference for the method also says an
invalid parameter is ignored rather than failing the request; the guard stays as insurance.

**Still to check on the first live scan after deploy** (from the stored evidence):

1. What Licensing answers for a product the domain does not have (200 empty, 400 or 404).
2. That `agreedToTerms` and `changePasswordAtNextLogin` come back with the `fields` mask.

## Privacy

`docs/DATA-INVENTORY.md`, the privacy policy and the DPA annex list the new reads: three mail-access timestamps (no
content, no client name), two Directory booleans and the add-on licence assignments. Same retention as the data
they sit beside. Owner's delegation covers the wording; the change is factual.

## Not in this spec

Items 4 to 8 of the report and the should-haves follow in their own specs. The Archived User *action* (item 4) needs
`admin.directory.user`, which goes into the bundled verification request.
