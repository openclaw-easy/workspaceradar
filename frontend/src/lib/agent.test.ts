import { describe, expect, it } from "vitest";
import type { ChangeLineKind, FindingKind, ProposalDto, ProposalKind } from "../api/types";
import {
  changeHref,
  changeLabel,
  decisionErrorText,
  figureText,
  filterFor,
  FINDING_ORDER,
  SETTINGS_FINDING_KINDS,
  DRIVE_FINDING_KINDS,
  DEVICE_FINDING_KINDS,
  GROUPS_FINDING_KINDS,
  findingHref,
  findingCountLabel,
  findingLabel,
  messageStatus,
  nextRunText,
  planRealisable,
  preferenceKindText,
  preferenceValueText,
  proposalCreateErrorText,
  proposalStateText,
  proposalTitle,
  realisableOn,
  unpricedAddOnNote,
  isOfferedRoutine,
  ROUTINE_ORDER,
  routineLabel,
  routineUnavailableText,
  routineWhat,
  watchHref,
  watchLabel,
} from "./agent";

const FINDING_KINDS: FindingKind[] = [
  "DORMANT_SEAT",
  "SUSPENDED_STILL_LICENSED",
  "NEVER_USED_LICENCE",
  "AT_RISK_BEFORE_RENEWAL",
  "UNUSED_AI_ADDON",
  "ADDON_ON_IDLE_SEAT",
  "UNASSIGNED_SEAT",
  "SHARED_MAILBOX_ON_PAID_SEAT",
  "EDITION_OVERSIZED",
  "MAIL_FORWARDED_OUTSIDE",
  "NO_2SV",
  "ADMIN_ROLE",
  "THIRD_PARTY_APP",
  "SETTING_2SV_NOT_ENFORCED",
  "SETTING_FORWARDING_OUTSIDE",
  "SETTING_MAIL_APPS_UNUSED",
  "SETTING_DRIVE_PUBLIC_LINKS",
  "SETTING_MARKETPLACE_ANY_APP",
  "ADMIN_ROLE_VIA_GROUP",
  "NEW_USER",
  "USER_GONE",
  "SOLE_SUPER_ADMIN",
  "SUPER_ADMIN_NOT_SIGNING_IN",
  "ADMIN_NO_PASSKEY",
  "SUPER_ADMIN_NO_RECOVERY",
  "MAIL_DNS_GAP",
  "DRIVE_FILES_PUBLIC",
  "DEVICE_ON_LEAVER",
  "DEVICE_COMPROMISED",
  "GROUP_OPEN_TO_INTERNET",
  "GROUP_OUTSIDE_MEMBERS",
  "GROUP_OWNED_BY_LEAVERS",
];
const CHANGE_KINDS: ChangeLineKind[] = [
  "BECAME_DORMANT",
  "RETURNED_TO_ACTIVITY",
  "NOW_COUNTED_ACTIVE",
  "RELEASED",
  "NEW_USERS",
  "USERS_GONE",
  "NEW_ADMIN_ROLES",
  "NEW_OUTSIDE_FORWARDING",
];
const PROPOSAL_KINDS: ProposalKind[] = ["RELEASE_LICENCE", "SUSPEND_USER", "UNSUSPEND_USER", "REASSIGN_LICENCE", "REVIEW"];

function looksFinished(label: string) {
  expect(label.trim().length).toBeGreaterThan(0);
  expect(label).not.toContain("--");
  expect(label).not.toMatch(/undefined|null|NaN/);
}

describe("agent labels", () => {
  it("has a label for every finding kind, change kind and proposal kind", () => {
    for (const k of FINDING_KINDS) {
      looksFinished(findingLabel(k));
      looksFinished(findingCountLabel(k, 1));
      looksFinished(findingCountLabel(k, 5));
      looksFinished(watchLabel(k, 1));
      looksFinished(watchLabel(k, 2));
    }
    for (const k of CHANGE_KINDS) {
      looksFinished(changeLabel(k, 1));
      looksFinished(changeLabel(k, 3));
    }
    for (const k of PROPOSAL_KINDS) {
      looksFinished(proposalTitle(k, "Business Standard"));
      looksFinished(proposalTitle(k, null));
    }
  });

  it("names the three hygiene-extras kinds as facts, orders them and sends them to Security (spec 2026-11-20)", () => {
    expect(findingCountLabel("ADMIN_NO_PASSKEY", 1)).toBe("1 admin account without a passkey or security key");
    expect(findingCountLabel("ADMIN_NO_PASSKEY", 3)).toBe("3 admin accounts without a passkey or security key");
    expect(findingCountLabel("SUPER_ADMIN_NO_RECOVERY", 1)).toBe("1 super admin without a recovery email or phone");
    expect(findingCountLabel("SUPER_ADMIN_NO_RECOVERY", 2)).toBe("2 super admins without a recovery email or phone");
    // One finding per domain, however many gaps it has: the chip counts domains (Batch C review).
    expect(findingCountLabel("MAIL_DNS_GAP", 1)).toBe("1 domain with gaps in its mail DNS");
    expect(findingCountLabel("MAIL_DNS_GAP", 2)).toBe("2 domains with gaps in their mail DNS");
    for (const k of ["ADMIN_NO_PASSKEY", "SUPER_ADMIN_NO_RECOVERY", "MAIL_DNS_GAP"] as const) {
      expect(findingHref(k)).toBe("/security");
      expect(FINDING_ORDER).toContain(k);
      expect(findingLabel(k)).not.toMatch(/risk|danger|threat|alert|warning|breach|urgent/i);
    }
    // Every kind the server sends has a chip place, exactly once.
    expect([...FINDING_ORDER].sort()).toEqual([...FINDING_KINDS].sort());
  });

  it("names the device kinds plainly and sends them to Security's phones (mobile devices spec §5)", () => {
    expect(findingCountLabel("DEVICE_ON_LEAVER", 1)).toBe("1 suspended or archived account still on a phone or tablet");
    expect(findingCountLabel("DEVICE_ON_LEAVER", 2)).toBe("2 suspended or archived accounts still on a phone or tablet");
    expect(findingCountLabel("DEVICE_COMPROMISED", 1)).toBe("1 person with a compromised phone or tablet");
    for (const k of DEVICE_FINDING_KINDS) {
      expect(findingHref(k)).toBe("/security#phones");
      expect(FINDING_ORDER).toContain(k);
    }
  });

  it("keeps the hygiene labels factual", () => {
    expect(findingLabel("NO_2SV")).toBe("without 2-step verification");
    expect(findingLabel("ADMIN_ROLE")).toBe("admin roles");
    expect(findingLabel("THIRD_PARTY_APP")).toBe("third-party apps authorised");
    expect(findingCountLabel("SOLE_SUPER_ADMIN", 1)).toBe("1 sole super admin");
    expect(findingCountLabel("SUPER_ADMIN_NOT_SIGNING_IN", 1)).toBe("1 super admin not signing in");
    expect(findingCountLabel("SUPER_ADMIN_NOT_SIGNING_IN", 2)).toBe("2 super admins not signing in");
    expect(findingHref("SOLE_SUPER_ADMIN")).toBe("/security");
    expect(findingHref("SUPER_ADMIN_NOT_SIGNING_IN")).toBe("/security");
    expect(FINDING_ORDER).toEqual(expect.arrayContaining(["SOLE_SUPER_ADMIN", "SUPER_ADMIN_NOT_SIGNING_IN"]));
    for (const k of ["NO_2SV", "ADMIN_ROLE", "THIRD_PARTY_APP", "MAIL_FORWARDED_OUTSIDE"] as const) {
      expect(findingLabel(k)).not.toMatch(/risk|danger|threat|alert|warning|breach|urgent/i);
    }
  });

  it("names the six settings kinds, orders them, and links them to Security (final review 9)", () => {
    const settings = SETTINGS_FINDING_KINDS;
    expect(settings).toEqual([
      "SETTING_2SV_NOT_ENFORCED",
      "SETTING_FORWARDING_OUTSIDE",
      "SETTING_MAIL_APPS_UNUSED",
      "SETTING_DRIVE_PUBLIC_LINKS",
      "SETTING_MARKETPLACE_ANY_APP",
      "ADMIN_ROLE_VIA_GROUP",
    ]);
    expect(FINDING_ORDER).toEqual(expect.arrayContaining([...settings]));
    expect(new Set(FINDING_ORDER).size).toBe(FINDING_ORDER.length);
    expect(findingCountLabel("SETTING_2SV_NOT_ENFORCED", 1)).toBe("1 setting not enforcing 2-step verification");
    expect(findingCountLabel("SETTING_DRIVE_PUBLIC_LINKS", 2)).toBe("2 settings allowing public Drive links");
    expect(findingCountLabel("ADMIN_ROLE_VIA_GROUP", 1)).toBe("1 finding of admin roles held by groups");
    expect(findingLabel("SETTING_MARKETPLACE_ANY_APP")).toBe("settings allowing any Marketplace app");
    for (const k of settings.filter((k) => k !== "ADMIN_ROLE_VIA_GROUP")) expect(findingHref(k)).toBe("/security#settings-audit");
    expect(findingHref("ADMIN_ROLE_VIA_GROUP")).toBe("/security#admin-roles");
    for (const k of settings) expect(findingLabel(k)).not.toMatch(/risk|danger|threat|alert|warning|breach|urgent/i);
  });

  it("names the Drive sharing kind in spec §6.4's words and opens Security's section (Drive sharing spec)", () => {
    expect(findingCountLabel("DRIVE_FILES_PUBLIC", 1)).toBe("1 person with files open to anyone");
    expect(findingCountLabel("DRIVE_FILES_PUBLIC", 3)).toBe("3 people with files open to anyone");
    expect(findingHref("DRIVE_FILES_PUBLIC")).toBe("/security#drive-sharing");
    expect(DRIVE_FINDING_KINDS).toEqual(["DRIVE_FILES_PUBLIC"]);
    expect(FINDING_ORDER).toContain("DRIVE_FILES_PUBLIC");
    expect(preferenceValueText({ kind: "IGNORE_KIND", value: "DRIVE_FILES_PUBLIC", label: "x" })).toBe("People with files open to anyone");
    expect(findingLabel("DRIVE_FILES_PUBLIC")).not.toMatch(/risk|danger|threat|alert|warning|breach|urgent/i);
  });

  it("counts in the singular and the plural", () => {
    expect(changeLabel("BECAME_DORMANT", 1)).toBe("1 seat became inactive");
    expect(changeLabel("BECAME_DORMANT", 3)).toBe("3 seats became inactive");
    expect(changeLabel("RELEASED", 2)).toBe("2 licences released");
    expect(changeLabel("NEW_OUTSIDE_FORWARDING", 1)).toBe("1 account started forwarding mail outside the domain");
    expect(watchLabel("NO_2SV", 1)).toBe("1 account without 2-step verification");
    expect(watchLabel("ADMIN_ROLE", 2)).toBe("2 admin roles");
    expect(watchLabel("AT_RISK_BEFORE_RENEWAL", 4)).toBe("4 seats likely unused by renewal");
  });

  it("says on the never-used line how many seats were never signed in to", () => {
    expect(watchLabel("NEVER_USED_LICENCE", 3, 2)).toBe("3 licences never used (2 seats were never signed in to)");
    expect(watchLabel("NEVER_USED_LICENCE", 1, 1)).toBe("1 licence never used (1 seat was never signed in to)");
    expect(watchLabel("NEVER_USED_LICENCE", 2, 0)).toBe("2 licences never used");
    expect(watchLabel("NEVER_USED_LICENCE", 2)).toBe("2 licences never used");
  });

  it("says one add-on in the singular on its watch line (final review minor 2)", () => {
    // The default branch, which the add-on line is the first to reach with a count of one.
    expect(watchLabel("ADDON_ON_IDLE_SEAT", 1)).toBe("1 add-on on an idle account");
    expect(watchLabel("ADDON_ON_IDLE_SEAT", 3)).toBe("3 add-ons on idle accounts");
  });

  it("counts findings in the singular and the plural", () => {
    expect(findingCountLabel("DORMANT_SEAT", 1)).toBe("1 inactive seat");
    expect(findingCountLabel("DORMANT_SEAT", 4)).toBe("4 inactive seats");
    expect(findingCountLabel("NO_2SV", 1)).toBe("1 without 2-step verification");
  });

  it("reads a plan as when its savings can be had", () => {
    expect(planRealisable("FLEXIBLE")).toBe("NOW");
    expect(planRealisable("ANNUAL_COMMITMENT")).toBe("AT_RENEWAL");
    expect(planRealisable("UNKNOWN")).toBe("UNKNOWN_PLAN");
  });

  it("never reads an add-on release on the declared plan (ruling 197)", () => {
    expect(realisableOn({ realisable: "UNKNOWN_PLAN", addOn: true }, "FLEXIBLE")).toBe("UNKNOWN_PLAN");
    expect(realisableOn({ realisable: "UNKNOWN_PLAN", addOn: true }, "ANNUAL_COMMITMENT")).toBe("UNKNOWN_PLAN");
    expect(realisableOn({ realisable: "NONE", addOn: true }, "FLEXIBLE")).toBe("NONE");
    expect(realisableOn({ realisable: "UNKNOWN_PLAN" }, "FLEXIBLE")).toBe("NOW");
    const fig = { monthlyMinor: 1000, currency: "EUR" as const, provenance: "ADMIN_DECLARED" as const };
    // Whatever a caller passes, an add-on's figure takes no plan's timing.
    expect(figureText({ ...fig, realisable: "AT_RENEWAL", addOn: true })).toBe("10.00 EUR a month, if the add-on is billed flexibly");
    expect(figureText({ ...fig, realisable: "NOW", addOn: true, addOnCount: 2 })).toBe("10.00 EUR a month, if the add-ons are billed flexibly");
  });

  it("names the licence a release is for", () => {
    expect(proposalTitle("RELEASE_LICENCE", "Business Plus")).toBe("Release the Business Plus licence");
    expect(proposalTitle("RELEASE_LICENCE", null)).toBe("Release the licence");
    expect(proposalTitle("REVIEW", null)).toBe("Review in the Admin console");
  });

  it("titles a review by the finding it is about, and keeps the general title when it does not know which", () => {
    expect(proposalTitle("REVIEW", null, "SOLE_SUPER_ADMIN")).toBe("Review who can administer the domain");
    expect(proposalTitle("REVIEW", null, "USER_GONE")).toBe("Review an account that left the directory");
    expect(proposalTitle("REVIEW", null, "NO_2SV")).toBe("Review 2-step verification");
    expect(proposalTitle("REVIEW", null, "MAIL_FORWARDED_OUTSIDE")).toBe("Review mail forwarded outside the domain");
    // A kind no review is made from: the general title, never an empty one.
    expect(proposalTitle("REVIEW", null, "NEW_USER")).toBe("Review in the Admin console");
    // Only a review takes its title from the finding.
    expect(proposalTitle("RELEASE_LICENCE", "Business Plus", "DORMANT_SEAT")).toBe("Release the Business Plus licence");
  });
});

describe("add-on findings", () => {
  it("labels and links the add-on finding", () => {
    expect(findingCountLabel("ADDON_ON_IDLE_SEAT", 1)).toBe("1 add-on on an idle account");
    expect(findingCountLabel("ADDON_ON_IDLE_SEAT", 3)).toBe("3 add-ons on idle accounts");
    expect(findingHref("ADDON_ON_IDLE_SEAT")).toBe("/people");
  });

  it("says how to get a figure only on an unpriced add-on finding", () => {
    expect(unpricedAddOnNote("ADDON_ON_IDLE_SEAT", null)).toBe("set a price in Settings to see what it costs");
    expect(unpricedAddOnNote("ADDON_ON_IDLE_SEAT", 900)).toBeNull();
    expect(unpricedAddOnNote("DORMANT_SEAT", null)).toBeNull();
  });
});

describe("now counted as active", () => {
  it("words a seat now counted as active as the briefing does", () => {
    expect(changeLabel("NOW_COUNTED_ACTIVE", 1)).toBe("1 seat now counted as active: reads mail in a mail app");
    expect(changeLabel("NOW_COUNTED_ACTIVE", 3)).toBe("3 seats now counted as active: read mail in a mail app");
    expect(filterFor("NOW_COUNTED_ACTIVE")).toBe("ACTIVE");
  });
});

describe("agent links", () => {
  it("opens People on the matching filter where one exists", () => {
    expect(filterFor("BECAME_DORMANT")).toBe("DORMANT");
    expect(filterFor("RETURNED_TO_ACTIVITY")).toBe("ACTIVE");
    expect(filterFor("NEW_USERS")).toBeNull();
    expect(changeHref("BECAME_DORMANT")).toBe("/people?filter=DORMANT");
    expect(changeHref("NEW_ADMIN_ROLES")).toBe("/security");
    expect(changeHref("USERS_GONE")).toBeNull();
    for (const k of CHANGE_KINDS) changeHref(k);
  });

  it("links watch lines and finding chips to where they can be looked at", () => {
    expect(watchHref("AT_RISK_BEFORE_RENEWAL")).toBe("/people?filter=AT_RISK_BEFORE_RENEWAL");
    expect(watchHref("NEVER_USED_LICENCE")).toBe("/people?filter=NEVER_USED");
    expect(watchHref("NO_2SV")).toBe("/security");
    expect(findingHref("DORMANT_SEAT")).toBe("/people?filter=DORMANT");
    expect(findingHref("SUSPENDED_STILL_LICENSED")).toBe("/people?filter=DORMANT_SUSPENDED");
    expect(findingHref("UNUSED_AI_ADDON")).toBe("/people/ai");
    expect(findingHref("NEW_USER")).toBeNull();
    for (const k of FINDING_KINDS) findingHref(k);
  });
});

describe("decisionErrorText", () => {
  it("says each refusal in plain words", () => {
    expect(decisionErrorText("ALREADY_DECIDED")).toBe("Already decided.");
    expect(decisionErrorText("EXPIRED")).toBe("This proposal expired; it will come back if the situation persists.");
    expect(decisionErrorText("ACTIONS_UNAVAILABLE")).toBe("Approved actions are switched off right now. Nothing was changed.");
    expect(decisionErrorText("REASON_TOO_LONG")).toBe("Keep the reason under 200 characters.");
    expect(decisionErrorText("PAID_FEATURE")).toBe("Part of WorkspaceRadar Paid.");
    expect(decisionErrorText("NOT_UNDOABLE")).toBe("This can't be undone any more: the window has passed or the seat changed since.");
    expect(decisionErrorText("ALREADY_PROPOSED")).toBe("An undo for this already exists. Look for it under Activity.");
    for (const r of ["NOT_A_REVIEW", "NOT_APPROVABLE", "SNOOZE_DAYS_OUT_OF_RANGE", "SOMETHING_NEW", null]) {
      looksFinished(decisionErrorText(r));
    }
  });
});

const proposal = (over: Partial<ProposalDto> = {}): Pick<ProposalDto, "monthlyMinor" | "currency" | "realisable" | "provenance"> => ({
  monthlyMinor: 1440,
  currency: "EUR",
  realisable: "NOW",
  provenance: "ADMIN_DECLARED",
  ...over,
});

describe("figureText", () => {
  it("states the currency, the month and when the saving can be had", () => {
    expect(figureText(proposal())).toBe("14.40 EUR a month");
    expect(figureText(proposal({ realisable: "AT_RENEWAL" }))).toBe("14.40 EUR a month at renewal if you renew for fewer licences");
    expect(figureText(proposal({ realisable: "UNKNOWN_PLAN" }))).toBe("14.40 EUR a month, if you're on the Flexible plan");
    expect(figureText(proposal({ provenance: "LIST_PRICE_ESTIMATE" }))).toBe("14.40 EUR a month (estimate)");
  });

  it("shows no figure where there is none, never a zero", () => {
    expect(figureText(proposal({ monthlyMinor: null }))).toBeNull();
    expect(figureText(proposal({ currency: null }))).toBeNull();
    expect(figureText(proposal({ realisable: "NONE" }))).toBeNull();
  });
});

describe("nextRunText", () => {
  it("says the first email goes soon, or when the next one goes", () => {
    expect(nextRunText({ firstSendSoon: true, nextRunAt: "2026-11-02T07:00:00Z" })).toBe("First briefing within 15 minutes");
    expect(nextRunText({ kind: "CHANGES", firstSendSoon: true, nextRunAt: null })).toBe("First email within 15 minutes");
    expect(nextRunText({ firstSendSoon: false, nextRunAt: "2026-11-02T07:00:00Z" })).toMatch(/^Next: Monday 2 November at \d\d:\d\d/);
    expect(nextRunText({ firstSendSoon: false, nextRunAt: null })).toBeNull();
  });

  it("states the time in the tenant's zone, and names the zone", () => {
    const at = { firstSendSoon: false, nextRunAt: "2026-11-02T06:00:00Z" };
    expect(nextRunText(at, "Europe/Berlin")).toBe("Next: Monday 2 November at 07:00 CET");
    expect(nextRunText(at, "America/New_York")).toMatch(/^Next: Monday 2 November at 01:00 /);
  });

  it("falls back to the browser's zone for a zone it does not know, rather than throwing", () => {
    expect(nextRunText({ firstSendSoon: false, nextRunAt: "2026-11-02T06:00:00Z" }, "Mars/Olympus")).toMatch(/^Next: Monday 2 November at /);
  });
});

describe("routines in words", () => {
  it("offers and explains only the routines with content of their own, in the order Settings lists them", () => {
    expect(ROUTINE_ORDER).toEqual(["WEEKLY_BRIEFING", "CHANGES", "RENEWAL_COUNTDOWN", "ADMIN_ALERT"]);
    for (const kind of ROUTINE_ORDER) {
      expect(routineLabel(kind)).toMatch(/^[A-Z]/);
      expect(routineWhat(kind)).toMatch(/\.$/);
    }
    expect(routineWhat("CHANGES")).toContain("skipped when the weekly briefing is due within a day");
    expect(isOfferedRoutine("WEEKLY_BRIEFING")).toBe(true);
    expect(isOfferedRoutine("RENEWAL_COUNTDOWN")).toBe(true);
    expect(routineWhat("RENEWAL_COUNTDOWN")).toContain("90, 30 and 16 days before your renewal");
    expect(routineWhat("ADMIN_ALERT")).toContain("At most one email a day.");
    expect(routineLabel("ADMIN_ALERT")).toBe("Same-day security alerts");
    expect(routineWhat("ADMIN_ALERT")).toContain("a possible government-backed attack");
    expect(routineUnavailableText("WEEKLY_RESCANS_OFF")).toContain("Needs weekly rescans");
    expect(routineUnavailableText("AUDIT_SCOPE_MISSING")).toContain("Reconnect and allow it");
    expect(isOfferedRoutine("MONTHLY_SAVINGS_STATEMENT")).toBe(false);
    // Activity may still list a message of any kind by name.
    expect(routineLabel("MONTHLY_SAVINGS_STATEMENT")).toBe("Monthly savings statement");
  });

  it("says why a routine is unavailable, in words the admin can act on", () => {
    expect(routineUnavailableText("NOT_ANNUAL")).toBe("Only for an annual plan: a Flexible plan has nothing to renew. Declare yours under Your Workspace plan.");
    expect(routineUnavailableText("NO_RENEWAL_DATE")).toMatch(/renewal date/);
    expect(routineUnavailableText("RENEWAL_DATE_PASSED")).toMatch(/has passed/);
    expect(routineUnavailableText("PAID_FEATURE")).toMatch(/WorkspaceRadar Paid/);
    expect(routineUnavailableText("SOMETHING_NEW")).toBe("Not available right now.");
  });
});

describe("messageStatus", () => {
  const m = { sentAt: null, lastError: null };
  it("reads a sent, a queued and a failed email in plain words", () => {
    expect(messageStatus({ ...m, sentAt: "2026-10-26T06:00:00Z" })).toMatchObject({ label: "Sent", tone: "success" });
    expect(messageStatus(m)).toMatchObject({ label: "Queued", tone: "default" });
    expect(messageStatus({ ...m, lastError: "RECIPIENT_CHANGED" })).toMatchObject({
      label: "Not sent",
      tone: "warning",
      detail: "The routine was switched off, or its recipient changed, before it went out.",
    });
    expect(messageStatus({ ...m, lastError: "RENEWAL_DATE_PASSED" })).toMatchObject({
      label: "Not sent",
      tone: "default",
      detail: "The renewal date passed before it could go out, so it was dropped.",
    });
    expect(messageStatus({ ...m, lastError: "MailSendFailed: 503" }).detail).toBe(
      "The mail service didn't accept it. We retry for a few days before giving up.",
    );
    expect(messageStatus({ ...m, lastError: "IllegalStateException" }).detail).toBe(
      "Something went wrong on our side. We retry for a few days before giving up.",
    );
  });
});

describe("proposals and preferences in words", () => {
  it("says what became of a proposal", () => {
    expect(proposalStateText("DECLINED")).toBe("Declined");
    expect(proposalStateText("EXPIRED")).toBe("Expired without an answer");
    expect(proposalStateText("SKIPPED_CHANGED")).toBe("Skipped: the seat changed first");
    expect(proposalStateText("EXECUTED")).toBe("Done");
  });

  it("explains why the admin's own proposal was not made", () => {
    expect(proposalCreateErrorText("NOT_ELIGIBLE")).toBe(
      "Nothing proposed: this seat was active in the last scan, holds an admin role, or isn't idle.",
    );
    expect(proposalCreateErrorText("ALREADY_PROPOSED")).toBe("Already proposed. It's on Home.");
    expect(proposalCreateErrorText("NO_SCAN")).toBe("Run a scan first.");
    expect(proposalCreateErrorText(undefined)).toBe("That didn't save. Try again in a minute.");
  });

  it("states each rule and what it is about", () => {
    expect(preferenceKindText("IGNORE_SEAT")).toBe("Never propose for this seat");
    expect(preferenceKindText("IGNORE_OU")).toBe("Never propose in this org unit");
    expect(preferenceKindText("IGNORE_KIND")).toBe("Ignore this kind of finding");
    expect(preferenceValueText({ kind: "IGNORE_KIND", value: "THIRD_PARTY_APP", label: "THIRD_PARTY_APP" })).toBe(
      "Third-party apps authorised",
    );
    expect(preferenceValueText({ kind: "IGNORE_SEAT", value: "seat-1", label: "alex@example.com" })).toBe("alex@example.com");
    expect(preferenceValueText({ kind: "IGNORE_OU", value: "/Board", label: "/Board" })).toBe("/Board");
    expect(preferenceValueText({ kind: "IGNORE_KIND", value: "RETIRED_KIND", label: "RETIRED_KIND" })).toBe("RETIRED_KIND");
  });
});

describe("figureParts and leadSentence", () => {
  it("splits the figure into the amount and what it depends on, which join into figureText", async () => {
    const { figureParts, figureText } = await import("./agent");
    const p = { monthlyMinor: 1440, currency: "EUR" as const, realisable: "UNKNOWN_PLAN" as const, provenance: "LIST_PRICE_ESTIMATE" as const };
    expect(figureParts(p)).toEqual({ amount: "14.40 EUR", qualifier: "a month, if you're on the Flexible plan (estimate)" });
    expect(figureText(p)).toBe("14.40 EUR a month, if you're on the Flexible plan (estimate)");
    expect(figureParts({ ...p, realisable: "NONE" })).toBeNull();
  });

  it("ends the first sentence at a full stop and a space, never at a decimal point", async () => {
    const { leadSentence } = await import("./agent");
    expect(leadSentence("No activity for 117 days. Releasing it saves 13.60 EUR a month.")).toEqual({
      lead: "No activity for 117 days.",
      rest: "Releasing it saves 13.60 EUR a month.",
    });
    expect(leadSentence("Releasing it saves 13.60 EUR a month.")).toEqual({ lead: "Releasing it saves 13.60 EUR a month.", rest: null });
    expect(leadSentence("Is it used? Nobody signed in.")).toEqual({ lead: "Is it used?", rest: "Nobody signed in." });
  });
});

describe("groups audit kinds (spec 2026-11-21 groups audit §4, §5)", () => {
  it("are a chip each, linked to Security's Groups section, counted as findings, never as groups", () => {
    expect([...GROUPS_FINDING_KINDS]).toEqual(["GROUP_OPEN_TO_INTERNET", "GROUP_OUTSIDE_MEMBERS", "GROUP_OWNED_BY_LEAVERS"]);
    for (const k of GROUPS_FINDING_KINDS) {
      expect(FINDING_ORDER).toContain(k);
      expect(findingHref(k)).toBe("/security#groups");
      expect(findingCountLabel(k, 1)).toMatch(/^1 finding of groups /);
      expect(findingCountLabel(k, 2)).toMatch(/^2 findings of groups /);
    }
  });
});
