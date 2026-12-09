// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { describe, it, expect, beforeAll, afterAll, afterEach } from 'vitest';
import { setupServer } from 'msw/node';
import { http, HttpResponse } from 'msw';
import {
  searchExecutions,
  searchRunPage,
  type RunHit,
} from '../searchExecutions';
import type { RunFilters } from '../../lib/filters';

const hit = (executionId: string, startTime: string | null): RunHit => ({
  sessionId: 's1',
  executionId,
  workflowId: 'w1',
  status: 'x',
  startTime,
  endTime: null,
});

const filters = (status: string): RunFilters => ({
  session: '',
  workflow: '',
  status,
  text: '',
  range: '',
  since: '',
  until: '',
});

let seen: URLSearchParams | undefined;

const server = setupServer(
  http.get('/api/v1/executions', ({ request }) => {
    seen = new URL(request.url).searchParams;
    return HttpResponse.json({
      timestamp: 't',
      status: 200,
      message: 'ok',
      data: { items: [hit('a', null)], total: 57 },
      path: '/api/v1/executions',
    });
  })
);

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  seen = undefined;
});
afterAll(() => server.close());

describe('searching runs', () => {
  it('drops the request when the query is aborted', async () => {
    const controller = new AbortController();
    controller.abort();
    await expect(
      searchExecutions(filters(''), 5, controller.signal)
    ).rejects.toThrow(/abort/i);
  });

  it('asks for a page with all statuses in one request and reads the total', async () => {
    const page = await searchRunPage(
      filters('running,failed'),
      'c2',
      25,
      undefined,
      0
    );
    expect(seen?.get('status')).toBe('running,failed');
    expect(seen?.get('limit')).toBe('25');
    expect(seen?.get('cursor')).toBe('c2');
    expect(page.total).toBe(57);
    expect(page.items.map((r) => r.executionId)).toEqual(['a']);
  });

  it('starts at the first page without a cursor', async () => {
    expect(await searchExecutions(filters(''), 5)).toHaveLength(1);
    expect(seen?.has('cursor')).toBe(false);
  });
});
