import { createSignal } from 'solid-js';
export const tabs = ['search', 'mine', 'now', 'settings'] as const;
export type Tab = typeof tabs[number];
export function route(path: string) {
  const parts = path.split('/').filter(Boolean);
  const tab = tabs.includes(parts[0] as Tab) ? parts[0] as Tab : 'search';
  return { tab, nested: parts.slice(1).join('/') };
}
export const [currentRoute, setRoute] = createSignal(route(typeof location === 'undefined' ? '/' : location.pathname));
export function navigate(path: string) { history.pushState({ plasmaRemote: true }, '', path); setRoute(route(path)); }
export function goBack() { if (history.state?.plasmaRemote) history.back(); else navigate(`/${currentRoute().tab}`); }
if (typeof window !== 'undefined') window.addEventListener('popstate', () => setRoute(route(location.pathname)));
