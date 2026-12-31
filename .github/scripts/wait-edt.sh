#!/usr/bin/env bash
# wait-edt.sh — wait until the MCP server of an EDT started in the background answers on /health.
#
# SOURCE it in the shell that started EDT, then call the function: only that shell can read the exit code of
# its own child. Both places that boot EDT use it: e2e-tests.yml and .github/actions/setup-edt.
#
#   python3 edt_scope.py run DIR xvfb-run ... eclipse ... > "$LOG" 2>&1 &
#   wait_for_edt "$!" "$MCP_PORT" "$LOG" "$WS"
#
# The pid is edt_scope.py, which ends when EDT ends, with its exit code. An EDT that is gone (a broken install,
# a missing library, a bad argument) never answers, so the wait ends with it instead of running out its ~10 minutes.
wait_for_edt() {
  local pid=$1 port=$2 log=$3 workspace=$4 code=0 state="did not come up within ~10 min"
  echo "[edt] waiting for MCP server on :$port ..."
  for _ in $(seq 1 120); do
    if curl -sf --max-time 5 "http://127.0.0.1:$port/health" >/dev/null 2>&1; then
      echo "[edt] MCP server UP on $port"
      return 0
    fi
    if ! kill -0 "$pid" 2>/dev/null; then
      wait "$pid" || code=$?
      state="did not come up: EDT exited with code $code"
      break
    fi
    sleep "${EDT_WAIT_POLL_SECONDS:-5}"
  done
  echo "::error::MCP server on :$port $state"
  local file
  for file in "$log" "$workspace/.metadata/.log"; do
    echo "----- last 200 lines of $file -----"
    tail -n 200 "$file" || true
  done
  return 1
}
