import { createSignal, For, Show } from 'solid-js';
import { api } from '../../components/session';
import { remote, remoteState } from '../../remote';
import { asFailure } from '../../components/api';
import { failureTitle } from '../../components/failure';
import { language } from '../../i18n';
import type { Profile } from '../../protocol/v1';
import Avatar from '../../components/Avatar';

const colors = ['lavender', 'mint', 'sky', 'peach', 'rose', 'lemon', 'aqua', 'silver'];
const colorNames = ['Лавандовый', 'Мятный', 'Небесный', 'Персиковый', 'Розовый', 'Лимонный', 'Бирюзовый', 'Серебристый'];

/** Fields live only for this sheet opening; PINs are emptied after every answer. */
export default function ProfileEditor() {
  const text = (ru: string, en: string) => language() === 'ru' ? ru : en;
  const [editing, setEditing] = createSignal<Profile | 'new' | null>(null);
  const [name, setName] = createSignal('');
  const [color, setColor] = createSignal('lavender');
  const [pin, setPin] = createSignal('');
  const [busy, setBusy] = createSignal(false);
  const [error, setError] = createSignal('');
  const [confirm, setConfirm] = createSignal<'delete' | 'clear' | null>(null);
  const target = () => { const value = editing(); return value && value !== 'new' ? value : null; };
  const open = (value: Profile | 'new') => {
    setEditing(value); setName(value === 'new' ? '' : value.name); setColor(value === 'new' ? 'lavender' : value.color);
    setPin(''); setError(''); setConfirm(null);
  };
  const run = async (action: 'save' | 'delete' | 'clear') => {
    if (busy()) return;
    setBusy(true); setError('');
    try {
      const profile = target();
      if (action === 'delete' && profile) await api.run('profiles.delete', { profileId: profile.id, pin: pin() || undefined }, { confirmed: true });
      else if (action === 'clear' && profile) await api.run('profiles.clearPin', { profileId: profile.id }, { confirmed: true });
      else if (profile) await api.run('profiles.update', { profileId: profile.id, name: name().trim(), color: color(), pin: pin() || undefined }, { confirmed: true });
      else await api.run('profiles.create', { name: name().trim(), color: color() }, { confirmed: true });
      setEditing(null); await remote.refresh();
    } catch (failure) { setError(failureTitle(asFailure(failure))); }
    finally { setPin(''); setBusy(false); setConfirm(null); }
  };
  return <section class="profile-management">
    <h2>{text('Профили', 'Profiles')}</h2>
    <Show when={!editing()} fallback={<form onSubmit={event => { event.preventDefault(); void run('save'); }}>
      <label>{text('Имя', 'Name')}<input class="field" required value={name()} onInput={event => setName(event.currentTarget.value)} /></label>
      <label>{text('Цвет', 'Color')}<select class="field" value={color()} onChange={event => setColor(event.currentTarget.value)}>
        <For each={colors}>{value => <option value={value}>{language() === 'ru' ? colorNames[colors.indexOf(value)] : value}</option>}</For>
      </select></label>
      <Avatar name={name()} color={color()} size="row" />
      <Show when={target()?.hasPin}><label>{text('Текущий ПИН', 'Current PIN')}<input class="field" type="password" inputmode="numeric" autocomplete="off" maxlength={4} value={pin()} onInput={event => setPin(event.currentTarget.value.replace(/\D/g, '').slice(0, 4))} /></label></Show>
      <div class="panel-actions"><button type="button" class="btn secondary" disabled={busy()} onClick={() => { setEditing(null); setPin(''); }}>{text('Отмена', 'Cancel')}</button>
        <button class="btn primary" disabled={busy() || [...name().trim()].length < 1 || [...name().trim()].length > 20 || !!target() && target()?.name === name().trim() && target()?.color === color()}>{text('Сохранить', 'Save')}</button></div>
      <Show when={target()}><div class="panel-actions">
        <button type="button" class="btn secondary danger" disabled={busy() || (remoteState().snapshot?.profile.profiles.length ?? 0) <= 1} onClick={() => setConfirm('delete')}>{text('Удалить', 'Delete')}</button>
        <Show when={target()?.hasPin}><button type="button" class="btn secondary" disabled={busy()} onClick={() => setConfirm('clear')}>{text('Сбросить ПИН', 'Clear PIN')}</button></Show>
      </div></Show>
      <Show when={confirm()}><div role="alertdialog" aria-label={text('Подтверждение', 'Confirmation')}>
        <p>{confirm() === 'delete' ? text('Удалить профиль и его данные?', 'Delete this profile and its data?') : text('Снять ПИН без старого кода?', 'Clear PIN without the old code?')}</p>
        <button type="button" class="btn secondary" disabled={busy()} onClick={() => setConfirm(null)}>{text('Отмена', 'Cancel')}</button>
        <button type="button" class="btn secondary danger" disabled={busy()} onClick={() => void run(confirm() === 'delete' ? 'delete' : 'clear')}>{text('Подтвердить', 'Confirm')}</button>
      </div></Show>
    </form>}>
      <For each={remoteState().snapshot?.profile.profiles ?? []} keyed={item => item.id}>{item => <button type="button" class="profile-row" onClick={() => open(item())}>
        <Avatar name={item().name} color={item().color} size="row" /><span class="profile-text">{item().name}</span><span>{text('Изменить', 'Edit')}</span>
      </button>}</For>
      <button type="button" class="btn secondary" onClick={() => open('new')}>{text('Создать профиль', 'Create profile')}</button>
    </Show>
    <Show when={error()}><p class="inline-error" role="alert">{error()}</p></Show>
  </section>;
}
