# A51: отзыв при уже закрытом WebSocket

> **Архив.** Исторический документ от 2026-12-01. Не нормативен: действующие правила — [пульт телефона](../../15-phone-remote.md). Отменённые выводы перечислены в [11-decisions.md → Отменено](../../11-decisions.md#отменено).

Причина подтверждена детерминированным JVM-тестом `RevocationRaceTest`: после получения снимка сокетов первый send приостановлен через CompletableDeferred, затем канал и Job сокета явно отменены до продолжения send; запись намеренно остаётся в реестре до завершения отзыва. Используется настоящий отменённый kotlinx.coroutines Channel, интерфейс Ktor представлен тестовым proxy; reflection задаёт состояние реестра без добавления тестовых hooks в production. Sleep нет; timeout ограничивает зависание теста.

На исходном коде тест завершился с CancellationException: `./gradlew :remote:server:test --tests '*RevocationRaceTest' --console=plain`, exit 1, BUILD FAILED in 2s (лог `/tmp/a51-confirmed-red.log`). Ошибка первого сокета прерывала цикл, хотя вызывающая корутина была активна. Теперь catch проверяет currentCoroutineContext().ensureActive(): локальная отмена сокета допускает продолжение, отмена вызывающего сохраняется; finally отменяет сокет в обоих случаях.

Тест проверяет событие session.revoked и Close для второго сокета, отмену его Job, недействительность cookie, повторный revoke, пустое хранилище и распространение отмены вызывающего. 50 последовательных запусков `./gradlew :remote:server:test --tests '*RevocationRaceTest' --rerun --console=plain` 2026-12-01 19:32:35–19:33:42 +05:00: **50/50 exit 0**, 67,20 с; каждый запуск исполняет test заново. Логи `/tmp/a51-repeat-1.log`…`/tmp/a51-repeat-50.log`, результаты и длительность каждого в `/tmp/a51-50-summary.log`.

Негативные проверки из ревью усилены малыми правками: CSP с кавычкой, CR/LF и wildcard; HTTP probe удаления без confirmed, с устаревшей ревизией и проверкой неизменности снимка; отказ удаления последнего профиля, когда в исходной базе один профиль. Удаление активного профиля дополнительно не покрывалось.

Перед финальным коммитом `git merge main` → Already up to date (exit 0). Чужие untracked node_modules/package.json/pnpm-lock.yaml не затронуты; Gradle --stop не выполнялся.

Инструменты: OpenJDK 21.0.13.1, Gradle 9.9.1, Kotlin 2.4.21, Ktor 3.6.2; managed Node 24.15.0, pnpm 12.5.1.

Физический Google TV, 4K HDR, реальные телефоны, аппаратное декодирование, HDR/DV/AFR → A02, не проверено; внешние сервисы не проверялись. Регрессионный тест моделирует жизненный цикл сокета, а не воспроизводит исходный неизвестный stack trace; исходная причина единичного падения ревью по-прежнему не доказана именно тем stack trace.

## Проверки Android и итоговые проверки

Эмулятор tv34 запущен после `adb devices` и проверки отсутствия qemu-процессов: `$ANDROID_HOME/emulator/emulator -avd tv34 -port 5610 -no-window -no-audio -no-snapshot` (лог `/tmp/a51-emulator.log`); после проверки остановлен `adb -s emulator-5610 emu kill`, exit 0. Предварительно замеченный emulator-5608 исчез до начала проверки; чужие процессы не останавливались.

Установка debug APK и androidTest APK: `adb -s emulator-5610 install -r app-tv/build/outputs/apk/debug/app-tv-debug.apk` и `adb -s emulator-5610 install -r app-tv/build/outputs/apk/androidTest/debug/app-tv-debug-androidTest.apk`: обе exit 0, Success.

- `adb -s emulator-5610 shell am instrument -w -e mode profiles app.plasmatv.tv.debug.test/app.plasmatv.tv.remote.RemoteServerProbe`: 2026-12-01 19:36:48–19:37:03 +05:00, exit 0, 15,51 с, `RemoteServerProbe OK: profile create/update/delete/clearPin, confirmation and stale revision over HTTP`.
- `adb -s emulator-5610 shell am instrument -w app.plasmatv.tv.debug.test/app.plasmatv.tv.remote.RemoteServerProbe`: 2026-12-01 19:37:22–19:37:29 +05:00, exit 0, 6,05 с, `RemoteServerProbe OK: disabled, assets, pair, unauthorized, origin, CSRF, WS sequence, revoke, disable`.

Логи `/tmp/a51-probe.log`, `/tmp/a51-base-probe.log`; JUnit XML после общего прогона: 131 файл, 794 tests, 0 failures/errors, 4 skipped (live). `git diff --check` и `python3 docs/agents/check-links.py docs/checks/w11-a51race/README.md`: exit 0, менее 1 с.

Изменённые файлы: RemoteServer.kt, новый RevocationRaceTest.kt, ContentSecurityPolicyTest.kt в remote/server; RemoteServerProbe.kt в app-tv/androidTest; этот отчёт. Публичный протокол не меняется.

Общая команда `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:assembleDebugAndroidTest --console=plain`: 2026-12-01 19:33:47–19:38:36 +05:00, exit 0, 288,78 с, BUILD SUCCESSFUL; 187 задач: 98 executed, 86 from cache, 3 up-to-date. remote/server:test и app-tv:testDebugUnitTest исполнены; лог `/tmp/a51-checks.log`, сводка `/tmp/a51-checks-summary.log`; lint HTML/SARIF в app-tv/build/reports. Предупреждения Gradle о deprecated features и Java deprecated API не являются падениями.
