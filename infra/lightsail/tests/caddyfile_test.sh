#!/usr/bin/env bash
# The Caddyfile's trailing-slash redirect must never leave the site. It takes its target from the
# request path, and a browser reads `/\evil.example` or `/<tab>/evil.example` as another host, so a
# path like /%5Cevil.example/ was an open redirect. This replays the Caddyfile's own pattern the way
# Caddy applies it: on the decoded path, after collapsing repeated slashes. So //evil.example/ does
# redirect, to /evil.example, which is this site. Checked against real Caddy 2 on 2026-11-03 (the image
# production runs). No Caddy needed here; Go's and Python's regex agree on this pattern.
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
    "//evil.example/": "/evil.example",   # //evil.example/ and /%2Fevil.example/: same site, the slashes collapsed
    "///evil.example/": "/evil.example",  # /%2F%2Fevil.example/
    "/\t/evil.example/": None,     # /%09/evil.example/
    "/\n/evil.example/": None,     # /%0A/evil.example/
    "/\r/evil.example/": None,     # /%0D/evil.example/
    "/ok/\\evil.example/": None,   # a backslash anywhere, not only first
    "/ok/\t/": None,               # a control character anywhere
}
failed = False
for path, want in cases.items():
    match = pattern.fullmatch(re.sub(r"/{2,}", "/", path))
    got = match.group(1) if match else None
    if got != want:
        print(f"not ok - {path!r} redirects to {got!r}, wanted {want!r}")
        failed = True
    # Whatever the table says, no target may read as another host.
    if got is not None and re.match(r"/[/\\\x00-\x1f]", got):
        print(f"not ok - {path!r} redirects off the site, to {got!r}")
        failed = True
if failed:
    sys.exit(1)
print(f"ok   - the trailing-slash redirect stays on the site ({len(cases)} paths)")
PY
