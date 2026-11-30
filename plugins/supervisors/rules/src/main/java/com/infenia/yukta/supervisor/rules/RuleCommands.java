// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.supervisor.rules;

import com.infenia.yukta.plugin.control.ExecutionControlCommand;
import com.infenia.yukta.plugin.control.StopMode;
import com.infenia.yukta.supervisor.rules.RuleSet.Answer;
import com.infenia.yukta.supervisor.rules.RuleSet.Escalate;
import com.infenia.yukta.supervisor.rules.RuleSet.Then;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import lombok.experimental.UtilityClass;

/**
 * Builds the command a rule sends: the command of its {@code then} for a matched event, or the
 * answer or escalation of the input request the event carries.
 */
@UtilityClass
class RuleCommands {

  /** Prefix of a {@code from} that reads the event's metadata. */
  private static final String METADATA_PREFIX = "metadata.";

  /** A {@code from} that restarts the whole run. */
  private static final String START = "START";

  /** Stands in for the conversation while a rule is checked at load time. */
  private static final String PROBE = "probe";

  /** Confidence of a rule's answer that does not give one: a rule is sure. */
  private static final Double RULE_CONFIDENCE = 1.0;

  /**
   * The answer or escalation for a request. The answer names the version the rule saw, so it is
   * refused if the request changed in between; its rationale starts with the rule's id, for the
   * audit.
   */
  /* default */ static ExecutionControlCommand inputCommand(
      final String ruleId,
      final Then then,
      final String executionId,
      final String requestId,
      final long version) {
    final Answer answer = then.answer();
    final ExecutionControlCommand command;
    if (answer == null) {
      final Escalate escalate = Objects.requireNonNull(then.escalate(), "escalate");
      final String reason = escalate.reason();
      command =
          new ExecutionControlCommand.EscalateInputCommand(
              executionId,
              requestId,
              reason == null || reason.isBlank() ? "escalated by rule " + ruleId : reason,
              escalate.advice());
    } else {
      final Double confidence = answer.confidence();
      final String rationale = answer.rationale();
      command =
          new ExecutionControlCommand.AnswerInputCommand(
              executionId,
              requestId,
              version,
              answer.decision(),
              answer.text(),
              Map.of(),
              "rule " + ruleId + (rationale == null ? "" : ": " + rationale),
              Objects.requireNonNullElse(confidence, RULE_CONFIDENCE));
    }
    return command;
  }

  /* default */ static ExecutionControlCommand commandFor(
      final Then then,
      final String executionId,
      final String nodeId,
      final String newExecutionId,
      final Map<String, Object> fields) {
    final String command = then.command();
    final String name = command == null ? "" : opOf(command);
    final String reason = then.reason() == null ? "Stopped by rule" : then.reason();
    return name.startsWith("run.")
        ? runCommand(name, then, reason, executionId, nodeId, newExecutionId, fields)
        : nodeCommand(name, then, reason, executionId, nodeId, fields);
  }

  private static ExecutionControlCommand runCommand(
      final String name,
      final Then then,
      final String reason,
      final String executionId,
      final String nodeId,
      final String newExecutionId,
      final Map<String, Object> fields) {
    return switch (name) {
      case "run.pause" -> new ExecutionControlCommand.PauseWorkflowCommand(executionId);
      case "run.resume" -> new ExecutionControlCommand.ResumeWorkflowCommand(executionId);
      case "run.stop" ->
          new ExecutionControlCommand.StopWorkflowCommand(
              executionId, reason, StopMode.valueOf(then.mode() == null ? "DRAIN" : then.mode()));
      case "run.restart" -> new ExecutionControlCommand.RestartCommand(executionId, newExecutionId);
      case "run.restartFromNode" -> restart(then, executionId, nodeId, newExecutionId, fields);
      default ->
          throw new IllegalArgumentException("Unknown command in rule: '" + then.command() + "'");
    };
  }

  private static ExecutionControlCommand nodeCommand(
      final String name,
      final Then then,
      final String reason,
      final String executionId,
      final String nodeId,
      final Map<String, Object> fields) {
    return switch (name) {
      case "node.pause" -> new ExecutionControlCommand.PauseNodeCommand(executionId, nodeId);
      case "node.resume" -> new ExecutionControlCommand.ResumeNodeCommand(executionId, nodeId);
      case "node.stop" ->
          new ExecutionControlCommand.StopNodeCommand(
              executionId, nodeId, Boolean.TRUE.equals(then.immediate()), reason);
      case "agent.message" ->
          new ExecutionControlCommand.AgentMessageCommand(
              executionId,
              nodeId,
              conversationOf(fields),
              Objects.requireNonNull(then.text(), "an agentMessage rule needs then.text"),
              Boolean.TRUE.equals(then.interrupt()));
      case "agent.interrupt" ->
          new ExecutionControlCommand.AgentInterruptCommand(
              executionId, nodeId, conversationOf(fields));
      case "agent.end" ->
          new ExecutionControlCommand.AgentEndCommand(
              executionId, nodeId, conversationOf(fields), then.outcome(), reason);
      default ->
          throw new IllegalArgumentException("Unknown command in rule: '" + then.command() + "'");
    };
  }

  /** The id of the conversation of the event, or a stand-in while the rule is checked. */
  private static String conversationOf(final Map<String, Object> fields) {
    return String.valueOf(fields.getOrDefault("conversationId", PROBE));
  }

  /**
   * The op of a rule's {@code then.command}: an op ({@code run.pause}) or an older Java name in any
   * case ({@code pauseWorkflow}, {@code PauseWorkflow}).
   */
  private static String opOf(final String command) {
    final String op = ExecutionControlCommand.opOf(command);
    if (op != null || command.isEmpty()) {
      return op == null ? "" : op;
    }
    final String capital = command.substring(0, 1).toUpperCase(Locale.ROOT) + command.substring(1);
    return Objects.requireNonNullElse(ExecutionControlCommand.opOf(capital), command);
  }

  private static ExecutionControlCommand restart(
      final Then then,
      final String executionId,
      final String nodeId,
      final String newExecutionId,
      final Map<String, Object> fields) {
    final String from = then.from();
    final String target =
        from == null
            ? nodeId
            : from.startsWith(METADATA_PREFIX)
                ? metadataValue(fields, from.substring(METADATA_PREFIX.length()))
                : from;
    return target == null || START.equalsIgnoreCase(target)
        ? new ExecutionControlCommand.RestartCommand(executionId, newExecutionId)
        : new ExecutionControlCommand.RestartFromNodeCommand(executionId, target, newExecutionId);
  }

  private static String metadataValue(final Map<String, Object> fields, final String key) {
    final Object value = fields.get("metadata") instanceof Map<?, ?> map ? map.get(key) : null;
    return value == null ? null : value.toString();
  }
}
