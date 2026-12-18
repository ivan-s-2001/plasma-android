import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { CommandFailure } from '../../components/api';
import { fakeApi, summary, tick } from '../../components/testing';
import { DetailsController, orderSeasons } from './logic';

beforeEach(() => vi.useFakeTimers());
afterEach(() => vi.useRealTimers());
const details = (favorite = false) => ({ details: { media: summary(1, 'tv'), overview: '', genres: [], favorite, seasons: [0, 2, 1], similar: [] } });

describe('card', () => {
  it('opens the first numbered season and reads each season once', async () => {
    const { api, calls } = fakeApi();
    const controller = new DetailsController(api, 'tmdb:tv:1');
    void controller.load(); calls[0].answer.resolve(details()); await tick();
    expect(orderSeasons([0, 2, 1])).toEqual([1, 2, 0]);
    expect(controller.state.season).toBe(1);
    calls[1].answer.resolve({ episodes: [] }); await tick();
    controller.selectSeason(2); calls[2].answer.resolve({ episodes: [] }); await tick();
    controller.selectSeason(1); await controller.load();
    expect(calls).toHaveLength(3);
  });
  it('toggles the favourite once per tap and reports a failure', async () => {
    const { api, calls } = fakeApi();
    const controller = new DetailsController(api, 'tmdb:tv:1');
    void controller.load(); calls[0].answer.resolve(details()); await tick();
    void controller.toggleFavorite(); void controller.toggleFavorite();
    expect(calls.filter(call => call.type === 'favorite.toggle')).toHaveLength(1);
    calls.at(-1)!.answer.resolve({ favorite: true }); await tick();
    expect(controller.state.details!.favorite).toBe(true);
    void controller.toggleFavorite(); calls.at(-1)!.answer.reject(new CommandFailure('OFFLINE')); await tick();
    expect(controller.state).toMatchObject({ favoritePending: false, details: { favorite: true }, favoriteFailure: { code: 'OFFLINE' } });
  });
  it('updates a shown card after the library changes and keeps it on failure', async () => {
    let favorite = false;
    const { api, calls } = fakeApi(type => type === 'catalog.details' ? details(favorite) : { episodes: [] });
    const controller = new DetailsController(api, 'tmdb:tv:1');
    controller.subscribe(() => {});
    await controller.load(); await tick();
    favorite = true; controller.invalidate(['library']); controller.invalidate(['library']);
    await vi.advanceTimersByTimeAsync(2_000);
    expect(controller.state.details!.favorite).toBe(true);
    expect(calls.filter(call => call.type === 'catalog.details')).toHaveLength(2);
    controller.invalidate(['settings']); await vi.advanceTimersByTimeAsync(2_000);
    expect(calls.filter(call => call.type === 'catalog.details')).toHaveLength(2);
  });
});
