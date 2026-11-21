/** The When group's date: only ever one inside the server's window (scheduled actions spec §1.3). */
import { describe, expect, it } from "vitest";
import type { ScheduleOptionsDto } from "../api/types";
import { chosenDate, inWindow } from "./schedule";

const options: ScheduleOptionsDto = {
  today: "2026-11-21",
  earliest: "2026-11-22",
  latest: "2027-02-19",
  latestReason: "NINETY_DAYS",
  beforeRenewal: "2027-01-25",
  zone: "Europe/Berlin",
  dueTime: "06:00",
};
const ok = { kind: "ok" as const, options };

describe("inWindow", () => {
  it("takes both ends and nothing outside them", () => {
    expect(inWindow("2026-11-22", options)).toBe(true);
    expect(inWindow("2027-02-19", options)).toBe(true);
    expect(inWindow("2026-11-21", options)).toBe(false);
    expect(inWindow("2027-02-20", options)).toBe(false);
  });

  it("refuses what is not a whole ISO date", () => {
    expect(inWindow("", options)).toBe(false);
    expect(inWindow("2026-12-1", options)).toBe(false);
    expect(inWindow("15/12/2026", options)).toBe(false);
  });
});

describe("chosenDate", () => {
  it("is undefined for Now, whatever the options", () => {
    expect(chosenDate({ kind: "now" }, { kind: "loading" }, false)).toBeUndefined();
    expect(chosenDate({ kind: "now" }, { kind: "unavailable" }, false)).toBeUndefined();
  });

  it("is null when nothing can be sent: nothing chosen, options unread, a date outside the window", () => {
    expect(chosenDate(null, ok, true)).toBeNull();
    expect(chosenDate({ kind: "date", date: "2026-12-15" }, { kind: "loading" }, false)).toBeNull();
    expect(chosenDate({ kind: "date", date: "2026-12-15" }, { kind: "renewalPassed" }, false)).toBeNull();
    expect(chosenDate({ kind: "date", date: "2027-03-01" }, ok, false)).toBeNull();
    expect(chosenDate({ kind: "date", date: "" }, ok, false)).toBeNull();
  });

  it("gives a date inside the window", () => {
    expect(chosenDate({ kind: "date", date: "2026-12-15" }, ok, false)).toBe("2026-12-15");
  });

  it("gives the week before renewal only while it is offered and the server sent one inside the window", () => {
    expect(chosenDate({ kind: "beforeRenewal" }, ok, true)).toBe("2027-01-25");
    expect(chosenDate({ kind: "beforeRenewal" }, ok, false)).toBeNull();
    expect(chosenDate({ kind: "beforeRenewal" }, { kind: "ok", options: { ...options, beforeRenewal: null } }, true)).toBeNull();
    expect(chosenDate({ kind: "beforeRenewal" }, { kind: "ok", options: { ...options, beforeRenewal: "2027-03-01" } }, true)).toBeNull();
  });
});
