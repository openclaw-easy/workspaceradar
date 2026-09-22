# Batch 3 — V1 Frontend Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Put the euro figure in front of an admin, with its evidence one click away, in a way that makes the number look accountable rather than impressive.

**Architecture:** Vite + React + TypeScript, no state-management library — the API is the state, polled while a scan runs. One small backend task first, adding the two readers the UI needs that Batch 2 deliberately left out.

**Tech Stack:** Vite 6, React 19, TypeScript 5, Vitest + Testing Library, `fetch`. No component framework, no CSS framework, no chart library.

**Spec:** [`docs/superpowers/specs/2026-09-21-licence-reclamation-design.md`](../specs/2026-09-21-licence-reclamation-design.md) §11
**Batch 2 decisions:** [`docs/decisions/2026-09-22-batch2-rulings.md`](../../decisions/2026-09-22-batch2-rulings.md) — read before changing anything non-obvious.

**Batch position:** Batch 3 of 3, and the last of V1. Batches 1 and 2 are merged: 257 tests, and the fixture's **916.90 EUR** is served over HTTP from Postgres.

---

## Global Constraints

- **Money never becomes a float in TypeScript.** The wire carries `{minorUnits: number, currency: string}`. Format for display only, at the edge, from the integer. No arithmetic on formatted strings, no `parseFloat`.
- **Never render an unqualified savings figure.** `realisableNow` and `realisableAtRenewal` are separate and either may be `null`. `null` means "not computed" or "we could not price anything" — it is **not** zero and must never render as `€0.00`.
- **A `PARTIAL` scan must never look like a `COMPLETE` one.** Every surface showing money also shows `status`, `snapshotDate` and `degradedVerdictCount`.
- **An `ANNUAL_COMMITMENT` tenant never sees "releasable this month".** The plan qualifier is part of the figure.
- **No destructive control anywhere.** V1 reports and exports; it removes nothing. No button implies removal.
- **Zero-friction onboarding:** no email capture, no card, no demo booking, no interstitial before the number.
- Accessibility floor: visible keyboard focus, `prefers-reduced-motion` respected, colour never the sole carrier of meaning, works to 360px wide.

## Review Focus

1. **A `null` money value rendering as `€0.00`** — the single most damaging UI bug available, because it silently converts "we don't know" into "there is nothing to save". *(Task 20)*
2. **A `PARTIAL` job's figure rendered identically to a `COMPLETE` one.** *(Task 22)*
3. **An `ANNUAL_COMMITMENT` tenant shown a releasable-now figure.** *(Task 22)*
4. **Money formatted by dividing by 100 in floating point** — `91690/100` is exact, but `1/3`-shaped values are not, and the pattern invites `toFixed` drift. *(Task 20)*
5. **The scan poller never terminating** — Batch 2 has a reaper but the client must not depend on it. *(Task 22)*

---

## The design system — build to this, do not invent an alternative

This product's differentiator is that its number is **traceable**. The design's job is to make the number look *accountable*, not impressive. The vernacular is accounting, not analytics: a reconciliation whose figures carry their source, not a KPI tile.

### Tokens (`frontend/src/styles/tokens.css`)

```css
:root {
  /* Ground and ink. Cool paper under office light, ink blue-black -- not a tinted near-black. */
  --ground:        #F7F8FA;
  --surface:       #FFFFFF;
  --ink:           #1A2332;
  --ink-muted:     #5C6B80;
  --hairline:      #D4DAE3;

  /* One accent, for actions only. Serious and financial; deliberately not Google-blue. */
  --accent:        #6B2D5C;
  --accent-ink:    #FFFFFF;

  /* Used only for degraded and failed states. Never for "estimated" -- an estimate is a
     caveat, not an alarm, and certainty is not sentiment. */
  --alert:         #8C3A2B;

  --step--1: 0.8125rem;
  --step-0:  1rem;
  --step-1:  1.3125rem;
  --step-2:  1.75rem;
  --step-3:  2.625rem;

  --measure: 66ch;
}

@media (prefers-color-scheme: dark) {
  :root:not([data-theme="light"]) {
    --ground:    #14181F;
    --surface:   #1C222C;
    --ink:       #E6EBF2;
    --ink-muted: #96A3B5;
    --hairline:  #2E3846;
    --accent:    #C98BB8;
    --accent-ink:#14181F;
    --alert:     #E0876F;
  }
}
:root[data-theme="dark"] { /* same overrides as the media query block */ }
```

### Type

Two faces from one superfamily, so they harmonise while staying clearly distinct:

- **IBM Plex Serif** — **figures only.** Serif numerals in a financial context read as *statement*. Loaded with `font-variant-numeric: tabular-nums lining-nums` so money columns align.
- **IBM Plex Sans** — everything else.

Load from Google Fonts. Do not add a third face. Do not use a monospace face for data labels.

### The reconciliation — the one bold thing

The dashboard's hero is **not** a big number on a card. It is a short reconciliation, label column left, figures right-aligned, hairline rules separating the three movements:

```
Monthly licence spend                    5,334.20
─────────────────────────────────────────────────
Dormant seats (60 of 316)                  916.90
  from rates you declared                  450.00
  from list prices                         466.90 ˙
  2 seats we could not price                    —
─────────────────────────────────────────────────
Releasable this month                      916.90

Measured 16 Sep · 4 of 4 reports
```

**Provenance is carried by weight and a dotted underline, never by colour.** A figure priced from a list-price estimate gets `border-bottom: 1px dotted var(--ink-muted)` and a `title`/`aria-description` naming the source; a figure from a rate the admin declared is solid ink. Certainty is not sentiment, so no green and no red.

Spend the boldness here. Everything else — the table, the drawer, the settings — stays quiet and disciplined.

### What to avoid

No identical rounded cards with the same soft grey shadow. No tracked-out all-caps eyebrow labels. No `→` appended to buttons. No gradient washes. No fade-and-slide-up on every section. No numbered `01 / 02 / 03` markers — nothing here is a sequence.

### Motion

Exactly one orchestrated moment: the two-stage paint. Committed spend lands first; when dormancy completes, the dormant rows write in beneath it. Nothing else animates on load. Respect `prefers-reduced-motion: reduce` by rendering the final state immediately.

---

## Task 19: Backend — the two readers the UI needs

Batch 2 deliberately left these out. The drawer is meaningless without the first, and a dashboard left open across a price override cannot tell a recomputed figure from a stale one without the second.

**Files:**
- Modify: `backend/src/main/kotlin/com/licencereclaim/persistence/ScanResultRepository.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/api/SeatController.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/api/dto/SeatDto.kt`, `SavingsDto.kt`
- Modify: `backend/src/main/resources/db/migration/V1__init.sql` (add `savings_line.priced_at`)
- Test: `backend/src/test/kotlin/com/licencereclaim/api/ApiTest.kt`

**Produces:**
- `GET /api/v1/seats/{id}/signals` → `SeatSignalsDto(seatId, jobId, state, confidence, daysInactive, lastActivityAt, determiningSignal, signals: List<SignalDto>)` where `SignalDto(signalKey, reportDate, lastActiveAt, sampled: Boolean, fetched: Boolean)`
- `SavingsDto.pricedAt: Instant?` — when these figures were last computed

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test
fun `the signals endpoint returns this seat's own activity signals`() {
    val jobId = seedCompletedScan()
    val dormantSeatId = /* a seat the fixture plants as dormant */
    mockMvc.get("/api/v1/seats/$dormantSeatId/signals") { sessionAttr("tenantId", tenant.id) }
        .andExpect {
            status { isOk() }
            jsonPath("$.state") { value("DORMANT") }
            jsonPath("$.signals") { isNotEmpty() }
            jsonPath("$.signals[0].signalKey") { exists() }
        }
}

@Test
fun `tenant B gets 404 for tenant A's seat signals`() { /* … */ }

@Test
fun `the savings response carries when it was priced`() {
    mockMvc.get("/api/v1/scans/$jobId/savings") { sessionAttr("tenantId", tenant.id) }
        .andExpect { jsonPath("$.pricedAt") { exists() } }
}

@Test
fun `a price override moves pricedAt forward`() { /* override, re-read, assert pricedAt is later */ }
```

- [ ] **Step 2–5:** run RED; add `priced_at timestamptz not null default now()` to `savings_line` in `V1__init.sql` (editing V1 is still correct — nothing is deployed); add `signalsForSeat(tenantId, seatId, jobId)` to `ScanResultRepository`, reading `seat_activity` joined to `dormancy_verdict`, tenant-scoped and ordered by `report_date, signal_key`; expose both; run GREEN; commit.

**This makes `seat_activity` a read table.** Batch 2 flagged it as write-only; that ends here.

---

## Task 20: Scaffold, tokens and the typed API client

**Files:**
- Create: `frontend/package.json`, `vite.config.ts`, `tsconfig.json`, `index.html`
- Create: `frontend/src/styles/tokens.css`, `frontend/src/styles/base.css`
- Create: `frontend/src/api/types.ts`, `frontend/src/api/client.ts`
- Create: `frontend/src/format/money.ts`
- Test: `frontend/src/format/money.test.ts`, `frontend/src/api/client.test.ts`

**Produces:** `formatMoney(m: Money | null): string`, `formatMoneyOrDash`, a `fetchJson` wrapper mapping HTTP status to typed results, and TypeScript types mirroring every DTO.

**Review Focus 1 and 4 land here.**

- [ ] **Step 1: Write the money tests first — this is the most dangerous file in the batch**

```ts
import { describe, expect, it } from "vitest";
import { formatMoney, formatMoneyOrDash } from "./money";

describe("formatMoney", () => {
  it("formats minor units without floating-point division", () => {
    expect(formatMoney({ minorUnits: 91690, currency: "EUR" })).toBe("916.90");
  });

  it("pads a remainder below ten", () => {
    expect(formatMoney({ minorUnits: 91605, currency: "EUR" })).toBe("916.05");
  });

  it("groups thousands", () => {
    expect(formatMoney({ minorUnits: 533420, currency: "EUR" })).toBe("5,334.20");
  });

  it("renders zero as zero, not as a dash", () => {
    expect(formatMoney({ minorUnits: 0, currency: "EUR" })).toBe("0.00");
  });

  it("NEVER renders null as a zero amount", () => {
    expect(formatMoneyOrDash(null)).toBe("—");
    expect(formatMoneyOrDash(null)).not.toContain("0");
  });

  it("is exact for a value that floating-point division would drift on", () => {
    // 1 cent short of a round euro, repeated -- catches a toFixed round-trip
    expect(formatMoney({ minorUnits: 99999999, currency: "EUR" })).toBe("999,999.99");
  });
});
```

Implement by integer arithmetic on `minorUnits` — `Math.trunc(m / 100)` and `Math.abs(m % 100)` padded to two digits, grouped with `Intl.NumberFormat` on the **integer part only**. Never `m / 100` into a float and never `toFixed`.

`formatMoneyOrDash(null)` returns an em dash. That distinction is Review Focus 1: **`null` is not zero.**

- [ ] **Steps 2–6:** scaffold Vite with the React-TS template, add Vitest and Testing Library, write `tokens.css` and `base.css` verbatim from the design system above, mirror the DTOs in `types.ts` (every money field typed `Money | null` where the Kotlin type is nullable — do not widen), write `client.ts` with a `fetchJson` that maps 401 → `{kind:"unauthenticated"}`, 404 → `{kind:"notFound"}`, 409 → `{kind:"scanFailed", errorCode}`, 2xx → `{kind:"ok", value}`, run GREEN, commit.

Load IBM Plex Sans and Serif from Google Fonts in `index.html` with `display=swap`.

---

## Task 21: Connect screen

The first screen an admin sees, and the one that has to survive the objection this product has been expecting since the research phase.

**Files:** `frontend/src/screens/Connect.tsx`, `Connect.css`, test `Connect.test.tsx`

**The copy — use it as written.** It has been open in `CLAUDE.md` §9 since the beginning and this closes it.

> # Find the licences nobody is using
>
> Connect your Google Workspace domain and see what your dormant seats cost. Usually under a minute, and nothing is removed without you.
>
> **[ Connect Google Workspace ]**
>
> ### Can't I just use the Admin console?
>
> Partly. The console shows last sign-in and will export a user list. What it won't tell you is whether someone has actually *used* Gmail or Drive since that sign-in — a mailbox left open on a phone keeps a login fresh for months — or what each idle seat costs, because the user list carries no price.
>
> This joins the two: real activity from the Reports API, against the licence each seat actually holds.
>
> ### What we ask for
>
> - See your users and which org unit they sit in
> - See which Workspace apps each user has actually used
> - See which licence each user holds
>
> We never ask for the contents of Gmail, Drive or Calendar. We read; we don't delete.

Note the objection answer **concedes the true part first** ("Partly") and gives a concrete reason the console's answer misleads — a phone keeping a login fresh. A defensive answer here reads as marketing; this reads as an engineer being straight.

- [ ] **Step 1: Write the failing tests**

```tsx
it("offers connection with no email capture, no card and no demo booking", () => {
  render(<Connect />);
  expect(screen.queryByLabelText(/email/i)).toBeNull();
  expect(screen.queryByText(/book a demo|credit card|free trial/i)).toBeNull();
  expect(screen.getByRole("link", { name: /connect google workspace/i })).toHaveAttribute("href", "/oauth2/authorize");
});

it("answers the Admin console objection on the page, not behind a link", () => {
  render(<Connect />);
  expect(screen.getByText(/can't i just use the admin console/i)).toBeVisible();
});

it("states that no message, file or calendar content is requested", () => {
  render(<Connect />);
  expect(screen.getByText(/never ask for the contents of gmail, drive or calendar/i)).toBeVisible();
});
```

That first test is Rule 4 made mechanical — zero-friction onboarding is a rule, not a preference, and a future growth experiment adding an email gate will fail it.

- [ ] **Steps 2–5:** run RED, build the screen (single column, `--measure` line length, one accent button, no hero image, no card grid), run GREEN, commit.

---

## Task 22: Dashboard — the reconciliation and the two-stage paint

The batch's centrepiece. **Review Focus 2, 3 and 5 all land here.**

**Files:** `frontend/src/screens/Dashboard.tsx`, `Reconciliation.tsx`, `useScanPoll.ts`, `Dashboard.css`, tests for each

**Produces:** `useScanPoll(jobId)` returning `{status, data, error}`, polling `GET /api/v1/scans/{id}` every 2s while the status is non-terminal.

- [ ] **Step 1: Write the failing tests — the three guards first**

```tsx
it("never renders a null savings figure as a zero amount", () => {
  render(<Reconciliation savings={{ ...base, realisableNow: null, realisableAtRenewal: null }} />);
  expect(screen.queryByText(/0\.00/)).toBeNull();
  expect(screen.getByText("—")).toBeVisible();
});

it("marks a PARTIAL scan as under-evidenced wherever it shows money", () => {
  render(<Reconciliation savings={{ ...base, status: "PARTIAL", degradedVerdictCount: 12 }} />);
  expect(screen.getByText(/some usage reports were missing/i)).toBeVisible();
  expect(screen.getByText(/12/)).toBeVisible();
});

it("never offers a releasable-this-month figure on an annual commitment plan", () => {
  render(<Reconciliation savings={{ ...base, planType: "ANNUAL_COMMITMENT", realisableNow: null,
                                   realisableAtRenewal: { minorUnits: 91690, currency: "EUR" },
                                   renewalDate: "2027-03-31" }} />);
  expect(screen.queryByText(/releasable this month/i)).toBeNull();
  expect(screen.getByText(/at renewal/i)).toBeVisible();
  expect(screen.getByText(/31 March 2027/)).toBeVisible();
});

it("shows both figures when the plan is unknown, and invites the admin to say which", () => {
  render(<Reconciliation savings={{ ...base, planType: "UNKNOWN" }} />);
  expect(screen.getByText(/this month/i)).toBeVisible();
  expect(screen.getByText(/at renewal/i)).toBeVisible();
  expect(screen.getByRole("link", { name: /tell us your plan/i })).toBeVisible();
});

it("stops polling at a terminal status", async () => { /* COMPLETE -> no further fetch */ });

it("stops polling after its own deadline even if the status never settles", async () => {
  // Review Focus 5: the client does not depend on the server's reaper.
});
```

- [ ] **Steps 2–6:** run RED; build `Reconciliation` to the structure in the design system — label column left, figures right-aligned in IBM Plex Serif with tabular numerals, hairline rules between the three movements, estimated figures carrying a dotted underline and an accessible description of their source; build `useScanPoll` with a 2s interval, a terminal-status stop and a 10-minute client-side deadline that surfaces "this scan isn't responding" rather than spinning; wire the two-stage paint so committed spend renders at `ROSTER_READY` and the dormant movement writes in at `COMPLETE`/`PARTIAL`, skipped under `prefers-reduced-motion`; run GREEN; commit.

**Copy for the states:**
- `QUEUED` — "Reading your directory…"
- `ROSTER_READY` — committed spend visible, plus "Checking which seats have actually been used. This part takes a minute."
- `PARTIAL` — "Some usage reports were missing, so **N** seats are judged on incomplete evidence."
- `FAILED` / `NO_USAGE_DATA` — "Google hasn't published usage data for the last few days, so we stopped rather than guess. Try again tomorrow." **Never a zero figure.**
- `SCAN_ABANDONED` — "This scan stopped before it finished. Start another."

That `FAILED` copy matters: it says *why* we stopped and what it protects. An admin who sees "we stopped rather than guess" learns the product's whole thesis in one line.

---

## Task 23: Seats table

**Files:** `frontend/src/screens/Seats.tsx`, `SeatTable.tsx`, `Seats.css`, tests

- [ ] **Step 1: Write the failing tests**

```tsx
it("shows unknown and unpriced seats as first-class rows, not hidden", () => { /* … */ });
it("labels the money column as a licence cost, never as a saving", () => {
  render(<SeatTable page={page} />);
  expect(screen.getByRole("columnheader", { name: /licence cost/i })).toBeVisible();
  expect(screen.queryByRole("columnheader", { name: /saving/i })).toBeNull();
});
it("flags a seat whose licences are only partly priced", () => {
  // unpricedSkuCount > 0 must be visible on the row
});
it("carries the scan's status and snapshot date above the table", () => { /* PARTIAL must be visible here too */ });
```

The second test pins Batch 2's `monthlyLicenceCost` rename at the UI: a per-seat licence cost is a true number, and calling it a saving is what turns it into a promise.

- [ ] **Steps 2–5:** run RED; build the table with `state` filter, keyboard-navigable rows, figures right-aligned and tabular, `UNKNOWN` and unpriced rows styled as *incomplete* rather than *bad* (muted ink, an em dash, never `--alert`); paginate against `page`/`size`/`totalCount`; run GREEN; commit.

---

## Task 24: Evidence drawer — the Rule 9 surface

This is the product's differentiator made visible. It answers "why do you say this seat is dormant?" with the actual signals.

**Files:** `frontend/src/screens/EvidenceDrawer.tsx`, `EvidenceDrawer.css`, test

**Consumes:** `GET /api/v1/seats/{id}/signals` (Task 19) and `GET /api/v1/seats/{id}/evidence` (the job bundle).

- [ ] **Step 1: Write the failing tests**

```tsx
it("shows the signals behind the verdict, per sample date", () => { /* … */ });
it("distinguishes a date that was never fetched from a date with no activity", () => {
  // The distinction the whole product rests on: absence of data is not absence of activity.
  render(<EvidenceDrawer signals={{ ...s, signals: [
    { signalKey: "gmail:timestamp_last_interaction", reportDate: "2026-08-17", lastActiveAt: null, sampled: true, fetched: true },
    { signalKey: "gmail:timestamp_last_interaction", reportDate: "2026-07-18", lastActiveAt: null, sampled: true, fetched: false },
  ]}} />);
  expect(screen.getByText(/no activity in this report/i)).toBeVisible();
  expect(screen.getByText(/this report was never fetched/i)).toBeVisible();
});
it("links to the raw Google responses behind the scan", () => { /* … */ });
it("traps focus and restores it to the trigger on close", () => { /* … */ });
```

The second test is the most important assertion in the batch. *Absence of data is not absence of activity* is the engine's governing rule; the UI must not blur it back together at the last step.

- [ ] **Steps 2–5:** run RED; build the drawer as a dialog (`role="dialog"`, `aria-modal`, focus trap, Escape to close, focus restored); list signals grouped by sample date with an explicit marker for a date that was sampled but not fetched; link to the job bundle rather than inlining megabytes; run GREEN; commit.

---

## Task 25: Settings and export

**Files:** `frontend/src/screens/Settings.tsx`, `Settings.css`, test

- [ ] **Step 1: Write the failing tests**

```tsx
it("shows the currency it expects and rejects a mismatch before sending", () => {
  // Batch 2 returns 400 on a currency mismatch; the UI should not make the admin discover that.
});
it("explains what declaring a plan changes, before they declare it", () => { /* … */ });
it("offers the export without implying anything is removed", () => {
  render(<Settings />);
  expect(screen.getByRole("link", { name: /download.*csv/i })).toBeVisible();
  expect(screen.queryByRole("button", { name: /remove|delete|reclaim/i })).toBeNull();
});
```

That last assertion is Rule 8 at the UI: no control in V1 may imply removal.

- [ ] **Steps 2–5:** run RED; build plan declaration (with a sentence saying what it changes: *"On an annual plan we'll show what you can release at renewal instead of this month."*), per-SKU price override showing current provenance and what it will become, and the CSV download; run GREEN; commit.

---

## Batch 3 done when

- `npm test` green in `frontend/`, `./gradlew test` green in `backend/`.
- A `null` money value renders as an em dash and never as `0.00`.
- A `PARTIAL` scan carries its qualifier on every surface showing money.
- An `ANNUAL_COMMITMENT` tenant is never offered a releasable-this-month figure.
- The drawer distinguishes "no activity in this report" from "this report was never fetched".
- No control anywhere implies removal.
- The connect screen answers the Admin-console objection on the page.

---

## Task 26: Coverage instrumentation and gap closure

Added after the batch began, because the release goal requires **>80% test coverage** and neither build measures it today.

**Files:**
- Modify: `backend/build.gradle.kts` (JaCoCo)
- Modify: `frontend/package.json`, `frontend/vite.config.ts` (`@vitest/coverage-v8`)
- Create/modify: tests closing whatever real gaps the measurement exposes

**The threshold must fail the build, not decorate a report.** A number nobody enforces is a number in a log.

- Backend: the `jacoco` plugin, `jacocoTestReport` wired to run after `test`, and `jacocoTestCoverageVerification` with a **0.80 line-coverage minimum**, run as part of `check`.
- Frontend: `@vitest/coverage-v8` with `coverage.thresholds` at **80** for lines, functions, branches and statements, so `npm test -- --run --coverage` exits non-zero below them.

**Exclusions are a judgement, and each one must be justified in the report.** Legitimate: generated sources, `main()` entry points, pure data classes with no logic, `*.css`. Not legitimate: a file that is hard to test, or a file whose tests were never written. If a genuine gap needs excluding, say so explicitly rather than hiding it in a glob — an exclusion list is where a coverage number goes to become a lie.

- [ ] **Step 1: Measure before changing anything.** Run both suites with coverage and record the real numbers per module in the report. This is the baseline; do not skip straight to fixing.

- [ ] **Step 2: Read the gaps before writing tests.** For each file below 80%, decide which of three it is:
  1. **Genuinely untested behaviour** → write the test.
  2. **Unreachable or trivial** (a data class, a `main`) → exclude, with the reason named.
  3. **Tested indirectly but not attributed** (e.g. exercised only through an HTTP test) → usually fine; note it.

- [ ] **Step 3: Write the tests the gaps justify.** Every test must assert real behaviour. **Do not write a test whose only purpose is to execute a line.** If reaching 80% would require tests that assert nothing meaningful, stop and report that — a padded suite is worse than an honest 78%, because it makes the number stop meaning anything.

- [ ] **Step 4: Turn the thresholds on**, confirm both builds fail when set to 95 and pass at 80, and report both outputs. A threshold that has never been observed failing is not known to work.

- [ ] **Step 5: Commit.**

---

## Task 27: Release readiness — run the whole thing

"Fully functional" means observed, not inferred from a green suite.

**Files:** `README.md` (how to run it), `docker-compose.yml` (Postgres for local dev)

- [ ] **Step 1: Bring up Postgres and boot the backend.** Confirm Flyway applies the migration, every table is created, and the app starts. *(Verified once already during Batch 3 against master: 12 tables, Tomcat up in ~2s.)*

- [ ] **Step 2: Verify the OAuth entry point on the wire.** `GET /oauth2/authorize` must 302 to `accounts.google.com` carrying exactly the six sensitive scopes, `access_type=offline`, `prompt=consent`, and **zero** restricted content scopes. *(Verified once already; re-confirm on the final code, since this is the check that keeps annual CASA cost at zero.)*

- [ ] **Step 3: Build the frontend for production** (`npm run build`) and confirm it serves, with the dev proxy documented for local use.

- [ ] **Step 4: Drive the whole path against the fixture** — session → scan → the two-stage paint → seats → the evidence drawer → CSV. Record what you saw at each step. If a step cannot be driven without real Google credentials, say which and why, rather than claiming it works.

- [ ] **Step 5: Write `README.md`** — prerequisites, how to run backend and frontend, the environment variables and what happens without them, and **the two things that are not done**: `sku_price` has no seed data, and the parked reaper race. A release note that omits known gaps is a marketing document.

- [ ] **Step 6: Commit.**

---

## Batch 3 done when

- Both suites green; **line coverage above 80% on both**, enforced by the build.
- A `null` money value renders as an em dash and never as `0.00`.
- A `PARTIAL` scan carries its qualifier on every surface showing money.
- An `ANNUAL_COMMITMENT` tenant is never offered a releasable-this-month figure.
- The drawer distinguishes "no activity in this report" from "this report was never fetched".
- No control anywhere implies removal.
- The backend boots, the frontend builds, and the authorize redirect carries no restricted scope.
