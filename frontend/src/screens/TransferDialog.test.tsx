import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { TransferDto, TransferOptionsDto } from "../api/types";
import { render, screen, waitFor } from "../test/render";
import {
  TRANSFER_ACKNOWLEDGE,
  TRANSFER_CALENDAR_LABEL,
  TRANSFER_NOT_PAID,
  TRANSFER_NOT_UNDONE,
  TRANSFER_SCOPE_NOTE,
  transferRefusalText,
} from "../lib/transferCopy";
import TransferDialog from "./TransferDialog";
import LeaverTransfer from "./LeaverTransfer";

function options(over: Partial<TransferOptionsDto> = {}): TransferOptionsDto {
  return {
    unavailable: null,
    recipients: [
      { seatId: "r1", email: "colleague@x.test" },
      { seatId: "r2", email: "manager@x.test" },
    ],
    needsGrant: false,
    paid: true,
    ...over,
  };
}

export function transferDto(over: Partial<TransferDto> = {}): TransferDto {
  return {
    proposalId: "p9",
    seatId: "s1",
    recipientSeatId: "r1",
    recipientEmail: "colleague@x.test",
    includeCalendar: false,
    status: "REQUESTED",
    googleStatus: "new",
    driveStatus: null,
    calendarStatus: null,
    approvedBy: "admin@x.test",
    approvedAt: "2026-11-21T10:00:00Z",
    requestedAt: "2026-11-21T10:00:01Z",
    checkedAt: null,
    finishedAt: null,
    actionId: "a9",
    holdReason: null,
    withdrawable: false,
    ...over,
  };
}

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}

function serve(handlers: Record<string, (init?: RequestInit) => Response>) {
  vi.mocked(fetch).mockImplementation(async (input, init) => {
    const url = String(input);
    const key = Object.keys(handlers).find((k) => url.startsWith(k));
    if (!key) throw new Error(`unexpected ${url}`);
    return handlers[key](init);
  });
}

async function chooseColleague() {
  await userEvent.click(await screen.findByRole("combobox", { name: /Give the files to/ }));
  await userEvent.click(await screen.findByRole("option", { name: "colleague@x.test" }));
}

describe("TransferDialog", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));

  it("says what moves and that it cannot be undone, suggests no one, and approves only once a recipient is chosen and the box ticked", async () => {
    const posted: unknown[] = [];
    serve({
      "/api/v1/agent/transfers/options": () => json(options()),
      "/api/v1/agent/transfers": (init) => {
        posted.push(JSON.parse(String(init?.body)));
        return json({ transfer: transferDto({ includeCalendar: true }), grantUrl: null });
      },
    });
    const approved = vi.fn();
    render(<TransferDialog seatId="s1" email="leaver@x.test" onApproved={approved} onClose={() => {}} />);
    expect(screen.getByRole("heading", { name: "Transfer leaver@x.test's files?" })).toBeVisible();
    expect(screen.getByText(TRANSFER_NOT_UNDONE)).toBeVisible();
    const button = screen.getByRole("button", { name: "Transfer files" });
    expect(button).toBeDisabled();
    expect(await screen.findByRole("combobox", { name: /Give the files to/ })).toHaveValue("");
    await chooseColleague();
    expect(button).toBeDisabled();
    await userEvent.click(screen.getByRole("checkbox", { name: TRANSFER_CALENDAR_LABEL }));
    await userEvent.click(screen.getByRole("checkbox", { name: TRANSFER_ACKNOWLEDGE }));
    expect(button).toBeEnabled();
    await userEvent.click(button);
    await waitFor(() => expect(approved).toHaveBeenCalledTimes(1));
    expect(posted).toEqual([{ seatId: "s1", recipientSeatId: "r1", includeCalendar: true, confirmed: true }]);
  });

  it("sends the admin to Google's screen when the permission is missing", async () => {
    serve({
      "/api/v1/agent/transfers/options": () => json(options({ needsGrant: true })),
      "/api/v1/agent/transfers": () => json({ transfer: transferDto({ status: "WAITING", holdReason: "SCOPE_REQUIRED" }), grantUrl: "/oauth2/grant?feature=DATA_TRANSFER&return=%2Fpeople%23leaver-s1" }),
    });
    const navigate = vi.fn();
    render(<TransferDialog seatId="s1" email="leaver@x.test" onApproved={() => {}} onClose={() => {}} navigate={navigate} />);
    expect(await screen.findByText(TRANSFER_SCOPE_NOTE)).toBeVisible();
    await chooseColleague();
    await userEvent.click(screen.getByRole("checkbox", { name: TRANSFER_ACKNOWLEDGE }));
    await userEvent.click(screen.getByRole("button", { name: "Transfer files" }));
    await waitFor(() => expect(navigate).toHaveBeenCalledWith("/oauth2/grant?feature=DATA_TRANSFER&return=%2Fpeople%23leaver-s1"));
  });

  it("says why no transfer can be approved, and why a request was refused", async () => {
    serve({ "/api/v1/agent/transfers/options": () => json(options({ unavailable: "IN_PROGRESS", recipients: [] })) });
    const { unmount } = render(<TransferDialog seatId="s1" email="leaver@x.test" onApproved={() => {}} onClose={() => {}} />);
    expect(await screen.findByText(transferRefusalText("IN_PROGRESS"))).toBeVisible();
    expect(screen.getByRole("button", { name: "Transfer files" })).toBeDisabled();
    unmount();

    serve({
      "/api/v1/agent/transfers/options": () => json(options()),
      "/api/v1/agent/transfers": () => json({ reason: "RECIPIENT_NOT_ELIGIBLE" }, 409),
    });
    render(<TransferDialog seatId="s1" email="leaver@x.test" onApproved={() => {}} onClose={() => {}} />);
    await chooseColleague();
    await userEvent.click(screen.getByRole("checkbox", { name: TRANSFER_ACKNOWLEDGE }));
    await userEvent.click(screen.getByRole("button", { name: "Transfer files" }));
    expect(await screen.findByRole("alert")).toHaveTextContent(transferRefusalText("RECIPIENT_NOT_ELIGIBLE"));
  });

  it("a free domain sees why it cannot approve", async () => {
    serve({ "/api/v1/agent/transfers/options": () => json(options({ paid: false })) });
    render(<TransferDialog seatId="s1" email="leaver@x.test" onApproved={() => {}} onClose={() => {}} />);
    expect(await screen.findByText(TRANSFER_NOT_PAID)).toBeVisible();
    await chooseColleague();
    await userEvent.click(screen.getByRole("checkbox", { name: TRANSFER_ACKNOWLEDGE }));
    expect(screen.getByRole("button", { name: "Transfer files" })).toBeDisabled();
  });
});

describe("LeaverTransfer", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));

  it("offers the transfer when none is under way, and says where the newest one stands, never done before Google says so", () => {
    const { unmount } = render(<LeaverTransfer seatId="s1" email="leaver@x.test" transfer={{ offer: true }} />);
    expect(screen.getByRole("button", { name: "Transfer files…" })).toBeVisible();
    unmount();
    const { unmount: u2 } = render(<LeaverTransfer seatId="s1" email="leaver@x.test" transfer={{ offer: false, latest: transferDto({ status: "IN_PROGRESS" }) }} />);
    expect(screen.getByText("In progress")).toBeVisible();
    expect(screen.getByText(/Google is moving them/)).toBeVisible();
    expect(screen.queryByRole("button", { name: "Transfer files…" })).toBeNull();
    expect(screen.queryByRole("button", { name: /Undo/ })).toBeNull();
    u2();
    render(<LeaverTransfer seatId="s1" email="leaver@x.test" transfer={{ offer: true, latest: transferDto({ status: "UNRECOGNISED", googleStatus: "weird" }) }} />);
    expect(screen.getByText("Unknown")).toBeVisible();
    expect(screen.getByText(/does not say whether it finished \("weird"\)/)).toBeVisible();
  });

  it("after an approval it reads the row again until it leaves Waiting, and a newer page answer replaces it (M-10)", async () => {
    const answers = [
      { offer: false, latest: transferDto({ status: "WAITING" }) },
      { offer: false, latest: transferDto({ status: "REQUESTED" }) },
    ];
    serve({
      "/api/v1/agent/transfers/options": () => json(options()),
      "/api/v1/agent/transfers?seatId=": () => json(answers.shift() ?? { offer: false, latest: transferDto({ status: "REQUESTED" }) }),
      "/api/v1/agent/transfers": () => json({ transfer: transferDto({ status: "WAITING" }), grantUrl: null }),
    });
    const { rerender } = render(<LeaverTransfer seatId="s1" email="leaver@x.test" transfer={{ offer: true }} pollMs={10} />);
    await userEvent.click(screen.getByRole("button", { name: "Transfer files…" }));
    await chooseColleague();
    await userEvent.click(screen.getByRole("checkbox", { name: TRANSFER_ACKNOWLEDGE }));
    await userEvent.click(screen.getByRole("button", { name: "Transfer files" }));
    expect(await screen.findByText("Requested")).toBeVisible();
    rerender(<LeaverTransfer seatId="s1" email="leaver@x.test" transfer={{ offer: true, latest: transferDto({ status: "COMPLETED" }) }} pollMs={10} />);
    expect(await screen.findByText("Completed")).toBeVisible();
  });

  it("a transfer under way whose permission was withdrawn offers the grant again (ruling 1102)", () => {
    render(<LeaverTransfer seatId="s1" email="leaver@x.test" transfer={{ offer: false, latest: transferDto({ status: "IN_PROGRESS", needsGrant: true }) }} />);
    expect(screen.getByRole("link", { name: "Allow in Google" })).toBeVisible();
  });

  it("a transfer waiting for Google's permission links to it and can be withdrawn", async () => {
    vi.mocked(fetch).mockResolvedValue(new Response(null, { status: 204 }));
    render(<LeaverTransfer seatId="s1" email="leaver@x.test" transfer={{ offer: false, latest: transferDto({ status: "WAITING", holdReason: "SCOPE_REQUIRED", withdrawable: true }) }} />);
    expect(screen.getByRole("link", { name: "Allow in Google" })).toHaveAttribute("href", "/oauth2/grant?feature=DATA_TRANSFER&return=%2Fpeople%23leaver-s1");
    await userEvent.click(screen.getByRole("button", { name: "Withdraw" }));
    expect(await screen.findByText("Withdrawn. Nothing was asked of Google.")).toBeVisible();
    expect(screen.getByText("Not sent")).toBeVisible();
    expect(screen.getByRole("button", { name: "Transfer files…" })).toBeVisible();
  });
});
