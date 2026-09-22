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
 *   - anything else, OR a 2xx/409 whose body is not valid JSON -> `{ kind: "error", status }`
 *
 * `fetchJson` never throws for a malformed body. A discriminated union only protects callers
 * that receive a *settled* promise -- an unhandled `SyntaxError` from `JSON.parse` on an HTML
 * error page or a truncated response would bypass the whole design, and every caller in Tasks
 * 21-25 is written assuming this promise always resolves to one of `FetchResult<T>`'s members.
 * `readJsonBody` below returns a result type of its own rather than throwing; a parse failure on
 * any status that reads a body -- 2xx or 409 -- resolves as `{ kind: "error", status }`, the
 * same shape an unmapped status yields, never a rejected promise.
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
    const body = await readJsonBody<ScanFailedBody>(response);
    if (!body.ok) return { kind: "error", status: response.status };
    return { kind: "scanFailed", errorCode: body.value?.errorCode ?? null };
  }

  if (response.ok) {
    const body = await readJsonBody<T>(response);
    if (!body.ok) return { kind: "error", status: response.status };
    return { kind: "ok", value: body.value as T };
  }

  return { kind: "error", status: response.status };
}

type BodyReadResult<T> = { ok: true; value: T | null } | { ok: false };

/**
 * Reads a response body as JSON. An empty body (e.g. a 401 with nothing behind it) resolves as
 * `{ ok: true, value: null }`; a body that fails to parse as JSON resolves as `{ ok: false }`
 * rather than letting `JSON.parse`'s `SyntaxError` escape -- see the module doc comment.
 */
async function readJsonBody<T>(response: Response): Promise<BodyReadResult<T>> {
  const text = await response.text();
  if (text.length === 0) return { ok: true, value: null };
  try {
    return { ok: true, value: JSON.parse(text) as T };
  } catch {
    return { ok: false };
  }
}
