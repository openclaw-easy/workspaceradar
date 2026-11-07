/**
 * Testing Library, with every render wrapped in the app's real MUI theme.
 *
 * Screens read custom theme values (the brand gradient, the `figure` typography variant). Rendered
 * without the theme, MUI falls back to its defaults and those values are missing -- so a test would
 * either crash, or pass against a screen no user ever sees. Rendering with the shipped theme means
 * the tests exercise what actually ships.
 *
 * Import from here instead of "@testing-library/react". Everything else is re-exported unchanged.
 *
 * Light by default, whatever `matchMedia` a test stubs: the scheme is chosen here, not by the
 * system query `AppTheme` reads, so a test stubbing `matchMedia` for reduced motion does not
 * also flip the colours. Pass `{ scheme: "dark" }` to render in the dark scheme.
 */
import { CssBaseline, ThemeProvider } from "@mui/material";
import { render as rtlRender, type RenderOptions } from "@testing-library/react";
import type { ReactElement, ReactNode } from "react";
import type { Theme } from "@mui/material/styles";
import { darkTheme, lightTheme } from "../theme";

function withTheme(theme: Theme) {
  return function WithTheme({ children }: { children: ReactNode }) {
    return (
      <ThemeProvider theme={theme}>
        <CssBaseline enableColorScheme />
        {children}
      </ThemeProvider>
    );
  };
}

export function render(ui: ReactElement, options?: Omit<RenderOptions, "wrapper"> & { scheme?: "light" | "dark" }) {
  const { scheme = "light", ...rest } = options ?? {};
  return rtlRender(ui, { wrapper: withTheme(scheme === "dark" ? darkTheme : lightTheme), ...rest });
}

export * from "@testing-library/react";
