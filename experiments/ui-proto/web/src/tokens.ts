// Токены дизайна: цвета из ui/design/src/main/kotlin/app/plasmatv/design/Tokens.kt
// (PlasmaColors), размеры — CONTRACT §3 и docs/design/18-design-system.md.
// 1 CSS-пиксель = 1 dp (viewport width=device-width), поэтому размеры ниже — в dp.

export const COLORS = {
  bg: '#0A0A0F',
  surface1: '#121219',
  surface2: '#1A1A23',
  surface3: '#24242F',
  surface4: '#2F2F3B',
  stroke: '#34343F',
  textPrimary: '#F4F3F8',
  textSecondary: '#B9B7C6',
  textTertiary: '#8A889C',
  focus: '#FFFFFF',
  onFocus: '#0A0A0F',
  plasma: '#C7B6F7',
  plasmaText: '#CDBFF8',
} as const;

// CONTRACT §3: постер 150×225 dp, зазор 16 dp.
export const POSTER_W = 150;
export const POSTER_H = 225;
export const CARD_GAP = 16;
export const CARD_STEP = POSTER_W + CARD_GAP;

// Geометрия строки: заголовок 24 dp + отступ 12 + постер 225 + зазор между строками 32.
export const ROW_TITLE_H = 24;
export const ROW_TITLE_GAP = 12;
export const ROW_GAP = 32;
export const ROW_STEP = ROW_TITLE_H + ROW_TITLE_GAP + POSTER_H + ROW_GAP;

// Rail: свёрнут 80 dp, раскрыт 260 dp (CONTRACT §3).
export const RAIL_COLLAPSED = 80;
export const RAIL_EXPANDED = 260;

// Hero: высота 300 dp (макет home.html: секция героя до y≈600 px = 300 dp).
export const HERO_H = 300;

// Движение (CONTRACT §3): кроссфейд героя 250 мс после dwell 250 мс;
// масштаб карточки 1.1 за 150 мс; оверлей плеера прячется через 4 с простоя.
export const HERO_DWELL_MS = 250;
export const HERO_FADE_MS = 250;
export const CARD_SCALE_MS = 150;
export const PLAYER_OVERLAY_IDLE_MS = 4000;
export const PLAYER_POLL_MS = 500;
export const SEEK_STEP_MS = 10_000;