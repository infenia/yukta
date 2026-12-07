// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.decision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.infenia.yukta.plugin.ai.Answer;
import com.infenia.yukta.plugin.ai.ModelSpec;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

/** Tests for DecisionModels. */
@NoArgsConstructor
@SuppressWarnings("PMD.AvoidDuplicateLiterals")
class DecisionModelsTest {

  private static ModelSpec spec(final String kind) {
    return new ModelSpec(kind, "m", null, null, Duration.ofSeconds(1));
  }

  @Test
  void answer_routesByBackend() {
    final SystemOneModel systemOne = mock(SystemOneModel.class);
    when(systemOne.kind()).thenReturn("systemone");
    final ChatDecisionModel chat = mock(ChatDecisionModel.class);
    when(chat.kind()).thenReturn("openai");
    final Map<String, Answer> fromSystemOne = Map.of("q", new Answer.YesNo(1));
    final Map<String, Answer> fromChat = Map.of("q", new Answer.YesNo(0));
    when(systemOne.answer(spec("systemone"), "s", Map.of())).thenReturn(Mono.just(fromSystemOne));
    when(chat.answer(spec("openai"), "s", Map.of())).thenReturn(Mono.just(fromChat));
    final DecisionModels models = new DecisionModels(List.of(systemOne, chat));

    assertThat(models.answer(spec("systemone"), "s", Map.of()).block()).isSameAs(fromSystemOne);
    assertThat(models.answer(spec("openai"), "s", Map.of()).block()).isSameAs(fromChat);
  }

  @Test
  void answer_namesTheAvailableKindsWhenOneIsMissing() {
    final SystemOneModel systemOne = mock(SystemOneModel.class);
    when(systemOne.kind()).thenReturn("systemone");
    final DecisionModels models = new DecisionModels(List.of(systemOne));

    assertThat(models.answer(spec("openai"), "s", Map.of()).materialize().block())
        .extracting(s -> String.valueOf(s.getThrowable()))
        .asString()
        .contains("No decision backend 'openai'", "systemone");
  }
}
