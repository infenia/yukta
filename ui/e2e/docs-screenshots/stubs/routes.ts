// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

/*
 * page.route() stubs for the documentation shots. A shot lists the installers it needs; `base`
 * runs first for every shot and answers every endpoint a page asks on load with an empty
 * success, so a missing stub shows an empty panel instead of an error banner. Calls that match
 * nothing are collected (see `unmocked`) and reported by the runner with the shot's name.
 */
import type { Page, Route } from '@playwright/test';
import {
  ANNOTATIONS,
  ASSIGNMENTS,
  DECISIONS,
  EDITION,
  EXECUTIONS,
  GRAPH,
  HEATMAP,
  LIMITS,
  LIVE_RUNS,
  LOGS,
  METRIC_VALUES,
  MODULES,
  NOW,
  PENDING_INPUT,
  PLUGINS,
  PROGRESS,
  RULES_VIEW,
  SESSIONS,
  SESSION_DRAFT,
  SESSION_ID,
  SUPERVISORS,
  SUPERVISOR_TYPES,
  WORKERS,
  supervisorTypeDetails,
} from './data';

export type Stub = (page: Page) => Promise<void>;

/** The ApiResponse envelope the UI's fetch wrapper unwraps. */
export const ok = (data: unknown, status = 200) => ({
  status,
  contentType: 'application/json',
  body: JSON.stringify({
    timestamp: NOW.toISOString(),
    status,
    ...(status < 400 ? { message: 'OK' } : { detail: 'Not available' }),
    data,
  }),
});

const sse = (frames: unknown[]) => ({
  status: 200,
  contentType: 'text/event-stream',
  body: frames.map((f) => `data: ${JSON.stringify(f)}\n\n`).join(''),
});

/** GET answers `data`; any other method falls through to the next route. */
const get = (page: Page, pattern: RegExp, data: unknown, status = 200) =>
  page.route(pattern, (route: Route) =>
    route.request().method() === 'GET'
      ? route.fulfill(ok(data, status))
      : route.fallback()
  );

const lastSegment = (route: Route) =>
  decodeURIComponent(
    new URL(route.request().url()).pathname.split('/').pop() ?? ''
  );

/** Calls no stub answered, per page; read by the runner. */
export const unmocked = new WeakMap<Page, string[]>();

export const base: Stub = async (page) => {
  const missed: string[] = [];
  unmocked.set(page, missed);
  // Registered first, so every later (more specific) route wins over it.
  await page.route(/^https?:\/\/[^/]+\/api\//, (route) => {
    missed.push(
      `${route.request().method()} ${new URL(route.request().url()).pathname}`
    );
    return route.fulfill({ status: 501, body: 'not stubbed' });
  });
  const empty = (pattern: RegExp, data: unknown = []) =>
    get(page, pattern, data);
  // 404 is what a server without the endpoint answers; the UI is written for it
  await get(page, /\/api\/v1\/(edition|me)$/, null, 404);
  await empty(/\/api\/v1\/plugins$/);
  await empty(/\/api\/v1\/inputs(\?|$)/, { items: [] });
  await empty(/\/api\/v1\/workers$/);
  await empty(/\/api\/v1\/supervisors$/);
  await empty(/\/api\/v1\/supervisors\/assignments(\?|$)/);
  await empty(/\/api\/v1\/supervisors\/decisions(\?|$)/, { items: [] });
  await empty(/\/api\/v1\/supervisors\/[^/]+\/assignments$/);
  await empty(/\/api\/v1\/supervisors\/status$/);
  await empty(/\/api\/v1\/supervisor-engines$/);
  await empty(/\/api\/v1\/supervision(\?|$)/, {});
  await empty(/\/api\/v1\/supervision\/ownership(\?|$)/, {
    sessionId: SESSION_ID,
    workflowId: 'release',
    defaultSupervisor: true,
    run: 'default',
    nodes: {},
  });
  await empty(/\/api\/v1\/supervision\/summary$/, {
    unowned: 0,
    unownedWorkflows: [],
  });
  await empty(/\/api\/v1\/control\/heartbeats/);
  await empty(/\/api\/v1\/control\/audit/, { items: [] });
  await empty(/\/api\/v1\/sessions\/[^/]+\/inputs(\?|$)/, { items: [] });
  await empty(/\/api\/v1\/sessions\/[^/]+\/workflows\/[^/]+\/versions/);
  await empty(
    /\/api\/v1\/metrics\/(heatmap|modules|nodes|annotations|runs\/live)(\?|$)/
  );
  // The inbox in the header: no notifications, default preferences.
  await empty(/\/api\/v1\/notifications(\?|$)/, { items: [] });
  await empty(/\/api\/v1\/notifications\/preferences$/, {
    levels: {},
    mutedSessions: [],
  });
  // The editor validates its draft on load; the docs draft is valid.
  await page.route(/\/api\/v1\/sessions\/validate$/, (route) =>
    route.request().method() === 'POST'
      ? route.fulfill(ok({ valid: true, message: null, outputPorts: {} }))
      : route.fallback()
  );
  await empty(/\/api\/v1\/metrics\/snapshot(\?|$)/, {
    time: NOW.getTime(),
    values: {},
  });
  await empty(/\/api\/v1\/metrics\/series(\?|$)/, { range: '1h', series: {} });
  await empty(/\/api\/v1\/plugins\/[^/]+\/usage$/);
  await empty(/\/api\/v1\/executions(\?|$)/, { items: [], total: 0 });
  await empty(/\/api\/v1\/executions\/counts$/, {
    running: 0,
    queued: 0,
    failed: 0,
  });
  await empty(/\/api\/v1\/admin\/drain$/, {
    draining: false,
    running: 0,
    queued: 0,
    idle: true,
  });
  await empty(/\/api\/v1\/scheduler\/limits/, {
    ...LIMITS,
    running: 0,
    queued: 0,
  });
  for (const stream of [
    /\/api\/v1\/metrics\/stream/,
    /\/api\/v1\/events\/stream/,
    /\/api\/v1\/notifications\/stream/,
    /\/api\/v1\/executions\/[^/]+\/conversations\/stream/,
  ]) {
    await page.route(stream, (route) =>
      route.fulfill({ status: 200, contentType: 'text/event-stream', body: '' })
    );
  }
};

export const sessions: Stub = async (page) => {
  await page.route('**/api/v1/sessions/summaries*', (route) =>
    route.fulfill(ok({ items: SESSIONS }))
  );
};

/** The release run: graph, progress, executions, logs and the session around it. */
export const releaseRun: Stub = async (page) => {
  await get(page, /\/api\/v1\/sessions\/[^/]+$/, {
    sessionId: SESSION_ID,
    name: 'Release pipeline',
    description: 'Build, check, approve and deploy a tagged release',
    initiator: 'github-actions',
    tags: ['production', 'release'],
    projectPath: 'acme/storefront',
    workflowIds: ['release', 'rollback'],
  });
  await get(
    page,
    /\/api\/v1\/sessions\/[^/]+\/workflows\/[^/]+\/graph$/,
    GRAPH
  );
  await get(page, /\/api\/v1\/sessions\/[^/]+\/workflows\/[^/]+\/executions$/, {
    items: EXECUTIONS,
  });
  await get(page, /\/api\/v1\/sessions\/[^/]+\/workflows\/[^/]+$/, {
    workflowId: GRAPH.workflowId,
    nodes: SESSION_DRAFT.workflows['release'].nodes,
  });
  await page.route('**/api/v1/executions/*/status/stream*', (route) =>
    route.fulfill(sse([PROGRESS]))
  );
  await page.route(/\/api\/v1\/executions\/[^/]+$/, (route) =>
    route.fulfill(ok(PROGRESS))
  );
  await page.route('**/api/v1/executions/*/logs/entries?sessionId=*', (route) =>
    route.fulfill(sse(LOGS))
  );
};

/** The open approval request (the Inputs panel and the control tile). */
export const pendingInput: Stub = async (page) => {
  await page.route(/\/api\/v1\/sessions\/[^/]+\/inputs(\?|$)/, (route) =>
    route.fulfill(
      ok(
        new URL(route.request().url()).searchParams
          .get('state')
          ?.includes('OPEN')
          ? { items: [PENDING_INPUT] }
          : { items: [] }
      )
    )
  );
  await get(page, /\/api\/v1\/inputs(\?|$)/, { items: [PENDING_INPUT] });
};

export const plugins: Stub = async (page) => {
  await get(
    page,
    /\/api\/v1\/plugins$/,
    PLUGINS.map(({ type, category }) => ({ type, category }))
  );
  await page.route(/\/api\/v1\/plugins\/[^/]+$/, (route) =>
    route.fulfill(ok(PLUGINS.find((p) => p.type === lastSegment(route))))
  );
};

/** The editor loads the session config, validates on save (not used) and lists plugins. */
export const editor: Stub = async (page) => {
  await plugins(page);
  await get(page, /\/api\/v1\/sessions\/[^/]+\/config$/, SESSION_DRAFT);
};

export const supervisors: Stub = async (page) => {
  await get(page, /\/api\/v1\/supervisors$/, SUPERVISORS);
  await get(page, /\/api\/v1\/supervisors\/assignments(\?|$)/, ASSIGNMENTS);
  await page.route(/\/api\/v1\/supervisors\/([^/]+)\/assignments$/, (route) => {
    const id = route.request().url().split('/').slice(-2)[0];
    return route.fulfill(ok(ASSIGNMENTS.filter((a) => a.supervisorId === id)));
  });
  await get(page, /\/api\/v1\/supervisors\/decisions(\?|$)/, {
    items: DECISIONS,
  });
  await get(page, /\/api\/v1\/supervisors\/[^/]+\/versions$/, []);
  await get(page, /\/api\/v1\/supervisors\/[^/]+\/credential(\?|$)/, null, 404);
  await get(page, /\/api\/v1\/supervisors\/[^/]+\/engine\/rules$/, RULES_VIEW);
  await get(page, /\/api\/v1\/supervisor-engines$/, SUPERVISOR_TYPES);
  await page.route(/\/api\/v1\/supervisor-engines\/[^/?]+$/, (route) => {
    const type = SUPERVISOR_TYPES.find((t) => t.type === lastSegment(route));
    return route.fulfill(ok(type ? supervisorTypeDetails(type) : null));
  });
  await get(page, /\/api\/v1\/supervisor-engines\/[^/]+\/(usage|presets)$/, []);
};

export const control: Stub = async (page) => {
  await get(page, /\/api\/v1\/edition$/, EDITION);
  await supervisors(page);
  await get(
    page,
    /\/api\/v1\/supervisors\/status$/,
    SUPERVISORS.map(({ id }) => ({ id, kind: 'SUPERVISOR' }))
  );
  await get(page, /\/api\/v1\/supervision\/summary$/, {
    unowned: 0,
    unownedWorkflows: [],
  });
  await get(page, /\/api\/v1\/workers$/, WORKERS);
  await get(page, /\/api\/v1\/scheduler\/limits/, LIMITS);
  await get(page, /\/api\/v1\/metrics\/heatmap/, HEATMAP);
  await get(page, /\/api\/v1\/metrics\/modules/, MODULES);
  await get(page, /\/api\/v1\/metrics\/annotations/, ANNOTATIONS);
  await get(page, /\/api\/v1\/metrics\/runs\/live/, LIVE_RUNS);
  await get(page, /\/api\/v1\/sessions\/summaries/, SESSIONS);
  const now = NOW.getTime();
  await get(page, /\/api\/v1\/metrics\/snapshot(\?|$)/, {
    timeEpochMs: now,
    values: METRIC_VALUES,
  });
  await get(page, /\/api\/v1\/metrics\/catalog$/, {
    series: Object.keys(METRIC_VALUES).sort(),
  });
  await page.route(/\/api\/v1\/metrics\/series(\?|$)/, (route) => {
    const url = new URL(route.request().url());
    const names = (url.searchParams.get('names') ?? '').split(',');
    const series = Object.fromEntries(
      Object.entries(METRIC_VALUES)
        .filter(([key]) => names.some((name) => key.startsWith(name)))
        .map(([key, value]) => [
          key,
          Array.from({ length: 24 }, (_, i) => ({
            timeEpochMs: now - (23 - i) * 150_000,
            // a believable wobble around the value, deterministic
            value:
              value * (0.55 + 0.45 * ((i + 1) / 24) + 0.12 * Math.sin(i * 1.7)),
          })),
        ])
    );
    return route.fulfill(ok({ range: url.searchParams.get('range'), series }));
  });
};
