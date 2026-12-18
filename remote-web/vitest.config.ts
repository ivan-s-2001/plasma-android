import solid from '@solidjs/vite-plugin';
import { defineConfig } from 'vitest/config';

// The solid plugin compiles JSX for the test environment: DOM mode for happy-dom files,
// server mode for the rest. Screen interaction tests rely on the DOM mode; browser
// conditions make `@solidjs/web` and `solid-js` resolve to the client build there.
export default defineConfig({
  plugins: [solid()],
  resolve: { conditions: ['browser', 'production'] },
  test: { environment: 'node' },
});