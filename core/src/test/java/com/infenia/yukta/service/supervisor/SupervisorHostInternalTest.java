// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.supervisor;

import static com.infenia.yukta.service.supervisor.SupervisorTestSupport.providerOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.infenia.yukta.plugin.control.ExecutionControlCommand;
import com.infenia.yukta.plugin.control.ExecutionEvent;
import com.infenia.yukta.plugin.control.SupervisorAttachment;
import com.infenia.yukta.plugin.control.SupervisorCapabilities;
import com.infenia.yukta.plugin.control.SupervisorScope;
import com.infenia.yukta.plugin.control.TaskStatus;
import com.infenia.yukta.plugin.input.InputRisk;
import com.infenia.yukta.service.control.directive.DirectiveDispatcher;
import com.infenia.yukta.service.log.InMemoryExecutionLogStore;
import com.infenia.yukta.service.review.BoundSupervisor;
import com.infenia.yukta.service.review.ExecutionEventFeed;
import com.infenia.yukta.service.review.TestSupervisor;
import com.infenia.yukta.service.sessionstore.InternalSessions;
import com.infenia.yukta.service.sessionstore.SessionConfigStore;
import com.infenia.yukta.testsupport.ExpectedErrorLog;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Events of internal sessions reach a supervisor only when it asks and names the session. */
// tearDown disposes the host while an event is still in flight to its scheduler
@ExpectedErrorLog(sometimes = "dropped error: .*Scheduler unavailable")
@SuppressWarnings({"PMD.ExcessiveImports", "PMD.AvoidDuplicateLiterals", "PMD.ShortMethodName"})
class SupervisorHostInternalTest {

  private final ExecutionEventFeed feed = new ExecutionEventFeed();

  private final SessionConfigStore configs = mock(SessionConfigStore.class);

  private SupervisorHost supervisorHost;

  private static TestSupervisor watcher(final List<String> seen) {
    return new TestSupervisor() {
      @Override
      public String id() {
        return "w";
      }

      @Override
      public Flux<ExecutionControlCommand> supervise(final Flux<ExecutionEvent> events) {
        return events
            .doOnNext(event -> seen.add(String.valueOf(event.sessionId())))
            .thenMany(Flux.empty());
      }
    };
  }

  private static ExecutionEvent in(final String session) {
    return new ExecutionEvent.WorkflowStatusChanged(
        "e-" + session, session, "wf", TaskStatus.RUNNING, Instant.now());
  }

  private SupervisorHost host() {
    when(configs.getTags("sys")).thenReturn(Mono.just(Map.of(InternalSessions.TAG, "true")));
    when(configs.getTags("main")).thenReturn(Mono.just(Map.of()));
    final SupervisorHost created =
        SupervisorHostFixture.create(
            providerOf(),
            feed,
            mock(DirectiveDispatcher.class),
            new InMemoryExecutionLogStore(),
            new SimpleMeterRegistry(),
            false,
            20,
            1000);
    created.setInternalSessions(new InternalSessions(configs));
    created.start();
    supervisorHost = created;
    return created;
  }

  private void attach(
      final SupervisorHost created,
      final List<String> seen,
      final SupervisorScope scope,
      final boolean observe) {
    created.attach(
        new BoundSupervisor(
            new SupervisorAttachment("b", "p", scope, true),
            watcher(seen),
            false,
            new SupervisorCapabilities(SupervisorCapabilities.ALL_COMMANDS, false, InputRisk.LOW),
            observe));
  }

  private void publishBoth() {
    feed.publish(in("sys"));
    feed.publish(in("main"));
  }

  @AfterEach
  void tearDown() {
    if (supervisorHost != null) {
      supervisorHost.stop();
    }
  }

  @Test
  void supervisorDoesNotSeeInternalSessionsByDefault() {
    final List<String> seen = new CopyOnWriteArrayList<>();
    attach(host(), seen, new SupervisorScope.Workflow("wf", null), false);

    Awaitility.await()
        .atMost(3, TimeUnit.SECONDS)
        .untilAsserted(() -> {
          publishBoth();
          assertThat(seen).contains("main");
        });
    assertThat(seen).doesNotContain("sys");
  }

  @Test
  void eventsWithoutSessionAreNotHiddenAsInternal() {
    final List<String> seen = new CopyOnWriteArrayList<>();
    attach(host(), seen, new SupervisorScope.Server(), false);

    Awaitility.await()
        .atMost(3, TimeUnit.SECONDS)
        .untilAsserted(() -> {
          feed.publish(
              new ExecutionEvent.ControlOutcome(
                  "e-none", null, null, "PauseWorkflowCommand", null, true, null, Instant.now()));
          assertThat(seen).isNotEmpty();
        });
    // The watcher records String.valueOf(sessionId), so a missing session shows as "null".
    assertThat(seen).contains("null");
  }

  @Test
  void observeInternalNeedsScopeThatNamesTheSession() {
    final List<String> global = new CopyOnWriteArrayList<>();
    final List<String> named = new CopyOnWriteArrayList<>();
    final SupervisorHost created = host();
    attach(created, global, new SupervisorScope.Workflow("wf", null), true);
    created.attach(
        new BoundSupervisor(
            new SupervisorAttachment("b2", "p", new SupervisorScope.Session("sys"), true),
            watcher(named),
            false,
            new SupervisorCapabilities(SupervisorCapabilities.ALL_COMMANDS, false, InputRisk.LOW),
            true));

    Awaitility.await()
        .atMost(3, TimeUnit.SECONDS)
        .untilAsserted(() -> {
          publishBoth();
          assertThat(named).contains("sys");
          assertThat(global).contains("main");
        });
    assertThat(global).doesNotContain("sys");
  }

  @Test
  void supervisorDoesNotSeeTestRunsOfDrafts() {
    final List<String> workflows = new CopyOnWriteArrayList<>();
    final SupervisorHost created = host();
    created.attach(
        new BoundSupervisor(
            new SupervisorAttachment("t", "p", new SupervisorScope.Session("main"), true),
            new TestSupervisor() {
              @Override
              public String id() {
                return "t";
              }

              @Override
              public Flux<ExecutionControlCommand> supervise(final Flux<ExecutionEvent> events) {
                return events
                    .doOnNext(event -> workflows.add(event.workflowId()))
                    .thenMany(Flux.empty());
              }
            },
            false,
            new SupervisorCapabilities(SupervisorCapabilities.ALL_COMMANDS, false, InputRisk.LOW),
            false));

    Awaitility.await()
        .atMost(3, TimeUnit.SECONDS)
        .untilAsserted(() -> {
          feed.publish(
              new ExecutionEvent.WorkflowStatusChanged(
                  "e1", "main", "__test__.abc", TaskStatus.RUNNING, Instant.now()));
          feed.publish(in("main"));
          assertThat(workflows).contains("wf");
        });
    assertThat(workflows).doesNotContain("__test__.abc");
  }
}
