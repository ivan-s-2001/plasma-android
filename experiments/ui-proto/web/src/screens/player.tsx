import { createEffect, createSignal, onCleanup, onSettled } from 'solid-js';
import { FixtureItem } from '../data';
import { bridge, log } from '../bridge';
import { PLAYER_POLL_MS } from '../tokens';

// Порядок фокуса оверлея плеера: прогресс-бар, play/pause, −10 с, +10 с, дорожки.
export const PLAYER_FOCUS_COUNT = 5;

// Иконки плеера — те же векторные пути, что в fixture/out/icons/player-*.svg
// (CONTRACT §2: web рендерит иконки как inline SVG).
const ICON_PLAY = 'M8 5v14l11-7z';
const ICON_PAUSE = 'M7 5h4v14H7zM13 5h4v14h-4z';
const ICON_REWIND = 'M15 6l-6 6 6 6';
const ICON_FORWARD = 'M9 6l6 6-6 6';
const ICON_TRACKS = 'M4 6h16M4 12h16M4 18h10';

interface Props {
  item: FixtureItem;
  videoUrl: string;
  overlayShown: () => boolean;
  playing: () => boolean;
  tracksOpen: () => boolean;
  focusIdx: () => number;
  setFocusIdx: (n: number) => void;
  setTracksOpen: (open: boolean) => void;
  setPlaying: (playing: boolean) => void;
}

function fmt(ms: number): string {
  const total = Math.max(0, Math.floor(ms / 1000));
  const m = Math.floor(total / 60);
  const s = total % 60;
  return `${m}:${s.toString().padStart(2, '0')}`;
}

function Icon({ d }: { d: string }) {
  return (
    <svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
      <path d={d} />
    </svg>
  );
}

export function Player(props: Props) {
  const [posMs, setPosMs] = createSignal(0);
  const [durMs, setDurMs] = createSignal(0);
  let readyLogged = false;
  let pollTimer: number | undefined;

  // NATIVE-видео запускает оболочка (Media3 на SurfaceView) по HTTP из baseUrl;
  // WebView — только оверлей.
  onSettled(() => {
    bridge.play(props.videoUrl);
    pollTimer = window.setInterval(() => {
      setPosMs(bridge.position());
      setDurMs(bridge.duration());
    }, PLAYER_POLL_MS);
    requestAnimationFrame(() => {
      if (!readyLogged) {
        readyLogged = true;
        log('READY player');
      }
    });
  });

  // Ресурс плеера принадлежит экрану: при уходе — остановка (оболочка скрывает и освобождает).
  onCleanup(() => {
    if (pollTimer !== undefined) clearInterval(pollTimer);
    bridge.stop();
  });

  createEffect(() => {
    const dur = durMs();
    if (dur <= 0) return null;
    return Math.min(100, Math.max(0, (posMs() / dur) * 100));
  }, (pct) => {
    if (pct === null) return;
    const fill = document.querySelector('.player-progress-fill');
    const thumb = document.querySelector('.player-progress-thumb');
    if (fill) (fill as HTMLElement).style.width = `${pct}%`;
    if (thumb) (thumb as HTMLElement).style.left = `calc(${pct}% - 5px)`;
  });

  return (
    <div class={props.overlayShown() ? 'player-overlay visible' : 'player-overlay'}>
      <div class="player-top-shade" aria-hidden="true" />
      <div class="player-title">{props.item.title}</div>
      <div class="player-bottom-shade" aria-hidden="true" />
      <div class="player-time-row">
        <span class="player-time">{fmt(posMs())}</span>
        <div
          class={props.focusIdx() === 0 ? 'player-progress focused' : 'player-progress'}
          role="slider"
          aria-label="Прогресс воспроизведения"
        >
          <div class="player-progress-fill" />
          <div class="player-progress-thumb" />
        </div>
        <span class="player-time right">{fmt(durMs())}</span>
      </div>
      <div class="player-controls">
        <button type="button" class={props.focusIdx() === 1 ? 'player-btn play focused' : 'player-btn play'} aria-label="Пауза/Воспроизвести" onClick={() => togglePlay(props.playing, props.setPlaying, props.videoUrl)}>
          <Icon d={props.playing() ? ICON_PAUSE : ICON_PLAY} />
        </button>
        <button type="button" class={props.focusIdx() === 2 ? 'player-btn focused' : 'player-btn'} aria-label="Назад 10 с" onClick={() => bridge.seekBy(-10_000)}>
          <Icon d={ICON_REWIND} />
        </button>
        <button type="button" class={props.focusIdx() === 3 ? 'player-btn focused' : 'player-btn'} aria-label="Вперёд 10 с" onClick={() => bridge.seekBy(10_000)}>
          <Icon d={ICON_FORWARD} />
        </button>
        <button type="button" class={props.focusIdx() === 4 ? 'player-btn focused' : 'player-btn'} aria-label="Дорожки" onClick={() => props.setTracksOpen(!props.tracksOpen())}>
          <Icon d={ICON_TRACKS} />
        </button>
      </div>
      <div class="tracks-panel" hidden={!props.tracksOpen()}>
        <div class="tracks-row active">Дорожка 1 · Русская</div>
        <div class="tracks-row">Дорожка 2 · Английская</div>
      </div>
    </div>
  );
}

export function togglePlay(playing: () => boolean, setPlaying: (playing: boolean) => void, videoUrl: string): void {
  if (playing()) {
    bridge.pause();
    setPlaying(false);
  } else {
    bridge.play(videoUrl);
    setPlaying(true);
  }
}