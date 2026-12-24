import { Show } from 'solid-js';

export function Spinner() { return <span class="spinner" aria-hidden="true" />; }
/** Waiting for the TV, with an optional known fraction. */
export default function Busy(props: { label: string; fraction?: number | null }) {
  return <div class="busy" role="status">
    <Spinner />
    <span>{props.label}</span>
    <Show when={props.fraction != null}>
      <span class="busy-bar" role="progressbar" aria-valuemin="0" aria-valuemax="100" aria-valuenow={Math.round(props.fraction! * 100)}><span style={{ width: `${Math.round(props.fraction! * 100)}%` }} /></span>
    </Show>
  </div>;
}
