import solid from '@solidjs/vite-plugin';
import { fileURLToPath } from 'node:url';
import { createServer, type ViteDevServer } from 'vite';
import { afterAll, beforeAll, describe, expect, it, vi } from 'vitest';

describe('ServerCard rendering', () => {
  let server: ViteDevServer;
  let draw: (props: object) => Promise<string>;

  beforeAll(async () => {
    server = await createServer({
      configFile: false,
      root: fileURLToPath(new URL('../../..', import.meta.url)),
      appType: 'custom',
      logLevel: 'silent',
      plugins: [solid({ ssr: true })],
      server: { middlewareMode: true, hmr: false, ws: false },
    });
    const web = await server.ssrLoadModule('@solidjs/web');
    const core = await server.ssrLoadModule('solid-js');
    vi.stubGlobal('localStorage', { getItem: () => 'ru' });
    draw = async props => {
      const { ServerCard } = await server.ssrLoadModule('/src/screens/search-servers/SearchServersScreen.tsx');
      return web.renderToString(() => core.createComponent(ServerCard, props));
    };
  }, 30_000);

  afterAll(async () => {
    vi.unstubAllGlobals();
    await server?.close();
  });

  it('renders the dialog with enabled switch and actions for an own server', async () => {
    const html = await draw({
      server: { id: 'own.1', name: 'Пользовательский сервер Jackett', url: 'http://192.0.2.10:9117/', serverType: 'JACKETT', builtin: false, enabled: true, position: 0, keyStatus: { set: true } },
      total: 2,
      onClose: () => {},
      onDelete: () => {},
    });
    expect(html).toContain('role="dialog"');
    expect(html).toContain('role="switch"');
    expect(html).toContain('aria-checked="true"');
    expect(html).toContain('Проверить сейчас');
    expect(html).toContain('Удалить');
  });
});
