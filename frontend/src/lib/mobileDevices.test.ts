import { describe, expect, it } from "vitest";
import type { MobileDeviceDto } from "../api/types";
import {
  compromisedText,
  deviceNotes,
  deviceText,
  encryptionText,
  factLines,
  filterEmpty,
  filtered,
  initialFilter,
  lastSyncText,
  noneMatchedText,
  partialText,
  refusedText,
  seatDevicesText,
  statusText,
  summaryText,
} from "./mobileDevices";

function device(over: Partial<MobileDeviceDto> = {}): MobileDeviceDto {
  return {
    seatId: "s1", email: "a@x.test", accountState: "ACTIVE", type: "ANDROID", model: null, os: null, status: "APPROVED", lastSyncOn: null,
    compromised: "UNKNOWN", encryption: "UNKNOWN", stale: false, onLeaver: false, reviewId: null, ...over,
  };
}

describe("mobile devices copy", () => {
  it("the device falls back to its kind when the model and system are unknown", () => {
    expect(deviceText(device({ model: "Pixel 8", os: "Android 15" }))).toBe("Pixel 8, Android 15");
    expect(deviceText(device({ type: "IOS" }))).toBe("iPhone or iPad");
    expect(deviceText(device({ type: "OTHER", os: "Symbian" }))).toBe("Symbian");
  });

  it("unknown flags say nothing beside a device, never 'fine'", () => {
    expect(deviceNotes(device())).toEqual([]);
    expect(deviceNotes(device({ accountState: "SUSPENDED", status: "WIPED" }))).toEqual(["Suspended account"]);
    expect(deviceNotes(device({ compromised: "COMPROMISED", encryption: "NOT_ENCRYPTED", stale: true }))).toEqual([
      "Marked compromised", "Not encrypted", "Not synced for 90 days",
    ]);
    expect(compromisedText("UNKNOWN")).toBe("Not known");
    expect(encryptionText("UNSUPPORTED")).toBe("Encryption not supported");
    expect(encryptionText("UNKNOWN")).toBe("Not known");
    expect(statusText("UNKNOWN")).toBe("Status not known");
    expect(statusText("UNPROVISIONED")).toBe("No longer managed");
    expect(lastSyncText(null)).toBe("Not known");
  });

  it("the summary and facts count in plain words, with at least for a partial read", () => {
    const c = { devices: 1, people: 1, onLeavers: 2, compromised: 0, pending: 1, stale: 0, notEncrypted: 3, unmatched: 1, atLeast: false };
    expect(summaryText(c, null)).toBe("1 phone or tablet for 1 person.");
    expect(factLines(c)).toEqual([
      "2 devices are still listed for suspended or archived people and not wiped.",
      "1 device is waiting for your approval in the Admin console.",
      "3 devices are not encrypted.",
      "1 device belongs to an address Radar does not find in your directory, so it is not listed here.",
    ]);
    expect(factLines({ ...c, atLeast: true })[0]).toBe("At least 2 devices are still listed for suspended or archived people and not wiped.");
  });

  it("filters, and the filter a screen opens on", () => {
    const list = [device({ seatId: "a", onLeaver: true, accountState: "SUSPENDED" }), device({ seatId: "b", status: "PENDING" }), device({ seatId: "c", stale: true }), device({ seatId: "d", accountState: "ARCHIVED", status: "WIPED" })];
    expect(filtered(list, "attention").map((d) => d.seatId)).toEqual(["a", "b"]);
    expect(filtered(list, "leavers").map((d) => d.seatId)).toEqual(["a", "d"]);
    expect(filtered(list, "stale").map((d) => d.seatId)).toEqual(["c"]);
    expect(filtered(list, "pending").map((d) => d.seatId)).toEqual(["b"]);
    expect(filtered(list, "all")).toHaveLength(4);
    expect(initialFilter(list)).toBe("attention");
    expect(initialFilter([device()])).toBe("all");
    expect(filterEmpty("all")).toMatch(/not proof/);
    expect(filterEmpty("leavers")).toMatch(/suspended or archived/);
  });

  it("the partial note by reason, and the none-matched line (review M-2, I-1)", () => {
    expect(partialText("PAGE_CAP")).toMatch(/^Google's list was longer/);
    expect(partialText("TIME_BUDGET")).toMatch(/^Radar could not read all/);
    expect(partialText(null)).toMatch(/^Radar could not read all/);
    expect(noneMatchedText(1, false)).toBe("Google lists 1 phone or tablet. None belongs to an address in your directory, so Radar cannot say whose it is.");
  });

  it("refusals by code, and People's line", () => {
    expect(refusedText("PERMISSION_DENIED")).toMatch(/permission is missing or was removed/);
    expect(refusedText("REFUSED:HTTP_403:SERVICE_DISABLED")).toMatch(/That is ours to fix/);
    expect(refusedText(null)).toMatch(/mobile device privilege/);
    expect(seatDevicesText(1, false)).toBe("1 phone or tablet");
    expect(seatDevicesText(3, true)).toBe("At least 3 phones or tablets");
  });
});
