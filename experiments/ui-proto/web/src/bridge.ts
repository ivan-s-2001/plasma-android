// Мост к Android-оболочке (CONTRACT §4): все маркеры идут через Log.i("UIPROTO", msg).
// Вне WebView (локальная разработка) — заглушка, чтобы приложение не падало.

export interface ProtoBridge {
  log(msg: string): void;
  play(url: string): void;
  pause(): void;
  seekBy(ms: number): void;
  stop(): void;
  position(): number;
  duration(): number;
  exit(): void;
}

declare global {
  interface Window {
    AndroidBridge?: ProtoBridge;
    // Оболочка передаёт клавиши D-pad как строки: DPAD_LEFT/RIGHT/UP/DOWN, Enter, Escape, Backspace.
    onProtoKey?: (key: string) => void;
  }
}

const nativeBridge = typeof window !== 'undefined' ? window.AndroidBridge : undefined;

const noop = (): void => {};

export const bridge: ProtoBridge = nativeBridge ?? {
  log: (msg: string): void => { console.log('[UIPROTO]', msg); },
  play: noop,
  pause: noop,
  seekBy: noop,
  stop: noop,
  position: (): number => 0,
  duration: (): number => 0,
  exit: noop,
};

export function log(msg: string): void {
  bridge.log(msg);
}

/**
 * Маркер FOCUS (CONTRACT §4): логируется на первом кадре, где нарисовано кольцо фокуса,
 * а не на:key-событии. Вызывать после применения класса фокуса, внутри requestAnimationFrame.
 */
export function logFocusOnNextFrame(itemId: string): void {
  requestAnimationFrame(() => {
    log(`FOCUS ${itemId}`);
  });
}