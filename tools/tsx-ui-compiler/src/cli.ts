// CLI генератора (раздел 8.1): --entry --schema --tokens --target --out.
// Диагностика PX останавливает генерацию до записи файлов (раздел 5.6).

import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { loadSchema, loadTokens, type Schema, type Tokens } from './schema.ts';
import { buildFrontend } from './frontend.ts';
import { emitKotlin } from './emit-kotlin.ts';
import { emitDom } from './emit-dom.ts';

function parseArgs(argv: string[]): Record<string, string> {
  const out: Record<string, string> = {};
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (!arg.startsWith('--')) continue;
    const key = arg.slice(2);
    const value = argv[i + 1];
    if (value === undefined || value.startsWith('--')) {
      console.error(`Аргумент --${key} требует значение.`);
      process.exit(2);
    }
    out[key] = value;
    i++;
  }
  return out;
}

async function main(): Promise<void> {
  const args = parseArgs(process.argv.slice(2));
  const required = ['entry', 'schema', 'tokens', 'target', 'out'];
  for (const key of required) {
    if (!args[key]) {
      console.error(`Не задан --${key}. Ожидается: ${required.map((r) => `--${r}`).join(' ')}`);
      process.exit(2);
    }
  }
  if (args.target !== 'kotlin' && args.target !== 'dom') {
    console.error(`--target: только kotlin или dom, получено ${args.target}`);
    process.exit(2);
  }
  const entry = path.resolve(args.entry);
  const schemaPath = path.resolve(args.schema);
  const tokensPath = path.resolve(args.tokens);
  const outDir = path.resolve(args.out);

  let schema: Schema;
  let tokens: Tokens;
  try {
    schema = loadSchema(schemaPath);
    tokens = loadTokens(tokensPath);
  } catch (error) {
    console.error(`Схема/токены: ${error instanceof Error ? error.message : String(error)}`);
    process.exit(2);
  }

  const result = buildFrontend(entry, schema, tokens);
  if (result.diagnostics.length > 0) {
    for (const d of result.diagnostics) {
      console.error(`${d.file}:${d.line}:${d.column} ${d.code} ${d.message}`);
    }
    process.exit(1);
  }
  if (result.module.components.length === 0) {
    console.error('Компонент не найден: один экспортируемый компонент-функцию с параметром-интерфейсом.');
    process.exit(1);
  }

  const entryText = readFileSync(entry, 'utf8');
  // Пути в картах — относительные к каталогу вывода (спецификация source map).
  const emitted = args.target === 'kotlin'
    ? emitKotlin(result.module, schema, tokens, outDir)
    : await emitDom(result.module, schema, tokens, entryText, outDir);

  mkdirSync(outDir, { recursive: true });
  const written: string[] = [];
  for (const [name, content] of Object.entries(emitted.files)) {
    writeFileSync(path.join(outDir, name), content);
    written.push(path.join(outDir, name));
  }
  for (const file of written) console.log(file);
}

await main();