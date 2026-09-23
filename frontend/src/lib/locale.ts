/**
 * The single locale every formatter in this app must pass explicitly to `Intl.NumberFormat`,
 * `Intl.DateTimeFormat`, `toLocaleString` and `toLocaleDateString`.
 *
 * Ruling C1: a locale-less call renders using the machine's system locale, which is not
 * deterministic across environments. That is exactly the bug shape Batch 1 hit in the backend's
 * `Money.format` (a JVM default locale rendered euros in Arabic-Indic digits) -- same class of
 * defect, different language, one batch later. Every formatter in `src/` imports this constant
 * instead of hard-coding a locale literal, and `src/test/no-locale-less-formatters.test.ts`
 * fails the build if a bare, locale-less call slips in anyway.
 */
export const LOCALE = "en-GB";
