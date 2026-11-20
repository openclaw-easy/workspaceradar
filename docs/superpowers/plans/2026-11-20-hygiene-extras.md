# Hygiene extras (items 9, 10, 11, 12, 13, 15, 17) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:subagent-driven-development (or superpowers:executing-plans).
> Tasks are bullet specs, not code: write the tests named, make them pass, keep to the interfaces given.

**Spec:** [`docs/superpowers/specs/2026-11-20-hygiene-extras-design.md`](../specs/2026-11-20-hygiene-extras-design.md). It wins
on wording; this plan wins on names and order. **Rulings:** `docs/decisions/2026-11-20-hygiene-extras-rulings.md` (400 onwards);
add a ruling for every decision the build makes that the spec does not.

## Global Constraints

- No new OAuth scope, no consent-screen change, no restricted scope (Rule 1). No new Google write; `ArchitectureTest`'s
  three writes unchanged (Rule 8). Nothing here is a use signal (Rule 2); no savings figure, verdict or price moves.
- An optional read never fails a scan; unknown is never "none" or "no"; every new client method has a default that
  answers "unread" and never throws, as `listAddOnAssignments`.
- A recovery email or phone value never reaches a table, an evidence row, a log line, an exception message or a DTO.
- Migration **V44** only, expand-only (`MigrationSafetyTest`): new tables, nullable columns, one replaced check
  constraint. Tenant-scoped tables cascade from `tenant` and the scan, with `tenant_id` indexes and composite FKs (V9).
  If the item-8 branch merges first, renumber to the next free version before merging.
- Copy is the spec's, verbatim. The email names nobody; the app names people as People does.
- Gates per task: `cd backend && ./gradlew check --no-daemon` (JaCoCo 80 %, needs Docker); frontend tasks also
  `cd frontend && npm run build && npm run lint && npx vitest run --coverage` (80 %). Before any deploy:
  `scripts/e2e-server.sh` and `docs/E2E.md` step 12 (owner's rule), and the spec §10 live checks.
- Commits: explicit paths only; doc-only commits carry `[skip ci]`; every message ends
  `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Never the owner's phone number or address, anywhere,
  including fixtures (the fixture number is the fake `+15550100100`).

## Review Focus

1. Recovery values: `RecoveryPrivacyTest` proves the fixture number and address are in no table, evidence row, log or DTO.
2. A refused strength key (400 on a landed date) leaves the hygiene report exactly as today, and the scan COMPLETE.
3. DNS: SERVFAIL or a timeout is never `NONE`, never a gap, and never resolves `MAIL_DNS_GAP`.
4. Login names never leak into the admin-log consumers: the `ADMIN_LOG` part, timeline, leaver steps and Ask Radar are unchanged by them.
5. The CSV: every column through `csvEscape`, another tenant's actions unreachable, 404 with actions off.

---

## Batch A: backend reads (Tasks 1–4)

### Task 1: V44 and the repositories

**Files:** `backend/src/main/resources/db/migration/V44__hygiene_extras.sql`; new `persistence/AdminAccountRepository.kt`,
`MailDnsRepository.kt`, `CustomerReportRepository.kt`; modify `HygieneRepository.kt`, `RetentionScheduler.kt` (nothing new
to prune: per-scan tables follow their scan), `ScanFailureWriter.kt` (cleanup of a scan failed while finishing deletes its
`admin_account_scan`, `mail_dns_scan`, `customer_report_scan` and `authorized_app` rows).

- V44: `seat_hygiene` + `two_sv_protected boolean`, `passkeys_enrolled int check (>= 0)`, `security_keys int check (>= 0)`;
  `hygiene_scan` + `strength_read boolean`; tables `admin_account_scan`, `admin_account_fact` (spec §1.2, §2.2; checks on
  `sign_in_state in ('READ','PARTIAL','UNREAD')`, `recovery_state in ('READ','UNREAD')`, both nullable), `mail_dns_scan`
  (§3.3, a check list per status column, `details` ≤ 4000 octets), `customer_report_scan`, `authorized_app` (§6, §7,
  `name` ≤ 200 chars, `users >= 0`); drop and re-add `admin_log_event_group_ck` with `GOOGLE_FLAGGED`.
- Interfaces:
  - `data class AdminAccountFact(val seatId: UUID, val signInState: SignInState?, val signInMethods: List<String>, val phoneCodeAt: Instant?, val recoveryState: RecoveryState?, val recoveryEmailSet: Boolean?, val recoveryPhoneSet: Boolean?)`
  - `AdminAccountRepository.save(tenantId, jobId, scan: AdminAccountScanRecord, facts: List<AdminAccountFact>)`, `scan(tenantId, jobId): AdminAccountScanRecord?`, `facts(tenantId, jobId): Map<UUID, AdminAccountFact>`
  - `MailDnsRepository.save(tenantId, jobId, r: MailDnsRecord)`, `find(tenantId, jobId): MailDnsRecord?`
  - `CustomerReportRepository.save(tenantId, jobId, r: CustomerReportRecord, apps: List<AuthorizedAppRow>)`, `find(...)`, `apps(...)`
  - `SeatHygiene` gains `twoSvProtected: Boolean?`, `passkeysEnrolled: Int?`, `securityKeys: Int?` (defaults null); `HygieneScanRecord` gains `strengthRead: Boolean? = null`.
- Tests: `V44MigrationTest` (applies on a V43 database with rows; old rows read as null/unknown; a `GOOGLE_FLAGGED` event
  inserts, an unknown group is refused); repository round trips; cross-tenant reads return nothing; disconnect cascades.

### Task 2: usage and customer-report reads, `HygieneStage` and `CustomerReportStage`

**Files:** `google/GoogleWorkspaceClient.kt`, `HttpGoogleWorkspaceClient.kt`, `RecordingGoogleWorkspaceClient.kt`,
`GoogleModel.kt`, `OptionalSignalGuard.kt`, `hygiene/HygieneEngine.kt`, `scan/HygieneStage.kt`, new `scan/CustomerReportStage.kt`,
`scan/ScanOrchestrator.kt`.

- Interfaces:
  - `HygieneEngine.STRENGTH_PARAMETERS = listOf("accounts:is_2sv_protected", "accounts:num_passkeys_enrolled", "accounts:num_security_keys")`
  - `OptionalSignalGuard.probeNames(client: GoogleWorkspaceClient, date: LocalDate, names: List<String>): Boolean` (true: keep), the same date walk and decisive-answer rule as `select`.
  - `fun getCustomerStorageBands(date: LocalDate): StorageBands = StorageBands.unavailable("NOT_SUPPORTED")`; `data class StorageBands(val state: ReadState, val reportDate: LocalDate?, val lt50: Int?, val ge50lt80: Int?, val ge80: Int?, val reason: String?)`
  - `fun getAuthorizedApps(date: LocalDate): AuthorizedApps = AuthorizedApps.unavailable("NOT_SUPPORTED")`; `data class AuthorizedApps(val state: AppsState /* READ, NONE_LISTED, UNREADABLE, UNREAD, NOT_READABLE */, val reportDate: LocalDate?, val apps: List<AuthorizedApp>, val truncated: Boolean, val reason: String?)`; `data class AuthorizedApp(val name: String?, val users: Int)`
  - `CustomerReportStage.run(tenant, job, client, reportDate)`: each read up to 2 days back, independently.
- Behaviour: `HygieneStage` probes the strength keys first; accepted → the report asks `PARAMETERS + STRENGTH_PARAMETERS`,
  refused → `PARAMETERS` only and `strengthRead = false`. Counts parse with the existing `count`; `is_2sv_protected` with `bool`.
  The bands and apps requests are separate from `getCustomerStorage` and from each other (spec §6, §7).
- Tests: `HygieneStageTest` (keys refused on a landed date: report unchanged, `strengthRead=false`, scan COMPLETE;
  accepted: three columns filled; a missing value is null); `HttpGoogleWorkspaceClientTest` with MockWebServer for both
  customer reads (each malformed shape in spec §7 → `UNREADABLE`, `[]` → `NONE_LISTED`, 400 → `NOT_READABLE`, 403 → `UNREAD`,
  numeric-string `num_users`, 600 apps → 500 kept and `truncated`, names cut at 200, `client_id` never in the result);
  `CustomerReportStageTest` (one read failing leaves the other).

### Task 3: audit and Directory reads, `AdminAccountStage`, login warnings in `AdminLogStage`

**Files:** `google/AdminLogEvents.kt`, `AdminLogEvidence.kt`, `HttpGoogleWorkspaceClient.kt`, `GoogleWorkspaceClient.kt`,
`RecordingGoogleWorkspaceClient.kt`, new `google/RecoveryEvidence.kt`, `google/SignInMethodEvidence.kt`,
new `scan/AdminAccountStage.kt`, `scan/AdminLogStage.kt`, `adminlog/AdminLogMatcher.kt`, every consumer of `AdminLogEvents.NAMES`.

- Interfaces:
  - `enum class LogApplication(val path: String) { ADMIN("admin"), LOGIN("login") }`; `AdminLogEventSpec` gains `application: LogApplication = LogApplication.ADMIN`, `targetParameter: String? = "USER_EMAIL"` (null: the actor is the target).
  - `AdminLogGroup.GOOGLE_FLAGGED(Duration.ofDays(180))`; `AdminLogEvents.ADMIN_NAMES`, `LOGIN_NAMES`, `FLAGGED_DISABLED`, `FLAGGED_SUSPICIOUS` sets.
  - `fun getSignInMethods(userEmails: List<String>, start: Instant): SignInMethodListing = SignInMethodListing.unavailable("NOT_SUPPORTED")`; `data class SignInMethods(val state: SignInState, val methods: Set<String>, val phoneCodeAt: Instant?)`; `SignInMethodListing(val byEmail: Map<String, SignInMethods>, val unavailableReason: String?)`
  - `fun getRecoveryPresence(userIds: List<String>): RecoveryListing = RecoveryListing.unavailable("NOT_SUPPORTED")`; `data class RecoveryPresence(val state: RecoveryState, val emailSet: Boolean?, val phoneSet: Boolean?)`; `RecoveryListing(val byUserId: Map<String, RecoveryPresence>, val unavailableReason: String?)`
  - `AdminAccountStage.run(tenant, job, client, roster)`; caps `MAX_ADMINS_SIGN_IN = 25`, `MAX_SUPER_ADMINS_RECOVERY = 20`, `SIGN_IN_WINDOW = 30 days`, `MAX_SIGN_IN_PAGES = 3`.
- Behaviour: `listAdminLogName` builds `applications/{spec.application.path}` and endpoint `activities.list {path} {name}`;
  the target is `targetParameter`'s value, else `actor.email`. Every existing consumer switches to `ADMIN_NAMES`
  (`AdminLogNews`, `AdminLogReader`, `AdminLogTimeline`, `LeaverChecklist*`, `ask/AdminLogAnswers`, `BriefingAdminLog.incomplete`).
  Recovery: `RecoveryEvidence.rebuild(body, askedId)` produces the `[present]`/`[absent]` body before `recordRaw`; the parse
  reads the raw body once, inside the client, and returns booleans only. Sign-in: methods filtered by `[a-z_]{1,40}`;
  `SignInMethodEvidence.rebuild` keeps only `login_challenge_method`.
- Tests: `RecoveryPrivacyTest` (Review Focus 1: fake number/address in a 200 → absent from `scan_evidence`, every table,
  captured logs, the hygiene DTO; an `id` mismatch → unknown; 404 one user, 403 stops the rest); `SignInMethodsTest`
  (`multiValue` and `value` forms, 4 pages → `PARTIAL` with the methods seen, the 26th admin unasked, the phone time is the
  latest phone-code sign-in, other parameters absent from evidence); `AdminLogEventsTest` (52 names, ten `LOGIN`, each
  login request goes to `applications/login`); `AdminLogPartitionTest` (Review Focus 4: an unread login name leaves
  `ADMIN_LOG`'s `incomplete` false; a login event is absent from the timeline, the leaver steps and Ask Radar's answers);
  `AdminAccountStageTest` (stage throws → `ADMIN_ACCOUNT_STAGE_ERROR`, scan finishes).

### Task 4: mail DNS

**Files:** `backend/build.gradle.kts` (`dnsjava:dnsjava`, exact newest 3.6.x at least two weeks old); new
`dns/MailDnsResolver.kt`, `dns/DnsJavaResolver.kt`, `dns/MailDnsJudge.kt`, `scan/MailDnsStage.kt`; `ScanOrchestrator.kt`;
`ArchitectureTest.kt` (only `dns/DnsJavaResolver` may import `org.xbill`).

- Interfaces:
  - `enum class DnsType { MX, TXT }`; `sealed interface DnsAnswer { data class Records(val rcode: String, val data: List<String>); data object None; data class Unknown(val reason: String) }`
  - `interface MailDnsResolver { fun query(name: String, type: DnsType): DnsAnswer }`; `@Component @ConditionalOnMissingBean(MailDnsResolver::class) class DnsJavaResolver` (3 s, 2 attempts, TCP on truncation).
  - `object MailDnsJudge { fun judge(domain: String, answers: (String, DnsType) -> DnsAnswer): MailDnsResult }` with `MailDnsResult(mx: MxStatus, spf: SpfStatus, dmarc: DmarcStatus, dmarcPolicy: String?, dmarcFoundAt: String?, dkim: DkimStatus, details: Map<String, Any>, gaps: List<MailDnsGap>)`; `val MailDnsResult.allGapChecksKnown: Boolean`.
  - `MailDnsStage.run(tenant, job)`: 15 s budget, one `scan_evidence` row per query (`api="dns"`, `http_status=0`).
- Tests: `MailDnsJudgeTest`, table-driven over spec §3.2 (every status; split TXT strings; `v=spf1` case; `+all` vs `~all`
  vs `all`; include and redirect; two SPF records; DMARC at the parent only; SERVFAIL before a parent record → `UNKNOWN`;
  `p=` missing; null MX; legacy `aspmx` hosts; DKIM `p=` empty); `DnsJavaResolverTest` (NXDOMAIN and NODATA → `None`,
  SERVFAIL/timeout → `Unknown`, against a loopback dnsjava `SimpleResolver` stub on a random UDP port, never the network);
  `MailDnsStageTest` (budget exhausted → remaining `UNKNOWN`; IDN domain; evidence rows; a DKIM key replaced by its length).

## Batch B: findings, briefing, export (Tasks 5–7)

### Task 5: three findings and their reviews

**Files:** `agent/AgentModel.kt`, `FindingProducers.kt`, `FindingInputsLoader.kt`, `AgentScanHook.kt`, `ProposalRules.kt`,
`ProposalText` (wherever it lives), `api/dto/HygieneDto.kt`, `api/HygieneController.kt`.

- Interfaces: `FindingKind.ADMIN_NO_PASSKEY`, `SUPER_ADMIN_NO_RECOVERY`, `MAIL_DNS_GAP`; `HYGIENE_KINDS += ADMIN_NO_PASSKEY`;
  `FindingInputs` gains `strengthRead: Boolean`, `strengthUnknownSeats: Set<UUID>`, `adminFacts: Map<UUID, AdminAccountFact>`,
  `adminAccountFetched: Boolean`, `recoveryUnknownSeats: Set<UUID>`, `mailDns: MailDnsRecord?`;
  `ProposalText.adminNoPasskey(phoneCodeOn: LocalDate?)`, `superAdminNoRecovery()`, `mailDnsGap(domain, gaps)`;
  `ProposalRules.HELP_SPF`, `HELP_DMARC`, `HELP_MX` (the spec's three URLs); `HygieneDto` gains `admins: List<AdminAccountDto>`,
  `mailDns: MailDnsDto?`, `apps: AuthorizedAppsDto`.
- Behaviour: exactly spec §1.3, §2.2, §3.3, including unavailability (`unavailableKinds`) and per-seat unknown sets that keep
  open findings open. Reviews once per finding via `raisedReviewKeys`.
- Tests: `FindingProducersTest` (admin without 2SV → only `NO_2SV`; unknown counts → no candidate and the open finding stays;
  one recovery present → none; both absent → one; recovery unread → stays open; DNS gap found, unknown keeps open, clean and
  all known resolves); `ProposalRulesTest` (each review once; DNS link is the first gap's page; texts verbatim).

### Task 6: `FLAGGED`, the flagged endpoint, the leaver line

**Files:** `agent/BriefingFacts.kt`, `BriefingTemplate.kt`, `BriefingComposer.kt`/`BriefingService.kt` (where facts are built),
`adminlog/AdminLogReader.kt`, new `adminlog/GoogleFlagged.kt`, `adminlog/LeaverChecklist.kt`, `api/AdminLogController.kt`,
`api/dto/AdminLogDto.kt`, `api/AgentController.kt` (`LEAD_ORDER`), `SampleBriefing.kt` (a sample with no flagged part).

- Interfaces: `BriefingPart.FLAGGED` between `ADMIN_LOG` and `PROPOSE`; `data class BriefingFlagged(val passwordLeak: Int = 0,
  val hijacked: Int = 0, val spam: Int = 0, val otherDisabled: Int = 0, val govAttack: Int = 0, val suspicious: Int = 0,
  val suspiciousSession: Int = 0, val since: LocalDate? = null, val firstLook: Boolean = false, val incomplete: Boolean = false)`
  with `empty`; `BriefingTemplate.flaggedLead(f)`, `flaggedHeadline(domain)`; `GET /api/v1/scans/{jobId}/google-flagged?months=6`
  → `GoogleFlaggedDto(state, rows: List<GoogleFlaggedRowDto>, since)`.
- Behaviour: spec §4.2–4.3 verbatim; `FLAGGED` not in `MODEL_PARTS`; quiet-week rule counts it; `stable()` clears it; the
  `CHANGES` subject suffix.
- Tests: `BriefingTemplateTest` (each bit, order, plurals, partly unread, headline alone); `BriefingPrivacyTest` (no address);
  `GoogleFlaggedTest` ("new on S" once across two scans; automated callers counted); `LeaverChecklistTest` (the disabled
  sentence replaces only the "Google may have suspended it" clause).

### Task 7: the action log CSV

**Files:** `api/ActionExportController.kt` (new), `persistence/ActionRepository.kt`, new `agent/ActionText.kt` (titles
moved from `frontend/src/lib/actions.ts` wording, same words), `api/Csv.kt` (unchanged; reused).

- Interfaces: `GET /api/v1/agent/actions.csv`; `ActionRepository.export(tenantId: UUID, limit: Int): List<ActionRecord>`,
  `count(tenantId): Int`; `ActionExportController.MAX_ROWS = 10_000`; `ActionText.title(kind, outcome, undo: Boolean): String`.
- Behaviour: spec §5 exactly (columns and order, decimal amounts, BOM, CRLF, header line, truncation line, headers).
- Tests: `ActionExportControllerTest` (Review Focus 5: a value starting with each of `= + - @ \t \r` in every text column is
  neutralised; a comma/quote/newline in `reason` is quoted; tenant B's actions absent for tenant A; 401; 404 with actions off;
  200 without a paid plan; 10 001 rows → 10 000 and the truncation line); an `ActionTextTest` pinning the words to the
  frontend's (`frontend/src/lib/actions.ts` titles copied into a shared fixture both tests read).

## Batch C: frontend (Task 8)

### Task 8: Security, Home, Activity, evidence

**Files:** `frontend/src/api/types.ts`; `screens/Security.tsx` (+ new `AdminAccountsTable.tsx`, `MailAuthCard.tsx`,
`GoogleFlaggedSection.tsx`, `AuthorizedAppsList.tsx`); `screens/Home.tsx`, new `StoragePressureLine.tsx`,
`EditionFitCard.tsx`; `screens/ActionsTab.tsx`; `screens/EvidenceDrawer.tsx`; `screens/ProposalCard.tsx`; `lib/` copy files.

- Behaviour: spec §1.4, §2.2, §3.3, §4.3, §5, §6, §7 copy verbatim; every unknown state has its own words; tables collapse
  columns at `xs` as `ActionsTab` does; light and dark tokens only; "Download CSV" is an `<a href download>` shown with rows;
  `dns` evidence rows labelled "Public DNS" with no HTTP status; a `knowledge.workspace.google.com` proposal link reads
  "Read Google's guide".
- Tests (Vitest + Testing Library): each component's states (read, none, partial, unknown, could not check); the storage line's
  three forms and its absence; the edition caveat only with RECOMMENDED and `ge80 > 0`; the CSV link's href and absence on an
  empty list; Security rendered with every section at once, headings in order.

## Batch D: e2e and docs (Task 9)

### Task 9: stub, fixture resolver, checklist, documents

**Files:** `backend/src/e2e/kotlin/e2e/GoogleStub.kt`, `StubDomain.kt`, new `FixtureDnsResolver.kt`, `E2eConfig.kt`,
`E2eServer.kt` (refuse to start if `DnsJavaResolver` is the active `MailDnsResolver`), `E2eController` status
(`recoveryValueStored`); `docs/E2E.md` (scenarios list, step 12); `docs/FEATURES.md` (§4 Security hygiene, §15, §20);
`docs/DATA-INVENTORY.md`; `docs/legal/privacy-policy.md` and `data-processing-agreement.md` (spec §9 wording, dated the
ship day); `docs/OAUTH-VERIFICATION.md` (the held wording, spec §9); `docs/STATUS.md`.

- Behaviour: spec §10's stub fixtures and scenarios (`reject-strength-keys`, `recovery-refused`, `apps-odd-shape`,
  `bands-refused`, `dns-clean`, `dns-unknown`); the stub refuses any `applications/login` `eventName` outside the ten,
  `login_success` and `email_forwarding_out_of_domain`, and any Directory `users/{id}` mask beyond `id,recoveryEmail,recoveryPhone`.
- Gate: run step 12 by hand and record the result in `docs/STATUS.md`, saying what stayed stubbed (DNS, Google). Then the
  six live checks (spec §10) on the owner's tenant, presence only for recovery, before the owner deploys.
