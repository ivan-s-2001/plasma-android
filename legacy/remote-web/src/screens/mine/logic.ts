import { asFailure, type Api, type CommandFailure } from '../../components/api';
import { dayMonth, daysAgo, duration, episodeShort, fill, watchOf } from '../../components/format';
import { Controller } from '../../components/store';
import { messages, type Language } from '../../i18n';
import type { LibraryItem } from '../../protocol/v1';

const REFRESH_MS = 1_000;
export type ListCommand = 'library.continue' | 'library.favorites' | 'library.history';
export type MineTab = 'favorites' | 'history';

export interface ListState {
  items: LibraryItem[];
  page: number;
  totalPages: number;
  loading: 'initial' | 'more' | null;
  failure: CommandFailure | null;
}
export const itemKey = (item: LibraryItem) => item.episode ? `${item.media.mediaKey}|${item.episode.season}:${item.episode.episode}` : item.media.mediaKey;
function unique(existing: LibraryItem[], added: LibraryItem[]) {
  const seen = new Set(existing.map(itemKey));
  return [...existing, ...added.filter(item => !seen.has(itemKey(item)) && seen.add(itemKey(item)))];
}

/** One paged library list. A refresh keeps the old rows on screen until the new ones are complete. */
export class LibraryList extends Controller<ListState> {
  /** A newer question makes the answers of the older ones worthless. */
  private asked = 0;
  private stale = false;
  private refreshing?: ReturnType<typeof setTimeout>;
  constructor(private api: Api, private command: ListCommand) {
    super({ items: [], page: 0, totalPages: 0, loading: null, failure: null });
  }
  start() {
    if (!this.state.page && !this.state.loading) void this.reload();
    else if (this.stale) this.schedule();
  }
  async reload() {
    const asked = ++this.asked;
    this.stale = false;
    this.set({ loading: 'initial', failure: null });
    try {
      const { items, page, totalPages } = await this.api.run(this.command, { page: 1 });
      if (asked === this.asked) this.set({ items: unique([], items), page, totalPages, loading: null });
    } catch (error) { if (asked === this.asked) this.set({ loading: null, failure: asFailure(error) }); }
  }
  get hasMore() { return this.state.page > 0 && this.state.page < this.state.totalPages; }
  async more(retry = false) {
    if (this.state.loading || !this.hasMore || (this.state.failure && !retry)) return;
    const asked = ++this.asked;
    this.set({ loading: 'more', failure: null });
    try {
      const { items, page, totalPages } = await this.api.run(this.command, { page: this.state.page + 1 });
      if (asked === this.asked) this.set({ items: unique(this.state.items, items), page, totalPages, loading: null });
    } catch (error) { if (asked === this.asked) this.set({ loading: null, failure: asFailure(error) }); }
  }
  /** A row the TV has just dropped disappears at once; the refresh confirms it. */
  drop(key: string) { this.set({ items: this.state.items.filter(item => itemKey(item) !== key) }); }
  /** The library changed on the TV. */
  outdate() {
    if (!this.state.page && !this.state.loading) return;
    this.stale = true;
    if (this.watched) this.schedule();
  }
  protected attached() { if (this.stale) this.schedule(); }
  private schedule() {
    clearTimeout(this.refreshing);
    this.refreshing = setTimeout(() => void this.refresh(), REFRESH_MS);
  }
  /** Reads the loaded pages again without blanking them or moving the scroll. */
  async refresh() {
    if (!this.stale || !this.watched) return;
    // A running load answers an older question: ask again when it is over.
    if (this.state.loading) { this.schedule(); return; }
    const asked = ++this.asked, pages = Math.max(1, this.state.page);
    this.stale = false;
    try {
      let items: LibraryItem[] = [], totalPages = 0, page = 0;
      while (page < pages) {
        const result = await this.api.run(this.command, { page: page + 1 });
        if (asked !== this.asked) { this.stale = true; return; }
        items = unique(items, result.items); totalPages = result.totalPages; page++;
        if (page >= totalPages) break;
      }
      // An emptied list still counts as loaded.
      this.set({ items, totalPages, page: Math.max(1, Math.min(page, totalPages)), failure: null });
    } catch { this.stale = true; }
  }
}
export interface MineState {
  tab: MineTab;
  /** Row whose history action is on its way to the TV. */
  pending: string | null;
  actionFailure: CommandFailure | null;
}

export class MineController extends Controller<MineState> {
  readonly continuing: LibraryList;
  readonly favorites: LibraryList;
  readonly history: LibraryList;
  constructor(private api: Api) {
    super({ tab: 'favorites', pending: null, actionFailure: null });
    this.continuing = new LibraryList(api, 'library.continue');
    this.favorites = new LibraryList(api, 'library.favorites');
    this.history = new LibraryList(api, 'library.history');
  }
  start() { this.continuing.start(); this[this.state.tab].start(); }
  select(tab: MineTab) {
    this.set({ tab, actionFailure: null });
    this[tab].start();
  }
  /** Called only after the person confirmed the removal. */
  remove(item: LibraryItem) {
    return this.act(item, async () => {
      await this.api.run('history.remove', { mediaKey: item.media.mediaKey, ...(item.episode ? { episode: item.episode } : {}) }, { confirmed: true });
      this.history.drop(itemKey(item));
    });
  }
  mark(item: LibraryItem, watched: boolean) {
    return this.act(item, async () => {
      await this.api.run('history.markWatched', { mediaKey: item.media.mediaKey, watched, ...(item.episode ? { episode: item.episode } : {}) });
    });
  }
  private async act(item: LibraryItem, task: () => Promise<void>) {
    if (this.state.pending) return;
    this.set({ pending: itemKey(item), actionFailure: null });
    try {
      await task();
      this.invalidate(['library']);
      this.set({ pending: null });
    } catch (error) { this.set({ pending: null, actionFailure: asFailure(error) }); }
  }
  invalidate(domains: string[]) {
    if (!domains.includes('library') && !domains.includes('catalog')) return;
    for (const list of [this.continuing, this.favorites, this.history]) list.outdate();
  }
}

/** What history offers for a row: a film's state is known, an episode's is not always. */
export function markActions(item: LibraryItem): boolean[] {
  const progress = item.media.progress;
  if (item.media.type === 'movie') return [!progress?.watched];
  // The TV marks episodes; a series row without one cannot be marked (history.markWatched).
  if (!item.episode) return [];
  // The progress of a series row speaks of the episode only while that one is in progress.
  return progress && !progress.watched ? [true] : [true, false];
}

/** The accent line under a "continue watching" card (design system 8.19). */
export function continueLine(item: LibraryItem, language: Language, now = Date.now()): string {
  const words = messages[language];
  const episode = item.episode ? episodeShort(item.episode, language) : null;
  if (item.newEpisodes && episode) {
    const ago = item.episodeAirDate ? daysAgo(item.episodeAirDate, language, now) : null;
    return `${episode} · ${ago ? fill(words.aired, { ago }) : words.newEpisode}`;
  }
  const watch = watchOf(item.media.progress);
  if (watch.state === 'progress' && watch.remainingMs) {
    const time = duration(watch.remainingMs, language);
    return episode ? `${episode} · ${fill(words.remainingLower, { time })}` : fill(words.remaining, { time });
  }
  // A series without a position here offers its next episode.
  if (episode) return item.media.progress ? episode : fill(words.nextEpisodeLine, { episode });
  return '';
}
/** "Фильм · 2024 · добавлено 18 ноября" */
export function rowCaption(item: LibraryItem, tab: MineTab, language: Language): string {
  const words = messages[language];
  const day = (epochMs: number) => dayMonth(epochMs, language);
  const parts: (string | number | null | undefined)[] = [item.media.type === 'movie' ? words.movie : words.show];
  if (tab === 'favorites') {
    parts.push(item.media.year, item.newEpisodes ? words.newEpisodeOut : item.addedAtMs ? fill(words.addedOn, { date: day(item.addedAtMs) }) : null);
  } else {
    parts.push(item.episode ? episodeShort(item.episode, language) : item.media.year);
    const watch = watchOf(item.media.progress);
    if (watch.state === 'progress' && watch.remainingMs) parts.push(fill(words.remainingLower, { time: duration(watch.remainingMs, language) }));
    else if (watch.state === 'watched' && watch.at) parts.push(fill(words.watchedRow, { date: day(watch.at) }));
  }
  return parts.filter(Boolean).join(' · ');
}
