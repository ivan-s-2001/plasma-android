/** The one live connection: API bound to the A54 client, cache and invalidation fan-out. */
import { RemoteRequestError } from '../client';
import { onRemoteEvent, onRemoteInvalidate, remote } from '../remote';
import { createApi } from './api';
import { PreparationController } from './preparation';
import { cached, Controller } from './store';

export const cache = remote.cache;
/** Belongs to the profile like every other controller: a switch drops it with the cache. */
export const preparation = () => cached(cache, 'preparation', () => new PreparationController({
  operation: id => remote.operation(id),
  gone: error => error instanceof RemoteRequestError && error.error.code === 'NOT_FOUND',
}));
export const api = createApi(remote, undefined, undefined, (type, operationId) => {
  if (type === 'play.auto' || type === 'play.release') preparation().accept(operationId);
});
onRemoteInvalidate(domains => cache.forEach(value => { if (value instanceof Controller) value.invalidate(domains); }));
onRemoteEvent(event => {
  if (event.type === 'operation.progress' || event.type === 'operation.done') preparation().apply(event.data.operation);
});
