// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.control.directive;

import static com.infenia.yukta.service.supervisor.SupervisorTestSupport.providerOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.infenia.yukta.plugin.control.ControlRequest;
import com.infenia.yukta.plugin.control.Decision;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.AnswerInputCommand;
import com.infenia.yukta.plugin.input.Audience;
import com.infenia.yukta.plugin.input.InputForbiddenException;
import com.infenia.yukta.plugin.input.InputKind;
import com.infenia.yukta.plugin.input.InputRequest;
import com.infenia.yukta.plugin.input.InputRisk;
import com.infenia.yukta.plugin.input.InputState;
import com.infenia.yukta.security.ApiRole;
import com.infenia.yukta.service.archive.ExecutionArchiveFixture;
import com.infenia.yukta.service.control.ControlBusService;
import com.infenia.yukta.service.control.processor.AgentCommandProcessor;
import com.infenia.yukta.service.control.processor.AnswerInputCommandProcessor;
import com.infenia.yukta.service.control.processor.EscalateInputCommandProcessor;
import com.infenia.yukta.service.control.processor.NodeSignalCommandProcessor;
import com.infenia.yukta.service.control.processor.NodeValveCommands;
import com.infenia.yukta.service.control.processor.PauseWorkflowCommandProcessor;
import com.infenia.yukta.service.control.processor.RestartCommandProcessor;
import com.infenia.yukta.service.control.processor.RestartFromNodeCommandProcessor;
import com.infenia.yukta.service.control.processor.ResumeWorkflowCommandProcessor;
import com.infenia.yukta.service.control.processor.SetBreakpointCommandProcessor;
import com.infenia.yukta.service.control.processor.SkipNodeCommandProcessor;
import com.infenia.yukta.service.control.processor.StopNodeCommandProcessor;
import com.infenia.yukta.service.control.processor.StopWorkflowCommandProcessor;
import com.infenia.yukta.service.input.InputCommandGuard;
import com.infenia.yukta.service.input.InputFlow;
import com.infenia.yukta.service.input.InputTestSupport;
import com.infenia.yukta.service.log.ExecutionLogEvent;
import com.infenia.yukta.service.review.ControlRejectedException;
import com.infenia.yukta.service.review.ControlReviewerFixture;
import com.infenia.yukta.service.review.ExecutionEventFeed;
import com.infenia.yukta.service.review.TestSupervisor;
import com.infenia.yukta.service.runtime.ExecutionControl;
import com.infenia.yukta.service.runtime.store.InMemoryExecutionControlStore;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

/** Answers travel the dispatcher: ordered, reviewed, authorised and audited like any command. */
@NoArgsConstructor
@SuppressWarnings({
  "PMD.ExcessiveImports",
  "PMD.AvoidDuplicateLiterals",
  "PMD.TooManyStaticImports",
  "PMD.TooManyMethods"
})
class DirectiveDispatcherInputTest {

  private final InputFlow flow = new InputFlow();

  private final TestSupervisor reviewer = mock(TestSupervisor.class);

  private final InMemoryExecutionControlStore registry = new InMemoryExecutionControlStore();

  private final DirectiveDispatcher dispatcher = dispatcherWith(flow.guard);

  private DirectiveDispatcher dispatcherWith(final InputCommandGuard guard) {
    return dispatcherWith(guard, mock(AgentCommandProcessor.class));
  }

  private DirectiveDispatcher dispatcherWith(
      final InputCommandGuard guard, final AgentCommandProcessor agent) {
    registry.save(
        new ExecutionControl(
            "session",
            "workflow",
            "exec",
            null,
            Map.of(),
            Sinks.one(),
            null,
            Map.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            new AtomicBoolean()));
    when(reviewer.scope()).thenReturn(TestSupervisor.UNSCOPED);
    when(reviewer.id()).thenReturn("vetoer");
    when(reviewer.review(any())).thenReturn(Mono.just(Decision.ALLOW));
    return new DirectiveDispatcher(
        new CommandHandler(
            mock(PauseWorkflowCommandProcessor.class),
            mock(ResumeWorkflowCommandProcessor.class),
            mock(StopWorkflowCommandProcessor.class),
            mock(RestartCommandProcessor.class),
            mock(RestartFromNodeCommandProcessor.class),
            mock(NodeValveCommands.class),
            mock(StopNodeCommandProcessor.class),
            mock(SkipNodeCommandProcessor.class),
            mock(SetBreakpointCommandProcessor.class),
            new AnswerInputCommandProcessor(guard, flow.broker),
            mock(EscalateInputCommandProcessor.class),
            agent,
            mock(NodeSignalCommandProcessor.class)),
        registry,
        mock(ControlBusService.class),
        ExecutionArchiveFixture.create(),
        flow.log,
        ControlReviewerFixture.create(providerOf(reviewer)),
        new ExecutionEventFeed());
  }

  private DirectiveDispatcher dispatcherWithAgent(final AgentCommandProcessor agent) {
    return dispatcherWith(flow.guard, agent);
  }

  private InputRequest ask(final InputRisk risk) {
    flow.ask(
        InputTestSupport.spec(
            "k", InputKind.APPROVAL, risk, Audience.CURRENT_TIER, List.of(), null, Map.of()));
    return flow.onlyOpen();
  }

  private static AnswerInputCommand answer(final String requestId, final String text) {
    return new AnswerInputCommand("exec", requestId, null, "approve", text, Map.of(), null, null);
  }

  private List<ExecutionLogEvent> controlEntries() {
    return flow.log.readAll().collectList().blockOptional().orElseThrow().stream()
        .filter(entry ->
            entry.type() == ExecutionLogEvent.Type.CONTROL_APPLIED
                || entry.type() == ExecutionLogEvent.Type.CONTROL_REJECTED)
        .toList();
  }

  @Test
  void supervisorThatMayAnswerAnswersMediumRequestThroughTheDispatcher() {
    flow.attach("guard", true, InputRisk.MEDIUM);
    final InputRequest request = ask(InputRisk.MEDIUM);

    StepVerifier.create(
            dispatcher
                .dispatchOrdered(answer(request.id(), null))
                .contextWrite(InputFlow.asSupervisor("guard")))
        .verifyComplete();

    assertThat(flow.current(request.id()).state()).isEqualTo(InputState.ANSWERED);
    assertThat(controlEntries())
        .singleElement()
        .satisfies(
            entry -> assertThat(entry.type()).isEqualTo(ExecutionLogEvent.Type.CONTROL_APPLIED));
  }

  @Test
  void supervisorCannotAnswerHighRequestButAnOperatorCan() {
    flow.attach("guard", true, InputRisk.HIGH);
    final InputRequest request = ask(InputRisk.HIGH);

    StepVerifier.create(
            dispatcher
                .dispatchOrdered(answer(request.id(), null))
                .contextWrite(InputFlow.asSupervisor("guard")))
        .expectError(InputForbiddenException.class)
        .verify();
    assertThat(flow.current(request.id()).state()).isEqualTo(InputState.OPEN);

    StepVerifier.create(
            dispatcher
                .dispatchOrdered(answer(request.id(), null))
                .contextWrite(InputFlow.asKey("op", ApiRole.OPERATOR)))
        .verifyComplete();
    assertThat(flow.current(request.id()).state()).isEqualTo(InputState.ANSWERED);
  }

  @Test
  void reviewerThatDeniesTheAnswerStopsItAndTheRequestStaysOpen() {
    when(reviewer.review(any()))
        .thenAnswer(call -> {
          final ControlRequest request = call.getArgument(0);
          return Mono.just(
              request.command() instanceof AnswerInputCommand
                  ? Decision.deny("answers are frozen")
                  : Decision.ALLOW);
        });
    final InputRequest request = ask(InputRisk.LOW);

    StepVerifier.create(
            dispatcher
                .dispatchOrdered(answer(request.id(), null))
                .contextWrite(InputFlow.asKey("op", ApiRole.OPERATOR)))
        .expectError(ControlRejectedException.class)
        .verify();

    assertThat(flow.current(request.id()).state()).isEqualTo(InputState.OPEN);
    assertThat(controlEntries())
        .singleElement()
        .satisfies(entry -> {
          assertThat(entry.type()).isEqualTo(ExecutionLogEvent.Type.CONTROL_REJECTED);
          assertThat(entry.status()).contains("answers are frozen");
        });
  }

  @Test
  void deniedAnswerIsAuditedWithTheRuleAndNeverTheAnswerText() {
    flow.attach("guard", true, InputRisk.HIGH);
    final InputRequest request = ask(InputRisk.HIGH);

    StepVerifier.create(
            dispatcher
                .dispatchOrdered(answer(request.id(), "my-private-answer"))
                .contextWrite(InputFlow.asSupervisor("guard")))
        .expectError(InputForbiddenException.class)
        .verify();

    assertThat(controlEntries())
        .singleElement()
        .satisfies(entry -> {
          assertThat(entry.type()).isEqualTo(ExecutionLogEvent.Type.CONTROL_REJECTED);
          assertThat(entry.status()).contains("Rule 'risk'").doesNotContain("my-private-answer");
          assertThat(String.valueOf(entry.payload())).doesNotContain("my-private-answer");
        });
  }

  @Test
  void anAnswerThatIsCancelledBeforeItFinishesIsRecordedAsCancelled() {
    final InputCommandGuard stuck =
        new InputCommandGuard(flow.leader, flow.broker, flow.actors, context -> Mono.never());
    final DirectiveDispatcher stuckDispatcher = dispatcherWith(stuck);
    final InputRequest request = ask(InputRisk.LOW);

    stuckDispatcher
        .dispatchOrdered(answer(request.id(), null))
        .contextWrite(InputFlow.asKey("op", ApiRole.OPERATOR))
        .subscribe()
        .dispose();

    assertThat(controlEntries())
        .singleElement()
        .satisfies(entry -> {
          assertThat(entry.type()).isEqualTo(ExecutionLogEvent.Type.CONTROL_REJECTED);
          assertThat(entry.status()).containsIgnoringCase("cancel");
        });
    assertThat(flow.current(request.id()).state()).isEqualTo(InputState.OPEN);
  }

  @Test
  void anAgentMessageIsAuditedWithItsActorAndReviewerCanRefuseIt() {
    final var agent = mock(AgentCommandProcessor.class);
    when(agent.process(
            any(
                com.infenia.yukta.plugin.control.ExecutionControlCommand.AgentMessageCommand
                    .class)))
        .thenReturn(Mono.empty());
    final DirectiveDispatcher open = dispatcherWithAgent(agent);
    final var message =
        new com.infenia.yukta.plugin.control.ExecutionControlCommand.AgentMessageCommand(
            "exec", "node", "c-1", "hi", false);

    StepVerifier.create(
            open.dispatchOrdered(message).contextWrite(InputFlow.asKey("ann", ApiRole.OPERATOR)))
        .verifyComplete();
    when(reviewer.review(any())).thenReturn(Mono.just(Decision.deny("agents are frozen")));
    StepVerifier.create(
            open.dispatchOrdered(message).contextWrite(InputFlow.asKey("ann", ApiRole.OPERATOR)))
        .expectError(ControlRejectedException.class)
        .verify();

    assertThat(controlEntries())
        .hasSize(2)
        .allSatisfy(entry -> assertThat(entry.toString()).contains("key:ann"));
    assertThat(controlEntries().get(0).type()).isEqualTo(ExecutionLogEvent.Type.CONTROL_APPLIED);
    assertThat(controlEntries().get(1).type()).isEqualTo(ExecutionLogEvent.Type.CONTROL_REJECTED);
    assertThat(controlEntries().get(1).status()).contains("agents are frozen");
  }
}
