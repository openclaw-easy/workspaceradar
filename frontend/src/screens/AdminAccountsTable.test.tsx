import { describe, expect, it } from "vitest";
import type { AdminAccountDto, AdminAccountsViewDto } from "../api/types";
import { render, screen, within } from "../test/render";
import AdminAccountsTable from "./AdminAccountsTable";

const READY: AdminAccountsViewDto = { state: "READY", unavailableReason: null, adminsOverCap: 0, superAdminsOverCap: 0 };

function admin(email: string, over: Partial<AdminAccountDto> = {}): AdminAccountDto {
  return {
    seatId: email, primaryEmail: email, superAdmin: false, protection: "TWO_SV_NO_KEY", twoSvProtected: true, passkeysEnrolled: 0,
    securityKeys: 0, signInState: "READ", signInMethods: ["password", "google_prompt"], phoneCodeAt: null, recoveryState: null,
    recoveryEmailSet: null, recoveryPhoneSet: null,
    ...over,
  };
}

function row(email: string) {
  return within(screen.getByRole("rowheader", { name: new RegExp(`^${email}`) }).closest("tr") as HTMLElement);
}

/** The wide cells (the ones a phone folds into the account cell): the row's td elements, in column order. */
function cells(email: string): string[] {
  return Array.from((screen.getByRole("rowheader", { name: new RegExp(`^${email}`) }).closest("tr") as HTMLElement).querySelectorAll("td")).map(
    (td) => td.textContent ?? "",
  );
}

describe("AdminAccountsTable", () => {
  it("states each admin's role, protection, second steps and recovery, and the source", () => {
    render(
      <AdminAccountsTable
        reportDate="2026-11-18"
        strengthRead
        view={READY}
        admins={[
          admin("key@example.com", { superAdmin: true, protection: "KEY", passkeysEnrolled: 1, signInMethods: ["passkey"], recoveryState: "READ", recoveryEmailSet: true, recoveryPhoneSet: true }),
          admin("nokey@example.com", { superAdmin: true, signInMethods: ["password", "idv_preregistered_phone"], recoveryState: "READ", recoveryEmailSet: false, recoveryPhoneSet: false }),
          admin("delegated@example.com", { signInMethods: ["password"] }),
          admin("open@example.com", { superAdmin: null, protection: "NOT_PROTECTED", twoSvProtected: false, signInState: "UNREAD", signInMethods: [] }),
        ]}
      />,
    );

    expect(screen.getByRole("heading", { name: "Admin accounts" })).toBeVisible();
    expect(screen.getAllByRole("columnheader").map((h) => h.textContent)).toEqual([
      "Account", "Role", "Sign-in protection", "Second steps used, last 30 days", "Recovery",
    ]);
    expect(cells("key@example.com")).toEqual(["Super admin", "Passkey or security key", "Passkey", "Email and phone set"]);
    expect(cells("nokey@example.com")).toEqual(["Super admin", "2-step verification, no key", "Code sent to a phone", "Neither set"]);
    expect(cells("delegated@example.com")[0]).toBe("Delegated admin");
    expect(cells("delegated@example.com")[2]).toBe("None seen");
    // Recovery is read for super admins only: a dash, named for a screen reader, never "Neither set".
    expect(cells("delegated@example.com")[3]).toBe("—Not read for this admin");
    expect(cells("open@example.com")).toEqual(["Admin", "Not protected by 2-step verification", "Could not check", "—Not read for this admin"]);
    expect(screen.getByText(/^From Google's account report of 18 November 2026 and its sign-in log\./)).toBeVisible();
    expect(screen.queryByText(/did not include passkeys/)).toBeNull();
  });

  it("folds the second steps and recovery into the account cell, for a phone", () => {
    render(
      <AdminAccountsTable
        reportDate="2026-11-18"
        strengthRead
        view={READY}
        admins={[admin("sa@example.com", { superAdmin: true, recoveryState: "READ", recoveryEmailSet: true, recoveryPhoneSet: false })]}
      />,
    );
    const account = row("sa@example.com").getByRole("rowheader");
    expect(within(account).getByText("Second steps used, last 30 days: Google prompt on a phone")).toBeInTheDocument();
    expect(within(account).getByText("Recovery: Email set, no phone")).toBeInTheDocument();
    expect(within(account).getByText("Super admin")).toBeInTheDocument();
  });

  it("says a partly read log may hide other second steps, and never claims none from it", () => {
    render(
      <AdminAccountsTable
        reportDate="2026-11-18"
        strengthRead
        view={READY}
        admins={[admin("busy@example.com", { signInState: "PARTIAL", signInMethods: ["security_key", "totp_like"] }), admin("quiet@example.com", { signInState: "PARTIAL", signInMethods: ["password"] })]}
      />,
    );
    expect(cells("busy@example.com")[2]).toBe("Security key, Other (Google: totp_like)Google logged more sign-ins than Radar reads, so others may have been used.");
    expect(cells("quiet@example.com")[2]).toMatch(/^Could not check/);
  });

  it("gives unknown its own words: refused strength keys, a stage that could not run, accounts past the caps", () => {
    const { rerender } = render(
      <AdminAccountsTable
        reportDate="2026-11-18"
        strengthRead={false}
        view={{ state: "UNAVAILABLE", unavailableReason: "FORBIDDEN", adminsOverCap: 0, superAdminsOverCap: 0 }}
        admins={[admin("u@example.com", { superAdmin: true, protection: "UNKNOWN", passkeysEnrolled: null, securityKeys: null, signInState: null, signInMethods: [] })]}
      />,
    );
    expect(screen.getByText(/did not include passkeys and security keys/)).toBeVisible();
    expect(screen.getByText(/could not be read for admin accounts on this scan/)).toBeVisible();
    expect(cells("u@example.com")).toEqual(["Super admin", "Unknown", "Could not check", "Could not check"]);

    rerender(
      <AdminAccountsTable
        reportDate="2026-11-18"
        strengthRead
        view={{ state: "READY", unavailableReason: null, adminsOverCap: 2, superAdminsOverCap: 1 }}
        admins={[admin("a@example.com")]}
      />,
    );
    expect(screen.getByText("2 more admin accounts were not checked against the sign-in log on this scan: Radar checks at most 25.")).toBeVisible();
    expect(screen.getByText("The recovery details of 1 more super admin were not checked on this scan: Radar checks at most 20.")).toBeVisible();

    rerender(<AdminAccountsTable reportDate="2026-11-18" strengthRead={null} view={{ ...READY, state: "NOT_RECORDED" }} admins={[]} />);
    expect(screen.getByText(/did not include passkeys/)).toBeVisible();
    expect(screen.getByText(/ran before admin sign-ins and recovery details were checked/)).toBeVisible();
    expect(screen.getByText("No active account is known to hold an admin role.")).toBeVisible();
  });

  it("never shows a recovery value: the DTO has none, and no cell holds an address beyond the account's own", () => {
    render(
      <AdminAccountsTable
        reportDate="2026-11-18"
        strengthRead
        view={READY}
        admins={[admin("sa@example.com", { superAdmin: true, recoveryState: "READ", recoveryEmailSet: true, recoveryPhoneSet: true })]}
      />,
    );
    const text = document.body.textContent ?? "";
    expect(text.match(/@/g)).toHaveLength(1);
    expect(text).not.toMatch(/\+\d{6,}/);
  });
});
