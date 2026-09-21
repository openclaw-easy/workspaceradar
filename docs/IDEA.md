# Idea 2: Google Workspace Licence Reclamation
**Priority: #2 — fastest to ship, zero remaining scoping work**

## One-line pitch
A self-serve Google Workspace Marketplace app that identifies genuinely inactive licences (based on Reports API activity, not just last-login) and shows admins the exact euro savings from removing them — install and see the number immediately, no sales call.

## Problem
Industry-wide, **more than 50% of Google Workspace licences sit unused**, averaging roughly **$220,000/year wasted per company** (Zylo data, corroborated independently). The native Admin console has no advanced filtering/sorting for stale accounts, which is exactly why third-party tools exist to fill the gap.

## Target customer
SMB Google Workspace admins/IT owners who want a fast, self-serve answer to "how much am I wasting on unused seats" — explicitly not the enterprise buyer who needs a sales call (see standing constraint below).

## Market size & demand evidence
- >50% licence waste, ~$220K/year average per company — real, well-documented pain
- Marketplace seat-install counts (caveat: seat installs ≠ customer/domain count — only the developer sees actual domain installs via the Marketplace SDK Analytics tab):
  - GAT+ — 10M+ seats, 4.9/5, established full suite
  - Inactive User Inventory (New Visions Cloudlab) — 1.02M+ seats, free, 10+ years old
  - Workspace Audit (AppsEDU) — 20K+ seats, 33 ratings/30 reviews, listing ~7 months old as of research — implies only a few hundred customer domains in 7 months for a competent single-purpose app, a useful calibration point for realistic year-one scale
- Direct competitor Reach Seats: ~3,500 monthly visitors, up ~60% month-over-month (SimilarWeb) — confirms real, growing search demand for this exact problem

## Competitive landscape
**Full admin platforms (crowded):** Patronum, Florbs, gPanel (Promevo — 4.4/5 from 60 G2 reviews, G2 Leader in Google Workspace Administration), CloudM, GAT Labs, Zenphi, BetterCloud (enterprise, no public pricing — "Contact Us" only), Torii.

**Narrower Marketplace-listed competitors:**
- **Workspace Audit (AppsEDU)** — explicitly targets "Zombie Accounts" (inactive >90 days) with a compliance score, daily config timeline, PDF/CSV export. Critical gap found: its listed OAuth permissions cover only Cloud Identity policies, org units, groups, and basic profile — **no Admin SDK reports/usage scope and no licensing scope**. Despite marketing "save on license costs," it appears structurally unable to actually price licences. This is the clearest open wedge.
- **Inactive User Inventory** — 1.02M+ seats, free, configurable threshold, per-OU scan, but no cost/savings framing.

**Standalone (not in Marketplace):**
- **Reach Seats** (reachseats.com) — the closest direct competitor, essentially the same product already shipped: OAuth connection, checks last-login against every licensed account every 24 hours, flags 30+ days inactive, shows monthly cost per flagged seat, 7-day free trial with no credit card, published pricing, self-serve. Also covers Microsoft 365, GitHub, Slack, Zoom, Jira in one dashboard. Appears early-stage (blog from May 2026, still has a "Coming Soon" page in places) — a young competitor, not entrenched.
  - **Key technical weakness:** keys purely on last-login rather than actual Reports API activity — exactly the complaint G2 reviewers make about Torii ("improved accuracy in license utilization and last-used data")
  - **Not listed in the Google Workspace Marketplace** — that specific channel remains unoccupied by this closest competitor
  - Actively runs the same SEO play this product would need (posts on Workspace licence audits, unused M365/Slack/GitHub licences, SaaS licence audit checklists) — a real channel risk to weigh

## Premise & channel risks (important — read before building)
1. **Contract-lock risk:** on a Google Workspace Annual/Commitment Plan, licences typically can't be reduced or downgraded until contract renewal — the "save €X now" pitch only converts cleanly at renewal time or for Flexible Plan customers. Business plans also cap at 300 users; Jan 2025 Gemini bundling raised per-seat prices ~$2.
2. **SEO channel risk:** Patronum already owns relevant SERP real estate, including a "BetterCloud Alternatives for Google Workspace: 6 Tools Compared (2026)" roundup and storage-reclamation guides.
3. **Objection preview:** a real Marketplace review on a similar app (Drive Permissions Auditor) reads "you don't actually need this app, use the Admin console" — expect and address this directly in onboarding/marketing copy.

## Technical specification
**Status: already fully scoped** from prior work — no new research needed to start building.
- PostgreSQL schema (drafted)
- OAuth/Kotlin controller (drafted)
- Tenant provisioning (drafted)
- Marketplace listing copy (drafted)
- Security page (drafted)

### Google OAuth verification (critical cost-control detail)
Google splits OAuth scopes into two tiers:
- **Sensitive scopes** — free review, ~10 days, requires a demo video matching the consent screen
- **Restricted scopes** (Gmail/Drive/Calendar content) — requires an annual CASA security assessment by a Google-empanelled assessor, **$500–$4,500**, including a DAST scan and a Security Assessment Questionnaire

**Design decision that keeps upfront cost at zero:** Admin SDK Directory/Reports and Enterprise License Manager scopes are *not* Gmail/Drive content scopes — staying on these avoids the restricted-scope tier entirely, matching the no-upfront-spend constraint.

### Core product principle
**Zero-friction onboarding:** install → see the euro savings number immediately. No email capture, no credit card, no sales call — this is a hard product principle, not just a growth tactic.

### Differentiation angle
Join actual dormancy signal (Reports API activity, not last-login) directly to the SKU cost per seat — a combination none of the current competitors fully deliver (Reach Seats has the cost framing but the weaker signal; AppsEDU has activity signals but no licensing scope).

## Pricing / revenue ceiling
**Realistic year-one estimate: ~€1,500–3,000 MRR** across both channels (Marketplace + direct SEO). This is a known, already-discussed constraint — flagged once before as "not profitable enough" relative to a €3K/month target, but re-weighted upward in priority now purely on time-to-ship, since all scoping work is already done.

## Standing constraints (apply to this product specifically)
- Self-serve only: install and try immediately, no demo booking, no sales call
- No social-network distribution — SEO/GEO plus Marketplace listing only
- No upfront legal spend before the first customer

## Open questions / next steps
- Decide whether to launch on Flexible-Plan-only customers first (avoids the contract-lock premise risk) or accept slower initial conversion by targeting all plan types
- Draft objection-handling copy addressing the "just use the Admin console" pushback directly
- Given the spec is complete, this could realistically ship fastest of all four ideas — good candidate to run in parallel with the DATEV bridge build
