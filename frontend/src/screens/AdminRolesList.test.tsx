/**
 * Settings audit spec 2026-11-20 §2: Security's "Admin roles" list. Every assignment in words, groups counted and never
 * named, and a read Radar could not make never reads as "no admins".
 */
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { RoleAssignmentDto, RolesDto } from "../api/types";
import { act, render, screen, within } from "../test/render";
import AdminRolesList from "./AdminRolesList";

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}

function assignment(over: Partial<RoleAssignmentDto> = {}): RoleAssignmentDto {
  return {
    roleName: "Super Admin",
    superAdmin: true,
    assigneeKind: "SEAT",
    assignee: "admin@example.com",
    seatId: "s1",
    scopePath: null,
    conditional: false,
    expiresOn: null,
    description: "Super Admin",
    ...over,
  };
}

function roles(over: Partial<RolesDto> = {}): RolesDto {
  return { state: "READ", message: null, jobId: "job-1", assignments: [], groupCount: 0, grantUrl: null, ...over };
}

async function show(response: Response) {
  vi.mocked(fetch).mockImplementation(async (input) =>
    String(input) === "/api/v1/security/roles?jobId=job-1" ? response.clone() : new Response(null, { status: 500 }),
  );
  let view: ReturnType<typeof render> | undefined;
  await act(async () => {
    view = render(<AdminRolesList jobId="job-1" scanStatus="COMPLETE" />);
  });
  return view!;
}

describe("AdminRolesList", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("lists every assignment in words, groups and unknown accounts included", async () => {
    await show(
      jsonResponse(
        200,
        roles({
          assignments: [
            assignment(),
            assignment({ roleName: "Help Desk Admin", superAdmin: false, assignee: "carol@example.com", scopePath: "/Sales", expiresOn: "2026-12-04", description: "Help Desk Admin for /Sales, until 4 December 2026" }),
            assignment({ roleName: "User Management Admin", superAdmin: false, assigneeKind: "GROUP", assignee: "a group", seatId: null, description: "User Management Admin" }),
            assignment({ roleName: "Services Admin", superAdmin: false, assigneeKind: "UNMATCHED", assignee: "an account Radar has no record of", seatId: null, description: "Services Admin" }),
          ],
          groupCount: 1,
        }),
      ),
    );
    expect(screen.getByRole("heading", { level: 2, name: "Admin roles" })).toBeVisible();
    const items = within(screen.getByRole("list", { name: "Admin roles" })).getAllByRole("listitem");
    expect(items.map((li) => li.textContent)).toEqual([
      "admin@example.com: Super Admin",
      "carol@example.com: Help Desk Admin for /Sales, until 4 December 2026",
      "a group: User Management Admin",
      "an account Radar has no record of: Services Admin",
    ]);
    expect(screen.getByText("1 group holds an admin role: everyone in it is an admin, and Radar cannot see who that is.")).toBeVisible();
  });

  it("counts groups, in the spec's words for more than one", async () => {
    await show(jsonResponse(200, roles({ assignments: [assignment({ assigneeKind: "GROUP", assignee: "a group" })], groupCount: 2 })));
    expect(screen.getByText("2 groups hold an admin role: everyone in them is an admin, and Radar cannot see who that is.")).toBeVisible();
  });

  it("says Google listed none only when it read them", async () => {
    await show(jsonResponse(200, roles()));
    expect(screen.getByText("Google listed no admin role assignments on this scan.")).toBeVisible();
    expect(screen.queryByText(/groups? holds?/)).toBeNull();
  });

  it("renders nothing before the roles are allowed: the settings section asks for them", async () => {
    const { container } = await show(jsonResponse(200, roles({ state: "OFFER", message: "…" })));
    expect(container).toBeEmptyDOMElement();
  });

  it("after a partial grant without the roles, says they were not allowed, with Allow, never the six-settings offer", async () => {
    await show(jsonResponse(200, roles({ state: "NOT_ALLOWED", message: "Radar was not allowed to see admin roles.", grantUrl: "https://elsewhere.example/" })));
    expect(screen.getByRole("heading", { level: 2, name: "Admin roles" })).toBeVisible();
    expect(screen.getByText("Radar was not allowed to see admin roles.")).toBeVisible();
    expect(screen.getByRole("link", { name: "Allow" })).toHaveAttribute("href", "/oauth2/grant?feature=SECURITY_READ&return=%2Fsecurity%23settings-audit");
    expect(screen.queryByText(/six settings/)).toBeNull();
    expect(screen.queryByRole("list")).toBeNull();
  });

  it("not allowed without a sentence still names the admin roles", async () => {
    await show(jsonResponse(200, roles({ state: "NOT_ALLOWED", message: null })));
    expect(screen.getByText("Radar was not allowed to see admin roles.")).toBeVisible();
  });

  it("renders nothing when the feature is off (404)", async () => {
    const { container } = await show(jsonResponse(404, {}));
    expect(container).toBeEmptyDOMElement();
  });

  it("says when the next scan reads them, in a live region", async () => {
    await show(jsonResponse(200, roles({ state: "WAITING", message: "Radar reads your settings on your next scan." })));
    expect(screen.getByRole("status")).toHaveTextContent("Radar reads your settings on your next scan.");
  });

  it("waiting without a sentence names the admin roles and promises no scan", async () => {
    await show(jsonResponse(200, roles({ state: "WAITING", message: null })));
    expect(screen.getByRole("status")).toHaveTextContent("Radar has not read your admin roles yet.");
    expect(screen.queryByText(/settings/)).toBeNull();
  });

  it("Refused and Failed never read as complete or as none", async () => {
    await show(jsonResponse(200, roles({ state: "REFUSED", message: null })));
    expect(screen.getByText("Google refused to show Radar your admin roles. Nothing is shown as complete.")).toBeVisible();
  });

  it("Failed, in the server's words or the screen's", async () => {
    await show(jsonResponse(200, roles({ state: "FAILED", message: null })));
    expect(screen.getByText("Radar could not read your admin roles on this scan. That does not mean there are none.")).toBeVisible();
  });

  it("a load that fails, or a state it does not know, says it could not load", async () => {
    await show(jsonResponse(500, {}));
    expect(screen.getByText("Could not load the admin roles right now. That does not mean there are none.")).toBeVisible();
  });

  it("a state it does not know is not a list", async () => {
    await show(jsonResponse(200, roles({ state: "NEW" as RolesDto["state"] })));
    expect(screen.getByText("Could not load the admin roles right now. That does not mean there are none.")).toBeVisible();
  });
});
