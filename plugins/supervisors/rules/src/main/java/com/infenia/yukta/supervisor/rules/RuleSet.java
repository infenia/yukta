// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.supervisor.rules;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.infenia.yukta.plugin.control.RunStatus;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Rules read from a JSON file.
 *
 * <pre>{@code
 * {"rules": [
 *   {"id": "pause-on-repeated-failure",
 *    "when": {"event": "NodeStatusChanged", "status": "FAILED", "module": "HTTP_REQUEST",
 *             "count": 3, "withinSeconds": 60},
 *    "then": [{"command": "PauseWorkflow"}]},
 *   {"id": "auto-approve-staging",
 *    "when": {"event": "InputRequested", "if": "risk == 'LOW'"},
 *    "then": [{"answer": {"decision": "approve", "rationale": "policy 7"}}]},
 *   {"id": "no-kill",
 *    "deny": {"command": "StopWorkflowCommand", "if": "mode == 'KILL'", "reason": "use DRAIN"}},
 *   {"id": "prod-stop-needs-approval",
 *    "requireApproval": {"command": "StopWorkflow", "if": "workflowId == 'prod-deploy'",
 *                        "risk": "HIGH", "reason": "production stop"}}
 * ]}
 * }</pre>
 *
 * @param schemaVersion the version of the rule document, {@code 1} (absent counts as 1)
 * @param rules the rules, in order
 */
public record RuleSet(@Nullable Integer schemaVersion, List<Rule> rules) {

  /** The only version of the rule document so far. */
  public static final int SCHEMA_VERSION = 1;

  /** Keeps an immutable copy of the rules and refuses a version this server does not know. */
  public RuleSet {
    if (schemaVersion != null && schemaVersion != SCHEMA_VERSION) {
      throw new IllegalArgumentException(
          "Unsupported schemaVersion " + schemaVersion + ", this server reads " + SCHEMA_VERSION);
    }
    rules = rules == null ? List.of() : List.copyOf(rules);
  }

  /**
   * One rule: a reaction to events ({@code when}/{@code then}) or a veto on commands ({@code
   * deny}).
   *
   * @param id names the rule in logs
   * @param when the events that trigger it
   * @param then what to do when triggered, in order; a single action is read as a list of one
   * @param deny the commands to refuse
   * @param requireApproval the commands that run only once someone approves them
   */
  @SuppressWarnings("PMD.NullAssignment") // null says that the rule does not react to events
  public record Rule(
      String id,
      @Nullable When when,
      @JsonFormat(with = JsonFormat.Feature.ACCEPT_SINGLE_VALUE_AS_ARRAY) @Nullable List<Then> then,
      @Nullable Deny deny,
      @Nullable RequireApproval requireApproval) {

    /** Keeps an immutable copy of the actions. */
    public Rule {
      then = then == null ? null : List.copyOf(then);
    }

    /**
     * A rule without an approval gate.
     *
     * @param id names the rule in logs
     * @param when the events that trigger it
     * @param then what to do when triggered
     * @param deny the commands to refuse
     */
    public Rule(
        final String id,
        final @Nullable When when,
        final @Nullable List<Then> then,
        final @Nullable Deny deny) {
      this(id, when, then, deny, null);
    }
  }

  /**
   * Events that trigger a rule. Every field that is set must match.
   *
   * @param event the event kind: {@code NodeStatusChanged}, {@code WorkflowStatusChanged}, {@code
   *     ControlOutcome}, {@code LogLine}, {@code EventsMissed} or one of the input request events
   *     ({@code InputRequested}, {@code InputEscalated}, {@code InputAnswered}, {@code
   *     InputExpired}, {@code InputCancelled})
   * @param status the status, for status events
   * @param module the node's plugin type, for node events
   * @param nodeId the node, for node and log events
   * @param workflowId the workflow, for status events
   * @param condition a SpEL expression over the event's fields (for example {@code metadata['code']
   *     == 500}); property names are the fields of the event
   * @param count how many matching events trigger the rule; default 1
   * @param withinSeconds the window in which {@code count} events must occur; counted per execution
   */
  public record When(
      @Nullable String event,
      @Nullable String status,
      @Nullable String module,
      @Nullable String nodeId,
      @Nullable String workflowId,
      @JsonProperty("if") @Nullable String condition,
      @Nullable Integer count,
      @Nullable Integer withinSeconds,
      @Nullable String every) {

    /** Reads a status saved under its name from before 1.0.0-beta as the present one. */
    public When {
      status = RunStatus.renamed(status);
    }

    /**
     * An event rule, without a period.
     *
     * @param event the event kind
     * @param status the status to match
     * @param module the module to match
     * @param nodeId the node to match
     * @param workflowId the workflow to match
     * @param condition the condition over the facts
     * @param count how many matches
     * @param withinSeconds in how many seconds
     */
    public When(
        final @Nullable String event,
        final @Nullable String status,
        final @Nullable String module,
        final @Nullable String nodeId,
        final @Nullable String workflowId,
        final @Nullable String condition,
        final @Nullable Integer count,
        final @Nullable Integer withinSeconds) {
      this(event, status, module, nodeId, workflowId, condition, count, withinSeconds, null);
    }
  }

  /**
   * One action of a rule that fires: send a command, or answer or escalate the input request of the
   * event. Exactly one of {@code command}, {@code answer} and {@code escalate} is set; that key
   * says what the action is. {@code notify} and {@code consult} are reserved for later actions and
   * refused.
   *
   * @param command {@code PauseWorkflow}, {@code ResumeWorkflow}, {@code StopWorkflow}, {@code
   *     PauseNode}, {@code ResumeNode}, {@code StopNode}, {@code Restart} or {@code
   *     RestartFromNode}. Node commands address the node that triggered the rule. A restart gets a
   *     new execution id and, for a rule's {@code if}, {@code attempt} counts the restarts that led
   *     to the run (0 for the first).
   * @param mode for {@code StopWorkflow}: {@code DRAIN} (default), {@code CANCEL} or {@code KILL}
   * @param reason recorded with a stop
   * @param immediate for {@code StopNode}: interrupt instead of draining
   * @param from for {@code RestartFromNode}: the node to restart from, as a literal or {@code
   *     metadata.<key>} of the event; {@code START} (or nothing found) restarts the whole run
   * @param answer answers the input request of an {@code InputRequested} or {@code InputEscalated}
   *     event
   * @param escalate hands the input request of an {@code InputRequested} or {@code InputEscalated}
   *     event up, with advice
   */
  public record Then(
      @Nullable String command,
      @Nullable String mode,
      @Nullable String reason,
      @Nullable Boolean immediate,
      @Nullable String from,
      @Nullable Answer answer,
      @Nullable Escalate escalate,
      @Nullable String text,
      @Nullable Boolean interrupt,
      @Nullable String outcome) {

    /** A rule that does not steer an agent. */
    public Then(
        final @Nullable String command,
        final @Nullable String mode,
        final @Nullable String reason,
        final @Nullable Boolean immediate,
        final @Nullable String from,
        final @Nullable Answer answer,
        final @Nullable Escalate escalate) {
      this(command, mode, reason, immediate, from, answer, escalate, null, null, null);
    }
  }

  /**
   * The answer a rule gives to an input request. Whether it is accepted is decided by the server:
   * the supervisor's profile needs {@code canAnswer} and a {@code maxRisk} that reaches the
   * request's risk, and a request of risk {@code HIGH} is answered by people only.
   *
   * @param decision the decision; one of the request's option ids for {@code APPROVAL} with options
   *     and {@code CHOICE}
   * @param text free text for {@code TEXT} requests
   * @param rationale why; recorded with the answer after {@code rule <id>: }
   * @param confidence from 0 to 1; default 1
   */
  public record Answer(
      String decision,
      @Nullable String text,
      @Nullable String rationale,
      @Nullable Double confidence) {}

  /**
   * How a rule hands an input request up to whoever answers next.
   *
   * @param reason why; default {@code escalated by rule <id>}
   * @param advice a recommendation the next responder sees
   */
  public record Escalate(@Nullable String reason, @Nullable String advice) {}

  /**
   * Commands a rule refuses.
   *
   * @param command the command name, with or without the {@code Command} suffix, for example {@code
   *     StopWorkflow}
   * @param condition a SpEL expression over the command's fields ({@code executionId}, {@code
   *     nodeId}, {@code mode}, {@code reason}, {@code immediate}, {@code actor}, {@code sessionId},
   *     {@code workflowId}); absent means always
   * @param reason shown to the caller
   */
  public record Deny(
      String command, @JsonProperty("if") @Nullable String condition, @Nullable String reason) {}

  /**
   * Commands a rule lets run only once someone approves them: the command is parked and an {@code
   * APPROVAL} input request is raised. A deny rule that also matches wins.
   *
   * @param command the command name, as for {@link Deny}
   * @param condition a SpEL expression over the command's fields, as for {@link Deny}; absent means
   *     always
   * @param risk who may approve: {@code LOW}, {@code MEDIUM} or {@code HIGH} (default; a human
   *     only)
   * @param route the route of the request, or absent for the default route
   * @param reason shown to whoever approves
   * @param ttl seconds the request waits, or absent for the server's default
   */
  public record RequireApproval(
      String command,
      @JsonProperty("if") @Nullable String condition,
      @Nullable String risk,
      @Nullable String route,
      @Nullable String reason,
      @Nullable Integer ttl) {}
}
