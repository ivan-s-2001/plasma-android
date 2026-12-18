# A16-research — встроенный торрент-движок: сравнение вариантов

Исполнитель: claude `claude-opus-5-5`, effort `high`. Причина: архитектурный выбор с долгими последствиями (лицензия, ABI, размер APK, надёжность стриминга); нужен поиск в интернете и сверка с исходниками. Код не пишется.

## 1. Цель
Дать владельцу сравнение реальных вариантов встроенного торрент-движка для Android TV (после R1, задача A16) и обоснованную рекомендацию с планом прототипа, чтобы владелец выбрал движок.

## 2. Контекст (прочитать)
- `docs/06-torrents.md`, `docs/04-architecture.md` (контракт `TorrentEngine` в `core/model/.../torrent/TorrentEngine.kt`, ADR), `docs/11-decisions.md` (решение 2026-11-16: R1 только с внешним TorrServer, встроенный — после R1; кандидаты: embedded TorrServer первым, libtorrent4j альтернативой; GPLv3 разрешена, noncommercial отменён), `docs/16-reference-torrstream.md` (как TorrStream работает с TorrServer), `docs/10-roadmap.md` A16, Q-вопрос о движке.
- Текущий адаптер внешнего TorrServer: `engine/torrserver/**`.
- Устройство: Google TV, 4K HDR (Google TV, ARM64), minSdk 28; RAM ТВ ограничена; хранилище — кеш приложения.

## 3. Варианты (минимум эти; добавь найденные)
1. **TorrServer (Go) встроенным процессом**: готовый бинарник/сборка под android-arm64/arm, запуск как дочерний процесс или foreground service, HTTP API на localhost (тот же адаптер `engine/torrserver`). Как это делают TorrServe, MatriX, TorrStream, Lampa-клиенты. Лицензия TorrServer (GPL-3.0?), размер, сборка воспроизводимо (Go toolchain, GOOS=android), обновления, совместимость API.
2. **TorrServer/anacrolix через gomobile** (AAR с Go-библиотекой, без отдельного процесса).
3. **libtorrent (C++) через libtorrent4j / jlibtorrent**: JNI, ABI, размер, стриминг (sequential/piece priority, HTTP-сервер для Media3 — свой), поддержка, лицензия BSD.
4. **rqbit (Rust) / librqbit** через JNI/uniffi: стриминг, HTTP, зрелость на Android.
5. **Решение Nuvio** (NuvioTV / Nuvio Android, GitHub): найти, какой движок они встроили (исходники, build.gradle, native-библиотеки, README), как стримят в плеер, лицензия. Указать ссылки на конкретные файлы/коммиты.
6. Другие найденные (например, TorrentStream-android, FrostWire, Stremio-подход с `server.js` — Stremio-совместимость НЕ требуется, но как референс архитектуры можно).

## 4. Критерии сравнения (таблица)
Лицензия и совместимость с GPLv3-проектом; размер прироста APK (arm64 + armeabi-v7a); RAM/CPU при стриминге 4K-раздачи; качество стриминга (sequential download, приоритет кусков около позиции seek, Range-запросы для Media3); seek в середину; работа с magnet и .torrent; DHT/PEX/трекеры; поведение при сворачивании и смерти процесса (foreground service); воспроизводимая сборка (toolchain, CI, ABI); сопровождаемость (активность репозитория, последние релизы 2026); совместимость с нашим контрактом `TorrentEngine` (переиспользование `engine/torrserver` для варианта 1); риски (Google Play не цель, APK); безопасность (HTTP только localhost, порт).

## 5. Результат
`docs/research/embedded-torrent-engine.md` (архивная шапка не нужна — это действующее исследование; шапка R1 из `docs/agents/doc-rules.md`, статус «черновик для решения владельца»):
- таблица вариантов × критерии со ссылками на источники (URL, файл/коммит);
- раздел «Nuvio» с фактами из исходников;
- рекомендация (1 основной + 1 запасной) и почему;
- план прототипа A16 по шагам: что замерить на эмуляторе tv34 и что — на Google TV, 4K HDR (A02), критерии успеха (время до первого кадра, seek, RAM, размер APK);
- «Вопросы владельцу» (только меняющие выбор).
В `docs/10-roadmap.md` и `docs/11-decisions.md` ничего не менять.

## 6. Запреты
Не выбирать за владельца. Не писать код. Не утверждать цифры без источника или замера — помечать «оценка». Не скачивать и не запускать сторонние бинарники.

## 7. Готово
Документ закоммичен в свою ветку, `python3 docs/agents/check-links.py docs/research/embedded-torrent-engine.md` → 0, worker_done с итогом в 5 строк.
