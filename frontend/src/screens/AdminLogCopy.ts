import type { AdminLogGroup } from "../api/types";

/** Copy of the Security screen's "Admin changes" section (spec 2026-11-19 §2.3, rulings 251-253). */
export const ADMIN_LOG_INTRO =
  "From Google's admin log: what was changed in the Admin console in the last 30 days. Radar reads the log; it changes nothing.";
export const ADMIN_LOG_INTRO_FULL =
  "From Google's admin log: what was changed in the Admin console in the last 6 months. Radar reads the log; it changes nothing.";
export const ADMIN_LOG_FOOTER =
  "Radar reads admin access, sign-in protection, apps given access to your domain, access to someone's mail, account changes, offboarding steps, automatic licensing and app settings. Google keeps this log for 6 months.";
export const ADMIN_LOG_NOTHING = "No changes of the kinds Radar reads in the last 30 days.";
export const ADMIN_LOG_NOTHING_FULL = "No changes of the kinds Radar reads in the last 6 months.";
export const ADMIN_LOG_NOT_READ =
  "Google's admin log could not be read on this scan, so no admin changes are shown. That does not mean there were none.";
export const SETTINGS_KEPT = "Setting changes are kept for 35 days.";
export const SHOW_FULL = "Show 6 months";
/** WCAG 2.5.3: the accessible name starts with the visible words, and says which of Security's two lists it widens. */
export const SHOW_FULL_LABEL = "Show 6 months of admin changes";
export const FILTER_EMPTY = "Nothing of this kind in this period.";
export const LOAD_FAILED = "Could not load the admin changes right now.";
export const LOADING = "Loading admin changes…";
export const AUTOMATIC = "automatic";
export const EVIDENCE_LINK = "Google's response";
export const NEW_TAB = "(opens in a new tab)";
export const TRUNCATED = "Showing the newest 1000 changes.";

const GROUP_NAMES: Record<AdminLogGroup, string> = {
  ACCOUNTS: "account changes",
  OFFBOARDING: "offboarding steps",
  ADMIN_ACCESS: "admin access",
  MAIL_ACCESS: "access to someone's mail",
  SIGN_IN: "sign-in protection",
  APP_ACCESS: "apps given access",
  LICENSING: "automatic licensing",
  SETTINGS: "app settings",
};

export function adminLogPartlyUnread(groups: AdminLogGroup[]): string {
  return `Part of Google's admin log could not be read on this scan (${groups.map((g) => GROUP_NAMES[g]).join(", ")}). Changes of those kinds are not listed, which does not mean there were none.`;
}
