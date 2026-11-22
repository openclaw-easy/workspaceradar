/**
 * Ask Radar's own words (spec 2026-11-20 §5, ruling 281): the section's chrome. Every word of an answer is the server's
 * (`AskText`), so nothing here describes a figure.
 */
import type { AskQuestionId, AskState } from "../api/types";

export const ASK_INTRO = "Answers come from your latest scan, counted by code. Nothing changes until you approve it.";
/** The toggle, collapsed: it says how many questions there are, so the strip reads as a preview of them. */
export const allQuestions = (n: number) => `All ${n} questions`;
export const FEWER_QUESTIONS = "Show fewer questions";
export const HOW_COUNTED = "How this was counted";
export const ASK_NEXT = "Ask next";
export const CLOSE = "Close";
export const CLOSE_LABEL = "Close the answer";
export const LOADING_LABEL = "Loading the answer";
export const ANSWER_READY = "Answer ready.";
export const STALE_ANSWER = "A newer scan has finished. Reload to ask about it.";
export const RELOAD = "Reload";
export const TRY_AGAIN = "Try again";
/** Appended to the accessible name (`aria-label`) of a link that leaves the app. */
export const NEW_TAB = " (opens in a new tab)";
/** Visually hidden after a locked question's text, so its name says what the lock icon shows. */
export const LOCKED_SUFFIX = ", paid plan";

export const STATE_LABEL: Record<Exclude<AskState, "ANSWERED">, string> = {
  UNKNOWN: "Could not check",
  PARTIAL: "Partly checked",
  NOT_YET: "Not yet",
  LOCKED: "Paid plan",
};

export const askHeading = (agentName: string) => (agentName.trim() ? `Ask ${agentName}` : "Ask your agent");
export const askFailure = (agentName: string) => `${agentName.trim() || "Your agent"} couldn't answer right now.`;
export const andMore = (k: number) => `and ${k} more`;
export const askUrl = (q: AskQuestionId, jobId: string) => `/api/v1/agent/ask/${q}?jobId=${encodeURIComponent(jobId)}`;

/** Per browser (spec §2.1): a convenience, so storage that throws or is empty reads as collapsed. */
export const EXPANDED_KEY = "wr.askRadar.expanded";

export function readExpanded(): boolean {
  try {
    return window.localStorage.getItem(EXPANDED_KEY) === "1";
  } catch {
    return false;
  }
}

export function writeExpanded(expanded: boolean): void {
  try {
    window.localStorage.setItem(EXPANDED_KEY, expanded ? "1" : "0");
  } catch {
    // Not kept: the strip starts collapsed next time, which is the default anyway.
  }
}
