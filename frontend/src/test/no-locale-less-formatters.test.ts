import { readFile } from "node:fs/promises";
import { glob } from "glob";
import { describe, expect, it } from "vitest";
import { hasLocaleLessCall } from "./locale-guard";

/**
 * Ruling C1 guard: every `Intl.NumberFormat`, `Intl.DateTimeFormat`, `toLocaleString` or
 * `toLocaleDateString` call in `src/` must pass an explicit locale (`LOCALE` from
 * `src/lib/locale.ts`, never a scattered literal, and never an explicit `undefined`, which
 * falls back to the system locale exactly like omitting the argument). Left to the system
 * locale, these render differently per machine -- the exact bug shape Batch 1 hit in the
 * backend's `Money.format`, where a JVM default locale rendered euros in Arabic-Indic digits.
 *
 * The detection logic itself lives in `locale-guard.ts` and is unit-tested directly in
 * `locale-guard.test.ts` against known offending and known clean samples -- this file only
 * wires that logic to a real scan of `src/`. See `locale-guard.ts`'s own doc comment for why
 * that split matters: this guard's first version matched only empty-parens calls and missed
 * `toLocaleDateString(undefined, {...})`, the natural way anyone writes a date formatter with
 * options and no locale thought.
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
      if (hasLocaleLessCall(text)) offenders.push(f);
    }
    expect(offenders).toEqual([]);
  });
});
