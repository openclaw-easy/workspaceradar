#!/usr/bin/env bash
# The local end-to-end harness (docs/E2E.md).
#   scripts/e2e-server.sh          run in the foreground, through Gradle; Ctrl-C stops it
#   scripts/e2e-server.sh start    run detached from this shell and from Gradle; returns once the port answers
#   scripts/e2e-server.sh stop     stop a detached server, and only that
#   scripts/e2e-server.sh status   say whether it is up
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BACKEND="$ROOT/backend"
WORK="$BACKEND/build/e2e"
PID_FILE="$WORK/server.pid"
LOG_FILE="$WORK/server.log"
PORT="${E2E_PORT:-8080}"
STUB_PORT="${E2E_STUB_PORT:-8089}"

running_pid() {
  [[ -f "$PID_FILE" ]] || return 1
  local pid
  pid="$(cat "$PID_FILE")"
  # The pid file can outlive the process, and a pid can be reused: only our main class counts.
  ps -o command= -p "$pid" 2>/dev/null | grep -q 'e2e.E2eServerKt' || return 1
  echo "$pid"
}

port_busy() { lsof -nP -iTCP:"$1" -sTCP:LISTEN >/dev/null 2>&1; }

case "${1:-run}" in
  run)
    exec "$BACKEND/gradlew" -p "$BACKEND" --console=plain e2eServer
    ;;
  start)
    if pid="$(running_pid)"; then echo "already running (pid $pid): http://localhost:$PORT/__e2e/login"; exit 0; fi
    for p in "$PORT" "$STUB_PORT"; do
      if port_busy "$p"; then echo "port $p is in use; set E2E_PORT / E2E_STUB_PORT" >&2; exit 1; fi
    done
    "$BACKEND/gradlew" -p "$BACKEND" --console=plain -q e2ePrepare
    JAVA="$(sed -n 1p "$WORK/launch.txt")"
    CLASSPATH_E2E="$(sed -n 2p "$WORK/launch.txt")"
    rm -f "$PID_FILE"
    # setsid: its own session, so it outlives whatever shell or tool started it. Nothing of this shell stays attached to it.
    cd "$BACKEND"
    nohup perl -e 'use POSIX qw(setsid); setsid(); exec @ARGV' \
      "$JAVA" -cp "$CLASSPATH_E2E" e2e.E2eServerKt >"$LOG_FILE" 2>&1 </dev/null &
    disown
    for _ in $(seq 1 240); do
      if curl -fsS -o /dev/null "http://localhost:$PORT/__e2e/status" 2>/dev/null; then
        sed -n '/E2E harness/,/=====$/p' "$LOG_FILE"
        echo "log: $LOG_FILE"
        exit 0
      fi
      sleep 0.5
    done
    echo "did not come up in two minutes; see $LOG_FILE" >&2
    tail -20 "$LOG_FILE" >&2
    exit 1
    ;;
  stop)
    if pid="$(running_pid)"; then
      kill "$pid"
      # Graceful: requests drain, a running scan gets its grace, then the container goes.
      for _ in $(seq 1 180); do kill -0 "$pid" 2>/dev/null || break; sleep 0.5; done
      if kill -0 "$pid" 2>/dev/null; then echo "pid $pid did not stop in 90 seconds" >&2; exit 1; fi
      rm -f "$PID_FILE"
      echo "stopped (pid $pid)"
    else
      echo "not running"
    fi
    ;;
  status)
    if pid="$(running_pid)"; then echo "running (pid $pid): http://localhost:$PORT/__e2e/status"; else echo "not running"; exit 1; fi
    ;;
  *)
    sed -n 2,6p "${BASH_SOURCE[0]}" >&2
    exit 2
    ;;
esac
