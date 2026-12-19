// Хост сгенерированного DOM-дерева Home (задача 199f, §8.3): тот же Home.tsx,
// что и Compose-цель, скомпилированный --target dom. Порт из фикстуры и навигации;
// реальный DOM-фокус, прокрутка фокуса в видимую зону, READY/FOCUS маркеры
// (CONTRACT §2/§4). Дерево рисует сгенерированный Home — ручного дерева нет.
import { createEffect, createMemo } from 'solid-js';
import type { HeroUi, HomePort, HomeUi, RowUi, SectionUi } from '@proto-home-port';
import { Home as HomeTree } from '@proto-home-tree';
import { FixtureItem, FixtureRow, resolveUrl } from '../data';
import { HomeNav } from '../nav';
import { log } from '../bridge';
import '@proto-home-css';

interface Props {
  rows: FixtureRow[];
  nav: HomeNav;
  baseUrl: string;
  onOpen: (item: FixtureItem) => void;
}

export function Home(props: Props) {
  // Снимок входа (раздел 4 исследования): данные фикстуры, герой фокуса, меню рельса.
  // rowsUi — стабильная ссылка (меняется только при смене фикстуры), чтобы For
  // карточек не пересоздавал DOM на каждое движение фокуса.
  const rowsUi = createMemo<RowUi[]>(() =>
    props.rows.map((r) => ({
      id: r.id,
      title: r.title,
      cards: r.items.map((i) => ({ id: i.id, title: i.title, poster: { key: i.poster } })),
    })),
  );

  const snapshot = createMemo<HomeUi>(() => {
    const focus = props.nav.focus();
    const item = props.rows[focus.row]?.items[focus.col];
    if (!item) return { kind: 'empty', message: 'Нет данных фикстуры' };
    const hero: HeroUi = {
      id: item.id,
      title: item.title,
      meta: `${item.year} · рейтинг ${item.rating}`,
      overview: item.overview,
      backdrop: { key: item.backdrop },
    };
    return {
      kind: 'ready',
      hero,
      rows: rowsUi(),
      menuOpen: props.nav.menuOpen(),
      focusRow: focus.row,
    };
  });

  const section = (): SectionUi => 'home';

  const actions: HomePort = {
    artworkUrl: (ref) => (ref ? resolveUrl(props.baseUrl, ref.key) : ''),
    open: (id) => {
      for (const row of props.rows) {
        const found = row.items.find((i) => i.id === id);
        if (found) {
          props.onOpen(found);
          return;
        }
      }
    },
    retry: () => {},
    navigate: () => {},
  };

  // Фокус и прокрутка: на движение фокуса — реальная прокрутка строки в видимую
  // зону (верхняя граница вьюпорта, как scrollToItem в Compose-референсе), реальный
  // DOM-фокус на карточку по ID и FOCUS-маркер на первом кадре с кольцом
  // (CONTRACT §4). Карточка прокручивается в видимую зону горизонтально
  // (scrollIntoView по data-focus-id, контейнер row-cards скроллится).
  createEffect(() => props.nav.focus(), () => {
    const focus = props.nav.focus();
    const focusId = props.rows[focus.row]?.items[focus.col]?.id;
    if (!focusId) return;
    document.querySelectorAll('.card.focused').forEach((el) => el.classList.remove('focused'));
    const rowEl = document.querySelector(`[data-row-index="${focus.row}"]`) as HTMLElement | null;
    // Прокрутка строки к верху вьюпорта — как scrollToItem(focusRow) в Compose-
    // референсе. Прямой scrollTop = offsetTop строки (не scrollIntoView: тот
    // перекручивает и уводит заголовок ряда за верхнюю границу, где его режет
    // overflow вьюпорта).
    const vp = document.querySelector('.rows-viewport') as HTMLElement | null;
    requestAnimationFrame(() => {
      const card = document.querySelector(`[data-focus-id="${focusId}"]`);
      if (card instanceof HTMLElement) {
        card.classList.add('focused');
        card.focus({ preventScroll: true });
        // Горизонтальная прокрутка карточки в видимую зону (row-cards overflow-x).
        card.scrollIntoView({ block: 'nearest', inline: 'nearest' });
      }
      // Прокрутка строки к верху вьюпорта — после фокуса карточки, чтобы итоговый
      // scrollTop был наш (как scrollToItem(focusRow) в Compose-референсе);
      // scrollIntoView карточки иначе перекручивает вьюпорт вертикально.
      if (rowEl && vp) vp.scrollTop = rowEl.offsetTop;
      log(`FOCUS ${focusId}`);
    });
  });

  // READY home (CONTRACT §2/§4): data.json загружен, все постеры первой строки
  // декодированы (не скелетоны) и фокус на r0i0 — та же семантика, что в
  // Compose-референсе (focusedItemId == r0i0 + все Success первой строки).
  let readyLogged = false;
  createEffect(() => props.rows, () => {
    if (readyLogged) return;
    const check = (): void => {
      if (readyLogged) return;
      const focused = document.querySelector('[data-focus-id="r0i0"].card.focused');
      const imgs = Array.from(document.querySelectorAll('[data-row-index="0"] .card-img')) as HTMLImageElement[];
      if (!focused) {
        requestAnimationFrame(check);
        return;
      }
      if (imgs.length === 0) {
        requestAnimationFrame(check);
        return;
      }
      Promise.all(imgs.map((img) => img.decode().then(() => true, () => false))).then((results) => {
        if (readyLogged) return;
        if (results.every((r) => r)) {
          readyLogged = true;
          requestAnimationFrame(() => log('READY home'));
        }
      });
    };
    requestAnimationFrame(check);
  });

  return <HomeTree snapshot={snapshot} section={section} actions={actions} />;
}