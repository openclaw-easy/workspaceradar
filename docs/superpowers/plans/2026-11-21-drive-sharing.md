# Drive sharing (#16) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:subagent-driven-development (or superpowers:executing-plans).
> Tasks are bullet specs, not code: write the tests named, make them pass, keep to the interfaces given.

**Spec:** [`docs/superpowers/specs/2026-11-21-drive-sharing-design.md`](../specs/2026-11-21-drive-sharing-design.md). The
spec wins on wording, this plan on names and order, and the §9 live answers win over both. **Rulings:**
`docs/decisions/2026-11-21-drive-sharing-rulings.md` (650 onwards). Add a ruling for every decision the build makes that
the spec does not.

## Global Constraints

- No new OAuth scope, no consent-screen change, never a Drive scope (Rule 1). `ArchitectureTest` gains the Drive guard
  and keeps its three writes (Rule 8). Not a use signal (Rule 2). No savings figure, verdict or price moves.
- **`doc_title`, `doc_id` and shared drive names never reach a table, an evidence row, a log line, an exception message,
  a DTO or the briefing facts.** Outside people are kept as domains only.
- An optional read never fails a scan. Unknown (UNREAD, REFUSED, PARTIAL, SILENT) is never "none" and never resolves a
  finding. The new client method has a default that answers UNREAD `NOT_SUPPORTED` and never throws.
- `DRIVE_SHARING_ENABLED` is false by default: off means no request, no row, no surface.
- Migration **V47** only, expand-only (`MigrationSafetyTest`); tables cascade from `tenant` and the scan (V9 composite
  FKs). If #14 merges first, renumber to the next free version, and the E2E step likewise.
- Copy is the spec's, verbatim. The email names nobody and no outside domain.
- Gates per task: `cd backend && ./gradlew check --no-daemon` (JaCoCo 80 %, needs Docker). Frontend tasks also run
  `cd frontend && npm run build && npm run lint && npx vitest run --coverage` (80 %). Before any deploy:
  `scripts/e2e-server.sh` and `docs/E2E.md` step 14 (owner's rule), then the spec §9 live checks, with check 1 as the gate.
- Commits: explicit paths only. Doc-only commits carry `[skip ci]`. Every message ends
  `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Never the owner's phone number or address, anywhere,
  including fixtures.

## Review Focus

1. Canaries: `DriveSharingPrivacyTest` proves no title, file id, shared drive name or outside local part is in any table, evidence row, log (TRACE) or DTO.
2. Caps and budget: no request starts past 120 s or 40 pages; a cut name is PARTIAL with "at least", never "none".
3. Coverage: a SILENT or UNREAD SKU never reads "none" and never resolves `DRIVE_FILES_PUBLIC`.
4. Classification (§2.4): one file once per kind per owner; internal shares and outside-owned files never counted.
5. Flag off: no `applications/drive` request, no section, part, chip or kind, and open findings hidden, not resolved.

---

## Batch A: the read (Tasks 1–3)

### Task 1: V47, repository, retention

**Files:** `backend/src/main/resources/db/migration/V47__drive_sharing.sql`; new `persistence/DriveSharingRepository.kt`;
modify `scan/RetentionScheduler.kt` and `scan/ScanFailureWriter.kt`.

- Interfaces:
  - `enum class DriveOwnerKind { SEAT, SHARED_DRIVE, UNMATCHED }`
  - `data class DriveOwnerRow(val kind: DriveOwnerKind, val seatId: UUID?, val publicFiles: Int, val linkFiles: Int, val publishedFiles: Int, val outsideFiles: Int, val viaFolder: Int, val folders: Int, val restrictedAgain: Int, val outsideMembers: Int, val outsideDomains: List<String>, val moreDomains: Int, val firstAt: Instant, val lastAt: Instant)`
  - `data class DriveNews(val since: Instant?, val firstLook: Boolean, val public: Int = 0, val link: Int = 0, val published: Int = 0, val outside: Int = 0, val outsideDomains: Int = 0, val members: Int = 0, val incomplete: Boolean = false, val notCovered: List<String> = emptyList())`
  - `data class DriveSharingScanRecord(val fetched: Boolean, val unavailableReason: String?, val windowStart: Instant, val windowEnd: Instant, val read: Set<String>, val partial: Set<String>, val unread: Set<String>, val notReadable: Set<String>, val eventsSeen: Int, val outsideOwnerEvents: Int, val coverage: Map<String, SkuCoverage>, val news: DriveNews, val boundaryKeys: List<String>, val boundaryComplete: Boolean)`; `enum class SkuCoverage { LOGGED, SILENT, NO_SIGNAL, UNREAD }`
  - `DriveSharingRepository.save(tenantId, jobId, scan, owners)`, `scan(tenantId, jobId)`, `owners(tenantId, jobId)`, `previousFetched(tenantId, beforeJobId): DriveSharingScanRecord?` (latest earlier non-FAILED scan with `fetched`), `pruneOwners(olderThan: Instant)`, `clearBoundaries(olderThan: Instant)`
- Behaviour: spec §4.4 and §4.5, exactly, with the checks and the `unique nulls not distinct`. Domains are sorted and capped
  at 10 with `more_domains`. Boundary keys are capped at 1,000, else `boundaryComplete=false`.
- Tests: `V47MigrationTest` (applies on a V46 database with rows; check violations refused); round trips; cross-tenant
  reads empty; cascade on disconnect and on scan prune; `pruneOwners` at 180 days and `clearBoundaries` at 30;
  `ScanFailureWriter` cleanup.

### Task 2: the client read and its evidence

**Files:** new `google/DriveLogEvents.kt`, `google/DriveSharingEvidence.kt`; `google/GoogleWorkspaceClient.kt`,
`HttpGoogleWorkspaceClient.kt`, `RecordingGoogleWorkspaceClient.kt`, `GoogleModel.kt`.

- Interfaces:
  - `object DriveLogEvents { val NAMES: List<String> /* the 8, spec §2.1 order */; val PARAMETERS: Set<String> /* §4.2 */; val HIERARCHY: Set<String>; val LINK_NAMES; val PUBLISH_NAMES; val OUTSIDE_NAMES; val MEMBER_NAMES }`
  - `data class DriveEvent(val key: String, val name: String, val at: Instant, val actorEmail: String?, val actorCallerType: String?, val fileRef: String?, val docType: String?, val owner: String?, val ownerIsSharedDrive: Boolean, val params: Map<String, String>)`. `fileRef` is the per-call ordinal (`f1`…), and the raw id never leaves the client.
  - `enum class DriveNameRead { READ, PARTIAL, UNREAD, NOT_READABLE }`
  - `data class DriveSharingListing(val events: List<DriveEvent>, val readByName: Map<String, DriveNameRead>, val reasonByName: Map<String, String>, val refused: String?, val coverageEvents: Map<String, ProbeResult>)`; `data class ProbeResult(val read: Boolean, val ownFileSeen: Boolean, val reason: String?)`
  - `fun getDriveSharingEvents(start: Instant, budget: Duration, probeEmails: () -> List<String>, ownDomains: Set<String>): DriveSharingListing = DriveSharingListing.unavailable("NOT_SUPPORTED")`. `probeEmails` is called after the main read and given the owners seen, so the stage chooses the probes (spec §3.4).
  - `DriveSharingRead.BUDGET = 120 s`, `MAX_PAGES_PER_NAME = 10`, `MAX_PAGES = 40`, `MAX_PROBES = 9`, `PROBE_RESULTS = 100`
- Behaviour: spec §2.1–2.2 (mask, paging, per-name and per-scan caps, the budget checked before every request, and the
  failure classes: scope → `PERMISSION_DENIED`, first-name refusal → `refused` with `HTTP_{status}:{reason}` only, retry
  budget once). `doc_id` → `fileRef` through one per-call map. `DriveSharingEvidence.rebuild(body, name, refs, ownDomains,
  kept: (JsonNode) -> Boolean)` keeps only counted events, adds `radarEventsOnPage`/`radarEventsKept`, rewrites `owner`,
  `actor.email` and `target_user` as §4.3 says, and drops `doc_title`. The probe's rows keep `id.time` and `radarOwnFile`
  only. No Google body ever goes into an exception message.
- Tests: `HttpGoogleWorkspaceClientDriveTest` with MockWebServer. It covers 8 requests in order, each with `eventName` and
  the mask; page 11 → PARTIAL with pages 1–10 parsed; a 40-page total → the rest `PAGE_CAP` with no request; a fake clock
  past 120 s → `TIME_BUDGET` with no request; 403 `insufficientPermissions` → `PERMISSION_DENIED` and no more requests;
  403 `forbidden` on name 1 → `refused`, nothing else asked; 400 on name 7 → NOT_READABLE; a 503 storm → one retry budget;
  `multiValue` and `boolValue` parameters. `DriveSharingEvidenceTest`: the canary title and id are absent; an outside actor
  and sharee become `***@domain`; a shared drive owner becomes `"[shared drive]"`; uncounted events are dropped and the
  page totals kept.

### Task 3: `DriveSharingStage`, coverage, news, orchestrator, flag

**Files:** new `scan/DriveSharingStage.kt`, `drive/DriveClassifier.kt`, `drive/DriveAggregator.kt`; `scan/ScanOrchestrator.kt`;
`config/FeatureGates.kt` (`driveSharing(tenant)`), `application.yml` (`licencereclaim.drive-sharing.enabled:
${DRIVE_SHARING_ENABLED:false}`).

- Interfaces:
  - `enum class DriveKind { PUBLIC, LINK, PUBLISHED, OUTSIDE, MEMBER_OUTSIDE, NARROWED_LINK, NARROWED_PUBLISH }`
  - `object DriveClassifier { fun classify(e: DriveEvent, ownDomains: Set<String>): Classified? }`; `data class Classified(val kind: DriveKind, val outsideDomain: String?, val memberAddress: String? /* memory only */)`
  - `object DriveAggregator { fun owners(events: List<DriveEvent>, seats: Map<String, UUID>, ownDomains: Set<String>): Aggregate; fun news(events, previous: DriveSharingScanRecord?, readNow: Set<String>, windowEnd: Instant): DriveNews; fun boundary(events, windowEnd): Pair<List<String>, Boolean> }`
  - `DriveSharingStage.run(tenant, job, client, roster, driveActive: Map<UUID, Instant>)`, `recordUnavailable(tenant, job, reason)`
- Behaviour: spec §2.3–2.5 and §3.4. Classification is the §2.4 table row for row. Aggregation counts files once per kind
  per owner, plus `via_folder`, folders, restricted again and distinct outside members. Coverage: an SKU is LOGGED from the
  main read; otherwise up to 3 Drive-active seats per SKU are probed, 9 at most. "New on S" uses the boundary keys, falls
  back per name, and handles a first look. The stage runs last, behind `stillInFlight`, with its own try/catch and
  `DRIVE_SHARING_STAGE_ERROR`, only when `FeatureGates.driveSharing(tenant)` is on. One INFO line holds codes only.
- Tests: `DriveClassifierTest`, table-driven over every §2.4 row and the edge cases in spec §9. `DriveAggregatorTest`:
  once per kind, folders, `via_folder`, restricted-again order, owner kinds, two seats on one address, outside owners
  skipped. `DriveNewsTest`: the boundary, a capped boundary, an unread name in P, a first look.
  `DriveSharingStageTest`: SILENT, NO_SIGNAL, the probe cap, a stage throwing leaves the scan COMPLETE, flag off makes no
  call. `DriveSharingPrivacyTest` (Review Focus 1), end to end through the stage and repository with captured logs at
  TRACE.

## Batch B: agent and API (Tasks 4–5)

### Task 4: finding, review, briefing part, Home lead

**Files:** `agent/AgentModel.kt`, `FindingProducers.kt`, `FindingInputsLoader.kt`, `ProposalRules.kt` (`CONSOLE_HOME`),
`ProposalText`, `BriefingFacts.kt`, `BriefingTemplate.kt`, the facts builder, `SampleBriefing.kt`,
`api/AgentController.kt` (`LEAD_ORDER`), the routine's subject suffix, `backend/src/test/kotlin/com/licencereclaim/ArchitectureTest.kt` (Drive guard).

- Interfaces: `FindingKind.DRIVE_FILES_PUBLIC`. `FindingInputs` gains `drive: DriveSharingScanRecord?`, `driveOwners:
  List<DriveOwnerRow>`, `driveUnknownSeats: Set<UUID>`. `ProposalText.drivePublic(d: DriveFindingDetails, address: String,
  sharedDrive: Boolean, settingsOpen: Boolean)`. `BriefingPart.DRIVE_SHARING` goes between `FLAGGED` and `PROPOSE`, and
  `BriefingFacts.drive: BriefingDrive = BriefingDrive.empty`. `BriefingTemplate.driveLead(d)` and `driveHeadline(domain)`.
- Behaviour: spec §6.1–6.4, verbatim. The raise, update and resolve rules; the kind is unavailable when the read is not
  fetched or the flag is off; per-seat unknown for SILENT and UNREAD SKUs; once per finding through `raisedReviewKeys`. Not
  in `MODEL_PARTS`. The quiet-week rule counts the part, and `stable()` clears it. With the flag off, the kind is hidden as
  ruling 542 hides settings kinds.
- Tests: `FindingProducersTest` (raise per owner and per shared-drive actor; restricted-again only → none; PARTIAL with
  complete names resolves; incomplete names, SILENT, REFUSED keep open; outside-only → none). `ProposalRulesTest` (texts
  verbatim, plurals, "at least", the settings clause). `BriefingTemplateTest` (each bit, order, first look, partial and
  not-covered sentences, headline alone). `BriefingPrivacyTest` (no address, no domain). `ArchitectureTestTest`, or the
  guard's own fixture: a file naming `drive.googleapis.com` fails.

### Task 5: endpoint and the Ask chip

**Files:** new `api/DriveSharingController.kt`, `api/dto/DriveSharingDto.kt`; `api/SessionController.kt`
(`driveSharingEnabled`); `ask/AskModel.kt`, `ask/SecurityAnswers.kt`, `ask/AskText.kt`, `ask/AskService.kt`.

- Interfaces: `GET /api/v1/scans/{jobId}/drive-sharing` → `DriveSharingDto(state: String /* READ, PARTIAL, REFUSED,
  UNREAD, OFF, WAITING */, windowStart, rows: List<DriveOwnerDto>, partialKinds: List<String>, notCovered: List<String>,
  unreadCoverage: List<String>, refusedReason: String?, settingsDriveOpen: Boolean)`.
  `AskQuestion.DRIVE_SHARED_OUTSIDE(AskGroup.SECURITY)`, related both ways with `FORWARDING_OUTSIDE`.
- Behaviour: the Security screen's entitlement; another tenant's scan answers 404. Rows are ordered as spec §5 says.
  `partialKinds` uses words, not event names. The Ask chip states follow spec §6.5.
- Tests: `DriveSharingControllerTest` (each state; tenant isolation; flag off → `OFF`; the DTO has no field that could
  carry a title or id); `AskDriveTest` (ANSWERED, none, PARTIAL "at least", UNKNOWN).

## Batch C: frontend (Task 6)

### Task 6: Security section, Home, Ask

**Files:** `frontend/src/api/types.ts`; new `screens/DriveSharingSection.tsx`, `lib/driveSharing.ts` (copy);
`screens/Security.tsx` (after `ForwardingSection`, anchor `drive-sharing`), `screens/Home.tsx` (lead link, chip),
`screens/Settings.tsx` (mute choice), the Ask chip's list.

- Behaviour: spec §5 and §3.5 copy, verbatim. "At least" under PARTIAL; the gmail label; the per-row notes only above
  zero; the always-on line under the list; the settings link only with `settingsDriveOpen`; nothing rendered with
  `driveSharingEnabled` false or state `OFF`; light and dark tokens; columns collapse at `xs`.
- Tests (Vitest and Testing Library): every state; a row of each owner kind; plurals; the folder and restricted notes;
  absent with the flag off; Security rendered with every section, headings in order.

## Batch D: e2e and documents (Task 7)

### Task 7: stub, step 14, documents

**Files:** `backend/src/e2e/kotlin/e2e/GoogleStub.kt`, `StubDomain.kt`, `E2eServer.kt` (`E2E_DRIVE_SHARING`),
the e2e status endpoint (`driveSecretStored`, beside `recoveryValueStored`); `docs/E2E.md` (fixture paragraph, scenarios, step 14); `docs/DATA-INVENTORY.md`;
`docs/legal/privacy-policy.md`, `data-processing-agreement.md` (spec §8 wording, dated the ship day);
`docs/OAUTH-VERIFICATION.md` (held item 6); `docs/FEATURES.md` (§7 note, new §24); `docs/STATUS.md`.

- Behaviour: spec §9's fixture, canaries and scenarios (`drive-refused`, `drive-flood`, `drive-silent`,
  `drive-unknown-event`). The stub refuses any `applications/drive` request outside the eight names or the probe form, and
  any `startTime` older than 30 days plus a minute.
- Gate: walk step 14 by hand and record the result in `docs/STATUS.md`, saying what stayed stubbed (Google). Then the
  owner runs the spec §9 live checks, check 1 first; their answers become rulings. Only then is `DRIVE_SHARING_ENABLED`
  turned on, by the owner.
