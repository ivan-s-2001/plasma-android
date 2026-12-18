# A54 — веб-каркас телефона, 2026-11-30

> Исторический отчёт исходной реализации; исправления ревью, новый контракт A50
> и переход на загружаемый Node описаны в [дополнении](REPORT-A54-review.md).

Ветка `contributor/w5-a54`. Задача [A15-5](../docs/agents/tasks/A15-5.md).
Основание временного Solid 1.x: ответ координатора RUN_110E59DC40F5 на вопрос
`msg_0bf36e9f784e` (2026-11-30); целевой Solid 2.0 сохранён в спецификации, добавлен Q8.

Созданы оболочка четырёх вкладок, вложенные маршруты с browser history, RU/EN,
локальный Inter, генератор CSS из Kotlin-токенов, клиент v1 и Vite mock на A50.
Экраны — заглушки для A55/A56. Клиент сохраняет снимок при разрыве, повторяет
сетевую команду с прежним UUID, восстанавливает снимок при смене epoch/пропуске
sequence/неизвестном событии, очищает кеш профиля, предоставляет уведомления
инвалидации по ревизиям и освобождает запросы/сокеты/таймеры при dispose.

## Сборка и проверки

Проверки на хосте Linux, JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1;
Node **24.15.0**, pnpm **12.5.1**, Solid **1.9.16**, vite-plugin-solid **2.11.17**,
Vite **8.4.0**, TypeScript **7.0.2**, Vitest **5.1.2** — точные версии.
Выбран разрешённый контрактом системный Node/pnpm: инструменты доступны,
дополнительный Gradle-плагин не нужен; task проверяет версии, install использует
`--frozen-lockfile --prefer-offline --engine-strict`. При отсутствии инструментов
ошибка содержит команды установки. JVM graph от них не зависит. Gradle `--offline` передаётся в pnpm как `--offline`.

Все даты ниже — **2026-11-30**. Полные команды, exit и длительности —
[build-results.json](checks/build-results.json); логи в [checks](checks/).

| Команда | Итог | Exit | Время |
| --- | --- | --- | --- |
| `pnpm --dir remote-web install --frozen-lockfile` | lockfile без изменений | 0 | 0.24 с |
| `pnpm --dir remote-web install --frozen-lockfile --offline` | кеш после первого install | 0 | 0.141 с (pnpm) |
| `pnpm --dir remote-web test` | 116 тестов, включая mock и UUID на LAN HTTP | 0 | 13.73 с (Vitest) |
| `./gradlew :app-tv:assembleDebug --no-build-cache` | удалён только `build/remote-web/dist`, сборка №1 | 0 | 66.12 с |
| та же команда | удалён тот же output, сборка №2 | 0 | 3.54 с |
| `./gradlew :app-tv:assembleDebug` | `buildRemoteWeb UP-TO-DATE` | 0 | 1.54 с (checks/a54-extra-2.log) |
| `./gradlew :app-tv:assembleDebug --offline` | pnpm также работает offline, кеши прогреты | 0 | 8.24 с |
| `./gradlew test` | BUILD SUCCESSFUL, нет `buildRemoteWeb`/Node | 0 | 3.88 с |
| `./gradlew :app-tv:lintDebug` | BUILD SUCCESSFUL | 0 | 80.86 с |
| `python3 docs/agents/check-links.py README.md AGENTS.md docs/15-phone-remote.md` | ссылки существуют | 0 | <1 с |

Первый lint-прогон упал при упаковке build cache: отсутствовал `lint-definite.xml`
(exit 1, 2 мин 10 с; [лог](checks/a54-lint.log)). Последовательный повтор выше прошёл.
Начальные TS/тестовые ошибки исправлены до итоговых прогонов. В build-results записан промежуточный прогон 115 тестов; финальные 116 — в checks/a54-web-latest.log (exit 0).

Два чистых **веб-output** (не полные Android clean) собраны без build cache.
Сравнивался SHA-256 UTF-8 манифеста: отсортированные относительные пути файлов,
для каждого строка `<sha256>  <path>\n`. Оба результата:

```text
9473612af65ae35c3d0c75523e5ff892427b559aaf968010c578ca3dd9d6a304
```

Промежуточный каталог — `build/remote-web/dist/remote/`; манифесты обоих прогонов
в JSON; воспроизведение из корня: `python3 remote-web/checks/verify.py`. В APK проверен `assets/remote/index.html`: 7 файлов, **1 265 718 байт**
до ZIP, **525 853 байт** в ZIP. Ручных файлов в `app-tv/src/main/assets` нет.
После merge main повторены генерация токенов и оба SHA-прогона; финальный офлайн-прогон сохранил тот же манифест.

## Браузер

Orca embedded Chromium, `MOCK=1 pnpm --dir remote-web dev --port 5178`:
[скриншот 390 × 844](checks/shell-390x844.png). Проверены 360/390/430 CSS px —
горизонтального overflow нет; nav 88 px, аватар 28 px внутри цели 44 px.
Вкладка «Настройки» → browser Back возвращает «Поиск»; RU → EN меняет подписи.
Mock: позиция изменилась с 1 744 000 до 1 838 000 ms, профиль сменился на
«Другой профиль», клиент восстановил connected после десятисекундного разрыва.
Исправлена обнаруженная браузером Illegal invocation native fetch; добавлен тест.

Production preview (`pnpm --dir remote-web exec vite preview --host 127.0.0.1 --port 5179`)
открыт прямо на `/settings/profile` под CSP без unsafe-inline/unsafe-eval:
`script-src 'self'; style-src 'self'; font-src 'self'; connect-src 'self'`.
Экран отрисован, console errors нет, единственный script внешний (inline length 0);
в JS нет `eval(` / `new Function`. API preview отсутствует — offline ожидаем.

## Швы для следующих задач и ограничения

- `src/remote.ts`: общий `remote`, реактивный `remoteState`, подписки событий и
  инвалидаций (возвращают unsubscribe). `src/router.ts`: `navigate`, `currentRoute`;
  `src/i18n.ts`: словарь и независимый язык телефона. До A55/A56 только заглушки.
- A55 после сопряжения вызывает `remote.setCsrf(token)` и `remote.start()`;
  CSRF хранится только в памяти. Транспортный шов A51: клиент также читает
  `X-CSRF-Token` ответа `/api/state`, WS по умолчанию `csrf.<token>`.
  Формирование WS подпротоколов настраивается `ClientOptions.protocols`;
  A51 должен согласовать bootstrap/encoding при интеграции (A50 их не определяет).
- Переход на Solid 2: заменить compiler/plugin и точные версии/lockfile,
  сверить JSX runtime в tsconfig и `render` из `solid-js/web` в `src/main.tsx`
  (этого export нет в опубликованном 2.0.4); проверить сигналы в i18n/router/remote,
  onMount/onCleanup и сгенерированные обработчики. Router/testing-library не добавлялись.
- Настоящий сервер A51, полный поток сопряжения и экраны A55/A56 здесь не проверены.
  Эмулятор задаче не нужен и не запускался; физический Google TV, 4K HDR, Android Chrome,
  iOS Safari, гостевая LAN/IME и нагрузка ТВ → **A02, не проверено**.

## Лицензии для A10

Из sourcemap отдельной диагностической сборки (`vite build --sourcemap --outDir /tmp/a54-sourcemap`)
подтверждено: сторонний JS в bundle — только **solid-js 1.9.16**, модули
`dist/solid.js`, `web/dist/web.js`, **MIT**. MIT notice и лицензия шрифта включены
в APK (`public/licenses`). Локальные TTF скопированы без изменений из `ui/design`;
исходный notice Inter содержит OFL-1.1 и Apache-2.0. csstype 3.2.4 — только типы;
seroval/seroval-plugins 1.6.12 установлены транзитивно, но не вошли в bundle.
Vite/TypeScript/Vitest/vite-plugin-solid — инструменты сборки, в APK не входят.

## Изменённые файлы

`.gitignore`, `AGENTS.md`, `README.md`, `app-tv/build.gradle.kts`,
`docs/15-phone-remote.md`; новые файлы `remote-web/`:
package/lock/.nvmrc/tsconfig/Vite/Vitest/index, scripts tokens/mock/fixture-validator,
src client/store/router/i18n/styles/fonts/Placeholder и тесты, public/licenses,
этот отчёт и checks. A50 protocol/fixtures не изменены.
Корневые untracked `package.json`, `pnpm-lock.yaml`, `node_modules` оставлены как были.
Перед финальным коммитом выполнены `git merge main` (2952c18) и
`git merge contributor/w5-a50` (Already up to date); push не выполнялся.
