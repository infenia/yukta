// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.distribution.ValueAtPercentile;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/**
 * Keeps the recent history of a curated set of meters.
 *
 * <p>Every interval it reads the allowed meters into a fine ring buffer, and once a minute also
 * into a coarse one, so the dashboard can chart the last hour closely and the last day roughly.
 * Both buffers have a fixed size, and at most {@code maxSeries} series are kept, so memory stays
 * bounded. History is lost on restart.
 */
@Slf4j
@Component
// All state is guarded by this one lock, so plain maps and method-level synchronization are right.
@SuppressWarnings({
  "PMD.CouplingBetweenObjects",
  "PMD.TooManyMethods",
  "PMD.UseConcurrentHashMap",
  "PMD.AvoidSynchronizedAtMethodLevel",
  "PMD.AvoidInstantiatingObjectsInLoops"
})
public class MetricsSampler {

  /** Milliseconds in a minute. */
  private static final long MINUTE = 60_000L;

  /** Milliseconds in a second. */
  private static final double MILLIS_PER_SECOND = 1000.0;

  /** Percentiles read from timers that have them, and their series suffix. */
  private static final Map<Double, String> PERCENTILES =
      Map.of(0.5, "|p50", 0.95, "|p95", 0.99, "|p99");

  /** Where the values come from. */
  private final MeterRegistry registry;

  /** The settings. */
  private final MetricsProperties properties;

  /** Samples at the sampling interval. */
  private final Deque<MetricSample> fine = new ArrayDeque<>();

  /** Samples taken once a minute. */
  private final Deque<MetricSample> coarse = new ArrayDeque<>();

  /** Newest sample to every stream subscriber. */
  private final Sinks.Many<MetricSample> live = Sinks.many().multicast().directBestEffort();

  /** Cumulative values at the previous sample, to turn counters and timers into rates. */
  private Map<String, double[]> previous = new HashMap<>();

  /** The series keys of the previous sample, so every sample shares one String per series. */
  private Map<String, String> keys = new HashMap<>();

  /** When the previous sample was taken. */
  private long previousTime;

  /** The minute of the last coarse sample. */
  private long lastMinute = -1;

  /** Whether the series cap was reported, so the log says it once. */
  private boolean capReported;

  /** The running timer, null before start. */
  private Disposable ticker;

  /**
   * Creates the sampler.
   *
   * @param registry where the values come from
   * @param properties the settings
   */
  public MetricsSampler(final MeterRegistry registry, final MetricsProperties properties) {
    this.registry = registry;
    this.properties = properties;
  }

  /** Starts sampling when enabled. */
  @PostConstruct
  /* default */ void start() {
    if (properties.enabled()) {
      ticker =
          Flux.interval(properties.interval())
              .onBackpressureDrop()
              .subscribe(
                  _ -> RunAnalytics.safely(() -> sample(System.currentTimeMillis()), "sample"));
    }
  }

  /** Stops sampling. */
  @PreDestroy
  /* default */ void stop() {
    if (ticker != null) {
      ticker.dispose();
    }
  }

  /**
   * Reads the allowed meters once and stores the result. A meter that cannot be read is skipped.
   *
   * @param now the sample time in epoch milliseconds
   */
  public synchronized void sample(final long now) {
    final Map<String, Double> values = new TreeMap<>();
    final Map<String, double[]> raw = new HashMap<>();
    final double seconds = previousTime == 0 ? 0 : (now - previousTime) / MILLIS_PER_SECOND;
    int skipped = 0;
    for (final Meter meter : orderedMeters()) {
      final Map<String, Double> own = new TreeMap<>();
      try {
        read(meter, seconds, own, raw);
      } catch (
          @SuppressWarnings("PMD.AvoidCatchingGenericException")
          final RuntimeException e) {
        log.atDebug().setCause(e).addKeyValue("meter", meter.getId()).log("Skipped meter");
        continue;
      }
      if (values.size() + own.size() > properties.maxSeries()) {
        skipped++;
      } else {
        values.putAll(own);
      }
    }
    if (skipped > 0 && !capReported) {
      capReported = true;
      log.atWarn()
          .addKeyValue("maxSeries", properties.maxSeries())
          .addKeyValue("skippedMeters", skipped)
          .log("Metric series cap reached; later meters are not sampled");
    }
    previous = raw; // meters that disappeared drop out of the baseline here
    previousTime = now;
    final MetricSample sample = new MetricSample(now, shareKeys(values));
    push(fine, sample, properties.fineRetention().dividedBy(properties.interval()));
    final long minute = now / MINUTE;
    if (minute != lastMinute) {
      lastMinute = minute;
      push(coarse, sample, properties.coarseRetention().dividedBy(Duration.ofMinutes(1)));
    }
    live.tryEmitNext(sample);
  }

  /**
   * The values with the keys of the previous sample, so the buffers hold one String per series
   * instead of a new one per sample. Keys of meters that are gone are forgotten.
   */
  private Map<String, Double> shareKeys(final Map<String, Double> values) {
    final Map<String, String> next = HashMap.newHashMap(values.size());
    final Map<String, Double> shared = HashMap.newHashMap(values.size());
    values.forEach((key, value) -> {
      final String canonical = keys.getOrDefault(key, key);
      next.put(canonical, canonical);
      shared.put(canonical, value);
    });
    keys = next;
    return Map.copyOf(shared);
  }

  /** Allowed meters in allow-list order, then by name, so the same ones survive the cap. */
  private List<Meter> orderedMeters() {
    return registry.getMeters().stream()
        .filter(meter -> allowIndex(meter.getId().getName()) >= 0)
        .sorted(
            Comparator.comparingInt((Meter meter) -> allowIndex(meter.getId().getName()))
                .thenComparing(meter -> meter.getId().toString()))
        .toList();
  }

  private int allowIndex(final String name) {
    final List<String> allow = properties.allowList();
    for (int i = 0; i < allow.size(); i++) {
      if (name.startsWith(allow.get(i))) {
        return i;
      }
    }
    return -1;
  }

  private void read(
      final Meter meter,
      final double seconds,
      final Map<String, Double> values,
      final Map<String, double[]> raw) {
    final String key = key(meter.getId());
    switch (meter) {
      case Gauge gauge -> put(values, key, gauge.value());
      case Counter counter -> rate(key, counter.count(), seconds, values, raw);
      case FunctionCounter counter -> rate(key, counter.count(), seconds, values, raw);
      case Timer timer -> readTimer(timer, key, seconds, values, raw);
      default -> {
        // other meter types are not charted
      }
    }
  }

  private void readTimer(
      final Timer timer,
      final String key,
      final double seconds,
      final Map<String, Double> values,
      final Map<String, double[]> raw) {
    final double count = timer.count();
    final double total = timer.totalTime(TimeUnit.MILLISECONDS);
    final double[] before = previous.get(key);
    raw.put(key, new double[] {count, total});
    final double deltaCount = before == null ? 0 : Math.max(0, count - before[0]);
    final double deltaTotal = before == null ? 0 : Math.max(0, total - before[1]);
    put(values, key + "|rate", seconds > 0 ? deltaCount / seconds : 0);
    put(values, key + "|mean", deltaCount > 0 ? deltaTotal / deltaCount : 0);
    put(values, key + "|max", timer.max(TimeUnit.MILLISECONDS));
    for (final ValueAtPercentile p : timer.takeSnapshot().percentileValues()) {
      final String suffix = PERCENTILES.get(p.percentile());
      if (suffix != null) {
        put(values, key + suffix, p.value(TimeUnit.MILLISECONDS));
      }
    }
  }

  private void rate(
      final String key,
      final double count,
      final double seconds,
      final Map<String, Double> values,
      final Map<String, double[]> raw) {
    final double[] before = previous.get(key);
    raw.put(key, new double[] {count});
    // a counter that went down was reset: report no rate for that tick
    final double delta = before == null ? 0 : Math.max(0, count - before[0]);
    put(values, key + "|rate", seconds > 0 ? delta / seconds : 0);
  }

  private static void put(final Map<String, Double> values, final String key, final double v) {
    values.put(key, Double.isFinite(v) ? v : 0.0);
  }

  private static String key(final Meter.Id id) {
    if (id.getTags().isEmpty()) {
      return id.getName();
    }
    final StringBuilder out = new StringBuilder(id.getName()).append('{');
    id.getTags().forEach(t -> out.append(t.getKey()).append('=').append(t.getValue()).append(','));
    out.setLength(out.length() - 1);
    return out.append('}').toString();
  }

  private static void push(
      final Deque<MetricSample> buffer, final MetricSample sample, final long capacity) {
    buffer.addLast(sample);
    while (buffer.size() > Math.max(1, capacity)) {
      buffer.removeFirst();
    }
  }

  /**
   * The newest sample.
   *
   * @return the sample, empty before the first tick
   */
  public synchronized Mono<MetricSample> snapshot() {
    return Mono.justOrEmpty(fine.peekLast());
  }

  /**
   * The series that start with any of the given names, within the range.
   *
   * @param names series keys, or meter names to take all their series
   * @param range how far back, up to the coarse retention
   * @param now the current epoch milliseconds
   * @return series key to ordered points
   */
  public Map<String, List<Point>> series(
      final List<String> names, final Duration range, final long now) {
    // a blank name is a prefix of every key: it selects nothing instead of everything
    final List<String> wanted = names.stream().filter(name -> !name.isBlank()).toList();
    final Map<String, List<Point>> out = new TreeMap<>();
    // the samples are immutable: copy the references under the lock, scan without it
    for (final MetricSample s : recent(range, now)) {
      s.values()
          .forEach((k, v) -> {
            if (wanted.stream().anyMatch(k::startsWith)) {
              out.computeIfAbsent(k, _ -> new ArrayList<>()).add(new Point(s.timeEpochMs(), v));
            }
          });
    }
    return out;
  }

  private synchronized List<MetricSample> recent(final Duration range, final long now) {
    final Deque<MetricSample> source =
        range.compareTo(properties.fineRetention()) <= 0 ? fine : coarse;
    final long from = now - range.toMillis();
    return source.stream().filter(sample -> sample.timeEpochMs() >= from).toList();
  }

  /**
   * The series keys known now.
   *
   * @return sorted keys of the newest sample
   */
  public synchronized List<String> catalog() {
    final MetricSample last = fine.peekLast();
    return last == null ? List.of() : last.values().keySet().stream().sorted().toList();
  }

  /**
   * The samples as they are taken.
   *
   * @param after time of the last sample the reader has, to send the kept ones after it first; -1
   *     to start with the newest
   * @return the samples
   */
  public Flux<MetricSample> stream(final long after) {
    return Flux.concat(after < 0 ? snapshot() : since(after), live.asFlux());
  }

  private Flux<MetricSample> since(final long after) {
    // an empty range that ends just after the last one: every fine sample from there on
    return Flux.defer(() -> Flux.fromIterable(recent(Duration.ZERO, after + 1)));
  }

  /**
   * One value of a series.
   *
   * @param timeEpochMs epoch milliseconds
   * @param value the value
   */
  public record Point(long timeEpochMs, double value) {}
}
