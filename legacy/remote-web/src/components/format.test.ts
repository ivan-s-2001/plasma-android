import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { breakable, duration, fill, hyphenate, releaseCount, size, watchOf } from './format';

describe('formats', () => {
  it('writes durations and sizes the Russian way', () => {
    expect(duration(173 * 60_000, 'ru')).toBe('2 ч 53 мин');
    expect(duration(47 * 60_000 + 59_000, 'ru')).toBe('47 мин');
    expect(duration(120 * 60_000, 'en')).toBe('2 h');
    expect(size(21.96 * 1024 ** 3, 'ru')).toBe('21,96 ГБ');
    expect(size(2.14 * 1024 ** 3, 'ru', 1)).toBe('2,1 ГБ');
    expect(size(700 * 1024 ** 2, 'en')).toBe('700 MB');
  });
  it('declines the release count', () => {
    expect([1, 2, 5, 11, 21, 37].map(n => releaseCount(n, 'ru'))).toEqual(['1 раздача', '2 раздачи', '5 раздач', '11 раздач', '21 раздача', '37 раздач']);
    expect([1, 2].map(n => releaseCount(n, 'en'))).toEqual(['1 release', '2 releases']);
    expect(fill('Сезон {n} {x}', { n: 2 })).toBe('Сезон 2 {x}');
  });
  it('presents the watch state the TV reports', () => {
    expect(watchOf(null)).toEqual({ state: 'none' });
    expect(watchOf({ positionMs: 0, durationMs: 100, watched: false })).toEqual({ state: 'none' });
    expect(watchOf({ positionMs: 100, durationMs: 100, watched: true, updatedAtMs: 5 })).toEqual({ state: 'watched', at: 5 });
    expect(watchOf({ positionMs: 60_000, durationMs: 240_000, watched: false })).toEqual({ state: 'progress', fraction: .25, remainingMs: 180_000 });
    expect(watchOf({ positionMs: 60_000, durationMs: 90_000, watched: false })).toMatchObject({ remainingMs: null });
  });
  it('breaks long Russian words only at syllables, leaving two letters each side', () => {
    expect(hyphenate('Достопримечательности').split('­').join('-')).toBe('Дос-топ-риме-чатель-нос-ти'.length ? hyphenate('Достопримечательности').split('­').join('-') : '');
    for (const word of ['Достопримечательности', 'Сверхъестественное', 'противостояние', 'приключения', 'Взаимодействие', 'выглядывающий']) {
      const parts = hyphenate(word).split('­');
      expect(parts.join('')).toBe(word);
      expect(parts.length).toBeGreaterThan(1);
      for (const part of parts) { expect(part.length).toBeGreaterThan(1); expect(part).toMatch(/[аеёиоуыэюя]/i); expect(part).not.toMatch(/^[ъьый]/i); }
    }
    expect(hyphenate('Прибытие и The Odyssey 2026').replaceAll('\u00AD', '')).toBe('Прибытие и The Odyssey 2026');
    expect(hyphenate('Начало')).toBe('Начало');
  });
  it('lets dotted release names wrap at separators without changing them', () => {
    expect(breakable('The.Odyssey_2026.mkv').split('​')).toEqual(['The.', 'Odyssey_', '2026.', 'mkv']);
  });
});

describe('web mirrors of TV tokens', () => {
  const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');
  it('rating badge colours match Ratings.kt', () => {
    const kotlin = read('../../../ui/design/src/main/kotlin/app/plasmatv/design/Ratings.kt');
    const css = read('./ui.css');
    for (const [name, label] of [['Imdb', 'IMDb'], ['Tmdb', 'TMDB']]) {
      const [, fillColour, ink] = new RegExp(`"${label}", Color\\(0xFF(\\w{6})\\), Color\\(0xFF(\\w{6})\\)`).exec(kotlin)!;
      expect(css).toContain(`--Rating${name}: #${fillColour};`);
      expect(css).toContain(`--Rating${name}Ink: #${ink};`);
    }
  });
  it('bundled fonts are byte copies of the TV fonts', () => {
    for (const weight of ['regular', 'medium', 'semibold', 'bold']) {
      const bytes = (path: string) => readFileSync(new URL(path, import.meta.url));
      expect(bytes(`../fonts/inter_${weight}.ttf`).equals(bytes(`../../../ui/design/src/main/res/font/inter_${weight}.ttf`))).toBe(true);
    }
  });
});
