import { For, Match, Show, Switch } from 'solid-js';
import { fill } from '../../components/format';
import { language, t } from '../../i18n';
import type { JsonValue, SettingField } from '../../protocol/v1';
import { controlOf, local, optionKey, optionsOf, type Draft, type FieldProblem } from './fields';

export interface FieldProps {
  field: SettingField;
  draft: Draft;
  /** The value stored on the TV, for options the schema does not list. */
  stored?: JsonValue;
  problem?: FieldProblem;
  disabled?: boolean;
  onEdit: (draft: Draft) => void;
}

/** One field of `settings.schema`, drawn by its type; secrets have their own component. */
export default function FieldControl(props: FieldProps) {
  const id = () => `setting-${props.field.key}`;
  const kind = () => controlOf(props.field);
  const label = () => local(props.field.label, language());
  const options = () => optionsOf(props.field, props.stored);
  const text = () => String(props.draft);
  const chosen = () => Array.isArray(props.draft) ? props.draft : [];
  const toggle = (key: string, on: boolean) => props.onEdit(on ? [...chosen(), key] : chosen().filter(item => item !== key));
  const invalid = () => props.problem ? 'true' : undefined;
  const described = () => props.problem ? `${id()}-problem` : undefined;
  return <div class={['setting', `setting-${kind()}`]}>
    <Switch>
      <Match when={kind() === 'switch'}>
        <button type="button" role="switch" id={id()} class="toggle-row" aria-checked={props.draft === true ? 'true' : 'false'} aria-describedby={described()} disabled={props.disabled} onClick={() => props.onEdit(props.draft !== true)}>
          <span>{label()}</span><span class="toggle" aria-hidden="true" />
        </button>
      </Match>
      <Match when={kind() === 'checks'}>
        <fieldset aria-describedby={described()} disabled={props.disabled}>
          <legend>{label()}</legend>
          <For each={options()} keyed={option => optionKey(option.value)}>{option => <label class="check-row">
            <input type="checkbox" checked={chosen().includes(optionKey(option().value))} onChange={event => toggle(optionKey(option().value), event.currentTarget.checked)} />
            <span>{local(option().label, language())}</span>
          </label>}</For>
        </fieldset>
      </Match>
      <Match when={kind() === 'select'}>
        <label for={id()}>{label()}</label>
        <select id={id()} class="input" aria-invalid={invalid()} aria-describedby={described()} disabled={props.disabled} onChange={event => props.onEdit(event.currentTarget.value)}>
          <Show when={!props.draft}><option value="" selected disabled>{t('notChosen')}</option></Show>
          <For each={options()} keyed={option => optionKey(option.value)}>{option => <option value={optionKey(option().value)} selected={props.draft === optionKey(option().value)}>{local(option().label, language())}</option>}</For>
        </select>
      </Match>
      <Match when={kind() === 'lines' || kind() === 'json'}>
        <label for={id()}>{label()}</label>
        <textarea id={id()} class={['input', { code: kind() === 'json' }]} rows="4" autocapitalize="off" autocomplete="off" spellcheck="false" value={text()}
          aria-invalid={invalid()} aria-describedby={described()} disabled={props.disabled} onInput={event => props.onEdit(event.currentTarget.value)} />
        <Show when={kind() === 'lines'}><p class="field-caption">{t('onePerLine')}</p></Show>
      </Match>
      <Match when={kind() === 'readonly'}>
        <span class="field-label">{label()}</span><span class="input readonly">{text() || '—'}</span>
      </Match>
      <Match when={true}>
        <label for={id()}>{label()}</label>
        {/* "text" even for numbers and addresses: the draft stays exactly what the person typed. */}
        <input id={id()} class="input" type="text" inputmode={kind() === 'number' ? props.field.type === 'integer' ? 'numeric' : 'decimal' : kind() === 'address' ? 'url' : 'text'}
          autocapitalize={kind() === 'text' ? undefined : 'off'} autocomplete="off" spellcheck={kind() === 'text' ? undefined : false} maxlength="4096" value={text()}
          aria-invalid={invalid()} aria-describedby={described()} disabled={props.disabled} onInput={event => props.onEdit(event.currentTarget.value)} />
        <Show when={kind() === 'number' && props.field.minimum != null && props.field.maximum != null}>
          <p class="field-caption">{fill(t('range'), { min: props.field.minimum!, max: props.field.maximum! })}</p>
        </Show>
      </Match>
    </Switch>
    <Show when={props.problem}>{problem => <p class="inline-error" id={`${id()}-problem`} role="alert">{fill(t(problem()), { min: props.field.minimum ?? '−∞', max: props.field.maximum ?? '∞' })}</p>}</Show>
    <Show when={props.field.description}>{description => <p class="field-caption">{local(description(), language())}</p>}</Show>
  </div>;
}
