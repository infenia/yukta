// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { useQuery } from '@tanstack/react-query';
import { LIVE_LIST } from '@/lib/queryClient';
import { useState } from 'react';
import { Link, useNavigate, useSearchParams } from 'react-router';
import { cn } from '@/lib/utils';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { DateTimePicker } from '@/components/ui/date-time-picker';
import { MultiSelect, Select } from '@/components/ui/select';
import {
  Table,
  TableBody,
  TableCell,
  TableFrame,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table';
import { PageHeader } from '@/components/layout/PageHeader';
import { StateMessage } from '@/components/common/StateMessage';
import { useSessionSummaries } from '@/features/sessions/hooks/useSessionSummaries';
import { useSessionWorkflows } from '@/features/sessions/hooks/useSessionWorkflows';
import { RecoverButton } from '@/features/workflow/components/RecoverButton';
import { ControlEventsProvider } from '@/features/control/context/ControlEvents';
import { useControlEvents } from '@/features/control/context/ControlEventsContext';
import { runPath } from '../lib/runPath';
import { StatusPill } from '@/features/workflow/components/StatusPill';
import {
  isAbortedExecStatus,
  toStatusDisplay,
} from '@/features/workflow/lib/statusMapper';
import {
  formatDateTime,
  formatDuration,
} from '@/features/workflow/lib/timeFormat';
import {
  getRunCounts,
  searchRunPage,
  type RunCounts,
} from '../api/searchExecutions';
import {
  RUN_STATUSES,
  parseFilters,
  statusList,
  toParams,
  type Range,
  type RunFilters,
} from '../lib/filters';
import { Tip } from '@/components/ui/tooltip';
import {
  copyIcon,
  copyTone,
  useCopyCommand,
} from '@/features/workflow/hooks/useCopyCommand';

/** Copies a run's full id; the icon turns green for a moment. */
function CopyRunId({ executionId }: { executionId: string }) {
  const { status, copy } = useCopyCommand();
  return (
    <button
      type="button"
      aria-label={`Copy run id ${executionId}`}
      onClick={() => copy(executionId)}
      className={cn(
        'material-symbols-outlined ml-1 rounded align-middle text-sm transition-colors',
        status ? copyTone(status) : 'text-on-surface-variant'
      )}
    >
      {copyIcon(status)}
    </button>
  );
}

/** Runs per page offered. */
const PAGE_SIZES = [25, 50, 100];

const RANGE_LABELS: [Range, string][] = [
  ['', 'Any time'],
  ['1h', 'Last hour'],
  ['24h', 'Last 24 hours'],
  ['7d', 'Last 7 days'],
  ['custom', 'Custom…'],
];

/** How the footer names the time range of the runs it counts. */
const RANGE_PHRASE: Record<Range, string> = {
  '': '',
  '1h': ' in the last hour',
  '24h': ' in the last 24 hours',
  '7d': ' in the last 7 days',
  custom: ' in this time range',
};

/** Runs of every session, newest first, narrowed by filters that live in the URL. */
/** Phones: each run stacks into a card of labelled values (the label comes from data-label). */
const STACKED_CELL =
  'px-4 max-sm:flex max-sm:items-center max-sm:gap-3 max-sm:py-0.5 max-sm:whitespace-normal max-sm:before:w-20 max-sm:before:shrink-0 max-sm:before:text-body-sm max-sm:before:text-muted-foreground max-sm:before:content-[attr(data-label)]';

/** The Runs page, kept up to date by the event stream. */
export function RunsPage() {
  return (
    <ControlEventsProvider>
      <Runs />
    </ControlEventsProvider>
  );
}

function Runs() {
  const { connected } = useControlEvents();
  const navigate = useNavigate();
  const [params, setParams] = useSearchParams();
  const filters = parseFilters(params);
  // the cursor of every page after the first, up to the one shown
  const [cursors, setCursors] = useState<string[]>([]);
  const page = cursors.length;
  const cursor: string | undefined = cursors[page - 1];
  const [pageSize, setPageSize] = useState(PAGE_SIZES[0]);
  const sessions = useSessionSummaries();
  const sessionNames = new Map(
    sessions.data?.map((session) => [session.sessionId, session.name])
  );
  const runs = useQuery({
    queryKey: ['runs', filters, cursor, pageSize],
    queryFn: ({ signal }) => searchRunPage(filters, cursor, pageSize, signal),
    placeholderData: (previous) => previous,
    ...LIVE_LIST,
  });
  const workflows = useSessionWorkflows(filters.session);
  const counts = useQuery({
    queryKey: ['runs', 'counts'],
    queryFn: getRunCounts,
    ...LIVE_LIST,
  });
  // Each chip is a filter: the same status (and, for failures, the last 24 hours)
  const chips: [keyof RunCounts, string, Partial<RunFilters>][] = [
    ['running', 'running', { status: 'RUNNING', range: '' }],
    ['queued', 'queued', { status: 'QUEUED', range: '' }],
    ['failed', 'failed in 24 h', { status: 'FAILURE', range: '24h' }],
  ];

  const set = (change: Partial<RunFilters>) => {
    setParams(toParams({ ...filters, ...change }), { replace: true });
    setCursors([]);
  };

  const total = runs.data?.total ?? 0;
  const next = runs.data?.nextCursor;
  const first = total === 0 ? 0 : page * pageSize + 1;
  const last = page * pageSize + (runs.data?.items.length ?? 0);

  return (
    <div className="flex flex-1 flex-col gap-4 px-4 py-6 sm:px-6">
      <PageHeader
        backdrop
        title="Runs"
        description="Runs of every session, newest first."
      />
      {counts.data && (
        <div
          role="group"
          aria-label="Run counts"
          className="flex flex-wrap gap-2"
        >
          {chips.map(([key, label, change]) => {
            const active =
              filters.status === change.status &&
              filters.range === change.range;
            return (
              <button
                key={key}
                type="button"
                aria-pressed={active}
                onClick={() => set(active ? { status: '', range: '' } : change)}
                className={cn(
                  'text-label-md inline-flex h-8 items-center gap-1.5 rounded-full border px-3',
                  active
                    ? 'bg-accent text-accent-foreground border-transparent'
                    : 'border-border text-on-surface hover:bg-muted'
                )}
              >
                <span className="font-semibold tabular-nums">
                  {counts.data[key]}
                </span>{' '}
                {label}
              </button>
            );
          })}
        </div>
      )}
      <div className="flex flex-wrap items-center gap-2">
        <Select
          searchable
          ariaLabel="Session"
          value={filters.session}
          onValueChange={(session) => set({ session, workflow: '' })}
          options={[
            { value: '', label: 'All sessions' },
            ...(sessions.data ?? []).map((session) => ({
              value: session.sessionId,
              label: session.name || session.sessionId,
            })),
          ]}
          className="w-48"
        />
        <Select
          searchable
          ariaLabel="Workflow"
          value={filters.workflow}
          disabled={!filters.session}
          onValueChange={(workflow) => set({ workflow })}
          options={[
            { value: '', label: 'All workflows' },
            ...(workflows.data ?? []).map((workflow) => ({
              value: workflow.workflowId,
              label: workflow.workflowId,
            })),
          ]}
          className="w-48"
        />
        <MultiSelect
          ariaLabel="Status"
          values={statusList(filters.status)}
          onValuesChange={(statuses) => set({ status: statuses.join(',') })}
          placeholder="Any status"
          options={RUN_STATUSES.map((status) => ({
            value: status,
            // FAILURE and ERROR both read "Failed"; the filter still tells them apart
            label:
              status === 'ERROR'
                ? 'Failed (error)'
                : toStatusDisplay(status).label,
          }))}
          className="w-48"
        />
        <Input
          aria-label="Search runs"
          placeholder="Search run, workflow or session…"
          value={filters.text}
          onChange={(event) => set({ text: event.target.value.trim() })}
          className="w-64"
        />
        <Select
          ariaLabel="Time range"
          value={filters.range}
          onValueChange={(range) => set({ range: range as Range })}
          options={RANGE_LABELS.map(([value, label]) => ({ value, label }))}
          className="w-44"
        />
        {filters.range === 'custom' && (
          <>
            <DateTimePicker
              ariaLabel="Since"
              placeholder="Since…"
              value={filters.since}
              onValueChange={(since) => set({ since })}
              className="w-60"
            />
            <DateTimePicker
              ariaLabel="Until"
              placeholder="Until…"
              value={filters.until}
              onValueChange={(until) => set({ until })}
              className="w-60"
            />
          </>
        )}
      </div>

      {runs.error ? (
        <StateMessage
          tone="error"
          title="Failed to load runs"
          onRetry={() => void runs.refetch()}
        />
      ) : runs.isPending ? (
        <StateMessage tone="loading" title="Loading…" />
      ) : runs.data.items.length === 0 ? (
        <StateMessage title="No runs found.">
          Change the filters, or run a workflow.
        </StateMessage>
      ) : (
        <>
          <TableFrame>
            <Table className="max-sm:block [&_tbody]:max-sm:block">
              <TableHeader className="max-sm:hidden">
                <TableRow>
                  <TableHead className="px-4">Status</TableHead>
                  <TableHead className="px-4">Run</TableHead>
                  <TableHead className="px-4">Session / workflow</TableHead>
                  <TableHead className="px-4">Progress</TableHead>
                  <TableHead className="px-4">Started</TableHead>
                  <TableHead className="px-4">Duration</TableHead>
                  <TableHead className="px-4">Initiator</TableHead>
                  <TableHead className="px-4">
                    <span className="sr-only">Actions</span>
                  </TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {runs.data.items.map((run) => (
                  <TableRow
                    key={run.executionId}
                    tabIndex={0}
                    onClick={(event) => {
                      // the run link, copy and recover buttons handle their own clicks
                      if ((event.target as Element).closest('a, button'))
                        return;
                      void navigate(
                        runPath(run.sessionId, run.workflowId, run.executionId)
                      );
                    }}
                    onKeyDown={(event) => {
                      if (event.target !== event.currentTarget) return;
                      if (event.key === 'Enter' || event.key === ' ') {
                        event.preventDefault();
                        void navigate(
                          runPath(
                            run.sessionId,
                            run.workflowId,
                            run.executionId
                          )
                        );
                      }
                    }}
                    className="cursor-pointer focus-visible:-outline-offset-2 max-sm:flex max-sm:flex-col max-sm:gap-1 max-sm:py-3"
                  >
                    <TableCell data-label="Status" className={STACKED_CELL}>
                      <StatusPill status={run.status} iconOnly />
                    </TableCell>
                    <TableCell
                      data-label="Run"
                      className={cn(STACKED_CELL, 'text-code-sm py-3')}
                    >
                      <Tip label={run.executionId}>
                        <Link
                          className="text-primary"
                          to={runPath(
                            run.sessionId,
                            run.workflowId,
                            run.executionId
                          )}
                        >
                          {run.executionId.slice(0, 8)}
                        </Link>
                      </Tip>
                      <CopyRunId executionId={run.executionId} />
                    </TableCell>
                    <TableCell
                      data-label="Session / workflow"
                      className={STACKED_CELL}
                    >
                      {sessionNames.get(run.sessionId) || run.sessionId}
                      <span className="text-on-surface-variant"> / </span>
                      <span className="text-code-sm">{run.workflowId}</span>
                    </TableCell>
                    <TableCell
                      data-label="Progress"
                      className={cn(STACKED_CELL, 'text-code-sm')}
                    >
                      {run.nodes ? (
                        <>
                          <span
                            role="progressbar"
                            aria-label={`Progress of run ${run.executionId.slice(0, 8)}`}
                            aria-valuemin={0}
                            aria-valuemax={run.nodes.total}
                            aria-valuenow={run.nodes.done}
                            className="bg-muted mr-2 inline-block h-1 w-16 overflow-hidden rounded-full align-middle"
                          >
                            <span
                              className={cn(
                                'block h-full rounded-full',
                                run.nodes.failed ? 'bg-error' : 'bg-primary'
                              )}
                              style={{
                                width: `${
                                  run.nodes.total > 0
                                    ? Math.min(
                                        100,
                                        (run.nodes.done / run.nodes.total) * 100
                                      )
                                    : 0
                                }%`,
                              }}
                            />
                          </span>
                          {run.nodes.done}/{run.nodes.total}
                          {run.nodes.failed && (
                            <span className="text-error ml-2">
                              failed at {run.nodes.failed}
                            </span>
                          )}
                        </>
                      ) : (
                        <span className="text-muted-foreground">—</span>
                      )}
                    </TableCell>
                    <TableCell
                      data-label="Started"
                      className={cn(STACKED_CELL, 'text-code-sm')}
                    >
                      {formatDateTime(run.startTime)}
                    </TableCell>
                    <TableCell
                      data-label="Duration"
                      className={cn(STACKED_CELL, 'text-code-sm')}
                    >
                      {formatDuration(run.startTime, run.endTime)}
                    </TableCell>
                    <TableCell
                      data-label="Initiator"
                      className={cn(STACKED_CELL, 'text-code-sm')}
                    >
                      {run.initiator || (
                        <span className="text-muted-foreground">—</span>
                      )}
                    </TableCell>
                    <TableCell className="px-4 max-sm:empty:hidden">
                      {isAbortedExecStatus(run.status) && (
                        <RecoverButton
                          size="sm"
                          sessionId={run.sessionId}
                          workflowId={run.workflowId}
                          executionId={run.executionId}
                          onRecovered={(executionId) =>
                            void navigate(
                              runPath(
                                run.sessionId,
                                run.workflowId,
                                executionId
                              )
                            )
                          }
                        />
                      )}
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </TableFrame>
          <div className="text-body-sm text-on-surface-variant flex flex-wrap items-center gap-3">
            <span>
              {first}–{last} of {total} run{total === 1 ? '' : 's'}
              {RANGE_PHRASE[filters.range]}
            </span>
            <Select
              ariaLabel="Runs per page"
              value={String(pageSize)}
              onValueChange={(size) => {
                setPageSize(Number(size));
                setCursors([]);
              }}
              options={PAGE_SIZES.map((n) => ({
                value: String(n),
                label: `${n} per page`,
              }))}
              className="w-36"
            />
            <Button
              type="button"
              variant="outline"
              disabled={page === 0}
              onClick={() => setCursors((c) => c.slice(0, -1))}
            >
              Previous
            </Button>
            <Button
              type="button"
              variant="outline"
              disabled={!next || runs.isPlaceholderData}
              onClick={() => next && setCursors((c) => [...c, next])}
            >
              Next
            </Button>
            <span className="ml-auto flex flex-wrap items-center gap-x-3">
              {connected && (
                <span data-testid="runs-live">
                  Updates live · filters are kept in the URL
                </span>
              )}
            </span>
          </div>
        </>
      )}
    </div>
  );
}
