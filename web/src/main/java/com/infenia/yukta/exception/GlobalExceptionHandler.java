// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.exception;

import com.infenia.yukta.dto.response.ControlResult;
import com.infenia.yukta.filter.RequestTracingFilter;
import com.infenia.yukta.model.api.ApiResponse;
import com.infenia.yukta.model.api.Problem;
import com.infenia.yukta.model.workflow.UnsupportedSchemaVersionException;
import com.infenia.yukta.plugin.input.InputForbiddenException;
import com.infenia.yukta.plugin.input.InputLimitException;
import com.infenia.yukta.plugin.input.InputRejectedException;
import com.infenia.yukta.service.ConflictException;
import com.infenia.yukta.service.ErrorCodes;
import com.infenia.yukta.service.ExecutionRejectedException;
import com.infenia.yukta.service.NotFoundException;
import com.infenia.yukta.service.PreconditionFailedException;
import com.infenia.yukta.service.agent.AgentSteeringException;
import com.infenia.yukta.service.input.InputAnsweredException;
import com.infenia.yukta.service.input.token.InvalidAnswerTokenException;
import com.infenia.yukta.service.leader.NotLeaderException;
import com.infenia.yukta.service.review.ControlAwaitingApprovalException;
import com.infenia.yukta.service.review.ControlRejectedException;
import com.infenia.yukta.service.review.ControlledBySupervisorException;
import com.infenia.yukta.service.supervisor.SettingsValidationException;
import com.infenia.yukta.service.supervisor.ownership.OwnershipConflictException;
import jakarta.validation.ConstraintViolationException;
import java.util.List;
import java.util.Objects;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.support.WebExchangeBindException;
import org.springframework.web.reactive.result.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;
import tools.jackson.databind.exc.UnrecognizedPropertyException;

/** Global exception handler for the application. */
@Slf4j
@RestControllerAdvice
@NullMarked
@NoArgsConstructor
@SuppressWarnings({
  "PMD.TooManyMethods",
  "PMD.CouplingBetweenObjects",
  "PMD.ExcessiveImports",
  "PMD.GodClass"
})
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

  @Override
  protected Mono<ResponseEntity<Object>> handleWebExchangeBindException(
      final WebExchangeBindException exception,
      final HttpHeaders headers,
      final HttpStatusCode status,
      final ServerWebExchange exchange) {
    final List<Problem.FieldError> errors =
        exception.getFieldErrors().stream()
            .map(err -> new Problem.FieldError(err.getField(), err.getDefaultMessage()))
            .toList();
    return createResponseEntity(
        Problem.of(
            HttpStatus.valueOf(status.value()),
            ErrorCodes.VALIDATION_FAILED,
            "Validation failed",
            getRequestPath(exchange.getRequest()),
            errors),
        headers,
        status,
        exchange);
  }

  @Override
  protected Mono<ResponseEntity<Object>> handleServerWebInputException(
      final ServerWebInputException exception,
      final HttpHeaders headers,
      final HttpStatusCode status,
      final ServerWebExchange exchange) {
    final UnrecognizedPropertyException unrecognized =
        findCause(exception, UnrecognizedPropertyException.class);
    final UnsupportedSchemaVersionException unsupported =
        findCause(exception, UnsupportedSchemaVersionException.class);
    final ServerHttpRequest request = exchange.getRequest();
    final ResponseEntity<Problem> problem;
    if (unrecognized != null) {
      problem = handleUnrecognizedProperty(unrecognized, request);
    } else if (unsupported != null) {
      problem = handleUnsupportedSchemaVersion(unsupported, request);
    } else {
      final String reason = exception.getReason();
      problem =
          problem(
              HttpStatus.BAD_REQUEST, null, reason == null ? "Invalid request" : reason, request);
    }
    return createResponseEntity(problem.getBody(), headers, HttpStatus.BAD_REQUEST, exchange);
  }

  @Override
  protected Mono<ResponseEntity<Object>> createResponseEntity(
      @Nullable final Object body,
      @Nullable final HttpHeaders headers,
      final HttpStatusCode status,
      final ServerWebExchange exchange) {
    final Object problem =
        body instanceof Problem
            ? body
            : Problem.of(
                HttpStatus.valueOf(status.value()),
                null,
                detail(body, status),
                getRequestPath(exchange.getRequest()),
                List.of());
    return Mono.just(
        ResponseEntity.status(status)
            .headers(headers)
            .contentType(MediaType.APPLICATION_PROBLEM_JSON)
            .body(problem));
  }

  /** The reason the code gave; a server error never tells internals. */
  private static String detail(@Nullable final Object body, final HttpStatusCode status) {
    return body instanceof final ProblemDetail given
            && given.getDetail() != null
            && !status.is5xxServerError()
        ? given.getDetail()
        : status.toString();
  }

  /**
   * Handle supervisor settings that do not match the type's schema, one field error per setting.
   *
   * @param exception the exception
   * @param request the current request
   * @return the 400 response with a {@code settings.<key>} error for each problem
   */
  @ExceptionHandler(SettingsValidationException.class)
  public ResponseEntity<Problem> handleSettingsValidation(
      final SettingsValidationException exception, final ServerHttpRequest request) {
    final List<Problem.FieldError> errors =
        exception.getIssues().stream()
            .map(issue -> new Problem.FieldError(issue.field(), issue.message()))
            .toList();
    return problem(HttpStatus.BAD_REQUEST, exception, request, errors);
  }

  /**
   * Handle constraint violation exceptions from method-level validation.
   *
   * @param exception the exception
   * @param request the current request
   * @return structured error response
   */
  @ExceptionHandler(ConstraintViolationException.class)
  public ResponseEntity<Problem> handleConstraintViolation(
      final ConstraintViolationException exception, final ServerHttpRequest request) {
    final List<Problem.FieldError> errors =
        exception.getConstraintViolations().stream()
            .map(violation ->
                new Problem.FieldError(
                    violation.getPropertyPath().toString(), violation.getMessage()))
            .toList();
    return problem(
        HttpStatus.BAD_REQUEST,
        ErrorCodes.VALIDATION_FAILED,
        "Constraint violation",
        request,
        errors);
  }

  /**
   * Handle unrecognized property exceptions from JSON deserialization.
   *
   * @param exception the exception
   * @param request the current request
   * @return structured error response
   */
  @ExceptionHandler(UnrecognizedPropertyException.class)
  public ResponseEntity<Problem> handleUnrecognizedProperty(
      final UnrecognizedPropertyException exception, final ServerHttpRequest request) {
    final String field = Objects.requireNonNullElse(exception.getPropertyName(), "unknown");
    return problem(
        HttpStatus.BAD_REQUEST,
        "UNKNOWN_FIELD",
        "Invalid request body",
        request,
        List.of(new Problem.FieldError(field, "Unknown field: '" + field + "'")));
  }

  /**
   * Handle missing sessions, workflows, executions and nodes reported by core.
   *
   * @param exception the exception
   * @param request the current request
   * @return structured 404 response
   */
  @ExceptionHandler(NotFoundException.class)
  public ResponseEntity<Problem> handleNotFound(
      final NotFoundException exception, final ServerHttpRequest request) {
    return problem(HttpStatus.NOT_FOUND, exception, request, List.of());
  }

  /**
   * Handles a definition in a format version this server does not read: {@code 400
   * UNSUPPORTED_SCHEMA_VERSION}. A request body that declares one fails while it is decoded and is
   * answered in {@link #handleServerWebInputException}; this covers one read later.
   *
   * @param exception the refusal
   * @param request the request
   * @return the 400 response
   */
  @ExceptionHandler(UnsupportedSchemaVersionException.class)
  public ResponseEntity<Problem> handleUnsupportedSchemaVersion(
      final UnsupportedSchemaVersionException exception, final ServerHttpRequest request) {
    return problem(HttpStatus.BAD_REQUEST, exception, request, List.of());
  }

  /**
   * Handles a command that a supervisor owns and does not let people send: {@code 409
   * CONTROLLED_BY_SUPERVISOR} with the owner named in the {@code errors}.
   *
   * @param exception the refusal
   * @param request the request
   * @return the error response
   */
  @ExceptionHandler(ControlledBySupervisorException.class)
  public ResponseEntity<Problem> handleControlled(
      final ControlledBySupervisorException exception, final ServerHttpRequest request) {
    final String owner = exception.getSupervisorId();
    return problem(
        HttpStatus.CONFLICT,
        exception,
        request,
        owner == null ? List.of() : List.of(new Problem.FieldError("supervisor", owner)));
  }

  /**
   * Handles a save that would give one unit to two supervisors: {@code 409 OWNERSHIP_CONFLICT} with
   * the other supervisors named in the {@code errors}.
   *
   * @param exception the conflict
   * @param request the request
   * @return the error response
   */
  @ExceptionHandler(OwnershipConflictException.class)
  public ResponseEntity<Problem> handleOwnershipConflict(
      final OwnershipConflictException exception, final ServerHttpRequest request) {
    return problem(
        HttpStatus.CONFLICT,
        exception,
        request,
        exception.getConflicts().stream()
            .map(c -> new Problem.FieldError("supervisor", c.otherSupervisorId()))
            .toList());
  }

  /**
   * Handles a command to an agent that was refused: the status of the reason (403, 409, 413 or 429)
   * and code, with the missing {@code capability} in the {@code errors}.
   *
   * @param exception the refusal
   * @param request the request
   * @return the error response
   */
  @ExceptionHandler(AgentSteeringException.class)
  public ResponseEntity<Problem> handleAgentSteering(
      final AgentSteeringException exception, final ServerHttpRequest request) {
    final String capability = exception.capability();
    return problem(
        HttpStatus.valueOf(exception.reason().status()),
        exception,
        request,
        capability == null ? List.of() : List.of(new Problem.FieldError("capability", capability)));
  }

  /**
   * Handles a command refused by a supervisor as forbidden.
   *
   * @param exception the refusal
   * @param request the request
   * @return the error response
   */
  @ExceptionHandler(ControlRejectedException.class)
  public ResponseEntity<Problem> handleControlRejected(
      final ControlRejectedException exception, final ServerHttpRequest request) {
    return problem(HttpStatus.FORBIDDEN, exception, request, List.of());
  }

  /**
   * Handles a command that a supervisor's review parked until someone approves it: not an error,
   * the request is accepted and nothing has run yet.
   *
   * @param exception the parked command
   * @param request the request
   * @return {@code 202 Accepted} with the status and the id of the approval request
   */
  @ExceptionHandler(ControlAwaitingApprovalException.class)
  public ResponseEntity<ApiResponse<ControlResult>> handleAwaitingApproval(
      final ControlAwaitingApprovalException exception, final ServerHttpRequest request) {
    return ResponseEntity.accepted()
        .body(
            ApiResponse.success(
                HttpStatus.ACCEPTED.value(),
                "Command awaits approval",
                new ControlResult(
                    exception.getExecutionId(),
                    ControlResult.State.AWAITING_APPROVAL,
                    exception.getRequestId())));
  }

  /**
   * Handles a sender that may not answer or hand up an input request as a forbidden request; the
   * message names the rule that failed.
   *
   * @param exception the exception
   * @param request the request
   * @return the error response
   */
  @ExceptionHandler(InputForbiddenException.class)
  public ResponseEntity<Problem> handleInputForbidden(
      final InputForbiddenException exception, final ServerHttpRequest request) {
    return problem(
        HttpStatus.FORBIDDEN,
        exception,
        request,
        List.of(new Problem.FieldError("rule", exception.rule())));
  }

  /**
   * Handles an answer or escalation of a request that is already answered as a conflict; the errors
   * carry the stored decision and who gave it, never its text or data.
   *
   * @param exception the exception
   * @param request the request
   * @return the 409 response
   */
  @ExceptionHandler(InputAnsweredException.class)
  public ResponseEntity<Problem> handleInputAnswered(
      final InputAnsweredException exception, final ServerHttpRequest request) {
    final String decision = exception.decision();
    final String responder = exception.responder();
    return problem(
        HttpStatus.CONFLICT,
        exception,
        request,
        // the decision and the responder are both known or both unknown
        decision == null
            ? List.of()
            : List.of(
                new Problem.FieldError("decision", decision),
                new Problem.FieldError("responder", String.valueOf(responder))));
  }

  /**
   * Handles a request refused by the input limits (open requests per run or session, ttl) as too
   * many requests.
   *
   * @param exception the exception
   * @param request the request
   * @return the 429 response
   */
  @ExceptionHandler(InputLimitException.class)
  public ResponseEntity<Problem> handleInputLimit(
      final InputLimitException exception, final ServerHttpRequest request) {
    return problem(HttpStatus.TOO_MANY_REQUESTS, exception, request, List.of());
  }

  /**
   * Handles a one-time answer that was refused as forbidden, with one message for every cause.
   *
   * @param exception the exception
   * @param request the request
   * @return the error response
   */
  @ExceptionHandler(InvalidAnswerTokenException.class)
  public ResponseEntity<Problem> handleInvalidAnswerToken(
      final InvalidAnswerTokenException exception, final ServerHttpRequest request) {
    // the same answer for every kind of bad token, so nobody can probe which requests exist
    return problem(
        HttpStatus.FORBIDDEN,
        ErrorCodes.of(exception),
        InvalidAnswerTokenException.MESSAGE,
        request);
  }

  /**
   * Handles an answer that does not fit its request as unprocessable.
   *
   * @param exception the exception
   * @param request the request
   * @return the error response
   */
  @ExceptionHandler(InputRejectedException.class)
  public ResponseEntity<Problem> handleInputRejected(
      final InputRejectedException exception, final ServerHttpRequest request) {
    return problem(HttpStatus.UNPROCESSABLE_CONTENT, exception, request, List.of());
  }

  /**
   * Handles illegal-argument errors as bad requests.
   *
   * @param exception the exception
   * @param request the request
   * @return the 400 response
   */
  @ExceptionHandler(IllegalArgumentException.class)
  public ResponseEntity<Problem> handleIllegalArgument(
      final IllegalArgumentException exception, final ServerHttpRequest request) {
    return problem(HttpStatus.BAD_REQUEST, exception, request, List.of());
  }

  /**
   * Handles an expression that does not parse (a node's SpEL) as a bad request: the definition is
   * wrong, not the server.
   *
   * @param exception the parse failure
   * @param request the request
   * @return the 400 response with the parser's message
   */
  @ExceptionHandler(org.springframework.expression.ParseException.class)
  public ResponseEntity<Problem> handleExpressionParse(
      final org.springframework.expression.ParseException exception,
      final ServerHttpRequest request) {
    return problem(
        HttpStatus.BAD_REQUEST,
        "INVALID_EXPRESSION",
        "Invalid expression: " + exception.getMessage(),
        request);
  }

  /**
   * Handle a start sent to a standby server.
   *
   * @param exception the exception
   * @param request the current request
   * @return structured 503 response
   */
  @ExceptionHandler(NotLeaderException.class)
  public ResponseEntity<Problem> handleNotLeader(
      final NotLeaderException exception, final ServerHttpRequest request) {
    final ResponseEntity<Problem> response =
        problem(HttpStatus.SERVICE_UNAVAILABLE, exception, request, List.of());
    return ResponseEntity.status(response.getStatusCode())
        .headers(response.getHeaders())
        .header("Retry-After", "5")
        .body(response.getBody());
  }

  /**
   * Handle a start refused because of the execution limit or a shutdown.
   *
   * @param exception the exception
   * @param request the current request
   * @return structured error response
   */
  @ExceptionHandler(ExecutionRejectedException.class)
  public ResponseEntity<Problem> handleExecutionRejected(
      final ExecutionRejectedException exception, final ServerHttpRequest request) {
    return problem(HttpStatus.TOO_MANY_REQUESTS, exception, request, List.of());
  }

  /**
   * Handle requests that the target's current state does not allow.
   *
   * @param exception the exception
   * @param request the current request
   * @return structured 409 response
   */
  @ExceptionHandler(ConflictException.class)
  public ResponseEntity<Problem> handleConflict(
      final ConflictException exception, final ServerHttpRequest request) {
    return problem(HttpStatus.CONFLICT, exception, request, List.of());
  }

  /**
   * Handles a write whose {@code If-Match} no longer holds as 412.
   *
   * @param exception the exception
   * @param request the current request
   * @return structured 412 response
   */
  @ExceptionHandler(PreconditionFailedException.class)
  public ResponseEntity<Problem> handlePreconditionFailed(
      final PreconditionFailedException exception, final ServerHttpRequest request) {
    return problem(HttpStatus.PRECONDITION_FAILED, exception, request, List.of());
  }

  /**
   * Handles a body over the in-memory limit as 413, whichever endpoint read it.
   *
   * @param exception the limit failure
   * @param request the current request
   * @return structured 413 response
   */
  @ExceptionHandler(org.springframework.core.io.buffer.DataBufferLimitException.class)
  public ResponseEntity<Problem> handleBodyTooLarge(
      final org.springframework.core.io.buffer.DataBufferLimitException exception,
      final ServerHttpRequest request) {
    return problem(HttpStatus.CONTENT_TOO_LARGE, null, "Request body too large", request);
  }

  /**
   * Handle illegal state exceptions.
   *
   * @param exception the exception
   * @param request the current request
   * @return structured error response
   */
  @ExceptionHandler(IllegalStateException.class)
  public ResponseEntity<Problem> handleIllegalState(
      final IllegalStateException exception, final ServerHttpRequest request) {
    log.atError().setCause(exception).log("Illegal state");
    return problem(HttpStatus.INTERNAL_SERVER_ERROR, null, null, request);
  }

  /**
   * Handle all other exceptions.
   *
   * @param exception the exception
   * @param request the current request
   * @return structured error response
   */
  @ExceptionHandler(Exception.class)
  public ResponseEntity<Problem> handleGenericException(
      final Exception exception, final ServerHttpRequest request) {
    log.atError().setCause(exception).log("Unhandled exception occurred");
    return problem(HttpStatus.INTERNAL_SERVER_ERROR, null, null, request);
  }

  private ResponseEntity<Problem> problem(
      final HttpStatus status,
      final Exception exception,
      final ServerHttpRequest request,
      final List<Problem.FieldError> errors) {
    return problem(status, ErrorCodes.of(exception), exception.getMessage(), request, errors);
  }

  private ResponseEntity<Problem> problem(
      final HttpStatus status,
      @Nullable final String code,
      @Nullable final String detail,
      final ServerHttpRequest request) {
    return problem(status, code, detail, request, List.of());
  }

  private ResponseEntity<Problem> problem(
      final HttpStatus status,
      @Nullable final String code,
      @Nullable final String detail,
      final ServerHttpRequest request,
      final List<Problem.FieldError> errors) {
    // Server errors never echo exception text; the request ID lets support find the logged cause.
    final String shown =
        status.is5xxServerError()
            ? "An unexpected error occurred. Reference: " + requestId(request)
            : detail;
    return ResponseEntity.status(status)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(Problem.of(status, code, shown, getRequestPath(request), errors));
  }

  private static String requestId(final ServerHttpRequest request) {
    final HttpHeaders headers = request.getHeaders();
    final String value =
        headers == null ? null : headers.getFirst(RequestTracingFilter.X_REQUEST_ID);
    return value == null ? "unavailable" : value;
  }

  private String getRequestPath(final ServerHttpRequest request) {
    return request.getPath().value();
  }

  private static <T extends Throwable> @Nullable T findCause(
      final Throwable throwable, final Class<T> type) {
    Throwable cause = throwable;
    while (cause != null) {
      if (type.isInstance(cause)) {
        return type.cast(cause);
      }
      cause = cause.getCause();
    }
    return null;
  }
}
