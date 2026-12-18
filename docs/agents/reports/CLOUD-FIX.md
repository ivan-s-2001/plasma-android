# CLOUD-FIX — согласование B2 с поведением облачных API

Дата проверки — 2026-12-14, UTC. Основание — CLOUD-PROBE от 2026-12-14, прочитан командой `git show contributor/cloud-probe-api-experiments:docs/agents/reports/CLOUD-PROBE.md`. Все сценарии CLOUD-FIX используют фейки. [Контракт B2](../../22-sync-contract.md#файловые-облака-b2)

## Что изменилось

| Пункт | Коммит | Поведение и покрытие тестами |
| --- | --- | --- |
| 1. OneDrive | `def928c1` | При первом PUT без папки адаптер получает ID приложения через GET special/approot и делает POST items/{id}/children. Фейк возвращает 400 для прежнего POST и 201 для нового. |
| 2. Потерянный ответ | `59978d46` | Drive повторяет create с тем же ID от generateIds. OneDrive повторяет PUT того же пути с conflictBehavior=fail. Яндекс запрашивает ссылку для того же пути с overwrite=false. Все три адаптера сверяют байты после 409. B2 подтверждает прежний номер при совпадении. При несовпадении повторно читает папку и один раз пытается записать полный снимок с новым номером. Тесты также проверяют, что постоянный конфликт останавливает попытки, а новый читатель получает данные после успешного повтора. |
| 3. Дубли Drive | `dcd3e323` | B2 перебирает одноимённые копии в порядке ID до первой читаемой. При уборке после полного снимка издатель удаляет свои лишние манифесты, если выбранная копия уже была видна в LIST. Тест переставляет порядок выдачи, добавляет нечитаемую копию и проверяет чужие файлы и резервную цепочку. |
| 4. Проверка записи | `3512a96d` | Drive запрашивает SHA-256 и размер. Тесты проверяют успешную сверку без скачивания, отказ при несовпадении SHA-256 или размера и контрольный GET при отсутствии SHA-256. OneDrive с quickXorHash и Яндекс без тела ответа проходят контрольный GET и отвергают несовпадающие байты. |

## Проверки

JDK 21.0.13.1, Gradle 9.9.1, Kotlin 2.4.21, OkHttp 5.5.1, AGP 9.5.1, Android SDK android-37.0, AAR nuvio-engine 0.1.8-plasma.1.

| Пункт | Команда | Код выхода | Время | Результат |
| --- | --- | ---: | ---: | --- |
| 1, красный | `./gradlew :providers:sync:onedrive:test --tests '*OneDriveStorageTest.missingNamespaceFolderIsCreatedOnceOnUpload'` | 1 | 9,504 с | `SyncFailure` на прежнем маршруте. |
| 1, зелёный | `./gradlew :providers:sync:onedrive:test` | 0 | 26,109 с | `BUILD SUCCESSFUL`. |
| 2, красный | `./gradlew :providers:sync:onedrive:test --tests '*lostUploadIsRetried*' :providers:sync:yandex-disk:test --tests '*lostUploadIsRetried*' :providers:sync:google-drive:test --tests '*retriesLostCreate*' :providers:sync:object-store:test --tests '*conflict*' --continue` | 1 | 4,594 с | Все три провайдера провалили сценарий потери ответа. Первый запуск B2 остановился на отсутствии типа ошибки для фейка. |
| 2, красный B2 | `./gradlew :providers:sync:object-store:test --tests '*conflict*'` | 1 | 1,654 с | После объявления типа ошибки оба теста B2 упали на поведении. |
| 2, первая проверка реализации | `./gradlew :providers:sync:onedrive:test :providers:sync:yandex-disk:test :providers:sync:google-drive:test :providers:sync:object-store:test --continue` | 1 | 16,371 с | Ошибка компиляции Drive. OkHttp повторил передачу по прежней подписанной ссылке Яндекса. Синтаксис исправлен, для загрузки по ссылке применяется явный повтор с новым запросом ссылки. |
| 2, промежуточный общий прогон | `./gradlew :providers:sync:onedrive:test :providers:sync:yandex-disk:test :providers:sync:google-drive:test :providers:sync:object-store:test --continue` | 1 | 14 мин 40,827 с | Пересёкся с последующими сборками в том же worktree. В Drive были `NoClassDefFoundError` и `EOFException` при завершении задачи. Прогон не использован для приёмки. |
| 2, B2 с фейком Graph | `./gradlew :providers:sync:onedrive:test --tests '*b2VerifiesTheSameNumber*'` | 0 | 11,130 с | B2 подтвердил номер 1, в облаке остался один файл. |
| 3, красный | `./gradlew :providers:sync:object-store:test --tests '*Drive duplicates*'` | 1 | 1,947 с | Результат зависел от порядка LIST. |
| 3, зелёный | `./gradlew :providers:sync:object-store:test` | 0 | 2,701 с | `BUILD SUCCESSFUL`. |
| 4, красный | `./gradlew :providers:sync:google-drive:test --tests '*checkedUploadVerifiesDriveChecksum*' :providers:sync:onedrive:test --tests '*checkedUploadRejectsDifferent*' :providers:sync:yandex-disk:test --tests '*checkedUploadRejectsDifferent*' --continue` | 1 | 2,413 с | Drive не запрашивал SHA-256. Проверки контрольного GET для OneDrive и Яндекса прошли. |
| 2–4, адресный зелёный | `./gradlew :providers:sync:google-drive:test --tests '*DriveB2FolderTest' --tests '*GoogleDriveTest' :providers:sync:onedrive:test --tests '*OneDriveStorageTest' :providers:sync:yandex-disk:test --tests '*YandexDiskStorageTest' :providers:sync:object-store:test --continue` | 0 | 6,763 с | `BUILD SUCCESSFUL`. |
| Полный гейт, первый прогон | `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin` | 1 | 14 мин 56,935 с | Gradle собрал APK, скомпилировал AndroidTest Kotlin, завершил lint и JVM-тесты приложения. Задача Drive остановилась при записи отчёта с `NoSuchFileException` для `in-progress-results-generic.bin` после пересечения с промежуточным прогоном. |
| Полный гейт, последовательный повтор | `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin` | 0 | 12 мин 40,713 с | `BUILD SUCCESSFUL`, 229 задач. Gradle повторно выполнил тесты Drive. APK, AndroidTest Kotlin и другие JVM-тесты были актуальны. |
| Ссылки | `python3 docs/agents/check-links.py docs/11-decisions.md docs/22-sync-contract.md docs/agents/reports/CLOUD-FIX.md` | 0 | 0,061 с | Ошибок ссылок нет. |

Итоговые отчёты Gradle содержат 1101 успешный JVM-тест приложения, 86 успешных тестов Drive и один пропуск калибровки, 33 успешных теста OneDrive, 30 тестов Яндекса и 12 тестов object-store. Симуляция рабочего B2 прошла все 10 000 сценариев. В lint SARIF 54 предупреждения и 0 ошибок.

## Границы проверки

Реальные облака и аккаунты в CLOUD-FIX не использовались. Эмулятор и оба телевизора не запускались. Аппаратная приёмка → A02, не проверено.

Drive дополнительно запрашивает ID для каждого создаваемого файла. Повтор с тем же адресом ограничен одной попыткой в пределах вызова. Если и её ответ потерян, B2 сохраняет резерв номера и на следующем обмене восстанавливает покрытие по видимой цепочке либо записывает новый полный снимок. У частей одноимённых манифестов самостоятельные ID. Части резервной цепочки остаются до обычной уборки по номеру.

## Изменённые файлы

- `providers/sync/onedrive` — `OneDriveStorage.kt`, `Fixtures.kt`, `OneDriveStorageTest.kt`.
- `providers/sync/yandex-disk` — `YandexDiskStorage.kt`, `Fixtures.kt`, `YandexDiskStorageTest.kt`.
- `providers/sync/google-drive` — `GoogleDrive.kt`, `GoogleDriveTest.kt`, `DriveB2FolderTest.kt`.
- `providers/sync/object-store` — `ObjectStorage.kt`, `CloudPublications.kt`, `HttpRecovery.kt`, `CloudPublicationsTest.kt`.
- [Решения](../../11-decisions.md#2026-12-1314-владелец-b2-для-файловых-облаков), [контракт](../../22-sync-contract.md#файловые-облака-b2) и этот отчёт.
