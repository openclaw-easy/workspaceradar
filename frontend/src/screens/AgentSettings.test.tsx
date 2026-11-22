/**
 * AgentSettings: how the admin steers the agent. Every switch says what it does before it is
 * pressed and what happens next after; every save is sent as the body the server expects, and a
 * refusal is said in words, with the switch left where the server has it.
 */
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { AgentSettingsDto, PreferenceDto, RoutineDto } from "../api/types";
import { routineDto } from "../test/agent";
import { billingDto, jsonResponse, WithBilling } from "../test/billing";
import { render, screen, waitFor, within } from "../test/render";
import { renderAt } from "../test/router";
import AgentSettings from "./AgentSettings";

type Handler = (init?: RequestInit) => Response | Promise<Response>;

const SETTINGS: AgentSettingsDto = { timeZone: "Europe/Berlin", namesInEmail: false, agentName: "Radar", actionsEnabled: false, canSuspend: false, suspensionsEnabled: true };

const ROUTINES: RoutineDto[] = [
  routineDto({ kind: "WEEKLY_BRIEFING" }),
  routineDto({ kind: "CHANGES" }),
  routineDto({ kind: "RENEWAL_COUNTDOWN", available: false, unavailableReason: "NOT_ANNUAL" }),
  routineDto({ kind: "MONTHLY_SAVINGS_STATEMENT" }),
];

function pref(over: Partial<PreferenceDto> = {}): PreferenceDto {
  return {
    id: "pref-1",
    kind: "IGNORE_SEAT",
    value: "seat-1",
    label: "board@example.com",
    reason: "board member",
    createdAt: "2026-10-20T09:00:00Z",
    createdBy: "admin@example.com",
    ...over,
  };
}

/** Serves the three reads, and whatever a test adds by "METHOD path". */
function serve(
  over: Partial<{ settings: AgentSettingsDto | Response; routines: RoutineDto[]; prefs: PreferenceDto[] }> = {},
  writes: Record<string, Handler> = {},
) {
  vi.mocked(fetch).mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? "GET";
    const write = writes[`${method} ${url}`];
    if (write) return write(init);
    if (method === "GET" && url === "/api/v1/agent/settings") {
      const s = over.settings ?? SETTINGS;
      return s instanceof Response ? s.clone() : jsonResponse(200, s);
    }
    if (method === "GET" && url === "/api/v1/agent/routines") return jsonResponse(200, over.routines ?? ROUTINES);
    if (method === "GET" && url === "/api/v1/agent/preferences") return jsonResponse(200, over.prefs ?? []);
    return new Response(null, { status: 500 });
  });
}

function renderSettings(
  opts: {
    locked?: boolean; refresh?: () => Promise<null>; path?: string; planKey?: string; securityReads?: boolean; driveSharing?: boolean; mobileDevices?: boolean;
    groupsAudit?: boolean;
  } = {},
) {
  return renderAt(
    opts.path ?? "/settings",
    <WithBilling billing={opts.locked ? billingDto() : null} refresh={opts.refresh}>
      <AgentSettings adminEmail="admin@example.com" planKey={opts.planKey} securityReadsEnabled={opts.securityReads} driveSharingEnabled={opts.driveSharing}
        mobileDevicesEnabled={opts.mobileDevices} groupsAuditEnabled={opts.groupsAudit} />
    </WithBilling>,
  );
}

const calls = (method: string, url: string) =>
  vi.mocked(fetch).mock.calls.filter(([u, init]) => String(u) === url && (init?.method ?? "GET") === method);
const bodyOf = (method: string, url: string, n = 0) => JSON.parse(String(calls(method, url)[n][1]?.body));

const routineGroup = (name: string) => screen.getByRole("group", { name });

describe("AgentSettings", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  describe("Approved actions", () => {
    it("says approvals are not available in this deployment, and offers no permission", async () => {
      serve();
      renderSettings();
      expect(await screen.findByRole("heading", { name: "Approved actions" })).toBeVisible();
      expect(screen.getByText("Approved actions: not yet available in this deployment")).toBeVisible();
      expect(screen.queryByText(/Permission to suspend users/)).toBeNull();
      expect(screen.queryByRole("link", { name: "grant it now" })).toBeNull();
    });

    it("says nothing about suspending while suspensions are off, even with the permission held", async () => {
      serve({ settings: { ...SETTINGS, actionsEnabled: true, canSuspend: true, suspensionsEnabled: false } });
      renderSettings();
      expect(await screen.findByText("Approved actions: on")).toBeVisible();
      expect(screen.queryByText(/Permission to suspend users/)).toBeNull();
    });

    it("says they are on, and that the permission to suspend users is granted", async () => {
      serve({ settings: { ...SETTINGS, actionsEnabled: true, canSuspend: true } });
      renderSettings();
      expect(await screen.findByText("Approved actions: on")).toBeVisible();
      expect(screen.getByText("Permission to suspend users: granted")).toBeVisible();
      expect(screen.queryByRole("link", { name: "grant it now" })).toBeNull();
    });

    it("says when the permission is still to come, and links to Google's screen for it", async () => {
      serve({ settings: { ...SETTINGS, actionsEnabled: true, canSuspend: false } });
      renderSettings();
      const line = await screen.findByText(/^Permission to suspend users: not yet\./);
      expect(line).toHaveTextContent(
        "Permission to suspend users: not yet. Google asks for it the first time you approve a suspension; you can also grant it now.",
      );
      expect(within(line).getByRole("link", { name: "grant it now" })).toHaveAttribute("href", "/oauth2/grant?return=%2Fsettings");
    });

    it("ignores the permission when actions are off, whatever the server says", async () => {
      serve({ settings: { ...SETTINGS, actionsEnabled: false, canSuspend: true } });
      renderSettings();
      await screen.findByText("Approved actions: not yet available in this deployment");
      expect(screen.queryByText(/granted/)).toBeNull();
    });
  });

  describe("Permissions (settings audit spec §4.2)", () => {
    const SCOPES = [
      "https://www.googleapis.com/auth/cloud-identity.policies.readonly",
      "https://www.googleapis.com/auth/admin.directory.orgunit.readonly",
      "https://www.googleapis.com/auth/admin.directory.rolemanagement.readonly",
    ];
    const READ_GRANT = "/oauth2/grant?feature=SECURITY_READ&return=%2Fsettings%3Fgrant%3DSECURITY_READ";
    const audit = (missing: string[]) =>
      jsonResponse(200, { state: "READ", message: null, jobId: "job-1", scanStartedAt: null, checks: [], missingScopes: missing.map((scope) => ({ scope, sentence: "" })), grantUrl: null });
    const securityCalls = () => vi.mocked(fetch).mock.calls.filter(([u]) => String(u).startsWith("/api/v1/security"));

    it("with the security reads off, the card is as before: no Permissions heading, no read line, no request", async () => {
      serve({ settings: { ...SETTINGS, actionsEnabled: true, canSuspend: true } });
      renderSettings();
      expect(await screen.findByText("Permission to suspend users: granted")).toBeVisible();
      expect(screen.queryByRole("heading", { name: "Permissions" })).toBeNull();
      expect(screen.queryByText(/Read settings, org units and admin roles/)).toBeNull();
      expect(securityCalls()).toHaveLength(0);
    });

    it("says the read permission is allowed when no read scope is missing, with the suspend line under it", async () => {
      serve({ settings: { ...SETTINGS, actionsEnabled: true, canSuspend: true } }, { "GET /api/v1/security/settings": () => audit([]) });
      renderSettings({ securityReads: true });
      expect(await screen.findByText("Read settings, org units and admin roles: allowed")).toBeVisible();
      expect(screen.getByRole("heading", { level: 3, name: "Permissions" })).toBeVisible();
      expect(screen.getByText("Permission to suspend users: granted")).toBeVisible();
      expect(screen.queryByRole("link", { name: "Allow in Google" })).toBeNull();
    });

    it("says partly when some are missing, and links Google's screen from the app's own address", async () => {
      serve({}, { "GET /api/v1/security/settings": () => audit([SCOPES[2]]) });
      renderSettings({ securityReads: true });
      const line = await screen.findByText(/^Read settings, org units and admin roles: partly/);
      expect(within(line).getByRole("link", { name: "Allow in Google" })).toHaveAttribute("href", READ_GRANT);
      // Actions off: no suspend line.
      expect(screen.queryByText(/Permission to suspend users/)).toBeNull();
    });

    it("says not yet when none is held", async () => {
      serve({}, { "GET /api/v1/security/settings": () => audit(SCOPES) });
      renderSettings({ securityReads: true });
      const line = await screen.findByText(/^Read settings, org units and admin roles: not yet/);
      expect(within(line).getByRole("link", { name: "Allow in Google" })).toHaveAttribute("href", READ_GRANT);
    });

    it("never says allowed when the answer does not come", async () => {
      serve({}, { "GET /api/v1/security/settings": () => new Response(null, { status: 500 }) });
      renderSettings({ securityReads: true });
      expect(await screen.findByText("Read settings, org units and admin roles: could not check right now")).toBeVisible();
      expect(screen.queryByText(/: allowed/)).toBeNull();
    });

    it("says nothing about reading when the server has the feature off after all", async () => {
      serve({}, { "GET /api/v1/security/settings": () => new Response(null, { status: 404 }) });
      renderSettings({ securityReads: true });
      await screen.findByText("Approved actions: not yet available in this deployment");
      await waitFor(() => expect(securityCalls()).toHaveLength(1));
      expect(screen.queryByText(/Read settings, org units and admin roles/)).toBeNull();
    });

    it("tells a partial read grant in its own words on the way back (the ?grant= marker)", async () => {
      serve({}, { "GET /api/v1/security/settings": () => audit([SCOPES[2]]) });
      renderSettings({ securityReads: true, path: "/settings?grant=SECURITY_READ&grant_error=partial" });
      expect(
        await screen.findByText(
          "Google stored the permission without part of what Radar asked for. Security's settings section says what Radar may not see; allow it again and leave every box ticked.",
        ),
      ).toBeVisible();
    });
  });

  describe("coming back from Google's permission screen", () => {
    it("says the permission was granted, and claims nothing about approvals it hasn't read", async () => {
      serve();
      renderSettings({ path: "/settings?granted=1" });
      expect(await screen.findByText("Permission granted.")).toBeVisible();
      expect(screen.getAllByText(/Permission granted/)).toHaveLength(1);
    });

    it.each([
      ["wrong_account", "That was a different Google account. Grant the permission from the account that connected this domain."],
      ["cancelled", "Google's permission screen was closed. Nothing changed."],
      ["failed", "The permission could not be stored. Try again in a minute."],
      ["partial", "Google stored the permission without the one to suspend users. Grant it again and leave every box ticked."],
    ])("says what %s means", async (code, text) => {
      serve();
      renderSettings({ path: `/settings?grant_error=${code}` });
      expect(await screen.findByText(text)).toBeVisible();
    });

    it("says nothing when the admin simply opens Settings", async () => {
      serve();
      renderSettings();
      await screen.findByRole("heading", { name: "What your agent emails you" });
      expect(screen.queryByText(/Permission granted/)).toBeNull();
    });
  });

  describe("Routines", () => {
    it("lists the routines on offer with a switch and what each sends, and nothing else", async () => {
      // A server listing more than is on offer: the extra kinds are not shown.
      serve();
      renderSettings();
      expect(await screen.findByRole("heading", { name: "What your agent emails you" })).toBeVisible();
      const weekly = routineGroup("Weekly briefing");
      expect(within(weekly).getByRole("switch", { name: "Weekly briefing" })).not.toBeChecked();
      expect(within(weekly).getByText(/Monday at 07:00/)).toBeVisible();
      expect(within(routineGroup("Change emails")).getByText(/skipped when the weekly briefing is due within a day/)).toBeVisible();
      expect(within(routineGroup("Renewal countdown")).getByText(/90, 30 and 16 days before your renewal/)).toBeVisible();
      expect(screen.queryByRole("group", { name: "Monthly savings statement" })).toBeNull();
      // The admin is told where the emails go before switching anything on.
      expect(screen.getByText(/admin@example\.com/)).toBeVisible();
    });

    it("offers the renewal countdown only on an annual plan, and says why not on any other", async () => {
      serve();
      renderSettings();
      const renewal = await screen.findByRole("group", { name: "Renewal countdown" });
      expect(within(renewal).getByRole("switch", { name: "Renewal countdown" })).toBeDisabled();
      expect(within(renewal).getByText("Only for an annual plan: a Flexible plan has nothing to renew. Declare yours under Your Workspace plan.")).toBeVisible();
    });

    it("switches the renewal countdown on where it is available, and says when it goes", async () => {
      const on = routineDto({ kind: "RENEWAL_COUNTDOWN", enabled: true, recipient: "admin@example.com", firstSendSoon: true });
      serve({ routines: [routineDto({ kind: "RENEWAL_COUNTDOWN" })] }, { "PUT /api/v1/agent/routines/RENEWAL_COUNTDOWN": () => jsonResponse(200, on) });
      renderSettings();
      const renewal = await screen.findByRole("group", { name: "Renewal countdown" });
      await userEvent.click(within(renewal).getByRole("switch", { name: "Renewal countdown" }));
      expect(await within(renewal).findByText("On. First email within 15 minutes, to admin@example.com.")).toBeVisible();
      expect(bodyOf("PUT", "/api/v1/agent/routines/RENEWAL_COUNTDOWN")).toEqual({ enabled: true });
    });

    it("says a countdown left on after the plan changed is sending nothing", async () => {
      serve({ routines: [routineDto({ kind: "RENEWAL_COUNTDOWN", enabled: true, available: false, unavailableReason: "NOT_ANNUAL", recipient: "admin@example.com" })] });
      renderSettings();
      const renewal = await screen.findByRole("group", { name: "Renewal countdown" });
      expect(within(renewal).getByText(/^On, but nothing is being sent\. Only for an annual plan/)).toBeVisible();
      expect(within(renewal).getByRole("switch", { name: "Renewal countdown" })).toBeEnabled();
    });

    it("asks for the routines again when the plan saved above them changes, so the countdown is not left saying the old plan", async () => {
      let routines = [routineDto({ kind: "RENEWAL_COUNTDOWN", available: false, unavailableReason: "NOT_ANNUAL" })];
      vi.mocked(fetch).mockImplementation(async (input) => {
        const url = String(input);
        if (url === "/api/v1/agent/settings") return jsonResponse(200, SETTINGS);
        if (url === "/api/v1/agent/routines") return jsonResponse(200, routines);
        if (url === "/api/v1/agent/preferences") return jsonResponse(200, []);
        return new Response(null, { status: 500 });
      });
      const tree = (planKey: string) => (
        <MemoryRouter>
          <WithBilling billing={null}>
            <AgentSettings adminEmail="admin@example.com" planKey={planKey} />
          </WithBilling>
        </MemoryRouter>
      );
      const { rerender } = render(tree("FLEXIBLE|"));
      const renewal = await screen.findByRole("group", { name: "Renewal countdown" });
      expect(within(renewal).getByRole("switch", { name: "Renewal countdown" })).toBeDisabled();
      expect(calls("GET", "/api/v1/agent/routines").length).toBe(1);

      rerender(tree("FLEXIBLE|"));
      expect(calls("GET", "/api/v1/agent/routines").length).toBe(1);

      routines = [routineDto({ kind: "RENEWAL_COUNTDOWN" })];
      rerender(tree("ANNUAL_COMMITMENT|2027-03-01"));
      await waitFor(() => expect(within(routineGroup("Renewal countdown")).getByRole("switch", { name: "Renewal countdown" })).toBeEnabled());
      expect(calls("GET", "/api/v1/agent/routines").length).toBe(2);
    });

    it("says why a routine is unavailable, with its switch disabled", async () => {
      serve({ routines: [routineDto({ kind: "WEEKLY_BRIEFING" }), routineDto({ kind: "CHANGES", available: false, unavailableReason: "SIGN_IN_AGAIN" })] });
      renderSettings();
      const changes = await screen.findByRole("group", { name: "Change emails" });
      expect(within(changes).getByRole("switch", { name: "Change emails" })).toBeDisabled();
      expect(within(changes).getByText("Sign in again to turn this on: we need to know where to send it.")).toBeVisible();
    });

    it("on a free domain offers the paid plan instead of a switch, but a routine already on can still be switched off", async () => {
      serve({ routines: [routineDto({ kind: "WEEKLY_BRIEFING" }), routineDto({ kind: "CHANGES", enabled: true, recipient: "admin@example.com" })] });
      renderSettings({ locked: true });
      const weekly = await screen.findByRole("group", { name: "Weekly briefing" });
      expect(within(weekly).getByRole("button", { name: "Turn on, part of WorkspaceRadar Paid" })).toBeVisible();
      expect(within(weekly).queryByRole("switch")).toBeNull();
      expect(within(routineGroup("Change emails")).getByRole("switch", { name: "Change emails" })).toBeChecked();
    });

    it("a routine that is on while the plan has lapsed says nothing is being sent, and offers the plan", async () => {
      serve({
        routines: [
          routineDto({ kind: "WEEKLY_BRIEFING", enabled: true, recipient: "admin@example.com", available: false, unavailableReason: "PAID_FEATURE" }),
          routineDto({ kind: "CHANGES" }),
        ],
      });
      renderSettings({ locked: true });
      const weekly = await screen.findByRole("group", { name: "Weekly briefing" });
      expect(within(weekly).getByRole("switch", { name: "Weekly briefing" })).toBeEnabled();
      expect(within(weekly).getByText("On, but nothing is being sent: this is part of WorkspaceRadar Paid. It picks up again when you subscribe.")).toBeVisible();
      expect(within(weekly).getByRole("button", { name: "Subscribe, part of WorkspaceRadar Paid" })).toBeVisible();
      expect(within(weekly).queryByText(/Scheduled|First briefing|Next:/)).toBeNull();
    });

    it("switching one on says when the first email goes, and to whom", async () => {
      serve(
        {},
        {
          "PUT /api/v1/agent/routines/WEEKLY_BRIEFING": () =>
            jsonResponse(200, routineDto({ enabled: true, recipient: "admin@example.com", firstSendSoon: true, nextRunAt: "2026-10-28T18:15:00Z" })),
        },
      );
      renderSettings();
      const user = userEvent.setup();
      await user.click(await screen.findByRole("switch", { name: "Weekly briefing" }));
      const weekly = routineGroup("Weekly briefing");
      expect(await within(weekly).findByText("On. First briefing within 15 minutes, to admin@example.com.")).toBeVisible();
      expect(within(weekly).getByRole("switch", { name: "Weekly briefing" })).toBeChecked();
      expect(bodyOf("PUT", "/api/v1/agent/routines/WEEKLY_BRIEFING")).toEqual({ enabled: true });
    });

    it("states the next run in the tenant's zone", async () => {
      serve(
        { settings: { ...SETTINGS, timeZone: "America/New_York" } },
        {
          "PUT /api/v1/agent/routines/WEEKLY_BRIEFING": () =>
            jsonResponse(200, routineDto({ kind: "WEEKLY_BRIEFING", enabled: true, recipient: "admin@example.com", nextRunAt: "2026-12-07T12:00:00Z" })),
        },
      );
      renderSettings();
      await userEvent.click(await screen.findByRole("switch", { name: "Weekly briefing" }));
      expect(
        await within(routineGroup("Weekly briefing")).findByText(/^On\. Next: Monday 7 December at 07:00 (EST|GMT-5), to admin@example\.com\.$/),
      ).toBeVisible();
    });

    it("says a change email has no fixed time: it follows a rescan", async () => {
      serve({ routines: [routineDto({ kind: "CHANGES", enabled: true, recipient: "admin@example.com" })] });
      renderSettings();
      expect(
        await within(await screen.findByRole("group", { name: "Change emails" })).findByText(
          "On. Sent after the next rescan that finds a change, to admin@example.com.",
        ),
      ).toBeVisible();
    });

    it("a 402 on switching on says it is paid, catches billing up, and leaves the switch off", async () => {
      const refresh = vi.fn(async () => null);
      serve({}, { "PUT /api/v1/agent/routines/WEEKLY_BRIEFING": () => jsonResponse(402, { reason: "PAID_FEATURE" }) });
      renderSettings({ refresh });
      await userEvent.click(await screen.findByRole("switch", { name: "Weekly briefing" }));
      expect(await screen.findByText("Weekly briefing is part of WorkspaceRadar Paid.")).toBeVisible();
      expect(refresh).toHaveBeenCalled();
      expect(screen.getByRole("switch", { name: "Weekly briefing" })).not.toBeChecked();
    });

    it("a refusal is said in words the admin can act on", async () => {
      serve({}, { "PUT /api/v1/agent/routines/CHANGES": () => jsonResponse(409, { reason: "SIGN_IN_AGAIN" }) });
      renderSettings();
      await userEvent.click(await screen.findByRole("switch", { name: "Change emails" }));
      expect(await screen.findByText("Another admin has connected this domain since you signed in. Signing in again makes you the connected admin in their place.")).toBeVisible();
      expect(screen.getByRole("link", { name: "Sign in again" })).toHaveAttribute("href", "/oauth2/authorize");
    });

    it("switching one off says it is off", async () => {
      serve(
        { routines: [routineDto({ enabled: true, recipient: "admin@example.com", nextRunAt: "2026-11-02T06:00:00Z" })] },
        { "PUT /api/v1/agent/routines/WEEKLY_BRIEFING": () => jsonResponse(200, routineDto({ enabled: false })) },
      );
      renderSettings();
      const user = userEvent.setup();
      expect(await screen.findByText("On. Next: Monday 2 November at 07:00 CET, to admin@example.com.")).toBeVisible();
      await user.click(screen.getByRole("switch", { name: "Weekly briefing" }));
      expect(await screen.findByText("Off. No email is sent.")).toBeVisible();
      expect(bodyOf("PUT", "/api/v1/agent/routines/WEEKLY_BRIEFING")).toEqual({ enabled: false });
    });
  });

  describe("Email", () => {
    it("explains both modes and saves the switch", async () => {
      serve({}, { "PUT /api/v1/agent/settings": () => jsonResponse(200, { ...SETTINGS, namesInEmail: true }) });
      renderSettings();
      const user = userEvent.setup();
      const names = await screen.findByRole("switch", { name: "Name people in emails" });
      expect(names).not.toBeChecked();
      expect(
        screen.getByText(
          "Emails describe seats without naming anyone; every button opens the app, where you see the name before you decide.",
        ),
      ).toBeVisible();
      await user.click(names);
      expect(await screen.findByText("Emails name the seat on each proposal line.")).toBeVisible();
      expect(bodyOf("PUT", "/api/v1/agent/settings")).toEqual({ namesInEmail: true });
      expect(within(screen.getByRole("region", { name: "Names in emails" })).getByText("Saved.")).toBeVisible();
    });

    it("puts the switch back when the save fails", async () => {
      serve({}, { "PUT /api/v1/agent/settings": () => new Response(null, { status: 500 }) });
      renderSettings();
      await userEvent.click(await screen.findByRole("switch", { name: "Name people in emails" }));
      expect(await screen.findByText("We couldn't save that. Try again.")).toBeVisible();
      expect(screen.getByRole("switch", { name: "Name people in emails" })).not.toBeChecked();
    });
  });

  describe("Time zone", () => {
    it("saves the zone as soon as one is picked, and restates the routines' times in it", async () => {
      serve(
        { routines: [routineDto({ enabled: true, recipient: "admin@example.com", nextRunAt: "2026-11-02T06:00:00Z" })] },
        { "PUT /api/v1/agent/settings": () => jsonResponse(200, { ...SETTINGS, timeZone: "America/New_York" }) },
      );
      renderSettings();
      const user = userEvent.setup();
      const input = await screen.findByRole("combobox", { name: "Time zone" });
      expect(input).toHaveValue("Europe/Berlin");
      await user.clear(input);
      await user.type(input, "New_York");
      await user.click(await screen.findByRole("option", { name: "America/New York" }));
      expect(await within(screen.getByRole("region", { name: "Time zone" })).findByText("Saved.")).toBeVisible();
      expect(bodyOf("PUT", "/api/v1/agent/settings")).toEqual({ timeZone: "America/New_York" });
      expect(calls("GET", "/api/v1/agent/routines").length).toBe(2);
    });

    it("offers six common zones when the browser cannot list them all", async () => {
      vi.spyOn(Intl, "supportedValuesOf").mockImplementation(() => {
        throw new RangeError("not supported");
      });
      serve();
      renderSettings();
      await userEvent.click(await screen.findByRole("button", { name: "Open" }));
      expect(within(await screen.findByRole("listbox")).getAllByRole("option")).toHaveLength(6);
      vi.mocked(Intl.supportedValuesOf).mockRestore();
    });

    it("says a zone the server does not know was not saved", async () => {
      serve({}, { "PUT /api/v1/agent/settings": () => jsonResponse(400, { error: "UNKNOWN_TIME_ZONE" }) });
      renderSettings();
      const user = userEvent.setup();
      const input = await screen.findByRole("combobox", { name: "Time zone" });
      await user.clear(input);
      await user.type(input, "Dublin");
      await user.click(await screen.findByRole("option", { name: "Europe/Dublin" }));
      expect(await screen.findByText("That isn't a time zone we know. Pick one from the list.")).toBeVisible();
    });
  });

  describe("What I've been told", () => {
    it("lists every rule in words, with what it is about and why", async () => {
      serve({
        prefs: [
          pref(),
          pref({ id: "pref-2", kind: "IGNORE_KIND", value: "THIRD_PARTY_APP", label: "THIRD_PARTY_APP", reason: null }),
          pref({ id: "pref-3", kind: "IGNORE_OU", value: "/Board", label: "/Board", reason: null }),
        ],
      });
      renderSettings();
      const table = await screen.findByRole("table", { name: "What I've been told" });
      const rows = within(table).getAllByRole("row").slice(1);
      expect(rows).toHaveLength(3);
      expect(within(rows[0]).getByText("Never propose for this seat")).toBeVisible();
      expect(within(rows[0]).getByText("board@example.com")).toBeVisible();
      expect(within(rows[0]).getByText("board member")).toBeVisible();
      expect(within(rows[1]).getByText("Third-party apps authorised")).toBeVisible();
      expect(within(rows[2]).getByText("Never propose in this org unit")).toBeVisible();
    });

    it("says so when there is nothing yet", async () => {
      serve();
      renderSettings();
      expect(await screen.findByText(/Nothing yet\./)).toBeVisible();
    });

    it("a rule that can't be taken back because another admin connected says so, with the link", async () => {
      serve({ prefs: [pref()] }, { "DELETE /api/v1/agent/preferences/pref-1": () => jsonResponse(409, { reason: "SIGN_IN_AGAIN" }) });
      renderSettings();
      await userEvent.click(await screen.findByRole("button", { name: "Stop following: Never propose for this seat, board@example.com" }));
      expect(await screen.findByText("Another admin has connected this domain since you signed in. Signing in again makes you the connected admin in their place.")).toBeVisible();
      expect(screen.getByRole("link", { name: "Sign in again" })).toHaveAttribute("href", "/oauth2/authorize");
    });

    it("takes a rule back, and Undo puts it back as it was", async () => {
      serve(
        { prefs: [pref()] },
        {
          "DELETE /api/v1/agent/preferences/pref-1": () => new Response(null, { status: 204 }),
          "POST /api/v1/agent/preferences": () => jsonResponse(201, pref({ id: "pref-9" })),
        },
      );
      renderSettings();
      const user = userEvent.setup();
      await user.click(await screen.findByRole("button", { name: "Stop following: Never propose for this seat, board@example.com" }));
      expect(await screen.findByText("Rule taken back. I may propose for board@example.com again.")).toBeVisible();
      expect(screen.queryByRole("table", { name: "What I've been told" })).toBeNull();
      expect(calls("DELETE", "/api/v1/agent/preferences/pref-1")).toHaveLength(1);

      await user.click(screen.getByRole("button", { name: "Undo" }));
      const table = await screen.findByRole("table", { name: "What I've been told" });
      expect(within(table).getByText("board@example.com")).toBeVisible();
      expect(bodyOf("POST", "/api/v1/agent/preferences")).toEqual({ kind: "IGNORE_SEAT", value: "seat-1", reason: "board member" });
    });

    it("says when taking a rule back failed, and keeps the row", async () => {
      serve({ prefs: [pref()] }, { "DELETE /api/v1/agent/preferences/pref-1": () => new Response(null, { status: 500 }) });
      renderSettings();
      await userEvent.click(await screen.findByRole("button", { name: /^Stop following/ }));
      expect(await screen.findByText("That didn't save. Try again in a minute.")).toBeVisible();
      expect(screen.getByRole("table", { name: "What I've been told" })).toBeVisible();
    });

    it("a rule that can't be added because another admin connected says so, with the link, not 'try again'", async () => {
      serve({}, { "POST /api/v1/agent/preferences": () => jsonResponse(409, { reason: "SIGN_IN_AGAIN" }) });
      renderSettings();
      const user = userEvent.setup();
      const form = await screen.findByRole("form", { name: "Add a rule" });
      await user.type(within(form).getByLabelText("Seat's email address"), "cfo@example.com");
      await user.click(within(form).getByRole("button", { name: "Add rule" }));
      expect(await within(form).findByText(/Another admin has connected this domain/)).toBeVisible();
      expect(within(form).getByRole("link", { name: "Sign in again" })).toHaveAttribute("href", "/oauth2/authorize");
      expect(within(form).queryByText(/Try again in a minute/)).toBeNull();
    });

    it("adds a seat rule by the address the admin knows", async () => {
      serve(
        {},
        { "POST /api/v1/agent/preferences": () => jsonResponse(201, pref({ id: "pref-5", label: "cfo@example.com", reason: "keeps it" })) },
      );
      renderSettings();
      const user = userEvent.setup();
      const form = await screen.findByRole("form", { name: "Add a rule" });
      await user.type(within(form).getByLabelText("Seat's email address"), "cfo@example.com");
      await user.type(within(form).getByLabelText("Why (optional)"), "keeps it");
      await user.click(within(form).getByRole("button", { name: "Add rule" }));
      expect(await screen.findByRole("table", { name: "What I've been told" })).toBeVisible();
      expect(screen.getByText("cfo@example.com")).toBeVisible();
      expect(bodyOf("POST", "/api/v1/agent/preferences")).toEqual({ kind: "IGNORE_SEAT", value: "cfo@example.com", reason: "keeps it" });
      expect(within(form).getByLabelText("Seat's email address")).toHaveValue("");
    });

    it("adds a finding-kind rule from a list, and an org unit by path", async () => {
      serve(
        {},
        {
          "POST /api/v1/agent/preferences": (init) => {
            const body = JSON.parse(String(init?.body));
            return jsonResponse(201, pref({ id: `p-${body.kind}`, kind: body.kind, value: body.value, label: body.value, reason: null }));
          },
        },
      );
      renderSettings();
      const user = userEvent.setup();
      const form = await screen.findByRole("form", { name: "Add a rule" });
      await user.selectOptions(within(form).getByLabelText("Rule"), "IGNORE_KIND");
      await user.selectOptions(within(form).getByLabelText("Kind of finding"), "NO_2SV");
      await user.click(within(form).getByRole("button", { name: "Add rule" }));
      expect(await within(await screen.findByRole("table", { name: "What I've been told" })).findByText("Without 2-step verification")).toBeVisible();
      expect(bodyOf("POST", "/api/v1/agent/preferences")).toEqual({ kind: "IGNORE_KIND", value: "NO_2SV", reason: null });

      await user.selectOptions(within(form).getByLabelText("Rule"), "IGNORE_OU");
      await user.type(within(form).getByLabelText("Org unit path"), "/Contractors");
      await user.click(within(form).getByRole("button", { name: "Add rule" }));
      expect(await screen.findByText("/Contractors")).toBeVisible();
      expect(bodyOf("POST", "/api/v1/agent/preferences", 1)).toEqual({ kind: "IGNORE_OU", value: "/Contractors", reason: null });
    });

    it("offers the settings kinds to mute only with the security reads on (final review 9)", async () => {
      serve({});
      const { unmount } = renderSettings({ securityReads: true });
      const user = userEvent.setup();
      let form = await screen.findByRole("form", { name: "Add a rule" });
      await user.selectOptions(within(form).getByLabelText("Rule"), "IGNORE_KIND");
      const on = within(within(form).getByLabelText("Kind of finding")).getAllByRole("option").map((o) => o.getAttribute("value"));
      expect(on).toEqual(expect.arrayContaining(["SETTING_2SV_NOT_ENFORCED", "SETTING_DRIVE_PUBLIC_LINKS", "ADMIN_ROLE_VIA_GROUP"]));
      expect(within(form).getByRole("option", { name: "Settings allowing public Drive links" })).toBeInTheDocument();
      unmount();

      renderSettings();
      form = await screen.findByRole("form", { name: "Add a rule" });
      await user.selectOptions(within(form).getByLabelText("Rule"), "IGNORE_KIND");
      const off = within(within(form).getByLabelText("Kind of finding")).getAllByRole("option").map((o) => o.getAttribute("value"));
      expect(off).toContain("NO_2SV");
      expect(off.filter((v) => v?.startsWith("SETTING_") || v === "ADMIN_ROLE_VIA_GROUP")).toEqual([]);
    });

    it("offers the Drive sharing kind to mute only with Drive sharing on (Drive sharing spec §6.4, §7.2)", async () => {
      serve({});
      const { unmount } = renderSettings({ driveSharing: true });
      const user = userEvent.setup();
      let form = await screen.findByRole("form", { name: "Add a rule" });
      await user.selectOptions(within(form).getByLabelText("Rule"), "IGNORE_KIND");
      expect(within(form).getByRole("option", { name: "People with files open to anyone" })).toHaveAttribute("value", "DRIVE_FILES_PUBLIC");
      // The two gates are apart: Drive on does not bring the settings kinds.
      const on = within(within(form).getByLabelText("Kind of finding")).getAllByRole("option").map((o) => o.getAttribute("value"));
      expect(on.filter((v) => v?.startsWith("SETTING_"))).toEqual([]);
      unmount();

      renderSettings({ securityReads: true });
      form = await screen.findByRole("form", { name: "Add a rule" });
      await user.selectOptions(within(form).getByLabelText("Rule"), "IGNORE_KIND");
      const off = within(within(form).getByLabelText("Kind of finding")).getAllByRole("option").map((o) => o.getAttribute("value"));
      expect(off).toContain("SETTING_DRIVE_PUBLIC_LINKS");
      expect(off).not.toContain("DRIVE_FILES_PUBLIC");
    });

    it("offers the device kinds to mute only with the device read on (mobile devices spec §5)", async () => {
      serve({});
      const { unmount } = renderSettings({ mobileDevices: true });
      const user = userEvent.setup();
      let form = await screen.findByRole("form", { name: "Add a rule" });
      await user.selectOptions(within(form).getByLabelText("Rule"), "IGNORE_KIND");
      const on = within(within(form).getByLabelText("Kind of finding")).getAllByRole("option").map((o) => o.getAttribute("value"));
      expect(on).toEqual(expect.arrayContaining(["DEVICE_ON_LEAVER", "DEVICE_COMPROMISED"]));
      expect(on).not.toContain("DRIVE_FILES_PUBLIC");
      unmount();

      renderSettings();
      form = await screen.findByRole("form", { name: "Add a rule" });
      await user.selectOptions(within(form).getByLabelText("Rule"), "IGNORE_KIND");
      const off = within(within(form).getByLabelText("Kind of finding")).getAllByRole("option").map((o) => o.getAttribute("value"));
      expect(off).not.toContain("DEVICE_ON_LEAVER");
      expect(off).not.toContain("DEVICE_COMPROMISED");
    });

    it("offers the three groups kinds to mute only with the groups audit on (groups audit spec §5)", async () => {
      serve({});
      const { unmount } = renderSettings({ groupsAudit: true });
      const user = userEvent.setup();
      let form = await screen.findByRole("form", { name: "Add a rule" });
      await user.selectOptions(within(form).getByLabelText("Rule"), "IGNORE_KIND");
      const on = within(within(form).getByLabelText("Kind of finding")).getAllByRole("option").map((o) => o.getAttribute("value"));
      expect(on.filter((v) => v?.startsWith("GROUP_"))).toEqual(["GROUP_OPEN_TO_INTERNET", "GROUP_OUTSIDE_MEMBERS", "GROUP_OWNED_BY_LEAVERS"]);
      expect(on).not.toContain("DRIVE_FILES_PUBLIC");
      unmount();

      renderSettings({ driveSharing: true, securityReads: true });
      form = await screen.findByRole("form", { name: "Add a rule" });
      await user.selectOptions(within(form).getByLabelText("Rule"), "IGNORE_KIND");
      const off = within(within(form).getByLabelText("Kind of finding")).getAllByRole("option").map((o) => o.getAttribute("value"));
      expect(off.filter((v) => v?.startsWith("GROUP_"))).toEqual([]);
    });

    it("says why a rule was not added", async () => {
      let answer = jsonResponse(400, { error: "UNKNOWN_SEAT" });
      serve({}, { "POST /api/v1/agent/preferences": () => answer.clone() });
      renderSettings();
      const user = userEvent.setup();
      const form = await screen.findByRole("form", { name: "Add a rule" });
      await user.type(within(form).getByLabelText("Seat's email address"), "nobody@example.com");
      await user.click(within(form).getByRole("button", { name: "Add rule" }));
      expect(await screen.findByText("No seat with that address in your last scan.")).toBeVisible();

      answer = jsonResponse(409, { reason: "ALREADY_SET" });
      await user.click(within(form).getByRole("button", { name: "Add rule" }));
      expect(await screen.findByText("That rule is already there.")).toBeVisible();

      answer = jsonResponse(400, { error: "UNKNOWN_ORG_UNIT" });
      await user.selectOptions(within(form).getByLabelText("Rule"), "IGNORE_OU");
      await user.type(within(form).getByLabelText("Org unit path"), "Contractors");
      await user.click(within(form).getByRole("button", { name: "Add rule" }));
      expect(await screen.findByText("An org unit path starts with a slash, like /Contractors.")).toBeVisible();
    });

    it("asks for a value before sending", async () => {
      serve();
      renderSettings();
      const form = await screen.findByRole("form", { name: "Add a rule" });
      await userEvent.click(within(form).getByRole("button", { name: "Add rule" }));
      expect(await screen.findByText("Enter the seat's email address.")).toBeVisible();
      expect(calls("POST", "/api/v1/agent/preferences")).toHaveLength(0);
    });
  });

  describe("loading", () => {
    it("renders nothing when the agent is off on the server", async () => {
      serve({ settings: new Response(null, { status: 404 }) });
      const { container } = renderSettings();
      await waitFor(() => expect(calls("GET", "/api/v1/agent/settings")).toHaveLength(1));
      await waitFor(() => expect(screen.queryByLabelText("Loading your agent's settings")).toBeNull());
      expect(container).toBeEmptyDOMElement();
    });

    it("offers a retry when the settings did not load", async () => {
      serve({ settings: new Response(null, { status: 500 }) });
      renderSettings();
      expect(await screen.findByText("Your agent's settings didn't load.")).toBeVisible();
      serve();
      await userEvent.click(screen.getByRole("button", { name: "Retry" }));
      expect(await screen.findByRole("switch", { name: "Weekly briefing" })).toBeInTheDocument();
    });
  });
});
