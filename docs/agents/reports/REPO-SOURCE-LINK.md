# REPO-SOURCE-LINK

> **Дата:** 2026-12-16

## Что сделано
1. Обновления APK: константа `PROJECT_REPOSITORY = "plasma-media/plasma-android"` в `UpdateChecker.kt`; API `releases/latest` и проверка пути `…/releases/download/` берут её. Тесты обновлены, добавлена проверка отказа для старого адреса `plasma-tv/tv` и проверка URL запроса.
2. Документы: `docs/11-decisions.md`, `docs/agents/tasks/A37.md`, `W4-claude.md`, `docs/checks/a37-update/README.md` — на новый адрес; ссылки на коммиты `plasma-tv/tv/commit/…` заменены на «коммит `<sha>` (история до публикации)». Исторические `reports|reviews` не тронуты.
3. «О приложении»: строка «Исходный код» (`github.com/plasma-media/plasma-android`) после «Лицензии открытого ПО» (`AboutSection.kt`). `SettingRow`; по OK — `OptionSheet` с адресом и QR (`PairingQr` из `RemoteSection.kt`). Строки ru/en. Обновлены макет `settings-about.html` и раздел «О приложении» в ДС.
4. `third_party/SOURCES.md`: `libass` — upstream `ffmpeg/setup.sh` на commit `d774e7e` (теги libass 0.17.5, freetype 2.14.1, fribidi 1.0.16, harfbuzz 14.4.0, fontconfig 2.16.0, expat 2.8.4, libunibreak 7.0); `try_signal` — gitlink `deps/try_signal` = `105cce5` (GitHub API). Команды получения архивов для релиза записаны. Все ссылки проверены, HTTP 200.

## Прогоны (2026-12-16)
- `./gradlew --no-daemon :app-tv:testDebugUnitTest :app-tv:lintDebug :app-tv:assembleDebugAndroidTest` — exit 0, 4 с (задачи компиляции/тестов `UP-TO-DATE`: тот же вход собран ранее в этой сессии; `UpdateCheckerTest` 9 тестов, 0 падений).
- `python3 docs/agents/check-links.py` — битые ссылки только в ранее существовавших `reports/SPINNER-COMPONENT.md`, `shared-components.md`; в изменённых файлах нет.

## Не проверено
- Эмулятор `tv34`: устройств в `adb devices` нет, скриншот против макета и видимость фокуса на новой строке не проверены.
- Полный `./gradlew test` не запускался (изменения только в `:app-tv`).
- Соответствие бинаря `libass.so` исходникам и независимая пересборка — не подтверждены (описано в SOURCES.md).
- Репозиторий `plasma-media/plasma-android` пока даёт 404 (не опубликован).
- Мутации не выполнялись; тест нового адреса ловит старый путь через `selectAsset`.

## Риски
Первый прогон правок был потерян по моей ошибке (`git checkout`) и восстановлен вручную; итоговый diff проверен сборкой.

## Файлы
UpdateChecker.kt, AboutSection.kt, strings.xml (ru/en), 4 теста обновлений, docs/11-decisions.md, docs/agents/tasks/A37.md, W4-claude.md, docs/checks/a37-update/README.md, docs/design/18-design-system.md, settings-about.html, third_party/SOURCES.md, этот отчёт.
