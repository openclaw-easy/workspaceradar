import { readFile } from "node:fs/promises";
import { glob } from "glob";
import { describe, expect, it } from "vitest";
import { colourLiterals, toneDarkUses } from "./colour-guard";

/**
 * Every colour a screen uses comes from the theme, so it changes with the scheme. The dark
 * scheme (2026-11-07) made this a rule: a literal colour renders the same on a dark ground as on
 * a light one, which is exactly how a dark scheme goes wrong without any test noticing.
 *
 * Allowed: `theme.ts` itself, and the files that draw on a brand surface (the gradient, or the
 * landing page's ink), which is the same in both schemes, so white on it is right in both (`theme.test.tsx` measures it).
 * The file-list assertion is deliberate: a glob that matches nothing passes vacuously.
 */
const ON_THE_GRADIENT = [
  "src/screens/Connect.tsx",
  "src/screens/RadarScope.tsx",
  "src/screens/SavingsHero.tsx",
  "src/screens/Logo.tsx",
];

async function sources() {
  const files = (await glob("src/**/*.{ts,tsx}", { ignore: ["**/*.test.*", "src/test/**"] })).sort();
  expect(files.length).toBeGreaterThan(20);
  return files;
}

describe("colours come from the theme", () => {
  it("finds no literal colour outside the theme and the gradient surfaces", async () => {
    const files = await sources();
    for (const allowed of ON_THE_GRADIENT) expect(files).toContain(allowed);

    const offenders: string[] = [];
    for (const file of files) {
      if (file === "src/theme.ts" || ON_THE_GRADIENT.includes(file)) continue;
      for (const line of colourLiterals(await readFile(file, "utf8"))) offenders.push(`${file}: ${line}`);
    }
    expect(offenders).toEqual([]);
  });

  it("sets status-coloured text through toneText, never a tone's dark shade", async () => {
    const offenders: string[] = [];
    for (const file of await sources()) {
      if (file === "src/theme.ts") continue;
      for (const line of toneDarkUses(await readFile(file, "utf8"))) offenders.push(`${file}: ${line}`);
    }
    expect(offenders).toEqual([]);
  });
});
