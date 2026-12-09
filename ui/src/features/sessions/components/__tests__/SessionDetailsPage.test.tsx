// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import {
  describe,
  it,
  expect,
  beforeAll,
  afterAll,
  vi,
  afterEach,
} from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { QueryClientProvider } from '@tanstack/react-query';
import { SessionDetailsPage } from '../SessionDetailsPage';
import { setupServer } from 'msw/node';
import { http, HttpResponse } from 'msw';
import { createTestQueryClient } from '../../../../test/utils/testUtils';
import userEvent from '@testing-library/user-event';

vi.mock('react-router', async () => {
  const actual = await vi.importActual('react-router');
  return {
    ...actual,
    useParams: () => ({ sessionId: 'sess-123' }),
  };
});

const server = setupServer(
  http.get('/api/v1/sessions/sess-123', () => {
    return HttpResponse.json({
      status: 200,
      data: {
        sessionId: 'sess-123',
        name: 'Test Session',
        description: 'Desc',
        initiator: 'user1',
        tags: ['tag1'],
        projectPath: '/path',
        workflowIds: ['wf1'],
      },
    });
  }),
  http.get('/api/v1/sessions/sess-123/workflows', () => {
    return HttpResponse.json({
      status: 200,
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

describe('SessionDetailsPage', () => {
  afterEach(() => {
    vi.clearAllMocks();
    server.resetHandlers();
  });

  it('renders session details and workflows', async () => {
    const queryClient = createTestQueryClient();
    render(
      <QueryClientProvider client={queryClient}>
        <MemoryRouter>
          <SessionDetailsPage />
        </MemoryRouter>
      </QueryClientProvider>
    );

    await waitFor(() => {
      expect(screen.getByText('Test Session')).toBeDefined();
    });

    await waitFor(() => {
      expect(
        screen.getByRole('heading', { name: 'Workflows', level: 2 })
      ).toBeDefined();
    });
    expect(screen.getByRole('button', { name: /New workflow/ })).toBeDefined();
    // the facts: one workflow of 5 nodes
    expect(screen.getByText('1 · 5 nodes in all')).toBeDefined();
    // Edit and Export JSON are icon buttons; Delete waits in the ⋯ menu
    expect(screen.getByRole('link', { name: 'Edit' })).toBeDefined();
    expect(screen.getByRole('button', { name: 'Export JSON' })).toBeDefined();
    expect(
      screen.getByRole('button', { name: 'Session actions' })
    ).toBeDefined();
    expect(screen.queryByRole('button', { name: 'Delete' })).toBeNull();
  });

  it('shows loading state initially', async () => {
    server.use(
      http.get('/api/v1/sessions/sess-123', async () => {
        await new Promise((resolve) => setTimeout(resolve, 100));
        return HttpResponse.json({
          status: 200,
          data: {
            sessionId: 'sess-123',
            name: 'Test Session',
            description: 'Desc',
            initiator: 'user1',
            tags: ['tag1'],
            projectPath: '/path',
            workflowIds: ['wf1'],
          },
        });
      })
    );

    const queryClient = createTestQueryClient();
    render(
      <QueryClientProvider client={queryClient}>
        <MemoryRouter>
          <SessionDetailsPage />
        </MemoryRouter>
      </QueryClientProvider>
    );

    expect(screen.getByText('Loading session details...')).toBeDefined();

    await waitFor(
      () => {
        expect(screen.getByText('Test Session')).toBeDefined();
      },
      { timeout: 2000 }
    );
  });

  it('says when the session does not exist', async () => {
    server.use(
      http.get('/api/v1/sessions/sess-123', () =>
        HttpResponse.json({ detail: 'Session not found' }, { status: 404 })
      )
    );
    render(
      <QueryClientProvider client={createTestQueryClient()}>
        <MemoryRouter>
          <SessionDetailsPage />
        </MemoryRouter>
      </QueryClientProvider>
    );

    expect(
      await screen.findByText('There is no session sess-123')
    ).toBeDefined();
    expect(
      screen.getByText('It may have been deleted, or the link is out of date.')
    ).toBeDefined();
  });

  it('shows error state when session fetch fails', async () => {
    server.use(
      http.get('/api/v1/sessions/sess-123', () => {
        return HttpResponse.json(
          { status: 500, message: 'Internal Server Error' },
          { status: 500 }
        );
      })
    );

    const queryClient = createTestQueryClient();
    render(
      <QueryClientProvider client={queryClient}>
        <MemoryRouter>
          <SessionDetailsPage />
        </MemoryRouter>
      </QueryClientProvider>
    );

    await waitFor(() => {
      expect(screen.getByText('Failed to load session details')).toBeDefined();
    });
    // Retry asks again (the server still fails here, so the message stays)
    await userEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(
      await screen.findByText('Failed to load session details')
    ).toBeDefined();
  });

  it('shows error state when workflows fetch fails', async () => {
    server.use(
      http.get('/api/v1/sessions/sess-123/workflows', () => {
        return HttpResponse.json(
          { status: 500, message: 'Internal Server Error' },
          { status: 500 }
        );
      })
    );

    const queryClient = createTestQueryClient();
    render(
      <QueryClientProvider client={queryClient}>
        <MemoryRouter>
          <SessionDetailsPage />
        </MemoryRouter>
      </QueryClientProvider>
    );

    await waitFor(() => {
      expect(screen.getByText('Failed to load session details')).toBeDefined();
    });
  });

  it('shows not found state when session is null', async () => {
    server.use(
      http.get('/api/v1/sessions/sess-123', () => {
        return HttpResponse.json({ status: 200, data: null });
      })
    );

    const queryClient = createTestQueryClient();
    render(
      <QueryClientProvider client={queryClient}>
        <MemoryRouter>
          <SessionDetailsPage />
        </MemoryRouter>
      </QueryClientProvider>
    );

    await waitFor(() => {
      expect(screen.getByText('Session not found')).toBeDefined();
    });
  });
});
