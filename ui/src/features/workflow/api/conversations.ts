// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { api, fetchApi } from '@/lib/apiClient';

const post = (path: string, body?: unknown) =>
  fetchApi<unknown>(path, {
    method: 'POST',
    ...(body !== undefined && { body: JSON.stringify(body) }),
  });

/** Sends a message; the answer says whether it waits for the end of the agent's turn. */
export const sendConversationMessage = (
  conversationId: string,
  text: string,
  interrupt: boolean
) =>
  fetchApi<{ queued: boolean }>(
    api`/api/v1/conversations/${conversationId}/messages`,
    {
      method: 'POST',
      body: JSON.stringify({ text, interrupt }),
    }
  );

// DEFERRED(agent-control): held back for a future release, needs more testing. Not dead code:
// interruptConversation, endConversation, sendTerminalInput and resizeTerminal have no caller in
// this release (the server no longer has these endpoints); restore them with the feature.
/** Stops the agent's current turn. */
export const interruptConversation = (conversationId: string) =>
  post(api`/api/v1/conversations/${conversationId}/interrupt`);

/** Ends a conversation; the node goes on with the status of the last turn. */
export const endConversation = (conversationId: string) =>
  post(api`/api/v1/conversations/${conversationId}/end`, {});

/** Types keys into the terminal of an agent; the bytes go base64 encoded. */
export const sendTerminalInput = (
  conversationId: string,
  bytes: Uint8Array
) => {
  let binary = '';
  bytes.forEach((byte) => {
    binary += String.fromCharCode(byte);
  });
  return post(api`/api/v1/conversations/${conversationId}/terminal/input`, {
    data: btoa(binary),
  });
};

/** Tells the agent's terminal how big the view is. */
export const resizeTerminal = (
  conversationId: string,
  cols: number,
  rows: number
) =>
  post(api`/api/v1/conversations/${conversationId}/terminal/resize`, {
    cols,
    rows,
  });
