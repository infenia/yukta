// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.infenia.yukta.model.api.ApiResponse;
import com.infenia.yukta.testsupport.ExpectedErrorLog;
import jakarta.validation.ConstraintViolationException;
import java.util.List;
import java.util.Set;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.RequestPath;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.support.WebExchangeBindException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;
import reactor.test.StepVerifier;
import tools.jackson.databind.exc.UnrecognizedPropertyException;

/** Tests for GlobalExceptionHandler. */
@NoArgsConstructor
@SuppressWarnings({"PMD.TooManyMethods", "PMD.AvoidDuplicateLiterals"})
@ExpectedErrorLog("ERROR com.infenia.yukta.exception.GlobalExceptionHandler - ")
class GlobalExceptionHandlerTest {

  /** Validation failed message constant. */
  private static final String VALIDATION_FAILED = "Validation failed";

  /** Constraint violation message constant. */
  private static final String CONSTRAINT_VIOLATION = "Constraint violation";

  /** Invalid request body message constant. */
  private static final String INVALID_REQUEST_BODY = "Invalid request body";

  /** Unchecked suppression constant. */
  private static final String UNCHECKED_SUPPRESSION = "unchecked";

  /** API path constant. */
  private static final String API_PATH = "/api";

  /** Object name constant. */
  private static final String OBJ = "obj";

  /** Error message constant. */
  private static final String ERROR = "error";

  /** Exception handler for testing. */
  private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

  @Test
  @SuppressWarnings(UNCHECKED_SUPPRESSION)
  void testHandleWebExchangeBindException() {
    final BeanPropertyBindingResult result = new BeanPropertyBindingResult(new Object(), OBJ);
    result.addError(new FieldError(OBJ, "field", "rejected", false, null, null, "message"));
    final WebExchangeBindException exception = new WebExchangeBindException(null, result);

    final ServerWebExchange exchange = mock(ServerWebExchange.class);
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(exchange.getRequest()).thenReturn(request);
    when(request.getPath()).thenReturn(RequestPath.parse(API_PATH, "/"));

    StepVerifier.create(
            handler.handleWebExchangeBindException(
                exception, new HttpHeaders(), HttpStatus.BAD_REQUEST, exchange))
        .expectNextMatches(resp -> {
          final ApiResponse<Object> body = (ApiResponse<Object>) resp.getBody();
          return resp.getStatusCode() == HttpStatus.BAD_REQUEST
              && body.status() == 400
              && VALIDATION_FAILED.equals(body.message())
              && API_PATH.equals(body.path())
              && body.errors().size() == 1
              && "field".equals(body.errors().get(0).field());
        })
        .verifyComplete();
  }

  @Test
  @SuppressWarnings(UNCHECKED_SUPPRESSION)
  void testCreateResponseEntity() {
    final ServerWebExchange exchange = mock(ServerWebExchange.class);
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(exchange.getRequest()).thenReturn(request);
    when(request.getPath()).thenReturn(RequestPath.parse("/create", "/"));

    // Case body not ApiResponse
    StepVerifier.create(
            handler.createResponseEntity(
                "error msg", new HttpHeaders(), HttpStatusCode.valueOf(404), exchange))
        .expectNextMatches(resp -> {
          final ApiResponse<Object> body = (ApiResponse<Object>) resp.getBody();
          return resp.getStatusCode().value() == 404
              && body.status() == 404
              && "error msg".equals(body.message())
              && "/create".equals(body.path());
        })
        .verifyComplete();

    // Case body not ApiResponse and not String
    StepVerifier.create(
            handler.createResponseEntity(
                null, new HttpHeaders(), HttpStatusCode.valueOf(500), exchange))
        .expectNextMatches(resp -> {
          final ApiResponse<Object> body = (ApiResponse<Object>) resp.getBody();
          return resp.getStatusCode().value() == 500
              && body.status() == 500
              && "500 INTERNAL_SERVER_ERROR".equals(body.message());
        })
        .verifyComplete();

    // Case body IS ApiResponse
    final ApiResponse<Object> existing = ApiResponse.success(200, "OK", "data");
    StepVerifier.create(
            handler.createResponseEntity(
                existing, new HttpHeaders(), HttpStatusCode.valueOf(200), exchange))
        .expectNextMatches(resp -> {
          final ApiResponse<Object> body = (ApiResponse<Object>) resp.getBody();
          return resp.getStatusCode().value() == 200 && body.equals(existing);
        })
        .verifyComplete();
  }

  @Test
  void testHandleConstraintViolation() {
    final jakarta.validation.ConstraintViolation<?> violation =
        mock(jakarta.validation.ConstraintViolation.class);
    final jakarta.validation.Path path = mock(jakarta.validation.Path.class);
    when(path.toString()).thenReturn("property");
    when(violation.getPropertyPath()).thenReturn(path);
    when(violation.getMessage()).thenReturn("violation message");

    final ConstraintViolationException exception =
        new ConstraintViolationException(Set.of(violation));
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse(API_PATH, "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleConstraintViolation(exception, request);
    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    final ApiResponse<Object> body = resp.getBody();
    assertThat(body).isNotNull();
    assertThat(body.status()).isEqualTo(400);
    assertThat(body.message()).isEqualTo(CONSTRAINT_VIOLATION);
    assertThat(body.path()).isEqualTo(API_PATH);
    assertThat(body.errors()).hasSize(1);
    assertThat(body.errors().get(0).field()).isEqualTo("property");
    assertThat(body.errors().get(0).message()).isEqualTo("violation message");
  }

  @Test
  void testHandleResourceNotFoundException() {
    final ResourceNotFoundException exception =
        new ResourceNotFoundException("Session", "sess-123");
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/api/session", "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleResourceNotFound(exception, request);
    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    final ApiResponse<Object> body = resp.getBody();
    assertThat(body).isNotNull();
    assertThat(body.status()).isEqualTo(404);
    assertThat(body.message()).isEqualTo("Session not found: 'sess-123'");
    assertThat(body.path()).isEqualTo("/api/session");
    assertThat(body.errors()).hasSize(1);
    assertThat(body.errors().get(0).field()).isEqualTo("session");
  }

  @Test
  void testHandleValidationException() {
    final ValidationException exception =
        new ValidationException(
            VALIDATION_FAILED, List.of("Field A is required", "Field B must be positive"));
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/api/validate", "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleValidationException(exception, request);
    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    final ApiResponse<Object> body = resp.getBody();
    assertThat(body).isNotNull();
    assertThat(body.status()).isEqualTo(400);
    assertThat(body.message()).isEqualTo(VALIDATION_FAILED);
    assertThat(body.path()).isEqualTo("/api/validate");
    assertThat(body.errors()).hasSize(2);
  }

  @Test
  void settingsValidationGivesOneFieldErrorPerIssue() {
    final var exception =
        new com.infenia.yukta.service.supervisor.SettingsValidationException(
            List.of(
                new com.infenia.yukta.service.supervisor.SettingsValidationException.Issue(
                    "settings.bogus", "is not a setting of this type"),
                new com.infenia.yukta.service.supervisor.SettingsValidationException.Issue(
                    "settings.url", "is required")));
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/api/v1/supervisors", "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleSettingsValidation(exception, request);

    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(resp.getBody().errors())
        .extracting(ApiResponse.FieldError::field)
        .containsExactly("settings.bogus", "settings.url");
  }

  @Test
  void testHandleIllegalArgument() {
    final IllegalArgumentException exception = new IllegalArgumentException("invalid arg");
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/arg", "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleIllegalArgument(exception, request);
    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    final ApiResponse<Object> body = resp.getBody();
    assertThat(body).isNotNull();
    assertThat(body.message()).isEqualTo("invalid arg");
    assertThat(body.path()).isEqualTo("/arg");
  }

  @Test
  void testHandleBodyTooLarge_is413() {
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/api/v1/sessions", "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleBodyTooLarge(
            new org.springframework.core.io.buffer.DataBufferLimitException("over"), request);

    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
    assertThat(resp.getBody().message()).isEqualTo("Request body too large");
  }

  @Test
  void testHandleExpressionParse_isBadRequest() {
    final var exception =
        assertThrows(
            org.springframework.expression.ParseException.class,
            () ->
                new org.springframework.expression.spel.standard.SpelExpressionParser()
                    .parseExpression("pa?load.n"));
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/api/v1/sessions", "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleExpressionParse(exception, request);

    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(resp.getBody().message()).startsWith("Invalid expression: ").contains("pa?load.n");
  }

  @Test
  void testHandleIllegalState() {
    final IllegalStateException exception = new IllegalStateException("bad state");
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/state", "/"));

    final ResponseEntity<ApiResponse<Object>> resp = handler.handleIllegalState(exception, request);
    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    final ApiResponse<Object> body = resp.getBody();
    assertThat(body).isNotNull();
    assertThat(body.message())
        .startsWith("An unexpected error occurred")
        .doesNotContain("bad state");
  }

  @Test
  void testHandleGenericException() {
    final Exception exception = new Exception("fatal");
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/fatal", "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleGenericException(exception, request);
    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    final ApiResponse<Object> body = resp.getBody();
    assertThat(body).isNotNull();
    assertThat(body.message()).startsWith("An unexpected error occurred").doesNotContain("fatal");
    assertThat(body.path()).isEqualTo("/fatal");
  }

  @Test
  @SuppressWarnings(UNCHECKED_SUPPRESSION)
  void testHandleWebExchangeBindException_multipleErrors() {
    final BeanPropertyBindingResult result = new BeanPropertyBindingResult(new Object(), OBJ);
    result.addError(new FieldError(OBJ, "field1", "message1"));
    result.addError(new FieldError(OBJ, "field2", "message2"));
    final WebExchangeBindException exception = new WebExchangeBindException(null, result);

    final ServerWebExchange exchange = mock(ServerWebExchange.class);
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(exchange.getRequest()).thenReturn(request);
    when(request.getPath()).thenReturn(RequestPath.parse("/api/multi", "/"));

    StepVerifier.create(
            handler.handleWebExchangeBindException(
                exception, new HttpHeaders(), HttpStatus.BAD_REQUEST, exchange))
        .expectNextMatches(resp -> {
          final ApiResponse<Object> body = (ApiResponse<Object>) resp.getBody();
          return body != null
              && body.errors().size() == 2
              && "field1".equals(body.errors().get(0).field())
              && "field2".equals(body.errors().get(1).field())
              && body.status() == 400;
        })
        .verifyComplete();
  }

  @Test
  @SuppressWarnings(UNCHECKED_SUPPRESSION)
  void testHandleServerWebInputException_withUnrecognizedProperty() {
    final UnrecognizedPropertyException unrecognizedEx = mock(UnrecognizedPropertyException.class);
    when(unrecognizedEx.getPropertyName()).thenReturn("extraField");

    final ServerWebInputException exception =
        new ServerWebInputException(ERROR, null, unrecognizedEx);

    final ServerWebExchange exchange = mock(ServerWebExchange.class);
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(exchange.getRequest()).thenReturn(request);
    when(request.getPath()).thenReturn(RequestPath.parse("/api/input", "/"));

    StepVerifier.create(
            handler.handleServerWebInputException(
                exception, new HttpHeaders(), HttpStatus.BAD_REQUEST, exchange))
        .expectNextMatches(resp -> {
          final ApiResponse<Object> body = (ApiResponse<Object>) resp.getBody();
          return resp.getStatusCode() == HttpStatus.BAD_REQUEST
              && body.status() == 400
              && INVALID_REQUEST_BODY.equals(body.message())
              && body.errors().size() == 1
              && "extraField".equals(body.errors().get(0).field())
              && "Unknown field: 'extraField'".equals(body.errors().get(0).message());
        })
        .verifyComplete();
  }

  @Test
  @SuppressWarnings(UNCHECKED_SUPPRESSION)
  void testHandleServerWebInputException_nestedUnrecognizedProperty() {
    final UnrecognizedPropertyException unrecognizedEx = mock(UnrecognizedPropertyException.class);
    when(unrecognizedEx.getPropertyName()).thenReturn("nestedField");

    final RuntimeException middle = new RuntimeException("intermediate", unrecognizedEx);
    final ServerWebInputException exception = new ServerWebInputException(ERROR, null, middle);

    final ServerWebExchange exchange = mock(ServerWebExchange.class);
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(exchange.getRequest()).thenReturn(request);
    when(request.getPath()).thenReturn(RequestPath.parse("/api/nested", "/"));

    StepVerifier.create(
            handler.handleServerWebInputException(
                exception, new HttpHeaders(), HttpStatus.BAD_REQUEST, exchange))
        .expectNextMatches(resp -> {
          final ApiResponse<Object> body = (ApiResponse<Object>) resp.getBody();
          return body != null && "nestedField".equals(body.errors().get(0).field());
        })
        .verifyComplete();
  }

  @Test
  @SuppressWarnings(UNCHECKED_SUPPRESSION)
  void testCreateResponseEntity_stringBody() {
    final ServerWebExchange exchange = mock(ServerWebExchange.class);
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(exchange.getRequest()).thenReturn(request);
    when(request.getPath()).thenReturn(RequestPath.parse("/test", "/"));

    StepVerifier.create(
            handler.createResponseEntity(
                "custom error message", new HttpHeaders(), HttpStatus.BAD_REQUEST, exchange))
        .expectNextMatches(resp -> {
          final ApiResponse<Object> body = (ApiResponse<Object>) resp.getBody();
          return body != null
              && "custom error message".equals(body.message())
              && resp.getStatusCode() == HttpStatus.BAD_REQUEST
              && body.status() == 400;
        })
        .verifyComplete();
  }

  @Test
  @SuppressWarnings(UNCHECKED_SUPPRESSION)
  void testCreateResponseEntity_nullBody() {
    final ServerWebExchange exchange = mock(ServerWebExchange.class);
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(exchange.getRequest()).thenReturn(request);
    when(request.getPath()).thenReturn(RequestPath.parse("/null", "/"));

    StepVerifier.create(
            handler.createResponseEntity(
                null, new HttpHeaders(), HttpStatus.INTERNAL_SERVER_ERROR, exchange))
        .expectNextMatches(resp -> {
          final ApiResponse<Object> body = (ApiResponse<Object>) resp.getBody();
          return body != null
              && "500 INTERNAL_SERVER_ERROR".equals(body.message())
              && resp.getStatusCode() == HttpStatus.INTERNAL_SERVER_ERROR
              && body.status() == 500;
        })
        .verifyComplete();
  }

  @Test
  @SuppressWarnings(UNCHECKED_SUPPRESSION)
  void testCreateResponseEntity_alreadyApiResponse() {
    final ApiResponse<String> existingResponse =
        ApiResponse.success(200, "Already formatted", "data");

    final ServerWebExchange exchange = mock(ServerWebExchange.class);
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(exchange.getRequest()).thenReturn(request);
    when(request.getPath()).thenReturn(RequestPath.parse("/api", "/"));

    StepVerifier.create(
            handler.createResponseEntity(
                existingResponse, new HttpHeaders(), HttpStatus.OK, exchange))
        .expectNextMatches(resp -> {
          final ApiResponse<Object> body = (ApiResponse<Object>) resp.getBody();
          return body != null
              && body.equals(existingResponse)
              && resp.getStatusCode() == HttpStatus.OK;
        })
        .verifyComplete();
  }

  @Test
  void testHandleResourceNotFoundException_withoutResourceTypeAndId() {
    final ResourceNotFoundException exception = new ResourceNotFoundException("Custom message");
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/api/resource", "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleResourceNotFound(exception, request);
    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    final ApiResponse<Object> body = resp.getBody();
    assertThat(body).isNotNull();
    assertThat(body.message()).isEqualTo("Custom message");
    assertThat(body.errors()).isEmpty();
  }

  @Test
  void testHandleResourceNotFoundException_withResourceTypeOnly() {
    final ResourceNotFoundException exception = new ResourceNotFoundException("Workflow", null);
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/workflows", "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleResourceNotFound(exception, request);
    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    final ApiResponse<Object> body = resp.getBody();
    assertThat(body).isNotNull();
    assertThat(body.status()).isEqualTo(404);
    assertThat(body.errors()).isEmpty();
  }

  @Test
  void testHandleValidationException_singleError() {
    final ValidationException exception = new ValidationException(VALIDATION_FAILED);
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/validate", "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleValidationException(exception, request);
    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    final ApiResponse<Object> body = resp.getBody();
    assertThat(body).isNotNull();
    assertThat(body.status()).isEqualTo(400);
    assertThat(body.message()).isEqualTo(VALIDATION_FAILED);
    assertThat(body.errors()).hasSize(1);
    assertThat(body.errors().get(0).field()).isEqualTo("validation");
  }

  @Test
  void testHandleValidationException_multipleErrors() {
    final ValidationException exception =
        new ValidationException(VALIDATION_FAILED, List.of("Error 1", "Error 2", "Error 3"));
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/validate", "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleValidationException(exception, request);
    assertThat(resp.getStatusCode())
        .as("status should be BAD_REQUEST")
        .isEqualTo(HttpStatus.BAD_REQUEST);
    final ApiResponse<Object> body = resp.getBody();
    assertThat(body).as("response body should not be null").isNotNull();
    assertThat(body.status()).isEqualTo(400);
    assertThat(body.message()).isEqualTo(VALIDATION_FAILED);
    assertThat(body.errors()).as("errors should have 3 items").hasSize(3);
    assertThat(body.errors())
        .allMatch(err -> "validation".equals(err.field()))
        .extracting(ApiResponse.FieldError::message)
        .containsExactly("Error 1", "Error 2", "Error 3");
  }

  @Test
  void testHandleConstraintViolation_multipleViolations() {
    final jakarta.validation.ConstraintViolation<?> violation1 =
        mock(jakarta.validation.ConstraintViolation.class);
    final jakarta.validation.ConstraintViolation<?> violation2 =
        mock(jakarta.validation.ConstraintViolation.class);
    final jakarta.validation.Path path1 = mock(jakarta.validation.Path.class);
    final jakarta.validation.Path path2 = mock(jakarta.validation.Path.class);

    when(path1.toString()).thenReturn("field1");
    when(path2.toString()).thenReturn("field2");
    when(violation1.getPropertyPath()).thenReturn(path1);
    when(violation2.getPropertyPath()).thenReturn(path2);
    when(violation1.getMessage()).thenReturn("message1");
    when(violation2.getMessage()).thenReturn("message2");

    final ConstraintViolationException exception =
        new ConstraintViolationException(Set.of(violation1, violation2));
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/api", "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleConstraintViolation(exception, request);
    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    final ApiResponse<Object> body = resp.getBody();
    assertThat(body).isNotNull();
    assertThat(body.errors()).hasSize(2);
    assertThat(body.message()).isEqualTo(CONSTRAINT_VIOLATION);
    assertThat(body.status()).isEqualTo(400);
  }

  @Test
  void testHandleUnrecognizedProperty() {
    final UnrecognizedPropertyException exception = mock(UnrecognizedPropertyException.class);
    when(exception.getPropertyName()).thenReturn("unknownProperty");

    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/api/body", "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleUnrecognizedProperty(exception, request);
    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    final ApiResponse<Object> body = resp.getBody();
    assertThat(body).isNotNull();
    assertThat(body.status()).isEqualTo(400);
    assertThat(body.message()).isEqualTo(INVALID_REQUEST_BODY);
    assertThat(body.errors()).hasSize(1);
    assertThat(body.errors().get(0).field()).isEqualTo("unknownProperty");
    assertThat(body.errors().get(0).message()).isEqualTo("Unknown field: 'unknownProperty'");
  }

  @Test
  void testHandleIllegalArgument_withMessage() {
    final IllegalArgumentException exception = new IllegalArgumentException("argument was invalid");
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/args", "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleIllegalArgument(exception, request);
    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    final ApiResponse<Object> body = resp.getBody();
    assertThat(body).isNotNull();
    assertThat(body.status()).isEqualTo(400);
    assertThat(body.message()).isEqualTo("argument was invalid");
    assertThat(body.path()).isEqualTo("/args");
    assertThat(body.errors()).isEmpty();
  }

  @Test
  void testHandleIllegalArgument_emptyMessage() {
    final IllegalArgumentException exception = new IllegalArgumentException();
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/args", "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleIllegalArgument(exception, request);
    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    final ApiResponse<Object> body = resp.getBody();
    assertThat(body).isNotNull();
    assertThat(body.status()).isEqualTo(400);
  }

  @Test
  void testHandleIllegalState_withMessage() {
    final IllegalStateException exception = new IllegalStateException("system in invalid state");
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/state", "/"));

    final ResponseEntity<ApiResponse<Object>> resp = handler.handleIllegalState(exception, request);
    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    final ApiResponse<Object> body = resp.getBody();
    assertThat(body).isNotNull();
    assertThat(body.status()).isEqualTo(500);
    assertThat(body.message()).doesNotContain("system in invalid state");
  }

  @Test
  void testHandleIllegalState_emptyMessage() {
    final IllegalStateException exception = new IllegalStateException();
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/state", "/"));

    final ResponseEntity<ApiResponse<Object>> resp = handler.handleIllegalState(exception, request);
    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    final ApiResponse<Object> body = resp.getBody();
    assertThat(body).isNotNull();
    assertThat(body.status()).isEqualTo(500);
  }

  @Test
  @ExtendWith(OutputCaptureExtension.class)
  void testHandleGenericException_logsErrorWithCause(final CapturedOutput output) {
    final Exception cause = new RuntimeException("root cause");
    final Exception exception = new Exception("wrapper", cause);
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/error", "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleGenericException(exception, request);
    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat(output.getAll()).contains("Unhandled exception occurred");
  }

  @Test
  void testHandleGenericException_nullMessage() {
    final Exception exception = new Exception();
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/error", "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleGenericException(exception, request);
    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    final ApiResponse<Object> body = resp.getBody();
    assertThat(body).isNotNull();
    assertThat(body.status()).isEqualTo(500);
    assertThat(body.message()).startsWith("An unexpected error occurred");
  }

  @Test
  void testHandleResourceNotFound_errorFieldLowercase() {
    final ResourceNotFoundException exception = new ResourceNotFoundException("Session", "test-id");
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/sessions", "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleResourceNotFound(exception, request);
    final ApiResponse<Object> body = resp.getBody();
    assertThat(body).isNotNull();
    assertThat(body.errors()).hasSize(1);
    assertThat(body.errors().get(0).field()).isEqualTo("session");
  }

  @Test
  void testConstructor() {
    final GlobalExceptionHandler handlerInstance = new GlobalExceptionHandler();
    assertThat(handlerInstance).isNotNull();
  }

  @Test
  @SuppressWarnings(UNCHECKED_SUPPRESSION)
  void testHandleServerWebInputException_unrecognizedIsNull() {
    final ServerWebInputException exception = new ServerWebInputException(ERROR, null, null);

    final ServerWebExchange exchange = mock(ServerWebExchange.class);
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(exchange.getRequest()).thenReturn(request);
    when(request.getPath()).thenReturn(RequestPath.parse("/api/input", "/"));

    StepVerifier.create(
            handler.handleServerWebInputException(
                exception, new HttpHeaders(), HttpStatus.BAD_REQUEST, exchange))
        .expectNextMatches(resp -> {
          final ApiResponse<Object> body = (ApiResponse<Object>) resp.getBody();
          assertThat(body.errors()).isEmpty();
          assertThat(body.message()).doesNotContain("Unknown field");
          return true;
        })
        .verifyComplete();
  }

  @Test
  @SuppressWarnings(UNCHECKED_SUPPRESSION)
  void testHandleServerWebInputException_propertyNameIsNull() {
    final UnrecognizedPropertyException unrecognizedEx = mock(UnrecognizedPropertyException.class);
    when(unrecognizedEx.getPropertyName()).thenReturn(null);

    final ServerWebInputException exception =
        new ServerWebInputException(ERROR, null, unrecognizedEx);

    final ServerWebExchange exchange = mock(ServerWebExchange.class);
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(exchange.getRequest()).thenReturn(request);
    when(request.getPath()).thenReturn(RequestPath.parse("/api/input", "/"));

    StepVerifier.create(
            handler.handleServerWebInputException(
                exception, new HttpHeaders(), HttpStatus.BAD_REQUEST, exchange))
        .expectNextMatches(resp -> {
          final ApiResponse<Object> body = (ApiResponse<Object>) resp.getBody();
          assertThat(body.errors().get(0).field()).isEqualTo("unknown");
          return true;
        })
        .verifyComplete();
  }

  @Test
  void testHandleExecutionRejectedIsTooManyRequests() {
    final var exception =
        new com.infenia.yukta.service.ExecutionRejectedException("Execution limit reached");
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/workflow/start", "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleExecutionRejected(exception, request);

    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(resp.getBody()).isNotNull();
    assertThat(resp.getBody().message()).isEqualTo("Execution limit reached");
  }

  @Test
  @SuppressWarnings(UNCHECKED_SUPPRESSION)
  void testHandleServerWebInputException_withoutReasonUsesDefaultMessage() {
    final ServerWebInputException exception = new ServerWebInputException((String) null);
    final ServerWebExchange exchange = mock(ServerWebExchange.class);
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(exchange.getRequest()).thenReturn(request);
    when(request.getPath()).thenReturn(RequestPath.parse("/api/input", "/"));

    StepVerifier.create(
            handler.handleServerWebInputException(
                exception, new HttpHeaders(), HttpStatus.BAD_REQUEST, exchange))
        .assertNext(resp -> {
          final ApiResponse<Object> body = (ApiResponse<Object>) resp.getBody();
          assertThat(body).isNotNull();
          assertThat(body.message()).isEqualTo("Invalid request");
        })
        .verifyComplete();
  }

  @Test
  void testHandleGenericException_quotesTheRequestId() {
    final ServerHttpRequest request =
        org.springframework.mock.http.server.reactive.MockServerHttpRequest.get("/fatal")
            .header(com.infenia.yukta.filter.RequestTracingFilter.X_REQUEST_ID, "rid-42")
            .build();

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleGenericException(new IllegalStateException("x"), request);

    assertThat(resp.getBody()).isNotNull();
    assertThat(resp.getBody().message()).endsWith("Reference: rid-42");
  }

  @Test
  void testHandleNotLeader_isServiceUnavailable() {
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/workflow/start", "/"));

    final ResponseEntity<ApiResponse<Object>> resp =
        handler.handleNotLeader(new com.infenia.yukta.service.leader.NotLeaderException(), request);

    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
  }

  @Test
  void supervisorRefusalsCarryTheirCodeAndTheOwner() {
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse(API_PATH, "/"));
    final var controlled =
        handler.handleControlled(
            new com.infenia.yukta.service.review.ControlledBySupervisorException(
                "guard", "guard controls this."),
            request);
    assertThat(controlled.getStatusCode().value()).isEqualTo(409);
    assertThat(controlled.getBody().errors())
        .extracting(e -> e.field() + "=" + e.message())
        .containsExactly("code=CONTROLLED_BY_SUPERVISOR", "supervisor=guard");

    final var nobody =
        handler.handleControlled(
            new com.infenia.yukta.service.review.ControlledBySupervisorException(null, "off"),
            request);
    assertThat(nobody.getBody().errors())
        .extracting(ApiResponse.FieldError::field)
        .containsExactly("code");

    final var conflict =
        handler.handleOwnershipConflict(
            new com.infenia.yukta.service.supervisor.ownership.OwnershipConflictException(
                List.of(
                    new com.infenia.yukta.service.supervisor.ownership.OwnershipConflict(
                        "a", "b", "workflow w is"))),
            request);
    assertThat(conflict.getStatusCode().value()).isEqualTo(409);
    assertThat(conflict.getBody().errors())
        .extracting(e -> e.field() + "=" + e.message())
        .containsExactly("code=OWNERSHIP_CONFLICT", "supervisor=b");

    final var rejected =
        handler.handleControlRejected(
            new com.infenia.yukta.service.review.ControlRejectedException("guard: closed"),
            request);
    assertThat(rejected.getStatusCode().value()).isEqualTo(403);
    assertThat(rejected.getBody().errors())
        .extracting(ApiResponse.FieldError::message)
        .containsExactly("CONTROL_REJECTED");
  }

  @Test
  void notFoundIs404WithTheMessage() {
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/api/workflows", "/"));

    final var resp =
        handler.handleNotFound(
            new com.infenia.yukta.service.NotFoundException("workflow w1 not found"), request);

    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(resp.getBody().message()).isEqualTo("workflow w1 not found");
    assertThat(resp.getBody().path()).isEqualTo("/api/workflows");
    assertThat(resp.getBody().errors()).isEmpty();
  }

  @Test
  void conflictIs409WithTheMessage() {
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse(API_PATH, "/"));

    final var resp =
        handler.handleConflict(
            new com.infenia.yukta.service.ConflictException("already running"), request);

    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(resp.getBody().message()).isEqualTo("already running");
  }

  @Test
  void unsupportedSchemaVersionIs400WithTheCode() {
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse(API_PATH, "/"));

    final var resp =
        handler.handleUnsupportedSchemaVersion(
            new com.infenia.yukta.model.workflow.UnsupportedSchemaVersionException(
                "workflow definition", 9, 1),
            request);

    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(resp.getBody().message()).contains("schemaVersion 9");
    assertThat(resp.getBody().errors())
        .extracting(e -> e.field() + "=" + e.message())
        .containsExactly("code=UNSUPPORTED_SCHEMA_VERSION");
  }

  @Test
  @SuppressWarnings(UNCHECKED_SUPPRESSION)
  void unsupportedSchemaVersionInTheBodyIsAnsweredAs400() {
    final ServerWebInputException exception =
        new ServerWebInputException(
            ERROR,
            null,
            new com.infenia.yukta.model.workflow.UnsupportedSchemaVersionException(
                "workflow definition", 9, 1));

    final ServerWebExchange exchange = mock(ServerWebExchange.class);
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(exchange.getRequest()).thenReturn(request);
    when(request.getPath()).thenReturn(RequestPath.parse("/api/workflows", "/"));

    StepVerifier.create(
            handler.handleServerWebInputException(
                exception, new HttpHeaders(), HttpStatus.BAD_REQUEST, exchange))
        .expectNextMatches(resp -> {
          final ApiResponse<Object> body = (ApiResponse<Object>) resp.getBody();
          return resp.getStatusCode() == HttpStatus.BAD_REQUEST
              && body.message().contains("schemaVersion 9")
              && body.errors().size() == 1
              && "code".equals(body.errors().get(0).field());
        })
        .verifyComplete();
  }

  @Test
  void agentSteeringCarriesTheReasonStatusAndCapability() {
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/api/agents", "/"));

    final var unsupported =
        handler.handleAgentSteering(
            new com.infenia.yukta.service.agent.AgentSteeringException(
                com.infenia.yukta.service.agent.AgentSteeringException.Reason.UNSUPPORTED,
                "agent cannot pause",
                "pause"),
            request);
    assertThat(unsupported.getStatusCode().value()).isEqualTo(409);
    assertThat(unsupported.getBody().errors())
        .extracting(e -> e.field() + "=" + e.message())
        .containsExactly("code=unsupported", "capability=pause");

    final var limited =
        handler.handleAgentSteering(
            new com.infenia.yukta.service.agent.AgentSteeringException(
                com.infenia.yukta.service.agent.AgentSteeringException.Reason.RATE_LIMITED,
                "slow down",
                null),
            request);
    assertThat(limited.getStatusCode().value()).isEqualTo(429);
    assertThat(limited.getBody().errors())
        .extracting(ApiResponse.FieldError::field)
        .containsExactly("code");
  }

  @Test
  void awaitingApprovalIs202WithTheRequestId() {
    final ServerHttpRequest request = mock(ServerHttpRequest.class);

    final var resp =
        handler.handleAwaitingApproval(
            new com.infenia.yukta.service.review.ControlAwaitingApprovalException(
                "req-7", "needs a human"),
            request);

    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    assertThat(resp.getBody().message()).isEqualTo("Command awaits approval");
    assertThat(resp.getBody().data())
        .containsEntry("status", "AWAITING_APPROVAL")
        .containsEntry("requestId", "req-7");
  }

  @Test
  void inputAnsweredNamesTheStoredDecisionAndResponder() {
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/api/input", "/"));

    final var answered =
        handler.handleInputAnswered(
            new com.infenia.yukta.service.input.InputAnsweredException(
                "r1", "approve", "HUMAN:key:alice"),
            request);
    assertThat(answered.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(answered.getBody().errors())
        .extracting(e -> e.field() + "=" + e.message())
        .containsExactly("decision=approve", "responder=HUMAN:key:alice");

    final var forgotten =
        handler.handleInputAnswered(
            new com.infenia.yukta.service.input.InputAnsweredException("r1", null, null), request);
    assertThat(forgotten.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(forgotten.getBody().errors()).isEmpty();
  }

  @Test
  void inputLimitIs429() {
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/api/input", "/"));

    final var resp =
        handler.handleInputLimit(
            new com.infenia.yukta.plugin.input.InputLimitException("r1", "too many open requests"),
            request);

    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(resp.getBody().message()).isEqualTo("too many open requests");
  }

  @Test
  void invalidAnswerTokenIsTheSameForbiddenMessageForAnyBadToken() {
    final ServerHttpRequest request = mock(ServerHttpRequest.class);
    when(request.getPath()).thenReturn(RequestPath.parse("/api/input", "/"));

    final var resp =
        handler.handleInvalidAnswerToken(
            new com.infenia.yukta.service.input.token.InvalidAnswerTokenException(), request);

    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(resp.getBody().message())
        .isEqualTo(com.infenia.yukta.service.input.token.InvalidAnswerTokenException.MESSAGE);
  }

  @Test
  void serverErrorWithoutRequestIdSaysUnavailable() {
    final ServerHttpRequest request =
        org.springframework.mock.http.server.reactive.MockServerHttpRequest.get("/fatal").build();

    final var resp = handler.handleIllegalState(new IllegalStateException("x"), request);

    assertThat(resp.getBody().message()).endsWith("Reference: unavailable");
  }
}
