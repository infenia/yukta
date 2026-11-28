// SPDX-License-Identifier: AGPL-3.0-only
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.workers;

import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * One message on the stream between a worker and the control plane. Phase 1 only carries the
 * worker's registration and lease; node frames come with remote execution.
 *
 * @param type what the frame is
 * @param token the shared secret of the control plane (REGISTER only)
 * @param workerId the worker's id (REGISTER only)
 * @param pools the pools the worker serves (REGISTER only)
 * @param pluginTypes the plugin types the worker may run (REGISTER only)
 * @param capacity how many node attempts the worker runs at once (REGISTER only)
 * @param usedSlots how many it runs now (LEASE only)
 * @param draining true if the worker is stopping and takes no new attempts (LEASE only)
 * @param message why the control plane refused the worker (REJECT only)
 * @param protocol the wire protocol version the worker speaks (REGISTER only); null for a worker
 *     built before the version existed (a missing field, so it must not be a primitive)
 * @param capabilities the optional features the worker supports (REGISTER only); empty for a worker
 *     that predates them
 * @param pluginVersions the API version of each plugin type the worker runs (REGISTER only); empty
 *     for a worker that predates them
 */
public record WorkerFrame(
    Type type,
    @Nullable String token,
    @Nullable String workerId,
    Set<String> pools,
    Set<String> pluginTypes,
    int capacity,
    int usedSlots,
    boolean draining,
    @Nullable String message,
    @Nullable Integer protocol,
    Set<String> capabilities,
    Map<String, String> pluginVersions) {

  /**
   * The wire protocol version of this build. Raise it whenever a frame changes in a way an older
   * peer cannot read; a control plane accepts workers from {@link #MIN_PROTOCOL} to this one, so a
   * rolling upgrade updates the control plane first, then the workers.
   */
  public static final int PROTOCOL = 3;

  /**
   * The oldest worker protocol this control plane still serves. Version 2 only added {@code LOG},
   * which a worker sends and a version 1 worker never does. Raise it when the control plane sends
   * something an older worker cannot read.
   */
  public static final int MIN_PROTOCOL = 1;

  /** Kind of frame. */
  public enum Type {
    /** Worker to control plane: the first frame; announces the worker. */
    REGISTER,
    /** Worker to control plane: renews the lease. */
    LEASE,
    /** Control plane to worker: the frame was accepted. */
    ACK,
    /** Control plane to worker: the worker is refused and must reconnect. */
    REJECT
  }

  /** Copies the sets. */
  public WorkerFrame {
    pools = pools == null ? Set.of() : Set.copyOf(pools);
    pluginTypes = pluginTypes == null ? Set.of() : Set.copyOf(pluginTypes);
    capabilities = capabilities == null ? Set.of() : Set.copyOf(capabilities);
    pluginVersions = pluginVersions == null ? Map.of() : Map.copyOf(pluginVersions);
  }

  /**
   * A frame without the features announced since protocol 3.
   *
   * @param type what the frame is
   * @param token the shared secret of the control plane (REGISTER only)
   * @param workerId the worker's id (REGISTER only)
   * @param pools the pools the worker serves (REGISTER only)
   * @param pluginTypes the plugin types the worker may run (REGISTER only)
   * @param capacity how many node attempts the worker runs at once (REGISTER only)
   * @param usedSlots how many it runs now (LEASE only)
   * @param draining true if the worker is stopping and takes no new attempts (LEASE only)
   * @param message why the control plane refused the worker (REJECT only)
   * @param protocol the wire protocol version the worker speaks (REGISTER only)
   */
  @SuppressWarnings("PMD.ExcessiveParameterList") // the record's old components, for old callers
  public WorkerFrame(
      final Type type,
      @Nullable final String token,
      @Nullable final String workerId,
      final Set<String> pools,
      final Set<String> pluginTypes,
      final int capacity,
      final int usedSlots,
      final boolean draining,
      @Nullable final String message,
      @Nullable final Integer protocol) {
    this(
        type,
        token,
        workerId,
        pools,
        pluginTypes,
        capacity,
        usedSlots,
        draining,
        message,
        protocol,
        Set.of(),
        Map.of());
  }

  /**
   * The registration a worker opens its stream with.
   *
   * @param token the control plane's shared secret
   * @param registration what the worker announces
   * @return the frame
   */
  public static WorkerFrame register(
      final String token, final com.infenia.yukta.service.worker.WorkerRegistration registration) {
    return register(token, registration, WorkerFeatures.none());
  }

  /**
   * The registration a worker opens its stream with, with the features it supports.
   *
   * @param token the control plane's shared secret
   * @param registration what the worker announces
   * @param features the capabilities and plugin versions of the worker
   * @return the frame
   */
  public static WorkerFrame register(
      final String token,
      final com.infenia.yukta.service.worker.WorkerRegistration registration,
      final WorkerFeatures features) {
    return new WorkerFrame(
        Type.REGISTER,
        token,
        registration.workerId(),
        registration.pools(),
        registration.pluginTypes(),
        registration.capacity(),
        0,
        false,
        null,
        PROTOCOL,
        features.capabilities(),
        features.pluginVersions());
  }

  /**
   * The features this frame announces.
   *
   * @return the capabilities and plugin versions, empty for a worker that predates them
   */
  public WorkerFeatures features() {
    return new WorkerFeatures(capabilities, pluginVersions);
  }

  /**
   * A lease renewal.
   *
   * @param usedSlots how many node attempts the worker runs now
   * @param draining true if the worker is stopping and takes no new attempts
   * @return the frame
   */
  public static WorkerFrame lease(final int usedSlots, final boolean draining) {
    return new WorkerFrame(
        Type.LEASE, null, null, Set.of(), Set.of(), 0, usedSlots, draining, null, null);
  }

  /**
   * The answer to an accepted frame.
   *
   * @return the frame
   */
  public static WorkerFrame ack() {
    return new WorkerFrame(Type.ACK, null, null, Set.of(), Set.of(), 0, 0, false, null, null);
  }

  /**
   * The answer to a refused worker.
   *
   * @param why the reason
   * @return the frame
   */
  public static WorkerFrame reject(final String why) {
    return new WorkerFrame(Type.REJECT, null, null, Set.of(), Set.of(), 0, 0, false, why, null);
  }
}
