import { t, type MessageKey } from '../i18n';
import type { CommandFailure, FailureCode } from './api';

const titles: Partial<Record<FailureCode, MessageKey>> = {
  OFFLINE: 'noConnectionTitle', TIMEOUT: 'errTimeout', UNREACHABLE: 'errUnreachable',
  NOT_CONFIGURED: 'errNotConfigured', NOT_FOUND: 'errNotFound', UNSUPPORTED: 'errUnsupported',
  RATE_LIMITED: 'errRateLimited', PROFILE_CHANGED: 'errProfileChanged', NO_ACTIVE_PROFILE: 'noProfileTitle',
  CANCELLED: 'errCancelled', UNAUTHORIZED: 'errDenied',
};
export const failureTitle = (failure: CommandFailure) => t(titles[failure.code] ?? 'errGeneric');
/** The reason the TV reported, or the home-network hint when the TV is out of reach. */
export function failureText(failure: CommandFailure) {
  const retryAfterMs = failure.retryAfterMs ?? 0;
  if (failure.code === 'RATE_LIMITED' && retryAfterMs > 0) {
    const seconds = Math.ceil(retryAfterMs / 1000);
    return t('errRetryAfter').replace('{n}', String(seconds));
  }
  return failure.detail ?? (failure.code === 'OFFLINE' ? t('network') : undefined);
}
