// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import {
  describe,
  it,
  expect,
  beforeAll,
  afterAll,
  afterEach,
  vi,
} from 'vitest';
import { act, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { setupServer } from 'msw/node';
import { http, HttpResponse } from 'msw';
import { renderWithProviders } from '@/test/utils/testUtils';
import { TemplateGallery } from '../TemplateGallery';

const ok = (data: unknown) =>
  HttpResponse.json({
    timestamp: 't',
    status: 200,
    message: 'ok',
    data,
    path: '/',
  });

const summaries = [
  {
    id: 'hello',
    title: 'Hello world',
    summary: 'Smallest',
    category: '1-standalone',
    categoryLabel: 'Standalone',
    categoryDescription: 'Needs only the server.',
    pluginTypes: ['API_TRIGGER'],
  },
  {
    id: 'files',
    title: 'Write files',
    summary: 'Writes',
    category: '10-more-things',
    pluginTypes: ['FILE_WRITE', 'FILE_READ'],
  },
  {
    id: 'two',
    title: 'Second',
    summary: 'Free',
    category: '2-free-deps',
    pluginTypes: ['API_TRIGGER'],
  },
  {
    id: 'loose',
    title: 'No folder',
    summary: 'None',
    pluginTypes: ['API_TRIGGER'],
  },
];

let plugins: unknown[] = [];
let templates: unknown[] = summaries;

const detail = (id: string, types: string[]) => ({
  ...summaries.find((t) => t.id === id),
  pluginTypes: types,
  readme: '',
  session: {
    workflows: {
      main: {
        workflowId: 'main',
        description: '',
        nodes: types.map((type, i) => ({ nodeId: `n${i}`, type, config: {} })),
        edges: [],
      },
    },
  },
});

const server = setupServer(
  http.get('/api/v1/templates', () => ok(templates)),
  http.get('/api/v1/templates/files', () =>
    ok(detail('files', ['FILE_WRITE', 'FILE_READ']))
  ),
  http.get('/api/v1/templates/:id', ({ params }) =>
    ok(detail(String(params['id']), ['API_TRIGGER']))
  ),
  http.get('/api/v1/plugins', () => ok(plugins))
);

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  plugins = [];
  templates = summaries;
});
afterAll(() => server.close());

const off = (type: string) => ({
  type,
  category: 'TERMINAL',
  enabled: false,
  enableWith: `YUKTA_PLUGINS_ENABLED=${type}`,
});

describe('TemplateGallery', () => {
  it('lists the blank start first, then the templates in the order the server sends them, in one grid', async () => {
    templates = [summaries[2], summaries[0], summaries[1]];
    renderWithProviders(<TemplateGallery onPick={() => undefined} />);
    await screen.findByText('Hello world');
    expect(
      screen.getAllByRole('heading', { level: 3 }).map((h) => h.textContent)
    ).toEqual(['Blank session', 'Second', 'Hello world', 'Write files']);
    expect(screen.queryByRole('heading', { level: 2 })).toBeNull();
  });

  it('names the category on its card, and none on the blank start', async () => {
    renderWithProviders(<TemplateGallery onPick={() => undefined} />);
    const hello = (await screen.findByText('Hello world')).closest(
      'li'
    ) as HTMLElement;
    expect(within(hello).getByText('Standalone')).toBeVisible();
    const blank = screen
      .getByText('Blank session')
      .closest('li') as HTMLElement;
    expect(within(blank).queryByText('Standalone')).toBeNull();
  });

  it('says on top, on the card and in the preview which switched-off plugins a template needs', async () => {
    plugins = [off('FILE_WRITE'), off('FILE_READ')];
    const user = userEvent.setup();
    renderWithProviders(<TemplateGallery onPick={() => undefined} />);

    // one notice for the whole page, naming every off plugin the templates use
    expect(
      await screen.findByText('Some plugins the templates use are switched off')
    ).toBeVisible();

    // and one on the card that needs them, none on the others
    const files = screen.getByText('Write files').closest('li') as HTMLElement;
    expect(within(files).getByRole('status')).toHaveTextContent(
      'Needs FILE_WRITE, FILE_READ enabled'
    );
    const hello = screen.getByText('Hello world').closest('li') as HTMLElement;
    expect(within(hello).queryByRole('status')).toBeNull();

    // the preview repeats it, and still offers the template
    await user.click(within(files).getByRole('button', { name: 'Preview' }));
    const dialog = await screen.findByRole('dialog', { name: 'Write files' });
    expect(within(dialog).getByRole('status')).toHaveTextContent(
      'YUKTA_PLUGINS_ENABLED=FILE_WRITE,FILE_READ'
    );
    expect(
      within(dialog).getByRole('button', { name: 'Use this template' })
    ).toBeEnabled();
  });

  it('uses the singular when one plugin is off, and shows no notice when none is', async () => {
    plugins = [off('FILE_WRITE')];
    const { unmount } = renderWithProviders(
      <TemplateGallery onPick={() => undefined} />
    );
    expect(
      await screen.findByText('A plugin the templates use is switched off')
    ).toBeVisible();
    unmount();

    plugins = [];
    renderWithProviders(<TemplateGallery onPick={() => undefined} />);
    await screen.findByText('Hello world');
    expect(screen.queryByRole('status')).toBeNull();
  });

  it('scales the preview canvas down to the width the frame measures', async () => {
    const observers: Array<() => void> = [];
    class FakeResizeObserver {
      constructor(callback: () => void) {
        observers.push(callback);
      }
      observe() {}
      disconnect() {}
    }
    const realObserver = globalThis.ResizeObserver;
    globalThis.ResizeObserver = FakeResizeObserver as typeof ResizeObserver;
    const width = vi
      .spyOn(Element.prototype, 'clientWidth', 'get')
      .mockReturnValue(100);
    try {
      const user = userEvent.setup();
      renderWithProviders(<TemplateGallery onPick={() => undefined} />);
      const hello = (await screen.findByText('Hello world')).closest(
        'li'
      ) as HTMLElement;
      await user.click(within(hello).getByRole('button', { name: 'Preview' }));
      await screen.findByRole('dialog', { name: 'Hello world' });

      // the frame reports its width; the canvas then shrinks to fit it
      act(() => observers.forEach((notify) => notify()));
      const canvas = screen.getByTestId('template-canvas');
      expect(
        (canvas.firstElementChild?.firstElementChild as HTMLElement).style
          .transform
      ).toMatch(/^scale\(0\.\d+\)$/);
    } finally {
      width.mockRestore();
      globalThis.ResizeObserver = realObserver;
    }
  });
  it('zooms the preview and expands the dialog to the screen', async () => {
    const user = userEvent.setup();
    renderWithProviders(<TemplateGallery onPick={() => undefined} />);
    const hello = (await screen.findByText('Hello world')).closest(
      'li'
    ) as HTMLElement;
    await user.click(within(hello).getByRole('button', { name: 'Preview' }));
    const dialog = await screen.findByRole('dialog', { name: 'Hello world' });

    await user.click(within(dialog).getByRole('button', { name: 'Zoom in' }));
    expect(within(dialog).getByText('125%')).toBeVisible();
    await user.click(within(dialog).getByRole('button', { name: 'Zoom out' }));
    await user.click(within(dialog).getByRole('button', { name: 'Zoom out' }));
    expect(within(dialog).getByText('80%')).toBeVisible();
    await user.click(
      within(dialog).getByRole('button', { name: 'Reset zoom' })
    );
    expect(within(dialog).getByText('100%')).toBeVisible();

    await user.click(
      within(dialog).getByRole('button', { name: 'Expand preview' })
    );
    expect(dialog).toHaveClass('h-[94vh]');
    await user.click(
      within(dialog).getByRole('button', { name: 'Shrink preview' })
    );
    expect(dialog).not.toHaveClass('h-[94vh]');
  });
});
