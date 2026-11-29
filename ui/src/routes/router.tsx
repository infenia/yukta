// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import {
  createBrowserRouter,
  Navigate,
  RouterProvider,
  useLocation,
  useParams,
} from 'react-router';
import App from '@/App';
import { RouteError } from '@/components/common/RouteError';
import { SessionListPage } from '@/features/sessions/components/SessionListPage';

/** / is the session list; its query (?q=x) is kept. */
export function HomeRoute() {
  const { search } = useLocation();
  return <Navigate to={{ pathname: '/sessions', search }} replace />;
}

/** /history became /runs; the query (?session=x) is kept. */
export function HistoryRedirect() {
  const { search } = useLocation();
  return <Navigate to={{ pathname: '/runs', search }} replace />;
}

/** A supervisor's own page became the Supervisors tab with it selected. */
export function SupervisorRedirect() {
  const { supervisorId = '' } = useParams();
  return (
    <Navigate
      to={{
        pathname: '/supervisors',
        search: `?supervisor=${encodeURIComponent(supervisorId)}`,
      }}
      replace
    />
  );
}

const router = createBrowserRouter([
  {
    path: '/',
    element: <App />,
    // the shell itself failed: nothing around it is left to show
    errorElement: <RouteError />,
    children: [
      {
        // a page that fails to load or render shows why inside the shell, which keeps working
        errorElement: <RouteError />,
        children: [
          {
            index: true,
            element: <HomeRoute />,
          },
          {
            path: 'sessions',
            element: <SessionListPage />,
          },
          {
            path: 'sessions/new',
            // Builder pages stay out of the initial bundle
            lazy: async () => ({
              Component: (
                await import('@/features/builder/components/SessionFormPage')
              ).SessionFormPage,
            }),
          },
          {
            path: 'sessions/import',
            lazy: async () => ({
              Component: (
                await import('@/features/builder/components/SessionImportPage')
              ).SessionImportPage,
            }),
          },
          {
            path: 'sessions/:sessionId/edit',
            lazy: async () => ({
              Component: (
                await import('@/features/builder/components/SessionFormPage')
              ).SessionFormPage,
            }),
          },
          {
            path: 'sessions/:sessionId',
            lazy: async () => ({
              Component: (
                await import('@/features/sessions/components/SessionDetailsPage')
              ).SessionDetailsPage,
            }),
          },
          {
            path: 'sessions/:sessionId/workflow/:workflowId',
            // Keeps React Flow and dagre out of the initial bundle
            lazy: async () => ({
              Component: (
                await import('@/features/workflow/components/WorkflowDetailsPage')
              ).WorkflowDetailsPage,
            }),
          },
          {
            path: 'sessions/:sessionId/workflow/:workflowId/edit',
            lazy: async () => ({
              Component: (
                await import('@/features/builder/components/WorkflowEditorPage')
              ).WorkflowEditorPage,
            }),
          },
          {
            path: 'plugins',
            lazy: async () => ({
              Component: (
                await import('@/features/plugins/components/PluginsPage')
              ).PluginsPage,
            }),
          },
          {
            path: 'config',
            lazy: async () => ({
              Component: (
                await import('@/features/config/components/ConfigPage')
              ).ConfigPage,
            }),
          },
          {
            path: 'supervisors/new',
            lazy: async () => ({
              Component: (
                await import('@/features/supervisors/components/SupervisorEditPage')
              ).SupervisorEditPage,
            }),
          },
          {
            path: 'supervisors/:supervisorId/edit',
            lazy: async () => ({
              Component: (
                await import('@/features/supervisors/components/SupervisorEditPage')
              ).SupervisorEditPage,
            }),
          },
          {
            path: 'supervisors/:supervisorId',
            element: <SupervisorRedirect />,
          },
          {
            path: 'supervisors',
            lazy: async () => ({
              Component: (
                await import('@/features/supervisors/components/SupervisorsPage')
              ).SupervisorsPage,
            }),
          },
          {
            path: 'inbox',
            lazy: async () => ({
              Component: (await import('@/features/inbox/InboxPage')).InboxPage,
            }),
          },
          {
            path: 'control',
            lazy: async () => ({
              Component: (
                await import('@/features/control/components/ControlPage')
              ).ControlPage,
            }),
          },
          {
            // the dashboard primitives on sample data, for design review
            path: 'showcase/dashboard',
            lazy: async () => ({
              Component: (await import('@/features/metrics/DashboardShowcase'))
                .DashboardShowcase,
            }),
          },
          {
            path: 'runs',
            lazy: async () => ({
              Component: (await import('@/features/runs/components/RunsPage'))
                .RunsPage,
            }),
          },
          {
            // the former History page: old links keep working, with their query
            path: 'history',
            element: <HistoryRedirect />,
          },
          {
            // an unknown address: a 404 shown inside the shell
            path: '*',
            loader: () => {
              throw new Response('Not found', { status: 404 });
            },
          },
        ],
      },
    ],
  },
]);

export default router;

/** The app's router, rendered once by main.tsx. */
export function AppRouter() {
  return <RouterProvider router={router} />;
}
