// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { api, fetchApi } from '@/lib/apiClient';

export type StopMode = 'DRAIN' | 'CANCEL' | 'KILL';
export type RunAction = 'pause' | 'resume' | 'stop' | 'restart';
export type NodeAction =
  | 'pause'
  | 'resume'
  | 'stop'
  | 'skip'
  | 'retry'
  | 'step'
  | 'step/enable'
  | 'step/disable';

/** The method and last path segment of the node actions that are not a plain `POST …/{action}`. */
export const NODE_ROUTES: Partial<
  Record<NodeAction, { method: 'POST' | 'PUT' | 'DELETE'; path: string }>
> = {
  skip: { method: 'PUT', path: 'skip' },
  step: { method: 'POST', path: 'steps' },
  'step/enable': { method: 'PUT', path: 'step-mode' },
  'step/disable': { method: 'DELETE', path: 'step-mode' },
};

interface StartResponse {
  executionId: string;
}

interface ControlResult extends StartResponse {
  state?: 'APPLIED' | 'AWAITING_APPROVAL';
  approvalRequestId?: string;
}

const post = <T>(path: string) => fetchApi<T>(path, { method: 'POST' });

/** Sends a control command. One a supervisor holds has not happened, so it is reported, not returned. */
async function command(
  path: string,
  method: 'POST' | 'PUT' | 'DELETE' = 'POST'
): Promise<ControlResult> {
  const result = await fetchApi<ControlResult>(path, { method });
  if (result?.state === 'AWAITING_APPROVAL') {
    throw new Error(
      `Not applied yet: waits for approval in input request ${result.approvalRequestId}`
    );
  }
  return result;
}

export function startWorkflow(
  sessionId: string,
  workflowId: string,
  payload: Record<string, unknown>,
  idempotencyKey: string
): Promise<StartResponse> {
  return fetchApi<StartResponse>(
    api`/api/v1/sessions/${sessionId}/workflows/${workflowId}/executions`,
    {
      method: 'POST',
      headers: { 'Idempotency-Key': idempotencyKey },
      body: JSON.stringify({ payload }),
    }
  );
}

/** Stops every run of the workflow with the given mode (DRAIN lets in-flight work finish). */
export function stopWorkflow(
  sessionId: string,
  workflowId: string,
  mode: StopMode
) {
  return post<{ executionIds: string[] }>(
    `${api`/api/v1/sessions/${sessionId}/workflows/${workflowId}/executions/stop`}?mode=${mode}`
  );
}

/** `mode` only means something for `stop`: DRAIN (the server's default), CANCEL or KILL. */
export function runAction(
  executionId: string,
  action: RunAction,
  mode?: StopMode
): Promise<StartResponse> {
  return command(
    `${api`/api/v1/executions/${executionId}/${action}`}${mode ? `?mode=${mode}` : ''}`
  );
}

/** Changes the priority of a QUEUED run; higher runs first. */
export function changePriority(
  executionId: string,
  priority: number
): Promise<StartResponse> {
  return command(
    `${api`/api/v1/executions/${executionId}/priority`}?priority=${priority}`
  );
}

/** Continues an ABORTED run as a new run; finished nodes are replayed from their recorded output. */
export function recoverExecution(executionId: string): Promise<StartResponse> {
  return command(api`/api/v1/executions/${executionId}/recover`);
}

/** Pauses a node when `field` of its message equals `equals`, for example payload.status = error. */
export function setBreakpoint(
  executionId: string,
  nodeId: string,
  field: string,
  equals: string
): Promise<StartResponse> {
  return command(
    `${api`/api/v1/executions/${executionId}/nodes/${nodeId}/breakpoint`}?field=${encodeURIComponent(field)}&equals=${encodeURIComponent(equals)}`
  );
}

export function clearBreakpoint(
  executionId: string,
  nodeId: string
): Promise<StartResponse> {
  return command(
    api`/api/v1/executions/${executionId}/nodes/${nodeId}/breakpoint`,
    'DELETE'
  );
}

export function restartFromNode(
  executionId: string,
  nodeId: string
): Promise<StartResponse> {
  return command(api`/api/v1/executions/${executionId}/restart/${nodeId}`);
}

/** Stops one node; `immediate` skips draining and `reason` lands in the control audit. */
export function stopNode(
  executionId: string,
  nodeId: string,
  options: { immediate?: boolean; reason?: string } = {}
): Promise<StartResponse> {
  const query = new URLSearchParams();
  if (options.immediate) query.set('immediate', 'true');
  if (options.reason) query.set('reason', options.reason);
  const suffix = query.size ? `?${query}` : '';
  return command(
    `${api`/api/v1/executions/${executionId}/nodes/${nodeId}`}/stop${suffix}`
  );
}

/** Takes a node back out of the skipped state before it runs. */
export function unskipNode(
  executionId: string,
  nodeId: string
): Promise<StartResponse> {
  return command(
    api`/api/v1/executions/${executionId}/nodes/${nodeId}/skip`,
    'DELETE'
  );
}

export function nodeAction(
  executionId: string,
  nodeId: string,
  action: NodeAction
) {
  const { method, path } = NODE_ROUTES[action] ?? {
    method: 'POST',
    path: action,
  };
  return command(
    api`/api/v1/executions/${executionId}/nodes/${nodeId}/${path}`,
    method
  );
}
