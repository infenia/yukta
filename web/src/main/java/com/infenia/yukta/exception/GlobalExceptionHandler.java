// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.exception;

import com.infenia.yukta.filter.RequestTracingFilter;
import com.infenia.yukta.model.api.ApiResponse;
import com.infenia.yukta.model.workflow.UnsupportedSchemaVersionException;
import com.infenia.yukta.plugin.input.InputForbiddenException;
import com.infenia.yukta.plugin.input.InputLimitException;
import com.infenia.yukta.plugin.input.InputRejectedException;
import com.infenia.yukta.service.ConflictException;
import com.infenia.yukta.service.ExecutionRejectedException;
import com.infenia.yukta.service.NotFoundException;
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
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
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
  "PMD.GodClass",
  "PMD.AvoidDuplicateLiterals"
})
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

  @Override
  protected Mono<ResponseEntity<Object>> handleWebExchangeBindException(
      final WebExchangeBindException exception,
      final HttpHeaders headers,
      final HttpStatusCode status,
      final ServerWebExchange exchange) {
    final List<ApiResponse.FieldError> errors =
        exception.getFieldErrors().stream()
            .map(err -> new ApiResponse.FieldError(err.getField(), err.getDefaultMessage()))
            .collect(Collectors.toList());

    final var request = exchange.getRequest();
    final String path = request.getPath().value();
    final ApiResponse<Object> errorResponse =
        ApiResponse.error(
            status.value(),
            HttpStatus.valueOf(status.value()).getReasonPhrase(),
            "Validation failed",
            path,
            errors);

    return Mono.just(ResponseEntity.status(status).headers(headers).body(errorResponse));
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
    final String path = getRequestPath(exchange.getRequest());
    final List<ApiResponse.FieldError> errors;
    final String message;
    if (unrecognized != null) {
      final String fieldName =
          unrecognized.getPropertyName() != null ? unrecognized.getPropertyName() : "unknown";
      errors = List.of(new ApiResponse.FieldError(fieldName, "Unknown field: '" + fieldName + "'"));
      message = "Invalid request body";
    } else if (unsupported != null) {
      errors = List.of(new ApiResponse.FieldError("code", UnsupportedSchemaVersionException.CODE));
      message = unsupported.getMessage();
    } else {
      errors = List.of();
      message = exception.getReason() != null ? exception.getReason() : "Invalid request";
    }
    final ApiResponse<Object> errorResponse =
        ApiResponse.error(
            HttpStatus.BAD_REQUEST.value(),
            HttpStatus.BAD_REQUEST.getReasonPhrase(),
            message,
            path,
            errors);
    return Mono.just(ResponseEntity.badRequest().headers(headers).body(errorResponse));
  }

  @Override
  protected Mono<ResponseEntity<Object>> createResponseEntity(
      @Nullable final Object body,
      @Nullable final HttpHeaders headers,
      final HttpStatusCode status,
      final ServerWebExchange exchange) {

    Object responseBody = body;
    if (!(body instanceof ApiResponse)) {
      final String path = getRequestPath(exchange.getRequest());
      final String message = (body instanceof String stringBody) ? stringBody : status.toString();

      responseBody =
          ApiResponse.error(
              status.value(),
              HttpStatus.valueOf(status.value()).getReasonPhrase(),
              message,
              path,
              List.of());
    }

    return super.createResponseEntity(responseBody, headers, status, exchange);
  }

  /**
   * Handle resource not found exceptions.
   *
   * @param exception the exception
   * @param request the current request
   * @return structured error response
   */
  @ExceptionHandler(ResourceNotFoundException.class)
  public ResponseEntity<ApiResponse<Object>> handleResourceNotFound(
      final ResourceNotFoundException exception, final ServerHttpRequest request) {
    final List<ApiResponse.FieldError> errors =
        exception.getResourceType() != null && exception.getResourceId() != null
            ? List.of(
                new ApiResponse.FieldError(
                    exception.getResourceType().toLowerCase(Locale.ENGLISH),
                    exception.getMessage()))
            : List.of();

    final String path = getRequestPath(request);
    final ApiResponse<Object> errorResponse =
        ApiResponse.error(
            HttpStatus.NOT_FOUND.value(),
            HttpStatus.NOT_FOUND.getReasonPhrase(),
            exception.getMessage(),
            path,
            errors);

    return ResponseEntity.status(HttpStatus.NOT_FOUND).body(errorResponse);
  }

  /**
   * Handle validation exceptions.
   *
   * @param exception the exception
   * @param request the current request
   * @return structured error response
   */
  @ExceptionHandler(ValidationException.class)
  public ResponseEntity<ApiResponse<Object>> handleValidationException(
      final ValidationException exception, final ServerHttpRequest request) {
    final List<ApiResponse.FieldError> errors =
        exception.getErrors().stream()
            .map(err -> new ApiResponse.FieldError("validation", err))
            .collect(Collectors.toList());

    final String path = getRequestPath(request);
    final ApiResponse<Object> errorResponse =
        ApiResponse.error(
            HttpStatus.BAD_REQUEST.value(),
            HttpStatus.BAD_REQUEST.getReasonPhrase(),
            exception.getMessage(),
            path,
            errors);

    return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(errorResponse);
  }

  /**
   * Handle supervisor settings that do not match the type's schema, one field error per setting.
   *
   * @param exception the exception
   * @param request the current request
   * @return the 400 response with a {@code settings.<key>} error for each problem
   */
  @ExceptionHandler(SettingsValidationException.class)
  public ResponseEntity<ApiResponse<Object>> handleSettingsValidation(
      final SettingsValidationException exception, final ServerHttpRequest request) {
    final List<ApiResponse.FieldError> errors =
        exception.getIssues().stream()
            .map(issue -> new ApiResponse.FieldError(issue.field(), issue.message()))
            .toList();
    return ResponseEntity.badRequest()
        .body(
            ApiResponse.error(
                HttpStatus.BAD_REQUEST.value(),
                HttpStatus.BAD_REQUEST.getReasonPhrase(),
                exception.getMessage(),
                getRequestPath(request),
                errors));
  }

  /**
   * Handle constraint violation exceptions from method-level validation.
   *
   * @param exception the exception
   * @param request the current request
   * @return structured error response
   */
  @ExceptionHandler(ConstraintViolationException.class)
  public ResponseEntity<ApiResponse<Object>> handleConstraintViolation(
      final ConstraintViolationException exception, final ServerHttpRequest request) {
    final List<ApiResponse.FieldError> errors =
        exception.getConstraintViolations().stream()
            .map(violation ->
                new ApiResponse.FieldError(
                    violation.getPropertyPath().toString(), violation.getMessage()))
            .collect(Collectors.toList());

    final String path = getRequestPath(request);
    final ApiResponse<Object> errorResponse =
        ApiResponse.error(
            HttpStatus.BAD_REQUEST.value(),
            HttpStatus.BAD_REQUEST.getReasonPhrase(),
            "Constraint violation",
            path,
            errors);

    return ResponseEntity.badRequest().body(errorResponse);
  }

  /**
   * Handle unrecognized property exceptions from JSON deserialization.
   *
   * @param exception the exception
   * @param request the current request
   * @return structured error response
   */
  @ExceptionHandler(UnrecognizedPropertyException.class)
  public ResponseEntity<ApiResponse<Object>> handleUnrecognizedProperty(
      final UnrecognizedPropertyException exception, final ServerHttpRequest request) {
    final String fieldName = exception.getPropertyName();
    final String message = "Unknown field: '" + fieldName + "'";
    final List<ApiResponse.FieldError> errors =
        List.of(new ApiResponse.FieldError(fieldName, message));

    final String path = getRequestPath(request);
    final ApiResponse<Object> errorResponse =
        ApiResponse.error(
            HttpStatus.BAD_REQUEST.value(),
            HttpStatus.BAD_REQUEST.getReasonPhrase(),
            "Invalid request body",
            path,
            errors);

    return ResponseEntity.badRequest().body(errorResponse);
  }

  /**
   * Handle missing sessions, workflows, executions and nodes reported by core.
   *
   * @param exception the exception
   * @param request the current request
   * @return structured 404 response
   */
  @ExceptionHandler(NotFoundException.class)
  public ResponseEntity<ApiResponse<Object>> handleNotFound(
      final NotFoundException exception, final ServerHttpRequest request) {
    return buildErrorResponse(HttpStatus.NOT_FOUND, exception.getMessage(), request);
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
  public ResponseEntity<ApiResponse<Object>> handleUnsupportedSchemaVersion(
      final UnsupportedSchemaVersionException exception, final ServerHttpRequest request) {
    return buildErrorResponse(
        HttpStatus.BAD_REQUEST,
        exception.getMessage(),
        request,
        List.of(new ApiResponse.FieldError("code", UnsupportedSchemaVersionException.CODE)));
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
  public ResponseEntity<ApiResponse<Object>> handleControlled(
      final ControlledBySupervisorException exception, final ServerHttpRequest request) {
    final List<ApiResponse.FieldError> errors = new java.util.ArrayList<>();
    errors.add(new ApiResponse.FieldError("code", ControlledBySupervisorException.CODE));
    if (exception.getSupervisorId() != null) {
      errors.add(new ApiResponse.FieldError("supervisor", exception.getSupervisorId()));
    }
    return buildErrorResponse(HttpStatus.CONFLICT, exception.getMessage(), request, errors);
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
  public ResponseEntity<ApiResponse<Object>> handleOwnershipConflict(
      final OwnershipConflictException exception, final ServerHttpRequest request) {
    final List<ApiResponse.FieldError> errors = new java.util.ArrayList<>();
    errors.add(new ApiResponse.FieldError("code", OwnershipConflictException.CODE));
    exception
        .getConflicts()
        .forEach(c -> errors.add(new ApiResponse.FieldError("supervisor", c.otherSupervisorId())));
    return buildErrorResponse(HttpStatus.CONFLICT, exception.getMessage(), request, errors);
  }

  /**
   * Handles a command to an agent that was refused: the status of the reason (403, 409, 413 or 429)
   * and a {@code code} (and the missing {@code capability}) in the {@code errors}.
   *
   * @param exception the refusal
   * @param request the request
   * @return the error response
   */
  @ExceptionHandler(AgentSteeringException.class)
  public ResponseEntity<ApiResponse<Object>> handleAgentSteering(
      final AgentSteeringException exception, final ServerHttpRequest request) {
    final List<ApiResponse.FieldError> errors = new java.util.ArrayList<>();
    errors.add(new ApiResponse.FieldError("code", exception.reason().code()));
    if (exception.capability() != null) {
      errors.add(new ApiResponse.FieldError("capability", exception.capability()));
    }
    return buildErrorResponse(
        HttpStatus.valueOf(exception.reason().status()), exception.getMessage(), request, errors);
  }

  /**
   * Handles a command refused by a supervisor as forbidden.
   *
   * @param exception the refusal
   * @param request the request
   * @return the error response
   */
  @ExceptionHandler(ControlRejectedException.class)
  public ResponseEntity<ApiResponse<Object>> handleControlRejected(
      final ControlRejectedException exception, final ServerHttpRequest request) {
    return buildErrorResponse(
        HttpStatus.FORBIDDEN,
        exception.getMessage(),
        request,
        List.of(new ApiResponse.FieldError("code", "CONTROL_REJECTED")));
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
  public ResponseEntity<ApiResponse<Map<String, String>>> handleAwaitingApproval(
      final ControlAwaitingApprovalException exception, final ServerHttpRequest request) {
    return ResponseEntity.accepted()
        .body(
            ApiResponse.success(
                HttpStatus.ACCEPTED.value(),
                "Command awaits approval",
                Map.of(
                    "status",
                    ControlAwaitingApprovalException.STATUS,
                    "requestId",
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
  public ResponseEntity<ApiResponse<Object>> handleInputForbidden(
      final InputForbiddenException exception, final ServerHttpRequest request) {
    return buildErrorResponse(
        HttpStatus.FORBIDDEN,
        exception.getMessage(),
        request,
        List.of(new ApiResponse.FieldError("rule", exception.rule())));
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
  public ResponseEntity<ApiResponse<Object>> handleInputAnswered(
      final InputAnsweredException exception, final ServerHttpRequest request) {
    final String decision = exception.decision();
    final String responder = exception.responder();
    return buildErrorResponse(
        HttpStatus.CONFLICT,
        exception.getMessage(),
        request,
        // the decision and the responder are both known or both unknown
        decision == null
            ? List.of()
            : List.of(
                new ApiResponse.FieldError("decision", decision),
                new ApiResponse.FieldError("responder", String.valueOf(responder))));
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
  public ResponseEntity<ApiResponse<Object>> handleInputLimit(
      final InputLimitException exception, final ServerHttpRequest request) {
    return buildErrorResponse(HttpStatus.TOO_MANY_REQUESTS, exception.getMessage(), request);
  }

  /**
   * Handles a one-time answer that was refused as forbidden, with one message for every cause.
   *
   * @param exception the exception
   * @param request the request
   * @return the error response
   */
  @ExceptionHandler(InvalidAnswerTokenException.class)
  public ResponseEntity<ApiResponse<Object>> handleInvalidAnswerToken(
      final InvalidAnswerTokenException exception, final ServerHttpRequest request) {
    // the same answer for every kind of bad token, so nobody can probe which requests exist
    return buildErrorResponse(HttpStatus.FORBIDDEN, InvalidAnswerTokenException.MESSAGE, request);
  }

  /**
   * Handles an answer that does not fit its request as unprocessable.
   *
   * @param exception the exception
   * @param request the request
   * @return the error response
   */
  @ExceptionHandler(InputRejectedException.class)
  public ResponseEntity<ApiResponse<Object>> handleInputRejected(
      final InputRejectedException exception, final ServerHttpRequest request) {
    return buildErrorResponse(HttpStatus.UNPROCESSABLE_CONTENT, exception.getMessage(), request);
  }

  /**
   * Handles illegal-argument errors as bad requests.
   *
   * @param exception the exception
   * @param request the request
   * @return the 400 response
   */
  @ExceptionHandler(IllegalArgumentException.class)
  public ResponseEntity<ApiResponse<Object>> handleIllegalArgument(
      final IllegalArgumentException exception, final ServerHttpRequest request) {
    return buildErrorResponse(HttpStatus.BAD_REQUEST, exception.getMessage(), request);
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
  public ResponseEntity<ApiResponse<Object>> handleExpressionParse(
      final org.springframework.expression.ParseException exception,
      final ServerHttpRequest request) {
    return buildErrorResponse(
        HttpStatus.BAD_REQUEST, "Invalid expression: " + exception.getMessage(), request);
  }

  /**
   * Handle a start sent to a standby server.
   *
   * @param exception the exception
   * @param request the current request
   * @return structured 503 response
   */
  @ExceptionHandler(NotLeaderException.class)
  public ResponseEntity<ApiResponse<Object>> handleNotLeader(
      final NotLeaderException exception, final ServerHttpRequest request) {
    final ResponseEntity<ApiResponse<Object>> response =
        buildErrorResponse(HttpStatus.SERVICE_UNAVAILABLE, exception.getMessage(), request);
    return ResponseEntity.status(response.getStatusCode())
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
  public ResponseEntity<ApiResponse<Object>> handleExecutionRejected(
      final ExecutionRejectedException exception, final ServerHttpRequest request) {
    return buildErrorResponse(HttpStatus.TOO_MANY_REQUESTS, exception.getMessage(), request);
  }

  /**
   * Handle requests that the target's current state does not allow.
   *
   * @param exception the exception
   * @param request the current request
   * @return structured 409 response
   */
  @ExceptionHandler(ConflictException.class)
  public ResponseEntity<ApiResponse<Object>> handleConflict(
      final ConflictException exception, final ServerHttpRequest request) {
    return buildErrorResponse(HttpStatus.CONFLICT, exception.getMessage(), request);
  }

  /**
   * Handles a body over the in-memory limit as 413, whichever endpoint read it.
   *
   * @param exception the limit failure
   * @param request the current request
   * @return structured 413 response
   */
  @ExceptionHandler(org.springframework.core.io.buffer.DataBufferLimitException.class)
  public ResponseEntity<ApiResponse<Object>> handleBodyTooLarge(
      final org.springframework.core.io.buffer.DataBufferLimitException exception,
      final ServerHttpRequest request) {
    return buildErrorResponse(HttpStatus.CONTENT_TOO_LARGE, "Request body too large", request);
  }

  /**
   * Handle illegal state exceptions.
   *
   * @param exception the exception
   * @param request the current request
   * @return structured error response
   */
  @ExceptionHandler(IllegalStateException.class)
  public ResponseEntity<ApiResponse<Object>> handleIllegalState(
      final IllegalStateException exception, final ServerHttpRequest request) {
    log.atError().setCause(exception).log("Illegal state");
    return buildErrorResponse(HttpStatus.INTERNAL_SERVER_ERROR, null, request);
  }

  /**
   * Handle all other exceptions.
   *
   * @param exception the exception
   * @param request the current request
   * @return structured error response
   */
  @ExceptionHandler(Exception.class)
  public ResponseEntity<ApiResponse<Object>> handleGenericException(
      final Exception exception, final ServerHttpRequest request) {
    log.atError().setCause(exception).log("Unhandled exception occurred");
    return buildErrorResponse(HttpStatus.INTERNAL_SERVER_ERROR, null, request);
  }

  private ResponseEntity<ApiResponse<Object>> buildErrorResponse(
      final HttpStatus status, final String message, final ServerHttpRequest request) {
    return buildErrorResponse(status, message, request, List.of());
  }

  private ResponseEntity<ApiResponse<Object>> buildErrorResponse(
      final HttpStatus status,
      final String message,
      final ServerHttpRequest request,
      final List<ApiResponse.FieldError> errors) {
    final String path = getRequestPath(request);
    // Server errors never echo exception text; the request ID lets support find the logged cause.
    final String body =
        status.is5xxServerError()
            ? "An unexpected error occurred. Reference: " + requestId(request)
            : message;
    final ApiResponse<Object> errorResponse =
        ApiResponse.error(status.value(), status.getReasonPhrase(), body, path, errors);
    return ResponseEntity.status(status).body(errorResponse);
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
