// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { knownRole } from '@/lib/identity';
import { apiKeyLockedOut, apiKeyRefused, authHeaders } from './apiKey';
import { reportReachable, UNREACHABLE_MESSAGE } from './connection';

const forbiddenMessage = () => {
  const role = knownRole();
  return `Your key${role ? ` (role ${role})` : ''} can't do this`;
};

export interface FieldError {
  field: string;
  message: string;
}

export interface ApiResponse<T> {
  timestamp: string;
  status: number;
  message: string;
  data: T;
}

/** An error answer (RFC 9457 problem details). */
interface Problem {
  detail?: string;
  /** What went wrong, for a program: a code keeps its meaning. */
  code?: string;
  errors?: FieldError[];
}

export class ApiError extends Error {
  constructor(
    public status: number,
    public error?: string,
    public fieldErrors?: FieldError[],
    public kind?: 'forbidden' | 'unreachable'
  ) {
    super(error || `API error: ${status}`);
    this.name = 'ApiError';
  }
}

/** How long a read may wait for the server's answer. */
export const READ_TIMEOUT_MS = 30_000;

/** Tagged template that URL-encodes every interpolated value: api`/api/v1/sessions/${id}`. */
export function api(
  strings: TemplateStringsArray,
  ...values: unknown[]
): string {
  return strings.reduce(
    (path, part, i) =>
      path +
      part +
      (i < values.length ? encodeURIComponent(String(values[i])) : ''),
    ''
  );
}

export async function fetchApi<T>(
  path: string,
  options?: RequestInit
): Promise<T> {
  return (await fetchApiPage<T>(path, options)).data;
}

/** One page of a list, and the cursor of the next page when the server announced one. */
export interface Page<T> {
  data: T;
  nextCursor: string | null;
  /** The X-Total-Count header (matches before paging), when the server sent one. */
  total: number | null;
}

/** Like fetchApi, but also returns the X-Next-Cursor header of a paged list. */
export async function fetchApiPage<T>(
  path: string,
  options?: RequestInit
): Promise<Page<T>> {
  let response: Response;
  // a read that gets no answer fails instead of spinning forever; writes may take their time
  const read = !options?.method || options.method === 'GET';
  const signal = read
    ? AbortSignal.any(
        [options?.signal, AbortSignal.timeout(READ_TIMEOUT_MS)].filter(
          (s): s is AbortSignal => !!s
        )
      )
    : options?.signal;
  try {
    response = await fetch(path, {
      ...options,
      signal,
      headers: {
        'Content-Type': 'application/json',
        ...authHeaders(),
        ...options?.headers,
      },
    });
  } catch (error) {
    // an abort is the caller's choice, not a sign of the server
    // (matched by name: a DOMException from another realm, as in jsdom, fails instanceof)
    const name = (error as { name?: unknown } | null)?.name;
    if (name === 'AbortError') {
      throw error;
    }
    // the server took the request but did not answer: slow, not gone
    if (name === 'TimeoutError') {
      throw new ApiError(0, 'The Yukta server did not answer in time.');
    }
    reportReachable(false);
    throw new ApiError(0, UNREACHABLE_MESSAGE, undefined, 'unreachable');
  }

  // Error bodies from proxies (502 pages) are not JSON; fall back to the status text.
  const json = (await response.json().catch(() => null)) as
    (ApiResponse<T> & Problem) | null;

  // A gateway that could not reach the server (502, 504), or a proxy's own error page (a 5xx
  // without the server's JSON, as the dev server answers while Yukta is stopped). A 503
  // with it is the server's own answer (a standby server) and is shown as it is.
  if (
    [502, 504].includes(response.status) ||
    (response.status >= 500 && json === null)
  ) {
    reportReachable(false);
    throw new ApiError(
      response.status,
      UNREACHABLE_MESSAGE,
      undefined,
      'unreachable'
    );
  }
  reportReachable(true);

  // Only a missing or wrong key (401) asks for a key; a valid key that may not do this (403) is an error
  if (response.status === 401) {
    apiKeyRefused();
  }
  // the server's lockout after too many wrong keys (not the per-key "slow down" limit)
  if (response.status === 429 && json?.code === 'LOCKED_OUT') {
    apiKeyLockedOut(response.headers.get('Retry-After'));
  }
  if (!response.ok) {
    throw new ApiError(
      response.status,
      response.status === 403
        ? forbiddenMessage()
        : json?.detail || response.statusText,
      json?.errors,
      response.status === 403 ? 'forbidden' : undefined
    );
  }
  if (json === null && response.status !== 204) {
    throw new ApiError(response.status, 'Failed to parse JSON response');
  }
  return {
    data: json?.data as T,
    nextCursor: response.headers.get('X-Next-Cursor'),
    total: response.headers.has('X-Total-Count')
      ? Number(response.headers.get('X-Total-Count'))
      : null,
  };
}

/**
 * Every item of a paged list: follows X-Next-Cursor until the server stops announcing one, or
 * `maxPages` pages have been read (then the rest is left out rather than the browser kept busy).
 * `path` may already carry a query string.
 */
export async function fetchAllPages<T>(
  path: string,
  pageSize: number,
  maxPages: number
): Promise<T[]> {
  const items: T[] = [];
  const separator = path.includes('?') ? '&' : '?';
  let cursor: string | null = null;
  for (let page = 0; page < maxPages; page += 1) {
    const url: string = `${path}${separator}limit=${pageSize}${
      cursor ? `&cursor=${encodeURIComponent(cursor)}` : ''
    }`;
    const result: Page<T[]> = await fetchApiPage<T[]>(url);
    items.push(...result.data);
    cursor = result.nextCursor;
    if (!cursor) break;
  }
  return items;
}

/** The line under a "could not load" title: what went wrong, in words a user can act on. */
export function errorDetail(error: unknown): string | undefined {
  if (error instanceof ApiError && error.status === 404) {
    return 'It may have been deleted, or the link is out of date.';
  }
  return error instanceof Error ? error.message : undefined;
}

export const isNotFound = (error: unknown) =>
  error instanceof ApiError && error.status === 404;
