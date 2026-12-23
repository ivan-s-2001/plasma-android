import { createEffect, Show } from 'solid-js';
import { t } from '../i18n';
import { failureText, failureTitle } from './failure';
import Icon from './Icon';
import { launcher } from './navigate';
import { useController } from './solid';

const SHOWN_MS = 6_000;
/** Why a launch did not happen; the screen under it stays usable. */
export default function Toast() {
  const state = useController(launcher);
  createEffect(() => state().error, error => {
    if (!error) return;
    const timer = setTimeout(() => launcher.dismiss(), SHOWN_MS);
    return () => clearTimeout(timer);
  });
  return <Show when={state().error}>{error => <div class="toast" role="alert">
    <span><strong>{failureTitle(error())}</strong><Show when={failureText(error())}><span>{failureText(error())}</span></Show></span>
    <button type="button" aria-label={t('close')} onClick={() => launcher.dismiss()}><Icon name="close" /></button>
  </div>}</Show>;
}
