/**
 * BriefingSwitch: a briefing that is on while the plan has lapsed sends nothing, so it must not read
 * as if it will. The switch stays usable (switching off is never paid), and the admin is told why
 * nothing goes and how to get it back.
 */
import { describe, expect, it } from "vitest";
import { routineDto } from "../test/agent";
import { billingDto, WithBilling } from "../test/billing";
import { screen } from "../test/render";
import { renderAt } from "../test/router";
import BriefingSwitch from "./BriefingSwitch";

function renderSwitch(routine = routineDto(), locked = true) {
  return renderAt(
    "/home",
    <WithBilling billing={locked ? billingDto() : null}>
      <BriefingSwitch routine={routine} timeZone="Europe/Berlin" />
    </WithBilling>,
  );
}

describe("BriefingSwitch", () => {
  it("on a lapsed plan says nothing is being sent, keeps the switch, and offers the plan", async () => {
    renderSwitch(routineDto({ enabled: true, recipient: "admin@example.com", available: false, unavailableReason: "PAID_FEATURE" }));
    expect(await screen.findByRole("switch", { name: "Weekly briefing" })).toBeEnabled();
    expect(screen.getByRole("switch", { name: "Weekly briefing" })).toBeChecked();
    expect(screen.getByText("Nothing is being sent: the weekly briefing is part of WorkspaceRadar Paid. It picks up again when you subscribe.")).toBeVisible();
    expect(screen.getByRole("button", { name: "Subscribe, part of WorkspaceRadar Paid" })).toBeVisible();
    expect(screen.queryByText(/First briefing|Next:/)).toBeNull();
  });

  it("promises the next email only while one will go", async () => {
    renderSwitch(routineDto({ enabled: true, recipient: "admin@example.com", firstSendSoon: true, nextRunAt: "2026-11-02T06:00:00Z" }), false);
    expect(await screen.findByText("First briefing within 15 minutes, to admin@example.com")).toBeVisible();
    expect(screen.queryByText(/Nothing is being sent/)).toBeNull();
    expect(screen.queryByRole("button", { name: /part of WorkspaceRadar Paid/ })).toBeNull();
  });

  it("off on a free domain still offers to turn it on, with no notice of a pause", async () => {
    renderSwitch(routineDto({ available: false, unavailableReason: "PAID_FEATURE" }));
    expect(await screen.findByRole("button", { name: "Turn on, part of WorkspaceRadar Paid" })).toBeVisible();
    expect(screen.queryByText(/Nothing is being sent/)).toBeNull();
    expect(screen.queryByRole("switch")).toBeNull();
  });
});
