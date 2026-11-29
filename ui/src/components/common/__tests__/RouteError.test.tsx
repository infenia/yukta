// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, Outlet, RouterProvider } from 'react-router';
import {
  isChunkLoadError,
  mayReload,
  onPreloadError,
  RELOAD_WINDOW_MS,
  reloadForNewBuild,
} from '@/lib/chunkReload';
import { RouteError } from '../RouteError';

const CHUNK = new TypeError(
  'Failed to fetch dynamically imported module: http://localhost/src/features/runs/components/RunsPage.tsx'
);

const reload = vi.fn();

beforeEach(() => {
  sessionStorage.clear();
  reload.mockClear();
  vi.stubGlobal('location', { ...window.location, reload });
});
afterEach(() => vi.unstubAllGlobals());

function Boom({ error }: { error: unknown }): never {
  throw error;
}

/** The app's shape: a shell, and the pages under a pathless route that shows their errors. */
const renderAt = (path: string, error?: unknown) =>
  render(
    <RouterProvider
      router={createMemoryRouter(
        [
          {
            path: '/',
            element: (
              <div>
                <nav>shell</nav>
                <Outlet />
              </div>
            ),
            children: [
              {
                errorElement: <RouteError />,
                children: [
                  { path: 'runs', element: <Boom error={error} /> },
                  { path: 'sessions', element: <p>sessions</p> },
                  {
                    path: '*',
                    loader: () => {
                      throw new Response('Not found', { status: 404 });
                    },
                  },
                ],
              },
            ],
          },
        ],
        { initialEntries: [path] }
      )}
    />
  );

describe('RouteError', () => {
  it('reloads once to get the current build when a page cannot be loaded', async () => {
    renderAt('/runs', CHUNK);

    expect(
      await screen.findByText('Loading the latest version…')
    ).toBeInTheDocument();
    expect(reload).toHaveBeenCalledTimes(1);
    expect(screen.getByText('shell')).toBeInTheDocument();
  });

  it('says so instead of reloading again when the page still cannot be loaded', async () => {
    reloadForNewBuild(); // the reload a moment ago
    reload.mockClear();
    renderAt('/runs', CHUNK);

    expect(
      await screen.findByText('This page could not be loaded')
    ).toBeInTheDocument();
    expect(reload).not.toHaveBeenCalled();
    await userEvent.click(screen.getByRole('button', { name: 'Reload' }));
    expect(reload).toHaveBeenCalledTimes(1);
  });

  it('keeps the shell and shows why when a page fails to render', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => undefined);
    renderAt('/runs', new Error('cannot read the runs'));

    expect(
      await screen.findByText('Something went wrong on this page')
    ).toBeInTheDocument();
    expect(screen.getByText('cannot read the runs')).toBeInTheDocument();
    expect(screen.getByText('shell')).toBeInTheDocument();
  });

  it('offers the way back from an unknown address', async () => {
    renderAt('/nowhere');

    expect(
      await screen.findByText('There is no page at this address')
    ).toBeInTheDocument();
    expect(screen.getByText('shell')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('link', { name: 'Go to sessions' }));
    expect(await screen.findByText('sessions')).toBeInTheDocument();
  });

  it('shows no detail for something thrown that is not an error', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => undefined);
    renderAt('/runs', 'odd');

    expect(
      await screen.findByText('Something went wrong on this page')
    ).toBeInTheDocument();
  });
});

describe('chunkReload', () => {
  it('knows the chunk errors of each browser', () => {
    expect(isChunkLoadError(CHUNK)).toBe(true);
    expect(
      isChunkLoadError(
        new TypeError('error loading dynamically imported module: x.js')
      )
    ).toBe(true);
    expect(isChunkLoadError('Importing a module script failed.')).toBe(true);
    expect(isChunkLoadError(new Error('Loading chunk 42 failed.'))).toBe(true);
    expect(isChunkLoadError(new Error('boom'))).toBe(false);
  });

  it('allows a reload again once the window has passed', () => {
    expect(mayReload(0)).toBe(true);
    reloadForNewBuild(1000);
    expect(mayReload(1000 + RELOAD_WINDOW_MS)).toBe(false);
    expect(mayReload(1001 + RELOAD_WINDOW_MS)).toBe(true);
  });

  it('reloads once for a module Vite could not preload, then lets it fail', () => {
    const first = new Event('vite:preloadError', { cancelable: true });
    onPreloadError(first);
    expect(first.defaultPrevented).toBe(true);
    expect(reload).toHaveBeenCalledTimes(1);

    const again = new Event('vite:preloadError', { cancelable: true });
    onPreloadError(again);
    expect(again.defaultPrevented).toBe(false);
    expect(reload).toHaveBeenCalledTimes(1);
  });

  it('never reloads when the guard cannot be stored', () => {
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new Error('blocked');
    });
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('blocked');
    });
    expect(mayReload()).toBe(false);
    reloadForNewBuild();
    expect(reload).not.toHaveBeenCalled();
    vi.restoreAllMocks();
  });
});
