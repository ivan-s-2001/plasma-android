import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { CommandFailure } from '../../components/api';
import { failureText } from '../../components/failure';
import { fakeApi, tick } from '../../components/testing';
import { language, updateLanguage } from '../../i18n';
import type { Connections, SettingField, SettingSection, SettingsValues } from '../../protocol/v1';
import { draftsFor, forgetDrafts, keepDraftsFor } from './drafts';
import { fromDraft, optionsOf, sectionSubtitle, toDraft } from './fields';
import { SectionForm, SettingsController, signInUrl, SyncController } from './logic';

const label = (ru: string) => ({ ru, en: `${ru}-en` });
const field = (key: string, type: SettingField['type'], extra: Partial<SettingField> = {}): SettingField =>
  ({ key, version: 1, section: 'S', label: label(key), type, scope: 'SHARED', isSecret: type === 'secret', remoteWritable: true, options: [], ...extra });
const fields = [field('s.url', 'address'), field('s.user', 'text'), field('s.password', 'secret')];
const section = (id: string, extra: Partial<SettingSection> = {}): SettingSection => ({ id, label: label(id), order: 0, ...extra });
const values = (extra: Partial<SettingsValues> = {}): SettingsValues => ({ revision: 1, values: { 's.url': 'http://old/', 's.user': 'admin' }, secrets: { 's.password': { set: false } }, ...extra });
const SECRET = 'fictional-secret-value';

async function form(reply: (type: string, args: any) => unknown = () => undefined, profile = 'profile-1') {
  const fake = fakeApi((type, args) => {
    const custom = reply(type, args);
    if (custom !== undefined) return custom;
    if (type === 'settings.schema') return { sections: [section('S')], fields };
    if (type === 'settings.get') return { settings: values() };
    if (type === 'settings.update') return { settings: values({ revision: 2, values: { 's.url': 'http://old/', 's.user': 'admin', ...args.values } }) };
    if (type === 'secret.set') return { status: { set: true } };
    if (type === 'secret.clear') return { status: { set: false } };
    if (type === 'settings.test') return { status: 'unreachable', reason: 'passwordRequired' };
    return undefined;
  });
  const settings = new SettingsController(fake.api);
  await settings.load();
  const create = () => new SectionForm(fake.api, settings, 'S', draftsFor(profile, 'S'));
  return { ...fake, settings, form: create(), create, writes: () => fake.calls.filter(call => /^(settings\.update|secret\.|settings\.test)/.test(call.type)) };
}
beforeEach(forgetDrafts);
afterEach(() => { vi.restoreAllMocks(); vi.useRealTimers(); });

describe('saving a section', () => {
  it('shows the Plasma Sync retry delay after a rate-limited sign-in', async () => {
    const fake = await form((type) => {
      if (type === 'settings.schema') return { sections: [section('S')], fields: [field('sync.plasma.password', 'secret')] };
      if (type === 'secret.set') throw new CommandFailure('RATE_LIMITED', undefined, 4_000);
    });
    fake.form.typeSecret('sync.plasma.password', SECRET);
    await fake.form.save();
    const failure = fake.form.state.failure!;
    expect(failure.code).toBe('RATE_LIMITED');
    const previous = language();
    try {
      updateLanguage('ru');
      expect(failureText(failure)).toBe('Повторите через 4 с');
      updateLanguage('en');
      expect(failureText(failure)).toBe('Try again in 4 s');
    } finally {
      updateLanguage(previous);
    }
  });
  it('forgets the one-shot Plasma Sync password even when login fails', async () => {
    const fake = await form((type) => {
      if (type === 'settings.schema') return { sections: [section('S')], fields: [field('sync.plasma.password', 'secret')] };
      if (type === 'secret.set') throw new CommandFailure('UNREACHABLE');
    });
    fake.form.typeSecret('sync.plasma.password', SECRET);
    await fake.form.save();
    expect(fake.form.state.secrets).toEqual({});
    expect(fake.create().state.secrets).toEqual({});
  });
  it('has nothing to save until something differs from the TV', async () => {
    const { form: target, writes } = await form();
    expect(target.dirty).toBe(false);
    target.edit('s.user', 'other'); expect(target.dirty).toBe(true);
    target.edit('s.user', 'admin'); expect(target.dirty).toBe(false);
    await target.save();
    expect(writes()).toEqual([]);
  });
  it('sends only the changed values, then the secret, and forgets the secret', async () => {
    const { form: target, writes, settings } = await form();
    target.edit('s.url', ' 192.0.2.1:8090 ');
    target.typeSecret('s.password', SECRET);
    await target.save();
    expect(writes().map(call => [call.type, call.args])).toEqual([
      // The address first: a new origin detaches the stored password.
      ['settings.update', { values: { 's.url': '192.0.2.1:8090' } }],
      ['secret.set', { key: 's.password', value: SECRET }],
    ]);
    expect(settings.state.settings!.secrets['s.password']).toEqual({ set: true });
    expect(target.state).toMatchObject({ saved: true, secrets: {}, drafts: {}, replacing: { 's.password': false } });
    expect(JSON.stringify([target.state, settings.state])).not.toContain(SECRET);
    expect([...draftsFor('profile-1', 'S').secrets]).toEqual([]);
  });
  it('writes the secret to no console and no storage', async () => {
    const spies = (['log', 'info', 'warn', 'error', 'debug'] as const).map(name => vi.spyOn(console, name));
    const setItem = vi.fn();
    vi.stubGlobal('localStorage', { setItem, getItem: () => null }); vi.stubGlobal('sessionStorage', { setItem, getItem: () => null });
    const { form: target } = await form();
    target.typeSecret('s.password', SECRET); await target.save();
    expect(setItem).not.toHaveBeenCalled();
    for (const spy of spies) expect(spy).not.toHaveBeenCalled();
    vi.unstubAllGlobals();
  });
  it('keeps what was typed when the TV is out of reach, also across a restarted TV', async () => {
    const { form: target, create } = await form(type => type === 'settings.update' ? new CommandFailure('OFFLINE') : undefined);
    target.edit('s.user', 'typed'); target.typeSecret('s.password', SECRET);
    await target.save();
    expect(target.state).toMatchObject({ saved: false, failure: { code: 'OFFLINE' }, drafts: { 's.user': 'typed' }, secrets: { 's.password': SECRET } });
    // A new epoch empties the controller cache: the next form finds the same input.
    expect(create().state).toMatchObject({ drafts: { 's.user': 'typed' }, secrets: { 's.password': SECRET }, replacing: { 's.password': true } });
  });
  it('drops typed values with the profile and the pairing', async () => {
    const { form: target } = await form();
    target.edit('s.user', 'typed'); target.typeSecret('s.password', SECRET);
    const kept = draftsFor('profile-1', 'S');
    keepDraftsFor('profile-1'); expect(kept.secrets.size).toBe(1);
    keepDraftsFor(undefined); expect(kept.secrets.size).toBe(1);
    keepDraftsFor('profile-2');
    expect(kept.secrets.size).toBe(0); expect(kept.values.size).toBe(0);
    expect(draftsFor('profile-1', 'S').values.size).toBe(0);
  });
  it('puts a refusal of the TV at its field and sends no secret after it', async () => {
    const { form: target, writes } = await form(type => type === 'settings.update' ? new CommandFailure('BAD_REQUEST', 'Invalid field: s.url') : undefined);
    target.edit('s.url', 'not an address'); target.typeSecret('s.password', SECRET);
    await target.save();
    expect(target.state.problems).toEqual({ 's.url': 'errRejected' });
    expect(writes().map(call => call.type)).toEqual(['settings.update']);
    target.edit('s.url', 'http://fixed/');
    expect(target.state.problems).toEqual({});
  });
  it('checks a value before sending it', async () => {
    const number = field('s.count', 'integer', { minimum: 1, maximum: 10 });
    const { form: target, writes } = await form(type => type === 'settings.schema' ? { sections: [section('S')], fields: [number] } : undefined);
    target.edit('s.count', '11'); await target.save();
    expect(target.state.problems).toEqual({ 's.count': 'errRange' });
    expect(writes()).toEqual([]);
  });
  it('sends one save at a time', async () => {
    const { form: target, calls } = await form(type => type === 'settings.update' ? new Promise(() => {}) : undefined);
    target.edit('s.user', 'x'); void target.save(); void target.save(); await tick();
    target.edit('s.user', 'y');
    expect(calls.filter(call => call.type === 'settings.update')).toHaveLength(1);
    expect(target.state.drafts).toEqual({ 's.user': 'x' });
  });
});

describe('dangerous actions and checks', () => {
  it('clears a secret with confirmed: true', async () => {
    const fake = await form();
    const run = vi.spyOn(fake.api, 'run');
    await fake.form.clearSecret('s.password');
    expect(run).toHaveBeenCalledWith('secret.clear', { key: 's.password' }, { confirmed: true });
  });
  it('shows the result of a check until the form changes by a save', async () => {
    const { form: target, writes } = await form();
    await target.test('torrServer');
    expect(writes()).toMatchObject([{ type: 'settings.test', args: { target: 'torrServer' } }]);
    expect(target.state.test).toMatchObject({ reason: 'passwordRequired' });
    target.typeSecret('s.password', SECRET);
    expect(target.state.test).not.toBeNull();
    await target.save();
    expect(target.state.test).toBeNull();
  });
  it('re-reads the section status after a check', async () => {
    vi.useFakeTimers();
    const { form: target, settings, types } = await form();
    const stop = settings.subscribe(() => {});
    const before = types().filter(type => type === 'settings.schema').length;
    await target.test('torrServer');
    await vi.advanceTimersByTimeAsync(500);
    expect(types().filter(type => type === 'settings.schema').length).toBe(before + 1);
    stop();
  });
  it('re-reads on settings.changed only while a screen shows it, and keeps drafts', async () => {
    vi.useFakeTimers();
    const { form: target, settings, types } = await form();
    target.edit('s.user', 'typed');
    settings.invalidate(['settings']); await vi.advanceTimersByTimeAsync(1_000);
    expect(types().filter(type => type === 'settings.get')).toHaveLength(1);
    const stop = settings.subscribe(() => {}); await vi.advanceTimersByTimeAsync(1_000);
    expect(types().filter(type => type === 'settings.get')).toHaveLength(2);
    expect(target.state.drafts).toEqual({ 's.user': 'typed' });
    stop();
  });
});

describe('values by type', () => {
  const option = (value: string | number) => ({ value, label: label(String(value)) });
  it('keeps the JSON type of a chosen option', () => {
    const choice = field('c', 'choice', { options: [option(5), option(10)] });
    expect(fromDraft(choice, toDraft(choice, 10), 10)).toEqual({ value: 10 });
    expect(fromDraft(choice, '', undefined)).toEqual({ problem: 'errRequired' });
    expect(optionsOf(choice, 7).map(item => item.value)).toEqual([5, 10, 7]);
  });
  it("keeps an empty quality selection as an empty list on the wire", () => {
    const quality = field("autopick.quality", "list", { options: [option("UHD_4K"), option("FULL_HD")] });
    expect(fromDraft(quality, toDraft(quality, []))).toEqual({ value: [] });
    expect(fromDraft(quality, toDraft(quality, ["FULL_HD", "UHD_4K"]))).toEqual({ value: ["UHD_4K", "FULL_HD"] });
  });
  it('sends a list in the order of the schema', () => {
    const list = field('l', 'list', { options: [option('a'), option('b'), option('c')] });
    expect(fromDraft(list, ['"c"', '"a"'])).toEqual({ value: ['a', 'c'] });
    expect(fromDraft(field('free', 'list'), ' x \n\n y ')).toEqual({ value: ['x', 'y'] });
  });
  it('reads numbers with a comma and rejects what the type forbids', () => {
    expect(fromDraft(field('d', 'decimal'), '1,5')).toEqual({ value: 1.5 });
    expect(fromDraft(field('i', 'integer'), '1.5')).toEqual({ problem: 'errInteger' });
    expect(fromDraft(field('i', 'integer'), 'ten')).toEqual({ problem: 'errNumber' });
    expect(fromDraft(field('i', 'integer'), ' ')).toEqual({ problem: 'errRequired' });
  });
  it('parses JSON', () => {
    expect(fromDraft(field('j', 'json'), '{"a":[1]}')).toEqual({ value: { a: [1] } });
    expect(fromDraft(field('j', 'json'), '{')).toEqual({ problem: 'errJson' });
  });
});

describe('the line under a section', () => {
  const option = (value: string | number, ru: string) => ({ value, label: label(ru) });
  const playback = [field('a', 'boolean', { section: 'PLAYBACK' }), field('q', 'choice', { section: 'PLAYBACK', options: [option('FULL_HD', '1080p')] }),
    field('v', 'list', { section: 'PLAYBACK', options: [option('DUB', 'Дубляж'), option('MVO', 'ПМ')] }), field('n', 'choice', { section: 'PLAYBACK', options: [option(5, '5')] })];
  const connections: Connections = { torrServer: 'connecting', search: 'connecting', sync: 'notConfigured' };
  const line = (item: SettingSection, list: SettingField[], stored: Record<string, any>, extra: Partial<SettingsValues> = {}, links = connections) =>
    sectionSubtitle(item, list, { revision: 1, values: stored, secrets: {}, ...extra }, links, 'ru');
  it('names the chosen options of the first choice fields, never a raw code', () => {
    expect(line(section('PLAYBACK'), playback, { a: true, q: 'FULL_HD', v: ['DUB', 'MVO'], n: 5 })).toEqual({ text: '1080p · Дубляж, ПМ', warning: false });
  });
  it('gives a number the name of its field', () => {
    expect(line(section('X'), [field('n', 'choice', { section: 'X', options: [option(5, '5')] })], { n: 5 })).toEqual({ text: 'n: 5', warning: false });
  });
  it('warns when the TV says action is needed', () => {
    expect(line(section('TORRSERVER', { status: 'passwordRequired' }), [], {})).toEqual({ text: 'Нужен пароль', warning: true });
    expect(line(section('SEARCH'), [], {}, {}, { ...connections, search: 'notConfigured' })).toEqual({ text: 'Не настроено', warning: true });
    const secret = field('p', 'secret', { section: 'TORRSERVER' });
    expect(line(section('TORRSERVER'), [secret], {}, { secrets: { p: { set: false, needsReentry: true } } })).toEqual({ text: 'Нужно ввести пароль заново', warning: true });
  });
  it('tells the sync connection, which is optional', () => {
    expect(line(section('SYNC'), [], {})).toEqual({ text: 'Не подключена', warning: false });
    expect(line(section('SYNC'), [], {}, {}, { ...connections, sync: 'connected' })).toEqual({ text: 'Подключено', warning: false });
  });
  it('falls back to typed values, then to field names, then to nothing', () => {
    expect(line(section('TORRSERVER'), [field('u', 'address', { section: 'TORRSERVER' })], { u: 'http://tv/' })).toEqual({ text: 'http://tv/', warning: false });
    expect(line(section('CATALOG'), [field('Прокси', 'address', { section: 'CATALOG' })], { Прокси: '' })).toEqual({ text: 'Прокси', warning: false });
    expect(line(section('SEARCH'), [], {})).toBeNull();
  });
});

describe('connecting the cloud', () => {
  const connected = async (reply: unknown) => {
    const { api, calls } = fakeApi(() => reply);
    const sync = new SyncController(api);
    const tab = { go: vi.fn(), close: vi.fn() };
    await sync.connect(tab);
    return { sync, tab, calls };
  };
  it('opens the provider page and keeps the code', async () => {
    const { sync, tab, calls } = await connected({ authorizationUrl: 'https://example.test/device', userCode: 'AB-CD' });
    expect(calls[0]).toMatchObject({ type: 'sync.connect', args: { providerId: 'google-drive' } });
    expect(tab.go).toHaveBeenCalledWith('https://example.test/device');
    expect(sync.state.result?.userCode).toBe('AB-CD');
  });
  it('closes the empty tab when there is nothing to open', async () => {
    expect((await connected({})).tab.close).toHaveBeenCalled();
    const failed = await connected(new CommandFailure('NOT_CONFIGURED'));
    expect(failed.tab.close).toHaveBeenCalled();
    expect(failed.sync.state.failure?.code).toBe('NOT_CONFIGURED');
  });
  it('opens only https pages', () => {
    expect(signInUrl('javascript:alert(1)')).toBeNull();
    expect(signInUrl('http://example.test/')).toBeNull();
    expect(signInUrl('nonsense')).toBeNull();
    expect(signInUrl('https://example.test/device')).toBe('https://example.test/device');
  });
});
