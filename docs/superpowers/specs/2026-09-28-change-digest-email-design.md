# Change digest email — design

**Date:** 2026-09-28 · **Status:** §1–3 approved in chat; implemented and reviewed (findings fixed or listed under known limits). §4 onwards was decided while
implementing, under the user's instruction to "implement everything", and has not been
reviewed separately. Read it before relying on it.

## 1. Why, and the decisions already made

Weekly monitoring already rescans every tenant and `ChangeEngine` already computes what changed,
but nobody sees it unless they open the app. The digest is Reach Seats' alert, done our way. It
is borrowed from the competitor review (`CLAUDE.md` §5).

Decided with the user:

- **Only when something changed.** A scheduled scan sends a digest only if seats newly went
  dormant or licences were released. A quiet week sends nothing.
- **Off by default.** An explicit switch turns it on. Nothing is collected: the address is the
  signed-in admin's own, already known from OAuth (Rule 4).
- **Counts and figures, no names.** No employee email ever leaves the app in a digest. The
  names stay behind a sign-in (History screen, PDF report).
- **Outbox + sender job, via the AWS SES v2 SDK** in `eu-west-1`. AWS stays the only
  sub-processor, and credentials come from the ECS task role, as for Bedrock.

## 2. Data (migration V13)

- `tenant.digest_recipient text null`: null means off. It holds the email of the admin who
  **switched it on**, taken from their session, not `oauth_credential.admin_email` (whoever
  installed). A colleague who installed the app did not ask for this email.
- `tenant.digest_opted_in_at timestamptz null`: when consent was given.
- `digest_outbox`:

| column | why |
|---|---|
| `id` | |
| `tenant_id`, `scan_job_id` | composite FK to `scan_job`, cascade: retention and disconnect delete it |
| `unique (scan_job_id)` | one email per scan at most, however often the enqueue step runs |
| `recipient` | the address at queue time; re-checked before sending |
| `facts jsonb` | the numbers frozen at queue time, so a later price override can't change an email already due |
| `created_at`, `last_attempt_at`, `attempts`, `sent_at`, `last_error`, `provider_message_id` | delivery state |

## 3. Trigger

`ScanOrchestrator`, right after `markFinished`, calls `DigestEnqueuer.afterScan` when the job
is `SCHEDULED` and finished `COMPLETE`. The enqueuer queues a row only when all of these hold:

1. the digest is available (`digest.enabled=true`);
2. the tenant has a `digest_recipient`;
3. `HistoryService` finds a latest change whose newer scan **is this scan**;
4. the threshold did not change between the two scans, since `ChangeEngine` already
   suppresses dormancy transitions then;
5. `becameDormant` or `released` is non-empty.

Any exception is logged and swallowed. **A digest can never fail or alter a scan.** A manual
scan never triggers one, because the admin is already looking at the screen. A `PARTIAL` scan
never triggers one, because History excludes those.

## 4. Facts (`DigestFacts`, pure, built by `DigestFactsBuilder`)

- Newly dormant: the seat count, the priced monthly cost of their licences in the new scan
  (`to.costBySeatSku`), how many of those licences are unpriced, and whether a list price fed
  the sum.
- Released: the licence count, the monthly value (`ReleasedLicence.monthlyMinor`), the unpriced
  count, and whether it is estimated.
- The current figure: `SavingsReader`'s summary, with the same plan logic as the dashboard.
  Flexible shows "this month"; annual shows "at renewal (date)"; unknown shows both, with
  "this month" qualified "if you're on the Flexible plan".
- Domain, the two scans' dates, the currency, and whether any figure used list prices.

## 5. Sending

- `MailSender` is an interface. `SesMailSender` exists only with `digest.enabled=true`: that
  is the only way an SES client is ever created, and the only class that imports the SES SDK
  (ArchitectureTest).
- When enabled, startup refuses unless `AWS_REGION=eu-west-1` and `digest.from`,
  `digest.app-base-url` and `digest.unsubscribe-key` are set. The client is pinned to
  `eu-west-1` in code as well.
- `DigestSender` runs `@Scheduled` every 5 minutes:
  - It claims up to 20 due rows in one statement (`for update skip locked`, raising
    `attempts` and stamping `last_attempt_at`), so two instances never claim the same row.
  - A row is due when it is unsent, has had fewer than 5 attempts, was created within the
    last 7 days, and its last attempt was more than 30 minutes ago. After 7 days a digest is
    superseded by next week's and is never sent.
  - Before sending it re-reads the tenant. If the digest was switched off, or the recipient
    changed since queueing, the row is closed as skipped (`last_error = 'RECIPIENT_CHANGED'`)
    and nothing is sent.
  - Delivery is **at-least-once**. A crash between SES accepting the message and `sent_at`
    being written can send one duplicate. That is accepted and not worth a two-phase protocol.
  - Rows older than 30 days are pruned.
  - Each row's facts are parsed inside that row's own error handling, so one unreadable row (for
    example, one queued by an older build) fails alone and doesn't take its batch with it. Sending
    and pruning are guarded separately, so a send failure can't stop pruning.
  - A key that isn't valid base64 of at least 32 bytes fails at startup. Otherwise it would
    fail every send and every unsubscribe.

## 6. Email

- **Subject:** "3 seats stopped being used on example.test" / "2 licences released on
  example.test" / "3 seats stopped being used, 2 licences released on example.test".
- **Body** (plain text, plus minimal HTML with the same words):
  - the change lines, with money in the dashboard's format (`4,180.00 EUR`) and `*` on
    estimates;
  - the current releasable figure(s) with their qualifiers, under "In total, as of this scan:"
    so they aren't read as new money;
  - the list-price footnote when needed;
  - a link to `<app>/?view=history`;
  - why they got it ("You switched on change emails for example.test on 28 September 2026");
  - an unsubscribe link, and "We read; we never remove a licence ourselves."
- **Headers:** `List-Unsubscribe: <https://…/digest/unsubscribe?t=…>` and
  `List-Unsubscribe-Post: List-Unsubscribe=One-Click` (RFC 8058).

## 7. Unsubscribe

- Token: `base64url(tenantId).base64url(HMAC-SHA256(key, "digest-unsubscribe|tenantId|recipient"))`.
  It is tied to the recipient, so a link from an old recipient cannot switch off a new
  recipient's emails. Compared in constant time.
- `GET /digest/unsubscribe?t=` shows a page with one button that POSTs. A plain GET changes
  nothing, because mail scanners follow links.
- `POST /digest/unsubscribe?t=` (the one-click header, or the button) clears
  `digest_recipient` only when the token matches the current recipient, then shows "You won't
  get these emails any more". A bad or stale token gets the same neutral page, so the endpoint
  never reveals whether a tenant exists.
- No session is needed for either request.

## 8. UI

- On the History screen, under the rescan switch: a switch labelled "Email me when something
  changes".
  - Its helper line says where it goes ("Sent to you@…, only when seats stop being used or
    licences are released. No names in the email.").
  - When monitoring is off, it says it needs the weekly rescan.
  - The switch is hidden entirely when the server has the digest disabled, so we never offer
    something that cannot send.
- `HistoryDto` gains `digestAvailable` and `digestRecipient`.
- `PUT /api/v1/tenant/digest {enabled}`: on uses the session's admin email; off clears it.
  It returns 409 when the digest is unavailable.
- `App` honours `?view=history` on load, so the email's link opens History.
- **Known limits, accepted:**
  - A signed-out reader who follows the link signs in with Google and lands on the dashboard,
    not History, because the OAuth callback always redirects to `/`.
  - A second admin who switches emails on replaces the first admin's address. The first admin's
    queued emails are then skipped (`RECIPIENT_CHANGED`), and the helper line shows the new
    address.

## 9. Not verified live

No SES call has run (there is no AWS account yet), and no sender domain is verified. That needs
the product name and domain (STATUS §7). Until then, `digest.enabled` stays `false`: nothing is
queued, nothing is sent, and the switch is not shown.
