import { asFailure, type Api, type CommandFailure } from '../../components/api';
import { Controller } from '../../components/store';
import type { JsonValue, SecretStatus, SettingField, SettingSection, SettingsTestResult, SettingsTestTarget, SettingsValues, SyncConnectResult } from '../../protocol/v1';
import type { Drafts } from './drafts';
import { controlOf, fromDraft, sameDraft, toDraft, type Draft, type FieldProblem } from './fields';

const REFRESH_MS = 300;
/** Sections handled by their own screen. The remote itself is switched only on the TV. */
export const HIDDEN_SECTIONS = ['REMOTE'];

export interface SettingsState {
  sections: SettingSection[];
  fields: SettingField[];
  settings: SettingsValues | null;
  loading: boolean;
  failure: CommandFailure | null;
}

/** Schema and values of the TV, shared by the section list and the forms. */
export class SettingsController extends Controller<SettingsState> {
  private asked = 0;
  private stale = false;
  private refreshing?: ReturnType<typeof setTimeout>;
  constructor(private api: Api) { super({ sections: [], fields: [], settings: null, loading: false, failure: null }); }
  start() { if (!this.state.settings && !this.state.loading) void this.load(); else if (this.stale) this.schedule(); }
  private async read() {
    const [schema, { settings }] = await Promise.all([this.api.run('settings.schema', {}), this.api.run('settings.get', {})]);
    const sections = schema.sections.filter(section => !HIDDEN_SECTIONS.includes(section.id)).sort((a, b) => a.order - b.order);
    return { sections, fields: schema.fields.filter(field => !HIDDEN_SECTIONS.includes(field.section)), settings };
  }
  async load() {
    const asked = ++this.asked;
    this.stale = false;
    this.set({ loading: true, failure: null });
    try {
      const next = await this.read();
      if (asked === this.asked) this.set({ ...next, loading: false });
    } catch (error) { if (asked === this.asked) this.set({ loading: false, failure: asFailure(error) }); }
  }
  /** Values the TV returned for a write. */
  apply(settings: SettingsValues) {
    if (!this.state.settings || settings.revision >= this.state.settings.revision) this.set({ settings });
  }
  secret(key: string, status: SecretStatus) {
    const settings = this.state.settings;
    if (settings) this.set({ settings: { ...settings, secrets: { ...settings.secrets, [key]: status } } });
  }
  invalidate(domains: string[]) { if (domains.includes('settings')) this.outdate(); }
  outdate() {
    if (!this.state.settings && !this.state.loading) return;
    this.stale = true;
    if (this.watched) this.schedule();
  }
  protected attached() { if (this.stale) this.schedule(); }
  private schedule() {
    clearTimeout(this.refreshing);
    this.refreshing = setTimeout(() => void this.refresh(), REFRESH_MS);
  }
  /** Re-reads in place; the old values stay on screen if the TV does not answer. */
  async refresh() {
    if (!this.stale) return;
    if (this.state.loading) { this.schedule(); return; }
    const asked = ++this.asked;
    this.stale = false;
    try {
      const next = await this.read();
      if (asked === this.asked) this.set(next);
      else this.stale = true;
    } catch { this.stale = true; }
  }
}

export interface FormState {
  drafts: Record<string, Draft>;
  /** Typed secrets waiting for "Save"; the TV never sends one back. */
  secrets: Record<string, string>;
  /** Stored secrets the person chose to replace. */
  replacing: Record<string, boolean>;
  problems: Record<string, FieldProblem>;
  saving: boolean;
  saved: boolean;
  failure: CommandFailure | null;
  testing: boolean;
  test: SettingsTestResult | null;
  testFailure: CommandFailure | null;
}

/** "Invalid field: torrserver.url" from the TV names the field it refused. */
const refused = (detail: string | undefined) => /^Invalid field: (\S+)$/.exec(detail ?? '')?.[1];

export class SectionForm extends Controller<FormState> {
  constructor(private api: Api, private settings: SettingsController, readonly sectionId: string, private store: Drafts) {
    super({ drafts: Object.fromEntries(store.values), secrets: Object.fromEntries(store.secrets),
      replacing: Object.fromEntries([...store.secrets.keys()].map(key => [key, true])),
      problems: {}, saving: false, saved: false, failure: null, testing: false, test: null, testFailure: null });
  }
  get fields() { return this.settings.state.fields.filter(field => field.section === this.sectionId); }
  private field(key: string) { return this.fields.find(field => field.key === key); }
  private stored(key: string) { return this.settings.state.settings?.values[key]; }
  /** What the control of a field shows now. */
  value(field: SettingField): Draft { return this.state.drafts[field.key] ?? toDraft(field, this.stored(field.key)); }
  private changes(): [SettingField, Draft][] {
    return this.fields.flatMap((field): [SettingField, Draft][] => {
      const draft = this.state.drafts[field.key];
      return controlOf(field) !== 'secret' && draft !== undefined && !sameDraft(draft, toDraft(field, this.stored(field.key))) ? [[field, draft]] : [];
    });
  }
  private typed(): [string, string][] { return Object.entries(this.state.secrets).filter(([key, value]) => value && this.field(key)); }
  get dirty() { return this.changes().length > 0 || this.typed().length > 0; }
  private write(drafts: Record<string, Draft>, secrets: Record<string, string>) {
    this.store.values.clear(); this.store.secrets.clear();
    for (const [key, value] of Object.entries(drafts)) this.store.values.set(key, value);
    for (const [key, value] of Object.entries(secrets)) this.store.secrets.set(key, value);
  }
  private keep(patch: Partial<FormState>) {
    this.write(patch.drafts ?? this.state.drafts, patch.secrets ?? this.state.secrets);
    this.set(patch);
  }
  edit(key: string, draft: Draft) {
    const field = this.field(key);
    if (!field || this.state.saving) return;
    const drafts = { ...this.state.drafts }, problems = { ...this.state.problems };
    if (sameDraft(draft, toDraft(field, this.stored(key)))) delete drafts[key]; else drafts[key] = draft;
    delete problems[key];
    this.keep({ drafts, problems, saved: false, failure: null });
  }
  typeSecret(key: string, value: string) {
    if (this.state.saving) return;
    const secrets = { ...this.state.secrets };
    if (value) secrets[key] = value; else delete secrets[key];
    const problems = { ...this.state.problems };
    delete problems[key];
    this.keep({ secrets, problems, saved: false, failure: null });
  }
  replace(key: string, on: boolean) {
    this.set({ replacing: { ...this.state.replacing, [key]: on } });
    if (!on) this.typeSecret(key, '');
  }
  /** Plain values go first: a new address detaches the stored password, so the new one follows it. */
  async save() {
    if (this.state.saving || !this.dirty) return;
    const values: Record<string, JsonValue> = {};
    const problems: Record<string, FieldProblem> = {};
    for (const [field, draft] of this.changes()) {
      const parsed = fromDraft(field, draft, this.stored(field.key));
      if (parsed.problem !== undefined) problems[field.key] = parsed.problem; else values[field.key] = parsed.value;
    }
    if (Object.keys(problems).length) { this.set({ problems, saved: false }); return; }
    this.set({ saving: true, saved: false, failure: null, problems: {}, test: null, testFailure: null });
    try {
      if (Object.keys(values).length) {
        const { settings } = await this.api.run('settings.update', { values });
        this.settings.apply(settings);
        const drafts = { ...this.state.drafts };
        for (const key of Object.keys(values)) delete drafts[key];
        this.keep({ drafts });
      }
      for (const [key, value] of this.typed()) {
        // Plasma Sync consumes a password once to issue a device token, including failed attempts.
        if (key === 'sync.plasma.password') {
          const secrets = { ...this.state.secrets };
          delete secrets[key];
          this.keep({ secrets });
        }
        const { status } = await this.api.run('secret.set', { key, value });
        this.settings.secret(key, status);
        const secrets = { ...this.state.secrets };
        delete secrets[key];
        this.keep({ secrets, replacing: { ...this.state.replacing, [key]: false } });
      }
      this.set({ saving: false, saved: true });
    } catch (error) {
      const failure = asFailure(error);
      const key = failure.code === 'BAD_REQUEST' ? refused(failure.detail) : undefined;
      if (key && this.field(key)) this.set({ saving: false, problems: { [key]: 'errRejected' } });
      else this.set({ saving: false, failure: failure.code === 'CANCELLED' ? null : failure });
    } finally {
      // A partial write or a detached password: only the TV knows what is stored now.
      this.settings.outdate();
    }
  }
  /** Called only after the person confirmed. */
  async clearSecret(key: string) {
    if (this.state.saving) return;
    this.set({ saving: true, saved: false, failure: null, test: null });
    try {
      const { status } = await this.api.run('secret.clear', { key }, { confirmed: true });
      this.settings.secret(key, status);
      const secrets = { ...this.state.secrets };
      delete secrets[key];
      this.keep({ secrets, replacing: { ...this.state.replacing, [key]: false } });
      this.set({ saving: false });
    } catch (error) { this.set({ saving: false, failure: asFailure(error) }); }
    finally { this.settings.outdate(); }
  }
  /** The TV checks what it has stored, not what is typed here. */
  async test(target: SettingsTestTarget) {
    if (this.state.testing || this.state.saving) return;
    this.set({ testing: true, test: null, testFailure: null });
    try { this.set({ testing: false, test: await this.api.run('settings.test', { target }) }); }
    catch (error) { this.set({ testing: false, testFailure: asFailure(error) }); }
    // The section status in the list comes from this check.
    finally { this.settings.outdate(); }
  }
}

/** Only a web page may be opened; anything else the TV might send is shown as no link. */
export function signInUrl(url: string | null | undefined): string | null {
  if (!url) return null;
  try { return new URL(url).protocol === 'https:' ? new URL(url).href : null; } catch { return null; }
}
export interface SyncState { pending: boolean; result: SyncConnectResult | null; failure: CommandFailure | null }
/** A browser tab opened by the tap itself, so that the popup blocker lets it through. */
export interface SignInTab { go(url: string): void; close(): void }

export class SyncController extends Controller<SyncState> {
  constructor(private api: Api, private providerId = 'google-drive') { super({ pending: false, result: null, failure: null }); }
  async connect(tab?: SignInTab) {
    if (this.state.pending) { tab?.close(); return; }
    this.set({ pending: true, result: null, failure: null });
    try {
      const result = await this.api.run('sync.connect', { providerId: this.providerId });
      this.set({ pending: false, result });
      const url = signInUrl(result.authorizationUrl);
      if (url) tab?.go(url); else tab?.close();
    } catch (error) {
      tab?.close();
      this.set({ pending: false, failure: asFailure(error) });
    }
  }
}
