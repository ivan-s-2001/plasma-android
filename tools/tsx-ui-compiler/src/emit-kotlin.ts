// Генератор Kotlin (разделы 5.3 и 6 исследования): прямой Jetpack Compose без
// JS-движка. Статические таблицы переводят примитивы и токены в символы
// прототипа (ProtoSpace/ProtoSize/ProtoMotion/ProtoScrim/ProtoColors).
// Перед отображаемыми инструкциями ставятся маркеры `/*px:<id>*/` (раздел 5.4).

import type { Component, Expr, Module, UiNode } from './ir.ts';
import type { Schema, Tokens } from './schema.ts';
import { kotlinFieldType, lookupToken } from './schema.ts';
import { buildKotlinMap, markerLine, type KotlinMap, type MapEntry } from './format-map.ts';

export interface EmitResult {
  files: Record<string, string>;
  map: KotlinMap;
}

class Kotlin {
  readonly lines: string[] = [];
  readonly entries: MapEntry[] = [];
  private nextId = 0;

  line(text: string): void {
    this.lines.push(text);
  }

  blank(): void {
    this.lines.push('');
  }

  marked(span: { file: string; start: number; end: number }, text: string): void {
    this.lines.push(markerLine(this.nextId));
    this.entries.push({ id: this.nextId, span });
    this.nextId++;
    this.lines.push(text);
  }

  text(): string {
    return `${this.lines.join('\n')}\n`;
  }
}

function quote(value: string): string {
  return `"${value.replace(/\\/g, '\\\\').replace(/"/g, '\\"')}"`;
}

function capitalize(name: string): string {
  return name.charAt(0).toUpperCase() + name.slice(1);
}

class EmitKotlin {
  private readonly schema: Schema;
  private readonly tokens: Tokens;
  private component: Component | null = null;

  constructor(schema: Schema, tokens: Tokens) {
    this.schema = schema;
    this.tokens = tokens;
  }

  emit(module: Module, mapRoot: string): EmitResult {
    const screen = module.components[0];
    this.component = screen;
    const home = new Kotlin();
    this.emitHome(home, screen);
    const port = new Kotlin();
    this.emitPort(port);
    const map = buildKotlinMap(home.text(), home.entries, module.entry, mapRoot);
    return {
      files: {
        'Home.generated.kt': home.text(),
        'HomePort.generated.kt': port.text(),
        'Home.generated.kt.map.json': `${JSON.stringify(map, null, 2)}\n`,
      },
      map,
    };
  }

  // --- Home.generated.kt ---

  private emitHome(k: Kotlin, component: Component): void {
    k.line('// Сгенерировано tools/tsx-ui-compiler. Не редактировать.');
    k.line('// Tree: Home.tsx (раздел 8.1 исследования); эффекты — CONTRACT §3, макет home.html.');
    k.line('package app.plasmatv.proto.compose');
    k.blank();
    for (const imp of [
      'import androidx.compose.animation.core.animateFloatAsState',
      'import androidx.compose.animation.core.tween',
      'import androidx.compose.foundation.background',
      'import androidx.compose.foundation.border',
      'import androidx.compose.foundation.focusable',
      'import androidx.compose.foundation.layout.Arrangement',
      'import androidx.compose.foundation.layout.Box',
      'import androidx.compose.foundation.layout.BoxScope',
      'import androidx.compose.foundation.layout.Column',
      'import androidx.compose.foundation.layout.PaddingValues',
      'import androidx.compose.foundation.layout.Row',
      'import androidx.compose.foundation.layout.Spacer',
      'import androidx.compose.foundation.layout.fillMaxHeight',
      'import androidx.compose.foundation.layout.fillMaxSize',
      'import androidx.compose.foundation.layout.fillMaxWidth',
      'import androidx.compose.foundation.layout.height',
      'import androidx.compose.foundation.layout.padding',
      'import androidx.compose.foundation.layout.size',
      'import androidx.compose.foundation.layout.width',
      'import androidx.compose.foundation.lazy.LazyColumn',
      'import androidx.compose.foundation.lazy.LazyRow',
      'import androidx.compose.foundation.lazy.items',
      'import androidx.compose.foundation.lazy.rememberLazyListState',
      'import androidx.compose.foundation.shape.CircleShape',
      'import androidx.compose.foundation.shape.RoundedCornerShape',
      'import androidx.compose.material3.Button',
      'import androidx.compose.material3.Icon',
      'import androidx.compose.runtime.Composable',
      'import androidx.compose.runtime.LaunchedEffect',
      'import androidx.compose.runtime.getValue',
      'import androidx.compose.runtime.mutableStateOf',
      'import androidx.compose.runtime.remember',
      'import androidx.compose.runtime.rememberCoroutineScope',
      'import androidx.compose.runtime.setValue',
      'import androidx.compose.runtime.withFrameNanos',
      'import androidx.compose.ui.Alignment',
      'import androidx.compose.ui.Modifier',
      'import androidx.compose.ui.draw.alpha',
      'import androidx.compose.ui.draw.clip',
      'import androidx.compose.ui.draw.shadow',
      'import androidx.compose.ui.focus.FocusRequester',
      'import androidx.compose.ui.focus.focusRequester',
      'import androidx.compose.ui.focus.onFocusChanged',
      'import androidx.compose.ui.graphics.Brush',
      'import androidx.compose.ui.graphics.Color',
      'import androidx.compose.ui.graphics.graphicsLayer',
      'import androidx.compose.ui.layout.ContentScale',
      'import androidx.compose.ui.res.painterResource',
      'import androidx.compose.ui.text.font.FontWeight',
      'import androidx.compose.ui.text.style.TextAlign',
      'import androidx.compose.ui.unit.dp',
      'import androidx.compose.ui.unit.sp',
      'import androidx.tv.material3.Text',
      'import app.plasmatv.proto.compose.components.ShimmerBox',
      'import coil3.compose.AsyncImage',
      'import kotlinx.coroutines.delay',
      'import kotlinx.coroutines.launch',
    ]) {
      k.line(imp);
    }
    k.blank();
    k.marked(component.span, `@Composable`);
    const params = component.params.map((p) => `${p.name}: ${p.type}`).join(', ');
    k.line(`fun ${component.name}Screen(${params}) {`);
    for (const local of component.locals) {
      k.marked(local.span, `    val ${local.name} = ${this.renderExpr(local.expr)}`);
    }
    this.emitBody(k, component);
    k.line('}');
    k.blank();
    this.emitHelpers(k);
  }

  // Tело компонента. K2 не сужает sealed-тип исключающими проверками с ранним
  // возвратом (`if (x is A) return; x.b` — ошибка), поэтому цепочка ранних
  // проверок снимка переводится в исчерпывающий `when`.
  private emitBody(k: Kotlin, component: Component): void {
    const body = component.body;
    const snapshotParam = component.params.find((p) => p.type === this.schema.port.snapshot);
    if (snapshotParam) {
      const branches: { node: Extract<UiNode, { kind: 'if' }>; variant: string }[] = [];
      let idx = 0;
      while (idx < body.length) {
        const node = body[idx];
        if (node.kind === 'if' && node.early) {
          const variant = this.snapshotVariantOf(node.test);
          if (variant) {
            branches.push({ node, variant });
            idx++;
            continue;
          }
        }
        break;
      }
      const final = idx < body.length ? body[idx] : null;
      if (branches.length > 0 && final && final.kind !== 'if' && final.kind !== 'empty' && body.length === idx + 1) {
        const covered = new Set(branches.map((b) => b.variant));
        const remaining = Object.keys(this.schema.variants)
          .filter((key) => key.split('.')[0] === this.schema.port.snapshot)
          .map((key) => capitalize(key.split('.')[1]))
          .filter((v) => !covered.has(v));
        if (remaining.length === 1) {
          k.line(`    when (${snapshotParam.name}) {`);
          for (const branch of branches) {
            k.marked(branch.node.span, `        is ${this.schema.port.snapshot}.${branch.variant} -> {`);
            this.renderNode(k, branch.node.whenTrue, 12);
            k.line('        }');
          }
          k.marked(final.span, `        is ${this.schema.port.snapshot}.${remaining[0]} -> {`);
          this.renderNode(k, final, 12);
          k.line('        }');
          k.line('    }');
          return;
        }
      }
    }
    for (const node of body) this.renderNode(k, node, 4);
  }

  private snapshotVariantOf(test: Expr): string | null {
    if (test.kind === 'compare' && test.op === '===') {
      const left = test.left;
      if (left.kind === 'field' && left.field === 'kind' &&
          this.rootRefName(left.target) === 'p' &&
          test.right.kind === 'literal' && typeof test.right.value === 'string') {
        const variant = this.findVariant(test.right.value);
        return variant ? capitalize(variant) : null;
      }
    }
    return null;
  }

  private renderNode(k: Kotlin, node: UiNode, indent: number): void {
    const pad = ' '.repeat(indent);
    switch (node.kind) {
      case 'if': {
        const test = this.renderTest(node.test);
        if (node.early && node.whenTrue.kind === 'empty') {
          k.marked(node.span, `${pad}if (${test}) return`);
          return;
        }
        k.marked(node.span, `${pad}if (${test}) {`);
        this.renderNode(k, node.whenTrue, indent + 4);
        if (node.early) {
          k.line(`${pad}    return`);
        }
        if (node.otherwise) {
          k.line(`${pad}} else {`);
          this.renderNode(k, node.otherwise, indent + 4);
        }
        k.line(`${pad}}`);
        return;
      }
      case 'empty': {
        k.marked(node.span, `${pad}return`);
        return;
      }
      case 'lazyList': {
        this.renderLazyList(k, node, indent);
        return;
      }
      case 'element': {
        this.renderElement(k, node, indent);
        return;
      }
    }
  }

  // Размещение и отступы слота в Box-родителе (задача 199e): значения — из
  // токенов, без литералов в дереве TSX.
  private slotModifiers(node: Extract<UiNode, { kind: 'element' }>): string {
    let mod = '';
    const align = node.props['align'];
    if (align?.kind === 'literal') {
      const kotlin = this.alignKotlin(String(align.value));
      if (kotlin) mod += `.align(Alignment.${kotlin})`;
    }
    const width = node.props['width'];
    if (width?.kind === 'tokenRef') mod += `.width(${this.tokenKotlin(width)})`;
    const pads: string[] = [];
    const start = node.props['paddingStart'];
    if (start?.kind === 'tokenRef') pads.push(`start = ${this.tokenKotlin(start)}`);
    const top = node.props['paddingTop'];
    if (top?.kind === 'tokenRef') pads.push(`top = ${this.tokenKotlin(top)}`);
    if (pads.length > 0) mod += `.padding(${pads.join(', ')})`;
    return mod;
  }

  private alignKotlin(value: string): string | null {
    const map: Record<string, string> = {
      topStart: 'TopStart', topCenter: 'TopCenter', topEnd: 'TopEnd',
      centerStart: 'CenterStart', center: 'Center', centerEnd: 'CenterEnd',
      bottomStart: 'BottomStart', bottomCenter: 'BottomCenter', bottomEnd: 'BottomEnd',
    };
    return map[value] ?? null;
  }

  private tokenKotlin(expr: Expr): string {
    if (expr.kind === 'tokenRef') {
      const token = lookupToken(this.tokens, expr.path.slice(1));
      if (token?.kind === 'length' && token.kotlin) return token.kotlin;
    }
    return 'ProtoSpace.x3';
  }

  private renderLazyList(k: Kotlin, node: Extract<UiNode, { kind: 'lazyList' }>, indent: number): void {
    const pad = ' '.repeat(indent);
    const prop = (name: string): Expr | undefined => node.props[name];
    if (node.axis === 'y') {
      // Отступы и зазор рядов — из пропсов (токены); умолчания — прежняя таблица.
      const top = prop('paddingTop') ? this.tokenKotlin(prop('paddingTop') as Expr) : 'ProtoSize.RowsTop';
      const start = prop('paddingStart') ? this.tokenKotlin(prop('paddingStart') as Expr) : 'ProtoSpace.ContentStart';
      const bottom = prop('paddingBottom') ? this.tokenKotlin(prop('paddingBottom') as Expr) : 'ProtoSpace.x8';
      const rowGap = prop('gap') ? this.tokenKotlin(prop('gap') as Expr) : 'ProtoSize.RowGap';
      // scrollTo — индекс строки фокуса: прокрутка в видимую зону до запроса
      // фокуса на карточке (иначе вне-экранная карточка не смонтирована).
      const scrollTo = prop('scrollTo');
      if (scrollTo) {
        const expr = this.renderExpr(scrollTo);
        k.line(`${pad}val listState = rememberLazyListState()`);
        k.line(`${pad}LaunchedEffect(${expr}) { listState.scrollToItem(${expr}) }`);
      }
      k.marked(node.span, `${pad}LazyColumn(`);
      if (scrollTo) k.line(`${pad}    state = listState,`);
      k.line(`${pad}    modifier = Modifier.padding(top = ${top}),`);
      k.line(`${pad}    contentPadding = PaddingValues(start = ${start}, bottom = ${bottom}),`);
      k.line(`${pad}    verticalArrangement = Arrangement.spacedBy(${rowGap}),`);
      k.line(`${pad}) {`);
      k.marked(node.span, `${pad}    items(${this.renderExpr(node.items)}, key = { it.${node.keyField} }) { ${node.binding} ->`);
      this.renderNode(k, node.body, indent + 8);
      k.line(`${pad}    }`);
      k.line(`${pad}}`);
      return;
    }
    const gap = prop('gap') ? this.tokenKotlin(prop('gap') as Expr) : 'ProtoSize.PosterGap';
    const end = prop('paddingEnd') ? this.tokenKotlin(prop('paddingEnd') as Expr) : 'ProtoSpace.x8';
    k.marked(node.span, `${pad}LazyRow(`);
    k.line(`${pad}    horizontalArrangement = Arrangement.spacedBy(${gap}),`);
    k.line(`${pad}    contentPadding = PaddingValues(end = ${end}),`);
    k.line(`${pad}) {`);
    k.marked(node.span, `${pad}    items(${this.renderExpr(node.items)}, key = { it.${node.keyField} }, contentType = { "poster" }) { ${node.binding} ->`);
    this.renderNode(k, node.body, indent + 8);
    k.line(`${pad}    }`);
    k.line(`${pad}}`);
  }

  private renderElement(k: Kotlin, node: Extract<UiNode, { kind: 'element' }>, indent: number): void {
    const pad = ' '.repeat(indent);
    const prop = (name: string): Expr | undefined => node.props[name];
    switch (node.primitive) {
      case 'Screen': {
        k.marked(node.span, `${pad}Box(Modifier.fillMaxSize()) {`);
        for (const child of node.children) this.renderNode(k, child, indent + 4);
        k.line(`${pad}}`);
        return;
      }
      case 'Column': {
        const gap = prop('gap') ? this.renderExpr(prop('gap') as Expr) : 'ProtoSpace.x3';
        const mod = this.slotModifiers(node);
        k.marked(node.span, `${pad}Column(${mod ? `modifier = Modifier${mod}, ` : ''}verticalArrangement = Arrangement.spacedBy(${gap})) {`);
        for (const child of node.children) this.renderNode(k, child, indent + 4);
        k.line(`${pad}}`);
        return;
      }
      case 'Row': {
        const gap = prop('gap') ? this.renderExpr(prop('gap') as Expr) : 'ProtoSpace.x3';
        k.marked(node.span, `${pad}Row(horizontalArrangement = Arrangement.spacedBy(${gap})) {`);
        for (const child of node.children) this.renderNode(k, child, indent + 4);
        k.line(`${pad}}`);
        return;
      }
      case 'NavRail': {
        const selected = prop('selected') ? this.renderExpr(prop('selected') as Expr) : 'SectionUi.HOME';
        k.marked(node.span, `${pad}NavRail(selected = ${selected}, actions = actions)`);
        return;
      }
      case 'Backdrop': {
        const asset = prop('asset') ? this.renderExpr(prop('asset') as Expr) : 'null';
        const fade = prop('fade');
        const fadeMs = fade ? this.tokenMs(fade) : 'ProtoMotion.ImageFadeMs';
        const dwell = prop('dwell');
        const dwellMs = dwell ? this.tokenMs(dwell) : 'ProtoMotion.HeroDwellMs';
        const crossfade = prop('crossfade');
        const crossfadeMs = crossfade ? this.tokenMs(crossfade) : 'ProtoMotion.HeroFadeMs';
        k.marked(node.span, `${pad}HeroBackdrop(asset = ${asset}, actions = actions, fadeMs = ${fadeMs}, dwellMs = ${dwellMs}, crossfadeMs = ${crossfadeMs})`);
        return;
      }
      case 'Scrim': {
        const preset = prop('preset');
        const value = preset && preset.kind === 'literal' ? String(preset.value) : 'heroLeft';
        const helper = {
          heroLeft: 'ScrimHeroLeft()',
          heroBottom: 'ScrimHeroBottom()',
          rail: 'ScrimRail()',
          menu: 'ScrimMenu()',
          cardCaption: 'ScrimCardCaption()',
        }[value] ?? 'ScrimHeroLeft()';
        // visible — булево выражение (макет: виньетка рельса или затемнение меню).
        const visible = prop('visible');
        if (visible) {
          k.marked(node.span, `${pad}if (${this.renderExpr(visible)}) {`);
          k.line(`${pad}    ${helper}`);
          k.line(`${pad}}`);
        } else {
          k.marked(node.span, `${pad}${helper}`);
        }
        return;
      }
      case 'ContentState': {
        const phase = prop('phase');
        const phaseValue = phase && phase.kind === 'literal' ? String(phase.value) : 'loading';
        const text = { loading: 'Загрузка…', error: 'Ошибка загрузки', empty: 'Ничего не найдено' }[phaseValue] ?? 'Загрузка…';
        const message = prop('message');
        const onRetry = prop('onRetry');
        const parts = [`text = ${quote(text)}`];
        if (message) parts.push(`message = ${this.renderExpr(message)}`);
        if (onRetry && onRetry.kind === 'actionCall') {
          parts.push(`onRetry = { ${this.renderExpr(onRetry)} }`);
        }
        k.marked(node.span, `${pad}ContentStateBox(${parts.join(', ')})`);
        return;
      }
      case 'Focusable': {
        const focusId = prop('focusId') ? this.renderExpr(prop('focusId') as Expr) : '""';
        const onPress = prop('onPress');
        const press = onPress ? `{ ${this.renderExpr(onPress)} }` : '{}';
        k.marked(node.span, `${pad}FocusableBox(focusId = ${focusId}, onPress = ${press}) {`);
        for (const child of node.children) this.renderNode(k, child, indent + 4);
        k.line(`${pad}}`);
        return;
      }
      case 'Text': {
        const value = prop('value') ? this.renderExpr(prop('value') as Expr) : '""';
        // Типографика — явные поля токена (макет), не MaterialTheme (задача 199e).
        const style = prop('style');
        const token = style?.kind === 'tokenRef' ? lookupToken(this.tokens, style.path.slice(1)) : null;
        const parts: string[] = [];
        if (token?.color) parts.push(`color = ${token.color}`);
        if (typeof token?.fontSize === 'number') parts.push(`fontSize = ${token.fontSize}.sp`);
        if (token?.fontWeight === 'bold') parts.push('fontWeight = FontWeight.Bold');
        const maxLines = prop('maxLines');
        if (maxLines && maxLines.kind === 'literal') parts.push(`maxLines = ${maxLines.value}`);
        // Размещение и отступ слота в Box-родителе (подпись карточки).
        let mod = '';
        const align = prop('align');
        if (align?.kind === 'literal') {
          const kotlin = this.alignKotlin(String(align.value));
          if (kotlin) mod += `.align(Alignment.${kotlin})`;
        }
        const padding = prop('padding');
        if (padding?.kind === 'tokenRef') mod += `.padding(${this.tokenKotlin(padding)})`;
        const extra = mod ? `, modifier = Modifier${mod}` : '';
        const tail = parts.length > 0 ? `, ${parts.join(', ')}` : '';
        k.marked(node.span, `${pad}Text(${value}${extra}${tail})`);
        return;
      }
      case 'Image': {
        const asset = prop('asset') ? this.renderExpr(prop('asset') as Expr) : 'null';
        const fade = prop('fade');
        const fadeMs = fade ? this.tokenMs(fade) : 'ProtoMotion.ImageFadeMs';
        k.marked(node.span, `${pad}PosterImage(asset = ${asset}, actions = actions, fadeMs = ${fadeMs})`);
        return;
      }
      case 'Button': {
        const label = prop('label') ? this.renderExpr(prop('label') as Expr) : '""';
        const onPress = prop('onPress');
        const press = onPress ? `{ ${this.renderExpr(onPress)} }` : '{}';
        k.marked(node.span, `${pad}Button(onClick = ${press}) { Text(${label}) }`);
        return;
      }
      default: {
        k.marked(node.span, `${pad}// примитив ${node.primitive}: отображение не описано`);
      }
    }
  }

  private tokenMs(expr: Expr): string {
    if (expr.kind === 'tokenRef') {
      // IR-путь: ['tokens', категория, имя] — каталог два уровня.
      const token = lookupToken(this.tokens, expr.path.slice(1));
      if (token?.kind === 'duration' && typeof token.ms === 'number') return String(token.ms);
    }
    return 'ProtoMotion.ImageFadeMs';
  }

  // --- Expressions ---

  private rootRefName(expr: Expr): string | null {
    let current = expr;
    while (current.kind === 'field') current = current.target;
    return current.kind === 'ref' ? current.name : null;
  }

  private renderTest(test: Expr): string {
    // Проверка варианта снимка: p.snapshot.kind === 'loading' → snapshot is HomeUi.Loading.
    if (test.kind === 'compare' && test.op === '===') {
      const left = test.left;
      if (left.kind === 'field' && left.field === 'kind' &&
          this.rootRefName(left.target) === 'p' &&
          test.right.kind === 'literal' && typeof test.right.value === 'string') {
        const variant = this.findVariant(test.right.value);
        if (variant) {
          const paramName = this.component?.params.find((p) => p.type === this.schema.port.snapshot)?.name ?? 'snapshot';
          return `${paramName} is ${this.schema.port.snapshot}.${capitalize(variant)}`;
        }
      }
    }
    return this.renderExpr(test);
  }

  private findVariant(value: string): string | null {
    for (const key of Object.keys(this.schema.variants)) {
      const [snapshot, name] = key.split('.');
      if (snapshot === this.schema.port.snapshot && name === value) return name;
    }
    return null;
  }

  private renderExpr(expr: Expr): string {
    switch (expr.kind) {
      case 'literal': {
        if (typeof expr.value === 'string') return quote(expr.value);
        return String(expr.value);
      }
      case 'ref': {
        return expr.name === 'p' ? '' : expr.name;
      }
      case 'field': {
        const base = this.renderExpr(expr.target);
        return base ? `${base}.${expr.field}` : expr.field;
      }
      case 'length': {
        const base = this.renderExpr(expr.target);
        return base ? `${base}.size` : '0';
      }
      case 'compare': {
        // length === 0 → isEmpty() (разрешённое типизированное свойство, раздел 6).
        if (expr.left.kind === 'length' && expr.right.kind === 'literal' && expr.right.value === 0) {
          const base = this.renderExpr(expr.left.target);
          return base ? `${base}.isEmpty()` : 'true';
        }
        const op = expr.op === '===' ? '==' : '!=';
        return `${this.renderExpr(expr.left)} ${op} ${this.renderExpr(expr.right)}`;
      }
      case 'boolOp': {
        return `${this.renderExpr(expr.left)} ${expr.op} ${this.renderExpr(expr.right)}`;
      }
      case 'coalesce': {
        return `${this.renderExpr(expr.left)} ?: ${this.renderExpr(expr.right)}`;
      }
      case 'select': {
        return `${this.renderExpr(expr.cond)} ? ${this.renderExpr(expr.whenTrue)} : ${this.renderExpr(expr.otherwise)}`;
      }
      case 'not': {
        return `!${this.renderExpr(expr.target)}`;
      }
      case 'stateRead': {
        return expr.name;
      }
      case 'tokenRef': {
        // IR-путь: ['tokens', категория, имя]; каталог — два уровня.
        const token = lookupToken(this.tokens, expr.path.slice(1));
        return token?.kotlin ?? 'ProtoSpace.x3';
      }
      case 'actionRef': {
        const paramName = this.component?.params.find((p) => p.type.endsWith('Port'))?.name ?? 'actions';
        return `${paramName}.${expr.action}`;
      }
      case 'actionCall': {
        const paramName = this.component?.params.find((p) => p.type.endsWith('Port'))?.name ?? 'actions';
        const args = expr.args.map((a) => this.renderExpr(a)).join(', ');
        return `${paramName}.${expr.action}(${args})`;
      }
    }
  }

  // --- Статические хелперы (синтетические, без маркеров) ---

  private emitHelpers(k: Kotlin): void {
    k.line('/** Состояния загрузки/ошибки/пустоты (примитив ContentState, раздел 2 таблицы). */');
    k.line('@Composable');
    k.line('private fun ContentStateBox(text: String, message: String? = null, onRetry: (() -> Unit)? = null) {');
    k.line('    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {');
    k.line('        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(ProtoSpace.x3)) {');
    k.line('            Text(message ?: text, color = ProtoColors.TextSecondary, fontSize = 16.sp);');
    k.line('            if (onRetry != null) {');
    k.line('                Button(onClick = onRetry) { Text("Повторить", color = ProtoColors.TextPrimary) }');
    k.line('            }');
    k.line('        }');
    k.line('    }');
    k.line('}');
    k.blank();
    k.line('/**');
    k.line(' * Backdrop FULL-BLEED (CONTRACT §3): прижат к правому краю, 800×380 dp, за всем экраном.');
    k.line(' * Кроссфейд 250 мс после dwell 250 мс при смене фона — альфа-смешение двух');
    k.line(' * слоёв (макет, CONTRACT §3.1); скелетон-шимер, пока фон не декодирован.');
    k.line(' */');
    k.line('@Composable');
    k.line('private fun BoxScope.HeroBackdrop(asset: ArtworkRef?, actions: HomePort, fadeMs: Int, dwellMs: Long, crossfadeMs: Int) {');
    k.line('    val url = actions.artworkUrl(asset);');
    k.line('    var currentKey by remember { mutableStateOf<String?>(null) }');
    k.line('    var incomingKey by remember { mutableStateOf<String?>(null) }');
    k.line('    var currentLoaded by remember { mutableStateOf(false) }');
    k.line('    var incomingLoaded by remember { mutableStateOf(false) }');
    k.line('    val currentAlpha by animateFloatAsState(');
    k.line('        targetValue = if (currentLoaded) 1f else 0f,');
    k.line('        animationSpec = tween(fadeMs),');
    k.line('        label = "hero-image-fade",');
    k.line('    );');
    k.line('    val incomingAlpha by animateFloatAsState(');
    k.line('        targetValue = if (incomingKey != null) 1f else 0f,');
    k.line('        animationSpec = tween(crossfadeMs),');
    k.line('        label = "hero-crossfade",');
    k.line('    );');
    k.line('    // CONTRACT §3.1: кроссфейд после устойчивого фона (dwell); incoming');
    k.line('    // ждёт декодирования (до 3 с), чтобы кроссфейд не рисовал пустоту.');
    k.line('    LaunchedEffect(url) {');
    k.line('        if (url.isEmpty()) {');
    k.line('            currentKey = null;');
    k.line('            currentLoaded = false;');
    k.line('            return@LaunchedEffect;');
    k.line('        }');
    k.line('        delay(dwellMs);');
    k.line('        val cur = currentKey;');
    k.line('        if (cur == null || cur == url) {');
    k.line('            currentKey = url;');
    k.line('            currentLoaded = false;');
    k.line('        } else {');
    k.line('            incomingKey = url;');
    k.line('            incomingLoaded = false;');
    k.line('            var waitedMs = 0L;');
    k.line('            while (!incomingLoaded && waitedMs < 3_000L) {');
    k.line('                delay(50);');
    k.line('                waitedMs += 50;');
    k.line('            }');
    k.line('            delay(crossfadeMs.toLong() + 60L);');
    k.line('            currentKey = url;');
    k.line('            incomingKey = null;');
    k.line('            currentLoaded = true;');
    k.line('        }');
    k.line('    };');
    k.line('    Box(');
    k.line('        Modifier');
    k.line('            .align(Alignment.TopEnd)');
    k.line('            .width(ProtoSize.HeroBackdropWidth)');
    k.line('            .height(ProtoSize.HeroBackdropHeight)');
    k.line('            .clip(RoundedCornerShape(0.dp)),');
    k.line('    ) {');
    k.line('        val cur = currentKey;');
    k.line('        if (cur != null) {');
    k.line('            AsyncImage(');
    k.line('                model = cur,');
    k.line('                contentDescription = null,');
    k.line('                modifier = Modifier.matchParentSize().alpha(currentAlpha),');
    k.line('                contentScale = ContentScale.Crop,');
    k.line('                onSuccess = { if (currentKey == cur) currentLoaded = true },');
    k.line('            );');
    k.line('        }');
    k.line('        // CONTRACT §2: скелетон-шимер героя, пока его фон не декодирован.');
    k.line('        if (!currentLoaded) {');
    k.line('            ShimmerBox(Modifier.matchParentSize());');
    k.line('        }');
    k.line('        val inc = incomingKey;');
    k.line('        if (inc != null) {');
    k.line('            AsyncImage(');
    k.line('                model = inc,');
    k.line('                contentDescription = null,');
    k.line('                modifier = Modifier.matchParentSize().alpha(incomingAlpha),');
    k.line('                contentScale = ContentScale.Crop,');
    k.line('                onSuccess = { incomingLoaded = true },');
    k.line('            );');
    k.line('        }');
    k.line('    }');
    k.line('}');
    k.blank();
    k.line('// Левый горизонтальный скрим поверх backdrop (макет home.html, CONTRACT §3).');
    k.line('@Composable');
    k.line('private fun BoxScope.ScrimHeroLeft() {');
    k.line('    Box(');
    k.line('        Modifier');
    k.line('            .align(Alignment.TopStart)');
    k.line('            .width(ProtoSize.ScrimHWidth)');
    k.line('            .fillMaxHeight()');
    k.line('            .background(');
    k.line('                Brush.horizontalGradient(');
    k.line('                    0f to ProtoScrim.H0,');
    k.line('                    0.475f to ProtoScrim.H760,');
    k.line('                    0.7375f to ProtoScrim.H1180,');
    k.line('                    1f to ProtoScrim.H1600,');
    k.line('                ),');
    k.line('            ),');
    k.line('    );');
    k.line('}');
    k.blank();
    k.line('// Нижний вертикальный скрим, уходящий в ряды (макет home.html, CONTRACT §3).');
    k.line('@Composable');
    k.line('private fun ScrimHeroBottom() {');
    k.line('    Box(');
    k.line('        Modifier.fillMaxSize().background(');
    k.line('            Brush.verticalGradient(');
    k.line('                0.3519f to Color.Transparent,');
    k.line('                0.7037f to ProtoColors.Bg,');
    k.line('            ),');
    k.line('        ),');
    k.line('    );');
    k.line('}');
    k.blank();
    k.line('// Виньетка рельса (макет home.html, z4 над контентом).');
    k.line('@Composable');
    k.line('private fun BoxScope.ScrimRail() {');
    k.line('    Box(');
    k.line('        Modifier');
    k.line('            .align(Alignment.TopStart)');
    k.line('            .width(ProtoSize.RailScrimWidth)');
    k.line('            .fillMaxHeight()');
    k.line('            .background(');
    k.line('                Brush.horizontalGradient(');
    k.line('                    0f to ProtoScrim.Rail0,');
    k.line('                    0.4231f to ProtoScrim.Rail110,');
    k.line('                    1f to ProtoScrim.Rail260,');
    k.line('                ),');
    k.line('            ),');
    k.line('    );');
    k.line('}');
    k.blank();
    k.line('// Затемнение при раскрытом меню (макет home-menu-open.html).');
    k.line('@Composable');
    k.line('private fun ScrimMenu() {');
    k.line('    Box(');
    k.line('        Modifier.fillMaxSize().background(');
    k.line('            Brush.horizontalGradient(');
    k.line('                0f to ProtoScrim.Menu0,');
    k.line('                0.2083f to ProtoScrim.Menu200,');
    k.line('                0.3333f to ProtoScrim.Menu320,');
    k.line('                0.5208f to ProtoScrim.Menu500,');
    k.line('                1f to ProtoScrim.MenuEnd,');
    k.line('            ),');
    k.line('        ),');
    k.line('    );');
    k.line('}');
    k.blank();
    k.line('// Нижний градиент под подписью карточки (макет home.html, CONTRACT §3).');
    k.line('@Composable');
    k.line('private fun BoxScope.ScrimCardCaption() {');
    k.line('    Box(');
    k.line('        Modifier');
    k.line('            .align(Alignment.BottomStart)');
    k.line('            .fillMaxWidth()');
    k.line('            .fillMaxHeight(0.55f)');
    k.line('            .background(');
    k.line('                Brush.verticalGradient(');
    k.line('                    0f to Color.Transparent,');
    k.line('                    1f to ProtoScrim.CaptionEnd,');
    k.line('                ),');
    k.line('            ),');
    k.line('    );');
    k.line('}');
    k.blank();
    k.line('/**');
    k.line(' * Карточка-цель фокуса (раздел 2 таблицы): кольцо 3 dp, масштаб 1.1 за 150 мс,');
    k.line(' * тень фокуса (CONTRACT §3). onFocusChanged — до фокус-цели в цепочке');
    k.line(' * (исполнитель §7): наблюдатель смотрит на узел с целью.');
    k.line(' */');
    k.line('@Composable');
    // content — BoxScope-расширение: слот получает контекст Box-родителя
    // (скримы карточки выравниваются внутри кадра).
    k.line('private fun FocusableBox(focusId: String, onPress: () -> Unit, content: @Composable BoxScope.() -> Unit) {');
    k.line('    var isFocused by remember { mutableStateOf(false) }');
    k.line('    val scale by animateFloatAsState(');
    k.line('        targetValue = if (isFocused) ProtoMotion.CardScale else 1f,');
    k.line('        animationSpec = tween(ProtoMotion.CardScaleMs),');
    k.line('        label = "poster-scale",');
    k.line('    );');
    k.line('    val target = remember(focusId) { FocusRequester() }');
    k.line('    val scope = rememberCoroutineScope()');
    // 8.2 п.2: зона регистрирует фокус-цель по focusId — хост запрашивает
    // реальный фокус по ID навигации и берёт ID для OK-действия.
    k.line('    LaunchedEffect(focusId) { TsxFocusRegistry.register(focusId, target) }');
    k.line('    Box(');
    k.line('        Modifier');
    k.line('            .onFocusChanged { focusState ->');
    k.line('                if (focusState.isFocused) {');
    k.line('                    isFocused = true;');
    k.line('                    TsxFocusRegistry.setFocused(focusId);');
    k.line('                    scope.launch { withFrameNanos { ProtoLog.focus(focusId) } }');
    k.line('                } else {');
    k.line('                    isFocused = false;');
    k.line('                    TsxFocusRegistry.clear(focusId);');
    k.line('                }');
    k.line('            }');
    k.line('            .focusRequester(target)');
    k.line('            .focusable()');
    // Карточка — фиксированный размер постера: в слоте LazyRow ширина неограничена,
    // fillMaxWidth без размера ломает измерение (исполнитель §7: проверка сборкой).
    k.line('            .width(ProtoSize.PosterWidth)');
    k.line('            .height(ProtoSize.PosterHeight)');
    k.line('            .graphicsLayer {');
    k.line('                scaleX = scale');
    k.line('                scaleY = scale');
    k.line('            }');
    k.line('            .clip(RoundedCornerShape(ProtoSize.CardRadius))');
    k.line('            .then(');
    k.line('                if (isFocused) {');
    k.line('                    Modifier');
    k.line('                        .border(ProtoSize.FocusRingWidth, ProtoColors.Focus, RoundedCornerShape(ProtoSize.CardRadius))');
    k.line('                        .shadow(');
    k.line('                            elevation = ProtoMotion.CardShadowElevation.dp,');
    k.line('                            shape = RoundedCornerShape(ProtoSize.CardRadius),');
    k.line('                            clip = false,');
    k.line('                            ambientColor = Color.Black.copy(alpha = 0.6f),');
    k.line('                            spotColor = Color.Black.copy(alpha = 0.6f),');
    k.line('                        )');
    k.line('                } else {');
    k.line('                    Modifier');
    k.line('                },');
    k.line('            ),');
    k.line('    ) {');
    k.line('        content()');
    k.line('    }');
    k.line('}');
    k.blank();
    k.line('/** Постер: скелетон-шимер до декодирования, появление за fadeMs (CONTRACT §2). */');
    k.line('@Composable');
    k.line('private fun PosterImage(asset: ArtworkRef?, actions: HomePort, fadeMs: Int) {');
    k.line('    var loaded by remember { mutableStateOf(false) }');
    k.line('    val alpha by animateFloatAsState(');
    k.line('        targetValue = if (loaded) 1f else 0f,');
    k.line('        animationSpec = tween(fadeMs),');
    k.line('        label = "poster-fade",');
    k.line('    );');
    k.line('    val url = actions.artworkUrl(asset);');
    k.line('    Box(Modifier.fillMaxWidth().fillMaxHeight()) {');
    k.line('        if (url.isEmpty()) {');
    k.line('            ShimmerBox(Modifier.matchParentSize());');
    k.line('        }');
    k.line('        AsyncImage(');
    k.line('            model = url,');
    k.line('            contentDescription = null,');
    k.line('            modifier = Modifier.matchParentSize().alpha(alpha),');
    k.line('            contentScale = ContentScale.Crop,');
    k.line('            onSuccess = { loaded = true; if (asset != null) TsxFocusRegistry.posterLoaded(asset.key) },');
    k.line('            onError = { loaded = false },');
    k.line('        );');
    k.line('    }');
    k.line('}');
    k.blank();
    k.line('/**');
    k.line(' * Рельс 6 разделов (раздел 2 таблицы). Кольцо и заливка — только на реальном');
    k.line(' * фокусе (макет: кольцо при раскрытом меню, фокус-механика меню); цель');
    k.line(' * регистрируется в реестре, хост запрашивает фокус по ID секции.');
    k.line(' */');
    k.line('@Composable');
    k.line('private fun NavRail(selected: SectionUi, actions: HomePort) {');
    k.line('    val icons = listOf(');
    k.line('        R.drawable.ic_rail_home,');
    k.line('        R.drawable.ic_rail_catalog,');
    k.line('        R.drawable.ic_rail_search,');
    k.line('        R.drawable.ic_rail_favorites,');
    k.line('        R.drawable.ic_rail_history,');
    k.line('        R.drawable.ic_rail_settings,');
    k.line('    );');
    k.line('    Column(');
    k.line('        Modifier');
    k.line('            .width(ProtoSize.RailCollapsed)');
    k.line('            .fillMaxHeight()');
    k.line('            .padding(top = ProtoSpace.SafeTop),');
    k.line('        horizontalAlignment = Alignment.CenterHorizontally,');
    k.line('        verticalArrangement = Arrangement.spacedBy(ProtoSpace.x2),');
    k.line('    ) {');
    k.line('        SectionUi.entries.forEachIndexed { index, section ->');
    k.line('            val focusId = "rail.${section.wire}"');
    k.line('            var focused by remember { mutableStateOf(false) }');
    k.line('            val target = remember(section) { FocusRequester() }');
    k.line('            LaunchedEffect(section) { TsxFocusRegistry.register(focusId, target) }');
    k.line('            Box(');
    k.line('                Modifier');
    k.line('                    .size(ProtoSize.RailItem)');
    k.line('                    // onFocusChanged до фокус-цели в цепочке (исполнитель §7).');
    k.line('                    .onFocusChanged { fs -> focused = fs.isFocused }');
    k.line('                    .focusRequester(target)');
    k.line('                    .focusable()');
    k.line('                    .then(');
    k.line('                        if (focused) {');
    k.line('                            Modifier');
    k.line('                                .border(ProtoSize.FocusRingWidth, ProtoColors.Focus, CircleShape)');
    k.line('                                .background(ProtoColors.PlasmaContainer, CircleShape)');
    k.line('                        } else {');
    k.line('                            Modifier');
    k.line('                        },');
    k.line('                    ),');
    k.line('                contentAlignment = Alignment.Center,');
    k.line('            ) {');
    k.line('                Icon(');
    k.line('                    painter = painterResource(icons[index]),');
    k.line('                    contentDescription = null,');
    k.line('                    modifier = Modifier.size(ProtoSize.RailIcon),');
    k.line('                    tint = ProtoColors.TextPrimary,');
    k.line('                );');
    k.line('            }');
    k.line('        }');
    k.line('    }');
    k.line('}');
  }

  // --- HomePort.generated.kt ---

  private emitPort(k: Kotlin): void {
    k.line('// Сгенерировано tools/tsx-ui-compiler. Не редактировать.');
    k.line('package app.plasmatv.proto.compose');
    k.blank();
    k.line('import kotlinx.coroutines.flow.StateFlow');
    k.blank();
    k.line('/** Встроенный тип разрешённого ресурса: ключ кеша, адрес разрешает хост (раздел 4). */');
    k.line('data class ArtworkRef(val key: String)');
    k.blank();
    for (const rec of Object.values(this.schema.records)) {
      const fields = Object.entries(rec.fields)
        .map(([name, raw]) => `val ${name}: ${kotlinFieldType(raw)}`)
        .join(', ');
      k.line(`data class ${rec.id}(${fields})`);
      k.blank();
    }
    for (const [enumName, values] of Object.entries(this.schema.enums)) {
      const members = values.map((v) => `    ${v.toUpperCase()}(${quote(v)})`).join(',\n');
      k.line(`enum class ${enumName}(val wire: String) {`);
      k.line(members);
      k.line('}');
      k.blank();
    }
    const snapshot = this.schema.port.snapshot;
    k.line(`sealed interface ${snapshot} {`);
    for (const variant of Object.values(this.schema.variants).filter((v) => v.snapshot === snapshot)) {
      const fields = Object.entries(variant.fields)
        .map(([name, raw]) => `val ${name}: ${kotlinFieldType(raw)}`);
      if (fields.length === 0) {
        k.line(`    data object ${capitalize(variant.name)} : ${snapshot}`);
      } else {
        k.line(`    data class ${capitalize(variant.name)}(${fields.join(', ')}) : ${snapshot}`);
      }
    }
    k.line('}');
    k.blank();
    k.line('/** Порт ядра (раздел 4): снимок и действия; HTTP/хранилище порт не передаёт. */');
    k.line(`interface ${this.schema.port.portType} {`);
    k.line(`    val snapshots: StateFlow<${snapshot}>`);
    k.line('    fun artworkUrl(ref: ArtworkRef?): String');
    for (const action of this.schema.port.actions) {
      const args = Object.entries(action.args)
        .map(([name, raw]) => `${name}: ${kotlinFieldType(raw)}`)
        .join(', ');
      k.line(`    fun ${action.name}(${args})`);
    }
    k.line('}');
  }
}

export function emitKotlin(module: Module, schema: Schema, tokens: Tokens, mapRoot: string): EmitResult {
  return new EmitKotlin(schema, tokens).emit(module, mapRoot);
}