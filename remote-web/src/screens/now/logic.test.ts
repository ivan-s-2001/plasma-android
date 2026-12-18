import { afterEach, describe, expect, it, vi } from 'vitest';
import idle from '../../../fixtures/v1/snapshots/idle.json';
import { CommandFailure, createApi } from '../../components/api';
import { fakeApi } from '../../components/testing';
import type { CommandType, StateSnapshot } from '../../protocol/v1';
import { fraction, PlayerController, Scrubber, SEEK_HOLD_MS, thumbPosition } from './logic';

afterEach(() => vi.useRealTimers());

describe('the scrubber', () => {
  const shown = (scrubber: Scrubber, live: number) => thumbPosition(scrubber.state, live);
  it('is not overwritten by position events while dragged', () => {
    const scrubber = new Scrubber();
    scrubber.move(600_000);
    expect(shown(scrubber, 10_000)).toBe(600_000);
    // Even a position that happens to be near the finger does not take the thumb away.
    expect(shown(scrubber, 600_500)).toBe(600_000);
    scrubber.move(700_000); expect(shown(scrubber, 11_000)).toBe(700_000);
  });
  it('seeks on release and stays there until the TV arrives', () => {
    vi.useFakeTimers();
    const scrubber = new Scrubber();
    scrubber.move(600_000);
    expect(scrubber.release()).toBe(600_000);
    // A position sent before the seek took effect.
    expect(shown(scrubber, 11_000)).toBe(600_000);
    expect(shown(scrubber, 601_000)).toBe(601_000);
  });
  it('gives up the target after a while or when the TV refuses', () => {
    vi.useFakeTimers();
    const scrubber = new Scrubber();
    scrubber.move(600_000); scrubber.release();
    vi.advanceTimersByTime(SEEK_HOLD_MS);
    expect(shown(scrubber, 12_000)).toBe(12_000);
    scrubber.move(600_000); scrubber.release(); scrubber.settle();
    expect(shown(scrubber, 13_000)).toBe(13_000);
  });
  it('sends nothing without a drag', () => {
    const scrubber = new Scrubber();
    expect(scrubber.release()).toBeNull();
    scrubber.move(5); scrubber.cancel();
    expect(scrubber.release()).toBeNull();
    expect(shown(scrubber, 9)).toBe(9);
  });
  it('survives an unknown duration', () => {
    expect(fraction(5, 0)).toBe(0); expect(fraction(15, 10)).toBe(1); expect(fraction(-1, 10)).toBe(0);
  });
});

/** The real API over a transport that records what would go on the wire. */
function wired(answer: object = { result: { applied: true } }) {
  const sent: { type: CommandType; args: any; extra: any }[] = [];
  const state = { snapshot: structuredClone(idle) as unknown as StateSnapshot };
  const api = createApi({
    state, operation: async () => { throw new Error('unused'); }, refresh: async () => {},
    command: (async (type: CommandType, args: unknown, extra: unknown) => { sent.push({ type, args, extra }); return { id: '1', ...answer }; }) as never,
  });
  return { sent, api, revision: idle.profile.revision };
}

describe('player commands', () => {
  it('adds confirmed: true to "stop" only', async () => {
    const { sent, api, revision } = wired();
    const player = new PlayerController(api, () => {});
    await player.send('s', 'pause');
    await player.send('s', 'stop');
    expect(sent.map(command => command.extra)).toEqual([{ expectedProfileRevision: revision }, { expectedProfileRevision: revision, confirmed: true }]);
    expect(sent[1].args).toEqual({ sessionId: 's', action: 'stop' });
  });
  it('carries the operand of the action', async () => {
    const { sent, api } = wired();
    const player = new PlayerController(api, () => {});
    await player.send('s', 'seekBy', { offsetMs: -10_000 });
    await player.send('s', 'subtitles', { trackId: null });
    expect(sent.map(command => command.args)).toEqual([{ sessionId: 's', action: 'seekBy', offsetMs: -10_000 }, { sessionId: 's', action: 'subtitles', trackId: null }]);
  });
  it('takes a new snapshot for a stale session, silently', async () => {
    const refresh = vi.fn();
    const { api } = wired({ error: { code: 'STALE_PLAYBACK_SESSION', message: 'stale' } });
    const player = new PlayerController(api, refresh);
    await expect(player.send('old', 'pause')).resolves.toBe(false);
    expect(refresh).toHaveBeenCalled();
    expect(player.state).toEqual({ busy: null, failure: null, notice: null });
  });
  it('explains a missing next episode and a player that is not ready', async () => {
    vi.useFakeTimers();
    const missing = new PlayerController(wired({ error: { code: 'NOT_FOUND', message: 'x' } }).api, () => {});
    await missing.send('s', 'next'); expect(missing.state.notice).toBe('noNext');
    vi.advanceTimersByTime(10_000); expect(missing.state.notice).toBeNull();
    const early = new PlayerController(wired({ result: { applied: false } }).api, () => {});
    await expect(early.send('s', 'play')).resolves.toBe(false);
    expect(early.state.notice).toBe('notReady');
  });
  it('holds a second pause but not a second seek', async () => {
    const { api, calls } = fakeApi();
    const player = new PlayerController(api, () => {});
    void player.send('s', 'pause'); void player.send('s', 'pause'); void player.send('s', 'stop');
    void player.send('s', 'seekBy', { offsetMs: 1 }); void player.send('s', 'seekBy', { offsetMs: 1 });
    expect(calls.map(call => call.args.action)).toEqual(['pause', 'seekBy', 'seekBy']);
    calls[0].answer.reject(new CommandFailure('OFFLINE')); await Promise.resolve(); await Promise.resolve();
    expect(player.state).toMatchObject({ busy: null, failure: { code: 'OFFLINE' } });
  });
});
