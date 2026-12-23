// Токены прототипа: цвета из ui/design/src/main/kotlin/app/plasmatv/design/Tokens.kt
// (PlasmaColors), геометрия — CONTRACT §3 и значения макета docs/design/design/screens/home.html
// (макет 1920×1080; вьюпорт прототипа 960×540 dp, значения макета делятся на 2 —
// как в веб-прототипе: 1 единица здесь = 1 dp = 1 CSS-пиксель веб-прототипа).
// nsh-единицы стилей — точки (dp); на эмуляторе tv36x64 плотность 320 (1 dp = 2 px).

export const COLORS = {
  bg: "#0A0A0F",
  surface1: "#121219",
  surface2: "#1A1A23",
  surface3: "#24242F",
  surface4: "#2F2F3B",
  stroke: "#34343F",
  textPrimary: "#F4F3F8",
  textSecondary: "#B9B7C6",
  textTertiary: "#8A889C",
  focus: "#FFFFFF",
  onFocus: "#0A0A0F",
  plasma: "#C7B6F7",
  plasmaText: "#CDBFF8",
} as const;

// CONTRACT §3: постер 150×225 dp, зазор 16 dp.
export const POSTER_W = 150;
export const POSTER_H = 225;
export const CARD_GAP = 16;
export const CARD_STEP = POSTER_W + CARD_GAP;

// Геометрия строки: заголовок 24 + отступ 12 + постер 225 + зазор между строками 32.
export const ROW_TITLE_H = 24;
export const ROW_TITLE_GAP = 12;
export const ROW_GAP = 32;
export const ROW_STEP = ROW_TITLE_H + ROW_TITLE_GAP + POSTER_H + ROW_GAP; // 293

// 270 dp: подпись карточки (низ 531) видна в вьюпорте 540; ряды перекрывают нижнюю
// часть backdrop-зоны (380) — CONTRACT §3, макет home.html.
export const ROWS_TOP = 270;
export const CONTENT_LEFT = 112;

// Вьюпорт 1920×1080 при плотности 2: 960×540 dp.
export const VIEWPORT_W = 960;
export const VIEWPORT_H = 540;

// Hero: backdrop прижат к правому краю, ~1600 px макета = 800 dp, верх ~760 px = 380 dp.
export const HERO_W = 800;
export const HERO_H = 380;
export const HERO_DWELL_MS = 250;
export const HERO_FADE_MS = 250;
export const CARD_FOCUS_MS = 150;
export const IMG_FADE_MS = 150;
export const SKELETON_SHIMMER_MS = 450;

// Rail: свёрнут 80, раскрыт 260 (CONTRACT §3).
export const RAIL_COLLAPSED = 80;
export const RAIL_EXPANDED = 260;

// Player: оверлей скрывается через 4 с простоя (CONTRACT §3).
export const PLAYER_OVERLAY_HIDE_MS = 4000;

// Градиенты макетов (значения из home.html / details-movie.html / player.html,
// в единицах вьюпорта): CONTRACT §3 требует все слои макета.
export const GRADIENTS = {
  // Левый горизонтальный скрим поверх backdrop: макет 0/760/1180/1600 px → 0/380/590/800.
  heroScrimH:
    "linear-gradient(90deg, #0A0A0F 0px, rgba(10,10,15,0.92) 380px, rgba(10,10,15,0.60) 590px, rgba(10,10,15,0) 800px)",
  // Нижний вертикальный скрим, уходящий в ряды: макет 380→760 px → 190→380.
  heroScrimV: "linear-gradient(180deg, rgba(10,10,15,0) 190px, #0A0A0F 380px)",
  // Виньетка рельса: макет D9/8C/00 на 0/110/260 px → 0/55/130.
  railScrim:
    "linear-gradient(90deg, rgba(10,10,15,0.85) 0px, rgba(10,10,15,0.55) 55px, rgba(10,10,15,0) 130px)",
  // Затемнение при раскрытом меню (макет home-menu-open.html).
  menuScrim:
    "linear-gradient(90deg, #0A0A0F 0px, rgba(10,10,15,0.95) 200px, rgba(10,10,15,0.70) 320px, rgba(10,10,15,0.40) 500px, rgba(10,10,15,0.25) 100%)",
  // Нижний градиент под подписью карточки (макет home.html).
  cardCaption: "linear-gradient(180deg, rgba(10,10,15,0) 0%, rgba(10,10,15,0.90) 100%)",
  // Details: нижний скрим макета 560→1080 px → 280→540.
  detailsScrimV: "linear-gradient(180deg, rgba(10,10,15,0) 280px, #0A0A0F 540px)",
  // Player: верхний и нижний градиенты поверх видео (макет player.html).
  playerTop: "linear-gradient(180deg, rgba(10,10,15,0.8) 0%, rgba(10,10,15,0) 100%)",
  playerBottom:
    "linear-gradient(0deg, rgba(10,10,15,0.9) 0%, rgba(10,10,15,0.7) 60%, rgba(10,10,15,0) 100%)",
} as const;