import { describe, expect, it, vi } from 'vitest';
import { CommandFailure } from '../../components/api';
import { fakeApi, release, summary, tick } from '../../components/testing';
import type { ReleaseFile } from '../../protocol/v1';
import { filterReleases, openRelease, qualitiesOf, qualityLabel, releaseFiles, releaseTags, ReleasesController, startsAtOnce, targetKey, voicesOf } from './logic';

const items = [
  release('a', { quality: '1080', voices: ['Дубляж'], seeds: 10, sizeBytes: 300 }),
  release('b', { quality: '2160p', voices: ['Оригинал'], seeds: 0, sizeBytes: 900 }),
  release('c', { tags: ['720p'], seeds: 50, sizeBytes: 100 }),
  release('d', { quality: '1080p', voices: ['Дубляж', 'ПМ'] }),
];
const order = (list: typeof items) => list.map(item => item.releaseId).join('');

describe('filters and order', () => {
  it('normalises quality from the TV and from tags', () => {
    expect(['2160', '4k', 'UHD', '1080', '1080p', '720', 'CAM'].map(qualityLabel)).toEqual(['4K', '4K', '4K', '1080p', '1080p', '720p', 'CAM']);
    expect(qualitiesOf(items)).toEqual(['4K', '1080p', '720p']);
    expect(voicesOf(items)).toEqual(['Дубляж', 'Оригинал', 'ПМ']);
  });
  it('filters by quality and voice together', () => {
    expect(order(filterReleases(items, { quality: '1080p', voice: null, sort: 'source' }))).toBe('ad');
    expect(order(filterReleases(items, { quality: '1080p', voice: 'ПМ', sort: 'source' }))).toBe('d');
    expect(order(filterReleases(items, { quality: '720p', voice: 'Дубляж', sort: 'source' }))).toBe('');
  });
  it('sorts by seeders and size with unknown values last, or keeps the server order', () => {
    const all = { quality: null, voice: null };
    expect(order(filterReleases(items, { ...all, sort: 'seeds' }))).toBe('cabd');
    expect(order(filterReleases(items, { ...all, sort: 'size' }))).toBe('bacd');
    expect(order(filterReleases(items, { ...all, sort: 'source' }))).toBe('abcd');
    expect(order(items)).toBe('abcd');
  });
});

describe('tags (design system 8.6)', () => {
  const unknown = { quality: '?q', voice: '?v' };
  const view = (extra: Parameters<typeof release>[1]) => releaseTags(release('r', extra), unknown).map(tag => `${tag.kind}:${tag.text}`);
  it('orders ready labels and does not repeat quality or voices', () => {
    expect(view({ tags: ['СТ', 'Дубляж', 'WEB-DL', '1080p', 'HDR10', 'IMAX'], quality: '1080p', voices: ['Дубляж'] }))
      .toEqual(['quality:1080p', 'feature:HDR10', 'feature:IMAX', 'video:WEB-DL', 'audio:Дубляж', 'subtitles:СТ']);
  });
  it('builds tags from quality and voices when the TV sends no labels', () => {
    expect(view({ quality: '2160', voices: ['LostFilm', 'Оригинал'] })).toEqual(['quality:4K', 'audio:LostFilm', 'original:Оригинал']);
  });
  it('keeps a studio name that is both a label and a voice', () => {
    expect(view({ tags: ['1080p', 'WEB-DL', 'LostFilm'], voices: ['LostFilm'] })).toEqual(['quality:1080p', 'video:WEB-DL', 'audio:LostFilm']);
  });
  it('shows three tracks and counts the rest; names what is unknown', () => {
    expect(view({ voices: ['A', 'B', 'C', 'D', 'E'] })).toEqual(['unknown:?q', 'audio:A', 'audio:B', 'audio:C', 'video:+2']);
    expect(view({})).toEqual(['unknown:?q', 'unknown:?v']);
  });
});

describe('tap on a release', () => {
  const file = (fileId: string, episode?: number): ReleaseFile => ({ fileId, path: `${fileId}.mkv`, sizeBytes: 1, ...(episode ? { episode: { season: 1, episode } } : {}) });
  it('only a one-file film starts at once', () => {
    expect(startsAtOnce('movie', [file('a')])).toBe(true);
    expect(startsAtOnce('movie', [file('a'), file('b')])).toBe(false);
    expect(startsAtOnce('movie', [])).toBe(false);
    expect(startsAtOnce('tv', [file('a')])).toBe(false);
  });
  function setup(files: ReleaseFile[]) {
    const fake = fakeApi(type => type === 'releases.files' ? { infoHash: 'hash', files } : { operationId: 'op' });
    const cache = new Map<string, unknown>(); const go = vi.fn();
    return { ...fake, cache, go };
  }
  it('plays the single file of a film with its ids kept apart', async () => {
    const { api, calls, cache, go } = setup([file('engine-1')]);
    await openRelease({ api, cache, go }, summary(1), release('r', { infoHash: 'other' }), () => true);
    expect(calls.map(call => call.type)).toEqual(['releases.files', 'play.release']);
    expect(calls[1].args).toEqual({ mediaKey: 'tmdb:movie:1', sourceId: 'source', releaseId: 'r', infoHash: 'hash', fileId: 'engine-1' });
    expect(go).toHaveBeenCalledExactlyOnceWith('/now');
  });
  it('opens the file list for several files and reads it once', async () => {
    const { api, types, cache, go } = setup([file('a'), file('b')]);
    for (let i = 0; i < 2; i++) await openRelease({ api, cache, go }, summary(1), release('r'), () => true);
    expect(types()).toEqual(['releases.files']);
    expect(go).toHaveBeenCalledWith('/search/title/tmdb%3Amovie%3A1/files/source/r');
  });
  it('opens a series list without reading files first', async () => {
    const { api, calls, cache, go } = setup([]);
    await openRelease({ api, cache, go }, summary(2, 'tv'), release('r'), () => true);
    expect(calls).toHaveLength(0);
    expect(go).toHaveBeenCalledOnce();
  });
  it('sends nothing after the person has left', async () => {
    const { api, types, cache, go } = setup([file('a')]);
    await openRelease({ api, cache, go }, summary(1), release('r'), () => false);
    expect(types()).toEqual(['releases.files']);
    expect(go).not.toHaveBeenCalled();
  });
});

describe('release identity (review W8/A55, P2)', () => {
  const a = { mediaKey: 'tmdb:movie:1', sourceId: 'a', releaseId: 'same' };
  const others = [{ ...a, sourceId: 'b' }, { ...a, mediaKey: 'tmdb:movie:2' }];
  it('reads the files of every source and title, though the release ids are equal', async () => {
    const { api, calls } = fakeApi((_type, args) => ({ infoHash: `${args.mediaKey}/${args.sourceId}`, files: [] }));
    const cache = new Map<string, unknown>();
    for (const target of [a, ...others]) await expect(releaseFiles(api, cache, target)).resolves.toMatchObject({ infoHash: `${target.mediaKey}/${target.sourceId}` });
    await expect(releaseFiles(api, cache, a)).resolves.toMatchObject({ infoHash: 'tmdb:movie:1/a' });
    expect(calls.map(call => call.args)).toEqual([a, ...others]);
  });
  it('keeps the keys apart even when ids contain the separators', () => {
    const keys = [a, ...others, { ...a, sourceId: 'a","x', releaseId: 'y' }, { ...a, sourceId: 'a', releaseId: 'x","y' }].map(target => targetKey('files', target));
    expect(new Set(keys).size).toBe(keys.length);
    expect(targetKey('release', a)).not.toBe(targetKey('files', a));
  });
  it('plays the file of the tapped source', async () => {
    const { api, calls } = fakeApi((type, args) => type === 'releases.files' ? { infoHash: args.sourceId, files: [{ fileId: `file-${args.sourceId}`, path: 'f', sizeBytes: 1 }] } : { operationId: 'op' });
    const deps = { api, cache: new Map<string, unknown>(), go: vi.fn() };
    for (const sourceId of ['a', 'b']) await openRelease(deps, summary(1), release('same', { sourceId }), () => true);
    expect(calls.filter(call => call.type === 'play.release').map(call => call.args)).toMatchObject([{ sourceId: 'a', fileId: 'file-a', infoHash: 'a' }, { sourceId: 'b', fileId: 'file-b', infoHash: 'b' }]);
  });
});

describe('release search', () => {
  function setup() {
    const fake = fakeApi();
    const cache = new Map<string, unknown>([['media:tmdb:movie:1', summary(1)]]);
    const controller = new ReleasesController(fake.api, cache, 'releases:tmdb:movie:1', 'tmdb:movie:1');
    cache.set('releases:tmdb:movie:1', controller);
    return { ...fake, cache, controller };
  }
  const servers = (sourceId?: string) => ({ servers: [{ id: 'source', name: 'jac.red' }, { id: 'own', name: 'Свой' }], ...(sourceId ? { sourceId } : {}) });
  it('starts once, however often the screen is opened', async () => {
    const { controller, calls } = setup();
    controller.start(); controller.start(); await tick();
    expect(calls).toHaveLength(1);
    calls[0].answer.resolve({ items }); await tick();
    controller.start();
    expect(calls.map(call => call.type)).toEqual(['releases.search', 'search.servers.list']);
    calls[1].answer.resolve(servers()); await tick();
    expect(controller.state).toMatchObject({ phase: 'done', server: { id: 'source', name: 'jac.red', pinnedId: null } });
  });
  it('names a pinned server and survives a TV without the server list', async () => {
    const { controller, calls } = setup();
    controller.start(); await tick(); calls[0].answer.resolve({ items: [release('a', { sourceId: 'own' })] }); await tick(); calls[1].answer.resolve(servers('own')); await tick();
    expect(controller.state.server).toEqual({ id: 'own', name: 'Свой', pinnedId: 'own', pinnedName: 'Свой', oneTimeId: null });
    void controller.search(); await tick(); calls[2].answer.resolve({ items: [] }); await tick(); calls[3].answer.reject(new CommandFailure('UNSUPPORTED')); await tick();
    expect(controller.state.phase).toBe('done');
  });
  it('runs a one-time search on the chosen server without changing the TV mode', async () => {
    const { controller, calls } = setup();
    controller.start(); await tick(); calls[0].answer.resolve({ items }); await tick(); calls[1].answer.resolve(servers()); await tick();
    void controller.pickSource('own');
    expect(calls[2]).toMatchObject({ type: 'releases.search', args: { mediaKey: 'tmdb:movie:1', sourceId: 'own' } });
    calls[2].answer.resolve({ items: [release('a', { sourceId: 'own' })] }); await tick();
    calls[3].answer.resolve(servers()); await tick();
    expect(controller.state.server).toEqual({ id: 'own', name: 'Свой', pinnedId: null, pinnedName: null, oneTimeId: 'own' });
    expect(calls.some(call => call.type === 'search.servers.select')).toBe(false);
  });
  it('saves the chosen source on the TV only when remember is explicit', async () => {
    const { controller, calls } = setup();
    controller.start(); await tick(); calls[0].answer.resolve({ items }); await tick(); calls[1].answer.resolve(servers()); await tick();
    void controller.pickSource('own', true);
    expect(calls[2]).toMatchObject({ type: 'search.servers.select', args: { id: 'own' } });
    calls[2].answer.resolve(servers('own')); await tick();
    expect(calls[3]).toMatchObject({ type: 'releases.search', args: { mediaKey: 'tmdb:movie:1' } });
    calls[3].answer.resolve({ items: [release('a', { sourceId: 'own' })] }); await tick();
    calls[4].answer.resolve(servers('own')); await tick();
    expect(controller.state.server).toEqual({ id: 'own', name: 'Свой', pinnedId: 'own', pinnedName: 'Свой', oneTimeId: null });
  });
  it('returns from a one-time server to Auto without changing TV settings', async () => {
    const { controller, calls } = setup();
    controller.start(); await tick(); calls[0].answer.resolve({ items }); await tick(); calls[1].answer.resolve(servers()); await tick();
    void controller.pickSource('own');
    calls[2].answer.resolve({ items: [release('a', { sourceId: 'own' })] }); await tick();
    calls[3].answer.resolve(servers()); await tick();
    void controller.pickSource(null);
    expect(calls[4]).toMatchObject({ type: 'releases.search', args: { mediaKey: 'tmdb:movie:1' } });
    expect(calls[4].args.sourceId).toBeUndefined();
    calls[4].answer.resolve({ items }); await tick();
    calls[5].answer.resolve(servers()); await tick();
    expect(controller.state.server).toMatchObject({ id: 'source', pinnedId: null, oneTimeId: null });
  });
  it('switches a pinned TV back to Auto only when Auto is picked with remember, like the TV', async () => {
    const { controller, calls } = setup();
    controller.start(); await tick(); calls[0].answer.resolve({ items }); await tick(); calls[1].answer.resolve(servers('source')); await tick();
    void controller.pickSource('source'); // already the active pinned source on a done search: nothing is sent
    expect(calls).toHaveLength(2);
    void controller.pickSource(null, true);
    expect(calls[2]).toMatchObject({ type: 'search.servers.select', args: { id: null } });
    calls[2].answer.resolve(servers()); await tick();
    expect(calls[3].type).toBe('releases.search');
    calls[3].answer.resolve({ items }); await tick();
    calls[4].answer.resolve(servers()); await tick();
    expect(controller.state.server).toMatchObject({ pinnedId: null, oneTimeId: null });
  });
  it('sends nothing when Auto is picked without remember while a server is pinned', async () => {
    const { controller, calls } = setup();
    controller.start(); await tick(); calls[0].answer.resolve({ items }); await tick(); calls[1].answer.resolve(servers('source')); await tick();
    // One-time "Auto" is not expressible while a server is pinned: the TV inherits the mode.
    void controller.pickSource(null);
    expect(calls).toHaveLength(2);
    expect(controller.state.sourceFailure).toBeNull();
    expect(controller.state.server).toMatchObject({ pinnedId: 'source' });
  });
  it('reports a refused selection and keeps the results', async () => {
    const { controller, calls } = setup();
    controller.start(); await tick(); calls[0].answer.resolve({ items }); await tick(); calls[1].answer.resolve(servers()); await tick();
    void controller.pickSource('own', true);
    calls[2].answer.reject(new CommandFailure('BAD_REQUEST')); await tick();
    expect(controller.state.sourceFailure?.code).toBe('BAD_REQUEST');
    expect(controller.state.items).toHaveLength(items.length);
  });
  it('reports the reason, still loads pinned server info, and retries', async () => {
    const { controller, calls } = setup();
    controller.start(); await tick(); calls[0].answer.reject(new CommandFailure('UNREACHABLE', 'jac.red не отвечает')); await tick();
    expect(controller.state).toMatchObject({ phase: 'failed', failure: { detail: 'jac.red не отвечает' } });
    expect(calls[1].type).toBe('search.servers.list');
    calls[1].answer.resolve(servers('own')); await tick();
    expect(controller.state.server.pinnedId).toBe('own');
    void controller.search(); await tick();
    expect(controller.state).toMatchObject({ phase: 'searching', failure: null });
  });
  it('drops filters whose values are gone', async () => {
    const { controller, calls } = setup();
    controller.setFilters({ quality: '4K', voice: 'Дубляж', sort: 'size' });
    controller.start(); await tick(); calls[0].answer.resolve({ items: [items[0]] }); await tick();
    expect(controller.state.filters).toEqual({ quality: null, voice: 'Дубляж', sort: 'size' });
  });
  it('ignores an answer after a profile switch cleared the cache', async () => {
    const { controller, calls, cache } = setup();
    controller.start(); await tick(); cache.clear(); calls[0].answer.resolve({ items }); await tick();
    expect(controller.state.items).toEqual([]);
    expect(cache.size).toBe(0);
  });
});
