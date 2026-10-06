# Batch 2 — execution decision record

Every ruling made while executing `docs/superpowers/plans/2026-09-22-batch2-persistence-pipeline-api.md`
(the plan was deleted on 2026-10-06 once executed; it is in git history),
preserved verbatim from the execution ledger. Each records what was decided, why, and what it
costs if the decision was wrong. Kept because a decision taken on the project's behalf that
survives only in a scratch directory was a decision made in secret.

Batch 1's equivalent decisions are summarised in [STATUS.md](../STATUS.md) §5a.

```
# SDD ledger — plan: docs/superpowers/plans/2026-09-22-batch2-persistence-pipeline-api.md

Spec: docs/superpowers/specs/2026-09-21-licence-reclamation-design.md (read, incl. 2026-09-22 amendments)
Worktree: .worktrees/batch2-persistence-api on branch batch2-persistence-api
Base: 339611e. Batch 1 merged: 71 tests green, fixture yields 916.90 EUR.

## Preflight scan

### Cross-task pairs sharing a file or interface

| Pair | Produced → consumed | Finding |
|---|---|---|
| T9 → T10 | `tenant`, `oauth_credential` tables → Tenant/Credential repositories | **CONFLICT — Ruling B1** |
| T9 → T11 | `scan_job`, `seat`, `seat_licence`, `seat_activity`, `dormancy_verdict`, `savings_line` | **CONFLICT — Ruling B2** |
| T9 → T12 | `scan_evidence` jsonb columns → EvidenceRepository | consistent |
| Batch1 → T11 | `ReclamationCalculator.seatIdFor` → SeatRepository upsert id | consistent, verified present on master |
| T11 → T14 | `SkuPriceRepository.listPrices` ordered → PricingEngine | consistent |
| T12 → T15 | `RecordingGoogleWorkspaceClient` → DormancyStage wrapping | consistent |
| T13 → T16 | `ArchitectureTest` mutating-call check → OAuth token POST | **CONFLICT — Ruling B3** |
| T14 → T15 | `RosterStage` → orchestrator sequencing | consistent |
| T16 → T17 | session `tenantId` → controllers | consistent |
| T17 → T18 | `SavingsDto` → settings recompute | consistent |

### Per-task self-consistency

| Task | Finding |
|---|---|
| T9 | consistent; Docker confirmed running, so Testcontainers will start |
| T10 | tests reference a Spring context needing `licencereclaim.token-key` — see Ruling B1 |
| T11 | consistent; 6 tests match the repository surface |
| T12 | consistent; `backdate` is test-only and must live on the repository |
| T13 | architecture test as written would fail once T16 lands — see Ruling B3 |
| T14-T18 | **schematic, not full TDD detail.** Briefs are 32-52 lines vs 136-329 for T9-T13. Each gets expanded immediately before dispatch, once the interfaces it builds on are real. Recorded so no one mistakes brevity for completeness. |

## Rulings

Ruling B1: `PostgresTestBase` (created in T9) must also register `licencereclaim.token-key` as a
  dynamic property, or every Spring context from T10 onwards fails to start for want of the cipher
  bean. The plan only mentions the key in T10's step 6, which is too late. T9 owns it.
  Cost if wrong: T10 reports NEEDS_CONTEXT on a context-load failure and I add it then.

Ruling B2: `savings_line.realisable_now` is a boolean, but spec section 9 says an UNKNOWN plan type
  shows BOTH figures -- which a boolean cannot express. Defining the column as "the tenant's plan
  permits realising now", i.e. `planType != ANNUAL_COMMITMENT`, so UNKNOWN stores true. That matches
  SavingsEngine exactly (`realisableNow = if (planType != ANNUAL_COMMITMENT) total else null`), and
  the at-renewal figure is derived at read time from `planType != FLEXIBLE`. The alternative --
  storing two booleans or a tri-state -- duplicates plan type into every savings row, where it would
  go stale the moment an admin declares their plan.
  Cost if wrong: a column semantic change plus a recompute of savings_line for existing jobs.

Ruling B3: T13's architecture test as drafted forbids `.post(` alongside "googleapis.com", which
  would fail the build once T16 POSTs to oauth2.googleapis.com for the token exchange -- a legitimate
  call that mutates no Google resource. Narrowing the check to the two RESOURCE hosts,
  admin.googleapis.com and licensing.googleapis.com, so it still catches a real mutating call while
  allowing token exchange. Carrying this into T13's dispatch so it is right the first time.
  Cost if wrong: T16 trips the guard and I narrow it then, one commit later.

## Progress
Task 9: dispatched (implementer, sonnet — schema + Testcontainers, integration concerns). BASE 339611e
Task 9: review -> Needs fixes. 3 Important, 2 Minor. Migration SQL itself is correct and complete;
  all three findings are in the harness this task is chartered to produce.
  Reviewer endorsed the implementer's tenant_id index deviation as a genuine correction -- the
  brief's own SQL did not satisfy the constraint it invoked, since a non-leading column in a
  composite PK is not independently seekable. Deviation stands, no change.

  Ruling B4: finding 1 UPHELD. The savings_line CHECK test (MY plan's test) exercises only
  "UNPRICED => null" and never "priced => non-null". A constraint silently weakened to half the
  biconditional would pass it. Adding the second direction.

  Ruling B5: finding 2 UPHELD, and I am taking the reviewer's second option rather than its first.
  Excluding datasource autoconfiguration would leave ApplicationContextTest asserting that a context
  which does not resemble production boots -- worse than useless. DELETING it instead: it was a Task 1
  placeholder whose job is now done strictly better by MigrationTest, which proves the
  persistence-enabled context boots. Suite goes 75 -> 74.
  Cost if wrong: one trivial smoke test gone; engine tests remain runnable without Docker via
  `--tests` filters, and a dedicated fast-lane Gradle task can be added later if wanted.

  Ruling B6: finding 3 UPHELD and it matters more than its severity suggests. PostgresTestBase
  promises "a clean schema per class" and delivers one shared database for the JVM's life. Task 9's
  own tests survive it, but Tasks 10-12 are repository tests that will assert on row counts, and
  order-dependent flakiness there would be blamed on the repositories rather than the harness.
  Adding an @AfterEach truncate-cascade so isolation is real.
Task 9: fix round 1 applied (73b722b). 75 tests. My predicted 74 was wrong arithmetic (75-1+1=75);
  the implementer reported the real number instead of bending anything to reach it. Correct behaviour.
  Verified: ApplicationContextTest deleted, @AfterEach truncate-cascade with flyway_schema_history
  excluded, base-class doc corrected to "clean data, not clean schema", both CHECK directions tested
  with the constraint named, @Testcontainers marker removed.
Task 9: fix round 1/5 (4 addressed, 0 open; commits 5b7c3b8..73b722b). Re-review: no new breakage.
Task 9: minor (deferred): the `restart identity` in the truncation is a no-op since every PK is a
  client-generated UUID. Harmless.
Task 9: complete (commits 339611e..73b722b, review clean). 75 tests.
Task 10: dispatched (implementer, sonnet — crypto + two repositories). BASE 73b722b
Task 10: review clean (spec compliant, 0 Critical, 0 Important, 3 Minor). Reviewer verified the
  AES-GCM construction end to end: fresh SecureRandom 96-bit IV per call with no reuse path,
  128-bit tag set identically both sides, tampered ciphertext fails the auth tag rather than
  returning garbage, and no throw path echoes plaintext, ciphertext or key material.
  Also confirmed TenantRepository.create's upsert-then-reread is race-safe against the real unique
  constraint, so the `!!` is not a latent NPE.
Task 10: minor (deferred): TenantRepository.find and updatePlan have no direct test.
Task 10: minor (deferred): `!!` in create relies on the unique constraint holding forever; a future
  migration weakening it turns this into a bare NPE.
Task 10: minor (deferred) -- FLAG FOR FINAL REVIEW: the log-leak guard only captures INFO and above,
  so `log.debug("token {}", refreshToken)` would escape it entirely. It is MY plan's test, and it
  guards a credential. Same shape as Batch 1's reflection-guard minor, which the final review
  correctly promoted to fix-before-merge. Candidate for the same treatment.
Task 10: complete (commits 73b722b..a930907, review clean). 85 tests.
Task 11: dispatched (implementer, sonnet — five repositories, expanded dispatch). BASE a930907
Task 11: implementer returned DONE with three disclosed deviations, all sound:
  Ruling B7: ACCEPTING the sku_price primary key change to (sku_id, currency, effective_from, source).
  MY PREFLIGHT MISSED THIS. Batch 1's final review required a deterministic tie-break on `source`
  between prices sharing (sku, currency, effective_from), and I wrote a Task 11 test requiring exactly
  such a pair -- but Task 9's PK forbade them. The implementer found the contradiction and resolved it
  the right way: the PK now admits multiple sources for the same date, which is precisely the case the
  tie-break exists to disambiguate. Editing V1 rather than adding V2 is correct pre-release; no
  database has ever been deployed. Cost if wrong: a Flyway checksum change on a schema nothing runs yet.

  Ruling B8: ACCEPTING delete-then-insert per (tenant_id, scan_job_id) over pure upsert for the four
  save methods. Pure upsert leaves stale rows when a stage's result set SHRINKS -- fewer licences on a
  rescan would leave the removed ones behind and inflate the figure. Delete-then-insert in one
  transaction is the correct reading of "a rerun overwrites its own rows and nothing else".

  Ruling B9: ACCEPTING the omission of ScanResultRepository.seatRows(). It was in the brief's prose
  list but not in the signature contract I gave, and neither Task 14 nor 15 calls it. CARRY-FORWARD:
  Task 17 serves GET /scans/{id}/seats and WILL need a seat-list reader joined to seat; its dispatch
  must ask for one rather than assuming it exists.
Task 11: review -> Needs fixes. 3 Important, 3 Minor.
  Ruling B10: finding 1 UPHELD, and the defect is MINE. I wrote the signature contract
  `markRosterReady(jobId)` / `markFinished(jobId, ...)` / `markFailed(jobId, ...)` with no tenantId,
  which makes three writes that filter on scan_job.id alone -- directly against this batch's own
  global constraint that every repository method is tenant-scoped in the repository layer. The
  implementer followed my contract faithfully. Adding tenantId to all three, and updating the
  contract Tasks 14 and 15 are planned against. A UUID being hard to guess is not a security model.
  Cost if wrong: three signatures change before any caller exists.

  Ruling B11: finding 2 UPHELD. ScanResultRepository is the largest and riskiest file in the task --
  custom delete-then-insert, nullable round-tripping, a per-row currency subquery -- and its only
  evidence was a smoke test the implementer deleted before committing. Test evidence that does not
  survive into the repository is not evidence. Requiring the shrink-on-rerun and UNPRICED round-trip
  tests be kept.

  Ruling B12: finding 3 UPHELD. saveActivity issues one JDBC round-trip per activity row -- for the
  fixture that is several thousand sequential round-trips inside one transaction, on the critical
  path of the product's "see the number immediately" promise. Batching now rather than after someone
  observes a slow scan.
Task 11: minor (deferred): ScanJobRepository.create does an extra read-back instead of RETURNING.
Task 11: fix round 1/5 (5 addressed, 0 open; commits 3a7c090..3c10832). Re-review: no new breakage.
  Re-reviewer confirmed the new tests DISCRIMINATE: the cross-tenant test fails if `and tenant_id = ?`
  is dropped, and the shrink tests fail against a pure-upsert implementation.
Task 11: CARRY-FORWARD to Task 17: `require(updated == 1)` throws IllegalArgumentException, which a
  global handler would map to 400 Bad Request rather than 403/404. Harmless now (no controller
  exists); the controller layer must map it deliberately.
Task 11: CARRY-FORWARD: `seat_activity.raw_value` is in the schema but never populated by any insert.
  Either populate it or drop the column -- a column that is always null is a lie in the schema.
  Note scan_evidence already holds the full response, so it may be genuinely redundant.
Task 11: complete (commits a930907..3c10832, review clean). 97 tests.
Task 12: dispatched (implementer, sonnet — decorator + evidence repository). BASE 3c10832
Task 12: implementer returned DONE with three judgement calls, all sound:
  - `backdate` made `internal` rather than public: keeps test support off the production surface while
    the verbatim test still compiles (Kotlin friend-module visibility). Better than my signature.
  - recording failures propagate and fail the scan rather than being swallowed. UPHELD: a figure whose
    evidence was silently lost cannot satisfy Rule 9, so failing loudly is the right trade even though
    it makes evidence-writing an availability dependency of the core feature.
  - raw-payload limitation flagged for my ruling rather than silently accepted. Correct escalation.

  Ruling B13: the decorator records our PARSED view of Google's response, not the literal body. That
  materially weakens Rule 9: if our parser is wrong, the evidence corroborates our own error instead
  of exposing it -- the evidence and the figure would be wrong in the same direction, which is exactly
  what an evidence trail exists to prevent. Carrying into Task 13: HttpGoogleWorkspaceClient takes an
  optional `rawRecorder: (api, endpoint, paramsJson, rawBody, status) -> Unit` defaulting to a no-op,
  and the pipeline wires it to EvidenceRepository. Evidence from a real scan then carries Google's
  literal payload; evidence from a fixture scan keeps the mapped view, which is all a fake can offer.
  RecordingGoogleWorkspaceClient stays as the fixture-path recorder.
  Cost if wrong: one optional constructor parameter on a class Task 13 has not written yet.
Task 12: review -> Approved with 1 Important, 3 Minor.
  Ruling B14: the Important finding UPHELD. A bare `ObjectMapper().findAndRegisterModules()` registers
  JSR-310 but does NOT disable WRITE_DATES_AS_TIMESTAMPS, which defaults true -- so Instant and
  LocalDate land in scan_evidence as epoch numbers or [y,m,d] arrays rather than ISO strings. The data
  is decodable, but this table exists so a human can trace a euro figure back to what Google said, and
  an opaque blob does not do that. Fixing by reusing Spring's autoconfigured ObjectMapper.
  The reviewer flagged this as INFERRED from Jackson defaults, not observed. Requiring the fix to
  carry a test asserting the serialized JSON contains an ISO-8601 date, which converts the inference
  into an observed, permanently-guarded fact.
Task 12: minor (deferred): http_status is hardcoded 200 -- the interface never surfaces Google's real
  status. Same root cause as Ruling B13; folded into the Task 13 raw-recorder work, which will carry
  the real status.
Task 12: minor (deferred): recording-failure propagation is untested. Agreed it is correct behaviour;
  noting the operational coupling -- an evidence/DB outage takes down every scan with no partial mode.
Task 12: minor (deferred): brief's prose listed `forSeat(...)` while its own verbatim test called
  `all(...)`. Brief drift; implementer built to the test and the dispatch, which was right.
Task 12: fix round 1 applied (64843a8), 102 tests.
  NOTE ON MY OWN ERROR: the ISO test I specified could not have failed pre-fix -- it injects the good
  mapper, bypassing the defective self-built one. The implementer spotted that, proved the real defect
  with a temporary diagnostic ("date": [2026, 9, 16] under the old mapper), removed the diagnostic,
  and said so. Correct on every count; my test design was the weak part.
  The surviving guard is stronger than the test alone: `json` is now a mandatory constructor
  parameter with no default, so a self-built mapper cannot reappear without changing the signature.
Task 12: fix round 1/5 (2 addressed, 0 open; commits f4793b4..64843a8). Re-review: no new breakage,
  and it independently agreed the implementer's reasoning about my flawed test was correct, and that
  the mandatory constructor parameter plus raw-JSON assertions are a stronger guard than the
  diagnostic would have been.
Task 12: complete (commits 3c10832..64843a8, review clean). 102 tests.
Task 13: dispatched (implementer, sonnet — HTTP client, retry, MockWebServer, raw recorder). BASE 64843a8
Task 13: implementer returned DONE, 126 tests (24 new), with two escalations:
  Ruling B15: the raw recorder fires on EVERY HTTP response including failed retry attempts, and the
  implementer asked whether that belongs verbatim in scan_evidence. KEEPING IT. Rule 9 asks why a
  figure looks as it does, and a 429 storm that degraded a scan's confidence is part of that answer.
  Evidence that records only the successful page would hide the reason a verdict came back DEGRADED.
  Task 15's wiring keeps failed attempts; the raw recorder now carries the real status code, which
  also retires Task 12's hardcoded http_status = 200.
  Cost if wrong: more evidence rows per scan, pruned at 30 days like everything else.
  Carry to Task 15: SnapshotDateResolver still has no per-date try/catch, so a PermanentGoogleException
  probing one candidate date propagates instead of moving to the next. Pre-existing and correctly
  out of scope here; Task 15 owns the decision.
Task 13: review -> Needs fixes. 6 Important, 8 Minor. Reviewer traced every non-2xx and every
  empty-body shape and confirmed the core invariant holds: no path turns a failure into an empty
  report, and the client only ever calls restClient.get(). The findings are all at the edges.

  Ruling B16: #1 UPHELD. A 404 on page 2+ returns the rows accumulated so far with hasData == true,
  so the resolver accepts the date and every user on the dropped pages reads as "no activity" --
  precisely the false-dormancy failure this task exists to prevent, reached by a different door.
  404 is the "not landed" case only when pageToken == null.

  Ruling B17: #2 UPHELD. ResourceAccessException (socket reset, read timeout) is neither retryable
  nor permanent, so it escapes GoogleRetry unretried. Transient IO is the commonest transient failure
  in a long paginated scan and the one case backoff most obviously helps.

  Ruling B18: #3 UPHELD. File("src/main/kotlin") over a missing path yields an empty sequence, so the
  product's only structural read-only guarantee passes vacuously on a green build. A guard that can
  silently become a no-op is worse than no guard, because it is trusted.

  Ruling B19: #4 UPHELD, and the defect is MINE. My Ruling B3 told the implementer to allowlist the
  two resource hosts. The Directory API is ALSO served at www.googleapis.com/admin/directory/v1/...,
  which the allowlist silently permits -- a DELETE written against that alias passes the guard. The
  reviewer's shape is correct and mine was not: keep the bare "googleapis.com" check and SUBTRACT the
  OAuth host, so new hosts are denied by default rather than allowed by default.

  Ruling B20: #5 UPHELD. Both pagination tests use enqueue(), which serves responses in order
  regardless of path, and neither asserts the second request carried pageToken. Dropping the
  pageToken line would loop forever in production with both tests green.

  Ruling B21: #6 DECLINED, with reasoning. The reviewer says a misconfigured base URL or customer id
  makes every date 404 and the client "reports no activity domain-wide rather than failing". It does
  not: SnapshotDateResolver walks six candidates, sees hasData == false on all of them, and throws
  NoUsageDataException -- the scan FAILS, which is the behaviour we want. A 404 on a later sample
  date during stage 2 drops that date from fetchedDates and degrades confidence; it does not
  manufacture dormancy. No change. Cost if wrong: a misconfiguration surfaces as NO_USAGE_DATA rather
  than a more specific error, which is a diagnostics nicety, not a correctness gap.
Task 13: fix round 1 applied (ca08d47), 131 tests.
  Verified Ruling B19 by mutation rather than by reading, since the defect was mine: injected a
  DELETE to https://www.googleapis.com/admin/directory/v1/users/x -- the exact call my allowlist
  would have permitted -- and the architecture guard now FAILS (3 tests, 1 failed). Tree restored
  clean. The KDoc records that an allowlist was tried and rejected, so it is not reintroduced.
  Also confirmed the guard now asserts its source scan is non-empty, closing the vacuous-pass hole.
Task 13: fix round 1/5 (7 addressed, 0 open; commits f4ea88e..ca08d47). Re-review: no new breakage,
  declined finding confirmed behaviourally unchanged (KDoc only). Re-reviewer also noted the
  subtraction guard's only failure mode is a FALSE POSITIVE (denying a legitimate OAuth call written
  with a non-contiguous literal), which is the safe direction -- exactly why deny-by-default is the
  right shape and my allowlist was not.
Task 13: complete (commits 64843a8..ca08d47, review clean). 131 tests.
Task 14: dispatched (implementer, sonnet — roster stage; plan was schematic, dispatch expanded).
  BASE ca08d47. Fixture arithmetic for the committed figure: 204*1380 + 80*2200 + 30*2530 = 533,420
  minor = EUR 5,334.20 across 316 seats, with 2 Frontline unpriced.
Task 14: implementer returned DONE (5c3c93b, 135 tests) and disclosed adding @Component to
  PricingEngine so Spring could inject it into RosterStage.
  Ruling B22: REJECTED, addressed BEFORE review as a scope violation. The spec and Batch 1 both state
  the three engines are pure -- "no I/O, no Spring annotations, no ambient clock read" -- and that
  purity is what makes the product's entire differentiator exhaustively testable with no database,
  no network and no container. The annotation is behaviourally inert today, which is exactly why it
  is dangerous: nothing fails, and the next stage annotates DormancyEngine, then SavingsEngine, and
  the property is gone without a single test going red. Declaring the engines as @Bean factory
  methods in a config class gets the same injection with the engines left annotation-free.
  Cost if wrong: one config class instead of three annotations.
Task 14: minor (noted, no action): unpricedSeats does not classify a seat with zero licences. That
  matches SavingsEngine's rule -- a seat with nothing to price is neither priced nor unpriced -- and
  no such seat exists in the fixture. Consistent, not a gap.
Task 14: review -> Needs fixes. 1 Important, 4 Minor. Reviewer independently re-derived the fixture
  arithmetic (533,420 minor) and confirmed the crash-safety ordering, the load-prices-once behaviour,
  and that the rescan and unpriced tests genuinely discriminate. It also verified the @Bean
  remediation and that the new purity guard is scoped correctly -- RosterStage keeps its own
  @Component, since an orchestration stage is not a decision engine.
  Ruling B23: the Important finding UPHELD. Four tests and not one asserts realisable_now. The code
  reads `planType != ANNUAL_COMMITMENT`, which is right, but an accidental `==` would silently
  promise an Annual-Commitment customer savings their contract cannot deliver this month -- the exact
  failure CLAUDE.md Risk 1 names. Requiring assertions on BOTH branches with a second tenant.
  Ruling B24: Minor 1 -- a licence assignment naming a user absent from the roster currently hard-fails
  the stage. Keeping the hard fail: a licence we cannot attribute to a seat would otherwise vanish
  and understate committed spend, and silently wrong money is the one thing this product cannot do.
  But converting it from an accident into a documented decision. Cost if wrong: a deprovisioned-user
  edge case fails a scan loudly instead of skipping a row; loud is recoverable, silent is not.
Task 14: fix round 2 applied (76e27d3), 137 tests. realisable_now now asserted on all three PlanType
  branches from the PERSISTED column, and confirmed RED under a flipped comparison.
  Ruling B25: the implementer surfaced a cross-tenant seat.id collision -- seatIdFor hashes only the
  Google user id, so reusing one fixture across two tenants collides on the primary key. It worked
  around this in tests and flagged it rather than burying it, which is why I am seeing it at all.
  FIXING IT PROPERLY rather than accepting the workaround. Production risk today is genuinely nil
  (Google user ids are globally unique), but the seat PK's correctness currently rests on an external
  system's guarantee that appears nowhere in our schema, and a workaround in tests to dodge a
  production-shaped constraint is a smell. Two concrete near-term breakers: Task 17's cross-tenant
  isolation tests will want two tenants over one fixture, and a self-serve product that wants to show
  the number before install will eventually seed synthetic demo tenants. Adding tenantId to the
  derivation and to ScanConfig. Six call sites, two of them in Batch 1 -- sanctioned.
  Cost if wrong: a signature change across six sites and a spec amendment, all before Batch 3 exists.
Task 14: fix rounds 2-3 (3 items addressed, 0 open; commits d0b6c2f..d6a7d55). Re-review confirmed
  ScanConfig.tenantId is actually USED rather than merely carried, no straggler single-arg call
  remains, and the two-tenant test genuinely reaches the collision path.
Task 14: complete (commits ca08d47..d6a7d55, review clean). 138 tests.
Task 15: dispatched (implementer, sonnet — dormancy stage + orchestrator; plan schematic, expanded).
  BASE d6a7d55
Task 15: implementer returned DONE (7c04c98, 149 tests, 916.90 confirmed end to end) and flagged that
  savings_line means two different things at two times for the same job id. Verified: RosterStage
  writes ALL priced licences (committed spend), DormancyStage later overwrites with only DORMANT ones
  (reclaimable).
  Ruling B26: FIXING STRUCTURALLY, before Task 17 exists to read it. Between ROSTER_READY and
  COMPLETE the savings_line table asserts that every licensed seat is reclaimable. A savings endpoint
  polling mid-scan -- which is exactly what the two-stage paint invites -- would tell an admin they
  can save their entire Workspace bill. That is the catastrophic misreading this product is built to
  prevent, and relying on every future reader to check job status first is not a guard, it is a hope.
  savings_line now means one thing only: a dormant seat's reclaimable licence line, written solely by
  stage 2. The roster's committed-spend figure moves onto scan_job as its own columns, where it cannot
  be mistaken for a saving. Editing V1 again is consistent with Ruling B7; nothing is deployed.
  Cost if wrong: a schema edit plus changes in two stages and one test, all pre-release.
  Implementer's other calls accepted: SnapshotDateResolver left unchanged (justified in report),
  ReclamationResult extended with signalsBySeat rather than recomputing.
Task 15: review -> Needs fixes. 3 Important, 5 Minor. Reviewer traced every exit of runNow and
  confirmed the dangerous half is right: empty and unfetchable dates are distinguished end to end,
  no failure path emits a verdict, and the savings_line separation has exactly one production writer
  filtered to DORMANT. It also endorsed both implementer decisions (SnapshotDateResolver unchanged,
  signalsBySeat not recomputed).
  Ruling B27: #1 UPHELD. RosterStage gets the RAW client in the shipped path while the TEST wraps it
  -- so the tested path is not the shipped path, and the committed figure has no scan_evidence behind
  it, leaving Rule 9 unbacked for the number shown first. Compounding it, the roster is fetched TWICE
  per scan (stage 1, then again inside ReclamationCalculator), doubling Google quota and letting the
  committed and savings figures come from two different reads that can disagree. Fixing both: wrap
  once in runPipeline, and pass stage 1's roster into stage 2 so there is exactly one read.
  Ruling B28: #2 UPHELD, and the dangerous direction is the one the reviewer names second: if
  markFinished throws, the job is marked FAILED with a complete and correct result set behind it.
  Any reader showing "the latest job's savings" without hard-filtering on status would publish a
  figure from a scan the system calls failed. One transactional unit, and the catch path deletes this
  job's rows before markFailed.
  Ruling B29: #3 UPHELD. A throwing markFailed, or a RejectedExecutionException after jobs.create,
  strands a job at QUEUED forever with no reaper anywhere in the batch, and the UI polls indefinitely.
  Ruling B30: #7 CARRIED TO TASK 17, not fixed here. A PARTIAL job legitimately carries a real euro
  figure built on degraded verdicts. That is correct behaviour for this task, but Task 17 must not
  render a PARTIAL total the way it renders a COMPLETE one.
Task 15: fix round 2 applied (b3f2994), 154 tests, anchors unchanged. Implementer flagged that
  @Transactional on DormancyStage.run now spans the GOOGLE NETWORK CALLS, not just the three writes.
  Ruling B31: MY ERROR. My fix message offered "@Transactional on DormancyStage.run, or a single
  transactional method on the repository" and the first option is wrong: a scan's HTTP round trips
  take tens of seconds, so that boundary pins a pooled DB connection open for the whole fetch. With a
  default HikariCP pool of 10, ten concurrent scans exhaust the pool and every other request in the
  application blocks behind them -- including the polling the two-stage paint depends on. The
  implementer took an option I offered and was right to flag the consequence rather than leave it.
  Correcting to the second option: fetch and compute outside any transaction, then persist all three
  result sets inside ONE transactional repository method. Same atomicity, no connection held across
  the network. Cost if wrong: a method boundary moves; no behaviour change to the writes themselves.
Task 15: fix rounds 2-3 (5 items addressed, 0 open; commits 2faa759..4254100). Re-review independently
  confirmed the self-invocation reasoning is correct Spring behaviour, and -- the part that matters --
  that the trap is DOCUMENTED in saveScanResults' KDoc: removing the outer annotation believing the
  three inner ones still cover it would make atomicity vanish entirely, since their advice is bypassed
  the same way. Implementer corroborated empirically with a captured stack trace rather than asserting.
Task 15: complete (commits d6a7d55..4254100, review clean). 154 tests.
Task 15: CARRY-FORWARD: no stale-job reaper exists anywhere in the batch (explicitly out of scope).
Task 16: dispatched (implementer, sonnet — OAuth; plan schematic, dispatch expanded). BASE 4254100
Task 16: implementer returned DONE (d424dfd, 168 tests, ArchitectureTest still passing) and disclosed
  sourcing googleCustomerId from the ID token's `hd` (domain) claim rather than Google's real C-id.
  Ruling B32: REJECTED, addressed before review. Verified the consequence: HttpGoogleWorkspaceClient
  passes customerId straight into `?customer=` on Directory and `?customerId=` on Licensing. Google's
  Directory API expects the customer's unique C-id or the literal `my_customer` there -- a DOMAIN is a
  different parameter entirely -- so the first real scan against a live tenant would 4xx on every call.
  Second, smaller problem: a Workspace customer can own several domains, so keying tenants on the
  domain would split one paying customer into several tenants with separate scans and separate figures.
  Fix uses NO new scope and so carries no budget implication: Directory users.get on the admin's own
  email returns `customerId`, and admin.directory.user.readonly is already granted. Cost if wrong: one
  extra HTTP call at consent time, on a path that already makes several.
Task 16: review -> Needs fixes. 2 Important, 8 Minor. Reviewer traced every path a secret can take
  and found none -- including checking Jackson 2.17's INCLUDE_SOURCE_IN_LOCATION default, because a
  wrapped parse exception is built from a server-controlled body. It also confirmed the commissioned
  customer-id fix fails closed on every branch with no domain fallback.
  Ruling B33: #1 UPHELD. No Spring Security is on the classpath, so nothing rotates the session id on
  login. An attacker who can plant a session cookie holds one that becomes authenticated the moment
  the victim finishes consent, and then reads that victim's licence data. One line to fix.
  Ruling B34: #2 UPHELD, and it is the SAME hole as my Ruling B19 error, relocated. Two new constants
  files exist so GoogleOAuthService -- which contains `.post(` -- holds no "googleapis.com" literal.
  ArchitectureTest is textual and file-scoped, so a future .post( or .patch( against adminBaseUrl in
  that file now passes the build silently. That is a carve-out moved where the test cannot see it,
  not a stricter rule. Moving the Directory read into the google/ package, where the host literal
  already lives and only .get( is used -- which also fixes the real separation problem: the OAuth
  service currently owns token exchange, JWT decoding AND a Workspace resource read.
  Ruling B35: folding in four minors -- constant-time state compare, the declined-consent message
  (a blank "invalid state" error at the exact moment onboarding must feel effortless), the log test
  exercising only happy paths when the failure branches are the ones built from server input, and
  the granted-scope check so a partial grant fails at consent rather than as a 403 mid-scan.
Task 16: fix round 2 applied (b5f68cb), 176 tests. Verified Ruling B34 by mutation myself, since this
  hole has now appeared twice in one batch from opposite directions: inserted a DELETE to
  admin.googleapis.com inside GoogleOAuthService and the guard FAILED the build, where before the fix
  that file carried no googleapis.com literal and was invisible to it. GoogleAdminHost.kt deleted,
  Directory read moved to google/GoogleCustomerIdResolver.kt. OAuthScopes.kt kept deliberately --
  inert scope data, never a call target. Tree restored clean.
Task 16: fix round 2 re-review -> all 7 items addressed, no Critical/Important breakage. Re-reviewer
  independently validated keeping OAuthScopes.kt by reading the guard's actual logic: it hides nothing
  a mutating call could TARGET, unlike GoogleAdminHost.kt which hid a resolved host. Correct distinction.
  Ruling B36: the re-reviewer's Minor is a real narrowing and I am fixing it. The missing-scope check
  runs in the controller AFTER exchange() returns, but GoogleCustomerIdResolver runs INSIDE exchange()
  and itself needs admin.directory.user.readonly. So if an admin declines exactly that scope -- the
  most likely partial grant, since it is the one a cautious admin balks at -- the resolver 403s first
  and the admin gets a whitelabel 500 instead of "missing: admin.directory.user.readonly". The guard
  works for every case except the one it most needs to cover, which is the recurring shape of this
  whole session. Moving the check before the resolver call. Cost if wrong: a reordering inside one
  method, no interface change.
Task 16: fix round 3 applied (b57e07c), 177 tests. Scope check now inside exchange() before the
  Directory lookup, throwing PartialScopeGrantException; the new test proves the Directory endpoint
  is never called on a partial grant (server.requestCount == 1) rather than just asserting the message.
Task 16: complete (commits 4254100..b57e07c, review clean). 177 tests.
Task 16: minor (deferred): whitelabel 500 on exchange failure; raw IllegalArgumentException from
  base64 decode; undifferentiated invalid_grant message; no MockMvc servlet round trip; no
  session cookie secure/same-site config in application.yml (check before EU deployment).
Task 17: dispatched (implementer, sonnet — REST API; plan schematic, dispatch expanded). BASE b57e07c
Task 17: implementer returned DONE (09201de, 205 tests, 916.90 EUR served over real HTTP) and
  disclosed that the tenant-mismatch -> 404 mapping matches a SUBSTRING of ScanJobRepository's
  require() message.
  Ruling B37: FIXING before review. This is the session's recurring shape once more -- a guard that
  can silently stop guarding. The mapping couples an authorization outcome to a string literal in a
  different file; reword that message and cross-tenant mutation quietly becomes 400 Bad Request
  instead of 404, and nothing fails. Replacing require() in the three mutators with a typed
  TenantMismatchException the handler matches on type. The repository is the right place for it: it
  is the layer that knows the mismatch happened.
  Cost if wrong: a new exception type and three call sites, no interface change.
  Implementer's other calls accepted: SeatRow collapsing multi-line seats into one aggregate is
  documented and unexercised by the fixture (deferred minor); the background-thread/truncate race it
  found and fixed during self-review was a real one.
Task 17: review -> Needs fixes. 3 Important, 7 Minor. Reviewer confirmed all five named requirements
  genuinely met, traced tenant scoping through every handler including the three reads behind
  /seats/{id}/evidence, and verified pagination ordering is total so ties are impossible.
  Ruling B38: #1 UPHELD and it is the most serious. SeatPageDto serves per-seat euro figures with no
  job status, no snapshot date and no degraded signal, so a PARTIAL page is byte-identical in shape
  to a COMPLETE one and a client summing the column gets a confident total. Worse, it ignores
  realisable_now and planType entirely, so an ANNUAL_COMMITMENT customer sees monthly figures they
  cannot realise this month -- CLAUDE.md Risk 1 verbatim, at the endpoint the UI will actually render
  as a table. The savings DTO was hardened against exactly this and the seats endpoint was not.
  Ruling B39: #2 UPHELD. /seats/{id}/evidence returns the whole job's evidence while its own DTO
  claims the rows behind THIS seat's verdict. scan_evidence has no seat_id, so the schema cannot
  narrow it -- which makes the DTO's claim false rather than merely imprecise. Renaming it to what it
  is and capping it; an uncapped @JsonRawValue inline of every usage report is a multi-megabyte
  response held fully in heap on any real domain.
  Ruling B40: #3 UPHELD. A blanket IllegalArgumentException -> 400 echoing e.message turns an internal
  invariant breach (Money negative, currency mismatch) into "your request was bad", with the internal
  message in the body. Same coupling class the commissioned fix just removed on the tenant path.
  Ruling B41: #7 -- keeping read-time evaluation against TODAY's plan, because the admin's question is
  "what can I release now", and documenting it. realisable_now stays written for history.
Task 17: fix round 2 (6 items addressed, 0 open; commits e4c494e..3de41e9). Re-review confirmed the
  degraded count is computed from the SAME repository call and predicate as the savings endpoint
  rather than a second implementation, and checked Spring Boot's server.error.include-message default
  (never) rather than assuming the dropped blanket handler leaks nothing.
Task 17: complete (commits b57e07c..3de41e9, review clean). 209 tests.
  Residual one-liner folded into Task 18 rather than spending a round trip: evidenceForSeat still
  returns 404 for a stale-tenant session where the other three now return 401. My "401 everywhere"
  wording covered it; the implementer scoped to the four handlers the finding named. Both readings
  are defensible -- the fix is one line and Task 18 touches the same layer.
Task 17: minor (deferred): degraded-verdict count computed inline at two call sites with identical
  logic; a future edit to one could diverge silently.
Task 18: dispatched (implementer, sonnet — export + settings, final task). BASE 3de41e9
Task 18: review -> Needs fixes. 1 CRITICAL, 1 Important, 4 Minor. First Critical of either batch.
  Ruling B42: CRITICAL UPHELD -- CSV formula injection. csvEscape implements RFC 4180 quoting and
  nothing else, so a field BEGINNING with =, +, - or @ passes through verbatim. primary_email and
  org_unit_path both come straight from Directory data and are influenceable by anyone who can create
  or rename a user or OU. A local part like =cmd|'/c calc'!A1 contains no comma, quote or newline, so
  quoting never triggers. The product explicitly designs this file to be opened in a spreadsheet and
  emailed around, so the realistic failure is an admin double-clicking a download and Excel executing
  a payload. RFC 4180 quoting does not address this and is easy to mistake for a defence -- quoting a
  cell does not stop a leading = being parsed as a formula.
  NOTE: I did not put this in the dispatch. I thought of it only when reading the result and added it
  to the review prompt as a named risk. The fix is cheap; missing it entirely would not have been.
  Ruling B43: Important UPHELD -- upsertOverride and recomputeLatestJob are two auto-committing
  operations with no transaction spanning them. A failed recompute leaves the admin's declared price
  durably stored with stale figures behind it and only a 500 as signal. This batch already documented
  exactly this class of problem at length for stage 2; the settings path deserves the same treatment.
Task 18: fix round (4 addressed, 0 open; commits 3ce04c5..7ebb8e9). Re-review confirmed the trigger
  set matches OWASP exactly, the order is neutralise-then-quote, and the "does this corrupt a negative
  number" risk is moot because Money.init enforces minorUnits >= 0 -- traced, not assumed. The
  rollback test uses @SpyBean to throw on the LAST write inside the transaction and asserts the
  override is absent afterwards, proving rollback rather than a propagated 500.
Task 18: minor (deferred): PriceOverrideRequestDto has no positivity validation, so a negative
  monthlyPriceMinor fails at Money.init as a 500 rather than a clean 400. Adjacent to the
  BadRequestException work in Task 17.
Task 18: complete (commits 3de41e9..7ebb8e9, review clean). 231 tests.

ALL 10 BATCH 2 TASKS COMPLETE. 231 tests. 916.90 EUR served over HTTP from a Postgres-backed scan.

## Final whole-branch review: Fix before merge. 0 Critical, 10 Important.

Ruling B44: Important #1 UPHELD, and it is a failure of MY OWN follow-through. Ruling B13 committed
  Task 13 to exposing a raw recorder and "the pipeline wires it to EvidenceRepository". Task 13 built
  the parameter; NOTHING in src/main ever passes it. Against a live domain, scan_evidence holds our
  parsed view and nothing else -- exactly the weakening of Rule 9 that B13 existed to prevent -- and
  http_status is hardcoded 200, so a 404, a 429 and a 500 all record as success and the API serves
  that fabricated 200. I closed T12's http_status minor on the strength of work that never landed.
  No test could catch it: the unit tests inject a recorder directly, and the 916.90-over-HTTP test
  runs through the fake.
Ruling B45: #2 UPHELD. An override in the wrong currency is stored, silently dropped by
  PricingEngine's currency guard, and the admin gets 204 with an unmoved figure still labelled
  LIST_PRICE_ESTIMATE. The only place in the money path where a figure is MISATTRIBUTED.
Ruling B46: #3 UPHELD. prune() has no caller and @EnableScheduling is absent, so spec §13's 30-day
  retention is unimplemented and full Directory responses -- every employee's email, OU, last-login --
  are retained indefinitely by an EU-hosted product. The test calls prune directly, so it passes while
  production does nothing.
Ruling B47: #4 UPHELD. GoogleRetry's own KDoc says a date that cannot be fetched is dropped and
  degrades confidence; the caller does not drop it, so PARTIAL is reachable only via an EMPTY report.
  One transient 429 after five backed-off retries discards a scan holding four-fifths of its evidence.
  Safe direction, wrong outcome.
Ruling B48: #5 UPHELD IN PART. sku_price is never seeded, so a fresh deploy serves realisableNow = 0
  on a COMPLETE job -- the one state the DTO says may mean a genuine zero. Doing the STRUCTURAL half
  now (null when dormant seats exist but nothing priced). NOT inventing seed prices: Rule 3 forbids a
  guessed rate, and real list prices are a research task already recorded as launch-gating.
Ruling B49: #6-#10 UPHELD -- log guard to TRACE, session cookie hardening, HTTP timeouts, a minimal
  stale-job reaper, and unpricedSkuCount so a partly-priced seat stops rendering as complete.
Ruling B50: dropping seat_activity.raw_value per the reviewer's triage -- scan_evidence already holds
  the raw parameter values, and a column that is always null is a lie in the schema.
Final fix wave applied (82263dc): 248 tests, 0 failures, verified on a clean build. Both anchors
  unchanged (916.90 EUR, 533,420).
  THE BEST VINDICATION OF THE PROCESS IN EITHER BATCH: item 6 -- strengthening the log-leak guard from
  INFO to TRACE -- immediately exposed a REAL, previously-invisible credential leak. Spring's
  DefaultRestClient logs the full form body at DEBUG, including the client secret and the refresh
  token, on every token exchange and every silent refresh. That guard had been deferred as a Minor
  across two separate reviews on the reasoning that it was "only" a coverage gap. It was not: it was
  a blindfold, and the leak it was hiding was live. The implementer confirmed the emitting logger's
  identity against the shipped spring-web jar rather than assuming, pinned the level in code (because
  GoogleOAuthServiceTest constructs the service with no Spring context) and backed it in
  application.yml for the real context.

## Final fix wave re-review: all 11 addressed, but the wave INTRODUCED 3 problems.

Credential leak independently CONFIRMED: reviewer disassembled spring-web-6.1.14.jar and read
  DefaultRestClient$DefaultRequestBodyUriSpec.logBody -- `if (logger.isDebugEnabled())` appending the
  body VERBATIM, no truncation, no TRACE gating -- and confirmed the emitting category is exactly the
  logger the fix pins. The client secret and every tenant refresh token were one logging.level change
  away from the log file. Verified, not taken on trust.

Ruling B51: adjudicating the three regressions the wave introduced, and ruling on all three rather
  than parking them, because each is load-bearing and each is in code THIS wave added:
  (a) The now-live raw recorder hands Google's LITERAL body to a `jsonb not null` column via ?::jsonb.
      An HTML 502 page, or the empty string performGet returns on a null exchange, raises -- and the
      resulting DataAccessException is not retryable, so the exact transient the retry logic exists
      for now aborts the scan with no evidence written. My fix turned a recoverable blip into a hard
      failure.
  (b) The reaper has no status predicate, so a genuinely-running job can be reaped mid-flight, its
      results deleted, and then flipped back to COMPLETE by the live pipeline's own markFinished --
      a COMPLETE job serving EUR 0.00, which is precisely the failure item 5 existed to prevent.
  (c) Item 4 removed the last failure for "no usage data fetched at all": if every sample fetch throws
      while the resolver probe succeeded, `fetched` is empty, nothing throws, verdicts persist and the
      job lands PARTIAL. No fabricated dormancy -- every seat is UNKNOWN -- but a scan resting on zero
      usage evidence is now presented as a result rather than failing.
  This is a tightly scoped correction of regressions, not a second wave of new work.

Correction round applied (4abab3f): 257 tests, 0 failures, anchors unchanged. All three regressions
  plus the SavingsEngine consistency nit fixed.
Ruling B52: PARKING the residual reaper race rather than opening a third round. The reaper still
  deletes results unconditionally BEFORE its now-guarded markFailed, so an interleave where the
  delete lands between the live pipeline's saveScanResults and its markFinished could still strip a
  genuinely COMPLETE job's results. It is real. It is also a millisecond window that requires a
  30-minute-old job still running, and the fix -- having the reaper mark FAILED first and delete only
  on a successful guarded update -- INVERTS the delete-before-mark invariant the rest of the batch
  relies on. Inverting an invariant deserves deliberate thought, not a rushed change at merge time.
  Recommended fix recorded for Batch 3; the window is far narrower than the bug it replaced.
  Cost if wrong: one job in an extreme interleave shows COMPLETE with no results, which the
  unpricedDormantSeatCount and the null-not-zero savings branch both make visible rather than silent.

BATCH 2 COMPLETE. 257 tests, 0 failures, 28 commits. 916.90 EUR served over HTTP; 533,420 committed.
```
