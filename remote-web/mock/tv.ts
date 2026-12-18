/** Stateful half of the scenario mock for A56: player, "Mine", profiles, settings and sync.
 * Development only. The shapes follow what the TV bridge (A52, A53) sends.
 */
import type { ErrorCode, LibraryItem, LocalizedText, Operation, PlaybackState, SecretStatus, SettingField, SettingSection, StateSnapshot, Track } from '../src/protocol/v1';
import * as data from './data.ts';

export const TV_SCENARIOS = ['movie', 'series', 'prepare', 'prepfail', 'manual', 'secretset', 'noswitch', 'locked'] as const;

const minute = 60_000;
const day = 86_400_000;
export const PIN = '1234';
const PIN_ATTEMPTS = 5;
const LOCK_MS = 30_000;

export interface Host {
  scenario(): string;
  snapshot(): StateSnapshot;
  /** Replaces the snapshot and sends the event with the next sequence number. */
  emit(patch: Partial<StateSnapshot>, type: string, data: unknown): void;
}
export type Answer = { result: object } | { error: { code: ErrorCode; message: string; retryAfterMs?: number } };
const fail = (code: ErrorCode, message: string = code, retryAfterMs?: number): Answer => ({ error: { code, message, ...(retryAfterMs ? { retryAfterMs } : {}) } });

/** The built-in queue of the TV (core/model BuiltinSearchServers) plus one demo own server. */
const BUILTIN_SEARCH: MockSearchServer[] = [
  ...['jac-red.ru', 'jac.red', 'jr.maxvol.pro', 'crab.rip', 'jacred.su', 'jac.black', 'ru.jac.black'].map((host, position) =>
    ({ id: `builtin.${host}`, name: host, url: `https://${host}/`, serverType: 'JACRED' as const, builtin: true, enabled: true, position })),
  { id: 'own.demo-jackett', name: 'Пользовательский сервер Jackett', url: 'http://192.0.2.10:9117/', serverType: 'JACKETT', builtin: false, enabled: true, position: 7 },
];
interface MockSearchServer { id: string; name: string; url: string; serverType: 'JACRED' | 'JACKETT'; builtin: boolean; enabled: boolean; position: number }
/** The phone never sees the key; only whether one is stored (docs/15, «Серверы поиска»). */
const searchKey = (id: string) => `search.server.${id}.apiKey`;
/** The TV normalizes the address: no scheme becomes http://, user info, query and fragment are refused. */
function cleanAddress(raw: string): string | null {
  const text = raw.trim();
  if (!text || /[@?#]/.test(text)) return null;
  try {
    const url = new URL(text.includes('://') ? text : `http://${text}`);
    if (url.username || url.password || url.search || url.hash) return null;
    return url.href.replace(/\/+$/, '');
  } catch { return null; }
}

const track = (id: string, label: string, selected = false, supported = true): Track => ({ id, label, selected, supported });
export function playback(kind: 'movie' | 'series', long = false): PlaybackState {
  const series = kind === 'series';
  const media = series ? data.shows[0] : data.movies[6];
  return {
    sessionId: `mock-session-${kind}`,
    media: { mediaKey: media.mediaKey, type: media.type, title: long ? data.longTitles[2].title : media.title },
    ...(series ? { episode: { season: 1, episode: 3 }, episodeTitle: long ? 'Сверхъестественное противостояние человечества и достопримечательности' : 'Долго, долго' } : {}),
    positionMs: series ? 1_744_000 : 72 * minute, durationMs: series ? 4_570_000 : 173 * minute, paused: false,
    audio: [track('ru', long ? 'Русский · Профессиональный многоголосый закадровый перевод · AC3 5.1' : 'Русский · LostFilm · AC3 5.1', true), track('en', 'English · EAC3 5.1'), track('hd', 'Русский · TrueHD 7.1', false, false)],
    subtitles: [track('sub-ru', 'Русские'), track('sub-en', 'English')],
    stats: { bufferMs: 42_000, downloadBytesPerSecond: Math.round(4.1 * 1024 ** 2), seeds: 65 },
    backdropUrl: long ? null : series ? '/__mock/art/6.svg' : '/__mock/art/backdrop.svg',
  };
}

const text = (ru: string, en: string): LocalizedText => ({ ru, en });
const same = (value: string | number, label = String(value)) => ({ value, label: text(label, label) });
const option = (value: string | number, ru: string, en: string) => ({ value, label: text(ru, en) });
const field = (key: string, section: string, ru: string, en: string, type: SettingField['type'], extra: Partial<SettingField> = {}): SettingField =>
  ({ key, version: 1, section, label: text(ru, en), type, scope: 'SHARED', isSecret: false, remoteWritable: true, options: [], ...extra });
const PASSWORD = 'torrserver.password';
export const fields: SettingField[] = [
  field('tmdb.proxyUrl', 'CATALOG', 'Свой прокси TMDB', 'Custom TMDB proxy', 'address', { description: text('Прокси получит ключ TMDB; используйте https', 'The proxy will receive your TMDB key; use https') }),
  field('torrserver.url', 'TORRSERVER', 'Адрес', 'Address', 'address'),
  field('torrserver.user', 'TORRSERVER', 'Логин', 'Username', 'text', { scope: 'DEVICE' }),
  field(PASSWORD, 'TORRSERVER', 'Пароль', 'Password', 'secret', { scope: 'DEVICE', isSecret: true }),
  field('playback.playerPackage', 'PLAYBACK', 'Плеер (пакет приложения)', 'Player (application package)', 'text', { scope: 'DEVICE' }),
  field('playback.frameRateAuto', 'PLAYBACK', 'Авточастота экрана (AFR)', 'Automatic frame rate (AFR)', 'boolean', { scope: 'DEVICE' }),
  field('autopick.enabled', 'PLAYBACK', 'Автовыбор', 'Automatic selection', 'boolean'),
  field('autopick.quality', 'PLAYBACK', 'Качество', 'Quality', 'list', { description: { ru: 'Без отметок — любое разрешение', en: 'With no boxes checked, any resolution is allowed' }, options: [same('UHD_4K', '4K'), same('FULL_HD', '1080p'), same('HD', '720p'), same('SD')] }),
  field('autopick.voices', 'PLAYBACK', 'Переводы', 'Voices', 'list', { options: [option('DUB', 'Дубляж', 'Dub'), option('MVO', 'Многоголосый (ПМ)', 'Multi-voice voice-over'), option('DVO', 'Двухголосый (ПД)', 'Two-voice voice-over'), option('VO', 'Одноголосый', 'Single-voice voice-over'), option('AVO', 'Авторский (АП)', 'Author voice-over'), option('AMATEUR', 'Любительский', 'Amateur voice-over'), option('ORIGINAL', 'Оригинал + субтитры', 'Original + subtitles')] }),
  field('autopick.minSeeders', 'PLAYBACK', 'Минимум сидов', 'Minimum seeders', 'choice', { options: [1, 3, 5, 10, 20, 50].map(value => same(value)), minimum: 0, maximum: 10000 }),
  field('ui.reducedMotion', 'INTERFACE', 'Меньше анимаций', 'Reduce motion', 'boolean'),
  field('ui.screensaverMinutes', 'INTERFACE', 'Заставка', 'Screensaver', 'choice', { scope: 'DEVICE', options: [option(0, 'Выкл', 'Off'), ...[5, 10, 15, 30].map(n => option(n, `Через ${n} мин`, `After ${n} min`))] }),
  field('reco.useHistory', 'INTERFACE', 'Учитывать историю просмотров', 'Use watch history', 'boolean'),
  field('ui.language', 'INTERFACE', 'Язык интерфейса', 'Interface language', 'choice', { scope: 'PROFILE', options: [option('ru-RU', 'Русский', 'Русский'), option('en-US', 'English', 'English')] }),
];
const sectionList: [string, string, string][] = [['CATALOG', 'Каталог', 'Catalog'], ['SEARCH', 'Поиск раздач', 'Torrent search'], ['TORRSERVER', 'TorrServer', 'TorrServer'], ['PLAYBACK', 'Воспроизведение', 'Playback'], ['SYNC', 'Синхронизация', 'Sync'], ['INTERFACE', 'Интерфейс', 'Interface']];

function library(long: boolean, now = Date.now()) {
  const date = (daysAgo: number) => { const value = new Date(now - daysAgo * day); return `${value.getFullYear()}-${String(value.getMonth() + 1).padStart(2, '0')}-${String(value.getDate()).padStart(2, '0')}`; };
  const named = <T extends { title: string }>(media: T, index: number): T => long ? { ...media, title: data.longTitles[index % data.longTitles.length].title } : media;
  const added = Date.UTC(2026, 10, 18);
  const [, arrival, , dune, , , odyssey] = data.movies;
  const [lastOfUs, severance] = data.shows;
  const continuing: LibraryItem[] = [
    { media: named({ ...lastOfUs, progress: null }, 0), episode: { season: 2, episode: 1 }, newEpisodes: 1, episodeAirDate: date(3), backdropUrl: long ? null : '/__mock/art/6.svg' },
    { media: named(odyssey, 1), backdropUrl: long ? null : '/__mock/art/backdrop.svg' },
    { media: named({ ...severance, progress: null }, 2), episode: { season: 2, episode: 4 }, episodeAirDate: date(60) },
  ];
  const favorites: LibraryItem[] = [
    { media: named({ ...dune, title: 'Дюна: Часть вторая', progress: null }, 3), addedAtMs: added },
    { media: named({ mediaKey: 'tmdb:tv:103', type: 'tv', title: 'Сёгун', year: 2024, posterUrl: '/__mock/art/4.svg' }, 4), newEpisodes: 1 },
    { media: named(arrival, 5) },
    { media: named({ ...severance, progress: null }, 2) },
  ];
  const history: LibraryItem[] = [
    { media: named(odyssey, 1) },
    { media: named(lastOfUs, 0), episode: { season: 1, episode: 3 } },
    { media: named(data.movies[0], 2) },
    { media: named({ ...severance, progress: null }, 3), episode: { season: 2, episode: 3 } },
  ];
  return { continuing, favorites, history };
}

export function createTv(host: Host) {
  let lists = library(false);
  let values: Record<string, unknown> = {};
  let secret: SecretStatus = { set: false };
  let password = '';
  let checked: string | undefined;
  let wrongPins = 0, lockedUntil = 0;
  let searchServers: MockSearchServer[] = structuredClone(BUILTIN_SEARCH);
  let pinned: string | null = null;
  let serverKeys: Record<string, string> = {};
  const bump = (key: 'library' | 'settings') => {
    const revisions = { ...host.snapshot().revisions, [key]: host.snapshot().revisions[key] + 1 };
    host.emit({ revisions }, `${key}.changed`, { revision: revisions[key] });
  };
  const setPlayback = (next: PlaybackState | null) => host.emit({ playback: next }, 'playback.state', { playback: next });

  /** Called at start and on every scenario switch. Returns the playback of the scenario. */
  function reset(): PlaybackState | null {
    const scenario = host.scenario();
    lists = library(scenario === 'long');
    values = {
      'tmdb.proxyUrl': '', 'torrserver.url': 'http://203.0.113.20:8090/', 'torrserver.user': 'admin', 'playback.playerPackage': '', 'playback.frameRateAuto': true,
      'autopick.enabled': true, 'autopick.quality': ['FULL_HD'], 'autopick.voices': ['DUB', 'MVO'], 'autopick.minSeeders': 5,
      'ui.reducedMotion': false, 'ui.screensaverMinutes': 5, 'reco.useHistory': true, 'ui.language': 'ru-RU',
    };
    password = scenario === 'secretset' ? 'fixture' : '';
    secret = { set: !!password };
    checked = undefined; wrongPins = 0; lockedUntil = scenario === 'locked' ? Date.now() + LOCK_MS : 0;
    searchServers = structuredClone(BUILTIN_SEARCH); pinned = null; serverKeys = { 'own.demo-jackett': 'demo' };
    return scenario === 'movie' ? playback('movie') : scenario === 'series' ? playback('series') : scenario === 'long' ? playback('series', true) : null;
  }
  /** Once a second while somebody listens. */
  function second() {
    const current = host.snapshot().playback;
    if (!current || current.paused || current.positionMs >= current.durationMs) return;
    const positionMs = Math.min(current.durationMs, current.positionMs + 1000);
    host.emit({ playback: { ...current, positionMs } }, 'playback.position', { sessionId: current.sessionId, positionMs, durationMs: current.durationMs });
  }

  function playerCommand(args: any, confirmed: boolean): Answer {
    const current = host.snapshot().playback;
    if (!current || args.sessionId !== current.sessionId) return fail('STALE_PLAYBACK_SESSION');
    const clamp = (value: number) => Math.max(0, Math.min(current.durationMs, value));
    const choose = (tracks: Track[]) => tracks.map(item => ({ ...item, selected: item.id === args.trackId }));
    switch (args.action) {
      case 'play': case 'pause': setPlayback({ ...current, paused: args.action === 'pause' }); break;
      case 'seek': setPlayback({ ...current, positionMs: clamp(args.positionMs) }); break;
      case 'seekBy': setPlayback({ ...current, positionMs: clamp(current.positionMs + args.offsetMs) }); break;
      case 'audio': setPlayback({ ...current, audio: choose(current.audio) }); break;
      case 'subtitles': setPlayback({ ...current, subtitles: choose(current.subtitles) }); break;
      case 'next':
        if (!current.episode) return fail('NOT_FOUND');
        setPlayback({ ...current, sessionId: `mock-session-next-${current.episode.episode + 1}`, episode: { ...current.episode, episode: current.episode.episode + 1 }, episodeTitle: 'Пожалуйста, держи меня за руку', positionMs: 0 });
        break;
      case 'stop':
        if (!confirmed) return fail('CONFIRMATION_REQUIRED');
        setPlayback(null); break;
      default: return fail('BAD_REQUEST');
    }
    return { result: { applied: true } };
  }

  function libraryCommand(type: string, args: any, confirmed: boolean): Answer {
    const scenario = host.scenario();
    if (scenario === 'error') return fail('UNREACHABLE', 'TMDB не отвечает');
    const matches = (item: LibraryItem) => item.media.mediaKey === args.mediaKey && (!args.episode || item.episode?.episode === args.episode.episode && item.episode?.season === args.episode.season);
    if (type === 'history.remove') {
      if (!confirmed) return fail('CONFIRMATION_REQUIRED');
      lists.history = lists.history.filter(item => !matches(item));
      bump('library'); return { result: { removed: true } };
    }
    if (type === 'history.markWatched') {
      lists.history = lists.history.map(item => matches(item) ? { ...item, media: { ...item.media, progress: args.watched ? { positionMs: 0, durationMs: 0, watched: true, updatedAtMs: Date.now() } : null } } : item);
      bump('library'); return { result: { updated: true } };
    }
    const all = scenario === 'empty' ? [] : type === 'library.continue' ? lists.continuing : type === 'library.favorites' ? lists.favorites : lists.history;
    const page = args.page ?? 1;
    return { result: { items: all.slice((page - 1) * 20, page * 20), page, totalPages: Math.ceil(all.length / 20) } };
  }

  function switchProfile(args: any): Answer {
    if (host.scenario() === 'noswitch') return fail('UNSUPPORTED');
    const snapshot = host.snapshot();
    const target = snapshot.profile.profiles.find(item => item.id === args.profileId);
    if (!target) return fail('NOT_FOUND');
    if (target.hasPin) {
      if (lockedUntil > Date.now()) return fail('PIN_LOCKED', 'PIN locked', lockedUntil - Date.now());
      if (args.pin !== PIN) {
        if (++wrongPins >= PIN_ATTEMPTS) { wrongPins = 0; lockedUntil = Date.now() + LOCK_MS; return fail('PIN_LOCKED', 'PIN locked', LOCK_MS); }
        return fail('PIN_INCORRECT');
      }
    }
    wrongPins = 0;
    const profile = { ...snapshot.profile, activeId: target.id, revision: snapshot.profile.revision + 1 };
    host.emit({ profile, playback: null }, 'profile.changed', { profile });
    return { result: { profile } };
  }

  const sections = (): SettingSection[] => sectionList.map(([id, ru, en], order) => {
    const status = id !== 'TORRSERVER' ? undefined : !values['torrserver.url'] ? 'notConfigured' as const
      : values['torrserver.user'] && !secret.set ? 'passwordRequired' as const : checked as SettingSection['status'];
    return { id, label: text(ru, en), order, ...(status ? { status } : {}) };
  });
  const settings = () => ({ revision: host.snapshot().revisions.settings, values: { ...values }, secrets: { [PASSWORD]: secret } });
  const invalid = (key: string): Answer => fail('BAD_REQUEST', `Invalid field: ${key}`);

  function settingsCommand(type: string, args: any, confirmed: boolean): Answer {
    switch (type) {
      case 'settings.schema': return { result: { sections: sections(), fields: fields.map(item => item.isSecret ? { ...item, secretStatus: secret } : item) } };
      case 'settings.get': return { result: { settings: settings() } };
      case 'settings.update': {
        const next: Record<string, unknown> = {};
        for (const [key, value] of Object.entries(args.values as Record<string, unknown>)) {
          const definition = fields.find(item => item.key === key && !item.isSecret);
          if (!definition) return invalid(key);
          let stored = value;
          if (definition.type === 'address' && value) {
            const raw = String(value).includes('://') ? String(value) : `http://${value}`;
            try { const url = new URL(raw); if (url.username || url.search || url.hash) return invalid(key); stored = url.href; } catch { return invalid(key); }
          }
          next[key] = stored;
        }
        // A new origin detaches the stored password (docs/15, "Секреты").
        if (next['torrserver.url'] !== undefined && next['torrserver.url'] !== values['torrserver.url'] && secret.set) { secret = { set: false, needsReentry: true }; password = ''; }
        values = { ...values, ...next }; checked = undefined;
        bump('settings'); return { result: { settings: settings() } };
      }
      case 'secret.set': {
        const id = args.key.startsWith('search.server.') ? args.key.slice('search.server.'.length).replace(/\.apiKey$/, '') : null;
        if (id) {
          // Only an own Jackett server takes a key; JacRed and builtin are refused (docs/15).
          const server = searchServers.find(item => item.id === id);
          if (!server || server.builtin || server.serverType !== 'JACKETT' || !args.value) return fail('BAD_REQUEST');
          serverKeys[id] = args.value;
          bump('settings');
          return { result: { status: { set: true } } };
        }
        if (args.key !== PASSWORD || !args.value) return fail('BAD_REQUEST');
        password = args.value; secret = { set: true }; checked = undefined;
        bump('settings'); return { result: { status: secret } };
      }
      case 'secret.clear': {
        if (!confirmed) return fail('CONFIRMATION_REQUIRED');
        const id = args.key.startsWith('search.server.') ? args.key.slice('search.server.'.length).replace(/\.apiKey$/, '') : null;
        if (id) {
          const server = searchServers.find(item => item.id === id);
          if (!server || server.builtin) return fail('BAD_REQUEST');
          delete serverKeys[id];
          bump('settings');
          return { result: { status: { set: false } } };
        }
        password = ''; secret = { set: false }; checked = undefined;
        bump('settings'); return { result: { status: secret } };
      }
      case 'settings.test': {
        if (args.target === 'search') {
          const server = searchServers.find(item => item.id === args.sourceId);
          if (!server) return fail('NOT_FOUND');
          if (host.scenario() === 'error') return { result: { status: 'unreachable', reason: 'unreachable' } };
          // The TV maps a Jackett probe with a wrong or missing key to invalidCredentials.
          if (server.serverType === 'JACKETT' && !serverKeys[server.id]) return { result: { status: 'unreachable', reason: 'invalidCredentials' } };
          return { result: { status: 'connected', reason: 'ok' } };
        }
        const reason = host.scenario() === 'error' ? 'unreachable' : !values['torrserver.url'] ? 'notConfigured' : !password ? 'passwordRequired' : password === 'wrong' ? 'invalidCredentials' : 'ok';
        checked = reason;
        return { result: { status: reason === 'ok' ? 'connected' : 'unreachable', reason, ...(reason === 'ok' ? { version: 'MatriX.136', latencyMs: 42 } : {}) } };
      }
      case 'sync.connect':
        if (host.scenario() === 'error') return fail('NOT_CONFIGURED');
        // The reserved ".invalid" domain never leaves the machine.
        return { result: { authorizationUrl: 'https://sign-in.invalid/device', userCode: 'ABCD-EFGH' } };
      default: return fail('UNSUPPORTED');
    }
  }

  /** The queue card the phone sees: the key is never included, only its status. */
  const searchQueue = (): Answer => ({ result: {
    servers: searchServers.map(item => ({ id: item.id, name: item.name, url: item.url, serverType: item.serverType, builtin: item.builtin, enabled: item.enabled, position: item.position, keyStatus: { set: !!serverKeys[item.id] } })),
    sourceId: pinned,
  } });

  /** `search.servers.*` — the same rules as the TV bridge (RemoteSettingsHandler.search). */
  function searchCommand(type: string, args: any, confirmed: boolean): Answer {
    const byId = (id: unknown) => searchServers.find(item => item.id === id);
    if (type === 'search.servers.list') return searchQueue();
    if (type === 'search.servers.test') {
      const server = byId(args.id);
      if (!server) return fail('NOT_FOUND');
      return { result: { ...searchQueue().result, status: host.scenario() === 'error' || (server.serverType === 'JACKETT' && !serverKeys[server.id]) ? 'unreachable' : 'connected' } };
    }
    if (type === 'search.servers.add') {
      const url = typeof args.url === 'string' ? cleanAddress(args.url) : null;
      const serverType = args.serverType === 'JACRED' || args.serverType === 'JACKETT' ? args.serverType : null;
      if (!url || !serverType) return fail('BAD_REQUEST');
      const name = typeof args.name === 'string' && args.name.trim() ? args.name.trim() : url;
      if (typeof args.name === 'string' && (args.name.length > 100 || args.name.includes('://') || args.name.includes('@'))) return fail('BAD_REQUEST');
      searchServers = [{ id: `own.${crypto.randomUUID()}`, name, url, serverType, builtin: false, enabled: true, position: 0 },
        ...searchServers.map(item => ({ ...item, position: item.position + 1 }))];
      bump('settings');
      return searchQueue();
    }
    const server = type === 'search.servers.update' || type === 'search.servers.remove' || type === 'search.servers.select' ? byId(args.id) : undefined;
    if ((type === 'search.servers.update' || type === 'search.servers.remove') && !server) return fail('NOT_FOUND');
    if (type === 'search.servers.update') {
      if (server!.builtin && (args.url != null || args.name != null || args.serverType != null)) return fail('BAD_REQUEST');
      if (args.serverType != null && args.serverType !== 'JACRED' && args.serverType !== 'JACKETT') return fail('BAD_REQUEST');
      if (args.url != null) { const url = cleanAddress(args.url); if (!url) return fail('BAD_REQUEST'); server!.url = url; }
      if (args.name != null && args.name.trim()) server!.name = args.name.trim();
      if (args.serverType != null) { server!.serverType = args.serverType; if (args.serverType === 'JACRED') delete serverKeys[server!.id]; }
      if (args.enabled != null) server!.enabled = !!args.enabled;
      bump('settings');
      return searchQueue();
    }
    if (type === 'search.servers.remove') {
      if (!confirmed) return fail('CONFIRMATION_REQUIRED');
      if (server!.builtin) return fail('BAD_REQUEST');
      searchServers = searchServers.filter(item => item.id !== server!.id).map((item, position) => ({ ...item, position }));
      delete serverKeys[server!.id];
      if (pinned === server!.id) pinned = null;
      bump('settings');
      return searchQueue();
    }
    if (type === 'search.servers.reorder') {
      const order = args.order;
      if (!Array.isArray(order) || order.length !== searchServers.length || new Set(order).size !== order.length
        || !order.every((id: unknown) => typeof id === 'string' && !!byId(id))) return fail('BAD_REQUEST');
      searchServers = (order as string[]).map((id, position) => ({ ...searchServers.find(item => item.id === id)!, position }));
      bump('settings');
      return searchQueue();
    }
    if (type === 'search.servers.select') {
      if (args.id == null) pinned = null;
      else {
        if (!server) return fail('NOT_FOUND');
        if (!server!.enabled) return fail('BAD_REQUEST');
        pinned = server!.id;
      }
      bump('settings');
      return searchQueue();
    }
    return fail('UNSUPPORTED');
  }

  /** `undefined` when this command belongs to the rest of the mock. */
  function command(type: string, args: any, confirmed: boolean): Answer | undefined {
    if (type === 'playback.command') return playerCommand(args, confirmed);
    if (type.startsWith('search.servers.')) return searchCommand(type, args, confirmed);
    if (type.startsWith('library.') || type.startsWith('history.')) return libraryCommand(type, args, confirmed);
    if (type === 'profiles.switch') return switchProfile(args);
    if (type === 'profiles.list') return { result: { profile: host.snapshot().profile } };
    if (['profiles.create', 'profiles.update', 'profiles.delete', 'profiles.clearPin'].includes(type)) {
      if (!confirmed) return fail('CONFIRMATION_REQUIRED');
      const profile = structuredClone(host.snapshot().profile);
      const target = profile.profiles.find(item => item.id === args.profileId);
      if (type === 'profiles.create') {
        if (profile.profiles.length >= 8) return fail('PROFILE_LIMIT');
        profile.profiles.push({ id: crypto.randomUUID(), name: args.name, color: args.color, hasPin: !!args.newPin, language: args.language ?? 'ru-RU' });
      } else {
        if (!target) return fail('NOT_FOUND');
        if (type !== 'profiles.clearPin' && target.hasPin && args.pin !== PIN) return fail('PIN_INCORRECT');
        if (type === 'profiles.delete') {
          if (profile.profiles.length <= 1) return fail('LAST_PROFILE');
          profile.profiles = profile.profiles.filter(item => item.id !== target.id);
          if (profile.activeId === target.id) profile.activeId = null;
        } else if (type === 'profiles.clearPin') target.hasPin = false;
        else { target.name = args.name; target.color = args.color; if (args.language) target.language = args.language; }
      }
      profile.revision++;
      host.emit({ profile }, 'profile.changed', { profile });
      return { result: { profile } };
    }
    if (type.startsWith('settings.') || type.startsWith('secret.') || type === 'sync.connect') return settingsCommand(type, args, confirmed);
    return undefined;
  }

  /** The TV reports a launch over the socket while the command is still being answered. */
  function queued(operationId: string) {
    const operation: Operation = { operationId, state: 'running', progress: { stage: 'queued' } };
    host.emit({}, 'operation.progress', { operation });
  }
  /** Where a play operation stands after the given share of its time. */
  function preparing(operationId: string, share: number): Operation {
    const stage = share < .25 ? 'picking' : share < .5 ? 'metadata' : share < .8 ? 'buffering' : 'player';
    return { operationId, state: 'running', progress: { stage } };
  }
  /** The TV finished a play operation: the picture appears, unless the scenario says otherwise. */
  function launched(type: string, mediaKey: string, operationId: string): Operation {
    const scenario = host.scenario();
    if (scenario === 'prepfail') return { operationId, state: 'failed', progress: { stage: 'buffering' }, error: { code: 'UNREACHABLE', message: 'Torrent unavailable' } };
    if (scenario === 'manual') return { operationId, state: 'succeeded', progress: { stage: 'manual' } };
    const next = playback(mediaKey.startsWith('tmdb:tv:') ? 'series' : 'movie');
    setPlayback({ ...next, sessionId: 'mock-playback', positionMs: 0 });
    return { operationId, state: 'succeeded', progress: { stage: 'player' }, result: { commandType: type as 'play.auto', result: { sessionId: 'mock-playback' } } };
  }
  return { reset, second, command, queued, preparing, launched };
}
