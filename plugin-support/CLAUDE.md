# Plugin Support Module CLAUDE.md

Helpers for the plugins built into the server: `com.infenia.yukta.plugin.util` (`VariableResolver`, `SpelUtils`, `SpelBudget`, `SafeMethodResolver`, `HostAllowList`, `EgressPolicy`, `RunBudgets`, `MapUtils`, `ConfigValidation`). Depends on `plugin-spi`, Spring Expression and Spring context. Unlike `plugin-spi` it carries no compatibility promise (ADR 0014): change it freely.

```bash
yk gradle :plugin-support:test
```
