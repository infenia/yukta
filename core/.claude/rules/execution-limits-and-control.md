---
paths:
  - "src/**/service/control/**"
  - "src/**/model/control/**"
---

# Execution limits, idempotent starts, control audit, approval steps

Reference for the scheduler, `Idempotency-Key`, control commands, stop modes and signals. Moved from `core/CLAUDE.md`.

### Execution limits and idempotent starts
- `ExecutionScheduler` admits executions. By default there is no limit. Set
  `yukta.execution.max-concurrent` and/or `yukta.execution.max-concurrent-per-workflow` to limit;
  a start that does not fit waits (`yukta.execution.on-limit=QUEUE`, at most
  `yukta.execution.queue-capacity`, default 100, shown as status `QUEUED`; a start that waits longer
  than `yukta.execution.queue-timeout`, default off, ends `TIMED_OUT`) or is refused with HTTP 429
  (`REJECT`, or queue full). On shutdown nothing new is admitted, queued starts are refused, and
  running ones get `yukta.execution.shutdown-timeout` (default 30s) to finish.
- `yukta.execution.max-concurrent-per-session` (default none) caps one session. Within a priority a
  freed slot goes to the session with the fewest running executions (oldest first on a tie), so a
  busy session cannot starve the others. `yukta.execution.queue-capacity-per-workflow` (default none)
  caps how many starts of one workflow may wait, `queue-capacity-per-session` (default none) of one session. With `max-concurrent` 0 the scheduler logs a start-up warning. `yukta.execution.max-starts-per-minute` (default 0, off)
  counts new starts and restarts or resumes of finished runs alike; a restart of a live run hands its
  slot over (`ExecutionScheduler.transfer`) and takes no token. Refusals are counted in
  `yukta.executions.rejected{reason=shutdown|limit|queue_full|workflow_queue_full|session_queue_full|queue_timeout}`.
- `POST /sessions/{s}/workflows/{w}/executions` accepts an optional `Idempotency-Key` header: a repeat with the same key for
  the same session and workflow within `yukta.start.idempotency-ttl` (default 10m) returns the first
  execution id instead of starting another. A failed start is not remembered. The key is bound to the
  first request's payload: the same key with a different payload is 409 (`ConflictException`), also
  after a restart; a key longer than 255 characters is 400. With the PostgreSQL log
  (`yukta.session.store-type=postgres`) the keys are written to it (`IDEMPOTENCY_KEY`) and reloaded on startup,
  so a client retrying after a restart still gets the first execution; the window restarts at the
  reload. `yukta.start.idempotency-max-keys` (default 100000) caps the cache; a key evicted before its TTL lets a repeat start again.
- Concurrency keys: a workflow's optional `admission.concurrency {key, limit, overflow}` (`WorkflowAdmission`) allows at most `limit` runs at once per value of `key`, an expression over the start payload resolved by `AdmissionKeys` (`VariableResolver`; nothing resolved is `IllegalArgumentException`, HTTP 400). The claim (`ExecutionScheduler.KeyClaim`) is checked in `fits` under the scheduler lock and counted per (workflow, key) until the permit is released; a start held back only by its key waits or is refused as `overflow` says (`RejectReason.KEY_LIMIT`), not as `on-limit`. Starts (`WorkflowStarter`, set on the gateway by `setAdmissionKeys`), restarts, restarts from a node and resumes claim it (the latter three from the stored definition). `admission.throttle {key?, limit, periodMs}`: at most `limit` admissions per sliding period per key (`ThrottleWindows`, under the scheduler lock, swept every 1024 admissions); a throttled start always waits (never `on-limit`), and a `Schedulers.parallel()` timer re-runs `admitWaiting` when the first window that holds back a waiter opens (`wakeForThrottles`). The scheduler takes both as `Claims(concurrency, throttle)`. `admission.debounce {key?, periodMs}` (leading): `WorkflowStarter` asks `AdmissionKeys.joinOrOpen` before `assertCanAccept`; a start inside an open window returns that run's id and runs nothing; a start that opened a window and fails closes it (`close`). Windows are a Caffeine cache (per-entry expiry = period, at most 100000). Keyless throttle/debounce use the key `""` (whole workflow).
- Waiting starts are admitted by priority: a start payload key `yukta.priority` (number, higher
  first, default 0), then arrival order. `ExecutionScheduler.setLimits` changes the limits at run time; through the gateway
  (`changeLimits`) the change is recorded in the log under run id `scheduler` (the newest
  `retained-runs` of them are kept). On startup `ExecutionRecovery` re-applies the newest typed
  `LIMITS_CHANGED` event (`maxConcurrent`, `maxPerWorkflow` in its `nodeStatuses`; the audit text is not parsed, and logs
  from before it restore nothing), so the log wins over the configuration from then on.
- Concurrent starts of a workflow that is not prepared yet share one preparation (per definition
  content). A prepared workflow is cached only if its definition is still the stored one.
- A start asks the scheduler for its slot after the workflow is prepared and before the execution id
  is handed out (`WorkflowOrchestrator.execute(..., admission)`), so two starts racing for the last
  slot cannot both get an id: the loser gets HTTP 429 and no run is created.
- Restarting a finished run, restarting it from a node and resuming an aborted run take their slot
  before the new id is reported (`scheduler.acquire`, passed to `execute`/`rerun` as the admission),
  so two of them cannot both use the last slot: the loser gets HTTP 429. Restarting a run that is
  still going keeps the old behaviour, because the old run holds its slot until it ends.

### Control audit and stop mode
A command that a supervisor's review wants approved is parked (see `supervisors.md`): the call fails with `ControlAwaitingApprovalException` (REST `202`, `AWAITING_APPROVAL` and the request id), neither `CONTROL_APPLIED` nor `CONTROL_REJECTED` is written until the approval request ends; a drop is then `CONTROL_REJECTED` with the request id.
Every control command sent to a known run is recorded in the execution log as `CONTROL_APPLIED`
(status = command name) or `CONTROL_REJECTED` (status = `command: reason`). Commands for unknown
executions are not recorded. `POST /api/v1/sessions/{session}/workflows/{workflow}/executions/stop?mode=DRAIN|CANCEL|KILL`
selects how a run stops (default `DRAIN`). Restart-from-node after a server restart is not supported (the archive lives in
memory); use `ExecutionResumer` for aborted runs. A restart-from-node keeps the original start
payload in its archive and log entry.
`yukta.executions.running` and `yukta.executions.queued` gauges report the scheduler.
`PUT /api/v1/admin/drain` (admin keys; `DELETE` undoes, `GET` reports `{draining, running, queued, idle}`)
makes the scheduler refuse new starts (HTTP 429, `reason=draining`) while admitted and queued runs
and children of running parents carry on, so a server can be swapped once `idle` is true. It is an
operations switch: not reviewed by `ControlReviewer` and not in the execution log.
The first terminal that fails ends the run at once and cancels the other branches (they end
`CANCELLED`); a caller that cancels a run ends it `CANCELLED` too, and a second end of a run is ignored.
`yukta.tracker.queue.depth` gauges the state queue. Progress history keeps `yukta.streaming.status-history-max-per-run` (200) snapshots per run and `...-max-executions` (1000) runs, always the newest.
`yukta.tracker.max-sessions` (default 0, off) evicts the oldest session without a running run when
more are kept in memory.
A run that outlives the session execution timeout ends `TIMED_OUT` (`ExecutionTimeoutException`); a
node that times out keeps its own status. A failure to write the end of a run to the execution log
no longer keeps the run from ending.

A restart that fails (unknown run, limits full, output incomplete, one already in progress) fails
its command, so it is audited as `CONTROL_REJECTED` and not as applied.

Gateway commands for a live run (`ControlBusGateway`). REST: `POST /api/v1/executions/{id}/nodes/{node}/skip|retry|breakpoint` (`DELETE` clears), `/executions/{id}/priority`, `/scheduler/limits`; MCP: `control_node` `SKIP|UNSKIP|RETRY|BREAKPOINT_CLEAR` and `set_node_breakpoint`:
- `skipNode(execution, node, skip)`: a processor node passes elements through without calling the
  plugin from the next element on (the decision is taken as each element arrives; one already in the
  plugin finishes). Other node types are rejected. Unskip resumes normal processing.
- `addBreakpoint` / `clearBreakpoint`: hold a node before the first element whose `payload`,
  `payload.some.path` or `metadata.key` equals a given text (`SetBreakpointCommand`, so it is
  ordered and audited like any command).
- `retryNode(execution, node)`: re-runs a node that ended `FAILED` or `TIMED_OUT` with the output
  its parents recorded, plus everything behind it (restart-from-node with a check).
- `changeLimits(max, perWorkflow)`: the scheduler limits; logged, not in the run log (no run).
- `changePriority(execution, priority)`: moves a start that is `QUEUED`; recorded in the run log as
  `SetPriority(n)`, rejected if the run is not waiting.

### Approval steps and input requests
`AnswerInputCommand` and `EscalateInputCommand` are ordinary control commands (`ControlBusGateway.answerInput` / `escalateInput`); a raw `sendCommand` payload that carries `decision`, `executionId` or `requestId` is refused, so an answer cannot skip the reviewer and the audit. The signal API (`SignalNodeCommand`, `signal_node`, `/signal`, `/approvals`, `list_pending_approvals`) was removed in #1805; open requests are listed with `GET /api/v1/sessions/{s}/inputs` and `list_pending_inputs`.
`WAIT_FOR_SIGNAL` (internal-core) asks a HIGH risk `APPROVAL` request per message and holds it until it is answered (`signal`, `timeoutSeconds` default 3600, `onTimeout`,
`onReject`) and tags it with `signal.name/decision/data`; the engine timeout for the node is the wait
plus 30 s. An answer is recorded in the run's checkpoint store as a message of the
pseudo node `signal:<node>` (payload `{messageId, name, decision, data}`, a timeout is not recorded), so a resumed run
reuses it for the same message id instead of waiting again; that needs the PostgreSQL store and a message that
was replayed from a finished parent.

### Input requests on the control bus
- **Broker**: `InputBroker` holds every request (in memory, `InMemoryInputRequestStore`; lost on restart), publishes `InputRequested`, `InputEscalated`, `InputAnswered`, `InputExpired`, `InputCancelled` on `ExecutionEventFeed` and writes one `INPUT` execution log entry per change (`input-requests.md`).
- **Commands**: `AnswerInputCommand(executionId, requestId, expectedVersion, decision, text, data, rationale, confidence)` and `EscalateInputCommand(executionId, requestId, reason, advice)`, handled by `AnswerInputCommandProcessor` and `EscalateInputCommandProcessor` behind `InputCommandGuard` (leader, 404, run match 409, authoriser, `AnswerShape`). Logged as `CONTROL_APPLIED`/`CONTROL_REJECTED` with the actor like every command.
- **Authoriser**: `DefaultAnswerAuthorizer` (replaceable `AnswerAuthorizer` bean) checks `audience`, `tier`, `risk` (answers only), `scope`, `separation`; `ActorResolver` types the actor by `ControlActor.KIND_KEY`. `HIGH` is human-only; a supervisor needs `canAnswer` and `maxRisk` from its profile (`SupervisorCapabilities`). Denials are HTTP 403 and `yukta.input.denied{rule}`.
- **Who answers**: people and external agents over the gateway (REST, MCP and CLI in phase 5a, the UI Inputs panel in 5b); rule and model supervisors through `SupervisorHost` (`supervisors.md`). `WAIT_FOR_SIGNAL` and `requireApproval` requests are `HIGH`, so still answered by people only.
- **Settings and metrics**: `yukta.input.*` (`default-ttl` 1h, `max-ttl` 24h, `max-open-per-execution` 5, `max-open-per-session` 50, `memory-max`, `sweep-interval` 1s, `redact-keys`); `yukta.input.requests{kind,risk,outcome}`, `yukta.input.wait{tier}`, `yukta.input.open`, `yukta.input.denied{rule}`; the model plane counts its input outcomes in `yukta.plugin.events{plugin=model_control_plane}`. Product docs: `docs/concepts/who-decides.mdx`.
