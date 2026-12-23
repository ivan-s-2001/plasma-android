// Головные тесты прототипа (nsh/test): рендер главной из стаб-фикстуры,
// D-pad-маршрутизация и маркеры CONTRACT §4 через host-канал (app.host.posts()).
// Картинки стабятся заглушкой (не изображения) — постеры остаются скелетонами;
// READY home по ним не проверяется здесь (проверяется смоуком на эмуляторе).
import { expect, open, test } from "nsh/test";

const FIXTURE = {
  rows: [
    {
      id: "r0",
      title: "Ряд тестовый",
      items: [
        { id: "r0i0", title: "Гавань № 33", year: 2004, rating: 5.6, overview: "Аннотация героя.", poster: "posters/r0i0.jpg", backdrop: "backdrops/r0i0.jpg" },
        { id: "r0i1", title: "Вторая карточка", year: 2005, rating: 6.1, overview: "Аннотация второй.", poster: "posters/r0i1.jpg", backdrop: "backdrops/r0i1.jpg" },
      ],
    },
  ],
};

function stubNetwork() {
  return {
    "*": (req: { url: string }) =>
      req.url.endsWith("data.json")
        ? { status: 200, body: FIXTURE }
        : { status: 200, body: "заглушка" },
  };
}

/** Сообщения маркеров, которые приложение отправлено через host.post("proto.log"). */
function postedMsgs(app: Awaited<ReturnType<typeof open>>): string[] {
  return app.host.posts().map((p) => (p.data as { msg?: string } | null)?.msg ?? "");
}

test("главная рендерится из фикстуры, D-pad и маркеры работают", async () => {
  const app = await open("./App.tsx", {
    platform: "linux",
    width: 960,
    height: 540,
    network: stubNetwork(),
    host: { params: { baseUrl: "http://proto.test/" }, handlers: { "proto.log": () => {} } },
  });
  await app.wait(2000);

  // Главная: герой-текст фокусированного r0i0, заголовок ряда.
  expect(app.texts().join(" ")).toContain("Гавань № 33");
  expect(app.texts().join(" ")).toContain("Ряд тестовый");

  // Первичный фокус r0i0 (программный, после загрузки фикстуры).
  expect(postedMsgs(app)).toContain("FOCUS r0i0");

  // Headless-движок доставляет сырые клавиши только на ключевой фокус
  // (критический путь в nsh-testing/src/headless/keyboard.rs); Tab ставит
  // ключевой фокус, дальше клавиши баблятся до корневого onKeyDown.
  // На Android маршрутизирует платформа (KeyDispatch.java + captureKeys) —
  // там проверяет measure.py.
  await app.keyboard.press("tab");
  await app.wait(300);

  // ArrowRight: фокус на r0i1 — FOCUS-маркер через rAF; герой-текст обновился
  // (рейтинг 6.1 — только у r0i1; заголовок карточки совпадает с текстом героя).
  await app.keyboard.press("arrowright");
  await app.wait(1000);
  expect(postedMsgs(app)).toContain("FOCUS r0i1");
  expect(app.texts().join(" ")).toContain("рейтинг 6.1");

  // Enter: детали — READY details маркер.
  await app.keyboard.press("enter");
  await app.wait(1000);
  expect(app.texts().join(" ")).toContain("Смотреть");
  expect(postedMsgs(app)).toContain("READY details r0i1");

  // Back: главная — BACK home маркер.
  await app.back();
  await app.wait(1000);
  expect(postedMsgs(app)).toContain("BACK home r0i1");
});

test("без сети показывает ошибку загрузки фикстуры", async () => {
  const app = await open("./App.tsx", {
    platform: "linux",
    width: 960,
    height: 540,
    network: { "*": { error: "нет сети" } },
    host: { params: { baseUrl: "http://proto.test/" }, handlers: { "proto.log": () => {} } },
  });
  await app.wait(3000);
  expect(app.texts().join(" ")).toContain("Не удалось загрузить фикстуру");
});