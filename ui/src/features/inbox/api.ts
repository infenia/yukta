// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { api, fetchApi, fetchItems } from '@/lib/apiClient';
import type { InputRequest } from '@/features/workflow/api/inputs';

export type NotificationKind = 'INFO' | 'ACTION';
export type NotificationSeverity = 'INFO' | 'WARN' | 'ERROR';

/** One item of the caller's inbox. The title and the body are untrusted text. */
export interface AppNotification {
  id: string;
  key: string;
  kind: NotificationKind;
  severity: NotificationSeverity;
  category: string;
  title: string;
  body: string | null;
  sessionId: string | null;
  workflowId: string | null;
  executionId: string | null;
  nodeId: string | null;
  inputRequestId: string | null;
  state: 'ACTIVE' | 'RESOLVED';
  resolution: string | null;
  count: number;
  seq: number;
  createdAt: string;
  updatedAt: string;
  read: boolean;
  dismissed: boolean;
  /** The input request of an action, so it can be answered without a second call. */
  input: InputRequest | null;
}

/** One frame of /api/v1/notifications/stream; the type is in the data. */
export interface NotificationEvent {
  type: 'created' | 'updated' | 'resolved' | 'receipt' | 'reset';
  notification: AppNotification | null;
  notificationId: string | null;
  readAt: string | null;
  dismissedAt: string | null;
}

export const NOTIFICATIONS_STREAM = '/api/v1/notifications/stream';
/** The server names each event of the stream after its type. */
export const NOTIFICATION_EVENTS = [
  'created',
  'updated',
  'resolved',
  'receipt',
  'reset',
];

export const listNotifications = () =>
  fetchItems<AppNotification>('/api/v1/notifications?limit=200');

/** Marks the given notifications read, or every one when no ids are given. */
export const markNotificationsRead = (ids?: string[]) =>
  fetchApi<{ marked: number }>('/api/v1/notifications/reads', {
    method: 'POST',
    body: JSON.stringify(ids ? { ids } : { all: true }),
  });

/** Hides an alert, or a question that has ended, for the caller. */
export const dismissNotification = (id: string) =>
  fetchApi<null>(api`/api/v1/notifications/${id}`, { method: 'DELETE' });

export type NotificationLevel = 'OFF' | 'INBOX' | 'DESKTOP';

/** The categories a person can set a level for (the server rejects any other). */
export const CATEGORIES = [
  'input',
  'run.failed',
  'run.finished',
  'run.held',
  'delivery.failed',
  'workflow',
] as const;

export interface NotificationPreferences {
  /** A category without an entry keeps the server default. */
  levels: Record<string, NotificationLevel>;
  mutedSessions: string[];
}

export const getPreferences = () =>
  fetchApi<NotificationPreferences>('/api/v1/notifications/preferences');

export const savePreferences = (preferences: NotificationPreferences) =>
  fetchApi<NotificationPreferences>('/api/v1/notifications/preferences', {
    method: 'PUT',
    body: JSON.stringify(preferences),
  });
