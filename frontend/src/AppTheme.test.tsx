/**
 * The scheme follows the system setting, from the first render, and while the page is open.
 */
import { useTheme } from "@mui/material";
import { act, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { AppTheme, PREFERS_DARK } from "./AppTheme";

function Mode() {
  return <p>{useTheme().palette.mode}</p>;
}

/** A `matchMedia` whose dark-scheme query answers [dark], and which can be flipped later. */
function stubSystemScheme(dark: boolean) {
  const listeners = new Set<(event: { matches: boolean }) => void>();
  const state = { dark };
  vi.stubGlobal(
    "matchMedia",
    vi.fn((query: string) => ({
      get matches() {
        return query === PREFERS_DARK && state.dark;
      },
      media: query,
      addEventListener: (_: string, listener: (event: { matches: boolean }) => void) => listeners.add(listener),
      removeEventListener: (_: string, listener: (event: { matches: boolean }) => void) => listeners.delete(listener),
    })),
  );
  return {
    flip(next: boolean) {
      state.dark = next;
      for (const listener of listeners) listener({ matches: next });
    },
  };
}

describe("AppTheme", () => {
  afterEach(() => vi.unstubAllGlobals());

  it("renders dark from the very first render when the system asks for dark", () => {
    stubSystemScheme(true);
    const seen: string[] = [];
    function Record() {
      seen.push(useTheme().palette.mode);
      return null;
    }
    render(
      <AppTheme>
        <Record />
      </AppTheme>,
    );
    // Never light first: a light frame before the dark one is the flash this avoids.
    expect(seen[0]).toBe("dark");
    expect(new Set(seen)).toEqual(new Set(["dark"]));
    expect(getComputedStyle(document.documentElement).colorScheme).toBe("dark");
  });

  it("renders light when the system asks for light", () => {
    stubSystemScheme(false);
    render(
      <AppTheme>
        <Mode />
      </AppTheme>,
    );
    expect(screen.getByText("light")).toBeInTheDocument();
    expect(getComputedStyle(document.documentElement).colorScheme).toBe("light");
  });

  it("renders light in a browser that cannot answer the query", () => {
    vi.stubGlobal("matchMedia", undefined);
    render(
      <AppTheme>
        <Mode />
      </AppTheme>,
    );
    expect(screen.getByText("light")).toBeInTheDocument();
  });

  it("follows the system setting when it changes while the page is open", () => {
    const system = stubSystemScheme(false);
    render(
      <AppTheme>
        <Mode />
      </AppTheme>,
    );
    act(() => system.flip(true));
    expect(screen.getByText("dark")).toBeInTheDocument();
    act(() => system.flip(false));
    expect(screen.getByText("light")).toBeInTheDocument();
  });
});
