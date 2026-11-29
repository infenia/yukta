// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import type { ReactNode } from 'react';
import { Tabs as TabsPrimitive } from '@base-ui/react/tabs';
import { cn } from '@/lib/utils';

export interface TabItem<T extends string> {
  id: T;
  /** Text, or text with a badge after it. */
  label: ReactNode;
  count?: number;
}

const LIST = {
  /** Under a page or panel header. */
  underline: 'border-border flex gap-5 border-b',
  /** A row of soft buttons, for a small switch inside a panel. */
  soft: 'flex gap-1',
  /** A segmented control in a muted track. */
  segmented: 'bg-muted flex gap-0.5 rounded-full p-0.5',
};

const TAB = {
  underline:
    'text-label-md text-on-surface-variant hover:text-on-surface data-active:border-primary data-active:text-on-surface -mb-px border-b-2 border-transparent py-2',
  soft: 'text-label-md text-on-surface-variant hover:bg-muted data-active:bg-muted data-active:text-on-surface flex items-center gap-1.5 rounded-lg px-3 py-1',
  segmented:
    'text-label-md transition-standard text-on-surface-variant data-active:bg-card data-active:text-on-surface data-active:shadow-card flex h-7 items-center gap-1.5 rounded-full px-3',
};

/**
 * Tabs on Base UI: arrow keys move and select (roving focus), Home and End jump to the ends. With
 * `idPrefix` each tab gets the id `<idPrefix>-tab-<id>` and points at the panel `<idPrefix>-tabpanel`,
 * which the caller renders.
 */
export function Tabs<T extends string>({
  items,
  value,
  onChange,
  ariaLabel,
  idPrefix,
  variant = 'underline',
  className,
  tabClassName,
}: {
  items: readonly TabItem<T>[];
  value: T;
  onChange: (id: T) => void;
  ariaLabel?: string;
  idPrefix?: string;
  variant?: keyof typeof LIST;
  /** Extra classes for the tab row (gaps, padding). */
  className?: string;
  /** Extra classes for each tab, e.g. to fit a dense toolbar. */
  tabClassName?: string;
}) {
  return (
    <TabsPrimitive.Root
      value={value}
      onValueChange={(next) => onChange(next as T)}
      className="contents"
    >
      <TabsPrimitive.List
        aria-label={ariaLabel}
        activateOnFocus
        className={cn(LIST[variant], className)}
      >
        {items.map(({ id, label, count }) => (
          <TabsPrimitive.Tab
            key={id}
            value={id}
            id={idPrefix && `${idPrefix}-tab-${id}`}
            aria-controls={idPrefix && `${idPrefix}-tabpanel`}
            className={cn(TAB[variant], tabClassName)}
          >
            {label}
            {count !== undefined && (
              <span
                className={cn(
                  'text-body-sm text-muted-foreground tabular-nums',
                  variant === 'underline' && 'ml-1.5'
                )}
              >
                {count}
              </span>
            )}
          </TabsPrimitive.Tab>
        ))}
      </TabsPrimitive.List>
    </TabsPrimitive.Root>
  );
}
