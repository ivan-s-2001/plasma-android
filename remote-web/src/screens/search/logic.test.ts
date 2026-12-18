import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { CommandFailure } from '../../components/api';
import { fakeApi, summary, tick } from '../../components/testing';
import { DEBOUNCE_MS, SearchController } from './logic';

beforeEach(() => vi.useFakeTimers());
afterEach(() => vi.useRealTimers());
const page = (ids: number[], number = 1, totalPages = 1) => ({ items: ids.map(id => summary(id)), page: number, totalPages });
const ids = (controller: SearchController) => controller.state.items.map(item => Number(item.mediaKey.split(':')[2]));
const catalog = (calls: ReturnType<typeof fakeApi>['calls']) => calls.filter(call => call.type !== 'catalog.genres');

describe('search', () => {
  it('browses with genre and order, searches text without them', async () => {
    const { api, calls } = fakeApi();
    const controller = new SearchController(api);
    controller.start();
    expect(catalog(calls)[0]).toMatchObject({ type: 'catalog.browse', args: { type: 'movie', sort: 'FOR_YOU', page: 1 } });
    expect(catalog(calls)[0].args).not.toHaveProperty('genre');
    controller.setGenre('18'); controller.setSort('RATING');
    expect(catalog(calls).at(-1)!.args).toEqual({ type: 'movie', sort: 'RATING', page: 1, genre: '18' });
    controller.setQuery('  космос '); await vi.advanceTimersByTimeAsync(DEBOUNCE_MS);
    expect(catalog(calls).at(-1)).toMatchObject({ type: 'catalog.search', args: { query: 'космос', type: 'movie', page: 1 } });
    controller.setType('tv');
    expect(controller.state.genre).toBeNull();
    expect(calls.at(-1)).toMatchObject({ type: 'catalog.genres', args: { type: 'tv' } });
  });
  it('waits for a pause in typing and ignores a space', async () => {
    const { api, calls } = fakeApi();
    const controller = new SearchController(api);
    for (const text of ['к', 'ко', 'кос']) { controller.setQuery(text); await vi.advanceTimersByTimeAsync(DEBOUNCE_MS - 1); }
    expect(calls).toHaveLength(0);
    await vi.advanceTimersByTimeAsync(1);
    expect(calls).toHaveLength(1);
    controller.setQuery('кос '); controller.submit();
    expect(calls).toHaveLength(1);
  });
  it('never lets a stale answer or error replace the newer search', async () => {
    const { api, calls } = fakeApi();
    const controller = new SearchController(api);
    controller.setQuery('первый'); controller.submit();
    controller.setQuery('второй'); controller.submit();
    controller.setQuery('третий'); controller.submit();
    calls[2].answer.resolve(page([3])); await tick();
    calls[0].answer.resolve(page([1])); calls[1].answer.reject(new CommandFailure('TIMEOUT')); await tick();
    expect(ids(controller)).toEqual([3]);
    expect(controller.state).toMatchObject({ failure: null, loading: null });
  });
  it('appends pages without duplicates and drops a page that arrives after a new query', async () => {
    const { api, calls } = fakeApi();
    const controller = new SearchController(api);
    controller.start();
    catalog(calls)[0].answer.resolve(page([1, 2], 1, 3)); await tick();
    void controller.loadMore(); void controller.loadMore();
    expect(catalog(calls)).toHaveLength(2);
    catalog(calls)[1].answer.resolve(page([2, 3], 2, 3)); await tick();
    expect(ids(controller)).toEqual([1, 2, 3]);
    void controller.loadMore(); controller.setSort('NEWEST');
    catalog(calls)[2].answer.resolve(page([4], 3, 3)); catalog(calls)[3].answer.resolve(page([9])); await tick();
    expect(ids(controller)).toEqual([9]);
    expect(controller.hasMore).toBe(false);
  });
  it('skips pages emptied on the TV, but not endlessly', async () => {
    const { api, calls } = fakeApi((type, args) => type === 'catalog.genres' ? { genres: [] } : page([], args.page, 50));
    const controller = new SearchController(api);
    controller.start(); await tick(40);
    expect(catalog(calls).map(call => call.args.page)).toEqual([1, 2, 3]);
    expect(controller.state).toMatchObject({ page: 3, items: [], loading: null });
  });
  it('keeps the grid on a failed page until an explicit retry', async () => {
    const { api, calls } = fakeApi();
    const controller = new SearchController(api);
    controller.start();
    catalog(calls)[0].answer.resolve(page([1], 1, 2)); await tick();
    void controller.loadMore(); catalog(calls)[1].answer.reject(new CommandFailure('UNREACHABLE')); await tick();
    await controller.loadMore();
    expect(catalog(calls)).toHaveLength(2);
    expect(ids(controller)).toEqual([1]);
    void controller.loadMore(true); catalog(calls)[2].answer.resolve(page([2], 2, 2)); await tick();
    expect(ids(controller)).toEqual([1, 2]);
    expect(controller.state.moreFailure).toBeNull();
  });
  it('re-reads loaded pages in place after the library changes, only while shown', async () => {
    let watched = false;
    const { api, calls } = fakeApi((type, args) => type === 'catalog.genres' ? { genres: [] } : { items: [{ ...summary(args.page), title: watched ? 'new' : 'old' }], page: args.page, totalPages: 2 });
    const controller = new SearchController(api);
    controller.start(); await tick(); await controller.loadMore();
    watched = true;
    controller.invalidate(['library']);
    await vi.advanceTimersByTimeAsync(5_000);
    expect(catalog(calls)).toHaveLength(2);
    const stop = controller.subscribe(() => {});
    await vi.advanceTimersByTimeAsync(5_000);
    expect(catalog(calls)).toHaveLength(4);
    expect(controller.state.items.map(item => item.title)).toEqual(['new', 'new']);
    stop();
  });
});
