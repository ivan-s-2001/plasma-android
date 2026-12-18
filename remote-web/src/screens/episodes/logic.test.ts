import { describe, expect, it } from 'vitest';
import { fakeApi, release, summary, tick } from '../../components/testing';
import type { Episode, ReleaseFile } from '../../protocol/v1';
import { targetKey } from '../releases/logic';
import { EpisodesController, fileRows, initialSeason, releaseSubtitle, seasonsOf, unmatched } from './logic';

const progress = (updatedAtMs: number, watched = false) => ({ positionMs: 10, durationMs: 100, watched, updatedAtMs });
const file = (fileId: string, season?: number, episode?: number, at?: number): ReleaseFile => ({
  fileId, path: `Folder\\Sub/${fileId}.mkv`, sizeBytes: 5,
  ...(season !== undefined ? { episode: { season, episode: episode! } } : {}), ...(at ? { progress: progress(at) } : {}),
});
const files = [file('b', 2, 1, 10), file('special', 0, 1), file('a2', 1, 2, 20), file('a1', 1, 1), file('extra')];

describe('files of a release', () => {
  it('orders seasons with specials last and separates unmatched files', () => {
    expect(seasonsOf(files)).toEqual([1, 2, 0]);
    expect(unmatched(files).map(item => item.fileId)).toEqual(['extra']);
  });
  it('opens the season watched most recently', () => {
    expect(initialSeason(files)).toBe(1);
    expect(initialSeason([file('x', 1, 1), file('y', 2, 1, 50)])).toBe(2);
    expect(initialSeason([file('x', 3, 1), file('y', 2, 1)])).toBe(2);
    expect(initialSeason([file('x')])).toBeNull();
  });
  it('joins catalogue titles by episode, keeps file ids and prefers the newer progress', () => {
    const episodes: Episode[] = [{ ref: { season: 1, episode: 2 }, title: 'Второй', durationMs: 7, progress: progress(30, true) }];
    const rows = fileRows(files, episodes, 1);
    expect(rows.map(row => [row.fileId, row.title])).toEqual([['a1', 'a1.mkv'], ['a2', 'Второй']]);
    expect(rows[1]).toMatchObject({ durationMs: 7, sizeBytes: 5, progress: { watched: true }, ref: { season: 1, episode: 2 } });
    expect(fileRows(files, undefined, null)).toMatchObject([{ fileId: 'extra', title: 'extra.mkv', ref: null }]);
  });
  it('names the release in the subtitle, or only the title without it', () => {
    const media = { ...summary(1, 'tv'), title: 'Одни из нас' };
    expect(releaseSubtitle(media, release('r', { tags: ['1080p', 'WEB-DL'], quality: '1080', voices: ['LostFilm'] }))).toBe('Одни из нас · WEB-DL 1080p · LostFilm');
    expect(releaseSubtitle(media, null)).toBe('Одни из нас');
  });
});

describe('episodes screen', () => {
  it('takes the release card of its own source and title', () => {
    const target = { mediaKey: 'tmdb:tv:1', sourceId: 'b', releaseId: 'same' };
    const cache = new Map<string, unknown>([
      [targetKey('release', { ...target, sourceId: 'a' }), release('same', { sourceId: 'a' })],
      [targetKey('release', target), release('same', { sourceId: 'b' })],
    ]);
    expect(new EpisodesController(fakeApi().api, cache, target).state.release?.sourceId).toBe('b');
    expect(new EpisodesController(fakeApi().api, cache, { ...target, mediaKey: 'tmdb:tv:2' }).state.release).toBeNull();
  });
  it('loads files, the chosen season and keeps the list when titles fail', async () => {
    const target = { mediaKey: 'tmdb:tv:1', sourceId: 's', releaseId: 'r' };
    const { api, calls } = fakeApi();
    const controller = new EpisodesController(api, new Map(), target);
    void controller.load(); void controller.load(); await tick();
    expect(calls.map(call => call.type).sort()).toEqual(['catalog.details', 'releases.files']);
    const of = (type: string) => calls.find(call => call.type === type)!;
    expect(of('releases.files').args).toEqual(target);
    of('catalog.details').answer.resolve({ details: { media: summary(1, 'tv') } }); of('releases.files').answer.resolve({ infoHash: 'h', files }); await tick();
    expect(controller.state.season).toBe(1);
    expect(calls[2]).toMatchObject({ type: 'catalog.season', args: { season: 1 } });
    calls[2].answer.reject(new Error('x')); await tick();
    expect(controller.state).toMatchObject({ failure: null, result: { infoHash: 'h' } });
    controller.selectSeason(2);
    expect(calls[3].args.season).toBe(2);
  });
});
