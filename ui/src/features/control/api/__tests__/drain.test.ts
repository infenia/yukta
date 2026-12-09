// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest';
import { setupServer } from 'msw/node';
import { http, HttpResponse } from 'msw';
import { getDrain, setDrain } from '../drain';

const methods: string[] = [];
const state = { draining: true, running: 2, queued: 0, idle: false };
const answer = (request: Request) => {
  methods.push(request.method);
  return HttpResponse.json({ data: state });
};

const server = setupServer(
  http.get('/api/v1/admin/drain', ({ request }) => answer(request)),
  http.put('/api/v1/admin/drain', ({ request }) => answer(request)),
  http.delete('/api/v1/admin/drain', ({ request }) => answer(request))
);

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  methods.length = 0;
});
afterAll(() => server.close());

describe('drain', () => {
  it('reads the state, starts with PUT and ends with DELETE', async () => {
    expect(await getDrain()).toEqual(state);
    await setDrain(true);
    await setDrain(false);

    expect(methods).toEqual(['GET', 'PUT', 'DELETE']);
  });
});
