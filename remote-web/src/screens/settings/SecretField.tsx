import { Show } from 'solid-js';
import { language, t } from '../../i18n';
import type { SecretStatus, SettingField } from '../../protocol/v1';
import { local, type FieldProblem } from './fields';

export interface SecretProps {
  field: SettingField;
  status: SecretStatus | undefined;
  typed: string;
  replacing: boolean;
  problem?: FieldProblem;
  disabled?: boolean;
  onType: (value: string) => void;
  onReplace: (on: boolean) => void;
  onClear: () => void;
}

/** Write only (design system 8.16): the phone learns whether a secret is set, never its value. */
export default function SecretField(props: SecretProps) {
  const id = () => `setting-${props.field.key}`;
  const label = () => local(props.field.label, language());
  const stored = () => !!props.status?.set;
  const editing = () => !stored() || props.replacing;
  return <div class="setting setting-secret">
    <label for={id()}>{label()}</label>
    <Show when={editing()} fallback={
      <button type="button" id={id()} class="input secret-set" disabled={props.disabled} onClick={() => props.onReplace(true)}>
        <span>{t('secretSet')} · </span><b>{t('secretReplace')}</b>
      </button>}>
      <input id={id()} class="input" type="password" autocomplete="off" autocapitalize="off" spellcheck={false} maxlength="4096" placeholder="••••••••" value={props.typed}
        aria-invalid={props.problem ? 'true' : undefined} disabled={props.disabled} onInput={event => props.onType(event.currentTarget.value)} />
    </Show>
    <Show when={props.problem}>{problem => <p class="inline-error" role="alert">{t(problem())}</p>}</Show>
    <Show when={props.status?.needsReentry}><p class="field-warning">{t('secretReentry')}</p></Show>
    <p class="field-caption">{props.field.description ? local(props.field.description, language()) : t('secretCaption')}</p>
    <Show when={stored() || props.status?.needsReentry}>
      <div class="secret-actions">
        <Show when={stored() && props.replacing}><button type="button" class="link" disabled={props.disabled} onClick={() => props.onReplace(false)}>{t('cancel')}</button></Show>
        <button type="button" class="link danger" aria-haspopup="dialog" aria-label={`${t('secretClear')}: ${label()}`} disabled={props.disabled} onClick={() => props.onClear()}>{t('secretClear')}</button>
      </div>
    </Show>
  </div>;
}
