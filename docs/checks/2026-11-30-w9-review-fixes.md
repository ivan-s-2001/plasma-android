# Исправления ревью W9: профильная запись и ревизия настроек

> **Архив.** Исторический документ от 2026-11-30. Не нормативен: действующие правила — [пульт телефона](../15-phone-remote.md). Отменённые выводы перечислены в [решениях](../11-decisions.md#отменено).

Основание: [ревью W9](../agents/reviews/W9-a52-a53.md), коммит ревью `5d3daa5`, найден в локальной ветке без pull.

## Изменения

W9-1: `RemoteSettingsStore.writeProfile` передаёт ожидаемую ревизию в существующий `ProfileRepository.withRemoteProfile`. Проверка актуальности, получение активного ID и `SettingsRepository.setRemote` теперь выполняются под общей защитой selection/Room transaction. Проверки ProfileRepository не дублируются; его ошибки переводятся в PROFILE_CHANGED/NO_ACTIVE_PROFILE. Копия ревизии AtomicLong в мосте удалена. Валидация A53 остаётся общей для профильных и остальных настроек.

Регрессия в RemoteSettingsProbe использует составной RemoteBackendImpl и настоящий ApplicationSettingsStore: тестовый адаптер приостанавливает вызов writeProfile, ТВ переключается A → B, затем продолжает запись со старой ревизией. Проверяются PROFILE_CHANGED и неизменность языка B. Адаптер не подменяет guard или хранилище. Это проверка того же класса составного моста с внедрённой точкой ожидания; проверка ревизии ниже использует непосредственно app.remoteBackend.

W9-2: завершение команды и уведомление хранилища сравнивают зафиксированное состояние (AppSettings и локальные ключи поиска) под mutex обработчика. Базовое чтение не увеличивает ревизию; новый state учитывается один раз, отложенное уведомление той же записи повторного увеличения не вызывает. Ответ settings.update формируется после учёта записи. TV-изменения продолжают вызывать инвалидацию. Секреты из сравнения не сериализуются и не логируются.

JVM-регрессия: запись + отложенное уведомление → ровно +1, согласованность ответа/снимка/события; отдельная правка ТВ → ещё +1. Проверка реального хранилища в RemoteSettingsProbe повторяет +1 и одно событие через app.remoteBackend.

## Проверки 2026-11-30

- `git merge main`: exit 0, первый merge добавил только актуальные документы main; повтор перед финальной проверкой — Already up to date.
- `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug`: exit 0, BUILD SUCCESSFUL, 1 мин 6 с (первый прогон); финальный после правки комментария — exit 0, 31 с, BUILD SUCCESSFUL. Логи `/tmp/w9-fixes-gradle.log`, `/tmp/w9-fixes-verified.log`.
- `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:assembleDebugAndroidTest`: exit 0, BUILD SUCCESSFUL, 8 с; выполнены testDebugUnitTest и compileDebugAndroidTestKotlin. Лог `/tmp/w9-fixes-final.log`. RemoteSettingsTest: 9 тестов, failures/errors/skipped 0.
- `adb devices`: устройств до запуска нет. Собственный экземпляр: `$ANDROID_HOME/emulator/emulator -avd tv34 -read-only -no-snapshot-save -no-window -port 5596`.
- Установка APK: `adb -s emulator-5596 install -r app-tv/build/outputs/apk/debug/app-tv-debug.apk` и `adb -s emulator-5596 install -r app-tv/build/outputs/apk/androidTest/debug/app-tv-debug-androidTest.apk`: exit 0, Success.
- `adb -s emulator-5596 shell am instrument -w app.plasmatv.tv.debug.test/app.plasmatv.tv.remote.settings.RemoteSettingsProbe`: exit 0, PASS, 9,355 с; новая гонка профиля, реальный store: +1 и одно событие, прежние 14 fixture-команд, write-only и смена origin. Лог `/tmp/w9-fixes-probe.log`.
- `adb -s emulator-5596 emu kill`: exit 0, OK. `git diff --check`: exit 0. Gradle daemon не останавливался.

## Ограничения и файлы

JDK 21.0.13.1; Gradle 9.9.1; AGP 9.5.1, Kotlin 2.4.21, Coroutines 1.11.0, Room 2.8.5, Media3 1.11.1 — существующий version catalog, новых зависимостей нет. UI не менялся. Веб-тесты и RemoteBridgeProbe повторно не запускались: изменение касается записи настроек и проверено целевым probe; реальные внешние сервисы не проверялись. Физический Google TV, 4K HDR/HDR/DV/AFR → A02, не проверено.

Изменены: AppContainer.kt, RemoteBackendImpl.kt, remote/settings/ApplicationSettingsStore.kt, remote/settings/RemoteSettingsHandler.kt, RemoteSettingsTest.kt, RemoteSettingsProbe.kt и этот отчёт. Чужие untracked node_modules/package.json/pnpm-lock.yaml не изменены. Дополнительные чтения состояния для дедупликации локальные, выполняются вне главного потока; ранее выбранная модель событий-инвалидаций и их conflation сохранена.
