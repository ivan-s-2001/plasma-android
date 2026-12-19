// Заглушка сгенерированного дерева для режима без генерации (задача 199f):
// в обычном веб-сборке алиас @proto-home-tree ведёт сюда, сгенерированное
// дерево не бандлится; app.tsx рендерит TsxHome только при MODE === 'tsx'.
//Props совпадают с HomeProps сгенерированного Home — typecheck хоста проходит.
import type { HomePort, HomeUi, SectionUi } from './HomePortShim';

export interface HomeProps {
  readonly snapshot: () => HomeUi;
  readonly section: () => SectionUi;
  readonly actions: HomePort;
}

export function Home(p: HomeProps): null {
  void p;
  return null;
}