import { afterEach, describe, expect, it, vi } from 'vitest';
import { CommandFailure } from '../../components/api';
import { fakeApi, tick } from '../../components/testing';
import type { ProfileSnapshot } from '../../protocol/v1';
import { ProfileController } from './logic';

const snapshot = (): ProfileSnapshot => ({ activeId: 'a', revision: 1, profiles: [
  { id: 'a', name: 'Профиль 1', color: 'lavender', hasPin: false }, { id: 'b', name: 'Аня', color: 'mint', hasPin: true }, { id: 'c', name: 'Миша', color: 'peach', hasPin: false },
] });
function sheet(reply?: () => unknown) {
  const fake = fakeApi(reply && (() => reply()));
  const current = snapshot();
  const refresh = vi.fn();
  const controller = new ProfileController(fake.api, { snapshot: () => current, refresh });
  return { ...fake, controller, refresh };
}
afterEach(() => vi.useRealTimers());

describe('the PIN of a switch', () => {
  it('takes four digits and nothing else', () => {
    const { controller } = sheet();
    controller.select('b'); controller.setPin('1a2-3 456');
    expect(controller.state.pin).toBe('1234');
  });
  it('allows the switch only for another profile with a complete PIN', () => {
    const { controller } = sheet();
    expect(controller.ready).toBe(false);
    controller.select('a'); expect(controller.ready).toBe(false);
    controller.select('c'); expect(controller.ready).toBe(true);
    controller.select('b'); controller.setPin('123'); expect(controller.ready).toBe(false);
    controller.setPin('1234'); expect(controller.ready).toBe(true);
  });
  it('sends the PIN only for a protected profile', async () => {
    const protect = sheet(() => ({}));
    protect.controller.select('b'); protect.controller.setPin('1234'); await protect.controller.submit();
    expect(protect.calls[0]).toMatchObject({ type: 'profiles.switch', args: { profileId: 'b', pin: '1234' } });
    const open = sheet(() => ({}));
    open.controller.select('c'); await open.controller.submit();
    expect(open.calls[0].args).toEqual({ profileId: 'c' });
  });
  it('is emptied after an accepted switch', async () => {
    const { controller, refresh } = sheet(() => ({}));
    controller.select('b'); controller.setPin('1234');
    await expect(controller.submit()).resolves.toBe(true);
    expect(controller.state.pin).toBe('');
    expect(refresh).toHaveBeenCalled();
  });
  it('is emptied after a wrong answer, which keeps the sheet', async () => {
    const { controller } = sheet(() => new CommandFailure('PIN_INCORRECT'));
    controller.select('b'); controller.setPin('9999');
    await expect(controller.submit()).resolves.toBe(false);
    expect(controller.state).toMatchObject({ pin: '', busy: false, failure: { code: 'PIN_INCORRECT' } });
    controller.setPin('1');
    expect(controller.state.failure).toBeNull();
  });
  // The shell closes the sheet when the TV changes the profile or the list, which disposes it.
  it('is emptied when another profile is picked or the sheet closes', () => {
    const { controller } = sheet();
    controller.select('b'); controller.setPin('12'); controller.select('c'); expect(controller.state.pin).toBe('');
    controller.select('b'); controller.setPin('34'); controller.dispose(); expect(controller.state.pin).toBe('');
  });
  it('writes nothing after the sheet closed', async () => {
    const { controller, calls } = sheet();
    controller.select('b'); controller.setPin('1234');
    const done = controller.submit(); controller.dispose();
    calls[0].answer.reject(new CommandFailure('PIN_INCORRECT'));
    await expect(done).resolves.toBe(false);
    expect(controller.state).toMatchObject({ pin: '', failure: null });
  });
  it('sends one switch for a double tap', async () => {
    const { controller, calls } = sheet();
    controller.select('c'); void controller.submit(); void controller.submit(); await tick();
    expect(calls).toHaveLength(1);
  });
});

describe('refusals', () => {
  it('counts a lock down and then allows another attempt', async () => {
    vi.useFakeTimers();
    const { controller } = sheet(() => new CommandFailure('PIN_LOCKED', undefined, 3_000));
    controller.select('b'); controller.setPin('1234'); await controller.submit();
    expect(controller.state).toMatchObject({ lockedMs: 3_000, pin: '' });
    controller.setPin('1111'); expect(controller.state.pin).toBe('');
    await vi.advanceTimersByTimeAsync(1_000); expect(controller.state.lockedMs).toBe(2_000);
    // The lock belongs to its profile.
    controller.select('c'); expect(controller.state.lockedMs).toBe(0);
    controller.select('b'); expect(controller.state.lockedMs).toBe(2_000);
    await vi.advanceTimersByTimeAsync(2_000);
    expect(controller.state).toMatchObject({ lockedMs: 0, failure: null });
    controller.setPin('1234'); expect(controller.ready).toBe(true);
  });
  it('shows that the TV does not allow switching', async () => {
    const { controller } = sheet(() => new CommandFailure('UNSUPPORTED'));
    controller.select('c'); await expect(controller.submit()).resolves.toBe(false);
    expect(controller.state.failure?.code).toBe('UNSUPPORTED');
  });
});
