// Frontend компилятора (раздел 5.1 исследования): стек oxc (задача 199c,
// решение владельца 2026-12-19). oxc-parser разбирает .tsx в TS-ESTree AST —
// основной обход JSX и построение IR; tsrs/sync даёт семантические и
// синтаксические диагностики (PX-маппинг) и позиции строк. Узлы сопоставляются
// по смещениям start/end (проверено: смещения oxc и tsrs совпадают побайто).
// Компилятор читает исходники как данные и никогда их не выполняет.

import { readFileSync } from 'node:fs';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { parseSync } from 'oxc-parser';
import { API } from 'tsrs/sync';
import type { Component, Diagnostic, Expr, Local, Module, UiNode } from './ir.ts';
import type { Schema, Tokens } from './schema.ts';
import { globalsDeclarations, kotlinFieldType, lookupToken, schemaDeclarations, uiDeclarations } from './schema.ts';

export interface FrontendResult {
  module: Module;
  diagnostics: Diagnostic[];
}

// Реестр примитивов (тестовая матрица 8.1).
const PRIMITIVES = new Set([
  'Screen', 'Column', 'Row', 'NavRail', 'Backdrop', 'Scrim',
  'LazyColumn', 'LazyRow', 'Focusable', 'Text', 'Image', 'ContentState', 'Button',
]);

// 'align' — литерал размещения слота (проверка типов — TS-диагностики по
// объявлению Align); 'bool' — булево выражение (типы проверяет tsrs).
type PropKind = 'string' | 'number' | 'boolean' | 'token' | 'handler' | 'keyBy' | 'literalString' | 'asset' | 'items' | 'align' | 'bool';

const PROP_KINDS: Record<string, Record<string, PropKind>> = {
  Screen: { id: 'string' },
  Column: { gap: 'token', align: 'align', width: 'token', paddingStart: 'token', paddingTop: 'token' },
  Row: { gap: 'token' },
  NavRail: { selected: 'string', onSelect: 'handler' },
  Backdrop: { asset: 'asset', preset: 'literalString', fade: 'token', dwell: 'token', crossfade: 'token' },
  Scrim: { preset: 'literalString', visible: 'bool' },
  LazyColumn: { id: 'string', items: 'items', keyBy: 'keyBy', paddingTop: 'token', paddingStart: 'token', paddingBottom: 'token', gap: 'token', scrollTo: 'number' },
  LazyRow: { id: 'string', items: 'items', keyBy: 'keyBy', gap: 'token', paddingEnd: 'token' },
  Focusable: { focusId: 'string', onPress: 'handler' },
  Text: { value: 'string', style: 'token', maxLines: 'number', align: 'align', padding: 'token' },
  Image: { asset: 'asset', alt: 'string', size: 'token', placeholder: 'literalString', fade: 'token' },
  ContentState: { phase: 'literalString', message: 'string', onRetry: 'handler' },
  Button: { focusId: 'string', label: 'string', enabled: 'boolean', onPress: 'handler' },
};

const FORBIDDEN_GLOBALS = new Set([
  'fetch', 'XMLHttpRequest', 'localStorage', 'document', 'window',
  'setTimeout', 'setInterval', 'clearTimeout', 'clearInterval', 'requestAnimationFrame',
  'navigator', 'alert',
]);

const ALLOWED_IMPORTS = new Set(['@plasma/ui', '@plasma/schema']);

// Арифметические бинарные операции вне диалекта (PX005).
const ARITH_BINARY_OPS = new Set(['+', '-', '*', '/', '**', '%']);

// Конструкции-выражения вне диалекта (PX005).
const FORBIDDEN_EXPR_TYPES = new Set(['AwaitExpression', 'ClassExpression', 'NewExpression']);

// Конструкции-операторы вне диалекта (PX005) в теле компонента.
const FORBIDDEN_STATEMENT_TYPES = new Set([
  'ClassDeclaration', 'ForStatement', 'ForOfStatement', 'ForInStatement',
  'WhileStatement', 'DoWhileStatement', 'TryStatement', 'ThrowStatement',
  'LabeledStatement', 'BreakStatement', 'ContinueStatement',
]);

// Generic-обход всех узлов ESTree (включая массивы детей); для файловых проверок.
function walkNodes(root: unknown, visit: (node: Record<string, any>) => void): void {
  const stack: unknown[] = [root];
  while (stack.length > 0) {
    const cur = stack.pop();
    if (cur === null || typeof cur !== 'object') continue;
    if (Array.isArray(cur)) {
      for (const item of cur) stack.push(item);
      continue;
    }
    const node = cur as Record<string, any>;
    if (typeof node.type === 'string') visit(node);
    for (const key of Object.keys(node)) {
      if (key === 'loc' || key === 'range') continue;
      const value = node[key];
      if (value !== null && typeof value === 'object') stack.push(value);
    }
  }
}

function stringLiteralValue(node: unknown): string | null {
  const n = node as Record<string, any> | null;
  return n?.type === 'Literal' && typeof n.value === 'string' ? n.value : null;
}

class Walk {
  readonly diags: Diagnostic[] = [];
  readonly file: string;
  readonly program: Record<string, any>;
  readonly sourceText: string;
  readonly sourceFile: { getLineAndCharacterOfPosition(pos: number): { line: number; character: number } };
  readonly schema: Schema;
  readonly tokens: Tokens;
  readonly localDefs: Local[] = [];
  readonly locals = new Set<string>();
  readonly focusIds = new Set<string>();
  focusDepth = 0;

  constructor(
    file: string,
    program: Record<string, any>,
    sourceText: string,
    sourceFile: { getLineAndCharacterOfPosition(pos: number): { line: number; character: number } },
    schema: Schema,
    tokens: Tokens,
  ) {
    this.file = file;
    this.program = program;
    this.sourceText = sourceText;
    this.sourceFile = sourceFile;
    this.schema = schema;
    this.tokens = tokens;
  }

  diag(code: string, message: string, pos: number): void {
    const { line, character } = this.sourceFile.getLineAndCharacterOfPosition(Math.min(pos, this.sourceText.length));
    this.diags.push({ file: this.file, line: line + 1, column: character + 1, code, message });
  }

  // --- Импорты ---

  checkImports(): void {
    const body = (this.program.body ?? []) as Record<string, any>[];
    for (const stmt of body) {
      if (stmt.type === 'ImportDeclaration') {
        const spec = stringLiteralValue(stmt.source);
        if (spec !== null && !ALLOWED_IMPORTS.has(spec)) {
          const pos = (stmt.source as Record<string, any>)?.start ?? 0;
          this.diag('PX001', 'Разрешён только статический импорт из Plasma UI API, схемы и компонентов диалекта.', pos);
        }
      }
      if (stmt.type === 'TSImportEqualsDeclaration') {
        this.diag('PX001', 'Разрешён только статический импорт из Plasma UI API, схемы и компонентов диалекта.', (stmt.start ?? 0) as number);
      }
    }
    // require() и динамический import() в любом месте.
    walkNodes(this.program.body, (node) => {
      if (node.type === 'CallExpression') {
        const callee = node.callee as Record<string, any> | undefined;
        if (callee?.type === 'Identifier' && callee.name === 'require') {
          this.diag('PX001', 'Разрешён только статический импорт из Plasma UI API, схемы и компонентов диалекта.', (node.start ?? 0) as number);
        }
      }
      if (node.type === 'ImportExpression') {
        this.diag('PX001', 'Разрешён только статический импорт из Plasma UI API, схемы и компонентов диалекта.', (node.start ?? 0) as number);
      }
    });
  }

  // --- Запрещённые конструкции по всему файлу ---

  checkForbiddenSyntax(): void {
    if (this.sourceText.includes('@ts-ignore')) {
      this.diag('PX003', 'Обход проверки типов в TSX запрещён.', 0);
    }
    walkNodes(this.program.body, (node) => {
      if (node.type === 'TSAsExpression' || node.type === 'TSNonNullExpression') {
        this.diag('PX003', 'Обход проверки типов в TSX запрещён.', (node.start ?? 0) as number);
      }
      // oxc: `any`/`unknown` — самостоятельные TypeNode (TSAnyKeyword/TSUnknownKeyword).
      if (node.type === 'TSAnyKeyword' || node.type === 'TSUnknownKeyword') {
        this.diag('PX003', 'Обход проверки типов в TSX запрещён.', (node.start ?? 0) as number);
      }
      if (node.type === 'Identifier' && FORBIDDEN_GLOBALS.has(node.name as string)) {
        this.diag('PX002', 'Глобальный или платформенный API недоступен. Передайте данные через порт ядра.', (node.start ?? 0) as number);
      }
      if (node.type === 'BinaryExpression' && ARITH_BINARY_OPS.has(node.operator as string)) {
        this.diag('PX005', 'Конструкция вне диалекта. Используйте компонент, чистое выражение или декларативный список.', (node.start ?? 0) as number);
      }
      if (FORBIDDEN_EXPR_TYPES.has(node.type as string)) {
        this.diag('PX005', 'Конструкция вне диалекта. Используйте компонент, чистое выражение или декларативный список.', (node.start ?? 0) as number);
      }
    });
  }

  // --- Интерфейс пропсов компонента ---

  checkInterface(name: string, pos: number): { name: string; rawType: string }[] | null {
    const body = (this.program.body ?? []) as Record<string, any>[];
    const iface = body.find(
      (s) => s.type === 'TSInterfaceDeclaration' && (s.id as Record<string, any> | undefined)?.name === name,
    );
    if (!iface) {
      this.diag('PX004', 'Тип не входит в диалект Plasma. Используйте тип схемы или обязательное nullable-поле.', pos);
      return null;
    }
    const members: { name: string; rawType: string }[] = [];
    const ifaceBody = iface.body as Record<string, any> | undefined;
    for (const member of (ifaceBody?.body ?? []) as Record<string, any>[]) {
      // oxc: обязательность — булев флаг `optional` (вместо postfixToken у tsrs).
      if (member.type !== 'TSPropertySignature') continue;
      if (member.optional === true) {
        this.diag('PX004', 'Тип не входит в диалект Plasma. Используйте тип схемы или обязательное nullable-поле.', (member.start ?? 0) as number);
      }
      const typeAnn = member.typeAnnotation as Record<string, any> | undefined;
      const type = typeAnn?.typeAnnotation as Record<string, any> | undefined;
      if (!type) continue;
      if (!this.typeInDialect(type)) {
        this.diag('PX004', 'Тип не входит в диалект Plasma. Используйте тип схемы или обязательное nullable-поле.', (type.start ?? 0) as number);
      }
      if (this.isDialectTypeNode(type)) {
        const key = member.key as Record<string, any> | undefined;
        members.push({
          name: key?.type === 'Identifier' ? (key.name as string) : '',
          rawType: this.sourceText.slice((type.start ?? 0) as number, (type.end ?? 0) as number),
        });
      }
    }
    return members;
  }

  private typeInDialect(type: Record<string, any>): boolean {
    if (type.type === 'Identifier') {
      const name = type.name as string;
      return this.schema.schemaTypes.has(name) || name === 'string' || name === 'boolean';
    }
    if (type.type === 'TSStringKeyword' || type.type === 'TSBooleanKeyword') return true;
    if (type.type === 'TSTypeReference') {
      const typeName = type.typeName as Record<string, any> | undefined;
      return typeName?.type === 'Identifier' && this.schema.schemaTypes.has(typeName.name as string);
    }
    if (type.type === 'TSArrayType') {
      return this.typeInDialect(type.elementType as Record<string, any>);
    }
    if (type.type === 'TSUnionType') {
      // Разрешён только T | null.
      const types = (type.types ?? []) as Record<string, any>[];
      const nullIdx = types.findIndex((t) => t.type === 'TSNullKeyword');
      if (nullIdx === -1 || types.length !== 2) return false;
      return this.typeInDialect(types[1 - nullIdx]);
    }
    return false;
  }

  private isDialectTypeNode(type: Record<string, any>): boolean {
    return type.type === 'Identifier' || type.type === 'TSArrayType' || type.type === 'TSUnionType' ||
      (type.type === 'TSTypeReference' && (type.typeName as Record<string, any> | undefined)?.type === 'Identifier');
  }

  // --- Цепочки свойств ---

  chainOf(node: Record<string, any>): { root: string; fields: string[] } | null {
    const fields: string[] = [];
    let current: Record<string, any> = node;
    while (current.type === 'MemberExpression' && current.computed !== true &&
           (current.property as Record<string, any> | undefined)?.type === 'Identifier') {
      fields.unshift((current.property as Record<string, any>).name as string);
      current = current.object as Record<string, any>;
    }
    if (current.type === 'Identifier') {
      return { root: current.name as string, fields };
    }
    return null;
  }

  // --- Выражения ---

  buildExpr(node: Record<string, any>): Expr | null {
    const span = makeSpan(this.file, node);
    switch (node.type) {
      case 'Literal': {
        const value = node.value;
        if (typeof value === 'string') return { kind: 'literal', value, span };
        if (typeof value === 'number') return { kind: 'literal', value, span };
        if (typeof value === 'boolean') return { kind: 'literal', value, span };
        // null и прочие литералы — вне диалекта (как NullKeyword в прежнем коде).
        this.diag('PX005', 'Конструкция вне диалекта. Используйте компонент, чистое выражение или декларативный список.', (node.start ?? 0) as number);
        return null;
      }
      case 'ParenthesizedExpression':
        return this.buildExpr(node.expression as Record<string, any>);
      case 'Identifier': {
        const name = node.name as string;
        if (FORBIDDEN_GLOBALS.has(name)) return null; // диагностика уже поставил checkForbiddenSyntax
        if (name === 'tokens') {
          // Голый tokens в выражении — вне диалекта.
          this.diag('PX007', 'Для свойства нужен статический токен указанного типа.', (node.start ?? 0) as number);
          return null;
        }
        return { kind: 'ref', name, span };
      }
      case 'MemberExpression': {
        const chain = this.chainOf(node);
        if (!chain) {
          this.diag('PX005', 'Конструкция вне диалекта. Используйте компонент, чистое выражение или декларативный список.', (node.start ?? 0) as number);
          return null;
        }
        if (chain.root === 'tokens') {
          const tokenPath = ['tokens', ...chain.fields];
          const token = lookupToken(this.tokens, chain.fields);
          if (!token) {
            this.diag('PX007', 'Для свойства нужен статический токен указанного типа.', (node.start ?? 0) as number);
            return null;
          }
          return { kind: 'tokenRef', path: tokenPath, span };
        }
        if (chain.root === 'p' && chain.fields[0] === 'actions' && chain.fields.length === 2) {
          return { kind: 'actionRef', action: chain.fields[1], span };
        }
        let expr: Expr = { kind: 'ref', name: chain.root, span };
        for (const field of chain.fields) {
          if (field === 'length') {
            expr = { kind: 'length', target: expr, span };
          } else if (this.locals.has(chain.root) && field === 'value') {
            expr = { kind: 'stateRead', name: chain.root, span };
          } else {
            expr = { kind: 'field', target: expr, field, span };
          }
        }
        return expr;
      }
      case 'BinaryExpression': {
        const op = node.operator as string;
        const left = this.buildExpr(node.left as Record<string, any>);
        const right = this.buildExpr(node.right as Record<string, any>);
        if (!left || !right) return null;
        if (op === '===' || op === '!==') return { kind: 'compare', op, left, right, span };
        if (op === '&&' || op === '||') return { kind: 'boolOp', op, left, right, span };
        if (op === '??') return { kind: 'coalesce', left, right, span };
        this.diag('PX005', 'Конструкция вне диалекта. Используйте компонент, чистое выражение или декларативный список.', (node.start ?? 0) as number);
        return null;
      }
      case 'UnaryExpression': {
        if (node.operator === '!') {
          const target = this.buildExpr(node.argument as Record<string, any>);
          if (!target) return null;
          return { kind: 'not', target, span };
        }
        this.diag('PX005', 'Конструкция вне диалекта. Используйте компонент, чистое выражение или декларативный список.', (node.start ?? 0) as number);
        return null;
      }
      case 'ConditionalExpression': {
        const cond = this.buildExpr(node.test as Record<string, any>);
        const whenTrue = this.buildExpr(node.consequent as Record<string, any>);
        const otherwise = this.buildExpr(node.alternate as Record<string, any>);
        if (!cond || !whenTrue || !otherwise) return null;
        return { kind: 'select', cond, whenTrue, otherwise, span };
      }
      case 'CallExpression': {
        // Вызов действия порта: p.actions.<имя>(аргументы).
        const callee = node.callee as Record<string, any> | undefined;
        if (callee?.type === 'MemberExpression') {
          const chain = this.chainOf(callee);
          if (chain && chain.root === 'p' && chain.fields[0] === 'actions' && chain.fields.length >= 2) {
            const args: Expr[] = [];
            for (const arg of (node.arguments ?? []) as Record<string, any>[]) {
              const built = this.buildExpr(arg);
              if (!built) return null;
              args.push(built);
            }
            return { kind: 'actionCall', action: chain.fields[chain.fields.length - 1], args, span };
          }
        }
        this.diag('PX005', 'Конструкция вне диалекта. Используйте компонент, чистое выражение или декларативный список.', (node.start ?? 0) as number);
        return null;
      }
      default:
        this.diag('PX005', 'Конструкция вне диалекта. Используйте компонент, чистое выражение или декларативный список.', (node.start ?? 0) as number);
        return null;
    }
  }

  // --- Обработчик: ровно один вызов действия порта ---

  checkHandler(value: Record<string, any> | undefined, pos: number): Expr | null {
    if (!value) {
      this.diag('PX008', 'Обработчик должен вызывать одно действие порта с типизированными аргументами.', pos);
      return null;
    }
    if (value.type === 'ArrowFunctionExpression') {
      let bodyExpr: Record<string, any> | null = null;
      const body = value.body as Record<string, any> | undefined;
      if (body?.type !== 'BlockStatement') {
        bodyExpr = body ?? null;
      } else {
        const stmts = (body.body ?? []) as Record<string, any>[];
        if (stmts.length === 1 && stmts[0].type === 'ExpressionStatement') {
          bodyExpr = stmts[0].expression as Record<string, any>;
        }
      }
      if (!bodyExpr) {
        this.diag('PX008', 'Обработчик должен вызывать одно действие порта с типизированными аргументами.', (value.start ?? 0) as number);
        return null;
      }
      if (bodyExpr.type === 'AwaitExpression') {
        this.diag('PX008', 'Обработчик должен вызывать одно действие порта с типизированными аргументами.', (bodyExpr.start ?? 0) as number);
        return null;
      }
      const expr = this.buildExpr(bodyExpr);
      if (expr && expr.kind === 'actionCall') return expr;
      this.diag('PX008', 'Обработчик должен вызывать одно действие порта с типизированными аргументами.', (value.start ?? 0) as number);
      return null;
    }
    this.diag('PX008', 'Обработчик должен вызывать одно действие порта с типизированными аргументами.', pos);
    return null;
  }

  // --- JSX ---

  walkJsx(el: Record<string, any>, bindings: Set<string>): UiNode | null {
    const opening = el.openingElement as Record<string, any>;
    const tag = opening.name as Record<string, any> | undefined;
    if (tag?.type !== 'JSXIdentifier') {
      this.diag('PX006', 'JSX принимает явные свойства зарегистрированного компонента Plasma.', (opening.start ?? 0) as number);
      return null;
    }
    const primitive = tag.name as string;
    if (!PRIMITIVES.has(primitive)) {
      this.diag('PX006', 'JSX принимает явные свойства зарегистрированного компонента Plasma.', (opening.start ?? 0) as number);
      return null;
    }
    const props: Record<string, Expr> = {};
    let keyBy: string | null = null;
    let itemsExpr: Expr | null = null;
    const idExpr: Expr | null = null;
    for (const attr of (opening.attributes ?? []) as Record<string, any>[]) {
      if (attr.type === 'JSXSpreadAttribute') {
        this.diag('PX006', 'JSX принимает явные свойства зарегистрированного компонента Plasma.', (attr.start ?? 0) as number);
        continue;
      }
      // oxc: имя атрибута — JSXIdentifier; значение — Literal | JSXExpressionContainer | null.
      const attrName = attr.name as Record<string, any> | undefined;
      if (attrName?.type !== 'JSXIdentifier') {
        this.diag('PX006', 'JSX принимает явные свойства зарегистрированного компонента Plasma.', (attr.start ?? 0) as number);
        continue;
      }
      const name = attrName.name as string;
      const raw = attr.value as Record<string, any> | undefined;
      const valueExpr = raw?.type === 'JSXExpressionContainer'
        ? (raw.expression as Record<string, any> | undefined)
        : raw?.type === 'Literal'
          ? raw
          : undefined;
      const pos = (attr.start ?? 0) as number;
      if (name === 'key') {
        if (valueExpr?.type === 'Literal' && typeof valueExpr.value === 'number') {
          this.diag('PX009', 'Укажите стабильный ключ элемента. Для длинного списка используйте LazyRow, LazyColumn или LazyGrid.', pos);
        }
        continue;
      }
      const kind = PROP_KINDS[primitive]?.[name];
      if (!kind) {
        this.diag('PX006', `Неизвестное свойство ${name} для компонента ${primitive}.`, pos);
        continue;
      }
      if (!valueExpr) {
        this.diag('PX006', `Свойство ${name} компонента ${primitive} обязательно.`, pos);
        continue;
      }
      switch (kind) {
        case 'token': {
          if (valueExpr.type === 'Literal') {
            this.diag('PX007', 'Для свойства нужен статический токен указанного типа.', pos);
            continue;
          }
          const chain = valueExpr.type === 'MemberExpression' ? this.chainOf(valueExpr) : null;
          if (!chain || chain.root !== 'tokens') {
            this.diag('PX007', 'Для свойства нужен статический токен указанного типа.', pos);
            continue;
          }
          const token = lookupToken(this.tokens, chain.fields);
          if (!token) {
            this.diag('PX007', 'Для свойства нужен статический токен указанного типа.', pos);
            continue;
          }
          props[name] = { kind: 'tokenRef', path: ['tokens', ...chain.fields], span: makeSpan(this.file, valueExpr) };
          break;
        }
        case 'handler': {
          const expr = this.checkHandler(valueExpr, pos);
          if (expr) props[name] = expr;
          break;
        }
        case 'keyBy': {
          const text = stringLiteralValue(valueExpr);
          if (text === null) {
            this.diag('PX009', 'Укажите стабильный ключ элемента. Для длинного списка используйте LazyRow, LazyColumn или LazyGrid.', pos);
            continue;
          }
          if (text === 'index') {
            this.diag('PX009', 'Укажите стабильный ключ элемента. Для длинного списка используйте LazyRow, LazyColumn или LazyGrid.', pos);
            continue;
          }
          keyBy = text;
          break;
        }
        case 'items': {
          const expr = this.buildExpr(valueExpr);
          if (expr) {
            itemsExpr = expr;
            props[name] = expr;
          }
          break;
        }
        case 'string': {
          if (stringLiteralValue(valueExpr) !== null || valueExpr.type === 'MemberExpression' || valueExpr.type === 'Identifier') {
            const expr = stringLiteralValue(valueExpr) !== null
              ? { kind: 'literal' as const, value: stringLiteralValue(valueExpr) as string, span: makeSpan(this.file, valueExpr) }
              : this.buildExpr(valueExpr);
            if (expr) props[name] = expr;
          } else {
            this.buildExpr(valueExpr);
          }
          break;
        }
        case 'asset': {
          const expr = this.buildExpr(valueExpr);
          if (expr) props[name] = expr;
          break;
        }
        case 'number': {
          if (valueExpr.type === 'Literal' && typeof valueExpr.value === 'number') {
            props[name] = { kind: 'literal', value: valueExpr.value as number, span: makeSpan(this.file, valueExpr) };
          } else {
            // Численное свойство может быть выражением (например, scrollTo={p.snapshot.focusRow}).
            const expr = this.buildExpr(valueExpr);
            if (expr) props[name] = expr;
          }
          break;
        }
        case 'boolean': {
          if (valueExpr.type === 'Literal' && typeof valueExpr.value === 'boolean') {
            props[name] = { kind: 'literal', value: valueExpr.value as boolean, span: makeSpan(this.file, valueExpr) };
          } else {
            this.buildExpr(valueExpr);
          }
          break;
        }
        case 'literalString': {
          const text = stringLiteralValue(valueExpr);
          if (text !== null) {
            props[name] = { kind: 'literal', value: text, span: makeSpan(this.file, valueExpr) };
          } else {
            this.buildExpr(valueExpr);
          }
          break;
        }
        case 'align': {
          // Литерал размещения; допустимые значения проверяет TS (тип Align).
          const text = stringLiteralValue(valueExpr);
          if (text !== null) {
            props[name] = { kind: 'literal', value: text, span: makeSpan(this.file, valueExpr) };
          } else {
            this.buildExpr(valueExpr);
          }
          break;
        }
        case 'bool': {
          // Булево выражение (сравнение/&&/||/!); типы проверяет tsrs.
          const expr = this.buildExpr(valueExpr);
          if (expr) props[name] = expr;
          break;
        }
      }
    }
    // focusId: статический литерал — проверка уникальности в зоне.
    const focusIdProp = props['focusId'];
    if (primitive === 'Focusable' && focusIdProp?.kind === 'literal') {
      if (this.focusIds.has(String(focusIdProp.value))) {
        this.diag('PX011', 'Зона требует уникальные цели без вложенных интерактивных элементов.', (el.start ?? 0) as number);
      } else {
        this.focusIds.add(String(focusIdProp.value));
      }
    }
    if (primitive === 'Focusable') {
      this.focusDepth++;
      if (this.focusDepth > 1) {
        this.diag('PX011', 'Зона требует уникальные цели без вложенных интерактивных элементов.', (el.start ?? 0) as number);
      }
    }
    // Дети.
    const children: UiNode[] = [];
    let slotBody: UiNode | null = null;
    let binding = '';
    const childNodes = (el.children ?? []) as Record<string, any>[];
    for (const child of childNodes) {
      if (child.type === 'JSXText') {
        if ((child.value as string).trim().length > 0) {
          this.diag('PX005', 'Конструкция вне диалекта. Используйте компонент, чистое выражение или декларативный список.', (child.start ?? 0) as number);
        }
        continue;
      }
      if (child.type === 'JSXExpressionContainer') {
        const expr = child.expression as Record<string, any> | undefined;
        // oxc: JSX-комментарий {/* ... */} — JSXExpressionContainer с JSXEmptyExpression
        // (у tsrs expression был null/undefined).
        if (!expr || expr.type === 'JSXEmptyExpression') continue;
        let body = expr.type === 'ArrowFunctionExpression' ? (expr.body as Record<string, any> | undefined) : undefined;
        while (body?.type === 'ParenthesizedExpression') body = body.expression as Record<string, any>;
        const bodyIsJsx = body?.type === 'JSXElement' ? body : null;
        if (expr.type === 'ArrowFunctionExpression' && (expr.params ?? []).length === 1 && bodyIsJsx) {
          const param = (expr.params as Record<string, any>[])[0];
          binding = param?.type === 'Identifier' ? (param.name as string) : '';
          const childBindings = new Set(bindings);
          childBindings.add(binding);
          const slot = this.walkJsx(bodyIsJsx, childBindings);
          if (slot) slotBody = slot;
        } else {
          this.diag('PX005', 'Конструкция вне диалекта. Используйте компонент, чистое выражение или декларативный список.', (child.start ?? 0) as number);
        }
        continue;
      }
      if (child.type === 'JSXElement') {
        const node = this.walkJsx(child, bindings);
        if (node) children.push(node);
      }
    }
    if (primitive === 'Focusable') this.focusDepth--;

    if (primitive === 'LazyColumn' || primitive === 'LazyRow') {
      if (!keyBy) {
        this.diag('PX009', 'Укажите стабильный ключ элемента. Для длинного списка используйте LazyRow, LazyColumn или LazyGrid.', (el.start ?? 0) as number);
        return null;
      }
      if (!itemsExpr) return null;
      if (!slotBody) return null;
      return {
        kind: 'lazyList',
        axis: primitive === 'LazyColumn' ? 'y' : 'x',
        id: idExpr ?? { kind: 'literal', value: primitive, span: makeSpan(this.file, el) },
        items: itemsExpr,
        keyField: keyBy,
        binding,
        props,
        body: slotBody,
        span: makeSpan(this.file, el),
      };
    }
    return { kind: 'element', primitive, props, children, span: makeSpan(this.file, el) };
  }

  // --- Тело компонента ---

  walkBody(statements: Record<string, any>[]): UiNode[] {
    const body: UiNode[] = [];
    let sawReturn = false;
    for (const stmt of statements) {
      if (stmt.type === 'VariableDeclaration') {
        // oxc: kind — строка 'let' | 'const' | 'var' (без флагов, как у tsrs).
        if (stmt.kind === 'let' || stmt.kind === 'var') {
          this.diag('PX005', 'Конструкция вне диалекта. Используйте компонент, чистое выражение или декларативный список.', (stmt.start ?? 0) as number);
          continue;
        }
        if (sawReturn) {
          this.diag('PX010', 'State, derived и effect объявляются в начале компонента. Эффект принимает явные зависимости и разрешённую UI-операцию без циклов.', (stmt.start ?? 0) as number);
          continue;
        }
        for (const decl of (stmt.declarations ?? []) as Record<string, any>[]) {
          const init = decl.init as Record<string, any> | undefined;
          if (!init) continue;
          const declName = decl.id as Record<string, any> | undefined;
          if (init.type === 'CallExpression' && (init.callee as Record<string, any> | undefined)?.type === 'Identifier' &&
              init.callee.name === 'derived' &&
              ((init.arguments ?? []) as Record<string, any>[]).length === 1 &&
              ((init.arguments as Record<string, any>[])[0]).type === 'ArrowFunctionExpression') {
            const arrow = (init.arguments as Record<string, any>[])[0];
            const expr = this.buildExpr(arrow.body as Record<string, any>);
            if (expr && declName?.type === 'Identifier') {
              this.locals.add(declName.name as string);
              this.localDefs.push({ kind: 'derived', name: declName.name as string, expr, span: makeSpan(this.file, init) });
            }
          } else if (init.type === 'CallExpression' && (init.callee as Record<string, any> | undefined)?.type === 'Identifier' &&
              init.callee.name === 'state') {
            // v0: state верхним уровнем не используется фикстурами — фиксируем как вне диалекта.
            this.diag('PX005', 'Конструкция вне диалекта. (v0: state/effect не входят в набор конструкций фикстур.)', (stmt.start ?? 0) as number);
          } else {
            const expr = this.buildExpr(init);
            if (expr && declName?.type === 'Identifier') {
              this.locals.add(declName.name as string);
              this.localDefs.push({ kind: 'const', name: declName.name as string, expr, span: makeSpan(this.file, init) });
            }
          }
        }
        continue;
      }
      if (stmt.type === 'IfStatement') {
        sawReturn = true;
        const test = this.buildExpr(stmt.test as Record<string, any>);
        if (!test) continue;
        const thenNode = this.returnOnly(stmt.consequent as Record<string, any> | undefined);
        if (!thenNode) continue;
        let elseNode: UiNode | null = null;
        if (stmt.alternate) {
          elseNode = this.returnOnly(stmt.alternate as Record<string, any>);
          if (!elseNode) continue;
        }
        body.push({ kind: 'if', test, whenTrue: thenNode, otherwise: elseNode, early: true, span: makeSpan(this.file, stmt) });
        continue;
      }
      if (stmt.type === 'ReturnStatement') {
        sawReturn = true;
        const node = this.returnOnly(stmt);
        if (node) body.push(node);
        continue;
      }
      if (stmt.type === 'ExpressionStatement') {
        // Проверяем на запрещённые глобалы/вызовы внутри выражения.
        this.buildExpr(stmt.expression as Record<string, any>);
        continue;
      }
      if (FORBIDDEN_STATEMENT_TYPES.has(stmt.type as string)) {
        this.diag('PX005', 'Конструкция вне диалекта. Используйте компонент, чистое выражение или декларативный список.', (stmt.start ?? 0) as number);
        continue;
      }
      this.diag('PX005', 'Конструкция вне диалекта. Используйте компонент, чистое выражение или декларативный список.', (stmt.start ?? 0) as number);
    }
    return body;
  }

  private returnOnly(stmt: Record<string, any> | undefined): UiNode | null {
    if (!stmt) return null;
    let ret: Record<string, any> | undefined;
    if (stmt.type === 'ReturnStatement') ret = stmt;
    else if (stmt.type === 'BlockStatement' && ((stmt.body ?? []) as Record<string, any>[]).length === 1 &&
             (((stmt.body as Record<string, any>[])[0]).type === 'ReturnStatement')) {
      ret = (stmt.body as Record<string, any>[])[0];
    }
    if (!ret) {
      this.diag('PX005', 'Конструкция вне диалекта. Используйте компонент, чистое выражение или декларативный список.', (stmt.start ?? 0) as number);
      return null;
    }
    const arg = ret.argument as Record<string, any> | undefined;
    if (!arg) return { kind: 'empty', span: makeSpan(this.file, ret) };
    if (arg.type === 'Literal' && arg.value === null) return { kind: 'empty', span: makeSpan(this.file, ret) };
    if (arg.type === 'TSNullKeyword') return { kind: 'empty', span: makeSpan(this.file, ret) };
    let expr = arg;
    while (expr.type === 'ParenthesizedExpression') expr = expr.expression as Record<string, any>;
    if (expr.type === 'JSXElement') {
      return this.walkJsx(expr, new Set());
    }
    this.diag('PX005', 'Конструкция вне диалекта. Используйте компонент, чистое выражение или декларативный список.', (expr.start ?? 0) as number);
    return null;
  }
}

function makeSpan(file: string, node: Record<string, any>): { file: string; start: number; end: number } {
  return { file, start: (node.start ?? 0) as number, end: (node.end ?? 0) as number };
}

// --- tsrs: API-синглтон и проект по виртуальному tsconfig (семантические диагностики) ---

// Синглтон API: один процесс `tsrs --api` на процесс компилятора, сессия
// сервера кеширует lib-файлы между снимками. Не закрывается явно: дочерний
// процесс завершается по EOF stdin при выходе родителя.
let apiSingleton: API | undefined;
function getApi(): API {
  apiSingleton ??= new API({ cwd: process.cwd() });
  return apiSingleton;
}

export function buildFrontend(entryPath: string, schema: Schema, tokens: Tokens): FrontendResult {
  const emptyResult = (): FrontendResult => ({
    module: { entry: entryPath, schemaVersion: schema.version, components: [] },
    diagnostics: [],
  });
  let sourceText: string;
  try {
    sourceText = readFileSync(entryPath, 'utf8');
  } catch {
    return emptyResult();
  }
  // oxc-parser: основной AST для обхода JSX и построения IR (синхронно).
  const parsed = parseSync(entryPath, sourceText, { lang: 'tsx' });
  const program = parsed.program as unknown as Record<string, any>;

  // Виртуальные декларации во временном каталоге: tsrs/sync читает файлы с диска.
  const dir = mkdtempSync(path.join(tmpdir(), 'plasma-frontend-'));
  try {
    writeFileSync(path.join(dir, 'globals.d.ts'), globalsDeclarations(tokens));
    writeFileSync(path.join(dir, 'ui.d.ts'), uiDeclarations());
    writeFileSync(path.join(dir, 'schema.d.ts'), schemaDeclarations(schema));
    const tsconfigPath = path.join(dir, 'tsconfig.json');
    writeFileSync(tsconfigPath, JSON.stringify({
      compilerOptions: {
        strict: true,
        noEmit: true,
        jsx: 'preserve',
        target: 'es2022',
        module: 'esnext',
        moduleResolution: 'node10',
        baseUrl: dir,
        paths: {
          '@plasma/ui': ['./ui.d.ts'],
          '@plasma/schema': ['./schema.d.ts'],
        },
        skipLibCheck: true,
      },
      include: [entryPath, path.join(dir, 'globals.d.ts')],
    }));

    const snapshot = getApi().createSnapshot({ openProjects: [tsconfigPath] });
    try {
      const project = snapshot.getConfiguredProject(tsconfigPath);
      if (!project) return emptyResult();
      const sourceFile = project.program.getSourceFile(entryPath);
      if (!sourceFile) return emptyResult();

      const diagnostics: Diagnostic[] = [];

      // TS-диагностики tsrs: часть переводим в PX, остальные сохраняются как TS…
      const tsDiags = [
        ...project.program.getSemanticDiagnostics(entryPath),
        ...project.program.getSyntacticDiagnostics(entryPath),
      ];
      // Смещения oxc и tsrs совпадают (проверено), поэтому позиции строк берём из tsrs.
      // Позиция диагностики внутри цепочки `tokens.*` → PX007 (по oxc-AST).
      const posInTokensChain = (pos: number): boolean => {
        let result = false;
        walkNodes(program.body, (node) => {
          if (result || node.type !== 'MemberExpression') return;
          let current: Record<string, any> = node;
          while (current.type === 'MemberExpression' && current.computed !== true) {
            current = current.object as Record<string, any>;
          }
          if (current.type === 'Identifier' && current.name === 'tokens') {
            const s = (node.start ?? 0) as number;
            const e = (node.end ?? 0) as number;
            if (s <= pos && pos <= e) result = true;
          }
        });
        return result;
      };
      for (const d of tsDiags) {
        const message = d.text;
        const pos = d.pos;
        let code = `TS${d.code}`;
        if (/LengthToken|DurationToken|TypeToken/.test(message) || posInTokensChain(pos)) {
          code = 'PX007';
        }
        const { line, character } = sourceFile.getLineAndCharacterOfPosition(Math.min(pos, sourceText.length));
        diagnostics.push({ file: entryPath, line: line + 1, column: character + 1, code, message });
      }

      const walk = new Walk(entryPath, program, sourceText, sourceFile, schema, tokens);
      walk.checkImports();
      walk.checkForbiddenSyntax();

      // Один экспортируемый компонент-функция с одним параметром-интерфейсом.
      const body = (program.body ?? []) as Record<string, any>[];
      const exported = body.filter(
        (s) => s.type === 'ExportNamedDeclaration' && (s.declaration as Record<string, any> | undefined)?.type === 'FunctionDeclaration',
      );
      // Предпроход: имена локальных объявлений до обхода тела (ссылки `empty.value`).
      if (exported.length === 1) {
        const fn = exported[0].declaration as Record<string, any>;
        const fnBody = fn.body as Record<string, any> | undefined;
        for (const stmt of (fnBody?.body ?? []) as Record<string, any>[]) {
          if (stmt.type === 'VariableDeclaration') {
            for (const decl of (stmt.declarations ?? []) as Record<string, any>[]) {
              if (decl.id?.type === 'Identifier') walk.locals.add(decl.id.name as string);
            }
          }
        }
      }

      const components: Component[] = [];
      if (exported.length !== 1) {
        walk.diag('PX005', 'Один файл содержит один экспортируемый компонент-функцию с параметром-интерфейсом.', 0);
      } else {
        // oxc: `export function F(){}` — ExportNamedDeclaration оборачивает
        // FunctionDeclaration. У tsrs узел FunctionDeclaration включает модификатор
        // `export` в свой диапазон (getStart() = позиция `export`), поэтому span и
        // позиции диагностика берём с ExportNamedDeclaration, а не с FunctionDeclaration.
        const exportDecl = exported[0];
        const fn = exportDecl.declaration as Record<string, any>;
        if (((fn.params ?? []) as Record<string, any>[]).length !== 1) {
          walk.diag('PX005', 'Компонент-функция принимает ровно один параметр-интерфейс.', (exportDecl.start ?? 0) as number);
        } else {
          const param = ((fn.params ?? []) as Record<string, any>[])[0];
          // oxc: тип параметра — param.typeAnnotation.typeAnnotation (у tsrs был param.type).
          const paramType = param?.typeAnnotation?.typeAnnotation as Record<string, any> | undefined;
          const typeIdent = paramType?.type === 'Identifier' ? paramType
            : paramType?.type === 'TSTypeReference' && (paramType.typeName as Record<string, any> | undefined)?.type === 'Identifier'
              ? paramType.typeName as Record<string, any>
              : null;
          if (typeIdent) {
            const members = walk.checkInterface(typeIdent.name as string, (typeIdent.start ?? 0) as number);
            if (members) {
              const fnBody = fn.body as Record<string, any> | undefined;
              components.push({
                name: (fn.id as Record<string, any> | undefined)?.name as string ?? 'Component',
                paramType: typeIdent.name as string,
                params: members.map((m) => ({ name: m.name, type: kotlinFieldType(m.rawType) })),
                locals: walk.localDefs,
                body: fnBody ? walk.walkBody((fnBody.body ?? []) as Record<string, any>[]) : [],
                span: makeSpan(entryPath, exportDecl),
              });
            }
          } else {
            walk.diag('PX004', 'Тип не входит в диалект Plasma. Используйте тип схемы или обязательное nullable-поле.', (exportDecl.start ?? 0) as number);
          }
        }
      }

      diagnostics.push(...walk.diags);
      return {
        module: { entry: entryPath, schemaVersion: schema.version, components },
        diagnostics: dedupeAndSort(diagnostics),
      };
    } finally {
      snapshot.dispose();
    }
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}

function dedupeAndSort(diagnostics: Diagnostic[]): Diagnostic[] {
  // Дедупликация: на одной позиции приоритет у PX-кода, TS-дубликат убираем.
  const pxPositions = new Set(diagnostics.filter((d) => d.code.startsWith('PX')).map((d) => `${d.line}:${d.column}`));
  const deduped = diagnostics.filter((d) => !(d.code.startsWith('TS') && pxPositions.has(`${d.line}:${d.column}`)));
  deduped.sort((a, b) => a.line - b.line || a.column - b.column);
  return deduped;
}