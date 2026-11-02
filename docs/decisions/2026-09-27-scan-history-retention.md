# Scan-history retention: options and a recommendation

**Status: DECIDED 2026-09-27. The user accepted all three recommendations, and they are built.**
- Code: `scan/RetentionScheduler.kt` (history, seats, abandoned tenants),
  `MonitoringScheduler` (the 90-day pause) and migration `V11__retention.sql`
  (`tenant.last_admin_seen_at`, set by `GET /api/v1/session`).
- Tests: `RetentionSchedulerTest`, `MonitoringSchedulerTest` and `SessionApiTest`.
- Changes from the text below:
  - The "admin activity" signal is a visit to the app, not a MANUAL scan. The app reuses a
    recent scan instead of starting one, so a MANUAL scan would miss admins who only look.
  - The monitoring pause leaves the admin's own on/off setting alone, so monitoring resumes by
    itself on the next visit.
  - The optional 30-day pruning of FAILED scans was not built: their raw responses already
    expire at 30 days, and History reads nothing from them.
  - The History label needed no change: "released since {date}" already takes the date of the
    oldest kept COMPLETE scan.
*Written 2026-09-27 from the code on `master` at 9510a73.*

There are three related questions. Only the first was on the open list; the other two surfaced
while reading the code, and a privacy policy has to answer all three.

1. How many past scans do we keep per tenant? (the "52 scans a year" question)
2. What happens to a departed employee's row in `seat`?
3. What happens to a tenant whose admin never comes back and never disconnects?

---

## What the code does today

- **Every scan's results are kept until disconnect.** The per-scan tables are `seat_licence`,
  `seat_activity`, `dormancy_verdict`, `savings_line`, `ai_scan`, `ai_seat`, `hygiene_scan` and
  `seat_hygiene`. Each has `scan_job_id … on delete cascade`, so **deleting one `scan_job` row
  removes that scan completely**. A cap is mechanically a one-statement delete.
- **The only thing that expires is `scan_evidence`**, after 30 days (`scan/RetentionScheduler.kt`).
- **Size, estimated for a 300-seat domain at the default 90-day threshold:**
  - `seat_activity` has up to 8 signals (`google/ActivitySignalMapper.DEFAULT_SIGNALS`) × 4
    sampled dates per seat, so at most about 9,600 rows per scan.
  - The other per-scan tables add about one row per seat each.
  - That comes to at most about 11k rows per scan, or about 570k rows per tenant per year with
    weekly monitoring. Postgres handles that easily. **Storage is not the reason to cap. The reasons
    are the ones below.**
- **`HistoryService.history()` loads every COMPLETE scan on every History request**
  (`jobs.completed(tenantId)`, then a snapshot per scan). The cost of that page grows linearly
  and forever. It is fine in year one, but it becomes a real reason to cap by year three.
- **"Released since first" depends on the whole chain.** `ChangeEngine.releasedSinceFirst`
  walks every consecutive pair of scans from the first. With a cap, a licence released before
  the oldest kept scan drops out of that list. So a cap changes that figure's meaning from
  "since you connected" to "in the last N months", and its label has to change with it.
- **`seat` is not per-scan.** It is keyed `(tenant_id, google_user_id)` and holds the email,
  org unit and last sign-in. A person who leaves the company keeps their row until disconnect,
  even if every scan that mentioned them is pruned.
- **Monitoring never stops on its own.** If the admin never returns, the weekly rescan keeps
  running on the stored refresh token indefinitely, and keeps reading the directory of a
  customer who may have forgotten we exist.

---

## Question 1: how many scans to keep

| Option | Privacy policy says | History screen | Cost |
|---|---|---|---|
| **A. Keep all (today)** | "Until you disconnect" | Unchanged | History load grows forever; hardest line to defend under GDPR storage limitation (Art. 5(1)(e)) |
| **B. Rolling 12 months** | "12 months, or until you disconnect" | "Released since first" becomes "released in the last 12 months" | Small: one daily sweep plus a label change |
| **C. Keep the last N scans (e.g. 13)** | "Your last N scans" | Same label issue as B | Awkward to state as a time period, and a tenant with monitoring off keeps very old scans |
| **D. B plus a durable released-licence ledger** | As B, plus "a list of licences you released, until disconnect" | "Since first" keeps its meaning | A new table, and more personal data kept longer (emails of people whose licence was released). This works against the reason to cap. |

**Recommendation: B, rolling 12 months.**

Rules for the sweep:

- Delete a `scan_job` whose `started_at` is more than 12 months old.
- **Always keep the tenant's latest two COMPLETE scans**, whatever their age. That way the
  History comparison and the current dashboard never go blank for a tenant with monitoring off.
  *(2026-10-13: "finished" scans, COMPLETE or PARTIAL, since History compares both; see
  FEATURES.md, Batch 4 feature 2.)*
- FAILED scans could go after 30 days, the same as evidence, since they hold nothing
  History uses. This part is optional.

It's the cheapest option, it gives the privacy policy a plain sentence, and "released in the
last 12 months" is arguably the more useful figure for an SMB admin anyway: it matches a
budget year. It also bounds the History query.

## Question 2: departed employees' `seat` rows

**Recommendation: delete a `seat` row once no retained scan references it.**

- The same daily sweep can do this: a seat with no `seat_licence`, `dormancy_verdict` or
  `seat_activity` row left.
- A person who left drops out of our database about 12 months after they left the directory
  (or after the last scan that saw them).
- **Without this, option B still keeps ex-employees' emails until disconnect**, which is the
  weakest line in the privacy policy.

## Question 3: abandoned tenants

Both steps below are recommendations.

- **Step 1: pause monitoring after 90 days with no admin activity.**
  - "Admin activity" means a MANUAL scan or a sign-in. The best proxy today is the newest
    MANUAL `scan_job.started_at`.
  - A scheduled scan that nobody looks at gives the customer nothing, and it's the product
    reading a directory unprompted.
  - Resuming is one click on the History screen, which already exists (`monitoring_enabled`).
- **Step 2: auto-disconnect after 12 months with no admin activity.**
  - This means the same revoke-then-delete as `DisconnectService`, so no second deletion path
    is created.
  - It closes DATA-INVENTORY §5.1 ("data from an abandoned account never expires").
  - The one cost: the admin comes back to a Connect screen, not their history. Given zero-
    friction onboarding (Rule 4), reconnecting takes under a minute. What they lose is history
    older than a year, which option B would have pruned anyway.
  - **Tradeoff to weigh:** there is no email capture (Rule 4), so we can't warn anyone before
    it happens. The privacy policy has to state it plainly instead.
    **Amended 2026-11-02:** that was wrong. The connecting admin's address is on
    `oauth_credential`, and SES has been live since 2026-10-31. One email now goes 30 days ahead,
    and a domain with a paid subscription is not deleted this way (`scan/AbandonWarning.kt`).

---

## If you accept all three recommendations

The privacy policy's retention section (already drafted this way in
`docs/legal/privacy-policy.md`, with the alternatives in brackets) becomes:

> Raw Google API responses: 30 days. Scan results: 12 months, except that your two most recent
> completed scans are always kept. A person's directory details are deleted once no retained
> scan refers to them. If nobody from your organisation uses the app for 90 days, weekly scans
> pause; after 12 months without use we disconnect your domain and delete everything, exactly as
> if you had disconnected it yourself.

Implementation is roughly one scheduled sweep, next to `RetentionScheduler`, with tests in the
same style as `DisconnectTest`. It also needs one label change on the History screen and
updates to `DATA-INVENTORY.md` §3 and §5. It is small, but it is a policy change, so it waits
for your answer.
