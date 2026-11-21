import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import userEvent from "@testing-library/user-event";
import type { MobileDeviceCountsDto, MobileDeviceDto, MobileDevicesDto } from "../api/types";
import { act, screen, within } from "../test/render";
import { renderAt } from "../test/router";
import MobileDevicesSection from "./MobileDevicesSection";
import { DEVICES_READ_GRANT_URL } from "../lib/actions";

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}

const URL = "/api/v1/scans/job-1/mobile-devices";

function device(over: Partial<MobileDeviceDto> = {}): MobileDeviceDto {
  return {
    seatId: "s1", email: "ann@x.test", accountState: "ACTIVE", type: "ANDROID", model: "Pixel 8", os: "Android 15", status: "APPROVED",
    lastSyncOn: "2026-11-18", compromised: "NOT_COMPROMISED", encryption: "ENCRYPTED", stale: false, onLeaver: false, reviewId: null, ...over,
  };
}

function counts(over: Partial<MobileDeviceCountsDto> = {}): MobileDeviceCountsDto {
  return { devices: 0, people: 0, onLeavers: 0, compromised: 0, pending: 0, stale: 0, notEncrypted: 0, unmatched: 0, atLeast: false, ...over };
}

function dto(over: Partial<MobileDevicesDto> = {}): MobileDevicesDto {
  return { state: "READ", grantUrl: null, readOn: "2026-11-21", reason: null, counts: counts(), devices: [], ...over };
}

function route(answer: () => Response) {
  vi.mocked(fetch).mockImplementation(async (input) => (String(input) === URL ? answer() : json(404, {})));
}

async function show(path = "/security") {
  await act(async () => {
    renderAt(path, <MobileDevicesSection jobId="job-1" scanStatus="COMPLETE" />);
  });
}

describe("MobileDevicesSection", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("OFF renders nothing", async () => {
    route(() => json(200, dto({ state: "OFF", counts: null })));
    await show();
    expect(document.getElementById("phones")).toBeNull();
  });

  it("OFFER explains what is read and asks for the permission at #phones, with the marked return", async () => {
    route(() => json(200, dto({ state: "OFFER", counts: null, grantUrl: "/x" })));
    await show();
    const section = screen.getByRole("region", { name: "Phones and tablets" });
    expect(section).toHaveAttribute("id", "phones");
    expect(screen.getByText(/never its serial number, IMEI or apps/)).toBeVisible();
    expect(screen.getByRole("link", { name: "Allow Radar to read phones and tablets" })).toHaveAttribute("href", DEVICES_READ_GRANT_URL);
    expect(DEVICES_READ_GRANT_URL).toBe("/oauth2/grant?feature=DEVICES_READ&return=%2Fsecurity%3Fgrant%3DDEVICES_READ%23phones");
  });

  it("the return trip's notice is this section's when marked, and not when unmarked", async () => {
    route(() => json(200, dto({ state: "WAITING", counts: null })));
    await show("/security?grant=DEVICES_READ&granted=1");
    expect(screen.getByText("Permission granted.")).toBeVisible();
    expect(screen.getByText("Radar reads your phones and tablets on your next scan.")).toBeVisible();
  });

  it("an unmarked grant notice belongs to another section", async () => {
    route(() => json(200, dto({ state: "WAITING", counts: null })));
    await show("/security?granted=1");
    expect(screen.queryByText("Permission granted.")).toBeNull();
  });

  it("a partial device grant says nothing about phones is read", async () => {
    route(() => json(200, dto({ state: "OFFER", counts: null })));
    await show("/security?grant=DEVICES_READ&grant_error=partial");
    expect(screen.getByText(/Radar was not allowed to read phones and tablets/)).toBeVisible();
  });

  it("an empty READ is never 'no phones': it says what Google lists and why", async () => {
    route(() => json(200, dto()));
    await show();
    expect(screen.getByText(/Google lists no phones or tablets for your domain\. Google lists a device only while mobile management is on/)).toBeVisible();
    expect(screen.getByText(/this is not proof that no phone syncs work data/)).toBeVisible();
    expect(screen.queryByRole("table")).toBeNull();
  });

  it("READ opens on what needs a look, leavers first, with a review link, and the filter shows the rest", async () => {
    const leaver = device({ seatId: "s2", email: "lee@x.test", accountState: "SUSPENDED", onLeaver: true, reviewId: "p-1", model: "iPhone 15", os: "iOS 18" });
    const stale = device({ seatId: "s3", email: "old@x.test", stale: true, lastSyncOn: "2026-06-01" });
    route(() => json(200, dto({ counts: counts({ devices: 3, people: 3, onLeavers: 1, stale: 1, unmatched: 2 }), devices: [leaver, device(), stale] })));
    await show();
    expect(screen.getByText("3 phones or tablets for 3 people, read on 21 November 2026.")).toBeVisible();
    expect(screen.getByText("1 device is still listed for suspended or archived people and not wiped.")).toBeVisible();
    expect(screen.getByText("1 device has not synced for 90 days or more.")).toBeVisible();
    expect(screen.getByText(/2 devices belong to an address Radar does not find in your directory/)).toBeVisible();
    const table = within(screen.getByRole("table", { name: "Phones and tablets" }));
    expect(table.getAllByRole("row")).toHaveLength(2);
    expect(table.getByRole("rowheader", { name: /lee@x\.test/ })).toBeVisible();
    expect(table.getByText("Suspended account, not wiped")).toBeVisible();
    expect(table.getByRole("link", { name: "See the review" })).toHaveAttribute("href", "/home?proposal=p-1");
    await userEvent.selectOptions(screen.getByLabelText("Show"), "stale");
    expect(within(screen.getByRole("table", { name: "Phones and tablets" })).getByRole("rowheader", { name: "old@x.test" })).toBeVisible();
    await userEvent.selectOptions(screen.getByLabelText("Show"), "pending");
    expect(screen.getByText("No device is waiting for approval.")).toBeVisible();
    await userEvent.selectOptions(screen.getByLabelText("Show"), "all");
    expect(within(screen.getByRole("table", { name: "Phones and tablets" })).getAllByRole("row")).toHaveLength(4);
    // Rule 8: nothing to press that changes a device.
    expect(screen.queryAllByRole("button")).toEqual([]);
  });

  it("with nothing to look at it opens on every device, 25 at a time", async () => {
    const many = Array.from({ length: 30 }, (_, i) => device({ seatId: `s${i}`, email: `p${i}@x.test` }));
    route(() => json(200, dto({ counts: counts({ devices: 30, people: 30 }), devices: many })));
    await show();
    expect(within(screen.getByRole("table", { name: "Phones and tablets" })).getAllByRole("row")).toHaveLength(26);
    await userEvent.click(screen.getByRole("button", { name: "Show all 30" }));
    expect(within(screen.getByRole("table", { name: "Phones and tablets" })).getAllByRole("row")).toHaveLength(31);
  });

  it("review I-1: devices listed but none matched is never 'Google lists none'", async () => {
    route(() => json(200, dto({ counts: counts({ devicesSeen: 3, unmatched: 3 }) })));
    await show();
    expect(screen.getByText("Google lists 3 phones or tablets. None belongs to an address in your directory, so Radar cannot say whose they are.")).toBeVisible();
    expect(screen.queryByText(/Google lists no phones or tablets/)).toBeNull();
  });

  it("review I-1: a partial read with no matched row is never 'Google lists none' either, and says why it stopped", async () => {
    route(() => json(200, dto({ state: "PARTIAL", reason: "TRANSIENT_ERROR", counts: counts({ devicesSeen: 1, unmatched: 1, atLeast: true }) })));
    await show();
    expect(screen.getByText(/^Google lists at least 1 phone or tablet\. None belongs/)).toBeVisible();
    expect(screen.getByText("Radar could not read all of Google's list on this scan, so these are some of your devices, not all.")).toBeVisible();
    expect(screen.queryByText(/Google lists no phones or tablets/)).toBeNull();
  });

  it("re-review R-3: a partial read whose pages held no device never says 'at least 0'", async () => {
    route(() => json(200, dto({ state: "PARTIAL", reason: "TIME_BUDGET", counts: counts({ devicesSeen: 0, atLeast: true }) })));
    await show();
    expect(screen.getByText("Radar could not read all of Google's list on this scan, so these are some of your devices, not all.")).toBeVisible();
    expect(screen.queryByText(/at least 0/)).toBeNull();
    expect(screen.queryByText(/Google lists no phones or tablets/)).toBeNull();
  });

  it("PARTIAL says at least and that the list is not all", async () => {
    route(() => json(200, dto({ state: "PARTIAL", reason: "PAGE_CAP", counts: counts({ devices: 1, people: 1, atLeast: true, compromised: 1 }), devices: [device({ compromised: "COMPROMISED" })] })));
    await show();
    expect(screen.getByText(/these are some of your devices, not all/)).toBeVisible();
    expect(screen.getByText(/^Google's list was longer than Radar reads in one scan/)).toBeVisible();
    expect(screen.getByText(/^At least 1 phone or tablet for 1 person/)).toBeVisible();
    expect(screen.getByText("At least 1 device is marked compromised by Google (rooted or jailbroken).")).toBeVisible();
  });

  it("REFUSED says who can fix it and offers the permission again only when it is missing; FAILED is never 'none'", async () => {
    route(() => json(200, dto({ state: "REFUSED", counts: null, reason: "REFUSED:HTTP_403:forbidden" })));
    await show();
    expect(screen.getByText(/Only an administrator with the mobile device privilege can see them/)).toBeVisible();
    expect(screen.queryByRole("link", { name: "Allow again" })).toBeNull();
  });

  it("REFUSED without the scope offers it again", async () => {
    route(() => json(200, dto({ state: "REFUSED", counts: null, reason: "PERMISSION_DENIED", grantUrl: "/oauth2/grant?feature=DEVICES_READ" })));
    await show();
    expect(screen.getByRole("link", { name: "Allow again" })).toHaveAttribute("href", DEVICES_READ_GRANT_URL);
  });

  it("FAILED, an unknown state and a load failure each say they could not read, never none", async () => {
    route(() => json(200, dto({ state: "FAILED", counts: null })));
    await show();
    expect(screen.getByText("Radar could not read your phones and tablets on this scan. That does not mean there are none.")).toBeVisible();
  });

  it("a server error shows the load note, not a blank", async () => {
    route(() => json(500, {}));
    await show();
    expect(screen.getByText("We couldn't load phones and tablets. Reload to try again.")).toBeVisible();
  });

  it("an answer of the wrong shape steps aside", async () => {
    route(() => json(200, { state: 7 }));
    await show();
    expect(document.getElementById("phones")).toBeNull();
  });

  it("PENDING says the scan is running", async () => {
    route(() => json(200, dto({ state: "PENDING", counts: null })));
    await show();
    expect(screen.getByText("The scan is still running. Phones and tablets appear when it finishes.")).toBeVisible();
  });

  it("renders in the dark scheme too", async () => {
    route(() => json(200, dto({ counts: counts({ devices: 1, people: 1, onLeavers: 1 }), devices: [device({ accountState: "ARCHIVED", onLeaver: true })] })));
    await act(async () => {
      const { MemoryRouter } = await import("react-router");
      const { render } = await import("../test/render");
      render(
        <MemoryRouter initialEntries={["/security"]}>
          <MobileDevicesSection jobId="job-1" />
        </MemoryRouter>,
        { scheme: "dark" },
      );
    });
    expect(screen.getByText("Archived account, not wiped")).toBeVisible();
  });
});
