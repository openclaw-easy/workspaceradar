# Batch 3 (frontend) — controller rulings, preserved

Batch 3 built the six frontend surfaces (Connect, Dashboard, Seats, Evidence drawer, Settings),
the coverage enforcement for both builds, and the release-readiness pass. The SDD scratch ledger is
deleted when the batch merges, so the rulings made during it are preserved here verbatim — each one
records what was decided, why, and what it costs if the decision was wrong.

Two themes run through the batch and are worth reading even if nothing else here is:

1. **Blind guards.** Nine tests shipped in this project that were structurally unable to fail when
   the thing they named broke — including one hiding inside the test written to catch an earlier
   one, and one inside the coverage work written to raise the number. From Ruling C19 onward, any
   test written to close a blind-guard finding must come with mutation evidence: break the
   behaviour, watch the test fail, restore.
2. **Cross-screen drift.** The same product rule implemented on several screens drifts. It happened
   twice and both were caught only by a whole-branch view: an estimated figure carried its
   accessible description on one screen but not another (C18), and the seats screen ignored the
   contract-lock and PARTIAL qualifiers the dashboard honoured (C28) — against the KDoc of the very
   DTO that carried the fields for it.

---

# SDD ledger — plan: docs/superpowers/plans/2026-09-22-batch3-frontend.md

Spec: docs/superpowers/specs/2026-09-21-licence-reclamation-design.md §11
Batch 2 decisions: docs/decisions/2026-09-22-batch2-rulings.md (read)
Worktree: .worktrees/batch3-frontend on branch batch3-frontend. Base: aeca458
Batches 1+2 merged: 257 backend tests, 916.90 EUR over HTTP.

## Preflight scan

| Pair | Produced → consumed | Finding |
|---|---|---|
| T19 → T24 | `SeatSignalsDto` + `sampled`/`fetched` flags → drawer's central distinction | consistent |
| T19 → T22 | `pricedAt` → dashboard staleness | consistent |
| T20 → all | `formatMoneyOrDash` → every money surface | consistent |
| T20 → T23 | types mirror DTOs incl. `monthlyLicenceCost` (Batch 2 rename) | consistent |
| T22 → T25 | "tell us your plan" link → settings | consistent |
| T25 → Batch 2 | currency mismatch 400 | consistent |
| T21 → dev env | `href="/oauth2/authorize"` | **CONFLICT — Ruling C2** |
| T22 → format | `"31 March 2027"` in a test | **CONFLICT — Ruling C1** |

Per-task self-consistency: T19-T25 each internally consistent. T23/T24/T25 briefs are 25-33 lines
(schematic); each gets expanded before dispatch, as in Batch 2.

## Rulings

Ruling C1: the dashboard test asserts a date renders as "31 March 2027". Left to
  `toLocaleDateString` with the system locale that is machine-dependent -- and this is EXACTLY the
  bug shape Batch 1's Ruling 5 caught in Money.format, where a JVM default locale rendered euros in
  Arabic-Indic digits. The same class, in a different language, one batch later. Requiring an
  explicit locale on every date and number formatter in the frontend, and an architecture-style test
  asserting no bare `toLocaleDateString`/`toLocaleString` call exists in src.
  Cost if wrong: one argument per call site.

Ruling C2: the connect test asserts `href="/oauth2/authorize"`, a same-origin path, but Vite dev
  serves on 5173 while the backend is on 8080. Without a dev proxy the link 404s in development and
  the test passes anyway -- a green suite over a broken dev experience. Requiring a Vite proxy for
  `/api` and `/oauth2` to localhost:8080, and a note that production serves both from one origin.
  Cost if wrong: a dev-only config line.

## Progress
Task 19: dispatched (implementer, sonnet — backend readers). BASE aeca458
Task 19: implementer returned DONE (37da948, 263 tests) and flagged that SignalDto.signalKey needs a
  "not_fetched" sentinel because the field is non-nullable, so the frontend must key off `fetched`.
  Ruling C3: REJECTED the shape, addressed before review. This endpoint exists for exactly one
  reason -- to keep "this report was never fetched" distinct from "this report showed no activity" --
  and a sentinel string is the weakest available way to carry that. It invites a
  `signalKey == "not_fetched"` check, cannot be typed against, and the flagged caveat ("the frontend
  must key off fetched, not signalKey") is a rule living in a report rather than in the type.
  A second smell alongside it: `sampled` is true for every row by construction, so it is a field that
  never varies while implying a distinction it does not make.
  Restructuring date-major: a sampled date carries `fetched` and a signals list that is EMPTY when
  unfetched. Then an unfetched date and a no-activity date are different shapes, not different string
  values, and the drawer cannot blur them even by accident.
  Cost if wrong: one DTO shape change before any consumer exists.
Task 19: review -> Approved, 1 Important, 2 Minor, and one WARNING that matters more than its label.
  Reviewer traced that `fetched = rows.isNotEmpty()` and `signals = rows.map{}` derive from the same
  variable, so fetched == signals.isNotEmpty() holds BY CONSTRUCTION -- the restructure genuinely
  eliminated the conflation rather than relocating it. Tenant scoping traced through all seven hops.
  Ruling C4: the Important finding and the warning are ONE root cause, and I am fixing both together.
  The job persists NEITHER what it sampled NOR what it fetched; the endpoint reconstructs both by
  inference, and each inference can be wrong:
  (a) sampled dates are re-derived from sampleDates(snapshot, threshold). Change that formula and a
      HISTORICAL job's evidence is reconstructed under the new rule -- either inventing a date the
      scan never planned to sample, or silently HIDING real stored seat_activity rows for a date the
      new formula drops. Genuine evidence made invisible is a sharper Rule 9 violation than the one
      this endpoint was built to prevent.
  (b) `fetched` is inferred from row presence, so a date that WAS fetched but whose seat row carried
      none of the six parameter keys (ActivitySignalMapper skips absent keys via containsKey) renders
      as "this report was never fetched" -- a false statement to a human about what we did.
  Both vanish if the job records the facts instead of inferring them: scan_job gains sampled_dates
  and fetched_dates. The calculator already computes both and hands them back in ReclamationResult.
  Cost if wrong: two array columns and one write, before any UI reads the endpoint.
Task 19: fix 2 re-review -> findings remain open. Persistence is built, tested and correct, but the
  write is NOT in the same transaction as the verdicts, which my fix message required explicitly.
  Ruling C5: UPHELD. saveSampleDates commits separately AFTER dormancy.run's transaction, so between
  the two commits a /signals request sees committed verdicts with null date columns, silently falls
  back to the derive-and-infer path, and reintroduces Finding 2 for that request. A crash in the same
  window strands the job with committed verdicts and null dates until the reaper sweeps it 30 minutes
  later, serving the reintroduced bug throughout. The reviewer's observation is the sharp part: this
  hazard is NEW -- before the fix, everything the endpoint needed was either inside saveScanResults'
  transaction or statelessly computable, so no analogous gap existed. Splitting the write into a
  later separate commit is what created it. A fix that reopens the bug it closes, in a narrower
  window, is not finished.
  Requiring the dates be written inside saveScanResults -- they are part of what stage 2 learned, and
  that method is already the atomic boundary for everything else stage 2 persists.
  Also noted and accepted: for PRE-FIX jobs the fallback makes states 1 and 2 tautologically
  identical. That is an honest limit on historical data and should be named, not left implicit.
Task 19: fix 3 re-review -> all 6 items addressed. Re-reviewer confirmed the atomicity test stubs
  saveSampleDates to throw and asserts the DATE COLUMNS are null alongside empty verdicts -- proving
  the fourth write shares the transaction, not merely that something rolled back. Also confirmed the
  `require` is vacuous-safe: containsAll(emptyList()) is true, so an all-dates-failed scan cannot
  trip it.
Task 19: minor (deferred, folded into Task 20): two doc-rot items. A dangling KDoc link in
  ScanJobRepository.kt:239 introduced by this diff, and a V1__init.sql column comment now inaccurate
  on two counts. The reviewer's framing is fair -- this is the kind of drift fix round 3 was itself
  built to eliminate.
Task 19: complete (commits aeca458..156ae2a, review clean). 270 backend tests.
Task 20: dispatched (implementer, sonnet — scaffold, tokens, money formatter, API client). BASE 156ae2a
Task 20: review -> Needs fixes. 2 Important, 4 Minor. Reviewer verified every DTO field against its
  Kotlin source and found no widening anywhere, confirmed the dev proxy paths against the live
  controller mappings, and settled the arithmetic question rigorously.
  Ruling C6: #1 UPHELD, and it is the THIRD instance this project of a guard unable to catch its own
  target case. The locale guard's regexes require EMPTY parentheses, so
  `toLocaleDateString(undefined, opts)` and `new Intl.NumberFormat(undefined)` sail past -- both
  locale-less in effect, and the first is the natural way anyone would actually write a date
  formatter. Ruling C1 created that guard specifically to prevent the "31 March 2027 under the
  machine's locale" defect, and the guard does not prevent it. Previous instances: the log-leak guard
  that captured only INFO (which was hiding a live credential leak), and the savings reflection guard
  that blocklisted three literal field names.
  Ruling C7: #2 UPHELD. fetchJson calls JSON.parse unguarded on the 409 and 2xx paths, so a non-JSON
  body -- an HTML error page from a proxy, a truncated response -- throws out of the function instead
  of returning the typed result its own contract promises. A discriminated union only protects
  callers who receive a settled promise.
  Ruling C8: on the arithmetic, the reviewer proved Math.trunc(n/100) exact across the entire
  safe-integer range (max rounding error 0.0078 vs the 0.01 needed to cross a boundary; the crossover
  sits beyond MAX_SAFE_INTEGER). Code correct. But its KDoc claims the division's true result "is
  itself an integer, as both of these always are" -- false for 99 of 100 residues. Switching to
  (n - n % 100) / 100, which makes the claimed property literally true, rather than rewriting the
  comment to describe a weaker one. The comment wants the right property; the code should have it.
Task 20: fix round (3 addressed, 0 open; commits 128980d..7b83911). Re-review confirmed the guard's
  detection logic is now unit-tested with both positives and NEGATIVES (a guard that over-flags gets
  deleted, which is its own route to silence), and that its limits -- a locale passed as a variable,
  a ternary expression -- are documented in the source at locale-guard.ts:327-344 rather than implied
  away. After three blind guards in this project, writing down what a scan cannot see is the point.
Task 20: complete (commits 156ae2a..7b83911, review clean). 26 frontend tests, 270 backend.
Task 21: dispatched (implementer, sonnet — connect screen). BASE 7b83911
Task 21: review clean (spec compliant, 0 Critical, 0 Important, 3 Minor). Reviewer verified copy
  word-for-word including punctuation and the *used* -> <em> mapping, and confirmed the setup.ts fix
  was a correct root-cause repair of Task 20's scaffold gap, correctly disclosed -- a per-file
  workaround would have masked a systemic trap that every later component task would hit again,
  each time looking like a markup bug.
Task 21: complete (commits 7b83911..175d9c6, review clean). 30 frontend, 270 backend.
  Ruling C9: settling the CSS convention before a second screen exists, per the reviewer's Minor.
  Hand-rolled BEM with a screen prefix (.connect__, .dashboard__), one plain .css per screen. CSS
  Modules would add build config and import ceremony for six screens whose collisions the prefix
  already prevents. Recording it so screens 22-25 do not each invent their own.
Task 21: minor (CARRY TO TASK 22): the no-figure guard matches body.textContent, so it cannot see a
  figure in an alt attribute, an aria-label, or a CSS content string. That matters on the dashboard
  specifically -- the design system has estimated figures carrying an aria-description, so a
  textContent guard there would have a real blind spot.
Task 21: minor (deferred): the brief's zero-friction test uses queryByLabelText, so a placeholder-only
  email input with no accessible name would slip past while still violating Rule 4.
Task 22: dispatched (implementer, sonnet — dashboard, the batch centrepiece). BASE 175d9c6
Task 22: review -> Needs fixes. 0 Critical, 6 Important, 8 Minor, plus one MISSING I should have
  caught in the plan. Reviewer traced every money render path and confirmed no null becomes 0.00 and
  no real zero becomes a dash; confirmed FAILED cannot leak a figure because Reconciliation is not
  rendered on that path at all; and judged the screen reads as a reconciliation, not a KPI card.
  Ruling C10: MISSING -- the currency symbol. formatMoney returns "5,334.20" with no unit, and
  nothing composes one from savings.currency, which every DTO carries deliberately. For a GBP or USD
  tenant the reconciliation is an unlabelled number. An accounting statement always names its unit.
  This is my plan's omission: the mock showed bare numerals and I never said to add the unit.
  Ruling C11: the FOURTH blind guard, exactly the class I asked the reviewer to hunt. App.test
  asserts only that the Connect link is ABSENT, which passes if App renders null, throws to an empty
  tree, or -- as is actually the case -- renders Dashboard in its error state. The test named "shows
  Dashboard when the session is authenticated" is GREEN while the Dashboard is broken. Absence
  assertions are how a guard ends up proving nothing.
  Ruling C12: findings 1, 2 and 6 are one seam -- the poller reports unauthenticated/notFound/
  savings-failure states that Dashboard never consumes, and the timeout branch is shadowed by the
  status === null branch above it, so it is unreachable in precisely the case it was written for.
  Ruling C13: under UNKNOWN the layout picks a plan on the admin's behalf -- this-month bold and
  at-renewal demoted, for a tenant whose plan we explicitly do not know. Equal weight.
  Ruling C14: aria-description is ARIA 1.3 and not announced by VoiceOver/Safari, so for those users
  an estimated figure is a dotted underline with nothing explaining it. Adding title as well.
Task 22: fix round applied (source in bd666fa, tests in 92b4af2). 73 frontend tests, 270 backend.
  PROCESS ERROR, MINE: I ran `git add -A` in the shared worktree while the implementer had
  uncommitted source edits, sweeping them into my plan commit. The implementer diagnosed it, verified
  no code was lost, and correctly declined to rewrite history on a shared branch. Attribution is
  cosmetic and the code is right; not rewriting. Rule going forward: never `git add -A` in a worktree
  an agent is working in -- stage explicit paths or wait.
Task 22: re-review dispatched (sonnet, read-only) against b7a1a58..92b4af2.
  Ruling C15 (pre-empting Task 23): the plan names Seats.tsx/SeatTable.tsx but never says how the
  screen becomes reachable, and Task 21's review already flagged an unwired screen as a real defect.
  Task 23 therefore also adds a minimal view switch in App.tsx (Dashboard | Seats) held in local
  state -- no router library, consistent with the batch's no-dependency stance. Task 25 extends the
  same switch with Settings rather than inventing its own. Cost if wrong: one small refactor when a
  real router arrives; the alternative is shipping a screen no admin can open.
Task 22: re-review -> 6 of 7 findings fully ADDRESSED; finding 2 partially. The re-reviewer caught
  what the fix round and I both missed: ScanPollError carries a FOURTH terminal value, "notFound",
  which stops the poller permanently, and Dashboard had no branch for it -- so a 404 rendered
  "Reading your directory..." forever with no request in flight. Exactly the dead end the finding
  named, via a trigger nobody enumerated.
  Ruling C16: I closed this myself rather than opening a fourth dispatch round -- single-file,
  single-branch, and I had the file in context. Mutation-verified (forced the branch false; the new
  test failed, 13/14). "network" deliberately gets NO branch: the hook keeps polling through it, so
  the loading copy stays true until the deadline fires. Commit 0192978. 74 frontend, 270 backend.
Task 22: complete (175d9c6..0192978).
Task 23: dispatched (implementer, sonnet -- seats table). BASE 0192978
  Ruling C17 (pre-empting Task 24): the brief's test fixture is STALE. It mocks a flat signal shape
  ({ signalKey, reportDate, lastActiveAt, sampled, fetched }), but Batch 2 landed the date-major
  shape -- SeatSignalsDto.sampledDates: SampledDateDto[], each { reportDate, fetched, signals[] } --
  precisely so "never fetched" and "fetched but silent" are two different SHAPES rather than one
  sentinel. The brief pre-dates that change. The API is authoritative: Task 24 renders off
  SampledDateDto.fetched, never off signals.length === 0. The brief's two required strings ("no
  activity in this report" / "this report was never fetched") stand verbatim -- only the fixture
  shape changes. Cost if wrong: none; the flat shape does not exist on the wire.
Task 23: implemented (c99c7ed), 89 frontend tests. Review dispatched (sonnet) against 0192978..c99c7ed.
  Implementer's own three concerns carried to the reviewer to judge rather than accept: per-row
  confidence not surfaced; pagination disables rather than hides at boundaries; and jobId lifted to
  App, which now creates the scan itself and gates the WHOLE authenticated UI on it -- that last one
  is the one I want judged hardest, because a failed creation now takes out both screens where it
  previously took out one, and App duplicates Dashboard's "Reading your directory..." copy.
Task 23: review -> Needs fixes. 0 Critical, 2 Important, 3 Minor. Reviewer cleared the three things I
  asked it to judge rather than accept: the money path (null never reaches 0.00, a real zero still
  formats, no arithmetic on money in this screen), the no---alert discipline for UNKNOWN/unpriced
  (grep-confirmed), and the App/Seats wiring -- which it singled out as a genuinely POSITIVE test
  (asserts the Seats rowheader renders after the nav click AND that exactly one POST /scans fired).
  The App job-creation gate I was most worried about came back as a Minor copy duplication only.
  Ruling C18: the LIST_PRICE_ESTIMATE accessibility convention is a CONVENTION, not a per-screen
  choice. Reconciliation ships .figure--estimated + aria-description + title (title because
  aria-description is ARIA 1.3 and silent in VoiceOver/Safari -- that was Ruling C14). SeatTable
  shipped the dotted underline alone, so on Seats a sighted admin sees an unexplained underline and
  a screen-reader admin sees nothing. Fixing by EXPORTING Reconciliation's ESTIMATE_SOURCE constant
  and reusing it, not by retyping the copy -- two screens carrying the same rule in two string
  literals is drift waiting to happen.
  Ruling C19: the FIFTH blind guard. The filter-resets-page test starts at page 0, never advances,
  then asserts page=0 -- it passes identically whether or not the reset exists, and the review brief
  named this exact scenario in advance. Fix round must MUTATION-VERIFY it: remove the reset, watch
  the test fail, restore. Same for the accessibility attributes. I am now requiring mutation evidence
  for any test written to close a blind-guard finding; four of the five were caught only because
  someone looked twice, which is not a process.
Task 23: fix round 1 dispatched (same implementer).
Task 23: fix round verified by me directly (91-line diff -- cheaper to read than to dispatch a
  re-reviewer for). Both Important findings genuinely closed, not merely attempted:
  - ESTIMATE_SOURCE is now EXPORTED from Reconciliation and IMPORTED by SeatTable, so there is one
    string, not two. The estimated cell carries both title and aria-description; the new negative
    test asserts an ADMIN_DECLARED cell carries NEITHER, which is what stops the attributes being
    sprayed onto every row.
  - The filter test now clicks Next, asserts the intermediate request really carried page=1, and
    only then changes the filter and asserts page=0. It can now distinguish "reset happened" from
    "was already 0", which the first version could not. Mutation-verified by the implementer.
  - Bonus: the >= 5 columnheader count became an exact six-name equality, closing a third assertion
    that would have survived the regression it was meant to detect.
  CARRY TO FINAL REVIEW (minor, architectural): SeatTable now imports a constant from
  Reconciliation, so the seats table depends on the dashboard's component module for a string.
  Correct behaviour, wrong home -- a neutral module (format/ or a copy constants file) is where a
  shared piece of product copy belongs. Not worth a fourth round on its own; fold into the final
  whole-branch pass.
Task 23: complete (0192978..31a8fe0, 91 frontend / 270 backend, output pristine).
Task 24: dispatched (implementer, sonnet -- evidence drawer, the Rule 9 surface). BASE 31a8fe0
Task 24: implemented (6005973), 102 frontend tests. Review dispatched (sonnet) against 31a8fe0..6005973.
  Reviewer told to judge against Ruling C17 (date-major shape), NOT the brief's stale flat fixture,
  and to verify the MUTATION EVIDENCE I required actually exists and actually demonstrates what it
  claims -- a mutation that would not really disable the behaviour is itself a finding.
  Implementer's own concern carried for judgement rather than accepted: EvidenceDrawer self-fetches
  its two DTOs (container-style, like Seats/Dashboard) instead of taking them as props
  (presentational-style, like SeatTable/Reconciliation). Both conventions now exist in this codebase,
  so the question is whether the split is principled or accidental.
Task 24: review -> APPROVED. 0 Critical, 1 Important (coverage), 3 Minor. The reviewer verified the
  mutation evidence itself rather than its presence, and confirmed the governing branch reads
  !date.fetched FIRST and only falls through to signals.length === 0 INSIDE the already-fetched
  branch -- so "never fetched" and "no activity" cannot collapse. It also noted the implementer
  added a THIRD fixture row (fetched:true, signals:[]) specifically to disambiguate the two
  implementations, which the brief's own two-row sketch could not have caught. That is the first
  time in this batch someone strengthened a test beyond its brief unprompted.
  Ruling C20: I closed the Important myself (one test, and I had the file open). The reviewer found
  one gap; there were two. The forward assertion used getAllByRole("button") to pick the "last
  focusable", but the evidence-bundle link is an <a> and sorts AFTER every button -- so the forward
  wrap test was tabbing from the wrong element, and asserted only dialog.contains(activeElement),
  which is true even when the trap does nothing. So the SIXTH blind guard was hiding inside the test
  written to catch the fifth. Now queries the component's own FOCUSABLE_SELECTOR and asserts the
  exact landing element in both directions. Mutation-verified: disabling the shiftKey branch fails,
  and the failure message names the <a> the button-only query could not see. Commit 6eb739f.
  CARRY TO FINAL REVIEW (minors, not worth a round): no test for an all-unfetched sampledDates
  array; onClose is an inline lambda from Seats, so the document keydown listener is torn down and
  re-added on every Seats re-render (churn, not a correctness bug).
Task 24: complete (31a8fe0..6eb739f). 102 frontend / 270 backend, output pristine.
Task 25: dispatched (implementer, sonnet -- settings, plan declaration, price override, CSV export).
  BASE 6eb739f
Task 25: implemented (1f18f98), 121 frontend tests. Review dispatched (sonnet) against 6eb739f..1f18f98.
  Reviewer pointed at four things specifically: (a) does the no-removal regex cover the vocabulary
  that MATTERS -- it tests remove|delete|reclaim, but "release", "revoke", "suspend", "unassign",
  "free up" are the words a real UI would actually use, and Rule 8 is about meaning not keywords;
  (b) is the absence assertion paired with a positive one, since it passes on a screen that renders
  nothing; (c) the parser traced character by character for any multiplication of a fractional value,
  and what it does with "12.5" -- 1250 or 125 is a real ambiguity, not a typo; (d) whether the CSV
  URL matches ExportController.kt or was invented to make the brief true.
  Also flagged: fetchJson was written for GETs, and this screen PUTs. A save that reports failure on
  a 204 with an empty body would be a real defect, and no test of a happy-path PUT would catch it if
  the mock always returns JSON.
  Implementer's two concerns carried for judgement: manual SKU-id field (no listing endpoint exists),
  and a successful save not propagating into App's session state this session.
Task 25: review -> Needs fixes. 0 Critical, 1 Important, 3 Minor. Reviewer independently verified
  ExportController.kt (the CSV URL is real, not invented), traced the parser by hand through every
  case I named, and -- the check I most wanted -- confirmed fetchJson's readJsonBody returns
  {ok:true, value:null} on an empty body, so a 204 PUT is correctly detected as success. The GET-only
  client seam I worried about is not a defect. Rule 8 verified beyond the button role: no heading,
  label, hint or CSS content string on the screen implies removal.
  Worth recording: the implementer's own parser mutation caught a real bug in their own test --
  "12.34" does NOT drift under parseFloat*100, but "19.90" and "0.29" do, so the original test would
  have passed against the exact implementation it was written to forbid. That is the first time
  mutation evidence in this project caught a blind guard BEFORE review rather than after.
  Ruling C21: the one Important is a same-screen self-contradiction, and I am not letting the
  implementer fold it into the cross-screen staleness they disclosed. Settings renders "Currently
  declared renewal date" from session.renewalDate -- the initial-load prop -- so after a successful
  save "Saved." paints directly beside the OLD date. The disclosed cross-screen gap is harmless
  (reviewer checked: Reconciliation gates on savings.planType fetched fresh per request, so no money
  figure anywhere is wrong). This one is the screen asserting a fact it knows is stale, in the same
  paint as the confirmation it changed -- on the one screen whose whole job is making the
  contract-lock promise trustworthy. Untestable as written, too: every renewal-date test starts from
  renewalDate: null, so the block never renders. Fix must be tested from a session that ALREADY has
  a declared date -- a test starting from null reproduces nothing.
  Ruling C22: widening the Rule 8 regex from remove|delete|reclaim to include release/revoke/
  suspend/unassign/free up. No current copy trips it, so this is defence in depth, not a bug fix --
  but three literal words is how the log-leak guard watched INFO while the leak happened at DEBUG.
Task 25: fix round 1 dispatched (same implementer).
Task 25: fix round verified by me directly. Important genuinely closed, and closed the RIGHT way:
  the implementer DELETED the read-only echo rather than wiring it to local state, on the reasoning
  that the form's own controlled date input is already the live single source of truth -- the second
  echo was the redundancy that created the bug, not a feature worth preserving in corrected form.
  That is the better fix; I had offered both and would have accepted the weaker one.
  Regression test reproduces from an ALREADY-DECLARED date (2026-01-01 -> 2027-06-30) and asserts
  the old rendering ("1 January 2026") appears nowhere, with putCalls()===1, "Saved." visible and
  the input holding the new value as positive anchors. Mutation-verified by the implementer.
  Rule 8 regex widened to remove|delete|reclaim|release|revoke|suspend|unassign|free up (C22).
  I removed one orphan myself: .settings__current in Settings.css styled the deleted paragraph and
  nothing else. Commit c1b0bf6.
Task 25: complete (6eb739f..c1b0bf6). 122 frontend / 270 backend, output pristine.
  ALL FIVE FEATURE TASKS OF BATCH 3 ARE DONE (21 Connect, 22 Dashboard, 23 Seats, 24 Evidence
  drawer, 25 Settings). Remaining: 26 coverage enforcement, 27 release readiness, then the
  whole-branch review and the merge.
Task 26: dispatched (implementer, sonnet -- coverage instrumentation, BOTH builds). BASE c1b0bf6
Task 26: implemented (97efb67). Backend 285 tests / 98.81% lines (was 270 / 97.13%); frontend 134
  tests / 99.45% lines, 88.73% branches, 96.26% stmts, 98.94% funcs (was 122 / 92.3% lines). BOTH
  gates enforced: jacocoTestCoverageVerification wired into `check` at 0.80 LINE; vitest
  coverage.thresholds at 80 across all four metrics. Goal's >80% requirement is met and ENFORCED,
  not merely measured.
  I checked the exclusion list myself before dispatching review, because that is where a coverage
  number goes to become a lie. It is honest and it is tiny: backend excludes exactly one class
  (LicenceReclaimApplicationKt, the JVM entry point); frontend excludes exactly src/main.tsx and
  src/api/types.ts (type-only, erased at compile time -- there are no runtime statements in it to
  cover). No production source file was modified in either module.
  Ruling C23: the implementer raised the backend's threshold-bites test point from the brief's 95 to
  99.5 because real coverage (98.81%) already cleared 95, so 95 would never have produced the
  observed FAILURE the step exists to demonstrate. That is the right call and correctly disclosed --
  the brief's "95" was an illustrative number written before anyone knew the real figure, and the
  requirement it encodes is "watch the gate fail", not "use 95".
  Review dispatched (sonnet) with one job above all others: read EVERY new test and ask what would
  happen if the code it touches were broken. 811 insertions of mostly tests, added to raise a
  number, is the highest-risk possible place for the seventh blind guard in this project. Reviewer
  also told to grep for ignore pragmas (/* v8 ignore */, istanbul ignore, sourceSets tweaks) -- an
  exclusion smuggled into a source file would not show up in the two config files I read.
Task 26: review -> APPROVED. 0 Critical, 1 Important, 2 Minor. The reviewer did the job I actually
  asked for: it checked 27 new/extended tests one by one against the production code they claim to
  cover, traced package-lock.json entry by entry (all 11 new packages are @vitest/coverage-v8's own
  tree -- nothing unrelated arrived), grepped for ignore pragmas / sourceSets tweaks / @Disabled and
  found none, and confirmed both gates were OBSERVED failing (backend "lines covered ratio is 0.988,
  but expected minimum is 0.995", BUILD FAILED; frontend "Coverage for branches (88.73%) does not
  meet global threshold (95%)", exit code 1) and passing at 80, with the committed config back at 80.
  Ruling C24: the SEVENTH blind guard, and exactly where I predicted it -- inside the tests written
  to raise a number. StaleJobReaperTest's "a failure marking the job FAILED does not escape the
  sweep" asserted ONLY doesNotThrowAnyException. The stub that throws fires only if markFailed is
  actually called, so deleting the call from the sweep outright would leave the assertion trivially
  true: the precise regression the test is named for would have passed. Its own sibling in
  ScanOrchestratorTest already did this correctly (verify + assert the mark never landed), so the
  standard existed in the same diff and was not applied.
  I fixed it myself and mutation-verified: deleting markFailed from StaleJobReaper now fails this
  test; before the change it passed. Commit 0d79924.
  CARRY TO FINAL REVIEW (minor): ApiTest.kt is now 812 lines and wants splitting -- pre-existing,
  this task added only 53 of them.
Task 26: complete (c1b0bf6..0d79924). Backend 285 tests / 98.81% lines, frontend 134 / 99.45% lines,
  both gates enforced at 80. THE >80% COVERAGE GOAL IS MET AND ENFORCED.
Task 27: dispatched (implementer, sonnet -- release readiness). BASE 0d79924
Task 27: complete (008f866). Observed, not inferred: Postgres + backend boot clean (Flyway applied,
  12 tables, Tomcat 1.591s); /oauth2/authorize 302s to accounts.google.com with exactly 6 sensitive
  scopes, access_type=offline, prompt=consent, and ZERO restricted content scopes -- the check that
  keeps annual CASA cost at zero, re-confirmed on final code; npm run build succeeds and serves 200;
  the whole path (session -> two-stage paint -> savings -> seats -> evidence -> CSV) driven live
  against the fixture via MockMvc + real Postgres.
  NOT done and correctly NOT claimed: no live Google OAuth round trip -- no real credentials or
  consenting admin. Documented rather than simulated, which is the Rule 9 standard applied to our
  own release note.
  The implementer found a THIRD gap nobody had named: nothing wires the built frontend into the
  backend's static serving, even though vite.config.ts's proxy comment asserts same-origin
  production serving. Added to the README's known-gaps list alongside the two named ones. Finding an
  unnamed gap and writing it down is exactly what this task was for.
ALL 27 TASKS COMPLETE. Whole-branch final review dispatched (OPUS -- most capable model, per the
  skill's rule that the final review is an architecture-tier task). 22 commits, 74 files, ~10,100
  insertions, base aeca458. Reviewer told not to re-litigate task findings, and pointed at what only
  a whole-branch view can see: cross-screen drift of the same rule, the Task 19 DTO <-> frontend
  types.ts mirror, Rule 8 across the entire UI surface, Rule 1 in the source, orphans left by fix
  rounds, and the five carry-forwards. Highest-value hunt named explicitly: the EIGHTH blind guard.
FINAL WHOLE-BRANCH REVIEW (opus) -> NEEDS FIXES BEFORE MERGE. 3 Critical, 9 Important, 8 Minor.
  Eight passes; it read whole source files rather than hunks, on the correct reasoning that a
  screen's guards are distributed across doc comment, render branch and CSS class and a hunk cannot
  show that. It CONFIRMED the two things I most needed confirmed: the Task 19 DTO <-> types.ts
  contract seam is clean (every Kotlin `?` maps to `| null`, no widening anywhere, no null-becomes-
  zero path exists end to end), and Rule 1 holds in source -- OAuthScopes.kt has exactly six
  sensitive scopes, zero restricted, and its guard test is an EXACT-SET assertion, not a blocklist,
  so an added scope fails it. Rule 8 clean across the whole UI surface.
  It also found the EIGHTH and NINTH blind guards, both in SeatTable.test.tsx, and a tenth shape in
  Settings.test.tsx -- see rulings.
  Ruling C25 (CRITICAL, and the worst finding in the batch): Reconciliation's UNKNOWN-plan CTA is
  <a href="/settings/plan">, a URL that exists NOWHERE -- no router, no controller mapping, and App
  reaches Settings only through local view state. Task 22 wrote it before Task 25 built Settings as
  a nav view; no task-scoped review could see across that gap. It is the DEFAULT state of a fresh
  install (tenant.plan_type starts UNKNOWN), so the first user's first visit offers exactly one
  action and it 404s. The test asserted the link's NAME and never its href.
  Ruling C26 (CRITICAL): eighth blind guard. SeatTable.test asserts className does not match
  /alert/i and that an em dash renders -- delete the UNKNOWN branch of stateCellClassName entirely
  and BOTH still pass, because the remaining classes contain no "alert" and the dash comes from a
  DIFFERENT COLUMN (formatMoneyOrDash on a null cost). Needs a positive assertion on the real class.
  Ruling C27 (CRITICAL): ninth. `await expect(user.click(row)).resolves.not.toThrow()` -- under
  .resolves the received value is undefined, so not.toThrow() is satisfied by construction.
  Ruling C28 (IMPORTANT, the next cross-screen drift, as predicted): SeatPageDto carries planType,
  renewalDate and degradedVerdictCount specifically so the seats screen can qualify its money
  column -- its own KDoc says so in two paragraphs, including that an ANNUAL_COMMITMENT tenant's
  seat list must not read as money releasable this month. ALL THREE ARE CONSUMED BY NOTHING. So the
  Dashboard suppresses the this-month row for an annual tenant while the Seats screen one click
  away shows a full licence-cost column with no qualifier at all. Same rule, two screens, two
  treatments -- exactly the aria-description drift repeating.
  Ruling C29 (IMPORTANT): unknownSeatCount is folded into the "60 of 316" denominator and given no
  line of its own. A tenant with 200 unjudged seats reads it as 256 confirmed active. The engine
  honours "absence of data is UNKNOWN, never DORMANT" all the way through classification and then
  discards it at the one surface the admin actually reads.
  Ruling C30 (IMPORTANT): the price-override flow -- the ONLY route to ADMIN_DECLARED provenance,
  and the thing README gap #1 calls launch-gating -- tells the admin to get a SKU id "from your seat
  list", and SeatTable does not render skuIds. The documented workaround for the known gap is itself
  broken. Fixing by rendering skuIds, not by rewriting the copy to point at the CSV.
  Ruling C31 (PARK, not fix): App POSTs /api/v1/scans on every mount and ScanController has no
  idempotency, so every reload and every new tab starts a fresh full-domain scan. This is real
  Google-quota exposure, but resume/dedupe is a FEATURE with design decisions (what counts as the
  same scan, how long a completed scan stays viewable), not a merge fix. Parking it as a documented
  known gap. Cost if wrong: a 300-seat tenant burns quota on reloads in V1.
