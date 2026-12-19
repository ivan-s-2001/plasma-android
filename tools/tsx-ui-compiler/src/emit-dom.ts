// Генератор DOM (разделы 5.3 и 6 исследования): Solid TSX + CSS-переменные из
// каталога токенов. Скримы и эффекты фокуса — значения CONTRACT §3 / макета
// home.html. Маркеры `/*px:<id>*/` в комментариях JSX → карта v3.
// Форматирование DOM/TSX/TS-вывода — oxfmt (решение владельца 2026-12-19);
// Kotlin сохраняет текущее форматирование, CSS без формата.

import { format } from 'oxfmt';
import type { Component, Expr, Module, Span, UiNode } from './ir.ts';
import type { Schema, Tokens } from './schema.ts';
import { lookupToken, tsFieldType } from './schema.ts';
import { buildDomSourceMap, type DomSourceMap, type MapEntry } from './format-map.ts';

export interface DomEmitResult {
  files: Record<string, string>;
  map: DomSourceMap;
}

// oxfmt форматирует TSX/TS-вывод; при ошибке форматирования вывод остаётся
// без формата (решение 2026-12-19: «если oxfmt не работает — оставить без формата»).
// Опции повторяют стиль исходного вывода (одинарные кавычки, 2-пробельный отступ),
// чтобы золотые снимки менялись минимально.
const OXFMT_OPTIONS = { singleQuote: true, tabWidth: 2 };

async function formatTs(fileName: string, text: string): Promise<string> {
  try {
    const result = await format(fileName, text, OXFMT_OPTIONS);
    return result.errors.length === 0 ? result.code : text;
  } catch {
    return text;
  }
}

class Dom {
  readonly lines: string[] = [];
  readonly entries: MapEntry[] = [];
  private nextId = 0;

  line(text: string): void {
    this.lines.push(text);
  }

  blank(): void {
    this.lines.push('');
  }

  marked(span: Span, text: string, root = false): void {
    // Маркер внутри `return (...)` — выражение, не JSX-дети: `{/*…*/}` там
    // парсится как объектный литерал и ломает TSX. В корневом контексте
    // используем обычный комментарий `/*px:N*/` (валиден в выражении).
    this.lines.push(root ? `/*px:${this.nextId}*/` : `{/*px:${this.nextId}*/}`);
    this.entries.push({ id: this.nextId, span });
    this.nextId++;
    this.lines.push(text);
  }

  text(): string {
    return `${this.lines.join('\n')}\n`;
  }
}

// Классы типографики: статическая таблица каталога токенов (раздел 5.3).
const TYPE_CLASS: Record<string, string> = {
  heroTitle: 'hero-title',
  heroMeta: 'hero-meta',
  heroOverview: 'hero-overview',
  rowTitle: 'row-title',
  posterTitle: 'card-caption',
};

// Line-height типографики: геометрия строк задаёт раскладку героя и рядов.
// Значения — метрики шрифта Compose-референса (Roboto: высота строки ≈ 1.172×fontSize,
// округлено): паритет вертикальных позиций блоков с Compose-референсом (задача 199f).
const TYPE_LINE_HEIGHT: Record<string, number> = {
  heroTitle: 40,
  heroMeta: 15,
  heroOverview: 18,
  rowTitle: 19,
  posterTitle: 14,
};

// Русские подписи разделов рельса (как веб-прототип, CONTRACT §3).
const SECTION_LABELS: Record<string, string> = {
  home: 'Главная',
  catalog: 'Каталог',
  search: 'Поиск',
  favorites: 'Избранное',
  history: 'История',
  settings: 'Настройки',
};

// Векторные пути иконок рельса — те же, что в fixture/out/icons/rail-*.svg
// (CONTRACT §2: иконки рендерятся как векторы; веб-прототип инлайнит их).
// Compose-референс рисует те же пути через R.drawable — для пиксельного паритета
// DOM-рельс инлайнит те же векторы (задача 199f).
const SECTION_ICONS: Record<string, string> = {
  home: 'M4 10.5 12 4l8 6.5V19a1 1 0 0 1-1 1h-4.5v-6h-5v6H5a1 1 0 0 1-1-1z',
  catalog: 'M4 4h7v7H4zM13 4h7v7h-7zM4 13h7v7H4zM13 13h7v7h-7z',
  search: 'M10.5 4.5a6 6 0 1 0 0 12 6 6 0 0 0 0-12zM15 15l5 5',
  favorites: 'M7 4h10a1 1 0 0 1 1 1v15l-6-4-6 4V5a1 1 0 0 1 1-1z',
  history: 'M4 12a8 8 0 1 0 2.4-5.7M4 4v4.3h4.3M12 8v4.5l3 2',
  settings: 'M4 7h9M17 7h3M4 17h3M11 17h9M15 7a2 2 0 1 0 0 .01M9 17a2 2 0 1 0 0 .01',
};

class EmitDom {
  private readonly schema: Schema;
  private readonly tokens: Tokens;
  private readonly bindings = new Set<string>();
  private component: Component | null = null;
  // Локальная переменная снимка (сузить юниона вариантов): имя или null.
  private snapshotLocal: string | null = null;
  // Внутри ready-контента поля снапшота читаются через реактивный readySnap()!
  // (герой/ряды обновляются при смене фокуса); вне — через const snapshot.
  private inReadyContent = false;

  constructor(schema: Schema, tokens: Tokens) {
    this.schema = schema;
    this.tokens = tokens;
  }

  private isSignalParam(name: string): boolean {
    const param = this.component?.params.find((p) => p.name === name);
    return param !== undefined && !param.type.endsWith('Port');
  }

  // Дискриминант готового варианта снапшота (для реактивного <Show when=…>):
  // вариант с полем героя; фолбэк — имя 'ready'.
  private readyVariantName(): string {
    const snapType = this.schema.port.snapshot;
    const variants = this.schema.variants[snapType] ?? {};
    for (const [key, fields] of Object.entries(variants)) {
      if (fields && typeof fields === 'object' && 'hero' in fields) return key;
    }
    return 'ready';
  }

  async emit(module: Module, entryText: string, mapRoot: string): Promise<DomEmitResult> {
    const screen = module.components[0];
    this.component = screen;
    const view = new Dom();
    this.emitView(view, screen);
    const port = this.emitPortTypes();
    const css = this.emitCss();
    // oxfmt: форматирование TSX/TS-вывода; карта строится по форматированному тексту.
    const tsxText = await formatTs('Home.generated.tsx', view.text());
    const portText = await formatTs('HomePort.generated.ts', port);
    const map = buildDomSourceMap(tsxText, view.entries, module.entry, entryText, mapRoot);
    return {
      files: {
        'Home.generated.tsx': tsxText,
        'HomePort.generated.ts': portText,
        'tokens.generated.css': css,
        'Home.generated.tsx.map': `${JSON.stringify(map, null, 2)}\n`,
      },
      map,
    };
  }

  // --- Home.generated.tsx ---

  private emitView(d: Dom, component: Component): void {
    d.line('// Сгенерировано tools/tsx-ui-compiler. Не редактировать.');
    d.line('// Solid TSX: прямой DOM без JS-движка для TV UI; скримы — CONTRACT §3.');
    d.line("import { For, Show, createEffect, createSignal, createMemo, onCleanup } from 'solid-js';");
    const typeImports = [this.schema.port.snapshot, ...Object.keys(this.schema.enums)];
    // Порт-тип нужен в импортах, когда пропсы компонента включают действия порта.
    if (component.params.some((p) => p.type.endsWith('Port'))) {
      typeImports.push(this.schema.port.portType);
    }
    d.line(`import type { ${typeImports.join(', ')} } from './${this.schema.port.portType}.generated.ts';`);
    d.blank();
    d.line(`export interface ${component.name}Props {`);
    for (const param of component.params) {
      if (param.type.endsWith('Port')) {
        d.line(`  readonly ${param.name}: ${param.type};`);
      } else {
        d.line(`  readonly ${param.name}: () => ${param.type};`);
      }
    }
    d.line('}');
    d.blank();
    const enumName = Object.keys(this.schema.enums)[0];
    if (enumName) {
      const values = Object.values(this.schema.enums)[0];
      d.line(`const SECTION_VALUES: ${enumName}[] = [${values.map((v) => `'${v}'`).join(', ')}];`);
      d.line(`const SECTION_LABELS: Record<${enumName}, string> = {`);
      for (const v of values) {
        d.line(`  ${v}: '${SECTION_LABELS[v] ?? v}',`);
      }
      d.line('};');
      d.blank();
      // Векторные иконки рельса — те же пути, что в fixture/out/icons/rail-*.svg
      // (CONTRACT §2: иконки рендерятся как векторы; пиксельный паритет с
      // Compose-референсом, задача 199f).
      d.line(`const SECTION_ICONS: Record<${enumName}, string> = {`);
      for (const v of values) {
        d.line(`  ${v}: '${SECTION_ICONS[v] ?? ''}',`);
      }
      d.line('};');
      d.blank();
    }
    d.line(`export function ${component.name}(p: ${component.name}Props) {`);
    if (Object.keys(this.schema.variants).length > 0) {
      this.snapshotLocal = 'snapshot';
      d.line('  const snapshot = p.snapshot();');
      // Реактивный суженный снапшот для ready-контента: createMemo следит за
      // p.snapshot(), поэтому герой/ряды обновляются при смене фокуса (const
      // snapshot читается один раз и устаревает). ! в JSX безопасен: проверки
      // loading/error/empty уже вернули ContentState до ready-контента.
      const ready = this.readyVariantName();
      d.line('  const readySnap = createMemo(() => {');
      d.line('    const s = p.snapshot();');
      d.line(`    return s.kind === '${ready}' ? s : null;`);
      d.line('  });');
    }
    for (const local of component.locals) {
      d.line(`  const ${local.name} = () => ${this.renderExpr(local.expr)};`);
    }
    for (const node of component.body) {
      this.renderBodyNode(d, node);
    }
    d.line('}');
    d.blank();
    this.emitDomHelpers(d);
  }

  // Рендер только пишет в d (маркеры и строки) — без возврата и повторной
  // публикации строк: двойная публикация ломала JSX (два return).
  private renderBodyNode(d: Dom, node: UiNode): void {
    switch (node.kind) {
      case 'if': {
        const test = this.renderExpr(node.test);
        if (node.whenTrue.kind === 'empty') {
          d.marked(node.span, `  if (${test}) return null;`);
          return;
        }
        d.marked(node.span, `  if (${test}) return (`);
        this.renderJsx(d, node.whenTrue, 2, true);
        d.line('  );');
        return;
      }
      case 'empty': {
        d.line('  return null;');
        return;
      }
      case 'element':
      case 'lazyList': {
        // Ready-контент: поля снапшота читаются через реактивный readySnap()!
        // (обновляется при смене фокуса). Императивные проверки
        // loading/error/empty выше сужают через const snapshot.
        d.line('  return (');
        this.inReadyContent = true;
        this.renderJsx(d, node, 2, true);
        this.inReadyContent = false;
        d.line('  );');
        return;
      }
    }
  }

  private renderJsx(d: Dom, node: UiNode, indent: number, root = false): void {
    const pad = ' '.repeat(indent);
    switch (node.kind) {
      case 'element': {
        this.renderElementJsx(d, node, indent, root);
        return;
      }
      case 'lazyList': {
        const prop = (name: string): Expr | undefined => node.props[name];
        if (node.axis === 'y') {
          // Вертикальный список (ряды). Вьюпорт позиционируется токеном top
          // (не padding-top: вьюпорт уже смещён, иначе двойной сдвиг); отступы
          // и зазор — из пропсов (токены), как в Kotlin-целевом. data-row-index
          // даёт хосту якорь для прокрутки фокуса в видимую зону (199f).
          const styles: string[] = [];
          const top = prop('paddingTop');
          if (top?.kind === 'tokenRef') styles.push(`top: var(${this.tokenCss(top)})`);
          const start = prop('paddingStart');
          if (start?.kind === 'tokenRef') styles.push(`padding-left: var(${this.tokenCss(start)})`);
          const bottom = prop('paddingBottom');
          if (bottom?.kind === 'tokenRef') styles.push(`padding-bottom: var(${this.tokenCss(bottom)})`);
          const gap = prop('gap');
          if (gap?.kind === 'tokenRef') {
            styles.push('display: flex', 'flex-direction: column', `gap: var(${this.tokenCss(gap)})`);
          }
          // scrollTo — индекс строки фокуса: хост прокручивает строку в видимую
          // зону (data-scroll-to — для отладки; реальный скролл делает хост).
          const scroll = prop('scrollTo');
          const scrollAttr = scroll ? ` data-scroll-to={${this.renderExpr(scroll)}}` : '';
          d.marked(node.span, `${pad}<div class="rows-viewport"${this.styleAttr(styles)}${scrollAttr}>`, root);
          d.line(`${pad}  <For each={${this.renderExpr(node.items)}}>{(${node.binding}, rowIndex) => (`);
          this.bindings.add(node.binding);
          // Индекс For в Solid 2 — аксессор (значение — наравне), вызов обязателен.
          d.line(`${pad}    <div class="row-wrap" data-row-index={rowIndex()}>`);
          // Тело слота — JSX-дочь <div class="row-wrap">: маркер в контексте JSX-
          // детей `{/*…*/}` (голый `/*…*/` здесь рендерится как текст).
          this.renderJsx(d, node.body, indent + 8, false);
          this.bindings.delete(node.binding);
          d.line(`${pad}    </div>`);
          d.line(`${pad}  )}</For>`);
          d.line(`${pad}</div>`);
          return;
        }
        // Горизонтальный список (карточки ряда): прокрутка фокуса в видимую зону
        // через overflow-x контейнера (хост: scrollIntoView по data-focus-id).
        const styles: string[] = [];
        const gap = prop('gap');
        if (gap?.kind === 'tokenRef') styles.push(`gap: var(${this.tokenCss(gap)})`);
        const end = prop('paddingEnd');
        if (end?.kind === 'tokenRef') styles.push(`padding-right: var(${this.tokenCss(end)})`);
        d.marked(node.span, `${pad}<div class="row-cards"${this.styleAttr(styles)}>`, root);
        d.line(`${pad}  <For each={${this.renderExpr(node.items)}}>{(${node.binding}) => (`);
        this.bindings.add(node.binding);
        this.renderJsx(d, node.body, indent + 6, true);
        this.bindings.delete(node.binding);
        d.line(`${pad}  )}</For>`);
        d.line(`${pad}</div>`);
        return;
      }
      case 'if': {
        d.line(`${pad}<Show when={${this.renderExpr(node.test)}}>`);
        this.renderJsx(d, node.whenTrue, indent + 2);
        d.line(`${pad}</Show>`);
        return;
      }
      case 'empty': {
        return;
      }
    }
  }

  private renderElementJsx(d: Dom, node: Extract<UiNode, { kind: 'element' }>, indent: number, root = false): void {
    const pad = ' '.repeat(indent);
    const prop = (name: string): Expr | undefined => node.props[name];
    const open = (text: string): void => d.marked(node.span, text, root);
    switch (node.primitive) {
      case 'Screen': {
        const idProp = prop('id');
        const zone = idProp && idProp.kind === 'literal' ? String(idProp.value) : 'home';
        open(`${pad}<main data-zone="${zone}">`);
        for (const child of node.children) this.renderJsx(d, child, indent + 2);
        d.line(`${pad}</main>`);
        return;
      }
      case 'Column': {
        const styles = this.slotStyles(node);
        open(`${pad}<div class="column ${this.gapClass(prop('gap'))}${this.alignClass(prop('align'))}"${this.styleAttr(styles)}>`);
        for (const child of node.children) this.renderJsx(d, child, indent + 2);
        d.line(`${pad}</div>`);
        return;
      }
      case 'Row': {
        open(`${pad}<div class="row ${this.gapClass(prop('gap'))}">`);
        for (const child of node.children) this.renderJsx(d, child, indent + 2);
        d.line(`${pad}</div>`);
        return;
      }
      case 'NavRail': {
        // Рельс 6 разделов (раздел 2 таблицы): векторные иконки, как Compose-
        // референс (R.drawable из фикстуры) и веб-прототип. Кольцо фокуса — на
        // реальном фокусе (хост); при закрытом меню кольцо не рисуется (макет).
        open(`${pad}<nav class="rail" aria-label="Разделы">`);
        d.line(`${pad}  <For each={SECTION_VALUES}>{(section) => (`);
        d.line(`${pad}    <button type="button" class="rail-item" aria-label={SECTION_LABELS[section]}`);
        d.line(`${pad}      onClick={() => p.actions.navigate(section)}>`);
        d.line(`${pad}      <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">`);
        d.line(`${pad}        <path d={SECTION_ICONS[section]} />`);
        d.line(`${pad}      </svg>`);
        d.line(`${pad}    </button>`);
        d.line(`${pad}  )}</For>`);
        d.line(`${pad}</nav>`);
        return;
      }
      case 'Backdrop': {
        // Backdrop FULL-BLEED (CONTRACT §3): прижат к правому краю, 800×380 dp.
        // Реальный кроссфейд: dwell после устойчивого фона, альфа-смешение двух
        // слоёв (HeroBackdrop — сгенерированный хелпер, не ручное дерево).
        const asset = prop('asset') ? this.renderExpr(prop('asset') as Expr) : 'null';
        const dwellMs = this.tokenMs(prop('dwell')) ?? 250;
        const crossfadeMs = this.tokenMs(prop('crossfade')) ?? 250;
        const fadeMs = this.tokenMs(prop('fade')) ?? 150;
        open(`${pad}<HeroBackdrop url={() => p.actions.artworkUrl(${asset})} dwellMs={${dwellMs}} crossfadeMs={${crossfadeMs}} fadeMs={${fadeMs}}/>`);
        return;
      }
      case 'Scrim': {
        const preset = prop('preset');
        const value = preset && preset.kind === 'literal' ? String(preset.value) : 'heroLeft';
        const className = {
          heroLeft: 'hero-scrim-h',
          heroBottom: 'hero-scrim-v',
          rail: 'rail-scrim',
          menu: 'scrim-menu',
          cardCaption: 'card-caption-scrim',
        }[value] ?? 'hero-scrim-h';
        // visible — булево выражение: виньетка рельса или затемнение меню.
        const visible = prop('visible');
        if (visible) {
          d.line(`${pad}<Show when={${this.renderExpr(visible)}}>`);
          open(`${pad}  <div class="${className}" aria-hidden="true"/>`);
          d.line(`${pad}</Show>`);
        } else {
          open(`${pad}<div class="${className}" aria-hidden="true"/>`);
        }
        return;
      }
      case 'ContentState': {
        const phase = prop('phase');
        const phaseValue = phase && phase.kind === 'literal' ? String(phase.value) : 'loading';
        const parts = [`phase="${phaseValue}"`];
        const message = prop('message');
        if (message) parts.push(`message={${this.renderExpr(message)}}`);
        const onRetry = prop('onRetry');
        if (onRetry && onRetry.kind === 'actionCall') {
          parts.push(`onRetry={() => ${this.renderExpr(onRetry)}}`);
        }
        open(`${pad}<ContentState ${parts.join(' ')}/>`);
        return;
      }
      case 'Focusable': {
        const focusId = prop('focusId') ? this.renderExpr(prop('focusId') as Expr) : '""';
        const onPress = prop('onPress');
        const press = onPress ? `onClick={() => ${this.renderExpr(onPress)}}` : '';
        open(`${pad}<button type="button" class="card" data-focus-id={${focusId}} ${press}>`);
        d.line(`${pad}  <div class="skeleton card-skeleton" aria-hidden="true"/>`);
        for (const child of node.children) this.renderJsx(d, child, indent + 2);
        d.line(`${pad}</button>`);
        return;
      }
      case 'Text': {
        const value = prop('value') ? this.renderExpr(prop('value') as Expr) : '""';
        const style = prop('style');
        let className = 'text';
        if (style && style.kind === 'tokenRef') {
          const name = style.path[style.path.length - 1];
          className = TYPE_CLASS[name] ?? 'text';
        }
        const maxLines = prop('maxLines');
        if (maxLines && maxLines.kind === 'literal' && typeof maxLines.value === 'number') {
          className = `${className} clamp-${maxLines.value}`;
        }
        className += this.alignClass(prop('align'));
        const styles: string[] = [];
        const padding = prop('padding');
        if (padding?.kind === 'tokenRef') styles.push(`padding: var(${this.tokenCss(padding)})`);
        open(`${pad}<span class="${className.trim()}"${this.styleAttr(styles)}>{${value}}</span>`);
        return;
      }
      case 'Image': {
        // Постер: скелетон до декодирования, появление за fadeMs (CONTRACT §2).
        // onLoad скрывает скелетон и включает fade; хост ждёт декодирования
        // первой строки для READY home (по data-focus-id/data-row-index).
        const asset = prop('asset') ? this.renderExpr(prop('asset') as Expr) : 'null';
        open(`${pad}<img class="card-img" src={p.actions.artworkUrl(${asset})} alt="" decoding="async"`);
        d.line(`${pad}  onLoad={(e) => { const img = e.currentTarget as HTMLElement; img.classList.add('loaded'); img.parentElement?.classList.add('img-loaded'); }}/>`);
        return;
      }
      case 'Button': {
        const label = prop('label') ? this.renderExpr(prop('label') as Expr) : '""';
        const onPress = prop('onPress');
        const press = onPress ? `onClick={() => ${this.renderExpr(onPress)}}` : '';
        open(`${pad}<button type="button" class="button" ${press}>${label}</button>`);
        return;
      }
      default: {
        open(`${pad}<!-- примитив ${node.primitive}: отображение не описано -->`);
        return;
      }
    }
  }

  private gapClass(expr: Expr | undefined): string {
    if (expr && expr.kind === 'tokenRef') {
      const name = expr.path[expr.path.length - 1];
      return `gap-${name}`;
    }
    return 'gap-x3';
  }

  // Размещение слота (задача 199e): классы из литерала align, отступы и
  // ширина — CSS-переменные токенов через inline style.
  private alignClass(expr: Expr | undefined): string {
    if (expr && expr.kind === 'literal' && typeof expr.value === 'string') {
      // Классы CSS — kebab-case (align-top-start), литерал диалекта — camelCase.
      const kebab = expr.value.replace(/[A-Z]/g, (c) => `-${c.toLowerCase()}`);
      return ` align-${kebab}`;
    }
    return '';
  }

  private tokenCss(expr: Expr): string {
    if (expr.kind === 'tokenRef') {
      const token = lookupToken(this.tokens, expr.path.slice(1));
      if (token) return token.css;
    }
    return '--space-x3';
  }

  // Миллисекунды токена движения (кроссфейд героя, fade картинки).
  private tokenMs(expr: Expr | undefined): number | null {
    if (expr?.kind === 'tokenRef') {
      const token = lookupToken(this.tokens, expr.path.slice(1));
      if (token?.kind === 'duration' && typeof token.ms === 'number') return token.ms;
    }
    return null;
  }

  private styleAttr(styles: string[]): string {
    if (styles.length === 0) return '';
    // Значения — строковые литералы (var(...)); разделитель — запятая
    // (синтаксис JS-объекта, не CSS).
    // Ключи в кавычках: CSS-имена с дефисом ('padding-left') не идентификаторы JS.
    const quoted = styles.map((s) => {
      const idx = s.indexOf(': ');
      return idx < 0 ? `'${s}': ''` : `'${s.slice(0, idx)}': '${s.slice(idx + 2)}'`;
    });
    return ` style={{ ${quoted.join(', ')} }}`;
  }

  private slotStyles(node: Extract<UiNode, { kind: 'element' }>): string[] {
    const styles: string[] = [];
    const width = node.props['width'];
    if (width?.kind === 'tokenRef') styles.push(`width: var(${this.tokenCss(width)})`);
    const start = node.props['paddingStart'];
    if (start?.kind === 'tokenRef') styles.push(`padding-left: var(${this.tokenCss(start)})`);
    const top = node.props['paddingTop'];
    if (top?.kind === 'tokenRef') styles.push(`padding-top: var(${this.tokenCss(top)})`);
    return styles;
  }

  private emitDomHelpers(d: Dom): void {
    d.line('/** Состояния загрузки/ошибки/пустоты (примитив ContentState; раздел 2 таблицы). */');
    d.line('function ContentState(props: { phase: string; message?: string; onRetry?: () => void }) {');
    d.line('  return (');
    d.line('    <div class="content-state" role="status">');
    d.line('      <span class="content-state-text">');
    d.line("        {props.message ?? (props.phase === 'error' ? 'Ошибка загрузки' : props.phase === 'empty' ? 'Ничего не найдено' : 'Загрузка…')}");
    d.line('      </span>');
    d.line('      <Show when={props.onRetry}>');
    d.line('        <button type="button" class="retry" onClick={props.onRetry}>Повторить</button>');
    d.line('      </Show>');
    d.line('    </div>');
    d.line('  );');
    d.line('}');
    d.blank();
    this.emitHeroBackdropHelper(d);
  }

  // Backdrop FULL-BLEED (CONTRACT §3): прижат к правому краю, 800×380 dp, за всем
  // экраном. Реальный кроссфейд (макет, CONTRACT §3.1): dwell после устойчивого
  // фона, альфа-смешение двух слоёв; скелетон-шимер, пока фон не показан.
  // Хелпер генерируется для примитива Backdrop — не ручное дерево и не спец-случай.
  private emitHeroBackdropHelper(d: Dom): void {
    d.line('/**');
    d.line(' * Backdrop FULL-BLEED (CONTRACT §3): прижат к правому краю, 800×380 dp.');
    d.line(' * Кроссфейд: dwell после устойчивого фона, альфа-смешение двух слоёв.');
    d.line(' */');
    d.line('function HeroBackdrop(props: { url: () => string; dwellMs: number; crossfadeMs: number; fadeMs: number }) {');
    d.line('  const [current, setCurrent] = createSignal<string>(\'\');');
    d.line('  const [incoming, setIncoming] = createSignal<string>(\'\');');
    d.line('  const [fading, setFading] = createSignal(false);');
    d.line('  let dwellTimer: number | undefined;');
    d.line('  let swapTimer: number | undefined;');
    d.line('  createEffect(() => props.url(), () => {');
    d.line('    const url = props.url();');
    d.line('    window.clearTimeout(dwellTimer);');
    d.line('    window.clearTimeout(swapTimer);');
    d.line('    if (!url) { setCurrent(\'\'); setIncoming(\'\'); setFading(false); return; }');
    d.line('    if (current() === \'\') { setCurrent(url); return; }');
    d.line('    if (current() === url) return;');
    d.line('    dwellTimer = window.setTimeout(() => {');
    d.line('      setIncoming(url);');
    d.line('      setFading(true);');
    d.line('      swapTimer = window.setTimeout(() => {');
    d.line('        setCurrent(url);');
    d.line('        setIncoming(\'\');');
    d.line('        setFading(false);');
    d.line('      }, props.crossfadeMs + 60);');
    d.line('    }, props.dwellMs);');
    d.line('  });');
    d.line('  onCleanup(() => { window.clearTimeout(dwellTimer); window.clearTimeout(swapTimer); });');
    d.line('  return (');
    d.line('    <div class={fading() ? \'backdrop hero-fade-b\' : \'backdrop\'}>');
    d.line('      <Show when={current() === \'\'}>');
    d.line('        <div class="skeleton hero-skeleton" aria-hidden="true"/>');
    d.line('      </Show>');
    d.line('      <Show when={current()}>');
    d.line('        <img class="hero-layer a" src={current()} alt="" decoding="async"/>');
    d.line('      </Show>');
    d.line('      <Show when={incoming()}>');
    d.line('        <img class="hero-layer b" src={incoming()} alt="" decoding="async"/>');
    d.line('      </Show>');
    d.line('    </div>');
    d.line('  );');
    d.line('}');
  }

  // --- Expressions ---

  private renderExpr(expr: Expr): string {
    switch (expr.kind) {
      case 'literal': {
        if (typeof expr.value === 'string') return `'${expr.value.replace(/'/g, "\\'")}'`;
        return String(expr.value);
      }
      case 'ref': {
        // Слоты For в Solid 2 получают значения наравне (не аксессоры).
        return expr.name;
      }
      case 'field': {
        // Не-порт параметры компонента — сигналы: p.section → p.section().
        if (expr.target.kind === 'ref' && expr.target.name === 'p' && this.isSignalParam(expr.field)) {
          // Ready-контент: реактивный readySnap()! (обновляется при смене фокуса,
          // сужен до готового варианта). Вне ready-контента — const snapshot
          // (императивные проверки вариантов сужают юнион для TS).
          if (expr.field === 'snapshot') {
            if (this.inReadyContent) return 'readySnap()!';
            if (this.snapshotLocal) return this.snapshotLocal;
          }
          return `p.${expr.field}()`;
        }
        const base = this.renderExpr(expr.target);
        return base ? `${base}.${expr.field}` : expr.field;
      }
      case 'length': {
        const base = this.renderExpr(expr.target);
        return base ? `${base}.length` : '0';
      }
      case 'compare': {
        return `${this.renderExpr(expr.left)} ${expr.op} ${expr.right !== undefined ? this.renderExpr(expr.right) : ''}`;
      }
      case 'boolOp': {
        return `${this.renderExpr(expr.left)} ${expr.op} ${this.renderExpr(expr.right)}`;
      }
      case 'coalesce': {
        return `${this.renderExpr(expr.left)} ?? ${this.renderExpr(expr.right)}`;
      }
      case 'select': {
        return `${this.renderExpr(expr.cond)} ? ${this.renderExpr(expr.whenTrue)} : ${this.renderExpr(expr.otherwise)}`;
      }
      case 'not': {
        return `!${this.renderExpr(expr.target)}`;
      }
      case 'stateRead': {
        return `${expr.name}()`;
      }
      case 'tokenRef': {
        return `'${expr.path.join('.')}'`;
      }
      case 'actionRef': {
        return `p.${expr.action}`;
      }
      case 'actionCall': {
        const args = expr.args.map((a) => this.renderExpr(a)).join(', ');
        return `p.actions.${expr.action}(${args})`;
      }
    }
  }

  // --- HomePort.generated.ts ---

  private emitPortTypes(): string {
    const lines: string[] = [];
    lines.push('// Сгенерировано tools/tsx-ui-compiler. Не редактировать.');
    lines.push('export interface ArtworkRef { readonly key: string }');
    for (const rec of Object.values(this.schema.records)) {
      lines.push(`export interface ${rec.id} {`);
      for (const [field, raw] of Object.entries(rec.fields)) {
        lines.push(`  readonly ${field}: ${tsFieldType(raw)};`);
      }
      lines.push('}');
    }
    const bySnapshot = new Map<string, string[]>();
    for (const v of Object.values(this.schema.variants)) {
      const list = bySnapshot.get(v.snapshot) ?? [];
      list.push(v.name);
      bySnapshot.set(v.snapshot, list);
    }
    for (const [snapshot, names] of bySnapshot) {
      lines.push(`export type ${snapshot} =`);
      for (const name of names) {
        const variant = Object.values(this.schema.variants).find((v) => v.snapshot === snapshot && v.name === name);
        const fields = Object.entries(variant?.fields ?? {})
          .map(([field, raw]) => `readonly ${field}: ${tsFieldType(raw)}`)
          .join('; ');
        lines.push(`  | { readonly kind: '${name}'${fields ? `; ${fields}` : ''} }`);
      }
      lines.push(';');
    }
    for (const [enumName, values] of Object.entries(this.schema.enums)) {
      lines.push(`export type ${enumName} =`);
      for (const v of values) lines.push(`  | '${v}'`);
      lines.push(';');
    }
    const portFields = this.schema.port.actions
      .map((a) => {
        const args = Object.entries(a.args)
          .map(([name, raw]) => `${name}: ${tsFieldType(raw)}`)
          .join(', ');
        return `  readonly ${a.name}: (${args}) => void;`;
      })
      .join('\n');
    lines.push(`export interface ${this.schema.port.portType} {`);
    lines.push('  readonly artworkUrl: (ref: ArtworkRef | null) => string;');
    lines.push(portFields);
    lines.push('}');
    return `${lines.join('\n')}\n`;
  }

  // --- tokens.generated.css ---

  private emitCss(): string {
    const lines: string[] = [];
    lines.push('/* Сгенерировано tools/tsx-ui-compiler. Не редактировать. */');
    lines.push('/* Значения: CONTRACT §3 и макет home.html (правило ДС 18 §2: px макета / 2 = dp). */');
    lines.push(':root {');
    lines.push('  --bg: #0A0A0F;');
    for (const byName of Object.values(this.tokens.tokens)) {
      for (const token of Object.values(byName)) {
        if (token.kind === 'length' && typeof token.dp === 'number') {
          lines.push(`  ${token.css}: ${token.dp}px;`);
        } else if (token.kind === 'duration' && typeof token.ms === 'number') {
          lines.push(`  ${token.css}: ${token.ms}ms;`);
        }
      }
    }
    lines.push('  --card-focus-scale: 1.1;');
    // Тень фокуса макета 0 16px 48px rgba(0,0,0,.6) → в dp 0 8px 24px (ДС 18 §2).
    lines.push('  --card-focus-shadow: 0 8px 24px rgba(0,0,0,0.6);');
    lines.push('  --focus-ring-color: #FFFFFF;');
    lines.push('}');
    lines.push('* { box-sizing: border-box; }');
    lines.push('html, body { height: 100%; margin: 0; }');
    lines.push('body { background: var(--bg); color: #F4F3F8; font-family: Inter, system-ui, sans-serif; }');
    // Корень сгенерированного дерева — <main data-zone="home">; оболочка (#root/.app)
    // даёт высоту (как в веб-прототипе: без неё цепочка процентов схлопывается).
    lines.push('#root, .app { height: 100%; }');
    lines.push('body { overflow: hidden; }');
    lines.push('[data-zone="home"] { position: relative; width: 100%; height: 100%; overflow: hidden; }');
    // Слои зоны (паритет с веб-прототипом): backdrop 0, скримы героя 1, герой-текст
    // и ряды 2, затемнение меню/виньетка рельса 4, рельс 5. Явные z-index в
    // сгенерированном CSS — не зависим от рукописного styles.css (он грузится
    // раньше и его z-index скримов иначе ложился бы поверх героя-текста).
    lines.push('[data-zone="home"] > .backdrop { z-index: 0; }');
    lines.push('[data-zone="home"] > .hero-scrim-h { z-index: 1; }');
    lines.push('[data-zone="home"] > .hero-scrim-v { z-index: 1; }');
    lines.push('[data-zone="home"] > .column { z-index: 2; }');
    lines.push('[data-zone="home"] > .rows-viewport { z-index: 2; }');
    lines.push('[data-zone="home"] > .scrim-menu { z-index: 4; }');
    lines.push('[data-zone="home"] > .rail-scrim { z-index: 4; }');
    lines.push('[data-zone="home"] > .rail { z-index: 5; }');
    lines.push('/* Backdrop FULL-BLEED: прижат к правому краю, за всем экраном (CONTRACT §3). */');
    lines.push('.backdrop { position: absolute; top: 0; right: 0; width: 800px; height: 380px; overflow: hidden; }');
    // Кроссфейд героя (CONTRACT §3.1): альфа-смешение двух слоёв; скримы сверху.
    // Слой b плавно проявляется за --motion-hero-fade; классы управляет хелпер.
    lines.push('.hero-layer { position: absolute; inset: 0; width: 100%; height: 100%; object-fit: cover; opacity: 1; }');
    lines.push('.hero-layer.b { opacity: 0; transition: opacity var(--motion-hero-fade) cubic-bezier(0.2, 0, 0, 1); }');
    lines.push('.backdrop.hero-fade-b .hero-layer.b { opacity: 1; transition: opacity var(--motion-hero-fade) cubic-bezier(0.2, 0, 0, 1); }');
    lines.push('.backdrop.hero-no-anim .hero-layer { transition: none !important; }');
    // Левый горизонтальный скрим (макет: 90deg 0px/760px/1180px/1600px → в dp 0/380/590/800).
    lines.push('.hero-scrim-h { position: absolute; top: 0; left: 0; width: 800px; height: 100%;');
    lines.push('  background: linear-gradient(90deg, #0A0A0F 0px, rgba(10,10,15,0.92) 380px, rgba(10,10,15,0.60) 590px, rgba(10,10,15,0) 800px);');
    lines.push('  pointer-events: none; }');
    // Нижний вертикальный скрим (макет: 180deg 380px/760px → в dp 190/380).
    lines.push('.hero-scrim-v { position: absolute; inset: 0;');
    lines.push('  background: linear-gradient(180deg, rgba(10,10,15,0) 190px, #0A0A0F 380px);');
    lines.push('  pointer-events: none; }');
    // Типографика — из полей токенов (макет), не литералы (задача 199e).
    // Line-height — геометрия строк макета (паритет с Compose-референсом).
    for (const [name, token] of Object.entries(this.tokens.tokens['type'] ?? {})) {
      const cls = TYPE_CLASS[name] ?? 'text';
      const rules: string[] = [];
      // Ключи токенов/таблиц — имена поля ('heroTitle'), не CSS-класс ('hero-title').
      if (typeof token.fontSize === 'number') rules.push(`font-size: ${token.fontSize}px`);
      if (TYPE_LINE_HEIGHT[name]) rules.push(`line-height: ${TYPE_LINE_HEIGHT[name]}px`);
      if (token.fontWeight === 'bold') rules.push('font-weight: 700');
      if (token.cssColor) rules.push(`color: ${token.cssColor}`);
      if (token.textAlign === 'center') rules.push('text-align: center');
      // Compose-референс рисует текст без letter-spacing; веб-прототип — с -0.01em.
      // Нейтрализуем унаследованное правило веб-CSS для паритета с референсом.
      if (name === 'heroTitle') rules.push('letter-spacing: normal');
      // styles.css грузится раньше и ставит .row-title/.row-cards в position:absolute
      // (свой абсолютный лэйаут веб-прототипа). Сгенерированное дерево — flex-поток;
      // сбрасываем position, иначе ряды схлопываются и карточки накладываются.
      if (name === 'rowTitle') rules.push('position: static');
      if (rules.length > 0) lines.push(`.${cls} { ${rules.join('; ')} }`);
    }
    // Размещение слотов в корневом контейнере (задача 199e).
    lines.push('.align-top-start { position: absolute; top: 0; left: 0; }');
    lines.push('.align-top-center { position: absolute; top: 0; left: 50%; transform: translateX(-50%); }');
    lines.push('.align-top-end { position: absolute; top: 0; right: 0; }');
    lines.push('.align-center-start { position: absolute; top: 50%; left: 0; transform: translateY(-50%); }');
    lines.push('.align-center { position: absolute; top: 50%; left: 50%; transform: translate(-50%, -50%); }');
    lines.push('.align-center-end { position: absolute; top: 50%; right: 0; transform: translateY(-50%); }');
    lines.push('.align-bottom-start { position: absolute; bottom: 0; left: 0; }');
    lines.push('.align-bottom-center { position: absolute; bottom: 0; left: 0; right: 0; text-align: center; }');
    lines.push('.align-bottom-end { position: absolute; bottom: 0; right: 0; }');
    // Вьюпорт рядов: top — из токена (инлайн), отступы/зазор — инлайн из токенов.
    // overflow-x скрыт (горизонтальная прокрутка — в row-cards); скроллбар скрыт.
    lines.push('.rows-viewport { position: absolute; left: 0; right: 0; bottom: 0; overflow-y: auto; overflow-x: hidden; scrollbar-width: none; }');
    lines.push('.rows-viewport::-webkit-scrollbar { display: none; }');
    lines.push('.column { display: flex; flex-direction: column; }');
    lines.push('.gap-x2 { gap: var(--space-x2); }');
    lines.push('.gap-x3 { gap: var(--space-x3); }');
    lines.push('.gap-x4 { gap: var(--space-x4); }');
    lines.push('.row { display: flex; flex-direction: row; }');
    // Ряд карточек: горизонтальная прокрутка фокуса в видимую зону (хост:
    // scrollIntoView по data-focus-id); скроллбар скрыт (как Compose LazyRow).
    // Padding ±16 dp с отрицательным margin: геометрия карточки не смещается,
    // а масштабированная карточка с кольцом фокуса не обрезается сверху/снизу
    // (Compose LazyRow не режет вертикаль — паритет с референсом).
    // position: relative + left/top: 0 — сброс абсолютного лэйаута веб-CSS:
    // styles.css ставит .row-cards в position:absolute с left:112px/top:36px; без
    // сброса эти смещения ложятся на relative-контейнер и сдвигают ряды.
    lines.push('.row-cards { position: relative; left: 0; top: 0; display: flex; flex-direction: row; overflow-x: auto; overflow-y: hidden;');
    lines.push('  height: 257px; padding-top: 16px; padding-bottom: 16px; margin-top: -16px; margin-bottom: -16px; scrollbar-width: none; }');
    lines.push('.row-cards::-webkit-scrollbar { display: none; }');
    lines.push('/* Карточка: фокус — масштаб 1.1, кольцо 3 dp, тень (CONTRACT §3). */');
    // outline: none — браузерный контур фокуса <button> (жёлтый в WebView) иначе
    // дублирует кольцо макета; кольцо рисуется box-shadow .card.focused (CONTRACT §3).
    lines.push('.card { position: relative; flex: 0 0 auto; width: var(--image-poster); height: 225px;');
    lines.push('  border-radius: 8px; overflow: hidden; background: #1A1A23; border: none; padding: 0; outline: none;');
    lines.push('  transition: transform var(--motion-fast); }');
    // Фокус — реальный DOM-фокус + класс .focused (хост): кольцо 3 dp и тень макета.
    lines.push('.card.focused {');
    lines.push('  transform: scale(var(--card-focus-scale));');
    lines.push('  box-shadow: 0 0 0 3px var(--focus-ring-color), var(--card-focus-shadow);');
    lines.push('  z-index: 2;');
    lines.push('}');
    lines.push('.card-img { width: 100%; height: 100%; object-fit: cover; opacity: 0; transition: opacity var(--motion-fast); }');
    lines.push('.card-img.loaded { opacity: 1; }');
    lines.push('.card.img-loaded .card-skeleton { display: none; }');
    lines.push('.skeleton { position: absolute; inset: 0; background: linear-gradient(90deg, #1A1A23 25%, #2F2F3B 50%, #1A1A23 75%);');
    lines.push('  background-size: 200% 100%; animation: shimmer 1.3s linear infinite; }');
    lines.push('@keyframes shimmer { from { background-position: 200% 0; } to { background-position: -200% 0; } }');
    lines.push('.card-caption-scrim { position: absolute; left: 0; right: 0; bottom: 0; height: 55%;');
    lines.push('  background: linear-gradient(180deg, #0A0A0F00 0%, #0A0A0FE6 100%); pointer-events: none; }');
    lines.push('.rail { position: absolute; top: 0; left: 0; bottom: 0; width: 80px; display: flex;');
    lines.push('  flex-direction: column; align-items: center; gap: var(--space-x2); padding-top: 28px; }');
    // Рельс: иконки TextPrimary (как Compose-референс); кольцо/заливка — только на
    // реальном фокусе (хост), при закрытом меню кольцо не рисуется (макет).
    lines.push('.rail-item { width: 40px; height: 40px; border-radius: 50%; border: none; background: transparent;');
    lines.push('  color: #F4F3F8; cursor: pointer; display: flex; align-items: center; justify-content: center; }');
    lines.push('.rail-item svg { stroke: #F4F3F8; }');
    lines.push('.rail-item.focused { background: #2B2645; box-shadow: 0 0 0 3px var(--focus-ring-color); }');
    // Виньетка рельса (макет: 90deg D9 0px, 8C 110px, 00 260px → в dp 0/55/130).
    lines.push('.rail-scrim { position: absolute; top: 0; left: 0; bottom: 0; width: 130px;');
    lines.push('  background: linear-gradient(90deg, rgba(10,10,15,0.85) 0px, rgba(10,10,15,0.55) 55px, rgba(10,10,15,0) 130px);');
    lines.push('  pointer-events: none; }');
    // Затемнение при раскрытом меню (макет: 90deg F2 400px, B3 640px, 66 1000px, 40 100%
    // → в dp 0/200/320/500/960).
    lines.push('.scrim-menu { position: absolute; inset: 0; pointer-events: none;');
    lines.push('  background: linear-gradient(90deg, #0A0A0F 0px, rgba(10,10,15,0.95) 200px, rgba(10,10,15,0.70) 320px, rgba(10,10,15,0.40) 500px, rgba(10,10,15,0.25) 100%); }');
    lines.push('.content-state { position: absolute; inset: 0; display: flex; align-items: center;');
    lines.push('  justify-content: center; flex-direction: column; }');
    lines.push('.content-state-text { color: #B9B7C6; font-size: 16px; }');
    lines.push('.clamp-1, .clamp-2, .clamp-3 { display: -webkit-box; -webkit-box-orient: vertical; overflow: hidden; }');
    lines.push('.clamp-1 { -webkit-line-clamp: 1; }');
    lines.push('.clamp-2 { -webkit-line-clamp: 2; }');
    lines.push('.clamp-3 { -webkit-line-clamp: 3; }');
    lines.push('.retry { margin-top: 12px; background: #2B2645; color: #F4F3F8; border: none;');
    lines.push('  border-radius: 8px; padding: 10px 20px; cursor: pointer; }');
    return `${lines.join('\n')}\n`;
  }
}

export async function emitDom(module: Module, schema: Schema, tokens: Tokens, entryText: string, mapRoot: string): Promise<DomEmitResult> {
  return new EmitDom(schema, tokens).emit(module, entryText, mapRoot);
}