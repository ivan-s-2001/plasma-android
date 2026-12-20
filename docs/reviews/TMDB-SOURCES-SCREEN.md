# 204 · Источники TMDB

Дата проверки — 2026-12-20. Нативное приложение Plasma TV 1.1.1, ветка `tmdb-sources-screen`.

## Приёмка

1. «Источники TMDB» открываются из «Каталога». Один переключатель управляет обоими видами источников. В «Авто» и «Выбранном» виден общий список, в «Только напрямую» он скрыт. Для строки, бейджей, поля адреса и подтверждения переиспользованы компоненты настроек и JacRed. Редактор личного ключа доступен в панели «Провайдер каталога». [Экран](../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/TmdbSourcesSection.kt), [страница каталога](../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SettingsScreen.kt).
2. Запись `tmdb.sources` хранит версию, режим, список своих адресов и два выбора. Миграция при чтении переводит `tmdb.proxyUrl` и `tmdb.imageUrl` в список «Авто». Следующее изменение сохраняет новый формат одной записью Room. При первом выборе закрепляются официальные хосты. Удаление выбранного своего источника восстанавливает официальный адрес его вида и показывает короткое уведомление. Тесты читают старые записи и проверяют несколько своих адресов одного вида, выбор обоих видов, удаление и ключи кэшей. [Модель](../../app-tv/src/main/kotlin/app/plasmatv/tv/data/TmdbSources.kt), [хранилище](../../app-tv/src/main/kotlin/app/plasmatv/tv/data/SettingsRepository.kt), [юнит-тесты](../../app-tv/src/test/kotlin/app/plasmatv/tv/data/TmdbModesSettingsTest.kt).
3. Статус остаётся «Проверяем…» до первого сетевого запроса текущей конфигурации. Форма допускает сохранение после проверки пары «адрес + вид». Проба данных использует ключ только для проверяемого HTTPS-хоста данных. Проба картинок выполняет `HEAD` без ключа. Редиректы выключены. В строгих режимах сохраняются обход кэшей Coil и разграничение кэшей каталога. [Проверка адреса](../../app-tv/src/main/kotlin/app/plasmatv/tv/data/services/TmdbProxyChecks.kt), [маршрутизация картинок](../../app-tv/src/main/kotlin/app/plasmatv/tv/data/services/TmdbImageFailover.kt), [провайдер](../../providers/catalog/tmdb/src/main/kotlin/app/plasmatv/providers/catalog/tmdb/TmdbCatalogProvider.kt).
4. Пульт и фокус проверены на `tv34`. Стрелки и OK выбирают режим, источник и действия. Первый Back закрывает клавиатуру с фокусом на адресе. Back в форме возвращает на «Добавить свой». После добавления фокус у нового адреса. Долгое OK открывает действия в «Выбранном». Подтверждение начинает с «Отмена», Back возвращает на «Удалить». После удаления последней строки фокус переходит на предыдущую, виден тост «Выбран официальный адрес». Два Back возвращают сначала на «Источники TMDB», затем на «Каталог». [Сценарий](../../app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/settings/TmdbSourcesProbe.kt).
5. Решения владельца зафиксированы в § 8.22, сетевой контракт обновлён в плане поиска. PNG макетов пересняты из HTML с подписью 1.1.1 в строке «О приложении». [Дизайн-система](../design/18-design-system.md#822-источники-tmdb), [план поиска](../32-search-plan.md), [общие компоненты](../agents/shared-components.md), [макеты](TMDB-SOURCES-MOCKUPS.md).

## Кадры tv34

| Состояние | Эмулятор | Макет |
| --- | --- | --- |
| Каталог | [PNG](TMDB-SOURCES-SCREEN/settings-catalog.png) | [PNG](TMDB-SOURCES-MOCKUPS/settings-catalog.png) |
| Авто | [PNG](TMDB-SOURCES-SCREEN/settings-catalog-tmdb.png) | [PNG](TMDB-SOURCES-MOCKUPS/settings-catalog-tmdb.png) |
| Выбранный | [PNG](TMDB-SOURCES-SCREEN/settings-catalog-tmdb-chosen.png) | [PNG](TMDB-SOURCES-MOCKUPS/settings-catalog-tmdb-chosen.png) |
| Добавление | [PNG](TMDB-SOURCES-SCREEN/settings-catalog-tmdb-add.png) | [PNG](TMDB-SOURCES-MOCKUPS/settings-catalog-tmdb-add.png) |
| Только напрямую | [PNG](TMDB-SOURCES-SCREEN/settings-catalog-tmdb-direct.png) | [PNG](TMDB-SOURCES-MOCKUPS/settings-catalog-tmdb-direct.png) |

Кадры 1920 × 1080 при 320 dpi, масштаб 2 px на dp. В тестовой форме подставлен успешный ответ HTTPS-пробы для адреса `my-tmdb.example`. Маршруты каталога в кадрах ещё не использованы, поэтому виден статус «Проверяем…». Макеты показывают состояние после запросов. Фокус виден во всех пяти кадрах. Заголовок «Каталог › Источники TMDB», длинная подсказка в «Выбранном» и сообщение в «Только напрямую» помещаются целиком.

Сравнивались границы основных блоков по 1920 × 1080 PNG. Верх карточки маршрутов совпал (232 px), нижний край отличается на 2 px. Строки списка начинаются на 2 px выше макета, границы сообщения «Зеркала отключены» отличаются на 2–3 px. У строк «Каталога» разница 4 и 6 px. У рамки формы по вертикали разница до 7 px. По этим размерам выдержан допуск ±4 dp. Общий каркас использует штатные иконки, значения профиля и состояния подключений приложения. Нативный индикатор фокуса добавляет белый контур вокруг выбранной кнопки или строки.

## Прогоны 2026-12-20

| Команда | Exit | Время | Вывод |
| --- | --- | --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug` | 1 | 11 мин 15 с | Первый прогон выявил устаревшее ожидание `SharedAddressTest`, затем был завершён во время симуляции Google Drive. Ожидание приведено к новому контракту. |
| `./gradlew test --max-workers=2` | 1 | 5 мин 59 с | Попытка без ограничения seed остановлена во время `ProductB2ReliabilityTest`. Этот набор перебирает 10 000 seed. Стек подтвердил симуляцию чтения облачных снимков. |
| `env PLASMA_SYNC_SIM_PRODUCT_SEED=0 PLASMA_SYNC_SIM_B_SEED=0 PLASMA_SYNC_SIM_B2_SEED=0 ./gradlew test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug --max-workers=2` | 0 | 2 мин 33 с | `BUILD SUCCESSFUL`. 1405 JVM-тестов ТВ прошли, в TMDB 72 прошли и 1 live-тест пропущен. В Google Drive 78 тестов, симуляции Product B2, B и B2 проверены с seed 0. Lint сообщил 0 ошибок, 76 предупреждений и 1 подсказку. |
| `adb -s emulator-5554 shell am instrument -w app.plasmatv.tv.debug.test/app.plasmatv.tv.ui.settings.TmdbSourcesProbe` | 0 | 16,77 и 13,13 с | `INSTRUMENTATION_CODE: -1` в обоих прогонах. Пять кадров, полный проход пультом и повтор с проверкой уведомления об удалении. |
| `adb -s emulator-5554 shell am instrument -w -r app.plasmatv.tv.debug.test/app.plasmatv.tv.data.services.TmdbImageCacheProbe` | 0 | 0,73 с | `INSTRUMENTATION_CODE: -1`. «Авто» получил сеть, память и диск. Строгие режимы обратились только к своим адресам. |
| `pnpm --dir remote-web test` | 0 | 18,62 с | 31 файл, 412 тестов прошли. Использованы Node 24.15.0 и pnpm 12.5.1 из кеша Gradle. |
| `./gradlew :app-tv:assembleDebugAndroidTest --max-workers=2` | 0 | 2,42 с | Тестовый APK пересобран после добавления проверки уведомления. |
| `python3 tools/services-manifest.py verify` | 0 | 0,04 с | Проверка прошла, stdout пуст. |
| `python3 tools/check-privacy.py` | 0 | 9,26 с | `privacy: 0 hits` с кадрами и отчётом в индексе. |
| `python3 tools/check-i18n-literals.py` | 0 | 0,10 с | Проверка прошла, stdout пуст. |
| `python3 docs/agents/check-links.py docs/32-search-plan.md docs/agents/shared-components.md docs/design/18-design-system.md docs/reviews/TMDB-SOURCES-SCREEN.md` | 0 | 0,04 с | Проверка прошла, stdout пуст. |
| `google-chrome --headless --window-size=1920,1080 --screenshot=<PNG> <HTML>` | 0 | 3,32 с | Пять PNG, отдельный временный профиль на кадр. Pillow прочитал все десять PNG макетов и эмулятора. |

`adb devices` перед запуском и после остановки своих экземпляров — пустой список. Проверка дизайна смотрит геометрию экрана, состояние и фокус. Данные реальных зеркал в этой проверке не запрашивались.

## Мутации

| Временная правка | Exit | Время | Свидетельство |
| --- | --- | --- | --- |
| Удалён возврат на официальный адрес | 1 | 11,74 с | `TmdbModesSettingsTest.removalRestoresOnlyTheSelectedKindToOfficial` упал. |
| Свой хост картинок исключён из запрета для данных | 1 | 3,63 с | `TmdbModesTest.an API proxy cannot send credentials to an image hostname` упал. |
| У строгого API убрана фиксация первого запроса | 1 | 2,57 с | Два теста `TmdbModesTest` на «Только напрямую» упали. |

Все три мутации восстановлены. Использовались адресные команды `./gradlew :app-tv:testDebugUnitTest --tests '*TmdbModesSettingsTest' --max-workers=2` и `./gradlew :providers:catalog:tmdb:test --tests '*TmdbModesTest' --max-workers=2`.

## Повторная проверка экрана и совместимости

2026-12-20. Ширина столбцов бейджей учитывает фактическую ширину локализованного текста, внутренние отступы и галочку. Список оставляет место для контура фокуса за верхней и нижней границами строк. На `tv34` вручную сверены все пять подписей в обеих локалях, в том числе «Напрямую» у `api.themoviedb.org` и `image.tmdb.org`. Инструментальная проба проверяет по пикселям нижнюю часть контура у последней строки. Сравнение русских кадров «Авто» обнаружило сплошную белую полосу контура на строках 996–998 px после исправления. В прежнем кадре нижней полосы не было. Кадры «Авто», «Выбранный» и добавления в таблице выше пересняты. Для статуса текущего источника проба открывает контролируемое соединение на loopback и отменяет запрос после фиксации маршрута. [Русский кадр с текущим источником](TMDB-SOURCES-SCREEN/settings-catalog-tmdb-current.png), [английский «Авто»](TMDB-SOURCES-SCREEN/settings-catalog-tmdb-en.png), [английский «Выбранный»](TMDB-SOURCES-SCREEN/settings-catalog-tmdb-chosen-en.png).

При обычном обмене облачными регистрами и пакетами ядро 1.1.0 принимает `tmdb.sources` как отложенную запись. Зарегистрированный адрес `tmdb.proxyUrl` остаётся читаемым и его по-прежнему можно изменить на старом ТВ. Ядро 1.1.1 получает такую правку в старом регистре и сохраняет отдельно свой выбор из `tmdb.sources`. При обновлении старого ТВ новая запись переигрывается из отложенных. При полной замене снимком из 1.1.1 ядро 1.1.0 возвращает `UPDATE_REQUIRED` с сохранением старого адреса. В обычном обмене этого отказа нет. [Тест обмена](../../core/sync/src/test/kotlin/app/plasmatv/core/sync/SyncCoreTest.kt).

Регрессия выполнена в обе стороны. В ветке экрана использовано штатное ядро 1.1.1 со схемой 1.1.0 на втором экземпляре. В распакованном `git archive 7b39ab76` та же проверка использует штатное ядро и схему 1.1.0 для старого экземпляра и расширяет схему второго экземпляра полем `tmdb.sources`. В сравнении этих ревизий поведение ядра синхронизации меняет только список поддерживаемых полей. Проверка относится к протоколу и сохранённым регистрам. Реальные устройства и облачный аккаунт в этом обмене не использовались.

| Команда | Exit | Время | Вывод |
| --- | --- | --- | --- |
| `./gradlew :core:sync:test --tests '*SyncCoreTest' :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug --max-workers=2` | 0 | 86,23 с | 29 тестов ядра прошли, оба APK собраны, lint прошёл. |
| `./gradlew :core:sync:test --tests '*SyncCoreTest.tmdbSettingsRemainReadableOnThe110ClientDuringMixedVersionSync' --max-workers=2` в 1.1.0 | 0 | 16,58 с | Сценарий прошёл на исходниках 1.1.0. |
| `./gradlew :app-tv:testDebugUnitTest --tests '*Tmdb*' :app-tv:lintDebug --max-workers=2` | 0 | 12,41 с | 39 тестов, сборка и lint прошли. |
| `adb -s emulator-5554 shell am instrument -w app.plasmatv.tv.debug.test/app.plasmatv.tv.ui.settings.TmdbSourcesProbe` | 0 | 12,32 с | `INSTRUMENTATION_CODE: -1`. Русский сценарий и проверка нижнего контура. |
| Та же проба с `-e badges only` и с `-e locale en-US` | 0 | 5,64 и 7,31 с | `INSTRUMENTATION_CODE: -1` в обоих прогонах. Скриншоты и фокус в обеих локалях. |

## Ограничения

Полный перебор 10 000 seed в каждой облачной симуляции остался незавершён. Физический ТВ и читаемость с дивана → A02, не проверено. Живые TMDB-ключи и облачные аккаунты в проверках не использовались. Совместимость 1.1.0 и 1.1.1 проверена на ядрах синхронизации, а сценарий с двумя установленными APK и облачным аккаунтом остаётся открытым.

## Инструменты и файлы

OpenJDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, Compose BOM 2026.09.00, OkHttp 5.5.1, Coil 3.6.3, ADB 37.0.1, Android Emulator 37.2.13.0 и AVD `tv34` с API 34. Макеты снимались в Chrome 159.0.8154.107. Скрипты проверки выполнялись в Python 3.14.10.

Изменены код и ресурсы `:app-tv`, общие компоненты `:ui:design`, схема `:core:sync` и маршрутизация `:providers:catalog:tmdb`. Добавлена инструментальная проба и обновлены JVM-тесты этих контрактов. Из токенов дизайна пересоздан `remote-web/src/tokens.css`. Обновлены § 8.22, план поиска, реестр компонентов и пять PNG макетов. Добавлены пять кадров эмулятора и этот отчёт.
