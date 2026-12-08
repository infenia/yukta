// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import type {
  ExecStatusCategory,
  NodeUiStatus,
  WorkflowProgress,
} from '../types/workflow';

const NODE_STATUS_MAP: Record<string, NodeUiStatus> = {
  SUCCEEDED: 'completed',
  RUNNING: 'running',
  FAILED: 'failed',
  PAUSED: 'paused',
  CANCELLED: 'skipped',
  SKIPPED: 'skipped',
  UPSTREAM_FAILED: 'skipped',
  TIMED_OUT: 'failed',
  ABORTED: 'failed',
  PENDING: 'pending',
};

const EXEC_STATUS_MAP: Record<string, ExecStatusCategory> = {
  RUNNING: 'running',
  SUCCEEDED: 'success',
  FAILED: 'failure',
  CANCELLED: 'stopped',
  TIMED_OUT: 'failure',
  ABORTED: 'failure',
  PAUSED: 'paused',
  // Control state while a stop drains in-flight work; the run is not terminal yet.
  STOPPING: 'stopped',
  PENDING: 'pending',
  QUEUED: 'pending',
};

/** Terminal execution statuses, as in the backend RunStatus. */
const TERMINAL_EXEC_STATUSES = new Set([
  'SUCCEEDED',
  'FAILED',
  'CANCELLED',
  'TIMED_OUT',
  'ABORTED',
  'SKIPPED',
  'UPSTREAM_FAILED',
]);

/** Map a raw backend task status onto a node rendering status; unknown values render as pending. */
export function toNodeUiStatus(raw: string | null | undefined): NodeUiStatus {
  if (!raw) {
    return 'pending';
  }
  return NODE_STATUS_MAP[raw] ?? 'pending';
}

/** Map a raw backend execution status onto a coarse bucket; unknown values map to 'unknown'. */
export function toExecStatusCategory(
  raw: string | null | undefined
): ExecStatusCategory {
  if (!raw) {
    return 'unknown';
  }
  return EXEC_STATUS_MAP[raw] ?? 'unknown';
}

/** Whether a raw execution status means the execution has finished. */
export function isTerminalExecStatus(raw: string | null | undefined): boolean {
  return raw != null && TERMINAL_EXEC_STATUSES.has(raw);
}

/** Whether a raw execution status is QUEUED: the run waits for a free execution slot. */
export function isQueuedExecStatus(raw: string | null | undefined): boolean {
  return raw === 'QUEUED';
}

/** Whether a raw execution status is ABORTED: a server crash or restart interrupted the run. */
export function isAbortedExecStatus(raw: string | null | undefined): boolean {
  return raw === 'ABORTED';
}

/** Status to display for an execution: a live pause or stop control state overrides a non-terminal status. */
export function toDisplayExecStatus(
  status: string | null | undefined,
  controlState: string | null | undefined
): string | null {
  const shown = controlState === 'PAUSED' || controlState === 'STOPPING';
  return shown && !isTerminalExecStatus(status)
    ? controlState
    : (status ?? null);
}

/** Node control states in which the node holds its messages back. */
const HELD = new Set(['PAUSED', 'STEP_MODE_ENABLED', 'STEPPED']);

/** The progress with every node an operator holds back (paused or in step mode) as PAUSED. */
export function withHeldNodes(progress: WorkflowProgress): WorkflowProgress {
  return {
    ...progress,
    tasks: progress.tasks.map((task) =>
      HELD.has(task.controlState ?? '') && !isTerminalExecStatus(task.status)
        ? { ...task, status: 'PAUSED' }
        : task
    ),
  };
}

/** Label of a node rendering status, in the design system's status vocabulary. */
export function toNodeStatusLabel(status: NodeUiStatus): string {
  const labels: Record<NodeUiStatus, string> = {
    completed: 'Succeeded',
    running: 'Running',
    pending: 'Waiting',
    failed: 'Failed',
    paused: 'Paused',
    skipped: 'Skipped',
  };
  return labels[status];
}

/** Colour family of a status: a design-system token (muted is muted-foreground). */
export type StatusTone =
  'muted' | 'primary' | 'attention' | 'success' | 'destructive';

/** How a status is shown: label, tone, and an icon, or a live dot while work is happening. */
export interface StatusDisplay {
  label: string;
  tone: StatusTone;
  /** Material Symbol name; null shows a live dot instead. */
  icon: string | null;
  /** The node never ran: drawn with a dashed outline. */
  dashed?: boolean;
}

const RUNNING_DISPLAY: StatusDisplay = {
  label: 'Running',
  tone: 'primary',
  icon: null,
};
const PAUSED_DISPLAY: StatusDisplay = {
  label: 'Paused',
  tone: 'attention',
  icon: 'pause',
};
const SUCCEEDED_DISPLAY: StatusDisplay = {
  label: 'Succeeded',
  tone: 'success',
  icon: 'check_circle',
};
const FAILED_DISPLAY: StatusDisplay = {
  label: 'Failed',
  tone: 'destructive',
  icon: 'error',
};
const STOPPED_DISPLAY: StatusDisplay = {
  label: 'Stopped',
  tone: 'muted',
  icon: 'stop_circle',
};

/** The one status vocabulary (design system "Run status" table), keyed by raw backend value. */
const STATUS_DISPLAY: Record<string, StatusDisplay> = {
  PENDING: { label: 'Waiting', tone: 'muted', icon: 'hourglass_empty' },
  QUEUED: { label: 'Queued', tone: 'muted', icon: 'schedule' },
  RUNNING: RUNNING_DISPLAY,
  PAUSED: PAUSED_DISPLAY,
  STOPPING: { label: 'Stopping', tone: 'attention', icon: null },
  SUCCEEDED: SUCCEEDED_DISPLAY,
  FAILED: FAILED_DISPLAY,
  TIMED_OUT: { label: 'Timed out', tone: 'destructive', icon: 'timer_off' },
  ABORTED: { label: 'Interrupted', tone: 'destructive', icon: 'power_off' },
  CANCELLED: STOPPED_DISPLAY,
  SKIPPED: { label: 'Skipped', tone: 'muted', icon: 'redo', dashed: true },
  // Input request states (not run statuses)
  OPEN: {
    label: 'Waiting for an answer',
    tone: 'attention',
    icon: 'hourglass_empty',
  },
  ESCALATED: { label: 'Escalated', tone: 'attention', icon: 'schedule' },
  ANSWERED: { ...SUCCEEDED_DISPLAY, label: 'Answered' },
  EXPIRED: { label: 'Expired', tone: 'destructive', icon: 'timer_off' },
  UPSTREAM_FAILED: {
    label: 'Not reached',
    tone: 'muted',
    icon: 'block',
    dashed: true,
  },
};

const NOT_RUN_DISPLAY: StatusDisplay = {
  label: 'Not run',
  tone: 'muted',
  icon: 'schedule',
};

/** Display of a raw status. Unknown values show humanized. */
export function toStatusDisplay(raw: string | null | undefined): StatusDisplay {
  if (!raw) {
    return NOT_RUN_DISPLAY;
  }
  const known = STATUS_DISPLAY[raw];
  if (known) {
    return known;
  }
  const words = raw.replace(/_/g, ' ').toLowerCase();
  return {
    label: words.charAt(0).toUpperCase() + words.slice(1),
    tone: 'muted',
    icon: 'help',
  };
}
