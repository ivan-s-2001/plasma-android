/** The search-server controllers of the live connection; like every other, they die with the profile. */
import { api, cache } from '../../components/session';
import { cached } from '../../components/store';
import { AddServerController } from './add';
import { SearchServersController } from './logic';

export const searchServersController = () => cached(cache, 'settings:search-servers', () => new SearchServersController(api));
export const addServerController = () => cached(cache, 'settings:search-add', () => new AddServerController(api));