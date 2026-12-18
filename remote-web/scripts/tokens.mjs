import { readFileSync, writeFileSync } from 'node:fs';
// One exported name = one value. Names repeated in different Kotlin objects (TileGap, ProviderPlate, …)
// are exported as --Object-Name for every owner, so the cascade never overwrites a token.
export function tokens(source) {
  const owners = [...source.matchAll(/^\s*object (\w+)/gm)].map((m) => [m.index, m[1]]);
  const ownerAt = (i) => owners.filter(([at]) => at < i).at(-1)?.[1] ?? '';
  const collect = (re) => [...source.matchAll(re)].map((m) => ({ name: m[1], value: m[2], owner: ownerAt(m.index) }));
  const colors = collect(/val (\w+) = Color\(0xFF([A-Fa-f0-9]{6})\)/g);
  const sizes = collect(/val (\w+) = ([\d.]+)\.dp/g);
  const count = new Map();
  for (const t of [...colors, ...sizes]) count.set(t.name, (count.get(t.name) ?? 0) + 1);
  const css = (t, v) => `  --${count.get(t.name) > 1 ? `${t.owner}-${t.name}` : t.name}: ${v};`;
  return ':root {\n' + colors.map((t) => css(t, `#${t.value}`)).join('\n') + '\n' +
    sizes.map((t) => css(t, `${t.value}px`)).join('\n') + '\n}\n';
}
if (process.argv[1]?.endsWith('tokens.mjs')) {
  writeFileSync(new URL('../src/tokens.css', import.meta.url), tokens(readFileSync(new URL('../../ui/design/src/main/kotlin/app/plasmatv/design/Tokens.kt', import.meta.url), 'utf8')));
}
