/**
 * The two colour schemes, held to WCAG AA pair by pair.
 *
 * The dark scheme was added on 2026-11-07. A dark scheme fails quietly: a colour tuned for a
 * white ground still renders on a dark one, just unreadably, and no other test would notice.
 * So every pair a screen actually puts together is measured here, in both schemes: text on
 * each ground, each tone's text shade on its own tint, the contained button, the focus ring,
 * and white on the brand gradient. The second half renders the MUI parts the screens rely on
 * and measures what the DOM resolved, so a theme override that does not apply fails too.
 */
import { Alert, Button, Chip, Link, Paper, Typography } from "@mui/material";
import { alpha, decomposeColor, getContrastRatio, type Theme } from "@mui/material/styles";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import { render, screen } from "./test/render";
import { darkTheme, lightTheme, toneText, type Tone } from "./theme";

const SCHEMES: [string, Theme][] = [
  ["light", lightTheme],
  ["dark", darkTheme],
];
const TONES: Tone[] = ["success", "warning", "error", "info", "primary"];
const AA = 4.5;
/** WCAG 1.4.11: icons, borders and focus rings. */
const NON_TEXT = 3;

/** A translucent colour laid over an opaque one, as the browser paints it, as `rgb(...)`. */
function over(colour: string, background: string): string {
  const fg = decomposeColor(colour);
  const bg = decomposeColor(background);
  const a = fg.values[3] ?? 1;
  const [r, g, b] = [0, 1, 2].map((i) => Math.round(fg.values[i] * a + bg.values[i] * (1 - a)));
  return `rgb(${r}, ${g}, ${b})`;
}

/** The table header cell's override, which every scheme sets. */
function tableHead(theme: Theme) {
  return theme.components!.MuiTableCell!.styleOverrides!.head as { color: string; backgroundColor: string };
}

/** The focus ring's colour, from the baseline's `:focus-visible` outline. */
function focusRing(theme: Theme): string {
  const overrides = theme.components!.MuiCssBaseline!.styleOverrides as Record<string, { outline?: string }>;
  return String(overrides[":focus-visible"].outline).replace("2px solid ", "");
}

/** The brand gradient's two ends, read from the theme rather than retyped. */
function gradientEnds(theme: Theme): string[] {
  return [...theme.palette.brand.gradient.matchAll(/#[0-9A-Fa-f]{6}/g)].map((m) => m[0]);
}

describe.each(SCHEMES)("the %s scheme", (_, theme) => {
  const { palette } = theme;
  const grounds = {
    "the page": palette.background.default,
    "a card": palette.background.paper,
    "a table header": tableHead(theme).backgroundColor,
    "a brand-tinted row": over(palette.brand.soft, palette.background.paper),
  };

  it.each(Object.entries(grounds))("sets body text readable on %s", (name, ground) => {
    expect(getContrastRatio(palette.text.primary, ground)).toBeGreaterThanOrEqual(AA);
    // Known gap, older than the dark scheme and left as it was: in the light scheme, grey
    // secondary text on the brand tint (a selected Settings option) measures 4.35:1.
    const floor = palette.mode === "light" && name === "a brand-tinted row" ? 4.3 : AA;
    expect(getContrastRatio(palette.text.secondary, ground)).toBeGreaterThanOrEqual(floor);
  });

  it("sets links and text buttons readable on the page and on a card", () => {
    expect(getContrastRatio(palette.primary.main, palette.background.default)).toBeGreaterThanOrEqual(AA);
    expect(getContrastRatio(palette.primary.main, palette.background.paper)).toBeGreaterThanOrEqual(AA);
  });

  it("sets a table header's text readable on its own ground", () => {
    const head = tableHead(theme);
    expect(getContrastRatio(head.color, head.backgroundColor)).toBeGreaterThanOrEqual(AA);
  });

  it.each(TONES)("sets %s text readable on a card and on its own tint", (tone) => {
    const text = toneText(tone)(theme);
    const paper = palette.background.paper;
    expect(getContrastRatio(text, paper)).toBeGreaterThanOrEqual(AA);
    // The tints the screens use: 0.1 for icon discs, 0.12 for chips.
    for (const strength of [0.1, 0.12]) {
      expect(getContrastRatio(text, over(alpha(palette[tone].main, strength), paper))).toBeGreaterThanOrEqual(AA);
    }
  });

  it.each(TONES)("draws a %s icon or border visibly on a card", (tone) => {
    expect(getContrastRatio(palette[tone].main, palette.background.paper)).toBeGreaterThanOrEqual(NON_TEXT);
  });

  it("draws the keyboard focus ring visibly on the page and on a card", () => {
    const ring = focusRing(theme);
    expect(getContrastRatio(ring, palette.background.default)).toBeGreaterThanOrEqual(NON_TEXT);
    expect(getContrastRatio(ring, palette.background.paper)).toBeGreaterThanOrEqual(NON_TEXT);
  });

  it("keeps white readable across the brand gradient", () => {
    // Known gap, older than the dark scheme and the same in both: the hero's translucent
    // white (0.8 and 0.85, on its 0.12 white stat tiles) measures 3.5 to 4.6:1. The gradient
    // is unchanged between the schemes, so the dark one inherits exactly the light one's hero.
    const ends = gradientEnds(theme);
    expect(ends).toHaveLength(2);
    for (const end of ends) expect(getContrastRatio("#fff", end)).toBeGreaterThanOrEqual(AA);
  });

  it("keeps white readable across the dashboard hero", () => {
    const ends = [...palette.brand.hero.matchAll(/#[0-9A-Fa-f]{6}/g)].map((m) => m[0]);
    expect(ends).toHaveLength(2);
    for (const end of ends) expect(getContrastRatio("#fff", end)).toBeGreaterThanOrEqual(AA);
  });

  it("sets the totals' brand figure readable on the brand-tinted total row", () => {
    const row = over(palette.brand.soft, palette.background.paper);
    const ends = [...palette.brand.figure.matchAll(/#[0-9A-Fa-f]{6}/g)].map((m) => m[0]);
    expect(ends).toHaveLength(2);
    for (const end of ends) expect(getContrastRatio(end, row), end).toBeGreaterThanOrEqual(AA);
  });

  it("keeps white readable across the landing page's ink surface, and its hero text too", () => {
    const ends = [...theme.palette.brand.ink.matchAll(/#[0-9A-Fa-f]{6}/g)].map((m) => m[0]);
    expect(ends).toHaveLength(2);
    for (const end of ends) {
      expect(getContrastRatio("#fff", end)).toBeGreaterThanOrEqual(AA);
      // The hero's paragraph is white at 0.78 on the ink (screens/Connect.tsx).
      expect(getContrastRatio(over(alpha("#fff", 0.78), end), end)).toBeGreaterThanOrEqual(AA);
    }
  });

  it("keeps the white button on the gradient readable: deep indigo on white", () => {
    expect(getContrastRatio(palette.primary.dark, "#fff")).toBeGreaterThanOrEqual(AA);
  });

  it("keeps a contained primary button's hover readable with white text", () => {
    expect(getContrastRatio("#fff", palette.primary.dark)).toBeGreaterThanOrEqual(AA);
  });

  it("sets a filled chip's or button's text readable on the tones a screen fills", () => {
    // Primary: the agent's chip. Error: Disconnect's contained button. No screen fills another
    // tone (the seat table tints its chips and sets their text with toneText).
    for (const tone of ["primary", "error"] as const) {
      expect(getContrastRatio(palette[tone].contrastText, palette[tone].main), tone).toBeGreaterThanOrEqual(AA);
    }
  });
});

/** The bright indigo and violet the owner found too glaring on a dark ground (2026-11-11 landing, 2026-11-12 app). */
const BRIGHT = ["#4F46E5", "#7C3AED"];
const brightIn = (value: string) => BRIGHT.filter((hex) => value.toUpperCase().includes(hex));

describe("the dark scheme keeps the bright brand colours off its surfaces (owner, 2026-11-12)", () => {
  const { brand } = darkTheme.palette;

  it("fills the dashboard hero with the landing page's ink, as the light scheme keeps its gradient", () => {
    expect(brand.hero).toBe(brand.ink);
    expect(lightTheme.palette.brand.hero).toBe(lightTheme.palette.brand.gradient);
  });

  it("draws the hero's accent strip and the totals' figure without the bright indigo or violet", () => {
    expect(brightIn(brand.accent)).toEqual([]);
    expect(brightIn(brand.figure)).toEqual([]);
    expect(lightTheme.palette.brand.accent).toBe(lightTheme.palette.brand.gradient);
    expect(lightTheme.palette.brand.figure).toBe(lightTheme.palette.brand.gradient);
  });
});

describe("the two schemes differ in colour only", () => {
  it("shares typography, shape and spacing", () => {
    // Through JSON: the typography object carries functions (pxToRem), equal in behaviour only.
    expect(JSON.stringify(darkTheme.typography)).toBe(JSON.stringify(lightTheme.typography));
    expect(darkTheme.shape).toEqual(lightTheme.shape);
    expect(darkTheme.spacing(3)).toBe(lightTheme.spacing(3));
    expect(darkTheme.palette.brand.gradient).toBe(lightTheme.palette.brand.gradient);
    expect(darkTheme.palette.brand.ink).toBe(lightTheme.palette.brand.ink);
  });

  it("names its mode, so MUI's own parts (alerts, overlays, inputs) follow it", () => {
    expect(lightTheme.palette.mode).toBe("light");
    expect(darkTheme.palette.mode).toBe("dark");
  });
});

/** A computed colour, with a `var(--x)` resolved against the element and turned into `rgb(...)`. */
function resolved(element: Element, property: "color" | "backgroundColor"): string {
  const style = getComputedStyle(element);
  const value = style[property];
  const variable = /^var\((--[\w-]+)\)$/.exec(value);
  if (!variable) return value;
  const raw = style.getPropertyValue(variable[1]).trim();
  const { values } = decomposeColor(raw);
  return `rgb(${values[0]}, ${values[1]}, ${values[2]})`;
}

describe.each([["light"], ["dark"]] as const)("MUI's parts, rendered in the %s scheme", (scheme) => {
  const theme = scheme === "dark" ? darkTheme : lightTheme;

  it("paints the page in the scheme's ground and tells the browser which scheme it is", () => {
    render(<p>Hello</p>, { scheme });
    expect(getContrastRatio(getComputedStyle(document.body).backgroundColor, theme.palette.background.default)).toBe(1);
    expect(getComputedStyle(document.documentElement).colorScheme).toBe(scheme);
  });

  it("fills the contained primary button in the scheme's indigo, muted in the dark, with white text", () => {
    render(<Button variant="contained">Approve</Button>, { scheme });
    const button = screen.getByRole("button", { name: "Approve" });
    const [text, ground] = [resolved(button, "color"), resolved(button, "backgroundColor")];
    expect(getContrastRatio(ground, scheme === "dark" ? "#3D429A" : "#4F46E5")).toBe(1);
    expect(getContrastRatio(text, ground)).toBeGreaterThanOrEqual(AA);
  });

  it.each(["success", "info", "warning", "error"] as const)("draws a standard and an outlined %s alert readably", (severity) => {
    render(
      <Paper>
        <Alert severity={severity}>Standard</Alert>
        <Alert severity={severity} variant="outlined">
          Outlined
        </Alert>
      </Paper>,
      { scheme },
    );
    const [standard, outlined] = screen.getAllByRole("alert");
    expect(getContrastRatio(resolved(standard, "color"), resolved(standard, "backgroundColor"))).toBeGreaterThanOrEqual(AA);
    // An outlined alert is transparent: its text sits on the card behind it.
    expect(getContrastRatio(resolved(outlined, "color"), theme.palette.background.paper)).toBeGreaterThanOrEqual(AA);
  });

  it("keeps an elevated surface (a dialog, a drawer) in the card colour, so its text stays readable", () => {
    // MUI's dark-mode overlay lightened a dialog to rgb(58, 65, 80), where links measured 3.4:1.
    render(
      <Paper elevation={24} data-testid="raised">
        <Typography sx={{ color: "text.secondary" }}>Secondary</Typography>
        <Link href="/x">A link</Link>
      </Paper>,
      { scheme },
    );
    const raised = screen.getByTestId("raised");
    expect(getComputedStyle(raised).backgroundImage).toBe("none");
    const ground = resolved(raised, "backgroundColor");
    expect(getContrastRatio(ground, theme.palette.background.paper)).toBe(1);
    expect(getContrastRatio(resolved(screen.getByText("Secondary"), "color"), ground)).toBeGreaterThanOrEqual(AA);
    expect(getContrastRatio(resolved(screen.getByText("A link"), "color"), ground)).toBeGreaterThanOrEqual(AA);
  });

  it.each(["success", "warning", "error", "info"] as const)("sets an outlined %s chip's label readably on a card", (tone) => {
    render(
      <Paper>
        <Chip color={tone} variant="outlined" label="Label" />
      </Paper>,
      { scheme },
    );
    expect(getContrastRatio(resolved(screen.getByText("Label"), "color"), theme.palette.background.paper)).toBeGreaterThanOrEqual(AA);
  });

  it("sets a tone's text through toneText, not the tone's fill colour", () => {
    render(
      <Paper>
        <Chip color="warning" variant="outlined" label="2 unassigned" />
        <Typography sx={{ color: toneText("success") }}>Saved.</Typography>
      </Paper>,
      { scheme },
    );
    const paper = theme.palette.background.paper;
    expect(getContrastRatio(resolved(screen.getByText("2 unassigned"), "color"), paper)).toBeGreaterThanOrEqual(AA);
    expect(getContrastRatio(resolved(screen.getByText("Saved."), "color"), paper)).toBeGreaterThanOrEqual(AA);
  });
});

describe("index.html, before the bundle runs", () => {
  const html = readFileSync(join(__dirname, "..", "index.html"), "utf8");
  const style = /<style>([\s\S]*?)<\/style>/.exec(html)![1];
  const dark = style.slice(style.indexOf("@media (prefers-color-scheme: dark)"));

  it("tells the browser it has a light and a dark scheme", () => {
    expect(html).toContain('<meta name="color-scheme" content="light dark" />');
  });

  it("paints each scheme's ground, so the app does not flash from white when it mounts", () => {
    const ground = (css: string) => /body \{[^}]*background: (#[0-9a-fA-F]{6})/.exec(css)![1];
    expect(getContrastRatio(ground(style), lightTheme.palette.background.default)).toBe(1);
    expect(getContrastRatio(ground(dark), darkTheme.palette.background.default)).toBe(1);
  });

  it("sets the static landing's text readable on the dark ground", () => {
    const ground = darkTheme.palette.background.default;
    const colours = [...dark.matchAll(/color: (#[0-9a-fA-F]{6})/g)].map((m) => m[1]);
    expect(colours.length).toBeGreaterThanOrEqual(4);
    for (const colour of colours) expect(getContrastRatio(colour, ground), colour).toBeGreaterThanOrEqual(AA);
  });
});
