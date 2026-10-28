/** How a Settings save came out, as the admin should read it (`SaveNotice` says it). */
export type SaveState = "idle" | "saving" | "saved" | "error" | "signedOut" | "scanRunning" | "unknownSku";

/** A write's outcome as the admin should read it. An expired session is not "try again": retrying never works. */
export function saveStateOf(result: { kind: string; errorCode?: string | null }): SaveState {
  if (result.kind === "ok") return "saved";
  if (result.kind === "unauthenticated") return "signedOut";
  if (result.kind === "scanFailed" && result.errorCode === "SCAN_IN_PROGRESS") return "scanRunning";
  return "error";
}
