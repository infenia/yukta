// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { afterEach, describe, it, expect, vi } from 'vitest';
import { act, fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { LogsPanel } from '../LogsPanel';
import {
  createMockLogEntry,
  createMockProgress,
  createMockTask,
} from '@/test/factories/workflowFactory';
import { useJsdomViewport } from '@/test/jsdomViewport';

const entries = [
  createMockLogEntry({
    message: 'Initializing workflow engine...',
    level: 'INFO',
  }),
  createMockLogEntry({
    message: 'High memory pressure detected',
    level: 'WARN',
  }),
  createMockLogEntry({ message: 'Connection lost', level: 'ERROR' }),
  createMockLogEntry({ message: 'verbose detail', level: 'DEBUG' }),
  createMockLogEntry({ message: 'no level line', level: null }),
];

describe('LogsPanel', () => {
  useJsdomViewport();

  const progress = createMockProgress({
    startTime: '2026-10-30T10:00:00Z',
    endTime: null,
    tasks: [
      createMockTask({
        nodeId: 'fetch',
        status: 'SUCCEEDED',
        startTime: '2026-10-30T10:00:01Z',
        endTime: '2026-10-30T10:00:02Z',
      }),
      createMockTask({
        nodeId: 'load',
        status: 'RUNNING',
        startTime: '2026-10-30T10:00:03Z',
        endTime: null,
      }),
    ],
  });

  it('has no Events tab without a run', () => {
    render(<LogsPanel entries={entries} isStreaming={false} />);
    expect(
      screen.queryByRole('tab', { name: 'Events' })
    ).not.toBeInTheDocument();
  });

  it("shows the run's status transitions on the Events tab, narrowed to the clicked node", async () => {
    const user = userEvent.setup();
    const { rerender } = render(
      <LogsPanel entries={entries} isStreaming={false} progress={progress} />
    );
    await user.click(screen.getByRole('tab', { name: 'Events' }));

    const list = screen.getByRole('list', { name: 'Run events' });
    expect(
      Array.from(list.querySelectorAll('li')).map((li) =>
        li.textContent?.replace(/^\[[^\]]*\] /, '')
      )
    ).toEqual([
      'run Started',
      'fetch Started',
      'fetch Succeeded',
      'load Started',
    ]);
    // the log-only controls are hidden
    expect(screen.queryByLabelText('Filter logs')).not.toBeInTheDocument();

    rerender(
      <LogsPanel
        entries={entries}
        isStreaming={false}
        progress={progress}
        node="ghost"
      />
    );
    expect(screen.getByText('No events yet.')).toBeInTheDocument();

    await user.click(screen.getByRole('tab', { name: 'Logs' }));
    expect(screen.getByLabelText('Filter logs')).toBeInTheDocument();
    expect(
      screen.queryByRole('list', { name: 'Run events' })
    ).not.toBeInTheDocument();
  });

  it('shows the Logs and Events tabs underlined, and the level in its colour', async () => {
    const user = userEvent.setup();
    render(
      <LogsPanel entries={entries} isStreaming={false} progress={progress} />
    );
    // no icon or title in the header: the heading is for screen readers only
    expect(screen.getByRole('heading', { name: 'Execution logs' })).toHaveClass(
      'sr-only'
    );
    expect(screen.getByRole('tab', { name: 'Logs' })).toHaveAttribute(
      'aria-selected',
      'true'
    );
    expect(screen.getByRole('tab', { name: 'Events' })).toHaveAttribute(
      'aria-selected',
      'false'
    );
    await user.click(screen.getByRole('tab', { name: 'Events' }));
    expect(screen.getByRole('tab', { name: 'Events' })).toHaveAttribute(
      'aria-selected',
      'true'
    );
    await user.click(screen.getByRole('tab', { name: 'Logs' }));

    // the level column takes its colour from the level, an unmarked line counts as INFO
    const body = screen.getByTestId('logs-body');
    const level = (text: string) =>
      Array.from(body.querySelectorAll('span')).find(
        (span) => span.textContent === text
      );
    expect(level('ERROR')).toHaveClass('text-log-error');
    expect(level('WARN')).toHaveClass('text-log-warn');
    expect(level('DEBUG')).toHaveClass('text-log-debug');
    expect(level('INFO')).toHaveClass('text-log-info');
  });

  it('groups the log levels as one control with the chosen one raised', async () => {
    const user = userEvent.setup();
    render(<LogsPanel entries={entries} isStreaming={false} />);
    const group = screen.getByRole('group', { name: 'Log level' });
    expect(group).toHaveClass('bg-muted');
    expect(screen.getByRole('button', { name: 'all' })).toHaveClass('bg-card');
    await user.click(screen.getByRole('button', { name: 'error' }));
    expect(screen.getByRole('button', { name: 'error' })).toHaveClass(
      'bg-card'
    );
    expect(screen.getByRole('button', { name: 'all' })).not.toHaveClass(
      'bg-card'
    );
  });

  it('virtualises long logs so only the visible window is in the DOM', () => {
    const many = Array.from({ length: 2000 }, (_, i) =>
      createMockLogEntry({ message: `line ${i}` })
    );
    render(<LogsPanel entries={many} isStreaming={false} />);

    const rows = screen.getByTestId('logs-body').querySelectorAll('p');
    expect(rows.length).toBeGreaterThan(0);
    expect(rows.length).toBeLessThan(100);
  });

  it('says how many earlier lines are no longer buffered', () => {
    const { rerender } = render(
      <LogsPanel entries={entries} isStreaming={false} />
    );
    expect(screen.queryByTestId('dropped-pill')).not.toBeInTheDocument();

    rerender(
      <LogsPanel entries={entries} isStreaming={false} dropped={1234} />
    );
    expect(screen.getByTestId('dropped-pill')).toHaveTextContent(
      '1,234 EARLIER LINES HIDDEN'
    );
  });

  it('renders log lines with timestamp, level and plugin id', () => {
    render(<LogsPanel entries={entries.slice(0, 1)} isStreaming={false} />);

    const body = screen.getByTestId('logs-body');
    expect(body).toHaveTextContent(
      'INFO [vectorize-batch] Initializing workflow engine...'
    );
  });

  it('colours WARN and ERROR lines', () => {
    render(<LogsPanel entries={entries} isStreaming={false} />);

    expect(screen.getByText(/High memory pressure/).className).toContain(
      'text-log-warn'
    );
    expect(screen.getByText(/Connection lost/).className).toContain(
      'text-log-error'
    );
    expect(screen.getByText(/verbose detail/).className).toContain(
      'text-log-debug'
    );
    expect(screen.getByText(/no level line/).className).toContain(
      'text-terminal-fg'
    );
  });

  it('shows the streaming icon only while streaming', () => {
    const { rerender } = render(<LogsPanel entries={entries} isStreaming />);
    expect(screen.getByTestId('streaming-pill')).toBeInTheDocument();

    rerender(<LogsPanel entries={entries} isStreaming={false} />);
    expect(screen.queryByTestId('streaming-pill')).toBeNull();
  });

  it('filters lines by substring, case-insensitively', async () => {
    const user = userEvent.setup();
    render(<LogsPanel entries={entries} isStreaming={false} />);

    await user.type(screen.getByLabelText('Filter logs'), 'MEMORY');

    const body = screen.getByTestId('logs-body');
    expect(body).toHaveTextContent('High memory pressure');
    expect(body).not.toHaveTextContent('Connection lost');
  });

  it('shows the empty state when nothing matches', async () => {
    const user = userEvent.setup();
    render(<LogsPanel entries={entries} isStreaming={false} />);

    await user.type(screen.getByLabelText('Filter logs'), 'zzz-no-match');
    expect(screen.getByTestId('logs-body')).toHaveTextContent('No log output.');
  });

  it('collapses and expands the terminal body', async () => {
    const user = userEvent.setup();
    render(<LogsPanel entries={entries} isStreaming={false} />);

    await user.click(
      screen.getByRole('button', { name: /collapse execution logs/i })
    );
    expect(screen.queryByTestId('logs-body')).toBeNull();

    await user.click(
      screen.getByRole('button', { name: /expand execution logs/i })
    );
    expect(screen.getByTestId('logs-body')).toBeInTheDocument();
  });

  it('toggles auto-scroll', async () => {
    const user = userEvent.setup();
    render(<LogsPanel entries={entries} isStreaming={false} />);

    const toggle = screen.getByRole('switch', { name: /follow new lines/i });
    expect(toggle).toHaveAttribute('aria-checked', 'true');

    await user.click(toggle);
    expect(toggle).toHaveAttribute('aria-checked', 'false');
  });

  it('stops following when the reader scrolls up, not on growth or scrolling down', () => {
    render(<LogsPanel entries={entries} isStreaming={false} />);
    const toggle = screen.getByRole('switch', { name: /follow new lines/i });
    const body = screen.getByTestId('logs-body');
    Object.defineProperty(body, 'scrollHeight', { value: 1000 });
    Object.defineProperty(body, 'clientHeight', { value: 200 });

    body.scrollTop = 800; // at the end
    fireEvent.scroll(body);
    expect(toggle).toHaveAttribute('aria-checked', 'true');

    body.scrollTop = 300; // up
    fireEvent.scroll(body);
    expect(toggle).toHaveAttribute('aria-checked', 'false');
  });

  it('renders the empty terminal without entries', () => {
    render(<LogsPanel entries={[]} isStreaming={false} />);
    expect(screen.getByTestId('logs-body')).toHaveTextContent('No log output.');
  });

  describe('copy, wrap and jump to latest', () => {
    const original = Object.getOwnPropertyDescriptor(navigator, 'clipboard');
    afterEach(() => {
      if (original) Object.defineProperty(navigator, 'clipboard', original);
      else Reflect.deleteProperty(navigator, 'clipboard');
    });

    const withClipboard = (writeText: (text: string) => Promise<void>) =>
      Object.defineProperty(navigator, 'clipboard', {
        configurable: true,
        value: { writeText },
      });

    it('copies the visible lines and shows the outcome', async () => {
      const user = userEvent.setup({ delay: null });
      const writeText = vi.fn().mockResolvedValue(undefined);
      withClipboard(writeText);
      render(<LogsPanel entries={entries} isStreaming={false} />);

      await user.click(screen.getByRole('button', { name: 'Copy logs' }));

      expect(writeText).toHaveBeenCalledOnce();
      expect(await screen.findByText('Copied')).toBeInTheDocument();
    });

    it('resets the copy label after a moment', async () => {
      vi.useFakeTimers();
      try {
        withClipboard(vi.fn().mockResolvedValue(undefined));
        render(<LogsPanel entries={entries} isStreaming={false} />);

        fireEvent.click(screen.getByRole('button', { name: 'Copy logs' }));
        await act(async () => {
          await vi.advanceTimersByTimeAsync(1600);
        });

        // the status goes after a moment
        expect(screen.queryByRole('status')).not.toBeInTheDocument();
      } finally {
        vi.useRealTimers();
      }
    });

    it('reports a failed copy', async () => {
      const user = userEvent.setup({ delay: null });
      withClipboard(vi.fn().mockRejectedValue(new Error('denied')));
      render(<LogsPanel entries={entries} isStreaming={false} />);

      await user.click(screen.getByRole('button', { name: 'Copy logs' }));

      expect(await screen.findByText('Copy failed')).toBeInTheDocument();
    });

    it('reports a failed copy when there is no clipboard', async () => {
      const user = userEvent.setup({ delay: null });
      Object.defineProperty(navigator, 'clipboard', {
        configurable: true,
        value: undefined,
      });
      render(<LogsPanel entries={entries} isStreaming={false} />);

      await user.click(screen.getByRole('button', { name: 'Copy logs' }));

      expect(await screen.findByText('Copy failed')).toBeInTheDocument();
    });

    it('toggles wrapping', async () => {
      const user = userEvent.setup({ delay: null });
      render(<LogsPanel entries={entries} isStreaming={false} />);
      await user.click(
        screen.getByRole('button', { name: 'More log options' })
      );
      const wrap = await screen.findByRole('menuitemcheckbox', {
        name: 'Wrap long lines',
      });
      expect(wrap).toHaveAttribute('aria-checked', 'false');

      await user.click(wrap);

      expect(
        screen.getByText(/Connection lost/).closest('p')?.className
      ).toContain('whitespace-pre-wrap');
    });

    it('jumps back to the latest line after auto-scroll was turned off', async () => {
      const user = userEvent.setup({ delay: null });
      render(<LogsPanel entries={entries} isStreaming={false} />);
      await user.click(
        screen.getByRole('switch', { name: /follow new lines/i })
      );

      await user.click(screen.getByRole('button', { name: 'Jump to latest' }));

      expect(
        screen.getByRole('switch', { name: /follow new lines/i })
      ).toHaveAttribute('aria-checked', 'true');
    });
  });
});
