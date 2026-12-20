// Пространственная навигация (CONTRACT §3): реестр фокуса на строку,
// запоминание колонки на строку, переходы D-pad. Зеркало веб-прототипа (web/src/nav.ts).

import { signal } from "nsh";

export interface HomeFocus {
  row: number;
  col: number;
}

export class HomeNav {
  readonly focus = signal<HomeFocus>({ row: 0, col: 0 });
  readonly menuOpen = signal(false);
  readonly menuIndex = signal(0);
  readonly remembered = signal<number[]>([]);
  readonly menuCount = 6;

  constructor(private readonly rowCount: number, private readonly colCount: number) {
    this.remembered.set(new Array<number>(rowCount).fill(0));
  }

  /** Left/Right внутри строки; Left с колонки 0 открывает меню. */
  moveHorizontal(dir: -1 | 1): "card" | "menu" {
    if (this.menuOpen()) return "menu";
    const f = this.focus();
    if (dir === -1 && f.col === 0) {
      this.menuOpen.set(true);
      this.menuIndex.set(0);
      return "menu";
    }
    const next = Math.min(this.colCount - 1, Math.max(0, f.col + dir));
    this.focus.set({ row: f.row, col: next });
    const rem = this.remembered().slice();
    rem[f.row] = next;
    this.remembered.set(rem);
    return "card";
  }

  /** Up/Down между строками; каждая строка запоминает свою колонку. */
  moveVertical(dir: -1 | 1): void {
    if (this.menuOpen()) {
      this.menuIndex.set(Math.min(this.menuCount - 1, Math.max(0, this.menuIndex() + dir)));
      return;
    }
    const f = this.focus();
    const rem = this.remembered().slice();
    rem[f.row] = f.col;
    this.remembered.set(rem);
    const next = Math.min(this.rowCount - 1, Math.max(0, f.row + dir));
    this.focus.set({ row: next, col: rem[next] });
  }

  /** Enter: в меню — закрыть, на карточке — открыть (решение принимает App). */
  select(): "menu" | "card" {
    if (this.menuOpen()) {
      this.menuOpen.set(false);
      return "menu";
    }
    return "card";
  }

  /** Back: закрыть меню — true; иначе решение принимает App (выход). */
  back(): boolean {
    if (this.menuOpen()) {
      this.menuOpen.set(false);
      return true;
    }
    return false;
  }
}