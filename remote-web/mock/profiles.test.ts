import { expect, it } from 'vitest';
import { createTv } from './tv';
import { snapshot as initial } from './data';

it('profile mutations require confirmation and preserve language, PIN and last-profile rules', () => {
  let snapshot = structuredClone(initial);
  const tv = createTv({ scenario: () => 'demo', snapshot: () => snapshot, emit: patch => { snapshot = { ...snapshot, ...patch }; } });
  const args = { name: 'Новый профиль', color: 'sky', language: 'en-US', newPin: '1234' };
  expect(tv.command('profiles.create', args, false)).toMatchObject({ error: { code: 'CONFIRMATION_REQUIRED' } });
  const revision = snapshot.profile.revision;
  tv.command('profiles.create', args, true);
  expect(snapshot.profile.revision).toBe(revision + 1);
  const profile = snapshot.profile.profiles.at(-1)!;
  expect(profile.hasPin).toBe(true);
  expect(tv.command('profiles.update', { profileId: profile.id, name: 'Имя', color: 'rose' }, true)).toMatchObject({ error: { code: 'PIN_INCORRECT' } });
  tv.command('profiles.update', { profileId: profile.id, name: 'Имя', color: 'rose', pin: '1234' }, true);
  expect(snapshot.profile.profiles.at(-1)).toMatchObject({ name: 'Имя', color: 'rose', language: 'en-US' });
  tv.command('profiles.clearPin', { profileId: profile.id }, true);
  expect(snapshot.profile.profiles.at(-1)?.hasPin).toBe(false);
  tv.command('profiles.delete', { profileId: profile.id }, true);
  expect(snapshot.profile.profiles.some(item => item.id === profile.id)).toBe(false);
  snapshot.profile.profiles = [snapshot.profile.profiles[0]];
  expect(tv.command('profiles.delete', { profileId: snapshot.profile.profiles[0].id }, true)).toMatchObject({ error: { code: 'LAST_PROFILE' } });
});
