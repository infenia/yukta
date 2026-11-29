// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { useSyncExternalStore } from 'react';

/**
 * Whether the Yukta server answers. Every API call reports what it saw: no answer at all (the
 * server is down or the network is), or a gateway in front of it that could not reach it, marks
 * it unreachable; any answer from the server itself, even an error, marks it reachable again.
 */
let reachable = true;
const listeners = new Set<() => void>();

export const UNREACHABLE_MESSAGE =
  'Cannot reach the Yukta server. Check that it is running.';

export function reportReachable(next: boolean): void {
  if (next === reachable) return;
  reachable = next;
  listeners.forEach((listener) => listener());
}

export const isServerReachable = () => reachable;

const subscribe = (listener: () => void) => {
  listeners.add(listener);
  return () => listeners.delete(listener);
};

export function useServerReachable(): boolean {
  return useSyncExternalStore(subscribe, isServerReachable);
}
