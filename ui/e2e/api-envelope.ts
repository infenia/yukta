// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

/** The clock of every mocked response, so a screenshot of a page that shows it does not move. */
const FIXED_TIMESTAMP = '2026-07-26T14:23:23';

/**
 * A mocked REST answer, ready for `route.fulfill(...)`: the envelope `{timestamp, status, message, data}`,
 * or from status 400 on a problem. One copy for every spec.
 *
 * @example
 * await page.route('**\/api\/v1/sessions', (route) => route.fulfill(envelope('/api/v1/sessions', [])));
 */
export const envelope = (path: string, data: unknown, status = 200) => ({
  status,
  contentType: status < 400 ? 'application/json' : 'application/problem+json',
  body: JSON.stringify(
    status < 400
      ? { timestamp: FIXED_TIMESTAMP, status, message: 'OK', data }
      : {
          status,
          detail: 'connection refused',
          instance: path,
          code: 'INTERNAL_ERROR',
        }
  ),
});
