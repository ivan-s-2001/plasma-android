# Повторное открытие QR подключённым телефоном

> **Архив.** Исторический документ от 2026-12-01. Не нормативен: действующие правила — [пульт телефона](../15-phone-remote.md). Отменённые выводы перечислены в [11-decisions.md → Отменено](../11-decisions.md#отменено).

Клиент перед отправкой QR-токена проверяет cookie через существующий `GET /api/state`: действующая сессия открывает исходный путь, 401 запускает сопряжение, ошибка сети сохраняет токен неиспользованным. Существующий `takePairToken` удаляет фрагмент через `history.replaceState`, сохраняя pathname и query. Сервер под mutex проверяет переданную cookie и возвращает ту же сессию, продлевая срок, без создания устройства и расходования нового QR-токена/кода.

Изменены `remote-web/src/screens/pair/{logic.ts,session.ts,logic.test.ts}`, `remote/server/src/main/kotlin/app/plasmatv/remote/server/{Sessions.kt,RemoteServer.kt}`, `remote/server/src/test/kotlin/app/plasmatv/remote/server/RemoteServerTest.kt`, `docs/15-phone-remote.md` и этот отчёт. HTTP-тест повторяет pair дважды с cookie и проверяет прежние deviceId, CSRF, cookie, одну запись и сохранение нового токена; веб-тест проверяет два GET с cookie без POST pair. Сценарии отказа сопряжения и удаления фрагмента также покрыты vitest.

Проверки 2026-12-01 (юнит/сборка, UTC):

- `JAVA_HOME=/usr/lib/jvm/java-21-openjdk ANDROID_HOME=$ANDROID_HOME ./gradlew test :app-tv:assembleDebug :app-tv:lintDebug`: exit 0, `BUILD SUCCESSFUL in 3m 21s`, 153 задачи (81 выполнена, 72 из кеша); сервер — 26 тестов без ошибок. В выводе предупреждения компилятора о deprecated API, Gradle deprecations и упаковке native-библиотек без strip; ошибок нет.
- Та же Gradle-команда после merge main: exit 0, `BUILD SUCCESSFUL in 1m 14s`, 153 задачи (20 выполнены, 8 из кеша, 125 up-to-date).
- `pnpm --dir remote-web test` с PATH к Node/pnpm из `app-tv/.gradle`: exit 0, 19:48:45, 11,50 с; 26 файлов, 364 теста. Первый прогон выявил отсутствие CSRF-заголовка в новом тестовом HTTP-ответе; тест исправлен и весь набор повторён.
- `python3 docs/agents/check-links.py docs/15-phone-remote.md`: exit 0.
- `git diff --check`: exit 0.
- `git merge main`: exit 0; первая проверка — `Already up to date`, непосредственно перед коммитом — fast-forward до `e69cb76` (A57). После этого Gradle-проверки повторены на объединённом коде.

Инструменты: JDK 21, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, Ktor 3.6.2, Node 24.15.0, pnpm 12.5.1, Solid 2.0.4, Vite 8.4.0, vitest 5.1.2. Зависимости не изменены. Чужие исходные untracked `node_modules/`, `package.json`, `pnpm-lock.yaml` в корне не изменялись и в коммит не включены.

Эмулятор tv34 и реальный браузер телефона не проверялись; визуальных изменений нет. Физический Google TV, 4K HDR → A02, не проверено. Старые дубли автоматически не удаляются; исправление предотвращает новые записи при наличии действующей cookie.
