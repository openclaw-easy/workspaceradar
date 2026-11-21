import { describe, expect, it } from "vitest";
import { formatLongDate } from "../format/date";
import {
  activeUsers,
  emptyUnits,
  exceptionsNote,
  factsText,
  missingScopeFallback,
  readPermission,
  sourceLabel,
  unitLabel,
  unknownReason,
  VERDICT_LABEL,
} from "./securityCopy";

describe("security copy", () => {
  it("never labels an unknown as fine", () => {
    expect(VERDICT_LABEL).toEqual({ RISKY: "Risky", OK: "Fine", UNKNOWN: "Could not tell" });
  });

  it("names the sources as the spec does, the usage report for mail apps, and none for an unknown", () => {
    expect(sourceLabel("TWO_SV", "DEFAULT")).toBe("Google's default");
    expect(sourceLabel("TWO_SV", "POLICY")).toBe("Set in the Admin console");
    expect(sourceLabel("AUTO_FORWARDING", "EVIDENCE")).toBe("Seen in Google's sign-in log");
    expect(sourceLabel("MAIL_APPS", "EVIDENCE")).toBe("Seen in Google's usage report");
    expect(sourceLabel("MAIL_APPS", "NONE")).toBeNull();
  });

  it("says why each unknown is unknown, and that it is unknown for a reason it does not list", () => {
    expect(unknownReason("ORDER_UNKNOWN")).toBe("More than one rule sets this here, and Google did not say which one wins.");
    expect(unknownReason("UNREADABLE_VALUE")).toBe("Google's answer for this setting could not be read.");
    expect(unknownReason("UNRECOGNISED_VALUE")).toBe("Google answered with a value Radar does not know.");
    expect(unknownReason("EDUCATION_DEFAULT")).toBe("Your domain has an Education edition, whose default for this setting Radar cannot tell.");
    expect(unknownReason("SOMETHING_NEW")).toBe("Radar could not tell what applies here.");
    expect(unknownReason(null)).toBe("Radar could not tell what applies here.");
  });

  it("counts people, units and rules in the singular and the plural", () => {
    expect(activeUsers(1)).toBe("1 active user");
    expect(activeUsers(5)).toBe("5 active users");
    expect(emptyUnits(1, false)).toBe("and 1 empty unit");
    expect(emptyUnits(3, false)).toBe("and 3 empty units");
    expect(emptyUnits(3, true)).toBe("3 units, none holding an active user.");
    expect(exceptionsNote(1)).toBe("1 group or licence rule also applies to some people here.");
    expect(exceptionsNote(2)).toBe("2 group or licence rules also apply to some people here.");
  });

  it("writes the root unit in words (ruling 531) and every other path as it is", () => {
    expect(unitLabel("/")).toBe("/ (the top-level organisational unit)");
    expect(unitLabel("/Sales")).toBe("/Sales");
  });

  it("names a missing scope when the answer carries no sentence", () => {
    expect(missingScopeFallback("https://www.googleapis.com/auth/cloud-identity.policies.readonly")).toBe("Radar was not allowed to see settings.");
    expect(missingScopeFallback("https://www.googleapis.com/auth/admin.directory.orgunit.readonly")).toBe("Radar was not allowed to see org units.");
    expect(missingScopeFallback("https://www.googleapis.com/auth/admin.directory.rolemanagement.readonly")).toBe("Radar was not allowed to see admin roles.");
    expect(missingScopeFallback("https://www.googleapis.com/auth/something.new")).toBe("Radar was not given one of the permissions it asked for.");
    expect(missingScopeFallback(undefined)).toBe("Radar was not given one of the permissions it asked for.");
  });

  it("states each check's facts in words, never a verdict, and an unlisted value as Google wrote it", () => {
    expect(factsText("TWO_SV", { enforced: true, enforced_from: "2026-01-05", allowed_sign_in_factor_set: "PASSKEY_ONLY" }, formatLongDate)).toEqual([
      "Enforced from 5 January 2026",
      "methods: passkeys only",
    ]);
    expect(factsText("TWO_SV", { enforced: true }, formatLongDate)).toEqual(["Enforced"]);
    expect(factsText("TWO_SV", { enforced: false, enforced_from: "2027-02-01", allow_enrollment: false }, formatLongDate)).toEqual([
      "Enforced only from 1 February 2027",
      "people cannot turn it on",
    ]);
    expect(factsText("TWO_SV", { enforced: false, allowed_sign_in_factor_set: "NEW_SET" }, formatLongDate)).toEqual(["Not enforced", "methods: NEW_SET"]);
    expect(factsText("AUTO_FORWARDING", { enable_auto_forwarding: false }, formatLongDate)).toEqual(["Automatic forwarding is off"]);
    expect(factsText("AUTO_FORWARDING", { enable_auto_forwarding: true }, formatLongDate)).toEqual(["Forwarding allowed"]);
    expect(factsText("AUTO_FORWARDING", { forwarding_seen: 2 }, formatLongDate)).toEqual(["2 people forward mail outside your domain (Google's sign-in log)"]);
    expect(factsText("MAIL_APPS", { imap: "OFF", pop: "ON" }, formatLongDate)).toEqual(["IMAP off", "POP on"]);
    expect(factsText("MAIL_APPS", {}, formatLongDate)).toEqual([]);
    expect(factsText("THIRD_PARTY_APPS", { access_level: "BLOCK_ALL" }, formatLongDate)).toEqual(["Google says: block all"]);
    expect(factsText("DRIVE_SHARING", { external_sharing_mode: "ALLOWED", allow_publishing_files: true }, formatLongDate)).toEqual([
      "Sharing outside your domain allowed",
      "files can be shared with anyone who has the link",
    ]);
    expect(factsText("DRIVE_SHARING", { external_sharing_mode: "ALLOWED", allow_publishing_files: false }, formatLongDate)).toEqual([
      "Sharing outside your domain allowed",
      "files cannot be shared with anyone who has the link",
    ]);
    expect(factsText("MARKETPLACE", { access_level: "ALLOW_LISTED_APPS", allowlisted_apps: 2 }, formatLongDate)).toEqual([
      "People can install listed apps only",
      "2 apps on the list",
    ]);
    expect(factsText("MARKETPLACE", { access_level: "ALLOW_ALL", allowlisted_apps: 0 }, formatLongDate)).toEqual(["People can install any app"]);
  });

  it("states the read permission in the spec's words", () => {
    expect(readPermission("partly")).toBe("Read settings, org units and admin roles: partly");
  });
});
