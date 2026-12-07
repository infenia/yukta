// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Link, useSearchParams } from 'react-router';
import { cn } from '@/lib/utils';
import { CodeBlock } from '@/components/common/CodeBlock';
import { StateMessage } from '@/components/common/StateMessage';
import { IconButton } from '@/components/common/IconButton';
import { Input } from '@/components/ui/input';
import { Tabs } from '@/components/ui/tabs';
import { PageHeader } from '@/components/layout/PageHeader';
import { categoryAccent } from '@/features/workflow/lib/categoryAccent';
import { pluginLabel } from '@/features/workflow/lib/pluginIcons';
import type { PluginCategory } from '@/features/workflow/types/workflow';
import {
  copyIcon,
  copyTone,
  useCopyCommand,
} from '@/features/workflow/hooks/useCopyCommand';
import { usePlugin, usePlugins } from '../hooks/usePlugins';
import type { PluginSummary } from '../types';
import { nodeExample } from '../lib/nodeExample';
import { getPluginUsage } from '../api/plugins';
import { PluginCanvasPreview } from './PluginCanvasPreview';
import { Tip } from '@/components/ui/tooltip';
import { errorDetail, isNotFound } from '@/lib/apiClient';

const CATEGORIES: { key: PluginCategory; label: string }[] = [
  { key: 'TRIGGER', label: 'Triggers' },
  { key: 'PROCESSOR', label: 'Processors' },
  { key: 'TERMINAL', label: 'Terminals' },
];

type Tab = 'config' | 'ports' | 'example' | 'usage';

/** A default as the config table shows it. */
const defaultText = (value: unknown) =>
  value == null
    ? '—'
    : typeof value === 'object'
      ? JSON.stringify(value)
      : String(value);

/** A plugin the operator has not enabled: the server has no details to give, so show the summary. */
function DisabledPlugin({ plugin }: { plugin: PluginSummary }) {
  return (
    <article className="mx-auto flex max-w-5xl min-w-0 flex-col gap-3">
      <h2 className="text-headline-lg text-on-surface flex items-center gap-2">
        {pluginLabel(plugin.type)}
        <span className="text-label-sm text-warning font-normal">Disabled</span>
      </h2>
      <p className="text-body-md text-on-surface-variant">
        Disabled on this server.
        {plugin.enableWith && (
          <>
            {' '}
            To enable it, set{' '}
            <code className="text-code-sm">{plugin.enableWith}</code>.
          </>
        )}
      </p>
      {plugin.description && (
        <p className="text-body-md text-on-surface">{plugin.description}</p>
      )}
    </article>
  );
}

function PluginDetail({ type }: { type: string }) {
  const { data: plugin, isPending, error, refetch } = usePlugin(type);
  const [chosen, setChosen] = useState<Tab | null>(null);
  const { status: copied, copy } = useCopyCommand();
  const usage = useQuery({
    queryKey: ['plugins', type, 'usage'],
    queryFn: () => getPluginUsage(type),
  });
  if (isPending) return <StateMessage tone="loading" title="Loading…" />;
  if (error || !plugin) {
    return (
      <StateMessage
        tone="error"
        title={
          isNotFound(error)
            ? `There is no plugin ${type}`
            : `Failed to load ${type}.`
        }
        onRetry={() => void refetch()}
      >
        {errorDetail(error)}
      </StateMessage>
    );
  }

  const ports =
    plugin.outputPorts.length > 0
      ? plugin.outputPorts.join(', ')
      : plugin.category === 'TERMINAL'
        ? 'None (terminal)'
        : 'default';
  const schema = plugin.configSchema ?? [];
  const example = JSON.stringify(nodeExample(plugin), null, 2);
  const tabs: { key: Tab; label: string; count?: number }[] = [
    ...(schema.length > 0
      ? [
          {
            key: 'config' as const,
            label: 'Configuration',
            count: schema.length,
          },
        ]
      : []),
    { key: 'ports', label: 'Ports', count: plugin.outputPorts.length },
    { key: 'example', label: 'Example' },
    { key: 'usage', label: 'Used in', count: usage.data?.length },
  ];
  const tab = chosen ?? tabs[0].key;

  return (
    <article className="mx-auto flex max-w-5xl min-w-0 flex-col gap-6">
      <div className="flex min-w-0 flex-col gap-5">
        <header>
          <h2 className="text-headline-lg text-on-surface">
            {pluginLabel(plugin.type)}
          </h2>
          <div className="text-body-md text-on-surface-variant mt-1 flex flex-wrap items-center gap-x-3 gap-y-1">
            <span className="inline-flex items-center gap-2">
              <span
                aria-hidden="true"
                className="size-2 rounded-full"
                style={{ background: categoryAccent(plugin.category) }}
              />
              {pluginLabel(plugin.category)}
            </span>
            {plugin.tier && (
              <span>
                {plugin.tier.charAt(0) + plugin.tier.slice(1).toLowerCase()}
              </span>
            )}
            {plugin.restricted && (
              <Tip label="Reaches outside the engine; an operator opts in">
                <span>Restricted</span>
              </Tip>
            )}
            {/* the ID is what a workflow's JSON, the CLI and MCP calls use */}
            <code className="text-code-sm select-all">{plugin.type}</code>
          </div>
        </header>
        {plugin.description && (
          <p className="text-body-md text-on-surface whitespace-pre-line">
            {plugin.description}
          </p>
        )}
        <section aria-label="On the canvas">
          <PluginCanvasPreview plugin={plugin} />
        </section>
        <Tabs
          ariaLabel="Plugin details"
          items={tabs.map(({ key, label, count }) => ({
            id: key,
            label,
            count,
          }))}
          value={tab}
          onChange={setChosen}
        />
        {tab === 'ports' && (
          <div className="flex flex-col gap-2">
            <p className="text-body-md text-on-surface-variant max-w-prose">
              A port is a named result this node can send its output to. In a
              workflow, an edge from a port routes that result to the next node.
              Nodes with no named port use the <code>default</code> port.
            </p>
            <p className="text-body-md text-on-surface">
              <span className="text-label-md">Output ports: </span>
              {ports}
            </p>
          </div>
        )}
        {tab === 'config' && (
          <>
            <p className="text-body-sm text-on-surface-variant max-w-prose">
              Settings for this node, written in its <code>config</code> object.
              A field marked <code>default</code> is used when you leave it out;
              “no default” means you must set it if it is required.
            </p>
            <ul className="flex flex-col gap-2">
              {schema.map((field) => (
                <li
                  key={field.name}
                  className="border-border bg-card shadow-card rounded-xl border p-3"
                >
                  <div className="flex flex-wrap items-baseline gap-x-2 gap-y-1">
                    <code className="text-code-sm text-on-surface font-semibold">
                      {field.name}
                    </code>
                    <span className="text-body-sm text-on-surface-variant">
                      {field.type}
                    </span>
                    {field.required && (
                      <span className="text-label-sm text-error">
                        <span aria-hidden="true">*</span> required
                      </span>
                    )}
                    <span className="text-body-sm text-muted-foreground ml-auto">
                      default{' '}
                      <code className="text-code-sm">
                        {defaultText(field.defaultValue)}
                      </code>
                    </span>
                  </div>
                  {field.description && (
                    <p className="text-body-sm text-on-surface-variant mt-1">
                      {field.description}
                    </p>
                  )}
                </li>
              ))}
            </ul>
          </>
        )}
        {tab === 'example' && (
          <>
            <div className="flex items-start justify-between gap-3">
              <p className="text-body-sm text-on-surface-variant max-w-prose">
                A minimal node you can paste into a workflow's JSON.
              </p>
              <IconButton
                icon={copyIcon(copied, 'data_object')}
                label="Copy node JSON"
                className={copyTone(copied)}
                onClick={() => copy(example)}
              />
            </div>
            {copied && (
              <span
                role="status"
                className="text-label-sm text-on-surface-variant"
              >
                {copied === 'copied' ? 'Copied' : 'Copy failed'}
              </span>
            )}
            <CodeBlock code={example} label="example" />
            {plugin.usagePattern && (
              <section>
                <h3 className="text-label-md text-on-surface mb-1.5">Usage</h3>
                <CodeBlock code={plugin.usagePattern} label="usage" />
              </section>
            )}
          </>
        )}
        {tab === 'usage' &&
          (usage.error ? (
            <StateMessage
              tone="error"
              title="Failed to load where it is used."
              onRetry={() => void usage.refetch()}
              compact
            >
              {errorDetail(usage.error)}
            </StateMessage>
          ) : usage.isPending ? (
            <StateMessage tone="loading" title="Loading…" compact />
          ) : usage.data.length === 0 ? (
            <p className="text-body-md text-on-surface-variant">
              No workflow uses {plugin.type} yet.
            </p>
          ) : (
            <ul className="flex flex-wrap gap-2">
              {usage.data.map((use) => (
                <li
                  key={`${use.sessionId}/${use.workflowId}`}
                  className="border-border bg-card inline-flex items-center gap-2 rounded-full border px-3 py-1"
                >
                  <Link
                    className="text-body-sm text-primary"
                    to={`/sessions/${encodeURIComponent(use.sessionId)}/workflow/${encodeURIComponent(use.workflowId)}`}
                  >
                    {use.sessionId} / {use.workflowId}
                  </Link>
                  <span className="text-body-sm text-muted-foreground tabular-nums">
                    {use.nodes} {use.nodes === 1 ? 'node' : 'nodes'}
                  </span>
                </li>
              ))}
            </ul>
          ))}
      </div>
    </article>
  );
}

export function PluginsPage() {
  const {
    data: plugins = [],
    isPending,
    error,
    refetch: refetchPlugins,
  } = usePlugins();
  const [params, setParams] = useSearchParams();
  const [filter, setFilter] = useState('');

  if (isPending)
    return (
      <div className="px-4 py-6 sm:px-6">
        <StateMessage tone="loading" title="Loading plugins…" />
      </div>
    );
  if (error) {
    return (
      <div className="px-4 py-6 sm:px-6">
        <StateMessage
          tone="error"
          title="Failed to load plugins."
          onRetry={() => void refetchPlugins()}
        >
          {errorDetail(error)}
        </StateMessage>
      </div>
    );
  }

  const selected =
    params.get('type') ??
    (plugins.find((p) => p.enabled !== false) ?? plugins[0])?.type ??
    null;
  const selectedPlugin = plugins.find((p) => p.type === selected);
  const needle = filter.trim().toLowerCase();

  return (
    <div className="px-4 py-6 sm:px-6">
      <PageHeader
        backdrop
        title="Plugins"
        description="Building blocks you can place on a workflow canvas."
      />
      <div className="flex flex-col gap-6 md:flex-row">
        <nav
          aria-label="Plugins"
          onKeyDown={(e) => {
            if (e.key !== 'ArrowDown' && e.key !== 'ArrowUp') return;
            const items = [
              ...e.currentTarget.querySelectorAll<HTMLButtonElement>(
                'button[aria-current]'
              ),
            ];
            const at = items.indexOf(e.target as HTMLButtonElement);
            if (at < 0) return;
            e.preventDefault();
            items[at + (e.key === 'ArrowDown' ? 1 : -1)]?.focus();
          }}
          className="flex shrink-0 flex-col gap-4 md:sticky md:top-18 md:max-h-[calc(100vh-5.5rem)] md:w-70 md:self-start md:overflow-y-auto"
        >
          <Input
            type="search"
            aria-label="Filter plugins"
            placeholder="Filter by name or ID"
            value={filter}
            onChange={(e) => setFilter(e.target.value)}
          />
          {CATEGORIES.map(({ key, label }) => {
            const items = plugins.filter(
              (p) =>
                p.category === key &&
                `${p.type} ${pluginLabel(p.type)}`
                  .toLowerCase()
                  .includes(needle)
            );
            if (items.length === 0) return null;
            return (
              <section key={key}>
                <h2 className="text-label-md text-on-surface mb-1 flex items-center gap-2">
                  <span
                    aria-hidden="true"
                    className="size-2 rounded-full"
                    style={{ background: categoryAccent(key) }}
                  />
                  {label}
                  <span className="text-body-sm text-muted-foreground tabular-nums">
                    {items.length}
                  </span>
                </h2>
                <ul className="flex flex-col gap-0.5">
                  {items.map((p) => (
                    <li key={p.type}>
                      <button
                        type="button"
                        aria-current={p.type === selected}
                        onClick={() => setParams({ type: p.type })}
                        className={cn(
                          'text-body-md transition-standard w-full rounded-lg px-3 py-1.5 text-left',
                          p.type === selected
                            ? 'bg-accent text-accent-foreground font-semibold'
                            : 'text-on-surface-variant hover:bg-muted hover:text-on-surface',
                          p.enabled === false && 'opacity-60'
                        )}
                      >
                        <span className="flex items-center justify-between gap-2">
                          {pluginLabel(p.type)}
                          {p.enabled === false && (
                            <span className="text-label-sm text-muted-foreground font-normal">
                              Disabled
                            </span>
                          )}
                        </span>
                        <span className="text-code-sm block text-[11px] opacity-75">
                          {p.type}
                          {p.enabled === false && ' · disabled'}
                        </span>
                      </button>
                    </li>
                  ))}
                </ul>
              </section>
            );
          })}
        </nav>
        <div className="min-w-0 flex-1">
          {selectedPlugin?.enabled === false ? (
            <DisabledPlugin plugin={selectedPlugin} />
          ) : selected ? (
            <PluginDetail key={selected} type={selected} />
          ) : (
            <StateMessage title="No plugins available." icon="extension" />
          )}
        </div>
      </div>
    </div>
  );
}
