/** Review W8/A55, P1: a launch that is still waiting must die with the profile it was started in. */
import { describe, expect, it, vi } from 'vitest';
import idle from '../../fixtures/v1/snapshots/idle.json';
import { loadMedia, openRelease, releaseFiles } from '../screens/releases/logic';
import type { CommandType, Operation, StateSnapshot } from '../protocol/v1';
import { createApi, sessionKey } from './api';
import { Launcher } from './launch';
import { deferred, fakeApi, release, summary, tick } from './testing';

const files = { infoHash: 'hash', files: [{ fileId: 'main', path: 'film.mkv', sizeBytes: 1 }] };
/** The real API, launcher and release flow over a transport whose answers the test controls. */
function app() {
  const sent: { type: CommandType; revision?: number; answer: ReturnType<typeof deferred<any>> }[] = [];
  const state: { snapshot?: StateSnapshot } = { snapshot: structuredClone(idle) as unknown as StateSnapshot };
  const cache = new Map<string, unknown>();
  const operation = vi.fn<(id: string) => Promise<Operation>>();
  const api = createApi({
    state, operation, refresh: async () => {},
    command: ((type: CommandType, _args: unknown, extra: { expectedProfileRevision?: number }) => {
      const answer = deferred<any>(); sent.push({ type, revision: extra.expectedProfileRevision, answer }); return answer.promise;
    }) as never,
  }, async () => {});
  const launcher = new Launcher(() => `${sessionKey(state.snapshot)}|/releases`);
  const go = vi.fn();
  const tap = (releaseId = 'r') => launcher.run(releaseId, alive => openRelease({ api, cache, go }, summary(1), release(releaseId), alive));
  /** What the client does: the new snapshot is in place and the cache is empty. */
  const moveOn = (change: 'profile' | 'revision' | 'restart' | 'revoked') => {
    const next = structuredClone(state.snapshot!);
    if (change === 'profile') { next.profile.activeId = 'another'; next.profile.revision++; }
    if (change === 'revision') next.profile.revision++;
    if (change === 'restart') next.epoch = 'restarted';
    state.snapshot = change === 'revoked' ? undefined : next;
    cache.clear();
  };
  const types = () => sent.map(command => command.type);
  return { api, cache, go, launcher, operation, sent, state, tap, moveOn, types };
}

describe('a pending launch and the session', () => {
  it.each(['profile', 'revision', 'restart', 'revoked'] as const)('%s changes while files are read: nothing is launched or cached, the lock is free', async change => {
    const { cache, go, launcher, sent, tap, moveOn, types } = app();
    const done = tap(); await tick();
    expect(types()).toEqual(['releases.files']);
    moveOn(change);
    sent[0].answer.resolve({ id: '1', result: files }); await done; await tick();
    expect(types()).toEqual(['releases.files']);
    expect([...cache.keys()].filter(key => key.startsWith('files:'))).toEqual([]);
    expect(go).not.toHaveBeenCalled();
    expect(launcher.state).toEqual({ busy: null, error: null });
  });
  it('frees the button for the new profile before the old answer arrives', async () => {
    const { sent, tap, moveOn, types, launcher } = app();
    void tap(); await tick(); moveOn('profile');
    void tap(); await tick();
    expect(types()).toEqual(['releases.files', 'releases.files']);
    expect(sent[1].revision).toBe(idle.profile.revision + 1);
    // The old answer neither releases the new lock nor launches anything.
    sent[0].answer.resolve({ id: '1', result: files }); await tick();
    expect(launcher.state.busy).toBe('r');
    expect(types()).toHaveLength(2);
    sent[1].answer.resolve({ id: '2', result: files }); await tick();
    expect(types()).toEqual(['releases.files', 'releases.files', 'play.release']);
  });
  it('launches with the revision of the tap when nothing changed', async () => {
    const { sent, tap, go } = app();
    const done = tap(); await tick(); sent[0].answer.resolve({ id: '1', result: files }); await tick();
    expect(sent[1]).toMatchObject({ type: 'play.release', revision: idle.profile.revision });
    sent[1].answer.resolve({ id: '2', operationId: 'op' }); await done;
    expect(go).toHaveBeenCalledWith('/now');
  });
  it('does not open "Now" when the profile moved while the launch was being accepted', async () => {
    const { sent, tap, moveOn, go, launcher } = app();
    const done = tap(); await tick(); sent[0].answer.resolve({ id: '1', result: files }); await tick();
    moveOn('profile');
    sent[1].answer.resolve({ id: '2', operationId: 'op' }); await done;
    expect(go).not.toHaveBeenCalled();
    expect(launcher.state).toEqual({ busy: null, error: null });
  });
  it('a pinned chain refuses to send after the session moved, whatever the caller checks', async () => {
    const { api, moveOn, sent } = app();
    const chain = api.pin(); moveOn('profile');
    await expect(chain.send('play.auto', { mediaKey: 'tmdb:movie:1' })).rejects.toMatchObject({ code: 'CANCELLED' });
    await expect(chain.pin().run('catalog.details', { mediaKey: 'tmdb:movie:1' })).rejects.toMatchObject({ code: 'CANCELLED' });
    expect(sent).toHaveLength(0);
  });
  it('stops polling an operation of the previous profile', async () => {
    const { api, sent, operation, moveOn } = app();
    // A second poll would answer "cancelled" too, so only the call count tells the guard apart.
    operation.mockImplementationOnce(async () => { moveOn('profile'); return { operationId: 'op', state: 'running' }; })
      .mockResolvedValue({ operationId: 'op', state: 'failed', error: { code: 'INTERNAL', message: 'polled again' } });
    const search = api.run('releases.search', { mediaKey: 'tmdb:movie:1' });
    sent[0].answer.resolve({ id: '1', operationId: 'op' });
    await expect(search).rejects.toMatchObject({ code: 'CANCELLED' });
    expect(operation).toHaveBeenCalledTimes(1);
  });
  it('lets a profile command return the session it has just changed', async () => {
    const { api, sent, moveOn } = app();
    const switched = api.run('profiles.switch', { profileId: 'another' });
    moveOn('profile');
    sent[0].answer.resolve({ id: '1', result: { profile: { activeId: 'another', revision: 9, profiles: [] } } });
    await expect(switched).resolves.toMatchObject({ profile: { activeId: 'another' } });
  });
});

/** The reviewer's own reproduction: only the cache is emptied between request and answer. */
describe('a cleared cache', () => {
  it('gets no late file list and no launch', async () => {
    const { api, calls, types } = fakeApi();
    const cache = new Map<string, unknown>(); const go = vi.fn();
    const done = openRelease({ api, cache, go }, summary(1), release('r'), () => true);
    cache.clear();
    calls[0].answer.resolve(files);
    await expect(done).rejects.toMatchObject({ code: 'CANCELLED' });
    expect(types()).toEqual(['releases.files']);
    expect(cache.size).toBe(0);
    expect(go).not.toHaveBeenCalled();
  });
  it.each([
    ['file list', (api: ReturnType<typeof fakeApi>['api'], cache: Map<string, unknown>) => releaseFiles(api, cache, { mediaKey: 'tmdb:movie:1', sourceId: 's', releaseId: 'r' }), files],
    ['title', (api: ReturnType<typeof fakeApi>['api'], cache: Map<string, unknown>) => loadMedia(api, cache, 'tmdb:movie:1'), { details: { media: summary(1) } }],
  ])('gets no late %s', async (_name, load, answer) => {
    const { api, calls } = fakeApi();
    const cache = new Map<string, unknown>();
    const done = load(api, cache);
    cache.clear();
    calls[0].answer.resolve(answer);
    await expect(done).rejects.toMatchObject({ code: 'CANCELLED' });
    expect(cache.size).toBe(0);
  });
});
