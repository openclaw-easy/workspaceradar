import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { HygieneDto, SeatHygieneDto, Tally } from "../api/types";
import { act, render, screen, within } from "../test/render";
import { renderAt } from "../test/router";
import Security from "./Security";

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}

function seat(n: number, overrides: Partial<SeatHygieneDto> = {}): SeatHygieneDto {
  const base: Omit<SeatHygieneDto, "admin"> = {
    seatId: `s${n}`,
    primaryEmail: `person${n}@example.com`,
    inReport: true,
    twoSvEnrolled: true,
    twoSvEnforced: false,
    adminRoles: 0,
    authorizedApps: 1,
    passwordStrength: "STRONG",
    passwordStrengthRaw: "STRONG",
    passwordLengthCompliant: true,
    lessSecureAppsAllowed: false,
    suspended: false,
    archived: false,
    ...overrides,
  };
  // Like the backend: an admin is whoever holds a role, unless the test says otherwise.
  const admin = "admin" in overrides ? overrides.admin! : base.adminRoles === null ? null : base.adminRoles > 0;
  return { ...base, admin };
}

const t = (yes: number, no: number, unknown: number): Tally => ({ yes, no, unknown });

function view(overrides: Partial<HygieneDto> = {}): HygieneDto {
  return {
    jobId: "job-1",
    status: "COMPLETE",
    state: "READY",
    unavailableReason: null,
    reportDate: "2026-09-16",
    summary: {
      seatCount: 4,
      twoSvEnrolled: t(2, 1, 1),
      twoSvEnforced: t(0, 3, 1),
      admins: t(2, 1, 1),
      adminsTwoSvEnrolled: t(1, 1, 0),
      strongPassword: t(2, 1, 1),
      passwordLengthCompliant: t(3, 0, 1),
      lessSecureAppsAllowed: t(1, 2, 1),
      seatsWithAuthorizedApps: t(3, 0, 1),
      totalAuthorizedApps: 7,
      suspendedCount: 0,
      archivedCount: 0,
    },
    seats: [
      seat(1, { adminRoles: 2, twoSvEnrolled: false, passwordStrength: "WEAK", passwordStrengthRaw: "WEAK", lessSecureAppsAllowed: true, authorizedApps: 4 }),
      seat(2, { adminRoles: 1 }),
      seat(3, { passwordStrength: null, passwordStrengthRaw: "MEDIUM" }),
      seat(4, {
        inReport: false, twoSvEnrolled: null, twoSvEnforced: null, adminRoles: null, authorizedApps: null,
        passwordStrength: null, passwordStrengthRaw: null, passwordLengthCompliant: null, lessSecureAppsAllowed: null,
      }),
    ],
    ...overrides,
  };
}

/** The admin log and Google's warnings answer 404 here (they render nothing): these tests are about the hygiene view. */
function routeFetch(hygiene: Response[]) {
  const queue = [...hygiene];
  vi.mocked(fetch).mockImplementation(async (input) => {
    if (String(input).includes("/admin-log") || String(input).includes("/google-flagged")) return jsonResponse(404, {});
    return queue.length > 1 ? queue.shift()! : queue[0];
  });
}

async function renderWith(response: Response) {
  routeFetch([response]);
  await act(async () => {
    render(<Security jobId="job-1" />);
  });
}

function rowFor(email: string) {
  return within(screen.getByRole("rowheader", { name: new RegExp(`^${email}`) }).closest("tr") as HTMLElement);
}

function card(label: string) {
  return within(screen.getByText(label).closest(".MuiPaper-root") as HTMLElement);
}

describe("Security", () => {
  beforeEach(() => {
    vi.stubGlobal("fetch", vi.fn());
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("makes the same promise as Connect: changes only on approval, logs every change with Google's response", async () => {
    await renderWith(jsonResponse(200, view()));
    expect(
      screen.getByText(
        "The app changes nothing in your Workspace without your explicit approval of that specific change, and every change it makes is logged with Google's response. Until you approve something, it only reads.",
      ),
    ).toBeVisible();
    expect(document.body.textContent).not.toMatch(/read-only/i);
  });

  it("states each fact as yes out of known, with the unknown count beside it", async () => {
    await renderWith(jsonResponse(200, view()));
    expect(vi.mocked(fetch).mock.calls.map((c) => c[0])).toContain("/api/v1/scans/job-1/hygiene");
    expect(screen.getByText(/from google's account report for 16 september 2026/i)).toBeVisible();
    expect(card("Admins with 2-step verification").getByText("1 of 2")).toBeVisible();
    expect(card("Enrolled in 2-step verification").getByText("2 of 3")).toBeVisible();
    expect(card("Enrolled in 2-step verification").getByText(/1 unknown/)).toBeVisible();
    expect(card("Third-party app authorisations").getByText("7")).toBeVisible();
    expect(card("Third-party app authorisations").getByText(/across 3 people; 1 unknown/)).toBeVisible();
  });

  it("colours each fact by how healthy its share is, counting 'no' as good where the fact is a risk", async () => {
    const base = view({});
    await renderWith(
      jsonResponse(200, view({ summary: { ...base.summary!, adminsTwoSvEnrolled: t(1, 1, 0), lessSecureAppsAllowed: t(0, 40, 2), twoSvEnforced: t(0, 0, 4) } })),
    );
    const tile = (label: string) => screen.getByText(label).closest("[data-tone]");
    // 1 of 2 admins: at risk.
    expect(tile("Admins with 2-step verification")).toHaveAttribute("data-tone", "error");
    // Nobody allows less secure apps: that is the good answer.
    expect(tile("Less secure app access allowed")).toHaveAttribute("data-tone", "success");
    // Reported for nobody: no colour at all, never a pass.
    expect(tile("2-step verification enforced")).toHaveAttribute("data-tone", "unknown");
    expect(screen.getByRole("progressbar", { name: /admins with 2-step verification: 50%/i })).toBeVisible();
  });

  it("says Unknown for a fact Google reported for nobody -- not 0 of 0", async () => {
    const base = view();
    await renderWith(jsonResponse(200, view({ summary: { ...base.summary!, twoSvEnforced: t(0, 0, 4) } })));
    expect(card("2-step verification enforced").getByText("Unknown")).toBeVisible();
    expect(screen.queryByText("0 of 0")).toBeNull();
  });

  it("opens on the admins, with each of their facts", async () => {
    await renderWith(jsonResponse(200, view()));
    expect(screen.getByText("2 people")).toBeVisible();
    const admin = rowFor("person1@example.com");
    expect(admin.getByText("2")).toBeVisible();
    // Not enrolled in 2SV, and not enforced either.
    expect(admin.getAllByText("No")).toHaveLength(2);
    expect(admin.getByText("Weak")).toBeVisible();
    expect(admin.getByText("Allowed")).toBeVisible();
    expect(screen.queryByRole("rowheader", { name: /person3@/ })).toBeNull();
  });

  it("marks suspended and archived accounts, keeps them out of the 2SV filter, and says they are not counted", async () => {
    // B7: they cannot sign in, so they are not a live risk and are not in the tallies.
    const v = view();
    v.summary = { ...v.summary!, suspendedCount: 1, archivedCount: 1 };
    v.seats = [
      ...v.seats,
      seat(5, { twoSvEnrolled: false, suspended: true }),
      seat(6, { twoSvEnrolled: false, archived: true }),
    ];
    await renderWith(jsonResponse(200, v));
    expect(screen.getByText(/1 suspended and 1 archived accounts are listed but not counted/i)).toBeVisible();

    const user = userEvent.setup();
    await user.selectOptions(screen.getByLabelText("Show"), "no2sv");
    expect(screen.getAllByRole("rowheader").map((r) => r.textContent)).toEqual(["person1@example.com"]);
    await user.selectOptions(screen.getByLabelText("Show"), "all");
    expect(rowFor("person5@example.com").getByText("Suspended")).toBeVisible();
    expect(rowFor("person6@example.com").getByText("Archived")).toBeVisible();
  });

  it("filters to people without 2-step verification, and to everyone", async () => {
    await renderWith(jsonResponse(200, view()));
    const user = userEvent.setup();
    await user.selectOptions(screen.getByLabelText("Show"), "no2sv");
    expect(screen.getAllByRole("rowheader").map((r) => r.textContent)).toEqual(["person1@example.com"]);
    await user.selectOptions(screen.getByLabelText("Show"), "all");
    expect(screen.getAllByRole("rowheader")).toHaveLength(4);
  });

  it("shows unknown as Unknown -- never as a pass -- for someone missing from the report", async () => {
    await renderWith(jsonResponse(200, view()));
    await userEvent.setup().selectOptions(screen.getByLabelText("Show"), "all");
    const absent = rowFor("person4@example.com");
    expect(absent.getByText("Not in Google's report")).toBeVisible();
    expect(absent.getAllByText("Unknown")).toHaveLength(7);
    expect(absent.queryByText(/^(Yes|No|Strong|Meets it|Not allowed)$/)).toBeNull();
  });

  it("shows a password label it doesn't recognise as Google's own word, marked unknown", async () => {
    await renderWith(jsonResponse(200, view()));
    await userEvent.setup().selectOptions(screen.getByLabelText("Show"), "all");
    expect(rowFor("person3@example.com").getByText("Unknown (Google: MEDIUM)")).toBeVisible();
  });

  // Live scan, 2026-10-13: Google left out the role count, and the domain's super admin vanished.
  it("lists an admin the Directory names even when the report left out the role count", async () => {
    await renderWith(jsonResponse(200, view({ seats: [seat(1, { adminRoles: null, admin: true }), seat(2)] })));
    expect(screen.getByText("1 person")).toBeVisible();
    expect(rowFor("person1@example.com").getByText("Admin")).toBeVisible();
    expect(screen.queryByText(/no one is known to hold an admin role/i)).toBeNull();
  });

  it("says so when no one is known to be an admin", async () => {
    await renderWith(jsonResponse(200, view({ seats: [seat(1)] })));
    expect(screen.getByText(/no one is known to hold an admin role/i)).toBeVisible();
  });

  it("pages a long list", async () => {
    const many = Array.from({ length: 60 }, (_, i) => seat(i + 1, { adminRoles: 1 }));
    await renderWith(jsonResponse(200, view({ seats: many })));
    expect(screen.getAllByRole("rowheader")).toHaveLength(50);
    await userEvent.setup().click(screen.getByRole("button", { name: "Show all 60" }));
    expect(screen.getAllByRole("rowheader")).toHaveLength(60);
  });

  it.each([
    ["PENDING", /still running/i],
    ["NOT_RECORDED", /ran before account facts were collected/i],
    ["UNAVAILABLE", /couldn't be read on this scan/i],
  ] as const)("%s is a sentence, never an empty clean-looking list", async (state, copy) => {
    await renderWith(jsonResponse(200, view({ state, summary: null, seats: [] })));
    expect(screen.getByText(copy)).toBeVisible();
    expect(screen.queryByRole("table")).toBeNull();
  });

  it.each([
    [401, /session expired/i],
    [409, /stopped before it finished/i],
    [500, /couldn't load the account facts/i],
  ])("a %s response has its own message", async (status, copy) => {
    await renderWith(jsonResponse(status, status === 409 ? { errorCode: "NO_USAGE_DATA" } : {}));
    expect(screen.getByText(copy)).toBeVisible();
  });

  it("states facts without alarm words, and has no control beyond the filter (Rule 8)", async () => {
    await renderWith(jsonResponse(200, view()));
    // Guard the guard: the full view rendered.
    expect(screen.getByRole("table", { name: "Account hygiene" })).toBeVisible();
    expect(document.body.textContent?.toLowerCase()).not.toMatch(/\b(critical|danger|risk|at risk|urgent|breach|vulnerable)\b/);
    expect(screen.queryAllByRole("button")).toHaveLength(0);
    expect(screen.getAllByRole("combobox")).toHaveLength(1);
  });

  it("refetches when the scan status moves on", async () => {
    routeFetch([jsonResponse(200, view({ state: "PENDING", summary: null, seats: [] })), jsonResponse(200, view())]);
    let rerender!: ReturnType<typeof render>["rerender"];
    await act(async () => {
      rerender = render(<Security jobId="job-1" scanStatus="ROSTER_READY" />).rerender;
    });
    expect(screen.getByText(/still running/i)).toBeVisible();
    await act(async () => {
      rerender(<Security jobId="job-1" scanStatus="COMPLETE" />);
    });
    expect(screen.getByRole("table", { name: "Account hygiene" })).toBeVisible();
  });

  it("asks for the admin log too, and shows its section above the account facts", async () => {
    vi.mocked(fetch).mockImplementation(async (input) =>
      String(input).includes("/admin-log")
        ? jsonResponse(200, { jobId: "job-1", state: "READY", unavailableReason: null, windowEnd: "2026-11-19T08:00:00Z", full: false, unreadGroups: [], days: [], truncated: false })
        : jsonResponse(200, view()),
    );
    await act(async () => {
      render(<Security jobId="job-1" />);
    });
    expect(screen.getByRole("heading", { name: "Admin changes" })).toBeVisible();
    expect(vi.mocked(fetch).mock.calls.map((c) => c[0])).toContain("/api/v1/scans/job-1/admin-log");
  });

  it("never keeps a previous scan's admin changes after the job changes, even when the new read fails", async () => {
    const row = {
      at: "2026-11-18T07:00:00Z", time: "08:00", group: "SIGN_IN", eventNames: ["TURN_OFF_2_STEP_VERIFICATION"],
      sentence: "admin@x.test turned off 2-step verification for erin@x.test", settings: [], automatic: false, evidenceUrl: null,
    };
    let second!: (r: Response) => void;
    vi.mocked(fetch).mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes("job-1/admin-log"))
        return jsonResponse(200, { jobId: "job-1", state: "READY", unavailableReason: null, windowEnd: "2026-11-19T08:00:00Z", full: false, unreadGroups: [], days: [{ date: "2026-11-18", rows: [row] }], truncated: false });
      if (url.includes("job-2/admin-log")) return new Promise<Response>((resolve) => (second = resolve));
      return jsonResponse(200, view());
    });
    let rerender!: ReturnType<typeof render>["rerender"];
    await act(async () => {
      rerender = render(<Security jobId="job-1" />).rerender;
    });
    expect(screen.getByText(row.sentence)).toBeVisible();
    await act(async () => {
      rerender(<Security jobId="job-2" />);
    });
    expect(screen.queryByText(row.sentence)).toBeNull();
    await act(async () => second(jsonResponse(500, {})));
    expect(screen.getByText("Could not load the admin changes right now.")).toBeVisible();
    expect(screen.queryByText(row.sentence)).toBeNull();
  });

  it("shows every section at once, in order: Google's warnings, admin changes, forwarding, hygiene, admin accounts, mail DNS, apps (spec 2026-11-20)", async () => {
    const full = view({
      forwarding: { state: "READY", unavailableReason: null, windowStart: "2026-10-20T00:00:00Z", windowEnd: "2026-11-19T00:00:00Z", events: [] },
      strengthRead: true,
      adminAccounts: { state: "READY", unavailableReason: null, adminsOverCap: 0, superAdminsOverCap: 0 },
      admins: [{
        seatId: "s1", primaryEmail: "person1@example.com", superAdmin: true, protection: "TWO_SV_NO_KEY", twoSvProtected: true, passkeysEnrolled: 0,
        securityKeys: 0, signInState: "READ", signInMethods: ["password", "idv_preregistered_phone"], phoneCodeAt: "2026-11-10T09:00:00Z",
        recoveryState: "READ", recoveryEmailSet: false, recoveryPhoneSet: false,
      }],
      mailDns: {
        state: "READY", unavailableReason: null, domain: "example.com", checkedAt: "2026-11-19T06:00:00Z", mx: "GOOGLE", spf: "GOOGLE", dmarc: "NONE",
        dmarcPolicy: null, dmarcFoundAt: null, dkim: "NOT_AT_DEFAULT", mxHosts: ["smtp.google.com"], spfRecords: ["v=spf1 include:_spf.google.com ~all"],
        dmarcRecords: [], gaps: ["DMARC_NONE"],
      },
      apps: { state: "READY", readState: "READ", unavailableReason: null, reportDate: "2026-11-18", truncated: false, apps: [{ name: "Slack", users: 4 }] },
    });
    vi.mocked(fetch).mockImplementation(async (input) => {
      const url = String(input);
      if (url === "/api/v1/scans/job-1/admin-log")
        return jsonResponse(200, { jobId: "job-1", state: "READY", unavailableReason: null, windowEnd: "2026-11-19T08:00:00Z", full: false, unreadGroups: [], days: [], truncated: false });
      if (url === "/api/v1/scans/job-1/google-flagged")
        return jsonResponse(200, {
          jobId: "job-1", state: "READY", unavailableReason: null, months: 1, since: "2026-10-20", incomplete: false,
          rows: [{ at: "2026-11-17T09:00:00Z", date: "2026-11-17", eventName: "suspicious_login", sentence: "Google flagged a suspicious sign-in to person2@example.com", seatId: "s2" }],
        });
      if (url === "/api/v1/scans/job-1/hygiene") return jsonResponse(200, full);
      return jsonResponse(404, {});
    });
    await act(async () => {
      render(<Security jobId="job-1" />);
    });

    expect(screen.getAllByRole("heading", { level: 2 }).map((h) => h.textContent)).toEqual([
      "Flagged by Google",
      "Admin changes",
      expect.stringMatching(/forward/i),
      "Admin accounts",
      "Mail authentication",
      "Apps with access to your users' data",
    ]);
    expect(screen.getByText("17 November 2026: Google flagged a suspicious sign-in to person2@example.com.")).toBeVisible();
    const adminTable = within(screen.getByRole("table", { name: "Admin accounts" }));
    expect(adminTable.getAllByText(/Neither set/).length).toBeGreaterThan(0);
    expect(adminTable.getAllByText(/Code sent to a phone/).length).toBeGreaterThan(0);
    expect(screen.getByText("DMARC: no policy published.")).toBeVisible();
    expect(within(screen.getByRole("table", { name: "Apps with access to your users' data" })).getByRole("row", { name: "Slack 4" })).toBeVisible();
    // Rule 8: still nothing to press but the filter, the six-month views and the hygiene list's own paging.
    expect(screen.getAllByRole("button").map((b) => b.textContent)).toEqual(["Show 6 months", "Show 6 months"]);
    // WCAG 2.5.3: each accessible name starts with the visible words, and says which list it widens.
    expect(screen.getAllByRole("button").map((b) => b.getAttribute("aria-label"))).toEqual([
      "Show 6 months of Google's warnings",
      "Show 6 months of admin changes",
    ]);
  });

  describe("Drive sharing (spec 2026-11-21 §5, §7.2)", () => {
    const DRIVE = {
      state: "READ", windowStart: "2026-10-22", partialKinds: [], notCovered: [], unreadCoverage: [], noSignal: [], refusedReason: null, settingsDriveOpen: false,
      rows: [{
        kind: "SEAT", seatId: "s1", email: "person1@example.com", publicFiles: 1, publishedFiles: 0, linkFiles: 0, outsideFiles: 0, viaFolder: 0,
        folders: 0, restrictedAgain: 0, outsideMembers: 0, outsideFileDomains: [], moreFileDomains: 0, memberDomains: [], moreMemberDomains: 0,
        openFiles: 1, openViaFolder: 0, openFolders: 0, firstOn: "2026-11-10", lastOn: "2026-11-12", reviewId: null,
      }],
    };
    const withForwarding = () =>
      view({ forwarding: { state: "READY", unavailableReason: null, windowStart: "2026-10-20T00:00:00Z", windowEnd: "2026-11-19T00:00:00Z", events: [] } });

    function serveAll() {
      vi.mocked(fetch).mockImplementation(async (input) => {
        const url = String(input);
        if (url === "/api/v1/scans/job-1/drive-sharing") return jsonResponse(200, DRIVE);
        if (url === "/api/v1/scans/job-1/hygiene") return jsonResponse(200, withForwarding());
        return jsonResponse(404, {});
      });
    }

    it("off (the default): no request for Drive sharing, and no section, though the server would answer", async () => {
      serveAll();
      await act(async () => {
        render(<Security jobId="job-1" />);
      });
      expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0])).filter((u) => u.includes("drive"))).toEqual([]);
      expect(screen.queryByRole("heading", { name: "Files shared outside your domain" })).toBeNull();
      expect(document.getElementById("drive-sharing")).toBeNull();
    });

    it("on: every section, with Drive sharing right after forwarding", async () => {
      serveAll();
      await act(async () => {
        render(<Security jobId="job-1" scanStatus="COMPLETE" driveSharingEnabled />);
      });
      expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).toContain("/api/v1/scans/job-1/drive-sharing");
      expect(screen.getAllByRole("heading", { level: 2 }).map((h) => h.textContent)).toEqual([
        expect.stringMatching(/forward/i),
        "Files shared outside your domain",
        "Admin accounts",
      ]);
      const order = document.getElementById("forwarding")!.compareDocumentPosition(document.getElementById("drive-sharing")!);
      expect(order & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
      expect(document.getElementById("drive-sharing")!.compareDocumentPosition(document.getElementById("account-hygiene")!) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
      const drive = within(screen.getByRole("table", { name: "Files shared outside your domain, by owner" }));
      expect(drive.getByRole("rowheader", { name: /^person1@example\.com/ })).toBeVisible();
      // Rule 8: Drive sharing adds links, never a button.
      expect(screen.queryAllByRole("button")).toEqual([]);
    });
  });

  describe("Phones and tablets (mobile devices spec 2026-11-21 §6, ruling 1001)", () => {
    function serveAll() {
      vi.mocked(fetch).mockImplementation(async (input) => {
        const url = String(input);
        if (url === "/api/v1/scans/job-1/mobile-devices") return jsonResponse(200, { state: "OFFER", grantUrl: "/x", readOn: null, reason: null, counts: null, devices: [] });
        if (url === "/api/v1/scans/job-1/hygiene") return jsonResponse(200, view());
        return jsonResponse(404, {});
      });
    }

    it("off (the default): no request and no section, though the server would answer", async () => {
      serveAll();
      await act(async () => {
        renderAt("/security", <Security jobId="job-1" />);
      });
      expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0])).filter((u) => u.includes("mobile-devices"))).toEqual([]);
      expect(document.getElementById("phones")).toBeNull();
    });

    it("on: the section last, asking for the permission", async () => {
      serveAll();
      await act(async () => {
        renderAt("/security", <Security jobId="job-1" scanStatus="COMPLETE" mobileDevicesEnabled />);
      });
      expect(document.getElementById("phones")).not.toBeNull();
      expect(document.getElementById("account-hygiene")!.compareDocumentPosition(document.getElementById("phones")!) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
      expect(screen.getByRole("link", { name: "Allow Radar to read phones and tablets" })).toBeVisible();
    });
  });

  describe("Token log (spec 2026-11-21 token log §5, ruling 817)", () => {
    const TOKEN = {
      state: "READ", windowStart: "2026-10-22", requestsRead: "READ", grantsRead: "READ", revokesRead: "READ", moreApps: 0, unattributed: 0, refusedReason: null,
      requested: [{ name: "Miro", clientId: "miro-id", people: 2, requests: 2, lastOn: "2026-11-12" }], changed: [],
    };
    const withApps = () =>
      view({ apps: { state: "READY", readState: "READ", unavailableReason: null, reportDate: "2026-11-18", truncated: false, apps: [{ name: "Slack", users: 4 }] } });

    function serveAll() {
      vi.mocked(fetch).mockImplementation(async (input) => {
        const url = String(input);
        if (url === "/api/v1/scans/job-1/token-log") return jsonResponse(200, TOKEN);
        if (url === "/api/v1/scans/job-1/hygiene") return jsonResponse(200, withApps());
        return jsonResponse(404, {});
      });
    }

    it("off (the default): no request for the token log, and no section, though the server would answer", async () => {
      serveAll();
      await act(async () => {
        render(<Security jobId="job-1" />);
      });
      expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0])).filter((u) => u.includes("token"))).toEqual([]);
      expect(document.getElementById("app-requests")).toBeNull();
    });

    it("on: the section right after the app list, with no button", async () => {
      serveAll();
      await act(async () => {
        render(<Security jobId="job-1" scanStatus="COMPLETE" tokenLogEnabled />);
      });
      expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).toContain("/api/v1/scans/job-1/token-log");
      const order = document.getElementById("authorized-apps")!.compareDocumentPosition(document.getElementById("app-requests")!);
      expect(order & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
      const requests = within(screen.getByRole("table", { name: "Apps people asked for, from Google's token log" }));
      expect(requests.getByRole("rowheader", { name: /^Miro/ })).toBeVisible();
      expect(screen.queryAllByRole("button")).toEqual([]);
    });
  });

  describe("Google's alerts (alert center spec §5.1)", () => {
    function serveAlerts() {
      vi.mocked(fetch).mockImplementation(async (input) => {
        const url = String(input);
        if (url === "/api/v1/scans/job-1/alert-center") {
          return jsonResponse(200, {
            state: "OFFER", windowStart: null, windowEnd: null, groups: [], total: 0, high: 0, open: 0, partial: false, reason: null,
            refusedReason: null, consoleUrl: "https://admin.google.com/ac/ac",
          });
        }
        if (url === "/api/v1/scans/job-1/hygiene") return jsonResponse(200, view());
        return jsonResponse(404, {});
      });
    }

    it("off (the default): no request for the alerts, and no section", async () => {
      serveAlerts();
      await act(async () => {
        render(<Security jobId="job-1" />);
      });
      expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0])).filter((u) => u.includes("alert-center"))).toEqual([]);
      expect(document.getElementById("google-alerts")).toBeNull();
    });

    it("on: the section with its offer", async () => {
      serveAlerts();
      await act(async () => {
        renderAt("/security", <Security jobId="job-1" scanStatus="COMPLETE" alertCenterEnabled />);
      });
      expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).toContain("/api/v1/scans/job-1/alert-center");
      expect(document.getElementById("google-alerts")).not.toBeNull();
      expect(screen.getByRole("link", { name: "Allow Radar to read Google's alerts" })).toBeVisible();
    });
  });

  describe("Groups audit (spec 2026-11-21 groups audit §5, ruling 950)", () => {
    const GROUPS = {
      state: "READ", message: null, jobId: "job-1", scanStartedAt: null, listed: 0, listComplete: true, examined: 0, settingsStatus: "READ",
      membersStatus: "READ", settingsRead: 0, membersRead: 0, groups: [], reviewIds: {}, missingScopes: [], grantUrl: null,
    };
    function serveAll() {
      vi.mocked(fetch).mockImplementation(async (input) => {
        const url = String(input);
        if (url.startsWith("/api/v1/security/groups")) return jsonResponse(200, GROUPS);
        if (url === "/api/v1/scans/job-1/hygiene") return jsonResponse(200, view());
        return jsonResponse(404, {});
      });
    }

    it("off (the default): no request for groups, and no section, though the server would answer", async () => {
      serveAll();
      await act(async () => {
        render(<Security jobId="job-1" />);
      });
      expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0])).filter((u) => u.includes("groups"))).toEqual([]);
      expect(document.getElementById("groups")).toBeNull();
    });

    it("on: the section, after the account facts' forwarding and Drive, says the domain has no groups", async () => {
      serveAll();
      await act(async () => {
        renderAt("/security", <Security jobId="job-1" scanStatus="COMPLETE" groupsAuditEnabled />);
      });
      expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).toContain("/api/v1/security/groups?jobId=job-1");
      expect(screen.getByText("Your domain has no groups.")).toBeVisible();
    });
  });

  it("shows mail DNS and the app list even when Google's account report could not be read", async () => {
    routeFetch([
      jsonResponse(200, view({
        state: "UNAVAILABLE", summary: null, seats: [], reportDate: null,
        mailDns: {
          state: "READY", unavailableReason: null, domain: "example.com", checkedAt: "2026-11-19T06:00:00Z", mx: "UNKNOWN", spf: "UNKNOWN", dmarc: "UNKNOWN",
          dmarcPolicy: null, dmarcFoundAt: null, dkim: "UNKNOWN", mxHosts: [], spfRecords: [], dmarcRecords: [], gaps: [],
        },
        apps: { state: "UNAVAILABLE", readState: "UNREADABLE", unavailableReason: "UNREADABLE", reportDate: null, truncated: false, apps: [] },
      })),
    ]);
    await act(async () => {
      render(<Security jobId="job-1" />);
    });
    expect(screen.getByText(/account report couldn't be read/)).toBeVisible();
    expect(screen.queryByRole("heading", { name: "Admin accounts" })).toBeNull();
    expect(screen.getByText("Could not look up DMARC on this scan.")).toBeVisible();
    expect(screen.getByText("Could not read Google's app list on this scan.")).toBeVisible();
  });

  describe("settings audit (spec 2026-11-20 §4)", () => {
    const AUDIT = {
      state: "READ", message: null, jobId: "job-1", scanStartedAt: "2026-11-19T06:00:00Z", missingScopes: [], grantUrl: null,
      checks: [{ id: "AUTO_FORWARDING", name: "Automatic forwarding", consoleUrl: "https://admin.google.com/", read: true, unreadMessage: null, emptyUnits: 0, proposalId: null,
        rows: [{ path: "/", activeUsers: 2, verdict: "RISKY", source: "DEFAULT", facts: {}, exceptions: 0, riskyExceptions: 0, viaException: false, unknownReason: null }] }],
    };
    const ROLES = {
      state: "READ", message: null, jobId: "job-1", groupCount: 0, grantUrl: null,
      assignments: [{ roleName: "Super Admin", superAdmin: true, assigneeKind: "SEAT", assignee: "person1@example.com", seatId: "s1", scopePath: null, conditional: false, expiresOn: null, description: "Super Admin" }],
    };

    function serveAll(hygiene: HygieneDto) {
      vi.mocked(fetch).mockImplementation(async (input) => {
        const url = String(input);
        if (url.includes("/admin-log")) return jsonResponse(404, {});
        if (url.startsWith("/api/v1/security/settings")) return jsonResponse(200, AUDIT);
        if (url.startsWith("/api/v1/security/roles")) return jsonResponse(200, ROLES);
        if (url === "/api/v1/scans/job-1/hygiene") return jsonResponse(200, hygiene);
        return jsonResponse(500, {});
      });
    }

    it("off (the default): no request for settings or roles, and nothing new on the screen", async () => {
      serveAll(view({ seats: [seat(1, { adminRoles: 1, roleNames: ["Super Admin"] })] }));
      await act(async () => {
        render(<Security jobId="job-1" />);
      });
      expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0])).filter((u) => u.startsWith("/api/v1/security"))).toEqual([]);
      expect(screen.queryByRole("heading", { name: /Admin console settings/ })).toBeNull();
      expect(screen.queryByRole("heading", { name: "Admin roles" })).toBeNull();
      // Only the hygiene extras' own sections (Google's warnings, here failed; the admin accounts table): the feature adds none.
      expect(screen.queryAllByRole("heading", { level: 2 }).map((h) => h.textContent)).toEqual(["Flagged by Google", "Admin accounts"]);
      // Role names are the feature's: with it off they are not shown, whatever an answer carries.
      expect(screen.queryByText("Super Admin")).toBeNull();
    });

    it("on: the settings section above, the admin roles list below the hygiene table, each for this scan", async () => {
      serveAll(view());
      await act(async () => {
        renderAt("/security", <Security jobId="job-1" scanStatus="COMPLETE" securityReadsEnabled />);
      });
      const urls = vi.mocked(fetch).mock.calls.map((c) => String(c[0]));
      expect(urls).toContain("/api/v1/security/settings?jobId=job-1");
      expect(urls).toContain("/api/v1/security/roles?jobId=job-1");
      const headings = screen.getAllByRole("heading", { level: 2 }).map((h) => h.textContent);
      // The settings section first, the roles list after the hygiene table; the hygiene extras' sections keep their places between.
      expect(headings).toEqual(["Admin console settings", "Flagged by Google", "Admin accounts", "Admin roles"]);
      expect(screen.getByText("Risky")).toBeVisible();
      const order = document.getElementById("settings-audit")!.compareDocumentPosition(document.getElementById("account-hygiene")!);
      expect(order & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
      expect(document.getElementById("account-hygiene")!.compareDocumentPosition(document.getElementById("admin-roles")!) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    });

    it("names each admin's roles in the hygiene table when they were read, and adds nothing for an empty list", async () => {
      serveAll(
        view({
          seats: [
            seat(1, { adminRoles: 2, roleNames: ["Super Admin", "Help Desk Admin for /Sales, until 4 December 2026"] }),
            seat(2, { adminRoles: null, admin: true, roleNames: [] }),
          ],
        }),
      );
      await act(async () => {
        renderAt("/security", <Security jobId="job-1" securityReadsEnabled />);
      });
      const first = rowFor("person1@example.com");
      expect(first.getByText("Super Admin")).toBeVisible();
      expect(first.getByText("Help Desk Admin for /Sales, until 4 December 2026")).toBeVisible();
      // A Directory admin with no direct assignment (a group, maybe): still "Admin", never "no role".
      const cells = rowFor("person2@example.com").getAllByRole("cell");
      expect(cells[0]).toHaveTextContent(/^Admin$/);
    });

    it("lists a role name twice when two assignments carry it, without a key warning", async () => {
      const error = vi.spyOn(console, "error").mockImplementation(() => {});
      serveAll(view({ seats: [seat(1, { adminRoles: 2, roleNames: ["Help Desk Admin", "Help Desk Admin"] })] }));
      await act(async () => {
        renderAt("/security", <Security jobId="job-1" securityReadsEnabled />);
      });
      expect(rowFor("person1@example.com").getAllByText("Help Desk Admin")).toHaveLength(2);
      expect(error.mock.calls.filter((c) => String(c[0]).includes("same key")).map((c) => c.join(" "))).toEqual([]);
      error.mockRestore();
    });
  });
});
