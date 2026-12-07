// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.model.workflow;

import com.infenia.yukta.plugin.exception.PluginException;
import com.infenia.yukta.plugin.exception.RemoteFailureException;
import jakarta.annotation.Nullable;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

/**
 * Engine-level failure handling of a node, read from the reserved {@code engine} key of the node
 * config. Plugins never see these options; they only describe what the engine does around the
 * plugin.
 *
 * <pre>{@code
 * "engine": {
 *   "retry":   { "maxAttempts": 3, "backoffMs": 200, "maxBackoffMs": 5000,
 *                "retryOn": ["IOException"], "noRetryOn": ["IllegalStateException"] },
 *   "onError": "ROUTE",
 *   "trigger": "ALL_DONE",
 *   "elementTimeoutMs": 20000,
 *   "deadlineMs": 600000,
 *   "stallAfterMs": 120000,
 *   "concurrencyGroup": "gradle",
 *   "failureBudget": { "maxFailures": 10, "windowMs": 60000 }
 * }
 * }</pre>
 *
 * <ul>
 *   <li>{@code retry} (processors): run the plugin again for the failing message, with exponential
 *       backoff and jitter. The plugin is then called once per message, so use it with per-message
 *       processors, not with ones that aggregate over the stream.
 *   <li>{@code onError} (processors): {@code FAIL} (default) fails the node; {@code CONTINUE} drops
 *       the failing message and carries on; {@code ROUTE} sends the failing message, tagged with
 *       its failure, to the node's {@code "error"} output port. The tag holds the node, the reason,
 *       the exception class, the number of attempts and the time of the failure.
 *   <li>{@code trigger} (any node with several parents): {@code ALL_SUCCESS} (default) fails as
 *       soon as one parent fails; {@code ALL_DONE} keeps going on the other parents when one fails;
 *       {@code ONE_SUCCESS} keeps going too, but fails when every parent failed.
 *   <li>{@code elementTimeoutMs} (processors): longest time the plugin may take to answer for one
 *       message; it counts as a failure, so {@code retry} and {@code onError} apply. Off by
 *       default.
 *   <li>{@code deadlineMs} (any node): longest the node may run, counted from its first activity.
 *       Unlike the idle timeout it is not restarted by output or heartbeats; paused time does not
 *       count. Off by default.
 *   <li>{@code stallAfterMs} (processors and triggers): a running node that shows no activity (no
 *       input, output, heartbeat or live log line) for this long logs one {@code NodeStalled}
 *       warning. It only reports: the node is not failed or paused. Off by default.
 *   <li>{@code concurrencyGroup} (processors): the node joins a named group; at most {@code
 *       yukta.concurrency.groups.<name>} nodes of it run at once, the others wait as {@code
 *       QUEUED}. A group without a configured limit is not limited.
 *   <li>{@code failureBudget} (with {@code onError} CONTINUE or ROUTE): when more than {@code
 *       maxFailures} messages fail within {@code windowMs}, the node fails instead of dropping or
 *       routing yet another one, so a poisoned stream does not run on unnoticed.
 *   <li>{@code retry.retryOn} / {@code retry.noRetryOn}: error codes of a {@code PluginException}
 *       ({@code INVALID_PRICE}, the stable choice) or class names (simple or fully qualified),
 *       matched against the exception and its causes, that are, or are not, retried. With neither
 *       list, a {@code PluginException} is retried when it says it is {@code retryable}, and {@code
 *       IllegalArgumentException} is never retried.
 * </ul>
 *
 * @param retry the retry policy, or null for none
 * @param onError what to do with a message that still fails
 * @param trigger how a failing parent affects this node
 * @param elementTimeout longest time for one message, or null for none
 * @param deadline longest time the node may run, or null for none
 * @param stallAfter silence after which the node is reported as stalled, or null for never
 * @param concurrencyGroup the group whose server-wide limit the node counts against, or null
 * @param failureBudget how many failures the node tolerates, or null for no limit
 */
@SuppressWarnings({"PMD.AvoidDuplicateLiterals", "PMD.CommentSize"})
public record NodePolicy(
    @Nullable Retry retry,
    OnError onError,
    JoinRule trigger,
    @Nullable Duration elementTimeout,
    @Nullable Duration deadline,
    @Nullable Duration stallAfter,
    @Nullable String concurrencyGroup,
    @Nullable FailureBudget failureBudget) {

  /** Config key that holds the policy. */
  public static final String CONFIG_KEY = "engine";

  /** Output port that failing messages are routed to by {@link OnError#ROUTE}. */
  public static final String ERROR_PORT = "error";

  /** Port of an edge that names none, and the port a message starts from at each node. */
  public static final String DEFAULT_PORT = "default";

  /** Port of an edge that takes every port of its source except {@link #ERROR_PORT}. */
  public static final String ALL_PORTS = "*";

  /** No retry, fail on error, fail when a parent fails. */
  public static final NodePolicy DEFAULT =
      new NodePolicy(null, OnError.FAIL, JoinRule.ALL_SUCCESS, null, null, null, null, null);

  /** Options accepted in the {@code engine} object. */
  private static final Set<String> KEYS =
      Set.of(
          "retry",
          "onError",
          "trigger",
          "elementTimeoutMs",
          "deadlineMs",
          "stallAfterMs",
          "concurrencyGroup",
          "failureBudget",
          "edgeBuffer",
          "checkpoint",
          "echoOutput",
          "placement");

  /** Options accepted in the {@code retry} object. */
  private static final Set<String> RETRY_KEYS =
      Set.of("maxAttempts", "backoffMs", "maxBackoffMs", "retryOn", "noRetryOn");

  /** Options accepted in the {@code placement} object. */
  private static final Set<String> PLACEMENT_KEYS = Set.of("pool", "queueTimeoutMs", "fallback");

  /** Pool a placement without a {@code pool} uses. */
  public static final String DEFAULT_POOL = "default";

  /** How long an attempt waits for a free worker slot when the placement sets no timeout. */
  public static final Duration DEFAULT_QUEUE_TIMEOUT = Duration.ofMinutes(5);

  /** Options accepted in the {@code edgeBuffer} object. */
  private static final Set<String> EDGE_BUFFER_KEYS = Set.of("size", "overflow", "order");

  /** Largest accepted edge buffer. */
  private static final int MAX_EDGE_BUFFER = 100_000;

  /** Options accepted in the {@code failureBudget} object. */
  private static final Set<String> BUDGET_KEYS = Set.of("maxFailures", "windowMs");

  /** How many causes of a failure are looked at when matching retry class names. */
  private static final int MAX_CAUSES = 10;

  /** Upper bound for {@code maxAttempts}, so a typo cannot hammer a dependency. */
  private static final int MAX_ATTEMPTS_LIMIT = 10;

  /** Default delay before the first retry. */
  private static final long DEFAULT_BACKOFF_MS = 200;

  /** Default upper bound for the retry delay. */
  private static final long DEFAULT_MAX_BACKOFF_MS = 10_000;

  /** What to do with a message the plugin could not process. */
  public enum OnError {
    FAIL,
    CONTINUE,
    ROUTE
  }

  /** How a failing parent affects a node that has several parents. */
  public enum JoinRule {
    ALL_SUCCESS,
    ALL_DONE,
    ONE_SUCCESS
  }

  /**
   * Retry settings.
   *
   * @param maxAttempts total attempts including the first one
   * @param backoff delay before the first retry; doubles on each retry
   * @param maxBackoff upper bound for the delay
   */
  public record Retry(
      int maxAttempts,
      Duration backoff,
      Duration maxBackoff,
      Set<String> retryOn,
      Set<String> noRetryOn) {

    /** Keeps immutable copies of the class name sets. */
    public Retry {
      retryOn = Set.copyOf(retryOn);
      noRetryOn = Set.copyOf(noRetryOn);
    }

    /**
     * Retry settings without class filters.
     *
     * @param maxAttempts total attempts including the first one
     * @param backoff delay before the first retry
     * @param maxBackoff upper bound for the delay
     */
    public Retry(final int maxAttempts, final Duration backoff, final Duration maxBackoff) {
      this(maxAttempts, backoff, maxBackoff, Set.of(), Set.of());
    }

    /**
     * Whether a failure is worth another attempt.
     *
     * @param error what the attempt failed with
     * @return true if it should be retried
     */
    public boolean shouldRetry(final Throwable error) {
      if (matches(noRetryOn, error)) {
        return false;
      }
      if (!retryOn.isEmpty()) {
        return matches(retryOn, error);
      }
      final PluginException typed = typed(error);
      if (typed != null) {
        return typed.retryable();
      }
      return !(error instanceof IllegalArgumentException);
    }

    /** The first {@link PluginException} in the cause chain, which says whether to retry. */
    @Nullable
    private static PluginException typed(final Throwable error) {
      Throwable cause = error;
      for (int depth = 0; cause != null && depth < MAX_CAUSES; depth++) {
        if (cause instanceof PluginException plugin) {
          return plugin;
        }
        cause = cause.getCause();
      }
      return null;
    }

    private static boolean matches(final Set<String> names, final Throwable error) {
      if (names.isEmpty()) {
        return false;
      }
      Throwable cause = error;
      // bounded, so a cause chain that loops back on itself cannot spin forever
      for (int depth = 0; cause != null && depth < MAX_CAUSES; depth++) {
        if (matchesCause(names, cause)) {
          return true;
        }
        cause = cause.getCause();
      }
      return false;
    }

    /** Whether one cause matches by its class hierarchy, its plugin code or its remote types. */
    private static boolean matchesCause(final Set<String> names, final Throwable cause) {
      for (Class<?> type = cause.getClass(); type != null; type = type.getSuperclass()) {
        if (names.contains(type.getName()) || names.contains(type.getSimpleName())) {
          return true;
        }
      }
      return cause instanceof PluginException plugin && names.contains(plugin.code())
          || cause instanceof RemoteFailureException remote
              && remote.remoteTypes().stream().anyMatch(type -> matchesName(names, type));
    }

    /** Whether the list names a remote class, by full name or by simple name. */
    private static boolean matchesName(final Set<String> names, final String type) {
      return names.contains(type)
          || names.contains(
              type.substring(Math.max(type.lastIndexOf('.'), type.lastIndexOf('$')) + 1));
    }
  }

  /**
   * How many failures a node tolerates when it drops or routes failing messages.
   *
   * @param maxFailures failures allowed within the window; one more fails the node
   * @param window the sliding window
   */
  public record FailureBudget(int maxFailures, Duration window) {}

  /**
   * Where a node runs when it is not on the control plane.
   *
   * @param pool the pool of workers that may run it
   * @param queueTimeout how long an attempt waits for a free slot of the pool
   * @param fallback what a timed-out wait does
   */
  public record Placement(String pool, Duration queueTimeout, Fallback fallback) {

    /**
     * A placement that waits {@link #DEFAULT_QUEUE_TIMEOUT} and then fails.
     *
     * @param pool the pool of workers that may run it
     */
    public Placement(final String pool) {
      this(pool, DEFAULT_QUEUE_TIMEOUT, Fallback.FAIL);
    }
  }

  /** What a placed attempt does when no worker slot frees up in time. */
  public enum Fallback {
    /** The attempt fails retryably (default). */
    FAIL,
    /** The attempt runs on the control plane. */
    LOCAL
  }

  /** What a node writes to the checkpoint store. */
  public enum Checkpoint {
    /** Every message, written in batches (default): the node can be restarted from any message. */
    ALL,
    /** Only the last message: a restart replays the final output only. */
    LAST,
    /** Nothing: the node is never marked complete, so a resume runs it again. */
    NONE
  }

  /** What a full edge buffer does with the message that does not fit. */
  public enum Overflow {
    /** Drop the oldest waiting message. */
    DROP_OLDEST,
    /** Drop the message that just arrived. */
    DROP_NEWEST
  }

  /** The order an edge buffer hands its messages to the node in. */
  public enum Order {
    /** In arrival order. */
    FIFO,
    /**
     * Highest {@code priority} first, ties in arrival order; overflow drops the lowest priority.
     */
    PRIORITY
  }

  /**
   * A bounded buffer in front of a node: a slow node then drops messages instead of slowing its
   * parents (without it the slowest child paces the fan-out).
   *
   * @param size most messages waiting
   * @param overflow what to drop when it is full: with {@link Order#PRIORITY}, the oldest or newest
   *     of the lowest priority
   * @param order the order the node gets the waiting messages in
   */
  public record EdgeBuffer(int size, Overflow overflow, Order order) {

    /**
     * A buffer in arrival order.
     *
     * @param size most messages waiting
     * @param overflow what to drop when it is full
     */
    public EdgeBuffer(final int size, final Overflow overflow) {
      this(size, overflow, Order.FIFO);
    }
  }

  /**
   * Reads the optional {@code engine.placement} of a node config: the node then runs on a worker of
   * the pool instead of on the control plane. {@code queueTimeoutMs} bounds the wait for a free
   * slot and {@code fallback} ({@code FAIL} or {@code LOCAL}) says what a timed-out wait does.
   *
   * @param config the node config, possibly empty
   * @return the placement, or null when the node runs locally
   * @throws IllegalArgumentException with a precise message if it is malformed
   */
  @Nullable
  public static Placement placement(@Nullable final Map<String, Object> config) {
    final Object raw = config == null ? null : config.get(CONFIG_KEY);
    if (raw == null || !asMap(raw, CONFIG_KEY).containsKey("placement")) {
      return null;
    }
    final Map<String, Object> placement =
        asMap(asMap(raw, CONFIG_KEY).get("placement"), "placement");
    rejectUnknown(placement, PLACEMENT_KEYS, "engine.placement");
    final Object pool = placement.getOrDefault("pool", DEFAULT_POOL);
    if (!(pool instanceof final String name) || name.isBlank()) {
      throw new IllegalArgumentException("engine.placement.pool must be a non-empty name");
    }
    final Duration timeout =
        parseMillis(placement.get("queueTimeoutMs"), "engine.placement.queueTimeoutMs");
    final Fallback fallback =
        parseEnum(placement.get("fallback"), Fallback.class, "placement.fallback", Fallback.FAIL);
    return new Placement(name, timeout == null ? DEFAULT_QUEUE_TIMEOUT : timeout, fallback);
  }

  /**
   * Reads the optional {@code engine.edgeBuffer} of a node config.
   *
   * @param config the node config, possibly empty
   * @return the buffer, or null when the node has none
   * @throws IllegalArgumentException with a precise message if it is malformed
   */
  @Nullable
  public static EdgeBuffer edgeBuffer(@Nullable final Map<String, Object> config) {
    final Object raw = config == null ? null : config.get(CONFIG_KEY);
    if (raw == null || !asMap(raw, CONFIG_KEY).containsKey("edgeBuffer")) {
      return null;
    }
    final Map<String, Object> buffer =
        asMap(asMap(raw, CONFIG_KEY).get("edgeBuffer"), "edgeBuffer");
    rejectUnknown(buffer, EDGE_BUFFER_KEYS, "engine.edgeBuffer");
    final long size = number(buffer.get("size"), "engine.edgeBuffer.size", -1);
    if (size < 1 || size > MAX_EDGE_BUFFER) {
      throw new IllegalArgumentException(
          "engine.edgeBuffer.size is required and must be between 1 and " + MAX_EDGE_BUFFER);
    }
    return new EdgeBuffer(
        (int) size,
        parseEnum(buffer.get("overflow"), Overflow.class, "overflow", Overflow.DROP_OLDEST),
        parseEnum(buffer.get("order"), Order.class, "edgeBuffer.order", Order.FIFO));
  }

  /**
   * Reads the optional {@code engine.checkpoint} of a node config.
   *
   * @param config the node config, possibly empty
   * @return the mode, {@link Checkpoint#ALL} when the node sets none
   * @throws IllegalArgumentException if the value is not one of ALL, LAST, NONE
   */
  public static Checkpoint checkpoint(@Nullable final Map<String, Object> config) {
    final Object raw = config == null ? null : config.get(CONFIG_KEY);
    if (raw == null) {
      return Checkpoint.ALL;
    }
    return parseEnum(
        asMap(raw, CONFIG_KEY).get("checkpoint"), Checkpoint.class, "checkpoint", Checkpoint.ALL);
  }

  /**
   * Whether the plugin must be called once per message, which retry and onError need.
   *
   * @return true if retry, an element timeout or a non-default onError is set
   */
  public boolean perMessage() {
    return retry != null || elementTimeout != null || onError != OnError.FAIL;
  }

  /**
   * Reads the policy from a node config.
   *
   * @param config the node config, possibly empty
   * @return the policy, {@link #DEFAULT} if the node has none
   * @throws IllegalArgumentException with a precise message if the policy is malformed
   */
  public static NodePolicy from(@Nullable final Map<String, Object> config) {
    final Object raw = config == null ? null : config.get(CONFIG_KEY);
    if (raw == null) {
      return DEFAULT;
    }
    final Map<String, Object> engine = asMap(raw, CONFIG_KEY);
    rejectUnknown(engine, KEYS, CONFIG_KEY);
    final NodePolicy policy =
        new NodePolicy(
            engine.containsKey("retry") ? parseRetry(asMap(engine.get("retry"), "retry")) : null,
            parseEnum(engine.get("onError"), OnError.class, "onError", OnError.FAIL),
            parseEnum(engine.get("trigger"), JoinRule.class, "trigger", JoinRule.ALL_SUCCESS),
            parseMillis(engine.get("elementTimeoutMs"), "engine.elementTimeoutMs"),
            parseMillis(engine.get("deadlineMs"), "engine.deadlineMs"),
            parseMillis(engine.get("stallAfterMs"), "engine.stallAfterMs"),
            parseGroup(engine.get("concurrencyGroup")),
            engine.containsKey("failureBudget")
                ? parseBudget(asMap(engine.get("failureBudget"), "failureBudget"))
                : null);
    edgeBuffer(config);
    checkpoint(config);
    placement(config);
    if (policy.failureBudget() != null && policy.onError() == OnError.FAIL) {
      throw new IllegalArgumentException(
          "engine.failureBudget needs engine.onError CONTINUE or ROUTE; with FAIL the first"
              + " failure already fails the node");
    }
    return policy;
  }

  private static FailureBudget parseBudget(final Map<String, Object> budget) {
    rejectUnknown(budget, BUDGET_KEYS, "engine.failureBudget");
    final long max = number(budget.get("maxFailures"), "engine.failureBudget.maxFailures", -1);
    final long window = number(budget.get("windowMs"), "engine.failureBudget.windowMs", 0);
    if (max < 0) {
      throw new IllegalArgumentException(
          "engine.failureBudget.maxFailures is required and must be >= 0");
    }
    if (window <= 0) {
      throw new IllegalArgumentException("engine.failureBudget.windowMs must be positive");
    }
    return new FailureBudget((int) Math.min(max, Integer.MAX_VALUE), Duration.ofMillis(window));
  }

  @Nullable
  private static String parseGroup(@Nullable final Object value) {
    if (value == null) {
      return null;
    }
    if (value instanceof final String name && !name.isBlank()) {
      return name;
    }
    throw new IllegalArgumentException("engine.concurrencyGroup must be a non-empty name");
  }

  @Nullable
  private static Duration parseMillis(@Nullable final Object value, final String name) {
    if (value == null) {
      return null;
    }
    if (value instanceof Number given && given.doubleValue() != Math.rint(given.doubleValue())) {
      throw new IllegalArgumentException(name + " must be a whole number");
    }
    final long millis = number(value, name, 0);
    if (millis <= 0) {
      throw new IllegalArgumentException(name + " must be positive");
    }
    return Duration.ofMillis(millis);
  }

  private static Retry parseRetry(final Map<String, Object> retry) {
    rejectUnknown(retry, RETRY_KEYS, "engine.retry");
    final long attempts = number(retry.get("maxAttempts"), "engine.retry.maxAttempts", 3);
    final long backoff =
        number(retry.get("backoffMs"), "engine.retry.backoffMs", DEFAULT_BACKOFF_MS);
    final long max =
        number(retry.get("maxBackoffMs"), "engine.retry.maxBackoffMs", DEFAULT_MAX_BACKOFF_MS);
    if (attempts < 1 || attempts > MAX_ATTEMPTS_LIMIT) {
      throw new IllegalArgumentException(
          "engine.retry.maxAttempts must be between 1 and " + MAX_ATTEMPTS_LIMIT);
    }
    if (backoff < 0 || max < backoff) {
      throw new IllegalArgumentException(
          "engine.retry.backoffMs must be >= 0 and <= engine.retry.maxBackoffMs");
    }
    final Set<String> retryOn = names(retry.get("retryOn"), "engine.retry.retryOn");
    final Set<String> noRetryOn = names(retry.get("noRetryOn"), "engine.retry.noRetryOn");
    if (!java.util.Collections.disjoint(retryOn, noRetryOn)) {
      throw new IllegalArgumentException(
          "engine.retry.retryOn and engine.retry.noRetryOn must not share a name");
    }
    return new Retry(
        (int) attempts, Duration.ofMillis(backoff), Duration.ofMillis(max), retryOn, noRetryOn);
  }

  private static Set<String> names(@Nullable final Object value, final String name) {
    if (value == null) {
      return Set.of();
    }
    if (value instanceof java.util.Collection<?> items
        && items.stream().allMatch(item -> item instanceof String text && !text.isBlank())) {
      return items.stream().map(String::valueOf).collect(java.util.stream.Collectors.toSet());
    }
    throw new IllegalArgumentException("'" + name + "' must be a list of class names");
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> asMap(final Object value, final String name) {
    if (value instanceof Map<?, ?> map) {
      return (Map<String, Object>) map;
    }
    throw new IllegalArgumentException("'" + name + "' must be an object");
  }

  private static void rejectUnknown(
      final Map<String, Object> map, final Set<String> allowed, final String where) {
    for (final String key : map.keySet()) {
      if (!allowed.contains(key)) {
        throw new IllegalArgumentException(
            "Unknown option '" + key + "' in '" + where + "'; allowed: " + allowed);
      }
    }
  }

  private static long number(@Nullable final Object value, final String name, final long fallback) {
    if (value == null) {
      return fallback;
    }
    if (value instanceof Number number) {
      return number.longValue();
    }
    throw new IllegalArgumentException("'" + name + "' must be a number");
  }

  private static <E extends Enum<E>> E parseEnum(
      @Nullable final Object value, final Class<E> type, final String name, final E fallback) {
    if (value == null) {
      return fallback;
    }
    for (final E candidate : type.getEnumConstants()) {
      if (candidate.name().equalsIgnoreCase(String.valueOf(value))) {
        return candidate;
      }
    }
    throw new IllegalArgumentException(
        "'engine."
            + name
            + "' must be one of "
            + java.util.Arrays.toString(type.getEnumConstants()));
  }
}
