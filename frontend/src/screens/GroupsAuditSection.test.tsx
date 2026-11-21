import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { GroupDto, GroupsAuditDto } from "../api/types";
import { act, screen, within } from "../test/render";
import { renderAt } from "../test/router";
import GroupsAuditSection from "./GroupsAuditSection";

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}

const URL = "/api/v1/security/groups?jobId=job-1";
const GRANT = "/oauth2/grant?feature=GROUPS_READ&return=%2Fsecurity%3Fgrant%3DGROUPS_READ%23groups";

function group(over: Partial<GroupDto> = {}): GroupDto {
  return {
    email: "team@acme.test", name: "Team", directMembers: 3, settingsRead: true, whoCanJoin: "INVITED_CAN_JOIN",
    whoCanViewGroup: "ALL_MEMBERS_CAN_VIEW", whoCanPost: "ALL_MEMBERS_CAN_POST", allowExternal: false, openToInternet: false,
    anyoneCanPost: false, membersRead: "READ", membersSeen: 3, owners: 1, noOwner: false, ownedByLeavers: false, outsideMembers: 0,
    outsideDomains: [], moreOutsideDomains: 0, leavers: [], ...over,
  };
}

function dto(over: Partial<GroupsAuditDto> = {}): GroupsAuditDto {
  return {
    state: "READ", message: null, jobId: "job-1", scanStartedAt: "2026-11-21T06:00:00Z", listed: 1, listComplete: true, examined: 1,
    settingsStatus: "READ", membersStatus: "READ", settingsRead: 1, membersRead: 1, groups: [group()], reviewIds: {}, missingScopes: [],
    grantUrl: null, ...over,
  };
}

function route(answer: () => Response) {
  vi.mocked(fetch).mockImplementation(async (input) => (String(input) === URL ? answer() : json(404, {})));
}

async function show(path = "/security") {
  await act(async () => {
    renderAt(path, <GroupsAuditSection jobId="job-1" scanStatus="COMPLETE" />);
  });
}

describe("GroupsAuditSection", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("the offer explains Google's view-and-manage wording and links the app's own grant, never a server address", async () => {
    route(() => json(200, dto({ state: "OFFER", groups: [], grantUrl: "https://evil.example/grant" })));
    await show();
    const section = screen.getByRole("region", { name: "Check your groups" });
    expect(section).toHaveAttribute("id", "groups");
    expect(screen.getByText(/Google calls the settings permission "view and manage"/)).toBeVisible();
    expect(screen.getByText(/only reads them and changes nothing\.$/)).toBeVisible();
    expect(screen.getByRole("link", { name: "Allow in Google" })).toHaveAttribute("href", GRANT);
  });

  it("a read lists the flagged groups with plain chips, outside domains and leavers, and links the Admin console", async () => {
    route(() =>
      json(200, dto({
        listed: 3, examined: 3, settingsRead: 3, membersRead: 3,
        groups: [
          group({ email: "open@acme.test", name: "Open", whoCanJoin: "ANYONE_CAN_JOIN", allowExternal: true, openToInternet: true }),
          group({ email: "old@acme.test", name: "Old", ownedByLeavers: true, leavers: ["gone@acme.test"] }),
          group({ email: "partners@acme.test", name: "Partners", outsideMembers: 2, outsideDomains: ["partner.test"], allowExternal: true }),
        ],
        reviewIds: { GROUP_OPEN_TO_INTERNET: "rev-1" },
      })),
    );
    await show();
    expect(screen.getByText("Radar looked at all 3 groups.")).toBeVisible();
    const open = within(document.querySelector('[data-group="open@acme.test"]') as HTMLElement);
    expect(open.getByText("Anyone on the internet can join")).toBeVisible();
    expect(screen.getByText("Owned only by suspended or archived accounts")).toBeVisible();
    expect(screen.getByText("Suspended or archived, still in it: gone@acme.test.")).toBeVisible();
    expect(screen.getByText("2 outside members")).toBeVisible();
    expect(screen.getByText("Outside members from partner.test.")).toBeVisible();
    expect(screen.getByRole("link", { name: "See the reviews on Home" })).toHaveAttribute("href", "/home");
    expect(screen.getByRole("link", { name: /Open Groups in the Admin console/ })).toHaveAttribute("href", "https://admin.google.com/ac/groups");
    // Rule 8: a read shows links, never a button that changes something.
    expect(screen.queryAllByRole("button")).toEqual([]);
  });

  it("a capped read says first N of M and that the rest is unknown, not fine", async () => {
    route(() => json(200, dto({ state: "PARTIAL", listed: 250, examined: 200, settingsRead: 200, membersRead: 150, groups: [group()] })));
    await show();
    expect(screen.getByText("Radar looked at the first 200 of 250 groups, by address. It read every member of 150 of them. The rest is unknown, not fine.")).toBeVisible();
    expect(screen.queryByText(/None of the groups read is open/)).toBeNull();
  });

  it("a full read with nothing to flag says so, and an empty domain says it has no groups", async () => {
    route(() => json(200, dto()));
    await show();
    expect(screen.getByText("None of the groups read is open to the internet, has outside members or is owned only by suspended or archived accounts.")).toBeVisible();
    expect(screen.getByText("Radar looked at your one group.")).toBeVisible();
  });

  it("settings not read (not allowed) is never all clear: said in the coverage line and on every row (fix wave I-1)", async () => {
    for (const state of ["READ", "PARTIAL"] as const) {
      route(() => json(200, dto({ state, settingsStatus: "NOT_GRANTED", settingsRead: 0, groups: [group({ settingsRead: false, whoCanJoin: null, whoCanViewGroup: null })] })));
      await show();
      expect(screen.queryByText(/None of the groups read is open/)).toBeNull();
      expect(screen.getAllByText("Radar looked at your one group. It read none of their settings. The rest is unknown, not fine.").length).toBeGreaterThan(0);
      expect(screen.getAllByText("Settings not read").length).toBeGreaterThan(0);
    }
  });

  it("anyone can join without outside members is a neutral chip, never the internet one (fix wave I-4)", async () => {
    route(() =>
      json(200, dto({
        groups: [
          group({ email: "a@acme.test", whoCanJoin: "ANYONE_CAN_JOIN", allowExternal: false }),
          group({ email: "b@acme.test", whoCanJoin: "ANYONE_CAN_JOIN", allowExternal: null }),
        ],
        listed: 2, examined: 2, settingsRead: 2, membersRead: 2,
      })),
    );
    await show();
    expect(screen.queryByText("Anyone on the internet can join")).toBeNull();
    expect(screen.getByText("Anyone can join (outside members not allowed)")).toBeVisible();
    expect(screen.getByText("Anyone can join (outside members not stated)")).toBeVisible();
  });

  it("a partly read member list says so, and its outside count is at least", async () => {
    route(() => json(200, dto({ state: "PARTIAL", membersStatus: "PARTIAL", membersRead: 0, groups: [group({ membersRead: "PARTIAL", outsideMembers: 2, outsideDomains: ["x.test"] })] })));
    await show();
    expect(screen.getByText("Not every member read")).toBeVisible();
    expect(screen.getByText("At least 2 outside members")).toBeVisible();
  });

  it("a failed read is never fine", async () => {
    route(() => json(200, dto({ state: "FAILED", message: null, groups: [] })));
    await show();
    expect(screen.getByText("Radar could not read your groups on this scan. That does not mean they are fine.")).toBeVisible();
  });

  it("refused and a broken answer are never fine", async () => {
    route(() => json(200, dto({ state: "REFUSED", message: null, groups: [] })));
    await show();
    expect(screen.getByText("Google refused to show Radar your groups. Nothing is shown as fine.")).toBeVisible();

    route(() => json(200, { state: "READ" }));
    await show();
    expect(screen.getAllByText(/We couldn't load your groups/).length).toBeGreaterThan(0);

  });

  it("off for the tenant (404): no section at all", async () => {
    route(() => json(404, {}));
    await show();
    expect(document.getElementById("groups")).toBeNull();
  });

  it("a partial grant names what is missing and offers to allow again, and takes only its own grant notice", async () => {
    route(() => json(200, dto({ state: "WAITING", groups: [], missingScopes: [{ scope: "https://www.googleapis.com/auth/apps.groups.settings", sentence: "" }] })));
    await show("/security?grant=GROUPS_READ&grant_error=partial");
    expect(screen.getByText(/Radar was not allowed to see your groups' settings/)).toBeVisible();
    expect(screen.getByRole("link", { name: "Allow again" })).toHaveAttribute("href", GRANT);
    expect(screen.getByText(/The groups section says what Radar may not see/)).toBeVisible();
  });

  it("does not take the settings audit's grant notice", async () => {
    route(() => json(200, dto()));
    await show("/security?granted=1");
    expect(screen.queryByText("Permission granted.")).toBeNull();
  });
});
