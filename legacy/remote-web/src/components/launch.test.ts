import { describe, expect, it, vi } from 'vitest';
import { CommandFailure } from './api';
import { Launcher } from './launch';
import { deferred } from './testing';

function setup() {
  let path = '/card';
  const launcher = new Launcher(() => path);
  return { launcher, move: (next: string) => { path = next; launcher.leave(); } };
}
describe('launch lock', () => {
  it('ignores a second tap while the first command is pending', async () => {
    const { launcher } = setup();
    const answer = deferred<void>();
    const task = vi.fn(() => answer.promise);
    const first = launcher.run('auto', task);
    expect(launcher.state.busy).toBe('auto');
    expect(await launcher.run('auto', task)).toBe(false);
    expect(await launcher.run('other', task)).toBe(false);
    answer.resolve(); await first;
    expect(task).toHaveBeenCalledTimes(1);
    expect(launcher.state).toEqual({ busy: null, error: null });
    expect(await launcher.run('auto', async () => {})).toBe(true);
  });
  it('shows the failure and frees the button', async () => {
    const { launcher, move } = setup();
    await launcher.run('auto', async () => { throw new CommandFailure('NOT_CONFIGURED', 'No server'); });
    expect(launcher.state.busy).toBeNull();
    expect(launcher.state.error).toMatchObject({ code: 'NOT_CONFIGURED' });
    move('/elsewhere');
    expect(launcher.state.error).toBeNull();
  });
  it('a launch left behind stops being alive, reports nothing and does not block another', async () => {
    const { launcher, move } = setup();
    const answer = deferred<void>();
    let alive!: () => boolean;
    const old = launcher.run('files', async check => { alive = check; await answer.promise; });
    move('/other');
    expect(alive()).toBe(false);
    expect(launcher.state.busy).toBeNull();
    const next = deferred<void>();
    const second = launcher.run('auto', () => next.promise);
    answer.reject(new CommandFailure('TIMEOUT')); await old;
    expect(launcher.state).toEqual({ busy: 'auto', error: null });
    next.resolve(); await second;
    expect(launcher.state.busy).toBeNull();
  });
  it('coming back does not revive an abandoned launch or keep the button locked', async () => {
    const { launcher, move } = setup();
    const answer = deferred<void>();
    let alive!: () => boolean;
    const old = launcher.run('files', async check => { alive = check; await answer.promise; });
    move('/other'); move('/card');
    expect(alive()).toBe(false);
    expect(await launcher.run('files', async () => {})).toBe(true);
    answer.resolve(); await old;
  });
  it('a remount drops a pending launch and gives the reason only then', async () => {
    const { launcher } = setup();
    launcher.abandon(new CommandFailure('PROFILE_CHANGED'));
    expect(launcher.state).toEqual({ busy: null, error: null });
    const answer = deferred<void>();
    let alive!: () => boolean;
    const task = launcher.run('files', async check => { alive = check; await answer.promise; });
    launcher.abandon(new CommandFailure('PROFILE_CHANGED'));
    expect(alive()).toBe(false);
    expect(launcher.state).toMatchObject({ busy: null, error: { code: 'PROFILE_CHANGED' } });
    answer.resolve(); await task;
    expect(launcher.state.error).toMatchObject({ code: 'PROFILE_CHANGED' });
  });
  it('a sheet on the same screen keeps the launch', async () => {
    const { launcher, move } = setup();
    const answer = deferred<void>();
    let alive!: () => boolean;
    const task = launcher.run('files', async check => { alive = check; await answer.promise; });
    move('/card');
    expect(alive()).toBe(true);
    expect(launcher.state.busy).toBe('files');
    answer.resolve(); await task;
  });
});
