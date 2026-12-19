import { For, Show, createEffect, createSignal, onCleanup } from 'solid-js';
import { FixtureItem, FixtureRow, resolveUrl } from '../data';
import { HomeNav } from '../nav';
import { log } from '../bridge';
import {
  CARD_STEP,
  HERO_DWELL_MS,
  HERO_FADE_MS,
  POSTER_H,
  POSTER_W,
  ROW_GAP,
  ROW_STEP,
} from '../tokens';

const CONTENT_LEFT = 112;
// 270 dp: подпись карточки (низ 531 dp) видна в вьюпорте 540 dp; ряды перекрывают
// нижнюю часть backdrop-зоны (380 dp) — CONTRACT §3, макет home.html.
const ROWS_TOP = 270;

interface Props {
  rows: FixtureRow[];
  nav: HomeNav;
  baseUrl: string;
  onOpen: (item: FixtureItem) => void;
}

const MENU_LABELS = ['Главная', 'Каталог', 'Поиск', 'Избранное', 'История', 'Настройки'];

// 6 иконок рельса — те же векторные пути, что в fixture/out/icons/rail-*.svg
// (CONTRACT §2: web рендерит иконки как inline SVG).
const MENU_ICONS: string[] = [
  'M4 10.5 12 4l8 6.5V19a1 1 0 0 1-1 1h-4.5v-6h-5v6H5a1 1 0 0 1-1-1z',
  'M4 4h7v7H4zM13 4h7v7h-7zM4 13h7v7H4zM13 13h7v7h-7z',
  'M10.5 4.5a6 6 0 1 0 0 12 6 6 0 0 0 0-12zM15 15l5 5',
  'M7 4h10a1 1 0 0 1 1 1v15l-6-4-6 4V5a1 1 0 0 1 1-1z',
  'M4 12a8 8 0 1 0 2.4-5.7M4 4v4.3h4.3M12 8v4.5l3 2',
  'M4 7h9M17 7h3M4 17h3M11 17h9M15 7a2 2 0 1 0 0 .01M9 17a2 2 0 1 0 0 .01',
];

export function Home(props: Props) {
  let heroRoot!: HTMLDivElement;
  let heroTimer: number | undefined;
  let fading = false;
  let readyLogged = false;

  const [heroA, setHeroA] = createSignal('');
  const [heroB, setHeroB] = createSignal('');
  const [heroItem, setHeroItem] = createSignal<FixtureItem | null>(null);
  const [heroLoaded, setHeroLoaded] = createSignal(false);

  const viewportH = (): number => window.innerHeight;
  const viewportW = (): number => window.innerWidth;

  const offsetY = (): number => {
    const areaH = viewportH() - ROWS_TOP;
    const totalH = props.rows.length * ROW_STEP;
    const focusTop = props.nav.focus().row * ROW_STEP;
    return Math.min(Math.max(0, focusTop - areaH * 0.3), Math.max(0, totalH - areaH));
  };

  // Вертикальное окно: видимые строки плюс один экран выше и один экран вперёд.
  const visibleRows = (): Array<{ row: FixtureRow; index: number }> => {
    const off = offsetY();
    const areaH = viewportH() - ROWS_TOP;
    const lo = off - areaH;
    const hi = off + 2 * areaH;
    const out: Array<{ row: FixtureRow; index: number }> = [];
    props.rows.forEach((row, index) => {
      const top = index * ROW_STEP;
      if (top + ROW_STEP - ROW_GAP > lo && top < hi) {
        out.push({ row, index });
      }
    });
    return out;
  };

  const rowOffsetX = (col: number): number => {
    const vw = viewportW();
    const totalW = props.rows[0].items.length * CARD_STEP;
    return Math.min(Math.max(0, col * CARD_STEP - vw * 0.35), Math.max(0, totalW - vw));
  };

  // Горизонтальное окно строки: видимые карточки плюс половина экрана сзади и экран вперёд.
  const visibleCards = (row: FixtureRow, col: number): Array<{ item: FixtureItem; col: number }> => {
    const off = rowOffsetX(col);
    const vw = viewportW();
    const lo = off - vw * 0.5;
    const hi = off + 1.5 * vw;
    const out: Array<{ item: FixtureItem; col: number }> = [];
    row.items.forEach((item, c) => {
      const left = c * CARD_STEP;
      if (left + POSTER_W > lo && left < hi) {
        out.push({ item, col: c });
      }
    });
    return out;
  };

  // FOCUS-маркер: после применения класса фокуса, на первом кадре (CONTRACT §4).
  createEffect(() => props.nav.focus(), (f) => {
    const item = props.rows[f.row]?.items[f.col];
    if (item) {
      requestAnimationFrame(() => log(`FOCUS ${item.id}`));
    }
  });

  // READY home (CONTRACT §2/§4): data.json загружен, реальные постеры первой строки
  // декодированы (не скелетоны) и нарисованы, фокус на r0i0. img.decode() ждёт
  // загрузки и декодирования по HTTP; Promise.all вместо allSettled — целевой
  // WebView Android 9+, ES2019.
  createEffect(() => props.rows, (rows) => {
    if (readyLogged || rows.length === 0) return;
    const imgs = Array.from(document.querySelectorAll('.row[data-row="0"] img')) as HTMLImageElement[];
    log(`DEBUG imgs ${imgs.length} src0=${imgs[0]?.src ?? 'none'}`);
    if (imgs.length === 0) return;
    Promise.all(imgs.map((img) => img.decode().then(
      () => 'ok',
      (e: Error) => `fail:${e.name}`,
    ))).then((results) => {
      log(`DEBUG decode ${results.join(',')}`);
      // CONTRACT §2: READY home только когда реальные постеры декодированы;
      // при ошибке декодирования маркер не логируется (дефект виден в DEBUG-логе).
      if (results.every((r) => r === 'ok')) {
        readyLogged = true;
        requestAnimationFrame(() => log('READY home'));
      }
    });
  });

  // Hero: кроссфейд через 250 мс после устойчивого фокуса (dwell 250 мс).
  createEffect(() => props.nav.focus(), (f) => {
    const item = props.rows[f.row]?.items[f.col];
    if (!item) return;
    setHeroItem(item);
    clearTimeout(heroTimer);
    heroTimer = window.setTimeout(() => startFade(item.backdrop), HERO_DWELL_MS);
  });
  createEffect(() => heroItem(), (item) => {
    if (item && heroA() === '') {
      setHeroA(item.backdrop);
    }
  });

  onCleanup(() => clearTimeout(heroTimer));

  function startFade(src: string): void {
    if (fading) return;
    fading = true;
    setHeroB(src);
    requestAnimationFrame(() => {
      heroRoot.classList.add('hero-fade-b');
      window.setTimeout(() => {
        setHeroA(src);
        heroRoot.classList.add('hero-no-anim');
        heroRoot.classList.remove('hero-fade-b');
        requestAnimationFrame(() => heroRoot.classList.remove('hero-no-anim'));
        fading = false;
      }, HERO_FADE_MS + 60);
    });
  }

  return (
    <div class="home">
      {/* Backdrop FULL-BLEED (CONTRACT §3): за всем экраном, прижат к правому краю,
          800×380 dp (= ~1600×760 px макета при DPR 2). Кроссфейд — альфа-смешение
          двух слоёв; скримы рисуются сверху отдельными слоями (z1). */}
      <div class="backdrop" ref={heroRoot}>
        <Show when={!heroLoaded()}>
          <div class="skeleton hero-skeleton" aria-hidden="true" />
        </Show>
        <img
          class="hero-layer a"
          src={heroA() ? resolveUrl(props.baseUrl, heroA()) : ''}
          width="1280" height="720" decoding="async" alt=""
          onLoad={() => setHeroLoaded(true)}
        />
        <img
          class="hero-layer b"
          src={heroB() ? resolveUrl(props.baseUrl, heroB()) : ''}
          width="1280" height="720" decoding="async" alt=""
        />
      </div>
      <div class="hero-scrim-h" aria-hidden="true" />
      <div class="hero-scrim-v" aria-hidden="true" />
      <div class="hero-text">
        <Show when={heroItem()}>
          {(item) => (
            <>
              <h1 class="hero-title">{item().title}</h1>
              <div class="hero-meta">
                {item().year} · рейтинг {item().rating.toFixed(1)}
              </div>
              <p class="hero-overview">{item().overview}</p>
            </>
          )}
        </Show>
      </div>

      <div class="rows-viewport">
        <div class="rows" style={{ transform: `translate3d(0, ${-offsetY()}px, 0)` }}>
          <For each={visibleRows()}>
            {(entry) => {
              const focus = props.nav.focus();
              const focusedCol = entry.index === focus.row ? focus.col : props.nav.remembered()[entry.index];
              return (
                <div class="row" data-row={entry.index}>
                  <div class="row-title">{entry.row.title}</div>
                  <div class="row-cards" style={{ transform: `translate3d(${-rowOffsetX(focusedCol)}px, 0, 0)` }}>
                    <For each={visibleCards(entry.row, focusedCol)}>
                      {(card) => (
                        <div
                          class={entry.index === focus.row && card.col === focus.col ? 'card focused' : 'card'}
                          style={{ left: `${card.col * CARD_STEP}px` }}
                          onClick={() => props.onOpen(card.item)}
                        >
                          <div class="skeleton card-skeleton" aria-hidden="true" />
                          <img
                            class="card-img"
                            src={resolveUrl(props.baseUrl, card.item.poster)}
                            width={POSTER_W} height={POSTER_H} decoding="async" alt={card.item.title}
                            onLoad={(e) => {
                              const img = e.currentTarget;
                              img.classList.add('loaded');
                              img.parentElement?.classList.add('img-loaded');
                            }}
                          />
                          {/* Нижний градиент под подписью — макет home.html (CONTRACT §3). */}
                          <div class="card-caption-scrim" aria-hidden="true" />
                          <div class="card-caption">{card.item.title}</div>
                        </div>
                      )}
                    </For>
                  </div>
                </div>
              );
            }}
          </For>
        </div>
      </div>

      {/* Виньетка рельса (свёрнут) / полноэкранное затемнение (раскрыт) — макеты
          home.html и home-menu-open.html; значения градиентов в CSS. */}
      <Show when={props.nav.menuOpen()}>
        <div class="scrim" aria-hidden="true" />
      </Show>
      <Show when={!props.nav.menuOpen()}>
        <div class="rail-scrim" aria-hidden="true" />
      </Show>
      <nav class={props.nav.menuOpen() ? 'rail expanded' : 'rail'} aria-label="Разделы">
        {/* Логотип «P» — инлайн-SVG макета home.html (стем + чаша сevenodd), не заглушка-полоса. */}
        <svg width="40" height="40" viewBox="0 0 100 100" role="img" aria-label="Plasma">
          <defs>
            <linearGradient id="plg" x1="20" y1="86" x2="80" y2="13" gradientUnits="userSpaceOnUse">
              <stop offset="0" stop-color="#9B5CFF" />
              <stop offset="1" stop-color="#FF4D9D" />
            </linearGradient>
          </defs>
          <g fill="url(#plg)">
            <path d="M28.5,14 L28.5,14 A8.5,8.5 0 0 1 37,22.5 L37,77.5 A8.5,8.5 0 0 1 28.5,86 L28.5,86 A8.5,8.5 0 0 1 20,77.5 L20,22.5 A8.5,8.5 0 0 1 28.5,14 Z" />
            <path fill-rule="evenodd" d="M26,40 A27,27 0 1 1 80,40 A27,27 0 1 1 26,40 Z M48.760,27.341 L66.760,37.841 A2.5,2.5 0 0 1 66.760,42.159 L48.760,52.659 A2.5,2.5 0 0 1 45.000,50.500 L45.000,29.500 A2.5,2.5 0 0 1 48.760,27.341 Z" />
          </g>
        </svg>
        <div class="rail-items">
          <For each={MENU_LABELS}>
            {(label, i) => (
              <div
                class={[
                  'rail-item',
                  props.nav.menuOpen() && props.nav.menuIndex() === i() ? 'focused' : '',
                  i() === 0 ? 'current' : '',
                ].join(' ')}
                aria-label={label}
              >
                <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <path d={MENU_ICONS[i()]} />
                </svg>
              </div>
            )}
          </For>
        </div>
      </nav>
    </div>
  );
}