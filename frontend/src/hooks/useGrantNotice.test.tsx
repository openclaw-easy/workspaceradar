import { renderHook, waitFor } from "@testing-library/react";
import type { ReactNode } from "react";
import { MemoryRouter, useLocation } from "react-router";
import { describe, expect, it } from "vitest";
import { useGrantNotice } from "./useGrantNotice";

function render(path: string, feature?: "SECURITY_READ" | "ALERT_CENTER" | "DATA_TRANSFER", hash?: string) {
  const wrapper = ({ children }: { children: ReactNode }) => <MemoryRouter initialEntries={[path]}>{children}</MemoryRouter>;
  return renderHook(() => ({ notice: useGrantNotice(feature, hash), search: useLocation().search }), { wrapper });
}

const READ_PARTIAL =
  "Google stored the permission without part of what Radar asked for. The settings section says what Radar may not see; allow it again and leave every box ticked.";

describe("useGrantNotice", () => {
  it("returns the notice for ?granted=1 and takes the parameter out of the address, leaving the others", async () => {
    const { result } = render("/home?proposal=p1&granted=1");
    await waitFor(() => expect(result.current.search).toBe("?proposal=p1"));
    expect(result.current.notice).toEqual({ severity: "success", text: "Permission granted." });
  });

  it("keeps the notice once the parameter is gone: it is shown once, not on every render", async () => {
    const { result, rerender } = render("/settings?grant_error=cancelled");
    await waitFor(() => expect(result.current.search).toBe(""));
    rerender();
    expect(result.current.notice).toEqual({ severity: "error", text: "Google's permission screen was closed. Nothing changed." });
  });

  it("says nothing without a parameter, and leaves an unrelated address alone", () => {
    const { result } = render("/settings?tab=x&granted=0");
    expect(result.current.notice).toBeNull();
    expect(result.current.search).toBe("?tab=x&granted=0");
  });

  it("tells a partial grant in the words of the permission the screen asks for", async () => {
    const { result } = render("/security?grant_error=partial", "SECURITY_READ");
    await waitFor(() => expect(result.current.search).toBe(""));
    expect(result.current.notice?.text).toBe(READ_PARTIAL);
  });

  it("reads the ?grant= marker on a screen that offers both, and takes it out with the result (ruling 552)", async () => {
    const { result } = render("/settings?grant=SECURITY_READ&grant_error=partial&tab=x");
    await waitFor(() => expect(result.current.search).toBe("?tab=x"));
    // On Settings the section meant is Security's (ruling 557).
    expect(result.current.notice?.text).toBe(READ_PARTIAL.replace("The settings section", "Security's settings section"));
  });

  it("the alert grant's return trip is its section's alone, and that section answers nothing else (alert center spec §6)", async () => {
    const other = render("/security?grant=ALERT_CENTER&granted=1", "SECURITY_READ");
    expect(other.result.current.notice).toBeNull();
    expect(other.result.current.search).toBe("?grant=ALERT_CENTER&granted=1");
    const mine = render("/security?grant=ALERT_CENTER&grant_error=partial", "ALERT_CENTER");
    await waitFor(() => expect(mine.result.current.search).toBe(""));
    expect(mine.result.current.notice?.text).toBe("Google stored the permission without access to your domain's alerts. Allow it again and leave the box ticked.");
    expect(render("/security?granted=1", "ALERT_CENTER").result.current.notice).toBeNull();
  });

  it("the transfer grant's return trip is its leaver's alone, marked or not, and no other screen takes it (final review M-1)", async () => {
    expect(render("/people?grant=DATA_TRANSFER&granted=1#leaver-s1", "DATA_TRANSFER", "#leaver-s2").result.current.notice).toBeNull();
    expect(render("/people?grant=DATA_TRANSFER&granted=1#leaver-s1").result.current.notice).toBeNull();
    expect(render("/people?grant=DATA_TRANSFER&granted=1#leaver-s1", "SECURITY_READ").result.current.notice).toBeNull();
    const mine = render("/people?grant=DATA_TRANSFER&grant_error=partial#leaver-s1", "DATA_TRANSFER", "#leaver-s1");
    await waitFor(() => expect(mine.result.current.search).toBe(""));
    expect(mine.result.current.notice?.text).toMatch(/^Google stored the permission without the one to transfer data/);
    expect(render("/people?granted=1#leaver-s1", "DATA_TRANSFER", "#leaver-s1").result.current.notice?.text).toBe("Permission granted.");
  });

  it("leaves a lone marker alone: there is no result to show", () => {
    const { result } = render("/settings?grant=SECURITY_READ");
    expect(result.current.notice).toBeNull();
    expect(result.current.search).toBe("?grant=SECURITY_READ");
  });
});
