// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.infenia.yukta.model.workflow.UnsupportedSchemaVersionException;
import com.infenia.yukta.plugin.input.InputForbiddenException;
import com.infenia.yukta.plugin.input.InputLimitException;
import com.infenia.yukta.plugin.input.InputRejectedException;
import com.infenia.yukta.service.agent.AgentSteeringException;
import com.infenia.yukta.service.input.InputAnsweredException;
import com.infenia.yukta.service.input.token.InvalidAnswerTokenException;
import com.infenia.yukta.service.leader.NotLeaderException;
import com.infenia.yukta.service.review.ControlRejectedException;
import com.infenia.yukta.service.review.ControlledBySupervisorException;
import com.infenia.yukta.service.supervisor.SettingsValidationException;
import com.infenia.yukta.service.supervisor.ownership.OwnershipConflictException;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Pins the codes: a client relies on them. */
class ErrorCodesTest {

  @Test
  void everyErrorHasItsCode() {
    Map.ofEntries(
            Map.entry(UnsupportedSchemaVersionException.class, "UNSUPPORTED_SCHEMA_VERSION"),
            Map.entry(ControlledBySupervisorException.class, "CONTROLLED_BY_SUPERVISOR"),
            Map.entry(ControlRejectedException.class, "CONTROL_REJECTED"),
            Map.entry(InputForbiddenException.class, "INPUT_FORBIDDEN"),
            Map.entry(InputLimitException.class, "INPUT_LIMIT_REACHED"),
            Map.entry(InputRejectedException.class, "INPUT_REJECTED"),
            Map.entry(InputAnsweredException.class, "INPUT_ANSWERED"),
            Map.entry(InvalidAnswerTokenException.class, "INVALID_ANSWER_TOKEN"),
            Map.entry(NotLeaderException.class, "NOT_LEADER"),
            Map.entry(ExecutionRejectedException.class, "LIMIT_REACHED"),
            Map.entry(OwnershipConflictException.class, "OWNERSHIP_CONFLICT"),
            Map.entry(PreconditionFailedException.class, "PRECONDITION_FAILED"),
            Map.entry(ConflictException.class, "CONFLICT"),
            Map.entry(NotFoundException.class, "NOT_FOUND"),
            Map.entry(SettingsValidationException.class, "VALIDATION_FAILED"),
            Map.entry(IllegalArgumentException.class, "INVALID_REQUEST"))
        .forEach((type, code) ->
            assertThat(ErrorCodes.of(mock(type))).as(type.getName()).isEqualTo(code));
    assertThat(
            ErrorCodes.of(
                new AgentSteeringException(AgentSteeringException.Reason.NOT_LIVE, "ended", null)))
        .isEqualTo("NOT_LIVE");
    assertThat(ErrorCodes.of(new IllegalStateException("broken"))).isNull();
  }
}
