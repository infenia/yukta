// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { api, fetchItems } from '@/lib/apiClient';
import type { ExecutionSummary } from '../types/workflow';

export async function getWorkflowExecutions(
  sessionId: string,
  workflowId: string
): Promise<ExecutionSummary[]> {
  return fetchItems<ExecutionSummary>(
    api`/api/v1/sessions/${sessionId}/workflows/${workflowId}/executions`
  );
}
