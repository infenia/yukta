// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.control.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.infenia.yukta.message.DefaultMessage;
import com.infenia.yukta.message.Message;
import com.infenia.yukta.plugin.control.ExecutionControlCommand.NodeSignalCommand;
import com.infenia.yukta.service.NotFoundException;
import com.infenia.yukta.service.control.ControlBusService;
import com.infenia.yukta.service.runtime.ExecutionControl;
import com.infenia.yukta.service.runtime.store.ExecutionControlStore;
import java.util.Map;
import java.util.Optional;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@NoArgsConstructor
class NodeSignalCommandProcessorTest {

  private final ExecutionControlStore registry = mock(ExecutionControlStore.class);
  private final ControlBusService controlBus = mock(ControlBusService.class);
  private final NodeSignalCommandProcessor processor =
      new NodeSignalCommandProcessor(registry, controlBus);

  @Test
  void signalReachesThePluginOfTheRunsNode() {
    final ExecutionControl control = mock(ExecutionControl.class);
    when(control.workflowId()).thenReturn("wf");
    when(registry.findByExecutionId("e1")).thenReturn(Optional.of(control));
    when(controlBus.sendCommand(eq("wf"), eq("e1"), eq("n1"), any()))
        .thenReturn(Mono.just(DefaultMessage.create(null, "ok")));

    StepVerifier.create(processor.process(new NodeSignalCommand("e1", "n1", Map.of("a", 1))))
        .verifyComplete();

    @SuppressWarnings("unchecked")
    final ArgumentCaptor<Message<?>> sent = ArgumentCaptor.forClass(Message.class);
    verify(controlBus).sendCommand(eq("wf"), eq("e1"), eq("n1"), sent.capture());
    assertThat(sent.getValue().payload()).isEqualTo(Map.of("a", 1));
  }

  @Test
  void unknownRunIsNotFound() {
    when(registry.findByExecutionId("gone")).thenReturn(Optional.empty());

    StepVerifier.create(processor.process(new NodeSignalCommand("gone", "n1", null)))
        .verifyError(NotFoundException.class);
  }
}
