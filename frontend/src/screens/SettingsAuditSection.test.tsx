/**
 * Settings audit spec 2026-11-20 §1.7 and §4.1: each state the section can be in says what the server said, the grant
 * button only ever goes to the app's own `/oauth2/grant`, and nothing Radar could not read or could not tell looks fine.
 */
import userEvent from "@testing-library/user-event";
import type { ReactElement } from "react";
import { MemoryRouter } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { SettingCheckDto, SettingRowDto, SettingsAuditDto } from "../api/types";
import { SECURITY_GRANT_PARTIAL } from "../lib/securityCopy";
import { act, render, screen, within } from "../test/render";
import { renderAt } from "../test/router";
import SettingsAuditSection from "./SettingsAuditSection";

const GRANT = "/oauth2/grant?feature=SECURITY_READ&return=%2Fsecurity%23settings-audit";
const OFFER =
  "Radar can check six settings that decide how exposed your domain is: 2-step verification, automatic forwarding, mail apps (IMAP and POP), third-party app access, Drive sharing and Marketplace apps. Google will ask you to let Radar see your settings, organisational units and admin roles. Radar only reads them and changes nothing.";

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}

function row(over: Partial<SettingRowDto> = {}): SettingRowDto {
  return {
    path: "/Sales",
    activeUsers: 3,
    verdict: "OK",
    source: "POLICY",
    facts: {},
    exceptions: 0,
    riskyExceptions: 0,
    viaException: false,
    unknownReason: null,
    ...over,
  };
}

function check(over: Partial<SettingCheckDto> = {}): SettingCheckDto {
  return {
    id: "AUTO_FORWARDING",
    name: "Automatic forwarding",
    consoleUrl: "https://admin.google.com/ac/apps/gmail/usersettings",
    read: true,
    unreadMessage: null,
    rows: [],
    emptyUnits: 0,
    proposalId: null,
    ...over,
  };
}

function audit(over: Partial<SettingsAuditDto> = {}): SettingsAuditDto {
  return {
    state: "READ",
    message: null,
    jobId: "job-1",
    scanStartedAt: "2026-11-19T06:00:00Z",
    checks: [],
    missingScopes: [],
    grantUrl: null,
    ...over,
  };
}

const MISSING_ROLES = {
  scope: "https://www.googleapis.com/auth/admin.directory.rolemanagement.readonly",
  sentence: "Radar was not allowed to see admin roles.",
};
const MISSING_OUS = { scope: "https://www.googleapis.com/auth/admin.directory.orgunit.readonly", sentence: "Radar was not allowed to see org units." };

/** Answers the settings read by URL; anything else is a 500, so a stray request shows. */
function serve(...answers: Response[]) {
  const queue = [...answers];
  vi.mocked(fetch).mockImplementation(async (input) => {
    if (String(input).startsWith("/api/v1/security/settings?jobId=job-1")) return (queue.length > 1 ? queue.shift()! : queue[0]).clone();
    return new Response(null, { status: 500 });
  });
}

async function show(body: SettingsAuditDto | Response, opts: { path?: string; scanStatus?: string | null } = {}) {
  serve(body instanceof Response ? body : jsonResponse(200, body));
  let view: ReturnType<typeof renderAt> | undefined;
  await act(async () => {
    view = renderAt(opts.path ?? "/security", <SettingsAuditSection jobId="job-1" scanStatus={opts.scanStatus ?? "COMPLETE"} />);
  });
  return view!;
}

const section = () => screen.getByRole("region", { name: /Admin console settings/ });
const checkRegion = (name: string) => within(screen.getByRole("region", { name }));

describe("SettingsAuditSection", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("asks for the scan it is shown with", async () => {
    await show(audit());
    expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).toEqual(["/api/v1/security/settings?jobId=job-1"]);
  });

  describe("Offer", () => {
    it("says what it reads and that it changes nothing, with the app's own grant address", async () => {
      await show(audit({ state: "OFFER", message: OFFER, checks: [], grantUrl: GRANT }));
      expect(screen.getByRole("heading", { level: 2, name: "Check your Admin console settings" })).toBeVisible();
      expect(screen.getByText(OFFER)).toBeVisible();
      expect(screen.getByRole("link", { name: "Allow Radar to read settings" })).toHaveAttribute("href", GRANT);
    });

    it("never follows an address the answer carried", async () => {
      await show(audit({ state: "OFFER", message: null, grantUrl: "https://evil.example/steal" }));
      // The server's sentence missing: the spec's words stand in.
      expect(screen.getByText(OFFER)).toBeVisible();
      expect(screen.getByRole("link", { name: "Allow Radar to read settings" })).toHaveAttribute("href", GRANT);
      expect(document.body.innerHTML).not.toContain("evil.example");
    });
  });

  describe("Waiting", () => {
    it("says the running scan reads the settings, in a live region, with the progress while it runs", async () => {
      await show(audit({ state: "WAITING", message: "Radar reads your settings on the scan now running." }), { scanStatus: "RUNNING" });
      expect(screen.getByRole("heading", { level: 2, name: "Admin console settings" })).toBeVisible();
      expect(screen.getByRole("status")).toHaveTextContent("Radar reads your settings on the scan now running.");
      expect(section().querySelector(".MuiLinearProgress-root")).toHaveAttribute("aria-hidden", "true");
    });

    it("promises no scan when the answer carries no sentence (ruling 541)", async () => {
      await show(audit({ state: "WAITING", message: null }));
      expect(screen.getByRole("status")).toHaveTextContent("Radar has not read your settings yet.");
    });

    it("promises no scan when none is running (ruling 533), and lists what is still not allowed", async () => {
      await show(audit({ state: "WAITING", message: "Radar reads your settings on your next scan.", missingScopes: [MISSING_ROLES], grantUrl: GRANT }));
      expect(screen.getByText("Radar reads your settings on your next scan.")).toBeVisible();
      expect(section().querySelector(".MuiLinearProgress-root")).toBeNull();
      expect(screen.getByText("Radar was not allowed to see admin roles.")).toBeVisible();
      expect(screen.getByRole("link", { name: "Allow" })).toHaveAttribute("href", GRANT);
    });
  });

  describe("Read", () => {
    const read = audit({
      checks: [
        check({
          rows: [
            row({ path: "/", activeUsers: 1, verdict: "RISKY", source: "DEFAULT", facts: { enable_auto_forwarding: true, allowed_forwarding_destination: "ANY_ADDRESS" } }),
            row({ path: "/Sales", activeUsers: 4, verdict: "RISKY", source: "POLICY", viaException: true, exceptions: 1, riskyExceptions: 1 }),
            row({ path: "/Sales/EU", activeUsers: 2, verdict: "OK", source: "POLICY", exceptions: 2, facts: { enable_auto_forwarding: true, allowed_forwarding_destination: "INTERNAL_ADDRESSES" } }),
            row({ path: "/Leavers", activeUsers: 1, verdict: "RISKY", source: "EVIDENCE", facts: { forwarding_seen: 1 } }),
          ],
          emptyUnits: 2,
          proposalId: "p-forward",
        }),
        check({
          id: "MAIL_APPS",
          name: "Mail apps (IMAP and POP)",
          consoleUrl: "javascript:alert(1)",
          rows: [
            row({ path: "/", verdict: "UNKNOWN", source: "NONE", unknownReason: "NO_DEFAULT", activeUsers: 1 }),
            row({ path: "/Ops", verdict: "OK", source: "EVIDENCE", facts: { imap: "ON", imap_source: "EVIDENCE", pop: "OFF", pop_source: "POLICY" } }),
          ],
        }),
        check({ id: "DRIVE_SHARING", name: "Drive sharing", read: false, unreadMessage: "Could not read this setting on this scan." }),
        check({ id: "THIRD_PARTY_APPS", name: "Third-party app access", rows: [row({ path: "/", verdict: "UNKNOWN", source: "NONE", unknownReason: "NOT_JUDGED", facts: { access_level: "ALLOW_SIGN_IN_ONLY" } })] }),
        check({ id: "TWO_SV", name: "2-step verification", rows: [], emptyUnits: 1 }),
      ],
    });

    it("names the scan, each check as a heading, and each unit's state with its active users", async () => {
      await show(read);
      expect(screen.getByText("From the scan of 19 November 2026.")).toBeVisible();
      for (const name of ["Automatic forwarding", "Mail apps (IMAP and POP)", "Drive sharing", "Third-party app access", "2-step verification"]) {
        expect(screen.getByRole("heading", { level: 3, name })).toBeVisible();
      }
      const forwarding = checkRegion("Automatic forwarding");
      const items = forwarding.getAllByRole("listitem");
      // Risky first, by path; the fine one last.
      expect(items.map((li) => li.getAttribute("data-verdict"))).toEqual(["RISKY", "RISKY", "RISKY", "OK"]);
      expect(items[0]).toHaveTextContent("Risky/ (the top-level organisational unit)1 active user");
      expect(items[0]).toHaveTextContent("Google's default · Forwarding allowed to any address");
      expect(items[1]).toHaveTextContent("/Leavers");
      expect(items[1]).toHaveTextContent("Seen in Google's sign-in log · 1 person forwards mail outside your domain (Google's sign-in log)");
      expect(items[2]).toHaveTextContent("/Sales (for some people there, through a group or licence rule)4 active users");
      expect(items[2]).not.toHaveTextContent("group or licence rule also");
      expect(items[3]).toHaveTextContent("Fine/Sales/EU2 active users");
      expect(items[3]).toHaveTextContent("Set in the Admin console · Forwarding allowed to your own domain only · 2 group or licence rules also apply to some people here.");
      expect(forwarding.getByText("and 2 empty units")).toBeVisible();
    });

    it("links the check's review and the Admin console, the console in a new tab", async () => {
      await show(read);
      const forwarding = checkRegion("Automatic forwarding");
      expect(forwarding.getByRole("link", { name: "See the suggestion: Automatic forwarding" })).toHaveAttribute("href", "/home?proposal=p-forward");
      const console = forwarding.getByRole("link", { name: "Open in Admin console: Automatic forwarding (opens in a new tab)" });
      expect(console).toHaveAttribute("href", "https://admin.google.com/ac/apps/gmail/usersettings");
      expect(console).toHaveAttribute("target", "_blank");
      expect(console.getAttribute("rel")).toContain("noopener");
      // A check without an open review has no review link.
      expect(checkRegion("Drive sharing").queryByRole("link", { name: /See the suggestion/ })).toBeNull();
    });

    it("follows only Admin console links; anything else is the console's home (ruling 387)", async () => {
      await show(read);
      expect(checkRegion("Mail apps (IMAP and POP)").getByRole("link", { name: /Open in Admin console/ })).toHaveAttribute("href", "https://admin.google.com/");
    });

    it("never shows an unknown as fine: its own label, no success colour, and why", async () => {
      await show(read);
      const mail = checkRegion("Mail apps (IMAP and POP)");
      const [unknown, fine] = mail.getAllByRole("listitem");
      expect(unknown).toHaveAttribute("data-verdict", "UNKNOWN");
      expect(within(unknown).getByText("Could not tell")).toBeVisible();
      expect(unknown.querySelector(".MuiChip-colorSuccess")).toBeNull();
      expect(unknown.querySelector(".MuiChip-colorDefault")).not.toBeNull();
      expect(unknown).toHaveTextContent("Nothing is set in the Admin console that Radar can see, and Google documents no default for this setting.");
      expect(unknown).not.toHaveTextContent("Google's default");
      // Mail-app use is read from the usage report, not the sign-in log (ruling 551).
      expect(fine).toHaveTextContent("Seen in Google's usage report · IMAP on · POP off");
      const third = checkRegion("Third-party app access").getByRole("listitem");
      expect(third).toHaveTextContent("Could not tell");
      expect(third).toHaveTextContent("Google says: sign-in only · Radar shows this setting but does not judge it yet.");
    });

    it("reads a verdict it does not know, and a missing console link, from a newer server as unknown and the console's home (ruling 556)", async () => {
      const odd = check({
        id: "DRIVE_SHARING",
        name: "Drive sharing",
        consoleUrl: undefined as unknown as string,
        rows: [row({ path: "/Ops", verdict: "SOMETIMES" as unknown as SettingRowDto["verdict"], source: "POLICY" }), row({ path: "/A", verdict: "OK" })],
      });
      await show(audit({ checks: [odd] }));
      const drive = checkRegion("Drive sharing");
      const [first, second] = drive.getAllByRole("listitem");
      expect(first).toHaveAttribute("data-verdict", "UNKNOWN");
      expect(within(first).getByText("Could not tell")).toBeVisible();
      expect(first.querySelector(".MuiChip-colorSuccess")).toBeNull();
      expect(first).not.toHaveTextContent("Set in the Admin console");
      expect(second).toHaveAttribute("data-verdict", "OK");
      expect(drive.getByRole("link", { name: /Open in Admin console/ })).toHaveAttribute("href", "https://admin.google.com/");
    });

    it("names an unknown missing scope as a permission, never as one of the three", async () => {
      await show(audit({ state: "PARTIAL", missingScopes: [{ scope: "https://www.googleapis.com/auth/something.new", sentence: null as unknown as string }] }));
      expect(screen.getByText("Radar was not given one of the permissions it asked for.")).toBeVisible();
    });

    it("says a check it could not read could not be read, and an empty one how many units it skipped", async () => {
      await show(read);
      expect(checkRegion("Drive sharing").getByText("Could not read this setting on this scan.")).toBeVisible();
      expect(checkRegion("Drive sharing").queryByRole("listitem")).toBeNull();
      expect(checkRegion("2-step verification").getByText("1 unit, none holding an active user.")).toBeVisible();
    });

    it("says the unread sentence even when the answer carries none", async () => {
      await show(audit({ state: "PARTIAL", checks: [check({ read: false, unreadMessage: null })] }));
      expect(screen.getByText("Could not read this setting on this scan.")).toBeVisible();
    });

    it("folds a long list behind Show all, and back", async () => {
      const rows = Array.from({ length: 12 }, (_, i) => row({ path: `/Unit${String(i).padStart(2, "0")}` }));
      await show(audit({ checks: [check({ rows })] }));
      const region = checkRegion("Automatic forwarding");
      expect(region.getAllByRole("listitem")).toHaveLength(10);
      const more = region.getByRole("button", { name: "Show all 12 units" });
      expect(more).toHaveAttribute("aria-expanded", "false");
      await userEvent.click(more);
      expect(region.getAllByRole("listitem")).toHaveLength(12);
      await userEvent.click(region.getByRole("button", { name: "Show fewer" }));
      expect(region.getAllByRole("listitem")).toHaveLength(10);
    });

    it("shows the parts a partial grant read, and for each missing scope what Radar was not allowed, with Allow", async () => {
      await show(audit({ state: "PARTIAL", checks: [check({ rows: [row()] })], missingScopes: [MISSING_ROLES, { scope: MISSING_OUS.scope, sentence: "" }], grantUrl: GRANT }));
      expect(screen.getByText("Radar was not allowed to see admin roles.")).toBeVisible();
      // A sentence missing from the answer: the screen's own words.
      expect(screen.getByText("Radar was not allowed to see org units.")).toBeVisible();
      expect(screen.getAllByRole("link", { name: "Allow" })).toHaveLength(1);
      expect(screen.getByRole("link", { name: "Allow" })).toHaveAttribute("href", GRANT);
      expect(checkRegion("Automatic forwarding").getByRole("listitem")).toBeVisible();
    });

    it("renders in the dark scheme", async () => {
      serve(jsonResponse(200, read));
      await act(async () => {
        render(
          <MemoryRouter initialEntries={["/security"]}>
            <SettingsAuditSection jobId="job-1" />
          </MemoryRouter>,
          { scheme: "dark" },
        );
      });
      expect(screen.getAllByText("Risky").length).toBeGreaterThan(0);
      expect(screen.getAllByText("Could not tell")[0].closest(".MuiChip-root")).toHaveClass("MuiChip-colorDefault");
    });
  });

  describe("the states that are not an answer", () => {
    it("Refused: says Google refused and that nothing is shown as fine", async () => {
      const text = "Google refused to show Radar your settings. Only a super administrator can read them: admin@example.com may no longer be one. Nothing is shown as fine.";
      await show(audit({ state: "REFUSED", message: text }));
      expect(screen.getByText(text)).toBeVisible();
      expect(screen.queryByRole("listitem")).toBeNull();
    });

    it("Refused without a sentence: the connected account", async () => {
      await show(audit({ state: "REFUSED", message: null }));
      expect(screen.getByText(/the connected account may no longer be one\. Nothing is shown as fine\./)).toBeVisible();
    });

    it("Failed: could not read, which does not mean fine", async () => {
      await show(audit({ state: "FAILED", message: null, missingScopes: [MISSING_ROLES], grantUrl: GRANT }));
      expect(screen.getByText("Radar could not read your settings on this scan. That does not mean they are fine.")).toBeVisible();
      expect(screen.getByText("Radar was not allowed to see admin roles.")).toBeVisible();
    });

    it("No OU access: needs the units, with Grant again only when the server says a grant helps", async () => {
      const text = "Radar needs to see your organisational units to tell which setting applies where.";
      await show(audit({ state: "NO_OU_ACCESS", message: text, missingScopes: [MISSING_OUS], grantUrl: GRANT }));
      expect(screen.getByText(text)).toBeVisible();
      expect(screen.getByText("Radar was not allowed to see org units.")).toBeVisible();
      expect(screen.getByRole("link", { name: "Grant again" })).toHaveAttribute("href", GRANT);
      expect(screen.queryByRole("link", { name: "Allow" })).toBeNull();
    });

    it("No OU access after a failed read: no Grant again", async () => {
      await show(audit({ state: "NO_OU_ACCESS", message: null, grantUrl: null }));
      expect(screen.getByText("Radar needs to see your organisational units to tell which setting applies where.")).toBeVisible();
      expect(screen.queryByRole("link", { name: "Grant again" })).toBeNull();
    });

    it("Hidden: a 404 renders nothing", async () => {
      const { container } = await show(jsonResponse(404, {}));
      expect(container).toBeEmptyDOMElement();
    });

    it("a failed scan says nothing was read on it", async () => {
      await show(jsonResponse(409, { errorCode: "DIRECTORY_FAILED", jobId: "job-1" }));
      expect(screen.getByText("This scan stopped before it finished, so no settings were read on it. That does not mean they are fine.")).toBeVisible();
    });

    it("an answer it cannot read, or a state it does not know, is never an empty, fine audit", async () => {
      await show(jsonResponse(500, {}));
      expect(screen.getByText("Could not load your Admin console settings right now. That does not mean they are fine.")).toBeVisible();
    });

    it("a state it does not know says it could not load", async () => {
      await show(audit({ state: "SOMETHING_NEW" as SettingsAuditDto["state"] }));
      expect(screen.getByText("Could not load your Admin console settings right now. That does not mean they are fine.")).toBeVisible();
    });

    it("keeps what it showed when a reload fails, with the note", async () => {
      serve(jsonResponse(200, audit({ checks: [check({ rows: [row()] })] })), jsonResponse(500, {}));
      let rerender: ((ui: ReactElement) => void) | undefined;
      await act(async () => {
        rerender = renderAt("/security", <SettingsAuditSection jobId="job-1" scanStatus="RUNNING" />).rerender;
      });
      expect(screen.getByText("Fine")).toBeVisible();
      await act(async () => {
        rerender!(
          <MemoryRouter initialEntries={["/security"]}>
            <SettingsAuditSection jobId="job-1" scanStatus="COMPLETE" />
          </MemoryRouter>,
        );
      });
      expect(screen.getByText("Fine")).toBeVisible();
      expect(screen.getByText("Could not load your Admin console settings right now. That does not mean they are fine.")).toBeVisible();
    });
  });

  it("asks again when the scan's status moves on, so the section fills in when the scan finishes", async () => {
    serve(
      jsonResponse(200, audit({ state: "WAITING", message: "Radar reads your settings on the scan now running." })),
      jsonResponse(200, audit({ checks: [check({ rows: [row({ verdict: "RISKY" })] })] })),
    );
    let rerender: ((ui: ReactElement) => void) | undefined;
    await act(async () => {
      rerender = renderAt("/security", <SettingsAuditSection jobId="job-1" scanStatus="RUNNING" />).rerender;
    });
    expect(screen.getByText("Radar reads your settings on the scan now running.")).toBeVisible();
    await act(async () => {
      rerender!(
          <MemoryRouter initialEntries={["/security"]}>
            <SettingsAuditSection jobId="job-1" scanStatus="COMPLETE" />
          </MemoryRouter>,
        );
    });
    expect(screen.getByText("Risky")).toBeVisible();
    expect(vi.mocked(fetch)).toHaveBeenCalledTimes(2);
  });

  describe("the grant's return trip", () => {
    it("says the permission was granted, takes the focus, and the section says which scan reads it", async () => {
      await show(audit({ state: "WAITING", message: "Radar reads your settings on the scan now running." }), { path: "/security?granted=1", scanStatus: "RUNNING" });
      const notice = screen.getByText("Permission granted.").closest(".MuiAlert-root");
      expect(notice).toHaveFocus();
      expect(notice).toHaveAttribute("role", "status");
      expect(screen.getByText("Radar reads your settings on the scan now running.")).toBeVisible();
    });

    it("says a partial grant in the read permission's words", async () => {
      await show(audit({ state: "PARTIAL", missingScopes: [MISSING_ROLES], grantUrl: GRANT }), { path: "/security?grant_error=partial" });
      expect(screen.getByText(SECURITY_GRANT_PARTIAL)).toBeVisible();
      expect(screen.getByText("Radar was not allowed to see admin roles.")).toBeVisible();
    });
  });

  it("scrolls to itself when the address names it", async () => {
    const scroll = vi.fn();
    Element.prototype.scrollIntoView = scroll;
    window.history.replaceState(null, "", "/security#settings-audit");
    try {
      await show(audit());
      expect(scroll).toHaveBeenCalled();
      expect(scroll.mock.contexts[0]).toBe(document.getElementById("settings-audit"));
    } finally {
      window.history.replaceState(null, "", "/");
    }
  });
});
