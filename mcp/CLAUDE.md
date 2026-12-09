# MCP Module CLAUDE.md

## Overview
MCP server implementation and tool providers. Mirrors the functionality of the `web` REST
controllers as an agent-friendly MCP tool surface backed directly by `core` services
(no dependency on `:web`).

## Build & Development Commands
```bash
# Run MCP tests
yk gradle :mcp:test
```

## Tools (`AppMcpTools`)
- **Sessions**: `list_sessions`, `get_session_details`, `create_session`,
  `get_session_creation_instructions`
- **Workflows**: `get_workflow_details`, `start_workflow`, `get_execution_status`
  (WorkflowProgress snapshot), `list_executions`, `get_execution_logs`
  (real logs from `PluginLogStore`, regex filter + tail)
- **Reading runs cheaply** (`DiagnosisProvider` over core `service/diagnosis`): `get_failure_digest`
  (about 4 KB: failed nodes, recognised failures, next reads) and `search_logs` (grep with COUNT,
  NODES or LINES mode, budgets and a cursor). The server `instructions`
  (`spring.ai.mcp.server.instructions` in `boot` `application.yaml`) and the `debug-workflow` prompt
  send agents to these first; keep tool descriptions consistent with that order.
- **Control**: `control_workflow` (PAUSE/RESUME/STOP/STOP_ALL/RESTART/RESTART_FROM_NODE),
  `control_node` (PAUSE/RESUME/STOP/STEP/STEP_ENABLE/STEP_DISABLE)
- **Input requests** (`InputProvider`): `list_pending_inputs` (VIEWER; bounded: 50 entries, texts cut to 2000 characters), `answer_input` and `escalate_input` (OPERATOR; `sessionId` is required like every execution-scoped tool). Tool descriptions say that prompts and context are untrusted.
- **Notifications** (`NotificationProvider`): `list_notifications` (VIEWER; the caller's inbox, at most 50, bodies cut to 1000 characters) and `mark_notifications_read` (VIEWER; ids, or `all`). Both filter through `Recipients` (a session-limited key needs no `sessionId`: the filter does the scoping) and return wrapper records; titles and bodies are untrusted. An action carries the `executionId` and `requestId` for `answer_input`.
- **Agent conversations** (`ConversationTools` over `ConversationProvider`, only while `yukta.agents.enabled`): `list_agent_conversations`, `get_agent_conversation`, and `send_agent_message` (OPERATOR; `interrupt_agent`, `end_agent_conversation`, `read_agent_screen` and `send_agent_keys` are deferred, see `DEFERRED(agent-control)`). Every tool names the `sessionId` (a foreign session is "not found"); messages go through `SupervisedControl` like REST; agent text passes `LogSanitizer` line by line; a refusal is a tool error `<CODE>: <message>`. Tool descriptions say that agent text is untrusted.
- **Plugins**: `list_plugins`, `get_plugin_details`, `list_ai_backends`, `get_plugin_creation_guide`
- **Monitoring**: `get_control_bus_status`, `get_metrics_snapshot` (sampled meters plus per-scope run aggregates from `MetricsProvider`)

## Key Files
- `src/main/java/com/infenia/yukta/mcp/AppMcpTools.java`: `@McpTool` facade.
- `src/main/java/com/infenia/yukta/mcp/AppMcpPrompts.java`: `@McpPrompt` templates.
- `src/main/java/com/infenia/yukta/mcp/AppMcpResources.java`: `@McpResource` providers.
- `src/main/java/com/infenia/yukta/mcp/provider/`: Backing implementations (workflow
  execution/control, logs, sessions, plugins, system health) delegating to core services
  (`ControlBusGateway`, `WorkflowService`, `SessionService`, `PluginRegistry`,
  `PluginLogStore`).
- `src/main/java/com/infenia/yukta/mcp/dto/`: MCP-owned response records (plain records,
  no swagger annotations). `WorkflowDefinition` is the one core record
  returned directly; runs are `ExecutionStatus` and `ExecutionSummary`.
- `../docs/contributing/modules/mcp.mdx` (module guide); open risks, bugs and review findings: GitHub issues labelled `mcp` (`gh issue list -l mcp`; risks also carry `risk`).

## Conventions & Gotchas
- Tool params use `@McpToolParam(required, description)`; `@McpArg` is only for
  `@McpPrompt` arguments.
- The server runs `type: ASYNC` + `protocol: STATELESS` (configured in
  `boot/src/main/resources/application*.yaml`). Tools return `Mono`; blocking core calls
  are wrapped in `Mono.fromCallable(...).subscribeOn(Schedulers.boundedElastic())`.
- **List-shaped tools MUST return `Mono<WrapperRecord>`** (e.g. `SessionList`,
  `WorkflowHistory`, `PluginList`), never `Flux<T>` or bare `Mono<List<T>>`: the async MCP
  tool callback truncates a `Flux` result to its first element (`fluxResult.next()`), and
  `generateOutputSchema = true` on a `Mono<List<T>>` return type crashes server startup
  (Spring AI 2.0.0 passes null to `ClassUtils.isPrimitiveOrWrapper` for parameterized
  types).
- **A null in a tool result fails the call** ("output validation failed") unless the schema allows it:
  the server validates the result map against the generated output schema, which types a field as a
  plain `string`. Every `dto/` record carries `@JsonInclude(JsonInclude.Include.NON_NULL)` (a null is
  left out) and every component that can be null is `@Nullable` (so it is not `required`). A core
  record shared with the REST API uses `@Schema(nullable = true) @Nullable` instead, which keeps the
  REST JSON as it is. `ToolOutputSchemaTest` checks every `@Nullable` component of every tool result.
- **A new or changed tool needs its row in `docs/reference/mcp-tools.mdx`** (name and role, as in
  `McpToolAccess`); `ToolTextDriftTest` fails otherwise, and also when a control action enum gains a
  value its parameter description does not name.
- **A tool's input or output schema is snapshotted in `mcp/tools.json`** (`ToolSnapshotTest`); refresh it
  with `yk gradle :mcp:test --tests "*ToolSnapshotTest" -Pyukta.mcp.update=true`. CI lets only additions through
  (`contract-compat.yml`).
- Errors surface as `Mono.error(new IllegalArgumentException(...))` with agent-actionable
  messages; every tool wraps its call in `Refusals.named`, which puts the REST error code in front
  (`ErrorCodes`), and the framework converts them to `isError` tool results.
- Every executionId-scoped tool verifies session ownership via
  `ControlBusGateway.getProgress(sessionId, executionId)` (`ExecutionOwnership`; survives the
  tracker's index TTL); a missing execution and a foreign session yield
  the identical "Execution not found" error (mirrors `WorkflowController.executeControlSignal`).

## Tech Stack
- **Spring AI MCP Server** (WebFlux, Spring AI 2.0)

## Imports
@.claude/rules/coding-standards.md
@.claude/rules/git-workflow.md

## Testing speed
Follow the tiered "Test Execution Policy (speed)" in the root `CLAUDE.md`: run `--tests` for the classes you changed first; full `:mcp:test` only when many files changed.
