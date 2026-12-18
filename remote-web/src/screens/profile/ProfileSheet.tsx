import { createEffect, createMemo, For, onSettled, Repeat, Show, untrack } from 'solid-js';
import Avatar from '../../components/Avatar';
import { Spinner } from '../../components/Busy';
import { failureTitle } from '../../components/failure';
import { clock, fill } from '../../components/format';
import Icon from '../../components/Icon';
import Panel from '../../components/Panel';
import { hostProfile } from '../../components/profileSheet';
import { api } from '../../components/session';
import { useSheet } from '../../components/sheet';
import { useController } from '../../components/solid';
import { t } from '../../i18n';
import { remote, remoteState } from '../../remote';
import { PIN_LENGTH, ProfileController } from './logic';
import '../../components/panel.css';
import './profile.css';
import ProfileEditor from './ProfileEditor';

export function ProfileSheet(props: { onClose: () => void }) {
  const controller = new ProfileController(api, { snapshot: () => remote.state.snapshot?.profile, refresh: () => remote.refresh() });
  const state = useController(controller);
  onSettled(() => () => controller.dispose());
  const profile = () => remoteState().snapshot?.profile;
  const active = () => profile()?.activeId;
  const ready = () => { state(); profile(); return controller.ready; };
  const submit = async () => { if (await controller.submit()) props.onClose(); };
  const error = () => {
    const current = state();
    if (current.lockedMs) return fill(t('pinLocked'), { time: clock(current.lockedMs + 999) });
    const failure = current.failure;
    if (!failure || failure.code === 'PIN_LOCKED') return null;
    if (failure.code === 'PIN_INCORRECT') return t('pinWrong');
    if (failure.code === 'UNSUPPORTED') return t('profileSwitchUnsupported');
    return failureTitle(failure);
  };
  return <Panel title={t('profile')} class="profile-sheet" onClose={() => props.onClose()}>
    <p class="panel-text">{t('profileSwitchText')}</p>
    <form onSubmit={event => { event.preventDefault(); void submit(); }}>
      <ul class="profiles">
        <For each={profile()?.profiles ?? []} keyed={item => item.id}>{item => {
          const current = () => item().id === active();
          const chosen = () => state().selected === item().id && !current();
          return <li class={{ chosen: chosen() }}>
            <button type="button" class="profile-row" aria-pressed={chosen() || current() && !state().selected ? 'true' : 'false'} onClick={() => controller.select(item().id)}>
              <Avatar size="row" name={item().name} color={item().color} locked={item().hasPin} />
              <span class="profile-text"><span>{item().name}</span><Show when={current() || item().hasPin}><small>{t(current() ? 'onTvNow' : 'withPin')}</small></Show></span>
              <Show when={current()} fallback={<Show when={item().hasPin}><Icon name="lock" class="profile-lock" /></Show>}><Icon name="check" class="profile-check" /></Show>
            </button>
            <Show when={chosen() && item().hasPin}><PinField name={item().name} controller={controller} /></Show>
          </li>;
        }}</For>
      </ul>
      <Show when={error()}><p class="inline-error profile-error" role="alert">{error()}</p></Show>
      <div class="panel-actions">
        <button type="button" class="btn secondary grow" onClick={() => props.onClose()}>{t('cancel')}</button>
        <button type="submit" class="btn primary grow" disabled={!ready()} aria-busy={state().busy ? 'true' : undefined}>
          <Show when={state().busy} fallback={<Icon name="check" />}><Spinner /></Show>{t('switchProfile')}
        </button>
      </div>
    </form>
    <ProfileEditor />
  </Panel>;
}

/** One real field under four drawn cells, with the phone's digit keyboard. */
function PinField(props: { name: string; controller: ProfileController }) {
  const state = useController(untrack(() => props.controller));
  let input: HTMLInputElement | undefined;
  onSettled(() => { input?.focus({ preventScroll: true }); input?.scrollIntoView({ block: 'nearest' }); });
  return <label class="pin">
    <span>{fill(t('pinOf'), { name: props.name })}</span>
    <span class="pin-box">
      <input ref={element => { input = element; }} type="text" inputmode="numeric" pattern="[0-9]*" autocomplete="off" enterkeyhint="go"
        aria-label={fill(t('pinOf'), { name: props.name })} aria-invalid={state().failure?.code === 'PIN_INCORRECT' ? 'true' : undefined}
        readonly={state().busy || state().lockedMs > 0} value={state().pin}
        onInput={event => { props.controller.setPin(event.currentTarget.value); event.currentTarget.value = props.controller.state.pin; }} />
      <span class={['pin-cells', { wrong: state().failure?.code === 'PIN_INCORRECT' }]} aria-hidden="true">
        <Repeat count={PIN_LENGTH}>{index => <span class={['pin-cell', { active: !state().lockedMs && index === state().pin.length }]}>
          <Show when={index < state().pin.length}><span class="pin-dot" /></Show>
        </span>}</Repeat>
      </span>
    </span>
  </label>;
}

/** The one instance of the sheet, opened from the header of any tab and from the settings. */
export default function ProfileHost() {
  const sheet = useSheet<'profile'>();
  onSettled(() => hostProfile(() => sheet.show('profile')));
  // A profile changed from the TV remote (or a restarted TV) closes the sheet (docs/15).
  const owner = createMemo(() => { const snapshot = remoteState().snapshot; return snapshot ? `${snapshot.epoch}|${snapshot.profile.activeId}|${snapshot.profile.revision}` : ''; });
  createEffect(owner, (next, previous) => { if (previous !== undefined && previous !== next) sheet.close(); });
  return <Show when={sheet.open()}><ProfileSheet onClose={sheet.close} /></Show>;
}
