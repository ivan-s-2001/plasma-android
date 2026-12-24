import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';
// @ts-expect-error generator is deliberately plain Node JS, without extra runtime dependencies
import { tokens } from '../scripts/tokens.mjs';
it('generated CSS matches Kotlin tokens byte for byte', () => {
  const source = readFileSync(new URL('../../ui/design/src/main/kotlin/app/plasmatv/design/Tokens.kt', import.meta.url), 'utf8');
  expect(readFileSync(new URL('./tokens.css', import.meta.url), 'utf8')).toBe(tokens(source));
});
it('exported CSS custom property names are unique', () => {
  const css = readFileSync(new URL('./tokens.css', import.meta.url), 'utf8');
  const names = [...css.matchAll(/^\s*(--[\w-]+):/gm)].map((m) => m[1]);
  const dup = names.filter((n, i) => names.indexOf(n) !== i);
  expect([...new Set(dup)]).toEqual([]);
});
it('colliding Kotlin token names are exported per object, nothing is overwritten', () => {
  const css = tokens('object A {\n    val Gap = 22.dp\n}\nobject B { val Gap = 28.dp; val Solo = 1.dp }\n');
  expect(css).toContain('--A-Gap: 22px;');
  expect(css).toContain('--B-Gap: 28px;');
  expect(css).toContain('--Solo: 1px;');
  expect(css).not.toMatch(/--Gap:/);
});
