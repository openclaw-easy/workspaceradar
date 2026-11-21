import { useEffect, useState } from "react";
import { scheduleOptions } from "../api/client";
import type { OptionsState } from "../lib/schedule";

/** `GET /schedule-options`, once for as long as the caller is mounted; `enabled` false reads nothing and offers no date. */
export function useScheduleOptions(enabled: boolean): OptionsState {
  const [state, setState] = useState<OptionsState>(enabled ? { kind: "loading" } : { kind: "unavailable" });
  useEffect(() => {
    if (!enabled) return;
    let cancelled = false;
    scheduleOptions().then(
      (o) => {
        if (!cancelled) setState(o);
      },
      () => {
        if (!cancelled) setState({ kind: "unavailable" });
      },
    );
    return () => {
      cancelled = true;
    };
    // Once per dialog: the window is the server's at the moment the dialog opened.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);
  return state;
}
