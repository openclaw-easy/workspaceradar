import { describe, expect, it } from "vitest";
import { colourLiterals, toneDarkUses } from "./colour-guard";

describe("colourLiterals", () => {
  it.each([
    ['sx={{ color: "#fff" }}'],
    ['bgcolor: "#F8FAFC",'],
    ['border: "1px solid rgba(255,255,255,0.22)",'],
    ["boxShadow: `0 0 0 2px rgb(0 0 0)`"],
    ['color: "hsl(240 50% 50%)"'],
    ['fill: "#4F46E5CC"'],
  ])("finds %s", (line) => {
    expect(colourLiterals(line)).toHaveLength(1);
  });

  it.each([
    ['sx={{ color: "text.secondary", bgcolor: "background.paper" }}'],
    ['<a href="#main">Skip</a>'],
    ["// a comment naming #fff is not code"],
    ["/* nor is rgba(0,0,0,0.5) in a block comment */"],
    ['const id = "seat-#12";'],
  ])("does not flag %s", (line) => {
    expect(colourLiterals(line)).toEqual([]);
  });
});

describe("toneDarkUses", () => {
  it.each([
    ['sx={{ color: "warning.dark" }}'],
    ["color: `${tone}.dark`"],
    ["color: t.palette.success.dark,"],
    ["color: t.palette[tone].dark,"],
  ])("finds %s", (line) => {
    expect(toneDarkUses(line)).toHaveLength(1);
  });

  it.each([['color: "primary.dark"'], ['color: toneText("warning")'], ["// warning.dark in a comment"]])(
    "does not flag %s",
    (line) => {
      expect(toneDarkUses(line)).toEqual([]);
    },
  );
});
