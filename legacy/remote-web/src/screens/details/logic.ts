import { asFailure, type Api, type CommandFailure } from '../../components/api';
import { Controller } from '../../components/store';
import type { Episode, MediaDetails } from '../../protocol/v1';

const REFRESH_MS = 1_000;

export interface DetailsState {
  details: MediaDetails | null;
  failure: CommandFailure | null;
  season: number | null;
  episodes: Partial<Record<number, Episode[]>>;
  episodesFailure: CommandFailure | null;
  favoritePending: boolean;
  favoriteFailure: CommandFailure | null;
}

/** Numbered seasons first, specials (season 0) last. */
export const orderSeasons = (seasons: number[]) => [...seasons].sort((a, b) => (a || Infinity) - (b || Infinity));

export class DetailsController extends Controller<DetailsState> {
  private loading = false;
  private stale = false;
  private refreshing?: ReturnType<typeof setTimeout>;
  private pendingSeasons = new Set<number>();
  constructor(private api: Api, readonly mediaKey: string) {
    super({ details: null, failure: null, season: null, episodes: {}, episodesFailure: null, favoritePending: false, favoriteFailure: null });
  }
  async load() {
    if (this.loading || this.state.details) return;
    this.loading = true;
    this.set({ failure: null });
    try {
      const { details } = await this.api.run('catalog.details', { mediaKey: this.mediaKey });
      this.set({ details });
      if (details.media.type === 'tv' && details.seasons.length) {
        const season = this.state.season ?? orderSeasons(details.seasons)[0];
        this.selectSeason(season);
      }
    } catch (error) { this.set({ failure: asFailure(error) }); }
    finally { this.loading = false; }
  }
  selectSeason(season: number) {
    this.set({ season, episodesFailure: null });
    if (!this.state.episodes[season]) void this.loadSeason(season);
  }
  async loadSeason(season: number) {
    if (this.pendingSeasons.has(season)) return;
    this.pendingSeasons.add(season);
    try {
      const { episodes } = await this.api.run('catalog.season', { mediaKey: this.mediaKey, season });
      this.set({ episodes: { ...this.state.episodes, [season]: episodes } });
    } catch (error) { if (this.state.season === season) this.set({ episodesFailure: asFailure(error) }); }
    finally { this.pendingSeasons.delete(season); }
  }
  async toggleFavorite() {
    if (this.state.favoritePending || !this.state.details) return;
    this.set({ favoritePending: true, favoriteFailure: null });
    try {
      const { favorite } = await this.api.run('favorite.toggle', { mediaKey: this.mediaKey });
      this.set({ favoritePending: false, details: { ...this.state.details!, favorite } });
    } catch (error) { this.set({ favoritePending: false, favoriteFailure: asFailure(error) }); }
  }
  invalidate(domains: string[]) {
    if (!domains.includes('library') && !domains.includes('catalog')) return;
    this.stale = true;
    if (this.watched) this.scheduleRefresh();
  }
  protected attached() { if (this.stale) this.scheduleRefresh(); }
  private scheduleRefresh() {
    clearTimeout(this.refreshing);
    this.refreshing = setTimeout(() => void this.refresh(), REFRESH_MS);
  }
  /** Progress and favourite changed on the TV: update in place, keep the old content on failure. */
  async refresh() {
    if (!this.stale || !this.state.details || this.state.favoritePending) return;
    this.stale = false;
    const season = this.state.season;
    try {
      const { details } = await this.api.run('catalog.details', { mediaKey: this.mediaKey });
      this.set({ details });
      if (season !== null) {
        const { episodes } = await this.api.run('catalog.season', { mediaKey: this.mediaKey, season });
        this.set({ episodes: { [season]: episodes } });
        if (this.state.season !== season && this.state.season !== null) void this.loadSeason(this.state.season);
      }
    } catch { this.stale = true; }
  }
}
