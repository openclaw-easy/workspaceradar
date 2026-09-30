# Data inventory: what this product stores, where, for how long, and why

This is the **factual input for a privacy policy**, derived from the code and the schema. It is
**not** a privacy policy. A privacy policy also needs the operating entity, a contact address,
a legal basis for each purpose and governing law. Those are business and legal decisions, and
none of them is made here.

Every row below points at the code or migration that makes it true. If you change one of those
files, this document is out of date until you update it. A privacy policy built on a stale
inventory makes claims that are no longer true, which is Rule 9 applied to legal text.

*Derived 2026-09-24 from `backend/src/main/resources/db/migration/` and the classes named below. Updated 2026-09-26 for the growth features (migrations V2–V4), which were merged into `master` on 2026-09-27; a `growth-features` mention below is now on `master`. The privacy policy, terms, support and DPA drafts built from this inventory are in `docs/legal/`.*

---

## 1. What we ask Google for

Requested in `auth/OAuthScopes.kt`. None is a restricted *content* scope (Gmail, Drive,
Calendar), which `ArchitectureTest` enforces at build time. The original six are sensitive-tier.
**`admin.reports.audit.readonly` (added with the growth features) is very likely sensitive, but
this is not confirmed.** Google's list of restricted scopes, checked 2026-09-27
(support.google.com/cloud/answer/13464325), contains no `admin.*` scope. The GCP console's scope
picker is the final word, so check it there before launch.

| Scope | What it lets us read | Read-only? |
|---|---|---|
| `admin.directory.user.readonly` | The user list: email, org unit, suspension, creation and last sign-in time | **Yes** |
| `admin.reports.usage.readonly` | Per-user usage reports: when each app was last used; and, for the Security screen, account facts (2-step verification, admin role count, third-party app count, password strength and length compliance, less secure app access) | **Yes** |
| `admin.reports.audit.readonly` | The Gemini-in-Workspace-apps activity log: **when** each person used Gemini (event count, latest time). Never prompts or content. Only requested for a scan when someone holds a Gemini add-on. | **Yes** |
| `apps.licensing` | Which licence (SKU) each user holds | **No. Google offers no read-only licensing scope.** Documented by Google as "read/write". |
| `openid`, `email`, `profile` | The signing-in admin's identity | n/a |

**About `apps.licensing`.** The permission Google shows is "view and manage", but the product
never uses the manage half. `google/HttpGoogleWorkspaceClient.kt` only issues `GET` requests, and
`ArchitectureTest` ("no source performs a mutating HTTP call to a Google host") fails the build
if any source file pairs a mutating HTTP call with a Google host. The Connect screen says this
before the admin reaches Google's consent screen.

**Never requested:** the contents of Gmail, Drive, Calendar or any other user content.

---

## 2. What we store

Postgres. Every tenant-scoped table cascades on `tenant` deletion (`on delete cascade`).

| Table | Personal data in it | Why |
|---|---|---|
| `tenant` | Google customer id, primary domain; the admin's declared plan and renewal date; whether weekly monitoring is on (`growth-features`) | Identify the connected Workspace domain |
| `oauth_credential` | **Signing-in admin's email**; **refresh token, encrypted at rest (AES-GCM, `auth/TokenCipher.kt`; bound to its tenant as associated data, with a key id so the key can be rotated)**; granted scopes | Scan the domain again without a new sign-in, including the **weekly monitoring rescan** (on by default; the admin turns it off on the History screen, `tenant.monitoring_enabled`) |
| `seat` | **Every user's** Google id, **email**, org unit, suspended/archived flags, account creation time, **last sign-in time** | The roster being judged |
| `seat_licence` | Which SKU each user held, per scan | Price each seat |
| `seat_activity` | Per user, per sampled date, per signal: **when they last used that app** | The dormancy evidence (Rule 2) |
| `dormancy_verdict` | Per user: the verdict, days inactive, and the signal that decided it | The result |
| `savings_line` | Per dormant user: the cost of their licence | The savings figure |
| `scan_evidence` | **Raw Google API responses**, which contain everything above for every user in them | Rule 9: a figure traceable to the responses that produced it |
| `ai_scan` | None. Whether the AI add-on listing and activity log were read, and the window | Show "could not check" as unknown, never as "none" |
| `ai_seat` | Per Gemini add-on holder (keyed to `seat`): the add-on SKU, the verdict, **Gemini event count and last-used time**, and when our scans first saw them hold the add-on | The AI seat view. Only counts and a timestamp are kept from the activity log; the per-event records are not stored outside `scan_evidence` |
| `hygiene_scan` | None. Whether the account report was read, and its date | Show "could not check" as unknown |
| `seat_hygiene` | Per user: **2-step verification status, admin role count, third-party app count, Google's password strength and length labels, less secure app access**, and whether the account was suspended or archived at the scan | The Security screen. Never a password, only Google's label about it |
| `tenant_sku_price_override` | The price an admin declared, and **who declared it (their email)** | Price correction, with attribution |
| `sku_price` | None. Public list prices only. | Estimated pricing |
| `scan_brief` | None. Aggregate facts and wording for the dashboard brief; deleted with its scan | The AI-or-template weekly summary (`docs/superpowers/specs/2026-09-27-ai-insights-phase1-design.md`) |
| `brief_ai_attempt` | Tenant id and timestamp only; kept 2 days | The per-tenant daily cap on AI generations |
| `tenant.digest_recipient` | **The email of the admin who switched change emails on**, and when (`digest_opted_in_at`). Null unless they did | Where change emails go (`docs/superpowers/specs/2026-09-28-change-digest-email-design.md`). Off by default; cleared by the switch or the email's unsubscribe link |
| `digest_outbox` | **The recipient's email**, and aggregate counts and money for one scan's change. Never a seat's name or email | The queued change email and whether it was delivered |

The server-side session holds these values (`auth/OAuthController.kt`): a random OAuth `state`
and a PKCE code verifier, held only between the redirect to Google and the callback, which removes
both, to reject forged callbacks and stolen authorization codes; and afterwards the tenant id,
**the signed-in admin's email**, which a price override is attributed to, and the sign-in time. A
session ends 12 hours after sign-in however active it is (`api/SessionSupport.kt`), and no API
request creates one. `POST /api/v1/session/logout` discards the session and nothing else. Its
cookie is `__Host-SESSION`, `HttpOnly`, `Secure` and `SameSite=Lax` (`application.yml`; Lax
because Strict would drop the cookie on the redirect back from Google and refuse every sign-in).
API responses carry `Cache-Control: no-store`, so no seat list, CSV or PDF is kept in a browser
cache.

A connect we refuse (a partial grant, a personal account, not a super administrator) revokes
the grant Google just issued, and a grant replaced by another admin's is revoked too, so no
authorisation stays behind at Google that we no longer hold.

---

## 3. How long we keep it

| Data | Kept for | Where that is enforced |
|---|---|---|
| `scan_evidence` (raw responses) | **30 days**, or until disconnect, whichever is sooner | `scan/RetentionScheduler.kt`, `RETENTION = 30 days` |
| A scan and everything it stored (`seat_licence`, `seat_activity`, `dormancy_verdict`, `savings_line`, `ai_*`, `*hygiene*`) | **12 months.** Each tenant's two latest COMPLETE scans, its newest scan and any scan in flight are kept however old | `RetentionScheduler.pruneExpiredHistory`, `ScanJobRepository.pruneHistory`, `HISTORY_RETENTION = 365 days` |
| `seat` (a person's email, org unit, last sign-in) | Until no kept scan refers to them **and** no scan has seen them for 12 months | `SeatRepository.pruneUnreferenced` |
| Everything else in §2 | **Until the admin disconnects, or 12 months after an admin last opened the app** | `auth/DisconnectService.kt`; `RetentionScheduler.disconnectAbandonedTenants`, `ABANDONED_AFTER = 365 days` |
| `scan_brief` | Deleted with its scan (12 months, or sooner on disconnect) | `V12__scan_brief.sql` foreign key `on delete cascade` to `scan_job` |
| `brief_ai_attempt` | **2 days** | `RetentionScheduler.kt`, `briefs.pruneAttempts(now - 2 days)` |
| `digest_outbox` | **30 days**, or sooner with its scan or on disconnect | `DigestSender.sweep`, `PRUNE_AFTER = 30 days`; `V13__change_digest.sql` foreign key `on delete cascade` to `scan_job` |

**Disconnect** (Settings → *Disconnect this domain…*, `DELETE /api/v1/tenant`, added 2026-09-24)
first revokes our Google grant, then deletes the `tenant` row. Every tenant-scoped table cascades
from it. `DisconnectTest` doesn't rely on the cascade declarations: it asks the database for
every table with a `tenant_id` column and checks each one is empty afterwards. A table added
later without a cascade fails that test.

A failed revoke doesn't stop the deletion. The admin is told to remove the app's access in their
Admin console themselves, because Google didn't confirm it.

**Automatic deletion of abandoned domains (since 2026-09-27).** `tenant.last_admin_seen_at` is set
on every `GET /api/v1/session`, which every app load and sign-in makes. After 90 days without
one, weekly monitoring pauses (`MonitoringScheduler`, `monitoring.idle-pause`) and resumes on
the next visit. After 12 months the domain is disconnected through the same `DisconnectService`
the admin's own button uses. There is no warning beforehand, because no contact address is
collected (Rule 4).

---

## 4. Who it goes to

- **Google.** Only the read calls in §1, made with the tenant's own OAuth token.
- **Amazon Bedrock, in `eu-west-1`** (AI insights Phase 1). It receives aggregate figures only —
  counts, sums, dates, plan type — and never a name, email, Google id or org unit, which
  `BriefPromptPrivacyTest` enforces at build time. Bedrock doesn't store inputs or outputs by
  default, the account is set to retention mode `none`, and Anthropic, the model's maker, has no
  access. Verified 2026-09-27 against:
  - AWS, [Claude Opus 5 model card](https://docs.aws.amazon.com/bedrock/latest/userguide/model-card-anthropic-claude-opus-5.html)
  - Anthropic, [Claude in Amazon Bedrock](https://platform.claude.com/docs/en/build-with-claude/claude-in-amazon-bedrock)
  - AWS, [Data protection](https://docs.aws.amazon.com/bedrock/latest/userguide/data-protection.html),
    [Data retention](https://docs.aws.amazon.com/bedrock/latest/userguide/data-retention.html) and
    [Abuse detection](https://docs.aws.amazon.com/bedrock/latest/userguide/abuse-detection.html)
    (the storage exceptions for abuse detection name Claude Fable 5 and 5.1, not Opus 5)
- **Amazon SES, in `eu-west-1`** (change emails, only when `DIGEST_ENABLED=true` and only to an
  admin who switched them on). It receives the recipient's address and the email itself:
  counts, amounts, dates and the domain name, never a seat's name or email (`DigestFlowTest`
  checks the sent body). Not yet used live: no AWS account exists.
- **Nobody else.** Checked, not assumed:
  - The frontend's runtime dependencies are React plus MUI and Emotion (since the MUI
    migration). None of them loads anything from a network: the icons are bundled SVG and the
    fonts are self-hosted.
  - On 2026-09-26 the built bundle was searched for hosts. It contains only `www.w3.org` (SVG
    namespaces), `react.dev` and `mui.com` (links inside error messages), and `schema.org` (the
    JSON-LD `@context`). None of them is fetched.
  - There is no analytics SDK, and every outbound host in the backend's source is a Google
    host. (`http://evil.example` appears in `api/Csv.kt`, but only in a comment illustrating a
    CSV-injection payload, not in a request.) The only exports are the
  admin's own CSV downloads (`api/ExportController.kt`, and the renewal plan in
  `api/RenewalPlanController.kt` on `growth-features`).
- **Fonts: self-hosted since 2026-09-25.** IBM Plex is served from the product's own origin
  (`frontend/public/fonts/`, under the SIL Open Font License). Before that, every visitor's
  browser contacted Google's font servers, sending their IP address, before agreeing to
  anything, which EU courts treat as a disclosable transfer. `src/styles/fonts.test.ts` fails if
  any third-party font host is referenced again.

---

## 5. Gaps a privacy policy cannot paper over

1. ~~**No deletion path**~~ **Closed 2026-09-24** by disconnect (§3), and abandoned accounts
   expire on their own since 2026-09-27. Also, a Marketplace
   *uninstall* isn't wired to disconnect; the product isn't Marketplace-installed yet, so there's
   no uninstall event to receive.
2. **Hosting region is decided, not deployed.** AWS `eu-west-1` (Ireland), decided 2026-09-27
   (CLAUDE.md §2). Nothing is deployed yet, so nothing is hosted anywhere yet.
3. ~~**Third-party font loading**~~ **Closed 2026-09-25:** fonts are self-hosted (§4).
4. ~~**Weekly rescans make "until disconnect" grow**~~ **Closed 2026-09-27:** scans are kept
   12 months (§3). The original note follows.
   - Monitoring is on by default, and each scheduled scan stores a full new set of per-user
     rows: licences, activity per sampled date, verdicts, AI seat facts and account hygiene
     facts. Over a year that is about 52 scans per tenant, all kept until disconnect.
   - The History screen needs consecutive COMPLETE scans, so what can go is a policy choice,
     for example keeping 12 months. Nothing expires today.
   - The privacy policy has to say either "until you disconnect" (true today) or whatever cap is
     chosen. The admin can already stop the growth by turning monitoring off.
