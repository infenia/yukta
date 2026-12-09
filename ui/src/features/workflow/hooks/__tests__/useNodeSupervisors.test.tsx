// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { describe, it, expect, beforeAll, afterAll, afterEach } from 'vitest';
import { renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { QueryClientProvider } from '@tanstack/react-query';
import { setupServer } from 'msw/node';
import { http, HttpResponse } from 'msw';
import { createTestQueryClient } from '@/test/utils/testUtils';
import { useNodeSupervisors } from '../useNodeSupervisors';

let run = 'default';
const server = setupServer(
  http.get('/api/v1/supervision/ownership', () =>
    HttpResponse.json({
      timestamp: 't',
      status: 200,
      message: 'ok',
      path: '/',
      data: {
        run,
        defaultSupervisor: 'default',
        nodes: { ingest: 'ops-supervisor', sink: 'default' },
      },
    })
  )
);
beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  run = 'default';
});
afterAll(() => server.close());

const wrapper = ({ children }: { children: ReactNode }) => (
  <QueryClientProvider client={createTestQueryClient()}>
    {children}
  </QueryClientProvider>
);

describe('useNodeSupervisors', () => {
  it('has no owners until the ownership arrives', () => {
    const { result } = renderHook(() => useNodeSupervisors('s1', 'w1'), {
      wrapper,
    });
    expect(result.current.size).toBe(0);
  });

  it('maps each node to its owner, `default` included', async () => {
    const { result } = renderHook(() => useNodeSupervisors('s1', 'w1'), {
      wrapper,
    });
    await waitFor(() =>
      expect(result.current.get('ingest')).toBe('ops-supervisor')
    );
    expect(result.current.get('sink')).toBe('default');
  });

  it('gives a node nobody owns the supervisor of the whole run', async () => {
    run = 'guard';
    const { result } = renderHook(() => useNodeSupervisors('s1', 'w1'), {
      wrapper,
    });
    await waitFor(() => expect(result.current.get('sink')).toBe('guard'));
    expect(result.current.get('ingest')).toBe('ops-supervisor');
  });
});
