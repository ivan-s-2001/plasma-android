// Player (CONTRACT §3, макет player.html): видео full screen; оверлей рисует
// рантайм прототипа поверх видео: верхний градиент с заголовком, нижняя панель с
// прогресс-баром, временем и 4 кнопками (play/pause, −10 с, +10 с, дорожки),
// панель дорожек (2 фиктивные). READY player — первый кадр видео (onLoad).
// Отклонение от контракта: nsh <Video> — MediaPlayer на TextureView, не Media3
// ExoPlayer на SurfaceView (см. README).

import { Image, Text, View, Video } from "nsh";
import type { VideoRef, ViewRef } from "nsh";
import { COLORS } from "../tokens";
import type { FixtureItem } from "../data";
import { resolveUrl } from "../data";

// Порядок фокуса оверлея: прогресс-бар, play/pause, −10 с, +10 с, дорожки.
export const PLAYER_FOCUS_COUNT = 5;

interface Props {
  item: FixtureItem;
  baseUrl: string;
  overlayShown: () => boolean;
  playing: () => boolean;
  tracksOpen: () => boolean;
  focusIdx: () => number;
  posSec: () => number;
  durSec: () => number;
  registerFocusRef: (index: number, ref: ViewRef) => void;
  videoRef: (ref: VideoRef) => void;
  onTogglePlay: () => void;
  onSeek: (deltaSec: number) => void;
  onToggleTracks: () => void;
  onVideoProgress: (posSec: number, durSec: number) => void;
  onVideoReady: () => void;
}

function fmt(sec: number): string {
  const total = Math.max(0, Math.floor(sec));
  const m = Math.floor(total / 60);
  const s = total % 60;
  return `${m}:${s.toString().padStart(2, "0")}`;
}

export function Player(props: Props) {
  // nsh — тонкая реактивность: значения читаются из сигналов напрямую в JSX
  // (см. App.tsx); снимки в локальные переменные устаревают.
  const icon = (name: string) => resolveUrl(props.baseUrl, `icons/${name}.svg`);

  return (
    <View style={{ position: "absolute", left: 0, right: 0, top: 0, bottom: 0, backgroundColor: "#000000" }}>
      {/* NATIVE-видео: nsh <Video> (MediaPlayer на TextureView) по HTTP из baseUrl.
          onLoad: видео готово (первый кадр) — READY player; onProgress: позиция. */}
      <Video
        src={resolveUrl(props.baseUrl, "video.mp4")}
        paused={!props.playing()}
        ref={props.videoRef}
        style={{ width: "100%", height: "100%" }}
        onProgress={(e) => props.onVideoProgress(e.currentTime, e.duration)}
        onLoad={() => props.onVideoReady()}
      />

      {/* Оверлей: прозрачность с переходом 200 мс (макет: скрыт по умолчанию). */}
      <View
        style={{
          position: "absolute", left: 0, right: 0, top: 0, bottom: 0,
          opacity: props.overlayShown() ? 1 : 0,
          transitionProperty: "opacity", transitionDuration: 200,
        }}
      >
        {/* Верхний градиент с заголовком (макет player.html). */}
        <View style={{ position: "absolute", left: 0, right: 0, top: 0, height: 130, backgroundImage: "linear-gradient(180deg, rgba(10,10,15,0.8) 0%, rgba(10,10,15,0) 100%)" }} />
        <Text style={{ position: "absolute", left: 48, top: 28, right: 48, fontSize: 17, lineHeight: 22, fontWeight: 600, color: COLORS.textPrimary, numberOfLines: 1 }}>
          {props.item.title}
        </Text>
        {/* Нижний градиент поверх видео. */}
        <View style={{ position: "absolute", left: 0, right: 0, bottom: 0, height: 170, backgroundImage: "linear-gradient(0deg, rgba(10,10,15,0.9) 0%, rgba(10,10,15,0.7) 60%, rgba(10,10,15,0) 100%)" }} />

        {/* Время + прогресс-бар (фокус 0: Left/Right — seek ±10 с, CONTRACT §3). */}
        <View style={{ position: "absolute", left: 48, right: 48, bottom: 96, flexDirection: "row", alignItems: "center", gap: 16 }}>
          <Text style={{ fontSize: 13, lineHeight: 18, fontWeight: 600, color: COLORS.textPrimary }}>{fmt(props.posSec())}</Text>
          <View
            ref={(r) => props.registerFocusRef(0, r)}
            focusable
            style={{ flex: 1, height: 3, borderRadius: 2, backgroundColor: "rgba(255,255,255,0.2)", position: "relative" }}
            focusVisibleStyle={{ outlineWidth: 3, outlineColor: COLORS.focus, outlineStyle: "solid" }}
          >
            <View style={{ position: "absolute", left: 0, top: 0, height: 3, borderRadius: 2, backgroundColor: COLORS.plasma, width: `${props.durSec() > 0 ? Math.min(100, Math.max(0, (props.posSec() / props.durSec()) * 100)) : 0}%` }} />
          </View>
          <Text style={{ fontSize: 13, lineHeight: 18, fontWeight: 600, color: COLORS.textSecondary, textAlign: "right" }}>{fmt(props.durSec())}</Text>
        </View>

        {/* 4 кнопки оверлея: play/pause, −10 с, +10 с, дорожки. */}
        <View style={{ position: "absolute", left: 48, bottom: 28, flexDirection: "row", alignItems: "center", gap: 12 }}>
          <OverlayButton index={1} label="Пауза/Воспроизвести" src={icon(props.playing() ? "player-pause" : "player-play")} focusIdx={props.focusIdx} primary onPress={props.onTogglePlay} registerRef={props.registerFocusRef} />
          <OverlayButton index={2} label="Назад 10 с" src={icon("player-rewind10")} focusIdx={props.focusIdx} onPress={() => props.onSeek(-10)} registerRef={props.registerFocusRef} />
          <OverlayButton index={3} label="Вперёд 10 с" src={icon("player-forward10")} focusIdx={props.focusIdx} onPress={() => props.onSeek(10)} registerRef={props.registerFocusRef} />
          <OverlayButton index={4} label="Дорожки" src={icon("player-tracks")} focusIdx={props.focusIdx} onPress={props.onToggleTracks} registerRef={props.registerFocusRef} />
        </View>

        {/* Панель дорожек: 2 фиктивные (только переключение, CONTRACT §3). */}
        {props.tracksOpen() && (
          <View style={{ position: "absolute", left: 48, right: 48, bottom: 150, backgroundColor: COLORS.surface2, borderRadius: 8, paddingVertical: 8, paddingHorizontal: 16 }}>
            <Text style={{ fontSize: 14, lineHeight: 22, color: COLORS.plasmaText }}>Дорожка 1 · Русская</Text>
            <Text style={{ fontSize: 14, lineHeight: 22, color: COLORS.textSecondary }}>Дорожка 2 · Английская</Text>
          </View>
        )}
      </View>
    </View>
  );
}

interface ButtonProps {
  index: number;
  label: string;
  src: string;
  focusIdx: () => number;
  primary?: boolean;
  onPress: () => void;
  registerRef: (index: number, ref: ViewRef) => void;
}

function OverlayButton(props: ButtonProps) {
  const size = props.primary ? 42 : 36;
  // nsh — тонкая реактивность: фокус читается из геттера прямо в атрибутах
  // (плоский булев проп устаревает: тело компонента исполняется один раз).
  return (
    <View
      ref={(r) => props.registerRef(props.index, r)}
      onPress={props.onPress}
      accessibilityLabel={props.label}
      style={{
        width: size, height: size, borderRadius: size / 2,
        alignItems: "center", justifyContent: "center",
        backgroundColor: props.focusIdx() === props.index || props.primary ? COLORS.focus : "transparent",
        transform: props.focusIdx() === props.index ? [{ scale: 1.08 }] : undefined,
        transitionProperty: "all", transitionDuration: 150,
      }}
      focusVisibleStyle={{ outlineWidth: 3, outlineColor: COLORS.focus, outlineStyle: "solid" }}
    >
      {/* Иконки — SVG фикстуры (CONTRACT §2: векторные иконки). */}
      <Image src={props.src} style={{ width: 22, height: 22 }} />
    </View>
  );
}