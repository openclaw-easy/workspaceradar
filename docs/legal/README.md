# Legal and support pages

**Status: final since 2026-10-05 and served live** at https://workspaceradar.com (no draft
banner, indexable). Written 2026-09-27; still **not legal advice and not reviewed by a lawyer**.
The owner filled the open choices with conservative defaults so Google's OAuth verification can
start; each is listed in "Filled by default on 2026-10-05" below.
`LegalPagesApiTest` fails if any page becomes a draft again. The Google Workspace Marketplace
requires a Terms of service URL, a Privacy policy URL and a Support URL; these are those pages,
plus a Data Processing Agreement, which an EU business customer needs because the app processes
their employees' data on their behalf (Art. 28 GDPR), and the Impressum.

| File | Marketplace field |
|---|---|
| `privacy-policy.md` | Privacy policy URL (also checked in Google's OAuth verification) |
| `terms-of-service.md` | Terms of service URL |
| `support.md` | Support URL |
| `data-processing-agreement.md` | Not a listing field; linked from the privacy policy and terms |
| `impressum.md` | Not a listing field. Required by German law (§ 5 DDG) for a business website; served at `/impressum` |
| `operator.properties` | Not a page. The operator details every page shares (name, address, contacts), written once |

## How they were written

- **Facts come from the code.** Every claim about what is read, stored, kept or shared comes
  from `docs/DATA-INVENTORY.md`, which is itself traced to the code. When the code changes,
  these pages go stale the same way the inventory does, and they are live: fix the page in the
  same change.
- **Operator details are written once**, in `operator.properties`: each key fills the matching
  `{{KEY}}` on every page. The business is a **sole trader** (decided 2026-10-03), so there is no
  register court or number; a GmbH/UG later needs those, the company name and the managing
  director(s) on the Impressum, and a business address is a one-line edit there. The Impressum
  has no VAT section (none known); add it back if one is issued.
- **Hosting facts** were re-checked 2026-10-05 against the live Lightsail setup
  (`infra/lightsail/`, DATA-INVENTORY §2.1): AWS `eu-west-1` (Ireland), the database on an
  encrypted attached disk with no public port, daily snapshots kept 7 days, container logs in
  the journal for 30 days, two cookies (`__Host-SESSION` and the marker `wr_app`), and backups that outlive deletion by up
  to 7 days (privacy policy §5, DPA §8). Re-check them whenever the hosting changes.
- **Retention text** follows `docs/decisions/2026-09-27-scan-history-retention.md`, decided and
  built on 2026-09-27.
- **Analytics text** (privacy policy §6 and §7, DPA Annex 2) was added 2026-10-05 for the
  server-side GA4 funnel events and the start-page consent banner, and re-checked 2026-10-06
  against the later changes (landing-only CSP, scheduled rescans not counted, the Connect
  button's referrer origin and `utm_source`, which the server reduces to a bucket and never
  sends on). What Google receives did not change.
- **Google Limited Use wording.** The privacy policy includes the standard Limited Use sentence
  that apps use to state they follow Google's User Data Policy. Google requires the policy to
  disclose how Google user data is accessed, used, stored and shared, and section 9 covers that.
- **Features off at launch are not described**, with one exception. AI summaries (Bedrock) are
  off (`AI_ENABLED`) and the passage about them was deleted. Restore it from git history (before
  2026-10-05, marked `KEEP_IF_AI_SUMMARY_ENABLED_AT_LAUNCH`) and announce the sub-processor 30
  days ahead (DPA §5) before turning it on. The change emails (`DIGEST_ENABLED`) were deleted
  from the code on 2026-10-28; their passage (`KEEP_IF_CHANGE_EMAILS_ENABLED_AT_LAUNCH`) stays
  deleted.
- **The exception: the agent (step 1, 2026-10-28) is described before it is switched on**
  (`AGENT_ENABLED=false`). Privacy policy §3 (licensing paragraph), §4 ("The agent's records and
  emails") and §6 (the SES row), and terms §1 and §4, were written with the code, because the
  agent reshapes the product and its emails reach people. Each passage says "when the agent is
  switched on" where that matters, and the read-only claims said "today the app only reads" until 2026-10-31.
  Facts from DATA-INVENTORY §2–§4. **Was open:** the DPA (Annex 1's categories and Annex 2's SES
  use) did not list the agent's records. **Done 2026-10-31**, the evening the agent went live
  (the owner delegated the call): Annex 1 lists the findings, proposals and rules, the action
  evidence and the agent's emails; Annex 2 states the change-only-on-approval measure; Annex 3
  names Amazon SES as a service of the existing AWS sub-processor, so no new sub-processor is
  announced under DPA §5. Terms §4 lists approved actions among the paid features (the code gated
  them as paid from the start, so this states existing behaviour rather than a new charge).
- **2026-11-21: Google's alerts, the groups audit, phones and tablets, and data transfers (merged at master 2918125e, deployed
  2026-11-22; all four flags off globally, the owner's tenant in each preview list).** One combined revision line on the privacy
  policy and the DPA, dated 2026-11-21 (written with the code; the pages went live with the 2026-11-22 deploy).
  - **Google's alerts** (V51): privacy §3 a row for `apps.alerts`, asked only from Security (Google calls it "see and delete"; the
    app only lists) with what is kept, and the raw-response sentence; DPA Annex 1 the same, Annex 2's data minimisation names it.
    New data: per alert its type, source, time, status and severity, never its details, assignee or a person.
  - **The groups audit** (V52): privacy §3 rows for `admin.directory.group.readonly` and `apps.groups.settings` (Google's "view and
    manage"; the app only reads), §4 a stored row and the raw-response sentence; DPA Annex 1 the same. New data: each group's
    address, name, six settings, member, owner and outside-member counts and up to five outside domains; never a member's address.
  - **Phones and tablets** (V53): privacy §3 a row for `admin.directory.device.mobile.readonly`, asked only from Security, §4 a stored
    row and the raw-response sentence; DPA Annex 1 the same rows, Annex 2's data minimisation names the read and that no device is
    ever acted on. New data: a user's phones and tablets (type, model, system, status, last sync, compromised and encryption
    status; never a device identifier).
  - **Data transfers** (V54): privacy §3 a paragraph for `admin.datatransfer`, asked only when an administrator approves the first
    transfer; DPA §1 (nature) and Annex 1 (the action evidence and the transfer record). The fourth Google write; it cannot be undone.
  - Facts from DATA-INVENTORY V51 to V54. Written within the owner's delegation; no lawyer review (owner's decision).
- **2026-11-22: DPA Annex 2 (final review M-5).** Annex 2's data minimisation named only three of the five new permissions; it now
  also names the two groups permissions and the data transfer permission, as Annex 1 and the privacy policy already did. A new
  revision line and "last updated 22 November 2026" on the DPA only (`LegalController`'s `/dpa` date with it, for the sitemap):
  the annex's text changed, though no permission, data category or processing did. The privacy policy is unchanged.
- **2026-11-21: the daily admin-log read (branch `admin-poll-2026-11`, not deployed, off).** Privacy §3 (the audit permission's
  purpose), §4 (the access-token, admin-log and raw-response rows, the agent's emails and the weekly-rescans paragraph), DPA Annex 1
  (the admin-log and raw-response rows) and the support page's "stop the weekly scan" answer name the daily read of the same admin
  and sign-in log events between weekly rescans, the opt-in same-day security alert email (counts only) and the day an alert
  counted an event. No new permission, no new data category. Facts from DATA-INVENTORY V50; dated 2026-11-21 (re-date if it ships
  later). Written within the owner's delegation; no lawyer review (owner's decision).
- **2026-11-20: the settings check (branch `settings-audit-2026-11`, not deployed).** Privacy §3 gains a second table for
  the three read-only permissions asked only when an administrator opens the settings check on Security
  (`cloud-identity.policies.readonly`, `admin.directory.orgunit.readonly`, `admin.directory.rolemanagement.readonly`); §4 a row
  for what a scan keeps of them (the four V45 tables, 12 months per scan, the two newest kept) and the raw responses' contents
  (30 days); the admin log's "never role names" now says it is about the admin log, since role names are kept for the settings
  check. DPA Annex 1 the same row and raw-response clause, Annex 2's data minimisation names the three. Facts from
  DATA-INVENTORY §1 to §3 and §5, checked against `HttpGoogleWorkspaceClient`, `SecurityReadStage` and V45. Factual, under the
  owner's delegation (spec 2026-11-20 §7.4); no lawyer review (owner's decision). They describe reads that run only while
  `SECURITY_READS_ENABLED` (or the preview list) is on for a domain; Google's verification reads the privacy policy before it
  approves, so the pages ship with the request, not after it. **Suspension copy stays out** (2026-11-03 entry below): the archive
  action was dropped (ruling 513), so `admin.directory.user` is not in this request; it comes back as that entry says.
- **2026-11-05: two new facts, owner's approval.** Privacy §3 and DPA Annex 1 name the super administrator flag and, for suspended accounts that still hold a licence, one storage figure per account (`seat_leaver_storage`, read per account). Word for word as the owner approved. The terms are unchanged.
- **2026-11-03: suspension comes out of the copy while it is off.** Privacy §3 loses the
  `admin.directory.user` row; terms §1 and §4, the support answer and the DPA (nature, Annex 1,
  Annex 2) no longer say the app suspends users. It narrows what the app does, and it goes back when
  `AGENT_SUSPENSIONS_ENABLED` does, after a separate Google review of that scope (none planned at present, owner's decision 2026-11-05).
- **2026-10-31 (agent step 2): the read-only claims became the approval promise.** Privacy §3
  (licensing paragraph; the `admin.directory.user` write-scope row, requested only on the first
  approved suspension; the sentence that the agent carries out a proposal only on approval) and §4
  (the `action_evidence` row, 365 days, `RetentionScheduler.pruneOldActions`), terms §1, the
  support answer on "manage" licences and the DPA's data-minimisation line now say: a licence is
  released, or a user suspended or unsuspended, only when an administrator approves that specific
  change; every change is logged with Google's response. The wording is true with
  `AGENT_ACTIONS_ENABLED` off and on. Not lawyer-reviewed (STATUS §2). DPA Annex 1 and 2 list
  the action records since 2026-10-31 (bullet above).
- **2026-11-02 (review): the pages caught up with the code.** DPA §1 and §2 state the approved
  changes. Privacy §6 and the support page count the approved changes among the times the app
  contacts Google. Privacy §4 says weekly rescans are paid. Privacy §7 names `wr_app`. Privacy §8 and
  DPA Annex 2 name the deployment job's SSH. The Connect screen and `index.html` list every usage,
  directory and audit fact privacy §3 lists. **New behaviour, written with the code
  (`scan/AbandonWarning.kt`, `RetentionScheduler`):** one email to the connecting administrator 30
  days before the deletion for inactivity, and no such deletion while a paid subscription runs.
- **2026-11-03: checked again against the merged fixes (ruling 79).** Terms §4 and privacy §5: an
  overdue subscription ends at once on disconnect. Privacy §4 and DPA Annex 1: what the action
  evidence and the raw responses hold, with administrator status. The support page says an approval
  still waiting can be withdrawn.

## Filled by default on 2026-10-05 (not lawyer-reviewed; no review is planned, owner decision 2026-10-31)

Owner's decisions: operator Max Mustermann, sole trader, home address in Erlangen; contact, privacy
and support email `contact@workspaceradar.com`; no phone number (the contact form is the § 5 DDG
second channel, below); AI summaries **off** at launch (`AI_ENABLED`); the agent built 2026-10-28 and
**off** behind `AGENT_ENABLED` (its emails, and so its use of SES, start only when it is switched on);
the change email no longer exists (deleted 2026-10-28, replaced by the agent's routines); German law, courts of
Erlangen. The rest are defaults the owner allowed:

| Item | Filled with |
|---|---|
| Effective date | 5 October 2026; terms §4, §7, §8 and privacy §4–§6 revised for billing on 10 October 2026 (corrected to the deploy date in Task 14) |
| Data protection officer | none named (sole trader; § 38 BDSG threshold not reached) |
| Contact-message retention | at most 12 months |
| Restore policy | after restoring a backup, re-delete everything deleted since it was taken |
| AWS contracting entity | Amazon Web Services EMEA SARL, Luxembourg (**check on an AWS invoice**; the CLI user can't read it) |
| Mailbox provider | Google Ireland Limited, **Google Workspace** (`contact@` is an alias of `admin@workspaceradar.com`), under Google's Cloud Data Processing Addendum. Accept that addendum in the Admin console (Account → Account settings → Legal and compliance) |
| Other sub-processors | none. GitHub is not named: it receives no customer data, but its deploy key can reach production (DATA-INVENTORY §4, §5) |
| Organisational measures | only the operator has production access (personal credentials, SSH keys, SSH only from the operator's address; a deploy opens SSH to GitHub's runner for its duration) |
| Supervisory authority | BayLDA, Ansbach |
| Legal basis (admin sign-in identity) | Art. 6(1)(b) and (f) GDPR |
| Fees | one full scan every 30 days free; WorkspaceRadar Paid €5/€15 a month (€50/€150 a year) per domain by size (25 licensed users), sold through Stripe Managed Payments with Link, Stripe's checkout service, as merchant of record; charges no earlier than BILLING_CHARGES_FROM, shown in the app 30 days ahead |
| Liability | standard German B2B clause (unlimited for intent, gross negligence, life/body/health, ProdHaftG, guarantees; essential obligations capped at foreseeable typical damage; only intent and gross negligence on the free plan) |
| Notice periods | 30 days (terms changes, discontinuation, sub-processor changes, audits); DSAR answers within 30 days |
| Breach notice | within 48 hours, to the connecting administrator's email |
| Audit costs | each party its own; the Controller pays its auditor |
| VAT id | section removed from the Impressum (none known); add it back if one is issued |
| Support response time | two working days |
| The agent's emails (2026-10-28) | off until an administrator switches a routine on, to their own sign-in address; one sample briefing to the connecting administrator after their first scan, naming nobody, with an unsubscribe link (a legitimate-interest call); unsubscribe switches every routine for that address off |
| Names in the agent's emails (2026-10-28) | **off by default**; an administrator may switch them on in Settings, recorded with who and when |
| The agent's records (2026-10-28) | findings kept 12 months after they resolve, decided proposals 12 months after the decision, an email's text 30 days and its record 12 months, rules until deleted; every proposal decided by the customer, none carried out in step 1 |
| Sessions (2026-10-28) | stored in the database (no longer in memory), still at most 12 hours after sign-in |
| The warning before deletion for inactivity (2026-11-02) | to the connecting administrator's sign-in address, on the controller side (privacy §2), under Art. 6(1)(b) and (f); no unsubscribe link, since it is a one-off notice about the service |
| The `wr_app` cookie (2026-11-02) | described as strictly necessary with the session cookie, no consent asked: it holds no identifier, exists only for signed-in browsers and only decides whether the start page's text is shown |

## The contact form (built 2026-10-05, not live)

`/contact` replaces a phone number on the Impressum (§ 5 DDG second contact channel; CJEU
C-298/07, 2008: an online form is enough). The Impressum, support page and privacy policy §4 and
§6 already describe it. Messages are **not stored** by the app: each is forwarded via Amazon SES
(eu-west-1) to the operator's mailbox (`CONTACT_FORWARD_TO`, a deploy setting, never committed),
and the visitor's IP address is held in memory for at most an hour for rate limiting.

**Open: it is off** (`CONTACT_ENABLED=false`): the page renders, but a message is refused as
unavailable. Turning it on needs a verified SES sender identity in eu-west-1 and a scoped access
key in `.env`. Both exist since 2026-10-31 (the agent's SES domain identity and the send-only key
of `workspaceradar-agent`; `infra/lightsail/README.md`), so what is left is `CONTACT_ENABLED=true`
and `CONTACT_FORWARD_TO`. Until then, email is the only working contact channel, so § 5 DDG's
second channel rests on a form that does not send.

The legal basis stated in privacy policy §4 is Art. 6(1)(f), and (b) for pre-contract questions.

## Legal choices made in the pre-launch audit (2026-10-02)

The audit found places where the drafts were inconsistent or incomplete. Where the fix was a
legal choice, the most conservative consistent text was written:

1. **Controller split for administrators.** Privacy policy §2 and DPA Annex 1 now agree: the
   administrator's **sign-in identity** (the sign-in email, held in the session and as the
   connecting administrator in `oauth_credential`) is ours as controller; everything else about
   administrators (their directory and usage data as users of the domain, who declared a price,
   who receives the agent's emails, who decided one of its proposals) is processed for the customer under the DPA. Confirm the split,
   and the legal basis for the controller part (filled as Art. 6(1)(b) and (f)).
2. **International transfers (DPA §10).** Says data is stored in Ireland, names the AWS DPA's
   Standard Contractual Clauses and Amazon.com, Inc.'s EU-US Data Privacy Framework
   certification as covering any transfer arising from AWS's US parent, and adds Art. 28(3)(a)'s
   "including with regard to transfers" to DPA §2. Confirm against the AWS DPA actually signed
   (filled as Amazon Web Services EMEA SARL) and AWS's current DPF listing.
3. **Return of data (DPA §8, Art. 28(3)(g)).** "Deletion or return at the Controller's choice",
   where return is the CSV export of scan results (`api/ExportController.kt`) the Controller
   downloads itself before disconnecting. Raw responses and history are not in it. Confirm that
   satisfies "return".
4. **Customer's duties to employees (Terms §3).** The customer must inform its users
   (Art. 13/14 GDPR) and obtain any works-council or employee-representative agreement, with
   §87(1) No. 6 BetrVG as the German example. Confirm the wording, and whether the terms should
   also offer an information template.
5. **Final snapshot (privacy policy §5, DPA §8 and Annex 1).** Promises any final snapshot
   (taken if the database is deleted or replaced) is deleted within 7 days. This is a manual
   operator step in the runbook (`infra/lightsail/README.md`), not code; it is only true if the
   runbook is followed. The ECS stack's final RDS snapshot was deleted on 2026-10-05.
6. **Logs (privacy policy §4, DPA §8 and Annex 1).** Now say logs are "not designed to" contain
   personal data, rather than promising they never do: some failures other than a failed scan
   still log an exception message and stack trace.

## How the pages are served

- The app serves these files itself (`LegalController`), at `/privacy`, `/terms`, `/support`,
  `/dpa` and `/impressum`. This directory is the only copy: edit a file here, and the next build
  and deploy serve it. The Connect screen, the signed-in app and the static
  `frontend/index.html` all link Privacy, Terms and Support.
- **If any `{{PLACEHOLDER}}` is left, a page is served as a draft**: a "Draft, not yet in force"
  banner, a `noindex` tag, and a startup warning naming each unfilled placeholder. None is left
  today; `grep -o '{{[^}]*' docs/legal/*.md | sort -u` lists only the `operator.properties`
  keys (and words inside the authoring comments).
- The authoring comment at the top of each file is never served. Raw HTML in a file is shown
  as text, not run.

## Still to do

- The contact form (above).
