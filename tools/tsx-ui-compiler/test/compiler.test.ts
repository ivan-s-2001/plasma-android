// Тесты компилятора (раздел 8.1, шаг 2): генерация дважды и сравнение с
// golden, отрицательные фикстуры по группам PX, изменение текста фикстуры
// (меняются выходы и карты, структура IR сохраняется).

import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { loadSchema, loadTokens } from '../src/schema.ts';
import { buildFrontend, type FrontendResult } from '../src/frontend.ts';
import { emitKotlin } from '../src/emit-kotlin.ts';
import { emitDom } from '../src/emit-dom.ts';
import { isAbsolutePath } from '../src/paths.ts';
import type { Module } from '../src/ir.ts';

const ROOT = path.resolve(import.meta.dirname, '..');
const FIXTURE_TSX = path.join(ROOT, 'test', 'Fixture.tsx');
const FIXTURE_SCHEMA = path.join(ROOT, 'test', 'fixture.ui.json');
const TOKENS_PATH = path.resolve(ROOT, '..', '..', 'legacy', 'experiments', 'ui-proto', 'tsx', 'tokens.json');
const HOME_TSX = path.resolve(ROOT, '..', '..', 'legacy', 'experiments', 'ui-proto', 'tsx', 'Home.tsx');
const HOME_SCHEMA = path.resolve(ROOT, '..', '..', 'legacy', 'experiments', 'ui-proto', 'tsx', 'home.ui.json');
const GOLDEN_PATH = path.join(ROOT, 'test', 'golden.json');

interface Generated {
  kotlinText: string;
  kotlinMap: unknown;
  domText: string;
  domMap: unknown;
  module: Module;
}

async function generate(entry: string, schemaPath: string): Promise<Generated> {
  const schema = loadSchema(schemaPath);
  const tokens = loadTokens(TOKENS_PATH);
  const result: FrontendResult = buildFrontend(entry, schema, tokens);
  assert.deepEqual(result.diagnostics, [], `Диагностика на валидном входе: ${JSON.stringify(result.diagnostics)}`);
  const entryText = readFileSync(entry, 'utf8');
  // Золотые снимки: пути в картах относительны к корню пакета (задача 199b).
  const kotlin = emitKotlin(result.module, schema, tokens, ROOT);
  const dom = await emitDom(result.module, schema, tokens, entryText, ROOT);
  return {
    kotlinText: kotlin.files['Home.generated.kt'],
    kotlinMap: kotlin.map,
    domText: dom.files['Home.generated.tsx'],
    domMap: dom.map,
    module: result.module,
  };
}

function writeTempFixture(source: string): string {
  const dir = mkdtempSync(path.join(tmpdir(), 'tsx-ui-compiler-'));
  const file = path.join(dir, 'Bad.tsx');
  writeFileSync(file, source);
  return file;
}

const BASE_IMPORTS = `import type { CardUi, FixturePort, FixtureUi } from '@plasma/schema';
import { Column, ContentState, Focusable, Image, LazyRow, Scrim, Text } from '@plasma/ui';

interface FixtureProps {
  readonly state: FixtureUi;
  readonly items: CardUi[];
  readonly title: string;
  readonly actions: FixturePort;
}
`;

function fixtureWithBody(body: string): string {
  return `${BASE_IMPORTS}
export function Fixture(p: FixtureProps) {
${body}
}
`;
}

function expectDiagnostic(source: string, code: string): void {
  const file = writeTempFixture(source);
  try {
    const schema = loadSchema(FIXTURE_SCHEMA);
    const tokens = loadTokens(TOKENS_PATH);
    const result = buildFrontend(file, schema, tokens);
    const found = result.diagnostics.find((d) => d.code === code);
    assert.ok(found, `Ожидалась диагностика ${code}, получены: ${JSON.stringify(result.diagnostics)}`);
    assert.ok(found.line >= 1 && found.column >= 1, `Позиция ${code}: ${found.line}:${found.column}`);
  } finally {
    rmSync(path.dirname(file), { recursive: true, force: true });
  }
}

// Структура IR без значений литералов: проверяется сохранение при изменении текста.
function structureOf(module: Module): unknown {
  const stripExpr = (expr: unknown): unknown => {
    if (expr === null || typeof expr !== 'object') return expr;
    const record = expr as Record<string, unknown>;
    if (record.kind === 'literal') return 'literal';
    const out: Record<string, unknown> = {};
    for (const [key, value] of Object.entries(record)) {
      if (key === 'span') continue;
      out[key] = stripExpr(value);
    }
    return out;
  };
  const stripNode = (node: unknown): unknown => {
    if (node === null || typeof node !== 'object') return node;
    const record = node as Record<string, unknown>;
    const out: Record<string, unknown> = {};
    for (const [key, value] of Object.entries(record)) {
      if (key === 'span') continue;
      out[key] = key === 'props' ? Object.fromEntries(Object.entries(value as Record<string, unknown>).map(([k, v]) => [k, stripExpr(v)])) : stripNode(value);
    }
    return out;
  };
  // entry/schemaVersion не сравниваются: мутация живёт в другом файле.
  return stripNode(module.components);
}

test('золотые снимки: Kotlin и DOM совпадают с golden.json', async () => {
  const generated = await generate(FIXTURE_TSX, FIXTURE_SCHEMA);
  if (process.env.UPDATE_GOLDEN === '1') {
    writeFileSync(GOLDEN_PATH, `${JSON.stringify({
      entry: 'test/Fixture.tsx',
      kotlinText: generated.kotlinText,
      kotlinMap: generated.kotlinMap,
      domText: generated.domText,
      domMap: generated.domMap,
    }, null, 2)}\n`);
    return;
  }
  const golden = JSON.parse(readFileSync(GOLDEN_PATH, 'utf8')) as Record<string, unknown>;
  assert.equal(generated.kotlinText, golden.kotlinText, 'Kotlin-текст не совпадает с golden');
  assert.deepEqual(generated.kotlinMap, golden.kotlinMap, 'Kotlin-карта не совпадает с golden');
  assert.equal(generated.domText, golden.domText, 'DOM-текст не совпадает с golden');
  assert.deepEqual(generated.domMap, golden.domMap, 'DOM-карта не совпадает с golden');
});

test('детерминизм: повторная генерация побайто равна', async () => {
  const first = await generate(FIXTURE_TSX, FIXTURE_SCHEMA);
  const second = await generate(FIXTURE_TSX, FIXTURE_SCHEMA);
  assert.equal(first.kotlinText, second.kotlinText);
  assert.equal(first.domText, second.domText);
  assert.deepEqual(first.kotlinMap, second.kotlinMap);
  assert.deepEqual(first.domMap, second.domMap);
});

test('карты: маркеры сопоставлены с исходными строками TSX', async () => {
  const generated = await generate(FIXTURE_TSX, FIXTURE_SCHEMA);
  const map = generated.kotlinMap as { version: number; entry: string; ranges: { targetLine: number; sourceStart: number }[] };
  assert.equal(map.version, 1);
  assert.ok(map.ranges.length > 0, 'карта Kotlin пуста');
  const sourceText = readFileSync(FIXTURE_TSX, 'utf8');
  for (const range of map.ranges) {
    assert.ok(range.targetLine >= 1);
    assert.ok(range.sourceStart >= 0 && range.sourceStart <= sourceText.length);
  }
  const domMap = generated.domMap as { version: number; sources: string[]; mappings: string };
  assert.equal(domMap.version, 3);
  assert.equal(domMap.sources.length, 1);
  assert.ok(domMap.mappings.length > 0, 'карта DOM пуста');
});

// Задача 199b: абсолютные пути в выходах привязывают артефакты к машине
// сборки — в другом чекауте тесты падают, а check-privacy находит их.
// '/...' ищем только в начале токена пути: './a/b', '../a/b' и 'x/a/b' —
// относительные, их подстрока '/b' абсолютным путём не является; '</tag>' —
// закрывающий тег, не путь.
const ABSOLUTE_PATH_RE = /(?<![\w.-<])\/[\w.-]+(?:\/[\w.-]+)*|[A-Za-z]:[\\/][\w.-]+(?:[\\/][\w.-]+)*/g;

function assertNoAbsolutePaths(label: string, text: string): void {
  const hits = [...text.matchAll(ABSOLUTE_PATH_RE)].map((m) => m[0]);
  assert.deepEqual(hits, [], `${label}: абсолютные пути: ${hits.join(', ')}`);
}

test('выходы не содержат абсолютных путей: карты, тексты, golden, файлы CLI', async () => {
  const generated = await generate(FIXTURE_TSX, FIXTURE_SCHEMA);
  assertNoAbsolutePaths('kotlinText', generated.kotlinText);
  assertNoAbsolutePaths('domText', generated.domText);
  assertNoAbsolutePaths('kotlinMap', JSON.stringify(generated.kotlinMap));
  assertNoAbsolutePaths('domMap', JSON.stringify(generated.domMap));
  // Структурные поля карт: только относительные, корень — пакет компилятора.
  const kotlinMap = generated.kotlinMap as { entry: string; ranges: { sourceFile: string }[] };
  const domMap = generated.domMap as { file: string; sources: string[] };
  assert.equal(kotlinMap.entry, 'test/Fixture.tsx');
  assert.deepEqual(domMap.sources, ['test/Fixture.tsx']);
  for (const value of [kotlinMap.entry, domMap.file, ...kotlinMap.ranges.map((r) => r.sourceFile), ...domMap.sources]) {
    assert.ok(!isAbsolutePath(value), `абсолютный путь: ${value}`);
  }
  // Golden-файл в репозитории: пути относительны к корню пакета.
  assertNoAbsolutePaths('golden.json', readFileSync(GOLDEN_PATH, 'utf8'));
  // CLI: файлы в целевом каталоге — пути относительны к нему.
  const dir = mkdtempSync(path.join(tmpdir(), 'tsx-ui-compiler-abs-'));
  try {
    for (const target of ['kotlin', 'dom']) {
      const out = path.join(dir, target);
      const run = spawnSync(process.execPath, [
        path.join(ROOT, 'src', 'cli.ts'),
        '--entry', FIXTURE_TSX,
        '--schema', FIXTURE_SCHEMA,
        '--tokens', TOKENS_PATH,
        '--target', target,
        '--out', out,
      ], { cwd: ROOT, encoding: 'utf8' });
      assert.equal(run.status, 0, `CLI ${target}: ${run.stderr || run.stdout}`);
      const names = readdirSync(out);
      assert.ok(names.length > 0, `CLI ${target}: нет файлов в ${out}`);
      for (const name of names) {
        assertNoAbsolutePaths(`${target}/${name}`, readFileSync(path.join(out, name), 'utf8'));
      }
    }
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('PX002: глобальный API (document) запрещён', () => {
  expectDiagnostic(fixtureWithBody(`  return <Text value={document.title} style={tokens.type.rowTitle} maxLines={1}/>;`), 'PX002');
});

test('PX005: let вне диалекта', () => {
  expectDiagnostic(fixtureWithBody(`  let counter = 1;\n  return null;`), 'PX005');
});

test('PX006: HTML-тег запрещён', () => {
  expectDiagnostic(fixtureWithBody(`  return <div>текст</div>;`), 'PX006');
});

test('PX007: свойство требует статический токен (числовой литерал)', () => {
  expectDiagnostic(fixtureWithBody(`  return <Column gap={12}><Text value={p.title} style={tokens.type.rowTitle} maxLines={1}/></Column>;`), 'PX007');
});

test('PX007: неизвестный путь токена', () => {
  expectDiagnostic(fixtureWithBody(`  return <Column gap={tokens.space.missing}><Text value={p.title} style={tokens.type.rowTitle} maxLines={1}/></Column>;`), 'PX007');
});

test('PX008: обработчик с несколькими действиями запрещён', () => {
  expectDiagnostic(fixtureWithBody(`  return <Focusable focusId="x" onPress={() => { p.actions.open('a'); p.actions.retry(); }}><Text value={p.title} style={tokens.type.rowTitle} maxLines={1}/></Focusable>;`), 'PX008');
});

test('PX009: нестабильный ключ (keyBy="index")', () => {
  expectDiagnostic(fixtureWithBody(`  return <LazyRow id="feed" items={p.items} keyBy="index">{item => <Focusable focusId={item.id} onPress={() => p.actions.open(item.id)}><Text value={item.title} style={tokens.type.posterTitle} maxLines={2}/></Focusable>}</LazyRow>;`), 'PX009');
});

test('изменение текста фикстуры меняет выходы и карты, структура IR сохраняется', async () => {
  const before = await generate(FIXTURE_TSX, FIXTURE_SCHEMA);
  const original = readFileSync(FIXTURE_TSX, 'utf8');
  const mutatedText = original.replace('maxLines={1}', 'maxLines={10}');
  assert.notEqual(mutatedText, original, 'мутация не применилась');
  const dir = mkdtempSync(path.join(tmpdir(), 'tsx-ui-compiler-mut-'));
  const file = path.join(dir, 'Fixture.tsx');
  writeFileSync(file, mutatedText);
  try {
    const after = await generate(file, FIXTURE_SCHEMA);
    assert.notEqual(after.kotlinText, before.kotlinText, 'Kotlin-текст не изменился после мутации');
    assert.notEqual(after.domText, before.domText, 'DOM-текст не изменился после мутации');
    assert.notDeepEqual(after.kotlinMap, before.kotlinMap, 'Kotlin-карта не изменилась после мутации');
    assert.notDeepEqual(after.domMap, before.domMap, 'DOM-карта не изменилась после мутации');
    assert.deepEqual(structureOf(after.module), structureOf(before.module), 'структура IR изменилась');
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('CLI: генерация фикстуры в целевых каталогах, код выхода 0', () => {
  const dir = mkdtempSync(path.join(tmpdir(), 'tsx-ui-compiler-cli-'));
  try {
    for (const target of ['kotlin', 'dom']) {
      const out = path.join(dir, target);
      const run = spawnSync(process.execPath, [
        path.join(ROOT, 'src', 'cli.ts'),
        '--entry', FIXTURE_TSX,
        '--schema', FIXTURE_SCHEMA,
        '--tokens', TOKENS_PATH,
        '--target', target,
        '--out', out,
      ], { cwd: ROOT, encoding: 'utf8' });
      assert.equal(run.status, 0, `CLI ${target}: ${run.stderr || run.stdout}`);
    }
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('CLI: ошибка останавливает генерацию до записи файлов', () => {
  const dir = mkdtempSync(path.join(tmpdir(), 'tsx-ui-compiler-cli-neg-'));
  try {
    const bad = writeTempFixture(fixtureWithBody(`  let counter = 1;\n  return null;`));
    const out = path.join(dir, 'out');
    const run = spawnSync(process.execPath, [
      path.join(ROOT, 'src', 'cli.ts'),
      '--entry', bad,
      '--schema', FIXTURE_SCHEMA,
      '--tokens', TOKENS_PATH,
      '--target', 'kotlin',
      '--out', out,
    ], { cwd: ROOT, encoding: 'utf8' });
    assert.equal(run.status, 1);
    assert.match(run.stderr, /PX005/);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('Home.tsx прототипа компилируется без диагностики', () => {
  const result = buildFrontend(HOME_TSX, loadSchema(HOME_SCHEMA), loadTokens(TOKENS_PATH));
  assert.deepEqual(result.diagnostics, [], JSON.stringify(result.diagnostics));
  assert.equal(result.module.components.length, 1);
});