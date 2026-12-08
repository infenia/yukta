// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;

/** Tests for Question, Answer, ModelSpec and Budget. */
@NoArgsConstructor
@SuppressWarnings("PMD.UseConcurrentHashMap")
class QuestionAndAnswerTest {

  @Test
  void questionsKeepTheirOwnCopy() {
    final Map<String, Object> schema = new HashMap<>(Map.of("type", "object"));
    final Question.Structured structured = new Question.Structured("fill", schema);
    schema.clear();

    assertThat(structured.jsonSchema()).containsEntry("type", "object");
    assertThat(new Question.Choice("pick", Map.of("a", "b")).criteria()).containsKey("a");
    assertThat(new Question.Score("rate", List.of("low")).levels()).containsExactly("low");
    assertThat(new Question.YesNo("sure?").instructions()).isEqualTo("sure?");
  }

  @Test
  void answersAreReadAsPlainData() {
    final Map<String, Object> value = new HashMap<>();
    value.put("note", null);

    assertThat(new Answer.Structured(value).toMap()).containsEntry("note", null);
    assertThat(new Answer.YesNo(1).toMap()).containsEntry("probability", 1.0);
    assertThat(new Answer.Score(2).toMap()).containsEntry("score", 2.0);
    assertThat(new Answer.Choice("x", Map.of()).toMap()).containsEntry("probability", 0.0);
  }

  @Test
  void specWithoutTuningHasNoBudget() {
    final ModelSpec spec = new ModelSpec("ollama", "m", null, null, Duration.ZERO);

    assertThat(spec.budget()).isNull();
    assertThat(new Budget(1L, null, null, null, true).hardStop()).isTrue();
  }
}
