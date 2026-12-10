// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.runtime;

import com.infenia.yukta.config.YuktaProperties;
import com.infenia.yukta.model.control.OnLimit;
import com.infenia.yukta.model.control.SchedulerLimits;
import com.infenia.yukta.model.workflow.WorkflowKey;
import com.infenia.yukta.security.CallRateLimiter;
import com.infenia.yukta.service.ExecutionRejectedException;
import com.infenia.yukta.service.leader.LeaderElection;
import com.infenia.yukta.service.leader.NotLeaderException;
import com.infenia.yukta.service.leader.SingleServerLeader;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/**
 * Admission control for workflow executions.
 *
 * <p>Optionally limits how many executions run at once, overall and per workflow. A start that does
 * not fit either waits in a bounded queue ({@code QUEUE}) or is refused ({@code REJECT}). With no
 * limit configured (the default) every start is admitted at once. On shutdown no new execution is
 * admitted, queued ones are refused, and running ones are given time to finish.
 *
 * <p>Waiting starts are admitted by priority (a payload key {@value #PRIORITY_KEY}, higher first,
 * default 0), then in arrival order. The limits can be changed while running with {@link
 * #setLimits}; raising them admits waiting starts at once.
 */
@Slf4j
@Component
@SuppressWarnings({
  "PMD.AvoidSynchronizedStatement",
  "PMD.CouplingBetweenObjects",
  "PMD.TooManyMethods",
  "PMD.CyclomaticComplexity"
})
public class ExecutionScheduler implements SmartLifecycle {

  /** Start payload key that sets the priority of a start. */
  public static final String PRIORITY_KEY = "yukta.priority";

  /** Global limit; 0 means unlimited. Changed at run time by {@link #setLimits}. */
  private int maxConcurrent;

  /** Limit per workflow; 0 means unlimited. Changed at run time by {@link #setLimits}. */
  private int maxPerWorkflow;

  /** How many starts may wait. */
  private final int queueCapacity;

  /** Behaviour when a start does not fit. */
  private final OnLimit onLimit;

  /** How long running executions are given on shutdown. */
  private final Duration shutdownTimeout;

  /** Longest a start may wait in the queue; zero or negative means as long as it takes. */
  private final Duration queueTimeout;

  /** Limit per session; 0 means unlimited. */
  private final int maxPerSession;

  /** How many starts of one workflow may wait; 0 means only the overall capacity applies. */
  private final int workflowQueueCapacity;

  /** Holds on admitting runs (see {@link #holdStarts()}). */
  private final AtomicInteger startHolds = new AtomicInteger();

  /** Starts refused, by reason. */
  private final Map<RejectReason, LongAdder> rejections = new ConcurrentHashMap<>();

  /** Counts new starts per workflow; limit 0 means off. */
  private CallRateLimiter startRate = new CallRateLimiter(0);

  /** Wakes the queue when a throttle window opens. */
  private final Scheduler timers = Schedulers.parallel();

  /** Guards all state below. */
  private final Object lock = new Object();

  /** Tells whether this server admits runs; a single server always does. */
  private LeaderElection election = new SingleServerLeader();

  /**
   * Starts waiting for a slot: highest priority first, oldest first within a priority.
   *
   * <p>Enqueue, removal and the per-workflow count are O(1) or O(log priorities). The admit scan is
   * still linear in the waiters of the best priority that fits.
   */
  private final WaitQueue queue = new WaitQueue();

  /** Running executions per workflow. */
  private final Map<WorkflowKey, Integer> runningPerKey = new ConcurrentHashMap<>();

  /** Running executions per session. */
  private final Map<String, Integer> runningPerSession = new ConcurrentHashMap<>();

  /**
   * Running executions per concurrency key of a workflow ({@code admission.concurrency}). A key
   * leaves the map when its last run ends, so it holds at most one entry per running execution.
   */
  private final Map<ClaimKey, Integer> runningPerClaim = new ConcurrentHashMap<>();

  /** Admissions per throttle key ({@code admission.throttle}) over its period. */
  private final ThrottleWindows throttles = new ThrottleWindows();

  /**
   * When the queue is next woken for a throttle window that opens; {@code Long.MAX_VALUE}: never.
   */
  private long throttleWakeAt = Long.MAX_VALUE;

  /** Signals that the last running execution has finished; replaced on each {@link #start()}. */
  private Sinks.Empty<Void> drained = Sinks.empty();

  /** What a refused start is told while the server drains. */
  private static final String DRAINING_MESSAGE =
      "The server is draining for a restart; try again once it is back";

  /** Total running executions. */
  private int runningTotal;

  /** Most child runs (sub-workflows) alive at once, apart from the slots; 0 means unlimited. */
  private int maxChildren;

  /** Child runs alive now. */
  private final AtomicInteger liveChildren = new AtomicInteger();

  /** True from the start of shutdown. */
  private boolean closed;

  /** True while new starts are refused so the server can be swapped; running ones go on. */
  private boolean draining;

  /** How many starts of one session may wait, 0 for no extra limit. */
  private int sessionQueueCapacity;

  /** True while the lifecycle is started. */
  private boolean started;

  /**
   * Creates the scheduler.
   *
   * @param maxConcurrent global limit, 0 for none
   * @param maxPerWorkflow per-workflow limit, 0 for none
   * @param queueCapacity how many starts may wait
   * @param onLimit what to do with a start that does not fit
   * @param shutdownTimeout how long running executions are given on shutdown
   * @param queueTimeout longest a start may wait for a slot, zero for no limit
   * @param maxPerSession per-session limit, 0 for none
   * @param workflowQueueCapacity how many starts of one workflow may wait, 0 for no extra limit
   */
  public ExecutionScheduler(
      final int maxConcurrent,
      final int maxPerWorkflow,
      final int queueCapacity,
      final OnLimit onLimit,
      final Duration shutdownTimeout,
      final Duration queueTimeout,
      final int maxPerSession,
      final int workflowQueueCapacity) {
    this.maxPerSession = Math.max(0, maxPerSession);
    this.workflowQueueCapacity = Math.max(0, workflowQueueCapacity);
    this.maxConcurrent = Math.max(0, maxConcurrent);
    this.maxPerWorkflow = Math.max(0, maxPerWorkflow);
    this.queueCapacity = Math.max(0, queueCapacity);
    this.onLimit = onLimit;
    this.shutdownTimeout = shutdownTimeout;
    this.queueTimeout = queueTimeout;
  }

  /**
   * Creates the scheduler from the {@code yukta.execution} settings.
   *
   * @param properties the settings
   */
  @Autowired
  public ExecutionScheduler(final YuktaProperties properties) {
    this(
        properties.execution().maxConcurrent(),
        properties.execution().maxConcurrentPerWorkflow(),
        properties.execution().queueCapacity(),
        properties.execution().onLimit(),
        properties.execution().shutdownTimeout(),
        properties.execution().queueTimeout(),
        properties.execution().maxConcurrentPerSession(),
        properties.execution().queueCapacityPerWorkflow());
    this.sessionQueueCapacity = properties.execution().queueCapacityPerSession();
    if (properties.execution().maxConcurrent() == 0) {
      log.warn(
          "yukta.execution.max-concurrent is 0: runs are not limited, so a burst of starts can"
              + " exhaust memory and threads; set a limit for production");
    }
    this.maxChildren = properties.execution().maxConcurrentChildren();
    this.startRate = new CallRateLimiter(properties.execution().maxStartsPerMinute());
  }

  /**
   * Refuses a start that could not be admitted or queued, so the caller finds out immediately. It
   * takes no start-rate token: {@link #acquireStart} does, once the start has a place.
   *
   * @param sessionId the session
   * @param workflowId the workflow
   * @throws ExecutionRejectedException if the start would be refused
   */
  public void assertCanAccept(final String sessionId, final String workflowId) {
    assertLeader();
    synchronized (lock) {
      final ExecutionRejectedException unavailable = unavailable();
      if (unavailable != null) {
        throw unavailable;
      }
      final WorkflowKey key = new WorkflowKey(sessionId, workflowId);
      if (!fits(key)) {
        final RejectReason reason = cannotQueue(key);
        if (reason != null) {
          throw refusal(
              reason,
              switch (reason) {
                case LIMIT -> "Execution limit reached";
                case WORKFLOW_QUEUE_FULL ->
                    "Execution limit reached and the queue of this workflow is full";
                case SESSION_QUEUE_FULL ->
                    "Execution limit reached and the queue of this session is full";
                default -> "Execution limit reached and the queue is full";
              });
        }
      }
    }
  }

  /**
   * Asks for an execution slot with a priority, for an execution that can be found later.
   *
   * @param sessionId the session
   * @param workflowId the workflow
   * @param priority higher is admitted first when starts have to wait
   * @param executionId the execution asking, so {@link #changePriority} can find it while it waits
   * @return the slot at once if there is room, otherwise a Mono that waits for one
   */
  public Admission acquire(
      final String sessionId,
      final String workflowId,
      final int priority,
      @Nullable final String executionId) {
    return admit(sessionId, workflowId, priority, executionId, false, null);
  }

  /**
   * Asks for a slot for a new start, which counts against {@code
   * yukta.execution.max-starts-per-minute}. The token is taken last, once the start has a slot or a
   * queue place, so a start that is refused for another reason does not use one up.
   *
   * @param sessionId the session
   * @param workflowId the workflow
   * @param priority higher is admitted first when starts have to wait
   * @param executionId the execution asking
   * @return the slot at once if there is room, otherwise a Mono that waits for one
   */
  public Admission acquireStart(
      final String sessionId,
      final String workflowId,
      final int priority,
      final String executionId) {
    return acquireStart(sessionId, workflowId, priority, executionId, null);
  }

  /**
   * The same, for a start that also claims its workflow's concurrency key.
   *
   * @param sessionId the session
   * @param workflowId the workflow
   * @param priority higher is admitted first when starts have to wait
   * @param executionId the execution asking
   * @param claim what the start claims of its workflow's admission settings, or null for none
   * @return the slot at once if there is room, otherwise a Mono that waits for one
   */
  public Admission acquireStart(
      final String sessionId,
      final String workflowId,
      final int priority,
      final String executionId,
      @Nullable final Claims claim) {
    return admit(sessionId, workflowId, priority, executionId, true, claim);
  }

  private Admission admit(
      final String sessionId,
      final String workflowId,
      final int priority,
      @Nullable final String executionId,
      final boolean countsAgainstRate,
      @Nullable final Claims claim) {
    assertLeader();
    final WorkflowKey key = new WorkflowKey(sessionId, workflowId);
    synchronized (lock) {
      final ExecutionRejectedException unavailable = unavailable();
      if (unavailable != null) {
        return refused(unavailable);
      }
      final boolean fits = fits(key, claim);
      final RejectReason reason = fits ? null : cannotQueue(key, claim);
      if (reason != null) {
        return refused(
            refusal(
                reason,
                reason == RejectReason.KEY_LIMIT
                    ? "Concurrency limit of this key reached"
                    : "Execution limit reached"));
      }
      if (countsAgainstRate && !startRate.tryAcquire(key)) {
        return refused(
            refusal(RejectReason.RATE_LIMIT, "Too many starts of this workflow per minute"));
      }
      if (fits) {
        return new Admission(true, Mono.just(take(key, claim)));
      }
      final Waiter waiter =
          new Waiter(
              key,
              executionId,
              new AtomicInteger(priority),
              Sinks.one(),
              new AtomicReference<>(),
              claim);
      queue.add(waiter);
      wakeForThrottles();
      final Mono<Permit> grant = waiter.grant().asMono().doOnCancel(() -> abandon(waiter));
      return new Admission(
          false,
          queueTimeout.isPositive()
              ? grant
                  .timeout(queueTimeout)
                  .onErrorMap(
                      TimeoutException.class,
                      _ -> {
                        count(RejectReason.QUEUE_TIMEOUT);
                        return new QueueTimeoutException(
                            "Waited " + queueTimeout + " for an execution slot");
                      })
              : grant,
          false,
          () -> abandon(waiter));
    }
  }

  /**
   * Asks for a slot for a restart or resume, which counts against {@code
   * yukta.execution.max-starts-per-minute} like a new start (so a loop of restarts is limited too);
   * a refused one is returned as a refused admission, like any other refusal.
   *
   * @param sessionId the session
   * @param workflowId the workflow
   * @param priority higher is admitted first when starts have to wait
   * @param executionId the execution asking
   * @return the slot at once if there is room, otherwise a Mono that waits for one
   */
  public Admission acquireRerun(
      final String sessionId,
      final String workflowId,
      final int priority,
      final String executionId) {
    return acquireRerun(sessionId, workflowId, priority, executionId, null);
  }

  /**
   * The same, for a restart or resume that also claims its workflow's concurrency key.
   *
   * @param sessionId the session
   * @param workflowId the workflow
   * @param priority higher is admitted first when starts have to wait
   * @param executionId the execution asking
   * @param claim what the start claims of its workflow's admission settings, or null for none
   * @return the slot at once if there is room, otherwise a Mono that waits for one
   */
  public Admission acquireRerun(
      final String sessionId,
      final String workflowId,
      final int priority,
      final String executionId,
      @Nullable final Claims claim) {
    return admit(sessionId, workflowId, priority, executionId, true, claim);
  }

  /**
   * Takes a slot at once for a run that replaces a live one (a restart of a run that is still
   * going), even over the limits: the caller stops the old run right after, which frees its slot.
   * Asking normally would be refused at the limit after the old run was already told to stop. It is
   * still refused while the server shuts down, recovers or drains.
   *
   * @param sessionId the session
   * @param workflowId the workflow
   * @param claim what the run claims of its workflow's admission settings, or null for none
   * @return the slot, or a refused admission
   */
  public Admission transfer(
      final String sessionId, final String workflowId, @Nullable final Claims claim) {
    assertLeader();
    final WorkflowKey key = new WorkflowKey(sessionId, workflowId);
    synchronized (lock) {
      final ExecutionRejectedException unavailable = unavailable();
      return unavailable != null
          ? refused(unavailable)
          : new Admission(true, Mono.just(take(key, claim)));
    }
  }

  /**
   * Number of executions currently holding a slot.
   *
   * @return the running count
   */
  public int running() {
    synchronized (lock) {
      return runningTotal;
    }
  }

  /**
   * Starts or stops refusing new starts, so the server can be swapped without cutting a run off.
   * Runs already admitted, and the starts already waiting, carry on; a child of a running parent is
   * still let through.
   *
   * @param value true to refuse new starts, false to admit them again
   */
  public void setDraining(final boolean value) {
    synchronized (lock) {
      draining = value;
    }
    log.atInfo().addKeyValue("draining", value).log("Execution drain changed");
  }

  /**
   * Whether new starts are being refused for a swap.
   *
   * @return true while draining
   */
  public boolean isDraining() {
    synchronized (lock) {
      return draining;
    }
  }

  /**
   * Number of starts waiting for a slot.
   *
   * @return the queue length
   */
  public int queued() {
    synchronized (lock) {
      return queue.size();
    }
  }

  /**
   * An admission for a child run. It takes no slot, so a parent that waits for its children cannot
   * starve them, but with {@code yukta.execution.max-concurrent-children} set only that many may be
   * alive at once; one more is refused (not queued: a queue of children that parents wait on can
   * deadlock), and its sub-workflow node fails, which {@code engine.retry} or {@code onError} can
   * handle.
   *
   * @return an immediate admission, or a refused one when the child limit is reached
   */
  public Admission borrowed() {
    if (maxChildren > 0 && liveChildren.incrementAndGet() > maxChildren) {
      liveChildren.decrementAndGet();
      return refused(refusal(RejectReason.LIMIT, "Child run limit reached"));
    }
    return new Admission(true, Mono.just(new Permit(null, maxChildren > 0, null)));
  }

  /**
   * Changes the limits while running. Raising them admits waiting starts at once; lowering them
   * lets running executions finish.
   *
   * @param maxConcurrent global limit, 0 for none
   * @param maxPerWorkflow per-workflow limit, 0 for none
   */
  public void setLimits(final int maxConcurrent, final int maxPerWorkflow) {
    final List<Waiter> admitted;
    synchronized (lock) {
      this.maxConcurrent = Math.max(0, maxConcurrent);
      this.maxPerWorkflow = Math.max(0, maxPerWorkflow);
      admitted = admitWaiting();
    }
    grant(admitted);
  }

  /**
   * The limits in force and the slots in use, read together under the lock.
   *
   * @return a consistent snapshot
   */
  public SchedulerLimits limits() {
    synchronized (lock) {
      return new SchedulerLimits(
          maxConcurrent, maxPerWorkflow, runningTotal, queue.size(), queueCapacity);
    }
  }

  /**
   * Changes the priority of a start that is waiting for a slot; it moves behind the starts of
   * higher or equal priority that were already waiting.
   *
   * @param executionId the waiting execution
   * @param priority the new priority
   * @return true if the execution was waiting, false if it is running, finished or unknown
   */
  public boolean changePriority(final String executionId, final int priority) {
    synchronized (lock) {
      final Waiter waiter = queue.byExecution(executionId);
      if (waiter == null) {
        return false;
      }
      queue.remove(waiter);
      waiter.priority().set(priority);
      queue.add(waiter);
      return true;
    }
  }

  /**
   * Reads the priority of a start from its payload.
   *
   * @param payload the start payload
   * @return the priority, 0 if absent or not a number
   */
  public static int priorityOf(final Map<String, Object> payload) {
    return payload != null && payload.get(PRIORITY_KEY) instanceof Number number
        ? number.intValue()
        : 0;
  }

  /**
   * Refuses every start, restart and resume until the returned handle is run: for a step that must
   * finish before any run is admitted, such as recovering the run history or reloading the
   * idempotency keys at start-up (a run admitted earlier could be marked aborted, or a repeated
   * start get through). Holds add up; each handle works once.
   *
   * @return releases the hold
   */
  public Runnable holdStarts() {
    startHolds.incrementAndGet();
    final AtomicBoolean released = new AtomicBoolean();
    return () -> {
      if (released.compareAndSet(false, true)) {
        startHolds.decrementAndGet();
      }
    };
  }

  /** The refusal for every start while the server shuts down or drains, or null when it admits. */
  @Nullable
  private ExecutionRejectedException unavailable() {
    if (closed) {
      return refusal(RejectReason.SHUTDOWN, "The server is shutting down");
    }
    if (startHolds.get() > 0) {
      return refusal(RejectReason.RECOVERING, "The server is recovering, try again shortly");
    }
    return draining ? refusal(RejectReason.DRAINING, DRAINING_MESSAGE) : null;
  }

  private static Admission refused(final ExecutionRejectedException error) {
    return new Admission(true, Mono.error(error), true);
  }

  /** Only the leader admits runs; a standby refuses them (HTTP 503). */
  private void assertLeader() {
    if (!election.isLeader()) {
      count(RejectReason.NOT_LEADER);
      throw new NotLeaderException();
    }
  }

  /**
   * Lets the election decide whether this server admits runs; without one it always does.
   *
   * @param leaderElection the election
   */
  @Autowired(required = false)
  public void setLeaderElection(final LeaderElection leaderElection) {
    this.election = leaderElection;
  }

  /** Counts a refusal and builds its exception. */
  private ExecutionRejectedException refusal(final RejectReason reason, final String message) {
    count(reason);
    return new ExecutionRejectedException(message);
  }

  private void count(final RejectReason reason) {
    rejections.computeIfAbsent(reason, _ -> new LongAdder()).increment();
  }

  /**
   * Why a start that does not fit cannot wait either, or null if it can join the queue.
   *
   * @param key the workflow of the start
   */
  @Nullable
  private RejectReason cannotQueue(final WorkflowKey key) {
    return onLimit == OnLimit.REJECT ? RejectReason.LIMIT : noRoomToWait(key);
  }

  /**
   * The same for a start that may also be held back by its key: one held back only by its key waits
   * or is refused as the key's {@code overflow} says, not as {@code on-limit} does.
   */
  @Nullable
  private RejectReason cannotQueue(final WorkflowKey key, @Nullable final Claims claim) {
    if (claim == null || !fits(key)) {
      return cannotQueue(key);
    }
    // a throttled start always waits: its turn comes when the period has room
    final KeyClaim concurrency = claim.concurrency();
    return concurrency != null
            && !concurrencyFits(key, concurrency)
            && concurrency.overflow() == OnLimit.REJECT
        ? RejectReason.KEY_LIMIT
        : noRoomToWait(key);
  }

  /** Why a start cannot join the queue, or null if there is room for it. */
  @Nullable
  private RejectReason noRoomToWait(final WorkflowKey key) {
    if (queue.size() >= queueCapacity) {
      return RejectReason.QUEUE_FULL;
    }
    if (workflowQueueCapacity > 0 && queue.count(key) >= workflowQueueCapacity) {
      return RejectReason.WORKFLOW_QUEUE_FULL;
    }
    if (sessionQueueCapacity > 0
        && queue.countSession(key.sessionId()) >= sessionQueueCapacity) {
      return RejectReason.SESSION_QUEUE_FULL;
    }
    return null;
  }

  /**
   * How many starts were refused for a reason.
   *
   * @param reason why they were refused
   * @return the count since startup
   */
  public long rejected(final RejectReason reason) {
    final LongAdder count = rejections.get(reason);
    return count == null ? 0 : count.sum();
  }

  private boolean fits(final WorkflowKey key) {
    return (maxConcurrent == 0 || runningTotal < maxConcurrent)
        && (maxPerWorkflow == 0 || runningPerKey.getOrDefault(key, 0) < maxPerWorkflow)
        && (maxPerSession == 0
            || runningPerSession.getOrDefault(key.sessionId(), 0) < maxPerSession);
  }

  /** Whether a start fits the server's limits and what it claims: its key and its throttle. */
  private boolean fits(final WorkflowKey key, @Nullable final Claims claim) {
    if (!fits(key)) {
      return false;
    }
    if (claim == null) {
      return true;
    }
    if (!concurrencyFits(key, claim.concurrency())) {
      return false;
    }
    final ThrottleClaim throttle = claim.throttle();
    return throttle == null
        || throttles.fits(new ClaimKey(key, throttle.key()), throttle.limit(), System.nanoTime());
  }

  private boolean concurrencyFits(final WorkflowKey key, @Nullable final KeyClaim concurrency) {
    return concurrency == null
        || runningPerClaim.getOrDefault(new ClaimKey(key, concurrency.key()), 0)
            < concurrency.limit();
  }

  private Permit take(final WorkflowKey key, @Nullable final Claims claim) {
    runningTotal++;
    runningPerKey.merge(key, 1, Integer::sum);
    runningPerSession.merge(key.sessionId(), 1, Integer::sum);
    final KeyClaim concurrency = claim == null ? null : claim.concurrency();
    final ClaimKey claimed = concurrency == null ? null : new ClaimKey(key, concurrency.key());
    if (claimed != null) {
      runningPerClaim.merge(claimed, 1, Integer::sum);
    }
    final ThrottleClaim throttle = claim == null ? null : claim.throttle();
    if (throttle != null) {
      throttles.take(
          new ClaimKey(key, throttle.key()), throttle.period().toNanos(), System.nanoTime());
    }
    return new Permit(key, false, claimed);
  }

  /**
   * Makes sure the queue is woken when the first throttle window that holds back a waiting start
   * opens; nothing else would wake it, since no run ending frees a throttle. Called with the lock.
   */
  private void wakeForThrottles() {
    final long now = System.nanoTime();
    long soonest = Long.MAX_VALUE;
    // ponytail: scans the whole queue on each enqueue and admit; index throttled waiters if the
    // queue grows into the thousands
    for (final var group : queue.groups()) {
      for (final Waiter waiter : group) {
        final Claims claim = waiter.claim();
        final ThrottleClaim throttle = claim == null ? null : claim.throttle();
        if (throttle != null) {
          final long wait = throttleWaitNanos(waiter, throttle, now);
          if (wait > 0) {
            soonest = Math.min(soonest, now + wait);
          }
        }
      }
    }
    if (soonest < throttleWakeAt) {
      throttleWakeAt = soonest;
      timers.schedule(this::throttleWindowOpened, soonest - now, TimeUnit.NANOSECONDS);
    }
  }

  /** How long the throttle holds back a waiting start; 0 if it fits now. */
  private long throttleWaitNanos(
      final Waiter waiter, final ThrottleClaim throttle, final long now) {
    return throttles.waitNanos(new ClaimKey(waiter.key(), throttle.key()), throttle.limit(), now);
  }

  /** A throttle window opened: admits the waiting starts that fit now. */
  private void throttleWindowOpened() {
    final List<Waiter> admitted;
    synchronized (lock) {
      throttleWakeAt = Long.MAX_VALUE;
      admitted = admitWaiting();
    }
    grant(admitted);
  }

  private void free(final WorkflowKey key, @Nullable final ClaimKey claimed) {
    final List<Waiter> admitted;
    synchronized (lock) {
      runningTotal--;
      runningPerKey.computeIfPresent(key, (_, count) -> count > 1 ? count - 1 : null);
      runningPerSession.computeIfPresent(
          key.sessionId(), (_, count) -> count > 1 ? count - 1 : null);
      if (claimed != null) {
        runningPerClaim.computeIfPresent(claimed, (_, count) -> count > 1 ? count - 1 : null);
      }
      admitted = admitWaiting();
      if (closed && runningTotal == 0) {
        drained.tryEmitEmpty();
      }
    }
    grant(admitted);
  }

  /**
   * Grants slots to waiting starts that fit: highest priority first, and within a priority the
   * session with the fewest running executions first (oldest first on a tie), so one busy session
   * cannot starve the others. Called with the lock held; the caller hands the slots over with
   * {@link #grant} once it has let go of the lock.
   *
   * @return the starts that now hold a slot
   */
  private List<Waiter> admitWaiting() {
    final List<Waiter> admitted = new ArrayList<>();
    Waiter next = nextToAdmit();
    while (next != null) {
      queue.remove(next);
      next.granted().set(take(next.key(), next.claim()));
      admitted.add(next);
      next = nextToAdmit();
    }
    wakeForThrottles();
    return admitted;
  }

  /**
   * Tells the starts that were admitted. A subscriber runs here, on the caller's thread, and may
   * start another execution, so this must happen outside the lock.
   */
  private static void grant(final List<Waiter> admitted) {
    admitted.forEach(waiter -> waiter.grant().tryEmitValue(waiter.granted().get()));
  }

  /** The waiting start that fits and goes first, or null if none fits. */
  @Nullable
  private Waiter nextToAdmit() {
    Waiter best = null;
    int bestRunning = 0;
    for (final var group : queue.groups()) {
      for (final Waiter waiter : group) {
        if (!fits(waiter.key(), waiter.claim())) {
          continue;
        }
        final int running = runningPerSession.getOrDefault(waiter.key().sessionId(), 0);
        if (best == null || running < bestRunning) {
          best = waiter;
          bestRunning = running;
        }
      }
      // groups come highest priority first, so a lower one never beats a fit found here
      if (best != null) {
        return best;
      }
    }
    return null;
  }

  /** Called when a waiting start is cancelled; gives back a slot it was granted in the meantime. */
  private void abandon(final Waiter waiter) {
    synchronized (lock) {
      if (queue.remove(waiter)) {
        return;
      }
    }
    // Granted between the cancel and now (or never granted, if shutdown refused it).
    final Permit granted = waiter.granted().get();
    if (granted != null) {
      granted.release();
    }
  }

  @Override
  public void start() {
    synchronized (lock) {
      // A stopped scheduler can be started again (Spring pauses and resumes cached test contexts).
      closed = false;
      started = true;
      // a sink completes once, so each run of the scheduler needs its own
      drained = Sinks.empty();
    }
  }

  @Override
  public void stop() {
    stop(() -> {});
  }

  @Override
  public void stop(final Runnable callback) {
    final Sinks.Empty<Void> signal;
    final boolean idle;
    final List<Waiter> refused = new ArrayList<>();
    synchronized (lock) {
      signal = drained;
      closed = true;
      started = false;
      queue.drain(refused::add);
      idle = runningTotal == 0;
      if (!idle) {
        log.atInfo()
            .addKeyValue("running", runningTotal)
            .addKeyValue("timeout", shutdownTimeout)
            .log("Waiting for running executions to finish");
      }
    }
    // A waiter's subscriber runs its teardown on this thread, so it is told outside the lock.
    refused.forEach(waiter ->
        waiter.grant().tryEmitError(new ExecutionRejectedException("The server is shutting down")));
    // Spring's callback runs outside the lock
    if (idle) {
      callback.run();
      return;
    }
    signal
        .asMono()
        .timeout(shutdownTimeout)
        .onErrorResume(_ -> {
          log.atWarn().addKeyValue("running", running()).log("Shutdown timeout, giving up");
          return Mono.empty();
        })
        .doFinally(_ -> callback.run())
        .subscribe();
  }

  @Override
  public boolean isRunning() {
    synchronized (lock) {
      return started;
    }
  }

  @Override
  public int getPhase() {
    return Integer.MAX_VALUE - 100;
  }

  /** Why a start was refused. */
  public enum RejectReason {
    SHUTDOWN,
    LIMIT,
    QUEUE_FULL,
    WORKFLOW_QUEUE_FULL,
    /** The session already had {@code queue-capacity-per-session} starts waiting. */
    SESSION_QUEUE_FULL,
    QUEUE_TIMEOUT,
    NOT_LEADER,
    RATE_LIMIT,
    DRAINING,
    RECOVERING,
    /** The start's concurrency key was at its limit and its overflow is {@code REJECT}. */
    KEY_LIMIT
  }

  /**
   * A start's claim on its workflow's concurrency key ({@code admission.concurrency}).
   *
   * @param key the key the start's payload resolved to
   * @param limit how many runs with the key may run at once
   * @param overflow what the start does when the key is at its limit
   */
  public record KeyClaim(String key, int limit, OnLimit overflow) {}

  /**
   * A start's claim on its workflow's throttle ({@code admission.throttle}).
   *
   * @param key the key the start's payload resolved to (empty for the whole workflow)
   * @param limit how many starts with the key may be admitted per period
   * @param period the period
   */
  public record ThrottleClaim(String key, int limit, Duration period) {}

  /**
   * What a start claims of its workflow's admission settings.
   *
   * @param concurrency its concurrency key, or null for none
   * @param throttle its throttle, or null for none
   */
  public record Claims(@Nullable KeyClaim concurrency, @Nullable ThrottleClaim throttle) {}

  /** A concurrency key of one workflow. */
  private record ClaimKey(WorkflowKey workflow, String key) {}

  /** A claim on one execution slot; release it when the execution ends. */
  public final class Permit {
    /** The workflow the slot was taken for; null for a borrowed one, which holds nothing. */
    private final @Nullable WorkflowKey key;

    /** Makes releasing idempotent. */
    private final AtomicBoolean released = new AtomicBoolean();

    /** True for a counted child run. */
    private final boolean child;

    /** The concurrency key the slot was taken under, or null for none. */
    private final @Nullable ClaimKey claimed;

    private Permit(final WorkflowKey key, final boolean child, final ClaimKey claimed) {
      this.key = key;
      this.child = child;
      this.claimed = claimed;
    }

    /** Gives the slot back and admits the next waiting start that fits. */
    public void release() {
      if (released.compareAndSet(false, true)) {
        if (child) {
          liveChildren.decrementAndGet();
        } else if (key != null) {
          free(key, claimed);
        }
      }
    }
  }

  /**
   * Outcome of asking for a slot.
   *
   * @param immediate true if the slot was granted without waiting
   * @param permit emits the permit, once granted
   * @param refused true if the start was refused, in which case {@code permit} errors with why
   * @param leave takes a waiting start out of the queue, or gives back the slot it was granted
   *     meanwhile
   */
  public record Admission(boolean immediate, Mono<Permit> permit, boolean refused, Runnable leave) {

    /**
     * An admission that was not refused.
     *
     * @param immediate true if the slot was granted without waiting
     * @param permit emits the permit, once granted
     */
    public Admission(final boolean immediate, final Mono<Permit> permit) {
      this(immediate, permit, false, () -> {});
    }

    /**
     * An admission with nothing to leave.
     *
     * @param immediate true if the slot was granted without waiting
     * @param permit emits the permit, once granted
     * @param refused true if the start was refused
     */
    public Admission(final boolean immediate, final Mono<Permit> permit, final boolean refused) {
      this(immediate, permit, refused, () -> {});
    }

    /**
     * Gives the slot back (or leaves the queue) when the run it was taken for cannot use it. Safe
     * to call after the permit was released: a permit releases once.
     */
    public void giveBack() {
      if (immediate) {
        permit.subscribe(Permit::release, _ -> {});
      } else {
        // Subscribing would keep the waiter queued (and, with a queue timeout, book a false
        // QUEUE_TIMEOUT for a run that was only cancelled): leave the queue instead.
        leave.run();
      }
    }
  }

  /**
   * Child runs alive now (counted only when a child limit is set).
   *
   * @return the count
   */
  public int childrenAlive() {
    return liveChildren.get();
  }

  /**
   * The per-workflow limit now in force.
   *
   * @return the limit, 0 for none
   */
  public int perWorkflowLimit() {
    synchronized (lock) {
      return maxPerWorkflow;
    }
  }

  /**
   * Caps how many starts of one session may wait, so one session cannot fill the whole queue.
   *
   * @param capacity waiting starts per session, 0 for no extra limit
   */
  public void setQueueCapacityPerSession(final int capacity) {
    synchronized (lock) {
      this.sessionQueueCapacity = Math.max(0, capacity);
    }
  }

  /**
   * Limits starts per workflow and minute, restarts and resumes included, whoever asks: REST, MCP,
   * triggers, scheduled runs or supervisors. A restart of a live run hands its slot over and takes
   * no token.
   *
   * @param perMinute starts per workflow and minute, 0 for no limit
   */
  public void setMaxStartsPerMinute(final int perMinute) {
    this.startRate = new CallRateLimiter(perMinute);
  }
}
