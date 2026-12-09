// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { api, fetchApi, fetchItems } from '@/lib/apiClient';
import type {
  AttachmentView,
  Decision,
  SupervisorDraft,
  SupervisorView,
} from '../types';

const json = (method: string, body: unknown): RequestInit => ({
  method,
  body: JSON.stringify(body),
});

export const getSupervisors = () =>
  fetchApi<SupervisorView[]>('/api/v1/supervisors');

export const getSupervisor = (id: string) =>
  fetchApi<SupervisorView>(api`/api/v1/supervisors/${id}`);

export const createSupervisor = (draft: SupervisorDraft) =>
  fetchApi<SupervisorView>('/api/v1/supervisors', json('POST', draft));

export const replaceSupervisor = (draft: SupervisorDraft & { id: string }) =>
  fetchApi<SupervisorView>(
    api`/api/v1/supervisors/${draft.id}`,
    json('PUT', draft)
  );

export interface AttachmentFilter {
  supervisor?: string;
  session?: string;
  workflow?: string;
  source?: string;
}

export const getAttachments = (filter: AttachmentFilter = {}) => {
  if (filter.supervisor) {
    return fetchApi<AttachmentView[]>(
      api`/api/v1/supervisors/${filter.supervisor}/assignments`
    );
  }
  const query = new URLSearchParams();
  if (filter.session) query.set('session', filter.session);
  if (filter.workflow) query.set('workflow', filter.workflow);
  if (filter.source) query.set('source', filter.source);
  const text = query.toString();
  return fetchApi<AttachmentView[]>(
    `/api/v1/supervisors/assignments${text ? `?${text}` : ''}`
  );
};

/** One thing a supervisor owns, as the assignments endpoint takes it. */
interface AssignmentBody {
  target: string;
  enabled: boolean;
  locked: boolean;
}

/** What a supervisor owns by hand now: the assignments that a PUT replaces. */
const manualAssignments = async (supervisorId: string) =>
  (await getAttachments({ supervisor: supervisorId }))
    .filter((a) => a.source === 'MANUAL')
    .map<AssignmentBody & { id: string }>((a) => ({
      id: a.id,
      target: a.scope,
      enabled: a.enabled,
      locked: a.locked ?? false,
    }));

const putAssignments = (supervisorId: string, wanted: AssignmentBody[]) =>
  fetchApi<AttachmentView[]>(
    api`/api/v1/supervisors/${supervisorId}/assignments`,
    json(
      'PUT',
      wanted.map(({ target, enabled, locked }) => ({ target, enabled, locked }))
    )
  );

/** The supervisor of a manual assignment, by its id. */
const ownerOf = async (id: string) => {
  const found = (await getAttachments({ source: 'MANUAL' })).find(
    (a) => a.id === id
  );
  if (!found) throw new Error(`Assignment ${id} not found`);
  return found.supervisorId;
};

export const setAttachmentEnabled = async (id: string, enabled: boolean) => {
  const supervisorId = await ownerOf(id);
  const current = await manualAssignments(supervisorId);
  const saved = await putAssignments(
    supervisorId,
    current.map((a) => (a.id === id ? { ...a, enabled } : a))
  );
  return saved.find((a) => a.id === id);
};

export const getSupervisorDecisions = (supervisor?: string, limit = 50) => {
  const query = new URLSearchParams({ limit: String(limit) });
  if (supervisor) query.set('supervisor', supervisor);
  return fetchItems<Decision>(`/api/v1/supervisors/decisions?${query}`);
};

/** What the control bus reports about each running supervisor. */
export interface RunningSupervisor {
  id: string;
  /** The engine type, such as `rules`. */
  type: string;
}

export const getRunningSupervisors = () =>
  fetchApi<RunningSupervisor[]>('/api/v1/supervisors/status');

/** One kept version of a supervisor, newest first. */
export interface SupervisorVersion {
  version: number;
  savedAt: string;
  supervisor: SupervisorView;
}

export const getSupervisorVersions = (id: string) =>
  fetchApi<SupervisorVersion[]>(api`/api/v1/supervisors/${id}/versions`);

/** Saves a kept version again as the newest. */
export const rollbackSupervisor = ({
  id,
  version,
}: {
  id: string;
  version: number;
}) =>
  fetchApi<SupervisorView>(
    api`/api/v1/supervisors/${id}/rollback?version=${version}`,
    {
      method: 'POST',
    }
  );

/** The rules document of a rules supervisor: `schemaVersion` and `rules`. */
export interface RulesView {
  version: number;
  rules: { schemaVersion?: number; rules?: Record<string, unknown>[] };
}

export const getRules = (id: string) =>
  fetchApi<RulesView>(api`/api/v1/supervisors/${id}/engine/rules`);

/** What a command would have been, had the supervisor run on a past run. */
export interface ReplayDecision {
  command: string;
  executionId: string;
  nodeId: string | null;
  cause: string;
  reason: string | null;
  allowed: boolean;
}

/** The stored rules tried on a past run, in dry run: nothing is sent. */
export const replayRules = (id: string, executionId: string) =>
  fetchApi<ReplayDecision[]>(
    api`/api/v1/supervisors/${id}/engine/rules/replay`,
    json('POST', { executionId })
  );

/** What may be shown about an external system's credential: never the secret. */
export interface CredentialMetadata {
  issuedAt: string | null;
  expiresAt: string | null;
  addresses: string[];
  lastUsedAt: string | null;
  lastUsedFrom: string | null;
}

export const getCredential = (id: string) =>
  fetchApi<CredentialMetadata>(api`/api/v1/supervisors/${id}/credential`);

/** Issues a credential, or rotates it: the earlier one stops at once. The token is shown once. */
export const issueCredential = (
  id: string,
  ttlHours: number | null,
  allowedAddresses: string[]
) => {
  const query = new URLSearchParams();
  if (ttlHours) query.set('ttlHours', String(ttlHours));
  for (const address of allowedAddresses)
    query.append('allowedAddresses', address);
  const text = query.toString();
  return fetchApi<{ token: string; expiresAt: string | null }>(
    `${api`/api/v1/supervisors/${id}/credential`}${text ? `?${text}` : ''}`,
    { method: 'POST' }
  );
};

export const revokeCredential = (id: string) =>
  fetchApi<unknown>(api`/api/v1/supervisors/${id}/credential`, {
    method: 'DELETE',
  });
