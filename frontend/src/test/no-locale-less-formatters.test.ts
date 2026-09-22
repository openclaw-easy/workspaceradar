import { readFile } from "node:fs/promises";
import { glob } from "glob";
import { describe, expect, it } from "vitest";

/**
 * Ruling C1 guard: every `Intl.NumberFormat`, `Intl.DateTimeFormat`, `toLocaleString` or
 * `toLocaleDateString` call in `src/` must pass an explicit locale (`LOCALE` from
 * `src/lib/locale.ts`, never a scattered literal). Left to the system locale, these render
 * differently per machine -- the exact bug shape Batch 1 hit in the backend's `Money.format`,
 * where a JVM default locale rendered euros in Arabic-Indic digits.
 *
 * The file-list assertion below is deliberate: a glob that matches nothing would let this guard
 * pass vacuously, which has bitten this project twice already.
 */
describe("no formatter relies on the machine's locale", () => {
  it("scans a non-empty file list and finds no locale-less formatter call", async () => {
    const files = await glob("src/**/*.{ts,tsx}", { ignore: ["**/*.test.*"] });

    expect(files.length).toBeGreaterThan(0);

    const offenders: string[] = [];
    for (const f of files) {
      const text = await readFile(f, "utf8");
      if (/\.toLocale(String|DateString|TimeString)\(\s*\)/.test(text)) offenders.push(f);
      if (/new Intl\.\w+\(\s*\)/.test(text)) offenders.push(f);
    }
    expect(offenders).toEqual([]);
  });
});
