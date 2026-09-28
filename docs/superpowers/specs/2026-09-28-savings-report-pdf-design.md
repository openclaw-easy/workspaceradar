# Savings report (PDF) — design

**Date:** 2026-09-28 · **Status:** approved in chat (structure and data flow); implemented on
branch `pdf-report`. Section 3 onwards was decided while implementing and not reviewed
separately — read it before merging.

## 1. Why

The admin who runs the scan is rarely the person who approves releasing licences. The owner or
finance person approves, and never logs in. They need one document that makes the case on its
own, borrowed from Workspace Audit's PDF export (see `CLAUDE.md` §5). Nothing about it may
overstate what can be saved once it is detached from the UI (Risk 1, Rules 3 and 9). That is
the same reason `seats.csv` carries its `# status=...` line.

Decided with the user: the report **names the seats** (email, org unit, cost), so the approver
can check the list before approving. Once forwarded, employee emails leave the app. The admin
chooses to download and forward it.

No new OAuth scope. No new table. Nothing is stored: every download is rendered fresh from the
scan's persisted rows.

## 2. Structure

`GET /api/v1/scans/{id}/report.pdf` → `api/ReportController`

| Unit | Job | Depends on |
|---|---|---|
| `scan/SavingsReader` | Rebuilds the scan's `SavingsSummary` from persisted rows. This is the code that used to live in `SavingsController`; both controllers now call it, so the PDF and the dashboard cannot drift | repositories, `SavingsEngine` |
| `report/ReportFactsLoader` | Gathers everything the report shows into one `ReportFacts` value | `SavingsReader`, repositories |
| `report/ReportHtml` | Pure `ReportFacts → String` (XHTML): all wording, formatting and layout | nothing |
| `report/PdfRenderer` | XHTML → PDF bytes via openhtmltopdf, with IBM Plex Sans (OFL, TTF) embedded | openhtmltopdf |

Guards are the same as `seats.csv`: 401 for a stale session, 404 across tenants, 409
(`ScanFailedException`) for a `FAILED` scan. It also returns **409** (the existing
`SCAN_IN_PROGRESS` body) for `QUEUED` and `ROSTER_READY`, because a report with no savings
figure has no point.

Response: `application/pdf`, sent as an attachment named
`licence-savings-<primary-domain>-<snapshot-date>.pdf`.

Frontend: a "Download report (PDF)" link on the dashboard, under the reconciliation card,
shown only once the savings figure has loaded (`COMPLETE` / `PARTIAL`). It is a plain `href`,
like the CSV links.

Not included: the AI brief. Its wording is model-written and varies between runs, and a
forwarded document should contain only wording from code that can be traced.

## 3. Content (page 1)

Wording is reused from the dashboard (`Reconciliation.tsx`, `lib/copy.ts`) so the two say the
same thing:

- Title "Licence savings report", then the primary domain and the date it was generated.
- The reconciliation, with the same rows and labels as the dashboard:
  - Monthly licence spend (the roster's committed figure).
  - Dormant seats (n of total), split into "from rates you declared" and "from list prices".
  - The suspended, could-not-judge and could-not-fully-price notes, when their counts are
    non-zero.
  - "Releasable this month" (with "if you're on the Flexible plan" when the plan is `UNKNOWN`)
    and/or "Releasable at renewal (date)". Which rows appear follows the dashboard's
    `showsThisMonth` / `showsAtRenewal` rules. There is never an unqualified total.
- A figure is marked with `*` when list prices feed into it, and a footnote explains the mark.
  This matches the dashboard's dotted underline.
- The last-login note, when non-zero, and the partial-evidence note on a `PARTIAL` scan.
- **How this was measured:** the threshold in days, `ACTIVITY_COVERAGE_NOTE`'s wording
  (sign-ins, Gmail, Drive and Chat; no Calendar or Meet), and when the scan was measured and
  priced.
- **What this report does not do:** it changed nothing. Removing a licence is the admin's own
  action in the Google Admin console (Rule 8).

## 4. Content (seat table)

- Dormant seats only, most expensive first, then by email.
- Columns: email, org unit, days inactive ("never used", or "none recorded" where the seat
  table shows a dash, because the reader has no screen to ask), licences (Google's own SKU names
  from `seat_licence.sku_name`, falling back to the SKU id), monthly cost, and basis:
  "declared", "list price*", or "not priced".
- A seat that is only partly priced says so in its basis ("list price*, 1 licence not priced").
  Suspended seats are marked "(suspended)" after the email.
- With no dormant seats, the table is replaced by one sentence saying so.

## 5. On every page

A footer with the scan id, its status, the measured date, and "page x of y". A page detached
from the others still says what it is based on.

## 6. Safety

- Every tenant-supplied string (email, org unit, domain, SKU name) is XML-escaped: the HTML is
  XHTML, and one `&` in an org unit would otherwise break the whole render.
- Money comes from `Money` minor units only; no floating point (ArchitectureTest).
- The HTML references no external resource and is rendered with no base URI, and escaping
  means tenant text cannot add one, so rendering never makes a network call.

## 7. Tests

- `ReportHtmlTest` (pure): labels per plan type, qualifiers, estimate marks, notes shown only
  when non-zero, seat order, escaping, the empty-table sentence.
- `PdfRendererTest`: renders valid PDF, text is extractable, and currency codes and
  accented names survive.
- `ReportApiTest` (Postgres, MockMvc): content type and filename, 401 / 404 / 409 guards, and
  the PDF's extracted text contains the same realisable figure `/savings` returns.
- `SavingsApiTest` keeps passing unchanged, which proves the extraction to `SavingsReader`
  changed nothing.
- Frontend: the link appears only with a savings figure, and points at the right scan.
