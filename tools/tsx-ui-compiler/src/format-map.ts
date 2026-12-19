// Карты исходников (раздел 5.4 исследования): генераторы ставят маркеры
// `/*px:<id>*/` перед отображаемыми инструкциями; после форматирования маркеры
// читаются обратно и сопоставляются с исходными span в TSX. v0: внешний
// форматтер (ktlint/Prettier) не запускается — см. Q1 исследования; маркеры
// остаются в выводе для стабильных координат.

import type { Span } from './ir.ts';
import { relativePath } from './paths.ts';

export interface MapEntry {
  id: number;
  span: Span;
}

export function markerLine(id: number): string {
  return `/*px:${id}*/`;
}

// Маркер ищется в любой позиции строки (своя строка, комментарий JSX, CSS).
export function parseMarkers(text: string): Map<number, number> {
  const out = new Map<number, number>();
  const re = /\/\*px:(\d+)\*\//;
  const lines = text.split('\n');
  lines.forEach((line, index) => {
    const m = re.exec(line);
    if (m) out.set(Number(m[1]), index);
  });
  return out;
}

export function offsetToPosition(text: string, offset: number): { line: number; column: number } {
  let line = 1;
  let column = 1;
  for (let i = 0; i < offset && i < text.length; i++) {
    if (text[i] === '\n') {
      line++;
      column = 1;
    } else {
      column++;
    }
  }
  return { line, column };
}

export interface KotlinRange {
  targetLine: number;
  targetColumn: number;
  sourceFile: string;
  sourceStart: number;
  sourceEnd: number;
}

export interface KotlinMap {
  version: 1;
  entry: string;
  ranges: KotlinRange[];
}

// Пути в карте — относительные к корню (задача 199b): для файла карты это
// каталог вывода (спецификация source map), для золотых снимков — корень пакета.
export function buildKotlinMap(text: string, entries: MapEntry[], entry: string, root: string): KotlinMap {
  const markers = parseMarkers(text);
  const ranges: KotlinRange[] = [];
  for (const e of entries) {
    const lineIndex = markers.get(e.id);
    if (lineIndex === undefined) continue;
    ranges.push({
      targetLine: lineIndex + 1,
      targetColumn: 1,
      sourceFile: relativePath(root, e.span.file),
      sourceStart: e.span.start,
      sourceEnd: e.span.end,
    });
  }
  return { version: 1, entry: relativePath(root, entry), ranges };
}

// --- Source map v3 для DOM-вывода ---

const B64 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';

function vlq(value: number): string {
  let v = value < 0 ? (((-value) << 1) | 1) >>> 0 : value << 1;
  let out = '';
  do {
    let digit = v & 31;
    v >>>= 5;
    if (v > 0) digit |= 32;
    out += B64[digit];
  } while (v > 0);
  return out;
}

export interface DomSourceMap {
  version: 3;
  file: string;
  sources: string[];
  mappings: string;
}

export function buildDomSourceMap(text: string, entries: MapEntry[], sourceFile: string, sourceText: string, root: string): DomSourceMap {
  const markers = parseMarkers(text);
  const segments: string[] = [];
  const ordered = entries
    .map((e) => ({ e, lineIndex: markers.get(e.id) }))
    .filter((x) => x.lineIndex !== undefined)
    .sort((a, b) => (a.lineIndex as number) - (b.lineIndex as number));
  let prevSourceLine = 0;
  let prevSourceColumn = 0;
  for (const { e } of ordered) {
    const pos = offsetToPosition(sourceText, e.span.start);
    segments.push(vlq(0) + vlq(0) + vlq(pos.line - 1 - prevSourceLine) + vlq(pos.column - 1 - prevSourceColumn));
    prevSourceLine = pos.line - 1;
    prevSourceColumn = pos.column - 1;
  }
  const relative = relativePath(root, sourceFile);
  return {
    version: 3,
    file: relative,
    sources: [relative],
    mappings: segments.join(';'),
  };
}