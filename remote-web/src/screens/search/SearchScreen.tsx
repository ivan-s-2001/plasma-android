import { Match, onSettled, Repeat, Show, Switch } from 'solid-js';
import Busy from '../../components/Busy';
import { Chip } from '../../components/Chips';
import { failureText, failureTitle } from '../../components/failure';
import Header from '../../components/Header';
import Icon from '../../components/Icon';
import PosterGrid from '../../components/PosterGrid';
import { api, cache } from '../../components/session';
import Sheet from '../../components/Sheet';
import { useSheet } from '../../components/sheet';
import { useController } from '../../components/solid';
import StateBlock from '../../components/StateBlock';
import { cached } from '../../components/store';
import { t, type MessageKey } from '../../i18n';
import { remoteState } from '../../remote';
import type { CatalogSort } from '../../protocol/v1';
import { SearchController, SORTS } from './logic';
import './search.css';

const sortNames: Record<CatalogSort, MessageKey> = { FOR_YOU: 'sortForYou', POPULAR: 'sortPopular', RATING: 'sortRating', NEWEST: 'sortNewest' };
/** The next page is requested this far before the end of the grid comes into view. */
const AHEAD_PX = 600;

export default function SearchScreen() {
  const controller = cached(cache, 'search', () => new SearchController(api));
  const state = useController(controller);
  const sheet = useSheet<'genre' | 'sort'>();
  let end: HTMLDivElement | undefined;
  onSettled(() => {
    const near = () => !!end && end.getBoundingClientRect().top < window.innerHeight + AHEAD_PX;
    const more = () => { if (near()) void controller.loadMore(); };
    const observer = new IntersectionObserver(more, { rootMargin: `${AHEAD_PX}px` });
    if (end) observer.observe(end);
    // A short page may leave the end visible, which the observer does not report twice.
    let frame = 0;
    const stop = controller.subscribe(next => { if (!next.loading) { cancelAnimationFrame(frame); frame = requestAnimationFrame(more); } });
    controller.start();
    return () => { observer.disconnect(); stop(); cancelAnimationFrame(frame); };
  });
  const browsing = () => !state().query.trim();
  const genres = () => state().genres[state().type] ?? [];
  const genreName = () => genres().find(genre => genre.id === state().genre)?.label ?? t('allGenres');
  const changed = (change: () => void) => { window.scrollTo(0, 0); change(); };
  return <>
    <Header title={t('search')} />
    <Show when={remoteState().status === 'offline'}><p class="network">{t('network')}</p></Show>
    <form class="field" role="search" onSubmit={event => { event.preventDefault(); controller.submit(); (document.activeElement as HTMLElement | null)?.blur(); }}>
      <Icon name="search" />
      <input type="search" enterkeyhint="search" autocomplete="off" maxlength="200" aria-label={t('searchPlaceholder')} placeholder={t('searchPlaceholder')}
        value={state().query} onInput={event => controller.setQuery(event.currentTarget.value)} />
      <Show when={state().query}><button type="button" class="field-clear" aria-label={t('clearQuery')} onClick={() => { controller.setQuery(''); controller.submit(); }}><Icon name="close" /></button></Show>
    </form>
    <div class="chips search-chips">
      <Chip pressed label={t('movies')} active={state().type === 'movie'} onClick={() => changed(() => controller.setType('movie'))} />
      <Chip pressed label={t('shows')} active={state().type === 'tv'} onClick={() => changed(() => controller.setType('tv'))} />
      {/* Text search takes neither genre nor order (protocol catalog.search). */}
      <Show when={browsing()}>
        <Chip menu label={genreName()} active={!!state().genre} onClick={() => { void controller.loadGenres(); sheet.show('genre'); }} />
        <Chip menu label={t(sortNames[state().sort])} active={state().sort !== 'POPULAR'} onClick={() => sheet.show('sort')} />
      </Show>
    </div>
    <div class="search-results" aria-busy={state().loading ? 'true' : undefined}>
      <Switch fallback={<PosterGrid items={state().items} rated />}>
        <Match when={state().loading === 'initial' || (!state().page && !state().failure)}>
          <div class="grid" role="status" aria-label={t('loading')}><Repeat count={9}>{() => <span class="card"><span class="poster skeleton" /></span>}</Repeat></div>
        </Match>
        <Match when={state().failure}>{failure => <StateBlock error title={t('searchFailed')} text={failureText(failure()) ?? failureTitle(failure())} action={t('retry')} onAction={() => void controller.reload()} />}</Match>
        <Match when={!state().items.length}>
          <StateBlock icon="search" title={t('searchEmpty')} text={t(state().applied ? 'searchEmptyText' : 'browseEmptyText')} />
        </Match>
      </Switch>
      <Show when={state().loading === 'more'}><Busy label={t('loading')} /></Show>
      <Show when={state().moreFailure}>{failure => <StateBlock error title={t('moreFailed')} text={failureText(failure()) ?? failureTitle(failure())} action={t('retry')} onAction={() => void controller.loadMore(true)} />}</Show>
      <div class="search-end" ref={element => { end = element; }} />
    </div>
    <Show when={sheet.open() === 'genre'}>
      <Sheet title={t('genre')} selected={state().genre ?? ''} onClose={sheet.close}
        options={[{ id: '', label: t('allGenres') }, ...genres()]}
        onSelect={id => { changed(() => controller.setGenre(id || null)); sheet.close(); }} />
    </Show>
    <Show when={sheet.open() === 'sort'}>
      <Sheet title={t('sort')} selected={state().sort} onClose={sheet.close}
        options={SORTS.map(sort => ({ id: sort, label: t(sortNames[sort]) }))}
        onSelect={id => { changed(() => controller.setSort(id as CatalogSort)); sheet.close(); }} />
    </Show>
  </>;
}
