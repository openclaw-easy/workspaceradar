import { renderHook, waitFor } from "@testing-library/react";
import type { ReactNode } from "react";
import { MemoryRouter, useLocation } from "react-router";
import { describe, expect, it } from "vitest";
import { useGrantNotice } from "./useGrantNotice";

function render(path: string, feature?: "SECURITY_READ") {
  const wrapper = ({ children }: { children: ReactNode }) => <MemoryRouter initialEntries={[path]}>{children}</MemoryRouter>;
  return renderHook(() => ({ notice: useGrantNotice(feature), search: useLocation().search }), { wrapper });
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

  it("leaves a lone marker alone: there is no result to show", () => {
    const { result } = render("/settings?grant=SECURITY_READ");
    expect(result.current.notice).toBeNull();
    expect(result.current.search).toBe("?grant=SECURITY_READ");
  });
});
