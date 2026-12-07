// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import type { ReactNode } from 'react';
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogTitle,
} from '@/components/ui/dialog';
import { cn } from '@/lib/utils';

/**
 * A titled modal with a close button, mounted while the caller shows it: Escape, a press outside it
 * and the close button call `onClose`. Built on the shadcn Dialog (focus trap, scroll lock, focus
 * return).
 */
export function Modal({
  title,
  onClose,
  children,
  wide = false,
  full = false,
}: {
  title: string;
  onClose: () => void;
  children: ReactNode;
  /** For content that needs room, such as a canvas. */
  wide?: boolean;
  /** Fill the screen (a large preview); wins over `wide`. */
  full?: boolean;
}) {
  return (
    <Dialog open onOpenChange={(open) => !open && onClose()}>
      <DialogContent
        className={cn(
          full ? 'h-[94vh] max-h-[94vh] max-w-[96vw]' : wide && 'max-w-3xl'
        )}
      >
        <div className="mb-4 flex items-start justify-between gap-4">
          <DialogTitle>{title}</DialogTitle>
          <DialogClose
            aria-label="Close dialog"
            className="text-on-surface-variant hover:bg-muted hover:text-on-surface focus-visible:ring-ring -mt-1 -mr-1 flex size-8 shrink-0 items-center justify-center rounded-lg focus-visible:ring-2 focus-visible:outline-none"
          >
            <span
              aria-hidden="true"
              className="material-symbols-outlined text-xl"
            >
              close
            </span>
          </DialogClose>
        </div>
        {children}
      </DialogContent>
    </Dialog>
  );
}
