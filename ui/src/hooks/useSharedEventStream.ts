// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { useCallback, useEffect, useRef, useState } from 'react';
import { getApiKey } from '@/lib/apiKey';
import {
  useEventSourceJson,
  type EventSourceStatus,
} from './useEventSourceJson';

type Relay<T> =
  | { kind: 'event'; data: T }
  | { kind: 'status'; status: EventSourceStatus }
  | { kind: 'hello' };

/**
 * The lock and channel name for a stream: its url and whose it is, the SHA-256 of the API key (the
 * server filters the stream by key), never the key itself. Null when the browser cannot share
 * (no Web Locks, BroadcastChannel or, outside a secure context, crypto.subtle).
 */
const canShare = () =>
  typeof BroadcastChannel !== 'undefined' &&
  typeof navigator !== 'undefined' &&
  'locks' in navigator;

export async function shareName(url: string): Promise<string | null> {
  if (!canShare()) return null;
  const key = getApiKey();
  if (!key) return `yukta-stream:${url}:no-key`;
  if (!globalThis.crypto?.subtle) return null;
  const digest = await crypto.subtle.digest(
    'SHA-256',
    new TextEncoder().encode(key)
  );
  const hex = Array.from(new Uint8Array(digest), (b) =>
    b.toString(16).padStart(2, '0')
  ).join('');
  return `yukta-stream:${url}:${hex}`;
}

/**
 * One connection to a JSON event stream for all the tabs of a browser that use the same API key:
 * the tab holding the Web Lock opens it and relays each event over a BroadcastChannel, the others
 * listen. When that tab closes the lock passes to another, which opens the stream and calls
 * `onTakeover` (events sent while no tab held the stream are not replayed: reload what they changed).
 * Without the browser APIs each tab opens its own stream, as `useEventSourceJson` does.
 */
export function useSharedEventStream<T>(
  url: string,
  onMessage: (data: T) => void,
  onTakeover?: () => void,
  eventNames?: readonly string[]
): { status: EventSourceStatus } {
  // undefined while the name is worked out, null when this browser cannot share
  const [name, setName] = useState<string | null | undefined>(() =>
    canShare() ? undefined : null
  );
  const [leader, setLeader] = useState(false);
  const [relayed, setRelayed] = useState<EventSourceStatus>('connecting');
  const handler = useRef(onMessage);
  const takeover = useRef(onTakeover);
  const channel = useRef<BroadcastChannel | null>(null);
  const leading = useRef(false);
  const ownStatus = useRef<EventSourceStatus>('connecting');

  useEffect(() => {
    handler.current = onMessage;
    takeover.current = onTakeover;
  }, [onMessage, onTakeover]);

  useEffect(() => {
    if (!canShare()) return undefined;
    let current = true;
    shareName(url).then(
      (next) => current && setName(next),
      () => current && setName(null)
    );
    return () => {
      current = false;
    };
  }, [url]);

  useEffect(() => {
    if (!name) return undefined;
    const bc = new BroadcastChannel(name);
    channel.current = bc;
    let sawLeader = false;
    bc.onmessage = (event: MessageEvent<Relay<T>>) => {
      const message = event.data;
      if (message.kind === 'event') {
        handler.current(message.data);
      } else if (message.kind === 'status') {
        sawLeader = true;
        setRelayed(message.status);
      } else if (leading.current) {
        // a tab that just opened asks how the stream is doing
        bc.postMessage({ kind: 'status', status: ownStatus.current });
      }
    };
    bc.postMessage({ kind: 'hello' } satisfies Relay<T>);

    const abort = new AbortController();
    let release: () => void = () => undefined;
    navigator.locks
      .request(name, { signal: abort.signal }, () => {
        leading.current = true;
        setLeader(true);
        // another tab held the stream before: what it sent while none did is lost
        if (sawLeader) takeover.current?.();
        return new Promise<void>((resolve) => {
          release = resolve;
        });
      })
      .catch(() => undefined); // aborted on unmount

    return () => {
      abort.abort();
      if (leading.current) {
        bc.postMessage({ kind: 'status', status: 'connecting' });
      }
      release();
      leading.current = false;
      setLeader(false);
      bc.close();
      channel.current = null;
    };
  }, [name]);

  const own = name === null || leader;
  const relay = useCallback((data: T) => {
    handler.current(data);
    if (leading.current) channel.current?.postMessage({ kind: 'event', data });
  }, []);
  const { status } = useEventSourceJson<T>(
    own ? url : null,
    relay,
    true,
    undefined,
    eventNames
  );

  useEffect(() => {
    ownStatus.current = status;
    if (leader) channel.current?.postMessage({ kind: 'status', status });
  }, [leader, status]);

  return { status: own ? status : relayed };
}
