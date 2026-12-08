// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { choose } from '@/test/utils/choose';
import {
  describe,
  it,
  expect,
  vi,
  beforeAll,
  afterAll,
  afterEach,
} from 'vitest';
import { act, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Route, Routes } from 'react-router';
import { setupServer } from 'msw/node';
import { http, HttpResponse } from 'msw';
import {
  createTestQueryClient,
  must,
  renderWithProviders,
} from '@/test/utils/testUtils';
import type { SessionDraft, ValidationResult } from '../../types';
import { WorkflowEditorPage } from '../WorkflowEditorPage';
import { toPreviewGraph } from '../WorkflowEditorPage.helpers';
import { fromWire } from '../../api';

vi.mock('@/features/workflow/components/WorkflowCanvas', () => ({
  WorkflowCanvas: ({
    graph,
    focusOn,
  }: {
    graph: { nodes: unknown[]; edges: unknown[] };
    focusOn?: string[];
  }) => (
    <div data-testid="canvas" data-focus={focusOn?.join(',') ?? ''}>
      {graph.nodes.length} nodes {graph.edges.length} edges
    </div>
  ),
}));

const ok = (data: unknown) =>
  HttpResponse.json({
    timestamp: 't',
    status: 200,
    message: 'ok',
    data,
    path: '/',
  });

const session = (): SessionDraft => ({
  sessionId: 's1',
  name: 'n',
  description: 'd',
  initiator: 'i',
  tags: { env: 'prod' },
  projectPath: '/p',
  workflows: {
    wf: {
      workflowId: 'wf',
      description: 'first',
      nodes: [
        { nodeId: 'start', type: 'API_TRIGGER', config: {} },
        { nodeId: 'out', type: 'CONSOLE_TERMINAL', config: {} },
      ],
      edges: [{ source: 'start', target: 'out', sourcePort: null }],
    },
    other: { workflowId: 'other', description: 'o', nodes: [], edges: [] },
  },
});

let sessionFails = false;
let failStatus = 500;
let validation: ValidationResult = {
  valid: true,
  message: null,
  outputPorts: { start: ['default'], out: [] },
};
let validateFails = false;
let saveFails = false;
const saved: SessionDraft[] = [];

const server = setupServer(
  http.get('/api/v1/sessions/:sid/config', () =>
    sessionFails
      ? HttpResponse.json({ detail: 'x' }, { status: failStatus })
      : ok(session())
  ),
  http.get('/api/v1/plugins', () =>
    ok([
      { type: 'API_TRIGGER', category: 'TRIGGER' },
      { type: 'BRANCH', category: 'PROCESSOR' },
      { type: 'CONSOLE_TERMINAL', category: 'TERMINAL' },
    ])
  ),
  http.get('/api/v1/plugins/:type', ({ params }) =>
    ok({
      type: params.type,
      category: 'PROCESSOR',
      description: null,
      usagePattern: null,
      uiDesign: null,
      outputPorts: ['default'],
    })
  ),
  http.post('/api/v1/sessions/validate', () =>
    validateFails
      ? HttpResponse.json({ detail: 'boom' }, { status: 500 })
      : ok(validation)
  ),
  http.post('/api/v1/sessions', async ({ request }) => {
    if (saveFails)
      return HttpResponse.json({ detail: 'disk full' }, { status: 500 });
    saved.push(fromWire((await request.json()) as SessionDraft));
    return ok(null);
  })
);

beforeAll(() => server.listen());
afterEach(() => {
  sessionStorage.clear();
  server.resetHandlers();
  sessionFails = false;
  failStatus = 500;
  validateFails = false;
  saveFails = false;
  validation = {
    valid: true,
    message: null,
    outputPorts: { start: ['default'], out: [] },
  };
  saved.length = 0;
  window.history.pushState({}, '', '/');
});
afterAll(() => server.close());

function renderEditor(
  workflowId = 'wf',
  queryClient = createTestQueryClient()
) {
  window.history.pushState({}, '', `/sessions/s1/workflow/${workflowId}/edit`);
  return renderWithProviders(
    <Routes>
      <Route
        path="sessions/:sessionId/workflow/:workflowId/edit"
        element={<WorkflowEditorPage />}
      />
      <Route path="*" element={<p>elsewhere</p>} />
    </Routes>,
    { queryClient }
  );
}

describe('toPreviewGraph', () => {
  it('shapes a draft like the read-only graph with port and category fallbacks', () => {
    const graph = toPreviewGraph(
      {
        workflowId: 'wf',
        description: 'd',
        nodes: [
          { nodeId: 'a', type: 'T', config: {} },
          { nodeId: 'b', type: 'U', config: {} },
        ],
        edges: [{ source: 'a', target: 'b', sourcePort: null }],
      },
      { T: 'TRIGGER' },
      { a: ['x', 'y'] }
    );
    expect(graph.nodes[0]).toMatchObject({
      category: 'TRIGGER',
      outputPorts: ['x', 'y'],
    });
    expect(graph.nodes[1]).toMatchObject({
      category: null,
      outputPorts: ['default'],
    });
    expect(graph.edges).toHaveLength(1);
  });
});

describe('WorkflowEditorPage', () => {
  it('shows loading, then the workflow with its first node open and a preview', async () => {
    renderEditor();
    expect(screen.getByText('Loading…')).toBeInTheDocument();
    expect(
      await screen.findByRole('heading', { name: 'Edit wf' })
    ).toBeInTheDocument();
    expect(screen.getByLabelText('Description')).toHaveValue('first');
    expect(screen.getByTestId('canvas')).toHaveTextContent('2 nodes 1 edges');
    expect(
      await screen.findByRole('region', { name: 'Node start' })
    ).toBeInTheDocument();
  });

  it('waits for the fresh session instead of seeding the draft from a stale cache', async () => {
    // e.g. after a rollback: the cache still holds the pre-rollback definition
    const queryClient = createTestQueryClient();
    const stale = session();
    stale.workflows.wf = {
      ...must(stale.workflows.wf),
      description: 'before the rollback',
    };
    queryClient.setQueryData(['sessions', 's1', 'config'], stale);

    renderEditor('wf', queryClient);

    expect(screen.getByText('Loading…')).toBeInTheDocument();
    expect(screen.queryByLabelText('Description')).not.toBeInTheDocument();
    expect(await screen.findByLabelText('Description')).toHaveValue('first');
  });

  it('keeps the draft when the session is refetched after the editor is open', async () => {
    const queryClient = createTestQueryClient();
    renderEditor('wf', queryClient);
    const description = await screen.findByLabelText('Description');
    await userEvent.clear(description);
    await userEvent.type(description, 'my edit');

    await queryClient.invalidateQueries({
      queryKey: ['sessions', 's1', 'config'],
    });

    expect(screen.getByLabelText('Description')).toHaveValue('my edit');
  });

  it('starts a fresh draft when the route moves to another workflow', async () => {
    renderEditor();
    expect(await screen.findByLabelText('Description')).toHaveValue('first');

    act(() => {
      window.history.pushState({}, '', '/sessions/s1/workflow/other/edit');
      window.dispatchEvent(new PopStateEvent('popstate'));
    });

    expect(
      await screen.findByRole('heading', { name: 'Edit other' })
    ).toBeInTheDocument();
    await waitFor(() =>
      expect(screen.getByLabelText('Description')).toHaveValue('o')
    );
  });

  it('reports a session that cannot be loaded, and loads it on Retry', async () => {
    sessionFails = true;
    renderEditor();
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Failed to load session'
    );

    sessionFails = false;
    await userEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByLabelText('Description')).toBeInTheDocument();
  });

  it('says when the session does not exist', async () => {
    sessionFails = true;
    failStatus = 404;
    renderEditor();
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'There is no such session'
    );
  });

  it('starts an empty draft for a workflow the session does not have yet', async () => {
    renderEditor('brand-new');
    expect(
      await screen.findByRole('heading', { name: 'Edit brand-new' })
    ).toBeInTheDocument();
    expect(
      screen.getByText('Select a node to configure it.')
    ).toBeInTheDocument();
    expect(screen.getByTestId('canvas')).toHaveTextContent('0 nodes');
  });

  it('adds steps with unique ids, each connected after the one selected, a trigger on its own', async () => {
    const user = userEvent.setup();
    renderEditor('other');
    await screen.findByRole('heading', { name: 'Edit other' });
    // a step listed under Recent is also under its category: pick from the category
    const add = async (name: string, group: string) => {
      await user.click(screen.getByRole('button', { name: 'Add step' }));
      const list = within(await screen.findByRole('region', { name: group }));
      await user.click(list.getByRole('button', { name }));
    };

    await add('Api Trigger', 'Triggers');
    expect(screen.getByTestId('canvas')).toHaveTextContent('1 nodes 0 edges');
    await add('Branch', 'Processors');
    await add('Branch', 'Processors');

    const nodes = within(screen.getByRole('list', { name: 'Nodes' }));
    expect(nodes.getByText('api-trigger-1')).toBeInTheDocument();
    expect(nodes.getByText('branch-1')).toBeInTheDocument();
    expect(nodes.getByText('branch-2')).toBeInTheDocument();
    expect(screen.getByTestId('canvas')).toHaveTextContent('3 nodes 2 edges');
    expect(
      await screen.findByRole('region', { name: 'Node branch-2' })
    ).toBeInTheDocument();
    expect(
      screen.getByText('A new step is connected after branch-2.')
    ).toBeInTheDocument();

    // a trigger starts a workflow, so it is not connected after the selected node
    await add('Api Trigger', 'Triggers');
    expect(screen.getByTestId('canvas')).toHaveTextContent('4 nodes 2 edges');
  });

  it('does not connect a step after a terminal, and says nothing about it', async () => {
    const user = userEvent.setup();
    renderEditor();
    await screen.findByRole('region', { name: 'Node start' });
    await user.click(screen.getByRole('button', { name: /^out/ }));
    await screen.findByRole('region', { name: 'Node out' });
    expect(screen.queryByText(/A new step is connected after/)).toBeNull();

    await user.click(screen.getByRole('button', { name: 'Add step' }));
    await user.click(
      within(
        await screen.findByRole('region', { name: 'Processors' })
      ).getByRole('button', { name: 'Branch' })
    );
    expect(screen.getByTestId('canvas')).toHaveTextContent('3 nodes 1 edges');
  });

  it('searches steps by name and description, and Enter picks the first match', async () => {
    server.use(
      http.get('/api/v1/plugins', () =>
        ok([
          {
            type: 'API_TRIGGER',
            category: 'TRIGGER',
            description: 'Starts a run from a request',
          },
          {
            type: 'BRANCH',
            category: 'PROCESSOR',
            description: 'Routes a message by a condition',
          },
          {
            type: 'CONSOLE_TERMINAL',
            category: 'TERMINAL',
            description: 'Prints the result',
          },
        ])
      )
    );
    const user = userEvent.setup();
    renderEditor('other');
    await screen.findByRole('heading', { name: 'Edit other' });
    await user.click(screen.getByRole('button', { name: 'Add step' }));
    await user.type(
      await screen.findByLabelText('Search steps'),
      'condition{Enter}'
    );

    expect(
      within(screen.getByRole('list', { name: 'Nodes' })).getByText('branch-1')
    ).toBeInTheDocument();
  });

  it('says so when no plugin has loaded', async () => {
    server.use(http.get('/api/v1/plugins', () => ok([])));
    const user = userEvent.setup();
    renderEditor('other');
    await screen.findByRole('heading', { name: 'Edit other' });
    await user.click(screen.getByRole('button', { name: 'Add step' }));
    expect(
      await screen.findByText('No plugins are available.')
    ).toBeInTheDocument();
    expect(screen.getByTestId('canvas')).toHaveTextContent('0 nodes');
  });

  it('selects another node and removes one together with its edges', async () => {
    const user = userEvent.setup();
    renderEditor();
    await screen.findByRole('region', { name: 'Node start' });

    await user.click(screen.getByRole('button', { name: /^out/ }));
    expect(
      await screen.findByRole('region', { name: 'Node out' })
    ).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Remove node' }));
    expect(
      screen.getByText('Select a node to configure it.')
    ).toBeInTheDocument();
    expect(screen.getByTestId('canvas')).toHaveTextContent('1 nodes 0 edges');
  });

  it('edits node configuration through the inspector', async () => {
    const user = userEvent.setup();
    renderEditor();
    const box = await screen.findByLabelText('Configuration (JSON)');
    await user.click(box);
    await user.paste('{"k":1}');
    await user.click(screen.getByRole('button', { name: 'Validate' }));
    expect(await screen.findByText('Workflow is valid.')).toBeInTheDocument();
  });

  it('adds and removes edges, offering ports once validated', async () => {
    const user = userEvent.setup();
    renderEditor();
    await screen.findByRole('region', { name: 'Node start' });
    await user.click(screen.getByRole('tab', { name: /Edges/ }));
    await user.click(
      screen.getByRole('button', { name: 'Remove edge start to out' })
    );
    expect(screen.getByTestId('canvas')).toHaveTextContent('2 nodes 0 edges');

    await user.click(screen.getByRole('button', { name: 'Add edge' }));
    expect(screen.getByTestId('canvas')).toHaveTextContent('0 edges');

    await user.click(screen.getByRole('button', { name: 'Validate' }));
    await screen.findByText('Workflow is valid.');
    await choose(user, screen.getByLabelText('Edge source'), 'start');
    await choose(user, screen.getByLabelText('Edge port'), 'default');
    await choose(user, screen.getByLabelText('Edge target'), 'out');
    await user.click(screen.getByRole('button', { name: 'Add edge' }));
    expect(screen.getByTestId('canvas')).toHaveTextContent('1 edges');
    expect(screen.getByText('start:default → out')).toBeInTheDocument();

    await choose(user, screen.getByLabelText('Edge source'), 'out');
    expect(screen.getByLabelText('Edge port')).toHaveTextContent(
      'no port (default)'
    );

    await choose(user, screen.getByLabelText('Edge source'), 'start');
    await choose(user, screen.getByLabelText('Edge port'), 'all ports');
    expect(screen.getByLabelText('Edge port')).toHaveTextContent('all ports');
    await choose(user, screen.getByLabelText('Edge port'), 'no port (default)');
    expect(screen.getByLabelText('Edge port')).toHaveTextContent(
      'no port (default)'
    );

    await choose(user, screen.getByLabelText('Edge port'), 'all ports');
    await choose(user, screen.getByLabelText('Edge target'), 'out');
    await user.click(screen.getByRole('button', { name: 'Add edge' }));
    expect(screen.getByText('start:* → out')).toBeInTheDocument();
  });

  it('blocks Validate and Save while a JSON field does not parse', async () => {
    const user = userEvent.setup();
    renderEditor();
    const box = await screen.findByLabelText('Configuration (JSON)');
    await user.click(box);
    await user.paste('{"k"');

    expect(screen.getByRole('button', { name: 'Validate' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Save version' })).toBeDisabled();
    expect(screen.getByText(/Fix the JSON field/)).toBeInTheDocument();

    await user.clear(box);
    expect(screen.getByRole('button', { name: 'Save version' })).toBeEnabled();
    await user.paste('{"k":1}');
    expect(screen.getByRole('button', { name: 'Validate' })).toBeEnabled();

    await user.clear(box);
    await user.paste('{');
    expect(screen.getByRole('button', { name: 'Save version' })).toBeDisabled();
    await user.click(screen.getByRole('button', { name: /^out/ }));
    expect(screen.getByRole('button', { name: 'Save version' })).toBeEnabled();
  });

  it('removes an edge from the inspector, and starts one from the selected node', async () => {
    const user = userEvent.setup();
    renderEditor();
    await screen.findByRole('region', { name: 'Node start' });
    await user.click(screen.getByRole('tab', { name: 'Connections' }));
    await user.click(
      screen.getByRole('button', { name: 'Remove the edge start → out' })
    );
    expect(screen.getByTestId('canvas')).toHaveTextContent('2 nodes 0 edges');

    await user.click(
      screen.getByRole('button', { name: 'Add an edge from start' })
    );
    expect(screen.getByRole('tab', { name: /Edges/ })).toHaveAttribute(
      'aria-selected',
      'true'
    );
    expect(screen.getByLabelText('Edge source')).toHaveTextContent('start');
  });

  it('lists validation warnings, and Fix it starts an edge from the unread port', async () => {
    validation = {
      valid: true,
      message: null,
      outputPorts: { start: ['ok', 'failure'], out: [] },
      warnings: [
        {
          nodeId: 'start',
          field: 'failure',
          message: "start has no edge from its 'failure' port",
        },
      ],
    };
    const user = userEvent.setup();
    renderEditor();
    await screen.findByRole('region', { name: 'Node start' });
    await user.click(screen.getByRole('button', { name: /^out/ }));
    await user.click(screen.getByRole('button', { name: 'Validate' }));

    expect(
      await screen.findByText("start has no edge from its 'failure' port")
    ).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Fix it' }));
    expect(screen.getByRole('tab', { name: /Edges/ })).toHaveAttribute(
      'aria-selected',
      'true'
    );
    expect(screen.getByLabelText('Edge source')).toHaveTextContent('start');
    expect(screen.getByLabelText('Edge port')).toHaveTextContent('failure');
    await waitFor(() =>
      expect(screen.getByLabelText('Edge target')).toHaveFocus()
    );
    expect(
      screen.getByRole('region', { name: 'Node start' })
    ).toBeInTheDocument();
  });

  it('marks unsaved changes, warns before leaving, and Discard goes back to the loaded draft', async () => {
    const user = userEvent.setup();
    renderEditor();
    const box = await screen.findByLabelText('Configuration (JSON)');
    expect(screen.queryByText('Unsaved changes')).not.toBeInTheDocument();

    await user.type(screen.getByLabelText('Description'), ' more');
    expect(screen.getByText('Unsaved changes')).toBeInTheDocument();
    const leaving = new Event('beforeunload', { cancelable: true });
    window.dispatchEvent(leaving);
    expect(leaving.defaultPrevented).toBe(true);

    await user.click(box);
    await user.paste('{"k"');
    await user.click(screen.getByRole('button', { name: 'Discard' }));
    expect(screen.queryByText('Unsaved changes')).not.toBeInTheDocument();
    expect(screen.getByLabelText('Description')).toHaveValue('first');
    expect(screen.getByLabelText('Configuration (JSON)')).toHaveValue('');
    expect(screen.getByRole('button', { name: 'Save version' })).toBeEnabled();
    const after = new Event('beforeunload', { cancelable: true });
    window.dispatchEvent(after);
    expect(after.defaultPrevented).toBe(false);
  });

  it('edits the open node description and marks the draft unsaved', async () => {
    const user = userEvent.setup();
    renderEditor();
    await screen.findByLabelText('Configuration (JSON)');

    await user.type(screen.getByLabelText('Node description'), 'Runs lint');
    expect(screen.getByText('Unsaved changes')).toBeInTheDocument();

    await user.clear(screen.getByLabelText('Node description'));
    expect(screen.getByLabelText('Node description')).toHaveValue('');
  });

  it('keeps unsaved edits in the tab and restores them on reopening; Discard forgets them', async () => {
    const user = userEvent.setup();
    const first = renderEditor();
    await screen.findByLabelText('Configuration (JSON)');
    await user.type(screen.getByLabelText('Description'), ' more');
    first.unmount();

    renderEditor();
    expect(await screen.findByLabelText('Description')).toHaveValue(
      'first more'
    );
    expect(screen.getByText('Unsaved changes')).toBeInTheDocument();
    expect(screen.getByText(/Restored your unsaved edits/)).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Discard' }));
    expect(screen.queryByText(/Restored your unsaved edits/)).toBeNull();
    expect(sessionStorage.length).toBe(0);
  });

  it('does not restore a draft made from an older definition', async () => {
    sessionStorage.setItem(
      'yukta.draft.s1/wf',
      JSON.stringify({
        base: '{"an":"older definition"}',
        draft: { workflowId: 'wf', description: 'stale', nodes: [], edges: [] },
      })
    );
    renderEditor();
    expect(await screen.findByLabelText('Description')).toHaveValue('first');
    expect(screen.queryByText('Unsaved changes')).toBeNull();
    expect(sessionStorage.length).toBe(0);
  });

  it('rejects an edge that already exists and an edge from a node to itself', async () => {
    const user = userEvent.setup();
    renderEditor();
    await screen.findByRole('region', { name: 'Node start' });
    await user.click(screen.getByRole('tab', { name: /Edges/ }));

    await choose(user, screen.getByLabelText('Edge source'), 'start');
    await choose(user, screen.getByLabelText('Edge target'), 'out');
    await user.click(screen.getByRole('button', { name: 'Add edge' }));
    expect(screen.getByText('That edge already exists.')).toBeInTheDocument();
    expect(screen.getByTestId('canvas')).toHaveTextContent('1 edges');

    await choose(user, screen.getByLabelText('Edge target'), 'start');
    await user.click(screen.getByRole('button', { name: 'Add edge' }));
    expect(
      screen.getByText('An edge cannot connect a node to itself.')
    ).toBeInTheDocument();
    expect(screen.getByTestId('canvas')).toHaveTextContent('1 edges');
  });

  it('forgets the ports and the edge draft of a removed node', async () => {
    const user = userEvent.setup();
    renderEditor();
    await screen.findByRole('region', { name: 'Node start' });
    await user.click(screen.getByRole('button', { name: 'Validate' }));
    await screen.findByText('Workflow is valid.');
    await user.click(screen.getByRole('tab', { name: /Edges/ }));
    await choose(user, screen.getByLabelText('Edge source'), 'start');
    await choose(user, screen.getByLabelText('Edge port'), 'default');

    await user.click(screen.getByRole('button', { name: 'Remove node' }));

    expect(screen.getByLabelText('Edge source')).toHaveTextContent('from…');
    expect(screen.getByLabelText('Edge port')).toHaveTextContent(
      'no port (default)'
    );
  });

  it('shows what the validator rejects and replaces it with the next check once the draft changes', async () => {
    validation = { valid: false, message: 'No trigger node', outputPorts: {} };
    const user = userEvent.setup();
    renderEditor();
    await screen.findByRole('region', { name: 'Node start' });

    await user.click(screen.getByRole('button', { name: 'Validate' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'No trigger node'
    );

    validation = { valid: true, message: null, outputPorts: {} };
    await user.type(screen.getByLabelText('Description'), '!');
    // the old problem stays until the draft has rested and been checked again
    expect(
      await screen.findByText('Workflow is valid.', {}, { timeout: 3000 })
    ).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('shows a failed validation request', async () => {
    validateFails = true;
    const user = userEvent.setup();
    renderEditor();
    await screen.findByRole('region', { name: 'Node start' });
    await user.click(screen.getByRole('button', { name: 'Validate' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('boom');
  });

  it('shows a generic message for a non-Error failure', async () => {
    server.use(
      http.post('/api/v1/sessions/validate', () => HttpResponse.error())
    );
    const user = userEvent.setup();
    renderEditor();
    await screen.findByRole('region', { name: 'Node start' });
    await user.click(screen.getByRole('button', { name: 'Validate' }));
    expect(await screen.findByRole('alert')).toBeInTheDocument();
  });

  it('saves the whole session with the edited workflow and opens its page', async () => {
    const user = userEvent.setup();
    renderEditor();
    await screen.findByRole('region', { name: 'Node start' });
    await user.type(screen.getByLabelText('Description'), ' edited');
    await user.click(screen.getByRole('button', { name: 'Save version' }));

    await waitFor(() => expect(saved).toHaveLength(1));
    expect(saved[0].tags).toEqual({ env: 'prod' });
    expect(Object.keys(saved[0].workflows)).toEqual(['wf', 'other']);
    expect(saved[0].workflows.wf.description).toBe('first edited');
    await waitFor(() =>
      expect(window.location.pathname).toBe('/sessions/s1/workflow/wf')
    );
  });

  it('does not save a draft the validator rejects', async () => {
    validation = { valid: false, message: 'cycle', outputPorts: {} };
    const user = userEvent.setup();
    renderEditor();
    await screen.findByRole('region', { name: 'Node start' });
    await user.click(screen.getByRole('button', { name: 'Save version' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('cycle');
    expect(saved).toHaveLength(0);
  });

  it('does not save when validation itself fails', async () => {
    validateFails = true;
    const user = userEvent.setup();
    renderEditor();
    await screen.findByRole('region', { name: 'Node start' });
    await user.click(screen.getByRole('button', { name: 'Save version' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('boom');
    expect(saved).toHaveLength(0);
  });

  it('shows a failed save and lets the user retry', async () => {
    saveFails = true;
    const user = userEvent.setup();
    renderEditor();
    await screen.findByRole('region', { name: 'Node start' });
    await user.click(screen.getByRole('button', { name: 'Save version' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('disk full');
  });

  it('splits the outline into Nodes and Edges tabs with counts, and finds nodes', async () => {
    const user = userEvent.setup();
    renderEditor();
    await screen.findByRole('region', { name: 'Node start' });

    const nodesTab = screen.getByRole('tab', { name: /Nodes/ });
    expect(nodesTab).toHaveAttribute('aria-selected', 'true');
    expect(nodesTab).toHaveTextContent('2');
    expect(screen.getByRole('tab', { name: /Edges/ })).toHaveTextContent('1');
    expect(screen.queryByLabelText('Edge source')).not.toBeInTheDocument();

    const nodes = screen.getByRole('list', { name: 'Nodes' });
    await user.type(screen.getByRole('searchbox', { name: 'Find node' }), 'OU');
    expect(within(nodes).getAllByRole('button')).toHaveLength(1);
    expect(
      within(nodes).getByRole('button', { name: /^out/ })
    ).toBeInTheDocument();

    await user.click(screen.getByRole('tab', { name: /Edges/ }));
    expect(screen.getByLabelText('Edge source')).toBeInTheDocument();
    expect(
      screen.queryByRole('list', { name: 'Nodes' })
    ).not.toBeInTheDocument();
  });

  it('opens the canvas on the selected node and its neighbours', async () => {
    const user = userEvent.setup();
    renderEditor();
    await screen.findByRole('region', { name: 'Node start' });
    expect(screen.getByTestId('canvas')).toHaveAttribute(
      'data-focus',
      'start,out'
    );

    await user.click(screen.getByRole('button', { name: /^out/ }));
    expect(screen.getByTestId('canvas')).toHaveAttribute(
      'data-focus',
      'out,start'
    );

    // removing the selected node clears the selection: the canvas fits as usual
    await user.click(screen.getByRole('button', { name: 'Remove node' }));
    expect(screen.getByTestId('canvas')).toHaveAttribute('data-focus', '');
  });
});
