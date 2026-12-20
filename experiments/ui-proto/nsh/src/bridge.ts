// Мост к Android-оболочке (CONTRACT §4): все маркеры идут через Log.i("UIPROTO", msg).
// nsh-приложение не пишет в logcat напрямую (единственный тег «nsh» жёстко зашит в
// crates/nsh-platform-android/src/logger.rs) — маркеры уходят через host-канал
// (NshView.handle("proto.log", …) в MainActivity.kt оболочки).
// Вне встроенного хоста (тесты, отладка) — консоль, чтобы приложение не падало.

import { host } from "nsh";

export function log(msg: string): void {
  try {
    host.post("proto.log", { msg });
  } catch {
    // Нет хоста (головой тест): маркер теряется, но приложение живёт.
    console.log("[UIPROTO]", msg);
  }
}

/** baseUrl из экстры запуска (оболочка: NshView.setParams). Без хоста — адрес эмулятора. */
export function launchBaseUrl(): string {
  try {
    const p = host.params.baseUrl;
    if (typeof p === "string" && p.length > 0) return p;
  } catch {
    // host.params недоступен вне хоста.
  }
  return "http://10.0.2.2:8765/";
}