/**
 * `fetchJson` maps an HTTP response to a typed, discriminated result. A caller cannot read
 * `.value` without first narrowing on `.kind` -- the compiler rejects `result.value` on a
 * `FetchResult<T>` until the branch is checked, which is what stops a `ScanFailedDto`'s 409 or
 * an empty 401 body from ever being mistaken for a successful payload.
 *
 * Status mapping (Review Focus 4):
 *   - 401 -> `{ kind: "unauthenticated" }` (session expired or never existed)
 *   - 404 -> `{ kind: "notFound" }`
 *   - 409 -> `{ kind: "scanFailed", errorCode }` (a `FAILED` job's savings/status read --
 *     see `ApiExceptionHandler.handleScanFailed`, body is `ScanFailedDto`)
 *   - 2xx -> `{ kind: "ok", value }`
 *   - anything else -> `{ kind: "error", status }`, so an unexpected 500 doesn't silently
 *     masquerade as one of the above
 */

export type FetchResult<T> =
  | { kind: "ok"; value: T }
  | { kind: "unauthenticated" }
  | { kind: "notFound" }
  | { kind: "scanFailed"; errorCode: string | null }
  | { kind: "error"; status: number };

interface ScanFailedBody {
  errorCode: string | null;
}

export async function fetchJson<T>(input: string, init?: RequestInit): Promise<FetchResult<T>> {
  const response = await fetch(input, init);

  if (response.status === 401) {
    return { kind: "unauthenticated" };
  }

  if (response.status === 404) {
    return { kind: "notFound" };
  }

  if (response.status === 409) {
    const body = (await readJsonBody<ScanFailedBody>(response)) ?? { errorCode: null };
    return { kind: "scanFailed", errorCode: body.errorCode ?? null };
  }

  if (response.ok) {
    const value = (await readJsonBody<T>(response)) as T;
    return { kind: "ok", value };
  }

  return { kind: "error", status: response.status };
}

/** Reads a response body as JSON, tolerating an empty body (e.g. a 401 with nothing behind it). */
async function readJsonBody<T>(response: Response): Promise<T | null> {
  const text = await response.text();
  if (text.length === 0) return null;
  return JSON.parse(text) as T;
}
