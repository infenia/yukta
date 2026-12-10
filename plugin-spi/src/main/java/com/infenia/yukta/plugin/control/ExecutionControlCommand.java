// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.control;

import com.infenia.yukta.plugin.input.InputLimits;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import jakarta.annotation.Nullable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Marker interface for execution control commands.
 *
 * <p>All execution control (pause, resume, stop, skip, step, restart) flows through the Control Bus
 * as typed command signals. Each command type implements this marker interface and can be used with
 * the unified control layer.
 *
 * <p>This unified approach ensures:
 *
 * <ul>
 *   <li>Single channel for all control operations
 *   <li>Full audit trail and observability
 *   <li>Consistent ordering via Control Bus message queue
 *   <li>No race conditions from multiple access paths
 * </ul>
 *
 * @since 0.1.0
 */
@SuppressWarnings("PMD.AvoidDuplicateLiterals")
public sealed interface ExecutionControlCommand
    permits ExecutionControlCommand.PauseWorkflowCommand,
        ExecutionControlCommand.ResumeWorkflowCommand,
        ExecutionControlCommand.PauseNodeCommand,
        ExecutionControlCommand.ResumeNodeCommand,
        ExecutionControlCommand.StopNodeCommand,
        ExecutionControlCommand.SkipNodeCommand,
        ExecutionControlCommand.EnableStepModeCommand,
        ExecutionControlCommand.DisableStepModeCommand,
        ExecutionControlCommand.StepNodeCommand,
        ExecutionControlCommand.StopWorkflowCommand,
        ExecutionControlCommand.RestartCommand,
        ExecutionControlCommand.RestartFromNodeCommand,
        ExecutionControlCommand.SetBreakpointCommand,
        ExecutionControlCommand.NodeSignalCommand,
        ExecutionControlCommand.SetLimitsCommand,
        ExecutionControlCommand.SetPriorityCommand,
        ExecutionControlCommand.AnswerInputCommand,
        ExecutionControlCommand.EscalateInputCommand,
        ExecutionControlCommand.AgentMessageCommand,
        ExecutionControlCommand.AgentInterruptCommand,
        ExecutionControlCommand.AgentEndCommand,
        ExecutionControlCommand.StartWorkflowCommand,
        ExecutionControlCommand.RecoverCommand,
        ExecutionControlCommand.DrainCommand {

  /** Execution id the commands that belong to no run carry. */
  String SCHEDULER = "scheduler";

  /** Execution id the start of a run carries: the run does not exist yet. */
  String START = "start";

  /**
   * The contract name of each command, the one name every surface uses: the supervisor wire, {@code
   * allowedCommands}, {@code operatorAccess}, {@code initiative}, rules, the audit and MCP. A test
   * checks every permitted type has one. Names never change within a contract major version.
   */
  Map<Class<? extends ExecutionControlCommand>, String> OPS =
      Collections.unmodifiableMap(
          new LinkedHashMap<>(
              Map.ofEntries(
                  Map.entry(StartWorkflowCommand.class, "run.start"),
                  Map.entry(PauseWorkflowCommand.class, "run.pause"),
                  Map.entry(ResumeWorkflowCommand.class, "run.resume"),
                  Map.entry(StopWorkflowCommand.class, "run.stop"),
                  Map.entry(RestartCommand.class, "run.restart"),
                  Map.entry(RestartFromNodeCommand.class, "run.restartFromNode"),
                  Map.entry(SetPriorityCommand.class, "run.priority"),
                  Map.entry(RecoverCommand.class, "run.recover"),
                  Map.entry(PauseNodeCommand.class, "node.pause"),
                  Map.entry(ResumeNodeCommand.class, "node.resume"),
                  Map.entry(StopNodeCommand.class, "node.stop"),
                  Map.entry(SkipNodeCommand.class, "node.skip"),
                  Map.entry(EnableStepModeCommand.class, "node.stepMode.enable"),
                  Map.entry(DisableStepModeCommand.class, "node.stepMode.disable"),
                  Map.entry(StepNodeCommand.class, "node.step"),
                  Map.entry(SetBreakpointCommand.class, "node.breakpoint"),
                  Map.entry(NodeSignalCommand.class, "node.signal"),
                  Map.entry(AnswerInputCommand.class, "input.answer"),
                  Map.entry(EscalateInputCommand.class, "input.escalate"),
                  Map.entry(AgentMessageCommand.class, "agent.message"),
                  Map.entry(AgentInterruptCommand.class, "agent.interrupt"),
                  Map.entry(AgentEndCommand.class, "agent.end"),
                  Map.entry(SetLimitsCommand.class, "server.setLimits"),
                  Map.entry(DrainCommand.class, "server.drain"))));

  /**
   * The contract name of this command, such as {@code run.pause}.
   *
   * @return the name from {@link #OPS}
   */
  default String opName() {
    return OPS.get(getClass());
  }

  /**
   * The contract name of a command name in any spelling: the op itself ({@code run.pause}), or the
   * Java names stored before ops existed ({@code PauseWorkflowCommand}, {@code PauseWorkflow}).
   *
   * @param name a command name
   * @return the op, or {@code null} when the name is no command
   */
  @Nullable
  static String opOf(final String name) {
    for (final Map.Entry<Class<? extends ExecutionControlCommand>, String> e : OPS.entrySet()) {
      final String simple = e.getKey().getSimpleName();
      if (e.getValue().equals(name) || simple.equals(name) || simple.equals(name + "Command")) {
        return e.getValue();
      }
    }
    return null;
  }

  /**
   * Returns the execution identifier this command targets.
   *
   * @return the execution identifier this command targets
   */
  String executionId();

  /**
   * The node this command acts on. Node commands name it; a command for the whole run (pause,
   * resume or stop the workflow, priority, restart, also from a node) and one that belongs to no
   * run name none. An input answer or escalation names a request, not a node; the engine looks the
   * node up from the request.
   *
   * @return the node id, or {@code null} when the command acts on the whole run or on no run
   */
  @Nullable
  default String nodeId() {
    return null;
  }

  /**
   * Whether the command belongs to the server unit rather than to a run: scheduler limits, drain,
   * and the recovery of a run that is no longer live. Only the supervisor that owns the server unit
   * carries these, and it carries nothing else.
   *
   * @return true for a server-level command
   */
  default boolean serverLevel() {
    return false;
  }

  /**
   * Pause all nodes in an execution via global backpressure.
   *
   * <p>Execution continues to process inflight work but no new elements are pulled from input
   * streams.
   *
   * @param executionId the execution identifier.
   */
  record PauseWorkflowCommand(String executionId) implements ExecutionControlCommand {}

  /**
   * Resume a paused execution.
   *
   * <p>Nodes resume normal backpressure-driven element processing.
   *
   * @param executionId the execution identifier.
   */
  record ResumeWorkflowCommand(String executionId) implements ExecutionControlCommand {}

  /**
   * Pause a single node via backpressure.
   *
   * <p>The target node stops pulling elements but inflight work continues to completion.
   */
  record PauseNodeCommand(String executionId, String nodeId) implements ExecutionControlCommand {}

  /**
   * Resume a paused node.
   *
   * <p>The node resumes pulling elements and normal processing.
   */
  record ResumeNodeCommand(String executionId, String nodeId) implements ExecutionControlCommand {}

  /**
   * Stop a single node with optional immediate vs. safe semantics.
   *
   * @param executionId the execution identifier
   * @param nodeId the target node
   * @param immediate true for hard stop (cancel upstream), false for drain & stop
   * @param reason human-readable explanation for logging
   */
  record StopNodeCommand(
      String executionId, String nodeId, boolean immediate, @Nullable String reason)
      implements ExecutionControlCommand {}

  /**
   * Mark a node as skipped or not.
   *
   * <p>On a running execution only processor nodes can be skipped. From the next element on, the
   * node passes elements through without calling the plugin; an element the plugin already has
   * finishes normally. Any other node type is rejected with an {@link IllegalArgumentException}.
   */
  record SkipNodeCommand(String executionId, String nodeId, boolean skip)
      implements ExecutionControlCommand {}

  /**
   * Enable step-through debug mode on a node.
   *
   * <p>Each element must be explicitly stepped via {@link StepNodeCommand}. The node automatically
   * pauses until step signals are sent.
   */
  record EnableStepModeCommand(String executionId, String nodeId)
      implements ExecutionControlCommand {}

  /**
   * Disable step-through debug mode on a node.
   *
   * <p>The node returns to normal pause/resume behaviour.
   */
  record DisableStepModeCommand(String executionId, String nodeId)
      implements ExecutionControlCommand {}

  /**
   * Step to the next element when a node is in step-through mode.
   *
   * <p>Allows exactly one element to pass before blocking again. No-op if node is not in step mode.
   */
  record StepNodeCommand(String executionId, String nodeId) implements ExecutionControlCommand {}

  /**
   * Stop all nodes in an execution and terminate the workflow.
   *
   * <p>The {@link StopMode} decides how: {@code DRAIN} (default) stops the triggers and lets
   * in-flight work finish, {@code CANCEL} cancels at once, {@code KILL} also removes the execution.
   *
   * @param executionId the execution identifier
   * @param reason human-readable explanation for logging
   * @param mode how to stop; null means {@link StopMode#DRAIN}
   */
  record StopWorkflowCommand(String executionId, @Nullable String reason, @Nullable StopMode mode)
      implements ExecutionControlCommand {

    /**
     * Normalises the mode.
     *
     * @param executionId the execution identifier
     * @param reason human-readable explanation for logging
     * @param mode how to stop; null means DRAIN
     */
    public StopWorkflowCommand {
      mode = mode == null ? StopMode.DRAIN : mode;
    }

    /**
     * Creates a drain stop.
     *
     * @param executionId the execution identifier
     * @param reason human-readable explanation for logging
     */
    public StopWorkflowCommand(final String executionId, @Nullable final String reason) {
      this(executionId, reason, StopMode.DRAIN);
    }
  }

  /**
   * Stop the current execution and restart from the beginning with the original payload.
   *
   * @param executionId the execution to restart
   * @param newExecutionId the pre-generated identifier for the restarted execution
   */
  record RestartCommand(String executionId, String newExecutionId)
      implements ExecutionControlCommand {}

  /**
   * Stop the current execution and restart from a specific node.
   *
   * <p>The restart uses the last checkpoint messages from the target node's direct parents,
   * allowing partial replay.
   *
   * @param executionId the execution to restart
   * @param fromNodeId the node from which to resume execution
   * @param newExecutionId the pre-generated identifier for the restarted execution
   */
  record RestartFromNodeCommand(String executionId, String fromNodeId, String newExecutionId)
      implements ExecutionControlCommand {}

  /**
   * Set or clear a breakpoint on a node: the node holds before the first element that matches, as
   * if it was paused, until it is resumed. The breakpoint stays set and hits again.
   *
   * <p>The condition is declarative, so it can come from a remote caller: {@code field} is {@code
   * payload.some.path} (nested map access) or {@code metadata.key}, and the element matches when
   * the value's text equals {@code equalsValue}. A null {@code field} clears the breakpoint.
   *
   * @param executionId the execution identifier
   * @param nodeId the node to hold
   * @param field what to look at, or null to clear the breakpoint
   * @param equalsValue the text the value must equal
   */
  record SetBreakpointCommand(
      String executionId, String nodeId, @Nullable String field, @Nullable String equalsValue)
      implements ExecutionControlCommand {

    /**
     * Checks that a condition is complete.
     *
     * @param executionId the execution identifier
     * @param nodeId the node to hold
     * @param field what to look at, or null to clear the breakpoint
     * @param equalsValue the text the value must equal
     */
    public SetBreakpointCommand {
      if (field != null
          && !"payload".equals(field)
          && !field.startsWith("payload.")
          && !field.startsWith("metadata.")) {
        throw new IllegalArgumentException(
            "Breakpoint field must be 'payload', 'payload.<path>' or 'metadata.<key>': " + field);
      }
      if (field != null && equalsValue == null) {
        throw new IllegalArgumentException("A breakpoint needs a value to compare with");
      }
    }
  }

  /**
   * Change the scheduler limits. It belongs to no run, so {@link #executionId()} is {@value
   * #SCHEDULER}. It only passes through {@link ExecutionSupervisor#review}, so a supervisor can
   * refuse it; the gateway applies it.
   *
   * @param maxConcurrent the most executions at once, or 0 for no limit
   * @param maxPerWorkflow the most executions of one workflow at once, or 0 for no limit
   */
  record SetLimitsCommand(int maxConcurrent, int maxPerWorkflow)
      implements ExecutionControlCommand {

    @Override
    public String executionId() {
      return SCHEDULER;
    }

    @Override
    public boolean serverLevel() {
      return true;
    }
  }

  /**
   * Move a start that waits for a slot. Passes through {@link ExecutionSupervisor#review} like any
   * other command.
   *
   * @param executionId the waiting execution
   * @param priority the new priority, higher first
   */
  record SetPriorityCommand(String executionId, int priority) implements ExecutionControlCommand {}

  /**
   * Answers an input request that a plugin of the run is waiting on. It passes the same ordering,
   * review and audit as every other command, and the engine checks that the sender may answer this
   * request before it takes the answer.
   *
   * @param executionId the run that asked
   * @param requestId the request to answer
   * @param expectedVersion the version of the request the sender saw, or {@code null} to answer
   *     whatever version is current; a stale version is refused
   * @param decision what was decided: an option id, or any short decision for an approval
   * @param text free text that goes with the decision
   * @param data structured data that goes with the decision
   * @param rationale why, when the sender says
   * @param confidence how sure the sender is, from 0 to 1, when it says
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "the compact constructor stores an unmodifiable copy")
  record AnswerInputCommand(
      String executionId,
      String requestId,
      @Nullable Long expectedVersion,
      String decision,
      @Nullable String text,
      Map<String, Object> data,
      @Nullable String rationale,
      @Nullable Double confidence)
      implements ExecutionControlCommand {

    /**
     * Checks the answer and keeps an immutable copy of the data.
     *
     * @param executionId the run that asked
     * @param requestId the request to answer
     * @param expectedVersion the version the sender saw, or {@code null}
     * @param decision what was decided
     * @param text free text, or {@code null}
     * @param data structured data
     * @param rationale why, or {@code null}
     * @param confidence from 0 to 1, or {@code null}
     */
    public AnswerInputCommand {
      InputLimits.requireId("executionId", executionId);
      InputLimits.requireId("requestId", requestId);
      if (expectedVersion != null && expectedVersion < 0) {
        throw new IllegalArgumentException("expectedVersion must not be negative");
      }
      InputLimits.requireId("decision", decision);
      InputLimits.optionalText("text", text, InputLimits.TEXT_MAX_BYTES);
      // Map.copyOf rejects null values, and answer data may hold them
      data = data == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(data));
      InputLimits.requireWithin("data", data, InputLimits.DATA_MAX_BYTES);
      InputLimits.optionalText("rationale", rationale, InputLimits.TEXT_MAX_BYTES);
      InputLimits.requireConfidence(confidence);
    }
  }

  /**
   * Hands an input request up to the next tier of its route, with advice for whoever answers there.
   * Anyone who may see the request in its current tier can escalate it; it needs no right to
   * answer.
   *
   * @param executionId the run that asked
   * @param requestId the request to hand up
   * @param reason why it is handed up
   * @param advice what the sender suggests, for the next tier, or {@code null}
   */
  record EscalateInputCommand(
      String executionId, String requestId, String reason, @Nullable String advice)
      implements ExecutionControlCommand {

    /**
     * Checks the parts.
     *
     * @param executionId the run that asked
     * @param requestId the request to hand up
     * @param reason why it is handed up
     * @param advice what the sender suggests, or {@code null}
     */
    public EscalateInputCommand {
      InputLimits.requireId("executionId", executionId);
      InputLimits.requireId("requestId", requestId);
      InputLimits.requireText("reason", reason, InputLimits.TEXT_MAX_BYTES);
      InputLimits.optionalText("advice", advice, InputLimits.TEXT_MAX_BYTES);
    }
  }

  /**
   * Sends a message to the agent of a conversation. It passes review and audit like any command;
   * the text is not validated here beyond being present, the size limit is a server setting.
   *
   * @param executionId the run of the node
   * @param nodeId the node that runs the agent
   * @param conversationId the conversation to send to
   * @param text the message
   * @param interrupt true to stop the agent's turn first
   */
  record AgentMessageCommand(
      String executionId, String nodeId, String conversationId, String text, boolean interrupt)
      implements ExecutionControlCommand {

    /** Checks the parts. */
    public AgentMessageCommand {
      InputLimits.requireId("executionId", executionId);
      InputLimits.requireId("nodeId", nodeId);
      InputLimits.requireId("conversationId", conversationId);
      if (text == null || text.isBlank()) {
        throw new IllegalArgumentException("text must not be blank");
      }
    }
  }

  /**
   * Stops the current turn of the agent of a conversation; the conversation stays open.
   *
   * @param executionId the run of the node
   * @param nodeId the node that runs the agent
   * @param conversationId the conversation
   */
  record AgentInterruptCommand(String executionId, String nodeId, String conversationId)
      implements ExecutionControlCommand {

    /** Checks the parts. */
    public AgentInterruptCommand {
      InputLimits.requireId("executionId", executionId);
      InputLimits.requireId("nodeId", nodeId);
      InputLimits.requireId("conversationId", conversationId);
    }
  }

  /**
   * Ends a conversation: the agent is closed and the node goes on.
   *
   * @param executionId the run of the node
   * @param nodeId the node that runs the agent
   * @param conversationId the conversation
   * @param outcome {@code success}, {@code failure} or {@code incomplete}; {@code null} for the
   *     last turn's status
   * @param reason why it ends, or {@code null}
   */
  record AgentEndCommand(
      String executionId,
      String nodeId,
      String conversationId,
      @Nullable String outcome,
      @Nullable String reason)
      implements ExecutionControlCommand {

    /** Checks the parts. */
    public AgentEndCommand {
      InputLimits.requireId("executionId", executionId);
      InputLimits.requireId("nodeId", nodeId);
      InputLimits.requireId("conversationId", conversationId);
      InputLimits.optionalText("reason", reason, InputLimits.TEXT_MAX_BYTES);
    }
  }

  /**
   * Start a run. The run does not exist yet, so {@link #executionId()} is {@value #START} and the
   * target is the session and workflow. It passes {@link ExecutionSupervisor#review} like any
   * command; the gateway applies it and answers with the new execution id.
   *
   * @param sessionId the session of the workflow
   * @param workflowId the workflow to start
   * @param payload the start payload (may carry {@code yukta.version})
   * @param idempotencyKey makes a repeated start return the first run; may be {@code null}
   */
  record StartWorkflowCommand(
      String sessionId,
      String workflowId,
      Map<String, Object> payload,
      @Nullable String idempotencyKey)
      implements ExecutionControlCommand {

    /** Keeps an unmodifiable copy of the payload; a missing payload is an empty one. */
    public StartWorkflowCommand {
      // Map.copyOf rejects null values, and a start payload may hold them
      payload =
          payload == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(payload));
    }

    /**
     * The payload, read-only.
     *
     * @return an unmodifiable view of the copy kept on construction
     */
    @Override
    public Map<String, Object> payload() {
      return Collections.unmodifiableMap(payload);
    }

    @Override
    public String executionId() {
      return START;
    }
  }

  /**
   * Continue a run that a server restart aborted, as a new run. It only passes through {@link
   * ExecutionSupervisor#review}; the server applies it. The run is not live, so it is reviewed as a
   * server-level command.
   *
   * @param executionId the aborted run
   */
  record RecoverCommand(String executionId) implements ExecutionControlCommand {

    @Override
    public boolean serverLevel() {
      return true;
    }
  }

  /**
   * Hands a payload to a live node's plugin ({@code onControlSignal}), so the plugin can react, for
   * example to a reset. It is reviewed and audited like every other command.
   *
   * @param executionId the run of the node
   * @param nodeId the node
   * @param payload what the plugin receives, or {@code null}
   * @since 0.1.0
   */
  record NodeSignalCommand(String executionId, String nodeId, @Nullable Object payload)
      implements ExecutionControlCommand {

    /** Checks the parts. */
    public NodeSignalCommand {
      InputLimits.requireId("executionId", executionId);
      InputLimits.requireId("nodeId", nodeId);
    }
  }

  /**
   * Refuse new starts (or admit them again). It belongs to no run, so {@link #executionId()} is
   * {@value #SCHEDULER}; it only passes through {@link ExecutionSupervisor#review}.
   *
   * @param draining true to refuse new starts, false to admit them again
   */
  record DrainCommand(boolean draining) implements ExecutionControlCommand {

    @Override
    public String executionId() {
      return SCHEDULER;
    }

    @Override
    public boolean serverLevel() {
      return true;
    }
  }
}
