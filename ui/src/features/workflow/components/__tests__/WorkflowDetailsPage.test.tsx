// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import * as downloadFile from '../../lib/downloadFile';
import { expectTooltip } from '@/test/utils/testUtils';
import {
  describe,
  it,
  expect,
  vi,
  beforeAll,
  afterAll,
  afterEach,
  beforeEach,
} from 'vitest';
import {
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Link, MemoryRouter, Route, Routes, useLocation } from 'react-router';
import { QueryClientProvider } from '@tanstack/react-query';
import { setupServer } from 'msw/node';
import { http, HttpResponse } from 'msw';
import { WorkflowDetailsPage } from '../WorkflowDetailsPage';
import { useJsdomViewport } from '@/test/jsdomViewport';
import { createTestQueryClient, must } from '@/test/utils/testUtils';
import {
  createMockExecution,
  createMockGraph,
  createMockProgress,
  createStagedGraph,
} from '@/test/factories/workflowFactory';
import {
  installMockEventSource,
  MockEventSource,
} from '@/test/mocks/MockEventSource';

vi.mock('@/features/supervisors/components/NodeSupervisorTab', () => ({
  NodeSupervisorTab: ({ nodeId }: { nodeId: string }) => (
    <p>supervisor of {nodeId}</p>
  ),
}));

let executionsPayload = () => [
  createMockExecution(),
  createMockExecution({
    executionId: 'exec-old-1',
    status: 'SUCCEEDED',
    endTime: '2026-07-25T10:00:00',
  }),
];

const server = setupServer(
  http.get('/api/v1/sessions/:sessionId/workflows/:workflowId/graph', () =>
    HttpResponse.json({
      timestamp: 't',
      status: 200,
      message: 'ok',
      data: createMockGraph(),
      path: '/graph',
    })
  ),
  http.get('/api/v1/sessions/:sessionId/workflows/:workflowId/executions', () =>
    HttpResponse.json({
      timestamp: 't',
      status: 200,
      message: 'ok',
      data: { items: executionsPayload() },
      path: '/executions',
    })
  ),
  http.get('/api/v1/executions/:executionId', ({ params }) =>
    HttpResponse.json({
      timestamp: 't',
      status: 200,
      message: 'ok',
      data: createMockProgress(
        params.executionId === 'exec-old-1'
          ? {
              executionId: 'exec-old-1',
              status: 'SUCCEEDED',
              endTime: '2026-07-25T10:05:00',
            }
          : {}
      ),
      path: '/status',
    })
  )
);

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  // the dock remembers its tab and height between renders
  localStorage.clear();
});
afterAll(() => server.close());

/** Stands for the Control and Runs pages: shows the query it was opened with. */
function ControlSearch() {
  return <output data-testid="control-search">{useLocation().search}</output>;
}

function renderPage(
  initialEntry = '/sessions/SESSION_A92_XP_2024/workflow/wf-982-xk-11'
) {
  return render(
    <QueryClientProvider client={createTestQueryClient()}>
      <MemoryRouter initialEntries={[initialEntry]}>
        <Routes>
          <Route
            path="/sessions/:sessionId/workflow/:workflowId"
            element={<WorkflowDetailsPage />}
          />
          <Route path="/control" element={<ControlSearch />} />
          <Route path="/runs" element={<ControlSearch />} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

describe('WorkflowDetailsPage', () => {
  useJsdomViewport();

  beforeEach(() => {
    installMockEventSource();
    executionsPayload = () => [
      createMockExecution(),
      createMockExecution({
        executionId: 'exec-old-1',
        status: 'SUCCEEDED',
        endTime: '2026-07-25T10:00:00',
      }),
    ];
  });

  it('groups the canvas by stage, and shows every node on request', async () => {
    server.use(
      http.get('/api/v1/sessions/:sessionId/workflows/:workflowId/graph', () =>
        HttpResponse.json({
          timestamp: 't',
          status: 200,
          message: 'ok',
          data: createStagedGraph(),
          path: '/graph',
        })
      )
    );
    const user = userEvent.setup();
    renderPage('/sessions/SESSION_A92_XP_2024/workflow/gate?open=test');
    expect(await screen.findByTestId('stage-lint')).toBeInTheDocument();
    expect(screen.getByTestId('stage-frame-test')).toBeInTheDocument();
    expect(screen.getByRole('radio', { name: 'Group by stage' })).toBeChecked();
    // a stage box is not a node: no sheet
    fireEvent.click(screen.getByTestId('stage-lint'));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();

    await user.click(screen.getByRole('radio', { name: 'All nodes' }));
    expect(
      await screen.findByTestId('workflow-node-lint.fix')
    ).toBeInTheDocument();
    expect(screen.queryByTestId('stage-lint')).not.toBeInTheDocument();
  });

  it('opens a sub-workflow from its node, and links a sub-workflow run back to its parent', async () => {
    server.use(
      http.get('/api/v1/sessions/:sessionId/workflows/:workflowId/graph', () =>
        HttpResponse.json({
          timestamp: 't',
          status: 200,
          message: 'ok',
          data: createStagedGraph(),
          path: '/graph',
        })
      ),
      http.get('/api/v1/executions/:executionId/tree', () =>
        HttpResponse.json({
          timestamp: 't',
          status: 200,
          message: 'ok',
          path: '/',
          data: [],
        })
      ),
      http.get('/api/v1/executions/:executionId', ({ params }) =>
        HttpResponse.json({
          timestamp: 't',
          status: 200,
          message: 'ok',
          path: '/status',
          data:
            params.executionId === 'parent-run'
              ? createMockProgress({
                  executionId: 'parent-run',
                  workflowId: 'outer',
                })
              : createMockProgress({ parentExecutionId: 'parent-run' }),
        })
      )
    );
    renderPage('/sessions/SESSION_A92_XP_2024/workflow/gate?stages=all');
    expect(
      await screen.findByRole('link', { name: 'Open sub-workflow fix' })
    ).toHaveAttribute('href', '/sessions/SESSION_A92_XP_2024/workflow/fix');
    expect(
      await screen.findByRole('link', { name: 'Parent run' })
    ).toHaveAttribute(
      'href',
      '/sessions/SESSION_A92_XP_2024/workflow/outer?exec=parent-run'
    );
  });

  describe('node sheet', () => {
    const definition = () =>
      server.use(
        http.get('/api/v1/sessions/:sessionId/workflows/:workflowId', () =>
          HttpResponse.json({
            timestamp: 't',
            status: 200,
            message: 'ok',
            path: '/workflow',
            data: {
              workflowId: 'wf-982-xk-11',
              nodes: [
                {
                  nodeId: 'vectorize-batch',
                  type: 'X',
                  config: { apiKey: '******', batch: 8 },
                },
              ],
            },
          })
        )
      );

    it('opens a clicked node with its masked config, and closes it', async () => {
      definition();
      const user = userEvent.setup();
      renderPage();
      // fireEvent: user-event's pointer events on the xyflow pane outlive the test
      fireEvent.click(
        await screen.findByTestId('workflow-node-vectorize-batch')
      );
      const sheet = await screen.findByRole('dialog', {
        name: 'vectorize-batch',
      });
      expect(
        await within(sheet).findByText(
          (_, el) =>
            el?.tagName === 'PRE' &&
            /"apiKey": "\*{6}"/.test(el.textContent ?? '')
        )
      ).toBeVisible();
      await user.click(
        within(sheet).getByRole('button', { name: "Show this node's logs" })
      );
      expect(
        screen.getByRole('combobox', { name: 'Show lines of node' })
      ).toHaveTextContent('vectorize-batch');

      await user.click(
        within(sheet).getByRole('button', { name: 'Close node details' })
      );
      await waitFor(() =>
        expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
      );
    });

    it('goes when the progress panel is hidden, and comes back with the next node opened', async () => {
      definition();
      const user = userEvent.setup();
      renderPage();
      fireEvent.click(
        await screen.findByTestId('workflow-node-vectorize-batch')
      );
      const sheet = await screen.findByRole('dialog', {
        name: 'vectorize-batch',
      });
      // it sits in the panel's own box, not over the whole page
      expect(
        screen.getByTestId('progress-panel').parentElement
      ).toContainElement(sheet);
      await user.click(
        screen.getByRole('button', { name: 'Close workflow progress panel' })
      );
      await waitFor(() =>
        expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
      );

      fireEvent.click(screen.getByTestId('workflow-node-data-ingress'));
      expect(
        await screen.findByRole('dialog', { name: 'data-ingress' })
      ).toBeInTheDocument();
    });

    it('keeps the page usable while a node is open: another node switches the panel, Escape closes it', async () => {
      definition();
      renderPage();
      fireEvent.click(
        await screen.findByTestId('workflow-node-vectorize-batch')
      );
      await screen.findByRole('dialog', { name: 'vectorize-batch' });
      // not modal: the page behind is neither hidden from nor inert to the user
      expect(screen.getByTestId('workflow-details-page')).not.toHaveAttribute(
        'aria-hidden'
      );

      fireEvent.click(screen.getByTestId('workflow-node-data-ingress'));
      expect(
        await screen.findByRole('dialog', { name: 'data-ingress' })
      ).toBeInTheDocument();

      await userEvent.setup().keyboard('{Escape}');
      await waitFor(() =>
        expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
      );
    });

    it('opens from a shared ?node= link', async () => {
      definition();
      renderPage(
        '/sessions/SESSION_A92_XP_2024/workflow/wf-982-xk-11?node=vectorize-batch'
      );
      expect(
        await screen.findByRole('dialog', { name: 'vectorize-batch' })
      ).toBeInTheDocument();
    });

    it('ignores a ?node= that is not in the graph', async () => {
      renderPage(
        '/sessions/SESSION_A92_XP_2024/workflow/wf-982-xk-11?node=nope'
      );
      await screen.findByTestId('workflow-node-vectorize-batch');
      await waitFor(() =>
        expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
      );
    });

    describe('supervisor tab', () => {
      const owners = (nodes: Record<string, string>) =>
        server.use(
          http.get('/api/v1/supervision/ownership', () =>
            HttpResponse.json({
              timestamp: 't',
              status: 200,
              message: 'ok',
              path: '/ownership',
              data: {
                sessionId: 'SESSION_A92_XP_2024',
                workflowId: 'wf-982-xk-11',
                defaultSupervisor: true,
                run: 'default',
                nodes,
              },
            })
          )
        );

      it("opens a node's Supervisor tab from its owner icon", async () => {
        definition();
        owners({ 'vectorize-batch': 'ops-supervisor' });
        renderPage();
        fireEvent.click(
          await screen.findByRole('button', {
            name: 'Controlled by: ops-supervisor',
          })
        );
        const sheet = await screen.findByRole('dialog', {
          name: 'vectorize-batch',
        });
        expect(
          within(sheet).getByRole('tab', { name: 'Supervisor' })
        ).toHaveAttribute('aria-selected', 'true');
        expect(
          within(sheet).getByText('supervisor of vectorize-batch')
        ).toBeInTheDocument();
      });

      it('switches the open node between its Node and Supervisor tabs', async () => {
        definition();
        const user = userEvent.setup();
        renderPage();
        fireEvent.click(
          await screen.findByTestId('workflow-node-vectorize-batch')
        );
        const sheet = await screen.findByRole('dialog', {
          name: 'vectorize-batch',
        });
        await user.click(
          within(sheet).getByRole('tab', { name: 'Supervisor' })
        );
        expect(
          within(sheet).getByText('supervisor of vectorize-batch')
        ).toBeInTheDocument();

        await user.click(within(sheet).getByRole('tab', { name: 'Overview' }));
        expect(
          within(sheet).getByRole('button', { name: 'Close node details' })
        ).toBeInTheDocument();
        expect(
          within(sheet).queryByText('supervisor of vectorize-batch')
        ).not.toBeInTheDocument();
      });

      it('opens on the Supervisor tab from a shared ?tab=supervisor link', async () => {
        definition();
        renderPage(
          '/sessions/SESSION_A92_XP_2024/workflow/wf-982-xk-11?node=vectorize-batch&tab=supervisor'
        );
        const sheet = await screen.findByRole('dialog', {
          name: 'vectorize-batch',
        });
        expect(
          within(sheet).getByRole('tab', { name: 'Supervisor' })
        ).toHaveAttribute('aria-selected', 'true');
      });
    });

    it('ignores other keys, and Enter pressed inside the node', async () => {
      renderPage();
      const card = await screen.findByTestId('workflow-node-vectorize-batch');
      fireEvent.keyDown(card, { key: 'a' });
      fireEvent.keyDown(must(card.firstElementChild), { key: 'Enter' });
      await waitFor(() =>
        expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
      );
    });

    it('opens on Enter from a focused node', async () => {
      definition();
      renderPage();
      fireEvent.keyDown(
        await screen.findByTestId('workflow-node-vectorize-batch'),
        { key: 'Enter' }
      );
      expect(
        await screen.findByRole('dialog', { name: 'vectorize-batch' })
      ).toBeInTheDocument();
    });
  });

  it('switches between the graph and the timeline', async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findByTestId('workflow-node-vectorize-batch');

    await user.click(screen.getByRole('radio', { name: 'Timeline' }));
    expect(await screen.findByTestId('run-timeline')).toBeInTheDocument();
    expect(
      screen.queryByTestId('workflow-node-vectorize-batch')
    ).not.toBeInTheDocument();

    await user.click(screen.getByRole('radio', { name: 'Graph' }));
    expect(
      await screen.findByTestId('workflow-node-vectorize-batch')
    ).toBeInTheDocument();
  });

  it('follows the running nodes of a live run until told not to', async () => {
    const user = userEvent.setup();
    renderPage();
    const follow = await screen.findByRole('button', {
      name: 'Follow running nodes',
    });
    expect(follow).toHaveAttribute('aria-pressed', 'true');
    await user.click(follow);
    expect(follow).toHaveAttribute('aria-pressed', 'false');
  });

  it('finds a node from the canvas toolbar', async () => {
    const user = userEvent.setup();
    renderPage();
    await user.click(await screen.findByRole('button', { name: 'Find nodes' }));
    const find = screen.getByRole('searchbox', { name: 'Find nodes' });
    await user.type(find, 'vector');
    expect(find).toHaveValue('vector');
    expect(
      await screen.findByRole('list', { name: 'Matching nodes' })
    ).toHaveTextContent('vectorize-batch');
  });

  it('opens a node picked from the find list', async () => {
    const user = userEvent.setup();
    renderPage();
    await user.click(await screen.findByRole('button', { name: 'Find nodes' }));
    await user.type(
      screen.getByRole('searchbox', { name: 'Find nodes' }),
      'vector'
    );
    await user.click(
      await within(
        await screen.findByRole('list', { name: 'Matching nodes' })
      ).findByRole('button', { name: /vectorize-batch/ })
    );
    expect(
      await screen.findByRole('dialog', { name: 'vectorize-batch' })
    ).toBeInTheDocument();
  });

  it('opens a node that has an agent conversation, bringing up the conversation', async () => {
    renderPage();
    await waitFor(() =>
      expect(MockEventSource.byUrl('/conversations/stream')).toBeDefined()
    );
    const stream = MockEventSource.byUrl('/conversations/stream');
    stream.open();
    stream.emitNamed('conversation', {
      id: 'conv-1',
      executionId: 'exec-091-qp-55',
      rootExecutionId: 'exec-091-qp-55',
      sessionId: 'dogfood',
      workflowId: 'wf',
      nodeId: 'vectorize-batch',
      messageId: 'm-1',
      harness: 'claude',
      protocol: 'JSONL',
      model: null,
      capabilities: [],
      state: 'RUNNING',
      outcome: null,
      reason: null,
      turn: 1,
      queued: 0,
      steerAudience: [],
      startedAt: '2026-07-26T14:22:18Z',
      updatedAt: '2026-07-26T14:22:18Z',
      endedAt: null,
      seq: 1,
    });
    fireEvent.click(await screen.findByTestId('workflow-node-vectorize-batch'));
    expect(
      await screen.findByRole('dialog', { name: 'vectorize-batch' })
    ).toBeInTheDocument();
  });

  it('shows a loading state before data arrives', () => {
    renderPage();
    expect(screen.getByText('Loading workflow...')).toBeInTheDocument();
  });

  it('renders the full page for a running workflow', async () => {
    renderPage();

    expect(
      await screen.findByTestId('workflow-details-page')
    ).toBeInTheDocument();
    // the ID is the title; the description sits under it
    expect(
      screen.getByRole('heading', { name: 'wf-982-xk-11' })
    ).toBeInTheDocument();
    expect(screen.getByText('Supply_Chain_Optimizer_V2')).toBeInTheDocument();
    expect(screen.getByTestId('workflow-canvas')).toBeInTheDocument();
    expect(screen.getByTestId('progress-panel')).toBeInTheDocument();
    expect(screen.getByTestId('logs-panel')).toBeInTheDocument();

    await waitFor(() =>
      expect(screen.getByTestId('run-status')).toHaveAttribute(
        'aria-label',
        'Running'
      )
    );
    expect(screen.getByTestId('workflow-node-data-ingress')).toHaveAttribute(
      'aria-label',
      'data-ingress: Succeeded'
    );
  });

  it('bounds the page to the screen so a large run scrolls inside its panels', async () => {
    renderPage();
    const page = await screen.findByTestId('workflow-details-page');

    // jsdom has no layout: assert the bounded-height classes instead of measuring
    expect(page.className).toMatch(/(^|\s)sm:h-\[calc\(100dvh/);
    expect(page.className).not.toMatch(/min-h-\[calc/);
  });

  it('keeps the run picker and the progress toggle in its own toolbar', async () => {
    renderPage();
    await screen.findByTestId('workflow-details-page');

    const toolbar = must(
      screen.getByRole('heading', { name: 'wf-982-xk-11' }).parentElement
    );
    expect(toolbar.textContent).toContain('exec-091');
    expect(
      within(toolbar).getByRole('button', { name: 'Workflow progress' })
    ).toHaveAttribute('aria-pressed', 'true');
  });

  it('opens and closes the versions panel', async () => {
    server.use(
      http.get(
        '/api/v1/sessions/:sessionId/workflows/:workflowId/versions',
        () =>
          HttpResponse.json({
            timestamp: 't',
            status: 200,
            message: 'ok',
            data: [{ id: '0001-a', savedAt: '2026-10-13T10:00:00Z' }],
            path: '/versions',
          })
      )
    );
    renderPage();
    const menu = await screen.findByRole('button', {
      name: 'Workflow actions',
    });

    await userEvent.click(menu);
    await userEvent.click(
      await screen.findByRole('menuitem', { name: 'Versions' })
    );
    expect(await screen.findByText('0001-a')).toBeInTheDocument();

    await userEvent.click(menu);
    await userEvent.click(
      await screen.findByRole('menuitem', { name: 'Hide versions' })
    );
    expect(screen.queryByText('0001-a')).not.toBeInTheDocument();
  });

  it('downloads the workflow definition as JSON from the actions menu', async () => {
    const saved: { name: string; text: string }[] = [];
    vi.spyOn(downloadFile, 'downloadText').mockImplementation((name, text) => {
      saved.push({ name, text });
    });
    server.use(
      http.get('/api/v1/sessions/:sessionId/workflows/:workflowId', () =>
        HttpResponse.json({
          timestamp: 't',
          status: 200,
          message: 'ok',
          data: { workflowId: 'wf-1', nodes: [{ nodeId: 'a', type: 't' }] },
          path: '/',
        })
      )
    );
    renderPage();
    await userEvent.click(
      await screen.findByRole('button', { name: 'Download workflow JSON' })
    );
    await waitFor(() => expect(saved).toHaveLength(1));
    expect(saved[0].name).toMatch(/\.json$/);
    expect(JSON.parse(saved[0].text).nodes[0].nodeId).toBe('a');
  });

  describe('rollback while another run is going', () => {
    const open = async (runs: ReturnType<typeof createMockExecution>[]) => {
      executionsPayload = () => runs;
      server.use(
        http.get(
          '/api/v1/sessions/:sessionId/workflows/:workflowId/versions',
          () =>
            HttpResponse.json({
              timestamp: 't',
              status: 200,
              message: 'ok',
              data: [{ id: '0001-a', savedAt: '2026-10-13T10:00:00Z' }],
              path: '/versions',
            })
        )
      );
      // the finished run is on screen
      renderPage(
        '/sessions/SESSION_A92_XP_2024/workflow/wf-982-xk-11?exec=exec-old-1'
      );
      await userEvent.click(
        await screen.findByRole('button', { name: 'Workflow actions' })
      );
      await userEvent.click(
        await screen.findByRole('menuitem', { name: 'Versions' })
      );
      return screen.findByRole('button', { name: 'Roll back' });
    };
    const done = createMockExecution({
      executionId: 'exec-old-1',
      status: 'SUCCEEDED',
      endTime: '2026-07-25T10:00:00',
    });

    it('is blocked when a run that is not on screen is still running', async () => {
      const button = await open([createMockExecution(), done]);
      expect(button).toBeDisabled();
    });

    it('is allowed when every run has finished', async () => {
      const button = await open([
        createMockExecution({
          status: 'SUCCEEDED',
          endTime: '2026-07-26T15:00:00',
        }),
        done,
      ]);
      expect(button).toBeEnabled();
    });
  });

  it('links from the run to its control commands', async () => {
    renderPage();
    await userEvent.click(
      await screen.findByRole('button', { name: 'Workflow actions' })
    );
    await userEvent.click(
      await screen.findByRole('menuitem', {
        name: 'Control commands of this run',
      })
    );
    expect(await screen.findByTestId('control-search')).toHaveTextContent(
      /^\?tab=audit&execution=.+/
    );
  });

  it('closes and reopens the progress panel', async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findByTestId('progress-panel');
    const toggle = screen.getByRole('button', { name: 'Workflow progress' });
    expect(toggle).toHaveAttribute('aria-pressed', 'true');
    await expectTooltip(toggle, 'Hide progress panel');
    expect(toggle).toHaveTextContent('right_panel_close');

    await user.click(
      screen.getByRole('button', { name: /close workflow progress/i })
    );
    // it stays mounted for its exit animation
    await waitFor(() =>
      expect(screen.queryByTestId('progress-panel')).toBeNull()
    );
    expect(toggle).toHaveAttribute('aria-pressed', 'false');
    await expectTooltip(toggle, 'Show progress panel');
    expect(toggle).toHaveTextContent('right_panel_open');

    await user.click(toggle);
    expect(screen.getByTestId('progress-panel')).toBeInTheDocument();
  });

  it('opens and closes the supervision sheet from the toolbar', async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findByTestId('progress-panel');
    const toggle = screen.getByRole('button', { name: 'Supervision' });
    expect(toggle).toHaveAttribute('aria-pressed', 'false');
    await user.click(toggle);
    expect(
      await screen.findByRole('dialog', { name: 'Who controls this workflow' })
    ).toBeInTheDocument();
    expect(toggle).toHaveAttribute('aria-pressed', 'true');
    await user.click(toggle);
    await waitFor(() =>
      expect(
        screen.queryByRole('dialog', { name: 'Who controls this workflow' })
      ).toBeNull()
    );
  });

  it('presses a node in the supervision sheet and keeps the sheet open', async () => {
    server.use(
      http.get('/api/v1/supervision/ownership', () =>
        HttpResponse.json({
          timestamp: 't',
          status: 200,
          message: 'ok',
          path: '/ownership',
          data: {
            sessionId: 'SESSION_A92_XP_2024',
            workflowId: 'wf-982-xk-11',
            defaultSupervisor: true,
            run: 'default',
            nodes: { 'vectorize-batch': 'default' },
          },
        })
      )
    );
    const user = userEvent.setup();
    renderPage();
    await screen.findByTestId('progress-panel');
    await user.click(screen.getByRole('button', { name: 'Supervision' }));
    const dialog = await screen.findByRole('dialog', {
      name: 'Who controls this workflow',
    });
    await user.click(
      await within(dialog).findByRole('button', { name: 'vectorize-batch' })
    );
    expect(dialog).toBeInTheDocument();
  });

  it('opens the supervision sheet from a link even when the progress panel is hidden', async () => {
    const user = userEvent.setup();
    render(
      <QueryClientProvider client={createTestQueryClient()}>
        <MemoryRouter
          initialEntries={[
            '/sessions/SESSION_A92_XP_2024/workflow/wf-982-xk-11',
          ]}
        >
          <Link to="?supervision=1">Open supervision</Link>
          <Routes>
            <Route
              path="/sessions/:sessionId/workflow/:workflowId"
              element={<WorkflowDetailsPage />}
            />
          </Routes>
        </MemoryRouter>
      </QueryClientProvider>
    );
    await screen.findByTestId('progress-panel');
    await user.click(screen.getByRole('button', { name: 'Workflow progress' }));
    await waitFor(() =>
      expect(screen.queryByTestId('progress-panel')).toBeNull()
    );
    await user.click(screen.getByRole('link', { name: 'Open supervision' }));
    expect(
      await screen.findByRole('dialog', { name: 'Who controls this workflow' })
    ).toBeInTheDocument();
    expect(screen.getByTestId('progress-panel')).toBeInTheDocument();
  });

  it('switches executions through the run history dropdown', async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findByTestId('workflow-details-page');

    await user.click(screen.getByRole('button', { name: /run history/i }));
    await user.click(await screen.findByText('exec-old-1'));
    await user.click(screen.getByRole('tab', { name: 'Details' }));

    await waitFor(() =>
      expect(screen.getByTestId('execution-summary')).toHaveTextContent(
        'exec-old-1'
      )
    );
    await waitFor(() =>
      expect(screen.getByTestId('run-status')).toHaveAttribute(
        'aria-label',
        'Succeeded'
      )
    );
  });

  it('opens the full run list from the run history dropdown', async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findByTestId('workflow-details-page');

    await user.click(screen.getByRole('button', { name: /run history/i }));
    await user.click(
      await screen.findByRole('menuitem', { name: /View all runs/ })
    );

    expect(await screen.findByTestId('control-search')).toHaveTextContent(
      '?session=SESSION_A92_XP_2024&workflow=wf-982-xk-11'
    );
  });

  it('honours a preselected execution from the URL', async () => {
    renderPage(
      '/sessions/SESSION_A92_XP_2024/workflow/wf-982-xk-11?exec=exec-old-1'
    );
    await screen.findByTestId('workflow-details-page');
    await userEvent.click(screen.getByRole('tab', { name: 'Details' }));

    await waitFor(() =>
      expect(screen.getByTestId('execution-summary')).toHaveTextContent(
        'exec-old-1'
      )
    );
  });

  it('renders the never-run state', async () => {
    executionsPayload = () => [];
    renderPage();
    await screen.findByTestId('workflow-details-page');

    expect(screen.getByTestId('run-history-empty')).toBeInTheDocument();
    expect(
      screen.queryByRole('button', { name: 'Follow running nodes' })
    ).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole('tab', { name: 'Details' }));
    expect(screen.getByTestId('execution-summary')).toHaveTextContent(
      'Not run'
    );
    expect(screen.getByTestId('workflow-node-data-ingress')).toHaveAttribute(
      'aria-label',
      'data-ingress: Waiting'
    );
    expect(screen.getByTestId('logs-body')).toHaveTextContent('No log output.');
    expect(MockEventSource.instances).toHaveLength(0);
  });

  it('streams live log entries into the terminal', async () => {
    renderPage();
    await screen.findByTestId('workflow-details-page');

    await waitFor(() =>
      expect(MockEventSource.byUrl('/logs/entries')).toBeDefined()
    );
    const logStream = MockEventSource.byUrl('/logs/entries');
    logStream.open();
    logStream.emit({
      executionId: 'exec-091-qp-55',
      pluginId: 'vectorize-batch',
      pluginName: 'vector-engine-v2',
      stream: 'STDOUT',
      message: 'Processing batch 2/45...',
      level: 'INFO',
      timestamp: '2026-07-26T14:22:18Z',
    });

    await waitFor(() =>
      expect(screen.getByTestId('logs-body')).toHaveTextContent(
        'Processing batch 2/45...'
      )
    );
    expect(screen.getByTestId('streaming-pill')).toBeInTheDocument();
  });

  it('shows why when the runs cannot be read though the graph can', async () => {
    server.use(
      http.get(
        '/api/v1/sessions/:sessionId/workflows/:workflowId/executions',
        () =>
          HttpResponse.json({ detail: 'runs store offline' }, { status: 500 })
      )
    );
    renderPage();

    expect(
      await screen.findByText('Failed to load workflow')
    ).toBeInTheDocument();
    expect(screen.getByText('runs store offline')).toBeInTheDocument();
  });

  it('says when the workflow does not exist', async () => {
    server.use(
      http.get('/api/v1/sessions/:sessionId/workflows/:workflowId/graph', () =>
        HttpResponse.json({ detail: 'Workflow not found' }, { status: 404 })
      )
    );
    renderPage();

    expect(
      await screen.findByText(/^There is no workflow .* in this session$/)
    ).toBeInTheDocument();
  });

  it('shows the error state when the graph fails to load', async () => {
    server.use(
      http.get('/api/v1/sessions/:sessionId/workflows/:workflowId/graph', () =>
        HttpResponse.json({
          timestamp: 't',
          status: 500,
          message: 'boom',
          error: 'Internal error',
          path: '/graph',
        })
      )
    );
    renderPage();

    expect(
      await screen.findByText('Failed to load workflow')
    ).toBeInTheDocument();
    // Retry asks again (the server still fails here, so the message stays)
    await userEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(
      await screen.findByText('Failed to load workflow')
    ).toBeInTheDocument();
  });
});
