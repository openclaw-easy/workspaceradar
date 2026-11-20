/**
 * The Activity list's action titles, pinned to a fixture the server's CSV export test reads too
 * (`ActionTextTest`), so the downloaded file says what the screen says, word for word.
 */
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import type { ActionDto } from "../api/types";
import { actionTitle } from "./actions";

type Case = Pick<ActionDto, "kind" | "skuName" | "outcome" | "reason"> & { title: string };

const FIXTURE: { cases: Case[] } = JSON.parse(readFileSync(join(__dirname, "action-titles.fixture.json"), "utf8"));

describe("actionTitle, as the CSV export says it", () => {
  it("covers every kind", () => {
    expect(new Set(FIXTURE.cases.map((c) => c.kind))).toEqual(
      new Set(["RELEASE_LICENCE", "SUSPEND_USER", "REASSIGN_LICENCE", "UNSUSPEND_USER", "REVIEW"]),
    );
  });

  it.each(FIXTURE.cases)("$kind $outcome $reason $skuName is \"$title\"", (c) => {
    expect(actionTitle(c)).toBe(c.title);
  });
});
