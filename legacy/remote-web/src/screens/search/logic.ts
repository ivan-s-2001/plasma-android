import { asFailure, type Api, type CommandFailure } from '../../components/api';
import { Controller } from '../../components/store';
import type { CatalogGenre, CatalogSearchResult, CatalogSort, MediaSummary, MediaType } from '../../protocol/v1';

export const SORTS: CatalogSort[] = ['FOR_YOU', 'POPULAR', 'RATING', 'NEWEST'];
export const DEBOUNCE_MS = 350;
const REFRESH_MS = 2_000;
/** A page can come back empty after TV-side type filtering; do not stop on the first one. */
const EMPTY_PAGES = 3;

export interface SearchState {
  type: MediaType;
  /** What is typed; `applied` is what the results answer. */
  query: string;
  applied: string;
  genre: string | null;
  sort: CatalogSort;
  genres: Partial<Record<MediaType, CatalogGenre[]>>;
  items: MediaSummary[];
  page: number;
  totalPages: number;
  loading: 'initial' | 'more' | null;
  failure: CommandFailure | null;
  moreFailure: CommandFailure | null;
}

function unique(existing: MediaSummary[], added: MediaSummary[]) {
  const seen = new Set(existing.map(item => item.mediaKey));
  return added.filter(item => !seen.has(item.mediaKey) && seen.add(item.mediaKey));
}

export class SearchController extends Controller<SearchState> {
  /** Every new question gets a number; answers to older ones are dropped. */
  private asked = 0;
  private typing?: ReturnType<typeof setTimeout>;
  private refreshing?: ReturnType<typeof setTimeout>;
  private stale = false;
  constructor(private api: Api) {
    super({ type: 'movie', query: '', applied: '', genre: null, sort: 'FOR_YOU', genres: {}, items: [], page: 0, totalPages: 0, loading: null, failure: null, moreFailure: null });
  }
  start() {
    if (!this.state.page && !this.state.loading) void this.reload();
    void this.loadGenres();
  }
  setQuery(query: string) {
    if (query === this.state.query) return;
    this.set({ query });
    clearTimeout(this.typing);
    this.typing = setTimeout(() => this.submit(), DEBOUNCE_MS);
  }
  submit() {
    clearTimeout(this.typing);
    const applied = this.state.query.trim();
    if (applied === this.state.applied) return;
    this.set({ applied });
    void this.reload();
  }
  setType(type: MediaType) {
    if (type === this.state.type) return;
    this.set({ type, genre: null });
    void this.reload(); void this.loadGenres();
  }
  setGenre(genre: string | null) { if (genre !== this.state.genre) { this.set({ genre }); void this.reload(); } }
  setSort(sort: CatalogSort) { if (sort !== this.state.sort) { this.set({ sort }); void this.reload(); } }
  private request(page: number): Promise<CatalogSearchResult> {
    const { applied, type, genre, sort } = this.state;
    return applied ? this.api.run('catalog.search', { query: applied, type, page })
      : this.api.run('catalog.browse', { type, sort, page, ...(genre ? { genre } : {}) });
  }
  /** Reads from `page` until something new appears; `null` when a newer question replaced this one. */
  private async collect(asked: number, page: number, existing: MediaSummary[]) {
    for (let attempt = 1; ; attempt++, page++) {
      const result = await this.request(page);
      if (asked !== this.asked) return null;
      const added = unique(existing, result.items);
      if (added.length || page >= result.totalPages || attempt >= EMPTY_PAGES)
        return { items: [...existing, ...added], page, totalPages: result.totalPages };
    }
  }
  async reload() {
    const asked = ++this.asked;
    this.stale = false;
    this.set({ items: [], page: 0, totalPages: 0, loading: 'initial', failure: null, moreFailure: null });
    try {
      const next = await this.collect(asked, 1, []);
      if (next) this.set({ ...next, loading: null });
    } catch (error) {
      if (asked === this.asked) this.set({ loading: null, failure: asFailure(error) });
    }
  }
  get hasMore() { return this.state.page > 0 && this.state.page < this.state.totalPages; }
  async loadMore(retry = false) {
    if (this.state.loading || !this.hasMore || (this.state.moreFailure && !retry)) return;
    const asked = ++this.asked;
    this.set({ loading: 'more', moreFailure: null });
    try {
      const next = await this.collect(asked, this.state.page + 1, this.state.items);
      if (next) this.set({ ...next, loading: null });
    } catch (error) {
      if (asked === this.asked) this.set({ loading: null, moreFailure: asFailure(error) });
    }
  }
  async loadGenres() {
    const type = this.state.type;
    if (this.state.genres[type]) return;
    try {
      const { genres } = await this.api.run('catalog.genres', { type });
      this.set({ genres: { ...this.state.genres, [type]: genres } });
    } catch { /* The chip stays "all genres"; the next visit asks again. */ }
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
  /** Re-reads the loaded pages (watch badges) without blanking the grid or moving the scroll. */
  async refresh() {
    if (!this.stale || this.state.loading || !this.state.page) return;
    const asked = this.asked, pages = this.state.page;
    this.stale = false;
    try {
      let items: MediaSummary[] = [], totalPages = 0;
      for (let page = 1; page <= pages; page++) {
        const result = await this.request(page);
        if (asked !== this.asked) { this.stale = true; return; }
        items = [...items, ...unique(items, result.items)];
        totalPages = result.totalPages;
      }
      this.set({ items, totalPages });
    } catch { this.stale = true; }
  }
}
