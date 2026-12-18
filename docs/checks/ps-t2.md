# PS-T2 — настройки и runtime Plasma Sync

> **Архив.** Исторический документ от 2026-12-02. Не нормативен: действующие правила — [runtime](../24-sync-runtime.md), [синхронизация](../14-sync.md). Отменённые выводы перечислены в [11-decisions.md → Отменено](../11-decisions.md#отменено).

Основа: PS-T1 `5c3b702`. `git merge main` перед итоговым коммитом: exit 0, `Already up to date.` Без push и без остановки Gradle daemon.

## Изменения

- Реестр и SettingsRepository: нормализованный `sync.plasma.url` SHARED, без userinfo/query/fragment; HTTP сохраняется только при разрешении всех адресов в loopback/RFC1918/link-local/ULA. Transport повторяет проверку при каждом соединении. Чтение уже сохранённого адреса не требует DNS, работает офлайн. Адрес не дублируется локально: удаление SHARED-записи не восстанавливает устаревшую локальную копию.
- `sync.plasma.token` DEVICE, private: SettingsRepository не принимает его запись; владелец — существующий vault с Android Keystore. Смена SHARED-адреса приостанавливает старый маршрут и очищает grant, не пересылает его новому серверу.
- `sync.plasma.password` DEVICE, write-only действие пульта: `secret.set` вызывает login один раз, не пишет пароль в хранилище. Схема/ответы возвращают `set=false`, caption объясняет одноразовое использование; форма удаляет пароль после попытки, в том числе неуспешной. Долгий login не удерживает mutex снимков настроек. SYNC status наблюдает grant и runtime.
- Регистрация провайдера без `plasmaSyncEnabled`/BuildConfig-флага. Единственный watcher маршрута принадлежит SyncScheduler; пауза, ошибка обмена, detach и shutdown отменяют его. Ошибка watcher не вызывает быстрый цикл запросов; обычный опрос остаётся fallback. Отдельного foreground-сервиса нет.
- Проверка передачи/удаления адреса общим SyncCore через независимые маршруты `google-drive` и `cursor-test`; это проверка формата/схемы, не живых аккаунтов облачных провайдеров.

## Проверки 2026-12-02

| Команда / носитель | Результат | Время |
| --- | --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:assembleDebugAndroidTest` (финальный прогон) | exit 0, BUILD SUCCESSFUL; app-tv 504 tests, 0 failures; новые normalization/schema/phone/core/watcher tests проходят | 5 s (инкрементальный); предыдущий полный после изменений — 49 s, exit 0 |
| `pnpm --dir remote-web test` | exit 0; 26 файлов, 365 тестов прошли | 10.37 s |
| `/tmp/plasma-toolchain/go/bin/go build -o /tmp/pst2-server ./cmd/plasma-sync` в `../plasma-sync` | exit 0, сервер commit `099d8c3`; бинарник создан | время отдельно не замерялось |
| `python tools/check-plasma-sync.py --binary /tmp/pst2-server --serial emulator-5612 --port 18081` | exit 0; INSTRUMENTATION_CODE 0; mdnsFound=true, loginAndKeystoreRestore=true, addressEditClearsDeviceGrant=true | 14.9 s |
| `python3 docs/agents/check-links.py docs/24-sync-runtime.md providers/sync/plasma-sync/README.md` | exit 0, без вывода | <1 s |
| `git diff --check` | exit 0, без вывода | <1 s |
| `adb -s emulator-5612 emu kill` | exit 0, свой экземпляр закрыт | <1 s |

Эмулятор: сначала `adb devices` (устройств не было), SDK emulator `-list-avds` (tv28/tv34/tvnav), затем `-avd tv34 -read-only -no-snapshot-save -no-window -port 5612`. Probe вызывает NsdManager, фильтрует найденные сервисы по порту своего Go-сервера и входит по найденному адресу; запасной путь `10.0.2.2` предусмотрен, но в финальном прогоне не понадобился. Пароль генерируется снаружи, сервер/БД изолированы и удаляются; probe читает ciphertext, повторно загружает vault, проверяет devices API с восстановленным токеном и отсутствие пароля в DataStore/ответах. Ни пароли, ни токены в отчёт не входят.

Ранние прогоны: компиляция выявила package shadowing параметром `app`, затем тест точного списка SHARED-настроек потребовал обновления; исправлено, последующие прогоны зелёные. Первый запуск probe не нашёл instrumentation, следующий выявил отсутствие запущенного application; manifest и запуск Activity исправлены, итоговый воспроизводимый скрипт проходит. Эти ранние результаты не засчитаны как приёмка.

Инструменты: JDK 21.0.13.1, Gradle 9.9.1, Kotlin 2.4.21; Node 24.15.0, pnpm 12.5.1. Новых зависимостей нет.

## Ограничения и оставшееся

При непустых разных наборах данных login безопасно возвращает CONFIRMATION_REQUIRED, обмен остаётся отключённым; отдельный выбор набора в UI телефона этим изменением не добавлен, используется существующий API controller connect/confirm. Произвольные сетевые ошибки, реальные Google Drive/OneDrive/Яндекс-аккаунты и процесс kill/restart после входа отдельно не проверялись (проверено создание нового provider/vault и доступ с восстановленным grant). Ручной прогон в мобильном браузере и сравнение TV UI с макетом не выполнялись: TV-экран не менялся, веб-форма проверена тестами. Физический Google TV, 4K HDR, читаемость с дивана, HDR/DV/AFR → A02, не проверено.

Изменённые области: `SettingsRepository`, новый `PlasmaSyncSettings`, DI `AppContainer`, `PlasmaSyncController`, phone settings handler/store/validation и тесты; `SharedSchema`, `SyncProvider`, `SyncScheduler` и тесты; provider grant address/dataset watcher/README; phone SecretField/logic/tests; Android PlasmaSyncProbe и manifest; `tools/check-plasma-sync.py`; runtime-спецификация, roadmap и этот отчёт.
