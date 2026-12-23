import { createEffect, createMemo, For, Match, Show, Switch, untrack } from 'solid-js';
import Artwork from '../../components/Artwork';
import Busy, { Spinner } from '../../components/Busy';
import { failureTitle } from '../../components/failure';
import { CommandFailure } from '../../components/api';
import ConfirmSheet from '../../components/ConfirmSheet';
import { clock, episodeShort, fill, hyphenate, seedCount, speed } from '../../components/format';
import Header from '../../components/Header';
import Icon from '../../components/Icon';
import { go } from '../../components/navigate';
import { api, cache, preparation } from '../../components/session';
import { STAGES, type PreparationController } from '../../components/preparation';
import Sheet from '../../components/Sheet';
import { useSheet } from '../../components/sheet';
import { useController } from '../../components/solid';
import StateBlock from '../../components/StateBlock';
import { cached } from '../../components/store';
import { language, t, type MessageKey } from '../../i18n';
import { remote, remoteState } from '../../remote';
import type { PlaybackAction, PlaybackState, Track } from '../../protocol/v1';
import { fraction, PlayerController, Scrubber, SEEK_STEP_MS, selectedTrack, thumbPosition } from './logic';
import SeekIcon from './SeekIcon';
import './now.css';

const stageNames: Record<typeof STAGES[number], MessageKey> = { picking: 'stagePicking', metadata: 'stageMetadata', buffering: 'stageBuffering', player: 'stagePlayer' };

/** The steps between "Watch on TV" and the picture, and what stopped them. */
function Preparation(props: { controller: PreparationController }) {
  const state = useController(untrack(() => props.controller));
  const current = () => STAGES.indexOf(state().stage);
  return <Switch>
    <Match when={state().phase === 'running'}>
      <section class="preparing" role="status">
        <h2>{t('preparing')}</h2>
        <ol>
          <For each={STAGES}>{(stage, index) => <li class={{ done: index() < current(), current: index() === current() }} aria-current={index() === current() ? 'step' : undefined}>
            <span class="step-mark"><Show when={index() < current()} fallback={<Show when={index() === current()}><Spinner /></Show>}><Icon name="check" /></Show></span>
            {t(stageNames[stage])}
          </li>}</For>
        </ol>
      </section>
    </Match>
    <Match when={state().phase === 'failed' && state().error}>
      {/* The TV's own message is a technical English line; the code says it in the phone's language. */}
      {error => <StateBlock error title={t('launchFailed')} text={failureTitle(new CommandFailure(error().code))} action={t('close')} onAction={() => props.controller.dismiss()} />}
    </Match>
    <Match when={state().phase === 'manual' || state().phase === 'external'}>
      <StateBlock icon="display" title={t(state().phase === 'manual' ? 'manualTitle' : 'externalTitle')} text={t(state().phase === 'manual' ? 'manualText' : 'externalText')}
        action={t('close')} onAction={() => props.controller.dismiss()} />
    </Match>
  </Switch>;
}

function Player(props: { playback: PlaybackState; controller: PlayerController }) {
  // The shell remounts this component for another session, so both live exactly as long as it.
  const controller = untrack(() => props.controller);
  const sessionId = untrack(() => props.playback.sessionId);
  const scrubber = new Scrubber();
  const state = useController(controller);
  const scrub = useController(scrubber);
  const sheet = useSheet<'audio' | 'subtitles' | 'stop'>();
  const playback = () => props.playback;
  const duration = () => playback().durationMs;
  const position = () => thumbPosition(scrub(), playback().positionMs);
  const done = () => fraction(position(), duration()) * 100;
  const buffered = () => fraction(playback().positionMs + playback().stats.bufferMs, duration()) * 100;
  const send = (action: PlaybackAction, operand?: Parameters<PlayerController['send']>[2]) => controller.send(sessionId, action, operand);
  const release = () => {
    const target = scrubber.release();
    if (target !== null) void send('seek', { positionMs: target }).then(applied => { if (!applied) scrubber.settle(); });
  };
  const episode = () => {
    const ref = playback().episode;
    return [ref ? episodeShort(ref, language()) : null, playback().episodeTitle].filter(Boolean).join(' · ');
  };
  const trackRow = (kind: 'audio' | 'subtitles') => {
    const tracks = () => playback()[kind];
    const value = () => selectedTrack(tracks())?.label ?? (kind === 'subtitles' ? t('subtitlesOff') : t('trackUnknown'));
    return <button type="button" class="track" aria-haspopup="dialog" disabled={!tracks().length || state().busy === kind} onClick={() => sheet.show(kind)}>
      <span><small>{t(kind === 'audio' ? 'audioTrack' : 'subtitles')}</small><span>{tracks().length ? value() : t('noTracks')}</span></span>
      <Icon name="chevron" />
    </button>;
  };
  const options = (tracks: Track[]) => tracks.map(track => ({ id: track.id, label: track.label, disabled: !track.supported, caption: track.supported ? undefined : t('trackUnsupported') }));
  const choose = (kind: 'audio' | 'subtitles', id: string) => { sheet.close(); void send(kind, { trackId: id || null }); };
  return <section class="player">
    <div class="frame"><Artwork url={playback().backdropUrl ?? playback().media.posterUrl} eager /></div>
    <div class="now-title">
      <h2 lang={language()}>{hyphenate(playback().media.title)}</h2>
      <Show when={episode()}><p>{episode()}</p></Show>
    </div>
    <div class="seek">
      <div class="seek-bar">
        <span class="seek-track" aria-hidden="true"><span class="seek-buffer" style={{ width: `${buffered()}%` }} /><span class="seek-done" style={{ width: `${done()}%` }} /></span>
        <input type="range" min="0" max={Math.max(1, duration())} step="1000" value={position()} disabled={!duration()}
          style={{ '--done': String(done() / 100) }}
          aria-label={t('position')} aria-valuetext={`${clock(position())} / ${clock(duration())}`}
          onInput={event => scrubber.move(Number(event.currentTarget.value))} onChange={release}
          // A touch that ends without a change event must not leave the thumb frozen.
          onPointerUp={() => setTimeout(() => scrubber.cancel())} onPointerCancel={() => scrubber.cancel()} onBlur={() => scrubber.cancel()} />
      </div>
      <div class="seek-times"><span>{clock(position())}</span><span>−{clock(Math.max(0, duration() - position()))}</span></div>
    </div>
    <div class="controls">
      <button type="button" class="round-control" aria-label={t('back10')} onClick={() => void send('seekBy', { offsetMs: -SEEK_STEP_MS })}><SeekIcon /></button>
      <button type="button" class="round-control main" aria-label={t(playback().paused ? 'play' : 'pause')} disabled={state().busy === 'play' || state().busy === 'pause'}
        onClick={() => void send(playback().paused ? 'play' : 'pause')}><Icon name={playback().paused ? 'now' : 'pause'} filled /></button>
      <button type="button" class="round-control" aria-label={t('forward10')} onClick={() => void send('seekBy', { offsetMs: SEEK_STEP_MS })}><SeekIcon forward /></button>
      <button type="button" class="round-control" aria-label={t('nextEpisode')} disabled={!playback().episode || state().busy === 'next'} onClick={() => void send('next')}><Icon name="next" filled /></button>
    </div>
    <Show when={state().notice || state().failure}>
      <p class="inline-error player-error" role="alert">{state().notice ? t(state().notice === 'noNext' ? 'noNextEpisode' : 'playerNotReady') : failureTitle(state().failure!)}</p>
    </Show>
    {trackRow('audio')}
    {trackRow('subtitles')}
    <div class="stats">
      <span><Icon name="clock" />{fill(t('bufferSeconds'), { n: Math.round(playback().stats.bufferMs / 1000) })}</span>
      <span><Icon name="download" />{speed(playback().stats.downloadBytesPerSecond, language())}</span>
      <Show when={playback().stats.seeds != null}><span><Icon name="peers" />{seedCount(playback().stats.seeds!, language())}</span></Show>
    </div>
    <button type="button" class="stop" disabled={state().busy === 'stop'} aria-haspopup="dialog" onClick={() => sheet.show('stop')}><Icon name="stop" />{t('stopPlayback')}</button>
    <Show when={sheet.open() === 'audio'}>
      <Sheet title={t('audioTrack')} selected={selectedTrack(playback().audio)?.id ?? ''} options={options(playback().audio)} onClose={sheet.close} onSelect={id => choose('audio', id)} />
    </Show>
    <Show when={sheet.open() === 'subtitles'}>
      <Sheet title={t('subtitles')} selected={selectedTrack(playback().subtitles)?.id ?? ''} options={[{ id: '', label: t('subtitlesOff') }, ...options(playback().subtitles)]} onClose={sheet.close} onSelect={id => choose('subtitles', id)} />
    </Show>
    <Show when={sheet.open() === 'stop'}>
      <ConfirmSheet title={t('stopTitle')} text={t('stopText')} action={t('stopPlayback')} onClose={sheet.close} onConfirm={() => { sheet.close(); void send('stop'); }} />
    </Show>
  </section>;
}

export default function NowScreen() {
  const controller = cached(cache, 'player', () => new PlayerController(api, () => remote.refresh()));
  const tracker = preparation();
  const prepared = useController(tracker);
  const playback = () => remoteState().snapshot?.playback ?? null;
  const session = createMemo(() => playback()?.sessionId ?? '');
  createEffect(() => remoteState().snapshot?.preparationOperation, operation => tracker.adopt(operation));
  createEffect(session, id => { if (id) tracker.playing(); });
  return <>
    <Header title={t('nowTitle')} />
    <Show when={remoteState().status === 'offline'}><p class="network">{t('network')}</p></Show>
    <Show when={remoteState().snapshot} fallback={<Busy label={t('connectingTv')} />}>
      <Preparation controller={tracker} />
      <Show when={session()} keyed fallback={
        <Show when={prepared().phase === 'idle'}>
          <StateBlock icon="now" title={t('nothingPlaying')} action={t('findMovie')} onAction={() => go('/search')} />
        </Show>}>
        {_ => <Show when={playback()}>{current => <Player playback={current()} controller={controller} />}</Show>}
      </Show>
    </Show>
  </>;
}
