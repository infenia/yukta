// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, render, screen } from '@testing-library/react';
import { QueryClientProvider } from '@tanstack/react-query';
import { createTestQueryClient } from '@/test/utils/testUtils';
import { reportReachable } from '@/lib/connection';
import {
  ConnectionBanner,
  failedMeanwhile,
  FIRST_PROBE_MS,
  MAX_PROBE_MS,
} from '../ConnectionBanner';

const ok = () =>
  Promise.resolve(
    new Response(JSON.stringify({ data: {} }), {
      status: 200,
      headers: { 'Content-Type': 'application/json' },
    })
  );

beforeEach(() => {
  vi.useFakeTimers();
  reportReachable(true);
});
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
  reportReachable(true);
});

const show = () => {
  const client = createTestQueryClient();
  const refetch = vi.spyOn(client, 'refetchQueries');
  render(
    <QueryClientProvider client={client}>
      <ConnectionBanner />
    </QueryClientProvider>
  );
  return refetch;
};

describe('ConnectionBanner', () => {
  it('shows nothing while the server answers', () => {
    show();
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });

  it('asks the server again, slower each time, and refetches what failed once it answers', async () => {
    const asked: number[] = [];
    const fetchMock = vi.fn((): Promise<Response> => {
      asked.push(Date.now());
      return Promise.reject(new TypeError('down'));
    });
    vi.stubGlobal('fetch', fetchMock);
    const refetch = show();
    const start = Date.now();
    act(() => reportReachable(false));
    expect(screen.getByRole('status')).toHaveTextContent(
      'Cannot reach the Yukta server'
    );

    await act(() => vi.advanceTimersByTimeAsync(MAX_PROBE_MS * 4));
    const gaps = asked.map((at, i) => at - (i === 0 ? start : asked[i - 1]));
    // 2 s, doubling, capped at 30 s
    expect(gaps.slice(0, 6)).toEqual([
      FIRST_PROBE_MS,
      FIRST_PROBE_MS * 2,
      FIRST_PROBE_MS * 4,
      FIRST_PROBE_MS * 8,
      MAX_PROBE_MS,
      MAX_PROBE_MS,
    ]);

    fetchMock.mockImplementation(ok);
    await act(() => vi.advanceTimersByTimeAsync(MAX_PROBE_MS));
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
    expect(refetch).toHaveBeenCalledTimes(1);
    const filters = refetch.mock.calls[0][0];
    expect(filters?.type).toBe('active');
    expect(filters?.predicate).toBe(failedMeanwhile);
    const query = (status: string) =>
      ({ state: { status } }) as unknown as Parameters<
        typeof failedMeanwhile
      >[0];
    expect(failedMeanwhile(query('error'))).toBe(true);
    expect(failedMeanwhile(query('success'))).toBe(false);
  });

  it('asks at once on Retry now', async () => {
    const fetchMock = vi.fn(ok);
    vi.stubGlobal('fetch', fetchMock);
    show();
    act(() => reportReachable(false));

    await act(async () => {
      screen.getByRole('button', { name: 'Retry now' }).click();
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });

  it('says the browser is offline, without a Retry', () => {
    vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(false);
    show();
    act(() => {
      window.dispatchEvent(new Event('offline'));
    });
    expect(screen.getByRole('status')).toHaveTextContent('You are offline');
    expect(screen.queryByRole('button')).not.toBeInTheDocument();
    vi.restoreAllMocks();
  });
});
