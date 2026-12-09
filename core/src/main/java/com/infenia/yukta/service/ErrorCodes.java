// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service;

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
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/** The stable codes of the errors a client sees, the same over REST and MCP. */
@UtilityClass
public class ErrorCodes {

  /** A request with a wrong argument. */
  public static final String INVALID_REQUEST = "INVALID_REQUEST";

  /** A request whose fields do not pass validation. */
  public static final String VALIDATION_FAILED = "VALIDATION_FAILED";

  /**
   * Names an error.
   *
   * @param error the error
   * @return its code, or null for an error that is not the caller's to act on
   */
  @SuppressWarnings("PMD.ShortMethodName")
  public static @Nullable String of(final Throwable error) {
    return switch (error) {
      case UnsupportedSchemaVersionException _ -> UnsupportedSchemaVersionException.CODE;
      case ControlledBySupervisorException _ -> ControlledBySupervisorException.CODE;
      case ControlRejectedException _ -> "CONTROL_REJECTED";
      case AgentSteeringException e -> e.reason().name();
      case InputForbiddenException _ -> "INPUT_FORBIDDEN";
      case InputLimitException _ -> "INPUT_LIMIT_REACHED";
      case InputRejectedException _ -> "INPUT_REJECTED";
      case InputAnsweredException _ -> "INPUT_ANSWERED";
      case InvalidAnswerTokenException _ -> "INVALID_ANSWER_TOKEN";
      case NotLeaderException _ -> "NOT_LEADER";
      case ExecutionRejectedException _ -> "LIMIT_REACHED";
      case OwnershipConflictException _ -> OwnershipConflictException.CODE;
      case PreconditionFailedException _ -> "PRECONDITION_FAILED";
      case ConflictException _ -> "CONFLICT";
      case NotFoundException _ -> "NOT_FOUND";
      case SettingsValidationException _ -> VALIDATION_FAILED;
      case IllegalArgumentException _ -> INVALID_REQUEST;
      default -> null;
    };
  }
}
