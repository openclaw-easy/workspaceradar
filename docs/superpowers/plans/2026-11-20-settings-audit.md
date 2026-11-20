# Settings audit, admin roles and the archive action Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:subagent-driven-development (recommended) or
> superpowers:executing-plans. Implementers are capable models: this plan states files, interfaces, behaviour and tests;
> it does not dictate code. Write each task test-first.

**Goal:** Behind flags that default off, read ten Admin console settings per org unit (Cloud Identity Policy API), the
org-unit tree and admin roles under one incremental read grant, raise REVIEW findings from them, and add an approved
ARCHIVE action (with undo) under `admin.directory.user`; then prepare the bundled Google submission.

**Spec:** [`docs/superpowers/specs/2026-11-20-settings-audit-design.md`](../specs/2026-11-20-settings-audit-design.md).
Rulings: `docs/decisions/2026-11-20-settings-audit-rulings.md` (369–399 and 500–512; planning and build rulings continue from 513).

**Batches** (tasks in one batch touch disjoint files and can run in parallel):

| Batch | Tasks | Needs |
|---|---|---|
| 1 | Task 1 (live probes), Task 2 (scopes, gates, grants) | nothing |
| 2 | Task 3 (security reads + V44), Task 5 (archive action) | Task 2 |
| 3 | Task 4 (findings, proposals, roles use, API) | Tasks 3, 5 |
| 4 | Task 6 (frontend), Task 7 (e2e stub + E2E.md), Task 8 (docs, submission package) | Task 4 |

## Global Constraints

- No restricted scope (Rule 1). New scopes only: `cloud-identity.policies.readonly`, `admin.directory.orgunit.readonly`,
  `admin.directory.rolemanagement.readonly`; `admin.directory.user` is already in code. Connect (`OAuthScopes.SENSITIVE`,
  `authorizationUrl`) is unchanged.
- Every new behaviour is behind `FeatureGates` and off by default: `licencereclaim.security-reads.enabled`,
  `licencereclaim.security-reads.preview-customer-ids`, `agent.archive-enabled`, `agent.write-preview-customer-ids`. Off
  for a tenant means no offer, no grant, no Google call, no proposal, no execution for that feature.
- Unknown is never fine: no sentence calls a setting fine, a role list complete, or an archive done unless Google said so.
- The security reads never fail a scan, never touch a verdict, a price or a total (Rules 2, 3; ruling 512).
- Google writes stay in `google/write/`, called only by `ActionExecutor` for an APPROVED proposal; exactly one writer method
  is added (`setArchived`) (Rule 8, ruling 396). Every write keeps its fresh read and Google's answer verbatim.
- Copy verbatim from the spec (§1.5, §1.7, §2, §3.2, §4.1). Rulings: "N. **Title.** Why. Costs if wrong: …".
- Kotlin test names in backticks never contain `.`, `:`, `;`, `/`, `<`, `>`, `[` or `]`. Coverage gates (80%) hold.
- Never write the owner's phone number or home address anywhere. Commit doc-only changes with `[skip ci]`.

## Review Focus

1. `SettingsReducer`: worst-verdict logic, defaults only where documented, evidence only in the risky direction.
2. Grant flow: `feature` routing, partial grants, old links default to `DIRECTORY_WRITE`, Connect untouched.
3. Archive: fresh-read preconditions, `UNARCHIVE_NO_FREE_LICENCE`, exclusivity with release, `ArchitectureTest` grows by one.
4. Every gate read per tenant through `FeatureGates`; nothing calls Google with a gate off.
5. Copy: no "fine"/"none" from an unread or UNKNOWN state; legal pages match what the code reads.

---

### Task 1: Live probes on the owner's tenant (read-only)

**Files:** spec §6.1 "Checked live" subsection (append results, dated); rulings file (any change it forces, from 413).

**Behaviour:** In the owner's Chrome (Claude in Chrome, the owner's Workspace super admin, already signed in), APIs
Explorer only, nothing saved anywhere, no setting changed:
- `cloudidentity.policies.list` with an empty filter, then with `setting.type.matches('^(settings/)?gmail\\.auto_forwarding$')`:
  settles §6.1 items 1–7 (3LO works?, prefix, casing, SYSTEM policies, `orgUnit` id format, sortOrder parent/child,
  forwarding destination field). Compare with `directory.orgunits.list type=ALL_INCLUDING_PARENT`.
- `directory.roles.list`, `directory.roleAssignments.list` (`maxResults=200` to find the cap): item 10.
- Open each candidate console path (spec §1.5) and record the one that lands on the setting: item 9.
- Cloud Console → Data Access → "Add or remove scopes" dialog, search each new scope, read its tier, **cancel**: item 11.

**Gate:** results written into the spec. If item 1 fails (403/401 under 3LO for a super admin), stop Task 3's Policy part
and Task 4's settings findings and report; roles and archive continue. If any scope is restricted, stop everything and
report (CLAUDE.md §3). Never paste an id that names the owner into a public file; customer ids and OU ids stay out of docs.

### Task 2: Scopes, feature gates, the grant feature

**Files:** `auth/OAuthScopes.kt`, `auth/GoogleOAuthService.kt`, `auth/OAuthController.kt`, `auth/TenantProvisioner.kt`,
new `config/FeatureGates.kt`, `agent/AgentProperties.kt`, `application.yml`, `api/SessionController.kt`,
`api/dto/SessionDto.kt`; every current reader of `suspensionsEnabled` (`ProposalContexts`, `ProposalDecisionService`,
`ActionExecutor`, `AgentController`); tests beside each.

**Interfaces:**
- `OAuthScopes.POLICIES_READ`, `ORG_UNITS_READ`, `ROLES_READ`, `SECURITY_READ: List<String>`;
  `enum class GrantFeature(val scopes: List<String>) { DIRECTORY_WRITE, SECURITY_READ }`;
  `OAuthScopes.holds(granted: Collection<String>, scope: String): Boolean` (after `normaliseGranted`).
- `GoogleOAuthService.grantUrl(state, codeChallenge, loginHint, feature: GrantFeature)` → scopes `SENSITIVE + feature.scopes`.
- `OAuthController.GrantMark(tenantId, state, returnPath, feature)`; `GET /oauth2/grant?feature=&return=`.
- `TenantProvisioner.extendGrant(tenantId, token, feature): GrantResult` (EXTENDED only if all feature scopes held).
- `FeatureGates.securityReads(t: Tenant)`, `.suspensions(t)`, `.archive(t)`, `.grantEnabled(t, feature)`;
  `SessionDto.securityReadsEnabled`, `.archiveEnabled`.
- `ScanStarter.startAfterGrant(tenantId)` (or the existing forced-start path, recorded as the manual start).

**Behaviour:** as spec §5. Missing `feature` → `DIRECTORY_WRITE`; unknown or gated off → 404. A `SECURITY_READ` grant
that added a scope starts a scan; `DIRECTORY_WRITE` wakes the runner as today. `AgentProperties` refuses
`archive-enabled` without `actions-enabled`. Preview lists are Google customer ids, comma-separated, trimmed.

**Tests:** grant URL carries exactly `SENSITIVE + feature` with `include_granted_scopes` and `login_hint`; Connect's URL is
byte-identical to before; old `/oauth2/grant?return=` still asks for the write scope; unknown feature 404; gate off 404;
partial `SECURITY_READ` grant stores and returns PARTIAL and still starts a scan; a full one EXTENDED; `FeatureGates`
truth table (flag × preview list × customer id × actions flag); every former `suspensionsEnabled` reader now asks the gate
(grep test in `ArchitectureTest`: no `props.suspensionsEnabled` outside `FeatureGates`).

**Gate:** `./gradlew test` green, coverage held.

### Task 3: The security reads, the reducer, V44

**Files:** new `google/PolicySettings.kt` (the ten-type table: type, check, field whitelist, documented defaults,
console path), `google/GoogleWorkspaceClient.kt` + `HttpGoogleWorkspaceClient.kt` + `RecordingGoogleWorkspaceClient.kt`
(three reads), new pure `security/SettingsReducer.kt`, `security/RoleMatcher.kt`, new `scan/SecurityReadStage.kt`,
`scan/ScanOrchestrator.kt` (stage after `AdminLogStage`), `scan/ScanFailureWriter.kt`, `scan/RetentionScheduler.kt`,
new `persistence/SecurityReadRepository.kt`, `db/migration/V44__security_reads.sql`; tests incl. a `FixtureDomain` extension.

**Interfaces:**
- `GoogleWorkspaceClient.getOrgUnits(): OrgUnitListing`, `.getPolicies(types: List<String>, budget: Duration): PolicyListing`
  (per-type `read`/`unread`/`notReadable` sets, policies), `.getRoles(): RoleListing`; each defaulting to `unavailable("NOT_SUPPORTED")`.
- `PolicySettings.CHECKS: List<SettingCheck>`; `enum class SettingCheckId { TWO_SV, AUTO_FORWARDING, MAIL_APPS, THIRD_PARTY_APPS, DRIVE_SHARING, MARKETPLACE }`.
- `SettingsReducer.verdicts(check, policies, tree: OrgUnitTree, evidence: SettingsEvidence, scanStart: Instant, education: Boolean): List<OuVerdict>`;
  `enum Verdict { RISKY, OK, UNKNOWN }`, `enum VerdictSource { POLICY, DEFAULT, EVIDENCE, NONE }`.
- `SecurityReadRepository.save(tenantId, jobId, record: SecurityReadScanRecord, orgUnits, verdicts, roles)`,
  `.forScan(tenantId, jobId): SecurityReadView?`.

**Behaviour:** spec §1.2–§1.4, §1.6, §2 (read and matching). Each read only when its gate is on and its scope held
(`NOT_ENABLED` / `NOT_GRANTED` otherwise, no request). Policy pacing ≥ 1.1 s via an injected sleeper; 90 s budget; the
admin-log failure pattern; `SERVICE_DISABLED` logged at ERROR. `fields` masks exactly as the spec. Evidence: one
`scan_evidence` row per response. The stage catches everything and records `FAILED`.

**Tests:** reducer: root default only; root policy; child override with greater sortOrder; group exception making an OU
risky "for some people" and never fine; licence clause treated as exception; no documented default → UNKNOWN; camelCase
and snake_case; `id:`/`orgUnits/` normalisation; `enforcedFrom` past/future; Education SKU → Marketplace UNKNOWN;
evidence upgrades UNKNOWN and OK to RISKY and never downgrades. Client: anchored filter per type, paging, `pageToken`
reuse with identical params, 5-page cap → unread, 429 then success, 1.1 s spacing measured on the fake sleeper, budget
cut, 403 stops all, 400 on one type only. Roles: SEAT/GROUP/UNMATCHED, OU scope by path, expiry, condition, system name
table. Migration: Flyway on Testcontainers; cascade on tenant delete; retention prunes with the scan. The stage never
changes `seat_verdict`, savings or prices (assert row counts equal with the stage on and off).

**Gate:** tests green; `ArchitectureTest` unchanged and green (all reads are GETs).

### Task 4: Findings, proposals, roles in Security and Ask, the API

**Files:** `agent/AgentModel.kt` (kinds), `agent/FindingInputsLoader.kt`, `agent/FindingProducers.kt`,
`agent/ProposalRules.kt` (+ `ProposalText`), `hygiene/HygieneEngine.kt` and `api/HygieneController.kt` (role names),
`ask/SecurityAnswers.kt` + `ask/AskText.kt` (`WHO_ADMINS`), new `api/SecurityReadController.kt` + DTOs; tests.

**Interfaces:**
- `FindingKind` + `SETTING_2SV_NOT_ENFORCED`, `SETTING_FORWARDING_OUTSIDE`, `SETTING_MAIL_APPS_UNUSED`,
  `SETTING_DRIVE_PUBLIC_LINKS`, `SETTING_MARKETPLACE_ANY_APP`, `ADMIN_ROLE_VIA_GROUP`; `FindingKind.SETTINGS_KINDS`
  (the five plus `ADMIN_ROLE_VIA_GROUP`, each mapped to the read it needs).
- `ProposalText.settings2Sv(...)`, `.settingsForwarding(...)`, `.settingsMailApps(...)`, `.settingsDrive(...)`,
  `.settingsMarketplace(...)`, `.adminRoleViaGroup(...)`.
- `GET /api/v1/security/settings?jobId=` → `SettingsAuditDto { state, checks[ { id, name, consoleUrl, rows[ { path, activeUsers, verdict, source, facts, exceptions, unknownReason } ], emptyUnits, proposalId? } ], missingScopes[], grantUrl? }`;
  `GET /api/v1/security/roles?jobId=` → `RolesDto { state, assignments[ { roleName, superAdmin, assignee, seatId?, scopePath?, conditional, expiresOn? } ], groupCount }`.
  Both 404 when the gate is off; 401 without a session; job ownership as `HygieneController`.

**Behaviour:** spec §1.5, §2 (findings and where roles show). Settings findings only from fully read checks (ruling 381);
mail-apps rule needs `SignalSet` mail-app keys read (ruling 383). Role names enrich `ADMIN_ROLE` review text and the
hygiene DTO; roles never turn an admin into a non-admin (ruling 391).

**Tests:** each finding raised, kept and resolved across scans, untouched by an unread scan; UNKNOWN raises nothing;
empty OU raises nothing; exception clause in the copy; mail-apps finding absent when anyone used IMAP or keys unread;
`WHO_ADMINS` with and without roles read and with a group; DTOs' states (hidden, offer, waiting, read, partial, refused,
failed, no OU access) with the spec's sentences verbatim; no-figure, `Realisable.NONE`, console URLs from Task 1.

**Gate:** tests green; Ask's `ArchitectureTest` pins updated for the new read method, nothing else.

### Task 5: The archive action

**Files:** `google/write/GoogleWorkspaceWriter.kt`, `google/write/HttpGoogleWorkspaceWriter.kt`, `agent/AgentModel.kt`
(`ProposalKind`), `agent/ActionRules.kt`, `agent/ActionExecutor.kt`, `agent/ProposalRules.kt` (+ `archiveInstead`
variant), `agent/ProposalDecisionService.kt`, `api/AgentController.kt` (Propose, exclusivity 409), `ArchitectureTest.kt`; tests.

**Interfaces:**
- `GoogleWorkspaceWriter.setArchived(userId: String, archived: Boolean): GoogleCall`; `USER_READ_FIELDS` + `archived`;
  write fields `id,primaryEmail,suspended,archived`.
- `ProposalKind.ARCHIVE_USER`, `UNARCHIVE_USER`; `ActionRules.inverseKind`, `needsDirectoryWrite`, `preconditionHolds`,
  `freshUser` extended; reasons `NOT_SUSPENDED`, `ALREADY_ARCHIVED`, `NOT_ARCHIVED`, `UNARCHIVE_NO_FREE_LICENCE`,
  `SEAT_ARCHIVED`; decision error `OTHER_CHANGE_APPROVED` (409).

**Behaviour:** spec §3. Gate `FeatureGates.archive(tenant)` at proposal, approval and execution (`ARCHIVE_OFF` skip);
scope hold `SCOPE_REQUIRED` as suspensions. Rules swap the Archived User REVIEW for `ARCHIVE_USER` when the gate is on.
Undo window: no time limit, closed by a later action or a scan showing the seat unarchived (`undoClosedAt`).

**Tests:** precondition table (suspended/archived/admin flags, 404, missing flags); `UNARCHIVE` 2xx with `archived:true` →
FAILED `UNARCHIVE_NO_FREE_LICENCE`; 4xx to archive → FAILED, Google's message kept; exclusivity both ways; release after a
DONE archive skipped; gate off → nothing proposed, approve refused, execution skipped; REVIEW unchanged with gate off;
writer test recomputes `CLAIM_TIMEOUT` unchanged. `ArchitectureTest`: writer interface declares exactly
`getLicenceAssignment, getUser, releaseLicence, reassignLicence, setSuspended, setArchived`; the PUT bodies' only keys are
`suspended` and `archived`; path set, `.delete(`/`.post(`/`.put(` counts unchanged; the deny rule still catches a rogue file.

**Gate:** tests green, coverage held.

### Task 6: Frontend

**Files:** `frontend/src/screens/Security.tsx` + new `SettingsAuditSection.tsx`, `AdminRolesList.tsx`;
`AgentSettings.tsx` (Permissions); `SeatTable.tsx` (Archive account), `ProposalCard.tsx`, `ApproveDialog.tsx`,
`UndoButton.tsx`, `ActionsTab.tsx` (archive kinds); `lib/actions.ts` (grant URLs with `feature`), `hooks/useGrantNotice.ts`;
`frontend/src/api` types; tests beside each.

**Behaviour:** spec §4. The section renders the seven states of §1.7; `#settings-audit` joins `useHashScroll`. After
`granted=1` for `SECURITY_READ`, "Radar reads your settings on the scan now running." and the scan poller as Home's.
Undo dialog's warning for unarchive verbatim. No hard-coded colours (the colour guards), dark scheme rendered once.

**Tests:** each state and sentence verbatim; offer button's URL; partial grant lines per missing scope; OU rows with
exceptions clause and "empty units"; Propose menu shows Archive only for a suspended, non-admin, mapped seat with the
gate on; approve/undo copy; Actions tab labels; accessibility (headings, button names, focus after grant notice).

**Gate:** `npm test`, `npm run build`, lint, coverage held.

### Task 7: The e2e stub and `docs/E2E.md` step 13

**Files:** `backend/src/e2e/kotlin/e2e/GoogleStub.kt`, `StubDomain.kt`, `E2eConfig.kt`, `E2eServer.kt`, `OutboundGuard.kt`;
the authorization endpoint becomes a property in `GoogleOAuthService` (default Google's) with an e2e value
`/__e2e/consent`; `docs/E2E.md`.

**Behaviour:** spec §6.2: host `cloudidentity.googleapis.com` routed and guarded; policies (filter allow-list, paging, one
429, `pageToken` check), org units, roles, role assignments, `PUT users/{id}` with `{"archived":…}` only (a `suspended`
body still refused); the consent stand-in returning to the real callback with the asked scopes minus `?untick=`; the six
scenarios. E2E runs with `security-reads.enabled=true` and `agent.archive-enabled=true`; suspensions stay off.

**E2E.md step 13 (write it):** sign in; Security shows the offer; Allow → consent stand-in → back with the scan running;
`/__stub/log?contains=cloudidentity`: ten policy listings, each one type, ≥ 1.1 s apart, the 429 retried; the six checks:
forwarding RISKY at root and in `/Sales` by evidence (bob@), 2SV enforced only in `/Sales`, IMAP "on (people use it)" at
root and the mail-apps review for `/Leavers`, Drive public links, Marketplace allowlist "2 apps"; roles: carol@ "Help Desk
Admin for /Sales, until …", the group finding, the unmatched account; Ask "Who can administer the domain?" names roles.
`untick=` the roles scope → partial lines. Each scenario → its sentence, and "Nothing is shown as fine". Archive: People →
leaver@ → Archive account → approve → stub log `GET` then `PUT` with `{"archived":true}` → Activity → Undo → `PUT false`;
`unarchive-no-licence` → FAILED with the reason; the release on leaver@ refused while the archive is approved.
`/__e2e/status` `outboundRefused` empty; `unrecognised` empty.

**Gate:** the walk done end to end by the implementer, with what stayed stubbed said in the report (owner's rule).

### Task 8: Docs, legal pages and the submission package

**Files:** `docs/OAUTH-VERIFICATION.md` (new section "Third submission": scope list, the four justifications and the one
combined box from spec §7.1 with the held usage and audit texts, the reply draft, console steps §7.2, shot list §7.3);
`docs/legal/privacy-policy.md`, `docs/legal/data-processing-agreement.md`, `docs/legal/README.md` (spec §7.4);
`docs/DATA-INVENTORY.md`; `docs/FEATURES.md`; `docs/STATUS.md`; `CLAUDE.md` §1 header lines (four writes, four
allow-listed); `backend/src/main/resources` legal page sources if they are served from there; the rulings file.

**Behaviour:** factual wording only, each document dated the day it ships; suspension copy restored only behind the
note that it is live once `AGENT_SUSPENSIONS_ENABLED` is on (the README says how). The submission text names each call
and field the code makes, checked against `HttpGoogleWorkspaceClient` and the writer.

**Tests:** the existing legal-page tests (served text equals the docs) and `landing.test.tsx` stay green.

**Gate:** docs commit with `[skip ci]`; a final `./gradlew test` and `npm test` on the branch; nothing deployed.
