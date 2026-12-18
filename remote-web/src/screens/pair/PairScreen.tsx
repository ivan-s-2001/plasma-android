import { onSettled, Repeat, Show } from 'solid-js';
import { Spinner } from '../../components/Busy';
import logo from '../../components/plasma-logo.svg';
import { useController } from '../../components/solid';
import { t, type MessageKey } from '../../i18n';
import { CODE_LENGTH, type PairMessage } from './logic';
import { pairing } from './session';
import './pair.css';

const messages: Record<PairMessage, MessageKey> = { wrong: 'pairWrong', rotated: 'pairRotated', offline: 'pairOffline', qr: 'pairQr', incomplete: 'pairIncomplete' };

export default function PairScreen() {
  const state = useController(pairing);
  let input: HTMLInputElement | undefined;
  onSettled(() => { input?.focus({ preventScroll: true }); });
  return <main class="pair">
    <img class="pair-logo" src={logo} alt="Plasma" />
    <form onSubmit={event => { event.preventDefault(); void pairing.submit().then(() => { if (input?.isConnected) input.focus({ preventScroll: true }); }); }}>
      <div class="pair-body">
        <h1>{t('pair')}</h1>
        <p>{t('pairIntro')}</p>
        <label class="code">
          <span class="sr-only">{t('pairCodeLabel')}</span>
          {/* One real field under six drawn cells: the numeric keyboard, paste and autofill keep working. */}
          <input ref={element => { input = element; }} type="text" inputmode="numeric" autocomplete="one-time-code" pattern="[0-9]*" enterkeyhint="go"
            aria-invalid={state().message === 'wrong' ? 'true' : undefined} readonly={state().pending}
            value={state().code}
            onInput={event => { pairing.setCode(event.currentTarget.value); event.currentTarget.value = pairing.state.code; }}
            onPaste={event => { event.preventDefault(); pairing.setCode(event.clipboardData?.getData('text') ?? ''); event.currentTarget.value = pairing.state.code; }} />
          <span class="cells" aria-hidden="true">
            <Repeat count={CODE_LENGTH}>{index => <span class={['cell', { active: index === Math.min(state().code.length, CODE_LENGTH - 1) }]}>{state().code[index] ?? ''}</span>}</Repeat>
          </span>
        </label>
        <Show when={state().message}>{message => <p class="pair-error" role="alert">{t(messages[message()])}</p>}</Show>
        <p class="pair-hint">{t('pairHint')}</p>
      </div>
      <div class="pair-foot">
        <button type="submit" class="btn primary wide" disabled={state().pending}><Show when={state().pending} fallback={t('pairConnect')}><Spinner />{t('connectingTv')}</Show></button>
        <p>{t('pairCaption')}</p>
      </div>
    </form>
  </main>;
}
