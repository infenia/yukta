// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.util;

import com.infenia.yukta.plugin.control.ExecutionControlCommand;
import com.infenia.yukta.plugin.control.StopMode;
import com.infenia.yukta.plugin.control.SupervisorCapabilities;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Turns the terminal payload {@code {"commands": [{"op": "run.pause", ...}]}} of a supervisor
 * workflow, or one command of an engine, into commands. The op is the contract name ({@link
 * ExecutionControlCommand#OPS}); {@code type} with an older Java name ({@code PauseWorkflow}) is
 * still read. It reads a fixed list of types by hand, never generic polymorphic deserialisation, so
 * a workflow can only ask for what is listed here: some types always, the others only when the
 * profile's {@code allowedCommands} names them. Everything else is dropped and counted.
 */
@SuppressWarnings("PMD.UseConcurrentHashMap")
@UtilityClass
public class SupervisorResultMapper {

  private static final String NODE_ID = "nodeId";
  private static final String CONVERSATION_ID = "conversationId";

  /** Types any supervisor workflow may send. */
  private static final Set<String> ALWAYS =
      Set.of(
          "input.answer",
          "input.escalate",
          "run.pause",
          "run.resume",
          "node.pause",
          "node.resume",
          "run.priority");

  /**
   * What was read from one run.
   *
   * @param commands the commands, at most the cap
   * @param dropped how many entries were not mapped (unknown type, not granted, malformed, over the
   *     cap)
   */
  public record Mapped(List<ExecutionControlCommand> commands, int dropped) {

    /** Keeps an immutable copy. */
    public Mapped {
      commands = List.copyOf(commands);
    }
  }

  /**
   * Maps the payloads a run ended with.
   *
   * @param results the terminal payloads; the first map with a {@code commands} list is used
   * @param allowed the profile's {@code allowedCommands} (ops such as {@code run.stop}, or older
   *     Java names), or {@link SupervisorCapabilities#ALL_COMMANDS}
   * @param executionId the run the event belongs to, used when an entry names none
   * @param max the most commands taken from one run
   * @return the commands and the number dropped
   */
  public static Mapped map(
      final List<Object> results,
      final Set<String> allowed,
      final String executionId,
      final int max) {
    final List<ExecutionControlCommand> out = new ArrayList<>();
    int dropped = 0;
    for (final Object entry : entries(results)) {
      final ExecutionControlCommand command =
          out.size() >= max ? null : read(entry, allowed, executionId);
      if (command == null) {
        dropped++;
      } else {
        out.add(command);
      }
    }
    return new Mapped(out, dropped);
  }

  private static List<?> entries(final List<Object> results) {
    for (final Object result : results) {
      if (result instanceof Map<?, ?> map && map.get("commands") instanceof List<?> list) {
        return list;
      }
    }
    return List.of();
  }

  private static @Nullable ExecutionControlCommand read(
      final Object entry, final Set<String> allowed, final String executionId) {
    if (!(entry instanceof Map<?, ?> raw)) {
      return null;
    }
    final Object given = raw.get("op") != null ? raw.get("op") : raw.get("type");
    final String name = given instanceof String text ? ExecutionControlCommand.opOf(text) : null;
    if (name == null || !granted(name, allowed)) {
      return null;
    }
    final Map<String, Object> m = new HashMap<>();
    raw.forEach((k, v) -> m.put(String.valueOf(k), v));
    try {
      return build(name, m, m.get("executionId") instanceof String e ? e : executionId);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  /** Whether a type is always allowed, or the profile grants it. */
  private static boolean granted(final String name, final Set<String> allowed) {
    return ALWAYS.contains(name)
        || allowed.contains(SupervisorCapabilities.ALL)
        || opsOf(allowed).contains(name);
  }

  @SuppressWarnings({"PMD.CyclomaticComplexity", "PMD.AvoidDuplicateLiterals"})
  private static @Nullable ExecutionControlCommand build(
      final String name, final Map<String, Object> m, final String run) {
    return switch (name) {
      case "input.answer" ->
          new ExecutionControlCommand.AnswerInputCommand(
              run,
              text(m, "requestId"),
              m.get("expectedVersion") instanceof Number v ? v.longValue() : null,
              text(m, "decision"),
              optional(m, "text"),
              m.get("data") instanceof Map<?, ?> d ? copy(d) : Map.of(),
              optional(m, "rationale"),
              m.get("confidence") instanceof Number c ? c.doubleValue() : null);
      case "input.escalate" ->
          new ExecutionControlCommand.EscalateInputCommand(
              run, text(m, "requestId"), text(m, "reason"), optional(m, "advice"));
      case "run.pause" -> new ExecutionControlCommand.PauseWorkflowCommand(run);
      case "run.resume" -> new ExecutionControlCommand.ResumeWorkflowCommand(run);
      case "node.pause" -> new ExecutionControlCommand.PauseNodeCommand(run, text(m, NODE_ID));
      case "node.resume" -> new ExecutionControlCommand.ResumeNodeCommand(run, text(m, NODE_ID));
      case "run.priority" ->
          new ExecutionControlCommand.SetPriorityCommand(run, number(m, "priority"));
      case "run.stop" ->
          new ExecutionControlCommand.StopWorkflowCommand(
              run,
              optional(m, "reason"),
              m.get("mode") == null ? null : StopMode.valueOf(text(m, "mode")));
      case "node.stop" ->
          new ExecutionControlCommand.StopNodeCommand(
              run,
              text(m, NODE_ID),
              Boolean.TRUE.equals(m.get("immediate")),
              optional(m, "reason"));
      case "node.skip" ->
          new ExecutionControlCommand.SkipNodeCommand(
              run, text(m, NODE_ID), !Boolean.FALSE.equals(m.get("skip")));
      case "run.restart" ->
          new ExecutionControlCommand.RestartCommand(run, UUID.randomUUID().toString());
      case "run.restartFromNode" ->
          new ExecutionControlCommand.RestartFromNodeCommand(
              run, text(m, "fromNodeId"), UUID.randomUUID().toString());
      case "server.setLimits" ->
          new ExecutionControlCommand.SetLimitsCommand(
              number(m, "maxConcurrent"), number(m, "maxPerWorkflow"));
      case "node.stepMode.enable" ->
          new ExecutionControlCommand.EnableStepModeCommand(run, text(m, NODE_ID));
      case "node.stepMode.disable" ->
          new ExecutionControlCommand.DisableStepModeCommand(run, text(m, NODE_ID));
      case "node.step" -> new ExecutionControlCommand.StepNodeCommand(run, text(m, NODE_ID));
      case "node.signal" ->
          new ExecutionControlCommand.NodeSignalCommand(run, text(m, NODE_ID), m.get("payload"));
      case "agent.message" ->
          new ExecutionControlCommand.AgentMessageCommand(
              run,
              text(m, NODE_ID),
              text(m, CONVERSATION_ID),
              text(m, "text"),
              Boolean.TRUE.equals(m.get("interrupt")));
      case "agent.interrupt" ->
          new ExecutionControlCommand.AgentInterruptCommand(
              run, text(m, NODE_ID), text(m, CONVERSATION_ID));
      case "agent.end" ->
          new ExecutionControlCommand.AgentEndCommand(
              run,
              text(m, NODE_ID),
              text(m, CONVERSATION_ID),
              optional(m, "outcome"),
              optional(m, "reason"));
      case "run.recover" -> new ExecutionControlCommand.RecoverCommand(run);
      case "server.drain" ->
          new ExecutionControlCommand.DrainCommand(!Boolean.FALSE.equals(m.get("draining")));
      case "node.breakpoint" ->
          new ExecutionControlCommand.SetBreakpointCommand(
              run, text(m, NODE_ID), optional(m, "field"), optional(m, "equalsValue"));
      default -> null;
    };
  }

  private static Set<String> opsOf(final Set<String> names) {
    final Set<String> ops = new java.util.HashSet<>();
    for (final String name : names) {
      final String op = ExecutionControlCommand.opOf(name);
      ops.add(op == null ? name : op);
    }
    return ops;
  }

  private static String text(final Map<String, Object> m, final String key) {
    if (m.get(key) instanceof String s && !s.isBlank()) {
      return s;
    }
    throw new IllegalArgumentException("missing " + key);
  }

  private static @Nullable String optional(final Map<String, Object> m, final String key) {
    return m.get(key) instanceof String s ? s : null;
  }

  private static int number(final Map<String, Object> m, final String key) {
    if (m.get(key) instanceof Number n) {
      return n.intValue();
    }
    throw new IllegalArgumentException("missing " + key);
  }

  private static Map<String, Object> copy(final Map<?, ?> source) {
    final Map<String, Object> out = new HashMap<>();
    source.forEach((k, v) -> out.put(String.valueOf(k), v));
    return out;
  }
}
