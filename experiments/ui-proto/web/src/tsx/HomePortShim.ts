// Зеркало типов сгенерированного порта HomePort.generated.ts для режима без
// генерации (задача 199f): хост src/tsx/HomeEntry.tsx проверяется в обычном
// typecheck по этим типам. Источник истины — tools/tsx-ui-compiler (schema.ts);
// при изменении схемы порт-зеркало обновлять согласованно.
export interface ArtworkRef {
  readonly key: string;
}
export interface CardUi {
  readonly id: string;
  readonly title: string;
  readonly poster: ArtworkRef | null;
}
export interface RowUi {
  readonly id: string;
  readonly title: string;
  readonly cards: readonly CardUi[];
}
export interface HeroUi {
  readonly id: string;
  readonly title: string;
  readonly meta: string;
  readonly overview: string;
  readonly backdrop: ArtworkRef | null;
}
export type HomeUi =
  | { readonly kind: 'loading' }
  | {
      readonly kind: 'ready';
      readonly hero: HeroUi;
      readonly rows: readonly RowUi[];
      readonly menuOpen: boolean;
      readonly focusRow: number;
    }
  | { readonly kind: 'empty'; readonly message: string }
  | { readonly kind: 'error'; readonly message: string; readonly canRetry: boolean };
export type SectionUi = 'home' | 'catalog' | 'search' | 'favorites' | 'history' | 'settings';
export interface HomePort {
  readonly artworkUrl: (ref: ArtworkRef | null) => string;
  readonly open: (id: string) => void;
  readonly retry: () => void;
  readonly navigate: (section: SectionUi) => void;
}