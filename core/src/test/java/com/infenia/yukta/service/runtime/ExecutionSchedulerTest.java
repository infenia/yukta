// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.infenia.yukta.model.control.OnLimit;
import com.infenia.yukta.model.control.SchedulerLimits;
import com.infenia.yukta.service.ExecutionRejectedException;
import com.infenia.yukta.service.runtime.ExecutionScheduler.Admission;
import com.infenia.yukta.service.runtime.ExecutionScheduler.Permit;
import com.infenia.yukta.testsupport.ExpectedErrorLog;
import com.infenia.yukta.testsupport.YuktaSettings;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Subscription;
import reactor.core.CoreSubscriber;
import reactor.core.publisher.BaseSubscriber;
import reactor.test.StepVerifier;

@NoArgsConstructor
@SuppressWarnings({"PMD.TooManyMethods", "PMD.GodClass"})
@ExpectedErrorLog("dropped error: .*ErrorCallbackNotImplemented")
class ExecutionSchedulerTest {

  private static final String LATE = "late";

  private static ExecutionScheduler scheduler(
      final int global, final int perWorkflow, final int queue, final OnLimit onLimit) {
    return ExecutionSchedulerFixture.create(
        global, perWorkflow, queue, onLimit, Duration.ofMillis(300));
  }

  private static Permit granted(final Admission admission) {
    return admission.permit().block(Duration.ofSeconds(2));
  }

  @Test
  void settingsSetTheGlobalLimit() {
    final ExecutionScheduler fromSettings =
        new ExecutionScheduler(YuktaSettings.bind(Map.of("yukta.execution.max-concurrent", "1")));

    granted(fromSettings.acquire("s1", "w1", 0, null));

    assertThat(fromSettings.running()).isEqualTo(1);
  }

  @Test
  void givingBackAnAdmissionFreesItsSlotOnceAndLeavesTheQueue() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 5, OnLimit.QUEUE);
    final Admission first = scheduler.acquire("s1", "w1", 0, null);
    final Admission waiting = scheduler.acquire("s1", "w1", 0, null);

    first.giveBack();
    first.giveBack();
    assertThat(scheduler.running()).isEqualTo(1); // the waiting one took the freed slot

    waiting.giveBack();
    assertThat(scheduler.running()).isZero();
  }

  @Test
  void givingBackQueuedAdmissionLeavesTheQueueAtOnce() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 5, OnLimit.QUEUE);
    granted(scheduler.acquire("s1", "w1", 0, null));
    final Admission waiting = scheduler.acquire("s1", "w1", 0, null);
    assertThat(scheduler.queued()).isEqualTo(1);

    waiting.giveBack();

    // not waiting for a slot that will come (or a timeout that would book a false refusal)
    assertThat(scheduler.queued()).isZero();
    assertThat(scheduler.running()).isEqualTo(1);
  }

  @Test
  void childRunsAreBoundedByTheChildLimit() {
    final ExecutionScheduler scheduler = scheduler(0, 0, 0, OnLimit.REJECT);
    org.springframework.test.util.ReflectionTestUtils.setField(scheduler, "maxChildren", 2);

    final ExecutionScheduler.Admission first = scheduler.borrowed();
    scheduler.borrowed();
    assertThat(scheduler.borrowed().refused()).isTrue();
    assertThat(scheduler.childrenAlive()).isEqualTo(2);

    Objects.requireNonNull(first.permit().block()).release();
    assertThat(scheduler.borrowed().refused()).isFalse();
  }

  @Test
  void noLimits_admitsEverythingAtOnce() {
    final ExecutionScheduler scheduler = scheduler(0, 0, 100, OnLimit.QUEUE);

    for (int i = 0; i < 50; i++) {
      assertThat(scheduler.acquire("s", "w", 0, null).immediate()).isTrue();
    }
    assertThat(scheduler.running()).isEqualTo(50);
  }

  @Test
  void globalLimit_queuesTheOverflow_andAdmitsInOrderAsSlotsFree() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 10, OnLimit.QUEUE);
    final Permit first = granted(scheduler.acquire("s", "w1", 0, null));
    final Admission second = scheduler.acquire("s", "w2", 0, null);
    final Admission third = scheduler.acquire("s", "w3", 0, null);

    assertThat(second.immediate()).isFalse();
    assertThat(scheduler.running()).isEqualTo(1);
    assertThat(scheduler.queued()).isEqualTo(2);

    final AtomicBoolean secondGranted = new AtomicBoolean();
    final AtomicBoolean thirdGranted = new AtomicBoolean();
    second.permit().subscribe(_ -> secondGranted.set(true));
    third.permit().subscribe(_ -> thirdGranted.set(true));

    first.release();
    assertThat(secondGranted).isTrue();
    assertThat(thirdGranted).isFalse();
    assertThat(scheduler.queued()).isEqualTo(1);
  }

  @Test
  void perWorkflowLimit_letsOtherWorkflowsOvertakeBlockedOne() {
    final ExecutionScheduler scheduler = scheduler(0, 1, 10, OnLimit.QUEUE);
    final Permit firstOfA = granted(scheduler.acquire("s", "a", 0, null));
    final Admission secondOfA = scheduler.acquire("s", "a", 0, null);
    final Admission firstOfB = scheduler.acquire("s", "b", 0, null);

    assertThat(secondOfA.immediate()).isFalse();
    assertThat(firstOfB.immediate()).isTrue();
    firstOfA.release();
    assertThat(granted(secondOfA)).isNotNull();
  }

  @Test
  void rejectPolicy_refusesWhatDoesNotFit() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 10, OnLimit.REJECT);
    granted(scheduler.acquire("s", "w", 0, null));

    assertThatThrownBy(() -> scheduler.assertCanAccept("s", "w"))
        .isInstanceOf(ExecutionRejectedException.class)
        .hasMessage("Execution limit reached");
    StepVerifier.create(scheduler.acquire("s", "w", 0, null).permit())
        .expectError(ExecutionRejectedException.class)
        .verify();
  }

  @Test
  void queueFull_refusesFurtherStarts() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 1, OnLimit.QUEUE);
    granted(scheduler.acquire("s", "w", 0, null));
    scheduler.acquire("s", "w", 0, null);

    assertThatThrownBy(() -> scheduler.assertCanAccept("s", "w"))
        .hasMessage("Execution limit reached and the queue is full");
    StepVerifier.create(scheduler.acquire("s", "w", 0, null).permit())
        .expectError(ExecutionRejectedException.class)
        .verify();
  }

  @Test
  void assertCanAccept_passesWhileThereIsRoomOrQueueSpace() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 1, OnLimit.QUEUE);

    scheduler.assertCanAccept("s", "w");
    granted(scheduler.acquire("s", "w", 0, null));
    scheduler.assertCanAccept("s", "w");
  }

  @Test
  void limits_reportsTheLimitsInForceAndTheSlotsInUse() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 10, OnLimit.QUEUE);
    final Permit running = granted(scheduler.acquire("s", "w", 0, null));
    scheduler.acquire("s", "w", 0, null);

    assertThat(scheduler.limits()).isEqualTo(new SchedulerLimits(1, 0, 1, 1, 10));

    scheduler.setLimits(5, 2);
    assertThat(scheduler.limits()).isEqualTo(new SchedulerLimits(5, 2, 2, 0, 10));
    running.release();
  }

  @Test
  void startRate_refusesStartsOverTheLimitPerWorkflow_andCountsThem() {
    final ExecutionScheduler scheduler = scheduler(0, 0, 10, OnLimit.QUEUE);
    scheduler.setMaxStartsPerMinute(2);

    assertThat(scheduler.acquireStart("s", "w", 0, "e1").refused()).isFalse();
    assertThat(scheduler.acquireStart("s", "w", 0, "e2").refused()).isFalse();
    assertThat(scheduler.acquireStart("s", "other", 0, "e3").refused()).isFalse();

    final Admission third = scheduler.acquireStart("s", "w", 0, "e4");
    assertThat(third.refused()).isTrue();
    StepVerifier.create(third.permit())
        .expectErrorMessage("Too many starts of this workflow per minute")
        .verify();
    assertThat(scheduler.rejected(ExecutionScheduler.RejectReason.RATE_LIMIT)).isEqualTo(1);
  }

  @Test
  void startRate_notSpentByStartRefusedElsewhere() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 10, OnLimit.REJECT);
    scheduler.setMaxStartsPerMinute(2);
    final Admission first = scheduler.acquireStart("s", "w", 0, "e1");

    // refused for the limit: no token is used
    assertThat(scheduler.acquireStart("s", "w", 0, "e2").refused()).isTrue();
    assertThat(scheduler.acquireStart("s", "w", 0, "e3").refused()).isTrue();
    assertThat(scheduler.rejected(ExecutionScheduler.RejectReason.RATE_LIMIT)).isZero();
    first.giveBack();
    assertThat(scheduler.acquireStart("s", "w", 0, "e4").refused()).isFalse();
  }

  @Test
  void assertCanAccept_takesNoStartRateToken() {
    final ExecutionScheduler scheduler = scheduler(0, 0, 10, OnLimit.QUEUE);
    scheduler.setMaxStartsPerMinute(1);

    scheduler.assertCanAccept("s", "w");
    scheduler.assertCanAccept("s", "w");

    assertThat(scheduler.acquireStart("s", "w", 0, "e1").refused()).isFalse();
  }

  @Test
  void startRate_isPerSession_soTwoSessionsDoNotShareBucket() {
    final ExecutionScheduler scheduler = scheduler(0, 0, 10, OnLimit.QUEUE);
    scheduler.setMaxStartsPerMinute(1);

    scheduler.acquireStart("s1", "build", 0, "e1");

    assertThat(scheduler.acquireStart("s2", "build", 0, "e2").refused()).isFalse();
  }

  @Test
  void startRate_countsRestartsAndResumesWithNewStarts() {
    final ExecutionScheduler scheduler = scheduler(0, 0, 10, OnLimit.QUEUE);
    scheduler.setMaxStartsPerMinute(2);

    assertThat(scheduler.acquireStart("s", "w", 0, "e0").refused()).isFalse();
    assertThat(scheduler.acquireRerun("s", "w", 0, "e1").refused()).isFalse();
    final Admission third = scheduler.acquireRerun("s", "w", 0, "e2");

    assertThat(third.refused()).isTrue();
    StepVerifier.create(third.permit()).expectError(ExecutionRejectedException.class).verify();
    assertThat(scheduler.rejected(ExecutionScheduler.RejectReason.RATE_LIMIT)).isEqualTo(1);
    assertThat(scheduler.acquireRerun("s", "other", 0, "e3").refused()).isFalse();
  }

  @Test
  void queuedStart_givesUpAfterTheQueueTimeout_andFreesItsPlace() {
    final ExecutionScheduler scheduler =
        ExecutionSchedulerFixture.create(
            1, 0, 10, OnLimit.QUEUE, Duration.ofMillis(300), Duration.ofMillis(100));
    final Permit first = granted(scheduler.acquire("s", "w", 0, null));

    StepVerifier.create(scheduler.acquire("s", "w", 0, null).permit())
        .expectError(QueueTimeoutException.class)
        .verify(Duration.ofSeconds(2));

    assertThat(scheduler.queued()).isZero();
    first.release();
    assertThat(scheduler.running()).isZero();
  }

  @Test
  void queuedStart_thatIsGrantedInTime_isNotTimedOut() {
    final ExecutionScheduler scheduler =
        ExecutionSchedulerFixture.create(
            1, 0, 10, OnLimit.QUEUE, Duration.ofMillis(300), Duration.ofSeconds(5));
    final Permit first = granted(scheduler.acquire("s", "w", 0, null));
    final var waiting = scheduler.acquire("s", "w", 0, null).permit().toFuture();

    first.release();

    assertThat(waiting).succeedsWithin(Duration.ofSeconds(1));
  }

  @Test
  void waitingStartThatIsCancelled_leavesTheQueue() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 10, OnLimit.QUEUE);
    final Permit first = granted(scheduler.acquire("s", "w", 0, null));
    final var waiting = scheduler.acquire("s", "w", 0, null).permit().subscribe(_ -> {}, _ -> {});

    waiting.dispose();

    assertThat(scheduler.queued()).isZero();
    first.release();
    assertThat(scheduler.running()).isZero();
  }

  @Test
  void slotGrantedJustBeforeTheCancel_isGivenBack() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 10, OnLimit.QUEUE);
    final Permit first = granted(scheduler.acquire("s", "w", 0, null));
    final BaseSubscriber<Permit> waiting =
        new BaseSubscriber<>() {
          @Override
          protected void hookOnSubscribe(final Subscription subscription) {
            // no demand yet: the grant is held back until the subscriber asks for it
          }
        };
    scheduler.acquire("s", "w", 0, null).permit().subscribe(waiting);

    // the slot is granted to the waiter, then the waiter goes away before taking it
    first.release();
    assertThat(scheduler.running()).isEqualTo(1);
    waiting.cancel();

    assertThat(scheduler.running()).isZero();
  }

  @Test
  void releasingTwice_onlyFreesOneSlot() {
    final ExecutionScheduler scheduler = scheduler(2, 0, 10, OnLimit.QUEUE);
    final Permit one = granted(scheduler.acquire("s", "w", 0, null));
    granted(scheduler.acquire("s", "w", 0, null));

    one.release();
    one.release();

    assertThat(scheduler.running()).isEqualTo(1);
  }

  @Test
  void shutdown_refusesNewAndQueuedStarts_andWaitsForRunningOnes() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 10, OnLimit.QUEUE);
    scheduler.start();
    assertThat(scheduler.isRunning()).isTrue();
    final Permit running = granted(scheduler.acquire("s", "w", 0, null));
    final var queued = scheduler.acquire("s", "w", 0, null).permit().materialize().toFuture();
    final AtomicBoolean stopped = new AtomicBoolean();

    scheduler.stop(() -> stopped.set(true));

    assertThat(scheduler.isRunning()).isFalse();
    assertThat(stopped).isFalse();
    assertThat(queued).isDone();
    assertThatThrownBy(() -> scheduler.assertCanAccept("s", "w"))
        .hasMessage("The server is shutting down");
    StepVerifier.create(scheduler.acquire("s", "w", 0, null).permit())
        .expectErrorMessage("The server is shutting down")
        .verify();

    running.release();
    assertThat(stopped).isTrue();
  }

  @Test
  void shutdown_givesUpAfterTheTimeout() throws InterruptedException {
    final ExecutionScheduler scheduler = scheduler(1, 0, 10, OnLimit.QUEUE);
    granted(scheduler.acquire("s", "w", 0, null));
    final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);

    scheduler.stop(done::countDown);

    assertThat(done.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
  }

  @Test
  void shutdown_withNothingRunning_completesImmediately() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 10, OnLimit.QUEUE);
    final AtomicBoolean stopped = new AtomicBoolean();

    scheduler.stop(() -> stopped.set(true));
    scheduler.stop();

    assertThat(stopped).isTrue();
    assertThat(scheduler.getPhase()).isPositive();
  }

  @Test
  void start_afterStop_admitsExecutionsAgain() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 10, OnLimit.QUEUE);

    scheduler.stop();
    assertThat(scheduler.isRunning()).isFalse();
    scheduler.start();

    assertThat(scheduler.isRunning()).isTrue();
    assertThat(granted(scheduler.acquire("s", "w", 0, null))).isNotNull();
  }

  @Test
  void shutdownAfterRestartCycle_stillWaitsForRunningExecutions() {
    final ExecutionScheduler scheduler = scheduler(0, 0, 10, OnLimit.QUEUE);
    scheduler.stop();
    scheduler.start();
    final Permit running = granted(scheduler.acquire("s", "w", 0, null));
    final AtomicBoolean stopped = new AtomicBoolean();

    scheduler.stop(() -> stopped.set(true));
    assertThat(stopped).isFalse();

    running.release();
    assertThat(stopped).isTrue();
  }

  @Test
  void shutdown_waitsUntilTheLastRunningExecutionIsDone() {
    final ExecutionScheduler scheduler = scheduler(0, 0, 10, OnLimit.QUEUE);
    final Permit one = granted(scheduler.acquire("s", "w", 0, null));
    final Permit two = granted(scheduler.acquire("s", "w", 0, null));
    final AtomicBoolean stopped = new AtomicBoolean();
    scheduler.stop(() -> stopped.set(true));

    one.release();
    assertThat(stopped).isFalse();

    two.release();
    assertThat(stopped).isTrue();
  }

  @Test
  void waiterCancelledAfterShutdownRefusedIt_hasNothingToGiveBack() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 10, OnLimit.QUEUE);
    granted(scheduler.acquire("s", "w", 0, null));
    final BaseSubscriber<Permit> waiting =
        new BaseSubscriber<>() {
          @Override
          protected void hookOnSubscribe(final Subscription subscription) {
            // no demand: the refusal is held back
          }
        };
    scheduler.acquire("s", "w", 0, null).permit().subscribe(waiting);

    scheduler.stop(() -> {});
    waiting.cancel();

    assertThat(scheduler.queued()).isZero();
    assertThat(scheduler.running()).isEqualTo(1);
  }

  @Test
  void refusedWaiterThatIsCancelledLater_hasNothingToGiveBack() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 10, OnLimit.QUEUE);
    granted(scheduler.acquire("s", "w", 0, null));
    final AtomicReference<Subscription> subscription = new AtomicReference<>();
    final AtomicReference<Throwable> refusal = new AtomicReference<>();
    scheduler
        .acquire("s", "w", 0, null)
        .permit()
        .subscribe(
            // a core subscriber keeps the upstream subscription, so cancelling after the refusal
            // still reaches the scheduler (a plain Subscriber would ignore it once terminated)
            new CoreSubscriber<>() {
              @Override
              public void onSubscribe(final Subscription s) {
                subscription.set(s);
              }

              @Override
              public void onNext(final Permit permit) {
                // never granted
              }

              @Override
              public void onError(final Throwable t) {
                refusal.set(t);
              }

              @Override
              public void onComplete() {
                // never granted
              }
            });

    scheduler.stop(() -> {});
    assertThat(refusal.get()).isInstanceOf(ExecutionRejectedException.class);
    // the subscriber goes away after it was refused: there is no slot to give back
    subscription.get().cancel();

    assertThat(scheduler.queued()).isZero();
    assertThat(scheduler.running()).isEqualTo(1);
  }

  @Test
  void giveBack_releasesTheSlotOfAnAdmissionNobodyTookUp() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 10, OnLimit.QUEUE);
    final Admission immediate = scheduler.acquire("s", "w", 0, null);
    assertThat(scheduler.running()).isEqualTo(1);
    immediate.giveBack();
    assertThat(scheduler.running()).isZero();

    final Permit first = granted(scheduler.acquire("s", "w", 0, null));
    final Admission waiting = scheduler.acquire("s", "w", 0, null);
    first.release();
    assertThat(scheduler.running()).isEqualTo(1);
    // granted while nobody listened: giving it back frees the slot again
    waiting.giveBack();
    assertThat(scheduler.running()).isZero();
  }

  @Test
  void higherPriorityWaitingStartIsAdmittedFirst() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 10, OnLimit.QUEUE);
    final Permit first = granted(scheduler.acquire("s", "w0", 0, null));
    final Admission low = scheduler.acquire("s", "w1", 0, null);
    final Admission high = scheduler.acquire("s", "w2", 5, null);
    final AtomicBoolean lowGranted = new AtomicBoolean();
    final AtomicBoolean highGranted = new AtomicBoolean();
    low.permit().subscribe(_ -> lowGranted.set(true));
    high.permit().subscribe(_ -> highGranted.set(true));

    first.release();

    assertThat(highGranted).isTrue();
    assertThat(lowGranted).isFalse();
  }

  @Test
  void raisingTheLimitAtRunTimeAdmitsWaitingStarts() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 10, OnLimit.QUEUE);
    granted(scheduler.acquire("s", "w0", 0, null));
    final AtomicBoolean granted = new AtomicBoolean();
    scheduler.acquire("s", "w1", 0, null).permit().subscribe(_ -> granted.set(true));
    assertThat(granted).isFalse();

    scheduler.setLimits(2, 0);

    assertThat(granted).isTrue();
    assertThat(scheduler.running()).isEqualTo(2);
  }

  @Test
  void priorityIsReadFromThePayload() {
    assertThat(ExecutionScheduler.priorityOf(Map.of(ExecutionScheduler.PRIORITY_KEY, 7)))
        .isEqualTo(7);
    assertThat(ExecutionScheduler.priorityOf(Map.of("yukta.priority", "x"))).isZero();
    assertThat(ExecutionScheduler.priorityOf(null)).isZero();
  }

  @Test
  void grantSubscriberStartingAnotherRun_doesNotBreakQueue() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 10, OnLimit.QUEUE);
    granted(scheduler.acquire("s", "w0", 0, null));
    scheduler
        .acquire("s", "w1", 0, null)
        .permit()
        .subscribe(_ -> scheduler.acquire("s", "w2", 0, null));
    scheduler.acquire("s", "w3", 0, null);

    scheduler.setLimits(3, 0);

    assertThat(scheduler.running()).isEqualTo(3);
    assertThat(scheduler.queued()).isEqualTo(1);
  }

  @Test
  void setPriority_movesWaitingStartAheadOfLowerPriorityOnes() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 10, OnLimit.QUEUE);
    final Permit first = granted(scheduler.acquire("s", "w", 0, null));
    final var order = new java.util.ArrayList<String>();
    scheduler.acquire("s", "w", 0, "low").permit().subscribe(p -> order.add("low"));
    scheduler.acquire("s", "w", 0, LATE).permit().subscribe(p -> order.add(LATE));

    assertThat(scheduler.changePriority(LATE, 5)).isTrue();
    first.release();

    assertThat(order).containsExactly(LATE);
  }

  @Test
  void setPriority_ofRunningOrUnknownExecution_isFalse_andCancelledMovedWaiterLeavesQueue() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 10, OnLimit.QUEUE);
    granted(scheduler.acquire("s", "w", 0, "running"));
    final var waiting = scheduler.acquire("s", "w", 0, "w1").permit().subscribe(_ -> {}, _ -> {});

    assertThat(scheduler.changePriority("running", 9)).isFalse();
    assertThat(scheduler.changePriority("ghost", 9)).isFalse();
    assertThat(scheduler.changePriority("w1", 9)).isTrue();
    waiting.dispose();

    assertThat(scheduler.queued()).isZero();
  }

  private static ExecutionScheduler governed(
      final int global, final int perSession, final int workflowQueue, final int queue) {
    return new ExecutionScheduler(
        global,
        0,
        queue,
        OnLimit.QUEUE,
        Duration.ofMillis(300),
        Duration.ZERO,
        perSession,
        workflowQueue);
  }

  @Test
  void perSessionLimit_holdsBackOneSession_whileOthersStillRun() {
    final ExecutionScheduler scheduler = governed(0, 1, 0, 10);
    granted(scheduler.acquire("a", "w1", 0, null));

    final Admission second = scheduler.acquire("a", "w2", 0, null);
    final Admission other = scheduler.acquire("b", "w1", 0, null);

    assertThat(second.immediate()).isFalse();
    assertThat(other.immediate()).isTrue();
    assertThat(scheduler.queued()).isEqualTo(1);
  }

  @Test
  void freedSlot_goesToSessionWithFewestRunning_beforeOldestWaiter() {
    final ExecutionScheduler scheduler = governed(2, 0, 0, 10);
    final Permit firstOfA = granted(scheduler.acquire("a", "w", 0, null));
    granted(scheduler.acquire("a", "w", 0, null));
    final var order = new java.util.ArrayList<String>();
    scheduler.acquire("a", "w", 0, null).permit().subscribe(p -> order.add("a"));
    scheduler.acquire("b", "w", 0, null).permit().subscribe(p -> order.add("b"));

    firstOfA.release();

    assertThat(order).containsExactly("b");
  }

  @Test
  void priority_stillBeatsFairness() {
    final ExecutionScheduler scheduler = governed(1, 0, 0, 10);
    final Permit first = granted(scheduler.acquire("a", "w", 0, null));
    final var order = new java.util.ArrayList<String>();
    scheduler.acquire("b", "w", 0, null).permit().subscribe(p -> order.add("b-low"));
    scheduler.acquire("a", "w", 5, null).permit().subscribe(p -> order.add("a-high"));

    first.release();

    assertThat(order).containsExactly("a-high");
  }

  @Test
  void workflowQueueCapacity_refusesOnlyThatWorkflow_andCountsTheReason() {
    final ExecutionScheduler scheduler = governed(1, 0, 1, 10);
    granted(scheduler.acquire("s", "w", 0, null));
    scheduler.acquire("s", "w", 0, null);

    assertThatThrownBy(() -> scheduler.assertCanAccept("s", "w"))
        .isInstanceOf(ExecutionRejectedException.class)
        .hasMessageContaining("queue of this workflow is full");
    StepVerifier.create(scheduler.acquire("s", "w", 0, null).permit())
        .expectError(ExecutionRejectedException.class)
        .verify();
    scheduler.assertCanAccept("s", "other");

    assertThat(scheduler.rejected(ExecutionScheduler.RejectReason.WORKFLOW_QUEUE_FULL))
        .isEqualTo(2);
  }

  @Test
  void sessionQueueCapacity_sessionThatFillsItsShare_leavesRoomForTheOthers() {
    final ExecutionScheduler scheduler = governed(1, 0, 0, 10);
    scheduler.setQueueCapacityPerSession(2);
    granted(scheduler.acquire("a", "w1", 0, null));
    scheduler.acquire("a", "w1", 0, null);
    scheduler.acquire("a", "w2", 0, null);

    assertThatThrownBy(() -> scheduler.assertCanAccept("a", "w3"))
        .isInstanceOf(ExecutionRejectedException.class)
        .hasMessageContaining("queue of this session is full");
    StepVerifier.create(scheduler.acquire("a", "w3", 0, null).permit())
        .expectError(ExecutionRejectedException.class)
        .verify();
    scheduler.assertCanAccept("b", "w1");
    assertThat(scheduler.queued()).isEqualTo(2);

    assertThat(scheduler.rejected(ExecutionScheduler.RejectReason.SESSION_QUEUE_FULL))
        .isEqualTo(2);
  }

  @Test
  void rejections_areCountedByReason() {
    final ExecutionScheduler reject = scheduler(1, 0, 10, OnLimit.REJECT);
    granted(reject.acquire("s", "w", 0, null));
    reject.acquire("s", "w", 0, null).permit().subscribe(p -> {}, e -> {});
    final ExecutionScheduler full = scheduler(1, 0, 0, OnLimit.QUEUE);
    granted(full.acquire("s", "w", 0, null));
    full.acquire("s", "w", 0, null).permit().subscribe(p -> {}, e -> {});
    full.stop();
    full.acquire("s", "w", 0, null).permit().subscribe(p -> {}, e -> {});

    assertThat(reject.rejected(ExecutionScheduler.RejectReason.LIMIT)).isEqualTo(1);
    assertThat(full.rejected(ExecutionScheduler.RejectReason.QUEUE_FULL)).isEqualTo(1);
    assertThat(full.rejected(ExecutionScheduler.RejectReason.SHUTDOWN)).isEqualTo(1);
  }

  @Test
  void queueTimeout_isCounted() {
    final ExecutionScheduler scheduler =
        ExecutionSchedulerFixture.create(
            1, 0, 10, OnLimit.QUEUE, Duration.ofMillis(300), Duration.ofMillis(50));
    granted(scheduler.acquire("s", "w", 0, null));

    StepVerifier.create(scheduler.acquire("s", "w", 0, null).permit())
        .expectError(QueueTimeoutException.class)
        .verify(Duration.ofSeconds(2));

    assertThat(scheduler.rejected(ExecutionScheduler.RejectReason.QUEUE_TIMEOUT)).isEqualTo(1);
  }

  @Test
  void waitingStartsOfLowerPriorityDoNotOvertakeTheBestOne() {
    final ExecutionScheduler scheduler = scheduler(1, 0, 10, OnLimit.QUEUE);
    final Permit first = granted(scheduler.acquire("s", "w0", 0, null));
    final var order = new java.util.ArrayList<String>();
    scheduler.acquire("s", "w1", 5, null).permit().subscribe(_ -> order.add("high"));
    scheduler.acquire("s", "w2", 1, null).permit().subscribe(_ -> order.add("low"));

    first.release();

    assertThat(order).containsExactly("high");
  }

  @Test
  void standby_refusesEveryStart() {
    final ExecutionScheduler scheduler = scheduler(0, 0, 100, OnLimit.QUEUE);
    scheduler.setLeaderElection(
        new com.infenia.yukta.service.leader.LeaderElection() {
          @Override
          public boolean isLeader() {
            return false;
          }
        });

    assertThatThrownBy(() -> scheduler.assertCanAccept("s", "w"))
        .isInstanceOf(com.infenia.yukta.service.leader.NotLeaderException.class);
    assertThatThrownBy(() -> scheduler.acquire("s", "w", 0, null))
        .isInstanceOf(com.infenia.yukta.service.leader.NotLeaderException.class);
    assertThat(scheduler.running()).isZero();
  }

  @Test
  void draining_refusesNewStarts_keepsRunningOnes_andCanBeUndone() {
    final ExecutionScheduler scheduler = scheduler(0, 0, 10, OnLimit.QUEUE);
    final Permit running = granted(scheduler.acquire("s", "w", 0, null));

    scheduler.setDraining(true);

    assertThat(scheduler.isDraining()).isTrue();
    assertThat(scheduler.running()).isEqualTo(1);
    assertThatThrownBy(() -> scheduler.assertCanAccept("s", "w"))
        .isInstanceOf(ExecutionRejectedException.class)
        .hasMessageContaining("draining");
    assertThat(scheduler.acquire("s", "w", 0, null).refused()).isTrue();
    assertThat(scheduler.rejected(ExecutionScheduler.RejectReason.DRAINING)).isEqualTo(2);
    // a child run of a running parent still gets through
    assertThat(scheduler.borrowed().refused()).isFalse();

    running.release();
    scheduler.setDraining(false);
    assertThat(scheduler.acquire("s", "w", 0, null).refused()).isFalse();
  }

  @Test
  void holdStarts_refusesEveryStartUntilAllHoldsAreReleased_butNotChildren() {
    final ExecutionScheduler scheduler = scheduler(0, 0, 10, OnLimit.QUEUE);
    final Runnable first = scheduler.holdStarts();
    final Runnable second = scheduler.holdStarts();

    assertThatThrownBy(() -> scheduler.assertCanAccept("s", "w"))
        .isInstanceOf(ExecutionRejectedException.class)
        .hasMessageContaining("recovering");
    assertThat(scheduler.acquire("s", "w", 0, null).refused()).isTrue();
    assertThat(scheduler.rejected(ExecutionScheduler.RejectReason.RECOVERING)).isEqualTo(2);
    assertThat(scheduler.borrowed().refused()).isFalse();

    first.run();
    first.run(); // a handle works once
    assertThat(scheduler.acquire("s", "w", 0, null).refused()).isTrue();
    second.run();
    assertThat(scheduler.acquire("s", "w", 0, null).refused()).isFalse();
  }
}
