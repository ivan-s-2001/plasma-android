import { asFailure, CommandFailure, type Api } from '../../components/api';
import { filesPath, NOW_PATH } from '../../components/paths';
import { cached, cacheOwner, Controller } from '../../components/store';
import type { EpisodeRef, MediaSummary, OperationProgress, Release, ReleaseFile, ReleasesFilesResult, SearchServersResult } from '../../protocol/v1';

export type ReleaseSort = 'seeds' | 'size' | 'source';
export const RELEASE_SORTS: ReleaseSort[] = ['seeds', 'size', 'source'];
export interface Filters { quality: string | null; voice: string | null; sort: ReleaseSort }

/** The TV may send a line count ("2160") or a ready label. */
export function qualityLabel(raw: string): string {
  const value = raw.trim();
  const lines = /^(\d{3,4})p?$/i.exec(value)?.[1];
  if (!lines) return /^(4k|uhd)$/i.test(value) ? '4K' : value;
  return lines === '2160' ? '4K' : `${lines}p`;
}
const isQuality = (tag: string) => /^(4k|uhd|\d{3,4}p)$/i.test(tag.trim());
export function releaseQuality(release: Release): string | null {
  const raw = release.quality?.trim() || release.tags.find(isQuality);
  return raw ? qualityLabel(raw) : null;
}
const rank = (label: string) => label === '4K' ? 2160 : Number.parseInt(label, 10) || 0;
export function qualitiesOf(items: Release[]): string[] {
  const all = new Set(items.map(releaseQuality).filter((value): value is string => !!value));
  return [...all].sort((a, b) => rank(b) - rank(a) || a.localeCompare(b));
}
export function voicesOf(items: Release[]): string[] {
  const counts = new Map<string, number>();
  for (const item of items) for (const voice of new Set(item.voices ?? [])) counts.set(voice, (counts.get(voice) ?? 0) + 1);
  return [...counts].sort(([a, x], [b, y]) => y - x || a.localeCompare(b, 'ru')).map(([voice]) => voice);
}
export function filterReleases(items: Release[], { quality, voice, sort }: Filters): Release[] {
  const kept = items.filter(item => (!quality || releaseQuality(item) === quality) && (!voice || !!item.voices?.includes(voice)));
  if (sort === 'source') return kept;
  const key = (item: Release) => (sort === 'seeds' ? item.seeds : item.sizeBytes) ?? -1;
  return [...kept].sort((a, b) => key(b) - key(a));
}

export type TagKind = 'quality' | 'feature' | 'video' | 'audio' | 'original' | 'subtitles' | 'unknown';
export interface Tag { kind: TagKind; text: string }
const AUDIO_TRACKS = 3;
const feature = /^(hdr(10\+?)?|dv|dolby ?vision|imax|10-?bit)$/i;
const subtitles = /^(ст|sub|subs|субтитры)(\b|:|$| )/i;
const audio = /дубл|многоголос|двухголос|одноголос|авторск|озвуч|оригинал|original|(^|[ ·(])(пм|пд|ап|дб)([ ·)]|$)/i;
const original = /оригинал|original/i;
/** Design system 8.6 order: quality, picture features, video, up to three audio tracks, subtitles. */
export function releaseTags(release: Release, unknown: { quality: string; voice: string }): Tag[] {
  const quality = releaseQuality(release);
  const voices = release.voices ?? [];
  const rest = release.tags.filter(tag => !isQuality(tag));
  const isVoice = (tag: string) => voices.some(voice => voice.toLowerCase() === tag.toLowerCase());
  const tracks = [...new Set([
    ...rest.filter(tag => isVoice(tag) || audio.test(tag) && !subtitles.test(tag)),
    ...voices.filter(voice => !release.tags.some(tag => tag.toLowerCase().includes(voice.toLowerCase()))),
  ])];
  const subs = rest.filter(tag => subtitles.test(tag));
  const other = rest.filter(tag => !tracks.includes(tag) && !subs.includes(tag));
  return [
    quality ? { kind: 'quality', text: quality } : { kind: 'unknown', text: unknown.quality },
    ...other.filter(tag => feature.test(tag)).map((text): Tag => ({ kind: 'feature', text })),
    ...other.filter(tag => !feature.test(tag)).map((text): Tag => ({ kind: 'video', text })),
    ...(tracks.length ? tracks.slice(0, AUDIO_TRACKS).map((text): Tag => ({ kind: original.test(text) ? 'original' : 'audio', text })) : [{ kind: 'unknown', text: unknown.voice } as Tag]),
    ...(tracks.length > AUDIO_TRACKS ? [{ kind: 'video', text: `+${tracks.length - AUDIO_TRACKS}` } as Tag] : []),
    ...subs.map((text): Tag => ({ kind: 'subtitles', text })),
  ];
}

/** A film with exactly one file starts at once; everything else goes through the file list. */
export const startsAtOnce = (media: MediaSummary['type'], files: ReleaseFile[]) => media === 'movie' && files.length === 1;

/** A release is identified by all three: ids repeat between sources, and one torrent shared by
 * two titles has its own episode mapping and progress for each.
 */
export interface Target { mediaKey: string; sourceId: string; releaseId: string }
export const targetKey = (kind: 'release' | 'files' | 'episodes', { mediaKey, sourceId, releaseId }: Target) =>
  `${kind}:${JSON.stringify([mediaKey, sourceId, releaseId])}`;
export async function releaseFiles(api: Api, cache: Map<string, unknown>, target: Target): Promise<ReleasesFilesResult> {
  const key = targetKey('files', target);
  const known = cache.get(key) as ReleasesFilesResult | undefined;
  if (known) return known;
  const owned = cacheOwner(cache);
  const result = await api.run('releases.files', target);
  if (!owned()) throw new CommandFailure('CANCELLED');
  cache.set(key, result);
  return result;
}

export interface LaunchDeps { api: Api; cache: Map<string, unknown>; go: (path: string) => void }
export async function playFile(deps: LaunchDeps, alive: () => boolean, args: { mediaKey: string; sourceId: string; releaseId: string; infoHash: string; fileId: string; episode?: EpisodeRef | null }) {
  const { episode, ...rest } = args;
  await deps.api.send('play.release', episode ? { ...rest, episode } : rest);
  if (alive()) deps.go(NOW_PATH);
}
/** Tap on a release. Nothing is sent once the person has left the list. */
export async function openRelease(deps: LaunchDeps, media: Pick<MediaSummary, 'mediaKey' | 'type'>, release: Release, alive: () => boolean) {
  const target = { mediaKey: media.mediaKey, sourceId: release.sourceId, releaseId: release.releaseId };
  // One chain: the file list and the launch both belong to the profile that tapped the card.
  const api = deps.api.pin();
  const owned = cacheOwner(deps.cache);
  const mine = () => alive() && owned();
  deps.cache.set(targetKey('release', target), release);
  const episodes = filesPath(target.mediaKey, target.sourceId, target.releaseId);
  if (media.type !== 'movie') { deps.go(episodes); return; }
  const { files, infoHash } = await releaseFiles(api, deps.cache, target);
  if (!mine()) return;
  if (!startsAtOnce(media.type, files)) { deps.go(episodes); return; }
  await playFile({ ...deps, api }, mine, { ...target, infoHash, fileId: files[0].fileId, episode: files[0].episode });
}

export async function loadMedia(api: Api, cache: Map<string, unknown>, mediaKey: string): Promise<MediaSummary> {
  const key = `media:${mediaKey}`;
  const known = cache.get(key) as MediaSummary | undefined;
  if (known) return known;
  const owned = cacheOwner(cache);
  const { details } = await api.run('catalog.details', { mediaKey });
  if (!owned()) throw new CommandFailure('CANCELLED');
  return cached(cache, key, () => details.media);
}

export interface ReleasesState {
  media: MediaSummary | null;
  phase: 'searching' | 'done' | 'failed';
  progress: OperationProgress | null;
  items: Release[];
  failure: CommandFailure | null;
  filters: Filters;
  /** The server the shown results came from; `pinnedId`/`pinnedName` when the TV keeps a server for every search. */
  server: { id: string | null; name: string | null; pinnedId: string | null; pinnedName: string | null; oneTimeId: string | null };
  /** A source choice the TV refused; the results stay on the screen. */
  sourceFailure: CommandFailure | null;
}

/** The search is a TV operation: it keeps running and is still followed after leaving the screen. */
export class ReleasesController extends Controller<ReleasesState> {
  private asked = 0;
  private started = false;
  constructor(private api: Api, private cache: Map<string, unknown>, private key: string, readonly mediaKey: string) {
    super({ media: null, phase: 'searching', progress: null, items: [], failure: null, filters: { quality: null, voice: null, sort: 'seeds' }, server: { id: null, name: null, pinnedId: null, pinnedName: null, oneTimeId: null }, sourceFailure: null });
  }
  start() { if (!this.started) void this.search(); }
  setFilters(patch: Partial<Filters>) { this.set({ filters: { ...this.state.filters, ...patch } }); }
  resetFilters() { this.setFilters({ quality: null, voice: null }); }
  async search(sourceId?: string | null) {
    this.started = true;
    const asked = ++this.asked;
    // A profile switch drops the cache entry: nobody owns this result any more.
    const alive = () => asked === this.asked && this.cache.get(this.key) === this;
    const oneTimeId = sourceId ?? null;
    this.set({ phase: 'searching', progress: null, items: [], failure: null });
    try {
      const media = this.state.media ?? await loadMedia(this.api, this.cache, this.mediaKey);
      if (!alive()) return;
      this.set({ media });
      const { items } = await this.api.run('releases.search', { mediaKey: this.mediaKey, ...(oneTimeId ? { sourceId: oneTimeId } : {}) }, {
        alive, onProgress: progress => { if (alive()) this.set({ progress }); },
      });
      if (!alive()) return;
      for (const item of items) this.cache.set(targetKey('release', { mediaKey: this.mediaKey, sourceId: item.sourceId, releaseId: item.releaseId }), item);
      const { quality, voice, sort } = this.state.filters;
      this.set({ phase: 'done', items, progress: null, filters: {
        sort,
        quality: quality && qualitiesOf(items).includes(quality) ? quality : null,
        voice: voice && voicesOf(items).includes(voice) ? voice : null,
      } });
      void this.nameServer(items, alive, oneTimeId);
    } catch (error) {
      if (!alive()) return;
      this.set({ phase: 'failed', failure: asFailure(error), progress: null });
      void this.nameServer([], alive, oneTimeId);
    }
  }
  private async nameServer(items: Release[], alive: () => boolean, oneTimeId: string | null) {
    let list: SearchServersResult;
    try { list = await this.api.run('search.servers.list', {}); }
    catch { return; /* The chip stays "Auto". */ }
    if (!alive()) return;
    // The chip names the server the shown results came from; the sheet checks the active/pinned server.
    const pinnedId = list.sourceId ?? null;
    const id = items[0]?.sourceId ?? oneTimeId ?? pinnedId;
    this.set({ server: {
      id,
      name: list.servers.find(server => server.id === id)?.name ?? null,
      pinnedId,
      pinnedName: list.servers.find(server => server.id === pinnedId)?.name ?? null,
      oneTimeId,
    } });
  }
  /** The source sheet (A22): one-time search by default; `remember` saves the mode on the TV. */
  async pickSource(id: string | null, remember = false) {
    const next = id ?? null;
    const { pinnedId, oneTimeId } = this.state.server;
    const active = oneTimeId ?? pinnedId;
    if (this.state.phase === 'done' && next === active && (!remember || next === pinnedId)) return;
    // One-time "Auto" while a server is pinned is not expressible: the TV inherits the saved mode
    // without a sourceId. The sheet disables this pick until "remember" is on (like the TV mode).
    if (next === null && pinnedId !== null && !remember) return;
    this.set({ sourceFailure: null });
    try {
      if (remember) {
        await this.api.run('search.servers.select', { id: next });
        await this.search();
      } else {
        await this.search(next);
      }
    } catch (error) { this.set({ sourceFailure: asFailure(error) }); }
  }
}
