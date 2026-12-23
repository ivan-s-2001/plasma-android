// @vitest-environment happy-dom
import { render } from '@solidjs/web';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { cache } from '../../components/session';
import { fakeApi, summary, tick } from '../../components/testing';
import { setLanguage, t } from '../../i18n';
import type { SearchServerView } from '../../protocol/v1';
import { SearchServersController } from '../search-servers/logic';
import { ReleasesController } from './logic';
import ReleasesScreen from './ReleasesScreen';

const mediaKey = 'tmdb:movie:1';
const key = `releases:${mediaKey}`;
const disk: SearchServerView = { id: 'source', name: 'Диск', url: 'http://192.0.2.10:9117/', serverType: 'JACRED', builtin: false, enabled: true, position: 0, keyStatus: { set: false } };

describe('the empty releases state opens the source panel', () => {
  let container: HTMLDivElement;
  beforeEach(() => {
    setLanguage('ru');
    container = document.createElement('div');
    document.body.append(container);
  });
  afterEach(() => {
    container.remove();
    cache.delete(key);
    cache.delete(`media:${mediaKey}`);
    cache.delete('settings:search-servers');
  });

  it('the empty-state action opens the source sheet instead of searching again', async () => {
    const { api, calls } = fakeApi(type =>
      type === 'search.servers.list' ? { servers: [disk], sourceId: null }
        : type === 'releases.search' ? { items: [] }
          : type === 'catalog.details' ? { details: { media: summary(1) } }
            : undefined);
    cache.set(key, new ReleasesController(api, cache, key, mediaKey));
    cache.set('settings:search-servers', new SearchServersController(api));
    render(() => ReleasesScreen({ mediaKey }), container);
    await tick();
    const action = container.querySelector<HTMLElement>('.state button');
    expect(action).not.toBeNull();
    expect(action!.textContent).toBe(t('chooseOtherServer'));
    action!.click();
    await tick();
    const panel = container.querySelector<HTMLElement>('.panel');
    expect(panel).not.toBeNull();
    expect(panel!.getAttribute('aria-label')).toBe(t('sourceLabel'));
    expect(panel!.textContent).toContain('Диск');
    // A retry would have sent another releases.search; opening the sheet must not search.
    expect(calls.filter(call => call.type === 'releases.search')).toHaveLength(1);
  });
});