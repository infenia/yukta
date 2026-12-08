// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.filter;

import com.infenia.yukta.model.execution.WorkflowProgress;
import com.infenia.yukta.plugin.control.ControlActor;
import com.infenia.yukta.plugin.control.Principal;
import com.infenia.yukta.security.ApiAuthenticator;
import com.infenia.yukta.security.ApiAuthenticator.Scope;
import com.infenia.yukta.security.ApiKeyAuthenticator;
import com.infenia.yukta.security.ApiKeys;
import com.infenia.yukta.security.ApiRole;
import com.infenia.yukta.security.CallRateLimiter;
import com.infenia.yukta.security.CallerIdentity;
import com.infenia.yukta.security.RequestPaths;
import com.infenia.yukta.service.control.gateway.ControlBusGateway;
import com.infenia.yukta.service.log.ExecutionLogStore;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Requires an API key on every {@code /api/**} request, on the OpenAPI document and Swagger UI and
 * on the actuator (except {@code /actuator/health}) when one is configured, as {@code
 * Authorization: Bearer <key>} or {@code X-API-Key: <key>}. With no key configured the actuator
 * (except health) is refused with 403 and the API stays open, which is safe only because the server
 * listens on loopback by default (and refuses to start on another address without a key).
 *
 * <p>The path is matched after percent-decoding; a path written with parameters, encoded separators
 * or dot segments is refused with 400, so no spelling of a path skips the check.
 *
 * <p>{@code yukta.api-keys} lists named keys with a role (see {@link ApiRole}) and optionally the
 * sessions the key is limited to; a key is plain text or {@code sha256:<hex>}:
 *
 * <pre>
 * yukta.api-keys[0].name=alice
 * yukta.api-keys[0].key=...
 * yukta.api-keys[0].role=OPERATOR
 * yukta.api-keys[0].sessions=team-a,team-b
 * </pre>
 *
 * <p>A key whose role or sessions do not allow the request gets 403. A session-limited key reaches
 * {@code /api/v1/sessions/{session}/**} and the {@code /api/v1/executions/{id}/**} of runs in its
 * sessions. With named keys, the control commands a request sends are recorded with the actor
 * {@code key:<name>}.
 *
 * <p>Each key may make {@code yukta.rate-limit-per-minute} {@code /api} requests per minute (system
 * property, default 1200; 0 turns it off); the next one gets 429 with {@code Retry-After}.
 *
 * <p>A wrong or missing key counts against the caller's remote address, {@code
 * yukta.auth-failures-per-minute} times a minute (system property, default 20; 0 turns it off).
 * Beyond that the address gets 429 with {@code Retry-After} without its key being looked at, so
 * keys cannot be guessed at full speed. Behind a proxy all callers share the proxy's address.
 */
@Component
@NullMarked
@Order(Ordered.HIGHEST_PRECEDENCE + 4)
@SuppressWarnings("PMD.ExcessiveImports")
public class ApiKeyFilter implements WebFilter {

  /** The one actuator endpoint that needs no key (liveness probes). */
  private static final String HEALTH = "/actuator/health";

  /** The server and API version, public. */
  private static final String META_PATH = "/api/v1/meta";

  /** The one public input path. */
  private static final String TOKEN_ANSWER_PATH = "/api/v1/inputs/token-answer";

  /** The execution of an execution-scoped API path. */
  private static final Pattern EXECUTION_PATH =
      Pattern.compile("^/api/v1/executions/([^/]+)(?:/.*)?$");

  /** The session of a session-scoped API path. */
  private static final Pattern SESSION_PATH = Pattern.compile("^/api/v1/sessions/([^/]+)(?:/.*)?$");

  /** Requests per key and minute when {@code yukta.rate-limit-per-minute} is not set. */
  private static final int DEFAULT_RATE_LIMIT = 1200;

  /** Caps the {@code /api} requests of one key. */
  private final CallRateLimiter limiter =
      new CallRateLimiter(Integer.getInteger("yukta.rate-limit-per-minute", DEFAULT_RATE_LIMIT));

  /** Requests with a wrong or missing key per address and minute when the property is not set. */
  private static final int DEFAULT_FAILURE_LIMIT = 20;

  /** Caps the failed key attempts of one remote address. */
  private final CallRateLimiter failures =
      new CallRateLimiter(
          Integer.getInteger("yukta.auth-failures-per-minute", DEFAULT_FAILURE_LIMIT));

  /** Identifies the caller; an open authenticator disables the check. */
  private final ApiAuthenticator authenticator;

  /** Finds the session of an execution, or null if unknown. */
  @Nullable private final ControlBusGateway controlBus;

  /** Finds the session of a run that left the tracker, or null. */
  @Nullable private final ExecutionLogStore executionLog;

  /**
   * Create the filter from the configuration.
   *
   * @param environment holds {@code yukta.api-keys}
   */
  public ApiKeyFilter(final Environment environment) {
    this(ApiKeyAuthenticator.read(environment), null);
  }

  /**
   * Create the filter from the configuration, able to tell which session an execution belongs to.
   *
   * @param authenticator identifies the caller (API keys by default)
   * @param controlBus finds the session of an execution; without it a session-limited key cannot
   *     reach {@code /api/v1/executions/{id}/**}
   * @param executionLog finds the session of a run that left the tracker, or null
   */
  @Autowired
  @SuppressFBWarnings("EI_EXPOSE_REP2") // all are shared Spring beans
  public ApiKeyFilter(
      final ApiAuthenticator authenticator,
      @Nullable final ControlBusGateway controlBus,
      @Nullable final ExecutionLogStore executionLog) {
    this.authenticator = authenticator;
    this.controlBus = controlBus;
    this.executionLog = executionLog;
  }

  /**
   * Create the filter without an execution log, so only runs in the tracker can be reached by a
   * session-limited key.
   *
   * @param authenticator identifies the caller
   * @param controlBus finds the session of an execution, or null
   */
  public ApiKeyFilter(
      final ApiAuthenticator authenticator, @Nullable final ControlBusGateway controlBus) {
    this(authenticator, controlBus, null);
  }

  @Override
  @SuppressWarnings("PMD.CyclomaticComplexity")
  public Mono<Void> filter(final ServerWebExchange exchange, final WebFilterChain chain) {
    final String raw = exchange.getRequest().getPath().value();
    if (authenticator.isOpen(Scope.REST)) {
      // no key to check, so the actuator (loggers, thread dumps) is closed rather than open
      return isUnder(raw, "/actuator") && !isUnder(raw, HEALTH)
          ? reject(
              exchange, HttpStatus.FORBIDDEN, "The actuator needs yukta.api-keys to be configured")
          : chain.filter(exchange);
    }
    if (RequestPaths.ambiguous(raw)) {
      return reject(exchange, HttpStatus.BAD_REQUEST, "Ambiguous request path");
    }
    final String path = RequestPaths.decoded(raw);
    if (AgentCredentialFilter.isAgentPath(path)) {
      // a supervisor's credential, checked by AgentCredentialFilter; no human key works there
      return chain.filter(exchange);
    }
    if (isMeta(exchange, path)) {
      // a client checks the version before it has a key
      return chain.filter(exchange);
    }
    if (isTokenAnswer(exchange, path)) {
      // the one /api/v1/inputs call that needs no key: a one-time token stands for the tier; the
      // controller limits it per address and per request
      return chain.filter(exchange);
    }
    if (!guarded(path)) {
      return chain.filter(exchange);
    }
    final String from = remote(exchange);
    if (failures.exceeded(from)) {
      exchange.getResponse().getHeaders().set(HttpHeaders.RETRY_AFTER, "60");
      return reject(exchange, HttpStatus.TOO_MANY_REQUESTS, "Too many failed attempts");
    }
    final ApiKeys.Match match =
        authenticator.authenticate(Scope.REST, exchange.getRequest().getHeaders());
    if (match == null) {
      failures.tryAcquire(from);
      exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
      return reject(
          exchange,
          HttpStatus.UNAUTHORIZED,
          "Missing or invalid API key. Send X-API-Key or Authorization: Bearer <key>");
    }
    return permitted(match, exchange, path)
        .flatMap(allowed ->
            allowed
                ? proceed(exchange, chain, match, path)
                : reject(exchange, HttpStatus.FORBIDDEN, "This API key may not do that"));
  }

  /** Counts the request against the key's rate limit, then hands it on naming the actor. */
  private Mono<Void> proceed(
      final ServerWebExchange exchange,
      final WebFilterChain chain,
      final ApiKeys.Match match,
      final String path) {
    if (isUnder(path, "/api") && !limiter.tryAcquire(match.name())) {
      exchange.getResponse().getHeaders().set(HttpHeaders.RETRY_AFTER, "60");
      return reject(exchange, HttpStatus.TOO_MANY_REQUESTS, "Too many requests, slow down");
    }
    // the resolved key goes into the context once, for /api/v1/me and anything that asks who is
    // calling
    return chain
        .filter(exchange)
        .contextWrite(ctx -> ctx.put(CallerIdentity.CONTEXT_KEY, match))
        .contextWrite(ctx ->
            ctx.put(ControlActor.CONTEXT_KEY, "key:" + match.name())
                .put(ControlActor.KIND_KEY, Principal.Kind.HUMAN));
  }

  /** Who is calling, by network address. */
  private static String remote(final ServerWebExchange exchange) {
    final InetSocketAddress address = exchange.getRequest().getRemoteAddress();
    return address == null ? "unknown" : address.getAddress().getHostAddress();
  }

  /** The server's version: exactly this path, by GET. */
  private static boolean isMeta(final ServerWebExchange exchange, final String path) {
    return HttpMethod.GET.equals(exchange.getRequest().getMethod()) && META_PATH.equals(path);
  }

  /** The answer with a one-time token: exactly this path, by POST. */
  private static boolean isTokenAnswer(final ServerWebExchange exchange, final String path) {
    return HttpMethod.POST.equals(exchange.getRequest().getMethod())
        && TOKEN_ANSWER_PATH.equals(path);
  }

  /** The API, the actuator (except the health probe) and the API description. */
  private static boolean guarded(final String path) {
    return isUnder(path, "/api")
        || (isUnder(path, "/actuator") && !isUnder(path, HEALTH))
        || isDocs(path);
  }

  /** The OpenAPI document and the Swagger UI: they describe every endpoint. */
  private static boolean isDocs(final String path) {
    return isUnder(path, "/v3") || isUnder(path, "/swagger-ui") || "/swagger-ui.html".equals(path);
  }

  private static boolean isUnder(final String path, final String prefix) {
    return prefix.equals(path) || path.startsWith(prefix + "/");
  }

  private Mono<Boolean> permitted(
      final ApiKeys.Match match, final ServerWebExchange exchange, final String path) {
    if (isDocs(path)) {
      return Mono.just(HttpMethod.GET.equals(exchange.getRequest().getMethod()));
    }
    if (isUnder(path, "/actuator")) {
      return Mono.just(match.role() == ApiRole.ADMIN && match.sessions().isEmpty());
    }
    if (!match.role().allows(exchange.getRequest().getMethod(), path)) {
      return Mono.just(false);
    }
    // the inbox is filtered per caller and session by Recipients, not by path
    if (match.sessions().isEmpty()
        || "/api/v1/me".equals(path)
        || isUnder(path, "/api/v1/notifications")) {
      return Mono.just(true);
    }
    final Matcher session = SESSION_PATH.matcher(path);
    if (session.matches()) {
      return Mono.just(match.reaches(session.group(1)));
    }
    final Matcher execution = EXECUTION_PATH.matcher(path);
    return execution.matches() ? ownsExecution(match, execution.group(1)) : Mono.just(false);
  }

  /**
   * A session-limited key may control only the executions of its sessions. The live tracker knows
   * the runs in flight; a run that left it (restart, eviction) is looked up in the execution log,
   * off the event loop because the file log blocks.
   */
  private Mono<Boolean> ownsExecution(final ApiKeys.Match match, final String executionId) {
    final WorkflowProgress progress =
        controlBus == null ? null : controlBus.getCurrentProgress(executionId);
    if (progress != null) {
      return Mono.just(match.reaches(progress.sessionId()));
    }
    if (executionLog == null) {
      return Mono.just(false);
    }
    return executionLog
        .header(executionId)
        .map(header -> match.reaches(header.sessionId()))
        .defaultIfEmpty(false);
  }

  /** Ends the exchange with the same JSON shape as the other errors: status and message. */
  private static Mono<Void> reject(
      final ServerWebExchange exchange, final HttpStatus status, final String message) {
    final ServerHttpResponse response = exchange.getResponse();
    response.setStatusCode(status);
    response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
    final byte[] body =
        ("{\"status\":" + status.value() + ",\"message\":\"" + message + "\"}")
            .getBytes(StandardCharsets.UTF_8);
    return response.writeWith(Mono.just(response.bufferFactory().wrap(body)));
  }
}
