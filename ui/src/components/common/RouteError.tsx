// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { useEffect, useState } from 'react';
import { Link, isRouteErrorResponse, useRouteError } from 'react-router';
import { Button, buttonVariants } from '@/components/ui/button';
import {
  isChunkLoadError,
  mayReload,
  reloadForNewBuild,
} from '@/lib/chunkReload';
import { StateMessage } from './StateMessage';

/**
 * What a page shows instead of crashing the app: a page whose code could not be loaded reloads
 * once to get the current build; anything else (an unknown address, an error while rendering)
 * says what happened and offers a reload or the way back to the sessions.
 */
export function RouteError() {
  const error = useRouteError();
  const chunk = isChunkLoadError(error);
  // decided once, so the effect below and the message agree
  const [reload] = useState(() => chunk && mayReload());

  useEffect(() => {
    if (reload) reloadForNewBuild();
  }, [reload]);

  if (reload) {
    return (
      <StateMessage
        tone="loading"
        title="Loading the latest version…"
        className="m-4 sm:m-6"
      />
    );
  }

  const notFound = isRouteErrorResponse(error) && error.status === 404;
  const title = chunk
    ? 'This page could not be loaded'
    : notFound
      ? 'There is no page at this address'
      : 'Something went wrong on this page';
  const detail = chunk
    ? 'The connection may have dropped, or the server was updated. Reload to try again.'
    : notFound
      ? 'The link may be old, or the address mistyped.'
      : error instanceof Error
        ? error.message
        : undefined;

  return (
    <div className="flex flex-col items-center gap-3 p-4 sm:p-6">
      <StateMessage
        tone="error"
        icon={notFound ? 'search_off' : undefined}
        title={title}
        className="w-full"
      >
        {detail}
      </StateMessage>
      <div className="flex gap-2">
        <Button variant="outline" onClick={() => window.location.reload()}>
          Reload
        </Button>
        <Link to="/sessions" className={buttonVariants()}>
          Go to sessions
        </Link>
      </div>
    </div>
  );
}
