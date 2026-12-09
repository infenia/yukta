// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { describe, it, expect, beforeEach, vi } from 'vitest';
import { act, renderHook } from '@testing-library/react';
import { useEventSourceJson } from '../useEventSourceJson';
import {
  installMockEventSource,
  MockEventSource,
} from '@/test/mocks/MockEventSource';

describe('useEventSourceJson', () => {
  beforeEach(() => {
    installMockEventSource();
  });

  it('stays idle without a url', () => {
    const onMessage = vi.fn();
    const { result } = renderHook(() => useEventSourceJson(null, onMessage));

    expect(result.current.status).toBe('idle');
    expect(MockEventSource.instances).toHaveLength(0);
  });

  it('connects and reports open', () => {
    const { result } = renderHook(() =>
      useEventSourceJson('/api/stream', vi.fn())
    );

    expect(result.current.status).toBe('connecting');
    act(() => MockEventSource.latest().open());
    expect(result.current.status).toBe('open');
    expect(MockEventSource.latest().url).toBe('/api/stream');
  });

  it('parses JSON frames and forwards them to the handler', () => {
    const onMessage = vi.fn();
    renderHook(() =>
      useEventSourceJson<{ value: number }>('/api/stream', onMessage)
    );

    act(() => MockEventSource.latest().emit({ value: 42 }));
    expect(onMessage).toHaveBeenCalledWith({ value: 42 });
  });

  it('drops malformed frames without breaking the stream', () => {
    const onMessage = vi.fn();
    renderHook(() => useEventSourceJson('/api/stream', onMessage));

    act(() => {
      MockEventSource.latest().emit('{not-json');
      MockEventSource.latest().emit({ ok: true });
    });
    expect(onMessage).toHaveBeenCalledTimes(1);
    expect(onMessage).toHaveBeenCalledWith({ ok: true });
  });

  it('ends the stream on error when reconnect is disabled', () => {
    vi.useFakeTimers();
    const { result } = renderHook(() =>
      useEventSourceJson('/api/stream', vi.fn(), false)
    );

    act(() => MockEventSource.latest().emitError());
    expect(result.current.status).toBe('error');
    expect(MockEventSource.latest().readyState).toBe(MockEventSource.CLOSED);
    act(() => vi.advanceTimersByTime(60_000));
    expect(MockEventSource.instances).toHaveLength(1);
    vi.useRealTimers();
  });

  it('reconnects with exponential backoff capped at 30 s, resetting after open', () => {
    vi.useFakeTimers();
    renderHook(() => useEventSourceJson('/api/stream', vi.fn()));

    for (const delay of [1000, 2000, 4000, 8000, 16_000, 30_000, 30_000]) {
      const before = MockEventSource.instances.length;
      act(() => MockEventSource.latest().emitError());
      act(() => vi.advanceTimersByTime(delay - 1));
      expect(MockEventSource.instances).toHaveLength(before);
      act(() => vi.advanceTimersByTime(1));
      expect(MockEventSource.instances).toHaveLength(before + 1);
    }

    act(() => MockEventSource.latest().open());
    const before = MockEventSource.instances.length;
    act(() => MockEventSource.latest().emitError());
    act(() => vi.advanceTimersByTime(1000));
    expect(MockEventSource.instances).toHaveLength(before + 1);
    vi.useRealTimers();
  });

  it('leaves a dropped native stream to the browser, which resumes from Last-Event-ID', () => {
    vi.useFakeTimers();
    const { result } = renderHook(() =>
      useEventSourceJson('/api/stream', vi.fn())
    );
    act(() => MockEventSource.latest().open());

    act(() => MockEventSource.latest().emitDrop());
    act(() => vi.advanceTimersByTime(60_000));
    expect(MockEventSource.instances).toHaveLength(1);
    expect(MockEventSource.latest().readyState).toBe(
      MockEventSource.CONNECTING
    );
    expect(result.current.status).toBe('connecting');
    vi.useRealTimers();
  });

  it('cancels a pending reconnect on unmount', () => {
    vi.useFakeTimers();
    const { unmount } = renderHook(() =>
      useEventSourceJson('/api/stream', vi.fn())
    );
    act(() => MockEventSource.latest().emitError());
    unmount();
    act(() => vi.advanceTimersByTime(60_000));
    expect(MockEventSource.instances).toHaveLength(1);
    vi.useRealTimers();
  });

  it('closes the previous stream when the url changes', () => {
    const { rerender } = renderHook(
      ({ url }) => useEventSourceJson(url, vi.fn()),
      {
        initialProps: { url: '/api/stream-1' as string | null },
      }
    );

    const first = MockEventSource.latest();
    rerender({ url: '/api/stream-2' });

    expect(first.readyState).toBe(MockEventSource.CLOSED);
    expect(MockEventSource.instances).toHaveLength(2);
    expect(MockEventSource.latest().url).toBe('/api/stream-2');
  });

  it('goes idle when the url becomes null', () => {
    const { result, rerender } = renderHook(
      ({ url }) => useEventSourceJson(url, vi.fn()),
      {
        initialProps: { url: '/api/stream' as string | null },
      }
    );

    rerender({ url: null });
    expect(result.current.status).toBe('idle');
    expect(MockEventSource.instances[0].readyState).toBe(
      MockEventSource.CLOSED
    );
  });

  it('closes the stream on unmount', () => {
    const { unmount } = renderHook(() =>
      useEventSourceJson('/api/stream', vi.fn())
    );

    unmount();
    expect(MockEventSource.latest().readyState).toBe(MockEventSource.CLOSED);
  });

  it('uses the latest handler without resubscribing', () => {
    const first = vi.fn();
    const second = vi.fn();
    const { rerender } = renderHook(
      ({ handler }) => useEventSourceJson('/api/stream', handler),
      {
        initialProps: { handler: first },
      }
    );

    rerender({ handler: second });
    act(() => MockEventSource.latest().emit({ n: 1 }));

    expect(MockEventSource.instances).toHaveLength(1);
    expect(first).not.toHaveBeenCalled();
    expect(second).toHaveBeenCalledWith({ n: 1 });
  });

  it('takes the last event id from a frame and keeps delivering', () => {
    const handler = vi.fn();
    renderHook(() => useEventSourceJson('/api/stream', handler));
    act(() => MockEventSource.latest().open());
    act(() =>
      MockEventSource.latest().onmessage?.(
        new MessageEvent('message', { data: '{"n":1}', lastEventId: '17' })
      )
    );
    expect(handler).toHaveBeenCalledWith({ n: 1 });
  });

  it('closes for good at the end event', () => {
    const handler = vi.fn();
    const { result } = renderHook(() =>
      useEventSourceJson('/api/stream', handler)
    );
    act(() => MockEventSource.latest().open());
    act(() => MockEventSource.latest().emitNamed('end', {}));

    expect(result.current.status).toBe('idle');
    expect(MockEventSource.latest().readyState).toBe(MockEventSource.CLOSED);
    expect(handler).not.toHaveBeenCalled();
  });
});
