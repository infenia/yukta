// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.control.directive;

import com.infenia.yukta.plugin.control.ExecutionControlCommand;
import com.infenia.yukta.service.control.processor.AgentCommandProcessor;
import com.infenia.yukta.service.control.processor.NodeSignalCommandProcessor;
import com.infenia.yukta.service.control.processor.AnswerInputCommandProcessor;
import com.infenia.yukta.service.control.processor.EscalateInputCommandProcessor;
import com.infenia.yukta.service.control.processor.NodeValveCommands;
import com.infenia.yukta.service.control.processor.PauseWorkflowCommandProcessor;
import com.infenia.yukta.service.control.processor.RestartCommandProcessor;
import com.infenia.yukta.service.control.processor.RestartFromNodeCommandProcessor;
import com.infenia.yukta.service.control.processor.ResumeWorkflowCommandProcessor;
import com.infenia.yukta.service.control.processor.SetBreakpointCommandProcessor;
import com.infenia.yukta.service.control.processor.SkipNodeCommandProcessor;
import com.infenia.yukta.service.control.processor.StopNodeCommandProcessor;
import com.infenia.yukta.service.control.processor.StopWorkflowCommandProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Runs an {@link ExecutionControlCommand} by handing it to the class that implements it. The {@code
 * switch} is exhaustive over the sealed command type, so the compiler reports a command that has no
 * handler.
 */
@Component
@RequiredArgsConstructor
public class CommandHandler {

  private final PauseWorkflowCommandProcessor pauseWorkflow;
  private final ResumeWorkflowCommandProcessor resumeWorkflow;
  private final StopWorkflowCommandProcessor stopWorkflow;
  private final RestartCommandProcessor restart;
  private final RestartFromNodeCommandProcessor restartFromNode;
  private final NodeValveCommands nodeValves;
  private final StopNodeCommandProcessor stopNode;
  private final SkipNodeCommandProcessor skipNode;
  private final SetBreakpointCommandProcessor setBreakpoint;
  private final AnswerInputCommandProcessor answerInput;
  private final EscalateInputCommandProcessor escalateInput;
  private final AgentCommandProcessor agent;
  private final NodeSignalCommandProcessor nodeSignal;

  /**
   * Runs one command.
   *
   * @param command the command
   * @return completes when it has been applied; errors when it is rejected or has no handler here
   */
  public Mono<Void> handle(final ExecutionControlCommand command) {
    return switch (command) {
      case ExecutionControlCommand.PauseWorkflowCommand c -> pauseWorkflow.process(c);
      case ExecutionControlCommand.ResumeWorkflowCommand c -> resumeWorkflow.process(c);
      case ExecutionControlCommand.StopWorkflowCommand c -> stopWorkflow.process(c);
      case ExecutionControlCommand.RestartCommand c -> restart.process(c);
      case ExecutionControlCommand.RestartFromNodeCommand c -> restartFromNode.process(c);
      case ExecutionControlCommand.PauseNodeCommand c -> nodeValves.process(c);
      case ExecutionControlCommand.ResumeNodeCommand c -> nodeValves.process(c);
      case ExecutionControlCommand.StopNodeCommand c -> stopNode.process(c);
      case ExecutionControlCommand.SkipNodeCommand c -> skipNode.process(c);
      case ExecutionControlCommand.EnableStepModeCommand c -> nodeValves.process(c);
      case ExecutionControlCommand.DisableStepModeCommand c -> nodeValves.process(c);
      case ExecutionControlCommand.StepNodeCommand c -> nodeValves.process(c);
      case ExecutionControlCommand.SetBreakpointCommand c -> setBreakpoint.process(c);
      case ExecutionControlCommand.NodeSignalCommand c -> nodeSignal.process(c);
      // Reviewed by supervisors like any command, but nothing runs for them here. Each one has its
      // own arm: a combined arm compiles to a chain of type tests that has a branch no command can
      // reach.
      case ExecutionControlCommand.SetLimitsCommand _ -> noProcessor();
      case ExecutionControlCommand.SetPriorityCommand _ -> noProcessor();
      case ExecutionControlCommand.StartWorkflowCommand _ -> noProcessor();
      case ExecutionControlCommand.RecoverCommand _ -> noProcessor();
      case ExecutionControlCommand.DrainCommand _ -> noProcessor();
      case ExecutionControlCommand.AnswerInputCommand c -> answerInput.process(c);
      case ExecutionControlCommand.EscalateInputCommand c -> escalateInput.process(c);
      case ExecutionControlCommand.AgentMessageCommand c -> agent.process(c);
      case ExecutionControlCommand.AgentInterruptCommand c -> agent.process(c);
      case ExecutionControlCommand.AgentEndCommand c -> agent.process(c);
    };
  }

  private static Mono<Void> noProcessor() {
    return Mono.error(new IllegalArgumentException("No processor registered for command"));
  }
}
