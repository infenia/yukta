// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.ai;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A decision model's answer to a {@link Question}.
 *
 * @since 0.1.0
 */
public sealed interface Answer {

  /**
   * The answer as plain data, for message metadata.
   *
   * @return a map describing the answer
   */
  Map<String, Object> toMap();

  /**
   * The chosen option.
   *
   * @param choice the key of the option
   * @param probabilities how likely each option is; calibrated for System One, estimated for chat
   *     models
   */
  record Choice(String choice, Map<String, Double> probabilities) implements Answer {

    /** Keeps an immutable copy of the probabilities. */
    public Choice {
      probabilities = Map.copyOf(probabilities);
    }

    /**
     * How likely the chosen option is.
     *
     * @return the probability, 0 if unknown
     */
    public double probability() {
      return probabilities.getOrDefault(choice, 0.0);
    }

    @Override
    public Map<String, Object> toMap() {
      return Map.of("choice", choice, "probability", probability(), "probabilities", probabilities);
    }
  }

  /**
   * A yes or no.
   *
   * @param probability how likely the answer is yes, from 0 to 1
   */
  record YesNo(double probability) implements Answer {

    @Override
    public Map<String, Object> toMap() {
      return Map.of("probability", probability);
    }
  }

  /**
   * A rating.
   *
   * @param score the probability-weighted level index, from 0 to the number of levels minus 1
   */
  record Score(double score) implements Answer {

    @Override
    public Map<String, Object> toMap() {
      return Map.of("score", score);
    }
  }

  /**
   * Data in the shape a {@link Question.Structured} asked for, as the model gave it.
   *
   * @param value the fields; a value can be {@code null}
   */
  record Structured(Map<String, Object> value) implements Answer {

    /** Keeps the fields in their given order. */
    public Structured {
      value = Collections.unmodifiableMap(new LinkedHashMap<>(value));
    }

    @Override
    public Map<String, Object> toMap() {
      return value;
    }
  }
}
