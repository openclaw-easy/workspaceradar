/**
 * Every `var(--x)` in the stylesheets must name a token that `tokens.css` actually defines.
 *
 * Why this exists: an undefined custom property does not fail loudly. The browser treats the
 * whole declaration as invalid and silently drops it, so the page still renders, every
 * component test still passes, and the style is simply not there. That is exactly what happened
 * to the dashboard's last-login accuracy note -- it shipped with `var(--border)`, a token that
 * was never defined, so the "neutral rule" its own comment described never rendered at all. No
 * test could see it, because jsdom does not compute layout and nothing asserted on the border.
 *
 * Reading the CSS as text is the only check that can see this class of bug, so that is what
 * this does. A `var(--x, fallback)` still counts as a reference to `--x`: a fallback that
 * silently papers over a misspelled token is the same bug, just harder to spot.
 */
import { readFileSync, readdirSync, statSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";

const SRC = join(__dirname, "..");

function cssFiles(dir: string): string[] {
  return readdirSync(dir).flatMap((name) => {
    const path = join(dir, name);
    if (statSync(path).isDirectory()) return cssFiles(path);
    return name.endsWith(".css") ? [path] : [];
  });
}

function definedTokens(): Set<string> {
  const text = readFileSync(join(SRC, "styles", "tokens.css"), "utf8");
  return new Set([...text.matchAll(/(--[a-z0-9-]+)\s*:/gi)].map((m) => m[1]));
}

describe("design tokens", () => {
  it("defines tokens at all -- otherwise the check below proves nothing", () => {
    // Guard the guard: if tokens.css moved or its syntax changed so this regex found nothing,
    // every reference would look "undefined" and the real assertion would fail for the wrong
    // reason -- or, worse, be deleted as flaky.
    expect(definedTokens().size).toBeGreaterThan(5);
    expect(definedTokens()).toContain("--ink-muted");
  });

  it("every var() in every stylesheet resolves to a defined token", () => {
    const defined = definedTokens();
    const undefinedRefs = cssFiles(SRC).flatMap((file) => {
      const text = readFileSync(file, "utf8");
      return [...text.matchAll(/var\(\s*(--[a-z0-9-]+)/gi)]
        .map((m) => m[1])
        .filter((token) => !defined.has(token))
        .map((token) => `${file.replace(SRC, "src")}: ${token}`);
    });

    expect(undefinedRefs).toEqual([]);
  });
});
