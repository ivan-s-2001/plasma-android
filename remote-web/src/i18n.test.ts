import { expect, it } from 'vitest';
import { messages } from './i18n';
import { route } from './router';
it('RU/EN have identical nonempty keys', () => {
  expect(Object.keys(messages.ru).sort()).toEqual(Object.keys(messages.en).sort());
  expect(Object.values(messages).flatMap(Object.values).every(Boolean)).toBe(true);
});
it('preserves nested routes', () => { expect(route('/settings/profile')).toEqual({ tab: 'settings', nested: 'profile' }); });
