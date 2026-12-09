// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { useEffect, useRef, useState } from 'react';
import { openEventStream, type KeyedEventSource } from '@/lib/keyedEventSource';

export type EventSourceStatus = 'idle' | 'connecting' | 'open' | 'error';

/**
 * Subscribe to a JSON server-sent-event stream.
 *
 * Passing a null url keeps the hook idle; changing the url closes the previous stream and
 * opens a new one. On error the stream is reopened with exponential backoff (1 s doubling to
 * 30 s, reset once a connection opens) while `reconnect` is true; the server replays history,
 * so consumers must tolerate duplicates. With `reconnect` false an error ends the stream.
 * Frames are JSON unless `parse` says otherwise (the raw log stream sends plain text lines).
 */
export const RECONNECT_BASE_MS = 1000;
/** For a stream whose events have no name: they all arrive as `message`. */
const NO_EVENT_NAMES: readonly string[] = [];
export const RECONNECT_MAX_MS = 30_000;

export function useEventSourceJson<T>(
  url: string | null,
  onMessage: (data: T, eventName?: string) => void,
  reconnect = true,
  parse: (data: string) => T = (data) => JSON.parse(data) as T,
  eventNames: readonly string[] = NO_EVENT_NAMES
): { status: EventSourceStatus } {
  // Connection events are recorded against the url they belong to; the visible status is
  // derived so switching urls resets to 'connecting'/'idle' without setState in effects.
  const [connection, setConnection] = useState<{
    url: string;
    status: EventSourceStatus;
  }>({
    url: '',
    status: 'connecting',
  });
  const handlerRef = useRef(onMessage);
  const reconnectRef = useRef(reconnect);
  const parseRef = useRef(parse);

  useEffect(() => {
    handlerRef.current = onMessage;
    reconnectRef.current = reconnect;
    parseRef.current = parse;
  }, [onMessage, reconnect, parse]);

  useEffect(() => {
    if (!url) {
      return undefined;
    }
    let source: EventSource | KeyedEventSource | undefined;
    let timer: ReturnType<typeof setTimeout> | undefined;
    let attempt = 0;
    // the last event id seen, sent on a reopen so the server resumes instead of replaying
    let lastEventId: string | undefined;

    const connect = () => {
      const current = openEventStream(url, lastEventId);
      source = current;
      current.onopen = () => {
        attempt = 0;
        setConnection({ url, status: 'open' });
      };
      const deliver = (event: MessageEvent, name?: string) => {
        if (event.lastEventId) {
          lastEventId = event.lastEventId;
        }
        try {
          const data = parseRef.current(event.data as string);
          // the name is passed only for a named event, so a handler of an unnamed stream sees one argument
          if (name === undefined) {
            handlerRef.current(data);
          } else {
            handlerRef.current(data, name);
          }
        } catch {
          // Malformed frames are dropped; the stream itself stays healthy.
        }
      };
      current.onmessage = (event: MessageEvent) => deliver(event);
      // a server may name its events (`event: conversation`); those do not reach onmessage
      eventNames.forEach((name) =>
        current.addEventListener(name, (event: Event) =>
          deliver(event as MessageEvent, name)
        )
      );
      // the last event of a run's stream: everything was sent, so do not reopen it
      current.addEventListener('end', () => {
        current.close();
        setConnection({ url, status: 'idle' });
      });
      current.onerror = () => {
        // A native EventSource that dropped is already reconnecting (readyState CONNECTING) and
        // sends Last-Event-ID itself; closing it for a new one would replay the whole stream.
        if (
          reconnectRef.current &&
          'readyState' in current &&
          current.readyState === EventSource.CONNECTING
        ) {
          setConnection({ url, status: 'connecting' });
          return;
        }
        current.close();
        setConnection({ url, status: 'error' });
        if (reconnectRef.current) {
          const delay = Math.min(
            RECONNECT_BASE_MS * 2 ** attempt,
            RECONNECT_MAX_MS
          );
          attempt += 1;
          timer = setTimeout(connect, delay);
        }
      };
    };

    connect();
    return () => {
      clearTimeout(timer);
      source?.close();
    };
  }, [url, eventNames]);

  let status: EventSourceStatus;
  if (!url) {
    status = 'idle';
  } else if (connection.url === url) {
    status = connection.status;
  } else {
    status = 'connecting';
  }

  return { status };
}
