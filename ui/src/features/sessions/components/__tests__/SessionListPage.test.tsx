// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import {
  describe,
  it,
  expect,
  beforeAll,
  afterAll,
  afterEach,
  vi,
} from 'vitest';
import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { SessionListPage } from '../SessionListPage';
import * as useSessionSummariesModule from '../../hooks/useSessionSummaries';
import { createMockSessions } from '@/test/factories/sessionFactory';
import { renderWithProviders } from '@/test/utils/testUtils';

const mockSessions = createMockSessions(3, {
  tags: ['production', 'critical'],
  projectPath: '/prod/project',
});

const server = setupServer(
  http.get('/api/v1/sessions/summaries', () => {
    return HttpResponse.json({
      timestamp: new Date().toISOString(),
      status: 200,
      message: 'Session summaries retrieved successfully',
      data: { items: mockSessions },
      path: '/api/v1/sessions/summaries',
    });
  })
);

beforeAll(() => server.listen());
afterEach(() => {
  vi.restoreAllMocks();
  server.resetHandlers();
});
afterAll(() => server.close());

describe('SessionListPage', () => {
  describe('Loading & Initial Render', () => {
    it('should display loading state initially', () => {
      renderWithProviders(<SessionListPage />);
      expect(screen.queryByText(/loading sessions/i)).toBeInTheDocument();
    });

    it('should render sessions after loading completes', async () => {
      renderWithProviders(<SessionListPage />);

      await waitFor(() => {
        expect(screen.getByText(mockSessions[0].name)).toBeInTheDocument();
      });
    });
  });

  describe('Table Rendering', () => {
    it('should render session list with all columns', async () => {
      renderWithProviders(<SessionListPage />);

      await waitFor(() => {
        mockSessions.forEach((session) => {
          const row = screen.getByText(session.name).closest('tr');
          // the ID is the slug of the name here, so it is not shown twice
          expect(row).toHaveTextContent(session.description);
          expect(row).toHaveTextContent(session.initiator);
          expect(row).toHaveTextContent(session.workflowCount.toString());
          expect(row).toHaveTextContent(session.projectPath);
        });
      });
    });

    it('should render tags for each session', async () => {
      renderWithProviders(<SessionListPage />);

      await waitFor(() => {
        mockSessions.forEach((session) => {
          session.tags.forEach((tag) => {
            expect(screen.getAllByText(tag).length).toBeGreaterThan(0);
          });
        });
      });
    });
  });

  describe('Header & Metadata', () => {
    it('should display the header title and description, without a session count', async () => {
      const { container } = renderWithProviders(<SessionListPage />);

      await waitFor(() => {
        expect(
          screen.getByRole('heading', { name: /Sessions/ })
        ).toBeInTheDocument();
        const p = container.querySelector('p');
        expect(p?.textContent).not.toMatch(/\d+ sessions/);
        expect(p?.textContent).toContain('holds workflows');
      });
    });

    it('should show table headers', async () => {
      renderWithProviders(<SessionListPage />);

      await waitFor(() => {
        const headers = screen.getAllByRole('columnheader');
        expect(headers.length).toBeGreaterThan(0);
        const headerTexts = headers.map((h) => h.textContent);
        expect(headerTexts.join('')).toContain('Name');
      });
    });
  });

  describe('Search & Filter', () => {
    it('should filter sessions by search term', async () => {
      const user = userEvent.setup();
      renderWithProviders(<SessionListPage />);

      await waitFor(() => {
        expect(screen.getByText(mockSessions[0].name)).toBeInTheDocument();
      });

      const searchInput = screen.getByPlaceholderText(/filter by name/i);
      await user.type(searchInput, 'Session 1');

      await waitFor(() => {
        expect(screen.getByText(mockSessions[0].name)).toBeInTheDocument();
        expect(
          screen.queryByText(mockSessions[1].name)
        ).not.toBeInTheDocument();
      });
    });

    it('should filter by session ID', async () => {
      const user = userEvent.setup();
      renderWithProviders(<SessionListPage />);

      await waitFor(() => {
        expect(screen.getByText(mockSessions[0].name)).toBeInTheDocument();
      });

      // the ID is the slug of the name, so it is not shown; filtering still matches it
      const searchInput = screen.getByPlaceholderText(/filter by name/i);
      await user.type(searchInput, 'session-2');

      await waitFor(() => {
        expect(screen.getByText(mockSessions[1].name)).toBeInTheDocument();
        expect(
          screen.queryByText(mockSessions[0].name)
        ).not.toBeInTheDocument();
      });
    });

    it('should filter by description, skipping sessions without one', async () => {
      server.use(
        http.get('/api/v1/sessions/summaries', () =>
          HttpResponse.json({
            status: 200,
            data: {
              items: [
                mockSessions[0],
                { ...mockSessions[1], description: undefined },
              ],
            },
          })
        )
      );
      const user = userEvent.setup();
      renderWithProviders(<SessionListPage />);
      await screen.findByText(mockSessions[1].name);

      await user.type(
        screen.getByPlaceholderText(/filter by name/i),
        'description 1'
      );

      await waitFor(() =>
        expect(screen.queryByText(mockSessions[1].name)).not.toBeInTheDocument()
      );
      expect(screen.getByText(mockSessions[0].name)).toBeInTheDocument();
    });

    it('should clear search with reset button', async () => {
      const user = userEvent.setup();
      renderWithProviders(<SessionListPage />);

      await waitFor(() => {
        expect(screen.getByText(mockSessions[0].name)).toBeInTheDocument();
      });

      const searchInput = screen.getByPlaceholderText(
        /filter by name/i
      ) as HTMLInputElement;
      await user.type(searchInput, 'Session 1');

      const resetButton = screen.getByLabelText('Reset filters');
      await user.click(resetButton);

      await waitFor(() => {
        expect(searchInput.value).toBe('');
        mockSessions.forEach((session) => {
          expect(screen.getByText(session.name)).toBeInTheDocument();
        });
      });
    });

    it('should handle empty search results', async () => {
      const user = userEvent.setup();
      renderWithProviders(<SessionListPage />);

      await waitFor(() => {
        expect(screen.getByText(mockSessions[0].name)).toBeInTheDocument();
      });

      const searchInput = screen.getByPlaceholderText(/filter by name/i);
      await user.type(searchInput, 'nonexistent');

      await waitFor(() => {
        expect(
          screen.queryByText(mockSessions[0].name)
        ).not.toBeInTheDocument();
      });
    });

    it('should be case-insensitive in search', async () => {
      const user = userEvent.setup();
      renderWithProviders(<SessionListPage />);

      await waitFor(() => {
        expect(screen.getByText(mockSessions[0].name)).toBeInTheDocument();
      });

      const searchInput = screen.getByPlaceholderText(/filter by name/i);
      await user.type(searchInput, 'session');

      await waitFor(() => {
        mockSessions.forEach((session) => {
          expect(screen.getByText(session.name)).toBeInTheDocument();
        });
      });
    });

    it('should maintain search state on component update', async () => {
      const user = userEvent.setup();
      renderWithProviders(<SessionListPage />);

      await waitFor(() => {
        expect(screen.getByText(mockSessions[0].name)).toBeInTheDocument();
      });

      const searchInput = screen.getByPlaceholderText(
        /filter by name/i
      ) as HTMLInputElement;
      await user.type(searchInput, 'Session 2');

      await waitFor(() => {
        expect(searchInput.value).toBe('Session 2');
        expect(screen.getByText(mockSessions[1].name)).toBeInTheDocument();
      });
    });
  });

  describe('Pagination', () => {
    it('should render pagination controls', async () => {
      renderWithProviders(<SessionListPage />);

      await waitFor(() => {
        expect(screen.getByText(/Rows per page:/)).toBeInTheDocument();
        expect(screen.getByText(/items/)).toBeInTheDocument();
      });
    });

    it('should show correct pagination info', async () => {
      renderWithProviders(<SessionListPage />);

      await waitFor(() => {
        expect(screen.getByText(/1–3 of 3 items/)).toBeInTheDocument();
      });
    });

    it('should disable previous buttons on first page', async () => {
      renderWithProviders(<SessionListPage />);

      await waitFor(() => {
        expect(screen.getByText(mockSessions[0].name)).toBeInTheDocument();
      });

      const firstPageBtn = screen.getByRole('button', { name: 'First page' });
      const prevBtn = screen.getByRole('button', { name: 'Previous page' });

      expect(firstPageBtn).toHaveAttribute('disabled');
      expect(prevBtn).toHaveAttribute('disabled');
    });
  });

  describe('Empty State', () => {
    it('should display empty state message when no sessions exist', () => {
      vi.spyOn(
        useSessionSummariesModule,
        'useSessionSummaries'
      ).mockReturnValue({
        data: [],
        isLoading: false,
        error: null,
      } as any);

      renderWithProviders(<SessionListPage />);

      expect(screen.getByText('No sessions yet')).toBeInTheDocument();
    });
  });

  describe('Error State', () => {
    it('should display error message when fetch fails', () => {
      vi.spyOn(
        useSessionSummariesModule,
        'useSessionSummaries'
      ).mockReturnValue({
        data: undefined,
        isLoading: false,
        error: new Error('Failed to fetch sessions'),
      } as any);

      renderWithProviders(<SessionListPage />);

      expect(screen.getByText(/Failed to load sessions/)).toBeInTheDocument();
    });

    it('should refetch when retry is pressed', async () => {
      const refetch = vi.fn();
      vi.spyOn(
        useSessionSummariesModule,
        'useSessionSummaries'
      ).mockReturnValue({
        data: undefined,
        isLoading: false,
        error: new Error('Failed to fetch sessions'),
        refetch,
      } as any);

      renderWithProviders(<SessionListPage />);
      await userEvent
        .setup()
        .click(screen.getByRole('button', { name: 'Retry' }));

      expect(refetch).toHaveBeenCalledOnce();
    });
  });
});
