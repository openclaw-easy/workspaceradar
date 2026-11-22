# WorkspaceRadar (Google Workspace licence reclamation) — Implementation Reference

> **Product name: WorkspaceRadar** (decided 2026-10-05; domain `workspaceradar.com`, registered). The
> repo, the Kotlin packages (`com.licencereclaim`) and the AWS stack names keep the old working
> name on purpose: no user sees them, and renaming them would be risk for nothing.

> **Status: V1 BUILT and hardened, on `master`.** Backend + frontend + schema exist and are
> tested, with coverage gates at 80% enforced by both builds — see
> [docs/STATUS.md](docs/STATUS.md) §0 for current counts rather than trusting a number here.
> Deployment code for AWS `eu-west-1` (`Dockerfile`, `infra/aws/`) and CI/CD (`.github/`) are
> on `master`. CI passed on GitHub on 2026-10-01. The AWS account exists (`123456789012`, shared
> with other products). **Live since 2026-10-05 at https://workspaceradar.com**, on one Lightsail
> instance in eu-west-1 (`infra/lightsail/`, ~€15/month with the domains). The ECS/RDS stack in `infra/aws/`
> was deleted the same day for cost, and is kept only as a template for later. Domain registered 2026-10-05: `workspaceradar.com`, plus
> `workspace-radar.com` to redirect to it (see `docs/SEO-KEYWORDS.md`). The legal pages and Impressum are final since 2026-10-05 (every placeholder filled, conservative defaults; not lawyer-reviewed, `docs/legal/README.md`). **First live Google OAuth round trip: 2026-10-05**, on the owner's own Workspace domain
> (connect, directory, licensing and Reports all reached; the scan then stopped correctly on "no usage data",
> since the domain was one day old). A live scan has since finished (seen 2026-11-02, partial, one active seat; no dormant seat measured live). **Google's data-access verification is approved for the four sensitive scopes the app requests at connect (seen 2026-11-05)** ([docs/OAUTH-VERIFICATION.md](docs/OAUTH-VERIFICATION.md)). List prices are seeded for only three SKUs in EUR, at Google's
> annual-commitment and Flexible rates (Flexible read off Google's page and seeded 2026-10-10, §9).
> ⚠️ An earlier version of this file claimed the schema, OAuth controller, tenant provisioning,
> listing copy and security page were "drafted in prior work" — **they never existed** and were
> designed fresh in [the V1 spec](docs/superpowers/specs/2026-09-21-licence-reclamation-design.md).
> Do not go looking for them. This file is the contract; the spec is the technical design;
> [docs/STATUS.md](docs/STATUS.md) is where to pick up work; [docs/IDEA.md](docs/IDEA.md) is the
> research record.
>
> **Agent steps 1 and 2 built (2026-10-28, 2026-10-31), behind `AGENT_ENABLED` and `AGENT_ACTIONS_ENABLED`, both on in production since 2026-10-31; steps 3–4 pending (spec §11).** The
> product is reshaped around an agent ([agent spec](docs/superpowers/specs/2026-10-28-workspace-agent-design.md)):
> findings, proposals (executable once an admin approves one, when actions are on), routines, the weekly briefing email (Amazon
> SES; Bedrock may reword it (AI off in production: every email is the template)), Home, Activity and the agent's Settings, and sessions in Postgres.
> `AGENT_ENABLED=false` by default in the code: off, no agent feature runs; either way the navigation is renamed (Home,
> People, Activity) and the change-digest email no longer exists. **In production both flags are on
> since 2026-10-31** (agent "Radar", sender `radar@workspaceradar.com`, SES out of the sandbox; the
> write scope's incremental grant was made live on the owner's tenant), and the **first live Google write ran on
> 2026-11-03** (a release and its undo on a test user, confirmed in the Admin console; automatic licensing must be off, ruling 92); see [docs/STATUS.md](docs/STATUS.md) §0–§1. The change digest email was deleted on 2026-10-28;
> the agent's `CHANGES` routine replaces it. Step 2 (approved actions) is built, merged and deployed
> (`AGENT_ACTIONS_ENABLED`, also `false` by default in the code); step 3 (email replies) and step 4 (conversation) are not built:
> **the only Google writes live in `google/write/` (release, re-assign, set suspended, and, since 2026-11-21 behind
> `DATA_TRANSFER_ENABLED`, a data transfer of a suspended leaver's files), each run only
> for an approved proposal by `ActionExecutor`, recorded in `action_evidence`; `ArchitectureTest`
> allow-lists exactly those four.** Rulings: [step 1](docs/decisions/2026-10-28-agent-step1-rulings.md),
> [step 2](docs/decisions/2026-10-31-agent-step2-rulings.md).
>
> **2026-11-20:** settings audit and admin roles built on branch `settings-audit-2026-11`, merged and deployed 2026-11-20 (V44+V45; off in production, the preview list empty), behind
> `SECURITY_READS_ENABLED` (default `false`): three new **read-only** scopes (`cloud-identity.policies.readonly`,
> `admin.directory.orgunit.readonly`, `admin.directory.rolemanagement.readonly`; none on Google's restricted list, the console's
> "sensitive" label is checked when the owner adds them), asked incrementally from Security, never at
> connect, not yet verified by Google ([docs/OAUTH-VERIFICATION.md](docs/OAUTH-VERIFICATION.md), "Third submission"). No new
> Google write: still the three in `google/write/` then; the fourth is the data transfer below. The archive action was dropped (ruling 513).
>
> **2026-11-22: wave 2 merged and deployed.** Google's alerts, the groups audit, phones and tablets and data transfers (below) are
> merged to `master` at 2918125e and **deployed 2026-11-22** (V51 to V54). In production **all four flags are off**, and the owner's
> tenant is in each preview list (`*_PREVIEW_CUSTOMER_IDS`, the instance's `.env` only), so only the owner's domain sees them.
> **Their five new scopes are not on Google's consent screen yet:** each grant fails at Google with `invalid_scope` until the owner
> adds them after the Product Hunt launch on 24 Nov ([docs/OAUTH-VERIFICATION.md](docs/OAUTH-VERIFICATION.md), "Fourth
> submission"; the Alert Center API and the Groups Settings API are already enabled in the Cloud project). The final review's fixes
> are on branch `wave2-fixes-2026-11` (not merged, not deployed).
>
> **2026-11-21:** Google's alerts (research item #18) built on branch `alert-center-2026-11`, behind `ALERT_CENTER_ENABLED`
> (default `false`) and `ALERT_CENTER_PREVIEW_CUSTOMER_IDS`: Security's "Google's alerts" and a counts-only briefing line, from
> `alerts.list` only, under one new sensitive scope `apps.alerts` (Google calls it "see and delete"; Radar only lists, and
> `ArchitectureTest` fails on any other Alert Center call), asked from Security, never at connect, not yet verified by Google
> ([spec](docs/superpowers/specs/2026-11-21-alert-center-design.md), [rulings 900–939](docs/decisions/2026-11-21-alert-center-rulings.md)).
> Merged and deployed 2026-11-22, off (above).
>
> **2026-11-21:** the groups audit (research item #20) built on branch `groups-audit-2026-11`, behind `GROUPS_AUDIT_ENABLED`
> (default `false`) and `GROUPS_AUDIT_PREVIEW_CUSTOMER_IDS`: groups open to the internet, with outside members or owned only by
> leavers, three REVIEW findings, under two new sensitive scopes `admin.directory.group.readonly` and `apps.groups.settings`
> (Google's "view and manage"; Radar only reads, enforced by `ArchitectureTest`), asked from Security, never at connect, not yet
> verified by Google; no member address kept ([spec](docs/superpowers/specs/2026-11-21-groups-audit-design.md),
> [rulings 950–999, 1150–1151](docs/decisions/2026-11-21-groups-audit-rulings.md)). Merged and deployed 2026-11-22, off (above).
>
> **2026-11-21:** phones and tablets (research item #22) built on branch `mobile-devices-2026-11`, behind
> `MOBILE_DEVICES_ENABLED` (default `false`) and `MOBILE_DEVICES_PREVIEW_CUSTOMER_IDS`: Security's "Phones and tablets", People's
> device count and two REVIEW findings (a leaver's device, a compromised device), from `mobiledevices.list` only, under one new
> read-only scope `admin.directory.device.mobile.readonly`, asked from Security, never at connect, not yet verified by Google; no
> device identifier kept, and Radar never wipes, blocks or approves a device
> ([spec](docs/superpowers/specs/2026-11-21-mobile-devices-design.md), [rulings 1000–1041](docs/decisions/2026-11-21-mobile-devices-rulings.md)).
> Merged and deployed 2026-11-22, off (above).
>
> **2026-11-21:** data transfers (research item #19) built on branch `data-transfer-2026-11`, behind
> `DATA_TRANSFER_ENABLED` (default `false`) and `AGENT_ACTIONS_ENABLED`: from the leaver checklist, the admin chooses a colleague
> and approves moving a suspended leaver's Drive files (and, if ticked, future calendar events) to them; **the fourth Google
> write** (`transfers.insert`), which cannot be undone, under one new sensitive scope `admin.datatransfer`, asked at the first
> approval, never at connect, not yet verified by Google
> ([spec](docs/superpowers/specs/2026-11-21-data-transfer-design.md), [rulings 1050–1110](docs/decisions/2026-11-21-data-transfer-rulings.md)).
> Merged and deployed 2026-11-22, off (above); it has never run live.
>
> **2026-11-10:** the Marketplace listing is approved and live (https://workspace.google.com/marketplace/app/workspaceradar/914438602226); the reviewer account is deleted and Demo User's licence released. The site links the listing (sameAs, `llms.txt`, a landing-page link).
>
> **2026-11-07:** step 3a built (briefing on at upgrade, what I did, quiet week, approve from the email by a signed confirm page, the domain profile on Home); 3b (replies by email) designed, not built.
>
> **2026-11-05:** every change is verified end to end with `scripts/e2e-server.sh` before a deploy ([docs/E2E.md](docs/E2E.md)), owner's rule.
>
> **2026-11-03:** Google asked for a new verification video, resubmitted the same evening, **approved by 2026-11-05**; `admin.directory.user` was split out of that review and is not verified, so
> **suspensions are off** (`AGENT_SUSPENSIONS_ENABLED`, default `false`, ruling 91) until a separate review of that scope; dropped for now by the owner on 2026-11-05
> ([docs/OAUTH-VERIFICATION.md](docs/OAUTH-VERIFICATION.md), "Second submission"). Text above that mentions suspending describes the feature as built.
>
> Priority #2 — ranked here purely on **time-to-ship**, not on revenue ceiling.

---

## 1. What this is

A self-serve **Google Workspace Marketplace** app: **an AI agent for the Google Workspace admin.**
It watches the domain (a scan after connect, then weekly rescans), briefs the admin by email,
proposes actions with their euro effect, and acts only on the admin's explicit approval of that
specific change. It started as a reporting tool that finds genuinely inactive licences and shows
the **exact euro savings** from removing them; that number is still the first thing an admin sees,
free, and it is still what the agent is built on. Reshaped 2026-10-28
([agent spec](docs/superpowers/specs/2026-10-28-workspace-agent-design.md)); the earlier
[V1 spec](docs/superpowers/specs/2026-09-21-licence-reclamation-design.md) still describes the
engines and schema underneath.

- **The differentiator, in one line:** join *actual dormancy signal* (Admin SDK **Reports API activity**,
  not last-login) to the **SKU cost per seat**. No current competitor does both. The agent does not
  replace this wedge; it is how the wedge reaches the admin every week instead of once.
- **Code computes, code decides, the model explains.** Every figure, finding and proposal comes
  from deterministic code (`agent/`); a model (Bedrock, when `AI_ENABLED`) only rewords the
  briefing's headline and lead sentences, under a validator, and can execute nothing.
- **What it does today (steps 1 and 2):** findings and proposals, the weekly briefing and the sample
  briefing, Home and Activity. With `AGENT_ACTIONS_ENABLED`, a paying admin approves a proposal (or
  "approve all" over a listed set) and the app releases the licence or suspends the user (suspensions off in production, ruling 91), after a
  fresh read of the seat, with Google's request and response kept verbatim; each action can be
  undone. The write scope is requested only at that moment. With the flag off, approving is
  refused and the app changes nothing.
- **Buyer:** SMB Google Workspace admin / IT owner who wants a number in the next five minutes.
- **NOT the buyer:** the enterprise who needs a sales call.

---

## 2. Tech stack

| Layer | Technology |
|---|---|
| Backend | Kotlin + Spring Boot |
| DB | PostgreSQL — schema lives in `backend/src/main/resources/db/migration` (Flyway) |
| Frontend | React + TypeScript + **MUI v9** (Emotion); one typed theme in `frontend/src/theme.ts`, light and dark by the system setting (`AppTheme.tsx`), fonts self-hosted |
| Google APIs | Admin SDK **Directory** + **Reports**, **Enterprise License Manager**; behind their flags and optional scopes: Admin SDK **Data Transfer** (the fourth write), **Alert Center**, **Groups Settings** and Directory's groups and mobile devices (2026-11-21), **Cloud Identity** policies (settings audit) |
| Hosting | **AWS `eu-west-1` (Ireland)**, the same region as Bedrock (decided 2026-09-27). **Live on one Amazon Lightsail instance** (app + Postgres 16 + Caddy via Docker Compose, data on an encrypted attached disk; `infra/lightsail/`) since 2026-10-05, chosen for cost. The ECS Fargate + RDS + ALB CloudFormation stack in `infra/aws/` was deployed and deleted the same day; kept for a future scale-up |
| AI / LLM | **AWS Bedrock**, Claude Opus 5 (`anthropic.claude-opus-5`) on the `bedrock-mantle` endpoint, in-region in `eu-west-1`; AWS stays the only sub-processor (decided 2026-09-27; see the AI insights spec) |
| Agent | `agent/` package (findings, proposals, routines, the briefing), spec `docs/superpowers/specs/2026-10-28-workspace-agent-design.md`; email by **Amazon SES** in `eu-west-1`; off unless `AGENT_ENABLED=true`. Actions: `google/write/` (the only mutating Google calls) and `agent/ActionExecutor`, off unless `AGENT_ACTIONS_ENABLED=true` |

---

## 3. The scope decision that keeps upfront cost at zero

Google splits OAuth scopes in two:

- **Sensitive scopes** — free review, ~10 days, needs a demo video matching the consent screen.
- **Restricted scopes** (Gmail/Drive/Calendar *content*) — annual **CASA assessment, $500–$4,500**,
  DAST scan + Security Assessment Questionnaire.

⚠️ **Admin SDK Directory/Reports and Enterprise License Manager are NOT content scopes.** Staying on
them keeps us entirely out of the restricted tier and therefore at **zero upfront spend**.
**Adding any Gmail/Drive/Calendar content scope is a budget decision, not a technical one — never do it
without asking first.**

---

## 4. Core product principle

**Zero-friction onboarding: install → see the euro savings number immediately.**
No email capture. No credit card. No sales call. This is a hard product principle, not a growth tactic —
it is the whole wedge against the incumbents, who all gate the number behind something.

---

## 5. Competitive landscape (why the wedge exists)

> **Re-verified 2026-09-23** against live listings and sites. The wedge still holds, but two
> things changed and one of them is a risk that was not on this list before.

**The wedge, stated precisely.** No competitor found joins *Reports API activity* to *per-SKU
cost*. But the two halves are not equally unoccupied, and the old framing blurred that:

- **Cost-per-seat is NOT differentiating.** Reach Seats already shows a monthly cost per flagged
  seat. Anyone claiming "we show you the money" is claiming something already on the market.
- **Activity-based dormancy IS.** Every product checked decides inactivity from `lastLoginTime`.
  That is the whole differentiator, and it is CLAUDE.md Rule 2 — cut it and nothing is left.

**Not for publication (2026-11-05):** SysCloud's help pages describe inactive users judged from login and app usage, with potential savings. That puts "no competitor joins activity to cost" in doubt, though it is not shown to use Reports data per SKU. Do not publish that claim, in the Marketplace listing or anywhere else.

### Direct and near-direct

- **Workspace Audit (AppsEDU)** — *claim re-verified, still true.* Its listed OAuth permissions
  are exactly: Cloud Identity policies, org units, groups, primary email, personal info.
  **No Admin SDK Reports scope, no licensing scope** — structurally unable to price a licence or
  see real usage. It also positions as a *security* audit (100+ settings, shadow IT, a compliance
  score), with "Zombie Accounts >90 days" one feature among many, not the product.
- **G License Manager** — **NEW to this list, and the one to watch.** A free Sheets add-on with
  **1M+ installs**. It holds the licensing scope (`View and manage Google Workspace licenses`)
  *and* a provisioning write scope, and already ships a "cost saving opportunities" module. What
  it does not have: **no Reports API scope** (its inactivity signal is "hasn't logged in") and
  **no currency figure anywhere**.
  → **The risk this creates:** it is one scope and one price table away from closing our wedge,
  and it starts with distribution we do not have. Our defensible ground is the activity join and
  the evidence trail (Rule 9), not the existence of a savings number.
  → **Scope contrast, corrected 2026-09-24. The first version of this line overstated it.**
  It said G License Manager holds *write* scopes and we are read-only. Half of that was wrong.
  `apps.licensing` is the **only** licensing scope Google offers, and Google documents it as
  "read/write". **We hold the same one**, so our consent screen also says *"View and manage
  Google Workspace licenses."* The real differences are narrower but true: its directory scope
  is **write** (provisioning users) and ours is `admin.directory.user.readonly`; and our code
  never calls a mutating Google endpoint except the four in `google/write/`, run only for an
  approved proposal, which `ArchitectureTest` enforces at build time. So
  "read-only until you approve" is a claim about **what we do**, not about the permission Google shows. The
  Connect screen now says so before the admin reaches Google's screen, so the first thing they
  read from Google doesn't contradict us.
- **Inactive User Inventory** — unchanged: threshold + per-OU scan, **no cost framing**.
- **Reach Seats** (reachseats.com) — *confirmed:* OAuth, 24h scan, 30-day inactivity flag,
  **monthly cost per flagged seat**, keyed on **last-login only**. Still not in the Marketplace.
  Its SEO operation has broadened beyond Workspace (e.g. unused GitHub seats), so treat it as a
  content competitor across SaaS licence waste generally, not just our niche.
- **Terrier** (terrierops.com) — new but **adjacent, not direct**: matches Workspace
  suspension/inactivity against *corporate card transactions* to find third-party SaaS still
  billing for departed staff. Early-access, not self-serve, not on the Marketplace. Different
  problem (external SaaS spend), overlapping vocabulary.

### Different category, confirmed crowded

Full admin / SaaS-management platforms — Patronum, Florbs, gPanel, CloudM, GAT Labs, BetterCloud,
Torii, Zylo, CloudEagle, NinjaOne, CloudFuze. All publish "reclaim unused Google licences"
content. We are not competing on suite breadth; they are a **SEO** competitor set more than a
product one.

**Calibration point, updated.** Workspace Audit was ~20K seats / 33 ratings in ~7 months at the
2026-09-21 check; it is now **35,000+ seats and still 33 ratings**. Seats grew ~75%, reviews did
not move at all. Read that as a warning about the metric, not as encouragement: Marketplace seat
counts are not customers and not engagement, and only the developer sees domain installs
(Marketplace SDK → Analytics).

---

## 6. Risks to design around (read before building)

1. **Contract lock.** On a Workspace Annual/Commitment Plan, licences usually cannot be reduced until
   renewal. The "save €X now" pitch only converts cleanly at renewal or on Flexible Plan.
   → The UI must never promise savings that the customer's plan cannot realise this month.
   Business plans cap at 300 users; Jan 2025 Gemini bundling raised per-seat prices ~$2.
2. **SEO channel.** Patronum already owns relevant SERP real estate (BetterCloud-alternatives roundups,
   storage-reclamation guides).
3. **"Just use the Admin console."** A real Marketplace review on a comparable app says exactly this.
   Address it head-on in onboarding and landing copy — the answer is that the console has no advanced
   filtering/sorting for stale accounts and no cost join.

---

## 7. Revenue expectation (stated, so nobody re-discovers it)

**Realistic year one: ~€1,500–3,000 MRR** across Marketplace + direct SEO. This is below the €3K/month
target on its own and is a known, accepted constraint — the reason this is #2 is that the spec is done
and it ships fastest. It is a good candidate to run **in parallel** with the DATEV bridge, not instead of it.

---

## 8. Rules

1. **Never add a restricted (content) OAuth scope** without an explicit decision — §3.
2. **Dormancy = Reports API activity, not last-login.** The whole differentiator dies if this is cut
   for convenience.
3. **The savings number is a real number.** Price per **resolved SKU** — never a flat assumed
   per-seat rate. ⚠️ Amended 2026-09-21: the Enterprise License Manager returns SKU *identity*
   only, **no price**, and the Reseller API that does carry price is closed to direct customers.
   So the SKU-per-seat and the dormancy verdict are measured from the APIs, while the price comes
   from a maintained list-price table plus an optional admin override. Every figure carries a
   provenance tag — `MEASURED` / `LIST_PRICE_ESTIMATE` / `ADMIN_DECLARED` — which is what keeps
   Rule 9 satisfiable. See spec §2.1 and §9.
4. **Zero-friction onboarding is a rule, not a preference** — §4.
5. **Self-serve only.** No demo booking, no sales call.
6. **SEO/GEO + Marketplace distribution only.** No social-network distribution. *Relaxed by the owner on
   2026-11-17 for one **Product Hunt** launch (the owner's maker account, replies under their own name).
   Still no posts on LinkedIn or other social networks without asking.*
7. **No upfront legal spend before the first customer.**
8. **We change nothing without the admin's explicit approval of that specific change, and every
   change is traceable to the approval and to Google's response.** Removing a licence is never the
   default and never automatic. *(Rewritten 2026-10-28 for the agent, spec §4.7. It replaces "We
   read; we do not delete". Step 1 had no Google write, so its copy said "today the app only
   reads"; step 2 (2026-10-31) shipped the writes behind their approvals, and the copy now states
   the approval promise, true with actions off and on.)*
9. **Evidence before claims** — a savings figure shown in a demo must be traceable to the API responses
   that produced it.

---

## 9. Open questions

- ~~Launch on Flexible-Plan customers only first, or accept slower conversion across all plan types?~~
  **Answered 2026-09-21:** all plan types. `tenant.plan_type` is modelled and admin-declared (no API
  exposes it), and the UI shows *realisable now* vs *realisable at renewal* separately rather than
  narrowing the market. See spec §9.
- **Closed 2026-09-24:** the "just use the Admin console" objection copy ships on the **Connect
  screen** *and* as crawlable static HTML in `frontend/index.html`, which a crawler that runs no
  JavaScript now reads as the product's homepage (it previously saw an empty `<div>`).
  `src/landing.test.tsx` fails if the two copies differ by a word. Not built: a separate marketing
  site or SEO content. That is a distribution project, not a missing page.
- **Closed 2026-10-05:** the three URLs Google requires for any Marketplace listing (**Terms of
  service**, **Privacy policy**, **Support**) are served by the app, plus the DPA and a German
  Impressum, all final but not lawyer-reviewed. The defaults chosen are listed in
  `docs/legal/README.md`; operator details are in `docs/legal/operator.properties` (the business
  starts as a sole trader). The privacy policy's facts come from `docs/DATA-INVENTORY.md`.
- **Narrowed 2026-09-23, not closed:** `sku_price` is seeded by `ListPriceSeeder` from
  `backend/src/main/resources/pricing/google-workspace-list-prices.csv` — Google's published
  standard **annual-commitment EUR** rates for Business Starter/Standard/Plus, each row traceable
  to its source page, plan and confirmation date. Current published prices already include the
  Jan 2025 Gemini bundling. **Corrected 2026-10-02:** these were long described as flexible-plan
  rates; re-checking `workspace.google.com/intl/en_ie/pricing.html` showed the Annual toggle on
  and exactly these figures. **Flexible rates added 2026-10-10:** a person read them off the same
  page with the Annual toggle off (8.10 / 16.20 / 25.30, the standard struck-through prices, not
  the time-limited introductory ones) and re-confirmed the annual ones. `sku_price` has a `plan`
  column (V20); a `FLEXIBLE` tenant is priced at the Flexible rows, `ANNUAL_COMMITMENT` and
  `UNKNOWN` at the annual rows (the lower figure, so a saving is never overstated), an admin
  override still wins, and a plan change reprices every kept scan. Every Flexible row needs an
  annual row at the same date whose `source` sorts after it, so a release from before V20 still
  picks the annual rate (the seeder refuses to start otherwise). **Still open:** Enterprise and
  Frontline (Google publishes no per-seat price) and every currency but EUR. Someone commercial
  should check the six numbers against a real invoice before launch.
  **Currency, 2026-09-30:** admins can now declare USD or GBP as their billing currency
  (Settings). No USD/GBP list price is seeded, so those licences show as unpriced until the
  admin enters their own rates; nothing is ever converted.
