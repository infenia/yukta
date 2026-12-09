## Summary

<!-- What and why. -->

Fixes #<!-- issue number; use "Refs #" if this PR does not close it -->

## Verification

<!-- Paste the `yk check` RESULT line, or the failing/skipped gates and why. -->

## Checklist

- [ ] Conventional Commit title (`feat:`, `fix:`, ...)
- [ ] `yk check` passes locally (or `./gradlew spotlessApply check` outside Claude Code)
- [ ] Tests added or updated
- [ ] New module, dependency or package respects the architecture rules (`docs/contributing/architecture.mdx`); no rule frozen, ignored or loosened
- [ ] Product docs in `docs/` updated (if behavior changed)
- [ ] Contract change (REST, agent API, MCP tool, plugin wire, Java SPI, supervisor contract)? Entry added to `docs/reference/changelog/`
- [ ] Follow-up work filed as issues, not as TODOs or docs pages
- [ ] CLAUDE.md, rule and skill edits reviewed like code (and still true: `.claude/hooks/README.md` has a hook that hints when they are not)
