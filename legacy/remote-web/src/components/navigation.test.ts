import { describe, expect, it } from 'vitest';
import { route } from '../router';
import { detailsPath, filesPath, parentPath, releasesPath, screenOf } from './paths';
import { createScrollMemory } from './scroll';

describe('paths', () => {
  const key = 'tmdb:tv:100';
  it('round-trips ids with reserved characters', () => {
    expect(screenOf(route(detailsPath(key)))).toEqual({ name: 'details', mediaKey: key });
    expect(screenOf(route(releasesPath(key)))).toEqual({ name: 'releases', mediaKey: key });
    expect(screenOf(route(filesPath(key, 'a/b c', 'r?#1')))).toEqual({ name: 'episodes', mediaKey: key, sourceId: 'a/b c', releaseId: 'r?#1' });
  });
  it('falls back to search for unknown or malformed addresses', () => {
    for (const path of ['/', '/search', '/search/title', '/search/title/%E0%A4%A', '/search/x']) expect(screenOf(route(path))).toEqual({ name: 'search' });
    expect(screenOf(route(`${detailsPath(key)}/files/only`))).toEqual({ name: 'details', mediaKey: key });
    expect(screenOf(route('/mine'))).toEqual({ name: 'tab', tab: 'mine' });
  });
  it('knows the screen above', () => {
    expect(parentPath(screenOf(route(filesPath(key, 's', 'r'))))).toBe(releasesPath(key));
    expect(parentPath(screenOf(route(releasesPath(key))))).toBe(detailsPath(key));
    expect(parentPath(screenOf(route(detailsPath(key))))).toBe('/search');
  });
});

describe('scroll memory', () => {
  function setup() {
    const page = { current: '/search', y: 0, height: 5_000, frames: [] as (() => void)[] };
    const memory = createScrollMemory({
      path: () => page.current, top: () => page.y, limit: () => page.height,
      scrollTo: top => { page.y = top; }, nextFrame: task => { page.frames.push(task); },
    });
    const paint = (count = 1) => { while (count--) page.frames.shift()?.(); };
    const push = (path: string) => { memory.leave(); page.current = path; memory.arrive(); };
    const pop = (path: string) => { page.current = path; memory.popped(); };
    return { page, memory, paint, push, pop };
  }
  it('starts a new screen at the top and restores each level on the way back', () => {
    const { page, paint, push, pop } = setup();
    page.y = 600; push('/card'); paint(); expect(page.y).toBe(0);
    page.y = 200; push('/releases'); paint(); expect(page.y).toBe(0);
    pop('/card'); paint(); expect(page.y).toBe(200);
    pop('/search'); paint(); expect(page.y).toBe(600);
  });
  it('waits until the content is tall enough', () => {
    const { page, paint, push, pop } = setup();
    page.y = 900; push('/card'); paint();
    page.height = 0; pop('/search'); paint(3); expect(page.y).toBe(0);
    page.height = 1_000; paint(); expect(page.y).toBe(900);
  });
  it('ignores the history entry of a bottom sheet', () => {
    const { page, paint, pop } = setup();
    page.y = 300; pop('/search'); paint(); expect(page.y).toBe(300); expect(page.frames).toHaveLength(0);
  });
});
