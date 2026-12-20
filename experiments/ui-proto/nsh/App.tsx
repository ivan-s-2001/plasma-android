// Plasma TV UI-прототип на nsh (CONTRACT): те же экраны, фикстура, поведение и
// лог-маркеры, что у Compose- и веб-прототипов.
//
// Маркеры (CONTRACT §4) идут через host-канал в оболочку: MainActivity.kt
// перенаправляет host.post("proto.log") в Log.i("UIPROTO", …) — у nsh свой
// жёстко зашитый тег «nsh» (crates/nsh-platform-android/src/logger.rs).
// baseUrl приходит из intent-экстры через NshView.setParams → host.params.
//
// D-pad: captureKeys "all" на корневом View перехватывает все клавиши (кроме
// системных — Back идёт через BackHandler), маршрутизация — зеркало
// веб-прототипа (nav.ts): колонка запоминается на строку, Left с колонки 0
// открывает меню, фокус применяется программно (ref.focus + reveal).

import { BackHandler } from "nsh/mobile";
import { Text, View, mount, signal } from "nsh";
import type { KeyEvent, VideoRef, ViewRef } from "nsh";
import { COLORS } from "./src/tokens";
import { PLAYER_OVERLAY_HIDE_MS } from "./src/tokens";
import { Home } from "./src/screens/Home";
import { Details, DETAILS_BUTTONS } from "./src/screens/Details";
import { Player, PLAYER_FOCUS_COUNT } from "./src/screens/Player";
import { HomeNav } from "./src/nav";
import type { FixtureItem, FixtureRow } from "./src/data";
import { loadRows } from "./src/data";
import { launchBaseUrl, log } from "./src/bridge";

type Screen = "home" | "details" | "player";

function App() {
  const baseUrl = launchBaseUrl();
  const rows = signal<FixtureRow[]>([]);
  const loadError = signal<string | null>(null);
  const screen = signal<Screen>("home");
  const detailsItem = signal<FixtureItem | null>(null);
  const nav = signal<HomeNav | null>(null);
  const detailsFocusIdx = signal(0);
  const playerFocusIdx = signal(0);
  const playing = signal(true);
  const tracksOpen = signal(false);
  const overlayShown = signal(false);
  const posSec = signal(0);
  const durSec = signal(0);

  const cardRefs = new Map<string, ViewRef>();
  const menuRefs = new Map<number, ViewRef>();
  const detailsBtnRefs = new Map<number, ViewRef>();
  const playerFocusRefs = new Map<number, ViewRef>();
  let videoRef: VideoRef | null = null;
  let homeFocusChange: ((item: FixtureItem) => void) | null = null;
  let idleTimer: number | undefined;
  let readyPlayerLogged = false;
  let started = false;
  let backRegistered = false;

  // --- Загрузка фикстуры (CONTRACT §2: по HTTP из baseUrl). ---
  if (!started) {
    started = true;
    console.log("PROBE: старт загрузки", baseUrl);
    loadRows(baseUrl)
      .then((r) => {
        console.log("PROBE: rows загружены", r.length);
        rows.set(r);
        nav.set(new HomeNav(r.length, r[0]?.items.length ?? 0));
        const first = r[0]?.items[0];
        if (first !== undefined) {
          focusCard(first);
          heroFocusChange(first);
        }
      })
      .catch((e: unknown) => {
        console.log("PROBE: ошибка загрузки", e instanceof Error ? e.message : String(e));
        loadError.set(e instanceof Error ? e.message : String(e));
      });
  }

  // --- Back (CONTRACT §3): плеер → детали; детали → главная (BACK home <itemId>);
  // главная: меню закрыто — выход из приложения. ---
  if (!backRegistered) {
    backRegistered = true;
    BackHandler.on("press", () => {
      const scr = screen();
      if (scr === "player") {
        screen.set("details");
        detailsFocusIdx.set(0);
        focusDetailsBtn();
        return true;
      }
      if (scr === "details") {
        const item = detailsItem();
        screen.set("home");
        if (item !== null) {
          log(`BACK home ${item.id}`);
          focusCard(item);
        }
        return true;
      }
      const n = nav();
      if (n !== null && n.back()) return true;
      return false;
    });
  }

  // --- Фокус с повтором: карточка может ещё не смонтирована после смены окна. ---
  function focusWithRetry(apply: () => boolean): void {
    let tries = 0;
    const step = () => {
      if (apply()) return;
      if (tries++ < 30) setTimeout(step, 100);
    };
    step();
  }

  // --- Фокус с подтверждением: focus() на не-раскрашенном вью — no-op
  // (головной тест: «warn reveal: view 40 is not laid out», FOCUS-маркер не
  // пришёл). Повторяем, пока onFocusIn карточки не подтвердит фокус. ---
  let pendingFocusId: string | null = null;

  function focusConfirmed(id: string): void {
    if (pendingFocusId === id) pendingFocusId = null;
  }

  function focusCard(item: FixtureItem): void {
    pendingFocusId = item.id;
    let tries = 0;
    const step = () => {
      if (pendingFocusId !== item.id) return; // onFocusIn подтвердил
      const ref = cardRefs.get(item.id);
      if (ref !== undefined) {
        ref.focus();
        ref.reveal({ animated: false, vertical: "nearest", horizontal: "nearest" });
      }
      if (tries++ < 30) setTimeout(step, 100);
      else pendingFocusId = null; // не подтверждено за 3 с — не мучаем
    };
    step();
  }

  function focusDetailsBtn(): void {
    focusWithRetry(() => {
      const ref = detailsBtnRefs.get(detailsFocusIdx());
      if (ref === undefined) return false;
      ref.focus();
      return true;
    });
  }

  function focusPlayerEl(): void {
    focusWithRetry(() => {
      const ref = playerFocusRefs.get(playerFocusIdx());
      if (ref === undefined) return false;
      ref.focus();
      return true;
    });
  }

  function heroFocusChange(item: FixtureItem): void {
    if (homeFocusChange !== null) homeFocusChange(item);
  }

  function applyHomeFocus(): void {
    const n = nav();
    if (n === null) return;
    if (n.menuOpen()) {
      focusWithRetry(() => {
        const ref = menuRefs.get(n.menuIndex());
        if (ref === undefined) return false;
        ref.focus();
        return true;
      });
      return;
    }
    const f = n.focus();
    const item = rows()[f.row]?.items[f.col];
    if (item !== undefined) {
      focusCard(item);
      heroFocusChange(item);
    }
  }

  // --- Переходы экранов. ---
  function openDetails(item: FixtureItem): void {
    screen.set("details");
    detailsItem.set(item);
    detailsFocusIdx.set(0);
    focusDetailsBtn();
  }

  function openPlayer(): void {
    screen.set("player");
    playerFocusIdx.set(0);
    playing.set(true);
    tracksOpen.set(false);
    showOverlay();
    focusPlayerEl();
  }

  function showOverlay(): void {
    overlayShown.set(true);
    if (idleTimer !== undefined) clearTimeout(idleTimer);
    idleTimer = setTimeout(() => overlayShown.set(false), PLAYER_OVERLAY_HIDE_MS);
  }

  function seekPlayer(delta: number): void {
    const dur = durSec();
    const target = Math.min(Math.max(0, posSec() + delta), dur > 0 ? dur : 0);
    if (videoRef !== null) videoRef.seek(target);
    posSec.set(target);
  }

  function onVideoReady(): void {
    if (readyPlayerLogged) return;
    readyPlayerLogged = true;
    log("READY player");
  }

  // --- D-pad (CONTRACT §3): маршрутизация по экранам. ---
  function handleKey(e: KeyEvent): void {
    if (e.repeat) return;
    const scr = screen();
    const key = e.key;

    if (scr === "home") {
      const n = nav();
      if (n === null) return;
      if (key === "ArrowLeft" || key === "ArrowRight") {
        n.moveHorizontal(key === "ArrowLeft" ? -1 : 1);
        applyHomeFocus();
      } else if (key === "ArrowUp" || key === "ArrowDown") {
        n.moveVertical(key === "ArrowUp" ? -1 : 1);
        applyHomeFocus();
      } else if (key === "Enter") {
        const res = n.select();
        if (res === "card") {
          const f = n.focus();
          const item = rows()[f.row]?.items[f.col];
          if (item !== undefined) openDetails(item);
        }
      }
      return;
    }

    if (scr === "details") {
      if (key === "ArrowUp" || key === "ArrowDown") {
        const count = DETAILS_BUTTONS.length;
        detailsFocusIdx.update((i) => (i + (key === "ArrowDown" ? 1 : -1) + count) % count);
        focusDetailsBtn();
      } else if (key === "Enter") {
        if (detailsFocusIdx() === 0) openPlayer();
      }
      return;
    }

    // --- плеер: любая клавиша показывает оверлей (скрытие через 4 с простоя);
    // OK = play/pause; Left/Right — seek ±10 с, когда прогресс-бар в фокусе. ---
    showOverlay();
    if (key === "Enter") {
      playing.update((p) => !p);
      return;
    }
    if (key === "ArrowLeft" || key === "ArrowRight") {
      if (playerFocusIdx() === 0) {
        seekPlayer(key === "ArrowLeft" ? -10 : 10);
      } else {
        playerFocusIdx.update((i) => (i + (key === "ArrowRight" ? 1 : -1) + PLAYER_FOCUS_COUNT) % PLAYER_FOCUS_COUNT);
        focusPlayerEl();
      }
      return;
    }
    if (key === "ArrowUp" || key === "ArrowDown") {
      playerFocusIdx.update((i) => (i + (key === "ArrowDown" ? 1 : -1) + PLAYER_FOCUS_COUNT) % PLAYER_FOCUS_COUNT);
      focusPlayerEl();
    }
  }

  // nsh — тонкая реактивность: тело компонента исполняется один раз, JSX-выражения —
  // реактивные привязки (головные тесты m14/m17/m18). Все значения в JSX читаются
  // из сигналов напрямую — снимки в локальные переменные устаревают.
  return (
    <View
      style={{ position: "relative", width: "100%", height: "100%", backgroundColor: COLORS.bg }}
      captureKeys="all"
      onKeyDown={handleKey}
    >
      {screen() === "home" && rows().length > 0 && nav() !== null && (
        <Home
          rows={rows()}
          baseUrl={baseUrl}
          nav={nav()!}
          registerCardRef={(id, r) => cardRefs.set(id, r)}
          registerMenuRef={(i, r) => menuRefs.set(i, r)}
          registerFocusChange={(fn) => {
            homeFocusChange = fn;
          }}
          onFocusConfirmed={focusConfirmed}
          onOpen={openDetails}
        />
      )}
      {screen() === "details" && detailsItem() !== null && (
        <Details
          item={detailsItem()!}
          baseUrl={baseUrl}
          focusIdx={detailsFocusIdx}
          registerBtnRef={(i, r) => detailsBtnRefs.set(i, r)}
          onWatch={openPlayer}
        />
      )}
      {screen() === "player" && detailsItem() !== null && (
        <Player
          item={detailsItem()!}
          baseUrl={baseUrl}
          overlayShown={overlayShown}
          playing={playing}
          tracksOpen={tracksOpen}
          focusIdx={playerFocusIdx}
          posSec={posSec}
          durSec={durSec}
          registerFocusRef={(i, r) => playerFocusRefs.set(i, r)}
          videoRef={(r) => {
            videoRef = r;
          }}
          onTogglePlay={() => playing.update((p) => !p)}
          onSeek={seekPlayer}
          onToggleTracks={() => tracksOpen.update((t) => !t)}
          onVideoProgress={(p, d) => {
            posSec.set(p);
            durSec.set(d);
          }}
          onVideoReady={onVideoReady}
        />
      )}
      {loadError() !== null && (
        <View
          style={{
            position: "absolute", left: 24, right: 24, top: 230,
            backgroundColor: COLORS.surface2, borderRadius: 12,
            paddingVertical: 16, paddingHorizontal: 24,
          }}
        >
          <Text style={{ fontSize: 15, lineHeight: 22, color: COLORS.textSecondary }}>
            Не удалось загрузить фикстуру: {loadError()}
          </Text>
        </View>
      )}
    </View>
  );
}

mount(App);