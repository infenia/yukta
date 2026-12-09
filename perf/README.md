# Performance tests (k6)

Three tests share one engine (`k6/lib.js`; the input requests test below has its own script): `perf.js` (baseline latency at a fixed rate, for comparing commits),
`load.js` (ramp to a peak rate) and `soak.js` (steady rate for hours, with JVM trend). Each registers one session
per workflow from `k6/workflows.js`, then picks one in turn (round-robin), `POST /api/v1/sessions/{sessionId}/workflows/{workflowId}/executions` and polls
`GET /api/v1/executions/{id}` until it ends. Select with `-e WORKFLOWS=mapper,chain10`. Default:
`trigger-terminal,mapper,filter,chain10,fanout`. Also available: `process` (spawns `echo`, heavy). To cover
another plugin, add an entry to `CATALOG`.

Metrics (each also tagged `wf:<name>`, with a threshold per workflow): `workflow_e2e` (start to end;
a run not final after the 100 polls counts with the time waited), `workflow_success`, `workflow_rejected` (share of starts refused with HTTP 429; limit via `-e MAX_REJECTED=0.05`,
default 0.01), `poll_not_found` (status read 404 right after the 202, see KNOWN-ISSUES #5).

Two checks catch what a pass on latency hides, both must be 0:
- `stuck_runs`: after the test, runs of the test sessions whose own status is still `RUNNING` after `-e GRACE=30`
  seconds. They are printed as `STUCK <workflow>: <n> e.g. <ids>`.
- `tracker_events_lost`: growth of the server metric `yukta.tracker.dropped{type=state}`.

`LENIENT` (default false) counts a run as done once all nodes except `CONSOLE_TERMINAL` ended; it hides runs whose
own status never turns final, so leave it off. Open problems found by these tests are in
[KNOWN-ISSUES.md](KNOWN-ISSUES.md).

## PostgreSQL (`PERSISTENCE=postgres`)

`PERSISTENCE=postgres perf/run.sh perf` runs the same workloads with the sessions, definitions, execution log, checkpoints and input
requests in PostgreSQL (`run.sh` sets `YUKTA_RESTART_STORE_TYPE` and `YUKTA_INPUT_STORE_TYPE`, which the profile leaves in memory), to show what the database costs per run. A `postgres:18-alpine` container (`PG_CPUS=2`, `PG_MEMORY=2g`, no swap) joins the
server's compose project and the server starts on the `prod,postgres` profile. The binary must be the Plus flavour:
`YUKTA_BUILD_FLAGS="-Pyukta.persistence=postgres -Pyukta.workers=true" NATIVE_QUICK=1 release/build-server.sh`, then
`BINARY=dist/linux-amd64/yukta PERSISTENCE=postgres perf/run.sh perf`. Compare a run with `PERSISTENCE=memory` (the default) on the
same commit and machine: `workflow_e2e` is the cost of the stores on the run's path (checkpoints, the log). `meta.json` records the
`persistence`. `compare.py` checks a report against `baseline.json`, which is a memory baseline: do not run it on a PostgreSQL report, and
compare the two reports by hand. No PostgreSQL numbers are recorded yet; they need a run of the Plus native binary on the CI runner,
not on a development machine.

## Remote workers (`WORKERS=n`)

`WORKERS=2 WORKFLOWS=placed3,placed3-1m perf/run.sh perf` starts two remote workers next to the server (compose profile
`workers`, `WORKER_CPUS=1`, `WORKER_MEMORY=1g`, `WORKER_CAPACITY=8` each) and runs `placed3`: three `FILTER` nodes placed
on the pool `default` in a row, so every message crosses to a worker and back three times, with a 1 KB payload
(`placed3-1m`: 1 MB). A native image is built for one workers role, so two binaries are needed:
`YUKTA_BUILD_FLAGS="-Pyukta.workers=true -Pyukta.workers.native=control-plane" release/build-server.sh` for `BINARY` and
`-Pyukta.workers.native=worker` for `WORKER_BINARY`. The report adds `worker-bytes.json`: the payload bytes both ways on
the worker connections (`yukta.worker.bytes`, after the codec and before TLS), bytes per attempt, and the mean attempt
and dispatch times (`yukta.worker.attempts`, `yukta.worker.dispatch`). These are the numbers the
[remote-workers plan](../design/plans/remote-workers-efficiency.md) is measured by; no baseline is recorded yet.

## Input requests (`k6/inputs.js`)

`perf/run.sh inputs` starts 1,000 runs (`OPEN_REQUESTS`, spread over `SESSIONS`=25 sessions because a session may
have 50 open requests) that each wait on an `ASK_INPUT` node, waits until all 1,000 requests are open, then in
10 seconds (`ANSWER_SECONDS`) answers 500 of them (`ANSWERS`) over REST while 20 clients (`READERS`) list the
open requests once a second. Thresholds (they fail the nightly run): answer p95 under 500 ms, read p95 under 1 s, at
least 99% of the answers sent and accepted, no request lost (500 stay open), none of the answered runs still
`RUNNING` after `GRACE` seconds, heap under 1.5 GB, sweep mean under 250 ms. Not covered: supervisors that follow the SSE feed (k6 cannot
read a stream), and 100 parked commands with section supervisors. The mean time of a deadline sweep (`yukta.input.sweep`) is a threshold. A run on a development machine (jar, no
resource limits): answer p95 10 ms, read p95 230 ms, heap 260 MB. The nightly run on the hosted runner is the one
to compare against, not this.

## Notifications (`k6/notifications.js`)

`perf/run.sh notifications` is the input requests test plus what people do with the inbox: it opens 1,000 questions, then
`SCENARIO=steady` (default; 5 answers a second for 2 minutes, 10 readers every 5 s) or `SCENARIO=burst` (500 answers in 10 s,
50 readers every second) while `STREAMS` clients follow `/api/v1/notifications/stream` (default 100 on 2 vCPU, 200 on 4; one key per 8
streams, because the server allows 8 per key). k6 cannot read a stream, so `run.sh` starts the clients with curl, stamps each line with
its arrival time and `perf/stream-lag.py` turns that into the delay between a change and its arrival. Fails when an event was dropped
(`yukta.notifications.tap.dropped`), a question is missing from the inbox, a stream got nothing or a reset, the stream lag p95 is above
1 s (`LAG_P95_MS`), or answers (500 ms, burst 1 s) or inbox reads (500 ms) are slow. Results are in the operate guide, "Configure
notifications".

## Benchmark with fixed resources (recommended)

`perf/run.sh <perf|load|soak> [k6 args]` runs the server in a container with fixed CPU and memory, runs the test
from other cores, and writes a report. the server is one of:

The server is always the GraalVM native binary (image `debian:12-slim`), never the jar: the script runs
`release/build-server.sh` first (`NATIVE_QUICK=1` for a fast build that runs slower, `NATIVE_HEAP=24g` for more builder
heap; a full build with a PGO profile takes a long time) and then the test against `dist/linux-<arch>/yukta`. CI builds
the binary in an earlier step or job and passes it with `BINARY=<path>`, which skips the build: set it yourself only when
you built the binary from the current code, or you benchmark an old one (compare `artifact` hash and `commit` in `meta.json`).

```bash
perf/run.sh perf                                # builds the native binary, then 2 vCPU, 8 GB (defaults), 10 starts/s for 2m
BINARY=dist/linux-amd64/yukta perf/run.sh perf  # an existing binary, no build
DURATION=5m RATE=20 perf/run.sh perf
RATE=200 HOLD=10m perf/run.sh load
DURATION=8h RATE=10 BINARY=dist/linux-amd64/yukta perf/run.sh soak
CPUS=4 CPUSET=0-3 MEMORY=16g perf/run.sh load   # another size
KEEP=1 perf/run.sh load                         # leave the server up to inspect stuck runs (prints the API key)
PORT=18080 perf/run.sh perf                     # another host port = its own compose project, so two runs never remove each other's server
```

Env: `BINARY`, `CPUS` (2), `CPUSET` (0,1; the cores the server is pinned to), `MEMORY` (8g,
no swap), `K6_CPUSET` (2-15; keep it off the server cores), `JAVA_OPTS` (jar only,
`-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError -Dyukta.rate-limit-per-minute=0`: the per-key limit of 1200 requests/min would otherwise refuse about a third of the starts at 10 starts/s; a native binary gets the same flag as an argument (untested in a native run yet)), `IMAGE` (per mode, see the table). `RATE`, `RAMP`,
`HOLD`, `DURATION`, `WORKFLOWS`, `GRACE`, `LENIENT`, `MAX_REJECTED` are passed to k6.

Report in `perf/reports/<perf|load|soak>/<UTC time>-native-<commit>/` (git-ignored): `meta.json` (mode, hash
of the binary, commit, dirty flag, resources, options, tool versions), `summary.json` and `k6.log`
(results), `dashboard.html` (k6 web dashboard), `metrics.csv.gz` (raw samples), `container-stats.csv` (server CPU
and memory every 5 s), `server.log` and `diagnostics.txt` (counts of lost tracker events and errors). The exit
code is k6's, so a failed threshold fails the script.

Reading a failed run: a setup error such as `setup '<workflow>' failed: 400` means no workflow ran (`workflow_success`
is `0 out of 0`), look in `server.log`. Any `ERROR` count in `diagnostics.txt` is worth reading even when the
thresholds pass; native mode currently logs 500s from the history endpoint (KNOWN-ISSUES #6).

`PORT=18080 perf/run.sh ...` publishes the server on another host port and names the compose project after it, so a
run does not collide with another server on 9858 or with a second `run.sh` (both ended runs here with 401s).

## Chaos workflows

`chaos-fail` (30% of the runs fail in a strict SPLITTER), `chaos-retry` (the same failure, retried 3 times, then
dropped) and `chaos-cancel` (half of the runs are cancelled 100 ms after they start, while a DELAY holds them) are in
the default set. Their runs may end `FAILED` or `CANCELLED`; `workflow_success` counts any final status for them, so
`stuck_runs` and `tracker_events_lost` cover the error paths.

## Scheduled runs and regression checks

| Workflow | When | What |
|---|---|---|
| `.github/workflows/perf-nightly.yml` | daily | quick native build of main: `perf` (2 min) then a 30 min `soak`; `compare.py` on both |
| `.github/workflows/perf-weekly.yml` | Sunday night UTC | quick native build of main: 4 h `soak` and a `load` ramp to 200/s, each on its own runner |

`compare.py <report dir> [--baseline FILE] [--findings FILE] [--write-baseline FILE]` judges a report:

| Check | Fails when |
|---|---|
| `stuck_runs`, `teardown_errors`, `tracker_events_lost` | not 0 (`teardown_errors`: the history call of the stuck-run check did not answer 200, so it could not look) |
| success rate | below 99%, overall or per workflow |
| median latency per workflow | above baseline x 1.25 + 50 ms |
| p99 latency per workflow | above baseline x 1.30 + 50 ms |
| memory (runs of 15 minutes or more) | the last tenth of the run is more than 150 MiB above the 20-30% window |

The p95 is deliberately not checked: it moved by up to 13% between identical runs ([BASELINE.md](BASELINE.md))
while the median moved by 2 ms, and the p99 already covers the tail. The nightly baseline is the last green run of
main (cache), which absorbs the speed of the hosted runner; until there is one it is `baseline.json` (measured on a
16-core workstation, so the first hosted runs may need `baseline.json` raised from the uploaded `summary.json`).
`compare.test.sh` is the table test of the checks. Each failure becomes one `auto-found` issue
(`.github/scripts/auto-found.sh`) and the job fails; `nightly-report.yml` also opens its "Nightly failure" issue.
The weekly soak is capped at 4 h because a hosted job stops after 6 h and includes the native build; use a
self-hosted runner and a longer `DURATION` for 8 h. All limits are provisional until a valid 2 h soak exists.

## Without a container

```bash
SPRING_PROFILES_ACTIVE=prod ./gradlew bootRun   # prod: no DEBUG web logging
# offline/API only: add -PskipUi

k6 run perf/k6/load.js                                  # ramp 1m, hold 3m, ramp down 1m @ 100 starts/s
k6 run -e RATE=200 -e HOLD=10m perf/k6/load.js
k6 run perf/k6/soak.js                                  # 20 starts/s for 1h
k6 run -e DURATION=8h -e RATE=10 perf/k6/soak.js
```

Env: `BASE_URL` (default `http://localhost:9858`), `API_KEY` (if `yukta.api-keys` is set),
`RATE`, `RAMP`, `HOLD` (load), `RATE`, `DURATION` (perf, soak).

## Reading the soak

`jvm_memory_used`, `jvm_threads_live` and `process_cpu_usage` are sampled every 30s from
`/actuator/metrics`. Use `--out json=soak.json` to see the trend over time: heap and thread
count should plateau; steady growth means a leak. The soak fails when, at its end, used JVM memory
has grown more than `SOAK_MAX_HEAP_GROWTH_MB` (default 512) or live threads more than
`SOAK_MAX_THREAD_GROWTH` (default 50) since the first sample after `SOAK_WARMUP_S` (default 300 s)
(`jvm_memory_growth_mb`, `jvm_threads_growth`). Bound server memory with
`yukta.tracker.cleanup-ttl`, `yukta.execution-log.retained-runs`; throttle with
`yukta.execution.max-concurrent` / `queue-capacity` (HTTP 429 shows up as `workflow_rejected`).
