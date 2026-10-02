# Legal and support drafts

**Status: DRAFTS, written 2026-09-27. Not legal advice, not reviewed by a lawyer, not
published.** The Google Workspace Marketplace requires a Terms of service URL, a Privacy policy
URL and a Support URL. These are drafts of those pages, plus a Data Processing Agreement. An EU
business customer needs one, because the app processes their employees' data on their behalf
(Art. 28 GDPR).

| File | Marketplace field |
|---|---|
| `privacy-policy.md` | Privacy policy URL (also checked in Google's OAuth verification) |
| `terms-of-service.md` | Terms of service URL |
| `support.md` | Support URL |
| `data-processing-agreement.md` | Not a listing field; linked from the privacy policy and terms |

## How they were written

- **Facts come from the code.** Every claim about what is read, stored, kept or shared comes
  from `docs/DATA-INVENTORY.md`, which is itself traced to the code. When the code changes,
  these drafts go stale the same way the inventory does.
- **Nothing is invented.** Every business or legal choice is a `{{PLACEHOLDER}}`. Find them all
  with `grep -o '{{[^}]*' docs/legal/*.md | sort -u`.
- **Technical facts filled 2026-09-30** from `infra/aws/template.yaml` (via DATA-INVENTORY §2.1),
  no longer placeholders: hosting on AWS `eu-west-1` (Ireland); database encrypted at rest;
  backups kept 7 days (DPA §8 `{{BACKUP_RETENTION}}` and Annex 2
  `{{DATABASE_ENCRYPTION_AT_REST}}` are replaced); logs kept 30 days; the one cookie is
  `__Host-SESSION`; backups outlive deletion by up to 7 days, which the privacy policy §5 and DPA
  §8 now say. These describe the template; **re-check them once the stack is actually
  deployed.**
- **Retention text is final.** It follows `docs/decisions/2026-09-27-scan-history-retention.md`,
  which was decided and built on 2026-09-27.
- **Google Limited Use wording.** The privacy policy includes the standard Limited Use sentence
  that apps use to state they follow Google's User Data Policy. Google requires the policy to
  disclose how Google user data is accessed, used, stored and shared, and section 9 covers that.

## What only you can fill in

1. **Operating entity**: legal name, address, register and number, VAT id, and imprint details
   if you operate from Germany.
2. **Contact addresses**: a privacy contact and a support address. The support address can be
   the same one; Rule 5 means email only, no calls.
3. **Governing law and courts**, and the matching **liability clause**. The draft deliberately
   leaves this empty rather than copying a US-style disclaimer that German law would not
   enforce.
4. **Fees**: free for now, or paid, and through which billing channel.
5. **AWS contracting entity** (`{{AWS_CONTRACTING_ENTITY}}`; hosting itself is settled: AWS,
   `eu-west-1`), and any other sub-processor (`{{ANY_OTHER_SUBPROCESSOR}}`, `{{OTHERS or none}}`),
   for example a support mailbox provider. GitHub is not one: it receives no customer data.
6. **Whether AI summaries and change emails are on at launch.** Keep or delete the Bedrock and
   SES rows marked `{{KEEP_IF_…_ENABLED_AT_LAUNCH}}` in the privacy policy §6 and DPA Annex 3.
   Both are off by default, and the AWS template grants the app neither permission yet.
7. **Restore policy** (`{{RESTORE_POLICY}}`, privacy policy §5): what you commit to if a backup
   is ever restored after deletions. Also decide who may read logs and restore backups (DPA
   Annex 2).
8. **Legal basis** for the administrator's own data, the **lead supervisory authority**, and
   whether a **DPO** is needed.
9. **Notice periods**, breach-notice hours and audit terms in the DPA.
10. **Product name**: the pages say `{{PRODUCT_NAME}}` throughout.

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
