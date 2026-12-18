import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';

it('avatar colours are the profile colours of the TV', () => {
  const kotlin = readFileSync(new URL('../../../core/model/src/main/kotlin/app/plasmatv/core/model/profile/Profile.kt', import.meta.url), 'utf8');
  const colors = [...kotlin.matchAll(/(\w+)\(0xff([0-9a-f]{6})\)/gi)].map(([, name, hex]) => [name, hex.toUpperCase()]);
  expect(colors.length).toBe(8);
  const css = readFileSync(new URL('./avatar.css', import.meta.url), 'utf8');
  for (const [name, hex] of colors) {
    expect(css).toContain(`--Profile-${name}: #${hex};`);
    expect(css).toContain(`.avatar[data-color=${name}] { background: var(--Profile-${name}); }`);
  }
});
