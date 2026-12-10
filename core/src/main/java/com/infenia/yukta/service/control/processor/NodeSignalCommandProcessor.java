// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.control.processor;

import com.infenia.yukta.message.DefaultMessage;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.NodeSignalCommand;
import com.infenia.yukta.service.NotFoundException;
import com.infenia.yukta.service.control.ControlBusService;
import com.infenia.yukta.service.runtime.ExecutionControl;
import com.infenia.yukta.service.runtime.store.ExecutionControlStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Hands a signal to a live node's plugin. A supervisor's directive comes here; a person's call
 * through the gateway gets the plugin's reply back as well.
 */
@Component
@RequiredArgsConstructor
public class NodeSignalCommandProcessor {

  /** Finds the run, for its workflow id. */
  private final ExecutionControlStore registry;

  /** Delivers the signal to the plugin. */
  private final ControlBusService controlBus;

  /**
   * Applies the command.
   *
   * @param signal the command
   * @return completes when the plugin has taken the signal
   */
  public Mono<Void> process(final NodeSignalCommand signal) {
    return Mono.defer(() -> {
      final ExecutionControl control =
          registry
              .findByExecutionId(signal.executionId())
              .orElseThrow(
                  () -> new NotFoundException("Execution not found: " + signal.executionId()));
      return controlBus
          .sendCommand(
              control.workflowId(),
              signal.executionId(),
              signal.nodeId(),
              DefaultMessage.create(null, signal.payload()).withWorkflowId(control.workflowId()))
          .then();
    });
  }
}
