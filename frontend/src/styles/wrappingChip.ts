/**
 * For a chip whose label carries a qualifier ("at renewal", "(estimate)"): MUI keeps a chip on one
 * line and ends it in an ellipsis, which on a phone cuts off exactly the words that keep the figure
 * true. This lets the label wrap instead.
 */
export const wrappingChip = {
  height: "auto",
  maxWidth: "100%",
  "& .MuiChip-label": { whiteSpace: "normal", paddingTop: "3px", paddingBottom: "3px" },
} as const;
