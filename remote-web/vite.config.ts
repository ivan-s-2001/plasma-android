import { defineConfig } from 'vite';
import solid from '@solidjs/vite-plugin';
import { mockRemote } from './scripts/mock.ts';

export default defineConfig({
  base: '/',
  envDir: false,
  define: { 'process.env.NODE_ENV': JSON.stringify('production') },
  plugins: [solid(), ...(process.env.MOCK === '1' ? [mockRemote()] : [])],
  resolve: { conditions: ['browser', 'production'] },
  build: { modulePreload: { polyfill: false }, outDir: process.env.REMOTE_WEB_OUT || '../build/remote-web/dist/remote', emptyOutDir: true, assetsInlineLimit: 0 },
  preview: { headers: { 'Content-Security-Policy': "default-src 'self'; script-src 'self'; style-src 'self'; font-src 'self'; img-src 'self' https:; connect-src 'self'; object-src 'none'; base-uri 'none'" } },
});
