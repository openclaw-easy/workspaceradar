# Licence Signals (mail-client use, never-claimed accounts, every licence product) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Count mail read in a mail client as use, say which licensed accounts nobody ever signed in to, and read every Workspace add-on licence a seat holds, with a finding and an approved release (or a review) for an add-on on an idle, suspended or archived seat.

**Architecture:** Three independent extensions of the existing scan pipeline, each under scopes already held. §1 adds three optional `TimestampSignal`s to `ActivitySignalMapper`, guarded by a probe (`OptionalSignalGuard`) that drops them for a scan if Google refuses their names; the scan records which set it read (V40) and the history reports a verdict flip caused by the new measure apart. §2 widens the Directory field mask by two booleans, stored on `seat` and snapshotted on `dormancy_verdict` (V41, the V18 last-login pattern), and surfaces them as supporting facts only. §3 adds an isolated `AddOnStage` that reads twelve Licensing products one at a time into `addon_scan`/`addon_licence` (V42), a finding `ADDON_ON_IDLE_SEAT` outside `IDLE_KINDS`, and proposals that reuse `RELEASE_LICENCE` (through the existing writer) and `REVIEW`.

**Tech Stack:** Kotlin + Spring Boot (JdbcClient, Flyway, JUnit 5, AssertJ, MockWebServer, Testcontainers Postgres 16), React + TypeScript + MUI v9 (Vitest, Testing Library), the e2e harness (`backend/src/e2e`, `scripts/e2e-server.sh`).

**Spec:** [`docs/superpowers/specs/2026-11-19-licence-signals-design.md`](../specs/2026-11-19-licence-signals-design.md). Read it before each part; this plan argues from it.

## Spec corrections

The spec was checked against the code on 2026-11-19. Where it is wrong or silent, this plan does the following, and each item is a ruling to record (Task 1 creates the file):

1. **"`ActionRules` must accept these product ids" (§3) names the wrong place.** `ActionRules` has no product check. What would stop an add-on release is (a) `ActionExecutor.claim`, which reads the product id from `seat_licence` only (`results.licenceProductId`) and would skip every add-on release as `PRODUCT_UNKNOWN`, and (b) `ProposalRepository.LICENSED_IN_SCAN`, which reads `seat_licence` only, so `skipReleasesOfLicencesGone` would withdraw every open add-on release on the next scan and `settleUnknown` would call an unknown add-on release "landed" because the SKU is never in `seat_licence`. The plan fixes both (Task 12) and adds a guard: an add-on SKU whose product the newest scan could not read is neither withdrawn as gone nor settled.
2. **"One probe asks a one-row page of the newest candidate date" (§1) proves nothing on most scans.** The newest candidate date is today − 2 (`SnapshotDateResolver.OLDEST_LAG_DAYS`), which has almost never landed, so Google answers it with its known "not yet available" 400 and the probe keeps the keys untested; a refused name then fails the scan on the first landed date, which is the regression the guard exists to stop. The probe walks the resolver's candidate dates (today − 2 … today − 7) until Google gives a decisive answer. A 200 with no rows and a not-landed warning counts as not landed.
3. **"Stored per seat per scan as nullable columns" (§2): no per-scan seat table is written by the roster.** `seat` holds the latest Directory values and `dormancy_verdict` is the per-scan row; V18 already snapshots `last_login_time` onto `dormancy_verdict` in `saveVerdicts`. The two booleans follow that pattern (both tables, V41). Archived seats get no verdict, which is fine: "never signed in" is claimed only for unarchived seats.
4. **"People … show archived accounts" (§3): the People table is built from `dormancy_verdict`, which archived seats never have.** Archived accounts and Vault Former Employee seats appear in a separate "Archived accounts" section on People, carried on the seat page response (`SeatPageDto.archivedAccounts`, `vaultFormerEmployees`, beside each row's add-on chips in `SeatPageDto.addOns`); the seat table rows are unchanged.
5. **`signal_set_changed` (§1) only describes gaining the keys.** Losing them (a scan that dropped them after one that read them) is the same artefact in reverse: a seat active only through a mail app turns DORMANT because the measure changed. The column records a change in either direction, and the history does not report such a seat as "became inactive". The change engine reads each compared scan's own `optional_signals_dropped`; `signal_set_changed` gates it.
6. **"…and their proposals" (§2) for `NEVER_USED_LICENCE`:** the rules make no proposal from that kind. Only `DORMANT_SEAT`'s release carries the never-signed-in sentence.
7. **"The existing per-SKU override" (§3) refuses add-on SKUs today.** `SkuPriceRepository.isKnownSku` accepts only SKUs in `sku_price`, `seat_licence` or `ai_seat`, so `PUT /api/v1/tenant/prices/{skuId}` would answer 400 for every add-on SKU, and `domainSkus` (Settings' list) would not list them. Both learn `addon_licence` (Task 10).
8. **"Labels: Mail app (IMAP) …" (§1):** the evidence drawer shows raw signal keys and no label map exists. The labels go into `SeatExplainer.appOf` (the per-seat "why") and beside the raw key in the drawer, which keeps the key (Rule 9).

## Global Constraints

- No new scope, no new audit log, no change to the consent screen (spec, preamble). Never add a Gmail/Drive/Calendar content scope (CLAUDE.md Rule 1).
- An optional read never fails a scan; unknown stays unknown (`fetched = false` / unread is never "none"); the headline idle figure does not move except where §1 corrects it (`ADDON_ON_IDLE_SEAT` is not in `FindingKind.IDLE_KINDS`).
- Dormancy is Reports API activity, never last-login alone (Rule 2). `agreedToTerms` never makes a seat DORMANT and never prices anything (§2).
- The three new signals, exactly: `gmail:timestamp_last_imap` (alias `gmail:last_imap_time`), `gmail:timestamp_last_pop` (alias `gmail:last_pop_time`), `gmail:timestamp_last_webmail` (alias `gmail:last_webmail_time`). Not added: `gmail:timestamp_last_access`.
- UI labels, verbatim: "Mail app (IMAP)", "Mail app (POP)", "Gmail on the web".
- Evidence drawer line, verbatim: "Mail-app use (IMAP, POP, web) could not be read on this scan".
- Copy addition, verbatim: "mail apps such as Outlook (IMAP/POP)" (Connect screen, landing page, guides that list what counts as use; `landing.test.tsx` changes with it).
- Changes line, verbatim: "now counted as active: reads mail in a mail app".
- Sentences, verbatim: "Nobody has ever signed in to this account (Google: first sign-in never completed)." and, with `changePasswordAtNextLogin` true, "…and its first password was never set."; Vault: "Vault may be what keeps this person's data under a retention rule or hold; check before removing it."; Voice: "Removing Voice releases the phone number; move the number first if it is still needed."; unpriced add-on: "set a price in Settings to see what it costs".
- Products read (id → treatment): `101034` Archived User inventory; `Google-Vault` REVIEW (SKU `Google-Vault-Former-Employee` inventory); `101033` Voice REVIEW; `101038`, `101054` AppSheet releasable; `101005` Cloud Identity Premium releasable; `101040` Chrome Enterprise Premium releasable; `101036` Meet Global Dialing releasable; `101039` Assured Controls REVIEW; `101052` Chat Interoperability releasable; `101050` Colab releasable; `101043` Additional Storage inventory. Education and Cloud Identity Free products are not read.
- No list price is seeded for add-ons (Rule 3): priced only by the admin's override (`ADMIN_DECLARED`), else `UNPRICED`.
- Money is `bigint` minor units beside a `char(3)` currency; every figure carries `MEASURED` / `LIST_PRICE_ESTIMATE` / `ADMIN_DECLARED` / `UNPRICED` provenance; nothing is converted.
- The only Google writes stay the three in `google/write/`; `ArchitectureTest` is unchanged (Rule 8).
- Migrations are expand-only (README "Database migrations and rolling deploys"; `MigrationSafetyTest`): V40, V41, V42, nullable or defaulted columns and new tables. Every new tenant-scoped table cascades from `tenant`, has a `tenant_id` index and tenant-scoped composite foreign keys (V9).
- Every change is verified end to end with `scripts/e2e-server.sh` before a deploy (docs/E2E.md, owner's rule).
- Design rulings go in `docs/decisions/2026-11-19-licence-signals-rulings.md`, numbered from **164** (the 2026-11-07 record ends at 163), format "N. **Title.** Why. Costs if wrong: …".
- Doc-only commits get `[skip ci]` in the message. Every commit message ends with the line `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Backend check: `cd backend && ./gradlew check --no-daemon` (tests + JaCoCo 80% gate; needs Docker). Frontend: `cd frontend && npm run build && npm run lint && npx vitest run --coverage` (80% gate).

## Review Focus

1. **Google refuses the mail-app names only on a landed date**, answering the newest candidate date with its not-landed 400 first: the scan must finish COMPLETE without the keys, never `SCAN_ERROR`. Test in Task 2 (`the probe walks past not-landed dates to the first decisive answer`) and Task 3 (`a domain whose Google refuses the mail-app keys still finishes, reads without them and says so`).
2. **One add-on product's listing fails on its second page** after a good first page: that product is unread, none of its first-page assignments are kept, and every other product is still read. Test in Task 9 (`a product that fails mid-listing keeps nothing of it, and the rest are read`).
3. **An approved add-on release whose product the next scan cannot read (403):** the proposal is not withdrawn as "licence gone" and an unknown outcome is not settled as landed. Test in Task 12 (`an add-on release is neither withdrawn nor settled by a scan that could not read its product`).
4. **`agreedToTerms = false` on a seat with a recent use signal:** no never-signed-in claim anywhere (finding details, proposal sentence, People tag and filter). Tests in Task 7 (`activity wins over agreedToTerms`) and Task 8 (`People tags and filters the licensed, unsuspended seats nobody ever signed in to, and a seat with use is never tagged never signed in`).
5. **The first scan to read the keys, after scans that did not:** an IMAP-only reader's DORMANT → ACTIVE flip is said once as "now counted as active: reads mail in a mail app", never as "returned to activity", and the next scan says nothing. Test in Task 4 (`a flip caused by gaining the keys is counted apart, once`).

---

## File Structure

**Part 1 (§1, mail-client use)**
- Modify `backend/src/main/kotlin/com/licencereclaim/google/ActivitySignalMapper.kt`: optional specs, three keys, `optionalParameterNames()`, `withoutOptional()`, `MAIL_APP_SIGNAL_KEYS`.
- Create `backend/src/main/kotlin/com/licencereclaim/google/OptionalSignalGuard.kt`: `SignalSelection`, `OptionalSignalGuard`.
- Modify `google/GoogleModel.kt` (`ParameterProbe`), `google/GoogleWorkspaceClient.kt`, `google/HttpGoogleWorkspaceClient.kt`, `google/RecordingGoogleWorkspaceClient.kt`, `scan/DormancyStage.kt`, `persistence/ScanResultRepository.kt`, `persistence/ScanJobRepository.kt`, `scan/HistoryService.kt`, `history/ChangeEngine.kt`, `agent/BriefingFacts.kt`, `agent/BriefingTemplate.kt`, `agent/BriefingValidator.kt`, `api/AgentController.kt`, `api/dto/AgentDto.kt`, `api/HistoryController.kt`, `api/dto/HistoryDto.kt`, `api/SeatController.kt`, `api/dto/SeatDto.kt`, `insight/SeatExplainer.kt`, `report/ReportHtml.kt`.
- Create `backend/src/main/resources/db/migration/V40__signal_set.sql`.
- Frontend: `src/lib/copy.ts`, `src/lib/landing.ts`, `index.html`, `src/screens/EvidenceDrawer.tsx`, `src/screens/History.tsx`, `src/lib/agent.ts`, `src/api/types.ts`.
- Guides under `backend/src/main/resources/guides/` (six sentences).
- e2e: `backend/src/e2e/kotlin/e2e/StubDomain.kt`, `GoogleStub.kt`.

**Part 2 (§2, never signed in)**
- Modify `google/GoogleModel.kt` (`GoogleUser`), `google/HttpGoogleWorkspaceClient.kt` (`USER_FIELDS`, `parseUser`), `persistence/SeatRepository.kt`, `persistence/ScanResultRepository.kt` (`saveVerdicts`, `signInFacts`, `NEVER_SIGNED_IN`, seat rows), `agent/FindingProducers.kt`, `agent/FindingInputsLoader.kt`, `agent/ProposalRules.kt` (`ProposalText`), `agent/OpenProposalFigures.kt`, `agent/ProposalDecisionService.kt`, `agent/BriefingFacts.kt`, `agent/BriefingTemplate.kt`, `agent/BriefingValidator.kt`, `api/AgentController.kt`, `api/dto/AgentDto.kt`, `api/SeatController.kt`, `api/dto/SeatDto.kt`.
- Create `backend/src/main/resources/db/migration/V41__sign_in_facts.sql`.
- Frontend: `src/screens/Seats.tsx`, `src/screens/SeatTable.tsx`, `src/lib/agent.ts`, `src/screens/AgentLines.tsx`, `src/api/types.ts`.
- e2e: `StubDomain.kt`, `GoogleStub.kt`.

**Part 3 (§3, every licence product)**
- Create `backend/src/main/kotlin/com/licencereclaim/google/AddOnProducts.kt`, `persistence/AddOnRepository.kt`, `scan/AddOnStage.kt`, `backend/src/main/resources/db/migration/V42__addon_licences.sql`.
- Modify `api/SeatController.kt` and `api/dto/SeatDto.kt` (`AddOnChipDto`, `InventoryAccountDto`, the seat page's add-on fields).
- Modify `google/GoogleModel.kt` (`AddOnRead`, `AddOnListing`), `google/GoogleWorkspaceClient.kt`, `google/HttpGoogleWorkspaceClient.kt`, `google/RecordingGoogleWorkspaceClient.kt`, `scan/ScanOrchestrator.kt`, `scan/SavingsRecomputeService.kt`, `persistence/ScanResultRepository.kt` (`deleteResults`, `skuNames*`), `persistence/SeatRepository.kt` (`SEAT_REFERENCES`), `persistence/SkuPriceRepository.kt`, `persistence/ProposalRepository.kt`, `agent/AgentModel.kt`, `agent/FindingProducers.kt`, `agent/FindingInputsLoader.kt`, `agent/AgentScanHook.kt`, `agent/ProposalRules.kt`, `agent/OpenProposalFigures.kt`, `agent/ActionExecutor.kt`, `agent/DomainProfile.kt`, `api/dto/ProfileDto.kt`.
- Frontend: create `src/screens/ArchivedAccounts.tsx`; modify `src/screens/Seats.tsx`, `src/screens/SeatTable.tsx`, `src/screens/useProfileCard.tsx`, `src/lib/agent.ts`, `src/api/types.ts`.
- e2e: `StubDomain.kt`, `GoogleStub.kt`.

**Docs:** `docs/decisions/2026-11-19-licence-signals-rulings.md` (create), `docs/DATA-INVENTORY.md`, `docs/legal/privacy-policy.md`, `docs/legal/data-processing-agreement.md`, `docs/FEATURES.md`, `docs/E2E.md`.

---

# Part 1 — Mail-client readers count as active (spec §1)

### Task 1: The mail-app signals in the mapper and the per-seat "why"

**Files:**
- Create: `docs/decisions/2026-11-19-licence-signals-rulings.md`
- Modify: `backend/src/main/kotlin/com/licencereclaim/google/ActivitySignalMapper.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/insight/SeatExplainer.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/google/ActivitySignalMapperTest.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/insight/SeatExplainerTest.kt`

**Interfaces:**
- Produces: `SignalSpec.optional: Boolean` (default `false`); `TimestampSignal(key, aliases, optional = false)`; `ActivitySignalMapper.optionalParameterNames(): List<String>`; `ActivitySignalMapper.withoutOptional(): ActivitySignalMapper`; `ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS: List<String>`; `SeatExplainer.MAIL_APP_LABELS: Map<String, String>`.

- [ ] **Step 1: Create the rulings file with the planning rulings**

Create `docs/decisions/2026-11-19-licence-signals-rulings.md`:

```markdown
# Licence signals — rulings, preserved

Mail-client use, never-claimed accounts and every licence product ([spec](../superpowers/specs/2026-11-19-licence-signals-design.md);
plan `docs/superpowers/plans/2026-11-19-licence-signals.md`), built on branch `licence-signals-2026-11`. Numbering continues
[the 2026-11-07 record](2026-11-07-agent-step3a-rulings.md), which ends at 163. The format follows it.

## Decisions made in planning

164. **The optional-signal probe walks the resolver's candidate dates.** The spec's one probe of the newest candidate date (today − 2) is almost always answered with Google's not-landed 400, which keeps the keys untested; a refused name would then fail the scan on the first landed date. The probe asks today − 2 … today − 7 in turn and stops at the first decisive answer: accepted (a 200 with rows, or with no rows and no not-landed warning) keeps the keys; a 400 that is not the not-landed answer drops them; a 404, the not-landed 400, or a 200 with no rows and a not-landed warning moves to the next date; a transient error, a 401/403 or any other status keeps them (the spec's rule, so the guard never makes a scan weaker over a blip). Costs if wrong: up to six one-row requests per scan, each kept as evidence.
165. **`signal_set_changed` records a change in either direction.** A scan from before V40 (`optional_signals_dropped` null) counts as not having read the keys. Losing the keys after a scan that read them turns mail-app-only readers DORMANT because the measure changed, the mirror of gaining them. Costs if wrong: none known; the first scan after deploy is always a change.
166. **"Now counted as active" is a DORMANT → ACTIVE transition (HIGH confidence on both sides) on a scan that gained the keys, for a seat whose every use signal inside the window on the new scan is a mail-app key.** A seat with any other in-window use signal returned to activity for real. When the keys were lost, a seat that was ACTIVE only through them on the earlier scan is left out of "became inactive". Costs if wrong: a seat that both started using a mail app and came back from leave is counted as "now counted", not "returned".
167. **An older scan (`optional_signals_dropped` null) shows the drawer's "could not be read" line.** It did not read them either, and the coverage note now says mail apps are read. Costs if wrong: the line on every pre-deploy scan's drawer.
168. **A mail-app signal is a `TimestampSignal` like Gmail's, under the documented key first.** The alias is the `last_..._time` form Google used for `timestamp_last_interaction` on 2026-10-10; the integer-unit and "never" handling are the same. Costs if wrong: none; an unknown name degrades one signal.
169. **When the keys are dropped, the scan judges exactly as before (spec §1).** DORMANT verdicts are not downgraded to DEGRADED for want of the mail-app signals. Downgrading would stop every release in a domain where Google refuses the names. Costs if wrong: a mail-app-only reader can be proposed for release on a dropped scan, as today.
170. **The guides get the factual clause without a new `updated:` date.** One clause about what is read does not make a page newer. Costs if wrong: a crawler sees the old date on a page that changed by a clause.
171. **The two Directory booleans live on `seat` (latest) and on `dormancy_verdict` (this scan), copied in `saveVerdicts`.** The V18 last-login pattern; archived seats have no verdict and never get the claim. Costs if wrong: none; two columns each.
172. **"Never signed in" needs no use signal on this scan, any signal counted as use included (a sign-in timestamp too).** `agreedToTerms = false` with a use signal is a contradiction: logged once per scan with the seat ids only, and the fact is not shown. Costs if wrong: an account Google still marks unclaimed but that a phone keeps in use is not tagged.
173. **The never-signed-in sentence is built from the finding's flags by `ProposalText`, not stored as text.** Template sentences live in one place (agent spec §2.2). Costs if wrong: none.
174. **People's "Never signed in" is a filter in the menu, not a quick chip.** The quick chips are the views most admins want. Costs if wrong: one click more.
175. **`AddOnStage` runs after the AI seat stage, isolated like it.** Still after the roster (spec §3), and it needs only the roster. Costs if wrong: none.
176. **A product's read is READ, NOT_READABLE (400 or 404) or UNREAD (403, transient, unparseable, any other status).** A product that fails on any page keeps none of its pages. Open add-on findings of a product not READ stay open; the whole kind stays open when the stage recorded no fetched scan. Costs if wrong: a finding about a product the domain dropped stays open until it is read again.
177. **AppSheet Core (`1010380001`) is inventory only.** It comes with most Business editions at no extra cost, so releasing it saves nothing; to be confirmed live (plan, "checked live"). Costs if wrong: a paid AppSheet Core seat on an idle account is not flagged.
178. **A releasable add-on is proposed for release only when it has a figure.** As every release the rules make; `OpenProposalFigures` withdraws an unpriced rule-made release. The finding stays visible, unpriced, with "set a price in Settings to see what it costs". Costs if wrong: an admin who prices nothing sees findings and no release.
179. **Add-on proposals reuse `RELEASE_LICENCE` and `REVIEW`.** A release is keyed by its SKU like any release, so it never collides with the seat's Workspace release. A review carries the SKU in its key (`about = ADDON_ON_IDLE_SEAT`), so Vault and Voice on one seat are two reviews, and is raised once, on the scan that found the finding, like the super-admin reviews. A review carries no figure. Costs if wrong: a review marked done is not raised again while the same finding stays open.
180. **An add-on release's eligibility is its own finding (open, HIGH, OPEN admin state, kind and seat not ignored) and `ProposalRules.writeBlocker`.** Not `seatBlocker`, which requires an idle-kind finding an archived seat never has. Costs if wrong: none known.
181. **An unknown add-on release whose product the newest scan did not read stays held** until a scan reads it: never sent twice (ruling 21). An approval that comes to run while the newest scan could not read its product finds no product id and is skipped (`PRODUCT_UNKNOWN`), as any release whose product is unknown; a later scan may propose it again. Costs if wrong: such a proposal can wait until its product is readable again, or be approved twice.
182. **Assured Controls' review says:** "Assured Controls may be part of a data-location or compliance commitment; check before removing it." The spec gives no sentence for it. Costs if wrong: a sentence to reword.
183. **Add-ons reach People on the seat page itself (`SeatPageDto.addOns`, `archivedAccounts`, `vaultFormerEmployees`), not from a second endpoint.** Archived seats have no verdict, so they are their own section, not seat-table rows; one response keeps the chips, the unread note and the archived list from the same scan, and a second request would reorder every People test's mocked fetches. Costs if wrong: the archived list rides on every page of the seat list.
184. **Add-on SKUs join Settings' price list and `isKnownSku`.** The unassigned-seat calculator sees them with no commitment, so no unassigned figure comes from them. Costs if wrong: more rows in Settings.

## Decisions made in the build
```

- [ ] **Step 2: Write the failing mapper tests**

Append to `ActivitySignalMapperTest` (inside the class):

```kotlin
    @Test
    fun `mail read in a mail app or on the web counts as use, under the documented key or Google's last_time form`() {
        val date = java.time.LocalDate.of(2026, 9, 16)
        val signals = ActivitySignalMapper().map(
            UsageReportRow("u1", mapOf(
                "gmail:last_imap_time" to "2026-09-10T08:00:00Z",
                "gmail:timestamp_last_pop" to "1757491200",
                "gmail:last_webmail_time" to "2026-09-12T09:00:00Z",
            )),
            date,
        )
        val byKey = signals.associateBy { it.signalKey }
        assertThat(byKey.keys).contains("gmail:timestamp_last_imap", "gmail:timestamp_last_pop", "gmail:timestamp_last_webmail")
        assertThat(byKey.getValue("gmail:timestamp_last_imap").lastActiveAt).isEqualTo(java.time.Instant.parse("2026-09-10T08:00:00Z"))
        assertThat(byKey.getValue("gmail:timestamp_last_pop").lastActiveAt).isEqualTo(java.time.Instant.ofEpochSecond(1_757_491_200))
        assertThat(byKey.getValue("gmail:timestamp_last_webmail").lastActiveAt).isEqualTo(java.time.Instant.parse("2026-09-12T09:00:00Z"))
        assertThat(signals.filter { it.signalKey in ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS }).allSatisfy { assertThat(it.countsAsUse).isTrue() }
    }

    @Test
    fun `Google's never sentinel on a mail-app key is no activity`() {
        val signals = ActivitySignalMapper().map(
            UsageReportRow("u1", mapOf("gmail:last_imap_time" to "1970-01-01T00:00:00.000Z", "gmail:timestamp_last_pop" to "0")),
            java.time.LocalDate.of(2026, 9, 16),
        )
        assertThat(signals.filter { it.signalKey in ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS }).allSatisfy { assertThat(it.lastActiveAt).isNull() }
    }

    @Test
    fun `the mail-app keys are the only optional ones, and dropping them leaves exactly the signals read before`() {
        val all = ActivitySignalMapper()
        assertThat(all.optionalParameterNames()).containsExactlyElementsOf(ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS)
        assertThat(all.withoutOptional().parameterNames()).containsExactly(
            "accounts:last_login_time", "gmail:timestamp_last_interaction", "gmail:num_emails_sent", "gmail:num_emails_received",
            "drive:timestamp_last_active_usage", "drive:num_items_created",
            "chat:num_28day_conversations_read", "chat:num_28day_messages_and_reactions_sent",
        )
        assertThat(all.withoutOptional().optionalParameterNames()).isEmpty()
    }

    @Test
    fun `last access is never asked for: mail delivery can move it`() {
        assertThat(ActivitySignalMapper().parameterNames()).doesNotContain("gmail:timestamp_last_access")
    }
```

Add `UsageReportRow` to the imports if the file does not already import it (it is in `com.licencereclaim.google`, the same package, so no import is needed).

- [ ] **Step 3: Write the failing explainer test**

Append to `SeatExplainerTest`:

```kotlin
    @Test
    fun `the three mail-app signals are named as the admin knows them`() {
        assertThat(SeatExplainer.appOf("gmail:timestamp_last_imap")).isEqualTo("Mail app (IMAP)")
        assertThat(SeatExplainer.appOf("gmail:timestamp_last_pop")).isEqualTo("Mail app (POP)")
        assertThat(SeatExplainer.appOf("gmail:timestamp_last_webmail")).isEqualTo("Gmail on the web")
        assertThat(SeatExplainer.appOf("gmail:timestamp_last_interaction")).isEqualTo("Gmail")
    }

    @Test
    fun `an active seat kept active by a mail app says so`() {
        val text = SeatExplainer.explain(
            SeatExplanationInput(
                DormancyState.ACTIVE, Confidence.HIGH, suspended = false,
                lastActivityAt = java.time.Instant.parse("2026-09-10T08:00:00Z"),
                determiningSignal = "gmail:timestamp_last_imap", lastLoginMisleading = false,
            ),
        )
        assertThat(text).startsWith("Last used Mail app (IMAP) on 10 September 2026.")
    }
```

- [ ] **Step 4: Run the tests to see them fail**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.google.ActivitySignalMapperTest' --tests 'com.licencereclaim.insight.SeatExplainerTest'`
Expected: FAIL (`MAIL_APP_SIGNAL_KEYS`, `optionalParameterNames`, `withoutOptional` unresolved; `appOf` returns "Gmail").

- [ ] **Step 5: Implement the mapper change**

In `ActivitySignalMapper.kt`, replace the `SignalSpec` interface and `TimestampSignal`:

```kotlin
sealed interface SignalSpec {
    val key: String
    /**
     * A key Google may refuse (spec 2026-11-19 §1). A refused parameter fails the whole usage request, so the scan asks
     * about these first ([OptionalSignalGuard]) and reads without them rather than fail.
     */
    val optional: Boolean get() = false
}

/**
 * A parameter whose value is the moment of last interaction. [aliases] are other names Google
 * returns the same value under; the signal is still recorded under [key], so evidence, verdicts
 * and the UI see one name whichever one Google used.
 */
data class TimestampSignal(
    override val key: String,
    val aliases: List<String> = emptyList(),
    override val optional: Boolean = false,
) : SignalSpec
```

In the class body, after `parameterNames()`:

```kotlin
    /** The keys [OptionalSignalGuard] asks Google about before a scan. */
    fun optionalParameterNames(): List<String> = specs.filter { it.optional }.map { it.key }

    /** This mapper without its optional keys: what a scan reads when Google refused them. */
    fun withoutOptional(): ActivitySignalMapper = ActivitySignalMapper(specs.filterNot { it.optional })
```

In the companion, before `DEFAULT_SIGNALS`:

```kotlin
        /**
         * Mail read in a mail client (IMAP, POP) or on the web (spec 2026-11-19 §1). Google's Gmail parameter page lists
         * them apart from `timestamp_last_interaction` and does not say whether that one includes IMAP or POP, so a person
         * who only reads mail in Outlook or Apple Mail could show no use at all. Each covers the last 30 days, inside the
         * shortest threshold, so a value present is inside the window and absence proves nothing, as for every timestamp.
         * `gmail:timestamp_last_access` is not read: Google says mail delivery can move it.
         */
        val MAIL_APP_SIGNAL_KEYS: List<String> = listOf("gmail:timestamp_last_imap", "gmail:timestamp_last_pop", "gmail:timestamp_last_webmail")
```

Append to `DEFAULT_SIGNALS` (after the two Chat signals, so the existing order of the request is unchanged):

```kotlin
            TimestampSignal("gmail:timestamp_last_imap", aliases = listOf("gmail:last_imap_time"), optional = true),
            TimestampSignal("gmail:timestamp_last_pop", aliases = listOf("gmail:last_pop_time"), optional = true),
            TimestampSignal("gmail:timestamp_last_webmail", aliases = listOf("gmail:last_webmail_time"), optional = true),
```

- [ ] **Step 6: Implement the labels**

In `SeatExplainer.kt`, replace `appOf` and add the map beside `CREATION_SIGNAL`:

```kotlin
    /** Spec 2026-11-19 §1: the mail-app signals by the names an admin uses. */
    val MAIL_APP_LABELS: Map<String, String> = mapOf(
        "gmail:timestamp_last_imap" to "Mail app (IMAP)",
        "gmail:timestamp_last_pop" to "Mail app (POP)",
        "gmail:timestamp_last_webmail" to "Gmail on the web",
    )

    fun appOf(signalKey: String?): String = MAIL_APP_LABELS[signalKey] ?: when (signalKey?.substringBefore(':')) {
        "gmail" -> "Gmail"
        "drive" -> "Drive"
        "chat" -> "Chat"
        "accounts" -> SIGN_IN
        else -> "Workspace"
    }
```

- [ ] **Step 7: Run the tests to see them pass, and the suites that pin the signal list**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.google.*' --tests 'com.licencereclaim.insight.SeatExplainerTest' --tests 'com.licencereclaim.scan.SampleDatesTest' --tests 'com.licencereclaim.EndToEndFixtureTest'`
Expected: PASS. If a test pinned the exact parameter list (for example `the default signals read Chat…`), update its expected list to `ActivitySignalMapper().parameterNames()` order, which now ends with the three mail-app keys. The fixture's 916.90 EUR must not move: its rows carry no mail-app parameter.

- [ ] **Step 8: Commit**

```bash
git add docs/decisions/2026-11-19-licence-signals-rulings.md backend/src/main/kotlin/com/licencereclaim/google/ActivitySignalMapper.kt backend/src/main/kotlin/com/licencereclaim/insight/SeatExplainer.kt backend/src/test/kotlin/com/licencereclaim/google/ActivitySignalMapperTest.kt backend/src/test/kotlin/com/licencereclaim/insight/SeatExplainerTest.kt
git commit -m "Mail-app signals: IMAP, POP and web mail count as use, marked optional

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 2: The optional-parameter probe and the guard

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/google/OptionalSignalGuard.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/google/GoogleModel.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/google/GoogleWorkspaceClient.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/google/HttpGoogleWorkspaceClient.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/google/RecordingGoogleWorkspaceClient.kt`
- Modify: `backend/src/test/kotlin/com/licencereclaim/google/FakeGoogleWorkspaceClient.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/google/HttpParameterProbeTest.kt` (create)
- Test: `backend/src/test/kotlin/com/licencereclaim/google/OptionalSignalGuardTest.kt` (create)

**Interfaces:**
- Consumes: `ActivitySignalMapper.optionalParameterNames()`, `withoutOptional()` (Task 1); `SnapshotDateResolver.OLDEST_LAG_DAYS`, `GIVE_UP_LAG_DAYS`.
- Produces: `enum class ParameterProbe { ACCEPTED, REJECTED, NOT_LANDED, UNAVAILABLE }`; `GoogleWorkspaceClient.probeUsageParameters(date: LocalDate, parameters: List<String>): ParameterProbe` (default `ACCEPTED`); `data class SignalSelection(val mapper: ActivitySignalMapper, val dropped: Boolean)`; `object OptionalSignalGuard { fun select(client: GoogleWorkspaceClient, today: LocalDate, mapper: ActivitySignalMapper): SignalSelection }`; `FakeGoogleWorkspaceClient(..., rejectedParameters: Set<String> = emptySet())`.

- [ ] **Step 1: Write the failing HTTP probe tests**

Create `HttpParameterProbeTest.kt`:

```kotlin
package com.licencereclaim.google

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.QueueDispatcher
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.web.client.RestClient
import java.time.LocalDate

/** Spec 2026-11-19 §1, ruling 164: what one probe of the optional usage parameters makes of Google's answer. */
class HttpParameterProbeTest {
    private lateinit var server: MockWebServer
    private val recorded = mutableListOf<Pair<String, Int>>()
    private val date = LocalDate.of(2026, 9, 16)
    private val keys = ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS

    @BeforeEach
    fun start() {
        server = MockWebServer()
        (server.dispatcher as QueueDispatcher).setFailFast(true)
        server.start()
    }

    @AfterEach
    fun stop() = server.shutdown()

    private fun client() = HttpGoogleWorkspaceClient(
        restClient = RestClient.builder().build(), accessToken = { "t" }, customerId = "C1",
        rawRecorder = RawResponseRecorder { _, endpoint, _, _, status -> recorded += endpoint to status },
        adminBaseUrl = server.url("").toString().trimEnd('/'), licensingBaseUrl = server.url("").toString().trimEnd('/'),
        maxAttempts = 2, baseBackoffMs = 1L,
    )

    private fun json(status: Int, body: String) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)

    @Test
    fun `rows back means Google accepted the names, asked for one row of those keys only`() {
        server.enqueue(json(200, """{"usageReports":[{"entity":{"profileId":"1"},"parameters":[]}]}"""))
        assertThat(client().probeUsageParameters(date, keys)).isEqualTo(ParameterProbe.ACCEPTED)
        val path = server.takeRequest().path!!
        assertThat(path).startsWith("/admin/reports/v1/usage/users/all/dates/2026-09-16?maxResults=1&parameters=")
            .endsWith("parameters=${keys.joinToString(",")}")
        assertThat(recorded).containsExactly("userUsageReport.get" to 200)
    }

    @Test
    fun `a 400 that is not the not-landed answer is a refused name`() {
        server.enqueue(json(400, """{"error":{"code":400,"message":"Invalid value '[gmail:timestamp_last_imap]'. Values must match the format"}}"""))
        assertThat(client().probeUsageParameters(date, keys)).isEqualTo(ParameterProbe.REJECTED)
    }

    @Test
    fun `the not-landed 400, a 404 and a 200 with only a not-landed warning say nothing about the names`() {
        server.enqueue(json(400, """{"error":{"code":400,"message":"Data for dates later than 2026-09-15 is not yet available. Please check back later"}}"""))
        server.enqueue(json(404, """{"error":{"code":404}}"""))
        server.enqueue(json(200, """{"warnings":[{"code":"DATA_NOT_AVAILABLE","message":"not yet"}]}"""))
        repeat(3) { assertThat(client().probeUsageParameters(date, keys)).isEqualTo(ParameterProbe.NOT_LANDED) }
    }

    @Test
    fun `a landed date with no rows and no warning accepted the names`() {
        server.enqueue(json(200, """{"kind":"admin#reports#usageReports"}"""))
        assertThat(client().probeUsageParameters(date, keys)).isEqualTo(ParameterProbe.ACCEPTED)
    }

    @Test
    fun `retries exhausted, a refused permission or an odd status is unavailable, never a refusal`() {
        server.enqueue(json(503, "{}")); server.enqueue(json(503, "{}"))
        assertThat(client().probeUsageParameters(date, keys)).isEqualTo(ParameterProbe.UNAVAILABLE)
        server.enqueue(json(403, """{"error":{"code":403,"errors":[{"reason":"forbidden"}]}}"""))
        assertThat(client().probeUsageParameters(date, keys)).isEqualTo(ParameterProbe.UNAVAILABLE)
        server.enqueue(json(418, "{}"))
        assertThat(client().probeUsageParameters(date, keys)).isEqualTo(ParameterProbe.UNAVAILABLE)
    }
}
```

- [ ] **Step 2: Write the failing guard tests**

Create `OptionalSignalGuardTest.kt`:

```kotlin
package com.licencereclaim.google

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate

class OptionalSignalGuardTest {
    private val today = LocalDate.of(2026, 9, 21)

    /** Answers each probed date from [answers] (lag in days -> answer), NOT_LANDED otherwise, and records what was asked. */
    private class Scripted(private val today: LocalDate, private val answers: Map<Int, ParameterProbe>) :
        GoogleWorkspaceClient by FixtureDomain.client {
        val asked = mutableListOf<Pair<LocalDate, List<String>>>()
        override fun probeUsageParameters(date: LocalDate, parameters: List<String>): ParameterProbe {
            asked += date to parameters
            return answers[java.time.temporal.ChronoUnit.DAYS.between(date, today).toInt()] ?: ParameterProbe.NOT_LANDED
        }
    }

    @Test
    fun `the probe walks past not-landed dates to the first decisive answer`() {
        val client = Scripted(today, mapOf(4 to ParameterProbe.REJECTED, 5 to ParameterProbe.ACCEPTED))
        val selection = OptionalSignalGuard.select(client, today, ActivitySignalMapper())
        assertThat(selection.dropped).isTrue()
        assertThat(selection.mapper.parameterNames()).doesNotContainAnyElementsOf(ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS)
        assertThat(client.asked.map { it.first }).containsExactly(today.minusDays(2), today.minusDays(3), today.minusDays(4))
        assertThat(client.asked).allSatisfy { assertThat(it.second).containsExactlyElementsOf(ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS) }
    }

    @Test
    fun `an accepted answer keeps every key`() {
        val selection = OptionalSignalGuard.select(Scripted(today, mapOf(3 to ParameterProbe.ACCEPTED)), today, ActivitySignalMapper())
        assertThat(selection.dropped).isFalse()
        assertThat(selection.mapper.parameterNames()).containsAll(ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS)
    }

    @Test
    fun `an unavailable answer, or no landed date at all, keeps them: the guard never makes a scan weaker over a blip`() {
        assertThat(OptionalSignalGuard.select(Scripted(today, mapOf(2 to ParameterProbe.UNAVAILABLE)), today, ActivitySignalMapper()).dropped).isFalse()
        val none = Scripted(today, emptyMap())
        assertThat(OptionalSignalGuard.select(none, today, ActivitySignalMapper()).dropped).isFalse()
        assertThat(none.asked).hasSize(SnapshotDateResolver.GIVE_UP_LAG_DAYS - SnapshotDateResolver.OLDEST_LAG_DAYS + 1)
    }

    @Test
    fun `a mapper with no optional key asks nothing`() {
        val client = Scripted(today, emptyMap())
        val selection = OptionalSignalGuard.select(client, today, ActivitySignalMapper().withoutOptional())
        assertThat(selection.dropped).isFalse()
        assertThat(client.asked).isEmpty()
    }
}
```

- [ ] **Step 3: Run the tests to see them fail**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.google.HttpParameterProbeTest' --tests 'com.licencereclaim.google.OptionalSignalGuardTest'`
Expected: FAIL to compile (`ParameterProbe`, `probeUsageParameters`, `OptionalSignalGuard` unresolved).

- [ ] **Step 4: Add the model and the interface method**

In `GoogleModel.kt`, after `enum class UsageAvailability`:

```kotlin
/**
 * What Google made of a one-row request for some usage parameters on one date ([GoogleWorkspaceClient.probeUsageParameters],
 * spec 2026-11-19 §1). [NOT_LANDED] says nothing about the names: the date had no data to answer with.
 */
enum class ParameterProbe { ACCEPTED, REJECTED, NOT_LANDED, UNAVAILABLE }
```

In `GoogleWorkspaceClient.kt`, after `usageAvailability`:

```kotlin
    /**
     * Whether Google accepts [parameters] in a user usage request for [date] (spec 2026-11-19 §1), from a one-row page.
     * A client that cannot ask answers [ParameterProbe.ACCEPTED]: the scan then reads exactly what it would without the guard.
     */
    fun probeUsageParameters(date: LocalDate, parameters: List<String>): ParameterProbe = ParameterProbe.ACCEPTED
```

- [ ] **Step 5: Implement the HTTP probe**

In `HttpGoogleWorkspaceClient.kt`, after `usageAvailability`:

```kotlin
    /**
     * One row of [parameters] for [date], asked only to learn whether Google accepts those names (ruling 164). The answer
     * is recorded like every other: it is what the scan's choice of signals rests on. Never throws.
     */
    override fun probeUsageParameters(date: LocalDate, parameters: List<String>): ParameterProbe {
        val dateStr = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
        val paramsCsv = parameters.joinToString(",")
        val url = "$adminBaseUrl/admin/reports/v1/usage/users/all/dates/$dateStr?maxResults=1&parameters=$paramsCsv"
        val requestParams = requestParamsOf("date" to dateStr, "parameters" to paramsCsv, "maxResults" to 1, "purpose" to "optional-parameters")
        return try {
            GoogleRetry.withBackoff(maxAttempts, baseBackoffMs, maxBackoffMs, maxRetryAfterMs) {
                val raw = performGet(url)
                recordRaw("reports", "userUsageReport.get", requestParams, raw)
                when {
                    raw.status in 200..299 -> if (answeredFor(raw.body)) ParameterProbe.ACCEPTED else ParameterProbe.NOT_LANDED
                    raw.status == 404 || isNotYetAvailable(raw) -> ParameterProbe.NOT_LANDED
                    isRetryable(raw) ->
                        throw RetryableGoogleException("Google reports.userUsageReport.get probe returned ${raw.status}", retryAfterMs = raw.retryAfterMs)
                    raw.status == 400 -> ParameterProbe.REJECTED
                    else -> ParameterProbe.UNAVAILABLE
                }
            }
        } catch (e: RetryableGoogleException) {
            ParameterProbe.UNAVAILABLE
        }
    }

    /** A 200 that answers for the parameters: rows, or no rows and no word that the date has not landed. */
    private fun answeredFor(body: String): Boolean {
        val root = runCatching { json.readTree(body) }.getOrNull()?.takeIf { it.isObject } ?: return false
        val rows = root["usageReports"]
        return (rows != null && rows.isArray && rows.size() > 0) || !hasAvailabilityWarning(body)
    }
```

- [ ] **Step 6: Record it in the parsed-view recorder**

In `RecordingGoogleWorkspaceClient.kt`, after `usageAvailability`:

```kotlin
    override fun probeUsageParameters(date: LocalDate, parameters: List<String>): ParameterProbe =
        delegate.probeUsageParameters(date, parameters)
            .also {
                record(
                    "reports", "userUsageReport.get optional-parameters probe",
                    mapOf("date" to date.toString(), "parameters" to parameters, "maxResults" to 1), mapOf("outcome" to it.name),
                )
            }
```

- [ ] **Step 7: Implement the guard**

Create `OptionalSignalGuard.kt`:

```kotlin
package com.licencereclaim.google

import org.slf4j.LoggerFactory
import java.time.LocalDate

/** What one scan reads (spec 2026-11-19 §1): every signal, or every signal but the optional ones Google refused. */
data class SignalSelection(val mapper: ActivitySignalMapper, val dropped: Boolean)

/**
 * Asks Google, before the snapshot date is resolved, whether it accepts the optional usage parameters. A parameter Google
 * does not accept fails the whole usage request with a 400, which would fail the scan; without the optional keys the scan
 * reads exactly what it read before them, so this can only stop a regression, never cause one.
 *
 * Walks the resolver's candidate dates (ruling 164): the newest is almost never landed, and Google's not-landed answer
 * says nothing about the names. Stops at the first decisive answer; a refusal drops the keys for this scan, said once.
 */
object OptionalSignalGuard {
    private val log = LoggerFactory.getLogger(OptionalSignalGuard::class.java)

    fun select(client: GoogleWorkspaceClient, today: LocalDate, mapper: ActivitySignalMapper): SignalSelection {
        val optional = mapper.optionalParameterNames()
        if (optional.isEmpty()) return SignalSelection(mapper, dropped = false)
        for (lag in SnapshotDateResolver.OLDEST_LAG_DAYS..SnapshotDateResolver.GIVE_UP_LAG_DAYS) {
            when (client.probeUsageParameters(today.minusDays(lag.toLong()), optional)) {
                ParameterProbe.ACCEPTED, ParameterProbe.UNAVAILABLE -> return SignalSelection(mapper, dropped = false)
                ParameterProbe.REJECTED -> {
                    log.warn("Google refused the optional usage parameters {}; this scan reads without them", optional)
                    return SignalSelection(mapper.withoutOptional(), dropped = true)
                }
                ParameterProbe.NOT_LANDED -> Unit
            }
        }
        return SignalSelection(mapper, dropped = false)
    }
}
```

- [ ] **Step 8: Let the test fake refuse names**

In `FakeGoogleWorkspaceClient.kt`, add a constructor parameter after `hygieneAvailable`:

```kotlin
    /** Parameters this domain's Google refuses: a probe naming one is REJECTED on a landed date, and a report naming one throws, as Google's 400 does. */
    private val rejectedParameters: Set<String> = emptySet(),
```

Add the override and the refusal to both report reads:

```kotlin
    /** Each probe asked for: the date and the parameters. */
    val probes: MutableList<Pair<LocalDate, List<String>>> = mutableListOf()

    override fun probeUsageParameters(date: LocalDate, parameters: List<String>): ParameterProbe {
        probes += date to parameters
        if (date !in availableDates) return ParameterProbe.NOT_LANDED
        return if (parameters.any { it in rejectedParameters }) ParameterProbe.REJECTED else ParameterProbe.ACCEPTED
    }

    private fun refuseRejected(parameters: List<String>) {
        if (parameters.any { it in rejectedParameters }) throw PermanentGoogleException("Google reports.userUsageReport.get returned 400")
    }
```

and call `refuseRejected(parameters)` as the first line of `usageAvailability` and of `getUserUsageReport`.

- [ ] **Step 9: Run the tests to see them pass**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.google.*'`
Expected: PASS.

- [ ] **Step 10: Commit**

```bash
git add backend/src/main/kotlin/com/licencereclaim/google backend/src/test/kotlin/com/licencereclaim/google
git commit -m "Probe the optional usage parameters before a scan, walking to a landed date

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 3: The guard in the scan, recorded on the job, and the drawer's flag

**Files:**
- Create: `backend/src/main/resources/db/migration/V40__signal_set.sql`
- Modify: `backend/src/main/kotlin/com/licencereclaim/scan/DormancyStage.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/persistence/ScanResultRepository.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/persistence/ScanJobRepository.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/api/SeatController.kt`, `api/dto/SeatDto.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/scan/DormancyStageTest.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/api/SignalsApiTest.kt`

**Interfaces:**
- Consumes: `OptionalSignalGuard.select` (Task 2), `FakeGoogleWorkspaceClient(rejectedParameters = …)`.
- Produces: `scan_job.optional_signals_dropped boolean` (null before V40), `scan_job.signal_set_changed boolean not null default false`; `ScanJob.optionalSignalsDropped: Boolean?`, `ScanJob.signalSetChanged: Boolean`; `ScanResultRepository.saveSignalSet(tenantId: UUID, jobId: UUID, optionalSignalsDropped: Boolean)`; `saveScanResults(..., optionalSignalsDropped: Boolean = false)`; `SeatSignalsDto.mailAppSignalsRead: Boolean`.

- [ ] **Step 1: Write the failing stage tests**

Append to `DormancyStageTest` (it extends the Postgres-backed base and has `seedPrices`, `tenants`, `jobs`, `results` and the `stage` under test; reuse its existing `dormancyStage`/`rosterStage` fields as the other tests in the file do):

```kotlin
    @Test
    fun `a domain whose Google refuses the mail-app keys still finishes, reads without them and says so`() {
        seedPrices()
        val tenant = tenants.create("C-dorm-reject", "dorm-reject.test")
        val full = ActivitySignalMapper().parameterNames()
        val refusing = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, full).rows },
            rejectedParameters = ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS.toSet(),
        )
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, refusing, FixtureDomain.TODAY)

        assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(job.optionalSignalsDropped).isTrue()
        assertThat(refusing.reportDates).isNotEmpty()
        assertThat(results.savingsLines(tenant.id, job.id).sumOf { it.monthlyAmount?.minorUnits ?: 0 })
            .isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR)
    }

    @Test
    fun `a domain that accepts them records them read, and the first scan is no change of signal set`() {
        seedPrices()
        val tenant = tenants.create("C-dorm-accept", "dorm-accept.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        assertThat(job.optionalSignalsDropped).isFalse()
        assertThat(job.signalSetChanged).isFalse()
    }

    @Test
    fun `reading the keys after a scan that dropped them is a change of signal set, and the scan after that is not`() {
        seedPrices()
        val tenant = tenants.create("C-dorm-change", "dorm-change.test")
        val full = ActivitySignalMapper().parameterNames()
        val usage = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, full).rows }
        val users = FixtureDomain.client.listUsers()
        val licences = FixtureDomain.client.listLicenceAssignments()
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS,
            FakeGoogleWorkspaceClient(users, licences, usage, rejectedParameters = ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS.toSet()), FixtureDomain.TODAY)
        val second = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FakeGoogleWorkspaceClient(users, licences, usage), FixtureDomain.TODAY)
        val third = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FakeGoogleWorkspaceClient(users, licences, usage), FixtureDomain.TODAY)
        assertThat(second.signalSetChanged).isTrue()
        assertThat(third.signalSetChanged).isFalse()
    }
```

If `DormancyStageTest` has no `orchestrator` field, add `@Autowired lateinit var orchestrator: ScanOrchestrator` (it is on `ApiTestBase` as `orchestrator` if the test extends it). Import `com.licencereclaim.persistence.ScanStatus`, `com.licencereclaim.google.FakeGoogleWorkspaceClient`.

- [ ] **Step 2: Write the failing API test**

Append to `SignalsApiTest` (it extends `ApiTestBase`; `signedIn(tenantId)` is the request helper the file uses):

```kotlin
    @Test
    fun `the signal trail says whether this scan could read mail-app use`() {
        seedPrices()
        val tenant = tenants.create("C-sig-mailapp", "sig-mailapp.test")
        val full = ActivitySignalMapper().parameterNames()
        val refusing = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, full).rows },
            rejectedParameters = setOf("gmail:timestamp_last_imap"),
        )
        val dropped = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, refusing, FixtureDomain.TODAY)
        val seat = anySeatId(tenant.id)
        mockMvc.get("/api/v1/seats/$seat/signals?jobId=${dropped.id}") { signedIn(tenant.id) }
            .andExpect { status { isOk() }; jsonPath("$.mailAppSignalsRead") { value(false) } }

        val read = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        mockMvc.get("/api/v1/seats/$seat/signals?jobId=${read.id}") { signedIn(tenant.id) }
            .andExpect { status { isOk() }; jsonPath("$.mailAppSignalsRead") { value(true) } }
    }
```

- [ ] **Step 3: Run the tests to see them fail**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.scan.DormancyStageTest' --tests 'com.licencereclaim.api.SignalsApiTest'`
Expected: FAIL (`optionalSignalsDropped`, `signalSetChanged`, `mailAppSignalsRead` unresolved).

- [ ] **Step 4: Add the migration**

Create `V40__signal_set.sql`:

```sql
-- Spec 2026-11-19 §1 (mail-client use). Expand-only: one nullable column, one with a default.
-- Whether this scan read the optional mail-app usage parameters: false read them, true Google refused them and the scan
-- read without them, null a scan from before they existed (which did not read them either).
alter table scan_job add column optional_signals_dropped boolean;
-- This scan read a different signal set from the finished scan before it, in either direction; a scan from before this
-- column counts as not having read them. The history reports what moved only because the measure changed apart, once.
alter table scan_job add column signal_set_changed boolean not null default false;
```

- [ ] **Step 5: Carry the columns on `ScanJob`**

In `ScanJobRepository.kt`, add to `ScanJob` after `pickedUpAt`:

```kotlin
    /** Spec 2026-11-19 §1 (V40): whether this scan read the mail-app signals; null for a scan from before them. */
    val optionalSignalsDropped: Boolean? = null,
    /** V40: this scan read a different signal set from the finished scan before it. */
    val signalSetChanged: Boolean = false,
```

Add `optional_signals_dropped, signal_set_changed` to the end of `SELECT`'s column list (after `picked_up_at`), and to `map`:

```kotlin
        optionalSignalsDropped = rs.getObject("optional_signals_dropped") as Boolean?,
        signalSetChanged = rs.getBoolean("signal_set_changed"),
```

- [ ] **Step 6: Write the signal set with the results**

In `ScanResultRepository.kt`, add the parameter `optionalSignalsDropped: Boolean = false` as the last parameter of `saveScanResults`, and call `saveSignalSet(tenantId, jobId, optionalSignalsDropped)` after `saveSampleDates(...)` inside it. Add:

```kotlin
    /**
     * Spec 2026-11-19 §1: whether [jobId] read the optional signals, and whether that differs from the finished scan that
     * started before it (ruling 165). Called from [saveScanResults], in its transaction.
     */
    @Transactional
    fun saveSignalSet(tenantId: UUID, jobId: UUID, optionalSignalsDropped: Boolean) {
        val updated = jdbc.sql(
            """update scan_job j set optional_signals_dropped = ?,
                 signal_set_changed = coalesce((
                   select coalesce(p.optional_signals_dropped, true) <> ? from scan_job p
                   where p.tenant_id = j.tenant_id and p.id <> j.id and p.status in ('COMPLETE', 'PARTIAL') and p.started_at < j.started_at
                   order by p.started_at desc limit 1), false)
               where j.id = ? and j.tenant_id = ?""",
        ).params(optionalSignalsDropped, optionalSignalsDropped, jobId, tenantId).update()
        if (updated != 1) throw TenantMismatchException(jobId, tenantId)
    }
```

- [ ] **Step 7: Use the guard in the dormancy stage**

In `DormancyStage.run`, replace the calculator construction:

```kotlin
        // Spec 2026-11-19 §1: the optional mail-app keys are asked about first and dropped for this scan if Google refuses
        // them, so a refused name can never fail the scan. Resolver and calculator read the same set.
        val selection = OptionalSignalGuard.select(client, today, mapper)
        val signals = selection.mapper
        val calculator = ReclamationCalculator(
            client = client,
            resolver = SnapshotDateResolver(client, signals.parameterNames()),
            mapper = signals,
            dormancyEngine = dormancyEngine,
            pricingEngine = pricingEngine,
            savingsEngine = savingsEngine,
        )
```

and pass `optionalSignalsDropped = selection.dropped,` as the last argument of `results.saveScanResults(...)`. Import `com.licencereclaim.google.OptionalSignalGuard`.

- [ ] **Step 8: Expose it on the signal trail**

In `SeatDto.kt`, add to `SeatSignalsDto` after `why`:

```kotlin
    /** Spec 2026-11-19 §1: false when this scan could not read mail-app use (refused, or a scan from before it was read). */
    val mailAppSignalsRead: Boolean = false,
```

In `SeatController.signalsForSeat`, add `mailAppSignalsRead = job.optionalSignalsDropped == false,` to the `SeatSignalsDto(...)` call.

- [ ] **Step 9: Run the tests**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.scan.*' --tests 'com.licencereclaim.api.SignalsApiTest' --tests 'com.licencereclaim.persistence.*'`
Expected: PASS. `ScanOrchestratorHttpWiringTest` sends the new probe through its path dispatcher; it answers the not-landed date as not landed and the landed one with rows, so the probe keeps the keys. If its dispatcher refuses an unexpected query, extend its usage-report branch to answer any `parameters=` value.

- [ ] **Step 10: Commit**

```bash
git add backend/src/main/resources/db/migration/V40__signal_set.sql backend/src/main/kotlin backend/src/test/kotlin
git commit -m "Scans read the mail-app signals unless Google refuses them, and record which set they read

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 4: "Now counted as active" in the history, Home and the briefing

**Files:**
- Modify: `backend/src/main/kotlin/com/licencereclaim/history/ChangeEngine.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/scan/HistoryService.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/persistence/ScanResultRepository.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/agent/BriefingFacts.kt`, `agent/BriefingTemplate.kt`, `agent/BriefingValidator.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/api/AgentController.kt`, `api/dto/AgentDto.kt`, `api/HistoryController.kt`, `api/dto/HistoryDto.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/history/ChangeEngineTest.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/agent/BriefingFactsBuilderTest.kt`, `agent/BriefingTemplateTest.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/persistence/ScanResultRepositoryTest.kt`

**Interfaces:**
- Consumes: `ScanJob.optionalSignalsDropped`, `ScanJob.signalSetChanged` (Task 3); `ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS`, `PASSIVE_SIGNAL_KEYS`.
- Produces: `ScanSnapshot.mailAppSignalsRead: Boolean = false`, `signalSetChanged: Boolean = false`, `mailAppOnlyActiveSeats: Set<UUID> = emptySet()`; `ChangeSet.nowCountedActive: List<UUID> = emptyList()`; `ScanResultRepository.mailAppOnlyActiveSeats(tenantId, jobId): Set<UUID>`; `BriefingChanges.nowCountedActive: Int = 0`; change line kind `"NOW_COUNTED_ACTIVE"`; `ChangeSetDto.nowCountedActive: List<SeatRefDto>`.

- [ ] **Step 1: Write the failing engine tests**

Append to `ChangeEngineTest`:

```kotlin
    // ---- Spec 2026-11-19 §1: a flip caused by the measure, not the person ----

    @Test
    fun `a flip caused by gaining the keys is counted apart, once`() {
        val before = snap(0, mapOf(a to DormancyState.DORMANT, b to DormancyState.DORMANT), emptyMap())
        val gained = snap(7, mapOf(a to DormancyState.ACTIVE, b to DormancyState.ACTIVE), emptyMap())
            .copy(mailAppSignalsRead = true, signalSetChanged = true, mailAppOnlyActiveSeats = setOf(a))
        val change = engine.compare(before, gained)
        assertThat(change.nowCountedActive).containsExactly(a)
        assertThat(change.returnedToActivity).containsExactly(b)

        val next = snap(14, mapOf(a to DormancyState.ACTIVE, b to DormancyState.ACTIVE), emptyMap())
            .copy(mailAppSignalsRead = true, signalSetChanged = false, mailAppOnlyActiveSeats = setOf(a))
        val after = engine.compare(gained, next)
        assertThat(after.nowCountedActive).isEmpty()
        assertThat(after.returnedToActivity).isEmpty()
    }

    @Test
    fun `losing the keys does not report a mail-app-only reader as having become inactive`() {
        val read = snap(0, mapOf(a to DormancyState.ACTIVE, b to DormancyState.ACTIVE), emptyMap())
            .copy(mailAppSignalsRead = true, mailAppOnlyActiveSeats = setOf(a))
        val lost = snap(7, mapOf(a to DormancyState.DORMANT, b to DormancyState.DORMANT), emptyMap())
            .copy(mailAppSignalsRead = false, signalSetChanged = true)
        assertThat(engine.compare(read, lost).becameDormant).containsExactly(b)
    }

    @Test
    fun `without a change of signal set a mail-app-only seat coming back is a plain return`() {
        val before = snap(0, mapOf(a to DormancyState.DORMANT), emptyMap()).copy(mailAppSignalsRead = true)
        val after = snap(7, mapOf(a to DormancyState.ACTIVE), emptyMap()).copy(mailAppSignalsRead = true, mailAppOnlyActiveSeats = setOf(a))
        val change = engine.compare(before, after)
        assertThat(change.returnedToActivity).containsExactly(a)
        assertThat(change.nowCountedActive).isEmpty()
    }
```

- [ ] **Step 2: Write the failing briefing tests**

Append to `BriefingFactsBuilderTest`:

```kotlin
    @Test
    fun `a seat now counted as active is its own change, not a return`() {
        val counted = change().copy(becameDormant = emptyList(), returnedToActivity = listOf(seatB), nowCountedActive = listOf(seatA))
        val facts = BriefingFactsBuilder.build(inputs(change = counted))
        assertThat(facts.changes.nowCountedActive).isEqualTo(1)
        assertThat(facts.changes.returnedToActivity).isEqualTo(1)
        assertThat(facts.changes.empty).isFalse()
    }
```

Append to `BriefingTemplateTest` (it builds facts from `BriefingFixtures`):

```kotlin
    @Test
    fun `the changes part says a flip from the new measure in its own words`() {
        val f = BriefingFixtures.changesOnly().let { it.copy(changes = it.changes.copy(nowCountedActive = 2, returnedToActivity = 0)) }
        assertThat(BriefingTemplate.lead(BriefingPart.CHANGES, f)).contains("2 seats now counted as active: read mail in a mail app")
        val one = f.copy(changes = f.changes.copy(nowCountedActive = 1))
        assertThat(BriefingTemplate.lead(BriefingPart.CHANGES, one)).contains("1 seat now counted as active: reads mail in a mail app")
    }
```

- [ ] **Step 3: Write the failing repository test**

Append to `ScanResultRepositoryTest` (it extends the Postgres base; if it has no fixture scan helper, use `runFixtureScan` from `ApiTestBase` by extending that class as the other repository tests that need a scan do):

```kotlin
    @Test
    fun `a seat active only through a mail app is found, one with any other use in the window is not`() {
        seedPrices()
        val tenant = tenants.create("C-mailapp-only", "mailapp-only.test")
        val users = listOf(
            GoogleUser("u-imap", "imap@mailapp-only.test", false, false, "/", java.time.Instant.parse("2020-01-01T00:00:00Z"), null),
            GoogleUser("u-both", "both@mailapp-only.test", false, false, "/", java.time.Instant.parse("2020-01-01T00:00:00Z"), null),
        )
        val licences = users.map { LicenceAssignment(it.primaryEmail, "Google-Apps", FixtureDomain.SKU_STANDARD, "Business Standard") }
        val snapshot = FixtureDomain.SNAPSHOT_DATE
        val usage = FixtureDomain.sampleDates.associateWith { date ->
            if (date != snapshot) users.map { UsageReportRow(it.id, mapOf("accounts:last_login_time" to null)) }
            else listOf(
                UsageReportRow("u-imap", mapOf("gmail:timestamp_last_imap" to "2026-09-10T08:00:00Z")),
                UsageReportRow("u-both", mapOf("gmail:timestamp_last_imap" to "2026-09-10T08:00:00Z", "drive:timestamp_last_active_usage" to "2026-09-11T08:00:00Z")),
            )
        }
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FakeGoogleWorkspaceClient(users, licences, usage), FixtureDomain.TODAY)
        assertThat(results.mailAppOnlyActiveSeats(tenant.id, job.id)).containsExactly(ReclamationCalculator.seatIdFor(tenant.id, "u-imap"))
    }
```

- [ ] **Step 4: Run the tests to see them fail**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.history.ChangeEngineTest' --tests 'com.licencereclaim.agent.BriefingFactsBuilderTest' --tests 'com.licencereclaim.agent.BriefingTemplateTest' --tests 'com.licencereclaim.persistence.ScanResultRepositoryTest'`
Expected: FAIL to compile.

- [ ] **Step 5: Implement the engine**

In `ChangeEngine.kt`, add to `ScanSnapshot` after `degradedSeats`:

```kotlin
    /** Spec 2026-11-19 §1: this scan read the mail-app signals. False for one that dropped them or came before them. */
    val mailAppSignalsRead: Boolean = false,
    /** V40 `signal_set_changed`: this scan read a different signal set from the finished scan before it. */
    val signalSetChanged: Boolean = false,
    /** Seats ACTIVE on this scan only through a mail-app signal ([com.licencereclaim.persistence.ScanResultRepository.mailAppOnlyActiveSeats]). */
    val mailAppOnlyActiveSeats: Set<UUID> = emptySet(),
```

Add to `ChangeSet` after `released`:

```kotlin
    /** Spec 2026-11-19 §1: DORMANT to ACTIVE only because this scan started reading mail-app use. Not in [returnedToActivity]. */
    val nowCountedActive: List<UUID> = emptyList(),
```

In `compare`, replace the `return ChangeSet(...)`:

```kotlin
        // Spec 2026-11-19 §1 (rulings 165, 166): when the measure changed, a verdict that moved only because of it is not a
        // person coming back or leaving. Gained: said apart, once. Lost: a seat active only through a mail app is not "became inactive".
        val gained = to.signalSetChanged && to.mailAppSignalsRead && !from.mailAppSignalsRead
        val lost = to.signalSetChanged && from.mailAppSignalsRead && !to.mailAppSignalsRead
        val returned = transitions(DormancyState.DORMANT, DormancyState.ACTIVE)
        val counted = if (gained) returned.filter { it in to.mailAppOnlyActiveSeats } else emptyList()
        val dormant = transitions(DormancyState.ACTIVE, DormancyState.DORMANT)
            .let { d -> if (lost) d.filterNot { it in from.mailAppOnlyActiveSeats } else d }

        return ChangeSet(
            from = from,
            to = to,
            thresholdChanged = thresholdChanged,
            becameDormant = dormant,
            returnedToActivity = returned - counted.toSet(),
            released = released,
            nowCountedActive = counted,
        )
```

- [ ] **Step 6: Implement the repository read**

In `ScanResultRepository.kt`:

```kotlin
    /**
     * Seats [jobId] judged ACTIVE only through a mail-app signal (spec 2026-11-19 §1): at least one inside the window, and
     * no other use signal inside it. The window is the engine's: from the snapshot date minus the verdict's threshold, at
     * UTC midnight. A seat ACTIVE because it is newer than the window is not one: the keys did not decide it.
     */
    fun mailAppOnlyActiveSeats(tenantId: UUID, jobId: UUID): Set<UUID> {
        val mailApp = ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS.toTypedArray()
        val passive = ActivitySignalMapper.PASSIVE_SIGNAL_KEYS.toTypedArray()
        val windowStart = "((j.usage_snapshot_date - dv.threshold_days)::timestamp at time zone 'UTC')"
        return jdbc.sql(
            """select dv.seat_id from dormancy_verdict dv
               join scan_job j on j.id = dv.scan_job_id and j.tenant_id = dv.tenant_id
               where dv.tenant_id = ? and dv.scan_job_id = ? and dv.state = 'ACTIVE' and j.usage_snapshot_date is not null
                 and dv.determining_signal is distinct from 'accounts:creation_time'
                 and exists (select 1 from seat_activity a where a.tenant_id = dv.tenant_id and a.scan_job_id = dv.scan_job_id
                             and a.seat_id = dv.seat_id and a.signal_key = any(?::text[]) and a.last_active_at >= $windowStart)
                 and not exists (select 1 from seat_activity a where a.tenant_id = dv.tenant_id and a.scan_job_id = dv.scan_job_id
                                 and a.seat_id = dv.seat_id and a.signal_key <> all(?::text[]) and a.signal_key <> all(?::text[])
                                 and a.last_active_at >= $windowStart)""",
        ).params(tenantId, jobId, mailApp, mailApp, passive).query(UUID::class.java).list().toSet()
    }
```

Import `com.licencereclaim.google.ActivitySignalMapper` if the file does not already.

- [ ] **Step 7: Build the snapshots with it**

In `HistoryService`, replace the `snapshots` line and the `snapshot` signature, reading the mail-app set only for the last two scans (the only pair compared):

```kotlin
        val snapshots = finished.mapIndexed { i, job -> snapshot(tenantId, job, mailApp = i >= finished.size - 2) }
```

```kotlin
    private fun snapshot(tenantId: UUID, job: ScanJob, mailApp: Boolean): ScanSnapshot {
```

and add to the `ScanSnapshot(...)` call:

```kotlin
            mailAppSignalsRead = job.optionalSignalsDropped == false,
            signalSetChanged = job.signalSetChanged,
            mailAppOnlyActiveSeats = if (mailApp) results.mailAppOnlyActiveSeats(tenantId, job.id) else emptySet(),
```

- [ ] **Step 8: Carry it into the briefing**

In `BriefingFacts.kt`, add to `BriefingChanges` (last parameter, so frozen facts from before still read) and to `empty`:

```kotlin
    /** Spec 2026-11-19 §1: seats now counted as active because mail-app use is read; not people coming back. */
    val nowCountedActive: Int = 0,
) {
    val empty: Boolean get() = becameDormant.empty && returnedToActivity == 0 && released.empty && newUsers == 0 && usersGone == 0 &&
        newAdminRoles == 0 && newOutsideForwarding == 0 && nowCountedActive == 0
}
```

In `BriefingFactsBuilder.build`, inside `BriefingChanges(...)` after `newOutsideForwarding`:

```kotlin
                nowCountedActive = transitions?.nowCountedActive?.count { it !in i.ignoredSeats } ?: 0,
```

In `BriefingTemplate.lead`, CHANGES branch, after the `returnedToActivity` bit:

```kotlin
                c.nowCountedActive.takeIf { it > 0 }?.let { "${seats(it)} now counted as active: ${if (it == 1) "reads" else "read"} mail in a mail app" },
```

In `BriefingValidator.allowedNumbers`, add `f.changes.nowCountedActive` to the `counts += listOf(...)` list.

- [ ] **Step 9: Expose it on Home and History**

In `AgentDto.kt`, add `"NOW_COUNTED_ACTIVE"` to `ChangeLineDto.KINDS` after `"RETURNED_TO_ACTIVITY"`. In `AgentController.changeLines`, after the `RETURNED_TO_ACTIVITY` line: `count("NOW_COUNTED_ACTIVE", c.nowCountedActive),`.

In `HistoryDto.kt`, add to `ChangeSetDto` after `released`:

```kotlin
    /** Spec 2026-11-19 §1: seats counted as active since mail-app use is read. Not in [returnedToActivity]. */
    val nowCountedActive: List<SeatRefDto> = emptyList(),
```

In `HistoryController`, add `nowCountedActive = c.nowCountedActive.map(::ref),` to the `ChangeSetDto(...)` call.

- [ ] **Step 10: Run the tests**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.history.*' --tests 'com.licencereclaim.agent.Briefing*' --tests 'com.licencereclaim.persistence.ScanResultRepositoryTest' --tests 'com.licencereclaim.api.HistoryApiTest' --tests 'com.licencereclaim.api.AgentApiTest'`
Expected: PASS. `BriefingPrivacyTest` must stay green (a count only).

- [ ] **Step 11: Commit**

```bash
git add backend/src/main/kotlin backend/src/test/kotlin
git commit -m "History and briefing: a seat now counted as active by mail-app use is said apart, once

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 5: Mail-app copy, the drawer, History, guides and the e2e stub

**Files:**
- Modify: `frontend/src/lib/copy.ts`, `frontend/src/lib/landing.ts`, `frontend/index.html`, `frontend/src/screens/EvidenceDrawer.tsx`, `frontend/src/screens/History.tsx`, `frontend/src/lib/agent.ts`, `frontend/src/api/types.ts`
- Modify: `backend/src/main/kotlin/com/licencereclaim/report/ReportHtml.kt`
- Modify: `backend/src/main/resources/guides/gmail-for-business-pricing.md`, `google-workspace-remove-license.md`, `unused-google-workspace-licenses.md`, `microsoft-365-license-optimization.md`, `google-workspace-suspended-user.md`, `ungenutzte-google-workspace-lizenzen.md`
- Modify: `backend/src/e2e/kotlin/e2e/StubDomain.kt`, `backend/src/e2e/kotlin/e2e/GoogleStub.kt`
- Test: `frontend/src/screens/EvidenceDrawer.test.tsx`, `frontend/src/screens/History.test.tsx`, `frontend/src/lib/agent.test.ts`, `frontend/src/landing.test.tsx` (unchanged; must pass)
- Test: `backend/src/test/kotlin/com/licencereclaim/report/ReportHtmlTest.kt` (must pass)

**Interfaces:**
- Consumes: `SeatSignalsDto.mailAppSignalsRead`, `ChangeSetDto.nowCountedActive`, change line `NOW_COUNTED_ACTIVE` (Tasks 3, 4).
- Produces: `MAIL_APP_UNREAD_NOTE`, `SIGNAL_LABELS` (frontend `lib/copy.ts`); stub scenarios `reject-mail-app-keys`, `accept-mail-app-keys`.

- [ ] **Step 1: Write the failing frontend tests**

In `EvidenceDrawer.test.tsx`, add (reuse the file's `signalsFixture`/response helpers; the existing fixture object is the one with `determiningSignal: "gmail:timestamp_last_interaction"`):

```tsx
  it("names a mail-app signal beside its key, and says when mail-app use could not be read", async () => {
    const signals = {
      ...signalsFixture,
      mailAppSignalsRead: false,
      sampledDates: [
        { reportDate: "2026-09-16", fetched: true, partial: false, signals: [{ signalKey: "gmail:timestamp_last_imap", lastActiveAt: "2026-09-10T08:00:00Z" }] },
      ],
    };
    mockDrawerFetches(signals);
    renderDrawer();
    expect(await screen.findByText("gmail:timestamp_last_imap")).toBeVisible();
    expect(screen.getByText("Mail app (IMAP)")).toBeVisible();
    expect(screen.getByText("Mail-app use (IMAP, POP, web) could not be read on this scan.")).toBeVisible();
  });

  it("says nothing about mail apps when this scan read them", async () => {
    mockDrawerFetches({ ...signalsFixture, mailAppSignalsRead: true });
    renderDrawer();
    await screen.findByText("Signals sampled, by report date");
    expect(screen.queryByText(/could not be read on this scan/)).toBeNull();
  });
```

If the file names its helpers differently, use its existing fetch-mock and render helpers; the assertions are what matter. Add `mailAppSignalsRead: true` to the file's base fixture so the older tests keep their meaning.

In `agent.test.ts`:

```ts
  it("words a seat now counted as active as the briefing does", () => {
    expect(changeLabel("NOW_COUNTED_ACTIVE", 1)).toBe("1 seat now counted as active: reads mail in a mail app");
    expect(changeLabel("NOW_COUNTED_ACTIVE", 3)).toBe("3 seats now counted as active: read mail in a mail app");
    expect(filterFor("NOW_COUNTED_ACTIVE")).toBe("ACTIVE");
  });
```

In `History.test.tsx`, add a case to the file's latest-change test data: `nowCountedActive: [{ seatId: "s9", primaryEmail: "imap@example.com" }]`, and assert:

```tsx
    expect(screen.getByRole("list", { name: "Now counted as active (reads mail in a mail app)" })).toHaveTextContent("imap@example.com");
```

and add `nowCountedActive: []` to every other `ChangeSetDto` the file builds.

- [ ] **Step 2: Run them to see them fail**

Run: `cd frontend && npx vitest run src/screens/EvidenceDrawer.test.tsx src/lib/agent.test.ts src/screens/History.test.tsx`
Expected: FAIL.

- [ ] **Step 3: Copy and types**

In `src/lib/copy.ts`, replace `DORMANCY_COVERAGE_NOTE` and add the two below it:

```ts
export const DORMANCY_COVERAGE_NOTE = `Activity is read from sign-ins, Gmail, mail apps such as Outlook (IMAP/POP), Drive and Chat. Google's usage report has no Calendar or Meet activity, ${MEETINGS_ONLY_CONSEQUENCE} — check before removing their licence.`;

/** Spec 2026-11-19 §1: said in a seat's drawer when its scan could not read mail-app use. */
export const MAIL_APP_UNREAD_NOTE = "Mail-app use (IMAP, POP, web) could not be read on this scan.";

/** Spec 2026-11-19 §1: a signal's name for the admin, beside its key. Only the mail-app keys have one. */
export const SIGNAL_LABELS: Readonly<Record<string, string>> = {
  "gmail:timestamp_last_imap": "Mail app (IMAP)",
  "gmail:timestamp_last_pop": "Mail app (POP)",
  "gmail:timestamp_last_webmail": "Gmail on the web",
};
```

In `src/api/types.ts`: add `mailAppSignalsRead: boolean;` to `SeatSignalsDto`, `nowCountedActive: SeatRefDto[];` to `ChangeSetDto`, and `| "NOW_COUNTED_ACTIVE"` to `ChangeLineKind` after `"RETURNED_TO_ACTIVITY"`.

In `src/lib/agent.ts`, `changeLabel`, add:

```ts
    case "NOW_COUNTED_ACTIVE":
      return `${plural(count, "seat", "seats")} now counted as active: ${count === 1 ? "reads" : "read"} mail in a mail app`;
```

and in `filterFor` add `case "NOW_COUNTED_ACTIVE":` beside `case "RETURNED_TO_ACTIVITY":` (both return `"ACTIVE"`).

- [ ] **Step 4: The drawer**

In `EvidenceDrawer.tsx`, import `MAIL_APP_UNREAD_NOTE, SIGNAL_LABELS` from `../lib/copy`. Under the coverage note:

```tsx
        <Box sx={{ mb: 1.5 }}>
          <Notice>{DORMANCY_COVERAGE_NOTE}</Notice>
          {!signals.mailAppSignalsRead && <Notice>{MAIL_APP_UNREAD_NOTE}</Notice>}
        </Box>
```

In the signal row, after `<Identifier value={signal.signalKey} />`:

```tsx
                          {SIGNAL_LABELS[signal.signalKey] && (
                            <Box component="span" sx={{ ml: 1, fontFamily: "inherit" }}>
                              {SIGNAL_LABELS[signal.signalKey]}
                            </Box>
                          )}
```

- [ ] **Step 5: History**

In `History.tsx`, add `change.nowCountedActive.length === 0 &&` to the `nothing` condition, and after the "In use again" grid item:

```tsx
          {change.nowCountedActive.length > 0 && (
            <Grid size={{ xs: 12, md: 4 }}>
              <ChangeList
                title="Now counted as active (reads mail in a mail app)"
                empty="None"
                items={change.nowCountedActive.map(seatLine)}
              />
            </Grid>
          )}
```

- [ ] **Step 6: The landing FAQ, in its three copies, and the PDF note**

The FAQ answer "How does it know a seat is idle?" exists in `src/lib/landing.ts` (line ~88), in `index.html` twice (the JSON-LD `FAQPage` text, line ~197, and the visible answer, line ~516). Replace its first sentence in all three with exactly:

`From Google's own per-user usage reports: sign-ins, Gmail, mail apps such as Outlook (IMAP/POP), Drive and Chat activity, read on four report dates across the last 90 days.`

(The rest of the answer is unchanged.) `landing.test.tsx` compares the copies block for block, so a missed copy fails it.

In `ReportHtml.kt`, replace `ACTIVITY_COVERAGE_NOTE`'s first sentence so it matches `DORMANCY_COVERAGE_NOTE` word for word:

```kotlin
    private const val ACTIVITY_COVERAGE_NOTE =
        "Activity is read from sign-ins, Gmail, mail apps such as Outlook (IMAP/POP), Drive and Chat. Google's usage report has no Calendar or Meet " +
            "activity, so someone who only joins meetings can look inactive — check before removing their licence."
```

- [ ] **Step 7: The guides that say what WorkspaceRadar reads (ruling 170: no new `updated:` date)**

Edit exactly these sentences, nothing else:
- `gmail-for-business-pricing.md` line ~116: "it reads each account's Gmail, Drive and Chat activity" → "it reads each account's Gmail activity, mail apps such as Outlook (IMAP/POP) included, and its Drive and Chat activity".
- `google-workspace-remove-license.md` line ~110: "held by an account with no Gmail, Drive or Chat activity" → "held by an account with no Gmail, Drive or Chat activity, mail apps such as Outlook (IMAP/POP) included,".
- `unused-google-workspace-licenses.md` line ~113 (the WorkspaceRadar column of the comparison table): "Gmail, Drive and Chat activity on several dates over 90 days" → "Gmail (mail apps such as Outlook (IMAP/POP) included), Drive and Chat activity on several dates over 90 days".
- `microsoft-365-license-optimization.md` line ~133: "activity in Gmail, Drive and Chat rather than last sign-in" → "activity in Gmail, mail apps such as Outlook (IMAP/POP), Drive and Chat rather than last sign-in".
- `google-workspace-suspended-user.md` line ~108: "with no Gmail, Drive or Chat activity" → "with no Gmail, Drive or Chat activity, mail apps such as Outlook (IMAP/POP) included".
- `ungenutzte-google-workspace-lizenzen.md` line ~106 (the WorkspaceRadar column): "Aktivität in Gmail, Drive und Chat an mehreren Tagen über 90 Tage" → "Aktivität in Gmail (auch in Mail-Apps wie Outlook per IMAP/POP), Drive und Chat an mehreren Tagen über 90 Tage".

Sentences that describe the manual Admin-console method are not changed: they say what the admin checks, not what we read.

- [ ] **Step 8: The e2e stub**

In `StubDomain.kt`, add to `StubUser` after `adminRoles`:

```kotlin
    /** Spec 2026-11-19 §1: this person reads mail only in a mail app over IMAP; no web Gmail, nothing written. */
    val imapOnly: Boolean = false,
```

Change `carol` in `users()` to `StubUser("carol", id(4), usedMb = 2_400_000, lastLoginDaysAgo = 100, writes = false, imapOnly = true)` (her only use is IMAP; without the keys she is DORMANT, with them ACTIVE and "not signed in recently"). Add to `State`:

```kotlin
        /** `POST /__stub/scenario/reject-mail-app-keys`: Google answers 400 to any request naming a mail-app key. */
        @Volatile var rejectMailAppKeys: Boolean = false
```

In `GoogleStub.kt`, add the three keys to `USER_PARAMETERS`, and a companion constant:

```kotlin
        val MAIL_APP_KEYS = setOf("gmail:timestamp_last_imap", "gmail:timestamp_last_pop", "gmail:timestamp_last_webmail")
```

In `userUsage`, right after the `unknown` check and before the `subjects` line:

```kotlin
        if (state.rejectMailAppKeys && names.any { it in MAIL_APP_KEYS }) {
            throw Refused(400, errorBody(400, "Invalid value '${names.filter { it in MAIL_APP_KEYS }}'. Values must be among the report's parameters.", "invalid"))
        }
```

In `parameter`, replace the Gmail interaction line and add the three keys (answered under the `last_..._time` form, as Google answered `timestamp_last_interaction` live):

```kotlin
            "gmail:timestamp_last_interaction" -> if (u.imapOnly) null else recentUse("gmail:last_interaction_time", writeOnly = false)
            "gmail:timestamp_last_imap" -> when {
                u.imapOnly -> recentUse("gmail:last_imap_time", writeOnly = false)
                // Google's "never", on one account, so the sentinel's path is exercised.
                u.local == "dave" -> mapOf("name" to "gmail:last_imap_time", "datetimeValue" to "1970-01-01T00:00:00.000Z")
                else -> null
            }
            "gmail:timestamp_last_pop", "gmail:timestamp_last_webmail" -> null
```

In `control`, add the two scenarios:

```kotlin
            method == "POST" && path == "/__stub/scenario/reject-mail-app-keys" -> { state.rejectMailAppKeys = true; state.label += ", mail-app keys refused"; mapOf("scenario" to state.label) }
            method == "POST" && path == "/__stub/scenario/accept-mail-app-keys" -> { state.rejectMailAppKeys = false; state.label += ", mail-app keys accepted"; mapOf("scenario" to state.label) }
```

- [ ] **Step 9: Run every check this task touches**

Run: `cd frontend && npx vitest run && npm run lint && npm run build`
Expected: PASS (`landing.test.tsx` included).
Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.report.*' --tests 'com.licencereclaim.guides.*' && ./gradlew e2eClasses`
Expected: PASS (the e2e source set compiles; `check` also depends on `e2eClasses`).

- [ ] **Step 10: Commit**

```bash
git add frontend backend/src/main/kotlin/com/licencereclaim/report/ReportHtml.kt backend/src/main/resources/guides backend/src/e2e
git commit -m "Mail-app use in the copy, the evidence drawer, History and the e2e stub

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

# Part 2 — Accounts nobody ever signed in to (spec §2)

### Task 6: Read and keep the two Directory booleans

**Files:**
- Create: `backend/src/main/resources/db/migration/V41__sign_in_facts.sql`
- Modify: `backend/src/main/kotlin/com/licencereclaim/google/GoogleModel.kt` (`GoogleUser`)
- Modify: `backend/src/main/kotlin/com/licencereclaim/google/HttpGoogleWorkspaceClient.kt` (`USER_FIELDS`, `parseUser`)
- Modify: `backend/src/main/kotlin/com/licencereclaim/persistence/SeatRepository.kt` (`upsertAll`)
- Modify: `backend/src/main/kotlin/com/licencereclaim/persistence/ScanResultRepository.kt` (`saveVerdicts`, `signInFacts`, `SignInFact`)
- Test: `backend/src/test/kotlin/com/licencereclaim/google/GoogleFieldMaskTest.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/persistence/SignInFactsTest.kt` (create)

**Interfaces:**
- Produces: `GoogleUser.agreedToTerms: Boolean? = null`, `GoogleUser.changePasswordAtNextLogin: Boolean? = null`; columns `seat.agreed_to_terms`, `seat.change_password_at_next_login`, `dormancy_verdict.agreed_to_terms`, `dormancy_verdict.change_password_at_next_login` (all nullable boolean); `data class SignInFact(val agreedToTerms: Boolean?, val changePasswordAtNextLogin: Boolean?, val anyUseSignal: Boolean)` with `neverSignedIn`, `firstPasswordNeverSet`, `contradiction`; `ScanResultRepository.signInFacts(tenantId: UUID, jobId: UUID): Map<UUID, SignInFact>`.

- [ ] **Step 1: Write the failing field-mask test**

In `GoogleFieldMaskTest`, change the expected mask in `the user list asks for the basic projection and only the fields the parser reads` to:

```kotlin
            .isEqualTo("nextPageToken,users(id,primaryEmail,suspended,archived,orgUnitPath,creationTime,lastLoginTime,isAdmin,isDelegatedAdmin,agreedToTerms,changePasswordAtNextLogin)")
```

In `a stored user page holds nothing beyond the listed fields…`, add `"agreedToTerms":true,"changePasswordAtNextLogin":false` to the `fullUser` JSON if it lacks them, `agreedToTerms = true, changePasswordAtNextLogin = false` to the expected `GoogleUser`, and `"agreedToTerms", "changePasswordAtNextLogin"` to the expected stored field names. Add a test:

```kotlin
    @Test
    fun `the two sign-in booleans are read as Google sent them, and one it did not send stays unknown`() {
        fun user(id: String, flags: String) = """{"id":"$id","primaryEmail":"$id@ex.test","orgUnitPath":"/",
            "creationTime":"2024-01-01T00:00:00.000Z"$flags}"""
        fullBodies["/admin/directory/v1/users"] = """{"users":[
            ${user("unclaimed", ",\"agreedToTerms\":false,\"changePasswordAtNextLogin\":true")},
            ${user("claimed", ",\"agreedToTerms\":true,\"changePasswordAtNextLogin\":false")},
            ${user("garbled", ",\"agreedToTerms\":\"false\"")},
            ${user("silent", "")}
        ]}"""
        val users = client().listUsers().associateBy { it.id }
        assertThat(users.getValue("unclaimed").agreedToTerms).isFalse()
        assertThat(users.getValue("unclaimed").changePasswordAtNextLogin).isTrue()
        assertThat(users.getValue("claimed").agreedToTerms).isTrue()
        assertThat(users.getValue("garbled").agreedToTerms).isNull()
        assertThat(users.getValue("silent").agreedToTerms).isNull()
        assertThat(users.getValue("silent").changePasswordAtNextLogin).isNull()
    }
```

- [ ] **Step 2: Write the failing persistence test**

Create `SignInFactsTest.kt`:

```kotlin
package com.licencereclaim.persistence

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.google.UsageReportRow
import com.licencereclaim.scan.ReclamationCalculator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** Spec 2026-11-19 §2 (ruling 171): the Directory's two booleans, kept per scan on the verdict, null when not sent. */
class SignInFactsTest : ApiTestBase() {
    private fun user(id: String, agreed: Boolean?, changePassword: Boolean?) =
        GoogleUser(id, "$id@signin.test", false, false, "/", Instant.parse("2020-01-01T00:00:00Z"), null,
            agreedToTerms = agreed, changePasswordAtNextLogin = changePassword)

    @Test
    fun `each verdict keeps the booleans its scan read, and whether the seat showed any use`() {
        seedPrices()
        val tenant = tenants.create("C-signin", "signin.test")
        val users = listOf(user("u-new", false, true), user("u-used", false, false), user("u-old", true, false), user("u-silent", null, null))
        val licences = users.map { LicenceAssignment(it.primaryEmail, "Google-Apps", FixtureDomain.SKU_STANDARD, "Business Standard") }
        val usage = FixtureDomain.sampleDates.associateWith { date ->
            users.map { u ->
                UsageReportRow(u.id, if (u.id == "u-used" && date == FixtureDomain.SNAPSHOT_DATE) mapOf("drive:timestamp_last_active_usage" to "2026-09-10T08:00:00Z")
                    else mapOf("gmail:num_emails_received" to "5"))
            }
        }
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FakeGoogleWorkspaceClient(users, licences, usage), FixtureDomain.TODAY)

        val facts = results.signInFacts(tenant.id, job.id)
        fun of(id: String) = facts[ReclamationCalculator.seatIdFor(tenant.id, id)]
        assertThat(of("u-new")).isEqualTo(SignInFact(agreedToTerms = false, changePasswordAtNextLogin = true, anyUseSignal = false))
        assertThat(of("u-new")!!.neverSignedIn).isTrue()
        assertThat(of("u-new")!!.firstPasswordNeverSet).isTrue()
        assertThat(of("u-used")!!.neverSignedIn).describedAs("activity wins").isFalse()
        assertThat(of("u-used")!!.contradiction).isTrue()
        assertThat(of("u-old")!!.neverSignedIn).isFalse()
        assertThat(of("u-silent")).describedAs("nothing sent, nothing known").isNull()
    }

    @Test
    fun `a later roster's values do not rewrite an earlier scan's`() {
        seedPrices()
        val tenant = tenants.create("C-signin-snap", "signin-snap.test")
        val usage = FixtureDomain.sampleDates.associateWith { listOf(UsageReportRow("u1", mapOf("gmail:num_emails_received" to "5"))) }
        fun scan(agreed: Boolean) = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS,
            FakeGoogleWorkspaceClient(listOf(user("u1", agreed, false)), listOf(LicenceAssignment("u1@signin.test", "Google-Apps", FixtureDomain.SKU_STANDARD, "BS")), usage),
            FixtureDomain.TODAY)
        val first = scan(agreed = false)
        scan(agreed = true)
        assertThat(results.signInFacts(tenant.id, first.id).values.single().agreedToTerms).isFalse()
    }
}
```

- [ ] **Step 3: Run the tests to see them fail**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.google.GoogleFieldMaskTest' --tests 'com.licencereclaim.persistence.SignInFactsTest'`
Expected: FAIL to compile.

- [ ] **Step 4: The migration**

Create `V41__sign_in_facts.sql`:

```sql
-- Spec 2026-11-19 §2 (accounts nobody ever signed in to). Expand-only: four nullable columns.
-- The Directory's agreedToTerms (false: Google says nobody has completed a first sign-in) and changePasswordAtNextLogin.
-- Null: Google did not send it, read as unknown. On seat, the latest roster's values; on dormancy_verdict, the values the
-- roster of that scan read (copied in ScanResultRepository.saveVerdicts, as last_login_time is since V18).
alter table seat add column agreed_to_terms boolean;
alter table seat add column change_password_at_next_login boolean;
alter table dormancy_verdict add column agreed_to_terms boolean;
alter table dormancy_verdict add column change_password_at_next_login boolean;
```

- [ ] **Step 5: Read them**

In `GoogleModel.kt`, add to `GoogleUser` after `isSuperAdmin`:

```kotlin
    /** Spec 2026-11-19 §2: Directory's `agreedToTerms`; false is Google's word that nobody completed a first sign-in. Null when not sent. */
    val agreedToTerms: Boolean? = null,
    /** Directory's `changePasswordAtNextLogin`. Never used alone: an admin can set it on an account in daily use. Null when not sent. */
    val changePasswordAtNextLogin: Boolean? = null,
```

In `HttpGoogleWorkspaceClient.kt`, widen the mask (the KDoc rule: in the same change that teaches the parser):

```kotlin
        private const val USER_FIELDS =
            "nextPageToken,users(id,primaryEmail,suspended,archived,orgUnitPath,creationTime,lastLoginTime,isAdmin,isDelegatedAdmin,agreedToTerms,changePasswordAtNextLogin)"
```

and add to `parseUser`:

```kotlin
            agreedToTerms = node["agreedToTerms"]?.takeIf { it.isBoolean }?.booleanValue(),
            changePasswordAtNextLogin = node["changePasswordAtNextLogin"]?.takeIf { it.isBoolean }?.booleanValue(),
```

- [ ] **Step 6: Keep them on the seat and on each verdict**

In `SeatRepository.upsertAll`, add `agreed_to_terms, change_password_at_next_login` to the insert column list and two `?` to `values`, `agreed_to_terms = excluded.agreed_to_terms, change_password_at_next_login = excluded.change_password_at_next_login,` to the `do update set` list (the latest roster's answer, null included: null is "not sent this time"), and `user.agreedToTerms, user.changePasswordAtNextLogin` to the end of each row's `arrayOf`.

In `ScanResultRepository.saveVerdicts`, replace the snapshot update:

```kotlin
        jdbc.sql(
            """update dormancy_verdict dv set last_login_time = s.last_login_time, last_login_captured = true,
                      agreed_to_terms = s.agreed_to_terms, change_password_at_next_login = s.change_password_at_next_login
               from seat s
               where s.id = dv.seat_id and s.tenant_id = dv.tenant_id and dv.tenant_id = ? and dv.scan_job_id = ?""",
        ).params(tenantId, jobId).update()
```

Add, at the end of the file beside `SeatSignalRow`:

```kotlin
/**
 * Spec 2026-11-19 §2: what one scan read of a seat's first sign-in, and whether the scan saw any use of it. A supporting
 * fact, never a verdict: activity wins ([neverSignedIn] needs none), and a contradiction is only logged.
 */
data class SignInFact(val agreedToTerms: Boolean?, val changePasswordAtNextLogin: Boolean?, val anyUseSignal: Boolean) {
    val neverSignedIn: Boolean get() = agreedToTerms == false && !anyUseSignal
    val firstPasswordNeverSet: Boolean get() = neverSignedIn && changePasswordAtNextLogin == true
    val contradiction: Boolean get() = agreedToTerms == false && anyUseSignal
}
```

and the read, in the class:

```kotlin
    /** Spec 2026-11-19 §2: per seat [jobId] judged, the two booleans its roster read; a seat Google sent neither for is absent. */
    fun signInFacts(tenantId: UUID, jobId: UUID): Map<UUID, SignInFact> =
        jdbc.sql(
            """select dv.seat_id, dv.agreed_to_terms, dv.change_password_at_next_login,
                      exists (select 1 from seat_activity a where a.tenant_id = dv.tenant_id and a.scan_job_id = dv.scan_job_id
                              and a.seat_id = dv.seat_id and a.last_active_at is not null
                              and a.signal_key <> 'gmail:num_emails_received') as any_use
               from dormancy_verdict dv
               where dv.tenant_id = ? and dv.scan_job_id = ?
                 and (dv.agreed_to_terms is not null or dv.change_password_at_next_login is not null)""",
        ).params(tenantId, jobId).query { rs, _ ->
            rs.getObject("seat_id", UUID::class.java) to SignInFact(
                rs.getObject("agreed_to_terms") as Boolean?, rs.getObject("change_password_at_next_login") as Boolean?, rs.getBoolean("any_use"),
            )
        }.list().toMap()
```

- [ ] **Step 7: Run the tests**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.google.*' --tests 'com.licencereclaim.persistence.*' --tests 'com.licencereclaim.scan.*'`
Expected: PASS.

- [ ] **Step 8: Commit**

```bash
git add backend/src/main backend/src/test
git commit -m "Read agreedToTerms and changePasswordAtNextLogin, kept per seat and per scan

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 7: "Never signed in" on findings, release proposals and the briefing

**Files:**
- Modify: `backend/src/main/kotlin/com/licencereclaim/agent/FindingProducers.kt`, `agent/FindingInputsLoader.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/agent/ProposalRules.kt` (`ProposalText`)
- Modify: `backend/src/main/kotlin/com/licencereclaim/agent/OpenProposalFigures.kt`, `agent/ProposalDecisionService.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/agent/BriefingFacts.kt`, `agent/BriefingTemplate.kt`, `agent/BriefingValidator.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/api/AgentController.kt`, `api/dto/AgentDto.kt`
- Modify: `frontend/src/lib/agent.ts`, `frontend/src/screens/AgentLines.tsx`, `frontend/src/api/types.ts`
- Test: `backend/src/test/kotlin/com/licencereclaim/agent/FindingProducersTest.kt`, `ProposalRulesTest.kt`, `BriefingFactsBuilderTest.kt`, `BriefingTemplateTest.kt`
- Test: `frontend/src/lib/agent.test.ts`

**Interfaces:**
- Consumes: `ScanResultRepository.signInFacts`, `SignInFact` (Task 6).
- Produces: `FindingInputs.signInFacts: Map<UUID, SignInFact> = emptyMap()`; finding details `"neverSignedIn" to true` and `"firstPasswordNeverSet" to true` (present only when true) on `DORMANT_SEAT` and `NEVER_USED_LICENCE`; `ProposalText.NEVER_SIGNED_IN`, `NEVER_SIGNED_IN_NO_PASSWORD`, `ProposalText.neverSignedIn(idle: List<Finding>): String?`; `ProposalText.release(..., signIn: String? = null)`; `BriefingWatch.neverUsedNeverSignedIn: Int = 0`; `WatchLineDto.neverSignedIn: Int? = null`; frontend `watchLabel(kind, count, neverSignedIn = null)`.

- [ ] **Step 1: Write the failing producer tests**

Append to `FindingProducersTest` (its `inputs(...)` builds `FindingInputs`; pass the new field with `.copy(...)`):

```kotlin
    @Test
    fun `a dormant seat nobody ever signed in to says so, with the password when it was never set`() {
        val lines = listOf(PricedLicence(a, "sku1", Money(1380, Currency.EUR), PriceProvenance.LIST_PRICE_ESTIMATE))
        val found = FindingProducers.produce(
            inputs(listOf(verdict(a, DormancyState.DORMANT), verdict(b, DormancyState.DORMANT)), lines).copy(signInFacts = mapOf(
                a to SignInFact(agreedToTerms = false, changePasswordAtNextLogin = true, anyUseSignal = false),
                b to SignInFact(agreedToTerms = true, changePasswordAtNextLogin = true, anyUseSignal = false),
            )),
        )
        val fa = found.single { it.kind == FindingKind.DORMANT_SEAT && it.subjectId == a }
        assertThat(fa.details["neverSignedIn"]).isEqualTo(true)
        assertThat(fa.details["firstPasswordNeverSet"]).isEqualTo(true)
        val fb = found.single { it.kind == FindingKind.DORMANT_SEAT && it.subjectId == b }
        assertThat(fb.details).describedAs("changePasswordAtNextLogin alone is no claim").doesNotContainKeys("neverSignedIn", "firstPasswordNeverSet")
        assertThat(fa.monthlyMinor).describedAs("never a price of its own").isEqualTo(1380L)
    }

    @Test
    fun `activity wins over agreedToTerms`() {
        val found = FindingProducers.produce(
            inputs(listOf(verdict(a, DormancyState.DORMANT))).copy(signInFacts = mapOf(a to SignInFact(false, false, anyUseSignal = true))),
        )
        assertThat(found.flatMap { it.details.keys }).doesNotContain("neverSignedIn")
    }

    @Test
    fun `a never-used licence on a seat nobody signed in to carries the fact too, and an active seat gets no finding for it`() {
        val found = FindingProducers.produce(
            inputs(listOf(verdict(a, DormancyState.ACTIVE, days = null), verdict(b, DormancyState.ACTIVE, days = null)))
                .copy(neverUsedSeatSkus = mapOf(a to setOf("sku1")), signInFacts = mapOf(a to SignInFact(false, null, false), b to SignInFact(false, null, false))),
        )
        assertThat(found.single { it.kind == FindingKind.NEVER_USED_LICENCE }.details["neverSignedIn"]).isEqualTo(true)
        assertThat(found.filter { it.subjectId == b }).describedAs("inside the window: visible on People, no finding").isEmpty()
    }
```

Import `com.licencereclaim.persistence.SignInFact`.

- [ ] **Step 2: Write the failing proposal and briefing tests**

Append to `ProposalRulesTest`:

```kotlin
    @Test
    fun `a release on a seat nobody signed in to says so after why it is idle`() {
        val f = finding(FindingKind.DORMANT_SEAT, details = mapOf("daysInactive" to 400, "skuIds" to listOf("1010020027"),
            "lines" to listOf(line("1010020027", 1380, "LIST_PRICE_ESTIMATE")), "neverSignedIn" to true))
        val release = ProposalRules.propose(ctx(listOf(f))).single { it.kind == ProposalKind.RELEASE_LICENCE }
        assertThat(release.explanation).startsWith("No activity for 400 days. This seat holds a Business Standard licence. " + ProposalText.NEVER_SIGNED_IN)
        val g = f.copy(details = f.details + ("firstPasswordNeverSet" to true))
        assertThat(ProposalRules.propose(ctx(listOf(g))).single { it.kind == ProposalKind.RELEASE_LICENCE }.explanation)
            .contains("Nobody has ever signed in to this account (Google: first sign-in never completed), and its first password was never set.")
    }
```

Append to `BriefingFactsBuilderTest`:

```kotlin
    @Test
    fun `the never-used line counts the seats nobody ever signed in to`() {
        val signedNever = finding(FindingKind.NEVER_USED_LICENCE, details = mapOf("neverSignedIn" to true))
        val other = finding(FindingKind.NEVER_USED_LICENCE)
        val facts = BriefingFactsBuilder.build(inputs(findings = listOf(signedNever, other)))
        assertThat(facts.watch.neverUsedInGrace).isEqualTo(2)
        assertThat(facts.watch.neverUsedNeverSignedIn).isEqualTo(1)
    }
```

Append to `BriefingTemplateTest`:

```kotlin
    @Test
    fun `the never-used line says how many of those seats were never signed in to`() {
        val f = BriefingFixtures.watchOnly().let { it.copy(watch = it.watch.copy(neverUsedInGrace = 3, neverUsedNeverSignedIn = 2)) }
        assertThat(BriefingTemplate.lead(BriefingPart.WATCH, f)).contains("3 licences never used (2 seats were never signed in to)")
        val one = f.copy(watch = f.watch.copy(neverUsedNeverSignedIn = 1))
        assertThat(BriefingTemplate.lead(BriefingPart.WATCH, one)).contains("(1 seat was never signed in to)")
    }
```

In `frontend/src/lib/agent.test.ts`:

```ts
  it("says on the never-used line how many seats were never signed in to", () => {
    expect(watchLabel("NEVER_USED_LICENCE", 3, 2)).toBe("3 licences never used (2 seats were never signed in to)");
    expect(watchLabel("NEVER_USED_LICENCE", 1, 1)).toBe("1 licence never used (1 seat was never signed in to)");
    expect(watchLabel("NEVER_USED_LICENCE", 2, 0)).toBe("2 licences never used");
    expect(watchLabel("NEVER_USED_LICENCE", 2)).toBe("2 licences never used");
  });
```

- [ ] **Step 3: Run them to see them fail**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.agent.FindingProducersTest' --tests 'com.licencereclaim.agent.ProposalRulesTest' --tests 'com.licencereclaim.agent.BriefingFactsBuilderTest' --tests 'com.licencereclaim.agent.BriefingTemplateTest'` and `cd frontend && npx vitest run src/lib/agent.test.ts`
Expected: FAIL.

- [ ] **Step 4: Producers and loader**

In `FindingProducers.kt`, add to `FindingInputs` (last field):

```kotlin
    /** Spec 2026-11-19 §2: what this scan read of each seat's first sign-in ([com.licencereclaim.persistence.ScanResultRepository.signInFacts]). */
    val signInFacts: Map<UUID, com.licencereclaim.persistence.SignInFact> = emptyMap(),
```

Add a private helper in `FindingProducers`:

```kotlin
    /** Spec 2026-11-19 §2: the never-signed-in facts for [seat], only when they hold; a supporting fact, never a verdict or a price. */
    private fun signIn(seat: UUID, i: FindingInputs): Map<String, Any?> {
        val fact = i.signInFacts[seat]?.takeIf { it.neverSignedIn } ?: return emptyMap()
        return if (fact.firstPasswordNeverSet) mapOf("neverSignedIn" to true, "firstPasswordNeverSet" to true) else mapOf("neverSignedIn" to true)
    }
```

In `produce`, in the dormant loop, pass `+ signIn(v.seatId, i)` into the extras only for `DORMANT_SEAT` (a suspended seat has its own reason):

```kotlin
            val neverSigned = if (kind == FindingKind.DORMANT_SEAT) signIn(v.seatId, i) else emptyMap()
            add(seatMoney(kind, v.seatId, null, lines, i.currency, v.confidence, mapOf("daysInactive" to v.daysInactive, "determiningSignal" to v.determiningSignal) + usedMb + neverSigned))
```

and in the never-used loop pass `signIn(seat, i)` as the `extra` argument of `seatMoney(FindingKind.NEVER_USED_LICENCE, …)`.

In `FindingInputsLoader.load`, read the facts and log a contradiction once per scan by seat id only (ruling 172). Add a logger to the class (`private val log = org.slf4j.LoggerFactory.getLogger(FindingInputsLoader::class.java)`), and before the `return`:

```kotlin
        val signInFacts = results.signInFacts(tenant.id, job.id)
        signInFacts.filterValues { it.contradiction }.keys.takeIf { it.isNotEmpty() }?.let { seats ->
            log.info("scan {} tenant {}: Google says {} seat(s) never completed a first sign-in, yet they show use; activity wins: {}", job.id, tenant.id, seats.size, seats.sorted())
        }
```

and `signInFacts = signInFacts,` in the `FindingInputs(...)` call.

- [ ] **Step 5: The sentence**

In `ProposalRules.kt`, `object ProposalText`, add:

```kotlin
    /** Spec 2026-11-19 §2, verbatim. Built from a finding's flags (ruling 173). */
    const val NEVER_SIGNED_IN = "Nobody has ever signed in to this account (Google: first sign-in never completed)."
    const val NEVER_SIGNED_IN_NO_PASSWORD = "Nobody has ever signed in to this account (Google: first sign-in never completed), and its first password was never set."

    /** The never-signed-in sentence for a release resting on [idle], or null when none of them carries the fact. */
    fun neverSignedIn(idle: List<Finding>): String? {
        val f = idle.firstOrNull { it.details["neverSignedIn"] == true } ?: return null
        return if (f.details["firstPasswordNeverSet"] == true) NEVER_SIGNED_IN_NO_PASSWORD else NEVER_SIGNED_IN
    }
```

Change the facts overload of `release` to take `signIn: String? = null` as its last parameter and put it after `why`:

```kotlin
        return listOfNotNull(why, signIn, effect, heldMb?.let(::held), tight?.let(StorageCheck::sentence)).joinToString(" ")
```

and the finding overload to pass it:

```kotlin
    fun release(f: Finding, skuId: String, skuName: String, minor: Long, currency: Currency, c: ProposalContext, releases: Int = 1): String =
        release(f.kind == FindingKind.SUSPENDED_STILL_LICENSED, f.details["daysInactive"]?.toString(), skuName, minor, currency, c.planType, c.renewalDate,
            StorageCheck.afterRelease(c.domainStorage, skuId, releases), heldMb(listOf(f)), neverSignedIn(listOf(f)))
```

In `OpenProposalFigures.refresh`, pass `ProposalText.neverSignedIn(idle)` as the new last argument of its `ProposalText.release(...)` call; in `ProposalDecisionService.create`, pass `ProposalText.neverSignedIn(idle)` as the last argument of its `ProposalText.release(...)` call. Both keep the sentence true when the figure is rewritten or the admin proposes.

- [ ] **Step 6: The briefing and Home**

In `BriefingFacts.kt`, add to `BriefingWatch` (last field):

```kotlin
    /** Spec 2026-11-19 §2: of the seats with a never-used licence, how many nobody has ever signed in to. Part of [neverUsedInGrace]'s line. */
    val neverUsedNeverSignedIn: Int = 0,
```

In `BriefingFactsBuilder.build`, in `BriefingWatch(...)` after `neverUsedInGrace`:

```kotlin
                neverUsedNeverSignedIn = open.filter { it.kind == FindingKind.NEVER_USED_LICENCE && it.details["neverSignedIn"] == true }
                    .mapNotNull { it.subjectId }.toSet().size,
```

In `BriefingTemplate.lead`, WATCH branch, replace the never-used bit:

```kotlin
                w.neverUsedInGrace.takeIf { it > 0 }?.let { n ->
                    "${licences(n)} never used" + w.neverUsedNeverSignedIn.takeIf { it > 0 }
                        ?.let { m -> " (${if (m == 1) "1 seat was" else "$m seats were"} never signed in to)" }.orEmpty()
                },
```

In `BriefingValidator.allowedNumbers`, add `f.watch.neverUsedNeverSignedIn` to the `counts += listOf(...)` list.

In `AgentDto.kt`, add `val neverSignedIn: Int? = null` as the last parameter of `WatchLineDto`. In `AgentController.watchLines`, the never-used line becomes:

```kotlin
            WatchLineDto(FindingKind.NEVER_USED_LICENCE, w.neverUsedInGrace, null, null, false, null, w.neverUsedNeverSignedIn.takeIf { it > 0 }),
```

In `frontend/src/api/types.ts`, add `neverSignedIn?: number | null;` to `WatchLineDto`. In `frontend/src/lib/agent.ts`, replace `watchLabel`'s signature and the never-used case:

```ts
export function watchLabel(kind: FindingKind, count: number, neverSignedIn: number | null = null): string {
  switch (kind) {
    case "AT_RISK_BEFORE_RENEWAL":
      return `${plural(count, "seat", "seats")} likely unused by renewal`;
    case "NEVER_USED_LICENCE":
      return (
        `${plural(count, "licence", "licences")} never used` +
        (neverSignedIn ? ` (${neverSignedIn === 1 ? "1 seat was" : `${neverSignedIn} seats were`} never signed in to)` : "")
      );
```

(the other cases unchanged). In `AgentLines.tsx`, call `watchLabel(w.kind, w.count, w.neverSignedIn ?? null)`.

- [ ] **Step 7: Run the tests**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.agent.*' --tests 'com.licencereclaim.api.AgentApiTest'` and `cd frontend && npx vitest run src/lib src/screens/AgentLines* src/screens/Home.test.tsx`
Expected: PASS. `BriefingPrivacyTest` stays green (counts only).

- [ ] **Step 8: Commit**

```bash
git add backend/src frontend/src
git commit -m "Never signed in: a supporting fact on dormant and never-used findings, their releases and the briefing

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 8: People's "Never signed in" tag and filter, and the stub's unclaimed accounts

**Files:**
- Modify: `backend/src/main/kotlin/com/licencereclaim/persistence/ScanResultRepository.kt` (`NEVER_SIGNED_IN`, `SeatFilter`, `seatRows`, `seatRowCount`, `SeatRow`)
- Modify: `backend/src/main/kotlin/com/licencereclaim/api/SeatController.kt`, `api/dto/SeatDto.kt`
- Modify: `frontend/src/screens/Seats.tsx`, `frontend/src/screens/SeatTable.tsx`, `frontend/src/api/types.ts`
- Modify: `backend/src/e2e/kotlin/e2e/StubDomain.kt`, `backend/src/e2e/kotlin/e2e/GoogleStub.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/api/SeatApiTest.kt`
- Test: `frontend/src/screens/Seats.test.tsx`, `frontend/src/screens/SeatTable.test.tsx`

**Interfaces:**
- Consumes: `dormancy_verdict.agreed_to_terms` (Task 6).
- Produces: `ScanResultRepository.NEVER_SIGNED_IN` (SQL over alias `dv`); `seatRows(..., neverSignedInOnly: Boolean = false)`, `seatRowCount(..., neverSignedInOnly: Boolean = false)`; `SeatRow.neverSignedIn: Boolean`; `SeatDto.neverSignedIn: Boolean`; query parameter `neverSignedIn=true`; frontend filter value `"NEVER_SIGNED_IN"`.

- [ ] **Step 1: Write the failing API test**

Append to `SeatApiTest`:

```kotlin
    @Test
    fun `People tags and filters the licensed, unsuspended seats nobody ever signed in to, and a seat with use is never tagged never signed in`() {
        seedPrices()
        val tenant = tenants.create("C-seats-unclaimed", "seats-unclaimed.test")
        fun user(id: String, agreed: Boolean?, suspended: Boolean = false, created: String = "2020-01-01T00:00:00Z") =
            GoogleUser(id, "$id@unclaimed.test", suspended, false, "/", Instant.parse(created), null, agreedToTerms = agreed)
        val users = listOf(
            user("u-ghost", false), user("u-hire", false, created = "2026-09-10T00:00:00Z"), user("u-used", false),
            user("u-suspended", false, suspended = true), user("u-unlicensed", false), user("u-normal", true),
        )
        val licences = users.filter { it.id != "u-unlicensed" }.map { LicenceAssignment(it.primaryEmail, "Google-Apps", FixtureDomain.SKU_STANDARD, "BS") }
        val usage = FixtureDomain.sampleDates.associateWith { date ->
            users.map { u -> UsageReportRow(u.id, if (u.id == "u-used" && date == FixtureDomain.SNAPSHOT_DATE) mapOf("drive:timestamp_last_active_usage" to "2026-09-12T08:00:00Z") else mapOf("gmail:num_emails_received" to "3")) }
        }
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FakeGoogleWorkspaceClient(users, licences, usage), FixtureDomain.TODAY)

        val filtered = objectMapper.readTree(mockMvc.get("/api/v1/scans/${job.id}/seats?neverSignedIn=true") { signedIn(tenant.id) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString)
        assertThat(filtered["seats"].map { it["primaryEmail"].asText() }).containsExactlyInAnyOrder("u-ghost@unclaimed.test", "u-hire@unclaimed.test")
        assertThat(filtered["totalCount"].asInt()).isEqualTo(2)
        val all = allSeats(tenant.id, job.id)
        assertThat(all.filter { it["neverSignedIn"].asBoolean() }.map { it["primaryEmail"].asText() })
            .containsExactlyInAnyOrder("u-ghost@unclaimed.test", "u-hire@unclaimed.test")
    }
```

- [ ] **Step 2: Write the failing frontend tests**

In `Seats.test.tsx`, add `neverSignedIn: false` to the `seatPage` fixture's seat, and:

```tsx
  it("asks the server for the seats nobody ever signed in to", async () => {
    vi.mocked(fetch).mockResolvedValue(jsonResponse(200, seatPage({})));
    await act(async () => {
      renderAt(<Seats jobId="job-1" sessionCurrency="EUR" />, "/people?filter=NEVER_SIGNED_IN");
    });
    expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).toContainEqual(expect.stringContaining("neverSignedIn=true"));
  });
```

(`renderAt(element, path)` is the file's router helper; match its existing call style.) In `SeatTable.test.tsx`, render a page whose seat has `neverSignedIn: true` and assert `expect(screen.getByText("never signed in")).toBeVisible();`; add `neverSignedIn: false` to the file's other seat fixtures.

- [ ] **Step 3: Run them to see them fail**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.api.SeatApiTest'` and `cd frontend && npx vitest run src/screens/Seats.test.tsx src/screens/SeatTable.test.tsx`
Expected: FAIL.

- [ ] **Step 4: The predicate and the seat rows**

In `ScanResultRepository`'s companion, after `HOLDS_LICENCE`:

```kotlin
        /**
         * Spec 2026-11-19 §2 (ruling 172), over alias dv: Google says nobody completed a first sign-in, the seat holds a licence
         * in this scan and is not suspended, and no use signal of this scan says otherwise. Archived seats have no verdict.
         * Inside the dormancy window too: no finding there, but People shows it.
         */
        const val NEVER_SIGNED_IN = """(dv.agreed_to_terms = false and not dv.suspended and $HOLDS_LICENCE
                 and not exists (select 1 from seat_activity a where a.tenant_id = dv.tenant_id and a.scan_job_id = dv.scan_job_id
                                 and a.seat_id = dv.seat_id and a.last_active_at is not null and a.signal_key <> 'gmail:num_emails_received'))"""
```

Add `neverSignedInOnly: Boolean = false` as the last parameter of `seatRows` and `seatRowCount`, and to `SeatFilter` (constructor parameter `neverSignedInOnly: Boolean = false`, and in `where`: `if (neverSignedInOnly) append(" and $NEVER_SIGNED_IN")`); pass it from both methods into `SeatFilter(...)`. In `seatRows`' select list add `coalesce($NEVER_SIGNED_IN, false) as never_signed_in,`; add `val neverSignedIn: Boolean` to `BaseSeatRow` (read with `rs.getBoolean("never_signed_in")`) and to `SeatRow` (last field, KDoc `/** [ScanResultRepository.NEVER_SIGNED_IN]. */`), and `neverSignedIn = row.neverSignedIn,` in the mapping.

- [ ] **Step 5: The API**

In `SeatController.seatsForScan`, add `@RequestParam(defaultValue = "false") neverSignedIn: Boolean,` after `neverUsed`, and pass `neverSignedInOnly = neverSignedIn` to both `seatRowCount(...)` and `seatRows(...)`. In `SeatDto.kt`, add `val neverSignedIn: Boolean = false,` as the last field of `SeatDto` and `neverSignedIn = neverSignedIn,` in `SeatRow.toDto`.

- [ ] **Step 6: The frontend**

`types.ts`: add `/** Spec 2026-11-19 §2: licensed, unsuspended, Google says nobody ever completed a first sign-in, and no use. */ neverSignedIn: boolean;` to `SeatDto`.

`Seats.tsx`: add `| "NEVER_SIGNED_IN"` to `SeatsFilterValue`; add `{ value: "NEVER_SIGNED_IN", label: "Never signed in" },` to `FILTER_OPTIONS` after `NEVER_USED` (not to `QUICK_FILTERS`, ruling 174); in `buildSeatsUrl` add before the final `else if`:

```ts
  } else if (filter === "NEVER_SIGNED_IN") {
    params.set("neverSignedIn", "true");
```

`SeatTable.tsx`: in the qualifiers list after the never-used one:

```tsx
    seat.neverSignedIn && { text: "never signed in", color: "text.secondary" },
```

- [ ] **Step 7: The stub's unclaimed accounts**

In `StubDomain.kt`, add to `StubUser`:

```kotlin
    /** Spec 2026-11-19 §2: Google's agreedToTerms false; Directory and report say the account never signed in. */
    val neverSignedIn: Boolean = false,
    /** With [neverSignedIn]: changePasswordAtNextLogin true, the first password never set. */
    val firstPasswordNeverSet: Boolean = false,
    /** How long ago the account was created. */
    val createdDaysAgo: Long = 1000,
```

Replace `fun createdAt(today: LocalDate)` with:

```kotlin
    /** Most accounts existed long before any window: their verdicts do not rest on a young account. */
    fun createdAt(today: LocalDate, u: StubUser): Instant = today.minusDays(u.createdDaysAgo).atStartOfDay().toInstant(ZoneOffset.UTC)

    /** Google's "never" for a timestamp. */
    const val NEVER = "1970-01-01T00:00:00.000Z"
```

Add two users to `users()` and raise `alice`'s storage so the pool stays tight with two more seats (docs/E2E.md is updated in Task 14):

```kotlin
        StubUser("alice", id(2), usedMb = 4_200_000, authorizedApps = 2),
        // Licensed, created long ago, nobody ever signed in, first password never set: DORMANT_SEAT, with the fact.
        StubUser("ghost", id(14), lastUseDaysAgo = null, neverSignedIn = true, firstPasswordNeverSet = true, usedMb = 0),
        // A hire who starts next week: inside the window, no finding, tagged on People.
        StubUser("newhire", id(15), lastUseDaysAgo = null, neverSignedIn = true, createdDaysAgo = 10, usedMb = 0),
```

In `GoogleStub.directoryUser`, replace the constant lines:

```kotlin
        put("lastLoginTime", if (u.neverSignedIn) StubDomain.NEVER else StubDomain.at(today, u.lastLoginDaysAgo).toString())
        put("creationTime", StubDomain.createdAt(today, u).toString())
        put("agreedToTerms", !u.neverSignedIn)
        ...
        put("changePasswordAtNextLogin", u.neverSignedIn && u.firstPasswordNeverSet)
```

and in `parameter`, the last-login branch:

```kotlin
            "accounts:last_login_time" -> if (u.neverSignedIn) mapOf("name" to name, "datetimeValue" to StubDomain.NEVER) else {
                val login = LocalDate.ofInstant(StubDomain.at(today, u.lastLoginDaysAgo), ZoneOffset.UTC)
                mapOf("name" to name, "datetimeValue" to minOf(login, date).atTime(9, 30).toInstant(ZoneOffset.UTC).toString())
            }
```

The stub's `fields` mask handling (`FieldMask`) already applies whatever mask the app sends; the two booleans are now in the app's mask and in the answer.

- [ ] **Step 8: Run the tests**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.api.SeatApiTest' --tests 'com.licencereclaim.api.ExportTest' && ./gradlew e2eClasses` and `cd frontend && npx vitest run && npm run lint`
Expected: PASS.

- [ ] **Step 9: Commit**

```bash
git add backend/src frontend/src
git commit -m "People: a Never signed in tag and filter; the e2e domain gets two unclaimed accounts

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

# Part 3 — Every licence product (spec §3)

### Task 9: The add-on catalogue and the Licensing read, one product at a time

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/google/AddOnProducts.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/google/GoogleModel.kt`, `google/GoogleWorkspaceClient.kt`, `google/HttpGoogleWorkspaceClient.kt`, `google/RecordingGoogleWorkspaceClient.kt`
- Modify: `backend/src/test/kotlin/com/licencereclaim/google/FakeGoogleWorkspaceClient.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/google/HttpAddOnClientTest.kt` (create)
- Test: `backend/src/test/kotlin/com/licencereclaim/google/AddOnProductsTest.kt` (create)

**Interfaces:**
- Produces: `enum class AddOnTreatment { RELEASABLE, REVIEW, INVENTORY }`; `data class AddOnProduct(val productId: String, val name: String, val treatment: AddOnTreatment)`; `object AddOnProducts` with `ARCHIVED_USER`, `VAULT`, `VOICE`, `ASSURED_CONTROLS`, `ADDITIONAL_STORAGE`, `VAULT_FORMER_EMPLOYEE_SKU`, `APPSHEET_CORE_SKU`, `ALL`, `IDS`, `product(id)`, `name(id)`, `treatment(productId, skuId)`; `enum class AddOnRead { READ, NOT_READABLE, UNREAD }`; `data class AddOnListing(assignments, readByProduct, reasonByProduct)` with `unreadProducts`, `notReadableProducts`, `AddOnListing.unavailable(reason)`; `GoogleWorkspaceClient.listAddOnAssignments(): AddOnListing` (default `unavailable("NOT_SUPPORTED")`); `FakeGoogleWorkspaceClient(..., addOns: AddOnListing = AddOnListing(emptyList(), AddOnProducts.IDS.associateWith { AddOnRead.READ }))`.

- [ ] **Step 1: Write the failing catalogue test**

Create `AddOnProductsTest.kt`:

```kotlin
package com.licencereclaim.google

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Spec 2026-11-19 §3: the table of products read, and what each is to an idle seat. */
class AddOnProductsTest {
    @Test
    fun `the twelve products the spec lists, and none it leaves out`() {
        assertThat(AddOnProducts.IDS).containsExactlyInAnyOrder(
            "101034", "Google-Vault", "101033", "101038", "101054", "101005", "101040", "101036", "101039", "101052", "101050", "101043",
        )
        assertThat(AddOnProducts.IDS).doesNotContain("Google-Apps", "101047", "101068")
    }

    @Test
    fun `each product's treatment, and the SKUs that are inventory whatever their product`() {
        assertThat(AddOnProducts.treatment("101034", "1010340002")).isEqualTo(AddOnTreatment.INVENTORY)
        assertThat(AddOnProducts.treatment("101043", "1010430001")).isEqualTo(AddOnTreatment.INVENTORY)
        assertThat(AddOnProducts.treatment("Google-Vault", "Google-Vault")).isEqualTo(AddOnTreatment.REVIEW)
        assertThat(AddOnProducts.treatment("Google-Vault", "Google-Vault-Former-Employee")).isEqualTo(AddOnTreatment.INVENTORY)
        assertThat(AddOnProducts.treatment("101033", "1010330003")).isEqualTo(AddOnTreatment.REVIEW)
        assertThat(AddOnProducts.treatment("101039", "1010390001")).isEqualTo(AddOnTreatment.REVIEW)
        assertThat(AddOnProducts.treatment("101038", "1010380002")).isEqualTo(AddOnTreatment.RELEASABLE)
        assertThat(AddOnProducts.treatment("101038", AddOnProducts.APPSHEET_CORE_SKU)).isEqualTo(AddOnTreatment.INVENTORY)
        listOf("101054", "101005", "101040", "101036", "101052", "101050").forEach {
            assertThat(AddOnProducts.treatment(it, "x")).describedAs(it).isEqualTo(AddOnTreatment.RELEASABLE)
        }
        assertThat(AddOnProducts.treatment("999999", "x")).describedAs("a product the table does not describe").isEqualTo(AddOnTreatment.INVENTORY)
    }
}
```

- [ ] **Step 2: Write the failing HTTP tests**

Create `HttpAddOnClientTest.kt`:

```kotlin
package com.licencereclaim.google

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.web.client.RestClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Spec 2026-11-19 §3, ruling 176: each product read on its own, every page or nothing, unknown never "none". */
class HttpAddOnClientTest {
    private lateinit var server: MockWebServer
    private val answers = ConcurrentHashMap<String, ArrayDeque<MockResponse>>()
    private val asked = CopyOnWriteArrayList<String>()

    private fun json(status: Int, body: String) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)
    private fun assignment(user: String, product: String, sku: String, name: String) =
        """{"userId":"$user","productId":"$product","skuId":"$sku","skuName":"$name"}"""
    private fun answer(product: String, vararg responses: MockResponse) { answers.getOrPut(product) { ArrayDeque() }.addAll(responses) }

    @BeforeEach
    fun start() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request.path!!
                val product = request.requestUrl!!.encodedPath.removePrefix("/apps/licensing/v1/product/").substringBefore('/')
                return answers[product]?.removeFirstOrNull() ?: json(200, "{}")
            }
        }
        server.start()
    }

    @AfterEach
    fun stop() = server.shutdown()

    private fun client() = HttpGoogleWorkspaceClient(
        restClient = RestClient.builder().build(), accessToken = { "t" }, customerId = "C1",
        adminBaseUrl = server.url("").toString().trimEnd('/'), licensingBaseUrl = server.url("").toString().trimEnd('/'),
        maxAttempts = 2, baseBackoffMs = 1L,
    )

    @Test
    fun `reads every add-on product, following pagination, and keeps Google's sku names`() {
        answer("101038",
            json(200, """{"items":[${assignment("a@ex.test", "101038", "1010380002", "AppSheet Enterprise Standard")}],"nextPageToken":"p2"}"""),
            json(200, """{"items":[${assignment("b@ex.test", "101038", "1010380002", "AppSheet Enterprise Standard")}]}"""))
        answer("101033", json(200, """{"items":[${assignment("c@ex.test", "101033", "1010330003", "Google Voice Starter")}]}"""))

        val listing = client().listAddOnAssignments()

        assertThat(listing.assignments.map { it.userId }).containsExactly("a@ex.test", "b@ex.test", "c@ex.test")
        assertThat(listing.assignments.map { it.skuName }).contains("Google Voice Starter")
        assertThat(listing.readByProduct.values).containsOnly(AddOnRead.READ)
        assertThat(listing.readByProduct.keys).containsExactlyElementsOf(AddOnProducts.IDS)
        val appSheet = asked.filter { "/product/101038/" in it }
        assertThat(appSheet).hasSize(2)
        assertThat(appSheet[1]).contains("pageToken=p2")
        assertThat(asked).allSatisfy { assertThat(it).contains("customerId=C1").contains("fields=") }
    }

    @Test
    fun `a 400 or a 404 is not readable, a 403 is unread, and none of them is an empty product`() {
        answer("101005", json(400, """{"error":{"code":400,"message":"Invalid productId"}}"""))
        answer("101040", json(404, """{"error":{"code":404}}"""))
        answer("101036", json(403, """{"error":{"code":403,"errors":[{"reason":"forbidden"}]}}"""))
        answer("101033", json(200, """{"items":[${assignment("c@ex.test", "101033", "1010330003", "Google Voice Starter")}]}"""))

        val listing = client().listAddOnAssignments()

        assertThat(listing.notReadableProducts).containsExactlyInAnyOrder("101005", "101040")
        assertThat(listing.unreadProducts).containsExactly("101036")
        assertThat(listing.reasonByProduct["101036"]).isEqualTo("PERMISSION_DENIED")
        assertThat(listing.assignments.map { it.productId }).containsExactly("101033")
    }

    @Test
    fun `a product that fails mid-listing keeps nothing of it, and the rest are read`() {
        answer("101038",
            json(200, """{"items":[${assignment("a@ex.test", "101038", "1010380002", "AppSheet Enterprise Standard")}],"nextPageToken":"p2"}"""),
            json(503, "{}"), json(503, "{}"))
        answer("101033", json(200, """{"items":[${assignment("c@ex.test", "101033", "1010330003", "Google Voice Starter")}]}"""))

        val listing = client().listAddOnAssignments()

        assertThat(listing.unreadProducts).containsExactly("101038")
        assertThat(listing.reasonByProduct["101038"]).isEqualTo("TRANSIENT_ERROR")
        assertThat(listing.assignments.map { it.productId }).containsExactly("101033")
    }

    @Test
    fun `the Workspace editions and the AI products are not asked again`() {
        client().listAddOnAssignments()
        assertThat(asked).noneMatch { "/product/Google-Apps/" in it || "/product/101047/" in it || "/product/101068/" in it }
    }
}
```

- [ ] **Step 3: Run them to see them fail**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.google.AddOnProductsTest' --tests 'com.licencereclaim.google.HttpAddOnClientTest'`
Expected: FAIL to compile.

- [ ] **Step 4: The catalogue**

Create `AddOnProducts.kt`:

```kotlin
package com.licencereclaim.google

/** What an add-on on an idle, suspended or archived seat is to the agent (spec 2026-11-19 §3). */
enum class AddOnTreatment { RELEASABLE, REVIEW, INVENTORY }

data class AddOnProduct(val productId: String, val name: String, val treatment: AddOnTreatment)

/**
 * Every Licensing product read besides the Workspace editions (`Google-Apps`, the roster) and the AI add-ons (`101047`,
 * `101068`, the AI seat view), from Google's product table (developers.google.com/workspace/admin/licensing/v1/how-tos/products,
 * checked 2026-11-19). Education and Cloud Identity Free products are not read: the buyer is a Business domain. No price is
 * seeded for any of them (Rule 3): their prices vary by edition, region and contract.
 */
object AddOnProducts {
    const val ARCHIVED_USER = "101034"
    const val VAULT = "Google-Vault"
    const val VOICE = "101033"
    const val ASSURED_CONTROLS = "101039"
    const val ADDITIONAL_STORAGE = "101043"
    /** Vault kept for a former employee: what it is for, so never a finding. */
    const val VAULT_FORMER_EMPLOYEE_SKU = "Google-Vault-Former-Employee"
    /** Ruling 177: included with most Business editions at no extra cost, so releasing it saves nothing. */
    const val APPSHEET_CORE_SKU = "1010380001"

    val ALL: List<AddOnProduct> = listOf(
        AddOnProduct(ARCHIVED_USER, "Archived User", AddOnTreatment.INVENTORY),
        AddOnProduct(VAULT, "Google Vault", AddOnTreatment.REVIEW),
        AddOnProduct(VOICE, "Google Voice", AddOnTreatment.REVIEW),
        AddOnProduct("101038", "AppSheet", AddOnTreatment.RELEASABLE),
        AddOnProduct("101054", "AppSheet User Pass", AddOnTreatment.RELEASABLE),
        AddOnProduct("101005", "Cloud Identity Premium", AddOnTreatment.RELEASABLE),
        AddOnProduct("101040", "Chrome Enterprise Premium", AddOnTreatment.RELEASABLE),
        AddOnProduct("101036", "Google Meet Global Dialing", AddOnTreatment.RELEASABLE),
        AddOnProduct(ASSURED_CONTROLS, "Assured Controls", AddOnTreatment.REVIEW),
        AddOnProduct("101052", "Google Chat Interoperability", AddOnTreatment.RELEASABLE),
        AddOnProduct("101050", "Colab", AddOnTreatment.RELEASABLE),
        AddOnProduct(ADDITIONAL_STORAGE, "Additional Storage", AddOnTreatment.INVENTORY),
    )

    val IDS: List<String> = ALL.map { it.productId }

    private val byId = ALL.associateBy { it.productId }

    fun product(productId: String): AddOnProduct? = byId[productId]

    fun name(productId: String): String = byId[productId]?.name ?: productId

    /** A product this table does not describe is inventory: nothing is proposed about what we do not know. */
    fun treatment(productId: String, skuId: String): AddOnTreatment = when (skuId) {
        VAULT_FORMER_EMPLOYEE_SKU, APPSHEET_CORE_SKU -> AddOnTreatment.INVENTORY
        else -> byId[productId]?.treatment ?: AddOnTreatment.INVENTORY
    }
}
```

- [ ] **Step 5: The model and the interface**

In `GoogleModel.kt`, after `AiAddOnListing`:

```kotlin
/** How one add-on product's listing went (ruling 176). */
enum class AddOnRead { READ, NOT_READABLE, UNREAD }

/**
 * The add-on licence assignments of every product in [AddOnProducts] (spec 2026-11-19 §3), read one product at a time.
 * A product [AddOnRead.NOT_READABLE] (Google answered 400 or 404: most likely the domain has none) or [AddOnRead.UNREAD]
 * (refused, failed or not understood) is unknown on this read, never "none", and none of its assignments is here.
 */
data class AddOnListing(
    val assignments: List<LicenceAssignment>,
    val readByProduct: Map<String, AddOnRead>,
    val reasonByProduct: Map<String, String> = emptyMap(),
) {
    val unreadProducts: Set<String> get() = readByProduct.filterValues { it == AddOnRead.UNREAD }.keys
    val notReadableProducts: Set<String> get() = readByProduct.filterValues { it == AddOnRead.NOT_READABLE }.keys

    companion object {
        fun unavailable(reason: String) =
            AddOnListing(emptyList(), AddOnProducts.IDS.associateWith { AddOnRead.UNREAD }, AddOnProducts.IDS.associateWith { reason })
    }
}
```

In `GoogleWorkspaceClient.kt`, after `listAiAddOnAssignments`:

```kotlin
    /**
     * Every other licence product's assignments (spec 2026-11-19 §3). Optional like the AI listing: never throws, and a
     * client that cannot read it says every product is unread.
     */
    fun listAddOnAssignments(): AddOnListing = AddOnListing.unavailable("NOT_SUPPORTED")
```

- [ ] **Step 6: The HTTP read**

In `HttpGoogleWorkspaceClient.kt`, after `listAiAddOnAssignments`:

```kotlin
    /** Each product on its own (ruling 176): a failure on one leaves it unread and the rest are still read. */
    override fun listAddOnAssignments(): AddOnListing {
        val assignments = mutableListOf<LicenceAssignment>()
        val read = linkedMapOf<String, AddOnRead>()
        val reasons = linkedMapOf<String, String>()
        for (productId in AddOnProducts.IDS) {
            val outcome = try {
                listAddOnProduct(productId)
            } catch (e: RetryableGoogleException) {
                AddOnProductRead.Failed(AddOnRead.UNREAD, "TRANSIENT_ERROR")
            } catch (e: PermanentGoogleException) {
                AddOnProductRead.Failed(AddOnRead.UNREAD, "UNREADABLE_RESPONSE")
            }
            when (outcome) {
                is AddOnProductRead.Read -> { assignments += outcome.items; read[productId] = AddOnRead.READ }
                is AddOnProductRead.Failed -> { read[productId] = outcome.read; reasons[productId] = outcome.reason }
            }
        }
        return AddOnListing(assignments, read, reasons)
    }

    private sealed interface AddOnProductRead {
        data class Read(val items: List<LicenceAssignment>) : AddOnProductRead
        data class Failed(val read: AddOnRead, val reason: String) : AddOnProductRead
    }

    /** One product, every page or nothing: a page that cannot be read discards the pages before it. */
    private fun listAddOnProduct(productId: String): AddOnProductRead {
        val items = mutableListOf<LicenceAssignment>()
        val cursor = PageCursor("licensing.addOns.listForProduct")
        var pageToken: String? = null
        while (true) {
            val url = buildString {
                append("$licensingBaseUrl/apps/licensing/v1/product/${UriUtils.encodePathSegment(productId, Charsets.UTF_8)}/users?customerId=$customerId&maxResults=100")
                append("&fields=${queryValue(LICENCE_FIELDS)}")
                if (pageToken != null) append("&pageToken=${queryValue(pageToken)}")
            }
            val requestParams = requestParamsOf("productId" to productId, "customerId" to customerId, "pageToken" to pageToken)
            val body = when (val r = fetchOptional("licensing", "addOns.listForProduct", requestParams, url)) {
                is Optional.Unavailable ->
                    return AddOnProductRead.Failed(if (r.reason in NOT_READABLE_FOR_DOMAIN) AddOnRead.NOT_READABLE else AddOnRead.UNREAD, r.reason)
                is Optional.Body -> r.body
            }
            val page = parsePage("licensing.addOns.listForProduct", body, "items", ::parseLicenceAssignment)
            items += page.items
            pageToken = cursor.next(page.nextPageToken)
            if (pageToken == null) return AddOnProductRead.Read(items)
        }
    }
```

In the companion, beside `PER_USER_UNAVAILABLE`:

```kotlin
        /** Spec 2026-11-19 §3: Licensing's answer for a product the domain most likely does not have; recorded, never shown as an error. */
        private val NOT_READABLE_FOR_DOMAIN = setOf("HTTP_400", "HTTP_404")
```

- [ ] **Step 7: The recorder and the fake**

In `RecordingGoogleWorkspaceClient.kt`:

```kotlin
    override fun listAddOnAssignments(): AddOnListing =
        delegate.listAddOnAssignments()
            .also { record("licensing", "addOns.listForProduct", emptyMap<String, Any>(), it) }
```

In `FakeGoogleWorkspaceClient.kt`, add a constructor parameter after `rejectedParameters`:

```kotlin
    /** Spec 2026-11-19 §3: the add-on listing. Defaults to every product read and empty: a domain with no add-on. */
    private val addOns: AddOnListing = AddOnListing(emptyList(), AddOnProducts.IDS.associateWith { AddOnRead.READ }),
```

and `override fun listAddOnAssignments(): AddOnListing = addOns`.

- [ ] **Step 8: Run the tests**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.google.*'`
Expected: PASS. `GoogleClientContractTest` covers both clients; if it enumerates the interface's methods, add a case that an empty domain's `listAddOnAssignments()` names every product.

- [ ] **Step 9: Commit**

```bash
git add backend/src/main/kotlin/com/licencereclaim/google backend/src/test/kotlin/com/licencereclaim/google
git commit -m "Read every add-on licence product, each on its own; unknown is never none

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 10: `AddOnStage`, its tables, its prices and Settings

**Files:**
- Create: `backend/src/main/resources/db/migration/V42__addon_licences.sql`
- Create: `backend/src/main/kotlin/com/licencereclaim/persistence/AddOnRepository.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/scan/AddOnStage.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/scan/ScanOrchestrator.kt`, `scan/SavingsRecomputeService.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/persistence/ScanResultRepository.kt` (`deleteResults`, `skuNames`, `skuNamesForTenant`), `persistence/SeatRepository.kt` (`SEAT_REFERENCES`), `persistence/SkuPriceRepository.kt` (`isKnownSku`, `skuNamesSeen`, `domainSkus`)
- Modify: `backend/src/test/kotlin/com/licencereclaim/scan/ScanOrchestratorTest.kt` (the three positional constructor calls)
- Test: `backend/src/test/kotlin/com/licencereclaim/scan/AddOnStageTest.kt` (create)

**Interfaces:**
- Consumes: `AddOnListing`, `AddOnProducts` (Task 9); `matchedToDirectory`; `PricingEngine.price`.
- Produces: tables `addon_scan`, `addon_licence`; `data class AddOnScanRecord(fetched: Boolean, unreadProducts: Set<String>, notReadableProducts: Set<String>, unmatchedAssignments: Int, unavailableReason: String?)`; `data class AddOnLicenceRecord(seatId: UUID, productId: String, skuId: String, skuName: String, monthlyAmountMinor: Long?, currency: Currency, provenance: PriceProvenance)`; `AddOnRepository.save/scan/licences/seatSkus/reprice/productId/delete`; `AddOnStage.run(tenant, job, client, today, roster)`, `AddOnStage.recordUnavailable(tenant, job, reason)`.

- [ ] **Step 1: Write the failing stage tests**

Create `AddOnStageTest.kt`:

```kotlin
package com.licencereclaim.scan

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.AddOnListing
import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.google.AddOnRead
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.AddOnRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.pricing.PriceProvenance
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put

/** Spec 2026-11-19 §3: the add-on read is stored per scan, priced only by the admin, and can never fail a scan or move its figure. */
class AddOnStageTest : ApiTestBase() {
    @Autowired lateinit var addOns: AddOnRepository
    @Autowired lateinit var prices: SkuPriceRepository
    @Autowired lateinit var recompute: SavingsRecomputeService

    private val users = FixtureDomain.client.listUsers()
    private val appSheetSku = "1010380002"
    private val voiceSku = "1010330003"

    private fun domain(listing: AddOnListing): FakeGoogleWorkspaceClient {
        val full = ActivitySignalMapper().parameterNames()
        return FakeGoogleWorkspaceClient(
            users, FixtureDomain.client.listLicenceAssignments(),
            usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, full).rows },
            addOns = listing,
        )
    }

    private fun listing(unread: Set<String> = emptySet()) = AddOnListing(
        listOf(
            LicenceAssignment(users[0].primaryEmail.uppercase(), "101038", appSheetSku, "AppSheet Enterprise Standard"),
            LicenceAssignment(users[1].primaryEmail, "101033", voiceSku, "Google Voice Starter"),
            LicenceAssignment("gone@nowhere.test", "101038", appSheetSku, "AppSheet Enterprise Standard"),
        ),
        AddOnProducts.IDS.associateWith { if (it in unread) AddOnRead.UNREAD else AddOnRead.READ },
    )

    @Test
    fun `a scan stores each add-on a seat holds, priced only by the admin's override, and its figure does not move`() {
        seedPrices()
        val tenant = tenants.create("C-addon-store", "addon-store.test")
        prices.upsertOverride(tenant.id, appSheetSku, Money(900, Currency.EUR), "admin@addon-store.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, domain(listing()), FixtureDomain.TODAY)

        assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
        val scan = addOns.scan(tenant.id, job.id)!!
        assertThat(scan.fetched).isTrue()
        assertThat(scan.unmatchedAssignments).isEqualTo(1)
        val lines = addOns.licences(tenant.id, job.id).associateBy { it.skuId }
        assertThat(lines.getValue(appSheetSku).seatId).isEqualTo(ReclamationCalculator.seatIdFor(tenant.id, users[0].id))
        assertThat(lines.getValue(appSheetSku).monthlyAmountMinor).isEqualTo(900L)
        assertThat(lines.getValue(appSheetSku).provenance).isEqualTo(PriceProvenance.ADMIN_DECLARED)
        assertThat(lines.getValue(voiceSku).provenance).describedAs("no list price is seeded").isEqualTo(PriceProvenance.UNPRICED)
        assertThat(results.savingsLines(tenant.id, job.id).sumOf { it.monthlyAmount?.minorUnits ?: 0 }).isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR)
    }

    @Test
    fun `a failing add-on read is recorded as could not check, and the scan and its figure are untouched`() {
        seedPrices()
        val tenant = tenants.create("C-addon-fail", "addon-fail.test")
        val failing = object : GoogleWorkspaceClient by domain(listing()) {
            override fun listAddOnAssignments(): AddOnListing = throw IllegalStateException("boom")
        }
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, failing, FixtureDomain.TODAY)
        assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(addOns.scan(tenant.id, job.id)!!.fetched).isFalse()
        assertThat(addOns.scan(tenant.id, job.id)!!.unavailableReason).isEqualTo("ADDON_STAGE_ERROR")
        assertThat(addOns.licences(tenant.id, job.id)).isEmpty()
    }

    @Test
    fun `an unread product is recorded as unread, and its assignments are not stored`() {
        seedPrices()
        val tenant = tenants.create("C-addon-unread", "addon-unread.test")
        val partial = AddOnListing(listing().assignments.filter { it.productId != "101038" }, listing(unread = setOf("101038")).readByProduct)
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, domain(partial), FixtureDomain.TODAY)
        assertThat(addOns.scan(tenant.id, job.id)!!.unreadProducts).containsExactly("101038")
        assertThat(addOns.licences(tenant.id, job.id).map { it.productId }).containsExactly("101033")
    }

    @Test
    fun `an override declared after the scan reprices its add-on lines`() {
        seedPrices()
        val tenant = tenants.create("C-addon-reprice", "addon-reprice.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, domain(listing()), FixtureDomain.TODAY)
        recompute.applyPriceOverride(tenant.id, voiceSku, Money(1000, Currency.EUR), "admin@addon-reprice.test")
        val voice = addOns.licences(tenant.id, job.id).single { it.skuId == voiceSku }
        assertThat(voice.monthlyAmountMinor).isEqualTo(1000L)
        assertThat(voice.provenance).isEqualTo(PriceProvenance.ADMIN_DECLARED)
    }

    @Test
    fun `Settings lists every add-on SKU found and accepts a price for one`() {
        seedPrices()
        val tenant = tenants.create("C-addon-settings", "addon-settings.test")
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, domain(listing()), FixtureDomain.TODAY)
        val body = objectMapper.readTree(mockMvc.get("/api/v1/tenant/prices") { signedIn(tenant.id) }.andReturn().response.contentAsString)
        assertThat(body["skus"].map { it["skuId"].asText() }).contains(appSheetSku, voiceSku)
        mockMvc.put("/api/v1/tenant/prices/$voiceSku") {
            signedIn(tenant.id); contentType = org.springframework.http.MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":700,"currency":"EUR"}"""
        }.andExpect { status { isNoContent() } }
    }
}
```

If the price PUT needs a CSRF or same-origin header in this test base, copy the header the existing `SettingsTest` sends.

- [ ] **Step 2: Run them to see them fail**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.scan.AddOnStageTest'`
Expected: FAIL to compile.

- [ ] **Step 3: The migration**

Create `V42__addon_licences.sql`:

```sql
-- Spec 2026-11-19 §3 (every licence product). Expand-only: two new tables.
-- Disconnect removes them with the tenant; a pruned scan or seat takes its rows (V9's tenant-scoped keys).

-- One row per scan: whether the add-on read ran (fetched), and which products it could not read. Unread: refused, failed
-- or not understood. Not readable: Google answered 400 or 404, most likely because the domain has none. A product in
-- either list is unknown on that scan, never "none".
create table addon_scan (
    scan_job_id           uuid    not null primary key,
    tenant_id             uuid    not null references tenant(id) on delete cascade,
    fetched               boolean not null,
    unread_products       text[]  not null default '{}',
    not_readable_products text[]  not null default '{}',
    unmatched_assignments int     not null default 0,
    unavailable_reason    text,
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index addon_scan_tenant_idx on addon_scan (tenant_id);

-- One row per (seat, add-on SKU) a scan read: Google's product, SKU and name, and the price it is costed at. No list price
-- is seeded for these products (Rule 3), so a row is ADMIN_DECLARED or UNPRICED unless one is added later.
create table addon_licence (
    scan_job_id          uuid    not null,
    seat_id              uuid    not null,
    tenant_id            uuid    not null references tenant(id) on delete cascade,
    product_id           text    not null,
    sku_id               text    not null,
    sku_name             text    not null,
    monthly_amount_minor bigint  check (monthly_amount_minor >= 0),
    currency             char(3) not null,
    price_provenance     text    not null,
    primary key (scan_job_id, seat_id, sku_id),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade,
    foreign key (tenant_id, seat_id) references seat (tenant_id, id) on delete cascade,
    constraint addon_licence_provenance_ck check (price_provenance in ('ADMIN_DECLARED', 'LIST_PRICE_ESTIMATE', 'UNPRICED')),
    constraint addon_licence_amount_matches_provenance_ck check ((monthly_amount_minor is null) = (price_provenance = 'UNPRICED'))
);
create index addon_licence_tenant_idx on addon_licence (tenant_id);
```

- [ ] **Step 4: The repository**

Create `AddOnRepository.kt`:

```kotlin
package com.licencereclaim.persistence

import com.licencereclaim.money.Currency
import com.licencereclaim.pricing.PriceProvenance
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.util.UUID

/** Spec 2026-11-19 §3: what one scan's add-on read could see. A product in [unreadProducts] or [notReadableProducts] is unknown. */
data class AddOnScanRecord(
    val fetched: Boolean,
    val unreadProducts: Set<String>,
    val notReadableProducts: Set<String>,
    val unmatchedAssignments: Int,
    val unavailableReason: String?,
)

/** One add-on licence on one seat at one scan, with the price it is costed at. */
data class AddOnLicenceRecord(
    val seatId: UUID,
    val productId: String,
    val skuId: String,
    val skuName: String,
    val monthlyAmountMinor: Long?,
    val currency: Currency,
    val provenance: PriceProvenance,
)

@Repository
class AddOnRepository(private val jdbc: JdbcClient, private val jdbcTemplate: JdbcTemplate) {

    /** The scan row and every line in one transaction, replacing the job's earlier ones; nothing behind a job no longer in flight. */
    @Transactional
    fun save(tenantId: UUID, jobId: UUID, scan: AddOnScanRecord, lines: List<AddOnLicenceRecord>) {
        jdbc.lockJobInFlight(tenantId, jobId)
        delete(tenantId, jobId)
        jdbc.sql(
            """insert into addon_scan (scan_job_id, tenant_id, fetched, unread_products, not_readable_products, unmatched_assignments, unavailable_reason)
               values (?, ?, ?, ?::text[], ?::text[], ?, ?)""",
        ).params(
            jobId, tenantId, scan.fetched, scan.unreadProducts.sorted().toTypedArray(), scan.notReadableProducts.sorted().toTypedArray(),
            scan.unmatchedAssignments, scan.unavailableReason,
        ).update()
        val rows = lines.distinctBy { it.seatId to it.skuId }
        if (rows.isEmpty()) return
        jdbcTemplate.batchUpdate(
            """insert into addon_licence (scan_job_id, seat_id, tenant_id, product_id, sku_id, sku_name, monthly_amount_minor, currency, price_provenance)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            rows.map { arrayOf<Any?>(jobId, it.seatId, tenantId, it.productId, it.skuId, it.skuName, it.monthlyAmountMinor, it.currency.name, it.provenance.name) },
        )
    }

    fun scan(tenantId: UUID, jobId: UUID): AddOnScanRecord? =
        jdbc.sql(
            "select fetched, unread_products, not_readable_products, unmatched_assignments, unavailable_reason from addon_scan where tenant_id = ? and scan_job_id = ?",
        ).params(tenantId, jobId).query { rs, _ ->
            AddOnScanRecord(rs.getBoolean("fetched"), texts(rs, "unread_products"), texts(rs, "not_readable_products"), rs.getInt("unmatched_assignments"), rs.getString("unavailable_reason"))
        }.optional().orElse(null)

    fun licences(tenantId: UUID, jobId: UUID): List<AddOnLicenceRecord> =
        jdbc.sql(
            """select seat_id, product_id, sku_id, sku_name, monthly_amount_minor, currency, price_provenance
               from addon_licence where tenant_id = ? and scan_job_id = ? order by seat_id, sku_id""",
        ).params(tenantId, jobId).query { rs, _ ->
            AddOnLicenceRecord(
                rs.getObject("seat_id", UUID::class.java), rs.getString("product_id"), rs.getString("sku_id"), rs.getString("sku_name"),
                rs.getLong("monthly_amount_minor").let { if (rs.wasNull()) null else it },
                Currency.valueOf(rs.getString("currency").trim()), PriceProvenance.valueOf(rs.getString("price_provenance")),
            )
        }.list()

    /** (seat, sku) of every add-on line [jobId] holds: what a price change re-resolves. */
    fun seatSkus(tenantId: UUID, jobId: UUID): List<Pair<UUID, String>> =
        jdbc.sql("select seat_id, sku_id from addon_licence where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId)
            .query { rs, _ -> rs.getObject("seat_id", UUID::class.java) to rs.getString("sku_id") }.list()

    /** Re-prices one line in place; the currency travels with the amount (a currency change reprices every kept scan). */
    fun reprice(tenantId: UUID, jobId: UUID, seatId: UUID, skuId: String, monthlyAmountMinor: Long?, currency: Currency, provenance: PriceProvenance) {
        jdbc.sql(
            """update addon_licence set monthly_amount_minor = ?, currency = ?, price_provenance = ?
               where tenant_id = ? and scan_job_id = ? and seat_id = ? and sku_id = ?""",
        ).params(monthlyAmountMinor, currency.name, provenance.name, tenantId, jobId, seatId, skuId).update()
    }

    /** The Licensing product [jobId] saw [skuId] under on [seatId]: the write path needs both ids (Task 12). */
    fun productId(tenantId: UUID, jobId: UUID, seatId: UUID, skuId: String): String? =
        jdbc.sql("select product_id from addon_licence where tenant_id = ? and scan_job_id = ? and seat_id = ? and sku_id = ?")
            .params(tenantId, jobId, seatId, skuId).query(String::class.java).optional().orElse(null)

    fun delete(tenantId: UUID, jobId: UUID) {
        jdbc.sql("delete from addon_licence where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql("delete from addon_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
    }

    private fun texts(rs: ResultSet, column: String): Set<String> =
        (rs.getArray(column)?.array as? Array<*>)?.map { it as String }?.toSet().orEmpty()
}
```

- [ ] **Step 5: The stage**

Create `AddOnStage.kt`:

```kotlin
package com.licencereclaim.scan

import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.matchedToDirectory
import com.licencereclaim.persistence.AddOnLicenceRecord
import com.licencereclaim.persistence.AddOnRepository
import com.licencereclaim.persistence.AddOnScanRecord
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.pricing.PricingEngine
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.LocalDate

/**
 * Every other licence a seat holds (spec 2026-11-19 §3), read after the roster and isolated like [AiSeatStage]:
 * [ScanOrchestrator] calls it inside its own try/catch, so it can never fail a scan or move its savings figure. An
 * assignment naming no Directory user is left out and counted, as the roster's are. Priced through the same engine;
 * no list price is seeded, so a line is the admin's declared price or unpriced.
 */
@Component
class AddOnStage(
    private val pricing: PricingEngine,
    private val prices: SkuPriceRepository,
    private val repo: AddOnRepository,
) {
    private val log = LoggerFactory.getLogger(AddOnStage::class.java)

    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, today: LocalDate, roster: Roster) {
        val listing = client.listAddOnAssignments()
        val match = listing.assignments.matchedToDirectory(roster.users)
        if (match.unmatched.isNotEmpty()) {
            log.warn("scan {} tenant {}: {} add-on assignment(s) name no Directory user; left out", job.id, tenant.id, match.unmatched.size)
        }
        val overrides = prices.overrides(tenant.id)
        val listPrices = prices.listPrices(tenant.currency, tenant.planType, today)
        val lines = match.matched.distinctBy { it.userId to it.skuId }.map { a ->
            val seatId = ReclamationCalculator.seatIdFor(tenant.id, a.userId)
            val priced = pricing.price(seatId, a.skuId, tenant.currency, overrides, listPrices, today)
            AddOnLicenceRecord(seatId, a.productId, a.skuId, a.skuName, priced.monthlyAmount?.minorUnits, tenant.currency, priced.provenance)
        }
        repo.save(tenant.id, job.id, AddOnScanRecord(true, listing.unreadProducts, listing.notReadableProducts, match.unmatched.size, null), lines)
    }

    /** The read could not run: every product unknown on this scan, shown as "could not check", never as none. */
    fun recordUnavailable(tenant: Tenant, job: ScanJob, reason: String) {
        repo.save(tenant.id, job.id, AddOnScanRecord(false, AddOnProducts.IDS.toSet(), emptySet(), 0, reason), emptyList())
    }
}
```

- [ ] **Step 6: Wire it into the scan**

In `ScanOrchestrator`, add `private val addOns: AddOnStage,` to the constructor right after `private val leaver: LeaverStage,`. After the AI seat view's try/catch block in `runPipeline`:

```kotlin
            // Every other licence product (spec 2026-11-19 §3): the same isolation, so it can never fail a scan or move its
            // figure. A failure is recorded as "could not check" (ruling 175).
            if (!stillInFlight("add-on licences")) return
            try {
                addOns.run(tenant, job, recording, today, rosterResult.roster)
            } catch (e: JobNoLongerInFlightException) {
                throw e
            } catch (e: Exception) {
                log.warn("add-on licences for scan {} tenant {} could not be read: {}", job.id, tenant.id, describe(e))
                runCatching { addOns.recordUnavailable(tenant, job, "ADDON_STAGE_ERROR") }
            }
```

In `ScanOrchestratorTest`, add `@Autowired lateinit var addOnStage: AddOnStage` and insert `addOnStage,` after `leaverStage,` in the three `ScanOrchestrator(...)` calls (lines ~538, ~583, ~608).

- [ ] **Step 7: Prices, Settings, names, failure and retention**

`SavingsRecomputeService`: add `private val addOns: AddOnRepository,` after `private val aiSeats: AiSeatRepository,`, and at the end of `recompute`:

```kotlin
        addOns.seatSkus(tenant.id, job.id).forEach { (seatId, skuId) ->
            val priced = price(seatId, skuId)
            addOns.reprice(tenant.id, job.id, seatId, skuId, priced.monthlyAmount?.minorUnits, tenant.currency, priced.provenance)
        }
```

`SkuPriceRepository.isKnownSku` (ruling 184):

```kotlin
    fun isKnownSku(tenantId: UUID, skuId: String): Boolean =
        jdbc.sql(
            """select exists (select 1 from sku_price where sku_id = ?)
                   or exists (select 1 from seat_licence where tenant_id = ? and sku_id = ?)
                   or exists (select 1 from ai_seat where tenant_id = ? and sku_id = ?)
                   or exists (select 1 from addon_licence where tenant_id = ? and sku_id = ?)""",
        ).params(skuId, tenantId, skuId, tenantId, skuId, tenantId, skuId).query(Boolean::class.java).single()
```

`skuNamesSeen`: add `union all select sku_id, sku_name from addon_licence where tenant_id = ?` inside the subquery and a third `tenantId` param. `domainSkus`: add the CTE and the third branch, and two more `tenantId` params (six in all):

```sql
               addon as (
                 select o.sku_id, max(o.sku_name) as sku_name, count(distinct o.seat_id) as seats
                 from addon_licence o
                 where o.tenant_id = ? and o.scan_job_id = (
                   select j.id from scan_job j
                   where j.tenant_id = ? and exists (select 1 from addon_licence x where x.scan_job_id = j.id)
                   order by j.started_at desc limit 1)
                 group by o.sku_id)
               select sku_id, sku_name, seats from lic
               union all
               select sku_id, sku_name, seats from ai where sku_id not in (select sku_id from lic)
               union all
               select sku_id, sku_name, seats from addon where sku_id not in (select sku_id from lic) and sku_id not in (select sku_id from ai)
               order by seats desc, sku_id
```

`ScanResultRepository.skuNames` (the job's names; proposals and the seat page read add-on SKUs through it):

```kotlin
    fun skuNames(tenantId: UUID, jobId: UUID): Map<String, String> =
        jdbc.sql(
            """select distinct sku_id, sku_name from seat_licence where tenant_id = ? and scan_job_id = ?
               union select distinct sku_id, sku_name from addon_licence where tenant_id = ? and scan_job_id = ?""",
        ).params(tenantId, jobId, tenantId, jobId)
            .query { rs, _ -> rs.getString("sku_id") to rs.getString("sku_name") }.list().toMap()
```

`skuNamesForTenant`: read from `(select sku_id, sku_name, scan_job_id from seat_licence where tenant_id = ? union all select sku_id, sku_name, scan_job_id from addon_licence where tenant_id = ?) sl` in place of `seat_licence sl`, with the `where sl.tenant_id = ?` dropped and two `tenantId` params.

`deleteResults`: add, beside the AI rows,

```kotlin
        jdbc.sql("delete from addon_licence where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql("delete from addon_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
```

`SeatRepository.SEAT_REFERENCES`: add `"addon_licence"` (RetentionSchedulerTest compares it with the catalogue).

- [ ] **Step 8: Run the tests**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.scan.*' --tests 'com.licencereclaim.persistence.*' --tests 'com.licencereclaim.api.SettingsTest' --tests 'com.licencereclaim.api.DisconnectTest'`
Expected: PASS (`MigrationSafetyTest`, `RetentionSchedulerTest`, `DisconnectTest` included).

- [ ] **Step 9: Commit**

```bash
git add backend/src/main backend/src/test
git commit -m "AddOnStage: every add-on licence stored per scan, priced only by the admin, isolated from the scan

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 11: The finding `ADDON_ON_IDLE_SEAT`

**Files:**
- Modify: `backend/src/main/kotlin/com/licencereclaim/agent/AgentModel.kt`, `agent/FindingProducers.kt`, `agent/FindingInputsLoader.kt`, `agent/AgentScanHook.kt`
- Modify: `frontend/src/api/types.ts`, `frontend/src/lib/agent.ts`
- Test: `backend/src/test/kotlin/com/licencereclaim/agent/FindingProducersTest.kt`, `agent/FindingInputsLoaderTest.kt`, `agent/AgentScanHookTest.kt`
- Test: `frontend/src/lib/agent.test.ts`

**Interfaces:**
- Consumes: `AddOnRepository.scan/licences`, `AddOnLicenceRecord`, `AddOnProducts.treatment` (Tasks 9, 10).
- Produces: `FindingKind.ADDON_ON_IDLE_SEAT` (in `FIGURE_KINDS`, not in `IDLE_KINDS`); finding key `ADDON_ON_IDLE_SEAT|<seat>|<sku>`; details `productId`, `skuName`, `holder` (`"DORMANT"`, `"SUSPENDED"`, `"ARCHIVED"`), `daysInactive` (dormant only); `FindingInputs.addOnLicences: List<AddOnLicenceRecord> = emptyList()`, `FindingInputs.addOnUnreadProducts: Set<String> = emptySet()`; `FindingInputsLoader.unavailableKinds(..., addOnFetched: Boolean = true)`.

- [ ] **Step 1: Write the failing producer tests**

Append to `FindingProducersTest`:

```kotlin
    private fun addOn(seat: UUID, product: String, sku: String, minor: Long? = null) = com.licencereclaim.persistence.AddOnLicenceRecord(
        seat, product, sku, "Name of $sku", minor, Currency.EUR, if (minor == null) PriceProvenance.UNPRICED else PriceProvenance.ADMIN_DECLARED,
    )

    @Test
    fun `an add-on on a dormant, suspended or archived seat is a finding with its figure; on an active seat, or an inventory product, none`() {
        val archived = UUID.randomUUID()
        val active = UUID.randomUUID()
        val found = FindingProducers.produce(
            inputs(listOf(verdict(a, DormancyState.DORMANT, days = 140), verdict(b, DormancyState.DORMANT, suspended = true), verdict(active, DormancyState.ACTIVE)))
                .copy(
                    archivedSeatIds = setOf(archived),
                    addOnLicences = listOf(
                        addOn(a, "101038", "1010380002", minor = 900), addOn(b, "101033", "1010330003"), addOn(archived, "Google-Vault", "Google-Vault"),
                        addOn(active, "101038", "1010380002", minor = 900), addOn(archived, "101034", "1010340002"),
                        addOn(b, "Google-Vault", "Google-Vault-Former-Employee"), addOn(a, "101038", "1010380001"),
                    ),
                ),
        ).filter { it.kind == FindingKind.ADDON_ON_IDLE_SEAT }

        assertThat(found.map { it.key }).containsExactlyInAnyOrder(
            "ADDON_ON_IDLE_SEAT|$a|1010380002", "ADDON_ON_IDLE_SEAT|$b|1010330003", "ADDON_ON_IDLE_SEAT|$archived|Google-Vault",
        )
        val dormant = found.single { it.subjectId == a }
        assertThat(dormant.monthlyMinor).isEqualTo(900L)
        assertThat(dormant.provenance).isEqualTo(PriceProvenance.ADMIN_DECLARED)
        assertThat(dormant.details).containsEntry("productId", "101038").containsEntry("holder", "DORMANT").containsEntry("daysInactive", 140)
        val suspended = found.single { it.subjectId == b }
        assertThat(suspended.monthlyMinor).describedAs("unpriced: no figure, no provenance").isNull()
        assertThat(suspended.provenance).isNull()
        assertThat(suspended.details["holder"]).isEqualTo("SUSPENDED")
        assertThat(found.single { it.subjectId == archived }.details["holder"]).isEqualTo("ARCHIVED")
    }

    @Test
    fun `an add-on finding takes the dormant verdict's confidence and is never part of the idle figure`() {
        val found = FindingProducers.produce(
            inputs(listOf(verdict(a, DormancyState.DORMANT, confidence = Confidence.DEGRADED)))
                .copy(addOnLicences = listOf(addOn(a, "101038", "1010380002", minor = 900))),
        ).single { it.kind == FindingKind.ADDON_ON_IDLE_SEAT }
        assertThat(found.confidence).isEqualTo(Confidence.DEGRADED)
        assertThat(FindingKind.IDLE_KINDS).doesNotContain(FindingKind.ADDON_ON_IDLE_SEAT)
        assertThat(FindingKind.ADDON_ON_IDLE_SEAT.carriesFigure).isTrue()
    }
```

Append to `FindingInputsLoaderTest`:

```kotlin
    @Test
    fun `a scan whose add-on read did not run can neither find nor resolve add-on findings`() {
        assertThat(FindingInputsLoader.unavailableKinds(true, true, null, null, addOnFetched = false)).contains(FindingKind.ADDON_ON_IDLE_SEAT)
        assertThat(FindingInputsLoader.unavailableKinds(true, true, null, null, addOnFetched = true)).doesNotContain(FindingKind.ADDON_ON_IDLE_SEAT)
    }
```

- [ ] **Step 2: Write the failing hook test**

Append to `AgentScanHookTest` (an `AgentTestBase`; `seatIdByEmailPrefix` and `orchestrator` come from `ApiTestBase`):

```kotlin
    @Test
    fun `an add-on finding of a product the next scan could not read stays open, and one read again without it resolves`() {
        seedPrices()
        val tenant = tenants.create("C-hook-addon", "hook-addon.test")
        val holder = FixtureDomain.client.listUsers().first { it.primaryEmail.startsWith("bs-dormant-0@") }
        val full = ActivitySignalMapper().parameterNames()
        fun scan(assignments: List<LicenceAssignment>, unread: Set<String> = emptySet()) = orchestrator.runNow(
            tenant.id, FixtureDomain.THRESHOLD_DAYS,
            FakeGoogleWorkspaceClient(
                FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
                usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, full).rows },
                addOns = AddOnListing(assignments, AddOnProducts.IDS.associateWith { if (it in unread) AddOnRead.UNREAD else AddOnRead.READ }),
            ),
            FixtureDomain.TODAY,
        )
        val appSheet = LicenceAssignment(holder.primaryEmail, "101038", "1010380002", "AppSheet Enterprise Standard")
        scan(listOf(appSheet))
        val key = "ADDON_ON_IDLE_SEAT|${ReclamationCalculator.seatIdFor(tenant.id, holder.id)}|1010380002"
        assertThat(findings.open(tenant.id).map { it.key }).contains(key)

        scan(emptyList(), unread = setOf("101038"))
        assertThat(findings.open(tenant.id).map { it.key }).describedAs("not seen is not gone").contains(key)

        scan(emptyList())
        assertThat(findings.open(tenant.id).map { it.key }).doesNotContain(key)
    }
```

(If the test class has no `findings: FindingRepository` field, add `@Autowired lateinit var findings: FindingRepository`.)

In `agent.test.ts`:

```ts
  it("labels and links the add-on finding", () => {
    expect(findingCountLabel("ADDON_ON_IDLE_SEAT", 1)).toBe("1 add-on on an idle account");
    expect(findingCountLabel("ADDON_ON_IDLE_SEAT", 3)).toBe("3 add-ons on idle accounts");
    expect(findingHref("ADDON_ON_IDLE_SEAT")).toBe("/people");
  });
```

- [ ] **Step 3: Run them to see them fail**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.agent.FindingProducersTest' --tests 'com.licencereclaim.agent.FindingInputsLoaderTest' --tests 'com.licencereclaim.agent.AgentScanHookTest'` and `cd frontend && npx vitest run src/lib/agent.test.ts`
Expected: FAIL.

- [ ] **Step 4: The kind**

In `AgentModel.kt`, add `ADDON_ON_IDLE_SEAT` at the end of the `FindingKind` entries (after `SUPER_ADMIN_NOT_SIGNING_IN`), and to `FIGURE_KINDS`. `IDLE_KINDS` is unchanged, so the headline idle figure does not move (spec §3).

- [ ] **Step 5: The producer**

In `FindingProducers.kt`, add to `FindingInputs` (last fields):

```kotlin
    /** Spec 2026-11-19 §3: this scan's add-on lines; empty when the read did not run (the kind is then in [unavailableKinds]). */
    val addOnLicences: List<com.licencereclaim.persistence.AddOnLicenceRecord> = emptyList(),
    /** Products this scan could not read, or Google said it could not (400/404): their open findings stay open ([AgentScanHook]). */
    val addOnUnreadProducts: Set<String> = emptySet(),
```

In `produce`, after the shared-mailbox loop:

```kotlin
        // Spec 2026-11-19 §3: an add-on held by a seat that is suspended, archived or DORMANT on this scan, never an inventory
        // product. Not an idle kind: the headline figure does not move. Archived seats have no verdict; the Directory says so.
        for (h in i.addOnLicences.sortedWith(compareBy({ it.seatId }, { it.skuId }))) {
            if (AddOnProducts.treatment(h.productId, h.skuId) == AddOnTreatment.INVENTORY) continue
            val v = verdictBySeat[h.seatId]
            val (holder, confidence) = when {
                v == null && h.seatId in i.archivedSeatIds -> "ARCHIVED" to Confidence.HIGH
                v?.suspended == true -> "SUSPENDED" to Confidence.HIGH
                v?.state == DormancyState.DORMANT -> "DORMANT" to v.confidence
                else -> continue
            }
            val details = buildMap<String, Any?> {
                put("productId", h.productId)
                put("skuName", h.skuName)
                put("holder", holder)
                if (holder == "DORMANT") put("daysInactive", v?.daysInactive)
            }
            val minor = h.monthlyAmountMinor
            add(FindingCandidate(FindingKind.ADDON_ON_IDLE_SEAT, SubjectType.SEAT, h.seatId, h.skuId, minor, minor?.let { i.currency }, minor?.let { h.provenance }, confidence, details))
        }
```

Import `com.licencereclaim.google.AddOnProducts`, `com.licencereclaim.google.AddOnTreatment`.

- [ ] **Step 6: The loader and the hook**

`FindingInputsLoader`: add `private val addOns: com.licencereclaim.persistence.AddOnRepository,` to the constructor. In `load`:

```kotlin
        val addOnScan = addOns.scan(tenant.id, job.id)
        val addOnLicences = if (addOnScan?.fetched == true) addOns.licences(tenant.id, job.id) else emptyList()
```

pass `addOnLicences = addOnLicences, addOnUnreadProducts = addOnScan?.let { it.unreadProducts + it.notReadableProducts }.orEmpty(),` in `FindingInputs(...)`, and `addOnFetched = addOnScan?.fetched == true` to `unavailableKinds(...)`. Change `unavailableKinds`:

```kotlin
        fun unavailableKinds(
            hygieneFetched: Boolean, forwardingFetched: Boolean, aiScan: AiScanRecord?, edition: EditionFit?, usageEvidenceComplete: Boolean = true,
            superAdminFlagUnknown: Boolean = false, addOnFetched: Boolean = true,
        ): Set<FindingKind> = buildSet {
            // ... existing lines ...
            if (!addOnFetched) add(FindingKind.ADDON_ON_IDLE_SEAT)
        }
```

`AgentScanHook.run`, the `keepOpen` filter (ruling 176):

```kotlin
                    f.subjectId in degradedSeats || f.kind in inputs.unavailableKinds ||
                        (f.kind == FindingKind.SUPER_ADMIN_NOT_SIGNING_IN && f.subjectId in inputs.signInUnknownSeats) ||
                        (f.kind == FindingKind.ADDON_ON_IDLE_SEAT && f.details["productId"] in inputs.addOnUnreadProducts)
```

- [ ] **Step 7: The frontend's labels**

`types.ts`: add `| "ADDON_ON_IDLE_SEAT"` to `FindingKind`. `lib/agent.ts`: add `"ADDON_ON_IDLE_SEAT"` to `FINDING_ORDER` after `"UNUSED_AI_ADDON"`; `ADDON_ON_IDLE_SEAT: "add-ons on idle accounts",` to `FINDING_LABEL`; `ADDON_ON_IDLE_SEAT: "add-on on an idle account",` to `FINDING_LABEL_ONE`; in `findingHref`, `case "ADDON_ON_IDLE_SEAT": return "/people";`.

- [ ] **Step 8: Run the tests**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.agent.*'` and `cd frontend && npx vitest run src/lib src/screens/Home.test.tsx src/screens/Activity.test.tsx && npm run build`
Expected: PASS.

- [ ] **Step 9: Commit**

```bash
git add backend/src frontend/src
git commit -m "ADDON_ON_IDLE_SEAT: an add-on on a dormant, suspended or archived seat, kept open while unread

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 12: Add-on proposals, their execution and their settling

**Files:**
- Modify: `backend/src/main/kotlin/com/licencereclaim/agent/ProposalRules.kt` (`ProposalRules.propose`, `ProposalText`)
- Modify: `backend/src/main/kotlin/com/licencereclaim/agent/OpenProposalFigures.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/agent/ActionExecutor.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/persistence/ProposalRepository.kt`
- Modify: `backend/src/test/kotlin/com/licencereclaim/agent/ActionExecutorTest.kt` (the positional `ActionExecutor(...)` call)
- Test: `backend/src/test/kotlin/com/licencereclaim/agent/ProposalRulesTest.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/agent/AddOnActionTest.kt` (create)

**Interfaces:**
- Consumes: `FindingKind.ADDON_ON_IDLE_SEAT` and its details (Task 11); `AddOnRepository.productId` (Task 10); `AddOnProducts.treatment`.
- Produces: `ProposalText.addOnRelease(holder: String?, days: String?, skuName: String, minor: Long?, currency: Currency, planType: PlanType, renewalDate: LocalDate?): String`; `ProposalText.addOnReview(productId: String, skuName: String): String`; `ProposalText.ASSURED_CONTROLS_REASON`, `VAULT_REASON`, `VOICE_REASON`; `ProposalRepository.ADDON_UNREAD_IN_SCAN` (SQL, alias `p`, one `?`); `LICENSED_IN_SCAN` covering `addon_licence`.

- [ ] **Step 1: Write the failing rule tests**

Append to `ProposalRulesTest`:

```kotlin
    private fun addOnFinding(product: String, sku: String, minor: Long?, holder: String = "DORMANT", firstScan: UUID = thisScan, confidence: Confidence = Confidence.HIGH) =
        Finding(UUID.randomUUID(), tenant, FindingKind.ADDON_ON_IDLE_SEAT, SubjectType.SEAT, seat, sku, FindingKey.of(FindingKind.ADDON_ON_IDLE_SEAT, seat, sku),
            minor, minor?.let { Currency.EUR }, minor?.let { PriceProvenance.ADMIN_DECLARED }, confidence,
            mapOf("productId" to product, "skuName" to "x", "holder" to holder, "daysInactive" to 140), t0, t0, firstScan, firstScan, null, null, AdminState.OPEN, null, null)

    @Test
    fun `a priced releasable add-on on an idle seat is a release keyed by its SKU; an unpriced one is not proposed`() {
        val c = ctx(listOf(addOnFinding("101038", "1010380002", 900)), skuNames = mapOf("1010380002" to "AppSheet Enterprise Standard"))
        val release = ProposalRules.propose(c).single()
        assertThat(release.kind).isEqualTo(ProposalKind.RELEASE_LICENCE)
        assertThat(release.key).isEqualTo("RELEASE_LICENCE|$seat|1010380002|")
        assertThat(release.monthlyMinor).isEqualTo(900L)
        assertThat(release.explanation).startsWith("No activity for 140 days. This seat holds a AppSheet Enterprise Standard licence. Releasing it saves 9.00 EUR a month")
        assertThat(ProposalRules.propose(ctx(listOf(addOnFinding("101038", "1010380002", null))))).isEmpty()
    }

    @Test
    fun `Vault, Voice and Assured Controls get a review with their reason, once, on the scan that found them`() {
        val vault = addOnFinding("Google-Vault", "Google-Vault", null, holder = "SUSPENDED")
        val voice = addOnFinding("101033", "1010330003", 500, holder = "ARCHIVED")
        val out = ProposalRules.propose(ctx(listOf(vault, voice)))
        assertThat(out).allSatisfy { assertThat(it.kind).isEqualTo(ProposalKind.REVIEW); assertThat(it.monthlyMinor).isNull() }
        assertThat(out.map { it.key }).containsExactlyInAnyOrder("REVIEW|$seat|Google-Vault|ADDON_ON_IDLE_SEAT", "REVIEW|$seat|1010330003|ADDON_ON_IDLE_SEAT")
        assertThat(out.single { it.skuId == "Google-Vault" }.explanation).contains(ProposalText.VAULT_REASON)
        assertThat(out.single { it.skuId == "1010330003" }.explanation).contains(ProposalText.VOICE_REASON)
        assertThat(ProposalText.addOnReview("101039", "Assured Controls")).contains(ProposalText.ASSURED_CONTROLS_REASON)
        val later = addOnFinding("Google-Vault", "Google-Vault", null, firstScan = UUID.randomUUID())
        assertThat(ProposalRules.propose(ctx(listOf(later)))).describedAs("not raised again by a later scan").isEmpty()
    }

    @Test
    fun `an add-on on an admin seat, an ignored seat, or at degraded confidence gets nothing`() {
        val f = addOnFinding("101038", "1010380002", 900)
        assertThat(ProposalRules.propose(ctx(listOf(f), adminSeats = setOf(seat)))).isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(f), ignoredSeats = setOf(seat)))).isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(addOnFinding("101038", "1010380002", 900, confidence = Confidence.DEGRADED))))).isEmpty()
    }
```

- [ ] **Step 2: Write the failing execution tests**

Create `AddOnActionTest.kt`:

```kotlin
package com.licencereclaim.agent

import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.AddOnListing
import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.google.AddOnRead
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.google.write.FakeGoogleWorkspaceWriter.Scripted
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.SkuPriceRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.util.UUID

/** Spec 2026-11-19 §3 and correction 1: an add-on release goes through the existing writer, under the add-on's product. */
class AddOnActionTest : ActionsTestBase() {
    @Autowired lateinit var proposals: ProposalRepository
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var prices: SkuPriceRepository
    @Autowired lateinit var decisions: ProposalDecisionService

    private val sku = "1010380002"
    private val holder = FixtureDomain.client.listUsers().first { it.primaryEmail.startsWith("bs-dormant-0@") }

    private fun client(held: Boolean, unread: Boolean = false): FakeGoogleWorkspaceClient {
        val full = ActivitySignalMapper().parameterNames()
        return FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, full).rows },
            addOns = AddOnListing(
                if (held && !unread) listOf(LicenceAssignment(holder.primaryEmail, "101038", sku, "AppSheet Enterprise Standard")) else emptyList(),
                AddOnProducts.IDS.associateWith { if (unread && it == "101038") AddOnRead.UNREAD else AddOnRead.READ },
            ),
        )
    }

    private fun scanned(tag: String): UUID {
        seedPrices()
        val tenant = tenants.create("C-addon-act-$tag", "addon-act-$tag.test")
        credentials.save(tenant.id, "admin@addon-act-$tag.test", "refresh-$tag", OAuthScopes.SENSITIVE)
        prices.upsertOverride(tenant.id, sku, Money(900, Currency.EUR), "admin@addon-act-$tag.test")
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client(held = true), FixtureDomain.TODAY)
        return tenant.id
    }

    private fun addOnRelease(t: UUID): Proposal {
        val seat = seatIdByEmailPrefix(t, "bs-dormant-0@")
        return proposals.open(t, Instant.now(), FixtureDomain.TODAY).single { it.subjectId == seat && it.kind == ProposalKind.RELEASE_LICENCE && it.skuId == sku }
    }

    private fun approve(t: UUID, p: Proposal): Proposal {
        assertThat(proposals.decide(t, p.id, ProposalState.APPROVED, "admin@x.test", DecisionChannel.APP, null, null, Instant.now())).isTrue()
        return proposals.find(t, p.id)!!
    }

    @Test
    fun `an approved add-on release is read and deleted under the add-on's product, and can be undone`() {
        val t = scanned("ok")
        val p = approve(t, addOnRelease(t))
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.DONE)
        assertThat(record.productId).isEqualTo("101038")
        assertThat(writer.calls.map { it.verb to it.endpoint }).containsExactly(
            "GET" to "directory.users.get", "GET" to "licensing.licenseAssignments.get", "DELETE" to "licensing.licenseAssignments.delete",
        )
        assertThat(writer.calls[2].requestJson).contains("\"productId\":\"101038\"").contains("\"skuId\":\"$sku\"")

        writer.reset()
        writer.answer("GET", "licensing.licenseAssignments.get", Scripted(404, "{}"))
        decisions.undo(tenants.find(t)!!, record.id, "admin@x.test")
        assertThat(writer.writes.map { it.verb to it.endpoint }).containsExactly("POST" to "licensing.licenseAssignments.insert")
        assertThat(writer.writes.single().requestJson).contains("\"productId\":\"101038\"")
    }

    @Test
    fun `a scan that read the product and no longer lists it withdraws an open add-on release`() {
        val t = scanned("gone")
        val p = addOnRelease(t)
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, client(held = false), FixtureDomain.TODAY)
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
    }

    @Test
    fun `an add-on release is neither withdrawn nor settled by a scan that could not read its product`() {
        // Withdrawn: an open release survives a scan that could not read its product.
        val t = scanned("unread")
        val open = addOnRelease(t)
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, client(held = true, unread = true), FixtureDomain.TODAY)
        assertThat(proposals.find(t, open.id)!!.state).describedAs("absent from an unread product proves nothing").isEqualTo(ProposalState.PROPOSED)

        // Settled: approved and run while the newest scan read the product, the write's answer lost, then a blind scan.
        val u = scanned("unknown")
        val p = approve(u, addOnRelease(u))
        writer.answer("DELETE", "licensing.licenseAssignments.delete", Scripted(502, "{}"))
        assertThat(executor.execute(tenants.find(u)!!, p.id)!!.outcome).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
        orchestrator.runNow(u, FixtureDomain.THRESHOLD_DAYS, client(held = true, unread = true), FixtureDomain.TODAY)
        assertThat(proposals.find(u, p.id)!!.state).describedAs("held until a scan reads the product (ruling 181)").isEqualTo(ProposalState.APPROVED)

        orchestrator.runNow(u, FixtureDomain.THRESHOLD_DAYS, client(held = false), FixtureDomain.TODAY)
        assertThat(proposals.find(u, p.id)!!.state).isEqualTo(ProposalState.EXECUTED)
    }

    @Test
    fun `an approval run while the newest scan could not read its product writes nothing`() {
        val t = scanned("blind")
        val p = approve(t, addOnRelease(t))
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, client(held = true, unread = true), FixtureDomain.TODAY)
        val record = executor.execute(tenants.find(t)!!, p.id)
        assertThat(writer.writes).isEmpty()
        if (record != null) assertThat(record.reason).isEqualTo("PRODUCT_UNKNOWN")
    }
}
```

If `ActionsTestBase`'s property set leaves actions off, copy the `@TestPropertySource` line `ActionExecutorTest` uses. If `FakeGoogleWorkspaceWriter.Scripted` is not nested in that class, import it from where `ActionExecutorTest` imports it.

- [ ] **Step 3: Run them to see them fail**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.agent.ProposalRulesTest' --tests 'com.licencereclaim.agent.AddOnActionTest'`
Expected: FAIL (no add-on proposals; the release, once made by hand, would be skipped as `PRODUCT_UNKNOWN`).

- [ ] **Step 4: The rules and the sentences**

In `ProposalRules.propose`, before `return out`:

```kotlin
        // Spec 2026-11-19 §3 (rulings 178 to 180): an add-on on an idle, suspended or archived seat. A releasable one is
        // released like a licence, only when it has a figure; one that may hold data or a number is a review, raised once,
        // on the scan that found it. Inventory products are never proposed on.
        for (f in open.filter { it.kind == FindingKind.ADDON_ON_IDLE_SEAT }) {
            val seat = f.subjectId ?: continue
            val sku = f.skuId ?: continue
            val productId = f.details["productId"] as? String ?: continue
            if (f.confidence != Confidence.HIGH || seat in c.ignoredSeats || writeBlocker(seat, c) != null) continue
            val skuName = c.skuNames[sku] ?: (f.details["skuName"] as? String) ?: sku
            when (AddOnProducts.treatment(productId, sku)) {
                AddOnTreatment.RELEASABLE -> {
                    val minor = f.monthlyMinor ?: continue
                    val currency = f.currency ?: continue
                    val cand = ProposalCandidate(
                        ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat, sku, listOf(f.id), minor, currency, f.provenance, realisable(c, minor),
                        ProposalText.addOnRelease(f.details["holder"] as? String, f.details["daysInactive"]?.toString(), skuName, minor, currency, c.planType, c.renewalDate),
                    )
                    if (fresh(cand)) out += cand
                }
                AddOnTreatment.REVIEW -> if (f.firstScanJobId == c.thisScanJobId) {
                    val cand = ProposalCandidate(
                        ProposalKind.REVIEW, SubjectType.SEAT, seat, sku, listOf(f.id), null, null, null, Realisable.NONE,
                        ProposalText.addOnReview(productId, skuName), CONSOLE_USERS, FindingKind.ADDON_ON_IDLE_SEAT,
                    )
                    if (fresh(cand)) out += cand
                }
                AddOnTreatment.INVENTORY -> Unit
            }
        }
```

Import `com.licencereclaim.google.AddOnProducts`, `com.licencereclaim.google.AddOnTreatment`.

In `object ProposalText`, split the effect out of `release` so both releases word money the same way, and add the add-on sentences:

```kotlin
    /** What releasing a licence worth [minor] a month does, on [planType]: one wording for every release. */
    private fun effect(minor: Long?, currency: Currency, planType: PlanType, renewalDate: LocalDate?): String = when {
        minor == null -> "No price is known for this licence, so no saving is shown. Enter what you pay in Settings to see one."
        planType == PlanType.FLEXIBLE -> "Releasing it saves ${MoneyText.grouped(minor)} $currency a month from the next billing cycle."
        planType == PlanType.ANNUAL_COMMITMENT -> {
            val when_ = renewalDate?.let { " on ${it.format(SavingsLabels.longDate)}" } ?: ""
            "Releasing it frees the seat for the next hire now. It lowers the bill only at renewal$when_, by up to ${MoneyText.grouped(minor)} $currency a month, " +
                "and only if you choose $REDUCE_AT_RENEWAL under Billing. Google renews for the user accounts you have that day, " +
                "so a released account that still exists may still count: check before renewal."
        }
        else -> "Releasing it saves ${MoneyText.grouped(minor)} $currency a month: from the next cycle if you're on the Flexible plan, at renewal on an annual plan${SavingsLabels.IF_FEWER}."
    }

    const val VAULT_REASON = "Vault may be what keeps this person's data under a retention rule or hold; check before removing it."
    const val VOICE_REASON = "Removing Voice releases the phone number; move the number first if it is still needed."
    /** Ruling 182: the spec gives Assured Controls no sentence. */
    const val ASSURED_CONTROLS_REASON = "Assured Controls may be part of a data-location or compliance commitment; check before removing it."

    /** Spec 2026-11-19 §3: an add-on release. Why the account is idle, then the effect, as a Workspace licence's release words it. */
    fun addOnRelease(holder: String?, days: String?, skuName: String, minor: Long?, currency: Currency, planType: PlanType, renewalDate: LocalDate?): String {
        val why = when (holder) {
            "SUSPENDED" -> "This account is suspended and still holds a $skuName licence."
            "ARCHIVED" -> "This account is archived and still holds a $skuName licence."
            else -> (days?.let { "No activity for ${plural(it)}. " } ?: "No recorded activity. ") + "This seat holds a $skuName licence."
        }
        return "$why ${effect(minor, currency, planType, renewalDate)}"
    }

    /** Spec 2026-11-19 §3: a review of an add-on that may hold data or a number. Names nobody. */
    fun addOnReview(productId: String, skuName: String): String {
        val reason = when (productId) {
            AddOnProducts.VAULT -> VAULT_REASON
            AddOnProducts.VOICE -> VOICE_REASON
            AddOnProducts.ASSURED_CONTROLS -> ASSURED_CONTROLS_REASON
            else -> "Check whether it is still needed."
        }
        return "This account is not in use and still holds a $skuName licence. $reason"
    }
```

and change the facts overload of `release` to use it: `val effect = effect(minor, currency, planType, renewalDate)` in place of its own `when`.

- [ ] **Step 5: Keep the add-on sentence when figures are rewritten**

In `OpenProposalFigures.refresh`, in the `for (p in kept)` loop, word an add-on release as one:

```kotlin
            val addOn = idle.firstOrNull { it.kind == FindingKind.ADDON_ON_IDLE_SEAT }
            val sentence = if (addOn != null) {
                ProposalText.addOnRelease(addOn.details["holder"] as? String, addOn.details["daysInactive"]?.toString(), names[sku] ?: sku, minor, tenant.currency, tenant.planType, tenant.renewalDate)
            } else {
                ProposalText.release(
                    idle.any { it.kind == FindingKind.SUSPENDED_STILL_LICENSED }, idle.firstNotNullOfOrNull { it.details["daysInactive"]?.toString() },
                    names[sku] ?: sku, minor, tenant.currency, tenant.planType, tenant.renewalDate, StorageCheck.afterRelease(measured, sku, releases[sku] ?: 1),
                    ProposalText.heldMb(idle), ProposalText.neverSignedIn(idle),
                )
            }
```

(`names` is `skuNamesForTenant`, which Task 10 widened to add-on SKUs.)

- [ ] **Step 6: The executor's product id**

In `ActionExecutor`, add `private val addOns: com.licencereclaim.persistence.AddOnRepository,` to the constructor after `private val results: ScanResultRepository,`; in `claim`, the release branch:

```kotlin
            ProposalKind.RELEASE_LICENCE -> p.skuId?.let { sku ->
                seat?.let { results.licenceProductId(tenant.id, job!!.id, it.id, sku) ?: addOns.productId(tenant.id, job.id, it.id, sku) }
            }
```

In `ActionExecutorTest`, add `@Autowired lateinit var addOnRepository: com.licencereclaim.persistence.AddOnRepository` and insert `addOnRepository,` after `results,` in the `ActionExecutor(...)` call (~line 171).

- [ ] **Step 7: The proposal repository (correction 1, ruling 181)**

In `ProposalRepository`'s companion, replace `LICENSED_IN_SCAN` and add the guard:

```kotlin
        /** The SKU of the proposal `p` is assigned to its seat in the scan named by the one `?`: a Workspace licence or, since spec 2026-11-19 §3, an add-on. */
        const val LICENSED_IN_SCAN = """exists (select 1 from (
                select l.scan_job_id, l.seat_id, l.sku_id from seat_licence l where l.tenant_id = p.tenant_id
                union all select a.scan_job_id, a.seat_id, a.sku_id from addon_licence a where a.tenant_id = p.tenant_id) h
            where h.scan_job_id = ? and h.seat_id = p.subject_id and h.sku_id = p.sku_id)"""
        /**
         * The SKU of the proposal `p` is an add-on some scan saw on its seat, and the scan named by the one `?` could not read its
         * product: no add-on record, a read that did not run, or the product unread or not readable. Its absence there proves nothing.
         */
        const val ADDON_UNREAD_IN_SCAN = """exists (select 1 from addon_licence o
            left join addon_scan s on s.tenant_id = o.tenant_id and s.scan_job_id = ?
            where o.tenant_id = p.tenant_id and o.seat_id = p.subject_id and o.sku_id = p.sku_id
              and (s.scan_job_id is null or not s.fetched or o.product_id = any(s.unread_products) or o.product_id = any(s.not_readable_products)))"""
```

`skipReleasesOfLicencesGone`: append `and not $ADDON_UNREAD_IN_SCAN` to its `where` and a fourth `jobId` to its params: `.params(Timestamp.from(now), tenantId, jobId, jobId, jobId)`.

`settleUnknown`: replace the `ambiguous` expression in the `judged` CTE:

```kotlin
                   p.kind in ('RELEASE_LICENCE', 'REASSIGN_LICENCE') and m.measured and (
                     (not $LICENSED_IN_SCAN and $UNMATCHED_SKU_IN_SCAN
                      and exists (select 1 from action_evidence u where u.tenant_id = p.tenant_id and u.proposal_id = p.id
                                  and u.outcome = 'UNKNOWN_OUTCOME' and u.finished_at > ?))
                     or $ADDON_UNREAD_IN_SCAN) as ambiguous,
```

and insert one `jobId` in its params right after the `UNMATCHED_SKU_WAIT` timestamp:

```kotlin
        ).params(
            jobId, jobId, Timestamp.from(scanStartedAt.minus(ActionRules.UNMATCHED_SKU_WAIT)), jobId,
            jobId, jobId, resolvedFindingIds.toTypedArray(), jobId, tenantId, Timestamp.from(scanStartedAt),
            Timestamp.from(now), tenantId, keepOpen, keepOpen,
        )
```

Ambiguous rows are already excluded from settling (`not j.ambiguous`), so an unknown add-on release waits for a scan that reads its product.

- [ ] **Step 8: Run the tests**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.agent.*' --tests 'com.licencereclaim.persistence.*' --tests 'com.licencereclaim.ArchitectureTest'`
Expected: PASS. `ArchitectureTest` is unchanged and green: no new Google endpoint.

- [ ] **Step 9: Commit**

```bash
git add backend/src
git commit -m "Add-on proposals: an approved release through the existing writer, reviews for Vault, Voice and Assured Controls

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 13: Add-ons on People and Home, and the stub's add-on products

**Files:**
- Modify: `backend/src/main/kotlin/com/licencereclaim/api/SeatController.kt`, `api/dto/SeatDto.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/agent/DomainProfile.kt`, `api/dto/ProfileDto.kt`
- Create: `frontend/src/screens/ArchivedAccounts.tsx`
- Modify: `frontend/src/screens/Seats.tsx`, `frontend/src/screens/SeatTable.tsx`, `frontend/src/screens/useProfileCard.tsx`, `frontend/src/api/types.ts`
- Modify: `backend/src/e2e/kotlin/e2e/StubDomain.kt`, `backend/src/e2e/kotlin/e2e/GoogleStub.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/api/SeatApiTest.kt`, `api/AgentProfileTest.kt`
- Test: `frontend/src/screens/SeatTable.test.tsx`, `frontend/src/screens/ArchivedAccounts.test.tsx` (create), `frontend/src/screens/ProfileCard.test.tsx`

**Interfaces:**
- Consumes: `AddOnRepository.scan/licences`, `AddOnProducts` (Tasks 9, 10).
- Produces: `SeatPageDto.addOns: Map<UUID, List<AddOnChipDto>>`, `addOnsRead: Boolean?`, `addOnsUnread: List<String>`, `archivedAccounts: List<InventoryAccountDto>`, `vaultFormerEmployees: List<InventoryAccountDto>`; `data class AddOnChipDto(productId, skuId, skuName, monthlyCost: MoneyDto?, provenance: PriceProvenance)`; `data class InventoryAccountDto(seatId: UUID, email: String, skuName: String)`; `ProfileDto.archived: List<ProfileSkuDto> = emptyList()`, `ProfileDto.vaultFormerEmployees: Int = 0`; frontend `ArchivedAccounts({ page })`.

- [ ] **Step 1: Write the failing API tests**

Append to `SeatApiTest`:

```kotlin
    @Test
    fun `the seat page carries each seat's add-ons, the products it could not read, and the archived inventory`() {
        seedPrices()
        val tenant = tenants.create("C-seats-addons", "seats-addons.test")
        val users = FixtureDomain.client.listUsers()
        val archived = GoogleUser("u-archived", "archived@seats-addons.test", false, true, "/", Instant.parse("2020-01-01T00:00:00Z"), null)
        val full = ActivitySignalMapper().parameterNames()
        val client = FakeGoogleWorkspaceClient(
            users + archived, FixtureDomain.client.listLicenceAssignments(),
            usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, full).rows },
            addOns = AddOnListing(
                listOf(
                    LicenceAssignment(users[0].primaryEmail, "101038", "1010380002", "AppSheet Enterprise Standard"),
                    LicenceAssignment(archived.primaryEmail, "101034", "1010340002", "Business Standard - Archived User"),
                ),
                AddOnProducts.IDS.associateWith { when (it) { "101036" -> AddOnRead.UNREAD; "101005" -> AddOnRead.NOT_READABLE; else -> AddOnRead.READ } },
            ),
        )
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        val body = objectMapper.readTree(mockMvc.get("/api/v1/scans/${job.id}/seats?size=500") { signedIn(tenant.id) }.andReturn().response.contentAsString)

        val seat0 = ReclamationCalculator.seatIdFor(tenant.id, users[0].id).toString()
        assertThat(body["addOns"][seat0].map { it["skuName"].asText() }).containsExactly("AppSheet Enterprise Standard")
        assertThat(body["addOns"][seat0][0]["provenance"].asText()).isEqualTo("UNPRICED")
        assertThat(body["addOnsRead"].asBoolean()).isTrue()
        assertThat(body["addOnsUnread"].map { it.asText() }).describedAs("unread is named; not readable is not").containsExactly("Google Meet Global Dialing")
        assertThat(body["archivedAccounts"].map { it["email"].asText() to it["skuName"].asText() })
            .containsExactly("archived@seats-addons.test" to "Business Standard - Archived User")
    }
```

Append to `AgentProfileTest` (same client shape; it reads `GET /api/v1/agent/profile` as the file's other tests do):

```kotlin
    @Test
    fun `the profile counts archived accounts by their Archived User SKU, and Vault Former Employee seats`() {
        seedPrices()
        val tenant = tenants.create("C-profile-archived", "profile-archived.test")
        credentials.save(tenant.id, "admin@profile-archived.test", "refresh-archived", listOf("scope"))
        val users = FixtureDomain.client.listUsers()
        fun archivedUser(id: String) = GoogleUser(id, "$id@profile-archived.test", false, true, "/", Instant.parse("2020-01-01T00:00:00Z"), null)
        val gone = listOf(archivedUser("arch-1"), archivedUser("arch-2"))
        val full = ActivitySignalMapper().parameterNames()
        val client = FakeGoogleWorkspaceClient(
            users + gone, FixtureDomain.client.listLicenceAssignments(),
            usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, full).rows },
            addOns = AddOnListing(
                gone.map { LicenceAssignment(it.primaryEmail, "101034", "1010340002", "Business Standard - Archived User") } +
                    LicenceAssignment(users[3].primaryEmail, "Google-Vault", "Google-Vault-Former-Employee", "Google Vault - Former Employee"),
                AddOnProducts.IDS.associateWith { AddOnRead.READ },
            ),
        )
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)

        val body = profile(tenant.id)
        assertThat(body["archived"].map { it["name"].asText() to it["count"].asInt() }).containsExactly("Business Standard - Archived User" to 2)
        assertThat(body["vaultFormerEmployees"].asInt()).isEqualTo(1)
    }
```

(`profile(tenantId)` is the file's existing GET helper. Import `GoogleUser`, `LicenceAssignment`, `AddOnListing`, `AddOnProducts`, `AddOnRead`, `ActivitySignalMapper`, `FakeGoogleWorkspaceClient` from `com.licencereclaim.google`, and `java.time.Instant`.)

- [ ] **Step 2: Write the failing frontend tests**

Create `ArchivedAccounts.test.tsx`:

```tsx
import { render, screen } from "../test/render";
import { describe, expect, it } from "vitest";
import ArchivedAccounts from "./ArchivedAccounts";

describe("ArchivedAccounts", () => {
  it("lists archived accounts with their Archived User licence, and Vault Former Employee seats", () => {
    render(
      <ArchivedAccounts
        archived={[{ seatId: "s1", email: "old@example.com", skuName: "Business Standard - Archived User" }]}
        vaultFormerEmployees={[{ seatId: "s2", email: "gone@example.com", skuName: "Google Vault - Former Employee" }]}
      />,
    );
    expect(screen.getByRole("heading", { name: "Archived accounts" })).toBeVisible();
    expect(screen.getByText("old@example.com")).toBeVisible();
    expect(screen.getByText("Business Standard - Archived User")).toBeVisible();
    expect(screen.getByText("gone@example.com")).toBeVisible();
  });

  it("renders nothing when there is nothing to list, never a claim of none", () => {
    const { container } = render(<ArchivedAccounts archived={[]} vaultFormerEmployees={[]} />);
    expect(container).toBeEmptyDOMElement();
  });
});
```

In `SeatTable.test.tsx`:

```tsx
  it("shows a seat's add-ons as chips, and says how to price an unpriced one", () => {
    const page = { ...basePage, addOns: { [basePage.seats[0].seatId]: [
      { productId: "101038", skuId: "1010380002", skuName: "AppSheet Enterprise Standard", monthlyCost: null, provenance: "UNPRICED" as const },
    ] } };
    render(<SeatTable page={page} currency="EUR" />);
    expect(screen.getByText("AppSheet Enterprise Standard")).toBeVisible();
    expect(screen.getByText("Set a price in Settings to see what it costs.")).toBeVisible();
  });
```

(`basePage` is the file's page fixture; use its name.) In `ProfileCard.test.tsx`, add `archived: [{ skuId: "a", name: "Business Standard – Archived User", count: 3 }], vaultFormerEmployees: 0` to a profile fixture and assert `screen.getByText("3 archived accounts on Business Standard – Archived User")`.

- [ ] **Step 3: Run them to see them fail**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.api.SeatApiTest' --tests 'com.licencereclaim.api.AgentProfileTest'` and `cd frontend && npx vitest run src/screens/ArchivedAccounts.test.tsx src/screens/SeatTable.test.tsx src/screens/ProfileCard.test.tsx`
Expected: FAIL.

- [ ] **Step 4: The seat page (ruling 183, correction 4)**

In `SeatDto.kt`, add:

```kotlin
/** Spec 2026-11-19 §3: one add-on licence a seat holds, with the price it is costed at. */
data class AddOnChipDto(val productId: String, val skuId: String, val skuName: String, val monthlyCost: MoneyDto?, val provenance: PriceProvenance)

/** An archived account with its Archived User SKU, or a seat on Vault Former Employee: inventory, no finding. */
data class InventoryAccountDto(val seatId: UUID, val email: String, val skuName: String)
```

and to `SeatPageDto` (last fields):

```kotlin
    /** Spec 2026-11-19 §3: the add-on licences of the seats on this page, by seat id. */
    val addOns: Map<UUID, List<AddOnChipDto>> = emptyMap(),
    /** False when this scan could not read add-ons at all: "could not check", never none. Null for a scan from before the read. */
    val addOnsRead: Boolean? = null,
    /** Products this scan could not read (refused or failed), by name. Products Google answered 400 or 404 for are not named (spec §3). */
    val addOnsUnread: List<String> = emptyList(),
    val archivedAccounts: List<InventoryAccountDto> = emptyList(),
    val vaultFormerEmployees: List<InventoryAccountDto> = emptyList(),
```

In `SeatController`, add `private val addOns: AddOnRepository` to the constructor, and before the `return` in `seatsForScan`:

```kotlin
        val addOnScan = addOns.scan(tenantId, job.id)
        val addOnLines = if (addOnScan?.fetched == true) addOns.licences(tenantId, job.id) else emptyList()
        val pageSeats = rows.map { it.seatId }.toSet()
        val archivedIds = seats.archivedIds(tenantId)
        val inventory = addOnLines.filter { (it.productId == AddOnProducts.ARCHIVED_USER && it.seatId in archivedIds) || it.skuId == AddOnProducts.VAULT_FORMER_EMPLOYEE_SKU }
        val emails = if (inventory.isEmpty()) emptyMap() else seats.emails(tenantId)
        fun inventoryOf(lines: List<AddOnLicenceRecord>) = lines.map { InventoryAccountDto(it.seatId, emails[it.seatId] ?: "", it.skuName) }.sortedBy { it.email }
```

and in the `SeatPageDto(...)` call:

```kotlin
                addOns = addOnLines.filter { it.seatId in pageSeats }.groupBy { it.seatId }.mapValues { (_, ls) ->
                    ls.map { AddOnChipDto(it.productId, it.skuId, it.skuName, it.monthlyAmountMinor?.let { m -> MoneyDto(m, it.currency) }, it.provenance) }
                },
                addOnsRead = addOnScan?.fetched,
                addOnsUnread = addOnScan?.unreadProducts.orEmpty().map(AddOnProducts::name).sorted(),
                archivedAccounts = inventoryOf(inventory.filter { it.productId == AddOnProducts.ARCHIVED_USER }),
                vaultFormerEmployees = inventoryOf(inventory.filter { it.skuId == AddOnProducts.VAULT_FORMER_EMPLOYEE_SKU }),
```

- [ ] **Step 5: Home's profile**

In `ProfileDto.kt`, add to `ProfileDto` (last fields):

```kotlin
    /** Spec 2026-11-19 §3: archived accounts by their Archived User SKU ("3 archived accounts on Business Standard – Archived User"). */
    val archived: List<ProfileSkuDto> = emptyList(),
    /** Seats on Vault Former Employee. Inventory, no finding. */
    val vaultFormerEmployees: Int = 0,
```

In `DomainProfile`, add `private val addOns: com.licencereclaim.persistence.AddOnRepository,` to the constructor, and in `read` before the `return`:

```kotlin
        val addOnLines = addOns.scan(tenant.id, job.id)?.takeIf { it.fetched }?.let { addOns.licences(tenant.id, job.id) }.orEmpty()
        val archivedIds = seats.archivedIds(tenant.id)
        val archived = addOnLines.filter { it.productId == AddOnProducts.ARCHIVED_USER && it.seatId in archivedIds }
            .groupBy { it.skuId }
            .map { (sku, ls) -> ProfileSkuDto(sku, ls.first().skuName, ls.map { it.seatId }.toSet().size) }
            .sortedWith(compareByDescending<ProfileSkuDto> { it.count }.thenBy { it.name })
        val vaultFormer = addOnLines.filter { it.skuId == AddOnProducts.VAULT_FORMER_EMPLOYEE_SKU }.map { it.seatId }.toSet().size
```

and `archived = archived, vaultFormerEmployees = vaultFormer,` in `ProfileDto(...)`.

- [ ] **Step 6: The frontend**

`types.ts`:

```ts
/** Spec 2026-11-19 §3: one add-on licence a seat holds. */
export interface AddOnChipDto {
  productId: string;
  skuId: string;
  skuName: string;
  monthlyCost: Money | null;
  provenance: PriceProvenance;
}

/** An archived account with its Archived User SKU, or a Vault Former Employee seat: inventory only. */
export interface InventoryAccountDto {
  seatId: string;
  email: string;
  skuName: string;
}
```

and, optional so older fixtures stay valid, on `SeatPageDto`: `addOns?: Record<string, AddOnChipDto[]>; addOnsRead?: boolean | null; addOnsUnread?: string[]; archivedAccounts?: InventoryAccountDto[]; vaultFormerEmployees?: InventoryAccountDto[];`; on `ProfileDto`: `archived?: ProfileSkuDto[]; vaultFormerEmployees?: number;`.

Create `ArchivedAccounts.tsx`:

```tsx
/**
 * Spec 2026-11-19 §3: archived accounts with their Archived User licence, and Vault Former Employee seats. Inventory only:
 * no finding, no proposal. Nothing to list renders nothing, never a claim that there are none.
 */
import { Box, Card, Stack, Typography } from "@mui/material";
import type { InventoryAccountDto } from "../api/types";

function List({ title, rows }: { title: string; rows: InventoryAccountDto[] }) {
  if (rows.length === 0) return null;
  return (
    <Box component="section" aria-label={title}>
      <Typography component="h3" variant="subtitle1" sx={{ fontWeight: 600, mb: 0.5 }}>
        {title}
      </Typography>
      <Stack component="ul" spacing={0.25} sx={{ m: 0, p: 0, listStyle: "none" }}>
        {rows.map((r) => (
          <Typography component="li" key={`${r.seatId}-${r.skuName}`} variant="body2">
            <span>{r.email}</span> · <span>{r.skuName}</span>
          </Typography>
        ))}
      </Stack>
    </Box>
  );
}

export default function ArchivedAccounts({ archived, vaultFormerEmployees }: { archived: InventoryAccountDto[]; vaultFormerEmployees: InventoryAccountDto[] }) {
  if (archived.length === 0 && vaultFormerEmployees.length === 0) return null;
  return (
    <Card component="section" variant="outlined" aria-labelledby="archived-accounts-title" sx={{ p: { xs: 2, md: 3 }, mt: 2.5 }}>
      <Typography id="archived-accounts-title" variant="h3" component="h2" sx={{ mb: 1.5 }}>
        Archived accounts
      </Typography>
      <Stack spacing={1.5}>
        <List title="On an Archived User licence" rows={archived} />
        <List title="On Vault Former Employee" rows={vaultFormerEmployees} />
      </Stack>
    </Card>
  );
}
```

In `Seats.tsx`, after the `<SeatTable … />` line:

```tsx
          <ArchivedAccounts archived={data.archivedAccounts ?? []} vaultFormerEmployees={data.vaultFormerEmployees ?? []} />
          {data.addOnsRead === false && (
            <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 1.5 }}>
              Add-on licences could not be checked on this scan.
            </Typography>
          )}
          {(data.addOnsUnread ?? []).length > 0 && (
            <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 1.5 }}>
              Could not read on this scan: {(data.addOnsUnread ?? []).join(", ")}.
            </Typography>
          )}
```

(import `ArchivedAccounts` from `./ArchivedAccounts`).

In `SeatTable.tsx`, `SeatRow` receives `page` already through `SeatTable`; pass `addOns={page.addOns?.[seat.seatId] ?? []}` to `SeatRow` (add `addOns: AddOnChipDto[]` to its props), and under the qualifiers in the state cell:

```tsx
        {addOns.length > 0 && (
          <Stack component="span" direction="row" sx={{ mt: 0.5, flexWrap: "wrap", gap: 0.5 }}>
            {addOns.map((a) => (
              <Chip key={a.skuId} label={a.skuName} size="small" variant="outlined" />
            ))}
          </Stack>
        )}
        {addOns.some((a) => a.provenance === "UNPRICED") && (
          <Typography component="span" variant="caption" sx={{ display: "block", color: "text.secondary" }}>
            Set a price in Settings to see what it costs.
          </Typography>
        )}
```

In `useProfileCard.tsx`, after the SKU lines:

```tsx
        {(profile.archived ?? []).map((s) => (
          <Typography component="li" key={`archived-${s.skuId}`}>
            {s.count} archived {s.count === 1 ? "account" : "accounts"} on {s.name}
          </Typography>
        ))}
        {(profile.vaultFormerEmployees ?? 0) > 0 && (
          <Typography component="li">
            {profile.vaultFormerEmployees} {profile.vaultFormerEmployees === 1 ? "seat" : "seats"} on Vault Former Employee
          </Typography>
        )}
```

- [ ] **Step 7: The stub's add-on products**

In `StubDomain.kt`, add:

```kotlin
    /** Spec 2026-11-19 §3: one add-on licence on one account. */
    data class StubAddOn(val product: String, val sku: String, val name: String)

    const val APPSHEET = "101038"
    val APPSHEET_STANDARD = StubAddOn(APPSHEET, "1010380002", "AppSheet Enterprise Standard")
    val VOICE_STARTER = StubAddOn("101033", "1010330003", "Google Voice Starter")
    val VAULT = StubAddOn("Google-Vault", "Google-Vault", "Google Vault")
    val VAULT_FORMER = StubAddOn("Google-Vault", "Google-Vault-Former-Employee", "Google Vault - Former Employee")
    val ARCHIVED_STANDARD = StubAddOn("101034", "1010340002", "Google Workspace Business Standard - Archived User")
    /** Products this domain does not have, answered as Google might (checked live, spec §3): a 400 for one, a 404 for another. */
    const val NOT_READABLE_400 = "101005"
    const val NOT_FOUND_404 = "101040"
    /** Every add-on product the app lists; anything else is refused as unrecognised. */
    val ADD_ON_PRODUCTS = setOf("101034", "Google-Vault", "101033", "101038", "101054", "101005", "101040", "101036", "101039", "101052", "101050", "101043")
```

and to `State`:

```kotlin
        /** (email, product) -> the add-on held. An approved release takes one out; its undo puts it back. */
        val addOns: MutableMap<Pair<String, String>, StubAddOn> = java.util.concurrent.ConcurrentHashMap(mapOf(
            ("dormant1@$DOMAIN" to APPSHEET) to APPSHEET_STANDARD,
            ("bob@$DOMAIN" to APPSHEET) to APPSHEET_STANDARD,
            ("leaver@$DOMAIN" to VOICE_STARTER.product) to VOICE_STARTER,
            ("small@$DOMAIN" to VAULT.product) to VAULT,
            ("nolicence@$DOMAIN" to VAULT_FORMER.product) to VAULT_FORMER,
            ("archived@$DOMAIN" to ARCHIVED_STANDARD.product) to ARCHIVED_STANDARD,
        ))
        /** `POST /__stub/scenario/addon-refused`: Licensing answers 403 for AppSheet. */
        val refusedProducts: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
```

In `GoogleStub.licensing`, the list branch's `when (product)` gains:

```kotlin
                    in StubDomain.ADD_ON_PRODUCTS -> when (product) {
                        StubDomain.NOT_READABLE_400 -> throw Refused(400, errorBody(400, "Invalid productId", "invalid"))
                        StubDomain.NOT_FOUND_404 -> throw Refused(404, errorBody(404, "Not Found", "notFound"))
                        in state.refusedProducts -> throw Refused(403, errorBody(403, "Not Authorized to access this resource/api", "forbidden"))
                        else -> state.addOns.entries.filter { it.key.second == product }.sortedBy { it.key.first }
                            .map { assignment(it.key.first, product, it.value.sku, it.value.name) }
                    }
```

(placed before `else -> unrecognised(...)`). Replace `requireCore` with `requireWritable`, which accepts the core SKU or an add-on product, and make the get/delete/insert branches look up the right map:

```kotlin
    private fun requireWritable(req: Req, product: String, sku: String) {
        val core = product == StubDomain.GOOGLE_APPS && sku == StubDomain.STANDARD_SKU
        if (!core && product !in StubDomain.ADD_ON_PRODUCTS) unrecognised(req, "this domain's writable licences are ${StubDomain.GOOGLE_APPS}/${StubDomain.STANDARD_SKU} and the add-on products")
    }

    private fun held(email: String, product: String, sku: String): Boolean =
        if (product == StubDomain.GOOGLE_APPS) state.coreLicences[email] == sku else state.addOns[email to product]?.sku == sku

    private fun addOnName(product: String, sku: String): String =
        listOf(StubDomain.APPSHEET_STANDARD, StubDomain.VOICE_STARTER, StubDomain.VAULT, StubDomain.VAULT_FORMER, StubDomain.ARCHIVED_STANDARD)
            .firstOrNull { it.product == product && it.sku == sku }?.name ?: sku
```

In the insert branch: `requireWritable(req, product, decode(parts[6]))`; refuse with 412 when `held(email, product, sku)`; then `if (product == StubDomain.GOOGLE_APPS) state.coreLicences[email] = sku else state.addOns[email to product] = StubDomain.StubAddOn(product, sku, addOnName(product, sku))`, and answer `assignment(email, product, sku, if (product == StubDomain.GOOGLE_APPS) StubDomain.STANDARD_NAME else addOnName(product, sku))`. In the get/delete branch: `requireWritable(req, product, sku)`, `val isHeld = held(email, product, sku)`, and on DELETE remove from `coreLicences` or `addOns` by product. Add the control:

```kotlin
            method == "POST" && path == "/__stub/scenario/addon-refused" -> { state.refusedProducts += StubDomain.APPSHEET; state.label += ", AppSheet refused"; mapOf("scenario" to state.label) }
```

and `"addOns" to state.addOns.entries.map { mapOf("email" to it.key.first, "product" to it.key.second, "sku" to it.value.sku) },` in the `/__stub/fixture` answer.

- [ ] **Step 8: Run the tests**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.api.*' && ./gradlew e2eClasses` and `cd frontend && npx vitest run && npm run lint && npm run build`
Expected: PASS.

- [ ] **Step 9: Commit**

```bash
git add backend/src frontend
git commit -m "Add-ons on People and Home: chips, archived inventory, unread products named; the e2e domain gets add-ons

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

# Closing

### Task 14: Privacy, data inventory, feature register and the e2e checklist

**Files:**
- Modify: `docs/DATA-INVENTORY.md`, `docs/legal/privacy-policy.md`, `docs/legal/data-processing-agreement.md`, `docs/FEATURES.md`, `docs/E2E.md`
- Modify: `docs/decisions/2026-11-19-licence-signals-rulings.md` (the build rulings recorded during Tasks 1 to 13)
- Test: `backend/src/test/kotlin/com/licencereclaim/legal/*` (`LegalPagesApiTest` must pass)

**Interfaces:**
- Consumes: everything above; the stub scenarios `reject-mail-app-keys`, `accept-mail-app-keys`, `addon-refused` (Tasks 5, 13).

- [ ] **Step 1: The data inventory**

In `docs/DATA-INVENTORY.md` §1, the `admin.reports.usage.readonly` row: after "when each person last signed in and last used Gmail and Drive," insert "when each person last read mail in a mail app over IMAP or POP, or in Gmail on the web (three timestamps, no content and no client name; spec 2026-11-19 §1)," . The `admin.directory.user.readonly` row's description (or, if the table has none, the `seat` row in §2): add "whether Google says the account ever completed a first sign-in (`agreedToTerms`) and whether it must change its password at next sign-in (`changePasswordAtNextLogin`)". The `apps.licensing` row: "Which licence (SKU) each user holds" → "Which licence (SKU) each user holds, for the Workspace editions, the Gemini add-ons and the other add-on products (Archived User, Vault, Voice, AppSheet, Cloud Identity Premium, Chrome Enterprise Premium, Meet Global Dialing, Assured Controls, Chat Interoperability, Colab, Additional Storage)".

§2: the `seat` row gains "whether Google says nobody ever completed a first sign-in, and whether the password must change at next sign-in (V41)"; the `dormancy_verdict` row gains "and the same two booleans as that scan's roster read them (V41)"; `scan_job`'s description (if listed) gains "whether the scan read the mail-app signals, and whether that changed from the scan before (V40)". Add two rows after `ai_seat`:

```markdown
| `addon_scan` (V42) | None: per scan, whether the add-on read ran and which products it could not read | Unknown is never "none" (spec 2026-11-19 §3). Deleted with its scan, and with the tenant on disconnect |
| `addon_licence` (V42) | Per user and scan: **which add-on licence they hold** (product, SKU, Google's name) and its price with provenance | The add-on view, `ADDON_ON_IDLE_SEAT`, an approved release of an add-on. Deleted with its scan, its seat, and the tenant on disconnect |
```

`scan_evidence`'s row: "licence assignments (user email, product, SKU)" now covers the add-on products too; add "the add-on products' listings" to its list. §3's first retention row: add `addon_scan`, `addon_licence` to the list of what a scan stored. `agent_finding`'s row: add "an add-on on an idle, suspended or archived seat (its product, the account's state), and whether nobody ever signed in to a dormant account (`neverSignedIn`, `firstPasswordNeverSet`)" to the kind-specific facts.

- [ ] **Step 2: The privacy policy and the DPA**

`docs/legal/privacy-policy.md` line ~55 (`admin.directory.user.readonly`): after "and whether it is an administrator or a super administrator" add ", and whether the account has ever completed a first sign-in and must change its password at the next one". Line ~56 (`admin.reports.usage.readonly`): after "when each person last used Gmail and Drive" add ", and when they last read mail in a mail app (IMAP or POP) or in Gmail on the web". The `apps.licensing` row: add "including add-on licences such as Vault, Voice, AppSheet and Archived User".

`docs/legal/data-processing-agreement.md` line ~138, Annex 1: "Users: licence (SKU) held; per-app last-activity timestamps and activity counts (Gmail, Drive, Chat, sign-in)" → "Users: licences (SKUs) held, add-on licences included; per-app last-activity timestamps and activity counts (Gmail, including mail apps over IMAP/POP and Gmail on the web, Drive, Chat, sign-in); whether a first sign-in was ever completed and whether a password change is due". Same retention as the data they sit beside; no new sub-processor. Do not change any page's status line: these are final pages and `LegalPagesApiTest` fails on a draft marker.

- [ ] **Step 3: The feature register**

In `docs/FEATURES.md` (numbers are stable, never renumber): under Batch 1 task 3 ("Dormancy engine"), add to its "Delivers" cell: "; mail read in a mail app (IMAP/POP) or on the web counts as use, probed first and dropped for a scan if Google refuses the names (2026-11-19)". Under Batch 4 feature 17's section, add a bullet: "**Never signed in (2026-11-19):** a dormant or never-used seat Google marks as never claimed (`agreedToTerms` false, no use) says so; People has a Never signed in tag and filter. A supporting fact, never a verdict." Under feature 1's section, add a bullet: "**Every other licence product (2026-11-19):** Archived User, Vault, Voice, AppSheet and eight more are read per product; `ADDON_ON_IDLE_SEAT` flags one on a dormant, suspended or archived seat (not in the idle figure), with an approved release or a review; archived accounts are listed on People and Home."

- [ ] **Step 4: The e2e harness doc**

In `docs/E2E.md`, the fixture table: change `carol@`'s row to "Active only by IMAP (no web Gmail, writes nothing); Directory last login 100 days old | Mail-app use counts: ACTIVE and 'not signed in recently'; with `scenario/reject-mail-app-keys`, DORMANT"; add `dave@`'s note "IMAP answered with Google's 'never'"; `alice@`'s storage; and three rows:

```markdown
| `ghost@` | 14 | Licensed, created 1000 days ago, never signed in, first password never set | `DORMANT_SEAT` with "Nobody has ever signed in to this account …, and its first password was never set." on its release |
| `newhire@` | 15 | Licensed, created 10 days ago, never signed in | No finding (inside the window); People's Never signed in tag |
```

and an add-ons paragraph: "`dormant1@` and `bob@` hold AppSheet Enterprise Standard (`101038`); `leaver@` Google Voice Starter; `small@` Google Vault; `nolicence@` Vault Former Employee; `archived@` an Archived User licence. Licensing answers 400 for `101005` and 404 for `101040` (the products the domain does not have); every other product lists its holders or nothing." Replace the storage sentence with: "The domain uses about 14,868 GB. With 13 seats at 2 TB the pool is 26,624 GB, and after the 5 proposed releases 16,384 GB: tight, so each release carries the storage sentence." Add the scenarios `reject-mail-app-keys`, `accept-mail-app-keys` and `addon-refused` to the Scenario row of the controls table.

Add to "Checklist for each release" a step 9:

```markdown
9. **Licence signals (spec 2026-11-19).**
   - `/__stub/log?contains=timestamp_last_imap`: probes of the three mail-app keys alone with `maxResults=1` before the first
     resolver probe (two: the newest candidate date has not landed in the stub), then the keys in every report request. `carol@` is ACTIVE ("Last used Mail app (IMAP)"), her drawer shows
     the key with "Mail app (IMAP)" beside it and no "could not be read" line.
   - `POST /__stub/scenario/reject-mail-app-keys`, force a rescan: the scan finishes COMPLETE; the log shows the 400 on the probe
     and no report request naming the keys; `carol@` is DORMANT; her drawer says "Mail-app use (IMAP, POP, web) could not be read
     on this scan." Then `accept-mail-app-keys`, rescan: Home's "What changed" says "1 seat now counted as active: reads mail in a
     mail app", not "returned to activity"; History lists her under "Now counted as active"; one more rescan says neither.
   - `ghost@`'s release on `/p/{id}` carries the never-signed-in sentence with the password clause; People's "Never signed in"
     filter lists `ghost@` and `newhire@` and nobody else.
   - `/__stub/log?contains=/product/`: one listing per add-on product (twelve), plus `Google-Apps`, `101047` and `101068`.
     People shows AppSheet on `dormant1@` and `bob@`, an "Archived accounts" section with `archived@` and `nolicence@`, and no
     "could not read" line (400 and 404 are silent). Home's profile says "1 archived account on Google Workspace Business
     Standard - Archived User".
   - Activity: `ADDON_ON_IDLE_SEAT` for `dormant1@` (AppSheet, unpriced), `leaver@` (Voice) and `small@` (Vault); reviews for
     Voice and Vault with their sentences; no finding for `bob@`, `nolicence@` or `archived@`. Set a price for
     AppSheet Enterprise Standard in Settings, force a rescan: a release of it on `dormant1@`; approve it: the log shows the
     Directory read, `GET` and `DELETE` on `/product/101038/sku/1010380002/user/dormant1@e2e.example`; undo: a `POST` puts it
     back in `/__stub/fixture`.
   - `POST /__stub/scenario/addon-refused`, rescan: People says "Could not read on this scan: AppSheet"; the AppSheet finding
     stays open and an open AppSheet release is not withdrawn.
```

- [ ] **Step 5: The build rulings**

Every decision an implementer made in Tasks 1 to 13 that this plan did not state goes under "Decisions made in the build" in `docs/decisions/2026-11-19-licence-signals-rulings.md`, numbered on from 185, in the file's format. If none was made, write "None beyond the planning rulings." under the heading.

- [ ] **Step 6: Check and commit**

Run: `cd backend && ./gradlew test --tests 'com.licencereclaim.legal.*'`
Expected: PASS.

```bash
git add docs
git commit -m "Docs: licence signals in the data inventory, privacy policy, DPA, feature register and e2e checklist [skip ci]

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 15: Final verification

**Files:** none changed unless a check fails (then the fix goes in `src/main`, with a test, and its own commit; never bend the stub unless the stub misread Google).

- [ ] **Step 1: The full backend check, coverage gate included**

Run: `cd backend && ./gradlew check --no-daemon`
Expected: BUILD SUCCESSFUL, JaCoCo verification at or above 80%. Needs Docker running (Testcontainers).

- [ ] **Step 2: The full frontend check, coverage gate included**

Run: `cd frontend && npm ci --no-audit --no-fund && npm run build && npm run lint && npx vitest run --coverage`
Expected: all pass, coverage thresholds met.

- [ ] **Step 3: The end-to-end walk-through (docs/E2E.md)**

Run: `scripts/e2e-server.sh start`, then sign in at `http://localhost:8080/__e2e/login?next=/home` in Chrome or Firefox with the console and network panes open. Walk checklist steps 1 to 9 of `docs/E2E.md` in order (step 9 is this feature). After each scan: `GET http://localhost:8089/__stub/log` has an empty `unrecognised` list, `GET http://localhost:8080/__e2e/status` has an empty `outboundRefused`, and the console has no errors or CSP violations. Rescans need `{"force":true}` (`curl -b jar -X POST localhost:8080/api/v1/scans -H 'Content-Type: application/json' -d '{"force":true}'`). Then `scripts/e2e-server.sh stop`.

- [ ] **Step 4: Record what stayed stubbed**

Write down, for the owner, what the walk-through could not prove (the stub answers as this repo believes Google does): the "still to check" items in "Checked live" below, read from the first live scan's evidence, and the one live add-on release before a customer's.

- [ ] **Step 5: Push the branch**

Only when asked: `git push -u origin licence-signals-2026-11`. The Deploy workflow is a manual dispatch the owner runs.

---

## Checked live (spec "What is checked live", as updated 2026-11-19)

Already checked on 2026-11-19 (APIs Explorer, the owner's admin account, `users/all` on 2026-11-15): the usage report
answered 200 for the four Gmail timestamp keys; Google answered `gmail:last_interaction_time` and `gmail:last_webmail_time`
as `datetimeValue`, so the webmail alias is confirmed; nobody used IMAP or POP, so `gmail:last_imap_time` and
`gmail:last_pop_time` follow the confirmed pattern but are unproven. Google's reference says an invalid parameter is
ignored rather than failing the request; the guard (Tasks 2, 3) stays as insurance.

Still to check, read-only, from the stored evidence of the **first live scan after deploy** (`scan_evidence`):

1. What Licensing answers, for each of the twelve add-on product ids (`Google-Vault` included), for a product the domain
   does not have: 200 with no items, 400 or 404 (ruling 176 reads 400/404 as "not readable", silently).
2. That `agreedToTerms` and `changePasswordAtNextLogin` come back under the widened `fields` mask.
3. Whether AppSheet Core (`1010380001`) is listed on the owner's Business tenant for every user (ruling 177 assumes it is
   bundled; if it is a paid SKU there, revisit the ruling).
4. Whether the probe's answers show IMAP/POP under the documented key or the `last_..._time` form, once anyone on a live
   domain uses a mail app (the mapper reads both).

Before the first add-on release for a customer: one approved release and its undo of an add-on on a test user, confirmed in
the Admin console, as on 2026-11-03 for the Workspace licence (the writer is the same; the product id is not). That is a
live write and needs the owner.

## Self-review

- **Spec coverage.** §1: keys and aliases (Task 1), optional guard and probe (2, 3), recorded on the scan and the drawer's line (3, 5), the figure going down where it was wrong (no code: the verdict changes), "now counted as active" (4), labels and copy with `landing.test.tsx` (1, 5). §2: the two booleans (6), supporting fact with activity winning and the contradiction logged (6, 7), finding details and the sentence (7), People tag and filter including the in-window seat (8), briefing line (7), `changePasswordAtNextLogin` never alone (7). §3: the read per product with isolation and 400/404 meaning (9), `AddOnStage` and its tables (10), no seeded price and the admin override (10), the finding outside `IDLE_KINDS` (11), releasable release through the existing writer and REVIEW with the two sentences (12), archived inventory on Home and People (13), Settings' price list (10), People chips (13). "Checked live" (above). Privacy (14).
- **Placeholders.** None; where a test file's own helper name is not known here, the step names the helper's role and gives the assertion code.
- **Types.** `SignalSelection.dropped`, `ScanJob.optionalSignalsDropped` (`Boolean?`), `mailAppSignalsRead` (snapshot and DTO), `SignInFact`, `AddOnLicenceRecord`, `AddOnScanRecord.unreadProducts`/`notReadableProducts`, `FindingInputs.addOnLicences`/`addOnUnreadProducts`/`signInFacts`, `ProposalText.addOnRelease`/`addOnReview`/`neverSignedIn` are named the same in every task.
