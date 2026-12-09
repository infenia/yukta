// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { describe, it, expect, beforeAll, afterAll } from 'vitest';
import { setupServer } from 'msw/node';
import { http, HttpResponse } from 'msw';
import { getSessionWorkflows } from '../getSessionWorkflows';

const server = setupServer(
  http.get('/api/v1/sessions/:sessionId/workflows', () => {
    return HttpResponse.json({
      timestamp: '2026-07-25T00:00:00Z',
      status: 200,
      message: 'Workflow summaries retrieved',
      data: [
        {
          workflowId: 'wf1',
          description: 'Workflow 1',
          nodeCount: 5,
          edgeCount: 4,
          status: 'SUCCEEDED',
        },
      ],
    });
  })
);

beforeAll(() => server.listen());
afterAll(() => server.close());

describe('getSessionWorkflows', () => {
  it('fetches workflow summaries successfully', async () => {
    const result = await getSessionWorkflows('sess-123');
    expect(result).toHaveLength(1);
    expect(result[0].workflowId).toBe('wf1');
    expect(result[0].nodeCount).toBe(5);
  });
});
