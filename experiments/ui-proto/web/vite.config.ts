import { defineConfig } from 'vite';
import solid from '@solidjs/vite-plugin';
import { fileURLToPath } from 'node:url';

// Цель сборки — Android 9+ WebView (CONTRACT §3): es2019.
// Фикстура (data.json, картинки, video.mp4) НЕ входит в бандл: она лежит в assets
// Android-оболочки и грузится через WebViewAssetLoader.
//
// Режим tsx (задача 199f): тот же experiments/ui-proto/tsx/Home.tsx компилируется
// --target dom в build/tsx (генерация — часть сборки, см. package.json); алиасы
// ведут хост на сгенерированные файлы. Обычный режим — рукописный home.tsx;
// алиасы на заглушки, сгенерированное дерево в бандл не попадает.
const here = fileURLToPath(new URL('.', import.meta.url));

export default defineConfig(({ mode }) => {
  const tsx = mode === 'tsx';
  const gen = `${here}build/tsx`;
  const alias: Record<string, string> = tsx
    ? {
        '@proto-home-tree': `${gen}/Home.generated.tsx`,
        '@proto-home-port': `${gen}/HomePort.generated.ts`,
        '@proto-home-css': `${gen}/tokens.generated.css`,
      }
    : {
        '@proto-home-tree': `${here}src/tsx/HomeShim.tsx`,
        '@proto-home-css': `${here}src/styles.css`,
      };
  return {
    base: '/',
    plugins: [solid()],
    resolve: { alias },
    build: {
      target: 'es2019',
      outDir: tsx ? 'dist-tsx' : 'dist',
      emptyOutDir: true,
      modulePreload: { polyfill: false },
      assetsInlineLimit: 0,
    },
  };
});