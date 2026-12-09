// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { useQueryClient, type Query } from '@tanstack/react-query';
import { useCallback, useEffect, useRef, useSyncExternalStore } from 'react';
import { Button } from '@/components/ui/button';
import { fetchApi } from '@/lib/apiClient';
import {
  isServerReachable,
  UNREACHABLE_MESSAGE,
  useServerReachable,
} from '@/lib/connection';

/** The first re-check of a server that stopped answering; it doubles up to MAX_PROBE_MS. */
export const FIRST_PROBE_MS = 2000;
export const MAX_PROBE_MS = 30_000;

const subscribeOnline = (listener: () => void) => {
  window.addEventListener('online', listener);
  window.addEventListener('offline', listener);
  return () => {
    window.removeEventListener('online', listener);
    window.removeEventListener('offline', listener);
  };
};

/** The queries to fetch again once the server answers: those that failed meanwhile. */
export const failedMeanwhile = (query: Query) => query.state.status === 'error';

/** Asks the server whether it answers; the API client records the outcome. */
const probe = () => fetchApi('/api/v1/me').catch(() => undefined);

/**
 * A strip at the top of the page while the browser is offline or the server does not answer.
 * Meanwhile it asks the server again (2 s, doubling to 30 s); once it answers, every query that
 * failed meanwhile is fetched again, so the pages recover without a reload.
 */
export function ConnectionBanner() {
  const reachable = useServerReachable();
  const online = useSyncExternalStore(subscribeOnline, () => navigator.onLine);
  const queryClient = useQueryClient();

  useEffect(() => {
    if (reachable) return undefined;
    let delay = FIRST_PROBE_MS;
    let timer: ReturnType<typeof setTimeout>;
    const next = () => {
      timer = setTimeout(() => {
        void probe().then(() => {
          if (isServerReachable()) return;
          delay = Math.min(delay * 2, MAX_PROBE_MS);
          next();
        });
      }, delay);
    };
    next();
    return () => clearTimeout(timer);
  }, [reachable]);

  const wasReachable = useRef(reachable);
  useEffect(() => {
    if (reachable && !wasReachable.current) {
      void queryClient.refetchQueries({
        type: 'active',
        predicate: failedMeanwhile,
      });
    }
    wasReachable.current = reachable;
  }, [reachable, queryClient]);

  const retryNow = useCallback(() => void probe(), []);

  if (reachable && online) return null;
  return (
    <div
      role="status"
      className="border-warning/30 bg-warning/10 text-on-surface text-body-sm flex flex-wrap items-center gap-x-3 gap-y-1 border-b px-4 py-2 sm:px-6"
    >
      <span
        aria-hidden="true"
        className="material-symbols-outlined text-warning text-base"
      >
        warning
      </span>
      <span className="flex-1">
        {online
          ? `${UNREACHABLE_MESSAGE} Trying again…`
          : 'You are offline. The page updates again once the connection is back.'}
      </span>
      {online && (
        <Button variant="outline" size="sm" onClick={retryNow}>
          Retry now
        </Button>
      )}
    </div>
  );
}
