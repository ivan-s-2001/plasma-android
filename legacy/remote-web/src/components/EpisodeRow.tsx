import { Show } from 'solid-js';
import { language, t } from '../i18n';
import type { WatchProgress } from '../protocol/v1';
import Artwork from './Artwork';
import { Spinner } from './Busy';
import { duration, fill, hyphenate, size, watchOf } from './format';
import Icon from './Icon';
import WatchBadge from './WatchBadge';

/** An episode or a file of a release; the whole row starts it on the TV. */
export default function EpisodeRow(props: {
  title: string; stillUrl?: string | null; durationMs?: number | null; sizeBytes?: number; progress?: WatchProgress | null;
  busy?: boolean; disabled?: boolean; onPlay: () => void;
}) {
  const watch = () => watchOf(props.progress);
  const caption = () => {
    const state = watch();
    return [
      props.durationMs ? duration(props.durationMs, language()) : null,
      props.sizeBytes ? size(props.sizeBytes, language(), 1) : null,
      state.state === 'progress' && state.remainingMs ? fill(t('remainingLower'), { time: duration(state.remainingMs, language()) }) : null,
    ].filter(Boolean).join(' · ');
  };
  return <button type="button" class="episode" aria-busy={props.busy ? 'true' : undefined} disabled={props.disabled} onClick={() => props.onPlay()}>
    <span class="still"><Artwork url={props.stillUrl} /><WatchBadge still watch={watch()} /></span>
    <span class="episode-text">
      <span class="episode-title" lang={language()}>{hyphenate(props.title)}</span>
      <Show when={caption()}><span class="episode-caption">{caption()}</span></Show>
    </span>
    <span class="play" role="img" aria-label={t('watchOnTv')}><Show when={props.busy} fallback={<Icon name="now" filled />}><Spinner /></Show></span>
  </button>;
}
