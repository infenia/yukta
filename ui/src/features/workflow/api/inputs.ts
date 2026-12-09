// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { api, fetchAllPages, fetchApi, fetchItems } from '@/lib/apiClient';

export type InputState =
  'OPEN' | 'ESCALATED' | 'ANSWERED' | 'EXPIRED' | 'CANCELLED';
export type InputKind = 'APPROVAL' | 'CHOICE' | 'TEXT' | 'STRUCTURED' | 'QUERY';
export type InputRisk = 'LOW' | 'MEDIUM' | 'HIGH';

export interface InputAnswer {
  decision: string;
  text: string | null;
  data: Record<string, unknown>;
  responderType: string;
  responderId: string;
  rationale: string | null;
  confidence: number | null;
  answeredAt: string;
}

/** One step of the way a request came to its current tier. */
export interface AskedStep {
  /** A supervisor, key or tier. */
  who: string;
  /** `asked for approval`, a parent's answer (`allow`, `deny`, `no-opinion`, `silent`) or `escalated`. */
  said: string;
  reason: string | null;
  at: string;
}

/** An input request as GET /api/v1/sessions/{id}/inputs returns it. */
export interface InputRequest {
  id: string;
  sessionId: string;
  workflowId: string;
  executionId: string;
  nodeId: string;
  state: InputState;
  version: number;
  kind: InputKind;
  prompt: string;
  context: Record<string, unknown>;
  options: { id: string; label: string }[];
  responseSchema: string | null;
  risk: InputRisk;
  tier: string;
  advice: string | null;
  deadline: string | null;
  createdAt: string;
  updatedAt: string;
  answer: InputAnswer | null;
  /** The approval chain, oldest first; an older server sends none. */
  asked?: AskedStep[];
}

export interface AnswerBody {
  decision: string;
  text?: string;
  data?: Record<string, unknown>;
  rationale?: string;
  expectedVersion?: number;
}

export interface EscalateBody {
  reason: string;
  advice?: string;
}

export const OPEN_STATES: InputState[] = ['OPEN', 'ESCALATED'];
export const HISTORY_STATES: InputState[] = [
  'ANSWERED',
  'EXPIRED',
  'CANCELLED',
];

export const listInputs = (
  sessionId: string,
  filters: { state: InputState[]; workflowId?: string }
) =>
  fetchAllPages<InputRequest>(
    api`/api/v1/sessions/${sessionId}/inputs` +
      `?state=${filters.state.join(',')}` +
      (filters.workflowId
        ? `&workflowId=${encodeURIComponent(filters.workflowId)}`
        : ''),
    200,
    5
  );

export const getInput = (executionId: string, requestId: string) =>
  fetchApi<InputRequest>(
    api`/api/v1/executions/${executionId}/inputs/${requestId}`
  );

const post = (
  executionId: string,
  requestId: string,
  action: 'answer' | 'escalate',
  body: AnswerBody | EscalateBody
) =>
  fetchApi<InputRequest>(
    api`/api/v1/executions/${executionId}/inputs/${requestId}/` + action,
    { method: 'POST', body: JSON.stringify(body) }
  );

export const answerInput = (
  executionId: string,
  requestId: string,
  body: AnswerBody
) => post(executionId, requestId, 'answer', body);

export const escalateInput = (
  executionId: string,
  requestId: string,
  body: EscalateBody
) => post(executionId, requestId, 'escalate', body);

/** The newest `limit` input requests that wait for an answer, across all sessions the key may see. */
export const getOpenInputs = (limit = 50) =>
  fetchItems<InputRequest>(`/api/v1/inputs?limit=${limit}`);
