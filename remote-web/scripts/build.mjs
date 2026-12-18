import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
const cwd = new URL('../', import.meta.url);
// Bound environment for each child, including Vite's early production detection.
const env = { ...process.env, NODE_ENV: 'production' };
for (const [script, args] of [
  ['tokens.mjs', []],
  ['../node_modules/typescript/bin/tsc', ['--noEmit']],
  ['../node_modules/vite/bin/vite.js', ['build', '--mode', 'production']],
]) execFileSync(process.execPath, [fileURLToPath(new URL(script, import.meta.url)), ...args], { cwd, env, stdio: 'inherit' });
