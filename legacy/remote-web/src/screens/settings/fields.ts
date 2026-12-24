/** The generic half of the settings: everything here is derived from `settings.schema`, no key is named. */
import { messages, type Language } from '../../i18n';
import type { ConnectionReason, Connections, JsonValue, LocalizedText, SettingField, SettingOption, SettingSection, SettingsValues } from '../../protocol/v1';

export type ControlKind = 'switch' | 'select' | 'checks' | 'number' | 'text' | 'address' | 'lines' | 'json' | 'secret' | 'readonly';
/** What a control holds: option keys are the JSON of the option value, so that 5 and "5" differ. */
export type Draft = boolean | string | string[];
export type FieldProblem = 'errRequired' | 'errNumber' | 'errInteger' | 'errRange' | 'errJson' | 'errRejected';

export const local = (text: LocalizedText, language: Language) => text[language] || text.ru || text.en;
export const optionKey = (value: JsonValue) => JSON.stringify(value);

export function controlOf(field: SettingField): ControlKind {
  if (field.isSecret || field.type === 'secret') return 'secret';
  if (!field.remoteWritable) return 'readonly';
  switch (field.type) {
    case 'boolean': return 'switch';
    case 'choice': return field.options.length ? 'select' : 'text';
    case 'list': return field.options.length ? 'checks' : 'lines';
    case 'integer': case 'decimal': return 'number';
    default: return field.type;
  }
}
const asText = (value: JsonValue | undefined) => value === undefined || value === null ? '' : typeof value === 'object' ? JSON.stringify(value) : String(value);

/** The options offered, including a stored value the schema does not list. */
export function optionsOf(field: SettingField, value: JsonValue | undefined): SettingOption[] {
  const stored = Array.isArray(value) ? value : value === undefined || value === null ? [] : [value];
  const unknown = stored.filter(item => !field.options.some(option => optionKey(option.value) === optionKey(item)));
  return [...field.options, ...unknown.map((item): SettingOption => ({ value: item as SettingOption['value'], label: { ru: asText(item), en: asText(item) } }))];
}
export function toDraft(field: SettingField, value: JsonValue | undefined): Draft {
  switch (controlOf(field)) {
    case 'switch': return value === true;
    case 'select': return value === undefined || value === null ? '' : optionKey(value);
    case 'checks': return Array.isArray(value) ? value.map(optionKey) : [];
    case 'lines': return Array.isArray(value) ? value.map(asText).join('\n') : '';
    case 'json': return value === undefined || value === null ? '' : JSON.stringify(value, null, 2);
    default: return asText(value);
  }
}
export function sameDraft(a: Draft, b: Draft): boolean {
  if (Array.isArray(a) && Array.isArray(b)) return a.length === b.length && a.every(item => b.includes(item));
  return a === b;
}
/** The value for `settings.update`, or the reason it cannot be sent. The TV checks it again. */
export function fromDraft(field: SettingField, draft: Draft, stored?: JsonValue): { value: JsonValue; problem?: never } | { problem: FieldProblem; value?: never } {
  const options = optionsOf(field, stored);
  switch (controlOf(field)) {
    case 'switch': return { value: draft === true };
    case 'select': {
      const option = options.find(item => optionKey(item.value) === draft);
      return option ? { value: option.value } : { problem: 'errRequired' };
    }
    // The order of the schema, as the TV stores it.
    case 'checks': return { value: options.filter(item => (draft as string[]).includes(optionKey(item.value))).map(item => item.value) };
    case 'lines': return { value: String(draft).split('\n').map(line => line.trim()).filter(Boolean) };
    case 'number': {
      const text = String(draft).trim().replace(',', '.');
      if (!text) return { problem: 'errRequired' };
      const number = Number(text);
      if (!Number.isFinite(number)) return { problem: 'errNumber' };
      if (field.type === 'integer' && !Number.isSafeInteger(number)) return { problem: 'errInteger' };
      if (field.minimum != null && number < field.minimum || field.maximum != null && number > field.maximum) return { problem: 'errRange' };
      return { value: number };
    }
    case 'json': {
      try { return { value: JSON.parse(String(draft)) as JsonValue }; } catch { return { problem: 'errJson' }; }
    }
    case 'address': return { value: String(draft).trim() };
    default: return { value: String(draft) };
  }
}

export const REASONS: Record<ConnectionReason, keyof typeof messages.ru> = {
  ok: 'reasonOk', passwordRequired: 'reasonPasswordRequired', invalidCredentials: 'reasonInvalidCredentials',
  notConfigured: 'reasonNotConfigured', unreachable: 'reasonUnreachable', timeout: 'reasonTimeout', unsupported: 'reasonUnsupported',
};
/** Short forms for the section list. */
const SHORT: Record<ConnectionReason, keyof typeof messages.ru> = {
  ok: 'statusConnected', passwordRequired: 'statusPassword', invalidCredentials: 'statusCredentials',
  notConfigured: 'statusNotConfigured', unreachable: 'statusUnreachable', timeout: 'statusTimeout', unsupported: 'statusUnsupported',
};
/** Sections the TV also reports a live connection for. */
const CONNECTIONS: Record<string, keyof Connections> = { TORRSERVER: 'torrServer', SEARCH: 'search', SYNC: 'sync' };

export interface Subtitle { text: string; warning: boolean }

function valueText(field: SettingField, value: JsonValue | undefined, language: Language): string {
  if (value === undefined || value === null || value === '') return '';
  const label = (item: JsonValue) => { const option = field.options.find(entry => optionKey(entry.value) === optionKey(item)); return option ? local(option.label, language) : asText(item); };
  if (Array.isArray(value)) return value.map(label).join(', ');
  // A bare number says nothing without the name of its field.
  const text = label(value);
  return typeof value === 'number' ? `${local(field.label, language)}: ${text}` : text;
}
/** The line under a section name: what needs action, else the connection, else the chosen values. */
export function sectionSubtitle(section: SettingSection, fields: SettingField[], settings: SettingsValues, connections: Connections | undefined, language: Language): Subtitle | null {
  const words = messages[language];
  const own = fields.filter(field => field.section === section.id);
  if (own.some(field => settings.secrets[field.key]?.needsReentry)) return { text: words.secretReentry, warning: true };
  if (section.status && section.status !== 'ok') return { text: words[SHORT[section.status]], warning: true };
  const link = connections?.[CONNECTIONS[section.id]];
  if (link === 'unreachable') return { text: words.statusUnreachable, warning: true };
  if (CONNECTIONS[section.id] === 'sync' && link) {
    return { text: words[link === 'connected' ? 'statusConnected' : link === 'connecting' ? 'statusConnecting' : 'syncNotConnected'], warning: false };
  }
  if (link === 'notConfigured') return { text: words.statusNotConfigured, warning: true };
  if (section.status === 'ok' || link === 'connected') return { text: words.statusConnected, warning: false };
  const plain = own.filter(field => !field.isSecret);
  const pick = (kinds: ControlKind[]) => plain.filter(field => kinds.includes(controlOf(field)))
    .map(field => valueText(field, settings.values[field.key], language)).filter(Boolean).slice(0, 2);
  let parts = pick(['select', 'checks']);
  if (!parts.length) parts = pick(['text', 'address', 'number']);
  if (!parts.length) parts = own.slice(0, 2).map(field => local(field.label, language));
  return parts.length ? { text: parts.join(' · '), warning: false } : null;
}
