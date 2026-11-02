#!/usr/bin/env bash
# The Caddyfile's trailing-slash redirect must never leave the site. It takes its target from the
# request path, and a browser reads `/\evil.example` or `/<tab>/evil.example` as another host, so a
# path like /%5Cevil.example/ was an open redirect. This replays the Caddyfile's own pattern against
# decoded paths (Caddy matches the decoded path). No Caddy needed; Go's and Python's regex agree here.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
python3 - "$HERE/../Caddyfile" <<'PY'
import re, sys

line = next(l for l in open(sys.argv[1]) if "path_regexp trail" in l)
pattern = re.compile(line.split("path_regexp trail", 1)[1].strip())

# path -> where the redirect goes (None: no redirect, the request reaches the app).
cases = {
    "/privacy/": "/privacy",
    "/de/google-workspace-preise/": "/de/google-workspace-preise",
    "/a.b_c~d-e/f/": "/a.b_c~d-e/f",
    "/": None,
    "/privacy": None,
    "/\\evil.example/": None,      # /%5Cevil.example/
    "//evil.example/": None,       # //evil.example/ and /%2Fevil.example/
    "/\t/evil.example/": None,     # /%09/evil.example/
    "/\n/evil.example/": None,     # /%0A/evil.example/
    "/\r/evil.example/": None,     # /%0D/evil.example/
    "/ok/\\evil.example/": None,   # a backslash anywhere, not only first
    "/ok/\t/": None,               # a control character anywhere
}
failed = False
for path, want in cases.items():
    match = pattern.fullmatch(path)
    got = match.group(1) if match else None
    if got != want:
        print(f"not ok - {path!r} redirects to {got!r}, wanted {want!r}")
        failed = True
if failed:
    sys.exit(1)
print(f"ok   - the trailing-slash redirect stays on the site ({len(cases)} paths)")
PY
