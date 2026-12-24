import type { Tab } from '../router';

export type Screen =
  | { name: 'search' }
  | { name: 'details'; mediaKey: string }
  | { name: 'releases'; mediaKey: string }
  | { name: 'episodes'; mediaKey: string; sourceId: string; releaseId: string }
  | { name: 'tab'; tab: Tab };

const encode = encodeURIComponent;
export const detailsPath = (mediaKey: string) => `/search/title/${encode(mediaKey)}`;
export const releasesPath = (mediaKey: string) => `${detailsPath(mediaKey)}/releases`;
/** The release id stays last: it is opaque and has no dot that a server could read as a file extension. */
export const filesPath = (mediaKey: string, sourceId: string, releaseId: string) =>
  `${detailsPath(mediaKey)}/files/${encode(sourceId)}/${encode(releaseId)}`;
export const NOW_PATH = '/now';
export const settingsPath = (sectionId: string) => `/settings/${encode(sectionId)}`;
/** The search-server queue is its own screen inside the SEARCH section (A22). */
export const searchServersPath = '/settings/SEARCH';
export const searchAddPath = '/settings/SEARCH/add';

/** Where "Back" leads when the screen was opened directly by its address. */
export function parentPath(screen: Screen): string {
  if (screen.name === 'episodes') return releasesPath(screen.mediaKey);
  if (screen.name === 'releases') return detailsPath(screen.mediaKey);
  return screen.name === 'tab' ? `/${screen.tab}` : '/search';
}

export function screenOf(route: { tab: Tab; nested: string }): Screen {
  if (route.tab !== 'search') return { name: 'tab', tab: route.tab };
  let parts: string[];
  try { parts = route.nested.split('/').filter(Boolean).map(decodeURIComponent); }
  catch { return { name: 'search' }; }
  const [kind, mediaKey, section, first, second] = parts;
  if (kind !== 'title' || !mediaKey) return { name: 'search' };
  if (section === 'releases') return { name: 'releases', mediaKey };
  if (section === 'files' && first && second) return { name: 'episodes', mediaKey, sourceId: first, releaseId: second };
  return { name: 'details', mediaKey };
}
