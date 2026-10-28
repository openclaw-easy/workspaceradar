/**
 * Hidden from sight, kept for screen readers: for a table column header with no visible text
 * (a row's action button), which would otherwise be announced as an unnamed column.
 * `display: none` would hide it from screen readers too.
 */
export const visuallyHidden = {
  position: "absolute",
  width: "1px",
  height: "1px",
  overflow: "hidden",
  clip: "rect(0 0 0 0)",
  whiteSpace: "nowrap",
} as const;
