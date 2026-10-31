import { renderHook, waitFor } from "@testing-library/react";
import type { ReactNode } from "react";
import { MemoryRouter, useLocation } from "react-router";
import { describe, expect, it } from "vitest";
import { useGrantNotice } from "./useGrantNotice";

function render(path: string) {
  const wrapper = ({ children }: { children: ReactNode }) => <MemoryRouter initialEntries={[path]}>{children}</MemoryRouter>;
  return renderHook(() => ({ notice: useGrantNotice(), search: useLocation().search }), { wrapper });
}

describe("useGrantNotice", () => {
  it("returns the notice for ?granted=1 and takes the parameter out of the address, leaving the others", async () => {
    const { result } = render("/home?proposal=p1&granted=1");
    await waitFor(() => expect(result.current.search).toBe("?proposal=p1"));
    expect(result.current.notice).toEqual({ severity: "success", text: "Permission granted. Waiting approvals are running now." });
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
});
