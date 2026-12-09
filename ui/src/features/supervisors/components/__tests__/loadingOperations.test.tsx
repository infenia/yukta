// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { describe, it, expect, beforeAll, afterAll } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { QueryClientProvider } from '@tanstack/react-query';
import { setupServer } from 'msw/node';
import { http, HttpResponse } from 'msw';
import { SupervisorsPage } from '../SupervisorsPage';
import { createTestQueryClient } from '@/test/utils/testUtils';

const ok = (data: unknown) =>
  HttpResponse.json({
    timestamp: 't',
    status: 200,
    message: 'ok',
    data,
    path: '/',
  });

/** A supervisor whose engine entry is still loading, to show the spinner. */
const stored = {
  id: 'lead',
  type: 'failure-guard',
  dryRun: false,
  parents: [],
  settings: {},
  attachments: 0,
  description: '',
};

const server = setupServer(
  http.get('/api/v1/supervisors', () => ok([stored])),
  http.get(
    '/api/v1/supervisor-engines/failure-guard',
    () => new Promise(() => {})
  ),
  http.get('/api/v1/supervisors/assignments', () => ok([])),
  http.get('/api/v1/supervisors/:id/assignments', () => ok([])),
  http.get('/api/v1/supervisors/decisions', () => ok({ items: [] })),
  http.get('/api/v1/supervisor-engines', () => ok([])),
  http.get('/api/v1/supervisors/:id/versions', () => ok([]))
);

beforeAll(() => server.listen());
afterAll(() => server.close());

const renderAt = (url: string) =>
  render(
    <QueryClientProvider client={createTestQueryClient()}>
      <MemoryRouter initialEntries={[url]}>
        <SupervisorsPage />
      </MemoryRouter>
    </QueryClientProvider>
  );

describe('the allowed operations', () => {
  it('shows a loading state until its engine entry arrives', async () => {
    renderAt('/supervisors?supervisor=lead');
    const operations = await screen.findByRole('region', {
      name: 'Allowed operations',
    });
    expect(await within(operations).findByText('Loading…')).toBeInTheDocument();
  });
});
