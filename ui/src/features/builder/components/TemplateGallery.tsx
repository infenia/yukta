// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { Button } from '@/components/ui/button';
import { Modal } from '@/components/common/Modal';
import { InlineError } from '@/components/common/InlineError';
import { StateMessage } from '@/components/common/StateMessage';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useMemo, useRef, useState } from 'react';
import { usePlugins } from '@/features/plugins/hooks/usePlugins';
import { Tabs } from '@/components/ui/tabs';
import { getTemplate, listTemplates } from '../api';
import { flowLayout } from '../lib/flowLayout';
import { TemplateFlow } from './TemplateFlow';
import type { TemplateDetail, TemplateSummary } from '../types';
import { NeedsPlugins } from './NeedsPlugins';
import { TemplateCard } from './TemplateCard';

const MAX_HEIGHT = 448;
const GRID = 'grid gap-4 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4';

/** Step 1 of a new session: a blank one, or one of the bundled examples. */
export function TemplateGallery({
  onPick,
}: {
  /** Called with no template for a blank session. */
  onPick: (template?: TemplateDetail) => void;
}) {
  const templates = useQuery({
    queryKey: ['templates'],
    queryFn: listTemplates,
  });
  const queryClient = useQueryClient();
  const plugins = usePlugins();
  // the plugin category by type colours the chips and the nodes of the preview
  const categories = useMemo(
    () =>
      Object.fromEntries((plugins.data ?? []).map((p) => [p.type, p.category])),
    [plugins.data]
  );
  // the types the server has switched off: a template that uses one fails when it runs
  const off = useMemo(
    () =>
      new Set(
        (plugins.data ?? [])
          .filter((p) => p.enabled === false)
          .map((p) => p.type)
      ),
    [plugins.data]
  );
  // the switched-off types the bundled templates actually use, for the one notice on top
  const needed = useMemo(
    () =>
      [...new Set((templates.data ?? []).flatMap((t) => t.pluginTypes))]
        .filter((type) => off.has(type))
        .sort(),
    [templates.data, off]
  );
  const [error, setError] = useState<string | null>(null);
  const [preview, setPreview] = useState<TemplateDetail | null>(null);
  const [expanded, setExpanded] = useState(false);

  // A template is fetched whole (README and workflows) when picked or previewed
  const open = async (id: string, then: (template: TemplateDetail) => void) => {
    setError(null);
    try {
      // always fresh; it also refreshes the cache the cards draw their preview from
      then(
        await queryClient.fetchQuery({
          queryKey: ['template', id],
          queryFn: () => getTemplate(id),
        })
      );
    } catch (e) {
      setError((e as Error).message);
    }
  };

  if (templates.isPending) {
    return <StateMessage tone="loading" title="Loading templates…" />;
  }

  const card = (t: TemplateSummary) => (
    <TemplateCard
      key={t.id}
      template={t}
      categories={categories}
      off={off}
      onUse={() => open(t.id, onPick)}
      onPreview={() => open(t.id, setPreview)}
    />
  );

  return (
    <div className="flex flex-col gap-6">
      <InlineError message={error} />
      {templates.isError && (
        <InlineError message="Templates could not be loaded; you can still start blank." />
      )}
      <NeedsPlugins
        types={needed}
        title={`${needed.length === 1 ? 'A plugin' : 'Some plugins'} the templates use ${needed.length === 1 ? 'is' : 'are'} switched off`}
      />
      {/* the blank start first, then the templates in the order the server lists them
          (examples/index.json); each card names its category */}
      <ul className={GRID}>
        <TemplateCard
          template={null}
          categories={categories}
          off={off}
          onUse={() => onPick()}
        />
        {(templates.data ?? []).map(card)}
      </ul>
      {preview && (
        <Modal
          wide
          full={expanded}
          title={preview.title}
          onClose={() => {
            setPreview(null);
            setExpanded(false);
          }}
        >
          <p className="text-body-sm text-on-surface-variant mb-4">
            {preview.summary}
          </p>
          <NeedsPlugins
            types={preview.pluginTypes.filter((type) => off.has(type))}
            className="mb-4"
          />
          <TemplateCanvas
            template={preview}
            categories={categories}
            off={off}
            expanded={expanded}
            onToggleExpanded={() => setExpanded((e) => !e)}
          />
          <div className="flex justify-end gap-2">
            <Button variant="ghost" onClick={() => setPreview(null)}>
              Close
            </Button>
            <Button
              onClick={() => {
                onPick(preview);
                setPreview(null);
              }}
            >
              Use this template
            </Button>
          </div>
        </Modal>
      )}
    </div>
  );
}

/** The template's workflow as the animated flow, large and labelled; a switch when it has several. */
function TemplateCanvas({
  template,
  categories,
  off,
  expanded,
  onToggleExpanded,
}: {
  template: TemplateDetail;
  categories: Record<string, string>;
  off: ReadonlySet<string>;
  expanded: boolean;
  onToggleExpanded: () => void;
}) {
  // 1 = fit the frame; above it the frame scrolls
  const [zoom, setZoom] = useState(1);
  const zoomBy = (f: number) =>
    setZoom((z) => Math.min(4, Math.max(0.5, z * f)));
  const workflows = Object.values(template.session.workflows);
  const [chosen, setChosen] = useState(workflows[0]?.workflowId ?? '');
  const workflow = workflows.find((w) => w.workflowId === chosen);
  const flow = useMemo(
    () => workflow && flowLayout(workflow.nodes, workflow.edges),
    [workflow]
  );
  const frame = useRef<HTMLDivElement>(null);
  const [avail, setAvail] = useState(0);
  useEffect(() => {
    const el = frame.current;
    if (!el || typeof ResizeObserver === 'undefined') return;
    const ro = new ResizeObserver(() => setAvail(el.clientWidth));
    ro.observe(el);
    return () => ro.disconnect();
  }, [flow]);
  if (!flow) return null;
  // Positions are percentages, so lay the graph out at a size where labels (~150px wide) clear
  // each other, then scale that whole box down to fit the frame: no scrolling.
  const perWave = new Map<number, number>();
  flow.nodes.forEach((n) =>
    perWave.set(n.wave, (perWave.get(n.wave) ?? 0) + 1)
  );
  const rows = Math.max(1, ...perWave.values());
  const natural = {
    width: flow.waves * 170 + 80,
    height: Math.max(288, rows * 84 + 80),
  };
  // expanded: use the room the screen gives (the dialog's title, summary and buttons take ~260px)
  const maxHeight = expanded
    ? Math.max(MAX_HEIGHT, window.innerHeight - 260)
    : MAX_HEIGHT;
  const fit = Math.min(
    expanded ? 2 : 1,
    avail ? avail / natural.width : 1,
    maxHeight / natural.height
  );
  const scale = fit * zoom;
  const iconBtn =
    'text-on-surface-variant hover:bg-muted hover:text-on-surface flex size-8 items-center justify-center rounded-lg';
  return (
    <div className="mb-4 flex flex-col gap-2">
      <div className="flex items-center justify-between gap-2">
        {workflows.length > 1 ? (
          <Tabs
            items={workflows.map((w) => ({
              id: w.workflowId,
              label: w.workflowId,
            }))}
            value={chosen}
            onChange={setChosen}
            ariaLabel="Workflows"
            variant="soft"
          />
        ) : (
          <span />
        )}
        <div className="flex items-center gap-1">
          <button
            type="button"
            aria-label="Zoom out"
            className={iconBtn}
            onClick={() => zoomBy(1 / 1.25)}
          >
            <span
              aria-hidden="true"
              className="material-symbols-outlined text-xl"
            >
              zoom_out
            </span>
          </button>
          <button
            type="button"
            aria-label="Reset zoom"
            className={`${iconBtn} text-label-sm w-12`}
            onClick={() => setZoom(1)}
          >
            {Math.round(zoom * 100)}%
          </button>
          <button
            type="button"
            aria-label="Zoom in"
            className={iconBtn}
            onClick={() => zoomBy(1.25)}
          >
            <span
              aria-hidden="true"
              className="material-symbols-outlined text-xl"
            >
              zoom_in
            </span>
          </button>
          <button
            type="button"
            aria-label={expanded ? 'Shrink preview' : 'Expand preview'}
            className={iconBtn}
            onClick={onToggleExpanded}
          >
            <span
              aria-hidden="true"
              className="material-symbols-outlined text-xl"
            >
              {expanded ? 'close_fullscreen' : 'open_in_full'}
            </span>
          </button>
        </div>
      </div>
      <div
        data-testid="template-canvas"
        ref={frame}
        className="border-border bg-muted/40 overflow-auto rounded-xl border"
        style={{ height: Math.min(natural.height * scale, maxHeight) }}
      >
        <div
          style={{
            width: natural.width * scale,
            height: natural.height * scale,
          }}
        >
          <div
            className="origin-top-left px-10 pt-8 pb-12"
            style={{ ...natural, transform: `scale(${scale})` }}
          >
            <TemplateFlow
              flow={flow}
              categories={categories}
              off={off}
              playing
              labels
            />
          </div>
        </div>
      </div>
    </div>
  );
}
