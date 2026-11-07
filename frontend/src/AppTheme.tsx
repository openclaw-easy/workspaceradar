/**
 * The theme provider for the whole app: light or dark, following the visitor's system setting.
 *
 * No toggle and nothing stored. The scheme is known on the first render, so the app never paints
 * light and then flips (`AppTheme.test.tsx` checks the first frame): there is no server render,
 * so the hook answers from `matchMedia` at once, and `noSsr` says so in case that ever changes.
 * It follows a change of the system setting while the page is open. Before the bundle runs,
 * `index.html` paints the same ground by CSS.
 *
 * `enableColorScheme` sets `color-scheme` on the root, so the browser's own parts (scrollbars,
 * native date pickers, autofill) match the scheme too.
 */
import { CssBaseline, ThemeProvider, useMediaQuery } from "@mui/material";
import type { ReactNode } from "react";
import { darkTheme, lightTheme } from "./theme";

export const PREFERS_DARK = "(prefers-color-scheme: dark)";

export function AppTheme({ children }: { children: ReactNode }) {
  const dark = useMediaQuery(PREFERS_DARK, { noSsr: true });
  return (
    <ThemeProvider theme={dark ? darkTheme : lightTheme}>
      <CssBaseline enableColorScheme />
      {children}
    </ThemeProvider>
  );
}
