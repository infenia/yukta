// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { describe, it, expect } from 'vitest';
import {
  isQueuedExecStatus,
  isAbortedExecStatus,
  isTerminalExecStatus,
  toExecStatusCategory,
  toNodeStatusLabel,
  toDisplayExecStatus,
  toNodeUiStatus,
  toStatusDisplay,
  withHeldNodes,
} from '../statusMapper';
import type { NodeUiStatus } from '../../types/workflow';

describe('toNodeUiStatus', () => {
  it.each([
    ['SUCCEEDED', 'completed'],
    ['RUNNING', 'running'],
    ['FAILED', 'failed'],
    ['PAUSED', 'paused'],
    ['PENDING', 'pending'],
  ])('maps %s to %s', (raw, expected) => {
    expect(toNodeUiStatus(raw)).toBe(expected);
  });

  it('falls back to pending for unknown statuses', () => {
    expect(toNodeUiStatus('STEP_MODE_ENABLED')).toBe('pending');
  });

  it('falls back to pending for null and undefined', () => {
    expect(toNodeUiStatus(null)).toBe('pending');
    expect(toNodeUiStatus(undefined)).toBe('pending');
    expect(toNodeUiStatus('')).toBe('pending');
  });
});

describe('toExecStatusCategory', () => {
  it.each([
    ['RUNNING', 'running'],
    ['SUCCEEDED', 'success'],
    ['FAILED', 'failure'],
    ['CANCELLED', 'stopped'],
    ['PAUSED', 'paused'],
    ['PENDING', 'pending'],
  ])('maps %s to %s', (raw, expected) => {
    expect(toExecStatusCategory(raw)).toBe(expected);
  });

  it('falls back to unknown for unmapped and missing statuses', () => {
    expect(toExecStatusCategory('STEP_MODE_DISABLED')).toBe('unknown');
    expect(toExecStatusCategory(null)).toBe('unknown');
    expect(toExecStatusCategory(undefined)).toBe('unknown');
    expect(toExecStatusCategory('')).toBe('unknown');
  });
});

describe('isTerminalExecStatus', () => {
  it.each(['FAILED', 'CANCELLED', 'SUCCEEDED'])(
    'treats %s as terminal',
    (raw) => {
      expect(isTerminalExecStatus(raw)).toBe(true);
    }
  );

  it('treats non-terminal and missing statuses as not terminal', () => {
    expect(isTerminalExecStatus('RUNNING')).toBe(false);
    expect(isTerminalExecStatus('PAUSED')).toBe(false);
    expect(isTerminalExecStatus(null)).toBe(false);
    expect(isTerminalExecStatus(undefined)).toBe(false);
  });
});

describe('status labels', () => {
  const cases: Array<[NodeUiStatus, string]> = [
    ['completed', 'Succeeded'],
    ['running', 'Running'],
    ['pending', 'Waiting'],
    ['failed', 'Failed'],
    ['paused', 'Paused'],
    ['skipped', 'Skipped'],
  ];

  it.each(cases)('labels %s as %s', (status, label) => {
    expect(toNodeStatusLabel(status)).toBe(label);
  });
});

describe('toStatusDisplay', () => {
  it.each([
    ['PENDING', 'Waiting', 'muted'],
    ['QUEUED', 'Queued', 'muted'],
    ['RUNNING', 'Running', 'primary'],
    ['STOPPING', 'Stopping', 'attention'],
    ['SUCCEEDED', 'Succeeded', 'success'],
    ['TIMED_OUT', 'Timed out', 'destructive'],
    ['ABORTED', 'Interrupted', 'destructive'],
    ['CANCELLED', 'Stopped', 'muted'],
    ['UPSTREAM_FAILED', 'Not reached', 'muted'],
  ])('shows %s as %s (%s)', (raw, label, tone) => {
    expect(toStatusDisplay(raw)).toMatchObject({ label, tone });
  });

  it('shows Not run without a status', () => {
    expect(toStatusDisplay(null).label).toBe('Not run');
  });

  it('humanizes an unknown value', () => {
    expect(toStatusDisplay('WAITING_FOR_GODOT').label).toBe(
      'Waiting for godot'
    );
  });

  it('shows a live dot (no icon) only while work is happening', () => {
    expect(toStatusDisplay('RUNNING').icon).toBeNull();
    expect(toStatusDisplay('STOPPING').icon).toBeNull();
    expect(toStatusDisplay('SUCCEEDED').icon).toBe('check_circle');
  });
});

describe('toDisplayExecStatus', () => {
  it('shows a pause control state over a running status', () => {
    expect(toDisplayExecStatus('RUNNING', 'PAUSED')).toBe('PAUSED');
  });

  it('shows STOPPING while a stop drains, as a stopped bucket', () => {
    expect(toDisplayExecStatus('RUNNING', 'STOPPING')).toBe('STOPPING');
    expect(toExecStatusCategory('STOPPING')).toBe('stopped');
    expect(toDisplayExecStatus('CANCELLED', 'STOPPING')).toBe('CANCELLED');
  });

  it('never overrides a terminal status', () => {
    expect(toDisplayExecStatus('CANCELLED', 'PAUSED')).toBe('CANCELLED');
  });

  it('ignores non-pause control states and falls back to null', () => {
    expect(toDisplayExecStatus('RUNNING', 'RESUMED')).toBe('RUNNING');
    expect(toDisplayExecStatus(undefined, null)).toBeNull();
  });
});

describe('withHeldNodes', () => {
  it('shows a held node as paused until it ends', () => {
    const task = (status: string, controlState?: string) => ({
      nodeId: 'n',
      module: 'm',
      status,
      startTime: null,
      endTime: null,
      controlState,
    });
    const progress = {
      executionId: 'e',
      sessionId: 's',
      workflowId: 'w',
      status: 'RUNNING',
      startTime: null,
      endTime: null,
      tasks: [
        task('RUNNING', 'PAUSED'),
        task('RUNNING', 'STEPPED'),
        task('RUNNING', 'RESUMED'),
        task('SUCCEEDED', 'STEP_MODE_ENABLED'),
        task('PENDING'),
      ],
    };
    expect(withHeldNodes(progress).tasks.map((t) => t.status)).toEqual([
      'PAUSED',
      'PAUSED',
      'RUNNING',
      'SUCCEEDED',
      'PENDING',
    ]);
  });
});

describe('isQueuedExecStatus', () => {
  it('is true only for QUEUED', () => {
    expect(isQueuedExecStatus('QUEUED')).toBe(true);
    expect(isQueuedExecStatus('PENDING')).toBe(false);
    expect(isQueuedExecStatus(null)).toBe(false);
  });
});

describe('isAbortedExecStatus', () => {
  it('is true only for ABORTED', () => {
    expect(isAbortedExecStatus('ABORTED')).toBe(true);
    expect(isAbortedExecStatus('FAILED')).toBe(false);
    expect(isAbortedExecStatus(null)).toBe(false);
  });
});
