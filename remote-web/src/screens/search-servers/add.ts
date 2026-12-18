/** Adding one own server from the phone (A22). The TV probes nothing before saving, so
 * «Проверить» saves first, then tests the saved server — and turns it off when it fails.
 */
import { asFailure, CommandFailure, type Api } from '../../components/api';
import { Controller } from '../../components/store';
import type { SearchServerView, SettingsTestResult } from '../../protocol/v1';
import type { FieldProblem } from '../settings/fields';

export type ServerType = 'JACRED' | 'JACKETT';

export interface AddServerState {
  serverType: ServerType;
  url: string;
  key: string;
  name: string;
  /** A form problem the phone can see before the TV answers. */
  problem: FieldProblem | null;
  saving: boolean;
  failure: CommandFailure | null;
  checking: boolean;
  testFailure: CommandFailure | null;
  /** The last check result, kept on the screen after «Проверить». */
  test: SettingsTestResult | null;
  /** Set once the server exists on the TV; the form locks. */
  saved: SearchServerView | null;
  /** A record the failed rollback left behind: its outcome on the TV is unknown until confirmed. */
  unknown: { id: string } | null;
  /** The unknown record is being confirmed on the TV. */
  resolving: boolean;
  /** A rollback removed a stored key: the form must ask for it again before saving. */
  keyLost: boolean;
}

/** The TV refuses user info, query and fragment in the address (docs/15). */
const addressRefused = (raw: string) => /[@?#]/.test(raw.trim());

const INITIAL: AddServerState = {
  serverType: 'JACRED', url: '', key: '', name: '', problem: null,
  saving: false, failure: null, checking: false, testFailure: null, test: null, saved: null,
  unknown: null, resolving: false, keyLost: false,
};

export class AddServerController extends Controller<AddServerState> {
  /** Bumped by reset(): completions of an older draft write nothing into a newer one. */
  private generation = 0;
  constructor(private api: Api) {
    super({ ...INITIAL });
  }
  /** A fresh draft; an unknown record stays locked until it is confirmed on the TV. */
  reset() {
    this.generation++;
    this.set({ ...INITIAL, unknown: this.state.unknown });
  }
  edit(patch: Partial<Pick<AddServerState, 'serverType' | 'url' | 'key' | 'name'>>) {
    // A typed key answers the re-entry request a rollback left behind.
    if (patch.key !== undefined && patch.key.trim() && this.state.keyLost) this.set({ ...patch, problem: null, failure: null, keyLost: false });
    else this.set({ ...patch, problem: null, failure: null });
  }
  private validate(): boolean {
    if (!this.state.url.trim()) { this.set({ problem: 'errRequired' }); return false; }
    if (addressRefused(this.state.url)) { this.set({ problem: 'errRejected' }); return false; }
    // The TV refuses long names and names that look like an address (RemoteSettingsHandler.safeName).
    const name = this.state.name.trim();
    if (name.length > 100 || name.includes('://') || name.includes('@')) { this.set({ problem: 'errRejected' }); return false; }
    return true;
  }
  private async rollback(id: string): Promise<boolean> {
    try { await this.api.run('search.servers.remove', { id }, { confirmed: true }); return true; }
    catch { return false; /* The caller marks the record unknown; the original failure stays visible. */ }
  }
  /** Adds the server and, when a key was typed, stores it under the new id. The id is found by
   * diffing the queue: the TV decides where the new server lands. [mine] tells whether the draft
   * the operation started is still the current one; a stale draft writes nothing.
   */
  private async persist(mine: () => boolean): Promise<{ server: SearchServerView; keyStored: boolean }> {
    const before = new Set((await this.api.run('search.servers.list', {})).servers.map(server => server.id));
    const result = await this.api.run('search.servers.add', {
      url: this.state.url.trim(), serverType: this.state.serverType,
      ...(this.state.name.trim() ? { name: this.state.name.trim() } : {}),
    });
    const server = result.servers.find(item => !before.has(item.id));
    if (!server) throw new CommandFailure('INTERNAL');
    const keyStored = this.state.serverType === 'JACKETT' && !!this.state.key;
    if (keyStored) {
      try {
        await this.api.run('secret.set', { key: `search.server.${server.id}.apiKey`, value: this.state.key });
        if (mine()) this.set({ key: '' });
      } catch (error) {
        if (!(await this.rollback(server.id)) && mine()) this.set({ unknown: { id: server.id } });
        throw error;
      }
    }
    return { server, keyStored };
  }
  /** A rollback removed the server together with its stored key: the form asks for the key again. */
  private needsKeyReentry(): boolean {
    return this.state.keyLost && this.state.serverType === 'JACKETT' && !this.state.key.trim();
  }
  /** «Сохранить»: the server lands on the TV; the caller goes back. */
  async save(): Promise<boolean> {
    if (this.state.saved || this.state.saving || this.state.unknown || this.needsKeyReentry() || !this.validate()) return false;
    const gen = this.generation;
    const mine = () => gen === this.generation;
    this.set({ saving: true, failure: null, problem: null });
    try {
      const { server } = await this.persist(mine);
      if (!mine()) return false; // the person left: the fresh draft stays untouched
      this.set({ saved: server, saving: false });
      return true;
    } catch (error) {
      if (!mine()) return false;
      this.set({ saving: false, failure: asFailure(error) });
      return false;
    }
  }
  /** «Проверить»: save, then test the saved server; a failed server is turned off or rolled back. */
  async check(): Promise<void> {
    if (this.state.saved || this.state.checking || this.state.unknown || this.needsKeyReentry() || !this.validate()) return;
    const gen = this.generation;
    const mine = () => gen === this.generation;
    this.set({ checking: true, failure: null, testFailure: null, test: null, problem: null });
    let server: SearchServerView;
    let keyStored = false;
    try { ({ server, keyStored } = await this.persist(mine)); }
    catch (error) { if (mine()) this.set({ checking: false, failure: asFailure(error) }); return; }
    let test: SettingsTestResult;
    try {
      test = await this.api.run('settings.test', { target: 'search', sourceId: server.id }) as SettingsTestResult;
    } catch (error) {
      const removed = await this.rollback(server.id);
      if (!mine()) return;
      this.set({ checking: false, testFailure: asFailure(error), saved: null, unknown: removed ? null : { id: server.id }, keyLost: removed && keyStored });
      return;
    }
    if (test.status === 'connected') {
      if (!mine()) return;
      this.set({ checking: false, test, saved: server });
      return;
    }
    try {
      // The TV add dialog would ask to save a broken server off; the phone does it at once.
      const result = await this.api.run('search.servers.update', { id: server.id, enabled: false });
      if (!mine()) return;
      this.set({ checking: false, test, saved: result.servers.find(item => item.id === server.id) ?? { ...server, enabled: false } });
    } catch (error) {
      const removed = await this.rollback(server.id);
      if (!mine()) return;
      this.set({ checking: false, test, failure: asFailure(error), saved: null, unknown: removed ? null : { id: server.id }, keyLost: removed && keyStored });
    }
  }
  /** Confirms the record a failed rollback left behind: the queue is re-read and the record is
   * removed when it is still there. Until it is confirmed, saving and checking stay locked.
   */
  async resolveUnknown(): Promise<void> {
    const unknown = this.state.unknown;
    if (!unknown || this.state.resolving) return;
    const gen = this.generation;
    const mine = () => gen === this.generation;
    this.set({ resolving: true, failure: null, testFailure: null });
    try {
      const { servers } = await this.api.run('search.servers.list', {});
      if (servers.some(item => item.id === unknown.id)) {
        await this.api.run('search.servers.remove', { id: unknown.id }, { confirmed: true });
      }
      if (!mine()) return;
      this.set({ unknown: null, resolving: false, test: null, failure: null });
    } catch (error) {
      if (!mine()) return;
      this.set({ resolving: false, failure: asFailure(error) });
    }
  }
}
