/**
 * The design system, as one typed MUI theme.
 *
 * This replaces `styles/tokens.css` and the per-screen stylesheets. One practical gain beyond the
 * look: a mistyped token is now a TypeScript error. In CSS, `var(--border)` naming a token that
 * never existed was silently dropped by the browser -- which is how a border shipped that never
 * rendered (see docs/progress.md, 2026-09-24).
 *
 * Direction: first impression first. The buyer is an SMB Workspace admin arriving from the
 * Marketplace or a search result, and they decide in seconds whether this looks like something to
 * trust with their domain. So: a confident indigo-to-violet brand gradient where it counts (the
 * dashboard's savings hero, in the light scheme; the dark scheme paints it in the ink, 2026-11-12), the calmer deep-indigo `brand.ink` for the landing page's large
 * surfaces (the gradient there was too bright, 2026-11-11), and restraint everywhere else -- white cards on a soft slate ground, generous spacing,
 * and money set in IBM Plex Serif with tabular figures so amounts line up and read as statements.
 *
 * Fonts are IBM Plex, self-hosted (styles/fonts.css). MUI's default is Roboto from Google Fonts,
 * which would reintroduce the third-party request removed on 2026-09-25 for GDPR reasons.
 *
 * Two schemes, light and dark, built from the same function so they cannot drift apart in
 * anything but colour. Which one a visitor gets follows their system setting
 * (`AppTheme.tsx`); there is no toggle. The dark scheme keeps the brand where it carries the
 * brand (the gradient surfaces and the contained buttons stay indigo with white text) and
 * lightens every colour that is read as text, since indigo and the status colours at their
 * light-scheme shades fall below WCAG AA on a dark ground. `theme.test.ts` holds both
 * schemes to AA, pair by pair. The server-rendered pages (backend `PublicPage.kt`) and the
 * static landing in `index.html` carry the same colours by hand.
 */
import { alpha, createTheme, type PaletteMode, type Theme } from "@mui/material/styles";

declare module "@mui/material/styles" {
  interface TypographyVariants {
    figure: React.CSSProperties;
    figureLarge: React.CSSProperties;
  }
  interface TypographyVariantsOptions {
    figure?: React.CSSProperties;
    figureLarge?: React.CSSProperties;
  }
  interface Palette {
    brand: Brand;
  }
  interface PaletteOptions {
    brand?: Brand;
  }
  /**
   * `gradient`: the app's bright indigo-to-violet (the dashboard's savings hero and its totals).
   * `ink`: the landing page's calm deep-indigo surface, darker and far less saturated, so a first
   * visit does not open on a glaring full-width colour field (owner, 2026-11-11). `inkLine`: a
   * hairline on it. `signal`: the logo's amber blip, the idle seat. Those are the same in both schemes.
   *
   * What the app paints with them, per scheme (owner, 2026-11-12: the bright indigo was still glaring
   * in the app's dark scheme after the landing calmed down): `hero`, the dashboard's savings hero;
   * `accent`, the thin strip on its reconciliation card; `figure`, the totals' gradient text. The light
   * scheme keeps the bright gradient for all three; the dark one uses the ink and soft tints instead.
   */
  interface Brand {
    gradient: string;
    soft: string;
    ink: string;
    inkLine: string;
    signal: string;
    hero: string;
    accent: string;
    figure: string;
  }
}

declare module "@mui/material/Typography" {
  interface TypographyPropsVariantOverrides {
    figure: true;
    figureLarge: true;
  }
}

const SANS = '"IBM Plex Sans", system-ui, -apple-system, "Segoe UI", sans-serif';
const SERIF = '"IBM Plex Serif", Georgia, serif';

const indigo = "#4F46E5";
/** The landing page's ink surface: indigo's hue, most of its brightness and saturation taken out. */
const inkTop = "#252960";
const inkBottom = "#161939";
const ink = `linear-gradient(165deg, ${inkTop} 0%, ${inkBottom} 100%)`;
/**
 * The dark scheme's contained button: the ink's hue at about half indigo's saturation, so a button
 * reads as one on the dark ground (2.2:1) without glaring; white on it is 8.6:1, on its hover 6.9:1.
 */
const DARK_BUTTON = "#3D429A";
const DARK_BUTTON_HOVER = "#4A50AE";
const indigoDeep = "#4338CA";
const violet = "#7C3AED";
const gradient = `linear-gradient(135deg, ${indigo} 0%, ${violet} 100%)`;
const slate = {
  50: "#F8FAFC",
  100: "#F1F5F9",
  200: "#E2E8F0",
  300: "#CBD5E1",
  400: "#94A3B8",
  500: "#64748B",
  700: "#334155",
  900: "#0F172A",
};

/** Every colour that differs between the two schemes, and nothing else. */
interface SchemeColours {
  primary: { main: string; dark: string; light: string; contrastText: string };
  secondary: string;
  /** `light` is given only in the dark scheme, where it is the shade read as text (`toneText`). */
  success: { main: string; light?: string };
  warning: { main: string; light?: string };
  error: { main: string; light?: string };
  info: { main: string; light?: string };
  background: { default: string; paper: string };
  text: { primary: string; secondary: string };
  divider: string;
  brandSoft: string;
  /** The keyboard focus ring: 3:1 or better against both grounds (WCAG 2.2, 1.4.11). */
  focus: string;
  selection: string;
  cardShadow: string;
  appBar: string;
  tableHead: { color: string; background: string };
  /** A contained primary button's fill and its hover; white text on both. */
  button: { main: string; hover: string };
  /** See `Brand`: the dashboard hero, its accent strip, and the totals' figure. */
  hero: string;
  accent: string;
  figure: string;
}

const LIGHT: SchemeColours = {
  primary: { main: indigo, dark: indigoDeep, light: "#818CF8", contrastText: "#fff" },
  secondary: violet,
  success: { main: "#059669" },
  warning: { main: "#D97706" },
  error: { main: "#DC2626" },
  info: { main: "#2563EB" },
  background: { default: slate[50], paper: "#FFFFFF" },
  text: { primary: slate[900], secondary: slate[500] },
  divider: slate[200],
  brandSoft: alpha(indigo, 0.06),
  focus: indigo,
  selection: alpha(indigo, 0.18),
  cardShadow: "0 1px 2px rgba(15, 23, 42, 0.04), 0 8px 24px -12px rgba(15, 23, 42, 0.10)",
  appBar: alpha("#FFFFFF", 0.85),
  tableHead: { color: slate[700], background: slate[50] },
  button: { main: indigo, hover: indigoDeep },
  hero: gradient,
  accent: gradient,
  figure: gradient,
};

/**
 * A deep slate ground, a step lighter for cards, and the Tailwind 300/400 shades for everything
 * read as text. `primary.dark` stays the light scheme's deep indigo: it is the contained
 * button's hover, and the text colour of the white buttons on the gradient surfaces.
 */
const DARK_GROUND = "#0B1120";
const DARK_PAPER = "#131C2E";
const DARK: SchemeColours = {
  primary: { main: "#818CF8", dark: indigoDeep, light: "#A5B4FC", contrastText: DARK_GROUND },
  secondary: "#A78BFA",
  success: { main: "#34D399", light: "#6EE7B7" },
  warning: { main: "#FBBF24", light: "#FCD34D" },
  error: { main: "#F87171", light: "#FCA5A5" },
  info: { main: "#60A5FA", light: "#93C5FD" },
  background: { default: DARK_GROUND, paper: DARK_PAPER },
  text: { primary: slate[100], secondary: slate[400] },
  divider: "#273449",
  brandSoft: alpha("#818CF8", 0.12),
  focus: "#818CF8",
  selection: alpha("#818CF8", 0.35),
  cardShadow: "0 1px 2px rgba(0, 0, 0, 0.30), 0 8px 24px -12px rgba(0, 0, 0, 0.50)",
  appBar: alpha(DARK_GROUND, 0.85),
  tableHead: { color: slate[300], background: "#0F1729" },
  button: { main: DARK_BUTTON, hover: DARK_BUTTON_HOVER },
  hero: ink,
  // A muted indigo-to-violet: a strip of colour on the card's edge, not a bright line.
  accent: `linear-gradient(90deg, ${DARK_BUTTON} 0%, #5B4BA8 100%)`,
  // The dark scheme's light indigo and violet tints, as its links and text accents are.
  figure: "linear-gradient(135deg, #A5B4FC 0%, #C4B5FD 100%)",
};

/** The status colours a screen may tint a label with. */
export type Tone = "success" | "warning" | "error" | "info" | "primary";

/**
 * The shade of a status colour to set text in, for an `sx` value: the darker shade on the light
 * scheme, the lighter one on the dark. A status colour's `main` is tuned for fills, borders and
 * icons; as text it falls below 4.5:1 on its own tint in the light scheme (green and amber), and
 * `dark` is unreadable on the dark scheme's ground. `theme.test.ts` checks both on every tone.
 */
export function toneText(tone: Tone): (theme: Theme) => string {
  return (theme) => (theme.palette.mode === "dark" ? theme.palette[tone].light : theme.palette[tone].dark);
}

function buildTheme(mode: PaletteMode) {
  const c = mode === "dark" ? DARK : LIGHT;
  return createTheme({
    palette: {
      mode,
      primary: c.primary,
      secondary: { main: c.secondary },
      success: c.success,
      warning: c.warning,
      error: c.error,
      info: c.info,
      background: c.background,
      text: c.text,
      divider: c.divider,
      brand: {
        // The same in both schemes: white text on it measures 6.3:1 at its indigo end and 5.7:1
        // at the violet end, and the brand should look like itself in the dark too.
        gradient,
        soft: c.brandSoft,
        ink,
        hero: c.hero,
        accent: c.accent,
        figure: c.figure,
        inkLine: alpha("#FFFFFF", 0.12),
        signal: "#FBBF24",
      },
    },
    shape: { borderRadius: 12 },
    typography: {
      fontFamily: SANS,
      h1: { fontSize: "clamp(2.25rem, 5vw, 3.5rem)", fontWeight: 600, lineHeight: 1.1, letterSpacing: "-0.02em" },
      h2: { fontSize: "1.5rem", fontWeight: 600, lineHeight: 1.25, letterSpacing: "-0.01em" },
      h3: { fontSize: "1.125rem", fontWeight: 600, lineHeight: 1.35 },
      h4: { fontSize: "1rem", fontWeight: 600 },
      subtitle1: { fontSize: "1.125rem", lineHeight: 1.6 },
      body1: { fontSize: "1rem", lineHeight: 1.6 },
      body2: { fontSize: "0.875rem", lineHeight: 1.55 },
      button: { textTransform: "none", fontWeight: 600, letterSpacing: 0 },
      overline: { fontWeight: 600, letterSpacing: "0.08em" },
      figure: { fontFamily: SERIF, fontVariantNumeric: "tabular-nums lining-nums", fontWeight: 500 },
      figureLarge: {
        fontFamily: SERIF,
        fontVariantNumeric: "tabular-nums lining-nums",
        fontWeight: 600,
        fontSize: "clamp(2.25rem, 6vw, 3.25rem)",
        lineHeight: 1.05,
        letterSpacing: "-0.02em",
      },
    },
    components: {
      MuiCssBaseline: {
        styleOverrides: {
          body: { WebkitFontSmoothing: "antialiased", MozOsxFontSmoothing: "grayscale" },
          "::selection": { background: c.selection },
          // Accessibility floor, carried over from the old base.css when the hand-written styles
          // were retired: visible keyboard focus everywhere, in the accent colour, never
          // suppressed...
          ":focus-visible": { outline: `2px solid ${c.focus}`, outlineOffset: 2 },
          // ...except inside MUI text fields, whose outlined border already turns the accent colour
          // on focus -- a second ring there would just be noise.
          ".MuiInputBase-input:focus-visible": { outline: "none" },
          // prefers-reduced-motion: every animation and transition collapses to its final state.
          // More important now than before the migration, since MUI adds motion of its own (the
          // drawer's slide, button ripples). The dashboard's write-in animation is also skipped in
          // component code under this same query; this is the safety net for anything else.
          "@media (prefers-reduced-motion: reduce)": {
            "*, *::before, *::after": {
              animationDuration: "0.001ms !important",
              animationIterationCount: "1 !important",
              transitionDuration: "0.001ms !important",
              scrollBehavior: "auto !important",
            },
          },
        },
      },
      MuiButton: {
        defaultProps: { disableElevation: true },
        styleOverrides: {
          root: {
            borderRadius: 10,
            paddingInline: 18,
            paddingBlock: 9,
            // The dark scheme's primary is a light indigo, right for text and outlines but too pale
            // to carry white text. A contained primary button takes the scheme's own button indigo
            // with white text: the brand indigo in the light scheme, a muted one in the dark
            // (owner, 2026-11-12), each with its own hover.
            variants: [
              {
                props: { variant: "contained", color: "primary" },
                style: {
                  "--variant-containedBg": c.button.main,
                  "--variant-containedColor": "#fff",
                  "&:hover": { "--variant-containedBg": c.button.hover },
                },
              },
            ],
          },
          sizeLarge: { paddingInline: 26, paddingBlock: 13, fontSize: "1rem" },
        },
      },
      MuiCard: {
        defaultProps: { elevation: 0 },
        styleOverrides: {
          root: {
            border: `1px solid ${c.divider}`,
            boxShadow: c.cardShadow,
          },
        },
      },
      MuiPaper: {
        styleOverrides: {
          // MUI lightens an elevated surface in the dark scheme with a white overlay, up to 16% on a
          // dialog. On that lighter ground the dark scheme's links and secondary text fell to 3.4
          // and 4.0:1 (seen in the approve dialog and the evidence drawer, 2026-11-07). Every
          // surface keeps its own colour instead; a gradient set in `sx` still wins over this.
          root: { backgroundImage: "none" },
          rounded: { borderRadius: 12 },
        },
      },
      // Without the overlay, a menu or popover over a card would be the card's own colour, so in
      // the dark scheme it takes a border to stand apart. The light scheme's shadow does that job.
      MuiPopover: {
        styleOverrides: { paper: mode === "dark" ? { border: `1px solid ${c.divider}` } : {} },
      },
      MuiChip: {
        styleOverrides: {
          root: ({ theme }) => ({
            fontWeight: 500,
            // An outlined status chip sets its label in the tone's text shade, not its fill colour:
            // MUI's default, `main`, put green and amber labels at 3.2 to 3.8:1 in the light scheme
            // ("Used Gemini", the outcome chips on Activity). The border stays `main`.
            variants: (["success", "warning", "error", "info"] as const).map((tone) => ({
              props: { variant: "outlined", color: tone },
              style: { color: toneText(tone)(theme) },
            })),
          }),
        },
      },
      MuiAppBar: {
        defaultProps: { elevation: 0, color: "inherit" },
        styleOverrides: {
          root: {
            backgroundColor: c.appBar,
            backdropFilter: "saturate(180%) blur(12px)",
            borderBottom: `1px solid ${c.divider}`,
          },
        },
      },
      // A column header with no visible text is absolutely positioned (`styles/visuallyHidden.ts`).
      // Without a positioned ancestor it lands outside the table's scroll box, and a table wider than
      // a phone then made the whole page scroll sideways.
      MuiTableContainer: {
        styleOverrides: {
          root: { position: "relative" },
        },
      },
      MuiTableCell: {
        styleOverrides: {
          head: { fontWeight: 600, color: c.tableHead.color, backgroundColor: c.tableHead.background },
        },
      },
      MuiAlert: { styleOverrides: { root: { borderRadius: 10 } } },
      MuiTooltip: { styleOverrides: { tooltip: { fontSize: "0.8125rem" } } },
    },
  });
}

export const lightTheme = buildTheme("light");
export const darkTheme = buildTheme("dark");
