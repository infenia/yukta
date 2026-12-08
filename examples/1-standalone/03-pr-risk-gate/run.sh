#!/usr/bin/env bash
# Use case: score a pull request with fixed rules, auto-merge or auto-block clear cases, ask a human
# reviewer for borderline ones, and make sure no secret reaches the notification.
# A rule supervisor attached to the reviewer step adds advice to every request that reaches it.
# This script plays the reviewer: it waits for the pending approval, then sends the signal.
set -euo pipefail
source "$(dirname "$0")/../../lib/common.sh"
cd "$(dirname "$0")"
require_server
for p in VALIDATE WAIT_FOR_SIGNAL CONTENT_FILTER FILE_WRITE; do require_plugin "$p"; done

SID=$(jq -r .sessionId session.json)
OUT=/tmp/yukta-examples/pr-risk-gate
rm -rf "$OUT"; mkdir -p "$OUT"
SUPERVISED="$OUT/supervised.json"

# --- helpers (local to this example) -------------------------------------------------------
# start_run PAYLOAD_FILE -> EID
start_run() {
  EID=$(api POST "/api/v1/sessions/$SID/workflows/pr/executions" "$(jq -n --slurpfile p "$1" '{payload:$p[0]}')" | jq -r .data.executionId)
}
# wait_done [SECONDS] -> STATUS, LOGS
wait_done() {
  local i
  for ((i = 0; i < ${1:-60}; i++)); do
    STATUS=$(api GET "/api/v1/executions/$EID" 2>/dev/null | jq -r .data.status || true)
    [[ $STATUS =~ $TERMINAL_STATUSES ]] && break
    sleep 1
  done
  LOGS=$(curl -s -m 15 ${YUKTA_API_KEY:+-H "X-API-Key: $YUKTA_API_KEY"} "$YUKTA_URL/api/v1/executions/$EID/logs?sessionId=$SID" | sed -n 's/^data://p' || true)
}
# wait_approval NODE: poll the pending approvals until NODE of this run is waiting
wait_approval() {
  local i
  for ((i = 0; i < 30; i++)); do
    api GET "/api/v1/sessions/$SID/inputs?state=OPEN,ESCALATED" | jq -e --arg e "$EID" --arg n "$1" '.data.items[] | select(.executionId == $e and .nodeId == $n)' >/dev/null && return 0
    sleep 1
  done
  echo "    FAIL: node $1 never started waiting"; exit 1
}
signal() {  # NODE NAME DECISION: answer the open input request of NODE
  local row
  row=$(api GET "/api/v1/sessions/$SID/inputs?state=OPEN,ESCALATED" | jq -c --arg e "$EID" --arg n "$1" '[.data.items[] | select(.executionId == $e and .nodeId == $n)][0]')
  api POST "/api/v1/executions/$EID/inputs/$(jq -r .id <<<"$row")/answer" "$(jq -n --arg d "$3" --argjson v "$(jq .version <<<"$row")" '{decision: $d, expectedVersion: $v}')" >/dev/null
}
# expect NAME TEXT...  (status must be SUCCEEDED and every TEXT must be in the logs)
expect() {
  local name=$1 t ok=1; shift
  [[ $STATUS == SUCCEEDED ]] || ok=0
  for t in "$@"; do grep -qF -- "$t" <<<"$LOGS" || { ok=0; echo "    missing in logs: $t"; }; done
  if (( ok )); then echo "    PASS $name: status=$STATUS"; else echo "    FAIL $name: status=$STATUS"; sed 's/^/      /' <<<"$LOGS"; exit 1; fi
}
# node_reached NODE: true when the terminal NODE received a message in this run
node_reached() { api GET "/api/v1/executions/$EID" | jq -e --arg n "$1" '.data.tasks[] | select(.nodeId == $n and .metadata.reached == true)' >/dev/null; }
# --------------------------------------------------------------------------------------------

# The supervisor must exist before a session declares it. session.json stays a plain template; the declaration is added here.
apply_supervisor supervisor.json
jq '(.workflows[] | select(.workflowId == "pr")).assignments = [{supervisor: "example-03-reviewer-advice", nodes: ["reviewer"]}]' session.json >"$SUPERVISED"
apply_session "$SUPERVISED"

echo "--> low risk (score 100): no human involved"
start_run low-risk.json; wait_done
expect auto-merge "decision=MERGED" "decidedBy=rules" "PR PR-1001: MERGED by rules"

echo "--> high risk (score 0)"
start_run high-risk.json; wait_done
expect auto-block "decision=BLOCKED" "decidedBy=rules" "PR PR-1002: BLOCKED by rules"

echo "--> invalid PR metadata is set aside before scoring"
start_run invalid.json; wait_done
expect invalid "decision=NEEDS_INFO" "PR PR-1004: NEEDS_INFO by validator"
grep -qF "score=" <<<"$LOGS" && { echo "    FAIL invalid: it was scored"; exit 1; }

echo "--> an empty payload is set aside as well, not failed (it has no prId to copy)"
start_run empty.json; wait_done
expect empty "decision=NEEDS_INFO" "PR unknown: NEEDS_INFO by validator"

echo "--> borderline (score 60): reviewer approves"
start_run borderline.json; wait_approval reviewer
advice=$(api GET "/api/v1/sessions/$SID/inputs?state=ESCALATED" | jq -r --arg e "$EID" '[.data.items[] | select(.executionId == $e and .nodeId == "reviewer")][0].advice // ""')
[[ $advice == *"migrations/"* ]] || { echo "    FAIL supervisor: no advice on the reviewer's request (got '$advice')"; exit 1; }
echo "    PASS supervisor advice: $advice"
signal reviewer reviewer approve; wait_done
expect human-approve "PR PR-1003: MERGED by reviewer"

echo "--> borderline: reviewer declines (a decision other than reject, so the flow goes on)"
start_run borderline.json; wait_approval reviewer
signal reviewer reviewer decline; wait_done
expect human-decline "PR PR-1003: BLOCKED by reviewer"

echo "--> borderline: reviewer rejects (pulls the case: run stops, nothing is sent)"
before=$(wc -l <"$OUT/outbox.log")
start_run borderline.json; wait_approval reviewer
signal reviewer reviewer reject; wait_done
expect reject
node_reached rejected-stop || { echo "    FAIL reject: rejected-stop not reached"; exit 1; }
[[ $(wc -l <"$OUT/outbox.log") == "$before" ]] || { echo "    FAIL reject: a notification was sent"; exit 1; }

echo "--> borderline: nobody answers (wait shortened to 2 s for the test)"
jq '(.workflows[] | select(.workflowId == "pr")).nodes |= map(if .nodeId == "reviewer" then .config.timeoutSeconds = 2 else . end)' "$SUPERVISED" >"$OUT/fast.json"
api POST /api/v1/sessions "$(cat "$OUT/fast.json")" >/dev/null
start_run borderline.json; wait_done
expect timeout "PR PR-1003: ESCALATED by timeout"
api POST /api/v1/sessions "$(cat "$SUPERVISED")" >/dev/null

echo "--> the notification outbox holds decisions and no secrets"
for want in "PR-1001: MERGED" "PR-1002: BLOCKED" "PR-1003: MERGED by reviewer" "PR-1003: BLOCKED by reviewer" "ESCALATED"; do
  grep -qF -- "$want" "$OUT/outbox.log" || { echo "    FAIL outbox lacks: $want"; exit 1; }
done
if grep -qE 'ghp_|AKIA' "$OUT/outbox.log"; then echo "    FAIL: a secret in outbox"; exit 1; fi
echo "    PASS outbox: $(wc -l <"$OUT/outbox.log") notifications, no secrets"
echo "PASS 03-pr-risk-gate"
