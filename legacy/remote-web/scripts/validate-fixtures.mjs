import { readFileSync, readdirSync } from 'node:fs';
const protocol = readFileSync(new URL('../src/protocol/v1.ts', import.meta.url), 'utf8');
// One-line interface declarations (A53) are rewritten into the multiline shape the field regex reads.
const inline = [...protocol.matchAll(/export interface (\w+) \{([^\n]*?)\}/g)].map(([, name, body]) =>
  [name, body.split(';').map(field => field.trim()).filter(Boolean).map(field => `  ${field};`).join('\n')]);
const multiline = [...protocol.matchAll(/export interface (\w+) \{\n([\s\S]*?)^\}/gm)].map(([, name, body]) => [name, body]);
const interfaces = new Map([...inline, ...multiline]);
const aliases = new Map([...protocol.matchAll(/export type (\w+) = ([^;]+);/g)].map(([, name, body]) => [name, body]));
const commandTypes = new Map([...interfaces.get('CommandMap').matchAll(/"([^"]+)": \{ args: (\w+); result: (\w+) \}/g)].map(([, name, args, result]) => [name, { args, result }]));
const eventTypes = new Map([...interfaces.get('EventMap').matchAll(/"([^"]+)": (\w+);/g)].map(([, name, data]) => [name, data]));
function object(value) { return value !== null && typeof value === 'object' && !Array.isArray(value); }
/** Small fail-closed interpreter of A50's data type subset; reads the actual contract,
 * so fixture drift is caught at runtime without adding a schema library. */
export function matches(value, expression) {
  const type = expression.trim();
  if (type.includes(' | ')) return type.split(' | ').some(t => matches(value, t));
  if (type === 'null') return value === null;
  if (type === 'string' || type === 'boolean') return typeof value === type;
  if (type === 'number') return typeof value === 'number' && Number.isFinite(value) && Math.abs(value) <= Number.MAX_SAFE_INTEGER;
  if (/^".*"$/.test(type)) return value === JSON.parse(type);
  if (type.endsWith('[]')) return Array.isArray(value) && value.every(x => matches(x, type.slice(0, -2)));
  if (type.startsWith('Array<')) return Array.isArray(value) && value.every(x => matches(x, type.slice(6, -1)));
  if (type.startsWith('Record<')) return object(value) && Object.values(value).every(x => matches(x, type.slice(type.indexOf(',') + 1, -1)));
  if (type === 'JsonObject') return object(value) && Object.values(value).every(x => matches(x, 'JsonValue'));
  if (type === 'OperationResult') return object(value) && commandTypes.has(value.commandType) && matches(value.result, commandTypes.get(value.commandType).result);
  if (interfaces.has(type)) {
    if (!object(value)) return false;
    const fields = [...interfaces.get(type).matchAll(/^\s+(\w+)(\?)?: ([^;]+);/gm)];
    return fields.every(([, key, optional, fieldType]) => optional && value[key] === undefined || matches(value[key], fieldType));
  }
  if (aliases.has(type)) return matches(value, aliases.get(type));
  throw new Error(`Unsupported contract expression: ${type}`);
}
export function validateFixture(path, value) {
  const group = path.split('/')[0];
  if (group === 'pair') {
    if (path === 'pair/code.request.json') return matches(value, 'PairCodeRequest') && /^\d{6}$/.test(value.code) && !('token' in value);
    if (path === 'pair/token.request.json') return matches(value, 'PairTokenRequest') && value.token.length > 0 && !('code' in value);
    if (path === 'pair/success.response.json') return matches(value, 'PairResponse');
    return matches(value, 'PairErrorResponse');
  }
  if (group === 'snapshots') return matches(value, 'StateSnapshot');
  if (group === 'events') return object(value) && eventTypes.has(value.type) && matches(value.data, eventTypes.get(value.type)) && (value.type === 'session.revoked' ? value.epoch === undefined && value.sequence === undefined : matches(value.epoch, 'string') && matches(value.sequence, 'number'));
  if (group === 'operations') return matches(value, 'Operation');
  if (group === 'commands' && path.endsWith('.request.json')) return object(value) && /^[\da-f-]{36}$/i.test(value.id) && commandTypes.has(value.type) && matches(value.args, commandTypes.get(value.type).args) && (value.confirmed === undefined || matches(value.confirmed, 'boolean')) && (value.expectedProfileRevision === undefined || matches(value.expectedProfileRevision, 'number'));
  if (group === 'commands' && path.endsWith('.response.json')) {
    const type = path.slice('commands/'.length, -'.response.json'.length);
    return object(value) && matches(value.id, 'string') && commandTypes.has(type) && matches(value.result, commandTypes.get(type).result);
  }
  if (group === 'errors') return object(value) && matches(value.id, 'string | null') && matches(value.error, 'RemoteError');
  if (group === 'outcomes') return object(value) && matches(value.id, 'string') && matches(value.operationId, 'string');
  throw new Error(`Unknown fixture ${path}`);
}
export function fixtures() {
  const root = new URL('../fixtures/v1/', import.meta.url);
  return readdirSync(root, { recursive: true }).filter(p => p.endsWith('.json')).map(path => ({ path, value: JSON.parse(readFileSync(new URL(path, root), 'utf8')) }));
}
