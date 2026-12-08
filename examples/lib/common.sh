#!/usr/bin/env bash
# Shared helpers for the Yukta examples. Source this file; do not run it directly.
#
# Environment:
#   YUKTA_URL      server base URL (default http://localhost:9858)
#   YUKTA_API_KEY  optional; sent as X-API-Key when set
#   WAIT_SECONDS   how long run_workflow waits for a terminal status (default 60)

YUKTA_URL="${YUKTA_URL:-http://localhost:9858}"
TERMINAL_STATUSES='^(SUCCESS|FAILURE|ERROR|STOPPED|CANCELLED|TIMED_OUT)$'

# api METHOD PATH [JSON] -> prints the response body; fails on HTTP >= 400.
api() {
  local out code body
  local args=(-sS -m 60 -X "$1" "$YUKTA_URL$2" -H 'Content-Type: application/json' -w $'\n%{http_code}')
  [[ -n "${YUKTA_API_KEY:-}" ]] && args+=(-H "X-API-Key: $YUKTA_API_KEY")
  [[ $# -ge 3 ]] && args+=(--data-binary "$3")
  out=$(curl "${args[@]}") || { echo "cannot reach $YUKTA_URL (is the server running?)" >&2; return 1; }
  code=${out##*$'\n'}
  body=${out%$'\n'*}
  if (( code >= 400 )); then
    echo "HTTP $code from $1 $2: $body" >&2
    return 1
  fi
  printf '%s' "$body"
}

# require_server: fails fast with a clear message when the server is down.
require_server() {
  api GET /api/v1/plugins >/dev/null || exit 2
}

# require_plugin TYPE: exit 3 (SKIP) when the running server has no such plugin.
require_plugin() {
  if ! api GET "/api/v1/plugins/$1" >/dev/null 2>&1; then
    echo "SKIP: plugin '$1' is not available on this server (disabled by default? start it with YUKTA_PLUGINS_ENABLED=all, or name the plugin)"
    exit 3
  fi
}

# apply_session FILE: registers (or replaces) the session described by FILE.
apply_session() {
  api POST /api/v1/sessions "$(cat "$1")" >/dev/null
  echo "applied session $(jq -r .sessionId "$1") from $(basename "$(dirname "$1")")/$(basename "$1")"
}

# apply_supervisor FILE: creates (or replaces) the supervisor described by FILE (PUT is an upsert, so re-runs work).
# Create it before applying a session that declares it: a declared supervisor must already exist.
apply_supervisor() {
  api PUT "/api/v1/supervisors/$(jq -r .id "$1")" "$(cat "$1")" >/dev/null
  echo "applied supervisor $(jq -r .id "$1") from $(basename "$(dirname "$1")")/$(basename "$1")"
}

# run_workflow DIR WORKFLOW EXPECT_STATUS EXPECT_TEXT [PAYLOAD_FILE]
#   Applies DIR/session.json, starts WORKFLOW (with PAYLOAD_FILE if given), waits for
#   a terminal status, prints the logs, and fails unless the status equals EXPECT_STATUS
#   and the logs contain EXPECT_TEXT.
run_workflow() {
  local dir=$1 wf=$2 want_status=$3 want_text=$4 payload=${5:-}
  local sid body eid status logs i
  sid=$(jq -r .sessionId "$dir/session.json")
  body='{}'
  if [[ -n "$payload" ]]; then
    body=$(jq --argjson p "$(cat "$payload")" '. + {payload: $p}' <<<"$body")
  fi

  echo "--> start $wf"
  echo "    curl -X POST $YUKTA_URL/api/v1/sessions/$sid/workflows/$wf/executions -H 'Content-Type: application/json' -d '$(jq -c . <<<"$body")'"
  eid=$(api POST "/api/v1/sessions/$sid/workflows/$wf/executions" "$body" | jq -r .data.executionId)

  status=""
  for ((i = 0; i < ${WAIT_SECONDS:-60}; i++)); do
    # The execution can 404 for a moment right after start; keep polling.
    status=$(api GET "/api/v1/executions/$eid" 2>/dev/null | jq -r .data.status || true)
    [[ $status =~ $TERMINAL_STATUSES ]] && break
    sleep 1
  done

  # The log stream closes itself once the execution is terminal; -m caps a stuck run.
  logs=$(curl -s -m 15 ${YUKTA_API_KEY:+-H "X-API-Key: $YUKTA_API_KEY"} "$YUKTA_URL/api/v1/executions/$eid/logs?sessionId=$sid" | sed -n 's/^data://p' || true)
  echo "    logs:"
  sed 's/^/      /' <<<"$logs"

  if [[ "$status" == "$want_status" ]] && grep -qF -- "$want_text" <<<"$logs"; then
    echo "    PASS $wf: status=$status, found '$want_text'"
  else
    EID=$eid skip_if_refused "$logs"
    echo "    FAIL $wf: status=$status (want $want_status), '$want_text' in logs: $(grep -qF -- "$want_text" <<<"$logs" && echo yes || echo no)"
    return 1
  fi
}

# require_tools CMD...: exit 3 (SKIP) when a command is missing on this machine.
require_tools() {
  local t
  for t in "$@"; do
    command -v "$t" >/dev/null || { echo "SKIP: '$t' is not installed"; exit 3; }
  done
}

# skip_if_refused LOGS: exit 3 (SKIP) when the server refuses what the run needs: the commands, or reading the
# temp folder (${sys.java.io.tmpdir}). Looks in the logs and in the task errors of the run in $EID.
skip_if_refused() {
  local all
  all="$1 $(api GET "/api/v1/executions/${EID:-none}" 2>/dev/null | jq -c '[.data.tasks[]?.metadata.error]' 2>/dev/null || true)"
  if grep -qE "is not in yukta.process.allowed-commands|Process execution is off" <<<"$all"; then
    echo "SKIP: the server does not allow a command this example runs ($(grep -oE "Command '[^']*' is not in" <<<"$all" | head -1 | sed "s/ is not in//"))."
    echo "      Start it with YUKTA_PROCESS_ALLOWED_COMMANDS naming it; examples/README.md lists what each example needs."
    exit 3
  fi
  if grep -qF "sys.java.io.tmpdir" <<<"$all"; then
    echo "SKIP: the server may not read its temp folder (start it with YUKTA_VARIABLES_ALLOWED=java.io.tmpdir)"
    exit 3
  fi
}

# skip_on_notice EXECUTION: exit 3 (SKIP) when a preflight node (notify-*) told the inbox that a tool is
# missing, and print what it said. The title and text are read from session.json in the example's folder (the script's directory).
skip_on_notice() {
  local n
  n=$(api GET "/api/v1/executions/$1" 2>/dev/null | jq -r '[.data.tasks[]? | select((.nodeId | startswith("notify-")) and .status == "SUCCESS") | .nodeId][0] // empty' || true)
  [[ -n "$n" ]] || return 0
  echo "SKIP: the preflight check '$n' found a missing tool; the run told the inbox:"
  jq -r --arg n "$n" '[.workflows[].nodes[] | select(.nodeId == $n)][0].config | "      \(.title): \(.text)"' session.json
  exit 3
}
