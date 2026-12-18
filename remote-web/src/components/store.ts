/** Framework-free screen state. Controllers live in the profile-owned client cache, so
 * going back restores data at once and a profile switch drops it.
 */
export class Controller<S extends object> {
  private listeners = new Set<(state: S) => void>();
  constructor(public state: S) {}
  protected set(patch: Partial<S>) {
    this.state = { ...this.state, ...patch };
    this.listeners.forEach(listener => listener(this.state));
  }
  subscribe(listener: (state: S) => void): () => void {
    this.listeners.add(listener);
    this.attached();
    return () => { this.listeners.delete(listener); };
  }
  /** True while a screen shows this controller. */
  get watched() { return this.listeners.size > 0; }
  protected attached() {}
  /** TV data changed (library, settings); the cache itself is already cleared on profile switch. */
  invalidate(_domains: string[]) {}
}

export function cached<T>(cache: Map<string, unknown>, key: string, create: () => T): T {
  let value = cache.get(key) as T | undefined;
  if (value === undefined) { value = create(); cache.set(key, value); }
  return value;
}

const OWNER = 'cache:owner';
/** The client empties this cache on a profile switch, a restarted TV and a lost session. The
 * returned check tells work started before that to write nothing and to cause nothing.
 */
export function cacheOwner(cache: Map<string, unknown>): () => boolean {
  const token = cached(cache, OWNER, () => ({}));
  return () => cache.get(OWNER) === token;
}
