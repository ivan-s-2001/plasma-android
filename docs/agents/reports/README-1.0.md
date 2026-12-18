# README 1.0

Проверка 2026-12-18. Исходное состояние совпадало с `main` на `f90bea0d`.

## Итоговая переделка

- В обеих версиях оставлены 10 коротких возможностей и компактная галерея 2×2 без отдельного заголовка. По `wc -w` русская версия сократилась примерно на 54%, английская — примерно на 54%.
- [Исходник баннера](../../readme/hero.svg) содержит оригинальный словесный знак и пути из векторных ресурсов `PlasmaIcon`. Ряд постеров, плеер, список раздач и силуэты пультов нарисованы для баннера. В изображении читается только Plasma. Рендер `rsvg-convert docs/readme/hero.svg -o /tmp/plasma-readme-hero.png`, затем `magick /tmp/plasma-readme-hero.png -strip -colors 256 PNG8:docs/readme/hero.png`. Логотип TMDB растрирован из [согласованного SVG](../../design/brand/third-party/tmdb/tmdb-logo-primary-short.svg) тем же `rsvg-convert`.
- Снимки главной на обеих локалях пересняты на изолированном `tv34`, 1920×1080. Временная `ReadmeHomeProbe` использовала `HomeScreen`, `ContentZone` и штатный `NavRail` с открытым меню и тестовым рядом TMDB. Для трёх остальных панелей каждого языка использованы прежние PNG из проб: карточка, раздачи «Ночи живых мертвецов» и плеер. ImageMagick `montage -tile 2x2 -geometry 792x446+4+4 -strip -quality 91` собрал [русскую](../../readme/screens-ru.jpg) и [английскую](../../readme/screens-en.jpg) JPEG-галереи. Все 14 WebP удалены.
- Врезка описывает архитектурную независимость от серверов проекта. [AppContainer](../../../app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt) подключает TMDB, три облака и Plasma Sync. [Провайдер TMDB](../../../providers/catalog/tmdb/) использует внешний TMDB API; ключ приложения задан при сборке, доступен личный ключ. [SearchServer](../../../core/model/src/main/kotlin/app/plasmatv/core/model/source/SearchServer.kt) и [настройки серверов поиска](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SearchServersSection.kt) подтверждают встроенные публичные адреса и возможность добавить свой JacRed или Jackett. [Модули движков](../../../engine/) подтверждают оба режима, [онбординг](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/ProfileOnboarding.kt) допускает пропустить вход в синхронизацию. Продолжение работы зависит от доступности внешних сервисов и их учётных данных; собственный каталог взамен TMDB в README не обещан. Скачивание новых версий зависит от публикации на GitHub Releases.
- Коммит меняет только оба README, этот отчёт и содержимое [каталога иллюстраций](../../readme/). Временная проба удалена, `tv34` закрыт.

| Проверка | Результат |
| --- | --- |
| `./gradlew :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest` с локальной пробой | 0, 54 с по Gradle, `BUILD SUCCESSFUL`. |
| `adb -s emulator-5580 shell am instrument -w -e lang <ru-RU/en-US> app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.ReadmeHomeProbe` | 0, 22,92 с за обе локали с извлечением PNG. Сверены язык, раскрытое меню и фокус на «Главной». |
| `python3 docs/agents/check-links.py README.md README.en.md docs/agents/reports/README-1.0.md` | 0, 0,02 с, ошибок нет. |
| Python/Pillow и визуальное открытие четырёх опубликованных изображений | 0, 0,10 с, все относительные пути разрешаются и файлы декодируются. Баннер 1600×800, галереи 1600×908, самый большой файл 193 149 байт. |
| `python3 tools/check-privacy.py` | 0, 1,20 с, `privacy: 0 hits`. |

Рендер: librsvg 2.63.5, ImageMagick 7.1.2-38. Код приложения не менялся, поэтому итоговые юнит-тесты и lint не повторялись. HDR/DV/AFR → A02, не проверено. Публичное скачивание APK остаётся проверить после публикации.

## Приёмка предыдущих версий

1. Сравнены семь публичных README. Наблюдения и выбранный порядок разделов записаны в [исследовании](../../research/readme-presentation-2026-12.md).
2. Переписан [русский README](../../../README.md), создан [английский README](../../../README.en.md). В обеих версиях главный кадр идёт сразу после трёх предложений о приложении. Ниже расположены ссылка на загрузку, галерея, 12 возможностей в трёх группах, настройка, FAQ и сборка.
3. Спецификации перенесены в [индекс документации](../../README.md). Обновлена ссылка из [AGENTS.md](../../../AGENTS.md), сохранены якоря «Сборка» и «Лицензия».
4. В предыдущих версиях галерея содержала по семь кадров на русском и английском. [Каталог изображений](../../readme/).
5. В конце README перечислены ориентиры проекта, отдельно указаны адаптации TorrStream и форк движка. Ссылки на лицензию, notices и исходники нативных компонентов сохранены.

## Возможности

Возможности сверены с кодом и задачами из [дорожной карты](../../10-roadmap.md). Правила выбора разрешения и перехода к другой раздаче уточнены по [решениям владельца](../../11-decisions.md#решения).

| Возможность | Подтверждение |
| --- | --- |
| Android TV / Google TV, Android 9+, ARM APK и debug ID | [Манифест приложения](../../../app-tv/src/main/AndroidManifest.xml), `minSdk = 28` и конфигурация ABI в [app-tv/build.gradle.kts](../../../app-tv/build.gradle.kts). |
| Нативный ТВ-интерфейс, один APK, просмотр без аккаунта Plasma и рекламных блоков | [Продукт](../../01-product.md), [Activity и разрешения](../../../app-tv/src/main/AndroidManifest.xml), [зависимости APK](../../../app-tv/build.gradle.kts), [каталог зависимостей](../../../gradle/libs.versions.toml), [онбординг](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/ProfileOnboarding.kt) допускает пропуск синхронизации; [встроенный движок](../../../engine/embedded/README.md). A06, A10, A16, A34. |
| Каталог TMDB, поиск, карточки, сезоны | [Провайдер TMDB](../../../providers/catalog/tmdb/), [модели экранов каталога](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/CatalogViewModels.kt), A06, A07, A43. |
| Голосовой поиск в приложении | [SearchScreen](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/catalog/SearchScreen.kt) передаёт распознанный текст в поиск; [VoiceInput](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/catalog/VoiceInput.kt) проверяет доступность распознавания. A40. |
| JacRed / Jackett, авто и ручной выбор сервера | [Ядро поиска](../../../core/torrent-search/), [провайдеры поиска](../../../providers/torrent-search/), [сценарии выбора сервера](../../32-search-plan.md), A04, A18, A19. |
| Фильтры качества и озвучки, автовыбор | [Экран раздач](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/sources/SourcesScreen.kt), [AutoPickPage](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/AutoPickPage.kt), [AutoPick](../../../core/model/src/main/kotlin/app/plasmatv/core/model/source/AutoPick.kt) проверяет выбранные разрешения, затем ступени ниже, оставляет распознанные апскейлы после обычных раздач и сравнивает битрейт со скоростью. A35 и решение 2026-12-18. |
| Встроенный движок и внешний TorrServer, выбор файла и серии | [Модули движков](../../../engine/), [выбор файла и сопоставление серии](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/files/), A03, A08, A16. |
| Плеер, переключение дорожек и субтитров | [Экран плеера](../../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackScreen.kt), A09. |
| Следующая серия, в том числе из другой раздачи | [PlaybackScreen](../../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackScreen.kt) пробует следующий файл; если соответствующей серии нет и автовыбор включён, [NextRelease](../../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/NextRelease.kt) определяет следующую вышедшую серию. A09 и решение 2026-12-16. |
| AFR, HDR и Dolby Vision | [FrameRateOutput](../../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/FrameRateOutput.kt) запрашивает режим экрана; [DeviceCapabilities](../../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/DeviceCapabilities.kt) сопоставляет поддержку экрана и декодеров. A09, A25; фактический режим вывода → A02, не проверено. |
| Продолжение в приложении и системный Watch Next | [Главная](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/HomeScreen.kt), [WatchNextPublisher](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/profile/WatchNextPublisher.kt). A09, A26, A45. |
| Рекомендации из истории и избранного | [RecommendationsRepository](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsRepository.kt) объединяет оба потока. A17. |
| Профили, избранное и история | [Профили](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/profile/), [история](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/history/), A14, A17, A24, A34. |
| Первый запуск, выбор профиля и движка | [Онбординг](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/ProfileOnboarding.kt), [шаг движка](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/OnboardingTorrent.kt), A34. Настройки поиска доступны отдельно от онбординга. |
| Google Drive, OneDrive, Яндекс Диск и Plasma Sync | [Провайдеры синхронизации](../../../providers/sync/), [локальные и общие данные](../../14-sync.md), A14, A31–A33 и A48. |
| Веб-пульт в домашней сети, поиск, запуск и управление | [Веб-клиент](../../../remote-web/), [сервер на ТВ](../../../app-tv/src/main/kotlin/app/plasmatv/tv/remote/), A15 и A50–A57. |
| Загрузка APK через GitHub Releases и обновление из приложения с подтверждением установки | [Клиент обновлений](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/update/), A37. |

## Скриншоты предыдущих версий

Файлы названы `<экран>-ru.webp` и `<экран>-en.webp`. Исходные кадры ТВ получены на изолированном `tv34` через `Instrumentation.uiAutomation.takeScreenshot()` в PNG 1920×1080. Для публикации использован WebP. Кадры пульта имеют размер 780×1688, окно браузера 390×844 при DPR 2.

| Файлы | Источник кадра |
| --- | --- |
| `home-*`, `details-*` | `HomeScreen` / `DetailsScreen` с тестовым каталогом. Пути постеров и фона взяты из существующих фикстур TMDB, изображения загружались самим приложением. |
| `releases-*` | `ReleaseResults`: три вымышленных варианта фильма «Ночь живых мертвецов» (1968), 4K / 1080p / 720p, теги озвучки, HDR10 и DV, фокус на первой строке. Исходный фильм находится в общественном достоянии в США. Реальный поиск и торрентные сессии не запускались. [Библиотека Конгресса](https://www.loc.gov/item/91783945/night-of-the-living-dead-1968/) |
| `player-*` | `PlaybackScreen` с локальным демонстрационным видео, синтезированным FFmpeg. |
| `autopick-*` | `AutoPickPage` с примером предпочтений 4K и 1080p. |
| `sync-*` | Локализованные карточки четырёх провайдеров из `SyncStep` на поверхности `SettingsPage`. Скомпонованы в `androidTest`, так как диалог добавления провайдера в `SyncSettings` показывает русские литералы и в английской локали. Аккаунты, коды, QR и адреса в новом кадре отсутствуют. |
| `remote-*` | Chrome в режиме мобильного устройства, `MOCK=1 MOCK_SCENARIO=movie pnpm --dir remote-web dev`, маршрут `/now`. Язык задан настройкой `plasma.language`. Для английского кадра локализованы поля подставного ответа, которые приходят от ТВ: имя ТВ, название фильма и названия дорожек. |

Обе пробы захвата использовались в `androidTest` локально. В коммит доработки вошли два README, этот отчёт и четыре WebP. Снимки проверены визуально на состояние экрана и отсутствие персональных данных, рабочих кодов и адресов серверов. Сканер приватности проверяет текстовые файлы.

## Проверки доработки от 2026-12-18

| Команда или прогон | Код, время и результат |
| --- | --- |
| `./gradlew :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest` | 0, `BUILD SUCCESSFUL in 4s`. Собраны APK для съёмки. |
| `adb -s emulator-5580 shell am instrument -w -e lang <ru/en> -e screen <releases/settings/sync> app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.ReadmeRevisionProbe` | 0, 30,13 с за шесть кадров. В галерею взяты кадры `sync`. |
| `./gradlew :app-tv:assembleDebugAndroidTest` и повтор `ReadmeRevisionProbe` для `releases` | 0, `BUILD SUCCESSFUL in 1s`. Два новых кадра за 9,20 с, после сокращения списка до трёх целиком видимых строк. |
| `python3 docs/agents/check-links.py README.md README.en.md docs/agents/reports/README-1.0.md` | 0, 0,02 с, ошибок относительных путей нет. |
| Python/Pillow, обе версии и все изображения | 0, 0,20 с, 13 общих разделов, 12 возможностей в трёх группах на язык, 14 читаемых WebP. Новые файлы от 26 836 до 49 436 байт. |
| `python3 tools/check-privacy.py` | 0, 1,19 с, `privacy: 0 hits`. |

Проверки снимков проводились на `tv34`, API 34. Настоящие раздачи, аккаунты и физические устройства не использовались.

## Проверки первой версии

| Команда или прогон | Код, время и результат |
| --- | --- |
| `./gradlew :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest` | 0, 31 с по Gradle, `BUILD SUCCESSFUL`. APK собраны для захвата. |
| `./gradlew :app-tv:assembleDebugAndroidTest` с локальной пробой | Первая компиляция: 1, 5 с, неверный порядок аргументов фикстуры. После правки: 0, 12 с, `BUILD SUCCESSFUL`. Финальная сборка пробы: 0, 3,74 с. |
| `adb -s emulator-5580 shell am instrument -w -e lang <ru/en> -e screen <экран> app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.ReadmeCapture` | Первый проход выявил, что свежая установка требует тестового профиля для главной. Повтор после подготовки профиля: 0, 77,49 с, получены 10 PNG 1920×1080. Пересъёмка главных с заполненным описанием: 0, 23,32 с, два PNG. |
| `adb -s emulator-5580 shell am instrument -w app.plasmatv.tv.debug.test/app.plasmatv.tv.ui.sync.CloudSignInUiProbe` | `CloudSignInUiProbe PASS`, два PNG 1920×1080 получены через `adb pull`. |
| `pnpm --dir remote-web install --frozen-lockfile` и захват через Chrome DevTools | Установка: 0, 8,8 с. Захват: 0, 1,13 с, две локали интерфейса подтверждены. |
| `python3 docs/agents/check-links.py AGENTS.md README.md README.en.md docs/README.md docs/research/readme-presentation-2026-12.md docs/agents/reports/README-1.0.md docs/agents/reports/GPL-SOURCES.md` | 0, 0,02 с. Ошибок относительных путей нет. |
| Проверка структуры и изображений временным скриптом Python/Pillow | 0, 0,21 с. 13 совпадающих по составу разделов, ссылки в HTML и контрольные якоря разрешаются, все 14 WebP декодируются. Самый большой файл 157 762 байта. |
| `python3 tools/check-privacy.py` после добавления файлов в индекс | 0, 8,42 с, `privacy: 0 hits`. |
| `curl -LsS -o /dev/null -w '%{http_code}' --max-time 10 https://github.com/plasma-media/plasma-android/releases` | 0, 0,54 с, HTTP 404 без авторизации. Сохранён адрес из задания, публичное скачивание станет проверяемым после публикации. |

Инструменты: JDK 21.0.13.1, эмулятор Android 37.2.13.0 (образ API 34), Node 24.15.0, pnpm 12.5.1, Google Chrome 159.0.8154.107.

## Границы проверки

Gradle использован для подготовки APK и временной пробы. Общий прогон тестов и lint для итогового документального diff не запускался. В задаче не проверялись реальный поиск, облачный вход, обновление APK на телевизоре и аппаратное воспроизведение → A02, не проверено. Публикация первого релиза остаётся за владельцем. Изменения ограничены обоими README, индексом, ссылкой из AGENTS.md, исследованием, иллюстрациями и этим отчётом.
