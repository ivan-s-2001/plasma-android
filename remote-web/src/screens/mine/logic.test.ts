import { afterEach, describe, expect, it, vi } from 'vitest';
import { CommandFailure } from '../../components/api';
import { fakeApi, tick } from '../../components/testing';
import type { LibraryItem, WatchProgress } from '../../protocol/v1';
import { continueLine, itemKey, LibraryList, markActions, MineController, rowCaption } from './logic';

const movie = (id: number, extra: Partial<LibraryItem> = {}): LibraryItem => ({ media: { mediaKey: `tmdb:movie:${id}`, type: 'movie', title: `M${id}`, year: 2024 }, ...extra });
const episode = (id: number, number: number, extra: Partial<LibraryItem> = {}): LibraryItem => ({ media: { mediaKey: `tmdb:tv:${id}`, type: 'tv', title: `S${id}` }, episode: { season: 2, episode: number }, ...extra });
const page = (items: LibraryItem[], number = 1, totalPages = 1) => ({ items, page: number, totalPages });
const progress = (extra: Partial<WatchProgress> = {}): WatchProgress => ({ positionMs: 3_600_000, durationMs: 9_660_000, watched: false, ...extra });
afterEach(() => vi.useRealTimers());

describe('a library list', () => {
  it('loads further pages without repeating rows', async () => {
    const { api, calls } = fakeApi((_type, args) => args.page === 1 ? page([movie(1), movie(2)], 1, 2) : page([movie(2), movie(3)], 2, 2));
    const list = new LibraryList(api, 'library.favorites');
    await list.reload(); await list.more(); await list.more();
    expect(list.state.items.map(itemKey)).toEqual(['tmdb:movie:1', 'tmdb:movie:2', 'tmdb:movie:3']);
    expect(calls).toHaveLength(2);
  });
  it('re-reads the loaded pages in place when the library changes, only while shown', async () => {
    vi.useFakeTimers();
    let title = 1;
    const { api, calls } = fakeApi(() => page([movie(title++)]));
    const list = new LibraryList(api, 'library.history');
    await list.reload();
    list.outdate(); await vi.advanceTimersByTimeAsync(2_000);
    expect(calls).toHaveLength(1);
    const seen: number[] = [];
    const stop = list.subscribe(state => seen.push(state.items.length));
    await vi.advanceTimersByTimeAsync(2_000);
    expect(list.state.items[0].media.title).toBe('M2');
    // The old rows never disappeared.
    expect(seen).not.toContain(0);
    stop();
  });
  it('keeps the rows when a further page fails and asks again on demand', async () => {
    let fail = true;
    const { api } = fakeApi((_type, args) => args.page === 1 ? page([movie(1)], 1, 2) : fail ? new CommandFailure('UNREACHABLE') : page([movie(2)], 2, 2));
    const list = new LibraryList(api, 'library.history');
    await list.reload(); await list.more(); await list.more();
    expect(list.state).toMatchObject({ failure: { code: 'UNREACHABLE' } });
    expect(list.state.items).toHaveLength(1);
    fail = false; await list.more(true);
    expect(list.state.items).toHaveLength(2);
  });
});

describe('history actions', () => {
  it('removes with confirmed: true and the episode, and drops the row at once', async () => {
    const { api } = fakeApi(type => type === 'library.history' ? page([episode(1, 3), movie(2)]) : type === 'history.remove' ? { removed: true } : page([]));
    const run = vi.spyOn(api, 'run');
    const mine = new MineController(api);
    await mine.history.reload();
    await mine.remove(mine.history.state.items[0]);
    expect(run).toHaveBeenCalledWith('history.remove', { mediaKey: 'tmdb:tv:1', episode: { season: 2, episode: 3 } }, { confirmed: true });
    expect(mine.history.state.items.map(itemKey)).toEqual(['tmdb:movie:2']);
  });
  it('keeps the row when the TV refuses', async () => {
    const { api } = fakeApi(type => type === 'library.history' ? page([movie(2)]) : new CommandFailure('OFFLINE'));
    const mine = new MineController(api);
    await mine.history.reload(); await mine.remove(mine.history.state.items[0]);
    expect(mine.history.state.items).toHaveLength(1);
    expect(mine.state).toMatchObject({ pending: null, actionFailure: { code: 'OFFLINE' } });
  });
  it('marks watched without a confirmation, one action at a time', async () => {
    const { api, calls } = fakeApi();
    const mine = new MineController(api);
    void mine.mark(movie(1), true); void mine.mark(movie(2), true); await tick();
    expect(calls.map(call => [call.type, call.args])).toEqual([['history.markWatched', { mediaKey: 'tmdb:movie:1', watched: true }]]);
  });
  it('offers what can be done with a row', () => {
    expect(markActions(movie(1))).toEqual([true]);
    expect(markActions(movie(1, { media: { ...movie(1).media, progress: progress({ watched: true }) } }))).toEqual([false]);
    expect(markActions(episode(1, 1))).toEqual([true, false]);
    expect(markActions({ media: episode(1, 1).media })).toEqual([]);
  });
});

describe('captions', () => {
  const now = new Date(2026, 11, 1, 12).getTime();
  it('announces a new episode with how long ago it aired', () => {
    expect(continueLine(episode(1, 1, { newEpisodes: 1, episodeAirDate: '2026-11-28' }), 'ru', now)).toBe('С2 Э1 · вышла 3 дня назад');
    expect(continueLine(episode(1, 1, { newEpisodes: 1 }), 'ru', now)).toBe('С2 Э1 · Новая серия');
  });
  it('tells the remaining time, or offers the next episode', () => {
    expect(continueLine(movie(1, { media: { ...movie(1).media, progress: progress() } }), 'ru', now)).toBe('Ещё 1 ч 41 мин');
    const started = episode(1, 4, { media: { ...episode(1, 4).media, progress: progress() } });
    expect(continueLine(started, 'ru', now)).toBe('С2 Э4 · ещё 1 ч 41 мин');
    expect(continueLine(episode(1, 4), 'ru', now)).toBe('Следующая серия · С2 Э4');
    expect(continueLine(episode(1, 4), 'en', now)).toBe('Next episode · S2 E4');
  });
  it('describes a row of favourites and of history', () => {
    expect(rowCaption(movie(1, { addedAtMs: Date.UTC(2026, 10, 18, 12) }), 'favorites', 'ru')).toBe('Фильм · 2024 · добавлено 18 ноября');
    expect(rowCaption(episode(1, 2, { newEpisodes: 1 }), 'favorites', 'ru')).toBe('Сериал · вышла новая серия');
    expect(rowCaption(episode(1, 2), 'history', 'ru')).toBe('Сериал · С2 Э2');
  });
});
