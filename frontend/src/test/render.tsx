/**
 * Testing Library, with every render wrapped in the app's real MUI theme.
 *
 * Screens read custom theme values (the brand gradient, the `figure` typography variant). Rendered
 * without the theme, MUI falls back to its defaults and those values are missing -- so a test would
 * either crash, or pass against a screen no user ever sees. Rendering with the shipped theme means
 * the tests exercise what actually ships.
 *
 * Import from here instead of "@testing-library/react". Everything else is re-exported unchanged.
 */
import { CssBaseline, ThemeProvider } from "@mui/material";
import { render as rtlRender, type RenderOptions } from "@testing-library/react";
import type { ReactElement, ReactNode } from "react";
import { theme } from "../theme";

function WithTheme({ children }: { children: ReactNode }) {
  return (
    <ThemeProvider theme={theme}>
      <CssBaseline />
      {children}
    </ThemeProvider>
  );
}

export function render(ui: ReactElement, options?: Omit<RenderOptions, "wrapper">) {
  return rtlRender(ui, { wrapper: WithTheme, ...options });
}

export * from "@testing-library/react";
