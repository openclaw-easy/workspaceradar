import { useEffect, useState } from "react";
import { useSearchParams } from "react-router";
import { GRANT_MARK, grantNoticeOf, type GrantFeature } from "../lib/actions";

type Notice = NonNullable<ReturnType<typeof grantNoticeOf>>;

/**
 * What Google's permission screen sent the admin back with: `?granted=1` or `?grant_error=<code>`
 * on Home, Settings or Security. Returns the notice once, and takes both parameters (and the
 * `?grant=` marker) out of the address, keeping any others (such as `?proposal=`), so a reload
 * does not show it again.
 *
 * [feature] is the permission this screen's grant asks for; a `?grant=SECURITY_READ` marker on the
 * return trip overrides it, for a screen that offers both (Settings, ruling 552).
 */
export function useGrantNotice(feature: GrantFeature = "DIRECTORY_WRITE"): Notice | null {
  const [params, setParams] = useSearchParams();
  const [notice, setNotice] = useState<Notice | null>(null);
  const mark = params.get(GRANT_MARK);
  const fromSettings = mark === "SECURITY_READ";
  const marked: GrantFeature = fromSettings ? "SECURITY_READ" : feature;
  // Alert center spec §6: Security offers two permissions. The alert grant's return trip carries `?grant=ALERT_CENTER`, so only its
  // own section answers it, and that section answers nothing else.
  const mine = feature === "ALERT_CENTER" ? mark === "ALERT_CENTER" : mark !== "ALERT_CENTER";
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
