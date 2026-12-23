import { createSignal, onSettled, Show } from 'solid-js';
import { render } from '@solidjs/web';
import { FixtureItem, FixtureRow, loadRows, resolveUrl } from './data';
import { HomeNav } from './nav';
import { bridge, log } from './bridge';
import { Home } from './screens/home';
import { Home as TsxHome } from './tsx/HomeEntry';
import { DETAILS_BUTTONS, Details } from './screens/details';
import { PLAYER_FOCUS_COUNT, Player, togglePlay } from './screens/player';
import { PLAYER_OVERLAY_IDLE_MS, SEEK_STEP_MS } from './tokens';

type Screen = 'home' | 'details' | 'player';

// Режим сборки (задача 199f): 'tsx' — сгенерированное из Home.tsx DOM-дерево;
// иначе — рукописный веб-прототип. MODE задаётся вызовом vite build --mode tsx.
const TSX_MODE = import.meta.env.MODE === 'tsx';

// baseUrl: страница грузится прямо из baseUrl (тот же origin) либо из экстры.
function readBaseUrl(): string {
  try {
    const params = new URLSearchParams(window.location.search);
    const fromIntent = params.get('baseUrl');
    if (fromIntent) return fromIntent.endsWith('/') ? fromIntent : `${fromIntent}/`;
    // Страница загружена из baseUrl: origin совпадает с сервером фикстуры.
    if (window.location.protocol.startsWith('http')) {
      return `${window.location.origin}/`;
    }
  } catch {
    // вне WebView — нет location
  }
  return 'http://10.0.2.2:8765/';
}

export const BASE_URL = readBaseUrl();
const VIDEO_URL = resolveUrl(BASE_URL, 'video.mp4');

export function boot(): void {
  const root = document.getElementById('root');
  if (!root) {
    throw new Error('#root отсутствует');
  }
  render(() => <App />, root);
}

function App() {
  const [rows, setRows] = createSignal<FixtureRow[] | null>(null);
  const [loadError, setLoadError] = createSignal<string | null>(null);
  const [screen, setScreen] = createSignal<Screen>('home');
  const [detailsItem, setDetailsItem] = createSignal<FixtureItem | null>(null);
  const [detailsFocus, setDetailsFocus] = createSignal(0);
  const [playerFocus, setPlayerFocus] = createSignal(0);
  const [playing, setPlaying] = createSignal(true);
  const [tracksOpen, setTracksOpen] = createSignal(false);
  const [overlayShown, setOverlayShown] = createSignal(false);
  const nav = new HomeNav(8, 40);
  let overlayTimer: number | undefined;

  onSettled(() => {
    log(`DEBUG boot baseUrl=${BASE_URL}`);
    loadRows(BASE_URL)
      .then((rs) => {
        log(`DEBUG rows ${rs.length}`);
        setRows(rs);
        // Диплинк для скриншотов визуального гейта (задача 196):
        // ?protoScreen=details&protoItem=<id> открывает карточку сразу.
        // measure.py и запуск на эмуляторе эти параметры не передают —
        // поведение измерений не меняется.
        try {
          const params = new URLSearchParams(window.location.search);
          if (params.get('protoScreen') === 'details') {
            const wanted = params.get('protoItem');
            const found = rs.flatMap((r) => r.items).find((i) => i.id === wanted);
            if (found) {
              setDetailsItem(found);
              setDetailsFocus(0);
              setScreen('details');
            }
          }
        } catch {
          // вне WebView — нет location
        }
      })
      .catch((e: unknown) => {
        setLoadError(String(e));
        log(`ERROR load ${String(e)}`);
      });
  });

  function showOverlay(): void {
    setOverlayShown(true);
    clearTimeout(overlayTimer);
    overlayTimer = window.setTimeout(() => setOverlayShown(false), PLAYER_OVERLAY_IDLE_MS);
  }

  function openPlayer(): void {
    setPlaying(true);
    setTracksOpen(false);
    setPlayerFocus(0);
    showOverlay();
    setScreen('player');
  }

  // Клавиши D-pad приходят из оболочки строками (CONTRACT §4: Backspace = «Назад»).
  window.onProtoKey = (key: string): void => {
    const scr = screen();
    if (scr === 'home') {
      switch (key) {
        case 'DPAD_LEFT':
          nav.moveHorizontal(-1);
          break;
        case 'DPAD_RIGHT':
          nav.moveHorizontal(1);
          break;
        case 'DPAD_UP':
          nav.moveVertical(-1);
          break;
        case 'DPAD_DOWN':
          nav.moveVertical(1);
          break;
        case 'Enter': {
          const kind = nav.select();
          if (kind === 'card') {
            const f = nav.focus();
            const item = rows()?.[f.row]?.items[f.col];
            if (item) {
              setDetailsItem(item);
              setDetailsFocus(0);
              setScreen('details');
            }
          }
          break;
        }
        case 'Escape':
        case 'Backspace':
          // JS решает: на главной — выход из приложения (CONTRACT §3, шаг 3).
          if (!nav.back()) {
            bridge.exit();
          }
          break;
        default:
          break;
      }
      return;
    }
    if (scr === 'details') {
      const item = detailsItem();
      if (!item) return;
      switch (key) {
        case 'DPAD_LEFT':
          setDetailsFocus(Math.max(0, detailsFocus() - 1));
          break;
        case 'DPAD_RIGHT':
          setDetailsFocus(Math.min(DETAILS_BUTTONS.length - 1, detailsFocus() + 1));
          break;
        case 'Enter':
          if (detailsFocus() === 0) {
            openPlayer();
          }
          break;
        case 'Escape':
        case 'Backspace':
          log(`BACK home ${item.id}`);
          setScreen('home');
          break;
        default:
          break;
      }
      return;
    }
    // Плеер: любая клавиша показывает оверлей; скрытие через 4 с простоя.
    showOverlay();
    switch (key) {
      case 'Enter':
        if (playerFocus() === 4) {
          setTracksOpen(!tracksOpen());
        } else {
          togglePlay(playing, setPlaying, VIDEO_URL);
        }
        break;
      case 'DPAD_LEFT':
        if (playerFocus() === 0) {
          bridge.seekBy(-SEEK_STEP_MS);
        } else {
          setPlayerFocus(Math.max(0, playerFocus() - 1));
        }
        break;
      case 'DPAD_RIGHT':
        if (playerFocus() === 0) {
          bridge.seekBy(SEEK_STEP_MS);
        } else {
          setPlayerFocus(Math.min(PLAYER_FOCUS_COUNT - 1, playerFocus() + 1));
        }
        break;
      case 'DPAD_UP':
        setPlayerFocus(Math.max(0, playerFocus() - 1));
        break;
      case 'DPAD_DOWN':
        setPlayerFocus(Math.min(PLAYER_FOCUS_COUNT - 1, playerFocus() + 1));
        break;
      case 'Escape':
      case 'Backspace':
        // Player.onCleanup остановит плеер; фокус возвращается на «Смотреть».
        setDetailsFocus(0);
        setScreen('details');
        break;
      default:
        break;
    }
  };

  return (
    <div class="app">
      {/* Полный скелетон-шимер до прихода data.json (CONTRACT §2). */}
      <Show when={rows() === null && loadError() === null}>
        <div class="home-skeleton" aria-hidden="true">
          <div class="skeleton sk-hero" />
          <div class="skeleton sk-row" />
          <div class="skeleton sk-row" />
        </div>
      </Show>
      <Show when={rows()}>
        {(rs) => (
          <Show when={screen() === 'home'}>
            {TSX_MODE
              ? <TsxHome rows={rs()} nav={nav} baseUrl={BASE_URL} onOpen={(item) => {
                  setDetailsItem(item);
                  setDetailsFocus(0);
                  setScreen('details');
                }} />
              : <Home rows={rs()} nav={nav} baseUrl={BASE_URL} onOpen={(item) => {
                  setDetailsItem(item);
                  setDetailsFocus(0);
                  setScreen('details');
                }} />}
          </Show>
        )}
      </Show>
      <Show when={screen() === 'details' && detailsItem()}>
        {(item) => <Details item={item()} baseUrl={BASE_URL} focusIdx={detailsFocus} setFocusIdx={setDetailsFocus} onWatch={openPlayer} />}
      </Show>
      <Show when={screen() === 'player' && detailsItem()}>
        {(item) => (
          <Player
            item={item()}
            videoUrl={VIDEO_URL}
            overlayShown={overlayShown}
            playing={playing}
            tracksOpen={tracksOpen}
            focusIdx={playerFocus}
            setFocusIdx={setPlayerFocus}
            setTracksOpen={setTracksOpen}
            setPlaying={setPlaying}
          />
        )}
      </Show>
      <Show when={loadError()}>
        <div class="load-error">Не удалось загрузить фикстуру: {loadError()}</div>
      </Show>
    </div>
  );
}