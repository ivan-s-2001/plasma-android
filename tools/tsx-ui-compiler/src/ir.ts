// IR компилятора TSX-интерфейса (раздел 5.2 исследования).
// Каждый узел хранит span { file, start, end } — смещения UTF-16 в исходном
// файле. Ни один узел не хранит выполняемый текст.

export interface Span {
  file: string;
  start: number;
  end: number;
}

export type Expr =
  | { kind: 'literal'; value: string | number | boolean; span: Span }
  | { kind: 'ref'; name: string; span: Span }
  | { kind: 'field'; target: Expr; field: string; span: Span }
  | { kind: 'length'; target: Expr; span: Span }
  | { kind: 'compare'; op: '===' | '!=='; left: Expr; right: Expr; span: Span }
  | { kind: 'boolOp'; op: '&&' | '||'; left: Expr; right: Expr; span: Span }
  | { kind: 'coalesce'; left: Expr; right: Expr; span: Span }
  | { kind: 'select'; cond: Expr; whenTrue: Expr; otherwise: Expr; span: Span }
  | { kind: 'not'; target: Expr; span: Span }
  | { kind: 'tokenRef'; path: string[]; span: Span }
  | { kind: 'actionRef'; action: string; span: Span }
  | { kind: 'actionCall'; action: string; args: Expr[]; span: Span }
  | { kind: 'stateRead'; name: string; span: Span };

export type UiNode =
  | { kind: 'element'; primitive: string; props: Record<string, Expr>; children: UiNode[]; span: Span }
  | { kind: 'lazyList'; axis: 'y' | 'x'; id: Expr; items: Expr; keyField: string; binding: string; props: Record<string, Expr>; body: UiNode; span: Span }
  | { kind: 'if'; test: Expr; whenTrue: UiNode; otherwise: UiNode | null; early?: boolean; span: Span }
  | { kind: 'empty'; span: Span };

export interface Local {
  kind: 'const' | 'derived';
  name: string;
  expr: Expr;
  span: Span;
}

export interface Component {
  name: string;
  paramType: string;
  params: { name: string; type: string }[];
  locals: Local[];
  body: UiNode[];
  span: Span;
}

export interface Module {
  entry: string;
  schemaVersion: number;
  components: Component[];
}

export interface Diagnostic {
  file: string;
  line: number;
  column: number;
  code: string;
  message: string;
}

export function spanOf(file: string, start: number, end: number): Span {
  return { file, start, end };
}