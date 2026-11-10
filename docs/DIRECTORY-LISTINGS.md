# Directory listings: copy to paste

Written 2026-11-10. One place for every third-party listing's text, so they all say the same true things. Facts come from
`backend/src/main/resources/llms/llms.txt` and `CLAUDE.md`; when those change, change this file and the listings with it.

**Rules for every listing**
- Never "read-only" any more: since 2026-10-31 the app releases a licence, or puts one back on undo, when the admin approves
  that specific proposal. The true promise is "changes nothing without your approval of that specific change".
- Never claim that no other product joins activity to cost (CLAUDE.md §5, not for publication).
- Never mention suspending users: suspensions are off in production (ruling 91).
- Prices: free scan every 30 days; WorkspaceRadar Paid €5 a month per domain up to 25 licensed users, €15 from 26 (€50 / €150
  a year). Paid can be bought by everyone once `BILLING_ENABLED` is on (from 2026-11-15, STATUS §1 item 4).
- Links: site https://workspaceradar.com/ · Marketplace https://workspace.google.com/marketplace/app/workspaceradar/914438602226
  · support https://workspaceradar.com/support · privacy https://workspaceradar.com/privacy · contact contact@workspaceradar.com
- Logo: `frontend/public/icon-512.png`. Screenshots: `~/Desktop/WorkspaceRadar-Marketplace/` (the Marketplace set, fake
  e2e.example domain).

## Shared copy

**Name:** WorkspaceRadar

**Tagline (≤ 60 characters):** Find the Google Workspace licences nobody uses

**Tagline (≤ 125 characters):** An AI agent for the Google Workspace admin: finds the licences nobody uses, prices each in euros, acts only on approval.

**Short description (≤ 300 characters):**
WorkspaceRadar finds the Google Workspace licences your organisation pays for and nobody uses, judged by real Gmail, Drive and
Chat activity rather than last sign-in, and shows what each costs in euros. It briefs you weekly and changes nothing without
your approval.

**Long description:**
WorkspaceRadar is an AI agent for the Google Workspace admin. Connect your domain with Google sign-in and the first scan shows,
in euros, what idle seats cost you: licences held by accounts with no Gmail, Drive or Chat activity for months, judged from
Google's Admin SDK Reports API rather than last sign-in alone. It also flags paid-but-unassigned licences, a Business edition
bigger than you need, shared mailboxes on paid seats, unused Gemini add-ons, and admins without 2-step verification.

Every saving is priced by the licence the seat actually holds and says when you can realise it: this month on a Flexible plan,
at renewal on an annual commitment.

The agent watches the domain with a weekly rescan, emails a briefing every Monday and proposes actions with their euro effect.
It changes nothing without your explicit approval of that specific change. On approval it releases the licence after a fresh
read of the seat, keeps Google's request and response, and can put the licence back for 14 days.

No email sign-up, no card, no sales call for the first number. Hosted in the EU (Ireland). Listed on the Google Workspace
Marketplace. Not affiliated with or endorsed by Google; Google Workspace is a trademark of Google LLC.

**Features (title: text):**
1. Idle seats by real activity: Gmail, Drive and Chat activity from Google's usage reports over 90 days, not last sign-in.
2. Priced per licence: every saving in euros by the edition the seat holds, realisable now (Flexible) or at renewal (annual).
3. Acts only on your approval: releases a licence only when you approve that change, logs Google's response, undo for 14 days.
4. Weekly briefing: a Monday email with the number, what changed and what the agent proposes.
5. More than idle seats: unassigned paid licences, an oversized plan, shared mailboxes on paid seats, unused Gemini add-ons.

**Pricing model:** Freemium. Free: one full scan every 30 days with every idle seat and its cost. Paid: €5/month per domain up to
25 licensed users, €15/month from 26 users (€50 / €150 a year).

**Categories (pick the closest the directory offers):** SaaS management · License management · IT asset management · Google
Workspace tools · Cost optimisation

**Platforms:** Web. **Company:** sole trader, Erlangen, Germany. **Founded:** 2026.

**Alternatives / competitors to name (only where the form asks):** BetterCloud, Patronum, CloudM, Zylo, GAT Labs.

**Limits (only where the form asks):** Google Workspace only, not Microsoft 365; a Google Workspace super admin connects it.

## Fixes to live listings (stale since 2026-10-31)

**SaaSHub** (https://www.saashub.com/workspaceradar, owner's account):
- Tagline: replace "…Read-only by design." with the 125-character tagline above.
- Description: replace "a read-only web app for Google Workspace administrators" with the long description's first paragraph,
  and delete "It never removes or changes a licence."
- Feature 3: title "Acts only on your approval", text as feature 3 above.
- Add the Marketplace link if the form has a field for it.

**Findly.tools** (https://findly.tools/workspaceradar):
- In "What it does", replace "Read-only: it never removes or changes a licence." with "Changes nothing without your approval:
  it releases a licence only when you approve that change, and can put it back for 14 days."

## New listings (owner creates the vendor accounts; free tiers only)

| Directory | Where | Notes |
|---|---|---|
| G2 | https://sell.g2.com (free "claim/add product") | Category "SaaS Management Platforms" or "License Management". Reviews there need real users. |
| Capterra, GetApp, Software Advice | https://digitalmarkets.gartner.com (one free vendor listing covers all three) | Free listing; paid clicks are optional and a spend decision. |
| AlternativeTo | https://alternativeto.net/my-submissions/ | Submitted 2026-10-16, still private (404) on 2026-11-10. When it goes public, check its text against this file. |

Every new listing: paste the shared copy, add the Marketplace link, then add the listing's URL to `sameAs` (frontend/index.html
and Guide.SAME_AS, pinned by landing.test.tsx and GuideTest) once its page is public.
