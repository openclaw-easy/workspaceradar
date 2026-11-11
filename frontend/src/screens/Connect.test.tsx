/**
 * Connect screen -- the first thing an admin sees. The tests here are the point (Task 21
 * brief): the first is Rule 4 (CLAUDE.md §8) made mechanical -- zero-friction onboarding is a
 * rule, not a preference, and a future growth experiment adding an email gate must fail the
 * build rather than quietly ship. The rest guard that the Admin-console objection is answered
 * on the page (not hidden behind a disclosure) and that the scope list stays honest about what
 * is and is not requested.
 */
import { render, screen } from "../test/render";
import { afterEach, describe, expect, it } from "vitest";
import Connect from "./Connect";

/** WCAG 2 contrast ratio of two computed `rgb(...)`/`rgba(...)` colours. Throws on anything else,
 *  so a colour the DOM did not resolve fails the test rather than passing it. */
function contrastRatio(foreground: string, background: string): number {
  const luminance = (css: string) => {
    const match = /^rgba?\((\d+), (\d+), (\d+)(?:, ([\d.]+))?\)$/.exec(css);
    if (!match) throw new Error(`not a resolved colour: "${css}"`);
    if (match[4] !== undefined && Number(match[4]) < 1) throw new Error(`translucent colour: "${css}"`);
    const [r, g, b] = match.slice(1, 4).map((channel) => {
      const c = Number(channel) / 255;
      return c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
    });
    return 0.2126 * r + 0.7152 * g + 0.0722 * b;
  };
  const [light, dark] = [luminance(foreground), luminance(background)].sort((a, b) => b - a);
  return (light + 0.05) / (dark + 0.05);
}

describe("Connect", () => {
  it("offers connection with no email capture, no card and no demo booking", () => {
    render(<Connect />);
    expect(screen.queryByLabelText(/email/i)).toBeNull();
    // Billing (spec §2): no upgrade prompt and no checkout on Connect. The FAQ states the price
    // in plain words, which is information, not a prompt.
    expect(screen.queryByText(/book a demo|credit card|free trial|upgrade|checkout/i)).toBeNull();
    expect(screen.queryByRole("button", { name: /upgrade/i })).toBeNull();
    // The top bar, the hero and the closing section each offer the same action, by the same name.
    const actions = screen.getAllByRole("link", { name: /connect google workspace/i });
    expect(actions).toHaveLength(3);
    for (const action of actions) expect(action).toHaveAttribute("href", "/oauth2/authorize");
  });

  it("answers the Admin console objection on the page, not behind a link", () => {
    render(<Connect />);
    expect(screen.getByText(/can't i just use the admin console/i)).toBeVisible();
  });

  it("states that no message, file or calendar content is requested", () => {
    render(<Connect />);
    expect(
      screen.getByText(/never ask for the contents of gmail, drive or calendar/i),
    ).toBeVisible();
  });

  it("promises approval of each specific change and a log, and no longer says removal is only ever done in the Admin console", () => {
    // Agent step 1: the app proposes and may change things only on approval of that specific
    // change, logged. Step 2: where approvals are switched on, the app releases the licence itself,
    // so the old "you do it in the Admin console, never here" line is gone.
    render(<Connect />);

    expect(screen.getByText(/changes nothing without your approval of that specific change, and every change is logged/i)).toBeVisible();
    expect(screen.queryByText(/never here/i)).toBeNull();
    expect(screen.queryByText(/nothing is removed without you/i)).toBeNull();
  });

  it("never claims a savings figure before a scan has run", () => {
    render(<Connect />);
    const body = document.body.textContent ?? "";
    expect(body).not.toMatch(/save up to/i);
    // The cost FAQ states the plan prices (information, spec §7.1); no other euro figure may appear.
    const withoutPlanPrices = body.replace(/costs €5 a month per domain up to 25 licensed users and €15 a month from 26, or €50 and €150 a year/, "");
    expect(withoutPlanPrices).not.toMatch(/€\s?\d/);
    expect(body).not.toMatch(/\d[\d,]*\.\d\d/);
  });
});

describe("Connect -- the licence permission disclosure", () => {
  it("warns that Google's screen will say 'manage' for licences, before the admin sees it there", () => {
    // apps.licensing is the only licensing scope Google offers and is read/write, so the consent
    // screen asks to "view and manage" licences one click after this page says "we only read".
    // Deleting this paragraph from both Connect and index.html would still pass the landing sync
    // test -- so its presence is pinned here on its own.
    render(<Connect />);

    const text = document.body.textContent ?? "";
    expect(text).toMatch(/Google offers no read-only permission for licences/i);
    expect(text).toMatch(/view and manage/i);
    // ...and the claim that makes it acceptable must travel with it.
    expect(text).toMatch(/changes a licence only when you approve that specific change/i);
  });

  it("does not warn about an unverified-app screen, since Google verified the app", () => {
    // Google's data-access verification passed (seen 2026-11-05), so that screen no longer appears.
    // Telling an admin to expect it, and to click through Advanced, would now be false.
    render(<Connect />);

    expect(screen.queryByRole("note", { name: /before google's screen/i })).toBeNull();
    expect(document.body.textContent).not.toMatch(/hasn.t verified this app/i);
  });

  it("makes the approval promise, true with actions off and on, never a flat read-only promise", () => {
    render(<Connect />);
    const text = document.body.textContent ?? "";
    expect(text).toContain("The app changes nothing in your Workspace without your explicit approval of that specific change, and every change it makes is logged with Google's response. Until you approve something, it only reads.");
    expect(text).toContain("Only when you approve that specific release. The agent proposes; you approve one proposal or a listed set;");
    expect(text).toContain("Where approvals are not switched on, releasing a licence stays something you do in the Admin console.");
    expect(text).toMatch(/We read, and we never change anything without your approval/);
    expect(text).not.toMatch(/we don't delete/i);
  });

  describe("when the OAuth callback sends the admin back with a reason", () => {
    afterEach(() => window.history.replaceState(null, "", "/"));

    it.each([
      ["not_super_admin", /only a google workspace super administrator can connect/i],
      ["not_workspace", /personal google account/i],
      ["partial_scopes", /only some of the access we asked for/i],
      ["cancelled", /sign-in was cancelled/i],
      ["invalid_state", /expired or was already used/i],
      ["failed", /couldn't finish connecting/i],
      // An unknown reason still reads as a failed connect, never as silence.
      ["something_new", /couldn't finish connecting/i],
    ])("explains %s above the connect action", (reason, text) => {
      window.history.replaceState(null, "", `/?connect_error=${reason}`);
      render(<Connect />);
      expect(screen.getByRole("alert")).toHaveTextContent(text);
      expect(screen.getAllByRole("link", { name: /connect google workspace/i })[0]).toBeVisible();
    });

    it.each([
      ["failed", "light"],
      ["cancelled", "light"],
      ["failed", "dark"],
      ["cancelled", "dark"],
    ] as const)(
      "draws the %s notice with text that meets WCAG AA contrast (4.5:1) on its own background, %s scheme",
      (reason, scheme) => {
        // The filled warning alert put white text on #D97706: about 3.2:1.
        window.history.replaceState(null, "", `/?connect_error=${reason}`);
        render(<Connect />, { scheme });

        const alert = screen.getByRole("alert");
        const style = getComputedStyle(alert);
        expect(contrastRatio(style.color, style.backgroundColor)).toBeGreaterThanOrEqual(4.5);
      },
    );

    it("removes the reason from the address bar, so a reload does not repeat it", () => {
      window.history.replaceState(null, "", "/?connect_error=failed&view=history");
      render(<Connect />);
      expect(window.location.search).toBe("?view=history");
    });

    it("shows no alert on an ordinary visit", () => {
      render(<Connect />);
      expect(screen.queryByRole("alert")).toBeNull();
    });
  });
});
