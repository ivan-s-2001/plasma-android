import { asFailure, type Api, type CommandFailure } from '../../components/api';
import { Controller } from '../../components/store';
import type { Episode, EpisodeRef, MediaSummary, Release, ReleaseFile, ReleasesFilesResult, WatchProgress } from '../../protocol/v1';
import { orderSeasons } from '../details/logic';
import { loadMedia, releaseFiles, releaseQuality, targetKey, type Target } from '../releases/logic';

export const seasonsOf = (files: ReleaseFile[]) => orderSeasons([...new Set(files.flatMap(file => file.episode ? [file.episode.season] : []))]);
/** Files the TV could not match to an episode (extras, or a film split into files). */
export const unmatched = (files: ReleaseFile[]) => files.filter(file => !file.episode);
export const fileName = (path: string) => path.split(/[/\\]/).pop() || path;

/** The season being watched most recently, else the first one. */
export function initialSeason(files: ReleaseFile[]): number | null {
  const current = files.filter(file => file.episode && file.progress && !file.progress.watched && file.progress.positionMs > 0)
    .sort((a, b) => (b.progress!.updatedAtMs ?? 0) - (a.progress!.updatedAtMs ?? 0))[0];
  return current?.episode?.season ?? seasonsOf(files)[0] ?? null;
}

const origin = /web-?dl|web-?rip|bd-?rip|bd-?remux|remux|blu-?ray|hdtv|dvd-?rip/i;
/** "Title · WEB-DL 1080p · LostFilm"; only the title after a reload, when the release card is gone. */
export function releaseSubtitle(media: MediaSummary | null, release: Release | null): string {
  const picture = release ? [release.tags.find(tag => origin.test(tag)), releaseQuality(release)].filter(Boolean).join(' ') : '';
  return [media?.title, picture, release?.voices?.[0]].filter(Boolean).join(' · ');
}

export interface FileRow {
  fileId: string;
  ref: EpisodeRef | null;
  /** Episode title from the catalogue, or the file name. */
  title: string;
  stillUrl: string | null;
  durationMs: number | null;
  sizeBytes: number;
  progress: WatchProgress | null;
}
const newest = (a?: WatchProgress | null, b?: WatchProgress | null) => (a?.updatedAtMs ?? -1) >= (b?.updatedAtMs ?? -1) ? a ?? b ?? null : b ?? null;
export function fileRows(files: ReleaseFile[], episodes: Episode[] | undefined, season: number | null): FileRow[] {
  const chosen = season === null ? unmatched(files)
    : files.filter(file => file.episode?.season === season).sort((a, b) => a.episode!.episode - b.episode!.episode);
  return chosen.map(file => {
    const episode = file.episode ? episodes?.find(item => item.ref.episode === file.episode!.episode) : undefined;
    return {
      fileId: file.fileId, ref: file.episode ?? null, title: episode?.title || fileName(file.path),
      stillUrl: episode?.stillUrl ?? null, durationMs: episode?.durationMs ?? null, sizeBytes: file.sizeBytes,
      // Season data is re-read after viewing on the TV, the file list is not.
      progress: newest(episode?.progress, file.progress),
    };
  });
}

export interface EpisodesState {
  media: MediaSummary | null;
  release: Release | null;
  result: ReleasesFilesResult | null;
  failure: CommandFailure | null;
  season: number | null;
  episodes: Partial<Record<number, Episode[]>>;
}

export class EpisodesController extends Controller<EpisodesState> {
  private loading = false;
  private pending = new Set<number>();
  private stale = false;
  constructor(private api: Api, private cache: Map<string, unknown>, readonly target: Target) {
    super({ media: null, release: cache.get(targetKey('release', target)) as Release | undefined ?? null, result: null, failure: null, season: null, episodes: {} });
  }
  async load() {
    if (this.loading || this.state.result) return;
    this.loading = true;
    this.set({ failure: null });
    try {
      // The header can appear while the TV is still reading torrent metadata (up to a minute).
      const media = loadMedia(this.api, this.cache, this.target.mediaKey).then(value => { this.set({ media: value }); });
      const [result] = await Promise.all([releaseFiles(this.api, this.cache, this.target), media]);
      this.set({ result });
      const season = initialSeason(result.files);
      if (season !== null) this.selectSeason(season);
    } catch (error) { this.set({ failure: asFailure(error) }); }
    finally { this.loading = false; }
  }
  selectSeason(season: number) {
    this.set({ season });
    if (!this.state.episodes[season]) void this.loadSeason(season);
  }
  private async loadSeason(season: number) {
    if (this.pending.has(season)) return;
    this.pending.add(season);
    try {
      const { episodes } = await this.api.run('catalog.season', { mediaKey: this.target.mediaKey, season });
      this.set({ episodes: { ...this.state.episodes, [season]: episodes } });
    } catch { /* Rows fall back to file names; the list stays playable. */ }
    finally { this.pending.delete(season); }
  }
  invalidate(domains: string[]) {
    if (!domains.includes('library')) return;
    this.stale = true;
    if (this.watched) this.attached();
  }
  protected attached() {
    if (!this.stale || this.state.season === null) return;
    this.stale = false;
    void this.loadSeason(this.state.season);
  }
}
