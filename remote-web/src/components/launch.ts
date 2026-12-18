import { asFailure, type CommandFailure } from './api';
import { Controller } from './store';

export interface LaunchState { busy: string | null; error: CommandFailure | null }
interface Entry { key: string; scope: string }

/** Serialises "watch on TV": a second tap cannot send a second command while one is pending.
 * A launch started on a screen the person has left no longer blocks others, and `alive()`
 * tells it not to send anything further.
 */
export class Launcher extends Controller<LaunchState> {
  private current?: Entry;
  constructor(private scope: () => string) { super({ busy: null, error: null }); }
  async run(key: string, task: (alive: () => boolean) => Promise<void>): Promise<boolean> {
    // An entry of another scope is dead (the screen or profile moved on) and blocks nothing.
    if (this.current && this.current.scope === this.scope()) return false;
    const entry = { key, scope: this.scope() };
    this.current = entry;
    this.set({ busy: key, error: null });
    const alive = () => this.current === entry && this.scope() === entry.scope;
    try { await task(alive); }
    catch (error) {
      const failure = asFailure(error);
      if (alive() && failure.code !== 'CANCELLED') this.set({ error: failure });
    } finally {
      if (this.current === entry) { this.current = undefined; this.set({ busy: null }); }
    }
    return true;
  }
  /** Called on navigation: leaving a screen abandons its launch for good, also if the person
   * comes back, and removes its error. A bottom sheet keeps the same scope.
   */
  leave() {
    if (this.current && this.current.scope === this.scope()) return;
    this.current = undefined;
    if (this.state.busy !== null || this.state.error) this.set({ busy: null, error: null });
  }
  /** The screen was remounted: a pending launch is dropped and sends nothing further.
   * `reason` is shown only when there was such a launch.
   */
  abandon(reason?: CommandFailure) {
    if (!this.current) return;
    this.current = undefined;
    this.set({ busy: null, error: reason ?? null });
  }
  dismiss() { this.set({ error: null }); }
}
