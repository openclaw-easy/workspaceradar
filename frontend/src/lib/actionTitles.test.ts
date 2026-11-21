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

const FIXTURE: { cases: Case[]; csvColumns: string[] } = JSON.parse(readFileSync(join(__dirname, "action-titles.fixture.json"), "utf8"));

describe("actionTitle, as the CSV export says it", () => {
  it("covers every kind", () => {
    expect(new Set(FIXTURE.cases.map((c) => c.kind))).toEqual(
      new Set(["RELEASE_LICENCE", "SUSPEND_USER", "REASSIGN_LICENCE", "UNSUSPEND_USER", "REVIEW", "TRANSFER_DATA"]),
    );
  });

  it.each(FIXTURE.cases)("$kind $outcome $reason $skuName is \"$title\"", (c) => {
    expect(actionTitle(c)).toBe(c.title);
  });
});

// Scheduled actions spec §5.4: the server's CSV columns, pinned in the same fixture (`ActionCsv.COLUMNS`).
describe("the action log CSV's columns", () => {
  it("end with scheduled_for, so a spreadsheet built on the earlier file keeps its columns", () => {
    expect(FIXTURE.csvColumns.at(-1)).toBe("scheduled_for");
    expect(FIXTURE.csvColumns.slice(0, -1)).not.toContain("scheduled_for");
    expect(new Set(FIXTURE.csvColumns).size).toBe(FIXTURE.csvColumns.length);
  });

  it("name every field an action row shows, the date included", () => {
    expect(FIXTURE.csvColumns).toEqual(expect.arrayContaining(["action", "account", "outcome", "approved_by", "approved_at", "action_id", "proposal_id", "scheduled_for"]));
  });
});
