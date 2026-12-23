import { createSignal, For, Match, onSettled, Show, Switch, untrack } from 'solid-js';
import Busy from '../../components/Busy';
import { Chip } from '../../components/Chips';
import { failureText, failureTitle } from '../../components/failure';
import { breakable, fill, hyphenate, releaseCount, size } from '../../components/format';
import Header from '../../components/Header';
import Icon, { type IconName } from '../../components/Icon';
import { go, launcher } from '../../components/navigate';
import Panel from '../../components/Panel';
import { api, cache } from '../../components/session';
import Sheet from '../../components/Sheet';
import { useSheet } from '../../components/sheet';
import { useController } from '../../components/solid';
import StateBlock from '../../components/StateBlock';
import { cached } from '../../components/store';
import { language, t, type MessageKey } from '../../i18n';
import type { Release } from '../../protocol/v1';
import { REASONS } from '../settings/fields';
import { searchServersController } from '../search-servers/session';
import { filterReleases, openRelease, qualitiesOf, RELEASE_SORTS, ReleasesController, releaseTags, voicesOf, type ReleaseSort, type TagKind } from './logic';
import '../../components/panel.css';
import './releases.css';

const sortNames: Record<ReleaseSort, MessageKey> = { seeds: 'sortSeeds', size: 'sortSize', source: 'sortSource' };
const stages: Record<string, MessageKey> = { queued: 'queuedReleases', results: 'receivingReleases' };
const tagIcons: Partial<Record<TagKind, IconName>> = { audio: 'headphones', original: 'headphones', subtitles: 'subtitles' };
const launchKey = (release: Release) => `release:${JSON.stringify([release.sourceId, release.releaseId])}`;

function ReleaseCard(props: { release: Release; busy: boolean; disabled: boolean; onOpen: () => void }) {
  const tags = () => releaseTags(props.release, { quality: t('unknownQuality'), voice: t('unknownVoice') });
  return <button type="button" class={['release', { dead: props.release.seeds === 0 }]} disabled={props.disabled} aria-busy={props.busy ? 'true' : undefined} onClick={() => props.onOpen()}>
    <span class="release-title" lang={language()}>{hyphenate(breakable(props.release.title))}</span>
    <span class="tags">
      <For each={tags()} keyed={tag => `${tag.kind}:${tag.text}`}>{tag => <span class={['tag', tag().kind]}><Show when={tagIcons[tag().kind]}><Icon name={tagIcons[tag().kind]!} /></Show><span>{tag().text}</span></span>}</For>
    </span>
    <span class="release-meta">
      <Show when={props.release.sizeBytes}><span>{size(props.release.sizeBytes!, language())}</span></Show>
      <Show when={props.release.seeds != null}><span class={['seeds', { none: props.release.seeds === 0 }]}><Icon name="seeds" /><span class="sr-only">{t('seeds')}</span>{props.release.seeds}</span></Show>
      <Show when={props.release.trackers?.length}><span class="trackers">{props.release.trackers!.join(', ')}</span></Show>
    </span>
    <Show when={props.busy}><Busy label={t('readingFiles')} /></Show>
  </button>;
}

export default function ReleasesScreen(props: { mediaKey: string }) {
  // Read once on purpose: the shell remounts the screen for another path.
  const mediaKey = untrack(() => props.mediaKey);
  const key = `releases:${mediaKey}`;
  const controller = cached(cache, key, () => new ReleasesController(api, cache, key, mediaKey));
  const state = useController(controller);
  const servers = useController(searchServersController());
  const launch = useController(launcher);
  const sheet = useSheet<'quality' | 'voice' | 'sort' | 'source'>();
  const [remember, setRemember] = createSignal(false);
  const openSource = () => { setRemember(false); sheet.show('source'); };
  onSettled(() => { controller.start(); searchServersController().start(); });
  const shown = () => filterReleases(state().items, state().filters);
  const subtitle = () => [state().media?.title, state().media?.year, state().phase === 'done' ? releaseCount(state().items.length, language()) : null].filter(Boolean).join(' · ');
  const source = () => {
    const { name, pinnedId, pinnedName, oneTimeId } = state().server;
    if (oneTimeId) return name ?? oneTimeId;
    return pinnedId ? pinnedName ?? t('autoSource') : name ? `${t('autoSource')} · ${name}` : t('autoSource');
  };
  const autoCaption = () => { const name = state().server.name; return name ? fill(t('sourceAutoNow'), { name }) : undefined; };
  /** A one-time "Auto" is not expressible while a server is pinned; the TV inherits the mode. */
  const autoDisabled = () => !remember() && !!state().server.pinnedId;
  /** The sheet lists the enabled queue; a status appears only when the phone checked it (A22). */
  const sourceStatus = (id: string) => {
    const queue = servers();
    const failure = queue.checkFailures[id];
    if (failure) return failureTitle(failure);
    const check = queue.checks[id];
    return check ? t(REASONS[check.reason]) : undefined;
  };
  const open = (release: Release) => void launcher.run(launchKey(release), async alive => {
    const media = controller.state.media!;
    try { await openRelease({ api, cache, go }, media, release, alive); }
    catch (error) {
      // Release handles die with the TV process: a missing one means the list is stale.
      if ((error as { code?: string }).code === 'NOT_FOUND' && alive()) void controller.search();
      throw error;
    }
  });
  return <>
    <Header back title={t('releases')} />
    <p class="subtitle">{subtitle()}</p>
    <Show when={state().phase === 'done' || state().phase === 'failed'}>
      <div class="chips release-chips">
        <button type="button" class="chip source" aria-haspopup="dialog" onClick={openSource}><Icon name="server" />{source()}<Icon name="chevron" class="chip-more" /></button>
        <Show when={state().items.length}>
          <Show when={qualitiesOf(state().items).length}><Chip menu label={state().filters.quality ?? t('quality')} active={!!state().filters.quality} onClick={() => sheet.show('quality')} /></Show>
          <Show when={voicesOf(state().items).length}><Chip menu label={state().filters.voice ?? t('voice')} active={!!state().filters.voice} onClick={() => sheet.show('voice')} /></Show>
          <Chip menu label={t(sortNames[state().filters.sort])} active={state().filters.sort !== 'seeds'} onClick={() => sheet.show('sort')} />
        </Show>
      </div>
    </Show>
    <Switch>
      <Match when={state().phase === 'searching'}>
        <Busy label={t(stages[state().progress?.stage ?? ''] ?? 'searchingReleases')} fraction={state().progress?.fraction} />
      </Match>
      <Match when={state().phase === 'failed' && state().failure}>{failure => <>
        <StateBlock error title={t('releasesFailed')} text={failureText(failure()) ?? failureTitle(failure())} action={t('retry')} onAction={() => void controller.search(state().server.oneTimeId)} />
        <Show when={state().server.pinnedId && !state().server.oneTimeId}>
          <div class="panel-actions"><button type="button" class="btn secondary grow" onClick={() => void controller.pickSource(null, true)}>{t('switchToAuto')}</button></div>
        </Show>
      </>}</Match>
      <Match when={!state().items.length}><StateBlock icon="search" title={t('releasesEmpty')} text={t('releasesEmptyText')} action={t('chooseOtherServer')} onAction={openSource} /></Match>
      <Match when={!shown().length}><StateBlock icon="search" title={t('filtersEmpty')} action={t('resetFilters')} onAction={() => controller.resetFilters()} /></Match>
      <Match when={true}>
        <div class="release-list">
          <For each={shown()}>{release => <ReleaseCard release={release} busy={launch().busy === launchKey(release)} disabled={launch().busy !== null} onOpen={() => open(release)} />}</For>
        </div>
      </Match>
    </Switch>
    <Show when={sheet.open() === 'quality'}>
      <Sheet title={t('quality')} selected={state().filters.quality ?? ''} onClose={sheet.close}
        options={[{ id: '', label: t('anyQuality') }, ...qualitiesOf(state().items).map(value => ({ id: value, label: value }))]}
        onSelect={id => { controller.setFilters({ quality: id || null }); sheet.close(); }} />
    </Show>
    <Show when={sheet.open() === 'voice'}>
      <Sheet title={t('voice')} selected={state().filters.voice ?? ''} onClose={sheet.close}
        options={[{ id: '', label: t('anyVoice') }, ...voicesOf(state().items).map(value => ({ id: value, label: value }))]}
        onSelect={id => { controller.setFilters({ voice: id || null }); sheet.close(); }} />
    </Show>
    <Show when={sheet.open() === 'sort'}>
      <Sheet title={t('sort')} selected={state().filters.sort} onClose={sheet.close}
        options={RELEASE_SORTS.map(sort => ({ id: sort, label: t(sortNames[sort]) }))}
        onSelect={id => { controller.setFilters({ sort: id as ReleaseSort }); sheet.close(); }} />
    </Show>
    <Show when={sheet.open() === 'source'}>
      <Panel title={t('sourceLabel')} onClose={sheet.close}>
        <p class="panel-text">{t('sourceSheetText')}</p>
        <div class="sheet-list" role="radiogroup">
          {([
            { id: '', label: t('autoSource'), caption: autoDisabled() ? t('autoNeedsRemember') : autoCaption(), disabled: autoDisabled() },
            ...servers().servers.filter(server => server.enabled).map(server => ({ id: server.id, label: server.name, caption: sourceStatus(server.id), disabled: false })),
          ] as { id: string; label: string; caption: string | null | undefined; disabled: boolean }[]).map(option => {
            const selected = () => (state().server.oneTimeId ?? state().server.pinnedId ?? '') === option.id;
            return <button type="button" class="sheet-row" role="radio" aria-checked={selected() ? 'true' : 'false'} disabled={option.disabled}
              onClick={() => { if (!option.disabled) { void controller.pickSource(option.id || null, remember()); sheet.close(); } }}>
              <span>{option.label}<Show when={option.caption}><small>{option.caption}</small></Show></span>
              <Show when={selected()}><Icon name="check" /></Show>
            </button>;
          })}
        </div>
        <button type="button" class="toggle-row" role="switch" aria-checked={remember() ? 'true' : 'false'} onClick={() => setRemember(value => !value)}>
          <span>{t('rememberSource')}</span><span class="toggle" aria-hidden="true" />
        </button>
      </Panel>
    </Show>
    <Show when={state().sourceFailure}>{failure => <div class="source-failure" role="alert">
      <Icon name="info" /><span>{failureTitle(failure())}<Show when={failureText(failure())}><small>{failureText(failure())}</small></Show></span>
    </div>}</Show>
  </>;
}
