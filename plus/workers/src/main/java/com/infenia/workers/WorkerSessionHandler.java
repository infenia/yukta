// SPDX-License-Identifier: AGPL-3.0-only
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.workers;

import com.infenia.yukta.service.leader.LeaderElection;
import com.infenia.yukta.service.worker.WorkerInfo;
import com.infenia.yukta.service.worker.WorkerRegistration;
import com.infenia.yukta.service.worker.WorkerRegistry;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import org.springframework.messaging.rsocket.RSocketRequester;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Signal;

/**
 * The control plane's side of one worker connection. The first frame must be a {@code REGISTER}
 * with the shared token; every {@code LEASE} after it renews the worker's lease (and is refused
 * once this server is no longer the leader, so the worker moves on to the next control plane); when
 * the stream ends the worker is removed. Anything else is refused with a {@code REJECT} and the
 * stream ends, so the worker reconnects and registers again.
 */
@Slf4j
@SuppressWarnings("PMD.TooManyMethods") // admission checks, one small method each
public class WorkerSessionHandler {

  /** Log key of the worker. */
  private static final String WORKER_ID = "workerId";

  /** The workers that are connected. */
  private final WorkerRegistry registry;

  /** The way back into each connected worker. */
  private final WorkerConnections connections;

  /** Tells whether this server is the leader; only the leader takes workers. */
  private final LeaderElection election;

  /**
   * The shared secrets workers may present when no worker has its own: one, or during a rotation
   * the old and the new one (the setting is a comma separated list).
   */
  private final List<byte[]> token;

  /**
   * The secrets of each allowed worker (comma separated, for a rotation); when not empty, only
   * these workers are admitted.
   */
  private final Map<String, List<byte[]>> workerTokens;

  /** Told the pools of a worker that registered or renewed its lease, so waiting attempts retry. */
  private final Consumer<String> capacityChanged;

  /**
   * Creates the handler.
   *
   * @param registry the workers that are connected
   * @param connections the way back into each connected worker
   * @param election tells whether this server is the leader; a standby refuses workers
   * @param token the shared secret workers must present
   */
  public WorkerSessionHandler(
      final WorkerRegistry registry,
      final WorkerConnections connections,
      final LeaderElection election,
      final String token) {
    this(registry, connections, election, token, Map.of());
  }

  /**
   * Creates the handler with a secret per worker.
   *
   * @param registry the workers that are connected
   * @param connections the way back into each connected worker
   * @param election tells whether this server is the leader; a standby refuses workers
   * @param token the shared secret, used only when {@code workerTokens} is empty
   * @param workerTokens the secret of each allowed worker id; when not empty, a worker that is not
   *     listed is refused and one that is listed must present its own secret, so one compromised
   *     worker is revoked by removing its entry
   */
  public WorkerSessionHandler(
      final WorkerRegistry registry,
      final WorkerConnections connections,
      final LeaderElection election,
      final String token,
      final Map<String, String> workerTokens) {
    this(registry, connections, election, token, workerTokens, pool -> {});
  }

  /**
   * Creates the handler with a secret per worker, and a call for the pools whose capacity changed.
   *
   * @param registry the workers that are connected
   * @param connections the way back into each connected worker
   * @param election tells whether this server is the leader; a standby refuses workers
   * @param token the shared secret, used only when {@code workerTokens} is empty
   * @param workerTokens the secret of each allowed worker id
   * @param capacityChanged called with each pool of a worker that registered or renewed its lease
   */
  @SuppressFBWarnings("EI_EXPOSE_REP2") // the registry is a shared Spring bean
  public WorkerSessionHandler(
      final WorkerRegistry registry,
      final WorkerConnections connections,
      final LeaderElection election,
      final String token,
      final Map<String, String> workerTokens,
      final Consumer<String> capacityChanged) {
    this.registry = registry;
    this.connections = connections;
    this.election = election;
    this.capacityChanged = capacityChanged;
    this.token = secrets(token);
    this.workerTokens =
        workerTokens.entrySet().stream()
            .collect(
                Collectors.toUnmodifiableMap(
                    Map.Entry::getKey, entry -> secrets(entry.getValue())));
  }

  /**
   * Reads {@code yukta.workers.tokens.<worker id>}, the secret of each allowed worker.
   *
   * @param environment the application's configuration
   * @return the secrets by worker id; empty if none is set
   */
  public static Map<String, String> tokensOf(final Environment environment) {
    return Objects.requireNonNullElse(
        Binder.get(environment)
            .bind("yukta.workers.tokens", Bindable.mapOf(String.class, String.class))
            .orElse(Map.of()),
        Map.of());
  }

  /**
   * Serves one worker connection.
   *
   * @param requester the way back into this worker
   * @param frames what the worker sends
   * @return what the control plane answers
   */
  public Flux<WorkerFrame> session(
      final RSocketRequester requester, final Flux<WorkerFrame> frames) {
    return frames.switchOnFirst((first, all) -> serve(requester, first, all));
  }

  private Flux<WorkerFrame> serve(
      final RSocketRequester requester,
      final Signal<? extends WorkerFrame> first,
      final Flux<WorkerFrame> all) {
    final WorkerFrame hello = first.get();
    final String refusal = refusal(hello);
    Flux<WorkerFrame> result = Flux.just(WorkerFrame.reject(refusal == null ? "" : refusal));
    if (refusal == null) {
      try {
        result = accept(requester, registry.register(registration(hello)), hello, all);
      } catch (final IllegalArgumentException e) {
        result = Flux.just(WorkerFrame.reject(e.getMessage()));
      }
    }
    return result;
  }

  /** Why the first frame is not a good registration, or null if it is. */
  private String refusal(final WorkerFrame hello) {
    return isRegistration(hello) ? admissionProblem(hello) : "the first frame must be REGISTER";
  }

  private static boolean isRegistration(final WorkerFrame hello) {
    return hello != null && hello.type() == WorkerFrame.Type.REGISTER;
  }

  /** Why this server will not take the worker, or null if it will. */
  private String admissionProblem(final WorkerFrame hello) {
    String why = null;
    if (!election.isLeader()) {
      why = "this server is not the leader";
    }
    if (why == null && !tokenMatches(hello.workerId(), hello.token())) {
      log.atWarn().addKeyValue(WORKER_ID, hello.workerId()).log("Worker refused: bad token");
      why = "token refused";
    }
    if (why == null && !supported(hello.protocol())) {
      log.atWarn()
          .addKeyValue(WORKER_ID, hello.workerId())
          .addKeyValue("protocol", hello.protocol())
          .log("Worker refused: other protocol version");
      why =
          "protocol version "
              + (hello.protocol() == null ? "(none)" : hello.protocol())
              + " is not supported, this control plane speaks "
              + WorkerFrame.MIN_PROTOCOL
              + " to "
              + WorkerFrame.PROTOCOL
              + "; upgrade the control plane first, then the workers";
    }
    return why;
  }

  private static boolean supported(final Integer protocol) {
    return protocol != null
        && protocol >= WorkerFrame.MIN_PROTOCOL
        && protocol <= WorkerFrame.PROTOCOL;
  }

  private static WorkerRegistration registration(final WorkerFrame hello) {
    return new WorkerRegistration(
        hello.workerId(), hello.pools(), hello.pluginTypes(), hello.capacity());
  }

  private Flux<WorkerFrame> accept(
      final RSocketRequester requester,
      final WorkerInfo info,
      final WorkerFrame hello,
      final Flux<WorkerFrame> all) {
    connections.put(info.workerId(), requester, hello.features());
    log.atInfo().addKeyValue(WORKER_ID, info.workerId()).log("Worker registered");
    info.pools().forEach(capacityChanged);
    return Flux.concat(Flux.just(WorkerFrame.ack()), all.skip(1).map(frame -> answer(info, frame)))
        .takeUntil(frame -> frame.type() == WorkerFrame.Type.REJECT)
        .doFinally(_ -> {
          connections.remove(info.workerId(), requester);
          registry.remove(info.workerId(), info.registeredAt());
          log.atInfo().addKeyValue(WORKER_ID, info.workerId()).log("Worker gone");
        });
  }

  private WorkerFrame answer(final WorkerInfo info, final WorkerFrame frame) {
    return frame.type() == WorkerFrame.Type.LEASE
        ? lease(info, frame)
        : WorkerFrame.reject("unexpected " + frame.type() + " frame");
  }

  private WorkerFrame lease(final WorkerInfo info, final WorkerFrame frame) {
    // a leader that lost the database lease must not keep its workers: the new leader has none
    WorkerFrame answer = WorkerFrame.reject("this server is not the leader");
    if (election.isLeader()) {
      final boolean renewed =
          registry.heartbeat(info.workerId(), frame.usedSlots(), frame.draining());
      if (renewed) {
        info.pools().forEach(capacityChanged);
      }
      answer = renewed ? WorkerFrame.ack() : WorkerFrame.reject("lease expired, register again");
    }
    return answer;
  }

  private static List<byte[]> secrets(final String csv) {
    return WorkerTransport.split(csv).stream()
        .map(secret -> secret.getBytes(StandardCharsets.UTF_8))
        .toList();
  }

  private boolean tokenMatches(final String workerId, final String presented) {
    final List<byte[]> expected =
        workerTokens.isEmpty() ? token : workerTokens.getOrDefault(workerId, List.of());
    boolean matches = false;
    if (presented != null) {
      final byte[] given = presented.getBytes(StandardCharsets.UTF_8);
      // every secret is compared, so the time does not tell which one matched
      for (final byte[] secret : expected) {
        matches |= MessageDigest.isEqual(secret, given);
      }
    }
    return matches;
  }
}
