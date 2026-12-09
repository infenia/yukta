// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.mcp.provider;

import com.infenia.yukta.edition.EditionInfo;
import com.infenia.yukta.mcp.dto.ControlBusStatus;
import com.infenia.yukta.mcp.dto.ExecutionRecord;
import com.infenia.yukta.mcp.dto.PluginRegistryEntry;
import com.infenia.yukta.mcp.dto.SessionExecutionInfo;
import com.infenia.yukta.mcp.dto.SystemHealthMetrics;
import com.infenia.yukta.mcp.dto.WhoamiResult;
import com.infenia.yukta.mcp.util.UptimeFormatter;
import com.infenia.yukta.model.execution.WorkflowExecutionSummary;
import com.infenia.yukta.plugin.control.RunStatus;
import com.infenia.yukta.security.CallerIdentity;
import com.infenia.yukta.service.control.gateway.ControlBusGateway;
import com.infenia.yukta.service.plugin.PluginRegistry;
import com.infenia.yukta.service.session.SessionService;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/** Aggregates live session, execution, plugin, and JVM data into a control bus status snapshot. */
@Slf4j
@Component
@RequiredArgsConstructor
@SuppressWarnings({"PMD.CouplingBetweenObjects", "PMD.TooManyMethods"})
public class SystemHealthProvider {

  /** Sessions read in parallel when aggregating the status. */
  private static final int SESSION_CONCURRENCY = 8;

  /** Maximum number of recent executions included in the status. */
  private static final int RECENT_EXECUTION_LIMIT = 20;

  /**
   * How long one read of every session's config and history is reused. Agents poll the status
   * often, and each fresh read costs two calls per session.
   */
  private static final Duration SNAPSHOT_TTL = Duration.ofSeconds(5);

  /** Filter values accepted by getControlBusStatus. */
  private static final Set<String> VALID_FILTERS =
      Set.of("sessions", "executions", "plugins", "health");

  /** Registry for accessing all available plugins. */
  private final PluginRegistry registry;

  /** Service for enumerating sessions and their configurations. */
  private final SessionService sessionService;

  /** Gateway providing per-session execution history. */
  private final ControlBusGateway controlBus;

  /** Says whether the default supervisor is on and who owns what the caller can reach. */
  private final com.infenia.yukta.service.review.ControlReviewer reviewer;

  /** The build, for its feature names. */
  private final EditionInfo edition;

  /** The cached read with each session's config (for the session list). */
  private final Mono<Snapshots> withConfig = cachedSnapshots(true);

  /** The cached read of the histories alone (for the executions filter). */
  private final Mono<Snapshots> historyOnly = cachedSnapshots(false);

  /**
   * Who is calling and what they may do, from the key the endpoint filter resolved.
   *
   * @return Mono containing the identity
   */
  public Mono<WhoamiResult> whoami() {
    return Mono.deferContextual(ctx -> {
      final CallerIdentity.Whoami who = CallerIdentity.whoami(ctx);
      final CallerIdentity.Permissions perms = who.permissions();
      return Mono.just(
          new WhoamiResult(
              who.authenticated(),
              who.keyName(),
              who.role().name(),
              who.sessions(),
              who.authEnabled(),
              Map.of(
                  "startRuns", perms.startRuns(),
                  "controlRuns", perms.controlRuns(),
                  "editSessions", perms.editSessions(),
                  "deleteSessions", perms.deleteSessions(),
                  "changeLimits", perms.changeLimits(),
                  "sendCommands", perms.sendCommands()),
              supervision(who.sessions()),
              edition.allFeatures()));
    });
  }

  private Map<String, Object> supervision(final @Nullable List<String> sessions) {
    final var summary = reviewer.summary(sessions);
    return Map.of("defaultSupervisor", summary.defaultSupervisor(), "owners", summary.owners());
  }

  /**
   * Get control bus status with comprehensive monitoring information.
   *
   * @param filterType optional filter ("sessions", "plugins", "health", "executions")
   * @return Mono containing control bus status with monitoring data
   */
  public Mono<ControlBusStatus> getControlBusStatus(final String filterType) {
    final boolean all = filterType == null || filterType.isBlank();
    if (!all && !VALID_FILTERS.contains(filterType.toLowerCase(Locale.ROOT))) {
      return Mono.error(
          new IllegalArgumentException(
              "Unsupported filter: "
                  + filterType
                  + ". Valid filters: sessions, executions, plugins, health; omit the filter "
                  + "for the full status."));
    }
    return buildStatus(all, filterType);
  }

  @SuppressWarnings("PMD.NPathComplexity")
  private Mono<ControlBusStatus> buildStatus(final boolean all, final String filterType) {
    final boolean wantSessions = all || "sessions".equalsIgnoreCase(filterType);
    final boolean wantExecutions = all || "executions".equalsIgnoreCase(filterType);
    // One pass over the sessions feeds both the session list and the recent executions.
    final Mono<Snapshots> snapshots =
        wantSessions ? withConfig : wantExecutions ? historyOnly : Mono.just(Snapshots.NONE);
    final Mono<List<SessionExecutionInfo>> sessions =
        wantSessions ? snapshots.map(this::toSessionInfos) : Mono.just(List.of());
    final Mono<List<ExecutionRecord>> executions =
        wantExecutions ? snapshots.map(this::toRecentExecutions) : Mono.just(List.of());
    final Mono<List<PluginRegistryEntry>> plugins =
        all || "plugins".equalsIgnoreCase(filterType)
            ? Mono.fromCallable(this::buildPluginRegistryInfo)
            : Mono.just(List.of());
    final SystemHealthMetrics health =
        all || "health".equalsIgnoreCase(filterType)
            ? buildSystemHealthMetrics()
            : new SystemHealthMetrics("0", "0", "0s");

    return Mono.zip(sessions, plugins, executions, snapshots.map(Snapshots::skipped))
        .map(parts ->
            new ControlBusStatus(
                parts.getT1(), parts.getT2(), health, parts.getT3(), parts.getT4()));
  }

  /** One read of all sessions, reused for {@link #SNAPSHOT_TTL}; a failed read is not kept. */
  private Mono<Snapshots> cachedSnapshots(final boolean withConfig) {
    return Mono.defer(() -> snapshotSessions(withConfig))
        .cache(_ -> SNAPSHOT_TTL, _ -> Duration.ZERO, () -> Duration.ZERO);
  }

  /** Reads each session's config and history once, a few sessions at a time. */
  private Mono<Snapshots> snapshotSessions(final boolean withConfig) {
    return sessionService
        .getSessionIds()
        .flatMap(
            sessionId ->
                workflowCount(sessionId, withConfig)
                    .flatMap(count ->
                        controlBus
                            .getHistory(sessionId)
                            .map(history -> new SessionSnapshot(sessionId, count, history)))
                    .onErrorResume(e -> {
                      log.atWarn()
                          .setCause(e)
                          .log("Skipping session {} in control bus status", sessionId);
                      return Mono.just(SessionSnapshot.skipped(sessionId));
                    }),
            SESSION_CONCURRENCY)
        .collectList()
        .map(Snapshots::from);
  }

  private Mono<Integer> workflowCount(final String sessionId, final boolean withConfig) {
    return withConfig
        ? sessionService.getSessionConfig(sessionId).map(config -> config.workflows().size())
        : Mono.just(0);
  }

  private List<SessionExecutionInfo> toSessionInfos(final Snapshots snapshots) {
    return snapshots.read().stream()
        .map(s ->
            new SessionExecutionInfo(s.sessionId(), countActive(s.history()), s.workflowCount()))
        .toList();
  }

  private List<ExecutionRecord> toRecentExecutions(final Snapshots snapshots) {
    return snapshots.read().stream()
        .flatMap(s -> s.history().stream().map(h -> new SessionExecution(s.sessionId(), h)))
        .sorted(
            Comparator.comparing(
                (SessionExecution execution) -> execution.summary().startTime(),
                Comparator.nullsLast(Comparator.reverseOrder())))
        .limit(RECENT_EXECUTION_LIMIT)
        .map(execution -> toExecutionRecord(execution.sessionId(), execution.summary()))
        .toList();
  }

  /** A session's workflow count and execution history; {@code skipped} when the read failed. */
  private record SessionSnapshot(
      String sessionId,
      int workflowCount,
      List<WorkflowExecutionSummary> history,
      boolean skipped) {

    /* default */ SessionSnapshot(
        final String sessionId,
        final int workflowCount,
        final List<WorkflowExecutionSummary> history) {
      this(sessionId, workflowCount, history, false);
    }

    /* default */ static SessionSnapshot skipped(final String sessionId) {
      return new SessionSnapshot(sessionId, 0, List.of(), true);
    }
  }

  /** The sessions that were read, and how many could not be. */
  private record Snapshots(List<SessionSnapshot> read, int skipped) {

    /* default */ static final Snapshots NONE = new Snapshots(List.of(), 0);

    /* default */ static Snapshots from(final List<SessionSnapshot> all) {
      final List<SessionSnapshot> read = all.stream().filter(s -> !s.skipped()).toList();
      return new Snapshots(read, all.size() - read.size());
    }
  }

  /** Pairs an execution summary with its owning session for cross-session ordering. */
  private record SessionExecution(String sessionId, WorkflowExecutionSummary summary) {}

  private int countActive(final List<WorkflowExecutionSummary> history) {
    return (int) history.stream().filter(s -> !isTerminal(s.status())).count();
  }

  private static boolean isTerminal(final RunStatus status) {
    return status != null && status.isTerminal();
  }

  private ExecutionRecord toExecutionRecord(
      final String sessionId, final WorkflowExecutionSummary summary) {
    final String duration =
        summary.endTime() == null
            ? "running"
            : summary.startTime() == null
                ? "unknown"
                : Duration.between(summary.startTime(), summary.endTime()).toMillis() + "ms";
    return new ExecutionRecord(sessionId, summary.executionId(), summary.status(), duration);
  }

  private List<PluginRegistryEntry> buildPluginRegistryInfo() {
    return registry.listPlugins().stream()
        .map(p -> new PluginRegistryEntry(p.getType(), p.getCategory().toString(), "ACTIVE"))
        .toList();
  }

  private SystemHealthMetrics buildSystemHealthMetrics() {
    final Runtime runtime = Runtime.getRuntime();
    final long maxMemory = runtime.maxMemory() / (1024 * 1024);
    final long usedMemory = (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024);
    return new SystemHealthMetrics(
        usedMemory + " MB", maxMemory + " MB", UptimeFormatter.getSystemUptime());
  }
}
