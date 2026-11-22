import { useEffect, useState } from "react";
import { useLocation, useSearchParams } from "react-router";
import { GRANT_MARK, grantNoticeOf, type GrantFeature } from "../lib/actions";

type Notice = NonNullable<ReturnType<typeof grantNoticeOf>>;

/**
 * What Google's permission screen sent the admin back with: `?granted=1` or `?grant_error=<code>`
 * on Home, Settings or Security. Returns the notice once, and takes both parameters (and the
 * `?grant=` marker) out of the address, keeping any others (such as `?proposal=`), so a reload
 * does not show it again.
 *
 * [feature] is the permission this screen's grant asks for; a `?grant=SECURITY_READ` marker on the
 * return trip overrides it, for a screen that offers both (Settings, ruling 552). A `?grant=DEVICES_READ` marker is the device
 * grant's: only a screen asking for [feature] `DEVICES_READ` takes it, and that screen takes nothing unmarked.
 *
 * [hash], when given, is the one part of the screen the return trip is for (`#leaver-{seat}`, final review M-1): only the caller
 * whose hash the address carries takes it. The data transfer grant is People's only grant, so its row takes the return trip marked
 * `?grant=DATA_TRANSFER` or, from a grant started before the mark existed, unmarked.
 */
export function useGrantNotice(feature: GrantFeature = "DIRECTORY_WRITE", hash?: string): Notice | null {
  const [params, setParams] = useSearchParams();
  const location = useLocation();
  const [notice, setNotice] = useState<Notice | null>(null);
  const mark = params.get(GRANT_MARK);
  const fromSettings = mark === "SECURITY_READ";
  const marked: GrantFeature = fromSettings ? "SECURITY_READ" : feature;
  // Alert center spec §6, mobile devices spec §7 and groups audit spec §5.3: Security offers several permissions. A marked grant's
  // return trip (`?grant=ALERT_CENTER`, `?grant=DEVICES_READ`, `?grant=GROUPS_READ`) is answered only by its own section, and that
  // section answers nothing else.
  const MARKED: readonly GrantFeature[] = ["ALERT_CENTER", "DEVICES_READ", "GROUPS_READ", "DATA_TRANSFER"];
  const markOk =
    feature === "DATA_TRANSFER" ? mark === feature || mark === null : MARKED.includes(feature) ? mark === feature : !MARKED.includes(mark as GrantFeature);
  const mine = markOk && (hash === undefined || location.hash === hash);
  const fresh = mine ? grantNoticeOf(params.get("granted"), params.get("grant_error"), marked, fromSettings) : null;

  // Keep what the address said once it has been taken out of it (derived while rendering, not in an effect).
  if (fresh !== null && notice?.text !== fresh.text) setNotice(fresh);

  const present = fresh !== null;
  useEffect(() => {
    if (!present) return;
    setParams(
      (current) => {
        const rest = new URLSearchParams(current);
        rest.delete("granted");
        rest.delete("grant_error");
        rest.delete(GRANT_MARK);
        return rest;
      },
      { replace: true },
    );
  }, [present, setParams]);

  return notice;
}
