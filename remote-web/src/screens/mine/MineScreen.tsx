import { createMemo, For, Match, onSettled, Show, Switch, untrack } from 'solid-js';
import Artwork from '../../components/Artwork';
import Busy from '../../components/Busy';
import { Chip } from '../../components/Chips';
import ConfirmSheet from '../../components/ConfirmSheet';
import { failureText, failureTitle } from '../../components/failure';
import { hyphenate, watchOf } from '../../components/format';
import Header from '../../components/Header';
import Icon from '../../components/Icon';
import Link from '../../components/Link';
import { go } from '../../components/navigate';
import Panel from '../../components/Panel';
import { detailsPath } from '../../components/paths';
import { api, cache } from '../../components/session';
import { useSheet } from '../../components/sheet';
import { useController } from '../../components/solid';
import StateBlock from '../../components/StateBlock';
import { cached } from '../../components/store';
import { language, t } from '../../i18n';
import { remoteState } from '../../remote';
import type { LibraryItem } from '../../protocol/v1';
import { continueLine, itemKey, LibraryList, markActions, MineController, rowCaption, type MineTab } from './logic';
import '../../components/panel.css';
import './mine.css';

/** The next page is requested this far before the end comes into view. */
const AHEAD_PX = 400;

/** Calls `near` while the element it is attached to is close to the visible area. */
function useNearEnd(near: () => void, subscribe: (listener: () => void) => () => void) {
  let end: HTMLElement | undefined;
  onSettled(() => {
    if (!end) return;
    let visible = false, frame = 0;
    const observer = new IntersectionObserver(entries => { visible = entries.some(entry => entry.isIntersecting); if (visible) near(); }, { rootMargin: `0px ${AHEAD_PX}px ${AHEAD_PX}px` });
    observer.observe(end);
    // A short page may leave the end visible, which the observer does not report twice.
    const stop = subscribe(() => { cancelAnimationFrame(frame); frame = requestAnimationFrame(() => { if (visible) near(); }); });
    return () => { observer.disconnect(); stop(); cancelAnimationFrame(frame); };
  });
  return (element: HTMLElement) => { end = element; };
}

function ContinueRow(props: { list: LibraryList }) {
  const list = untrack(() => props.list);
  const state = useController(list);
  const end = useNearEnd(() => void list.more(), listener => list.subscribe(listener));
  const waiting = () => !state().page && !state().failure;
  return <Show when={waiting() || state().items.length || state().failure}>
    <section class="continue" aria-busy={state().loading ? 'true' : undefined}>
      <h2>{t('continueWatching')}</h2>
      <Show when={!state().failure || state().items.length} fallback={
        <StateBlock error title={t('listFailed')} text={failureText(state().failure!) ?? failureTitle(state().failure!)} action={t('retry')} onAction={() => void list.reload()} />}>
        <Show when={!waiting()} fallback={<div class="continue-row" role="status" aria-label={t('loading')}><span class="continue-card"><span class="continue-art skeleton" /></span><span class="continue-card"><span class="continue-art skeleton" /></span></div>}>
          <div class="continue-row">
            <For each={state().items} keyed={itemKey}>{item => {
              const progress = () => { const watch = watchOf(item().media.progress); return !item().newEpisodes && watch.state === 'progress' ? watch.fraction : null; };
              return <Link class="continue-card" href={detailsPath(item().media.mediaKey)}>
                <span class="continue-art">
                  <Artwork url={item().backdropUrl ?? item().media.posterUrl} />
                  <Show when={item().newEpisodes}><span class="pill">{t('newEpisode')}</span></Show>
                  <Show when={progress() !== null}><span class="progress" aria-hidden="true"><span style={{ width: `${Math.round(progress()! * 100)}%` }} /></span></Show>
                </span>
                <span class="continue-title" lang={language()}>{hyphenate(item().media.title)}</span>
                <Show when={continueLine(item(), language())}><span class="continue-line">{continueLine(item(), language())}</span></Show>
              </Link>;
            }}</For>
            <span class="continue-end" ref={end} />
          </div>
        </Show>
      </Show>
    </section>
  </Show>;
}

function Rows(props: { list: LibraryList; tab: MineTab; pending: string | null; onActions: (item: LibraryItem) => void }) {
  const list = untrack(() => props.list);
  const state = useController(list);
  const end = useNearEnd(() => void list.more(), listener => list.subscribe(listener));
  return <div class="library" aria-busy={state().loading ? 'true' : undefined}>
    <Switch>
      <Match when={!state().page && !state().failure}><Busy label={t('loading')} /></Match>
      <Match when={!state().items.length && state().failure}>{failure => <StateBlock error title={t('listFailed')} text={failureText(failure()) ?? failureTitle(failure())} action={t('retry')} onAction={() => void list.reload()} />}</Match>
      <Match when={!state().items.length}>
        <StateBlock icon="mine" title={t(props.tab === 'favorites' ? 'favoritesEmpty' : 'historyEmpty')} text={t(props.tab === 'favorites' ? 'favoritesEmptyText' : 'historyEmptyText')} action={t('findMovie')} onAction={() => go('/search')} />
      </Match>
      <Match when={true}>
        <ul class="rows">
          <For each={state().items} keyed={itemKey}>{item => <li class="row">
            <Link class="row-link" href={detailsPath(item().media.mediaKey)}>
              <span class="row-poster"><Artwork url={item().media.posterUrl} /></span>
              <span class="row-text">
                <span class="row-title" lang={language()}>{hyphenate(item().media.title)}</span>
                <span class="row-caption">{rowCaption(item(), props.tab, language())}</span>
              </span>
              <Show when={props.tab === 'favorites'}><Icon name="right" class="row-chevron" /></Show>
            </Link>
            <Show when={props.tab === 'history'}>
              <button type="button" class="row-more" aria-haspopup="dialog" aria-label={`${t('actions')}: ${item().media.title}`} disabled={props.pending !== null} onClick={() => props.onActions(item())}><Icon name="more" /></button>
            </Show>
          </li>}</For>
        </ul>
      </Match>
    </Switch>
    <Show when={state().loading === 'more'}><Busy label={t('loading')} /></Show>
    <Show when={!!state().items.length && state().failure}>{failure => <StateBlock error title={t('moreFailed')} text={failureText(failure()) ?? failureTitle(failure())} action={t('retry')} onAction={() => void list.more(true)} />}</Show>
    <div class="library-end" ref={end} />
  </div>;
}

export default function MineScreen() {
  const controller = cached(cache, 'mine', () => new MineController(api));
  const state = useController(controller);
  const sheet = useSheet<'actions' | 'remove'>();
  // The row the sheets speak about; it is read only while one of them is open.
  let chosen: LibraryItem | undefined;
  const subject = createMemo(() => sheet.open() ? chosen : undefined);
  onSettled(() => { controller.start(); });
  const list = createMemo(() => controller[state().tab]);
  const mark = (item: LibraryItem, watched: boolean) => { sheet.close(); void controller.mark(item, watched); };
  return <>
    <Header title={t('mine')} />
    <Show when={remoteState().status === 'offline'}><p class="network">{t('network')}</p></Show>
    <ContinueRow list={controller.continuing} />
    <div class="chips mine-chips">
      <Chip pressed label={t('favorites')} active={state().tab === 'favorites'} onClick={() => controller.select('favorites')} />
      <Chip pressed label={t('history')} active={state().tab === 'history'} onClick={() => controller.select('history')} />
    </div>
    <Show when={state().actionFailure}>{failure => <p class="inline-error mine-error" role="alert">{failureTitle(failure())}</p>}</Show>
    <Show when={list()} keyed>{current => <Rows list={current} tab={state().tab} pending={state().pending}
      onActions={item => { chosen = item; sheet.show('actions'); }} />}</Show>
    <Show when={sheet.open() === 'actions' && subject()}>
      <Panel title={subject()!.media.title} class="actions-panel" onClose={sheet.close}>
        <For each={markActions(subject()!)}>{watched => <button type="button" class="sheet-row" onClick={() => mark(subject()!, watched)}>
          <span>{t(watched ? 'markWatched' : 'markUnwatched')}</span>
        </button>}</For>
        <button type="button" class="sheet-row danger" onClick={() => sheet.swap('remove')}><span>{t('removeHistory')}</span></button>
      </Panel>
    </Show>
    <Show when={sheet.open() === 'remove' && subject()}>
      <ConfirmSheet title={t('removeHistoryTitle')} text={`${subject()!.media.title}. ${t('removeHistoryText')}`} action={t('remove')} onClose={sheet.close}
        onConfirm={() => { const item = subject()!; sheet.close(); void controller.remove(item); }} />
    </Show>
  </>;
}
