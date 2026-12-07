# ADR 0014: Interfaces are versioned per contract, and change only by addition or by a new version beside the old one

- **Status:** proposed. Nothing is built yet; the work is in the plan below.
- **Date:** 2026-11-30
- **Decided by:** Arun, 2026-11-30. The next alpha is the last release with free breaking changes. From beta on, every interface stays backward compatible until it is deprecated and removed.
- **Plan:** [`design/plans/beta-interface-freeze.md`](../plans/beta-interface-freeze.md) (workstreams E, C, P and S).

## Context

A review of `main` on 2026-11-30 found these problems:

- **REST:** only `/api/agent/v1` has a version. Everything else is at `/api/...`, and no endpoint tells clients the server's version.
- **Errors:** errors use an `ApiResponse` wrapper, and error codes are packed into `errors[].field == "code"`.
- **Pagination:** there are four different pagination styles.
- **Events:** SSE `type` is a Java class name.
- **Workflow definition:** `WorkflowDefinition` has no `schemaVersion`.
- **Plugin wire:** the plugin wire v1 output schema is closed (`additionalProperties: false`) and has no minimum-version field, so any 1.x addition breaks older servers.
- **Java plugin SPI:** `plugin-api` exports Spring Boot (through `messaging`) together with engine internals.
- **Supervisor contract:** the documented supervisor wire contract (`contract.mdx`, `"op":"run.pause"`) is not what the server sends or accepts (Jackson output of Java records, `type: "PauseWorkflow"`).
- **Compatibility checks:** nothing in CI notices a breaking change on any surface. The OpenAPI snapshot test only notices that something changed.

## Decisions

| # | Decision | Outcome |
|---|---|---|
| D1 | What has its own version | Each contract has its own major version: REST (`/api/v1`), the agent API (`/api/agent/v1`), the MCP tools, the plugin wire (`yukta/plugin/v1`), the Java plugin SPI (`plugin-spi`), the supervisor wire (`SupervisorContract.VERSION`), the workflow and supervisor definition JSON (`schemaVersion`), and the CLI. The product version is SemVer and separate from these. |
| D2 | What may change inside a major | Additions only: optional fields, new endpoints, tools, event types and enum values, and new `default` interface methods. Breaking changes are: removing or renaming anything; changing a type; making a field required; changing a default or what a value means. A breaking change needs a new major. |
| D3 | How a new major ships | It is served beside the old one: versioned controller packages with their own DTOs and mappers, one OpenAPI group per version, and one wire adapter per plugin or supervisor major. Definitions saved under an old `schemaVersion` load through an upgrader chain. |
| D4 | Deprecation | The old major is marked deprecated with the `Deprecation` (RFC 9745), `Sunset` (RFC 8594) and `Link rel="successor-version"` headers, `deprecated: true` in OpenAPI, and a deprecated mark in the MCP tool description and `_meta`. Each use is counted. It is removed no sooner than **2 minor releases or 6 months**, whichever is longer, and only in a major release. Every addition, deprecation and removal is listed in a changelog for that contract. |
| D5 | Clients | Clients are tolerant readers: they ignore unknown fields and event names, and map unknown enum values to `UNKNOWN`. They find optional behaviour through `features[]` in `GET /api/v1/meta`, not by comparing versions. Servers accept unknown fields in request envelopes; definition `config` stays strict. |
| D6 | Enforcement | CI fails a breaking change to a frozen contract. `oasdiff breaking` runs on the OpenAPI snapshot of each version, a schema diff test allows only additions to the JSON Schemas and MCP tool schemas, and japicmp checks `plugin-spi` against the last release. The only way around the gate is to add a new version. |
| D7 | Before beta (one time) | The current surfaces are cleaned up and become v1 without aliases. REST moves to `/api/v1` with a hard switch. Run statuses are renamed to past tense (SUCCEEDED, FAILED, TIMED_OUT, CANCELLED), with a data migration. `plugin-api` is split into a frozen `plugin-spi` and a `plugin-support` with no compatibility promise. Rules keep SpEL as a documented, enforced subset. |

## Consequences

- **Easier after beta:** a change can no longer silently break a client, plugin or engine. Every break is a deliberate new version with a known removal date.
- **Harder:** every breaking change costs a parallel version and its mapper or adapter for the deprecation window. Contract PRs need a changelog entry.
- **What breaks at the switch:** D7 breaks every existing client once: the UI, CLI, docs, scripts and stored data (migrated). The UI and CLI change in the same PRs.
- **Still open:**
  - How long the CLI supports older servers. `minClientVersion` in `/meta` covers the reverse direction.
  - Whether the MCP tools carry a version in their names or only in `_meta`.
