// Home (CONTRACT §3): full-bleed backdrop за всем экраном (прижат к правому краю,
// 800×380 = ~1600×760 px макета при плотности 2), три скрима поверх него, герой-текст,
// 8 горизонтальных рядов постеров 150×225 с окном карточек (видимые + половина экрана
// сзади + экран вперёд — зеркало веб-прототипа), рельс 6 иконок (свёрнут 80, раскрыт 260).
// Маркеры (CONTRACT §4): READY home — все постеры смонтированной первой строки
// декодированы и нарисованы, фокус на r0i0; FOCUS <itemId> — на первом кадре после
// появления кольца фокуса (requestAnimationFrame, не на:key-событии).

import { Image, Scroll, Text, View, signal } from "nsh";
import type { ViewRef } from "nsh";
import {
  CARD_FOCUS_MS,
  CARD_GAP,
  CARD_STEP,
  COLORS,
  CONTENT_LEFT,
  GRADIENTS,
  HERO_DWELL_MS,
  HERO_FADE_MS,
  HERO_H,
  HERO_W,
  IMG_FADE_MS,
  POSTER_H,
  POSTER_W,
  RAIL_COLLAPSED,
  RAIL_EXPANDED,
  ROWS_TOP,
  ROW_STEP,
  SKELETON_SHIMMER_MS,
  VIEWPORT_W,
} from "../tokens";
import type { FixtureItem, FixtureRow } from "../data";
import { resolveUrl } from "../data";
import { log } from "../bridge";
import type { HomeNav } from "../nav";

// 6 иконок рельса — те же SVG, что в fixture/out/icons/rail-*.svg (CONTRACT §2:
// векторные иконки; nsh рисует SVG на любом масштабе).
const MENU_LABELS = ["Главная", "Каталог", "Поиск", "Избранное", "История", "Настройки"];
const MENU_ICONS = ["rail-home", "rail-catalog", "rail-search", "rail-favorites", "rail-history", "rail-settings"];

interface Props {
  rows: FixtureRow[];
  baseUrl: string;
  nav: HomeNav;
  registerCardRef: (id: string, ref: ViewRef) => void;
  registerMenuRef: (index: number, ref: ViewRef) => void;
  /** Dwell героя: App уведомляет Home о смене фокуса (когда применяет фокус). */
  registerFocusChange: (fn: (item: FixtureItem) => void) => void;
  /** onFocusIn карточки: подтверждение фокуса (см. App.focusCard). */
  onFocusConfirmed: (id: string) => void;
  onOpen: (item: FixtureItem) => void;
}

export function Home(props: Props) {
  // --- Скелетон-шиммер: пульсация прозрачности (переход 450 мс). ---
  const shimmer = signal(0.35);
  let shimmerStarted = false;
  if (!shimmerStarted) {
    shimmerStarted = true;
    setInterval(() => shimmer.update((v) => (v > 0.5 ? 0.35 : 0.8)), SKELETON_SHIMMER_MS);
  }

  // --- READY home: декод всех постеров смонтированной первой строки + фокус r0i0. ---
  const loadedRow0 = new Set<string>();
  const loadedCards = new Set<string>();
  // Реактивное зеркало loadedCards: новая идентичность Set-сигнала перерисовывает
  // карточки-скелетоны в изображения (прямое чтение в JSX-привязке).
  const loadedCardsSig = signal<ReadonlySet<string>>(new Set());
  let readyLogged = false;

  // --- Hero: кроссфейд через 250 мс после устойчивого фокуса (dwell 250 мс). ---
  const heroA = signal<string | null>(null);
  const heroB = signal<string | null>(null);
  const heroFade = signal(0);
  const heroLoaded = signal(false);
  let dwellTimer: number | undefined;
  let fadeTimer: number | undefined;

  function handleFocusChange(item: FixtureItem): void {
    if (heroA() === null) {
      // Первый фокус: backdrop сразу, без фейда (двэл не нужен).
      heroA.set(item.backdrop);
      heroLoaded.set(false);
      return;
    }
    if (dwellTimer !== undefined) clearTimeout(dwellTimer);
    dwellTimer = setTimeout(() => startFade(item.backdrop), HERO_DWELL_MS);
  }

  // Регистрация обработчика фокуса один раз на экран (App вызывает его при
  // применении фокуса к карточке).
  let focusChangeRegistered = false;
  if (!focusChangeRegistered) {
    focusChangeRegistered = true;
    props.registerFocusChange(handleFocusChange);
  }

  function startFade(src: string): void {
    if (heroB() !== null) return; // фейд уже идёт
    heroB.set(src);
    heroFade.set(0);
    setTimeout(() => heroFade.set(1), 40); // переход 0→1 за 250 мс
    if (fadeTimer !== undefined) clearTimeout(fadeTimer);
    fadeTimer = setTimeout(() => {
      heroA.set(src);
      heroB.set(null);
      heroFade.set(0);
    }, HERO_FADE_MS + 80);
  }

  function mountedRow0Ids(): string[] {
    const row = props.rows[0];
    if (!row) return [];
    return visibleCards(row, props.nav.focus().col).map((c) => c.item.id);
  }

  function notifyPoster(id: string): void {
    loadedRow0.add(id);
    loadedCards.add(id);
    loadedCardsSig.set(new Set(loadedCards));
    console.log("PROBE: poster loaded", id);
    if (readyLogged) return;
    const focus = props.nav.focus();
    const item = props.rows[focus.row]?.items[focus.col];
    if (!item || item.id !== "r0i0") return;
    const mounted = mountedRow0Ids();
    console.log("PROBE: ready check", mounted.length, mounted.filter((m) => !loadedRow0.has(m)).join(","));
    if (mounted.length > 0 && mounted.every((m) => loadedRow0.has(m))) {
      readyLogged = true;
      requestAnimationFrame(() => log("READY home"));
    }
  }

  // nsh — тонкая реактивность: тело исполняется один раз, JSX-привязки читают
  // сигналы напрямую (см. App.tsx). Снимки в локальные переменные устаревают.

  // --- Окна виртуализации (зеркало веб-прототипа): карточки вне видимой зоны +
  // половина экрана сзади + экран вперёд не получают src (карточки монтируются
  // как лёгкие View; картинки — только в окне; см. README, отклонение от §3). ---
  function rowOffsetX(col: number): number {
    const vw = VIEWPORT_W - CONTENT_LEFT;
    const totalW = (props.rows[0]?.items.length ?? 0) * CARD_STEP;
    return Math.min(Math.max(0, col * CARD_STEP - vw * 0.35), Math.max(0, totalW - vw));
  }

  function visibleCards(row: FixtureRow, col: number): Array<{ item: FixtureItem; col: number }> {
    const off = rowOffsetX(col);
    const vw = VIEWPORT_W - CONTENT_LEFT;
    const lo = off - vw * 0.5;
    const hi = off + 1.5 * vw;
    const out: Array<{ item: FixtureItem; col: number }> = [];
    row.items.forEach((item, c) => {
      const left = c * CARD_STEP;
      if (left + POSTER_W > lo && left < hi) out.push({ item, col: c });
    });
    return out;
  }

  // nsh — тонкая реактивность: тело исполняется один раз, JSX-привязки читают
  // сигналы напрямую (см. App.tsx) — снимки в локальные переменные устаревают.

  return (
    <View style={{ position: "relative", width: "100%", height: "100%", backgroundColor: COLORS.bg, overflow: "hidden" }}>
      {/* Backdrop FULL-BLEED: за всем экраном, включая рельс и ряды (не коробочная
          карточка). Прижат к правому краю, 800×380. Кроссфейд — альфа-смешение двух
          слоёв; скримы рисуются сверху отдельными слоями (CONTRACT §3). */}
      <View
        style={{
          position: "absolute", right: 0, top: 0, width: HERO_W, height: HERO_H,
          overflow: "hidden", zIndex: 0,
        }}
      >
        {!heroLoaded() && (
          <View
            style={{
              position: "absolute", left: 0, top: 0, width: "100%", height: "100%",
              backgroundColor: COLORS.surface2, opacity: shimmer(),
              transitionProperty: "opacity", transitionDuration: SKELETON_SHIMMER_MS,
            }}
          />
        )}
        {heroA() !== null && (
          <Image
            src={resolveUrl(props.baseUrl, heroA() as string)}
            fadeDuration={IMG_FADE_MS}
            onLoad={() => heroLoaded.set(true)}
            style={{ position: "absolute", left: 0, top: 0, width: "100%", height: "100%", objectFit: "cover" }}
          />
        )}
        {heroB() !== null && (
          <Image
            src={resolveUrl(props.baseUrl, heroB() as string)}
            style={{
              position: "absolute", left: 0, top: 0, width: "100%", height: "100%", objectFit: "cover",
              opacity: heroFade(), transitionProperty: "opacity", transitionDuration: HERO_FADE_MS,
            }}
          />
        )}
      </View>

      {/* Левый горизонтальный скрим поверх backdrop (макет: 0/380/590/800). */}
      <View
        style={{
          position: "absolute", left: 0, top: 0, bottom: 0, width: HERO_W, zIndex: 1,
          backgroundImage: GRADIENTS.heroScrimH,
        }}
      />
      {/* Нижний вертикальный скрим, уходящий в ряды (макет: 190→380). */}
      <View
        style={{
          position: "absolute", left: 0, right: 0, top: 0, bottom: 0, zIndex: 1,
          backgroundImage: GRADIENTS.heroScrimV,
        }}
      />

      {/* Hero-текст: заголовок, мета, аннотация (до 3 строк) фокусированного
          элемента. IIFE читает сигналы в момент вычисления привязки. */}
      {(() => {
        const f = props.nav.focus();
        const item = props.rows[f.row]?.items[f.col] ?? null;
        if (item === null) return null;
        return (
          <View style={{ position: "absolute", left: CONTENT_LEFT, top: 32, width: 260, zIndex: 2 }}>
            <Text style={{ fontSize: 34, lineHeight: 40, fontWeight: 700, color: COLORS.textPrimary, numberOfLines: 2 }}>
              {item.title}
            </Text>
            <Text style={{ fontSize: 13, lineHeight: 18, color: COLORS.textSecondary, marginTop: 8 }}>
              {item.year} · рейтинг {item.rating.toFixed(1)}
            </Text>
            <Text style={{ fontSize: 15, lineHeight: 22, color: COLORS.textSecondary, marginTop: 16, numberOfLines: 3 }}>
              {item.overview}
            </Text>
          </View>
        );
      })()}

      {/* Ряды: поверх нижней части backdrop-зоны (полупрозрачная композиция,
          не отдельная непрозрачная панель; CONTRACT §3). */}
      <Scroll style={{ position: "absolute", left: 0, right: 0, top: ROWS_TOP, bottom: 0, zIndex: 2 }}>
        <View style={{ position: "relative" }}>
          {props.rows.map((row, index) => {
            const f = props.nav.focus();
            const focusedCol = index === f.row ? f.col : props.nav.remembered()[index];
            return (
              <View style={{ position: "relative", height: ROW_STEP }}>
                {/* Заголовок ряда: одна строка, своя высота, никогда не перекрывается карточками. */}
                <Text
                  style={{
                    position: "absolute", left: CONTENT_LEFT, top: 0,
                    fontSize: 18, lineHeight: 24, fontWeight: 600, color: COLORS.textPrimary,
                    numberOfLines: 1,
                  }}
                >
                  {row.title}
                </Text>
                <Scroll
                  style={{ position: "absolute", left: CONTENT_LEFT, top: 36, height: POSTER_H, right: 0 }}
                  horizontal
                >
                  <View style={{ flexDirection: "row", gap: CARD_GAP, alignItems: "flex-start" }}>
                    {visibleCards(row, focusedCol ?? 0).map((card) => {
                      const f2 = props.nav.focus();
                      const focused = index === f2.row && card.col === f2.col;
                      return (
                        <View
                          ref={(r) => props.registerCardRef(card.item.id, r)}
                          onPress={() => props.onOpen(card.item)}
                          onFocusIn={() => {
                            props.onFocusConfirmed(card.item.id);
                            requestAnimationFrame(() => log(`FOCUS ${card.item.id}`));
                          }}
                          style={{
                            width: POSTER_W, height: POSTER_H, borderRadius: 12, overflow: "hidden",
                            position: "relative",
                            transform: focused ? [{ scale: 1.1 }] : undefined,
                            transitionProperty: "transform", transitionDuration: CARD_FOCUS_MS,
                            boxShadow: focused ? "0 8px 24px rgba(0,0,0,0.6)" : undefined,
                            zIndex: focused ? 2 : 0,
                          }}
                          focusVisibleStyle={{
                            outlineWidth: 3, outlineColor: COLORS.focus, outlineStyle: "solid",
                          }}
                        >
                          {/* Image монтируется всегда (в окне виртуализации);
                              скелетон — поверх, пока постер не загружен.
                              Треугольник «изображение после загрузки» — дедлок:
                              onLoad не придёт, пока Image не смонтирован. */}
                          <Image
                            src={resolveUrl(props.baseUrl, card.item.poster)}
                            fadeDuration={IMG_FADE_MS}
                            onLoad={() => notifyPoster(card.item.id)}
                            onError={() => console.log("PROBE: poster ERROR", card.item.id)}
                            style={{
                              position: "absolute", left: 0, top: 0, width: "100%", height: "100%",
                              objectFit: "cover",
                            }}
                          />
                          {!loadedCardsSig().has(card.item.id) && (
                            <View
                              style={{
                                position: "absolute", left: 0, top: 0, width: "100%", height: "100%",
                                backgroundColor: COLORS.surface2, opacity: shimmer(),
                                transitionProperty: "opacity", transitionDuration: SKELETON_SHIMMER_MS,
                              }}
                            />
                          )}
                          {/* Нижний градиент под подписью — макет home.html. */}
                          <View
                            style={{
                              position: "absolute", left: 0, right: 0, top: "45%", bottom: 0,
                              backgroundImage: GRADIENTS.cardCaption,
                            }}
                          />
                          <Text
                            style={{
                              position: "absolute", left: 8, right: 8, bottom: 8, zIndex: 1,
                              fontSize: 12, lineHeight: 15, fontWeight: 700,
                              color: "rgba(255,255,255,0.90)", textAlign: "center",
                              numberOfLines: 3,
                            }}
                          >
                            {card.item.title}
                          </Text>
                        </View>
                      );
                    })}
                  </View>
                </Scroll>
              </View>
            );
          })}
        </View>
      </Scroll>

      {/* Виньетка рельса (свёрнут) / полноэкранное затемнение (раскрыт) — макеты
          home.html и home-menu-open.html; значения градиентов в токенах. */}
      {props.nav.menuOpen() ? (
        <View
          style={{ position: "absolute", left: 0, right: 0, top: 0, bottom: 0, zIndex: 4, backgroundImage: GRADIENTS.menuScrim }}
        />
      ) : (
        <View
          style={{ position: "absolute", left: 0, top: 0, bottom: 0, width: 130, zIndex: 4, backgroundImage: GRADIENTS.railScrim }}
        />
      )}

      {/* Рельс: свёрнут 80, раскрыт 260 на фокусе меню; иконки — SVG фикстуры. */}
      <View
        style={{
          position: "absolute", left: 0, top: 0, bottom: 0,
          width: props.nav.menuOpen() ? RAIL_EXPANDED : RAIL_COLLAPSED, zIndex: 5,
          flexDirection: "column", alignItems: "center", paddingTop: 28,
          transitionProperty: "all", transitionDuration: 200,
        }}
      >
        {/* Логотип «P» — текстовый глиф (отклонение: готового SVG-ассета логотипа
            в фикстуре нет; см. README). */}
        <Text style={{ fontSize: 24, fontWeight: 700, color: COLORS.plasma, marginBottom: 24 }}>P</Text>
        <View style={{ flex: 1, flexDirection: "column", justifyContent: "center", gap: 8 }}>
          {MENU_LABELS.map((label, i) => {
            const focused = props.nav.menuOpen() && props.nav.menuIndex() === i;
            return (
              <View
                ref={(r) => props.registerMenuRef(i, r)}
                onPress={() => props.nav.select()}
                style={{
                  width: 48, height: 48, borderRadius: 24,
                  alignItems: "center", justifyContent: "center",
                  backgroundColor: focused ? COLORS.focus : "transparent",
                  transform: focused ? [{ scale: 1.03 }] : undefined,
                  transitionProperty: "all", transitionDuration: 150,
                }}
                focusVisibleStyle={{ outlineWidth: 3, outlineColor: COLORS.focus, outlineStyle: "solid" }}
              >
                <Image
                  src={resolveUrl(props.baseUrl, `icons/${MENU_ICONS[i]}.svg`)}
                  style={{ width: 24, height: 24 }}
                />
              </View>
            );
          })}
        </View>
      </View>
    </View>
  );
}