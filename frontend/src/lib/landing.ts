/**
 * The landing page's content lists (screens/Connect.tsx), also mirrored word-for-word in
 * index.html's crawlable copy and its FAQPage structured data -- src/landing.test.tsx keeps all
 * three identical.
 */

/**
 * What one scan checks (the first eight, Connect's SCAN_FINDS), then what the agent does with it on
 * the paid plan (docs/FEATURES.md, features 17 to 21).
 * Each claim is a feature that exists and is tested; no figure appears here, not even an example
 * (Rule 9: nothing has been scanned yet). index.html's featureList is this list, word for word.
 */
export const FINDINGS: ReadonlyArray<{ title: string; text: string }> = [
  {
    title: "Idle seats",
    text: "Licences held by people who haven't used Gmail, Drive or Chat for months, including suspended accounts that still hold one.",
  },
  {
    title: "Licences never used",
    text: "Licences assigned to someone who hasn't used them once.",
  },
  {
    title: "Seats going quiet",
    text: "People still counted as active whose last activity is more than a month old, so you see them before your renewal.",
  },
  {
    title: "Paid but unassigned licences",
    text: "Seats on your invoice that sit on no one. Enter the number you pay for, and see what the empty ones cost.",
  },
  {
    title: "A plan bigger than you need",
    text: "Whether your whole domain would fit a cheaper Business edition, judged from its real storage use, with what to check before you switch.",
  },
  {
    title: "Shared mailboxes on paid seats",
    text: "info@ and office@ inboxes that receive mail but never create a file: a free Google Group or an alias does the same job.",
  },
  {
    title: "Unused Gemini add-ons",
    text: "Paid Gemini add-on licences that show no Gemini activity in Workspace apps. On the paid plan.",
  },
  {
    title: "Security gaps",
    text: "Admin accounts without 2-step verification, a domain only one account can administer, weak passwords, third-party apps people have authorised, and mail forwarded to addresses outside your domain.",
  },
  {
    title: "A weekly briefing",
    text: "On the paid plan, each Monday brings an email: the number, what changed, what the agent proposes, what it did and what to watch. Every email names the scan it comes from.",
  },
  {
    title: "Changes you approve",
    text: "Approve a proposal, or a listed set, and the app releases the licence after a fresh check of the seat, keeping Google's answer. Automatic licensing has to be off first. For a security gap, it proposes the step to take in the Admin console.",
  },
  {
    title: "Undo for 14 days",
    text: "A released licence can be put back for 14 days, free and with no new scan, unless a later change touched the same licence.",
  },
  {
    title: "A renewal countdown",
    text: "On an annual plan, an email 90, 30 and 16 days before renewal: the date, what you could save and the step that lowers the bill.",
  },
  {
    title: "Rules it remembers",
    text: "Tell it never to propose a seat or an org unit, or to ignore a kind of finding, and it keeps to that on every scan.",
  },
  {
    title: "What you've already saved",
    text: "A weekly rescan shows what changed, and adds up the licences you removed as money saved.",
  },
];

/**
 * Plain answers to what an admin asks before connecting, also served as FAQPage structured data
 * in index.html (landing.test.tsx keeps the two word-for-word). Each answer is true of the code
 * and the legal pages today.
 */
export const FAQ: ReadonlyArray<{ q: string; a: string }> = [
  {
    q: "What does the AI agent do?",
    a: "It watches your domain: a scan when you connect, then a rescan every week on the paid plan. It finds the licences nobody uses and the security gaps worth a look, emails a briefing and proposes what to do: a licence to release, with its euro effect and when your plan lets you have it, or a step to take in the Admin console. Code computes every figure and decides what to propose; a language model may only reword the briefing's headline and opening sentences, and can change nothing.",
  },
  {
    q: "Does WorkspaceRadar remove licences?",
    a: "Only when you approve that specific release. The agent proposes; you approve one proposal or a listed set; each release is made after a fresh check that the licence is still assigned, and is logged with Google's request and response. You can also approve a release for a later date, such as the week before your renewal: nothing changes until then, and on the day it runs only if the seat still looks as approved. You can undo a release for 14 days. Approving is part of WorkspaceRadar Paid. Where approvals are not switched on, releasing a licence stays something you do in the Admin console.",
  },
  {
    q: "How does it know a seat is idle?",
    a: "From Google's own per-user usage reports: sign-ins, Gmail, mail apps such as Outlook (IMAP/POP), Drive and Chat activity, read on four report dates across the last 90 days. A seat is idle when every sampled date shows no activity; a recent sign-in alone doesn't count as use.",
  },
  {
    q: "Does it read our email or files?",
    a: "No. It reads counts and dates per account, for example whether an account showed any Gmail activity on a sampled day, never the content of email, files, calendars or chats.",
  },
  {
    q: "Which permission does acting need?",
    a: "Releasing a licence, or putting it back, uses the licence permission you grant when you connect. WorkspaceRadar asks for no other permission to act.",
  },
  {
    q: "What if automatic licensing is on?",
    a: "Google won't let any app remove one person's licence while automatic licensing is on, so a release is refused, nothing changes, and the app says why. Turn it off in the Admin console under Billing, Licence settings. On a domain with one subscription that page can stay closed until you add the free Cloud Identity edition, which means accepting Google Cloud's agreement. Approved actions on the paid plan need this too; finding and pricing idle seats does not.",
  },
  {
    q: "Can we save money on an annual plan?",
    a: "Usually not until renewal: on an annual or multi-year commitment, licences can't be reduced mid-term. A licence released mid-term can go to a new hire, but the bill shrinks only at renewal. WorkspaceRadar then shows what you can release at renewal, and when.",
  },
  {
    q: "Where is our data kept?",
    a: "In the EU, in Ireland (AWS eu-west-1). Scan history is kept for 12 months, your two latest scans always, and disconnecting deletes all your Workspace data at once.",
  },
  {
    q: "What does it cost?",
    a: "WorkspaceRadar is free for one full scan every 30 days, with every idle seat and its cost shown; no card is needed. WorkspaceRadar Paid costs €5 a month per domain up to 25 licensed users and €15 a month from 26, or €50 and €150 a year, and adds scans at any time, weekly rescans with the weekly briefing, approved actions, history, AI seats and exports.",
  },
];

/**
 * The guides (backend GuideController), linked from the home page so search engines find them
 * from the page they already index. index.html carries the same links; src/landing.test.tsx
 * keeps the two identical.
 */
export const GUIDE_LINKS = [
  { href: "/google-workspace-pricing", label: "Google Workspace pricing in euros" },
  { href: "/de/google-workspace-preise", label: "Google Workspace Preise (Deutsch)" },
  { href: "/unused-google-workspace-licenses", label: "How to find unused licenses" },
  { href: "/google-workspace-license-management", label: "Google Workspace license management" },
  { href: "/de/google-workspace-lizenzmanagement", label: "Google Workspace Lizenzmanagement (Deutsch)" },
  { href: "/de/ungenutzte-google-workspace-lizenzen", label: "Ungenutzte Google Workspace Lizenzen finden (Deutsch)" },
  { href: "/google-workspace-archived-user-license", label: "Archived User license: cost and how it works" },
  { href: "/de/google-workspace-archivierte-nutzer-lizenz", label: "Lizenz für archivierte Nutzer (Deutsch)" },
  { href: "/gmail-for-business-pricing", label: "Gmail for business pricing" },
  { href: "/de/gmail-business-kosten", label: "Gmail Business Kosten (Deutsch)" },
  { href: "/google-workspace-remove-license", label: "Remove a license from a user" },
  { href: "/google-workspace-delete-user", label: "Delete a user: data and license" },
  { href: "/google-workspace-suspended-user", label: "Suspended users: billing" },
  { href: "/google-workspace-security-checklist", label: "Google Workspace security checklist" },
  { href: "/google-workspace-vs-gmail", label: "Google Workspace vs Gmail" },
  { href: "/google-workspace-flexible-vs-annual-plan", label: "Flexible vs annual plan" },
  { href: "/google-workspace-starter-vs-standard-vs-plus", label: "Starter vs Standard vs Plus" },
  { href: "/microsoft-365-license-optimization", label: "Microsoft 365 license optimization" },
] as const;

/**
 * Directory listings with a badge on the site (Findly's was removed 2026-11-12, owner's call: its listing still says "read-only"). SaaSHub's says
 * "Approved", so it went up only once the listing was approved (2026-10-25, Rule 9). The image is self-hosted
 * (frontend/public/badges/) so the CSP's img-src 'self' holds and visitors make no third-party
 * request; the link is the listing's own (rendered in the footer of screens/Connect.tsx, the landing page, never in the signed-in app). index.html carries the same badge for crawlers and the
 * directory's verifier; src/landing.test.tsx keeps the two identical.
 */
/**
 * The Google Workspace Marketplace listing, live since 2026-11-10. A text link, not a badge: no image of
 * Google's to self-host, and the words say only what is true (it is listed). Rendered in the
 * hero of screens/Connect.tsx, the landing page only; index.html carries the same link for crawlers, and
 * src/landing.test.tsx keeps the two identical. The same URL is in the organisation's sameAs.
 */
export const MARKETPLACE_LISTING = {
  href: "https://workspace.google.com/marketplace/app/workspaceradar/914438602226",
  label: "Listed on the Google Workspace Marketplace",
} as const;

/**
 * Review sites where the product is listed but has no badge to show yet (2026-11-11): G2's only badge on a free
 * profile, "Users Love Us", is earned at 20 reviews averaging 4 stars, and Capterra's are earned from reviews too.
 * Until then a plain text link, like the Marketplace one: no image of theirs, no claim beyond "listed". Rendered in
 * the footer of screens/Connect.tsx; index.html carries the same links, and landing.test.tsx keeps them identical.
 * Capterra joined on 2026-11-12.
 */
/** The G2 listing. Anyone can review there (G2 checks the reviewer itself), unlike the Marketplace. */
export const G2_LISTING = { href: "https://www.g2.com/products/workspaceradar/reviews", label: "WorkspaceRadar on G2" } as const;

/** The Capterra listing (public since 2026-11-11, URL found 2026-11-12). Capterra's badges need reviews too (5 for "Star Rating"). */
export const CAPTERRA_LISTING = { href: "https://www.capterra.com/p/10285715/WorkspaceRadar/", label: "WorkspaceRadar on Capterra" } as const;

/** The LinkedIn company page (owner, 2026-11-19), public URL only: never the /admin/ one. Already in sameAs since 2026-11-11.
 *  Not a review site, but the same kind of plain text link, so it sits in the same footer row. */
export const LINKEDIN_PAGE = { href: "https://www.linkedin.com/company/workspaceradar/", label: "WorkspaceRadar on LinkedIn" } as const;

/** The Product Hunt page (launched 2026-12-02), as a text link rather than Product Hunt's badge: that badge carries a live
 *  upvote count, so a self-hosted copy would show a stale number (Rule 9), and loading it from Product Hunt would break
 *  the CSP's img-src 'self' and send every visitor's address to Product Hunt. The URL is the one Product Hunt's own
 *  embed links to. */
export const PRODUCT_HUNT_LISTING = { href: "https://www.producthunt.com/products/workspaceradar", label: "WorkspaceRadar on Product Hunt" } as const;

/** The source code, published under the MIT License on 2026-12-22. One repository, two labels: the hero says what it
 *  is (SOURCE_CODE, beside the Marketplace link), the footer row names it like the other profiles (GITHUB_LISTING).
 *  A text link with GitHub's mark drawn by MUI's icon, no image of GitHub's, so the CSP's img-src 'self' holds. In sameAs. */
export const SOURCE_CODE = { href: "https://github.com/openclaw-easy/workspaceradar", label: "Open source on GitHub" } as const;
export const GITHUB_LISTING = { href: SOURCE_CODE.href, label: "WorkspaceRadar on GitHub" } as const;

export const REVIEW_LISTINGS = [G2_LISTING, CAPTERRA_LISTING, PRODUCT_HUNT_LISTING, GITHUB_LISTING, LINKEDIN_PAGE] as const;

/**
 * Google's own badge comes first (owner, 2026-11-12): the Marketplace is where an admin installs the app, and Google
 * reviewed it. Google's file, unaltered (frontend/public/badges/google-workspace-marketplace-badge.svg, from
 * workspace.google.com/static/img/marketplace/en/gwmBadge.svg), self-hosted for the CSP's img-src 'self' and so visitors
 * make no request to Google. Google's rules: never altered (so never dimmed, unlike the directory badges), at least as
 * large as the other badges, clear space of a quarter of its height, linked to the listing, and the trademark line
 * below (MARKETPLACE_BADGE_NOTE). developers.google.com/workspace/marketplace/create-badge
 */
export const MARKETPLACE_BADGE_NOTE = "Google Workspace Marketplace and the Google Workspace Marketplace logo are trademarks of Google LLC.";

export const DIRECTORY_BADGES = [
  {
    href: MARKETPLACE_LISTING.href,
    src: "/badges/google-workspace-marketplace-badge.svg",
    alt: "Get it from the Google Workspace Marketplace",
    width: 268,
    height: 44,
    dimmed: false,
  },
  {
    href: "https://www.saashub.com/workspaceradar?utm_source=workspaceradar",
    src: "/badges/saashub-approved-color.png",
    alt: "WorkspaceRadar on SaaSHub",
    width: 132,
    height: 44,
    dimmed: true,
  },
] as const;
