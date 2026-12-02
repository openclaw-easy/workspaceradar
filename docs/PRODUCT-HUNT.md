# Product Hunt launch

Owner relaxed Rule 6 for one Product Hunt launch on 2026-11-17 (CLAUDE.md §8). Maker account: the owner's personal
Product Hunt account. Facts come from `docs/DIRECTORY-LISTINGS.md` (rules for every listing apply: no phone number,
never "read-only", no "no competitor does this", no suspending users) and `llms.txt`.

Product Hunt's own rules (help.producthunt.com launch guide, read 2026-11-17): name ≤40, tagline ≤60, description ≤500,
maker comment ≤5,000; logo square 240×240, ≤2 MB; gallery 1270×760, at least one; up to 3 launch tags; schedule
from tomorrow up to 30 days ahead; live 00:01–24:00 Pacific (09:01 CET to 09:00 CET the next day). **Never ask for
upvotes**, no upvote-linked giveaways, no paid engagement, no mass DMs, one real person per account. Asking people
to try it and comment is fine. Not featured is normal: the page still goes live and can be found by its link.

Assets: `~/Desktop/WorkspaceRadar-ProductHunt/` (logo 240×240; gallery: home, people, security, activity at
1270×760, made from the 2026-11-12 screenshots, fake e2e.example domain).

## Status

**Scheduled 2026-11-17 for Tuesday 24 November 2026; moved 2026-11-23 to Wednesday 25 November, then 2026-11-24 to Thursday 26 November, then 2026-11-25 to Monday 30 November, then 2026-11-26 on the owner's word to Wednesday 2 December 2026, 00:01 PST (09:01 CET).** Edit page:
https://www.producthunt.com/posts/workspaceradar/edit (My launches → Scheduled → Pre-Launch dashboard). Filled exactly as
below: logo, 4 gallery images (Home first), links (site + Marketplace), pricing Free Options, tags SaaS · Productivity ·
Security, role "I made this", maker comment. The date can still be changed there.

**Live 2026-12-02 09:01 CET** at https://www.producthunt.com/products/workspaceradar (the URL Product Hunt's own embed
links to). The site links it as plain text, "WorkspaceRadar on Product Hunt", in the review-listings row and in
sameAs (171522b6, deployed 2026-12-02). Not Product Hunt's badge: `featured.svg` (post_id 1320848) shows a live upvote
count, so a self-hosted copy would go stale (Rule 9), and loading it from api.producthunt.com would break the CSP's
img-src 'self' and send every visitor's address to Product Hunt. A "top post" award badge (fixed, no count) could be
self-hosted if one is earned.

Gotcha: the media dialog's file inputs only exist once "Add logo" opens the Media panel; upload into them by reference
(never click "Browse for files", it opens the system picker).

## Copy

**Name:** WorkspaceRadar

**Tagline (46):** Find the Google Workspace licenses nobody uses

**Link:** https://workspaceradar.com/ · also: Marketplace listing
https://workspace.google.com/marketplace/app/workspaceradar/914438602226

**Description (≤500):**
WorkspaceRadar finds the Google Workspace licenses you pay for and nobody uses. Connect with Google sign-in and
the first scan prices every idle seat by the edition it holds: no Gmail, Drive or Chat activity for months, read
from Google's usage reports rather than last sign-in. It also flags suspended users still billed, unassigned
licenses and admins without 2-step verification. It changes nothing without your approval. Free scan, no card.

**Pricing:** Free options (free scan every 30 days; Paid €5/month per domain up to 25 users, €15 from 26).

**Launch tags (3):** SaaS · Productivity · Security (no "Admin" tag exists)

**Maker comment (≤5,000):**

> Hi Product Hunt 👋 I'm the maker, and I built WorkspaceRadar on my own.
>
> Google Workspace domains easily end up paying for seats nobody uses: people who left and were only suspended
> (Google bills a suspended user like an active one), shared mailboxes on full licenses, licenses bought and never
> assigned. The Admin console shows last sign-in, which says little either way: someone who stays signed in looks
> idle for months, and one stray sign-in makes a departed user look active.
>
> **What it does**
> - Reads Google's usage reports (Gmail, Drive, Chat activity) and lists seats with no real activity in 90 days
> - Prices each one by the edition it holds, and says when you can actually save it: this month on the Flexible plan,
>   at renewal on an annual plan
> - Flags suspended users still billed, paid licenses nobody holds, a Business edition bigger than you need, and
>   admins without 2-step verification
> - On the paid plan it rescans weekly, emails a Monday briefing, and releases a license only when you approve that
>   specific change (with Google's response kept, and undo for 14 days)
>
> **What it doesn't do:** it never reads email or file content (no Gmail or Drive content permissions), and it
> changes nothing on its own.
>
> **Honest limits:** list prices are built in for Business Starter, Standard and Plus in euros; for USD or GBP you
> enter your own rates. Google Workspace only, and a super admin has to connect it.
>
> The first scan is free, with no email sign-up and no card. I'd love to hear what you'd want it to catch next, and
> whether the numbers match what you see on your Google invoice.

## Launch day (owner)

- Be online from 09:00 CET (launch goes live) and answer every comment that day, in your own words.
- Share the launch link only where you already are (email to people you know, communities you're active in) and
  ask them to try it and comment, never to upvote.
- Do not post on LinkedIn (separate owner rule, still in force).
