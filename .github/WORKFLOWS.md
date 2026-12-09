# GitHub Workflows Reference

Quick guide to the automated workflows in this repository.

## Overview

```
Your PR
    │
    ├─→ ci.yml ─────────────────────────┐
    │   ├─ Detect changed modules       │
    │   ├─ Build + tests + quality      │
    │   │  gates (Checkstyle, PMD,      │
    │   │  SpotBugs, OpenGrep, JaCoCo)  │
    │   └─ Dependency review            │
    │                                   │
    ├─→ license-compliance.yml ─────────┼→ compliance-summary.yml
    │   ├─ REUSE header validation      │   └─ One sticky PR comment,
    │   ├─ Licensee dependency check    │      updated in place
    │   └─ Trivy license scanning       │
    │                                   │
    ├─→ security.yml ───────────────────┘
    │   ├─ Secret scanning (blocking)
    │   └─ Trivy vuln/misconfig scan (PRs: findings with a fix block)
    │
    └─→ codeql.yml
        └─ CodeQL analysis (Java, Go, Actions)
```

On `main` (push/schedule): full builds, blocking security gates, SBOM
generation, weekly CodeQL and OpenSSF Scorecard runs.

## Workflows

### `ci.yml` — Java CI with Gradle

**Purpose**: Build, test, and enforce quality gates

| When | Branch | Behavior |
|------|--------|----------|
| PR opened/updated | any | Build the changed modules **and every module that depends on them** |
| PR with the `ci:full` label | any | Full build (add the label, then re-run or push) |
| Push | main | Full build — every module's tests + quality gates |
| Scheduled | daily @ 5:37 AM IST | Full build **including E2E**, failed tests retried to spot flaky ones; failures open an issue (`nightly-report.yml`) |
| Manual | workflow_dispatch | Same as scheduled (no issue) |

**What a PR builds**: `.github/scripts/ci-tasks.sh` reads the modules from
`settings.gradle.kts` and the edges between them from every quoted module path
(`project(":core")`, boot's optional-plugin map) in the modules' `build.gradle.kts`,
then rebuilds each changed module plus everything that depends on it, transitively.
Nothing is listed by hand, so a new module or dependency is picked up automatically.

| PR changes | Builds |
|------------|--------|
| `web/` or `mcp/` | that module + `boot` |
| `core/` | `core`, `web`, `mcp`, `internal-core`, `script-js`, `plus/*`, `boot` + both acceptance suites |
| `messaging/` or `plugin-spi/` | every JVM module (not `cli`, `ui`) |
| `plugins/processors/llm-call/` | `llm-call`, `decision`, `model-control-plane`, `rules-first-control-plane`, `boot` |
| `ui/` | `ui`, `boot` + Playwright E2E |
| `cli/` | `cli` |
| `docs/`, `examples/`, `*.md` | nothing |
| `build-logic/`, `gradle/`, `config/`, `.github/workflows/`, `.github/scripts/`, root build files | everything |

PRs are gated on what they touch; a cross-module break that slips past the
graph (reflection, resources, runtime wiring) is caught by the full build on
`main` and by the nightly run, which files an issue.

**Jobs**:
1. `lint-workflows` — yamllint, actionlint, zizmor, shellcheck for `.github/scripts`, the label
   check (`sync-labels.py --check`),
   the shard-planner and issue-automation table tests (`ci-tasks.test.sh`, `project-lib.test.sh`) and a module-graph check
   (`ci-tasks.sh --check`: every `project()` dependency is an included module).
2. `changes` — Plan the run with `ci-tasks.sh` (fast, ~5s): changed modules and
   their dependents, as above. The plan is written to the job summary.
   A change to a root/build file (`build-logic`, `gradle/`, `gradle.properties`,
   `.github/workflows`, `.github/scripts`, ...) forces a full build.
3. `lint` — Fast Lint: Spotless, Checkstyle, PMD and OpenGrep on the affected
   modules, for an early signal. Partial PR builds only: on a full run every shard's
   `build` runs the same checks, and linting all 30 modules (~7 min) was the slowest job.
4. `build` — One matrix job per shard, run in parallel (`platform`, `infra`,
   `plugins`, `cli`, `ui`, plus the `postgres-acceptance` and `plus-acceptance`
   end-to-end runs). Each runs `:module:build`, which includes `check`:
   tests, Checkstyle, PMD, SpotBugs, OpenGrep and JaCoCo verification for JVM
   modules; Go format/vet/lint/gosec/govulncheck/100% function coverage for
   `cli`; ESLint (baselined in `ui/eslint-suppressions.json`), Vitest, header and
   version checks for `ui`. On CI a missing OpenGrep binary fails the build
   instead of skipping the scan. Shards with nothing affected are not started.
5. `dependency-submission` / `dependency-review` — Submit the full dependency
   graph; fail PRs that introduce HIGH/CRITICAL vulnerable dependencies
   (skipped for fork PRs).
6. `e2e-tests` — Playwright against the UI when `ui/**` changed, and on every full run. Results, including
   flaky tests that only passed on retry, are written to the job summary.
7. `ci-gate` — Single required check for branch protection.

---

### `nightly-report.yml` — Nightly Failure Report

**Purpose**: Track failures of the scheduled full runs as GitHub issues

**How it works**: Triggered by `workflow_run` completions of CI, Security and
CodeQL; acts only on **scheduled** runs. `.github/scripts/nightly-report.sh` keeps
one open issue per workflow, titled `Nightly failure: <workflow>` and labelled
`ci-nightly`:

| Scheduled run | Action |
|---------------|--------|
| Fails / times out, no open issue | Opens one: failed jobs and steps, failed tests (from the `build-reports-*` JUnit XML), run link |
| Fails / times out, issue open | Adds the same report as a comment (one per night) |
| Succeeds, issue open | Comments "green again" and closes it |

A new issue also gets the **Bug** type and, when the project App is configured, goes on the Yukta
Roadmap project in Triage as a P1 *CI failure* ([PROJECT.md](PROJECT.md)); closing it moves the
project item to Done.

**Flaky test issues**: each flaky test also gets its own `flaky-test` issue (`flaky-tests.sh`),
commented on each time it is flaky again and closed after 7 days without a flaky run (checked on
green runs only).

**Failing test issues**: each broken test, breached k6 threshold (perf-* artifacts, `auto-found.py`) and, when nothing more specific was found, failed job also gets its own `auto-found` issue (`auto-found.sh`),
with a Severity (Critical: a stuck run, lost events or a failed security check; High: an acceptance,
smoke or property test; Medium: other tests), commented on each time it fails again, reopened if it
comes back, and closed after 3 days without it on a green run of the same workflow. Other jobs (mutation
score) file through the same script by piping it a JSON array of findings.

**Flaky tests**: scheduled and manual CI runs pass `-PretryFlakyTests`, which
retries a failed test up to twice (Gradle test-retry plugin, `java-conventions`).
The build still fails, so a flaky test is never hidden; the report lists it under
*Flaky tests — failed, then passed on retry*, apart from tests that never passed.
PRs and `main` never retry.

**Shard timing**: every scheduled CI run writes the test time per shard and the
slowest test classes to the report job's summary. Use it to rebalance shards
(`group_of` in `ci-tasks.sh`) or to speed up the slowest tests.

`ci-nightly` issues are exempt from the stale bot. Fix the failure on a branch;
the next green nightly closes the issue, or run CI manually (`workflow_dispatch`)
to check sooner (manual runs don't touch the issue).

---

### `dependabot-automerge.yml` — Dependabot Auto-merge

**Purpose**: Merge Dependabot patch and minor updates without a maintainer click

Enables GitHub auto-merge (squash) on Dependabot PRs whose update type is
`semver-patch` or `semver-minor` (grouped PRs use the largest bump in the group).
GitHub merges only once branch protection passes, i.e. `CI Gate` is green and any
required review is given. Major updates stay manual.

**Requires**: Settings → General → *Allow auto-merge*, and the required checks below on `main`. If auto-merge is off, the job logs a notice and does nothing.

---

### `security.yml` — Security Scanning (Trivy)

**Purpose**: Secret, vulnerability, and misconfiguration scanning + SBOM

| When | Trigger | Behavior |
|------|---------|----------|
| PR, merge queue | pull_request, merge_group | Secrets **blocking**; HIGH/CRITICAL vulns/misconfigs **blocking when a fix exists** (`--ignore-unfixed`); table + SARIF |
| Push to main | push | All scans **blocking** (HIGH/CRITICAL fail the run, fixed or not) |
| Weekly (Mon 6:30 AM IST) | schedule | Blocking rescan of main for newly published CVEs |
| Manual | workflow_dispatch | Blocking scan |

New HIGH/CRITICAL vulnerabilities *introduced by a PR* are also blocked by
`dependency-review` in ci.yml; an unfixed CVE cannot be acted on, so it blocks only on main.
Details: [SECURITY_SCANNING.md](SECURITY_SCANNING.md).

**Artifacts**: `security-reports-{run_id}` — SARIF + CycloneDX SBOM
(`sbom-yukta.cdx.json`, main/schedule/manual runs only). SARIF is uploaded to
the GitHub Security tab.

---

### `license-compliance.yml` — License Compliance

**Purpose**: Validate dependency licenses and REUSE compliance

| Component | Check | Purpose |
|-----------|-------|---------|
| **REUSE** | License Header Compliance | Verifies all files have SPDX license headers |
| **Plus isolation** | Apache modules never depend on Plus | Fails if any module other than `boot` depends on the AGPL `:plus` module |
| **Licensee** | Dependency License Validation | Ensures all dependencies have Apache-2.0 compatible licenses |
| **Trivy** | License Scanning | Scans the repository for forbidden/restricted licenses |

**Jobs**: `reuse-compliance`, `plus-isolation`, `gradle-license-validation`, `trivy-license-scan`

**Triggered on**: Push to main, PR, manual trigger

**Artifacts**: `licensee-reports`; Trivy license SARIF in the Security tab.
Results are summarized in the job summary and the unified PR comment.

---

### `compliance-summary.yml` — Compliance & Quality Summary

**Purpose**: One sticky PR comment aggregating CI, license, and security results

**How it works**: Triggered by `workflow_run` completions of the four
workflows above (CI, license, security, CodeQL). Resolves the PR from the run, lists every job of each
workflow's latest run for that commit, and creates **or updates** a single
comment identified by an HTML marker — no comment spam, no stale data.

---

### `codeql.yml` — CodeQL

**Purpose**: Static application security testing (SAST)

Analyzes `java-kotlin` (build-mode `none` — no Gradle build needed), `go`
(the `cli/` module, manual build), and `actions` (the workflows themselves)
on PRs, pushes to main, and weekly. Findings appear under Security → Code
scanning.

---

### `scorecard.yml` — OpenSSF Scorecard

**Purpose**: Continuously score the repo against OpenSSF supply-chain best
practices (pinned dependencies, token permissions, branch protection, …).

Runs weekly, on pushes to main, and when branch protection rules change.
Publishes to the OpenSSF API (powers the README badge) and uploads SARIF.

---

### `labeler.yml` / `stale.yml`

Auto-label PRs by touched paths; mark and close stale issues/PRs. Issues labelled `risk`,
`security`, `dogfood`, `flaky-test`, `ci-nightly`, `epic`, `needs-triage`, `blocked` or `pinned`
never go stale.

---

### `pr-title.yml` — PR title

**Purpose**: Keep `main`'s history in Conventional Commits.

PRs are squash-merged, so the title becomes the commit. The check fails a title that is not
`<type>(<scope>): <subject>` (types from `.gitmessage`), warns when a `feat` or `fix` PR does not
link an issue (`Fixes #123`), and sets the PR's `type/*` label from the title (same-repository PRs
only; fork PRs have a read-only token). The labels group the release notes (`.github/release.yml`).
Dependabot PRs are skipped.

---

### `contract-compat.yml` — Contract compatibility

**Purpose**: Fail a PR that breaks a client of a frozen contract (E4 of `design/plans/beta-interface-freeze.md`).

Runs on PRs that change `ui/openapi.json`, `mcp/tools.json` or the wire schemas in `plugin-spi`, and
compares them with the PR's base branch: `oasdiff breaking` for the REST API, and
`.github/scripts/contract-compat.py` for the plugin and supervisor JSON Schemas and the MCP tool schemas.
Additions pass. A deliberate break needs the `api:breaking-approved` label, which skips the job, and a
new major version served next to the old one (`docs/reference/compatibility.mdx`).

### `released.yml` — Release follow-up

**Purpose**: Close the loop on fixed issues.

When a release is published, `.github/scripts/released.sh` comments "Released in vX.Y.Z" on every
issue closed by a PR between the previous release and this one, and closes the milestone with the
tag's name.

---

### `weekly-health.yml` — Weekly project health

**Purpose**: One place to see what needs attention.

Every Monday `.github/scripts/project-health.sh` rewrites the pinned **Project health** issue
(edited in place, so nobody is notified weekly): open issues by type, issues waiting for triage for
more than a week, and, with the project App configured, unassigned P0/P1 issues, idle *In progress*
items and open risks with impact 4 or 5. Code scanning alerts are counted, never listed: the issue
is public, the Security tab is not.

---

### `issue-triage.yml` — Issue triage

**Purpose**: File every new issue for triage.

On `issues: opened`, `.github/scripts/issue-triage.py` reads the issue form: the Module answer
becomes the area label, and with the project App configured the issue goes on the Yukta Roadmap
project in **Triage** with the form's answers as fields. See [PROJECT.md](PROJECT.md).

---

### `labels.yml` — Sync labels

**Purpose**: Keep the repository labels equal to `.github/labels.yml`.

On a push to `main` that changes the file (or manually), `.github/scripts/sync-labels.py --apply`
creates missing labels and updates colors and descriptions. It never deletes a label; one that is
not in the file is listed in the job summary. The `lint-workflows` job runs
`sync-labels.py --check` on every PR: the file must be valid, and every label that the labeler,
Dependabot, the stale bot and the issue forms apply must be defined in it.

Issues, issue types and the **Yukta Roadmap** project are described in
[PROJECT.md](PROJECT.md).

---

### `e2e-nightly.yml` — E2E nightly

**Purpose**: Run the end-to-end tiers that need a server process of their own: `yukta-cli` against the boot jar (`cli/e2e`).
**Triggered on**: daily schedule, manual, and pull requests that carry the `ci:e2e` label.
**Behavior**: builds the boot jar, starts it with `release/e2e-server.sh start` (a free port, a random ADMIN key, every plugin, the commands `sh` and `echo`), runs `make -C cli e2e` against it, then stops it and uploads the server log on failure. The Java tier (the `e2e` module) runs in `ci.yml`.

---

### `postgres-nightly.yml` — E2E nightly (Java, PostgreSQL)

**Purpose**: Run the whole Java e2e suite (`e2e` module) with every store on PostgreSQL, and the cases only a database can break.
**Triggered on**: daily schedule, manual, and pull requests that carry the `ci:e2e` label.
**Behavior**: runs `./gradlew -Pyukta.persistence=postgres :e2e:test`; the suite starts the app in the test JVM on a PostgreSQL Testcontainer (Docker is on the runner). `PostgresDurabilityE2eTest` (a second server on the same database serves what the first wrote) and `PostgresHaE2eTest` (the leader lease moves to the standby) run only in this mode. Not the `e2e-nightly.yml` run (CLI and UI against the boot jar, in-memory stores): this one is the Java suite with PostgreSQL stores. A failing night is tracked by `nightly-report.yml` as `Nightly failure: E2E nightly (Java, PostgreSQL)`, with one issue per failing test; test reports are uploaded as `build-reports-postgres`.

---

### `examples-nightly.yml` — Examples nightly

**Purpose**: Find a merge that breaks an example (and the docs that quote it) the same night.
**Triggered on**: daily schedule, manual.
**Behavior**: starts the server from the commit (`release/e2e-server.sh start`, any executable allowed) and runs `examples/run-all.sh`; examples that need something the runner lacks (an LLM endpoint) print SKIP. Failures open the nightly issue (`nightly-report.yml`).

---

### `mutation.yml` — Mutation testing

**Purpose**: Check that tests notice a change in the code (PIT), not just that lines ran.
**Triggered on**: nightly (modules changed in the last day and their dependants), Saturday (every module), manual. Never on PRs: a full run takes hours.
**Behavior**: `.github/scripts/mutation-ratchet.py` fails the run when a module's score drops below `config/mutation/baseline.json`. The Saturday cron is matched by string in the script: change both together.

---

### `native-plus-smoke.yml` — Native Plus smoke

**Purpose**: Show what the Plus flavour (PostgreSQL stores, AGPL) is missing as a native image: R2DBC, Flyway and the PostgreSQL driver have no native-image metadata of their own yet.
**Triggered on**: weekly schedule (Monday), manual.
**Behavior**: builds the native server with `-Ob` and `YUKTA_BUILD_FLAGS="-Pyukta.persistence=postgres -Pyukta.workers=true"`, starts it on the `prod,postgres` profile against a `postgres:18-alpine` service, runs the Quickstart (`release/smoke-test.sh`), checks that `/api/v1/edition` reports `PLUS` and the `postgres` feature, and that the `demo` session is still listed after a restart. It is not wired to the nightly issue: a failure shows in the run.

---

### `native-smoke.yml` — Native smoke

**Purpose**: Show missing reflection or resource entries between releases, not when the release build fails.
**Triggered on**: daily schedule, manual, `release-gate.yml`.
**Behavior**: builds the native server with `-Ob` and runs the Quickstart against it (`release/smoke-test.sh`). Failures open the nightly issue.

---

### `perf-nightly.yml` — Perf nightly

**Purpose**: Catch performance and stability regressions of `main`.
**Triggered on**: daily schedule, manual (input `persistence`: `memory`, or `postgres` for the Plus binary with every store in PostgreSQL; that run is not compared with the memory baseline and never becomes one).
**Behavior**: builds the native binary (quick build), runs the k6 test (2 min) and a 30 minute soak in a container with fixed resources (`perf/run.sh`); `perf/compare.py` fails on a stuck run, a lost tracker event, success under 99%, a median or p99 above the baseline, or rising memory. The baseline is the last green run of `main`. Each failure becomes an `auto-found` issue.

---

### `perf-weekly.yml` — Perf weekly

**Purpose**: The long run: a 4 h soak and a load ramp (200 starts/s) against the native binary.
**Triggered on**: Sunday schedule, manual.
**Behavior**: same checks as the nightly, relative ones only (hosted runners vary). Failures open the nightly issue.

---

### `pr-project-status.yml` — PR project status

**Purpose**: Put a PR on the Yukta Roadmap project as *In review* (*In progress* while a draft), not *Triage*.
**Triggered on**: `pull_request` opened, ready for review, converted to draft, edited; same-repository PRs only, not Dependabot or release PRs.
**Behavior**: runs the default branch's `project-lib.sh`; does nothing without the project App ([PROJECT.md](PROJECT.md)).

---

### `release-gate.yml` — Release gate

**Purpose**: Keep the release PR from merging until a full rehearsal has passed on its exact commit, without running it on every update of that PR.
**Triggered on**: pull requests to `main` (opened, reopened, pushed to, labeled), merge queue.
**Behavior**: sets the commit status `release-ready` (a required status on `main`). Any PR that is not the release PR (`release-please--*`) gets success at once. A push to the release PR drops its `release:ready` label and sets the status to pending. Adding the label runs `release.yml` (dry run, every platform) and `native-smoke.yml` as reusable workflows, then sets success or failure. In the merge queue the queued commit gets success (the PR passed to be queued).

---

### `release-please.yml` — Release PR

**Purpose**: Keep one "release X.Y.Z" PR up to date (version in `gradle.properties` and `ui/package.json`, `CHANGELOG.md`).
**Triggered on**: push to `main`.
**Behavior**: merging the PR creates the tag and a draft release. Runs with an App token, because PRs and tags made with `GITHUB_TOKEN` start no workflows.

---

### `release.yml` — Release

**Purpose**: Build, attest, sign and test the release; publishes nothing itself (a person publishes the draft).
**Triggered on**: `v*` tag, weekly dry run (Saturday), manual dry run (`platforms`, `quick` inputs).
**Jobs**: `guard` (tag is on `main`; every other job needs it), `cli`, `plan`, `server` (one per platform), `assemble` (tags only), `verify`.

---

### `cla.yml` — Contributor License Agreement

**Purpose**: Ask outside contributors to sign `CLA.md` (or `CLA-corporate.md`) and record it on the `cla-signatures` branch.
**Triggered on**: `pull_request_target` (never checks out PR code) and the signing comment.

---

## CodeRabbit

The CodeRabbit GitHub App reviews every PR from `.coderabbit.yaml` (security and performance findings, complexity and length limits, Lombok and Spring Boot awareness). It is advisory: not a required check, and no workflow here depends on it.

## Conventions

- **All actions are pinned to full commit SHAs** (with `# vN` comments).
  Dependabot keeps the pins updated weekly. New steps must follow suit.
- **Least-privilege permissions**: workflows default to `contents: read`;
  jobs elevate only what they need.
- **`persist-credentials: false`** on every checkout.
- **Every job has `timeout-minutes`.**
- All workflow files carry SPDX headers (REUSE-enforced).

## Status Checks (Branch Protection)

The `main-branch` ruleset (no bypass actor, squash only, merge queue, code-owner review, last-push
approval) requires these nine checks. Change the ruleset and this list together.

```
CI Gate
Dependency Review
Trivy Security Scan
REUSE License Headers
Dependency License Validation (Licensee)
Analyze (java-kotlin)
Analyze (javascript-typescript)
Analyze (go)
Analyze (actions)
```

`CI Gate` (ci.yml) fails when any job it needs failed or was cancelled, so a new CI job joins the gate
by being added to its `needs`, not to the ruleset.

## One-time Setup

- **Codecov**: create the repo at [codecov.io](https://about.codecov.io/)
  (free for open source) and add the `CODECOV_TOKEN` repository secret.
  Until then the upload step is `continue-on-error` and simply skips.
- **Scorecard badge**: appears after the first `scorecard.yml` run on `main`.

## Manual Triggers

```bash
gh workflow run security.yml          # on-demand security scan
gh workflow run ci.yml                # full build
gh workflow run license-compliance.yml
```

## Troubleshooting

### "Why did CI skip entirely on my PR?"
Nothing under a module directory changed (e.g. docs-only PR). The `changes`
job summary shows the build plan.

### "Why did my one-module PR rebuild half the repo?"
Every module that depends on a changed module (directly or transitively) is
re-tested. `messaging` and `plugin-spi` are consumed by every JVM module.

### "I want the whole build on my PR"
Add the `ci:full` label and re-run CI (or push). Useful for interface changes
whose effect isn't visible through Gradle dependencies (reflection, resources).

### "Security scan flags a CVE my PR didn't introduce"
On PRs the Trivy vulnerability scan is report-only. Only
`dependency-review` (new dependencies) and secret findings block PRs.
Pre-existing CVEs are enforced on `main` — fix or add a justified entry to
`.trivyignore`.

### "Why does building take so long on main?"
Full build (all modules, all gates) runs on every push to main, split into
parallel shards (`platform`, `infra`, `plugins`, `cli`, `ui`, plus the PostgreSQL
and Plus acceptance tests). `.github/scripts/ci-tasks.sh` picks the Gradle tasks per shard;
shards with nothing to do are not started. A separate `Fast Lint` job
(Checkstyle, PMD, OpenGrep) reports style failures within minutes.

To catch those before pushing, enable the pre-push hook once:
`git config core.hooksPath .githooks`. Test locally first with `./gradlew check`.

---

## File References

- **CI workflow**: `.github/workflows/ci.yml`
- **Security workflow**: `.github/workflows/security.yml`
- **License Compliance workflow**: `.github/workflows/license-compliance.yml`
- **Compliance Summary workflow**: `.github/workflows/compliance-summary.yml`
- **CodeQL workflow**: `.github/workflows/codeql.yml`
- **Scorecard workflow**: `.github/workflows/scorecard.yml`
- **Security scanning docs**: `.github/SECURITY_SCANNING.md`
- **Trivy ignore list**: `.trivyignore`

## Release flow

1. `release-please.yml` keeps one release PR up to date from the Conventional Commits on `main`.
2. Merging it creates the `v*` tag and a **draft** GitHub release.
3. The tag starts `release.yml`: the `guard` job checks the tag is on `main`, then CLI and server binaries are
   built (attested), `assemble` packages, pushes the image, signs and uploads to the draft, and `verify`
   installs the draft the way a user would.
4. A person publishes the draft. `released.yml` comments on the issues it fixed, closes the milestone, opens the
   docs PR and installs the release on every supported system.

See `release/README.md` and [PROJECT.md](PROJECT.md) ("Setting up the project").

## CI additions

- `CI Gate` is the single check that covers every CI job.
- `Lint Workflows` fails if a `project()` dependency names a module missing from `settings.gradle.kts`, and if
  `.github/scripts/docs-drift.sh` finds a workflow without a section in this file or a `.github/*.md` naming a
  workflow that does not exist.
- A new module needs no CI edits: the planner reads `settings.gradle.kts` and the build files.
- **Code owners** (review requests per area): `.github/CODEOWNERS`

## Pinned by hand

Dependabot does not see these. Bump them in every file listed.

| Tool | Version | Files | How to bump |
|---|---|---|---|
| Trivy | `v0.72.0` | `ci.yml`, `security.yml`, `license-compliance.yml` | Change `version:` of `setup-trivy` in all three |
| OpenGrep | `OPENGREP_VERSION` + sha256 | `.github/actions/setup-build/action.yml` | Change the env var and the hash from the release page |
| actionlint | `1.7.12@sha256:…` | `ci.yml` (`lint-workflows`) | New image tag and digest |
| pnpm | `12.16.1` | `packageManager` in `ui/package.json` | read by `pnpm/action-setup` (`package_json_file`) in `setup-build`, `ci.yml` (`e2e-tests`) and `release.yml`; keep `pnpm` in `gradle/libs.versions.toml` equal |
| Node | `24` | `.github/actions/setup-build/action.yml`, `release.yml` (non-Linux `server`) | `node-version:` of `setup-node` |
| Java | `25` | `.github/actions/setup-build/action.yml`, `release.yml` (`setup-graalvm`) | `java-version:` |
