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
- **Retention text has options.** It is written with bracketed `[OPTION: …]` passages until
  `docs/decisions/2026-09-27-scan-history-retention.md` is decided.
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
5. **Hosting provider and region**, and any other sub-processor. Nothing is deployed yet.
6. **Retention**: the three choices in the retention decision doc.
7. **Legal basis** for the administrator's own data, the **lead supervisory authority**, and
   whether a **DPO** is needed.
8. **Notice periods**, breach-notice hours and audit terms in the DPA.
9. **Product name**: the pages say `{{PRODUCT_NAME}}` throughout.

## What still has to happen after that

- A lawyer's review before publishing. It's cheap for a fixed-scope review of four short
  documents. Rule 7 says no legal spend before the first customer, so decide when.
- Publish them as static pages on the product domain, and link them from the app's footer and
  from `frontend/index.html`.
