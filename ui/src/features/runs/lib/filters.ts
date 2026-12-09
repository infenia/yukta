// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

/** Time ranges offered as presets; `custom` uses `since` and `until` as typed. */
export const RANGES = ['1h', '24h', '7d', 'custom'] as const;
export type Range = (typeof RANGES)[number] | '';

const RANGE_MS: Record<string, number> = {
  '1h': 3_600_000,
  '24h': 86_400_000,
  '7d': 604_800_000,
};

/** Statuses a run can end in or be in; the server refuses any other name. */
export const RUN_STATUSES = [
  'RUNNING',
  'QUEUED',
  'SUCCEEDED',
  'FAILED',
  'TIMED_OUT',
  'CANCELLED',
  'ABORTED',
] as const;

/** What narrows the run list; every field lives in the URL so a view can be shared. */
export interface RunFilters {
  session: string;
  workflow: string;
  status: string;
  text: string;
  range: Range;
  since: string;
  until: string;
}

const FIELDS = [
  'session',
  'workflow',
  'status',
  'text',
  'since',
  'until',
] as const;

/** The statuses chosen: `status` holds them comma-separated in the URL. */
export const statusList = (status: string): string[] =>
  status ? status.split(',').filter(Boolean) : [];

export function parseFilters(params: URLSearchParams): RunFilters {
  const range = params.get('range') ?? '';
  return {
    session: params.get('session') ?? '',
    workflow: params.get('workflow') ?? '',
    // an old link may name a status the server no longer knows
    status: statusList(params.get('status') ?? '')
      .filter((s) => (RUN_STATUSES as readonly string[]).includes(s))
      .join(','),
    text: params.get('text') ?? '',
    range: (RANGES as readonly string[]).includes(range)
      ? (range as Range)
      : '',
    since: params.get('since') ?? '',
    until: params.get('until') ?? '',
  };
}

/** The URL for these filters: empty fields are left out. */
export function toParams(filters: RunFilters): URLSearchParams {
  const params = new URLSearchParams();
  for (const key of FIELDS) {
    if (filters[key]) params.set(key, filters[key]);
  }
  if (filters.range) params.set('range', filters.range);
  return params;
}

/** The `since`/`until` bounds to send: a preset counts back from `now`, custom uses the typed ones. */
export function timeBounds(
  filters: RunFilters,
  now: number
): { since?: string; until?: string } {
  if (filters.range === 'custom') {
    return {
      ...(filters.since && { since: toInstant(filters.since) }),
      ...(filters.until && { until: toInstant(filters.until) }),
    };
  }
  const ms = RANGE_MS[filters.range];
  return ms ? { since: new Date(now - ms).toISOString() } : {};
}

/** A typed local date-time (`datetime-local`) as the UTC instant the server compares. */
function toInstant(local: string): string {
  const date = new Date(local);
  return Number.isNaN(date.getTime()) ? local : date.toISOString();
}
