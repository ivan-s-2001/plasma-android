/** Every field type of `settings.schema` through the real components, compiled for server rendering. */
import solid from '@solidjs/vite-plugin';
import { fileURLToPath } from 'node:url';
import { createServer, type ViteDevServer } from 'vite';
import { afterAll, beforeAll, describe, expect, it, vi } from 'vitest';
import schema from '../../../fixtures/v1/commands/settings.schema.response.json';
import type { SettingField, SettingType } from '../../protocol/v1';
import { controlOf, toDraft } from './fields';

const fields = schema.result.fields as unknown as SettingField[];
let server: ViteDevServer;
let draw: (component: string, props: object) => Promise<string>;

beforeAll(async () => {
  server = await createServer({ configFile: false, root: fileURLToPath(new URL('../../..', import.meta.url)), appType: 'custom', logLevel: 'silent', plugins: [solid({ ssr: true })], server: { middlewareMode: true, hmr: false, ws: false } });
  const web = await server.ssrLoadModule('@solidjs/web');
  const core = await server.ssrLoadModule('solid-js');
  // The language of the phone, read once when the dictionary loads.
  vi.stubGlobal('localStorage', { getItem: () => 'ru' });
  draw = async (component, props) => {
    const loaded = (await server.ssrLoadModule(`/src/screens/settings/${component}.tsx`)).default;
    return web.renderToString(() => core.createComponent(loaded, props));
  };
}, 30_000);
afterAll(async () => { vi.unstubAllGlobals(); await server?.close(); });

const field = (type: SettingType, extra: Partial<SettingField> = {}) => ({ ...fields.find(item => item.type === type)!, ...extra });
const control = (item: SettingField, value?: unknown, extra: object = {}) =>
  draw('FieldControl', { field: item, draft: toDraft(item, value as never), stored: value, onEdit: () => {}, ...extra });

describe('a form field by its type', () => {
  it('knows a control for every type of the protocol', () => {
    expect(fields.map(item => item.type).sort()).toEqual(['address', 'boolean', 'choice', 'decimal', 'integer', 'json', 'list', 'secret', 'text']);
    expect(Object.fromEntries(fields.map(item => [item.type, controlOf(item)]))).toEqual({
      text: 'text', boolean: 'switch', integer: 'number', decimal: 'number', choice: 'select', secret: 'secret', list: 'lines', address: 'address', json: 'json',
    });
  });
  it('text: an input with the stored value, label and description', async () => {
    const html = await control(field('text'), 'stored text');
    expect(html).toMatch(/<input[^>]+value="stored text"/);
    expect(html).toContain('fixture-ru');
    expect(html).toContain('Прокси получит ключ TMDB; используйте https');
  });
  it('boolean: a switch that says whether it is on', async () => {
    expect(await control(field('boolean'), true)).toMatch(/role="switch"[^>]+aria-checked="true"/);
    expect(await control(field('boolean'), false)).toMatch(/role="switch"[^>]+aria-checked="false"/);
  });
  it('integer and decimal: a digit keyboard and the allowed range', async () => {
    const integer = await control(field('integer'), 5);
    expect(integer).toContain('inputmode="numeric"');
    expect(integer).toContain('От 1 до 10');
    expect(await control(field('decimal'), 1.5)).toMatch(/inputmode="decimal"[^>]+value="1.5"/);
  });
  it('choice: the options with their names, the stored one chosen', async () => {
    const html = await control(field('choice'), 'fixture');
    expect(html).toMatch(/<select/);
    expect(html).toMatch(/<option[^>]*selected[^>]*>(<!--[^>]*-->)?Вариант/);
  });
  it('choice: a stored value the schema does not list is still shown', async () => {
    expect(await control(field('choice'), 'newer')).toMatch(/<option[^>]*selected[^>]*>(<!--[^>]*-->)?newer/);
  });
  it('list: checkboxes for known options, lines otherwise', async () => {
    const checks = await control(field('list', { options: [{ value: 'a', label: { ru: 'Первый', en: 'First' } }, { value: 'b', label: { ru: 'Второй', en: 'Second' } }] }), ['b']);
    expect(checks.match(/type="checkbox"/g)).toHaveLength(2);
    expect(checks.match(/<input[^>]*\schecked/g)).toHaveLength(1);
    expect(checks).toContain('Второй');
    const lines = await control(field('list'), ['one', 'two']);
    expect(lines).toContain('<textarea');
    expect(lines).toContain('По одному значению в строке');
  });
  it('address: a URL keyboard without capital letters', async () => {
    const html = await control(field('address'), 'http://192.0.2.1:8090/');
    expect(html).toContain('inputmode="url"');
    expect(html).toContain('autocapitalize="off"');
  });
  it('json: a text area', async () => {
    expect(await control(field('json'), { a: 1 })).toMatch(/<textarea[^>]+class="input code/);
  });
  it('a problem is told at its field', async () => {
    const html = await control(field('integer'), 5, { problem: 'errRange' });
    expect(html).toContain('aria-invalid="true"');
    expect(html).toContain('Допустимо от 1 до 10');
  });
  it('a field the phone may not write is shown without a control', async () => {
    const html = await control(field('text', { remoteWritable: false }), 'fixed');
    expect(html).not.toContain('<input');
    expect(html).toContain('fixed');
  });
});

describe('the secret field', () => {
  const secret = (props: object) => draw('SecretField', { field: field('secret'), typed: '', replacing: false, onType: () => {}, onReplace: () => {}, onClear: () => {}, ...props });
  it('unset: a masked empty input and the promise not to send it back', async () => {
    const html = await secret({ status: { set: false } });
    expect(html).toMatch(/<input[^>]+type="password"/);
    expect(html).toMatch(/placeholder="(•|&#8226;){8}"/);
    expect(html).toContain('value=""');
    expect(html).toContain('Обратно на телефон он не передаётся');
    expect(html).not.toContain('Очистить');
  });
  it('set: "set · replace" with "Clear" and no input at all', async () => {
    const html = await secret({ status: { set: true } });
    expect(html).not.toContain('<input');
    expect(html).toContain('✓ Задан');
    expect(html).toContain('заменить');
    expect(html).toContain('Очистить');
  });
  it('detached by a new address: asks to enter it again', async () => {
    const html = await secret({ status: { set: false, needsReentry: true } });
    expect(html).toContain('Нужно ввести пароль заново');
    expect(html).toContain('type="password"');
  });
});
