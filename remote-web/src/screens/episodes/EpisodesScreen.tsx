import { For, onSettled, Show, untrack } from 'solid-js';
import Busy from '../../components/Busy';
import { SeasonChips } from '../../components/Chips';
import EpisodeRow from '../../components/EpisodeRow';
import { failureText, failureTitle } from '../../components/failure';
import Header from '../../components/Header';
import { go, launcher } from '../../components/navigate';
import { releasesPath } from '../../components/paths';
import { seasonName } from '../../components/season';
import { api, cache } from '../../components/session';
import { useController } from '../../components/solid';
import StateBlock from '../../components/StateBlock';
import { cached } from '../../components/store';
import { t } from '../../i18n';
import { playFile, targetKey } from '../releases/logic';
import { EpisodesController, fileRows, releaseSubtitle, seasonsOf, unmatched, type FileRow } from './logic';
import './episodes.css';

function FileList(props: { rows: FileRow[]; busy: string | null; onPlay: (row: FileRow) => void }) {
  return <div class="episode-list">
    <For each={props.rows} keyed={row => row.fileId}>{row => <EpisodeRow
      title={row().ref ? `${row().ref!.episode}. ${row().title}` : row().title} stillUrl={row().stillUrl} durationMs={row().durationMs} sizeBytes={row().sizeBytes} progress={row().progress}
      busy={props.busy === `file:${row().fileId}`} disabled={props.busy !== null} onPlay={() => props.onPlay(row())} />}</For>
  </div>;
}

export default function EpisodesScreen(props: { mediaKey: string; sourceId: string; releaseId: string }) {
  // Read once on purpose: the shell remounts the screen for another path.
  const target = untrack(() => ({ mediaKey: props.mediaKey, sourceId: props.sourceId, releaseId: props.releaseId }));
  const controller = cached(cache, targetKey('episodes', target), () => new EpisodesController(api, cache, target));
  const state = useController(controller);
  const launch = useController(launcher);
  onSettled(() => { void controller.load(); });
  const files = () => state().result?.files ?? [];
  const seasons = () => seasonsOf(files());
  const rows = () => { const season = state().season; return season === null ? [] : fileRows(files(), state().episodes[season], season); };
  const others = () => fileRows(unmatched(files()), undefined, null);
  const play = (row: FileRow) => void launcher.run(`file:${row.fileId}`, alive =>
    playFile({ api, cache, go }, alive, { ...controller.target, infoHash: controller.state.result!.infoHash, fileId: row.fileId, episode: row.ref }));
  const busy = () => launch().busy;
  return <>
    <Header back title={t(state().media?.type === 'movie' ? 'releaseFilesTitle' : 'releaseEpisodes')} />
    <p class="subtitle">{releaseSubtitle(state().media, state().release)}</p>
    <Show when={state().result} fallback={
      <Show when={state().failure} fallback={<Busy label={t('readingFiles')} />}>
        {failure => <Show when={failure().code === 'NOT_FOUND'} fallback={<StateBlock error title={t('filesFailed')} text={failureText(failure()) ?? failureTitle(failure())} action={t('retry')} onAction={() => void controller.load()} />}>
          <StateBlock error title={t('releaseGone')} text={t('releaseGoneText')} action={t('toReleases')} onAction={() => { cache.delete(`releases:${controller.target.mediaKey}`); go(releasesPath(controller.target.mediaKey)); }} />
        </Show>}
      </Show>}>
      <Show when={files().length} fallback={<StateBlock icon="film" title={t('noFiles')} />}>
        <Show when={seasons().length}>
          <div class="episode-seasons"><SeasonChips seasons={seasons()} selected={state().season} label={seasonName} onSelect={season => controller.selectSeason(season)} /></div>
          <FileList rows={rows()} busy={busy()} onPlay={play} />
        </Show>
        <Show when={others().length}>
          <Show when={seasons().length}><h2 class="others">{t('otherFiles')}</h2></Show>
          <FileList rows={others()} busy={busy()} onPlay={play} />
        </Show>
      </Show>
    </Show>
  </>;
}
