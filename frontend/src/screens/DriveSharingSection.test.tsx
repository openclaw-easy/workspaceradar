import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { DriveOwnerDto, DriveSharingDto } from "../api/types";
import { act, render, screen, within } from "../test/render";
import DriveSharingSection from "./DriveSharingSection";

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}

const URL = "/api/v1/scans/job-1/drive-sharing";

function owner(over: Partial<DriveOwnerDto> = {}): DriveOwnerDto {
  return {
    kind: "SEAT", seatId: "s1", email: "ann@example.com", publicFiles: 0, publishedFiles: 0, linkFiles: 0, outsideFiles: 0,
    viaFolder: 0, folders: 0, restrictedAgain: 0, outsideMembers: 0, outsideFileDomains: [], moreFileDomains: 0, memberDomains: [],
    moreMemberDomains: 0, openFiles: 0, openViaFolder: 0, openFolders: 0, firstOn: "2026-11-02", lastOn: "2026-11-18", reviewId: null, ...over,
  };
}

function drive(over: Partial<DriveSharingDto> = {}): DriveSharingDto {
  return {
    state: "READ", windowStart: "2026-10-22", rows: [], partialKinds: [], notCovered: [], unreadCoverage: [], refusedReason: null,
    settingsDriveOpen: false, ...over,
  };
}

/** Answers by URL: the Drive endpoint as given, anything else 404. */
function route(answer: () => Response) {
  vi.mocked(fetch).mockImplementation(async (input) => (String(input) === URL ? answer() : json(404, {})));
}

async function show(scanStatus: string | null = "COMPLETE") {
  let result: ReturnType<typeof render> | undefined;
  await act(async () => {
    result = render(<DriveSharingSection jobId="job-1" scanStatus={scanStatus} />);
  });
  return result!;
}

const NOTHING = "No files were made public, published or shared outside your domain in the last 30 days, as far as Google's Drive log shows.";

function rowOf(label: RegExp | string) {
  return within(screen.getByRole("rowheader", { name: label }).closest("tr") as HTMLElement);
}

describe("DriveSharingSection", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("asks for this scan's Drive read and heads the section with the spec's words, at #drive-sharing", async () => {
    route(() => json(200, drive()));
    await show();
    expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).toEqual([URL]);
    const section = screen.getByRole("region", { name: "Files shared outside your domain" });
    expect(section).toHaveAttribute("id", "drive-sharing");
    expect(
      screen.getByText(
        "From Google's Drive log: whose files were made public on the web, published to the web, made shareable with anyone who has the link, or shared with people outside your domain in the last 30 days. Radar never sees file names or contents, and changes no sharing.",
      ),
    ).toBeVisible();
  });

  it("READ with nothing: says none, as far as the log shows, with the how-to-find line under it", async () => {
    route(() => json(200, drive()));
    await show();
    expect(screen.getByText(NOTHING)).toBeVisible();
    expect(screen.queryByRole("table")).toBeNull();
    expect(screen.getByText(/^To find a file, open Reporting, then Audit and investigation, then Drive log events/)).toHaveTextContent(
      "a file shared before 22 October 2026 is not counted, files owned outside your domain are not counted, and sharing with one of your groups that has outside members counts only when Google marks the file as shared outside. Google keeps this log for 6 months; Radar reads the last 30 days.",
    );
  });

  it("READ with nothing but an edition not covered: never 'No files', and names the SKUs", async () => {
    route(() => json(200, drive({ notCovered: ["Business Starter"], unreadCoverage: ["Business Plus", "Enterprise Standard"] })));
    await show();
    expect(screen.queryByText(NOTHING)).toBeNull();
    expect(document.body.textContent).not.toMatch(/No files/);
    expect(screen.getByText(/^Google's Drive log, as far as Radar could read it, shows no file made public/)).toBeVisible();
    expect(
      screen.getByText(
        "Accounts on Business Starter are not covered: Google's Drive log shows none of their own files' activity, though they used Drive. Files they own may have been shared without Radar seeing it.",
      ),
    ).toBeVisible();
    expect(
      screen.getByText(
        "Accounts on Business Plus and Enterprise Standard could not be checked on this scan: files they own may have been shared without Radar seeing it.",
      ),
    ).toBeVisible();
  });

  it("READ with nothing but accounts on no licence Radar could check: never 'No files', says how many, no green border (ruling 753)", async () => {
    const tone = () => screen.getByRole("region", { name: "Files shared outside your domain" }).getAttribute("data-tone");
    route(() => json(200, drive({ uncoveredAccounts: 1 })));
    const one = await show();
    expect(screen.queryByText(NOTHING)).toBeNull();
    expect(screen.getByText(/^Google's Drive log, as far as Radar could read it, shows no file made public/)).toBeVisible();
    expect(
      screen.getByText(
        "1 account could not be checked on this scan, since it holds no licence Radar could check: files it owns may have been shared without Radar seeing it.",
      ),
    ).toBeVisible();
    expect(tone()).toBe("divider");
    one.unmount();
    route(() => json(200, drive({ uncoveredAccounts: 3 })));
    await show();
    expect(
      screen.getByText(
        "3 accounts could not be checked on this scan, since they hold no licence Radar could check: files they own may have been shared without Radar seeing it.",
      ),
    ).toBeVisible();
  });

  it("says 'none seen' for an edition nobody used Drive on, with that reason, and still says none for a full read", async () => {
    route(() => json(200, drive({ noSignal: ["Business Starter", "Business Plus"] })));
    await show();
    expect(screen.getByText("None seen for accounts on Business Starter and Business Plus: nobody on them used Drive in the last 30 days.")).toBeVisible();
    expect(screen.getByText(NOTHING)).toBeVisible();
  });

  it("reads an answer from a server without noSignal as none", async () => {
    // The fixture carries no `noSignal`, as a server from before ruling 725.
    expect("noSignal" in drive()).toBe(false);
    route(() => json(200, drive()));
    await show();
    expect(screen.getByText(NOTHING)).toBeVisible();
    expect(screen.queryByText(/^None seen/)).toBeNull();
  });

  it("lists one row per owner kind, with the counts in spec §5's columns", async () => {
    route(() =>
      json(200, drive({
        rows: [
          owner({ publicFiles: 3, publishedFiles: 1, linkFiles: 2, outsideFiles: 4, outsideFileDomains: ["acme.com", "gmail.com"], moreFileDomains: 2, reviewId: "p-1" }),
          owner({ kind: "SHARED_DRIVE", seatId: "s2", email: "bob@example.com", linkFiles: 1, firstOn: "2026-11-10", lastOn: "2026-11-10" }),
          owner({ kind: "SHARED_DRIVE", seatId: null, email: null, outsideFiles: 1, outsideFileDomains: ["client.example"] }),
          owner({ kind: "UNMATCHED", seatId: null, email: null, publicFiles: 1 }),
        ],
      })),
    );
    await show();
    const table = screen.getByRole("table", { name: "Files shared outside your domain, by owner" });
    expect(within(table).getAllByRole("columnheader").map((h) => h.textContent)).toEqual([
      "Owner", "Public on the web", "Anyone with the link", "Shared outside", "When",
    ]);
    const ann = rowOf(/^ann@example\.com/);
    const cells = ann.getAllByRole("cell");
    expect(cells[0]).toHaveTextContent("3+1 published");
    expect(cells[1]).toHaveTextContent(/^2$/);
    expect(cells[2]).toHaveTextContent("4with acme.com, gmail.com (personal Google accounts) and 2 more");
    expect(cells[3]).toHaveTextContent(/^Changes from 2 November 2026 to 18 November 2026$/);
    expect(ann.getByRole("link", { name: "See the suggestion: ann@example.com" })).toHaveAttribute("href", "/home?proposal=p-1");

    expect(rowOf(/^Files in shared drives, changed by bob@example\.com/).getAllByRole("cell")[3]).toHaveTextContent(/^Changes on 10 November 2026$/);
    expect(screen.getByRole("rowheader", { name: /^Files in shared drives, changed by someone outside your domain or not named/ })).toBeVisible();
    expect(rowOf(/^Accounts Radar has no record of/).getAllByRole("cell")[0]).toHaveTextContent(/^1$/);
    // A row with no review has no link.
    expect(rowOf(/^Files in shared drives, changed by bob/).queryByRole("link")).toBeNull();
  });

  it("keeps the server's order: most exposed first", async () => {
    route(() =>
      json(200, drive({ rows: [owner({ email: "z@example.com", publicFiles: 5 }), owner({ seatId: "s2", email: "a@example.com", outsideFiles: 9 })] })),
    );
    await show();
    expect(screen.getAllByRole("rowheader").map((h) => h.textContent?.split("@")[0])).toEqual(["z", "a"]);
  });

  it("adds each note under a row only above zero, with its plural", async () => {
    route(() =>
      json(200, drive({
        rows: [
          owner({ linkFiles: 3, viaFolder: 2, folders: 1, restrictedAgain: 1 }),
          owner({ seatId: "s2", email: "bob@example.com", linkFiles: 4, folders: 2 }),
          owner({ kind: "SHARED_DRIVE", seatId: "s3", email: "cy@example.com", outsideMembers: 1, memberDomains: ["partner.example"] }),
          owner({ kind: "SHARED_DRIVE", seatId: "s4", email: "di@example.com", outsideMembers: 2, outsideFiles: 1, outsideFileDomains: ["client.example"] }),
          owner({ seatId: "s5", email: "ed@example.com", linkFiles: 1 }),
        ],
      })),
    );
    await show();
    const ann = rowOf(/^ann@example\.com/);
    expect(ann.getByText("2 of them through a folder")).toBeVisible();
    expect(ann.getByText("including 1 folder: what is inside it is shared too")).toBeVisible();
    expect(ann.getByText("1 since restricted again")).toBeVisible();
    expect(rowOf(/^bob@example\.com/).getByText("including 2 folders: what is inside them is shared too")).toBeVisible();
    expect(rowOf(/changed by cy@example\.com/).getByText("Added 1 outside person to shared drives (partner.example)")).toBeVisible();
    // Members with no domain list say no domains; the files' domains stay in their column.
    expect(rowOf(/changed by di@example\.com/).getByText("Added 2 outside people to shared drives")).toBeVisible();
    const ed = rowOf(/^ed@example\.com/);
    expect(ed.queryByText(/through a folder|since restricted again|^including|^Added/)).toBeNull();
    expect(ed.queryByRole("list")).toBeNull();
  });

  it("PARTIAL: names what could not be finished, and every count reads 'at least', zeros too", async () => {
    route(() =>
      json(200, drive({
        state: "PARTIAL", partialKinds: ["sharing with people outside your domain", "changes through folders"],
        rows: [owner({ publicFiles: 2, publishedFiles: 1, outsideMembers: 3 })],
      })),
    );
    await show();
    expect(
      screen.getByText(
        "Google's Drive log had more sharing events than Radar reads in one scan, or part of it could not be read (sharing with people outside your domain, changes through folders). The counts below are what Radar read: there may be more.",
      ),
    ).toBeVisible();
    const cells = rowOf(/^ann@example\.com/).getAllByRole("cell");
    expect(cells[0]).toHaveTextContent("at least 2+at least 1 published");
    expect(cells[1]).toHaveTextContent(/^at least 0$/);
    expect(cells[2]).toHaveTextContent(/^at least 0$/);
    expect(rowOf(/^ann@example\.com/).getByText("Added at least 3 outside people to shared drives")).toBeVisible();
  });

  it("PARTIAL with no rows: never 'No files'", async () => {
    route(() => json(200, drive({ state: "PARTIAL", partialKinds: ["link sharing"] })));
    await show();
    expect(screen.queryByText(NOTHING)).toBeNull();
    expect(screen.getByText(/^Google's Drive log, as far as Radar could read it, shows no file/)).toBeVisible();
  });

  it("REFUSED: Google's status and reason, and nothing else claimed", async () => {
    route(() => json(200, drive({ state: "REFUSED", windowStart: null, refusedReason: "403 forbidden" })));
    await show();
    expect(
      screen.getByText(
        "Google did not return its Drive log for your domain (Google's answer: 403 forbidden). Your edition may not include it, or the connected admin may not be allowed to see Drive reports. Radar cannot say whether files were shared.",
      ),
    ).toBeVisible();
    expect(screen.queryByText(NOTHING)).toBeNull();
    expect(screen.queryByRole("table")).toBeNull();
    expect(screen.queryByText(/^To find a file/)).toBeNull();
  });

  it("REFUSED without a reason leaves the parenthesis out", async () => {
    route(() => json(200, drive({ state: "REFUSED", windowStart: null, refusedReason: null })));
    await show();
    expect(screen.getByText(/^Google did not return its Drive log for your domain\. Your edition/)).toBeVisible();
  });

  it("UNREAD: could not be read, which does not mean none", async () => {
    route(() => json(200, drive({ state: "UNREAD", windowStart: null })));
    await show();
    expect(screen.getByText("Google's Drive log could not be read on this scan, so no sharing is shown. That does not mean there was none.")).toBeVisible();
    expect(screen.queryByText(NOTHING)).toBeNull();
  });

  it("WAITING: says the scan is still running, and asks again when its status moves on", async () => {
    let answer = drive({ state: "WAITING", windowStart: null });
    route(() => json(200, answer));
    const view = await show("RUNNING");
    expect(screen.getByText("The scan is still running. Drive sharing appears when it finishes.")).toBeVisible();
    answer = drive();
    await act(async () => {
      view.rerender(<DriveSharingSection jobId="job-1" scanStatus="COMPLETE" />);
    });
    expect(screen.getByText(NOTHING)).toBeVisible();
    expect(vi.mocked(fetch).mock.calls).toHaveLength(2);
  });

  it("OFF: renders nothing at all", async () => {
    route(() => json(200, drive({ state: "OFF", windowStart: null })));
    const { container } = await show();
    expect(container).toBeEmptyDOMElement();
  });

  it("a 404 or an answer of the wrong shape steps aside", async () => {
    route(() => json(404, {}));
    const first = await show();
    expect(first.container).toBeEmptyDOMElement();
    first.unmount();
    route(() => json(200, { state: "READ" }));
    const second = await show();
    expect(second.container).toBeEmptyDOMElement();
  });

  it("a failed load says so, never 'none'", async () => {
    route(() => json(500, {}));
    await show();
    expect(screen.getByText("Could not load Drive sharing right now. That does not mean no files were shared.")).toBeVisible();
    expect(screen.queryByText(NOTHING)).toBeNull();
  });

  it("links the settings finding only when the server says it is open", async () => {
    route(() => json(200, drive({ settingsDriveOpen: true })));
    const view = await show();
    expect(screen.getByText(/^Your Drive settings allow sharing with anyone who has the link in some organisational units:/)).toBeVisible();
    expect(screen.getByRole("link", { name: "see Settings above" })).toHaveAttribute("href", "#settings-audit");
    view.unmount();
    route(() => json(200, drive()));
    await show();
    expect(screen.queryByText(/^Your Drive settings allow/)).toBeNull();
  });

  it("links out only to Google's Admin console, in a new tab without an opener", async () => {
    route(() => json(200, drive({ rows: [owner({ publicFiles: 1, reviewId: "p-1" })] })));
    await show();
    const external = screen.getAllByRole("link").filter((a) => !(a.getAttribute("href") ?? "").startsWith("/") && !(a.getAttribute("href") ?? "").startsWith("#"));
    expect(external.map((a) => a.getAttribute("href"))).toEqual(["https://admin.google.com/"]);
    expect(external[0]).toHaveAttribute("target", "_blank");
    expect(external[0].getAttribute("rel")).toContain("noopener");
    expect(external[0]).toHaveAccessibleName("Open the Admin console (opens in a new tab)");
  });

  it("wraps long addresses and domains rather than widening the page at a phone's width", async () => {
    const long = `${"a".repeat(60)}.example`;
    route(() => json(200, drive({ rows: [owner({ email: `someone@${long}`, outsideFiles: 1, outsideFileDomains: [long] })] })));
    await show();
    const row = rowOf(/^someone@/);
    expect(row.getByRole("rowheader")).toHaveStyle({ overflowWrap: "anywhere" });
    expect(row.getAllByRole("cell")[2]).toHaveStyle({ overflowWrap: "anywhere" });
  });

  it("a mixed row: the files' domains go with the files count, the members' domains only in the members' note (ruling 726)", async () => {
    route(() =>
      json(200, drive({
        rows: [
          owner({
            kind: "SHARED_DRIVE", seatId: "s3", email: "cy@example.com", linkFiles: 1, openFiles: 1, outsideFiles: 2,
            outsideFileDomains: ["client.example", "gmail.com"], moreFileDomains: 1, outsideMembers: 3, memberDomains: ["agency.example"], moreMemberDomains: 2,
          }),
        ],
      })),
    );
    await show();
    const row = rowOf(/changed by cy@example\.com/);
    const outside = row.getAllByRole("cell")[2];
    expect(outside).toHaveTextContent("2with client.example, gmail.com (personal Google accounts) and 1 more");
    expect(outside).not.toHaveTextContent(/agency/);
    const note = row.getByText(/^Added 3 outside people to shared drives/);
    expect(note).toHaveTextContent("Added 3 outside people to shared drives (agency.example and 2 more)");
    expect(note).not.toHaveTextContent(/client|gmail/);
    // The phone-width caption carries the files' domains with the files count, and never a member's.
    const caption = row.getByText(/^Public on the web:/);
    expect(caption).toHaveTextContent("Shared outside: 2 with client.example, gmail.com (personal Google accounts) and 1 more");
    expect(caption).not.toHaveTextContent(/agency/);
  });

  it("a members-only row shows no domain beside its files count, and names the members' domains in their note", async () => {
    route(() =>
      json(200, drive({ rows: [owner({ kind: "SHARED_DRIVE", seatId: "s3", email: "cy@example.com", outsideMembers: 1, memberDomains: ["agency.example"] })] })),
    );
    await show();
    const row = rowOf(/changed by cy@example\.com/);
    expect(row.getAllByRole("cell")[2]).toHaveTextContent(/^0$/);
    expect(row.getByText("Added 1 outside person to shared drives (agency.example)")).toBeVisible();
  });

  it("turns the border red only while files open to anyone remain, not for files restricted again (ruling 738)", async () => {
    const tone = () => screen.getByRole("region", { name: "Files shared outside your domain" }).getAttribute("data-tone");
    // Made public, then link-shared, then restricted: two kinds counted, nothing open.
    route(() => json(200, drive({ rows: [owner({ publicFiles: 1, linkFiles: 1, restrictedAgain: 1, openFiles: 0 })] })));
    const closed = await show();
    expect(tone()).toBe("warning");
    closed.unmount();
    route(() => json(200, drive({ rows: [owner({ outsideFiles: 1, outsideFileDomains: ["client.example"] }), owner({ seatId: "s2", email: "b@example.com", linkFiles: 2, restrictedAgain: 1, openFiles: 1 })] })));
    const open = await show();
    expect(tone()).toBe("error");
    open.unmount();
    route(() => json(200, drive()));
    const none = await show();
    expect(tone()).toBe("success");
    none.unmount();
    route(() => json(200, drive({ notCovered: ["Business Starter"] })));
    await show();
    expect(tone()).toBe("divider");
  });

  it("never shows anything the DTO does not carry: no file name or id field exists to show", async () => {
    // The canaries ride on fields the DTO does not have: the screen must not read them.
    const leaky = { ...owner({ publicFiles: 1 }), docTitle: "CANARY-TITLE", docId: "CANARY-ID", sharedDriveName: "CANARY-DRIVE" };
    route(() => json(200, { ...drive(), rows: [leaky] }));
    await show();
    expect(document.body.textContent).not.toMatch(/CANARY/);
  });
});
