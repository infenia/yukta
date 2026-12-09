// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.ai;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A constrained question for a decision model: pick an option, answer yes or no, rate, or fill a
 * schema.
 *
 * @since 0.1.0
 */
public sealed interface Question {

  /**
   * What is asked.
   *
   * @return the instructions
   */
  String instructions();

  /**
   * Pick one option.
   *
   * @param instructions what is asked
   * @param criteria the options, by key, with a description of when each applies
   */
  record Choice(String instructions, Map<String, String> criteria) implements Question {

    /** Keeps the options in their given order. */
    public Choice {
      criteria = Collections.unmodifiableMap(new LinkedHashMap<>(criteria));
    }
  }

  /**
   * Answer yes or no.
   *
   * @param instructions what is asked
   */
  record YesNo(String instructions) implements Question {}

  /**
   * Rate on an ordered scale.
   *
   * @param instructions what is asked
   * @param levels the levels, lowest first; the score runs from 0 to {@code levels.size() - 1}
   */
  record Score(String instructions, List<String> levels) implements Question {

    /** Keeps an immutable copy of the levels. */
    public Score {
      levels = List.copyOf(levels);
    }
  }

  /**
   * Answer with data of a given shape. Not every backend can: {@code systemone} refuses it. The
   * model is told the schema; whoever reads the answer still checks it.
   *
   * @param instructions what is asked
   * @param jsonSchema the JSON Schema of the answer
   */
  record Structured(String instructions, Map<String, Object> jsonSchema) implements Question {

    /** Keeps the schema in its given order. */
    public Structured {
      jsonSchema = Collections.unmodifiableMap(new LinkedHashMap<>(jsonSchema));
    }
  }
}
