// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { test, expect } from '../fixtures';

/** A page's code file, as Vite serves it in development and hashed under /assets/ in a build. */
const RUNS_PAGE = /RunsPage(\.tsx|-[\w-]+\.js)/;

test.describe('Resilience', () => {
  test('a page whose code is gone loads again after one reload', async ({
    page,
    mockSessionsApi,
  }) => {
    await mockSessionsApi(page, {});
    let blocked = 0;
    // the first request fails, as after a server upgrade or a dev-server restart
    await page.route(RUNS_PAGE, (route) =>
      blocked++ === 0 ? route.abort() : route.fallback()
    );
    await page.goto('/sessions');

    await page.getByRole('link', { name: 'Runs', exact: true }).first().click();

    await expect(page.getByRole('heading', { name: 'Runs' })).toBeVisible({
      timeout: 15_000,
    });
    expect(blocked).toBeGreaterThanOrEqual(2);
  });

  test('a page that keeps failing says so inside the app, without looping', async ({
    page,
    mockSessionsApi,
  }) => {
    await mockSessionsApi(page, {});
    let requests = 0;
    await page.route(RUNS_PAGE, (route) => {
      requests += 1;
      return route.abort();
    });
    await page.goto('/runs');

    await expect(page.getByText('This page could not be loaded')).toBeVisible({
      timeout: 15_000,
    });
    // the navigation stays, so the rest of the app is one click away
    await expect(
      page.getByRole('link', { name: 'Sessions' }).first()
    ).toBeVisible();
    const settled = requests;
    await page.waitForTimeout(1500);
    expect(requests).toBe(settled);

    await page.getByRole('link', { name: 'Go to sessions' }).click();
    await expect(page).toHaveURL(/\/sessions$/);
  });

  test('says when the server is not running, and recovers by itself once it is back', async ({
    page,
    mockSessionsApi,
  }) => {
    await mockSessionsApi(page, {});
    // the server is down: no API call gets an answer
    const down = (route: import('@playwright/test').Route) =>
      route.abort('connectionrefused');
    const api = (url: URL) => url.pathname.startsWith('/api/');
    await page.route(api, down);
    await page.goto('/sessions');

    const banner = page
      .getByRole('status')
      .filter({ hasText: 'Cannot reach the Yukta server' });
    await expect(banner).toBeVisible({ timeout: 15_000 });
    await expect(page.getByText('Failed to load sessions')).toBeVisible();

    // the server starts again: the banner goes and the list loads, without a reload or a click
    await page.unroute(api, down);
    await expect(banner).toBeHidden({ timeout: 15_000 });
    await expect(page.getByText('Failed to load sessions')).toBeHidden();
    await expect(page.getByRole('table')).toBeVisible();
  });

  test('a session that does not exist says so, and offers a retry', async ({
    page,
    mockSessionsApi,
  }) => {
    await mockSessionsApi(page, {});
    await page.route('**/api/v1/sessions/gone*', (route) =>
      route.fulfill({
        status: 404,
        contentType: 'application/json',
        body: JSON.stringify({ message: 'Session not found: gone' }),
      })
    );
    await page.route('**/api/v1/sessions/gone/**', (route) =>
      route.fulfill({
        status: 404,
        contentType: 'application/json',
        body: JSON.stringify({ message: 'Session not found: gone' }),
      })
    );
    await page.goto('/sessions/gone');

    await expect(page.getByText('There is no session gone')).toBeVisible();
    await expect(page.getByRole('button', { name: 'Retry' })).toBeVisible();
  });
});
