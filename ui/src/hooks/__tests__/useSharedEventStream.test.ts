// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook, waitFor } from '@testing-library/react';
import {
  MockEventSource,
  installMockEventSource,
} from '@/test/mocks/MockEventSource';
import { setApiKey } from '@/lib/apiKey';
import { shareName, useSharedEventStream } from '../useSharedEventStream';

const URL = '/api/v1/notifications/stream';

/** Web Locks as the browser does it for exclusive locks: one holder per name, the rest wait in turn. */
class FakeLocks {
  private readonly held = new Set<string>();
  private readonly waiting = new Map<string, (() => void)[]>();

  request(
    name: string,
    options: { signal?: AbortSignal },
    callback: () => Promise<void>
  ): Promise<void> {
    return new Promise((resolve, reject) => {
      const run = () => {
        this.held.add(name);
        void callback().then(() => {
          this.held.delete(name);
          resolve();
          this.waiting.get(name)?.shift()?.();
        });
      };
      options.signal?.addEventListener('abort', () => {
        const queue = this.waiting.get(name) ?? [];
        const at = queue.indexOf(run);
        if (at >= 0) {
          queue.splice(at, 1);
          reject(new DOMException('aborted', 'AbortError'));
        }
      });
      if (this.held.has(name)) {
        this.waiting.set(name, [...(this.waiting.get(name) ?? []), run]);
      } else {
        run();
      }
    });
  }
}

const streams = () =>
  MockEventSource.instances.filter((s) => s.url === URL && s.readyState !== 2);

const tab = (onMessage = vi.fn(), onTakeover = vi.fn()) => ({
  onMessage,
  onTakeover,
  ...renderHook(() => useSharedEventStream(URL, onMessage, onTakeover)),
});

beforeEach(() => {
  installMockEventSource();
  Object.defineProperty(navigator, 'locks', {
    value: new FakeLocks(),
    configurable: true,
  });
  setApiKey(null);
});

afterEach(() => {
  delete (navigator as { locks?: unknown }).locks;
  vi.unstubAllGlobals();
  setApiKey(null);
});

describe('useSharedEventStream', () => {
  it('opens one stream for two tabs and gives both every event', async () => {
    const first = tab();
    await waitFor(() => expect(streams()).toHaveLength(1));
    const second = tab();
    act(() => streams()[0].open());
    await waitFor(() => expect(second.result.current.status).toBe('open'));
    expect(first.result.current.status).toBe('open');

    act(() => streams()[0].emit({ type: 'created' }));
    expect(first.onMessage).toHaveBeenCalledWith({ type: 'created' });
    await waitFor(() =>
      expect(second.onMessage).toHaveBeenCalledWith({ type: 'created' })
    );
    expect(streams()).toHaveLength(1);
    expect(first.onTakeover).not.toHaveBeenCalled();

    // a third tab asks how the stream is; only the tab holding it answers
    const third = tab();
    await waitFor(() => expect(third.result.current.status).toBe('open'));
    expect(streams()).toHaveLength(1);
  });

  it('lets another tab open the stream when the one holding it closes', async () => {
    const first = tab();
    await waitFor(() => expect(streams()).toHaveLength(1));
    const second = tab();
    act(() => streams()[0].open());
    await waitFor(() => expect(second.result.current.status).toBe('open'));

    first.unmount();
    await waitFor(() => expect(second.onTakeover).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(streams()).toHaveLength(1));
    act(() => streams()[0].open());
    await waitFor(() => expect(second.result.current.status).toBe('open'));
  });

  // with a key the stream goes over fetch (KeyedEventSource), so count those requests
  const keyedStreams = () =>
    vi.mocked(fetch).mock.calls.filter(([url]) => String(url) === URL).length;
  const holdFetch = () =>
    vi.stubGlobal(
      'fetch',
      vi.fn(() => new Promise<Response>(() => undefined))
    );

  it('does not share a stream between tabs with different API keys', async () => {
    holdFetch();
    setApiKey('key-a');
    tab();
    await waitFor(() => expect(keyedStreams()).toBe(1));
    tab(); // the same key: shares the first tab's stream
    setApiKey('key-b');
    tab();
    await waitFor(() => expect(keyedStreams()).toBe(2));
    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(keyedStreams()).toBe(2);
  });

  it('opens its own stream where the browser cannot share', async () => {
    delete (navigator as { locks?: unknown }).locks;
    const only = tab();
    await waitFor(() => expect(streams()).toHaveLength(1));
    act(() => streams()[0].open());
    expect(only.result.current.status).toBe('open');
  });

  it('falls back to its own stream when the key cannot be hashed', async () => {
    holdFetch();
    setApiKey('key-a');
    vi.spyOn(crypto.subtle, 'digest').mockRejectedValue(new Error('no'));
    tab();
    tab();
    // neither can name a shared stream, so each opens its own
    await waitFor(() => expect(keyedStreams()).toBe(2));
  });
});

describe('shareName', () => {
  it('names the stream by a hash of the key, never the key', async () => {
    setApiKey('secret-key');
    const name = await shareName(URL);
    expect(name).toMatch(
      /^yukta-stream:\/api\/v1\/notifications\/stream:[0-9a-f]{64}$/
    );
    expect(name).not.toContain('secret-key');
    setApiKey(null);
    expect(await shareName(URL)).toBe(`yukta-stream:${URL}:no-key`);
  });

  it('cannot share without BroadcastChannel or, for a key, crypto.subtle', async () => {
    vi.stubGlobal('BroadcastChannel', undefined);
    expect(await shareName(URL)).toBeNull();
    vi.unstubAllGlobals();
    setApiKey('k');
    vi.stubGlobal('crypto', {});
    expect(await shareName(URL)).toBeNull();
  });
});
