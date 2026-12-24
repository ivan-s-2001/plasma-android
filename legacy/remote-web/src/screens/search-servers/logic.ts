/** The search-server queue of the TV: order, enabled, pinned source and per-server checks (A22). */
import { asFailure, type Api, type CommandFailure } from '../../components/api';
import { Controller } from '../../components/store';
import type { ConnectionReason, ConnectionStatus, SearchServerView, SettingsTestResult } from '../../protocol/v1';

const REFRESH_MS = 300;

export interface ServerCheck {
  status: ConnectionStatus;
  reason: ConnectionReason;
  version?: string;
  latencyMs?: number;
  message?: { ru: string; en: string };
}

export interface SearchServersState {
  servers: SearchServerView[];
  /** The pinned server id; null means the "Auto" mode. */
  sourceId: string | null;
  loading: boolean;
  failure: CommandFailure | null;
  /** A queue mutation is on its way to the TV. */
  busy: boolean;
  /** Results of the last per-server checks, keyed by server id. */
  checks: Record<string, ServerCheck>;
  checkFailures: Record<string, CommandFailure>;
  checking: boolean;
}

export class SearchServersController extends Controller<SearchServersState> {
  private asked = 0;
  private stale = false;
  private refreshing?: ReturnType<typeof setTimeout>;
  constructor(private api: Api) {
    super({ servers: [], sourceId: null, loading: false, failure: null, busy: false, checks: {}, checkFailures: {}, checking: false });
  }
  start() { if (!this.state.servers.length && !this.state.loading) void this.load(); else if (this.stale) this.schedule(); }
  async load() {
    const asked = ++this.asked;
    this.stale = false;
    this.set({ loading: true, failure: null });
    try {
      const result = await this.api.run('search.servers.list', {});
      if (asked === this.asked) this.apply(result);
    } catch (error) { if (asked === this.asked) this.set({ loading: false, failure: asFailure(error) }); }
  }
  /** Every mutation answers with the whole queue, so the screen never guesses. */
  private apply(result: { servers: SearchServerView[]; sourceId?: string | null }) {
    this.set({ servers: result.servers, sourceId: result.sourceId ?? null, loading: false, failure: null, busy: false });
  }
  private async mutate(run: () => Promise<{ servers: SearchServerView[]; sourceId?: string | null }>) {
    if (this.state.busy) return;
    this.set({ busy: true, failure: null });
    try { this.apply(await run()); }
    catch (error) { this.set({ busy: false, failure: asFailure(error) }); }
  }
  setEnabled(server: SearchServerView, enabled: boolean) {
    return this.mutate(() => this.api.run('search.servers.update', { id: server.id, enabled }));
  }
  /** The TV wants the full order, so the phone builds it from the queue it shows. */
  move(server: SearchServerView, delta: number) {
    const ids = this.state.servers.map(item => item.id);
    const from = ids.indexOf(server.id);
    const to = from + delta;
    if (from < 0 || to < 0 || to >= ids.length) return Promise.resolve();
    const order = [...ids];
    order.splice(to, 0, order.splice(from, 1)[0]);
    return this.mutate(() => this.api.run('search.servers.reorder', { order }));
  }
  remove(server: SearchServerView) {
    return this.mutate(() => this.api.run('search.servers.remove', { id: server.id }, { confirmed: true }));
  }
  /** Without an id the mode becomes "Auto"; with one the server is pinned. */
  select(id: string | null) {
    return this.mutate(() => this.api.run('search.servers.select', { id }));
  }
  /** One server: `settings.test` with the search target reports the reason and latency. */
  async test(server: SearchServerView) {
    const checkFailures = { ...this.state.checkFailures };
    delete checkFailures[server.id];
    this.set({ checking: true, checkFailures });
    try {
      const result: SettingsTestResult = await this.api.run('settings.test', { target: 'search', sourceId: server.id });
      const checks = { ...this.state.checks, [server.id]: result as ServerCheck };
      this.set({ checking: false, checks });
    } catch (error) {
      this.set({ checking: false, checkFailures: { ...this.state.checkFailures, [server.id]: asFailure(error) } });
    }
  }
  /** One by one: public servers must not see parallel requests from two phones. */
  async checkAll() {
    if (this.state.checking || this.state.busy || !this.state.servers.length) return;
    this.set({ checking: true });
    try {
      for (const server of this.state.servers.filter(item => item.enabled)) await this.test(server);
    } finally { this.set({ checking: false }); }
  }
  /** The TV may edit the queue with its own remote; the phone re-reads what it shows. */
  invalidate(domains: string[]) {
    if (!domains.includes('settings')) return;
    this.stale = true;
    if (this.watched && !this.state.busy) this.schedule();
  }
  protected attached() { if (this.stale) this.schedule(); }
  private schedule() {
    clearTimeout(this.refreshing);
    this.refreshing = setTimeout(() => void this.refresh(), REFRESH_MS);
  }
  async refresh() {
    if (!this.stale) return;
    this.stale = false;
    await this.load();
    // The old queue stays on screen when the TV does not answer; try again later.
    if (this.state.failure) this.stale = true;
  }
}
