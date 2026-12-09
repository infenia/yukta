// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { choose } from '@/test/utils/choose';
import {
  describe,
  it,
  expect,
  vi,
  beforeAll,
  beforeEach,
  afterAll,
  afterEach,
} from 'vitest';
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { setupServer } from 'msw/node';
import { http, HttpResponse } from 'msw';
import { renderWithProviders } from '@/test/utils/testUtils';
import { installMockEventSource } from '@/test/mocks/MockEventSource';
import { DashboardView } from '../DashboardView';

// Recharts is exercised by the end-to-end specs; here the chart modules are stand-ins.
vi.mock('../RunsChart', () => ({
  default: ({ series }: { series: Record<string, unknown[]> }) => (
    <div data-testid="runs-chart">{Object.keys(series).join(',')}</div>
  ),
}));
vi.mock('@/features/metrics/SeriesChart', () => ({
  default: ({ label, points }: { label: string; points: unknown[] }) => (
    <div data-testid="series-chart">
      {label}:{points.length}
    </div>
  ),
}));
vi.mock('../OverheadChart', () => ({
  default: ({ series }: { series: Record<string, unknown[]> }) => (
    <div data-testid="overhead-chart">{Object.keys(series).join(',')}</div>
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

const now = Date.now();
const minute = Math.floor(now / 60_000) * 60_000;

let limits = {
  maxConcurrent: 8,
  maxPerWorkflow: 0,
  running: 3,
  queued: 1,
  queueCapacity: 100,
};
let drain = { draining: false, running: 3, queued: 1, idle: false };
let metricsFail = false;
let heat: unknown[] = [];
let modules: unknown[] = [];
let nodes: unknown[] = [];
let workflows: unknown[] = [];
let liveRuns: unknown[] = [];
let marks: unknown[] = [];
let approvals: unknown[] = [];

const server = setupServer(
  http.get('/api/v1/scheduler/limits', () => ok(limits)),
  http.get('/api/v1/admin/drain', () => ok(drain)),
  http.get('/api/v1/workers', () =>
    ok([
      {
        workerId: 'w1',
        pools: [],
        pluginTypes: [],
        capacity: 8,
        usedSlots: 6,
        draining: false,
        registeredAt: 't',
        leaseUntil: 't',
      },
    ])
  ),
  http.get('/api/v1/sessions/summaries', () =>
    ok({
      items: [
        {
          sessionId: 's1',
          name: 'Alpha',
          lastRun: {
            executionId: 'x',
            workflowId: 'wf-last',
            status: 'SUCCEEDED',
          },
        },
      ],
    })
  ),
  http.get('/api/v1/sessions/:id', ({ params }) =>
    ok({ sessionId: String(params.id), name: 'Alpha', workflowIds: ['wf-own'] })
  ),
  http.get('/api/v1/inputs', () => ok({ items: approvals })),
  http.get('/api/v1/metrics/snapshot', ({ request }) =>
    metricsFail
      ? HttpResponse.json({ detail: 'down' }, { status: 500 })
      : ok({
          timeEpochMs: now,
          values: {
            'runs.finished': 120,
            'runs.failed': 3,
            'overhead.start.p95': 12,
            'overhead.handoff.p95': 4,
            'llm.tokens{direction=input,provider=OPENAI}|rate': 2,
            'llm.tokens{direction=output,provider=OPENAI}|rate': 1,
            'yukta.mcp.heavy.refused|rate': 0.1,
            'yukta.executions.rejected{reason=queue_full}|rate': 0.05,
            'jvm.memory.used{area=heap,id=Eden}': 50e6,
            'jvm.memory.max{area=heap,id=Eden}': 100e6,
            'process.cpu.usage': 0.25,
            'jvm.threads.live': 40,
            scoped: request.url.includes('scope') ? 1 : 0,
          },
        })
  ),
  http.get('/api/v1/metrics/series', ({ request }) => {
    const names = new URL(request.url).searchParams.get('names') ?? '';
    return ok({
      range: '1h',
      series: names.startsWith('runs')
        ? {
            'runs.finished': [{ timeEpochMs: minute, value: 4 }],
            'runs.SUCCEEDED': [{ timeEpochMs: minute, value: 3 }],
          }
        : names.startsWith('overhead')
          ? {
              'overhead.start.p95': [
                { timeEpochMs: minute - 60_000, value: 6 },
                { timeEpochMs: minute, value: 12 },
              ],
              'overhead.handoff.p95': [{ timeEpochMs: minute, value: 4 }],
            }
          : names.startsWith('duration')
            ? {
                'duration.p95': [
                  { timeEpochMs: minute - 60_000, value: 1500 },
                  { timeEpochMs: minute, value: 2500 },
                ],
              }
            : {},
    });
  }),
  http.get('/api/v1/metrics/heatmap', () => ok(heat)),
  http.get('/api/v1/metrics/modules', () => ok(modules)),
  http.get('/api/v1/metrics/nodes', () => ok(nodes)),
  http.get('/api/v1/metrics/workflows', () => ok(workflows)),
  http.get('/api/v1/edition', () =>
    ok({ edition: 'PLUS', license: 'x', features: [], source: null })
  ),
  http.get('/api/v1/metrics/annotations', () => ok(marks)),
  http.get('/api/v1/metrics/runs/live', () => ok(liveRuns))
);

beforeAll(() => server.listen());
beforeEach(() => installMockEventSource());
afterEach(() => {
  window.history.pushState({}, '', '/');
  server.resetHandlers();
  limits = { ...limits, maxConcurrent: 8 };
  drain = { draining: false, running: 3, queued: 1, idle: false };
  metricsFail = false;
  heat = [];
  modules = [];
  nodes = [];
  workflows = [];
  liveRuns = [];
  marks = [];
  approvals = [];
});
afterAll(() => server.close());

describe('the Mission Control dashboard', () => {
  it('shows the command strip from the snapshot, the day band and the workers', async () => {
    heat = [
      { timeEpochMs: minute, runs: 10, failed: 1, failedRuns: ['x'] },
      { timeEpochMs: minute - 60_000, runs: 10, failed: 0, failedRuns: [] },
    ];
    renderWithProviders(<DashboardView />);

    const strip = await screen.findByTestId('command-strip');
    await waitFor(() =>
      expect(within(strip).getByText('of 8')).toBeInTheDocument()
    );
    expect(within(strip).getByText('holds 100')).toBeInTheDocument();
    expect(within(strip).getAllByText('95%').length).toBeGreaterThan(0); // 19 of 20 in 24 h
    expect(within(strip).getByText('of 120 runs')).toBeInTheDocument();
    expect(within(strip).getByText('12 ms')).toBeInTheDocument(); // run start p95
    expect(within(strip).getByText('+100%')).toBeInTheDocument(); // 6 ms to 12 ms
    expect(
      within(strip).getByText('request to plugin · hand-off 4 ms')
    ).toBeInTheDocument();
    expect(within(strip).getByText('0')).toBeInTheDocument(); // no inputs waiting
    expect(await screen.findByText('20 runs')).toBeInTheDocument();
    expect(
      await screen.findByRole('meter', { name: 'w1: 6 of 8 slots' })
    ).toBeInTheDocument();
  });

  it('draws the throughput and engine overhead charts from the series', async () => {
    renderWithProviders(<DashboardView />);

    expect(await screen.findByTestId('runs-chart')).toHaveTextContent(
      'runs.finished,runs.SUCCEEDED'
    );
    expect(await screen.findByTestId('overhead-chart')).toHaveTextContent(
      'overhead.handoff.p95'
    );
  });

  it('marks control commands on the throughput axis', async () => {
    marks = [
      {
        timeEpochMs: now - 60_000,
        executionId: 'e',
        sessionId: 's1',
        workflowId: 'wf',
        command: 'PauseWorkflowCommand',
        actor: 'guard',
        applied: true,
        reason: null,
      },
    ];
    renderWithProviders(<DashboardView />);

    expect(
      await screen.findByRole('button', {
        name: 'PauseWorkflowCommand by guard',
      })
    ).toBeInTheDocument();
  });

  it('has an empty state for every panel without data', async () => {
    renderWithProviders(<DashboardView />);

    expect(await screen.findByText('No run is going')).toBeInTheDocument();
    expect(await screen.findByText('0 runs')).toBeInTheDocument();
    // the slowest nodes and the plugins each say so in one line
    expect(
      await screen.findAllByText('No nodes finished in this range')
    ).toHaveLength(2);
  });

  it('shows an error with a retry where a panel cannot load', async () => {
    metricsFail = true;
    renderWithProviders(<DashboardView />);

    const alerts = await screen.findAllByRole('alert');
    expect(alerts.length).toBeGreaterThan(0);
    expect(
      screen.getAllByRole('button', { name: 'Retry' }).length
    ).toBeGreaterThan(0);
  });

  it('ranks plugins by executions with their failures, and names the slowest nodes', async () => {
    modules = [
      { module: 'echo', executions: 10, failures: 5, avgMs: 250 },
      { module: 'http', executions: 2, failures: 0, avgMs: 2500 },
    ];
    nodes = [
      {
        sessionId: 's1',
        workflowId: 'wf-a',
        nodeId: 'build',
        module: 'PROCESS_EXECUTOR',
        runs: 3,
        failures: 0,
        p50Ms: 90_000,
        p95Ms: 400_000,
        lastExecutionId: 'r9',
      },
    ];
    renderWithProviders(<DashboardView />);

    const build = await screen.findByRole('link', { name: 'build' });
    expect(build).toHaveAttribute(
      'href',
      '/sessions/s1/workflow/wf-a?exec=r9&node=build'
    );
    expect(await screen.findByText('6 m 40 s')).toBeInTheDocument(); // p95 of that node
    const echo = (await screen.findByText('echo')).closest('tr');
    expect(echo).toHaveTextContent('10');
    expect(echo).toHaveTextContent('5');
    expect(screen.queryByText('2.5 s')).toBeNull(); // no mean per plugin type
  });

  it('lists live runs and flags the slow one, with no run buttons', async () => {
    liveRuns = [
      {
        executionId: 'run-slow',
        sessionId: 's1',
        workflowId: 'wf-a',
        startedAtEpochMs: now - 90_000,
        elapsedMs: 90_000,
        nodesDone: 1,
        nodesSeen: 4,
        p95Ms: 30_000,
        paused: false,
        currentNodes: ['build'],
      },
      {
        executionId: 'run-fine',
        sessionId: 's1',
        workflowId: 'wf-b',
        startedAtEpochMs: now - 1000,
        elapsedMs: 1000,
        nodesDone: 2,
        nodesSeen: 2,
        p95Ms: null,
        paused: false,
        currentNodes: [] as string[],
      },
    ];
    renderWithProviders(<DashboardView />);

    const slow = (await screen.findByText('wf-a')).closest('li');
    expect(slow).toHaveAttribute('data-slow', 'true');
    expect(slow).toHaveTextContent('(slow)');
    expect(screen.getByText('wf-b').closest('li')).toHaveAttribute(
      'data-slow',
      'false'
    );
    expect(screen.getByText('build')).toBeInTheDocument(); // the node running now
    expect(
      screen.getByRole('meter', { name: 'wf-a: 1 of 4 nodes done' })
    ).toBeInTheDocument();

    expect(screen.queryByRole('button', { name: /run run-slow/ })).toBeNull();
  });

  it('shows only the live runs of the chosen scope', async () => {
    const run = (
      executionId: string,
      sessionId: string,
      workflowId: string
    ) => ({
      executionId,
      sessionId,
      workflowId,
      startedAtEpochMs: now,
      elapsedMs: 1000,
      nodesDone: 0,
      nodesSeen: 1,
      p95Ms: null,
      paused: false,
      currentNodes: [] as string[],
    });
    liveRuns = [run('r1', 's1', 'wf-a'), run('r2', 's2', 'wf-b')];
    window.history.pushState({}, '', '/?scope=session:s1');
    renderWithProviders(<DashboardView />);

    expect(await screen.findByText('wf-a')).toBeInTheDocument();
    expect(screen.queryByText('wf-b')).toBeNull();
  });

  it('shows no limit knob, drain switch or run buttons, to anyone', async () => {
    liveRuns = [
      {
        executionId: 'r1',
        sessionId: 's1',
        workflowId: 'wf-a',
        startedAtEpochMs: now,
        elapsedMs: 1000,
        nodesDone: 0,
        nodesSeen: 1,
        p95Ms: null,
        paused: false,
        currentNodes: [] as string[],
      },
    ];
    renderWithProviders(<DashboardView />);

    await screen.findByText('wf-a');
    expect(screen.queryByRole('switch')).toBeNull();
    expect(screen.queryByRole('slider')).toBeNull();
    expect(
      screen.queryByRole('button', { name: /Edit limits|stop|pause/ })
    ).toBeNull();
    expect(
      screen.getByRole('link', { name: 'Change limits in Configuration' })
    ).toHaveAttribute('href', '/config?tab=capacity');
  });

  it('lists the refused starts per minute and keeps scope, range and live in the URL', async () => {
    window.history.pushState({}, '', '/?scope=session:s1&range=6h&live=0');
    renderWithProviders(<DashboardView />);

    expect(await screen.findByText('queue_full: 3.0/min')).toBeInTheDocument();
    await waitFor(() =>
      expect(screen.getByRole('combobox', { name: 'Scope' })).toHaveTextContent(
        'Session Alpha'
      )
    );
    expect(screen.getByRole('button', { name: '6h' })).toHaveAttribute(
      'aria-pressed',
      'true'
    );
    expect(screen.getByRole('button', { name: 'Paused' })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('combobox', { name: 'Scope' }));
    expect(
      await screen.findByRole('option', { name: 'Session Alpha' })
    ).toBeInTheDocument();
  });
  it('counts the approvals waiting in the chosen scope', async () => {
    const wait = (sessionId: string, workflowId: string, nodeId: string) => ({
      sessionId,
      workflowId,
      nodeId,
      executionId: 'e',
      name: 'approve',
      since: 't',
    });
    approvals = [wait('s1', 'wf-a', 'n1'), wait('s2', 'wf-b', 'n2')];
    window.history.pushState({}, '', '/?scope=session:s1');
    renderWithProviders(<DashboardView />);

    expect(
      await screen.findByRole('link', { name: /Inputs waiting: 1\./ })
    ).toBeInTheDocument();
  });

  it('lists sessions and workflows in the scope filter and keeps the choice in the URL', async () => {
    window.history.pushState({}, '', '/?scope=session:s1');
    renderWithProviders(<DashboardView />);
    const user = userEvent.setup();

    // the chosen session's workflows and each session's last run
    await user.click(await screen.findByRole('combobox', { name: 'Scope' }));
    await screen.findByRole('option', { name: 'Workflow wf-own' });
    expect(
      screen.getByRole('option', { name: 'Workflow wf-last' })
    ).toBeInTheDocument();
    await user.keyboard('{Escape}');
    await choose(
      user,
      screen.getByRole('combobox', { name: 'Scope' }),
      'workflow:wf-own'
    );
    await waitFor(() =>
      expect(window.location.search).toContain('scope=workflow%3Awf-own')
    );
  });

  it('links a paused live run to its run view and offers no resume button', async () => {
    liveRuns = [
      {
        executionId: 'r1',
        sessionId: 's1',
        workflowId: 'wf-a',
        startedAtEpochMs: now,
        elapsedMs: 1000,
        nodesDone: 0,
        nodesSeen: 1,
        p95Ms: null,
        paused: true,
        currentNodes: [] as string[],
      },
    ];
    renderWithProviders(<DashboardView />);

    expect(await screen.findByRole('link', { name: 'wf-a' })).toHaveAttribute(
      'href',
      '/sessions/s1/workflow/wf-a?exec=r1'
    );
    expect(screen.getByText(/paused/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /resume/ })).toBeNull();
  });

  it('opens the audit for a marked command that names no run', async () => {
    marks = [
      {
        timeEpochMs: now - 60_000,
        executionId: '',
        sessionId: null,
        workflowId: null,
        command: 'SetLimitsCommand',
        actor: 'ops',
        applied: false,
        reason: 'forbidden',
      },
    ];
    renderWithProviders(<DashboardView />);
    const user = userEvent.setup();

    await user.click(
      await screen.findByRole('button', {
        name: 'SetLimitsCommand by ops (refused: forbidden)',
      })
    );
    await waitFor(() => expect(window.location.search).toBe('?tab=audit'));
    expect(window.location.pathname).toBe('/control');
  });

  it('lists how long each workflow takes and opens one, node by node', async () => {
    workflows = [
      { workflowId: 'wf-slow', runs: 4, failures: 1, p50Ms: 1000, p95Ms: 2500 },
      { workflowId: 'wf-quick', runs: 9, failures: 0, p50Ms: 0, p95Ms: 0 },
    ];
    nodes = [
      {
        sessionId: 's1',
        workflowId: 'wf-slow',
        nodeId: 'build',
        module: 'echo',
        runs: 4,
        failures: 1,
        p50Ms: 900,
        p95Ms: 2400,
        lastExecutionId: 'e9',
      },
    ];
    renderWithProviders(<DashboardView />);
    const user = userEvent.setup();

    await user.click(await screen.findByRole('button', { name: 'wf-slow' }));

    const drawer = await screen.findByRole('dialog', { name: 'wf-slow' });
    expect(await within(drawer).findByTestId('series-chart')).toHaveTextContent(
      'Run time, p95:2'
    );
    expect(
      await within(drawer).findByRole('link', { name: 'build' })
    ).toHaveAttribute(
      'href',
      '/sessions/s1/workflow/wf-slow?exec=e9&node=build'
    );
    await user.click(
      within(drawer).getByRole('button', {
        name: 'Focus the dashboard on this workflow',
      })
    );
    await waitFor(() =>
      expect(window.location.search).toContain('scope=workflow%3Awf-slow')
    );
    expect(screen.queryByRole('dialog', { name: 'wf-slow' })).toBeNull();
  });
});
