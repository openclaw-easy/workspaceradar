/**
 * Groups audit spec (2026-11-21) §5: every sentence of Security's "Groups" section, in one place, so the tests and the screen say
 * the same thing. Plain English, short sentences. Unknown is its own answer: a part Radar could not read is never shown as fine.
 */
/** As `securityCopy`: the agent's name in production; the server's own sentences carry the configured one. */
const NAME = "Radar";

export const GROUPS_HEADING = "Groups";
export const GROUPS_OFFER_HEADING = "Check your groups";
export const GROUPS_OFFER_TEXT =
  `${NAME} can check your groups: which ones anyone on the internet can join or read, which have members outside your domain, ` +
  `and which are owned only by suspended or archived accounts. Google will ask you to let ${NAME} see your groups, their members and their ` +
  `settings. Google calls the settings permission "view and manage", because it has no read-only version. ${NAME} only reads them ` +
  "and changes nothing.";
export const GROUPS_OFFER_BUTTON = "Allow in Google";
export const GROUPS_ALLOW_AGAIN = "Allow again";
export const GROUPS_WAITING_FALLBACK = `${NAME} reads your groups on your next scan.`;
export const GROUPS_REFUSED_FALLBACK = `Google refused to show ${NAME} your groups. Nothing is shown as fine.`;
export const GROUPS_FAILED_FALLBACK = `${NAME} could not read your groups on this scan. That does not mean they are fine.`;
export const GROUPS_LOAD_FAILED = "We couldn't load your groups. Reload to try again. This does not mean they are fine.";
export const GROUPS_SCAN_STOPPED = "This scan stopped before it finished, so there is nothing about groups for it.";
export const GROUPS_LOADING = "Loading your groups…";
export const GROUPS_NONE = "Your domain has no groups.";
export const GROUPS_ALL_CLEAR =
  "None of the groups read is open to the internet, has outside members or is owned only by suspended or archived accounts.";
export const GROUPS_PROMISE = `${NAME} only reads your groups. To change one, open it in the Admin console.`;
export const GROUPS_CONSOLE = "https://admin.google.com/ac/groups";
export const GROUPS_OPEN_CONSOLE = "Open Groups in the Admin console";
export const GROUPS_SEE_REVIEW = "See the reviews on Home";
export const GROUPS_GRANT_PARTIAL =
  `Google stored the permission without part of what ${NAME} asked for. The groups section says what ${NAME} may not see; ` +
  "allow it again and leave every box ticked.";
export const GROUPS_SETTINGS_UNREAD = "Settings not read";
export const GROUPS_MEMBERS_UNREAD = "Members not read";
export const GROUPS_MEMBERS_PARTIAL = "Not every member read";

/** "From the scan of {date}." */
export const groupsFromScan = (date: string) => `From the scan of ${date}.`;

/**
 * Spec §5.2: how much was read, never a claim of completeness it cannot make ("first N of M"). Fix wave I-1 (ruling 977): settings
 * not read, for any reason (not allowed included), are always said.
 */
export function coverageText(listed: number, listComplete: boolean, examined: number, settingsRead: number, membersRead: number): string {
  const total = listComplete ? `${listed}` : `at least ${listed}`;
  const head = examined < listed || !listComplete
    ? `${NAME} looked at the first ${examined} of ${total} groups, by address.`
    : listed === 1
      ? `${NAME} looked at your one group.`
      : `${NAME} looked at all ${listed} groups.`;
  const parts: string[] = [];
  // Re-review R-6 (ruling 999): one group is "its", never "their".
  const one = examined === 1;
  if (settingsRead < examined) parts.push(settingsRead === 0 ? (one ? "none of its settings" : "none of their settings") : `the settings of ${settingsRead} of them`);
  if (membersRead < examined) parts.push(one ? "not every one of its members" : `every member of ${membersRead} of them`);
  return parts.length === 0 ? head : `${head} It read ${parts.join(" and ")}. The rest is unknown, not fine.`;
}

/** The chips a group earns, problems first. */
export function groupFlags(g: {
  openToInternet: boolean;
  whoCanJoin: string | null;
  whoCanViewGroup: string | null;
  allowExternal: boolean | null;
  membersRead?: "READ" | "PARTIAL" | "UNREAD";
  anyoneCanPost: boolean;
  ownedByLeavers: boolean;
  outsideMembers: number;
  leavers: string[];
  noOwner: boolean;
}): { label: string; tone: "error" | "warning" | "default" }[] {
  const out: { label: string; tone: "error" | "warning" | "default" }[] = [];
  // Fix wave I-4 (ruling 981): "anyone on the internet can join" only when the group also allows outside members.
  if (g.whoCanJoin === "ANYONE_CAN_JOIN" && g.allowExternal === true) out.push({ label: "Anyone on the internet can join", tone: "error" });
  else if (g.whoCanJoin === "ANYONE_CAN_JOIN") {
    out.push({ label: g.allowExternal === false ? "Anyone can join (outside members not allowed)" : "Anyone can join (outside members not stated)", tone: "default" });
  }
  if (g.whoCanViewGroup === "ANYONE_CAN_VIEW") out.push({ label: "Anyone on the internet can read it", tone: "error" });
  if (g.ownedByLeavers) out.push({ label: "Owned only by suspended or archived accounts", tone: "error" });
  if (g.outsideMembers > 0) {
    const atLeast = g.membersRead === "PARTIAL" ? "At least " : "";
    out.push({ label: `${atLeast}${g.outsideMembers} outside ${g.outsideMembers === 1 ? "member" : "members"}`, tone: "warning" });
  }
  if (g.leavers.length > 0 && !g.ownedByLeavers) {
    out.push({
      label: g.leavers.length === 1 ? "1 suspended or archived account still in it" : `${g.leavers.length} suspended or archived accounts still in it`,
      tone: "warning",
    });
  }
  if (g.noOwner) out.push({ label: "No owner", tone: "default" });
  if (g.anyoneCanPost) out.push({ label: "Anyone can send it mail", tone: "default" });
  return out;
}

export function missingGroupsScopeFallback(scope: string): string {
  return scope.endsWith("apps.groups.settings")
    ? `${NAME} was not allowed to see your groups' settings, so it cannot tell which groups are open to the internet.`
    : `${NAME} was not allowed to see your groups and their members.`;
}
