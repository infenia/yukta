// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { describe, it, expect, beforeEach } from 'vitest';
import { act, renderHook } from '@testing-library/react';
import { MAX_RESULT_EVENTS, useExecutionResults } from '../useExecutionResults';
import {
  installMockEventSource,
  MockEventSource,
} from '@/test/mocks/MockEventSource';
import type { ResultEvent } from '../../types/workflow';

function event(
  partial: Partial<ResultEvent> & Pick<ResultEvent, 'kind' | 'sequence'>
): ResultEvent {
  return {
    nodeId: 't1',
    payload: null,
    status: null,
    truncated: false,
    timestamp: '2026-01-01T00:00:00Z',
    ...partial,
  };
}

describe('useExecutionResults', () => {
  beforeEach(() => installMockEventSource());

  it('does not subscribe without an execution', () => {
    const { result } = renderHook(() => useExecutionResults('s1', null));

    expect(result.current.results).toEqual([]);
    expect(MockEventSource.instances).toHaveLength(0);
  });

  it('collects results, skips replayed ones and finishes with the execution', () => {
    const { result } = renderHook(() => useExecutionResults('s1', 'e1'));

    expect(MockEventSource.latest().url).toBe(
      '/api/v1/executions/e1/results?sessionId=s1'
    );

    act(() => {
      MockEventSource.latest().open();
      MockEventSource.latest().emit(
        event({ kind: 'RESULT', sequence: 0, payload: 'answer' })
      );
      MockEventSource.latest().emit(
        event({ kind: 'RESULT', sequence: 0, payload: 'answer' })
      );
      MockEventSource.latest().emit(
        event({ kind: 'NODE_END', sequence: 1, status: 'SUCCEEDED' })
      );
    });

    expect(result.current.results.map((r) => r.payload)).toEqual(['answer']);
    expect(result.current.complete).toBe(false);
    expect(result.current.isStreaming).toBe(true);

    act(() =>
      MockEventSource.latest().emit(
        event({
          kind: 'EXECUTION_END',
          sequence: 2,
          nodeId: null,
          status: 'SUCCEEDED',
        })
      )
    );

    expect(result.current.complete).toBe(true);
    expect(result.current.executionStatus).toBe('SUCCEEDED');
    expect(result.current.isStreaming).toBe(false);
  });

  it('starts over when the execution changes', () => {
    const { result, rerender } = renderHook(
      ({ id }) => useExecutionResults('s1', id),
      {
        initialProps: { id: 'e1' as string | null },
      }
    );
    act(() =>
      MockEventSource.latest().emit(
        event({ kind: 'RESULT', sequence: 0, payload: 'old' })
      )
    );
    expect(result.current.results).toHaveLength(1);

    rerender({ id: 'e2' });

    expect(result.current.results).toEqual([]);
  });

  it('does not re-add evicted results on replay, and node ends do not evict results', () => {
    const { result } = renderHook(() => useExecutionResults('s1', 'e1'));
    const total = MAX_RESULT_EVENTS + 20;

    act(() => {
      for (let sequence = 0; sequence < total; sequence += 1) {
        MockEventSource.latest().emit(
          event({ kind: 'RESULT', sequence: 2 * sequence, payload: sequence })
        );
        MockEventSource.latest().emit(
          event({
            kind: 'NODE_END',
            sequence: 2 * sequence + 1,
            status: 'SUCCEEDED',
          })
        );
      }
    });
    expect(result.current.results).toHaveLength(MAX_RESULT_EVENTS);
    expect(result.current.results[0].payload).toBe(20);

    // a reconnect replays history from the start: everything already seen is ignored
    act(() => {
      for (let sequence = 0; sequence < 10; sequence += 1) {
        MockEventSource.latest().emit(
          event({ kind: 'RESULT', sequence: 2 * sequence, payload: sequence })
        );
      }
    });

    expect(result.current.results).toHaveLength(MAX_RESULT_EVENTS);
    expect(result.current.results[0].payload).toBe(20);
  });

  it('shares one stream between the components that show the same results', () => {
    const results = () =>
      MockEventSource.instances.filter(
        (s) => s.url.includes('/e7/results') && s.readyState !== 2
      );
    const tab = renderHook(() => useExecutionResults('s1', 'e7'));
    const sheet = renderHook(() => useExecutionResults('s1', 'e7'));
    expect(results()).toHaveLength(1);

    act(() => {
      results()[0].open();
      results()[0].emit(event({ kind: 'RESULT', sequence: 1, payload: 'a' }));
    });
    expect(tab.result.current.results).toHaveLength(1);
    expect(sheet.result.current.results).toHaveLength(1);
    expect(sheet.result.current.isStreaming).toBe(true);

    // the holder goes: the other opens the stream again and keeps what it had
    tab.unmount();
    expect(results()).toHaveLength(1);
    act(() => {
      results()[0].open();
      results()[0].emit(event({ kind: 'RESULT', sequence: 1, payload: 'a' }));
      results()[0].emit(event({ kind: 'RESULT', sequence: 2, payload: 'b' }));
    });
    expect(sheet.result.current.results.map((r) => r.payload)).toEqual([
      'a',
      'b',
    ]);
  });
});
