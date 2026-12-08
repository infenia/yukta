// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { useCallback, useEffect, useState, useSyncExternalStore } from 'react';
import { api } from '@/lib/apiClient';
import { useEventSourceJson } from '@/hooks/useEventSourceJson';
import type { ResultEvent } from '../types/workflow';

/** Most result events kept for display; older ones are dropped from the front. */
export const MAX_RESULT_EVENTS = 500;

interface ResultState {
  /** Only RESULT events: NODE_END / EXECUTION_END must not push real results out of the cap. */
  events: ResultEvent[];
  /** Highest sequence seen, kept after old results are evicted so a replay cannot re-add them. */
  lastSequence: number;
  complete: boolean;
  status: string | null;
}

const EMPTY: ResultState = {
  events: [],
  lastSequence: -1,
  complete: false,
  status: null,
};

/**
 * The results of one execution, shared by every component that shows them (the Result tab and the
 * node sheet are open together), so the page opens one stream, not one per component. The first
 * component mounted holds the stream; when it goes the next one opens it again.
 */
interface Shared {
  snapshot: { value: ResultState; owner: object | undefined; live: boolean };
  /** Whether the owner's stream is open or connecting. */
  live: boolean;
  members: object[];
  listeners: Set<() => void>;
}

const shared = new Map<string, Shared>();

function entry(url: string): Shared {
  let found = shared.get(url);
  if (!found) {
    found = {
      snapshot: { value: EMPTY, owner: undefined, live: false },
      live: false,
      members: [],
      listeners: new Set(),
    };
    shared.set(url, found);
  }
  return found;
}

function publish(found: Shared, value: ResultState) {
  found.snapshot = { value, owner: found.members[0], live: found.live };
  found.listeners.forEach((listener) => listener());
}

const IDLE = { value: EMPTY, owner: undefined, live: false };

/**
 * Follow what reaches the terminal nodes of an execution (replayed history, then live) until the
 * execution ends. The server replays on every connection, so every event at or below the highest
 * sequence seen is skipped, also after it was evicted from the capped list.
 */
/** The server names each result event after its kind. */
export const RESULT_KINDS = ['RESULT', 'NODE_END', 'EXECUTION_END'];

export function useExecutionResults(
  sessionId: string,
  executionId: string | null
) {
  const [me] = useState(() => ({}));
  const url =
    sessionId && executionId
      ? api`/api/v1/executions/${executionId}/results?sessionId=${sessionId}`
      : null;

  useEffect(() => {
    if (!url) return undefined;
    const found = entry(url);
    found.members.push(me);
    publish(found, found.snapshot.value);
    return () => {
      found.members = found.members.filter((member) => member !== me);
      if (found.members.length === 0) {
        shared.delete(url);
      }
      publish(found, found.snapshot.value);
    };
  }, [url, me]);

  const subscribe = useCallback(
    (listener: () => void) => {
      if (!url) return () => undefined;
      const found = entry(url);
      found.listeners.add(listener);
      return () => found.listeners.delete(listener);
    },
    [url]
  );
  const { value, owner, live } = useSyncExternalStore(subscribe, () =>
    url ? (shared.get(url)?.snapshot ?? IDLE) : IDLE
  );

  const onEvent = useCallback(
    (event: ResultEvent) => {
      // only the owner's stream calls this, and the owner is a member: its entry exists
      const found = entry(url as string);
      const previous = found.snapshot.value;
      if (event.sequence <= previous.lastSequence) return;
      publish(found, {
        events:
          event.kind === 'RESULT'
            ? [...previous.events, event].slice(-MAX_RESULT_EVENTS)
            : previous.events,
        lastSequence: event.sequence,
        complete: previous.complete || event.kind === 'EXECUTION_END',
        status: event.kind === 'EXECUTION_END' ? event.status : previous.status,
      });
    },
    [url]
  );

  // Once the execution has ended the server closes the stream; do not reopen it.
  const { status } = useEventSourceJson<ResultEvent>(
    owner === me ? url : null,
    onEvent,
    !value.complete,
    undefined,
    RESULT_KINDS
  );

  const owned = owner === me;
  const streaming = owned && (status === 'open' || status === 'connecting');
  useEffect(() => {
    const found = owned && url && shared.get(url);
    if (!found || found.live === streaming) return;
    found.live = streaming;
    publish(found, found.snapshot.value);
  }, [owned, streaming, url]);

  return {
    results: value.events,
    complete: value.complete,
    executionStatus: value.status,
    isStreaming: !value.complete && (owned ? streaming : live),
  };
}
