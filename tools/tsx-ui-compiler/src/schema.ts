// Схема и токены (разделы 3–4 исследования): загрузка, валидация формата v0,
// виртуальные TS-декларации для type-check и статические таблицы для
// генераторов.

import { readFileSync } from 'node:fs';

export interface RecordSchema {
  id: string;
  fields: Record<string, string>;
}

export interface VariantSchema {
  snapshot: string;
  name: string;
  fields: Record<string, string>;
}

export interface ActionSchema {
  name: string;
  args: Record<string, string>;
}

export interface Schema {
  version: number;
  records: Record<string, RecordSchema>;
  variants: Record<string, VariantSchema>;
  enums: Record<string, string[]>;
  port: {
    snapshot: string;
    portType: string;
    actions: ActionSchema[];
  };
  schemaTypes: Set<string>;
}

export interface Token {
  kind: 'length' | 'duration' | 'type';
  dp?: number;
  ms?: number;
  kotlin?: string;
  css: string;
  // Типографика (задача 199e): явные размеры макета вместо MaterialTheme.
  fontSize?: number;
  fontWeight?: 'bold' | 'normal';
  color?: string;
  cssColor?: string;
  textAlign?: 'center' | 'start';
}

export interface Tokens {
  version: number;
  tokens: Record<string, Record<string, Token>>;
}

const BUILTIN_TYPES = new Set(['String', 'Boolean', 'Int32', 'Float64', 'Millis', 'ArtworkRef']);

function fail(msg: string): never {
  throw new Error(`Схема/токены: ${msg}`);
}

function parseFieldType(raw: string, known: Set<string>): string {
  // Формат v0: T, T[], T?, встроенные типы и имена схемы.
  let base = raw;
  if (base.endsWith('[]')) base = base.slice(0, -2);
  else if (base.endsWith('?')) base = base.slice(0, -1);
  if (!BUILTIN_TYPES.has(base) && !known.has(base)) {
    fail(`неизвестный тип поля: ${raw}`);
  }
  return raw;
}

export function loadSchema(path: string): Schema {
  const data = JSON.parse(readFileSync(path, 'utf8')) as {
    version?: number;
    records?: Record<string, Record<string, string>>;
    variants?: Record<string, Record<string, Record<string, string>>>;
    enums?: Record<string, string[]>;
    port?: { snapshot?: string; actions?: Record<string, Record<string, string>> };
  };
  if (data.version !== 1) fail('поддерживается только версия схемы 1');
  const records: Record<string, RecordSchema> = {};
  for (const [name, fields] of Object.entries(data.records ?? {})) {
    records[name] = { id: name, fields: { ...fields } };
  }
  const variants: Record<string, VariantSchema> = {};
  for (const [name, byVariant] of Object.entries(data.variants ?? {})) {
    for (const [variantName, fields] of Object.entries(byVariant)) {
      variants[`${name}.${variantName}`] = { snapshot: name, name: variantName, fields: { ...fields } };
    }
  }
  const enums = data.enums ?? {};
  const portRaw = data.port;
  if (!portRaw?.snapshot) fail('порт: не указан snapshot');
  const variantsRaw = data.variants ?? {};
  if (!(portRaw.snapshot in variantsRaw)) fail(`порт: snapshot ${portRaw.snapshot} не найден в variants`);
  const actions: ActionSchema[] = Object.entries(portRaw.actions ?? {}).map(([name, args]) => ({
    name,
    args: { ...args },
  }));
  // Имя типа порта: HomeUi → HomePort, FixtureUi → FixturePort (раздел 4 исследования).
  const portType = `${portRaw.snapshot.replace(/Ui$/, '')}Port`;
  const schemaTypes = new Set<string>([
    ...Object.keys(records),
    ...Object.keys(variants),
    ...Object.keys(enums),
    portRaw.snapshot,
    portType,
  ]);
  // Валидация полей на известные типы.
  const known = new Set<string>(schemaTypes);
  for (const rec of Object.values(records)) {
    for (const [field, raw] of Object.entries(rec.fields)) {
      rec.fields[field] = parseFieldType(raw, known);
    }
  }
  for (const variant of Object.values(variants)) {
    for (const [field, raw] of Object.entries(variant.fields)) {
      variant.fields[field] = parseFieldType(raw, known);
    }
  }
  for (const action of actions) {
    for (const [arg, raw] of Object.entries(action.args)) {
      action.args[arg] = parseFieldType(raw, known);
    }
  }
  return {
    version: data.version,
    records,
    variants,
    enums,
    port: { snapshot: portRaw.snapshot, portType, actions },
    schemaTypes,
  };
}

export function loadTokens(path: string): Tokens {
  const data = JSON.parse(readFileSync(path, 'utf8')) as {
    version?: number;
    tokens?: Record<string, Record<string, {
      kind?: string; dp?: number; ms?: number; kotlin?: string; css?: string;
      fontSize?: number; fontWeight?: string; color?: string; cssColor?: string; textAlign?: string;
    }>>;
  };
  if (data.version !== 1) fail('поддерживается только версия токенов 1');
  const tokens: Record<string, Record<string, Token>> = {};
  for (const [category, byName] of Object.entries(data.tokens ?? {})) {
    tokens[category] = {};
    for (const [name, t] of Object.entries(byName)) {
      if (!t.kind || !t.css) fail(`токен ${category}.${name}: нужны kind и css`);
      const token: Token = { kind: t.kind as Token['kind'], css: t.css };
      if (t.kind === 'type') {
        // Типографика героя/рядов/карточек — явные размеры макета (199e).
        if (typeof t.fontSize !== 'number') fail(`токен ${category}.${name}: для типа нужен fontSize`);
        token.fontSize = t.fontSize;
        if (t.fontWeight === 'bold' || t.fontWeight === 'normal') token.fontWeight = t.fontWeight;
        if (typeof t.color === 'string') token.color = t.color;
        if (typeof t.cssColor === 'string') token.cssColor = t.cssColor;
        if (t.textAlign === 'center' || t.textAlign === 'start') token.textAlign = t.textAlign;
      } else {
        if (!t.kotlin) fail(`токен ${category}.${name}: нужны kind, kotlin, css`);
        token.kotlin = t.kotlin;
        if (t.kind === 'length' && typeof t.dp === 'number') token.dp = t.dp;
        if (t.kind === 'duration' && typeof t.ms === 'number') token.ms = t.ms;
      }
      tokens[category][name] = token;
    }
  }
  return { version: data.version, tokens };
}

export function lookupToken(tokens: Tokens, path: string[]): Token | null {
  if (path.length !== 2) return null; // v0: каталог — два уровня (категория.имя)
  return tokens.tokens[path[0]]?.[path[1]] ?? null;
}

// --- Виртуальные декларации для TS-программы (раздел 5.1) ---

export function schemaDeclarations(schema: Schema): string {
  const lines: string[] = [];
  lines.push('export interface ArtworkRef { readonly key: string }');
  for (const rec of Object.values(schema.records)) {
    lines.push(`export interface ${rec.id} {`);
    for (const [field, raw] of Object.entries(rec.fields)) {
      lines.push(`  readonly ${field}: ${tsFieldType(raw)};`);
    }
    lines.push('}');
  }
  // Варианты одного снимка: объединение с дискриминатором kind.
  const bySnapshot = new Map<string, VariantSchema[]>();
  for (const v of Object.values(schema.variants)) {
    const list = bySnapshot.get(v.snapshot) ?? [];
    list.push(v);
    bySnapshot.set(v.snapshot, list);
  }
  for (const [snapshot, list] of bySnapshot) {
    const members = list.map((v) => {
      const fields = Object.entries(v.fields)
        .map(([field, raw]) => `readonly ${field}: ${tsFieldType(raw)}`)
        .join('; ');
      const body = fields ? `; ${fields}` : '';
      return `  | { readonly kind: '${v.name}'${body} }`;
    });
    lines.push(`export type ${snapshot} =\n${members.join('\n')};`);
  }
  for (const [enumName, values] of Object.entries(schema.enums)) {
    lines.push(`export type ${enumName} =\n${values.map((v) => `  | '${v}'`).join('\n')};`);
  }
  const portFields = schema.port.actions
    .map((a) => {
      const args = Object.entries(a.args)
        .map(([name, raw]) => `${name}: ${tsFieldType(raw)}`)
        .join(', ');
      return `  readonly ${a.name}: (${args}) => void;`;
    })
    .join('\n');
  lines.push(`export interface ${schema.port.portType} {`);
  lines.push(`  readonly artworkUrl: (ref: ArtworkRef | null) => string;`);
  lines.push(portFields);
  lines.push('}');
  return lines.join('\n');
}

export function tsFieldType(raw: string): string {
  if (raw.endsWith('[]')) return `readonly ${tsFieldType(raw.slice(0, -2))}[]`;
  if (raw.endsWith('?')) return `${tsFieldType(raw.slice(0, -1))} | null`;
  switch (raw) {
    case 'String': return 'string';
    case 'Boolean': return 'boolean';
    case 'Int32': return 'number';
    case 'Float64': return 'number';
    case 'Millis': return 'number';
    default: return raw;
  }
}

export function tokensDeclarations(tokens: Tokens): string {
  const lines: string[] = [];
  lines.push('type LengthToken = { readonly __token: "length" }');
  lines.push('type DurationToken = { readonly __token: "duration" }');
  lines.push('type TypeToken = { readonly __token: "type" }');
  const tokenType: Record<Token['kind'], string> = {
    length: 'LengthToken',
    duration: 'DurationToken',
    type: 'TypeToken',
  };
  const categories = Object.entries(tokens.tokens).map(([category, byName]) => {
    const members = Object.entries(byName)
      .map(([name, t]) => `    ${name}: ${tokenType[t.kind]}`)
      .join(';\n');
    return `  ${category}: {\n${members};\n  }`;
  });
  lines.push(`declare const tokens: {\n${categories.join(',\n')};\n}`);
  lines.push('declare function derived<T>(expr: () => T): { readonly value: T }');
  lines.push('declare function state<T>(initial: T): { readonly value: T; readonly set: (value: T) => void }');
  return lines.join('\n');
}

export function uiDeclarations(): string {
  return [
    "import type { ArtworkRef, SectionUi } from '@plasma/schema';",
    // Размещение слота в Box-родителе (задача 199e: герой, подпись карточки).
    'export type Align = "topStart" | "topCenter" | "topEnd" | "centerStart" | "center" | "centerEnd" | "bottomStart" | "bottomCenter" | "bottomEnd";',
    'export declare const Screen: (props: { readonly id: string; readonly children?: JSX.Element | JSX.Element[] }) => JSX.Element;',
    'export declare const Column: (props: { readonly gap: LengthToken; readonly align?: Align; readonly width?: LengthToken; readonly paddingStart?: LengthToken; readonly paddingTop?: LengthToken; readonly children?: JSX.Element | JSX.Element[] }) => JSX.Element;',
    'export declare const Row: (props: { readonly gap: LengthToken; readonly children?: JSX.Element | JSX.Element[] }) => JSX.Element;',
    'export declare const NavRail: (props: { readonly selected: SectionUi; readonly onSelect: () => void }) => JSX.Element;',
    'export declare const Backdrop: (props: { readonly asset: ArtworkRef | null; readonly preset: "hero"; readonly fade: DurationToken; readonly dwell?: DurationToken; readonly crossfade?: DurationToken }) => JSX.Element;',
    'export declare const Scrim: (props: { readonly preset: "heroLeft" | "heroBottom" | "rail" | "menu" | "cardCaption"; readonly visible?: boolean }) => JSX.Element;',
    // children опционален: TS не связывает JSX-дочерние выражения с пропом-функцией;
    // наличие слота проверяет обход (PX009).
    'export declare const LazyColumn: <T>(props: { readonly id: string; readonly items: readonly T[]; readonly keyBy: keyof T & string; readonly paddingTop?: LengthToken; readonly paddingStart?: LengthToken; readonly paddingBottom?: LengthToken; readonly gap?: LengthToken; readonly scrollTo?: number; readonly children?: (item: T) => JSX.Element }) => JSX.Element;',
    'export declare const LazyRow: <T>(props: { readonly id: string; readonly items: readonly T[]; readonly keyBy: keyof T & string; readonly gap?: LengthToken; readonly paddingEnd?: LengthToken; readonly children?: (item: T) => JSX.Element }) => JSX.Element;',
    'export declare const Focusable: (props: { readonly focusId: string; readonly onPress: () => void; readonly children?: JSX.Element | JSX.Element[] }) => JSX.Element;',
    'export declare const Text: (props: { readonly value: string; readonly style: TypeToken; readonly maxLines?: number; readonly align?: Align; readonly padding?: LengthToken }) => JSX.Element;',
    'export declare const Image: (props: { readonly asset: ArtworkRef | null; readonly alt: string; readonly size: LengthToken; readonly placeholder: "skeleton"; readonly fade: DurationToken }) => JSX.Element;',
    'export declare const ContentState: (props: { readonly phase: "loading" | "error" | "empty"; readonly message?: string; readonly onRetry?: () => void }) => JSX.Element;',
    'export declare const Button: (props: { readonly focusId: string; readonly label: string; readonly enabled?: boolean; readonly onPress: () => void }) => JSX.Element;',
  ].join('\n');
}

export function globalsDeclarations(tokens: Tokens): string {
  return [
    tokensDeclarations(tokens),
    'declare namespace JSX {',
    '  interface Element { readonly __plasmaNode: 1 }',
    '  interface IntrinsicElements {}',
    '}',
  ].join('\n');
}

// --- Таблицы для генераторов ---

export function kotlinFieldType(raw: string): string {
  if (raw.endsWith('[]')) return `List<${kotlinFieldType(raw.slice(0, -2))}>`;
  if (raw.endsWith('?')) return `${kotlinFieldType(raw.slice(0, -1))}?`;
  switch (raw) {
    case 'String': return 'String';
    case 'Boolean': return 'Boolean';
    case 'Int32': return 'Int';
    case 'Float64': return 'Double';
    case 'Millis': return 'Long';
    default: return raw; // ArtworkRef, запись, вариант, enum
  }
}

export function tsFieldTypeForDom(raw: string): string {
  return tsFieldType(raw);
}