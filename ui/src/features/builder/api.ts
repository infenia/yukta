// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { api, fetchApi } from '@/lib/apiClient';
import type {
  DraftWorkflow,
  SessionDraft,
  TemplateDetail,
  TemplateSummary,
  ValidationResult,
} from './types';

/** A session as the server sends and takes it: its workflows are a list. */
export type WireSession = Omit<SessionDraft, 'workflows'> & {
  workflows: DraftWorkflow[];
};

/** A session of the server, or of a file, which may still have its workflows by id. */
export const fromWire = (
  session: WireSession | SessionDraft
): SessionDraft => ({
  ...session,
  workflows: Array.isArray(session.workflows)
    ? Object.fromEntries(session.workflows.map((w) => [w.workflowId, w]))
    : session.workflows,
});

export const toWire = (session: SessionDraft): WireSession => ({
  ...session,
  workflows: Object.values(session.workflows),
});

/** The complete session (tag values and every workflow): saving replaces it, so nothing may be missing. */
export async function getSessionDraft(
  sessionId: string
): Promise<SessionDraft> {
  return fromWire(
    await fetchApi<WireSession>(api`/api/v1/sessions/${sessionId}/config`)
  );
}

export function saveSession(session: SessionDraft): Promise<unknown> {
  return fetchApi<unknown>('/api/v1/sessions', {
    method: 'POST',
    body: JSON.stringify(toWire(session)),
  });
}

export function validateWorkflow(
  workflow: DraftWorkflow
): Promise<ValidationResult> {
  return fetchApi<ValidationResult>('/api/v1/sessions/validate', {
    method: 'POST',
    body: JSON.stringify(workflow),
  });
}

/** What the server finds at a working directory (only an ADMIN key may ask). */
export function checkProjectPath(
  projectPath: string
): Promise<{ exists: boolean; directory: boolean }> {
  return fetchApi('/api/v1/sessions/validate/project-path', {
    method: 'POST',
    body: JSON.stringify({ projectPath }),
  });
}

export function listTemplates(): Promise<TemplateSummary[]> {
  return fetchApi<TemplateSummary[]>('/api/v1/templates');
}

export async function getTemplate(id: string): Promise<TemplateDetail> {
  const template = await fetchApi<TemplateDetail>(api`/api/v1/templates/${id}`);
  return { ...template, session: fromWire(template.session) };
}

export interface TestRunRequest {
  workflow: DraftWorkflow;
  /** Run only this node and the nodes before it. */
  untilNodeId?: string;
  /** With `untilNodeId`: run that node alone, fed `payload`. */
  stepOnly?: boolean;
  payload?: Record<string, unknown>;
}

/** Runs an unsaved draft as a test run; the run is invisible to history and search. */
export function startTestRun(
  sessionId: string,
  request: TestRunRequest
): Promise<{ executionId: string; workflowId: string }> {
  return fetchApi(api`/api/v1/sessions/${sessionId}/test-runs`, {
    method: 'POST',
    body: JSON.stringify(request),
  });
}
