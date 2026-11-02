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
 * hero), and restraint everywhere else -- white cards on a soft slate ground, generous spacing,
 * and money set in IBM Plex Serif with tabular figures so amounts line up and read as statements.
 *
 * Fonts are IBM Plex, self-hosted (styles/fonts.css). MUI's default is Roboto from Google Fonts,
 * which would reintroduce the third-party request removed on 2026-09-25 for GDPR reasons.
 */
import { alpha, createTheme } from "@mui/material/styles";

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
    brand: { gradient: string; soft: string };
  }
  interface PaletteOptions {
    brand?: { gradient: string; soft: string };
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
const violet = "#7C3AED";
const slate = {
  50: "#F8FAFC",
  100: "#F1F5F9",
  200: "#E2E8F0",
  300: "#CBD5E1",
  500: "#64748B",
  700: "#334155",
  900: "#0F172A",
};

export const theme = createTheme({
  palette: {
    mode: "light",
    primary: { main: indigo, dark: "#4338CA", light: "#818CF8", contrastText: "#fff" },
    secondary: { main: violet },
    success: { main: "#059669" },
    warning: { main: "#D97706" },
    error: { main: "#DC2626" },
    info: { main: "#2563EB" },
    background: { default: slate[50], paper: "#FFFFFF" },
    text: { primary: slate[900], secondary: slate[500] },
    divider: slate[200],
    brand: {
      gradient: `linear-gradient(135deg, ${indigo} 0%, ${violet} 100%)`,
      soft: alpha(indigo, 0.06),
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
        "::selection": { background: alpha(indigo, 0.18) },
        // Accessibility floor, carried over from the old base.css when the hand-written styles
        // were retired: visible keyboard focus everywhere, in the accent colour, never
        // suppressed...
        ":focus-visible": { outline: `2px solid ${indigo}`, outlineOffset: 2 },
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
        root: { borderRadius: 10, paddingInline: 18, paddingBlock: 9 },
        sizeLarge: { paddingInline: 26, paddingBlock: 13, fontSize: "1rem" },
      },
    },
    MuiCard: {
      defaultProps: { elevation: 0 },
      styleOverrides: {
        root: {
          border: `1px solid ${slate[200]}`,
          boxShadow: "0 1px 2px rgba(15, 23, 42, 0.04), 0 8px 24px -12px rgba(15, 23, 42, 0.10)",
        },
      },
    },
    MuiPaper: { styleOverrides: { rounded: { borderRadius: 12 } } },
    MuiChip: { styleOverrides: { root: { fontWeight: 500 } } },
    MuiAppBar: {
      defaultProps: { elevation: 0, color: "inherit" },
      styleOverrides: {
        root: {
          backgroundColor: alpha("#FFFFFF", 0.85),
          backdropFilter: "saturate(180%) blur(12px)",
          borderBottom: `1px solid ${slate[200]}`,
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
        head: { fontWeight: 600, color: slate[700], backgroundColor: slate[50] },
      },
    },
    MuiAlert: { styleOverrides: { root: { borderRadius: 10 } } },
    MuiTooltip: { styleOverrides: { tooltip: { fontSize: "0.8125rem" } } },
  },
});
