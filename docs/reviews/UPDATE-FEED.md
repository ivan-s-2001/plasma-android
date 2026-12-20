# 205 · UPDATE-FEED

Проверка 2026-12-20. База `main` на `0ac14d67`, ветка `update-feed`, изменение приложения `6d2b0c98`. Версия `appVersion` — `1.1.1`.

## Что сделано

1. Проверка выпуска читает `update.json` и `update.json.sig` последовательно с Pages и jsDelivr. Если подписанная копия недоступна или отклонена, выполняется прежний запрос к GitHub Releases API. Использованы общий загрузчик с HTTPS, запретом редиректов и лимитом 1 МиБ на файл, встроенный ключ манифеста служб и общий механизм проверки и анти-отката. Копия в отдельном DataStore служит нижней границей `issued` после перезапуска. Сетевые запросы не запускаются наперегонки, чтобы медленный Pages сохранял приоритет. [Загрузчик](../../app-tv/src/main/kotlin/app/plasmatv/tv/data/services/PagesFirstManifestFetcher.kt), [хранилище](../../app-tv/src/main/kotlin/app/plasmatv/tv/data/services/ServiceManifestRepository.kt), [фид](../../app-tv/src/main/kotlin/app/plasmatv/tv/data/update/UpdateFeed.kt).
2. `tools/release.py --publish` проверяет существующий черновик текущей версии или черновик, созданный с `--draft` в том же запуске. Скрипт сверяет APK и ключ до публикации, подтверждает публичный релиз и состав артефактов после снятия статуса черновика, затем коммитит и отправляет подписанную пару в `plasma-media/services`. Сухой прогон проверил подготовку, подпись и размещение обоих файлов во временном каталоге с одноразовым ключом, без вызовов `gh` и push. [Скрипт релиза](../../tools/release.py), [общие инструменты подписи](../../tools/services-manifest.py), [сухой тест](../../tools/tests/test_release_feed.py).
3. APK из фида проходит проверку SHA-256 после проверки размера и до передачи установщику. При несовпадении контрольной суммы файл удаляется и загрузчик возвращает отдельную ошибку. Пользователь видит существующее сообщение. Ответ API не поставляет SHA-256. [Проверка APK и клиента GitHub](../../app-tv/src/main/kotlin/app/plasmatv/tv/data/update/UpdateChecker.kt).
4. Юниты проверяют приоритет Pages, переход после 403, HTML-200, 302 и изменённой подписи, отказ от обеих откатившихся копий после перезапуска, запасной API, совпадение и несовпадение SHA-256, отмену проверки и удаление неполного APK при отмене загрузки. [Юниты фида](../../app-tv/src/test/kotlin/app/plasmatv/tv/data/update/UpdateFeedTest.kt), [юниты APK](../../app-tv/src/test/kotlin/app/plasmatv/tv/data/update/UpdateCheckerTest.kt).
5. Инструментальный сценарий `tv34` вызывает штатный `UpdateRepository.create` и показывает штатный диалог. Подмена адреса и ключа находится в инструментальном тесте. Хост передаёт подписанный JSON и подпись эмулятору по HTTPS через `adb reverse`. [Инструментальный сценарий](../../app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/update/UpdateFeedProbe.kt), [команда прогона](../../tools/tests/run_update_feed_probe.py).

## Проверки 2026-12-20

| Команда или сценарий | Начало | Exit | Время | Результат |
| --- | --- | ---: | ---: | --- |
| `./gradlew :app-tv:testDebugUnitTest --tests '*UpdateFeedTest' --tests '*UpdateCheckerTest' :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest` | 19:30:43 | 0 | 50,364 с | `BUILD SUCCESSFUL` |
| `./gradlew test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug` | 19:33:14 | 1 | 140,542 с | Обе APK собраны. В `:app-tv:testDebugUnitTest` 1424 теста, одно падение в `HomeContinueCaptionTest.kt:19` |
| `./gradlew --continue test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug` | 19:35:45 | 1 | 76,725 с | Обе APK собраны, lint завершился, исходный тест макета по-прежнему падает |
| `./gradlew :app-tv:testDebugUnitTest --tests '*Update*' --tests '*Manifest*'` | 19:37:55 | 0 | 6,269 с | `BUILD SUCCESSFUL` на финальном коде |
| `./gradlew :app-tv:lintDebug` | 19:34:38 | 0 | 114,789 с | `BUILD SUCCESSFUL`, 0 ошибок, 76 предупреждений, 1 подсказка |
| `java -cp "$unit_classes:$junit:$hamcrest:$kotlin" org.junit.runner.JUnitCore app.plasmatv.tv.ui.home.HomeContinueCaptionTest` | 19:36:02 | 1 | 0,191 с | Тот же тест на исходном макете и исходном `HomeScreen.kt`, извлечённых из `main` через `git archive`. `home.html should have 24px (12 dp) margin below row h2` |
| `python3 tools/release.py --help` | 19:32:15 | 0 | 0,075 с | `--publish` описан |
| `python3 tools/services-manifest.py verify` | 19:32:15 | 0 | 0,097 с | Подпись штатного манифеста корректна |
| `PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s tools/tests` | 19:32:15 | 0 | 0,134 с | `Ran 2 tests … OK`, включая сухое размещение фида |
| `python3 tools/check-i18n-literals.py` | после 19:33:30 | 0 | 0,189 с | Чистый вывод |
| `python3 docs/agents/check-links.py README.md AGENTS.md docs/11-decisions.md docs/design/18-design-system.md docs/agents/shared-components.md docs/reviews/UPDATE-FEED.md` | 19:37:46 | 0 | 0,091 с | Чистый вывод |
| `python3 tools/check-privacy.py` | 19:38:32 | 0 | 1,409 с | `privacy: 0 hits` |
| `PYTHONDONTWRITEBYTECODE=1 python3 tools/tests/run_update_feed_probe.py emulator-5560 /tmp/plasma-update-feed.png` | 19:36:07 | 0 | 5,046 с | Два HTTPS-ответа 200, `passed=Доступна версия 9.8.7`, `INSTRUMENTATION_CODE: -1` |

Отчёты JVM для `UpdateFeedTest` и `UpdateCheckerTest` содержат 4 и 11 успешных тестов соответственно. Исходное падение `HomeContinueCaptionTest` относится к макету главной. Тест, макет и код главной в этой задаче не менялись.

## Мутации

| Мутация | Команда | Exit | Время | Результат |
| --- | --- | ---: | ---: | --- |
| Удалён вызов проверки подписи | `./gradlew :app-tv:testDebugUnitTest --tests '*UpdateFeedTest.pagesForbiddenHtmlRedirectAndTamperedSignatureFallThroughToCdn'` | 1 | 14,147 с | Упал проверяющий тест |
| Игнорируется несовпадение SHA-256 | `./gradlew :app-tv:testDebugUnitTest --tests '*UpdateCheckerTest.digestMismatchDeletesFullSizeFileAndMatchingDownloadSucceeds'` | 1 | 4,992 с | Упал проверяющий тест |

Мутации выполнены около 19:32 и удалены перед финальной сборкой.

## Эмулятор

`tv34`, API 34, 1920 × 1080 px, 320 dpi. APK и тестовый APK установлены через `adb -s emulator-5560 install -r` из `app-tv/build/outputs/apk/debug/app-tv-debug.apk` и `app-tv/build/outputs/apk/androidTest/debug/app-tv-debug-androidTest.apk`. При первом прогоне исправлен порядок аргументов тестового генератора. В следующих прогонах диалог уже рисовался, но поиск заголовка в активном accessibility-окне его пропускал. Финальная инструментальная проверка читает доступные окна и подтверждает показ заголовка.

[Скриншот](UPDATE-FEED-tv34.png) показывает предложение версии `9.8.7` для установленной `1.1.1`, дату, заметку и начальный фокус «Обновить». Диалог от x=500 до x=1419 включительно имеет ширину 920 px / 460 dp, как в [макете](../design/design/screens/update-available.html). Высота зависит от числа строк заметок. Фон в тесте пустой, так как с настоящим диалогом запускается только проверяемый сценарий. Экземпляр `tv34` остановлен.

## Ограничения и риски

- Публичный выпуск, размещение фида на Pages, задержка обновления jsDelivr и установка настоящего релизного APK не проверялись. Реальные ключи, релиз и push в задаче не использовались. При сбое отправки в репозиторий Pages после публикации черновика публичный APK уже доступен через GitHub, а подписанный фид остаётся прежним до успешного размещения.
- Физический ТВ, чтение с дивана и остальные аппаратные проверки → A02, не проверено.
- Требование общего зелёного прогона остаётся открытым из-за воспроизведённого на базе теста макета.

## Версии и файлы

JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, Android SDK 37.0, OkHttp 5.5.1, встроенный движок 0.1.9-plasma.1, Android Emulator 37.2.13.0, ADB 37.0.1, Python 3.14.10, OpenSSL 4.1.1, GitHub CLI 2.108.0. Новых зависимостей нет.

- Приложение: `data/services/{DataStoreManifestCache,PagesFirstManifestFetcher,ServiceManifestRepository}.kt`, `data/update/{UpdateChecker,UpdateFeed,UpdateRepository}.kt`, `ui/update/HomeUpdate.kt`.
- Проверки: `UpdateCheckerTest.kt`, `UpdateFeedTest.kt`, `UpdateFeedProbe.kt`, манифест `androidTest`, `tools/tests/{test_release_feed,run_update_feed_probe}.py`.
- Релиз: `tools/release.py`, `tools/services-manifest.py`.
- Документы: `README.md`, `AGENTS.md`, `docs/11-decisions.md`, `docs/agents/shared-components.md`, `docs/design/18-design-system.md`, этот отчёт и скриншот.
