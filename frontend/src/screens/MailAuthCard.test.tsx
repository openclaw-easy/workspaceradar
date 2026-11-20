import { describe, expect, it } from "vitest";
import type { MailDnsDto } from "../api/types";
import { render, screen, within } from "../test/render";
import MailAuthCard from "./MailAuthCard";

function dns(over: Partial<MailDnsDto> = {}): MailDnsDto {
  return {
    state: "READY", unavailableReason: null, domain: "example.com", checkedAt: "2026-11-19T06:00:00Z",
    mx: "GOOGLE", spf: "GOOGLE", dmarc: "MONITOR", dmarcPolicy: "none", dmarcFoundAt: "example.com", dkim: "FOUND",
    mxHosts: ["smtp.google.com"], spfRecords: ["v=spf1 include:_spf.google.com ~all"], dmarcRecords: ["v=DMARC1; p=none"], gaps: [],
    ...over,
  };
}

function lines() {
  return within(screen.getByRole("list", { name: "Mail authentication" })).getAllByRole("listitem");
}

describe("MailAuthCard", () => {
  it("states all four records with the domain, the records verbatim and the footer, marking nothing when nothing is a gap", () => {
    render(<MailAuthCard mailDns={dns()} />);
    expect(screen.getByRole("heading", { name: "Mail authentication" })).toBeVisible();
    expect(screen.getByText("example.com", { selector: "p" })).toBeVisible();
    const items = lines();
    expect(items).toHaveLength(4);
    expect(items[0]).toHaveTextContent("MX: Google (smtp.google.com)");
    expect(items[1]).toHaveTextContent("SPF: names Google");
    expect(within(items[1]).getByText("v=spf1 include:_spf.google.com ~all")).toBeVisible();
    expect(items[2]).toHaveTextContent("DMARC: monitoring only (p=none), from example.com");
    expect(screen.queryByText("Gap")).toBeNull();
    expect(screen.queryByText("Unknown")).toBeNull();
    expect(screen.getByText(/^Checked in public DNS on 19 November 2026\./)).toBeVisible();
    // Rule 8: Radar reads these records; the card has nothing to press.
    expect(screen.queryAllByRole("button")).toEqual([]);
  });

  it("says the records were too long to keep instead of showing none (omitted)", () => {
    render(<MailAuthCard mailDns={dns({ spf: "MULTIPLE", spfRecords: [], dmarcRecords: [], mxHosts: [], gaps: ["SPF_MULTIPLE"], omitted: true })} />);
    expect(screen.getByText("The records themselves were too long to keep on this scan, so only what Radar concluded from them is shown.")).toBeVisible();
    expect(lines()[1]).toHaveTextContent("SPF: more than one record");
  });

  it("marks each gap as a gap", () => {
    render(<MailAuthCard mailDns={dns({ mx: "NONE", spf: "PASS_ALL", dmarc: "NONE", gaps: ["MX_NONE", "SPF_PASS_ALL", "DMARC_NONE"] })} />);
    const items = lines();
    expect(items.slice(0, 3).map((li) => li.getAttribute("data-mark"))).toEqual(["gap", "gap", "gap"]);
    expect(items[3].getAttribute("data-mark")).toBe("none");
    expect(screen.getAllByText("Gap")).toHaveLength(3);
    expect(items[1]).toHaveTextContent('ends in "+all" or a bare "all"');
  });

  it("says a lookup with no answer could not be done, never missing and never fine", () => {
    render(<MailAuthCard mailDns={dns({ mx: "UNKNOWN", spf: "UNKNOWN", dmarc: "UNKNOWN", dkim: "UNKNOWN", gaps: [] })} />);
    expect(lines().map((li) => li.textContent)).toEqual([
      "Could not look up MX on this scan.Unknown",
      "Could not look up SPF on this scan.Unknown",
      "Could not look up DMARC on this scan.Unknown",
      "Could not look up DKIM on this scan.Unknown",
    ]);
  });

  it("has its own words when the look did not run, was not recorded, or is still running", () => {
    const { rerender } = render(<MailAuthCard mailDns={dns({ state: "UNAVAILABLE", mx: null, spf: null, dmarc: null, dkim: null })} />);
    expect(screen.getByText("Could not look up example.com's mail DNS records on this scan. That does not mean they are missing.")).toBeVisible();
    expect(screen.queryByRole("list")).toBeNull();
    rerender(<MailAuthCard mailDns={dns({ state: "NOT_RECORDED", domain: null })} />);
    expect(screen.getByText(/ran before mail DNS was checked/)).toBeVisible();
    rerender(<MailAuthCard mailDns={dns({ state: "PENDING", domain: null })} />);
    expect(screen.getByText(/still running/)).toBeVisible();
    rerender(<MailAuthCard mailDns={dns({ state: "UNAVAILABLE", domain: null })} />);
    expect(screen.getByText(/the primary domain's mail DNS records/)).toBeVisible();
  });

  it("renders in the dark scheme with theme tokens only", () => {
    render(<MailAuthCard mailDns={dns({ spf: "NONE", gaps: ["SPF_NONE"] })} />, { scheme: "dark" });
    expect(screen.getByText("Gap")).toBeVisible();
  });
});
