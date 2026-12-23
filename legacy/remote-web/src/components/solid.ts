import { createSignal, onSettled, type Accessor } from 'solid-js';
import type { Controller } from './store';

/** Mirrors controller state into a signal for as long as the component lives. */
export function useController<S extends object>(controller: Controller<S>): Accessor<S> {
  const [state, setState] = createSignal<S>(controller.state as Exclude<S, Function>);
  onSettled(() => {
    const stop = controller.subscribe(next => { setState(() => next); });
    setState(() => controller.state);
    return stop;
  });
  return state;
}
