/**
 * The detection behind `no-hard-coded-colours.test.ts`, kept apart so it can be tested on known
 * samples (the locale guard's lesson: a guard's pattern needs tests of its own, or it passes
 * vacuously).
 */

/** A colour written as a literal: `#abc`, `#aabbcc`, `#aabbccdd`, `rgb(`/`rgba(`, `hsl(`/`hsla(`. */
const LITERAL = /#[0-9a-fA-F]{3}(?:[0-9a-fA-F]{3})?(?:[0-9a-fA-F]{2})?\b|\b(?:rgba?|hsla?)\(/;

/**
 * A status colour's darker shade, used directly: `"warning.dark"`, `` `${tone}.dark` ``,
 * `palette.success.dark`. Unreadable as text on the dark scheme's ground; `toneText` is the way.
 * `primary.dark` is not on the list: it is the deep indigo in both schemes, for the white
 * buttons on the gradient surfaces.
 */
const TONE_DARK = /\b(?:success|warning|error|info)\.dark\b|\$\{\w+\}\.dark\b|palette\[\w+\]\.dark\b/;

/** Lines of [source] that are code, with block and line comments stripped. */
function codeLines(source: string): string[] {
  return source
    .replace(/\/\*[\s\S]*?\*\//g, (comment) => comment.replace(/[^\n]/g, ""))
    .split("\n")
    .map((line) => line.replace(/(^|[^:"'`])\/\/.*$/, "$1"));
}

export function colourLiterals(source: string): string[] {
  return codeLines(source).filter((line) => LITERAL.test(line)).map((line) => line.trim());
}

export function toneDarkUses(source: string): string[] {
  return codeLines(source).filter((line) => TONE_DARK.test(line)).map((line) => line.trim());
}
