// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { fetchApi, type Page } from '@/lib/apiClient';
import { statusList, timeBounds, type RunFilters } from '../lib/filters';

/** One run found by the search. */
export interface RunHit {
  sessionId: string;
  executionId: string;
  workflowId: string;
  status: string;
  startTime: string | null;
  endTime: string | null;
  /** Who or what started the run (for example `yk check`, `schedule`), when the server knows. */
  initiator?: string | null;
  /** How far the run got through its nodes, when the server knows. */
  nodes?: { done: number; total: number; failed: string | null } | null;
}

/** Runs running and queued now, and runs that failed in the last 24 hours. */
export interface RunCounts {
  running: number;
  queued: number;
  failed: number;
}

export const getRunCounts = () =>
  fetchApi<RunCounts>('/api/v1/executions/counts');

/** A page of the runs that match, newest first, across all sessions (or one). */
export function searchRunPage(
  filters: RunFilters,
  /** The nextCursor of the page before; undefined for the first page. */
  cursor: string | undefined,
  pageSize: number,
  /** Aborts the request when the query is dropped (a newer filter, a page left). */
  signal?: AbortSignal,
  now = Date.now()
): Promise<Page<RunHit>> {
  const params = new URLSearchParams({ limit: String(pageSize) });
  const wanted: Record<string, string | undefined> = {
    cursor,
    sessionId: filters.session,
    workflowId: filters.workflow,
    status: statusList(filters.status).join(','),
    text: filters.text,
    ...timeBounds(filters, now),
  };
  for (const [key, value] of Object.entries(wanted)) {
    if (value) params.set(key, value);
  }
  return fetchApi<Page<RunHit>>(`/api/v1/executions?${params}`, { signal });
}

/** The newest `limit` runs that match (one page, no total). */
export async function searchExecutions(
  filters: RunFilters,
  limit: number,
  signal?: AbortSignal,
  now = Date.now()
): Promise<RunHit[]> {
  return (await searchRunPage(filters, undefined, limit, signal, now)).items;
}
