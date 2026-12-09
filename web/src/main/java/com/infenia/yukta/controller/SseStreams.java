// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.controller;

import com.infenia.yukta.plugin.control.ControlActor;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.http.HttpStatus;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/**
 * Server-sent-event plumbing shared by the streaming endpoints.
 *
 * <p>Two limits keep a client (or a UI tab that reconnects in a loop) from holding the server's
 * memory and connections: at most {@code yukta.streams.max-concurrent} streams are open at once
 * (default 500; the next one is answered with 429), and a stream is closed after {@code
 * yukta.streams.max-lifetime} (default 1h; a browser reconnects on its own and the stream replays).
 * {@code yukta.streams.max-per-key} (default 50) caps the streams of one named key, so one client
 * cannot take every slot. All are system properties; 0 turns a limit off.
 */
@UtilityClass
public class SseStreams {

  /** Name of the last event of a run's stream: the run is over and everything was sent. */
  public static final String END = "end";

  /** Open streams a key may hold, unless the endpoint says otherwise. */
  public static final int DEFAULT_MAX_PER_KEY = 50;

  /** System property: most streams open at once. */
  public static final String MAX_CONCURRENT_PROPERTY = "yukta.streams.max-concurrent";

  /** System property: longest a stream stays open, such as {@code 30m} or {@code 1h}. */
  public static final String MAX_LIFETIME_PROPERTY = "yukta.streams.max-lifetime";

  /** System property: most streams one named key has open at once. */
  public static final String MAX_PER_KEY_PROPERTY = "yukta.streams.max-per-key";

  /** Streams open now per caller; one counter per configured key, so the map stays small. */
  private static final Map<String, AtomicInteger> OPEN_BY_CALLER = new ConcurrentHashMap<>();

  /** Streams that are open now. */
  private static final AtomicInteger OPEN = new AtomicInteger();

  /** Streams allowed at once when {@value #MAX_CONCURRENT_PROPERTY} is not set. */
  private static final int DEFAULT_MAX_CONCURRENT = 500;

  /** How often an idle stream sends a keep-alive comment so proxies do not close it. */
  public static final Duration HEARTBEAT = Duration.ofSeconds(15);

  /**
   * Stream of a run whose source replays from its start on every subscription: numbers the items
   * and skips what the client already has, then sends {@link #END} when the run is over.
   *
   * @param data the items
   * @param lastEventId the {@code Last-Event-ID} header, or null
   * @param heartbeat pause between keep-alive comments
   * @param over whether the run is over, asked when the source completes
   * @param <T> item type
   * @return the events
   */
  public static <T> Flux<ServerSentEvent<T>> events(
      final Flux<T> data,
      final String lastEventId,
      final Duration heartbeat,
      final Mono<Boolean> over) {
    final long last = parse(lastEventId);
    return named(
        thenEnd(
            data.index()
                .filter(indexed -> indexed.getT1() > last)
                .map(indexed -> event(String.valueOf(indexed.getT1()), null, indexed.getT2())),
            over),
        heartbeat,
        DEFAULT_MAX_PER_KEY);
  }

  /**
   * One event.
   *
   * @param id its id
   * @param name its name, or null for a stream that carries one kind of event
   * @param data the payload
   * @param <T> payload type
   * @return the event
   */
  public static <T> ServerSentEvent<T> event(
      final String id, final @Nullable String name, final T data) {
    final ServerSentEvent.Builder<T> event = ServerSentEvent.<T>builder().id(id).data(data);
    return name == null ? event.build() : event.event(name).build();
  }

  /**
   * Adds the final {@link #END} event. A stream that completes while the run goes on (it fell
   * behind, or its lifetime ran out) gets none, so the client resumes it.
   *
   * @param events the events
   * @param over whether the run is over, asked when the events complete
   * @param <T> payload type
   * @return the events and the end
   */
  @SuppressWarnings("unchecked")
  public static <T> Flux<ServerSentEvent<T>> thenEnd(
      final Flux<ServerSentEvent<T>> events, final Mono<Boolean> over) {
    // an event without data is not delivered by a browser; a String is written as it is
    final ServerSentEvent<T> end =
        (ServerSentEvent<T>) ServerSentEvent.<String>builder().event(END).data("{}").build();
    return events.concatWith(over.filter(Boolean::booleanValue).map(_ -> end));
  }

  /**
   * The sequence number in an id of the form {@code <epoch>-<number>}.
   *
   * @param epoch the epoch of this server's numbers
   * @param lastEventId the {@code Last-Event-ID} header
   * @return the number, or -1 when the id is unreadable or of another epoch
   */
  public static long sequence(final String epoch, final String lastEventId) {
    final int dash = lastEventId.lastIndexOf('-');
    return dash > 0 && epoch.equals(lastEventId.substring(0, dash).strip())
        ? parse(lastEventId.substring(dash + 1))
        : -1;
  }

  /**
   * Wrap events that carry their own ids and names, with the same limits and keep-alive. For a
   * stream whose ids mean something to the client, such as a position in a change log.
   *
   * @param events the events, ids and names already set
   * @param heartbeat interval between keep-alive comments
   * @param perKey most streams one named key may have open at once when {@value
   *     #MAX_PER_KEY_PROPERTY} is not set
   * @param <T> payload type
   * @return the events
   */
  public static <T> Flux<ServerSentEvent<T>> named(
      final Flux<ServerSentEvent<T>> events, final Duration heartbeat, final int perKey) {
    return guarded(events, heartbeat, perKey);
  }

  private static <T> Flux<ServerSentEvent<T>> guarded(
      final Flux<ServerSentEvent<T>> source, final Duration heartbeat, final int defaultPerKey) {
    return Flux.deferContextual(context -> {
      final int max = Integer.getInteger(MAX_CONCURRENT_PROPERTY, DEFAULT_MAX_CONCURRENT);
      final int perKey = Integer.getInteger(MAX_PER_KEY_PROPERTY, defaultPerKey);
      final AtomicInteger mine =
          context
              .<String>getOrEmpty(ControlActor.CONTEXT_KEY)
              .map(caller -> OPEN_BY_CALLER.computeIfAbsent(caller, _ -> new AtomicInteger()))
              .orElseGet(AtomicInteger::new);
      final boolean full = OPEN.incrementAndGet() > max && max > 0;
      if ((mine.incrementAndGet() > perKey && perKey > 0) || full) {
        release(mine);
        return Flux.<ServerSentEvent<T>>error(
            new ResponseStatusException(
                HttpStatus.TOO_MANY_REQUESTS, "Too many open streams, try again later"));
      }
      final Sinks.Empty<Void> finished = Sinks.empty();
      final AtomicBoolean ended = new AtomicBoolean();
      final Flux<ServerSentEvent<T>> events =
          source.doFinally(_ -> {
            ended.set(true);
            finished.tryEmitEmpty();
          });
      final Flux<ServerSentEvent<T>> keepAlive =
          Flux.interval(heartbeat)
              .filter(_ ->
                  Boolean.FALSE.equals(
                      ended.get())) // a tick racing the end is skipped, not dropped
              .map(_ -> ServerSentEvent.<T>builder().comment("ping").build())
              .takeUntilOther(finished.asMono());
      final Flux<ServerSentEvent<T>> merged = Flux.merge(events, keepAlive);
      return (lifetime().isZero() ? merged : merged.take(lifetime())).doFinally(_ -> release(mine));
    });
  }

  /** Gives back a stream's slots. */
  private static void release(final AtomicInteger mine) {
    OPEN.decrementAndGet();
    mine.decrementAndGet();
  }

  private static Duration lifetime() {
    final String configured = System.getProperty(MAX_LIFETIME_PROPERTY);
    return configured == null
        ? Duration.ofHours(1)
        : DurationStyle.detectAndParse(configured.strip());
  }

  /* default */ static long parse(final @Nullable String lastEventId) {
    long parsed = -1;
    if (lastEventId != null) {
      try {
        parsed = Long.parseLong(lastEventId.trim());
      } catch (final NumberFormatException e) {
        parsed = -1;
      }
    }
    return parsed;
  }
}
