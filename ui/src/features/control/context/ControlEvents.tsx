// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { useQueryClient } from '@tanstack/react-query';
import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from 'react';
import { useEventSourceJson } from '@/hooks/useEventSourceJson';
import { fetchApi, type Page } from '@/lib/apiClient';
import {
  EVENT_TYPES,
  appendBounded,
  prependHistory,
  type ActivityEvent,
  type Entry,
  type HistoryRow,
} from '../lib/activity';
import { ControlEventsContext, FLUSH_MS } from './ControlEventsContext';

/** Past events asked for at a time. */
const HISTORY_PAGE = 200;

// slots are taken and freed as runs start and end; limits change by a control command
const STATUS_KEYS = [['inputs'], ['runs'], ['control', 'scheduler']];
const OUTCOME_KEYS = [
  ['control', 'audit'],
  ['control', 'supervisors'],
];

/**
 * One connection to the global event stream for the Control page. Events are collected and added
 * to the list a few times a second (so 50 events/s do not mean 50 renders/s); a ControlOutcome
 * refreshes the panels that show control commands. The newest past events are loaded from
 * `/api/v1/events/history` when the page opens, and older pages on request (`loadOlder`); the server
 * keeps them across a restart in PostgreSQL mode. A reconnect resumes after the last event.
 */
export function ControlEventsProvider({ children }: { children: ReactNode }) {
  const queryClient = useQueryClient();
  const pending = useRef<Entry[]>([]);
  /** Query keys to refetch at the next flush. */
  const stale = useRef(new Set<string[]>());
  const seq = useRef(0);
  const [state, setState] = useState<{ events: Entry[]; dropped: number }>({
    events: [],
    dropped: 0,
  });
  // history entries get negative numbers, falling as they get older, so they sort before live ones
  const histSeq = useRef(-1);
  const next = useRef<string | undefined>(undefined);
  const loading = useRef(false);
  const mounted = useRef(true);
  const [history, setHistory] = useState({ hasMore: false, loading: false });

  const loadOlder = useCallback(() => {
    if (loading.current) return;
    loading.current = true;
    setHistory((h) => ({ ...h, loading: true }));
    const cursor = next.current ? `&cursor=${next.current}` : '';
    fetchApi<Page<HistoryRow>>(
      `/api/v1/events/history?limit=${HISTORY_PAGE}${cursor}`
    )
      .then(({ items: rows, nextCursor }) => {
        if (!mounted.current) return;
        next.current = nextCursor;
        const numbered = rows.map((row) => ({
          ...row.envelope,
          seq: histSeq.current--,
        }));
        setState((previous) => ({
          ...previous,
          events: prependHistory(previous.events, numbered),
        }));
        setHistory({ hasMore: !!nextCursor, loading: false });
      })
      .catch(() => {
        if (mounted.current) setHistory({ hasMore: false, loading: false });
      })
      .finally(() => {
        loading.current = false;
      });
  }, []);

  useEffect(() => {
    mounted.current = true;
    loadOlder();
    return () => {
      mounted.current = false;
    };
  }, [loadOlder]);

  const onEvent = useCallback((event: ActivityEvent) => {
    pending.current.push({ ...event, seq: seq.current++ });
    // Refetched once per flush, not per event: a busy server sends dozens a second
    if (
      event.type === 'ControlOutcome' ||
      event.type === 'WorkflowStatusChanged'
    ) {
      STATUS_KEYS.forEach((key) => stale.current.add(key));
    }
    if (event.type === 'ControlOutcome') {
      OUTCOME_KEYS.forEach((key) => stale.current.add(key));
    }
  }, []);
  const { status } = useEventSourceJson<ActivityEvent>(
    '/api/v1/events/stream',
    onEvent,
    true,
    undefined,
    EVENT_TYPES
  );

  // Panels stop polling while the stream is up, and a reconnect does not replay the gap: catch up
  const wasOpen = useRef(false);
  useEffect(() => {
    if (status !== 'open') return;
    if (wasOpen.current) {
      [...STATUS_KEYS, ...OUTCOME_KEYS].forEach((key) =>
        stale.current.add(key)
      );
    }
    wasOpen.current = true;
  }, [status]);

  useEffect(() => {
    const timer = setInterval(() => {
      for (const key of stale.current) {
        void queryClient.invalidateQueries({ queryKey: key });
      }
      stale.current.clear();
      if (pending.current.length === 0) return;
      const added = pending.current;
      pending.current = [];
      setState((previous) => {
        const next = appendBounded(previous.events, added);
        return {
          events: next.buffer,
          dropped: previous.dropped + next.dropped,
        };
      });
    }, FLUSH_MS);
    return () => clearInterval(timer);
  }, [queryClient]);

  const value = useMemo(
    () => ({
      connected: status === 'open',
      ...state,
      hasMore: history.hasMore,
      loadingOlder: history.loading,
      loadOlder,
    }),
    [status, state, history, loadOlder]
  );
  return (
    <ControlEventsContext.Provider value={value}>
      {children}
    </ControlEventsContext.Provider>
  );
}
