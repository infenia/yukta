// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.mcp;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.infenia.yukta.mcp.dto.AgentConversationList;
import com.infenia.yukta.mcp.dto.AgentConversationView;
import com.infenia.yukta.mcp.dto.ControlActionResult;
import com.infenia.yukta.mcp.provider.ConversationProvider;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/** Each tool hands its arguments to the provider and returns what it answers. */
@NoArgsConstructor
@SuppressWarnings({"PMD.TooManyMethods", "PMD.AvoidDuplicateLiterals"})
class ConversationToolsTest {

  private final ConversationProvider provider = mock(ConversationProvider.class);
  private final ConversationTools tools = new ConversationTools(provider);

  @Test
  void listAndGetAreReadFromTheProvider() {
    final AgentConversationList list = new AgentConversationList(null, false);
    final AgentConversationView view = new AgentConversationView(null, null, null);
    when(provider.list("s", "e", "RUNNING")).thenReturn(Mono.just(list));
    when(provider.get("s", "c", 3L, 10)).thenReturn(Mono.just(view));

    StepVerifier.create(tools.listAgentConversations("s", "e", "RUNNING"))
        .expectNext(list)
        .verifyComplete();
    StepVerifier.create(tools.getAgentConversation("s", "c", 3L, 10))
        .expectNext(view)
        .verifyComplete();
  }

  @Test
  void sendAgentMessageNeverInterrupts() {
    final ControlActionResult done = mock(ControlActionResult.class);
    when(provider.message("s", "c", "hi", false)).thenReturn(Mono.just(done));

    StepVerifier.create(tools.sendAgentMessage("s", "c", "hi")).expectNext(done).verifyComplete();
    verify(provider).message("s", "c", "hi", false);
  }
}
