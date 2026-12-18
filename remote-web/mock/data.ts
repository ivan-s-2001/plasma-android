/** Development-only demo catalogue that repeats the phone mockups. Nothing here ships in the APK. */
import type { Episode, MediaDetails, MediaSummary, MediaType, Release, ReleaseFile, StateSnapshot, WatchProgress } from '../src/protocol/v1';

const minute = 60_000;
const gigabyte = 1024 ** 3;
const WATCHED_AT = Date.UTC(2026, 10, 12);
const art = (index: number) => `/__mock/art/${index}.svg`;
const watched = (minutes: number): WatchProgress => ({ positionMs: minutes * minute, durationMs: minutes * minute, watched: true, updatedAtMs: WATCHED_AT });
const part = (position: number, total: number): WatchProgress => ({ positionMs: position * minute, durationMs: total * minute, watched: false, updatedAtMs: WATCHED_AT });

export const snapshot: StateSnapshot = {
  profile: { activeId: '00000000-0000-4000-8000-000000000001', revision: 1, profiles: [
    { id: '00000000-0000-4000-8000-000000000001', name: 'Профиль 1', color: 'lavender', hasPin: false },
    { id: '00000000-0000-4000-8000-000000000002', name: 'Аня', color: 'mint', hasPin: true },
    { id: '00000000-0000-4000-8000-000000000003', name: 'Миша', color: 'peach', hasPin: false },
  ] },
  playback: null, connections: { torrServer: 'connected', search: 'connected', sync: 'notConfigured' },
  revisions: { catalog: 1, library: 1, settings: 1 }, epoch: 'demo', sequence: 1, tvName: 'ТВ в гостиной',
};

const item = (id: number, type: MediaType, title: string, year: number, tmdbRating: number, progress?: WatchProgress): MediaSummary =>
  ({ mediaKey: `tmdb:${type}:${id}`, type, title, year, tmdbRating, posterUrl: art(id), ...(progress ? { progress } : {}) });
export const movies: MediaSummary[] = [
  item(1, 'movie', 'Интерстеллар', 2014, 8.4, watched(169)), item(2, 'movie', 'Прибытие', 2016, 7.6), item(3, 'movie', 'Бегущий по лезвию 2049', 2017, 7.6),
  item(4, 'movie', 'Дюна: Часть вторая', 2024, 8.1, part(106, 166)), item(5, 'movie', 'Марсианин', 2015, 7.7), item(6, 'movie', 'Начало', 2010, 8.4),
  item(7, 'movie', 'Одиссея', 2026, 8.0, part(72, 173)), item(8, 'movie', 'Гравитация', 2013, 7.2), item(9, 'movie', 'Первому игроку приготовиться', 2018, 7.6),
];
export const shows: MediaSummary[] = [
  item(100, 'tv', 'Одни из нас', 2023, 8.6, part(29, 76)), item(101, 'tv', 'Разделение', 2022, 8.4), item(102, 'tv', 'Основание', 2021, 7.7),
];
export const longTitles: MediaSummary[] = [
  'Невероятные приключения итальянцев в России', 'Первому игроку приготовиться', 'Сверхъестественное противостояние человечества и искусственного интеллекта',
  'Достопримечательности', 'Ирония судьбы, или С лёгким паром!', 'Человек-паук: Паутина вселенных',
].map((title, index) => ({ mediaKey: `tmdb:movie:${200 + index}`, type: 'movie', title, year: 2020 + index, tmdbRating: 7.1, posterUrl: null }));

export const genres = [{ id: '878', label: 'Фантастика' }, { id: '12', label: 'Приключения' }, { id: '18', label: 'Драма' }];

export function details(mediaKey: string, long: boolean, favorite: boolean): MediaDetails {
  const all = [...movies, ...shows, ...longTitles];
  const media = all.find(entry => entry.mediaKey === mediaKey) ?? movies[6];
  const series = media.type === 'tv';
  return {
    media: long ? { ...media, title: 'Сверхъестественное противостояние человечества и искусственного интеллекта' } : media,
    backdropUrl: long ? null : '/__mock/art/backdrop.svg', genres: series ? ['Драма'] : ['Приключения'],
    overview: series ? 'Через двадцать лет после гибели цивилизации контрабандист ведёт девочку через всю страну.' : 'Одиссей возвращается домой после Троянской войны. Путь через море, полное богов и чудовищ, растягивается на десять лет.',
    durationMs: series ? null : 173 * minute, tmdbRating: 8.0, imdbRating: 8.2, favorite, seasons: series ? [1, 2] : [],
    similar: [movies[5], movies[2], movies[1]].map(({ progress: _, ...entry }) => entry),
  };
}

const firstSeason: [string, number, WatchProgress?][] = [
  ['Когда ты потерян во тьме', 81, watched(81)], ['Заражённые', 53, watched(53)], ['Долго, долго', 76, part(29, 76)],
  ['Пожалуйста, держи меня за руку', 46], ['Терпи и выживай', 59], ['Родня', 59],
];
export function episodes(season: number): Episode[] {
  const list: [string, number, WatchProgress?][] = season === 1 ? firstSeason : [['Грядущее', 58], ['Сквозь долину', 56]];
  return list.map(([title, length, progress], index) => ({ ref: { season, episode: index + 1 }, title, stillUrl: art(20 + index), durationMs: length * minute, ...(progress ? { progress } : {}) }));
}

const release = (releaseId: string, title: string, tags: string[], quality: string, voices: string[], sizeBytes: number, seeds: number, tracker: string): Release =>
  ({ releaseId, sourceId: 'builtin.jac.red', title, tags, quality, voices, sizeBytes: Math.round(sizeBytes * gigabyte), seeds, trackers: [tracker] });
export const movieReleases: Release[] = [
  release('film-single', 'Одиссея / The Odyssey (IMAX) / 2026 / BDRip (1080p) | Дубляж | HDRezka', ['1080p', 'IMAX', 'Дубляж', 'СТ'], '1080p', ['Дубляж'], 21.96, 822, 'RuTracker'),
  release('film-web', 'Одиссея / 2026 / WEB-DL 1080p / ПМ LostFilm', ['1080p', 'WEB-DL', 'ПМ'], '1080p', ['ПМ'], 9.84, 412, 'Kinozal'),
  release('film-uhd', 'The Odyssey 2026 2160p UHD BluRay DV HDR10', ['4K', 'DV', 'HDR10', 'Оригинал'], '2160', [], 68.1, 96, 'RuTracker'),
  release('film-parts', 'Одиссея / 2026 / BDRemux 1080p (две части) | Дубляж', ['1080p', 'BDRemux', 'Дубляж'], '1080p', ['Дубляж'], 41.2, 17, 'NNM-Club'),
  release('film-dead', 'The.Odyssey.2026.TeleSync.720p.x264.AAC.Dubbed.by.Unknown.Group.torrent', ['720p'], '720p', [], 3.2, 0, 'NNM-Club'),
];
export const showReleases: Release[] = [
  release('show-web', 'Одни из нас / The Last of Us / Сезоны 1–2 / WEB-DL 1080p | LostFilm', ['1080p', 'WEB-DL', 'LostFilm'], '1080p', ['LostFilm'], 24.6, 640, 'RuTracker'),
  release('show-uhd', 'The Last of Us S01 2160p WEB-DL DV HDR', ['4K', 'DV', 'HDR', 'Оригинал'], '2160p', [], 88.4, 71, 'Kinozal'),
];

export function files(releaseId: string): ReleaseFile[] {
  if (releaseId.startsWith('show')) {
    const sizes = [2.1, 1.4, 1.9, 1.2, 1.5, 1.5];
    return [
      ...sizes.map((value, index): ReleaseFile => ({ fileId: `s1-${index + 1}`, path: `Season 1/The.Last.of.Us.S01E0${index + 1}.mkv`, sizeBytes: Math.round(value * gigabyte), episode: { season: 1, episode: index + 1 } })),
      ...[1, 2].map((number): ReleaseFile => ({ fileId: `s2-${number}`, path: `Season 2/The.Last.of.Us.S02E0${number}.mkv`, sizeBytes: 2 * gigabyte, episode: { season: 2, episode: number } })),
      { fileId: 'extra', path: 'Extras/Интервью с создателями сериала о съёмках первого сезона.mkv', sizeBytes: Math.round(0.4 * gigabyte) },
    ];
  }
  if (releaseId === 'film-parts') return [1, 2].map(number => ({ fileId: `part-${number}`, path: `The.Odyssey.2026.BDRemux/Part.${number}.mkv`, sizeBytes: Math.round(20.6 * gigabyte) }));
  return [{ fileId: 'main', path: 'The.Odyssey.2026.mkv', sizeBytes: Math.round(21.96 * gigabyte) }];
}

const palettes = [['#1E3C66', '#0B1020', '#7FD6E8'], ['#3A4258', '#0E1016', '#B8C2D9'], ['#3A2A5C', '#100C1A', '#FFA85B'], ['#6B4A12', '#181208', '#FFD66B'], ['#5B1A3A', '#140A14', '#FF8A5B'], ['#283A8A', '#0B0E22', '#7AA8FF'], ['#2E5A2C', '#0C140C', '#C9F07A']];
/** Abstract artwork in the spirit of the mockups. */
export function artwork(name: string): string {
  const wide = name === 'backdrop';
  const [top, bottom, light] = wide ? ['#5A2E1E', '#1A1013', '#FFC27A'] : palettes[(Number.parseInt(name, 10) || 0) % palettes.length];
  const [width, height] = wide ? [780, 620] : [300, 450];
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${width}" height="${height}" viewBox="0 0 ${width} ${height}" preserveAspectRatio="xMidYMid slice"><defs><linearGradient id="g" x1="0" y1="0" x2="0.3" y2="1"><stop offset="0" stop-color="${top}"/><stop offset="0.8" stop-color="${bottom}"/></linearGradient><radialGradient id="l"><stop offset="0" stop-color="${light}"/><stop offset="1" stop-color="${light}" stop-opacity="0"/></radialGradient></defs><rect width="100%" height="100%" fill="url(#g)"/><ellipse cx="${width * 0.65}" cy="${height * 0.25}" rx="${width * 0.34}" ry="${height * 0.22}" fill="url(#l)"/><ellipse cx="${width * 0.35}" cy="${height * 1.08}" rx="${width * 0.8}" ry="${height * 0.34}" fill="${bottom}"/></svg>`;
}
