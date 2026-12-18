import { expect, it } from 'vitest';
import { fixtures, validateFixture, matches } from '../scripts/validate-fixtures.mjs';
for (const { path, value } of fixtures()) it(`A50 runtime contract: ${path}`, () => expect(validateFixture(path, value)).toBe(true));
it('pairing bodies use one credential and errors have no command id', () => {
  expect(validateFixture('pair/code.request.json', { code: '12345' })).toBe(false);
  expect(validateFixture('pair/code.request.json', { code: '123456', token: '<placeholder>' })).toBe(false);
  expect(validateFixture('pair/token.request.json', { token: '' })).toBe(false);
  expect(validateFixture('pair/invalid.response.json', { id: 'command-id', error: { code: 'UNAUTHORIZED', message: 'UNAUTHORIZED' } })).toBe(false);
});
it('rejects malformed nested fields rather than only checking top-level keys', () => {
  expect(matches({ profile: {}, epoch: 'a', sequence: 0 }, 'StateSnapshot')).toBe(false);
  const { path, value } = fixtures().find(f => f.path === 'commands/catalog.search.request.json');
  expect(validateFixture(path, { ...value, args: { query: 123 } })).toBe(false);
});
it('reads one-line interface declarations (A53 search servers)', () => {
  expect(matches({ id: 'builtin.jac.red', name: null }, 'SearchServersArgs')).toBe(true);
  expect(matches({ id: 5 }, 'SearchServersArgs')).toBe(false);
  const server = { id: 'a', name: 'b', url: 'u', serverType: 'JACRED', builtin: false, enabled: true, position: 0, keyStatus: { set: true } };
  expect(matches({ servers: [server], sourceId: null, status: 'connected' }, 'SearchServersResult')).toBe(true);
  expect(matches({ servers: [{ ...server, keyStatus: { set: 'yes' } }] }, 'SearchServersResult')).toBe(false);
});
