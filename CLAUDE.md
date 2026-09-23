# Google Workspace Licence Reclamation — Implementation Reference

> **Status: V1 BUILT, merged to `master` 2026-09-23.** Backend + frontend + schema all exist and
> are tested (285 backend / 156 frontend, coverage gates at 80% enforced by both builds). What is
> *not* done is `sku_price` seed data and a single live Google OAuth round trip — see §9 and
> [docs/STATUS.md](docs/STATUS.md) §0.
> ⚠️ An earlier version of this file claimed the schema, OAuth controller, tenant provisioning,
> listing copy and security page were "drafted in prior work" — **they never existed** and were
> designed fresh in [the V1 spec](docs/superpowers/specs/2026-09-21-licence-reclamation-design.md).
> Do not go looking for them. This file is the contract; the spec is the technical design;
> [docs/STATUS.md](docs/STATUS.md) is where to pick up work; [docs/IDEA.md](docs/IDEA.md) is the
> research record.
> Priority #2 — ranked here purely on **time-to-ship**, not on revenue ceiling.

---

## 1. What this is

A self-serve **Google Workspace Marketplace** app that finds genuinely inactive licences and shows the
admin the **exact euro savings** from removing them.

- **The differentiator, in one line:** join *actual dormancy signal* (Admin SDK **Reports API activity**,
  not last-login) to the **SKU cost per seat**. No current competitor does both.
- **Buyer:** SMB Google Workspace admin / IT owner who wants a number in the next five minutes.
- **NOT the buyer:** the enterprise who needs a sales call.

---

## 2. Tech stack

| Layer | Technology |
|---|---|
| Backend | Kotlin + Spring Boot |
| DB | PostgreSQL — schema lives in `backend/src/main/resources/db/migration` (Flyway) |
| Frontend | React + TypeScript |
| Google APIs | Admin SDK **Directory** + **Reports**, **Enterprise License Manager** |
| Hosting | EU region |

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

- **Workspace Audit (AppsEDU)** — markets "Zombie Accounts" and "save on license costs", but its listed
  OAuth permissions cover only Cloud Identity policies, org units, groups and basic profile:
  **no Admin SDK reports/usage scope and no licensing scope.** It appears structurally unable to price a
  licence. This is the clearest open wedge.
- **Inactive User Inventory** (1.02M+ seats, free, 10+ years old) — configurable threshold, per-OU scan,
  **no cost/savings framing.**
- **Reach Seats** (reachseats.com) — closest direct competitor, essentially shipped: OAuth, 24h scan,
  30-day inactivity flag, monthly cost per seat, 7-day no-card trial, published pricing. Two openings:
  it keys on **last-login only** (the exact accuracy complaint G2 reviewers make about Torii), and it is
  **not listed in the Workspace Marketplace** — that channel is unoccupied. It runs the same SEO play we
  would need, so treat it as a real channel risk, not just a feature comparison.
- Full admin platforms (Patronum, Florbs, gPanel, CloudM, GAT Labs, BetterCloud, Torii) are a crowded
  different category — we are not competing on suite breadth.

**Calibration point for year one:** Workspace Audit reached ~20K seats / ~33 ratings in ~7 months —
i.e. a few hundred customer domains for a competent single-purpose app. Marketplace **seat** counts are
not customer counts; only the developer sees domain installs (Marketplace SDK → Analytics).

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
6. **SEO/GEO + Marketplace distribution only.** No social-network distribution.
7. **No upfront legal spend before the first customer.**
8. **We read; we do not delete.** The tool reports and recommends. Any action that removes a licence
   must be the admin's explicit click, and never the default.
9. **Evidence before claims** — a savings figure shown in a demo must be traceable to the API responses
   that produced it.

---

## 9. Open questions

- ~~Launch on Flexible-Plan customers only first, or accept slower conversion across all plan types?~~
  **Answered 2026-09-21:** all plan types. `tenant.plan_type` is modelled and admin-declared (no API
  exposes it), and the UI shows *realisable now* vs *realisable at renewal* separately rather than
  narrowing the market. See spec §9.
- **Partly closed 2026-09-23:** the "just use the Admin console" objection copy is written and
  shipped on the **Connect screen** (`frontend/src/screens/Connect.tsx`). **Still open:** the
  landing-page version — there is no landing page in this repo yet, and the listing needs one
  before it goes live.
- **Still open:** compile real `sku_price` seed data per SKU per currency, including the Jan 2025
  Gemini bundling (~+$2/seat). Research, not engineering — it gates any honest savings figure.
