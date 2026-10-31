/**
 * The landing page's content lists (screens/Connect.tsx), also mirrored word-for-word in
 * index.html's crawlable copy and its FAQPage structured data -- src/landing.test.tsx keeps all
 * three identical.
 */

/**
 * What one scan checks (docs/FEATURES.md). Each claim is a feature that exists and is tested; no
 * figure appears here, not even an example (Rule 9: nothing has been scanned yet).
 */
export const FINDINGS: ReadonlyArray<{ title: string; text: string }> = [
  {
    title: "Idle seats",
    text: "Licences held by people who haven't used Gmail, Drive or Chat for months, including suspended accounts that still hold one.",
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
    text: "Paid Gemini add-on licences that show no Gemini activity in Workspace apps.",
  },
  {
    title: "Security gaps",
    text: "Admin accounts without 2-step verification, accounts with weak passwords, and mail forwarded to addresses outside your domain.",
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
    q: "Does WorkspaceRadar remove licences?",
    a: "Only when you approve that specific release. The agent proposes; you approve one proposal or a listed set; each release is made after a fresh check that the licence is still assigned, and is logged with Google's response. You can undo a release for 14 days. Where approvals are not switched on, releasing a licence stays something you do in the Admin console.",
  },
  {
    q: "How does it know a seat is idle?",
    a: "From Google's own per-user usage reports: sign-ins, Gmail, Drive and Chat activity, read on four report dates across the last 90 days. A seat is idle when every sampled date shows no activity; a recent sign-in alone doesn't count as use.",
  },
  {
    q: "Does it read our email or files?",
    a: "No. It reads counts and dates per account, for example whether an account showed any Gmail activity on a sampled day, never the content of email, files, calendars or chats.",
  },
  {
    q: "Can we save money on an annual plan?",
    a: "Usually not until renewal: on an annual or multi-year commitment, licences can't be reduced mid-term. WorkspaceRadar then shows what you can release at renewal, and when.",
  },
  {
    q: "Where is our data kept?",
    a: "In the EU, in Ireland (AWS eu-west-1). Scan history is kept for 12 months, your two latest scans always, and disconnecting deletes all your Workspace data at once.",
  },
  {
    q: "What does it cost?",
    a: "WorkspaceRadar is free for one full scan every 30 days, with every idle seat and its cost shown; no card is needed. WorkspaceRadar Paid costs €5 a month per domain up to 25 licensed users and €15 a month from 26, or €50 and €150 a year, and adds scans at any time, weekly rescans, history, AI seats and exports.",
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
  { href: "/microsoft-365-license-optimization", label: "Microsoft 365 license optimization" },
] as const;

/**
 * Directory listings with a badge on the site: Findly's free tier requires one; SaaSHub's says
 * "Approved", so it went up only once the listing was approved (2026-10-25, Rule 9). The image is self-hosted
 * (frontend/public/badges/) so the CSP's img-src 'self' holds and visitors make no third-party
 * request; the link is the listing's own (rendered by screens/LegalLinks.tsx). index.html carries the same badge for crawlers and the
 * directory's verifier; src/landing.test.tsx keeps the two identical.
 */
export const DIRECTORY_BADGES = [
  {
    href: "https://findly.tools/workspaceradar?utm_source=workspaceradar",
    src: "/badges/findly-tools-badge-light.svg",
    alt: "Featured on Findly.tools",
    width: 139,
    height: 44,
  },
  {
    href: "https://www.saashub.com/workspaceradar?utm_source=workspaceradar",
    src: "/badges/saashub-approved-color.png",
    alt: "WorkspaceRadar on SaaSHub",
    width: 132,
    height: 44,
  },
] as const;
