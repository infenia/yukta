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
});
