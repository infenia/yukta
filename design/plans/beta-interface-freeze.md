# Interface freeze before beta: review findings and change plan

- **ADR:** [0014 Interface compatibility policy](../decisions/0014-interface-compatibility.md)
- **Date:** 2026-11-30 (review of `main` as of that day)

## Context
The next alpha is the last release in which Yukta's interfaces can change incompatibly. Three read-only reviews covered:
- the client surfaces: REST, SSE, MCP, the CLI and the workflow JSON;
- the plugin SPI: `plugin-api`, `messaging` and the community wire v1;
- the supervisor and decision-maker surfaces: the engines, rules, the control bus, AI backends and input requests.

Key claims were checked against the code:
- No `@JsonTypeInfo` anywhere in plugin-api.
- `contract.mdx` documents `"op":"run.pause"`, which the server does not accept.
- The engine review timeout is hard-coded to 10s while the server enforces 5s.
- `EngineBackedSupervisor` drops `Notify` with `default -> Mono.empty()`.
- `CommandRun` merges plugin metadata without a filter.
- `fail-on-unknown-properties: true`.
- MCP `start_workflow` always sends an empty payload.
- `WorkflowDefinition` has no `schemaVersion`.

The goal is one coherent, versioned, documented contract per surface, frozen at beta. After that, changes are additive only.

**Decisions (Arun, 2026-11-30):**
- **Java SPI:** split it into a small frozen `plugin-spi` and a `plugin-support` module with no compatibility promise.
- **REST:** hard switch to `/api/v1`, with no alias.
- **Statuses:** rename to past tense: SUCCEEDED / FAILED / TIMED_OUT / CANCELLED, with a data migration.
- **Rules:** keep SpEL, as a documented and enforced subset.

## Guiding rules for every change
- Every frozen contract carries a version and has a JSON Schema or OpenAPI document that is tested against the real wire (the docs must match the code; see S1).
- Every type that will grow is safe to extend:
  - Records that third parties build are created through builders or factories.
  - Sealed or enum types read by external code say "always have a default branch".
  - Wire schemas allow `x-` extensions and declare a minimum version.
- One vocabulary per concept (status, command name, principal, outcome, cursor, timestamp) on every surface.
- Before the freeze, remove anything deprecated, unimplemented or overlapping. Do not carry it into beta.

---

## Workstream E: built-in compatibility, so future changes don't break clients (lands first; C, P and S build on it)
After beta, changing an interface means adding a new version next to the old one, running both for a published deprecation window, then removing the old one. E puts that machinery and policy in place once, for every surface.

| # | Change | Key files |
|---|---|---|
| E1 | **Compatibility policy (ADR).** <br>• Versioning: SemVer for the product. Each contract (REST, agent API, MCP tools, plugin wire, Java SPI, supervisor wire, workflow JSON, CLI) has its own major version. <br>• Additive changes stay in the current major: new optional fields, endpoints, enum values, tools. <br>• Breaking changes need a new major served next to the old one. <br>• The ADR lists what counts as breaking: removing or renaming a field, path, tool or enum value; changing a type; making a field required; changing defaults or meaning. <br>• Deprecation window: at least 2 minor releases or 6 months, whichever is longer. A removal happens only in a major release. <br>• Clients are tolerant readers: they ignore unknown fields and map unknown enum values to `UNKNOWN`. | `design/decisions/00NN-compatibility-policy.md`, `docs/reference/compatibility.mdx` |
| E2 | **Serve several REST versions side by side.** <br>• Controllers are packaged per version: `web/.../api/v1/...`. A later `v2` package adds only the endpoints that changed and delegates to the same services. <br>• Each version has its own DTOs. A mapper per version converts the core model to that version's DTO, so a change in core never shows on the wire unless a mapper changes (this builds on C5). <br>• Shared, version-independent concerns sit in one place: the problem writer, pagination, auth filters (path patterns `/api/v*/**`). <br>• Each version has its own OpenAPI group (`springdoc` `GroupedOpenApi` per version) and its own snapshot `ui/openapi.v1.json`. | `web/.../config/OpenApiConfig`, `OpenApiSnapshotTest`, `ApiKeyFilter` |
| E3 | **Deprecation signals clients can see.** <br>• A `@Deprecated(since, sunset, replacement)` marker annotation on a controller or method. <br>• One `WebFilter` adds the `Deprecation` (RFC 9745), `Sunset` (RFC 8594) and `Link: <replacement>; rel="successor-version"` headers. The same data is marked `deprecated: true` in OpenAPI. <br>• MCP: deprecated tools carry `[deprecated: use X]` in their description plus `_meta.deprecated`, and stay registered until removed. <br>• The CLI prints a warning when it sees `Deprecation`. <br>• Use of each deprecated endpoint is counted (Micrometer counter `yukta.api.deprecated{route}`), so removal is driven by data. | new `web/.../filter/DeprecationFilter.java`, the MCP tool registration, `cli/internal/client` |
| E4 | **CI gate for breaking changes.** <br>• The committed OpenAPI snapshot per version is the baseline. CI runs `oasdiff breaking` (single binary, in a GitHub Action) between the main snapshot and the PR's. <br>• Any breaking change to a frozen version fails, unless the PR carries the `api:breaking-approved` label and adds a new version instead. <br>• The same check applies to the JSON Schemas (plugin wire v1, supervisor v1, workflow definition v1): a schema diff test that allows only additions. <br>• MCP: snapshot the tool list and input and output schemas (extend `ToolOutputSchemaTest`), additive-only. | `.github/workflows/*`, `boot/src/test/.../OpenApiSnapshotTest`, new `SchemaCompatibilityTest` |
| E5 | **Stored definitions migrate forward.** <br>• Workflow definitions, supervisor definitions and `RuleSet` carry `schemaVersion`. <br>• One `DefinitionUpgrader` chain (v1→v2→…, pure functions on JSON trees) runs on read and on import, so old exports and stored rows keep loading. <br>• Writes always use the current version. <br>• The API accepts any version it supports and refuses unknown future versions with a clear problem `code`. | new `core/.../model/migration/DefinitionUpgrader.java`, `WorkflowDefinition`, `RuleSet` |
| E6 | **Plugin and supervisor wire: negotiate a version and adapt old ones.** <br>• The server reads each plugin's `apiVersion` (`yukta/plugin/v1`, later `v2`) and `requires` (P2). <br>• It keeps one adapter per supported major that translates that wire format to and from the internal model. Old plugins keep running unchanged until their major is removed under the policy. <br>• Supervisor engines do the same with `contractVersion()` and the `SupervisorContract.VERSION` header. <br>• The server publishes the majors it supports in `/api/v1/meta`. | `plugins/external/.../CommandRun.java`, `SupervisorContract`, `PluginRegistry` |
| E7 | **Java SPI stays binary-compatible and is checked.** <br>• `plugin-spi` uses the japicmp Gradle plugin against the last released jar, and fails on binary or source breaks. <br>• New interface methods must be `default`. <br>• Records that third parties build are created only through builders. <br>• `@since` on every public type. Deprecated members use `@Deprecated(since, forRemoval=true)` and are removed only in a major. | `build-logic` (new convention `spi-compat`), `plugin-spi/build.gradle.kts` |
| E8 | **Capability discovery instead of version checks.** <br>• `GET /api/v1/meta` returns `features[]`, for example `executions.cursor`, `inputs.votes`, `supervisor.outcomes`. <br>• MCP `whoami` and the agent API return the same list. <br>• The CLI and UI enable optional behaviour by feature flag, not by comparing versions. New behaviour ships behind a feature name. | `EditionInfo`, `/api/v1/meta` (C1) |
| E9 | **Data and events evolve safely too.** <br>• SSE and event payloads carry `"v":1`, and new event types are additive. The tolerant-reader rule (E1) covers unknown `event:` names. <br>• DB migrations follow expand/contract: add the new column or value, write both, migrate, then drop in a later release. The status rename (C10) follows this. | `EventsController`, Flyway migrations |
| E10 | **Changelog per contract.** <br>• `docs/reference/changelog/api.mdx`, plus one each for plugin wire, SPI and supervisor contract, listing additions, deprecations (with sunset dates) and removals. <br>• A PR template checkbox, "contract change? changelog entry added". | `docs/reference/changelog/`, `.github/pull_request_template.md` |

---

## Workstream C: client surfaces (REST, SSE, MCP, CLI, workflow JSON)
| # | Change | Key files |
|---|---|---|
| C1 | Move all routes to `/api/v1`, a hard switch; `/api/agent/v1` stays as it is. Add a public `GET /api/v1/meta` returning `{serverVersion, apiVersion, minClientVersion, features}` (drawing on `EditionInfo` and buildInfo). The CLI calls it and warns or stops on a mismatch. | `web/.../controller/*`, `ApiKeyFilter`, `core/.../edition/EditionInfo.java`, `cli/internal/client/client.go`, `cli/internal/commands/root.go` |
| C2 | Errors become RFC 9457 `application/problem+json` with a stable `code` and `errors[{field,message}]`. One writer serves both the filters (`ApiKeyFilter`, `AgentCredentialFilter`, `HostOriginFilter`) and `GlobalExceptionHandler`. `ApiResponse` is used only for success, or dropped. MCP errors use the same `code`, building on the prefixes in `Refusals.java`. | `web/.../model/api/ApiResponse.java`, `GlobalExceptionHandler.java`, the filters, `cli/internal/client/client.go:185` |
| C3 | One pagination style: `?limit=&cursor=` with the response `{items, nextCursor}` and an opaque cursor. Replace offset/page/size/`after` and the `X-Next-Cursor`/`X-Total-Count` headers, in REST and MCP. | `controller/Pagination.java` (extend it, don't duplicate it), `ExecutionSearchController`, `NotificationsController`, `ConversationsController` |
| C4 | Clean up the path layout: `POST /api/v1/sessions/{s}/workflows/{w}/executions` to start, `/api/v1/executions/{e}/…` for everything about one run, and no verb or flag paths (drain, read and step become resources). Move the node command under the session or execution path. Rename the MCP tools `get_workflow_status` → `get_execution_status` and `get_workflow_history` → `list_executions`. | `WorkflowController`, `ExecutionControlController`, `ControlBusController`, the `mcp` providers |
| C5 | Owned response DTOs in `web`/`mcp` for the core types clients see today: `WorkflowDefinition`, `WorkflowProgress`, `WorkflowExecutionSummary`, `InputRequest` (merge it with `InputRequestView`), the `RunAnalytics.*` types and `ReplayDecision`. Replace the raw `Map` responses (drain, limits, rollback, note, `NodeCommandResponse`) with records. | `web/.../model/api/`, `mcp/.../provider/` |
| C6 | Event streams: a fixed list of event-type names (not `getSimpleName()`) sent as the SSE `event:`, server sequence IDs with `Last-Event-ID` resume on every stream (the pattern is already in `ConversationsController`), a documented final `end` event, and `status` typed as an enum. | `EventsController.java:89`, `SseStreams.java`, `ExecutionController.java:196` |
| C7 | The workflow definition JSON gets `schemaVersion: 1`, display fields under `ui{}`, `workflows` as a list (no ID repeated as a map key), and the `supervisors`/`assignments` naming resolved. Optional `type@version` is reserved. | `core/.../model/workflow/WorkflowDefinition.java`, `ConfigRequest.java` |
| C8 | Request handling: request envelopes accept unknown fields, while workflow `config` stays strict. Accept `If-Match`/ETag on session and supervisor writes, add `PUT /sessions/{s}/workflows/{w}`, and accept `Idempotency-Key` on every POST that creates or acts. | `boot/.../application.yaml:50`, `SessionConfigController`, the supervisor controller |
| C9 | Smaller fixes: session ID regex `^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$` with reserved words (`summaries`, `validate`); one `ControlResult{executionId, state: APPLIED or AWAITING_APPROVAL, approvalRequestId?}` for every control command; ISO timestamps everywhere (metrics, or name those fields `*EpochMs`); MCP `start_workflow` gains `payload` and `waitSeconds` and the same dedupe rule as REST. | `core/.../validation/SessionId.java`, `WorkflowExecutionProvider.java:126`, `RunAnalytics.java` |
| C10 | Rename statuses to SUCCEEDED / FAILED / TIMED_OUT / CANCELLED. `TaskStatus` becomes a public `RunStatus` in plugin-spi, typed everywhere. Split `ControlState` into run and node states. A Flyway migration rewrites the stored values. The UI, CLI, docs and MCP enum change together. | `TaskStatus`, the persistence migrations, `ui/src/types`, `cli` |

## Workstream P: plugins (wire v1 and the Java SPI)
| # | Change | Key files |
|---|---|---|
| P1 | Wire output gains an error result: `{"error":{"message","code","retryable"}}`, plus reserved exit codes (2 = invalid input, never retried; 75 = try again). A fatal error maps to a non-retryable exception. | `plugin-api/src/main/resources/schema/plugin/v1/message-out.schema.json`, `plugins/external/.../CommandRun.java:163` |
| P2 | Room to grow in the wire schemas: the manifest gains `requires: "1.N"`; `^x-` patternProperties are allowed; the output names `progress`, `input` and `contentType` are reserved now. | `manifest.schema.json`, `message-out.schema.json` |
| P3 | `yukta.*` metadata keys are rejected in the schema (`propertyNames`) and dropped in `CommandRun.java:204`. | `CommandRun.java` |
| P4 | Binary payloads use `{"$binary","contentType"}`, and the claim-check `{"$ref"}` form is reserved. Input gains `context{executionId,nodeId,workflowId,attempt,deadline}`. | the `message-in`/`out` schemas |
| P5 | Split the module: **`plugin-spi`**, frozen, depending only on Reactor and jspecify, and **`plugin-support`**, with no compatibility promise. Move into core: `EngineBackedSupervisor`, `ResultCollector`, `NodeCheckpointStore`, `RunBudgets`, the SpEL and egress helpers, and the gateway constants. Remove Spring from `messaging` (its auto-config moves to core). Use one `@Nullable` (jspecify) and Jackson 3 only (fix `Audience.java`). Add an ArchUnit rule that keeps the SPI free of Spring, Jackson and core. | `plugin-api/build.gradle.kts`, `messaging/build.gradle.kts`, `architecture/` |
| P6 | Typed execution context: a `NodeContext` record (`executionId, nodeId, sessionId, workflowId, tenant, attempt, deadline, heartbeat(), log()`) read with `NodeContext.current()`. The raw Reactor context keys become private to core. This replaces `ctx.getOrDefault("nodeId","unknown")` in the plugins. | `WaitForSignalProcessor`, `LoopStreamProcessor`, `McpToolCallPlugin`, `PluginGuard` |
| P7 | Typed errors: `PluginException(code, retryable)` and `NonRetryableException`. `retryOn`/`noRetryOn` match on `code` instead of class names. | `core/.../model/workflow/NodePolicy.java:198-223` |
| P8 | A processor declares its stream mode, `streamMode()` = PER_MESSAGE or STREAM, and the engine refuses a policy that doesn't match it. | `ProcessorNodeAssemblerStrategy.java:141,256` |
| P9 | Clean up `Plugin`: remove the three `forRemoval` methods, merge the overload pairs into the config-taking versions, make `forNode` covariant, type `onControlSignal` or drop it, have `Plugin extends AutoCloseable` closed by the registry, and declare the SPI version with `@PluginApiVersion` instead of a default method that always passes. | `Plugin`, `PluginRegistry.java:142` |
| P10 | `Message` becomes `sealed permits DefaultMessage`, and the engine withers move to a core `EngineMessages`. Drop the reserved fields that are not used (`formatIndicator`, and check `replyTo`, `origDest` and `priority`). Hide the canonical constructor. | `Message.java:96,291,327` |
| P11 | Config and records: a `NodeConfig` accessor instead of raw `Map` (with typed `secret()` replacing the `decrypted:` prefix), and a `Secret` type with a redacted `toString`. Builders become the documented way to create `PluginDescriptor`, `ConfigField`, `UiDesign` and `InputRequestSpec`. Add the `ConfigField` fields you can foresee (label, min, max, pattern, group, showIf, placeholder). Add the `ConfigField.Type` values you can foresee (JSON, DURATION, CODE, FILE), keep the manifest enum in step, and add a "default branch" note to each enum that will grow. Make the context-taking `SecretProvider.getSecret` the abstract one. | `plugin-api/.../ConfigField.java` and others |

## Workstream S: supervisors and decision makers
| # | Change | Key files |
|---|---|---|
| S1 | A real wire contract: `schema/supervisor/v1/{signal,directive}.schema.json`, an explicit `type` discriminator on `ExecutionEvent` and `Signal`, and a test that checks the server's output and `contract.mdx` against the schemas. | `docs/reference/supervisors/contract.mdx`, `AgentApiController.java:98,121`, `DirectiveJson.java` |
| S2 | One external name per command (the dotted ops, `run.pause`) everywhere: `SupervisorContract`, `SupervisorResultMapper`, `allowedCommands`, `RuleSet.Deny`, the audit and MCP. | `plugin-api/.../control/SupervisorContract.java`, `SupervisorResultMapper.java` |
| S3 | The contract promises only what the server does: implement or drop `node.retry`, `notify`, `run.start`, `server.drain`, `agent.*`, `node.stepMode` and `run.resumeHeld`, and add their cases to `SupervisorResultMapper.build`. | `SupervisorResultMapper.java:82-128`, `EngineBackedSupervisor.java:116` |
| S4 | Outcome feedback: a `Signal.Result(key, Outcome, reason)` and/or a synchronous outcome from `/directives`. One `Outcome` enum: APPLIED, REJECTED, RATE_LIMITED, DRY_RUN. Idempotent repeats return the first outcome. | `pa/engine/Outcome.java`, `AgentApiController.java:466`, `SupervisorDecision` |
| S5 | The real review timeout reaches engines through `EngineContext`. `Review` carries an absolute `deadline`. | `EngineBackedSupervisor.java:31`, `EngineSupervisorFactory.java:99` |
| S6 | `ReviewVerdict` gains `@Nullable ApprovalNeed approval`. `ApprovalNeed` gains `onTimeout` and `defaultDecision`. `approve` and `reject` become reserved decision IDs. | `Directive.java:37`, `ApprovalNeed` |
| S7 | One public SPI, `SupervisorEngineFactory`/`SupervisorEngine`, which carries `contractVersion()`. Move to core: `ExecutionSupervisor`, `ControlPlanePlugin`, `DirectiveSupervisor`, `SupervisorResultMapper` and the `*Aware` setters. Delete `ControlDecision`. Port the `rules` and `workflow` supervisors to engines so that every command carries a `Cause`. Remove `SupervisorScope.Global`. Replace `defaultAllowedCommands()` returning null with an explicit ALL. | `RuleSupervisor.java:80`, `WorkflowSupervisor.java:40` |
| S8 | `EngineContext`: state through `load()` and `save(version, json)` with compare-and-set (or remove `state()`), and an injected `Clock`. Replay uses the journaled `Signal`s, not events rebuilt from status alone. | `EngineContext.java`, `EngineSupervisorFactory.java:24`, `core/supervisor/ReplayEvents.java` |
| S9 | A `version` field on `Supervisor` and on `SupervisorDecision`, with the history stored in Postgres instead of the 20 versions kept in memory. | `core/supervisor/SupervisorVersions.java` |
| S10 | AI decision makers: move `DecisionModel`, `Question` and `Answer` into the SPI, with a typed `Budget` and `Question.Structured(jsonSchema)`, and align `ModelSpec.Backend` with ADR 0010's kinds. (A `model` engine is not a freeze item; it can be added later.) | `plugins/processors/decision/...`, `pa/ai/AiBackend.java` |
| S11 | Shared vocabularies: one `Principal(kind,id)` instead of `ControlActor`, `Responder.Type` and `ResponderType`. One voting-mode enum. `FinalAction` gains `ESCALATE`. Statuses, cursors and risk become typed. | `ControlActor`, `Responder`, `DelegationMode`, `InputRequestSpec` |
| S12 | Rules: `then` becomes a list of tagged actions, and `notify` and `consult` are reserved. The allowed SpEL subset is written in the docs and tested against `SafeMethodResolver`. | `plugins/supervisors/rules/.../RuleSet.java` ~150 |

---

## Sequencing (one PR each; stacked where noted)
1. **Write it down first.** Add this review as `design/plans/beta-interface-freeze.md`, plus the compatibility-policy ADR (E1), which records the four decisions as well. File one ticket per row above.
2. **Compatibility machinery:** E2 (versioned packages and OpenAPI groups), E3 (deprecation filter), E4 (CI gates), E7 (japicmp convention, enabled once `plugin-spi` exists after P5), E5 (upgrader chain). Then every later change lands inside this framework. The current unversioned `/api` is removed outright in C1 (pre-beta, so the hard switch applies). From beta on, every change follows E1.
3. **Wire contracts, the highest stakes:** P1–P4, then S1–S4 (S1 before S2, S3 and S4).
4. **Module split:** P5 first, because P6–P11 and S7 move types into its new layout. Then P6–P8, P9–P11 and S7.
5. **REST v1:** C1+C4 together (one path move), then C2, C3, C5, C6, then C7–C9. Each changes the CLI and UI in the same PR, and regenerates `ui/openapi.json` plus `api.generated.ts` as CLAUDE.md describes.
6. **Status rename:** C10 last, since it touches everything. It includes the Flyway migration and follows expand/contract (E9).
7. **Remaining supervisor items:** S5, S6, S8–S12. Then E6 (version adapters), E8 (`features[]`), E10 (changelogs).
8. **Before you tag beta:** freeze the baselines. Commit `openapi.v1.json`, the v1 JSON Schemas, the MCP tool snapshot and the `plugin-spi` jar as the E4/E7 references.

Not part of the freeze: a `model` supervisor engine, metrics reads for engines, and aggregate reads across executions. All of these are additive.

## Verification
- After each Java change: `yk gradle :<mod>:test --tests '<FQCN>'`. Then, after the module split and every rule change: `yk gradle :architecture:test :plus:plus-architecture:test`.
- Wire contracts: new schema tests that run real `CommandRun` and `AgentApiController` output through the v1 schemas, and the docs examples through the same schemas.
- REST: `OpenApiSnapshotTest` refresh, then `yk gradle :e2e:test` (web and MCP integration). Extend the CLI contract test (`cli/internal/client/contract_test.go`) to check fields, not only paths. Run it with `yk tool -C cli go test ./...`.
- UI: `yk tool -C ui npx --no-install vitest run` and the mocked Playwright suite.
- Status migration: `yk gradle -Pyukta.persistence=postgres :e2e:test` against a database seeded with the old values.
- MCP: call `get_execution_status` on a root run live, to close the doubt over #1300 (`.claude/skills/yukta/SKILL.md:76` may be stale).
- Compatibility machinery: prove each gate actually fails.
  - A PR that removes a v1 field must fail `oasdiff`, and one that adds an optional field must pass.
  - Removing a `plugin-spi` method must fail japicmp.
  - A v1 workflow JSON fixture saved before E5 must load through the upgrader.
  - A deprecated test endpoint must return `Deprecation` and `Sunset` headers, and the CLI must print the warning.
  - A test plugin built for wire v1 must still run after a dummy v2 adapter is added.
- Before the alpha: `yk check --full`.
