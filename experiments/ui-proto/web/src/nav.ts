// Пространственная навигация (CONTRACT §3): реестр фокуса на строку,
// запоминание колонки на строку, переходы D-pad. Состояние — сигналы Solid 2
// (пара [get, set]), чтобы экраны перерисовывались реактивно.

import { createSignal } from 'solid-js';

export interface HomeFocus {
  row: number;
  col: number;
}

export class HomeNav {
  private readonly focusSig = createSignal<HomeFocus>({ row: 0, col: 0 });
  private readonly menuOpenSig = createSignal(false);
  private readonly menuIndexSig = createSignal(0);
  private readonly rememberedSig = createSignal<number[]>([]);
  readonly menuCount = 6;

  readonly focus = this.focusSig[0];
  readonly menuOpen = this.menuOpenSig[0];
  readonly menuIndex = this.menuIndexSig[0];
  readonly remembered = this.rememberedSig[0];

  constructor(private readonly rowCount: number, private readonly colCount: number) {
    this.rememberedSig[1](new Array<number>(rowCount).fill(0));
  }

  /** Left/Right внутри строки; Left с колонки 0 открывает меню. */
  moveHorizontal(dir: -1 | 1): 'card' | 'menu' {
    if (this.menuOpen()) {
      return 'menu';
    }
    const [getF, setF] = this.focusSig;
    const f = getF();
    if (dir === -1 && f.col === 0) {
      this.menuOpenSig[1](true);
      this.menuIndexSig[1](0);
      return 'menu';
    }
    const next = Math.min(this.colCount - 1, Math.max(0, f.col + dir));
    setF({ row: f.row, col: next });
    const rem = this.remembered().slice();
    rem[f.row] = next;
    this.rememberedSig[1](rem);
    return 'card';
  }

  /** Up/Down между строками; каждая строка запоминает свою колонку. */
  moveVertical(dir: -1 | 1): void {
    if (this.menuOpen()) {
      const [getMi, setMi] = this.menuIndexSig;
      setMi(Math.min(this.menuCount - 1, Math.max(0, getMi() + dir)));
      return;
    }
    const [getF, setF] = this.focusSig;
    const f = getF();
    const rem = this.remembered().slice();
    rem[f.row] = f.col;
    this.rememberedSig[1](rem);
    const next = Math.min(this.rowCount - 1, Math.max(0, f.row + dir));
    setF({ row: next, col: rem[next] });
  }

  /** Enter: в меню — закрыть, на карточке — открыть (решение принимает App). */
  select(): 'menu' | 'card' {
    if (this.menuOpen()) {
      this.menuOpenSig[1](false);
      return 'menu';
    }
    return 'card';
  }

  /** Escape/Backspace: закрыть меню — true; иначе решение принимает App (выход). */
  back(): boolean {
    if (this.menuOpen()) {
      this.menuOpenSig[1](false);
      return true;
    }
    return false;
  }
}