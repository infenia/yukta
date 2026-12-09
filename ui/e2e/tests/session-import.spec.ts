// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { test, expect } from '../fixtures';
import { envelope } from '../api-envelope';

const session = {
  sessionId: 'imported',
  name: 'Imported',
  description: 'd',
  initiator: 'me',
  tags: {},
  projectPath: '/p',
  workflows: {
    main: {
      workflowId: 'main',
      description: 'd',
      nodes: [
        { nodeId: 'a', type: 'API_TRIGGER', config: {} },
        { nodeId: 'z', type: 'CONSOLE_TERMINAL', config: {} },
      ],
      edges: [{ source: 'a', target: 'z', sourcePort: null }],
    },
  },
};

test.describe('Session import', () => {
  test('checks, reviews and imports a new session', async ({ page }) => {
    await page.route('**/api/v1/sessions/validate', (route) =>
      route.fulfill(
        envelope('/validate', { valid: true, message: null, outputPorts: {} })
      )
    );
    await page.route('**/api/v1/sessions/imported/config', (route) =>
      route.fulfill({ status: 404, body: '{"detail":"none"}' })
    );
    let saved: unknown;
    await page.route('**/api/v1/sessions', (route) => {
      if (route.request().method() !== 'POST') return route.fallback();
      saved = route.request().postDataJSON();
      return route.fulfill(envelope('/sessions', {}));
    });
    await page.route('**/api/v1/sessions/imported', (route) =>
      route.fulfill({ status: 404, body: '{"detail":"none"}' })
    );
    await page.goto('/sessions/import');

    await page.getByRole('button', { name: 'Paste JSON' }).click();

    await page.getByLabel('Paste the JSON').fill(JSON.stringify(session));
    await expect(page.getByText(/New session imported/)).toBeVisible();
    await page.getByRole('button', { name: 'Import session' }).click();

    await expect(page).toHaveURL(/\/sessions\/imported$/);
    expect(saved).toEqual({
      ...session,
      workflows: Object.values(session.workflows),
    });
  });

  test('refuses invalid JSON before saving anything', async ({ page }) => {
    await page.goto('/sessions/import');
    await page.getByRole('button', { name: 'Paste JSON' }).click();
    await page.getByLabel('Paste the JSON').fill('{nope');

    await expect(page.getByRole('alert')).toContainText('Invalid JSON');
  });
});
