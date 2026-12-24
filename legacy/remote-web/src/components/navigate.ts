import { remote } from '../remote';
import { navigate } from '../router';
import { sessionKey } from './api';
import { Launcher } from './launch';
import { createScrollMemory } from './scroll';

const memory = typeof window === 'undefined' ? undefined : createScrollMemory({
  path: () => location.pathname,
  top: () => window.scrollY,
  limit: () => document.documentElement.scrollHeight - window.innerHeight,
  scrollTo: top => window.scrollTo(0, top),
  nextFrame: task => requestAnimationFrame(task),
});
/** A launch belongs to the screen and to the session and profile it was tapped in. */
export const launcher = new Launcher(() => `${sessionKey(remote.state.snapshot)}|${typeof location === 'undefined' ? '' : location.pathname}`);

/** Forward navigation used by every in-app link. */
export function go(path: string) {
  if (path === location.pathname) { window.scrollTo(0, 0); return; }
  memory?.leave(); navigate(path); memory?.arrive(); launcher.leave();
}
if (typeof window !== 'undefined') {
  history.scrollRestoration = 'manual';
  window.addEventListener('popstate', () => { memory?.popped(); launcher.leave(); });
}
