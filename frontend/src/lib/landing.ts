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
 * The profiles in the footer (review sites, Product Hunt, GitHub, LinkedIn), each shown as our own badge since 2026-12-22
 * (owner): the platform's mark and name in a pill, drawn inline from PROFILE_ICONS. Not the platforms' badges: G2's only
 * badge on a free profile, "Users Love Us", is earned at 20 reviews averaging 4 stars, Capterra's are earned from reviews
 * too, and Product Hunt's carries a live count; ours load no image of theirs and claim nothing beyond "listed". Rendered in
 * the footer of screens/Connect.tsx; index.html carries the same badges, and landing.test.tsx keeps them identical.
 * Capterra joined on 2026-11-12.
 */
/**
 * The marks, as 24x24 SVG paths filled with the text colour. G2 and Product Hunt from Simple Icons 16.41.0 (CC0); GitHub
 * and LinkedIn are MUI's icons. Simple Icons has no Capterra mark, so Capterra gets MUI's neutral review icon
 * (RateReviewRounded) rather than a copy of its logo.
 */
export const PROFILE_ICONS = {
  G2: "M12 0a12 12 0 1 0 0 24 12 12 0 0 0 0-24Zm.122 5.143c.45 0 .9.044 1.342.132l-1.342 2.806C9.962 8.08 8.203 9.84 8.203 12s1.76 3.92 3.92 3.92c.937 0 1.844-.338 2.553-.951l1.483 2.572A6.856 6.856 0 0 1 5.266 12a6.856 6.856 0 0 1 6.856-6.856Zm3.498.49a1.262 1.262 0 0 1 .026 0c.427 0 .792.113 1.101.34.31.229.466.546.466.946 0 .639-.36 1.03-1.035 1.376l-.377.191c-.403.204-.602.385-.657.706h2.05v.85h-3.101v-.144c0-.526.103-.96.314-1.306.211-.345.576-.65 1.102-.917l.242-.117c.427-.216.538-.401.538-.625 0-.266-.228-.458-.6-.458-.44 0-.773.228-1.004.694l-.592-.595c.13-.279.338-.502.619-.675a1.7 1.7 0 0 1 .908-.266Zm-2.094 5.388h3.394l1.697 2.937-1.697 2.94-1.697-2.94H11.83l1.696-2.937Z",
  CAPTERRA: "M20 2H4c-1.1 0-2 .9-2 2v18l4-4h14c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2M6 14v-2.47l6.88-6.88c.2-.2.51-.2.71 0l1.77 1.77c.2.2.2.51 0 .71L8.47 14zm11 0h-6.5l2-2H17c.55 0 1 .45 1 1s-.45 1-1 1",
  PRODUCT_HUNT: "M13.604 8.4h-3.405V12h3.405c.995 0 1.801-.806 1.801-1.801 0-.993-.805-1.799-1.801-1.799zM12 0C5.372 0 0 5.372 0 12s5.372 12 12 12 12-5.372 12-12S18.628 0 12 0zm1.604 14.4h-3.405V18H7.801V6h5.804c2.319 0 4.2 1.88 4.2 4.199 0 2.321-1.881 4.201-4.201 4.201z",
  GITHUB: "M12 1.27a11 11 0 00-3.48 21.46c.55.09.73-.28.73-.55v-1.84c-3.03.64-3.67-1.46-3.67-1.46-.55-1.29-1.28-1.65-1.28-1.65-.92-.65.1-.65.1-.65 1.1 0 1.73 1.1 1.73 1.1.92 1.65 2.57 1.2 3.21.92a2 2 0 01.64-1.47c-2.47-.27-5.04-1.19-5.04-5.5 0-1.1.46-2.1 1.2-2.84a3.76 3.76 0 010-2.93s.91-.28 3.11 1.1c1.8-.49 3.7-.49 5.5 0 2.1-1.38 3.02-1.1 3.02-1.1a3.76 3.76 0 010 2.93c.83.74 1.2 1.74 1.2 2.94 0 4.21-2.57 5.13-5.04 5.4.45.37.82.92.82 2.02v3.03c0 .27.1.64.73.55A11 11 0 0012 1.27",
  LINKEDIN: "M19 3a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h14m-.5 15.5v-5.3a3.26 3.26 0 0 0-3.26-3.26c-.85 0-1.84.52-2.32 1.3v-1.11h-2.79v8.37h2.79v-4.93c0-.77.62-1.4 1.39-1.4a1.4 1.4 0 0 1 1.4 1.4v4.93h2.79M6.88 8.56a1.68 1.68 0 0 0 1.68-1.68c0-.93-.75-1.69-1.68-1.69a1.69 1.69 0 0 0-1.69 1.69c0 .93.76 1.68 1.69 1.68m1.39 9.94v-8.37H5.5v8.37h2.77z",
} as const;
/** The G2 listing. Anyone can review there (G2 checks the reviewer itself), unlike the Marketplace. */
export const G2_LISTING = { href: "https://www.g2.com/products/workspaceradar/reviews", label: "WorkspaceRadar on G2", name: "G2", icon: PROFILE_ICONS.G2 } as const;

/** The Capterra listing (public since 2026-11-11, URL found 2026-11-12). Capterra's badges need reviews too (5 for "Star Rating"). */
export const CAPTERRA_LISTING = {
  href: "https://www.capterra.com/p/10285715/WorkspaceRadar/",
  label: "WorkspaceRadar on Capterra",
  name: "Capterra",
  icon: PROFILE_ICONS.CAPTERRA,
} as const;

/** The LinkedIn company page (owner, 2026-11-19), public URL only: never the /admin/ one. Already in sameAs since 2026-11-11.
 *  Not a review site, but the same kind of profile, so it sits in the same footer row. */
export const LINKEDIN_PAGE = {
  href: "https://www.linkedin.com/company/workspaceradar/",
  label: "WorkspaceRadar on LinkedIn",
  name: "LinkedIn",
  icon: PROFILE_ICONS.LINKEDIN,
} as const;

/** The Product Hunt page (launched 2026-12-02), as our own badge rather than Product Hunt's: that badge carries a live
 *  upvote count, so a self-hosted copy would show a stale number (Rule 9), and loading it from Product Hunt would break
 *  the CSP's img-src 'self' and send every visitor's address to Product Hunt. The URL is the one Product Hunt's own
 *  embed links to. */
export const PRODUCT_HUNT_LISTING = {
  href: "https://www.producthunt.com/products/workspaceradar",
  label: "WorkspaceRadar on Product Hunt",
  name: "Product Hunt",
  icon: PROFILE_ICONS.PRODUCT_HUNT,
} as const;

/** The source code, published under the MIT License on 2026-12-22. One repository, two places: a badge in the top bar's
 *  right corner (SOURCE_CODE, on phones too) and the footer's badges (GITHUB_LISTING). GitHub's mark is MUI's icon,
 *  drawn inline in both copies: no image of GitHub's, so the CSP's img-src 'self' holds. In sameAs. */
export const SOURCE_CODE = {
  href: "https://github.com/openclaw-easy/workspaceradar",
  label: "GitHub",
  title: "WorkspaceRadar is open source (MIT License)",
} as const;
export const GITHUB_LISTING = { href: SOURCE_CODE.href, label: "WorkspaceRadar on GitHub", name: "GitHub", icon: PROFILE_ICONS.GITHUB } as const;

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
