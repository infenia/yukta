# Plugin API Module CLAUDE.md

## Overview
The frozen plugin SPI (ADR 0014): what plugin and engine authors compile against. Within a major version it changes only by addition. It depends on `messaging`, Reactor and Jackson (internally) only: no Spring, Micrometer or core (ArchUnit `SPI_HAS_NO_FRAMEWORK`). Helpers that may change live in `plugin-support` (`plugin.util`); engine internals (`EngineBackedSupervisor`, `EngineSupervisorFactory`, `ExecutionSupervisor`, `ResultCollector`) live in core. An engine plugin declares a `SupervisorEngineFactory` bean; `SupervisorService` runs it as a supervisor type.

## Build & Development Commands
```bash
# Run tests
yk gradle :plugin-spi:test
```

## Compatibility gate
`spiCompat` (in `check`, from the `spi-compat-conventions` plugin, which `messaging` applies too) runs japicmp against `baseline/plugin-spi.jar` (`messaging`: `baseline/messaging.jar`) and fails on any binary or source break: new interface methods are `default`, constructors and record components stay, every public type has `@since`, and deprecations use `@Deprecated(since = ..., forRemoval = true)` (`SpiConventionsTest`). Refresh a baseline only for a new major: `yk gradle :<module>:updateSpiBaseline`.

## Plugin Categories
1. **TriggerPlugin**: Initiates workflows.
2. **ProcessorPlugin**: Transforms or validates data.
3. **TerminalPlugin**: Finalizes workflows.

## Key Files
- `com.infenia.yukta.plugin.core.Plugin`: Base interface for all workflow plugins.
- `com.infenia.yukta.plugin.type.TriggerPlugin`, `.type.ProcessorPlugin`, `.type.TerminalPlugin`: Category-specific plugin interfaces.
- `com.infenia.yukta.plugin.core.WorkflowContext`, `.core.PluginCategory`, `.core.PluginDescriptor`: Shared plugin-execution types.
- `com.infenia.yukta.plugin.core.ConfigField` and `Plugin#getConfigSchema()`: optional per-plugin config parameters (name, type, required, default, options) that the UI renders as a form. Default is empty, in which case the UI shows a raw JSON editor. Keep names in step with the keys the plugin reads from `config`.
- `com.infenia.yukta.plugin.core.PluginLogSink`: live log lines. A plugin takes it from the Reactor context (`WorkflowContext.LOG_SINK_KEY`, absent outside a run) and calls `line("stdout"|"stderr", text)` as output appears; the engine writes each line whole to the execution log (split only above 16,000 chars), counts it as node activity, and then does not echo the node's output message again.
- `com.infenia.yukta.plugin.store`: `NodeCheckpointStore`, `SecretProvider`.
- Module guide: `../docs/contributing/modules/plugin-spi.mdx` (module guide); open risks, bugs and review findings: GitHub issues labelled `plugin-api` (`gh issue list -l plugin-api`; risks also carry `risk`).

## Imports
@.claude/rules/coding-standards.md
@.claude/rules/git-workflow.md

## Testing speed
Follow the tiered "Test Execution Policy (speed)" in the root `CLAUDE.md`: run `--tests` for the classes you changed first; full `:plugin-spi:test` only when many files changed.
