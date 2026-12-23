// @vitest-environment happy-dom
import { render } from '@solidjs/web';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { cache } from '../../components/session';
import { fakeApi, tick } from '../../components/testing';
import { setLanguage } from '../../i18n';
import type { SearchServerView } from '../../protocol/v1';
import { SettingsController } from '../settings/logic';
import { SearchServersController } from './logic';
import SearchServersScreen from './SearchServersScreen';

const server = (id: string, name: string, position: number): SearchServerView =>
  ({ id, name, url: 'http://192.0.2.10:9117/', serverType: 'JACKETT', builtin: false, enabled: true, position, keyStatus: { set: false } });

describe('the queue row opens the card of the pressed server', () => {
  let container: HTMLDivElement;
  beforeEach(() => {
    setLanguage('ru');
    container = document.createElement('div');
    document.body.append(container);
  });
  afterEach(() => {
    container.remove();
    cache.delete('settings:search-servers');
    cache.delete('settings');
  });

  it('pressing a queue row opens that server card with its own data', async () => {
    const { api, calls } = fakeApi(type => type === 'search.servers.list'
      ? { servers: [server('own.a', 'Альфа', 0), server('own.b', 'Бета', 1)], sourceId: null }
      : undefined);
    cache.set('settings:search-servers', new SearchServersController(api));
    cache.set('settings', new SettingsController(api));
    render(() => SearchServersScreen(), container);
    await tick();
    const rows = [...container.querySelectorAll<HTMLButtonElement>('.server-row')];
    expect(rows).toHaveLength(2);
    rows[1].click();
    await tick();
    const panel = container.querySelector<HTMLElement>('.panel');
    expect(panel).not.toBeNull();
    expect(panel!.getAttribute('aria-label')).toBe('Бета');
    expect(panel!.querySelector('h2')!.textContent).toBe('Бета');
    expect(panel!.textContent).toContain('2-й из 2');
    expect(panel!.textContent).toContain('Не проверялся');
    // The row press must not change the queue itself.
    expect(calls.map(call => call.type)).toEqual(['search.servers.list', 'settings.schema', 'settings.get']);
  });
});