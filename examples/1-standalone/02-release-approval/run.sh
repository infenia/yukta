#!/usr/bin/env bash
# Use case: production release with a human approval gate, a smoke check and automatic rollback.
# This script installs release.sh (the stand-in for your real commands) and plays the approver:
# it waits for the pending approval, then sends the signal.
# A rule supervisor on the workflow refuses a KILL stop; the script proves it while a release waits.
# Needs a server that allows `sh` (yukta.process.allowed-commands=sh, or YUKTA_PROCESS_ALLOW_ANY=true).
set -euo pipefail
source "$(dirname "$0")/../../lib/common.sh"
cd "$(dirname "$0")"
require_server
for p in PROCESS_EXECUTOR WAIT_FOR_SIGNAL FILE_WRITE OUTCOME_TERMINAL; do require_plugin "$p"; done

SID=$(jq -r .sessionId session.json)
STATE=/tmp/yukta-examples/release-approval   # the paths in session.json point here
rm -rf "$STATE"; mkdir -p "$STATE"; : >"$STATE/notices.log"
cp release.sh "$STATE/release.sh"
echo "v1.4.0" >"$STATE/live"   # what runs in production before the release

# --- helpers (local to this example) -------------------------------------------------------
require_process() {  # SKIP (exit 3) when the server refuses to run commands
  local probe='{"sessionId":"example-uc-probe","name":"probe","description":"probe","initiator":"examples","projectPath":"/tmp","workflows":[{"workflowId":"p","description":"p","nodes":[{"nodeId":"t","type":"CONSTANT_SOURCE","config":{}},{"nodeId":"e","type":"PROCESS_EXECUTOR","config":{"command":["sh","-c","echo ok"]}},{"nodeId":"x","type":"CONSOLE_TERMINAL","config":{}}],"edges":[{"source":"t","target":"e"},{"source":"e","target":"x"}]}]}'
  local eid st i
  api POST /api/v1/sessions "$probe" >/dev/null
  eid=$(api POST /api/v1/sessions/example-uc-probe/workflows/p/executions '{}' | jq -r .data.executionId)
  for ((i = 0; i < 20; i++)); do
    st=$(api GET "/api/v1/executions/$eid" 2>/dev/null | jq -r .data.status || true)
    [[ $st =~ $TERMINAL_STATUSES ]] && break; sleep 1
  done
  api DELETE /api/v1/sessions/example-uc-probe >/dev/null 2>&1 || true
  if [[ $st != SUCCEEDED ]]; then
    echo "SKIP: the server does not run commands (set yukta.process.allowed-commands=sh or YUKTA_PROCESS_ALLOW_ANY=true)"
    exit 3
  fi
}
start_run() {  # VERSION -> EID
  EID=$(api POST "/api/v1/sessions/$SID/workflows/release/executions" "$(jq -n --arg v "$1" '{payload:{version:$v}}')" | jq -r .data.executionId)
}
wait_done() {  # [SECONDS] -> STATUS, LOGS
  local i
  for ((i = 0; i < ${1:-90}; i++)); do
    STATUS=$(api GET "/api/v1/executions/$EID" 2>/dev/null | jq -r .data.status || true)
    [[ $STATUS =~ $TERMINAL_STATUSES ]] && break
    sleep 1
  done
  LOGS=$(curl -s -m 15 ${YUKTA_API_KEY:+-H "X-API-Key: $YUKTA_API_KEY"} "$YUKTA_URL/api/v1/executions/$EID/logs?sessionId=$SID" | sed -n 's/^data://p' || true)
}
wait_approval() {  # NODE
  local i
  for ((i = 0; i < 40; i++)); do
    api GET "/api/v1/sessions/$SID/inputs?state=OPEN" | jq -e --arg e "$EID" --arg n "$1" '.data.items[] | select(.executionId == $e and .nodeId == $n)' >/dev/null && return 0
    sleep 1
  done
  echo "    FAIL: node $1 never started waiting"; exit 1
}
signal() {  # NODE NAME DECISION: answer the open input request of NODE
  local row
  row=$(api GET "/api/v1/sessions/$SID/inputs?state=OPEN" | jq -c --arg e "$EID" --arg n "$1" '[.data.items[] | select(.executionId == $e and .nodeId == $n)][0]')
  api POST "/api/v1/executions/$EID/inputs/$(jq -r .id <<<"$row")/answer" "$(jq -n --arg d "$3" --argjson v "$(jq .version <<<"$row")" '{decision: $d, expectedVersion: $v}')" >/dev/null
}
outcome_of() {  # NODE: the outcome the terminal NODE reported, empty when it was not reached
  api GET "/api/v1/executions/$EID" | jq -r --arg n "$1" '.data.tasks[] | select(.nodeId == $n and .metadata.reached == true) | .metadata.outcome'
}
node_ran() { api GET "/api/v1/executions/$EID" | jq -e --arg n "$1" '.data.tasks[] | select(.nodeId == $n and .status == "SUCCEEDED")' >/dev/null; }
# expect NAME TERMINAL OUTCOME LIVE_VERSION NOTICE_TEXT
expect() {
  local got live notice
  got=$(outcome_of "$2"); live=$(cat "$STATE/live"); notice=$(tail -n 1 "$STATE/notices.log")
  if [[ $STATUS == SUCCEEDED && $got == "$3" && $live == "$4" && ( -z "$5" || $notice == *"$5"* ) ]]; then
    echo "    PASS $1: $2 reached ($3), production runs $live"
  else
    echo "    FAIL $1: status=$STATUS, $2 outcome='$got' (want $3), production='$live' (want $4), last notice='$notice' (want '$5')"
    sed 's/^/      /' <<<"$LOGS"; exit 1
  fi
}

check() {  # NAME [!] COMMAND...: fail the example when the command's result is not what is expected
  local name=$1 neg=0; shift
  [[ $1 == "!" ]] && { neg=1; shift; }
  if "$@"; then (( neg == 0 )) || { echo "    FAIL $name: expected false: $*"; exit 1; }
  else (( neg == 1 )) || { echo "    FAIL $name: $*"; exit 1; }; fi
}
# --------------------------------------------------------------------------------------------

require_process
# The supervisor must exist before a session declares it. session.json stays a plain template; the declaration is added here.
apply_supervisor supervisor.json
jq '(.workflows[] | select(.workflowId == "release")).assignments = [{supervisor: "example-02-release-guard"}]' session.json >"$STATE/supervised.json"
apply_session "$STATE/supervised.json"

echo "--> happy path: build, test, staging, approve, deploy, smoke check"
start_run v1.5.0; wait_approval approve
check staging-before-approval node_ran staging
echo "--> supervisor: a KILL stop is refused, the release keeps waiting"
refusal=$(api POST "/api/v1/executions/$EID/stop?mode=KILL" 2>&1 >/dev/null || true)
[[ $refusal == *"HTTP 403"* && $refusal == *"use DRAIN or CANCEL"* ]] || { echo "    FAIL: KILL was not refused: '$refusal'"; exit 1; }
echo "    PASS kill-refused: ${refusal#*: }"
[[ $(cat "$STATE/live") == v1.4.0 ]] || { echo "    FAIL: production changed before approval"; exit 1; }
signal approve approve-release approve; wait_done
expect released released SUCCESS v1.5.0 "RELEASE LIVE"

echo "--> smoke check fails after deploy: automatic rollback to v1.5.0"
start_run v1.6.0-smoke-fails; wait_approval approve
signal approve approve-release approve; wait_done
check rollback-ran node_ran rollback
expect rolled-back not-released FAILED v1.5.0 "ROLLED BACK"

echo "--> build fails: blocked before staging, no approval is asked"
start_run v1.7.0-build-fails; wait_done
check no-approval ! node_ran approve
check no-staging ! node_ran staging
expect build-fails not-released FAILED v1.5.0 "RELEASE BLOCKED"

echo "--> tests fail: blocked before staging"
start_run v1.7.1-test-fails; wait_done
check no-approval ! node_ran approve
expect test-fails not-released FAILED v1.5.0 "RELEASE BLOCKED"

echo "--> approver rejects: nothing is deployed"
start_run v1.8.0; wait_approval approve
signal approve approve-release reject; wait_done
check no-deploy ! node_ran deploy
expect rejected rejected FAILED v1.5.0 ""

echo "--> nobody approves in time (window shortened to 2 s for the test)"
jq '(.workflows[] | select(.workflowId == "release")).nodes |= map(if .nodeId == "approve" then .config.timeoutSeconds = 2 else . end)' "$STATE/supervised.json" >"$STATE/fast.json"
api POST /api/v1/sessions "$(cat "$STATE/fast.json")" >/dev/null
start_run v1.9.0; wait_done
check no-deploy ! node_ran deploy
expect expired needs-owner ESCALATE v1.5.0 "APPROVAL EXPIRED"
api POST /api/v1/sessions "$(cat "$STATE/supervised.json")" >/dev/null
echo "PASS 02-release-approval"
