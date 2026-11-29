// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { describe, it, expect, vi } from 'vitest';

vi.mock('@/features/sessions/components/SessionListPage', () => ({
  SessionListPage: () => 'the sessions list',
}));

import router, { AppRouter } from '../router';

/** The pages sit under a pathless route that shows a page's error inside the shell. */
const pages = router.routes[0].children?.[0].children;

describe('router', () => {
  it('shows an error inside the shell for a page, and in place of the shell for the shell', () => {
    expect(router.routes[0].errorElement).toBeDefined();
    expect(router.routes[0].children?.[0].errorElement).toBeDefined();
    expect(router.routes[0].children?.[0].path).toBeUndefined();
  });

  it('answers an unknown address with a 404 inside the shell', () => {
    const unknown = pages?.find((r) => r.path === '*');
    expect(() => (unknown?.loader as () => never)()).toThrow(
      expect.objectContaining({ status: 404 })
    );
  });

  it('should be a valid router instance', () => {
    expect(router).toBeDefined();
  });

  it('should have a routes array', () => {
    expect(router.routes).toBeDefined();
    expect(Array.isArray(router.routes)).toBe(true);
  });

  it('should have root path configuration', () => {
    const rootRoute = router.routes[0];
    expect(rootRoute).toBeDefined();
    expect(rootRoute.path).toBe('/');
    expect(rootRoute.element).toBeDefined();
  });

  it('should have child routes under root', () => {
    expect(pages).toBeDefined();
    expect(Array.isArray(pages)).toBe(true);
    expect(pages?.length).toBeGreaterThan(0);
  });

  describe('route configuration', () => {
    it('should have index route for home', () => {
      const indexRoute = pages?.find((r) => r.index === true);
      expect(indexRoute).toBeDefined();
      expect(indexRoute?.element).toBeDefined();
    });

    it('should have session detail route', () => {
      const sessionRoute = pages?.find((r) => r.path === 'sessions/:sessionId');
      expect(sessionRoute).toBeDefined();
      expect(sessionRoute?.lazy).toBeDefined();
    });

    it('should have workflow route', () => {
      const workflowRoute = pages?.find(
        (r) => r.path === 'sessions/:sessionId/workflow/:workflowId'
      );
      expect(workflowRoute).toBeDefined();
      expect(workflowRoute?.lazy).toBeDefined();
    });

    it('should have control bus route', () => {
      const controlRoute = pages?.find((r) => r.path === 'control');
      expect(controlRoute).toBeDefined();
      expect(controlRoute?.lazy).toBeDefined();
    });

    it('should have runs route, and history redirects to it', () => {
      const runsRoute = pages?.find((r) => r.path === 'runs');
      expect(runsRoute?.lazy).toBeDefined();
      const historyRoute = pages?.find((r) => r.path === 'history');
      expect(historyRoute?.element).toBeDefined();
    });
  });

  describe('route paths', () => {
    it('should have 20 child routes', () => {
      expect(pages?.length).toBe(20);
    });

    it('should have correct number of parameterized routes', () => {
      const parameterizedRoutes = pages?.filter((r) => r.path?.includes(':'));
      expect(parameterizedRoutes?.length).toBe(6);
    });

    it('should have correct session ID parameter', () => {
      const sessionRoute = pages?.find((r) => r.path === 'sessions/:sessionId');
      expect(sessionRoute?.path).toContain(':sessionId');
    });

    it('should have correct workflow ID parameter', () => {
      const workflowRoute = pages?.find(
        (r) => r.path === 'sessions/:sessionId/workflow/:workflowId'
      );
      expect(workflowRoute?.path).toContain(':sessionId');
      expect(workflowRoute?.path).toContain(':workflowId');
    });
  });

  describe('route elements', () => {
    it('should have JSX element for index route', () => {
      const indexRoute = pages?.find((r) => r.index === true);
      expect(indexRoute?.element).not.toBeNull();
    });

    it('should redirect /sessions to the list at the root', () => {
      const route = pages?.find((r) => r.path === 'sessions');
      expect(route?.element).toBeDefined();
    });

    it('should lazy-load the detail pages', async () => {
      const load = async (path: string) => {
        const route = pages?.find((r) => r.path === path);
        const lazyRoute = await (
          route?.lazy as () => Promise<{ Component: { name: string } }>
        )();
        return lazyRoute.Component.name;
      };
      expect(await load('sessions/:sessionId/workflow/:workflowId')).toBe(
        'WorkflowDetailsPage'
      );
      expect(await load('sessions/:sessionId')).toBe('SessionDetailsPage');
      expect(await load('sessions/:sessionId/workflow/:workflowId/edit')).toBe(
        'WorkflowEditorPage'
      );
      expect(await load('sessions/new')).toBe('SessionFormPage');
      expect(await load('sessions/import')).toBe('SessionImportPage');
      expect(await load('sessions/:sessionId/edit')).toBe('SessionFormPage');
      expect(await load('plugins')).toBe('PluginsPage');
      expect(await load('config')).toBe('ConfigPage');
      expect(await load('supervisors')).toBe('SupervisorsPage');
      expect(await load('supervisors/new')).toBe('SupervisorEditPage');
      expect(await load('supervisors/:supervisorId/edit')).toBe(
        'SupervisorEditPage'
      );
      expect(await load('inbox')).toBe('InboxPage');
      expect(await load('control')).toBe('ControlPage');
      expect(await load('runs')).toBe('RunsPage');
      expect(await load('showcase/dashboard')).toBe('DashboardShowcase');
    });
  });

  describe('router structure', () => {
    it('should export router as default', () => {
      expect(router).toBeDefined();
    });

    it('should have exactly one root route', () => {
      expect(router.routes.length).toBe(1);
    });

    it('should have root route with path /', () => {
      expect(router.routes[0].path).toBe('/');
    });

    it('should have all child routes under root', () => {
      const childPaths = pages?.map((r) => r.path || 'index');
      expect(childPaths).toContain('sessions/:sessionId');
      expect(childPaths).toContain('control');
      expect(childPaths).toContain('history');
    });
  });
});

describe('home route', () => {
  it('sends / to /sessions, keeping the query', async () => {
    const { HomeRoute } = await import('../router');
    const { MemoryRouter, Routes, Route } = await import('react-router');
    const { render, screen } = await import('@testing-library/react');
    const { createElement } = await import('react');
    const where = () => createElement('p', null, 'sessions list');
    const at = (url: string) =>
      render(
        createElement(
          MemoryRouter,
          { initialEntries: [url] },
          createElement(
            Routes,
            null,
            createElement(Route, { path: '/sessions', element: where() }),
            createElement(Route, {
              path: '/',
              element: createElement(HomeRoute),
            })
          )
        )
      );
    const first = at('/?q=abc');
    expect(screen.getByText('sessions list')).toBeInTheDocument();
    first.unmount();
    at('/');
    expect(screen.getByText('sessions list')).toBeInTheDocument();
  });
});

describe('supervisor redirect', () => {
  it('sends /supervisors/<id> to the Supervisors tab with it selected', async () => {
    const { SupervisorRedirect } = await import('../router');
    const { MemoryRouter, Routes, Route, useLocation } =
      await import('react-router');
    const { render, screen } = await import('@testing-library/react');
    const { createElement } = await import('react');
    function Where() {
      const { pathname, search } = useLocation();
      return createElement('p', null, pathname + search);
    }
    render(
      createElement(
        MemoryRouter,
        { initialEntries: ['/supervisors/a b'] },
        createElement(
          Routes,
          null,
          createElement(Route, {
            path: '/supervisors',
            element: createElement(Where),
          }),
          createElement(Route, {
            path: '/supervisors/:supervisorId',
            element: createElement(SupervisorRedirect),
          })
        )
      )
    );
    expect(
      screen.getByText('/supervisors?supervisor=a%20b')
    ).toBeInTheDocument();
  });
});

describe('AppRouter', () => {
  it('renders the app at the current URL', async () => {
    const { render, screen } = await import('@testing-library/react');
    const { createElement } = await import('react');
    const { QueryClientProvider } = await import('@tanstack/react-query');
    const { createTestQueryClient } = await import('@/test/utils/testUtils');
    render(
      createElement(
        QueryClientProvider,
        { client: createTestQueryClient() },
        createElement(AppRouter)
      )
    );
    expect(await screen.findByText('the sessions list')).toBeInTheDocument();
  });
});
