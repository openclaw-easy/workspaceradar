import { describe, expect, it } from "vitest";
import type { MailDnsDto, StoragePressureDto } from "../api/types";
import {
  adminAccountsFooter,
  adminAccountsStateNote,
  editionStorageCaveat,
  evidenceApiLabel,
  mailAuthFooter,
  mailLines,
  overCapNotes,
  protectionText,
  recoveryText,
  reviewLinkLabel,
  roleText,
  secondStepsText,
  storageLine,
} from "./hygieneCopy";

function storage(over: Partial<StoragePressureDto> = {}): StoragePressureDto {
  return { bandsState: "READ", bandsReportDate: "2026-11-18", usersQuotaLt50: 30, usersQuota50To80: 7, usersQuotaGe80: 3, usedMb: null, poolMb: null, ...over };
}

function dns(over: Partial<MailDnsDto> = {}): MailDnsDto {
  return {
    state: "READY", unavailableReason: null, domain: "example.com", checkedAt: "2026-11-19T06:00:00Z",
    mx: "GOOGLE", spf: "GOOGLE", dmarc: "MONITOR", dmarcPolicy: "none", dmarcFoundAt: "example.com", dkim: "NOT_AT_DEFAULT",
    mxHosts: ["smtp.google.com."], spfRecords: ["v=spf1 include:_spf.google.com ~all"], dmarcRecords: ["v=DMARC1; p=none"], gaps: [],
    ...over,
  };
}

describe("the admin accounts table's words", () => {
  it("names the role, unknown as plain Admin", () => {
    expect(roleText(true)).toBe("Super admin");
    expect(roleText(false)).toBe("Delegated admin");
    expect(roleText(null)).toBe("Admin");
  });

  it("words each sign-in protection", () => {
    expect(protectionText("KEY")).toBe("Passkey or security key");
    expect(protectionText("TWO_SV_NO_KEY")).toBe("2-step verification, no key");
    expect(protectionText("NOT_PROTECTED")).toBe("Not protected by 2-step verification");
    expect(protectionText("UNKNOWN")).toBe("Unknown");
  });

  it("words second steps, drops the password, keeps Google's own word for anything else", () => {
    expect(secondStepsText({ signInState: "READ", signInMethods: ["password", "idv_preregistered_phone", "idv_any_phone", "passkey"] })).toEqual({
      text: "Code sent to a phone, Passkey",
      note: null,
    });
    expect(secondStepsText({ signInState: "READ", signInMethods: ["security_key", "google_authenticator", "google_prompt", "backup_code"] }).text).toBe(
      "Security key, Authenticator app, Google prompt on a phone, Backup code",
    );
    expect(secondStepsText({ signInState: "READ", signInMethods: ["password", "saml"] }).text).toBe("Other (Google: saml)");
  });

  it("says None seen only for a fully read log, and Could not check otherwise", () => {
    expect(secondStepsText({ signInState: "READ", signInMethods: ["password"] }).text).toBe("None seen");
    expect(secondStepsText({ signInState: "READ", signInMethods: [] }).text).toBe("None seen");
    expect(secondStepsText({ signInState: "UNREAD", signInMethods: [] }).text).toBe("Could not check");
    expect(secondStepsText({ signInState: null, signInMethods: [] }).text).toBe("Could not check");
    // Partly read: a method seen counts, nothing is claimed absent.
    const partial = secondStepsText({ signInState: "PARTIAL", signInMethods: ["passkey"] });
    expect(partial.text).toBe("Passkey");
    expect(partial.note).toMatch(/others may have been used/);
    expect(secondStepsText({ signInState: "PARTIAL", signInMethods: ["password"] }).text).toBe("Could not check");
  });

  it("says only whether recovery details are set, for super admins only", () => {
    const sa = { superAdmin: true, recoveryState: "READ" as const };
    expect(recoveryText({ ...sa, recoveryEmailSet: true, recoveryPhoneSet: true })).toBe("Email and phone set");
    expect(recoveryText({ ...sa, recoveryEmailSet: true, recoveryPhoneSet: false })).toBe("Email set, no phone");
    expect(recoveryText({ ...sa, recoveryEmailSet: false, recoveryPhoneSet: true })).toBe("Phone set, no email");
    expect(recoveryText({ ...sa, recoveryEmailSet: false, recoveryPhoneSet: false })).toBe("Neither set");
    expect(recoveryText({ superAdmin: true, recoveryState: "UNREAD", recoveryEmailSet: null, recoveryPhoneSet: null })).toBe("Could not check");
    expect(recoveryText({ superAdmin: true, recoveryState: null, recoveryEmailSet: null, recoveryPhoneSet: null })).toBe("Could not check");
    expect(recoveryText({ superAdmin: false, recoveryState: null, recoveryEmailSet: null, recoveryPhoneSet: null })).toBeNull();
    expect(recoveryText({ superAdmin: null, recoveryState: null, recoveryEmailSet: null, recoveryPhoneSet: null })).toBeNull();
  });

  it("states the source, the caps and the stage's own state", () => {
    expect(adminAccountsFooter("2026-11-18")).toBe(
      "From Google's account report of 18 November 2026 and its sign-in log. Radar cannot see whether a phone code comes by text or by call, and keys are counted as enrolled, not as used.",
    );
    expect(overCapNotes({ state: "READY", unavailableReason: null, adminsOverCap: 1, superAdminsOverCap: 2 })).toEqual([
      "1 more admin account was not checked against the sign-in log on this scan: Radar checks at most 25.",
      "The recovery details of 2 more super admins were not checked on this scan: Radar checks at most 20.",
    ]);
    expect(overCapNotes({ state: "READY", unavailableReason: null, adminsOverCap: 0, superAdminsOverCap: 0 })).toEqual([]);
    expect(adminAccountsStateNote({ state: "READY", unavailableReason: null, adminsOverCap: 0, superAdminsOverCap: 0 })).toBeNull();
    expect(adminAccountsStateNote({ state: "UNAVAILABLE", unavailableReason: "FORBIDDEN", adminsOverCap: 0, superAdminsOverCap: 0 })).toMatch(/could not be read/);
    expect(adminAccountsStateNote({ state: "NOT_RECORDED", unavailableReason: null, adminsOverCap: 0, superAdminsOverCap: 0 })).toMatch(/next scan/);
    expect(adminAccountsStateNote(null)).toMatch(/could not be read/);
  });

  it("says why a check that ran could not read everything, when the server says (ruling 473)", () => {
    expect(adminAccountsStateNote({ state: "READY", unavailableReason: "NOT_SUPPORTED", adminsOverCap: 0, superAdminsOverCap: 0 })).toBe(
      'Part of Google\'s sign-in log or recovery details could not be read for admin accounts on this scan (NOT_SUPPORTED), so some cells say "Could not check".',
    );
  });
});

describe("the mail authentication card's lines", () => {
  it("says \"the domain\" in lower case inside a sentence when Google gave no domain, and capitalised at its start", () => {
    const lines = mailLines(dns({ domain: null, mx: "NONE", spf: "PASS_ALL", gaps: ["MX_NONE", "SPF_PASS_ALL"] }));
    expect(lines[0].text).toBe("MX: none. The domain has no MX record, so mail for it is not routed to Google.");
    expect(lines[1].text).toBe('SPF: ends in "+all" or a bare "all", which lets any server send as the domain.');
    expect(mailLines(dns({ domain: null, spf: "NONE" }))[1].text).toBe("SPF: none. Receivers cannot tell which servers may send the domain's mail.");
  });

  it("states the spec's examples", () => {
    const [mx, spf, dmarc, dkim] = mailLines(dns());
    expect(mx.text).toBe("MX: Google (smtp.google.com)");
    expect(spf.text).toBe("SPF: names Google");
    expect(dmarc.text).toBe("DMARC: monitoring only (p=none), from example.com");
    expect(dkim.text).toBe('DKIM: no key under Google\'s default selector "google". If you chose another prefix when you set up DKIM, Radar cannot see it.');
    expect([mx, spf, dmarc, dkim].map((l) => l.mark)).toEqual([null, null, null, null]);
    expect(spf.records).toEqual(["v=spf1 include:_spf.google.com ~all"]);
  });

  it("marks every gap, and covers both +all and a bare all", () => {
    const lines = mailLines(dns({ mx: "NONE", spf: "PASS_ALL", dmarc: "NONE", dkim: "FOUND" }));
    expect(lines.map((l) => l.mark)).toEqual(["gap", "gap", "gap", null]);
    expect(lines[0].text).toBe("MX: none. example.com has no MX record, so mail for it is not routed to Google.");
    expect(lines[1].text).toBe('SPF: ends in "+all" or a bare "all", which lets any server send as example.com.');
    expect(mailLines(dns({ spf: "MULTIPLE", spfRecords: ["v=spf1 a", "v=spf1 mx"] }))[1].text).toBe(
      "SPF: 2 records. Receivers must treat that as an error, so none of them counts.",
    );
    expect(mailLines(dns({ spf: "MULTIPLE", spfRecords: [] }))[1].text).toContain("more than one record");
    expect(mailLines(dns({ spf: "NONE" }))[1].mark).toBe("gap");
    expect(mailLines(dns({ dmarc: "MULTIPLE" }))[2]).toMatchObject({ mark: "gap", text: "DMARC: more than one record. Receivers ignore them all." });
    expect(mailLines(dns({ dmarc: "INVALID" }))[2]).toMatchObject({ mark: "gap", text: "DMARC: no valid policy (p=)." });
  });

  it("shows what is not a gap as it is", () => {
    expect(mailLines(dns({ mx: "OTHER", mxHosts: ["mx.filter.example"] }))[0].text).toBe(
      "MX: another server first (mx.filter.example). It may be a mail filter that passes mail on to Google.",
    );
    expect(mailLines(dns({ mx: "NULL_MX" }))[0].mark).toBeNull();
    expect(mailLines(dns({ spf: "NOT_DIRECT" }))[1].text).toMatch(/may still cover Google/);
    expect(mailLines(dns({ dmarc: "ENFORCED", dmarcPolicy: "reject", dmarcFoundAt: null }))[2].text).toBe("DMARC: enforced (p=reject)");
    expect(mailLines(dns({ dkim: "EMPTY_KEY" }))[3].text).toMatch(/revoked/);
  });

  it("names a parent's policy as the parent's, never as the domain's own p=", () => {
    const sub = { domain: "mail.example.com", dmarcFoundAt: "example.com" };
    expect(mailLines(dns({ ...sub, dmarc: "ENFORCED", dmarcPolicy: "reject" }))[2].text).toBe(
      "DMARC: enforced (reject), from the policy example.com sets for its subdomains",
    );
    expect(mailLines(dns({ ...sub, dmarc: "MONITOR", dmarcPolicy: "none" }))[2].text).toBe(
      "DMARC: monitoring only (none), from the policy example.com sets for its subdomains",
    );
    expect(mailLines(dns({ dmarc: "ENFORCED", dmarcPolicy: "reject", dmarcFoundAt: "example.com" }))[2].text).toBe("DMARC: enforced (p=reject), from example.com");
  });

  it("never reads an unknown status as fine", () => {
    const lines = mailLines(dns({ mx: "UNKNOWN", spf: "UNKNOWN", dmarc: "UNKNOWN", dkim: "UNKNOWN" }));
    expect(lines.map((l) => l.text)).toEqual([
      "Could not look up MX on this scan.",
      "Could not look up SPF on this scan.",
      "Could not look up DMARC on this scan.",
      "Could not look up DKIM on this scan.",
    ]);
    expect(lines.every((l) => l.mark === "unknown")).toBe(true);
    expect(mailLines(dns({ mx: null, spf: null, dmarc: null, dkim: null })).every((l) => l.mark === "unknown")).toBe(true);
  });

  it("dates the footer from the look", () => {
    expect(mailAuthFooter("2026-11-19T06:00:00Z")).toBe(
      "Checked in public DNS on 19 November 2026. Radar reads these records; it does not check that mail actually passes them.",
    );
    expect(mailAuthFooter(null)).toMatch(/^Checked in public DNS\. /);
  });
});

describe("the storage line", () => {
  it("states both sentences when both are known", () => {
    expect(storageLine(storage({ usedMb: 1_700 * 1024, poolMb: 2_000 * 1024 }))).toBe(
      "Storage: the domain uses about 1.7 TB of its 2 TB pool (85 %). 3 of 40 users have used 80 % or more of their storage quota (Google's count of 18 November 2026).",
    );
  });

  it("states the band sentence alone, without 'of m' when a band is missing", () => {
    expect(storageLine(storage())).toBe("Storage: 3 of 40 users have used 80 % or more of their storage quota (Google's count of 18 November 2026).");
    expect(storageLine(storage({ usersQuotaLt50: null }))).toBe("Storage: 3 users have used 80 % or more of their storage quota (Google's count of 18 November 2026).");
    expect(storageLine(storage({ usersQuotaGe80: 1, usersQuotaLt50: null }))).toMatch(/^Storage: 1 user has used/);
    expect(storageLine(storage({ usersQuotaGe80: 1 }))).toMatch(/^Storage: 1 of 38 users has used/);
  });

  it("states the pool sentence alone when the counts were not read, and rounds the share down", () => {
    const unread = { bandsState: "UNREAD" as const, bandsReportDate: null, usersQuotaLt50: null, usersQuota50To80: null, usersQuotaGe80: null };
    expect(storageLine(storage({ ...unread, usedMb: 160 * 1024, poolMb: 200 * 1024 }))).toBe("Storage: the domain uses about 160 GB of its 200 GB pool (80 %).");
    // 79.9 % is below the line's threshold: no line, not a rounded-up "80 %".
    expect(storageLine(storage({ ...unread, usedMb: 799, poolMb: 1000 }))).toBeNull();
  });

  it("is absent with nothing near full, and never says no one is when the counts are unknown", () => {
    expect(storageLine(storage({ usersQuotaGe80: 0 }))).toBeNull();
    expect(storageLine(storage({ usersQuotaGe80: 0, usedMb: 10, poolMb: 1000 }))).toBeNull();
    expect(storageLine(storage({ bandsState: "NOT_READABLE", usersQuotaGe80: null, usersQuotaLt50: null, usersQuota50To80: null }))).toBeNull();
    expect(storageLine(storage({ bandsState: null, usersQuotaGe80: null }))).toBeNull();
    expect(storageLine(null)).toBeNull();
    expect(storageLine(undefined)).toBeNull();
    // Only the pool is full: the count, known zero, is said as it is.
    expect(storageLine(storage({ usersQuotaGe80: 0, usedMb: 900, poolMb: 1000 }))).toContain("0 of 37 users have used");
  });

  it("words the edition caveat only when Google counts someone near full", () => {
    expect(editionStorageCaveat(storage())).toBe("3 users are already near their storage quota: check them before moving to a smaller pool.");
    expect(editionStorageCaveat(storage({ usersQuotaGe80: 1 }))).toBe("1 user is already near their storage quota: check them before moving to a smaller pool.");
    expect(editionStorageCaveat(storage({ usersQuotaGe80: 0 }))).toBeNull();
    expect(editionStorageCaveat(storage({ bandsState: "UNREAD", usersQuotaGe80: null }))).toBeNull();
    expect(editionStorageCaveat(null)).toBeNull();
  });
});

describe("links and labels", () => {
  it("labels a Google help page as a guide and everything else as the Admin console", () => {
    expect(reviewLinkLabel("https://knowledge.workspace.google.com/admin/security/set-up-dmarc")).toBe("Read Google's guide");
    expect(reviewLinkLabel("https://admin.google.com/ac/users")).toBe("Open Admin console");
    expect(reviewLinkLabel("https://knowledge.workspace.google.com.evil.example/x")).toBe("Open Admin console");
    expect(reviewLinkLabel("not a url")).toBe("Open Admin console");
  });

  it("names DNS evidence rows Public DNS", () => {
    expect(evidenceApiLabel("dns")).toBe("Public DNS");
    expect(evidenceApiLabel("reports")).toBe("reports");
  });
});
