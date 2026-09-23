/**
 * Detection logic for the Ruling C1 guard (`no-locale-less-formatters.test.ts`), split into its
 * own module so it can be unit-tested directly against inline sample strings rather than only
 * exercised indirectly by scanning real files.
 *
 * This split exists because of a fix-round finding: the guard's first version matched only
 * calls with nothing at all between the parentheses, which let the single most natural
 * locale-less pattern straight through -- a date formatter given an explicit `undefined` as its
 * first argument, immediately followed by a real options object, which falls back to the
 * system locale exactly like omitting the argument entirely but is not a same-line
 * empty-parentheses call. The project has now had three guards turn out structurally unable to
 * catch their own target case (a log-leak guard that only captured INFO, a savings guard
 * blocklisting three literal field names, and this one); the fix here is not just widening the
 * regex but proving it against known offending and known clean samples in
 * `locale-guard.test.ts`, so a fourth instance of this failure mode doesn't ship unnoticed.
 *
 * NOTE for anyone editing this file: it is itself scanned by the guard it defines (it lives
 * under `src/`, and only `*.test.*` files are excluded from the scan). Do not paste a literal
 * offending call into a comment here as an example -- write it in prose instead, or the guard
 * will flag its own doc comment. `locale-guard.test.ts` is the right place for literal sample
 * strings; it is excluded from the scan by its `.test.ts` suffix.
 */

const LOCALE_LESS_PATTERNS: RegExp[] = [
  // A toLocaleString/toLocaleDateString/toLocaleTimeString call whose first argument is
  // either absent (nothing before the closing parenthesis) or the literal word `undefined`.
  /\.toLocale(String|DateString|TimeString)\(\s*(?:\)|undefined\b)/,
  // A `new Intl.<Constructor>(...)` call in the same shape.
  /new Intl\.\w+\(\s*(?:\)|undefined\b)/,
];

/** True if `text` contains a call matching one of `LOCALE_LESS_PATTERNS`. */
export function hasLocaleLessCall(text: string): boolean {
  return LOCALE_LESS_PATTERNS.some((pattern) => pattern.test(text));
}
