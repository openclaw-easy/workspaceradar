/**
 * A money figure that carries its provenance (CLAUDE.md Rule 3), in the same treatment
 * `SeatTable`'s cost cell and `Reconciliation`'s rows use: an estimated figure gets
 * `data-provenance="estimated"`, a dotted underline, and `ESTIMATE_SOURCE` as both `title` and
 * `aria-description`. Both attributes, not one -- `aria-description` is ARIA 1.3 and not reliably
 * announced by every screen reader, so `title` is the fallback, not decoration (see
 * `Reconciliation.tsx`'s doc comment).
 *
 * Exists because `RenewalPlan` and `History` both render figures whose DTOs carry a provenance,
 * and both dropped it at the render boundary. A third hand-typed copy of the same attributes is
 * how the first two drifted apart from the rule in the first place.
 */
import { Box } from "@mui/material";
import type { ReactNode } from "react";
import { ESTIMATE_SOURCE } from "../lib/copy";

export interface ProvenanceFigureProps {
  estimated: boolean;
  /** `strong` for a headline figure inside a sentence; a plain `span` otherwise. */
  component?: "span" | "strong";
  children: ReactNode;
}

function ProvenanceFigure({ estimated, component = "span", children }: ProvenanceFigureProps) {
  return (
    <Box
      component={component}
      data-provenance={estimated ? "estimated" : undefined}
      {...(estimated ? { "aria-description": ESTIMATE_SOURCE, title: ESTIMATE_SOURCE } : {})}
      sx={
        estimated
          ? { textDecorationLine: "underline", textDecorationStyle: "dotted", textUnderlineOffset: "0.2em" }
          : undefined
      }
    >
      {children}
    </Box>
  );
}

export default ProvenanceFigure;
