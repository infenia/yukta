// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.supervisor.rules;

import com.infenia.yukta.plugin.control.ExecutionControlCommand;
import com.infenia.yukta.plugin.control.ExecutionEvent;
import com.infenia.yukta.plugin.input.InputRequest;
import com.infenia.yukta.supervisor.rules.RuleSet.Then;
import com.infenia.yukta.supervisor.rules.RuleSet.When;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.expression.EvaluationException;
import org.springframework.expression.Expression;

/**
 * One action of a rule that reacts to events: a command, an answer to or an escalation of the input
 * request an event carries.
 */
@Slf4j
@SuppressWarnings("PMD.TooManyMethods")
public final class EventRule {

  /** Window used when a counting rule gives none. */
  private static final int DEFAULT_WINDOW_SECONDS = 60;

  /** Start of every message about a rule. */
  private static final String RULE = "Rule '";

  /** The events that carry an input request, the only ones an answer or escalation can act on. */
  private static final Set<String> INPUT_EVENTS = Set.of("InputRequested", "InputEscalated");

  /** The only event a rule that steers an agent reacts to. */
  private static final String AGENT_EVENT = "AgentConversationChanged";

  /** Stands in for the ids while a rule is checked at load time. */
  private static final String PROBE = "probe";

  /** The rule's id. */
  private final String identifier;

  /** What triggers it. */
  private final When when;

  /** What it does. */
  private final Then then;

  /** The parsed condition, or {@code null}. */
  private final Expression condition;

  /**
   * Validates and prepares a rule, so mistakes surface when the rules are loaded.
   *
   * @param ruleId the rule's id
   * @param when what triggers it
   * @param then what it does
   * @throws IllegalArgumentException if the condition, the command, the answer or the escalation is
   *     invalid
   */
  public EventRule(final String ruleId, final When when, final Then then) {
    this.identifier = ruleId;
    this.when = when;
    this.then = then;
    this.condition = when.condition() == null ? null : Conditions.parse(ruleId, when.condition());
    if (actsOnInput()) {
      checkInputAction();
    } else {
      RuleCommands.commandFor(then, PROBE, "node", "new", Map.of());
      if (steersAgent() && when.event() != null && !AGENT_EVENT.equals(when.event())) {
        throw new IllegalArgumentException(
            RULE + identifier + "' steers an agent, so it must react to " + AGENT_EVENT);
      }
    }
  }

  /**
   * Whether the rule answers input requests, which needs {@code canAnswer} on its supervisor.
   *
   * @return true for an {@code answer} rule
   */
  public boolean answers() {
    return then.answer() != null;
  }

  /** True for an {@code answer} or {@code escalate} rule. */
  private boolean actsOnInput() {
    return then.answer() != null || then.escalate() != null;
  }

  private void requireOneAction() {
    if (then.command() != null || (then.answer() != null && then.escalate() != null)) {
      throw new IllegalArgumentException(
          RULE + identifier + "' must have exactly one of command, answer and escalate");
    }
  }

  /** Builds the input command once with stand-in ids, so its limits are checked at load time. */
  private void checkInputAction() {
    requireOneAction();
    if (when.event() != null && !INPUT_EVENTS.contains(when.event())) {
      throw new IllegalArgumentException(
          RULE
              + identifier
              + "' answers or escalates, so it must react to InputRequested or InputEscalated");
    }
    try {
      RuleCommands.inputCommand(identifier, then, PROBE, PROBE, 0);
    } catch (final IllegalArgumentException e) {
      throw new IllegalArgumentException(
          RULE + identifier + "' has an invalid answer or escalation: " + e.getMessage(), e);
    }
  }

  /**
   * The period of a timed rule.
   *
   * @return the period text such as {@code 30s}, or {@code null} for a rule that reacts to events
   */
  public String every() {
    return when.every();
  }

  /**
   * The reason the rule gives its command.
   *
   * @return the reason, or {@code null}
   */
  public String reason() {
    return then.reason();
  }

  /**
   * The rule's id.
   *
   * @return the id
   */
  public String ruleId() {
    return identifier;
  }

  /**
   * How many matching events trigger the rule.
   *
   * @return the count; 1 when the rule does not count
   */
  public int count() {
    final Integer count = when.count();
    return count == null ? 1 : count;
  }

  /**
   * The window in which the counted events must occur.
   *
   * @return the window
   */
  public Duration window() {
    final Integer seconds = when.withinSeconds();
    return Duration.ofSeconds(seconds == null ? DEFAULT_WINDOW_SECONDS : seconds);
  }

  /**
   * Whether an event is one the rule reacts to.
   *
   * @param event the event
   * @param attempt how many restarts led to the event's run, readable as {@code attempt}
   * @return true if every condition of the rule holds
   */
  public boolean matches(final ExecutionEvent event, final int attempt) {
    return matches(event, attempt, Map.of());
  }

  /**
   * Whether the rule matches an event, with more facts for its condition.
   *
   * @param event the event
   * @param attempt the restart attempt of its run
   * @param extra more facts, such as {@code read}
   * @return true if it matches
   */
  public boolean matches(
      final ExecutionEvent event, final int attempt, final Map<String, Object> extra) {
    final Map<String, Object> fields = Fields.eventFields(event);
    fields.put(Fields.ATTEMPT, attempt);
    fields.putAll(extra);
    final String kind = when.event();
    final String name = event.getClass().getSimpleName();
    return (kind == null || kind.equals(name))
        && (!actsOnInput() || INPUT_EVENTS.contains(name))
        && (!steersAgent() || AGENT_EVENT.equals(name))
        && same(when.status(), fields.get(Fields.STATUS))
        && same(when.module(), fields.get(Fields.MODULE))
        && same(when.nodeId(), fields.get(Fields.NODE_ID))
        && (fields.get(Fields.NODE_ID) != null || !targetsNode())
        && same(when.workflowId(), fields.get(Fields.WORKFLOW_ID))
        && conditionHolds(fields);
  }

  /**
   * The command to send for an event that matched.
   *
   * @param event the event
   * @param newExecutionId the id for the run a restart starts
   * @return the command, addressed to the event's execution (and node, for node commands)
   */
  public ExecutionControlCommand command(final ExecutionEvent event, final String newExecutionId) {
    final InputRequest request = requestOf(event);
    if (actsOnInput() && request != null) {
      return RuleCommands.inputCommand(
          identifier, then, request.executionId(), request.id(), request.version());
    }
    final Map<String, Object> fields = Fields.eventFields(event);
    final Object nodeId = fields.get(Fields.NODE_ID);
    return RuleCommands.commandFor(
        then,
        event.executionId(),
        nodeId == null ? null : nodeId.toString(),
        newExecutionId,
        fields);
  }

  /**
   * Whether the rule restarts the run.
   *
   * @return true for {@code Restart} and {@code RestartFromNode}
   */
  public boolean restarts() {
    return commandName().startsWith("restart");
  }

  /** True for a rule that steers an agent: it can only react to a change of a conversation. */
  private boolean steersAgent() {
    return commandName().startsWith("agent");
  }

  /** A node command has nothing to address when the event carries no node. */
  private boolean targetsNode() {
    final String name = commandName();
    return name.endsWith("node") && !name.startsWith("restart");
  }

  private String commandName() {
    final String command = then.command();
    return command == null ? "" : command.toLowerCase(Locale.ROOT);
  }

  private static @Nullable InputRequest requestOf(final ExecutionEvent event) {
    return switch (event) {
      case ExecutionEvent.InputRequested requested -> requested.request();
      case ExecutionEvent.InputEscalated escalated -> escalated.request();
      default -> null;
    };
  }

  private boolean conditionHolds(final Map<String, Object> fields) {
    boolean holds = true;
    if (condition != null) {
      try {
        holds = Conditions.holds(condition, fields);
      } catch (final EvaluationException e) {
        log.atDebug()
            .setCause(e)
            .addKeyValue("rule", identifier)
            .log("Condition could not be evaluated");
        holds = false;
      }
    }
    return holds;
  }

  private static boolean same(final String wanted, final Object actual) {
    return wanted == null || wanted.equals(actual);
  }
}
