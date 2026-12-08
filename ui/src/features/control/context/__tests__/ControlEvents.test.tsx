// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import {
  describe,
  it,
  expect,
  beforeAll,
  beforeEach,
  afterAll,
  afterEach,
  vi,
} from 'vitest';
import { act, renderHook } from '@testing-library/react';
import { setupServer } from 'msw/node';
import { http, HttpResponse } from 'msw';
import { QueryClientProvider } from '@tanstack/react-query';
import { createTestQueryClient } from '@/test/utils/testUtils';
import {
  MockEventSource,
  installMockEventSource,
} from '@/test/mocks/MockEventSource';
import { ControlEventsProvider } from '../ControlEvents';
import {
  ControlEventsContext,
  useControlEvents,
  useLivePoll,
} from '../ControlEventsContext';

const server = setupServer();

beforeAll(() => server.listen());
beforeEach(() => installMockEventSource());
afterEach(() => server.resetHandlers());
afterAll(() => server.close());

describe('useControlEvents without a provider', () => {
  it('offers a loadOlder that does nothing and no older events', () => {
    const { result } = renderHook(() => useControlEvents());

    expect(result.current.hasMore).toBe(false);
    expect(() => result.current.loadOlder()).not.toThrow();
  });
});

describe('useLivePoll', () => {
  const poll = (connected: boolean, live: boolean) =>
    renderHook(() => useLivePoll(5000, live), {
      wrapper: ({ children }) => (
        <ControlEventsContext.Provider
          value={{
            connected,
            events: [],
            dropped: 0,
            hasMore: false,
            loadingOlder: false,
            loadOlder: () => undefined,
          }}
        >
          {children}
        </ControlEventsContext.Provider>
      ),
    }).result.current;

  it('polls a live panel only while the stream is down', () => {
    expect(poll(false, true)).toBe(5000);
    expect(poll(true, true)).toBe(false);
    expect(poll(false, false)).toBe(false);
  });
});

describe('ControlEventsProvider', () => {
  it('does not ask for an older page while one is already loading', async () => {
    const asked = vi.fn();
    server.use(
      http.get('/api/v1/events/history', ({ request }) => {
        asked(new URL(request.url).search);
        return HttpResponse.json([]);
      })
    );
    const { result } = renderHook(() => useControlEvents(), {
      wrapper: ({ children }) => (
        <QueryClientProvider client={createTestQueryClient()}>
          <ControlEventsProvider>{children}</ControlEventsProvider>
        </QueryClientProvider>
      ),
    });

    // the mount already asked for the newest page; this call arrives while it is in flight
    result.current.loadOlder();

    await vi.waitFor(() => expect(asked).toHaveBeenCalledTimes(1));
    expect(asked).toHaveBeenCalledWith('?limit=200');
  });

  it('catches up after a reconnect, not on the first connect', async () => {
    server.use(http.get('/api/v1/events/history', () => HttpResponse.json([])));
    const client = createTestQueryClient();
    const invalidate = vi.spyOn(client, 'invalidateQueries');
    renderHook(() => useControlEvents(), {
      wrapper: ({ children }) => (
        <QueryClientProvider client={client}>
          <ControlEventsProvider>{children}</ControlEventsProvider>
        </QueryClientProvider>
      ),
    });
    act(() => MockEventSource.byUrl('/api/v1/events/stream').open());
    await new Promise((resolve) => setTimeout(resolve, 400));
    expect(invalidate).not.toHaveBeenCalled();

    const stream = MockEventSource.byUrl('/api/v1/events/stream');
    act(() => stream.emitDrop());
    act(() => stream.open());
    await vi.waitFor(() => expect(invalidate).toHaveBeenCalledTimes(5));
  });

  it('refetches once per flush however many events arrive', async () => {
    server.use(http.get('/api/v1/events/history', () => HttpResponse.json([])));
    const client = createTestQueryClient();
    const invalidate = vi.spyOn(client, 'invalidateQueries');
    renderHook(() => useControlEvents(), {
      wrapper: ({ children }) => (
        <QueryClientProvider client={client}>
          <ControlEventsProvider>{children}</ControlEventsProvider>
        </QueryClientProvider>
      ),
    });
    const stream = MockEventSource.byUrl('/api/v1/events/stream');
    act(() => {
      stream.open();
      for (let i = 0; i < 20; i++) {
        stream.emit({ type: 'WorkflowStatusChanged' });
      }
      stream.emit({ type: 'ControlOutcome' });
    });
    expect(invalidate).not.toHaveBeenCalled();

    await vi.waitFor(() => expect(invalidate).toHaveBeenCalledTimes(5));
    const keys = invalidate.mock.calls.map(([filters]) => filters?.queryKey);
    expect(keys).toEqual([
      ['inputs'],
      ['runs'],
      ['control', 'scheduler'],
      ['control', 'audit'],
      ['control', 'supervisors'],
    ]);
  });
});
