// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

/**
 * A page's code is loaded when it is first opened. After the server is upgraded the files of the
 * old build are gone (their names carry a hash), and in development Vite may have restarted, so a
 * tab opened before that fails to load the page. Reloading fetches the current build. It is done
 * once: a second failure within RELOAD_WINDOW_MS is a real one and is shown.
 */
const KEY = 'yukta.chunkReloadAt';
export const RELOAD_WINDOW_MS = 10_000;

/** The messages Chrome, Firefox and Safari give for a module or chunk that could not be fetched. */
const CHUNK_ERROR =
  /Failed to fetch dynamically imported module|error loading dynamically imported module|Importing a module script failed|Unable to preload CSS|Loading chunk \S+ failed/i;

export function isChunkLoadError(error: unknown): boolean {
  const message = error instanceof Error ? error.message : String(error);
  return CHUNK_ERROR.test(message);
}

/** Whether a reload may still help: none was done for this reason in the last few seconds. */
export function mayReload(now = Date.now()): boolean {
  try {
    const last = sessionStorage.getItem(KEY);
    return last === null || now - Number(last) > RELOAD_WINDOW_MS;
  } catch {
    return false; // storage blocked: without the guard a reload could loop
  }
}

/** Notes the time and reloads the page. */
export function reloadForNewBuild(now = Date.now()): void {
  try {
    sessionStorage.setItem(KEY, String(now));
  } catch {
    return;
  }
  window.location.reload();
}

/** For Vite's `vite:preloadError`: reload once instead of letting the import fail. */
export function onPreloadError(event: Event): void {
  if (mayReload()) {
    event.preventDefault();
    reloadForNewBuild();
  }
}
