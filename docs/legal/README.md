# Legal and support drafts

**Status: every placeholder filled on 2026-10-05, so the pages are served as final (no draft
banner, indexable).** Written 2026-09-27; still **not legal advice and not reviewed by a lawyer**.
The owner chose to fill the open choices with conservative defaults so Google's OAuth
verification can start; each default is listed in "Filled by default on 2026-10-05" below for a
lawyer to confirm. `LegalPagesApiTest` fails if any page becomes a draft again. The Google Workspace Marketplace requires a Terms of service URL, a Privacy policy
URL and a Support URL. These are drafts of those pages, plus a Data Processing Agreement. An EU
business customer needs one, because the app processes their employees' data on their behalf
(Art. 28 GDPR).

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
  these drafts go stale the same way the inventory does.
- **Nothing is invented.** Every business or legal choice is a `{{PLACEHOLDER}}`. Find them all
  with `grep -o '{{[^}]*' docs/legal/*.md | sort -u`.
- **Technical facts filled 2026-09-30, re-checked 2026-10-05** against the live Lightsail setup
  (`infra/lightsail/`, DATA-INVENTORY §2.1): an encrypted attached disk, daily snapshots kept 7
  days, and container logs in the journal for 30 days. They were first filled from
  `infra/aws/template.yaml`, the earlier, deleted ECS stack.
  no longer placeholders: hosting on AWS `eu-west-1` (Ireland); database encrypted at rest;
  backups kept 7 days (DPA §8 `{{BACKUP_RETENTION}}` and Annex 2
  `{{DATABASE_ENCRYPTION_AT_REST}}` are replaced); logs kept 30 days; the one cookie is
  `__Host-SESSION`; backups outlive deletion by up to 7 days, which the privacy policy §5 and DPA
  §8 now say. These were written for the template; **re-check them whenever the hosting changes,
  deployed.**
- **Retention text is final.** It follows `docs/decisions/2026-09-27-scan-history-retention.md`,
  which was decided and built on 2026-09-27.
- **Google Limited Use wording.** The privacy policy includes the standard Limited Use sentence
  that apps use to state they follow Google's User Data Policy. Google requires the policy to
  disclose how Google user data is accessed, used, stored and shared, and section 9 covers that.

## Filled by default on 2026-10-05 (a lawyer should confirm each)

Owner's decisions: contact, privacy and support email = `contact@workspaceradar.com` (the owner's
Gmail for a few hours on 2026-10-05, until Google Workspace existed); AI summaries
and change emails **off** at launch (their passages are deleted; restore them from git history
before turning either on); German law, courts of Erlangen. The rest are defaults the owner
allowed:

| Item | Filled with |
|---|---|
| Effective date | 5 October 2026 |
| Data protection officer | none named (sole trader; § 38 BDSG threshold not reached) |
| Contact-message retention | at most 12 months |
| Restore policy | after restoring a backup, re-delete everything deleted since it was taken |
| AWS contracting entity | Amazon Web Services EMEA SARL, Luxembourg (**check on an AWS invoice**; the CLI user can't read it) |
| Mailbox provider | Google Ireland Limited, **Google Workspace** (since 2026-10-05; `contact@` is an alias of `admin@workspaceradar.com`), under Google's Cloud Data Processing Addendum. Accept that addendum in the Admin console (Account → Account settings → Legal and compliance) |
| Other sub-processors | none |
| Organisational measures | only the operator has production access (personal credentials, SSH keys, SSH only from the operator's address) |
| Supervisory authority | BayLDA, Ansbach |
| Legal basis (admin sign-in identity) | Art. 6(1)(b) and (f) GDPR |
| Fees | free; 30 days' notice before charges, none without consent |
| Liability | standard German B2B clause (unlimited for intent, gross negligence, life/body/health, ProdHaftG, guarantees; essential obligations capped at foreseeable typical damage; only intent and gross negligence while free) |
| Notice periods | 30 days (terms changes, discontinuation, sub-processor changes, audits); DSAR answers within 30 days |
| Breach notice | within 48 hours, to the connecting administrator's email |
| Audit costs | each party its own; the Controller pays its auditor |
| VAT id | section removed from the Impressum (none known); add it back if one is issued |
| Support response time | two working days |

## What only you can fill in (original list; all filled as above)

1. **Operating entity**: fill it in **once, in `operator.properties`**. Each key fills the
   matching `{{KEY}}` on every page. Started as a **sole trader** (decided 2026-10-03), so there is
   no register court or number; a GmbH/UG later needs those, the company name and the managing
   director(s) on the Impressum.
   - **Filled:** `LEGAL_ENTITY_ADDRESS` (the home address for now; switching to a business
     address later is a one-line edit there).
   - **Still empty:** `LEGAL_ENTITY_NAME` (full first and last name), `CONTACT_EMAIL`,
     `PRIVACY_CONTACT_EMAIL`, `SUPPORT_EMAIL`.
   - **No phone number** on the Impressum (owner's decision, 2026-10-05). § 5 DDG asks for a
     second fast, direct way to reach you besides email. The EU Court of Justice (C-298/07, 2008)
     held that this need not be a phone: an online contact form is enough. **Open:** add a contact
     form before the site goes public, or have a lawyer confirm that email alone is acceptable.
     A form collects personal data, so the privacy policy would need a line about it.
   - **Impressum:** replace the `{{IF_VAT_ID: …}}` line with your VAT id, or delete that section
     if you have none.
2. **Contact addresses**: a privacy contact and a support address. The support address can be
   the same one; Rule 5 means email only, no calls.
3. **Governing law and courts**, and the matching **liability clause**. The draft deliberately
   leaves this empty rather than copying a US-style disclaimer that German law would not
   enforce.
4. **Fees**: free for now, or paid, and through which billing channel.
5. **AWS contracting entity** (`{{AWS_CONTRACTING_ENTITY}}`; hosting itself is settled: AWS,
   `eu-west-1`), and any other sub-processor (`{{ANY_OTHER_SUBPROCESSOR}}`, `{{OTHERS or none}}`),
   for example a support mailbox provider. GitHub is not one: it receives no customer data.
6. **Whether AI summaries and change emails are on at launch.** Both are **off at launch**
   unless you decide otherwise: off by default, and the AWS template grants the app neither
   permission yet. Every passage that describes one of them starts with a marker:
   `{{KEEP_IF_AI_SUMMARY_ENABLED_AT_LAUNCH}}` or `{{KEEP_IF_CHANGE_EMAILS_ENABLED_AT_LAUNCH}}`.
   For a feature that stays off, delete each marked row, paragraph or bullet; for one you turn
   on, delete only the marker. Marked today: privacy policy §4 (change-email row and paragraph),
   §6 (Bedrock and SES rows), §9 (AI summary paragraph); DPA Annex 1 (change-email row), Annex 2
   (AI summary bullet), Annex 3 (Bedrock and SES rows). Find them with
   `grep -n 'KEEP_IF_' docs/legal/*.md`.
7. **Restore policy** (`{{RESTORE_POLICY}}`, privacy policy §5): what you commit to if a backup
   is ever restored after deletions. Also decide who may read logs and restore backups (DPA
   Annex 2).
8. **Legal basis** for the administrator's own data, the **lead supervisory authority**, and
   whether a **DPO** is needed.
9. **Notice periods**, breach-notice hours and audit terms in the DPA.
10. **Product name**: the pages say `{{PRODUCT_NAME}}` throughout.

## The contact form (added 2026-10-05)

`/contact` replaces a phone number on the Impressum (§ 5 DDG second contact channel; CJEU C-298/07).
Messages are **not stored** by the app. Each one is forwarded via Amazon SES (eu-west-1) to the
operator's mailbox, set by the deploy setting `CONTACT_FORWARD_TO`, never committed. The visitor's IP
address is held in memory for at most an hour for rate limiting. Before publishing, decide:

- **Decided 2026-10-05: the mailbox moves to Google Workspace** on `workspaceradar.com` (paid, with
  Google's Data Processing Addendum), set up later by the owner. Until then, keep the form off or
  accept the gap below. Once it exists:
  - point `CONTACT_FORWARD_TO` at its address;
  - fill `{{CONTACT_MAILBOX_PROVIDER}}` (Google Ireland Limited, Google Workspace) and
    `{{MAILBOX_LOCATION}}` in privacy policy §6, and note that Google is a processor under its
    DPA.
- **Background: the mailbox provider (`{{CONTACT_MAILBOX_PROVIDER}}`, `{{MAILBOX_LOCATION}}`).** The owner asked
  for forwarding to a **free Gmail account**. Free Gmail comes with **no Art. 28 GDPR data processing
  agreement** (Google offers one only with paid Google Workspace), and German data protection
  authorities tend to view processing other people's data in a consumer mailbox critically. Options:
  a business mailbox with a DPA (Google Workspace, or an EU provider), then change
  `CONTACT_FORWARD_TO`; or keep Gmail and have a lawyer confirm it is acceptable. Either way, name the
  provider and its data location in privacy policy §6.
- **How long contact messages stay in the mailbox (`{{CONTACT_MESSAGE_RETENTION}}`).**
- **The legal basis** stated in privacy policy §4 (Art. 6(1)(f), and (b) for pre-contract
  questions): a lawyer should confirm it.

## Legal choices a lawyer must confirm (pre-launch audit, 2026-10-02)

The audit found places where the drafts were inconsistent or incomplete. Where the fix was a
legal choice, the most conservative consistent text was written. A lawyer must confirm each:

1. **Controller split for administrators.** Privacy policy §2 and DPA Annex 1 now agree: the
   administrator's **sign-in identity** (the sign-in email, held in the session and as the
   connecting administrator in `oauth_credential`) is ours as controller; everything else about
   administrators (their directory and usage data as users of the domain, who declared a price,
   who receives change emails) is processed for the customer under the DPA. Confirm the split,
   and the legal basis for the controller part (`{{LEGAL_BASIS}}`).
2. **International transfers (DPA §10).** Says data is stored in Ireland, names the AWS DPA's
   Standard Contractual Clauses and Amazon.com, Inc.'s EU-US Data Privacy Framework
   certification as covering any transfer arising from AWS's US parent, and adds Art. 28(3)(a)'s
   "including with regard to transfers" to DPA §2. Confirm against the AWS DPA actually signed
   (`{{AWS_CONTRACTING_ENTITY}}`) and AWS's current DPF listing.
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
   operator step in the infra runbook, not code; it is only true if the runbook is followed,
   and the runbook must cover database replacement as well as stack deletion.
6. **Logs (privacy policy §4, DPA §8 and Annex 1).** Now say logs are "not designed to" contain
   personal data, rather than promising they never do: some failures other than a failed scan
   still log an exception message and stack trace.

## What still has to happen after that

- A lawyer's review before publishing. It's cheap for a fixed-scope review of four short
  documents. Rule 7 says no legal spend before the first customer, so decide when.
- ~~Publish them as static pages and link them from the app.~~ **Built 2026-10-02.** The app
  serves these files itself, at `/privacy`, `/terms`, `/support` and `/dpa` (`LegalController`).
  This directory is the only copy: edit a file here, and the next build serves it. The Connect
  screen, the signed-in app and the static `frontend/index.html` all link Privacy, Terms and
  Support.
  - **While any `{{PLACEHOLDER}}` is left, a page is served as a draft.** It shows a "Draft, not
    yet in force" banner and a `noindex` tag, and the app logs a warning at startup naming each
    unfilled placeholder. The banner and the tag go away by themselves once the last one is
    filled. Google will not verify the app against a draft.
  - The authoring comment at the top of each file is never served. Raw HTML in a file is shown
    as text, not run.
  - The URL placeholders are filled in: `/privacy`, `/terms`, `/dpa`. `{{PRICING_URL}}` is
    left, because no pricing page exists.
