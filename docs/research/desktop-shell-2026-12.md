# Оболочка десктопной версии Plasma 2.0

> **Архив.** Исследование от 2026-12-22. Не нормативно: действующие правила — [решения владельца](../11-decisions.md#решения), [архитектура](../04-architecture.md), [производительность UI](../27-ui-performance.md). Отменённые выводы перечислены в [11-decisions.md → Отменено](../11-decisions.md#отменено).

Дата проверки источников: **2026-12-22**. Проверялись документация производителей, код публичных проектов на указанных коммитах и опубликованные числа. Сборок, установок и замеров в задаче не было; всё, что не подтверждено источником, помечено **НП** (не проверено). Ссылки на код даны с конкретным коммитом.

## Для владельца: вывод

**Основная оболочка — Tauri 2** (на 2026-12-22 последняя стабильная версия `tauri` 2.13.1 по [crates.io](https://crates.io/crates/tauri)). Причина не в размере: ядро Plasma на Rust живёт в том же процессе, что и хост webview, а мост Kiln ↔ ядро по образцу `invoke` получается почти без переходника. Tauri прямо даёт `invoke(cmd, args)`, асинхронные команды, типизированный результат через `serde`, ошибки через `Result` и потоковые `Channel` ([документация команд](https://v2.tauri.app/develop/calling-rust/)). Отмены в `invoke` нет — её придётся проектировать в контракте команд.

**Плеер встраивать через libmpv render API**, а не через `--wid`: `--wid` по [руководству mpv](https://mpv.io/manual/master/) документирован только для X11, win32 и Android; на macOS и Wayland он не работает. Схема:

- **macOS:** `NSOpenGLView` с `vo=libmpv` **под** прозрачным `WKWebView`; HTML-контролы Kiln сверху. Так делают [Cathode](https://github.com/kaiserbh/cathode/blob/2466a4823fd0354e54d400b5c53a8b86712bff1a/src-tauri/src/playback/macos.rs) и [Rivulet](https://github.com/baigcoder/rivulet/blob/c40a26ba1004b1c041dabe309d612a30bf68f6dc/src-tauri/src/player_render_mac.rs). Цена: прозрачный `WKWebView` на macOS требует приватного API и непрерывно перекомпоновывает окно даже на статичной странице ([tauri#15471](https://github.com/tauri-apps/tauri/issues/15471): ~620 мВт против ~75 мВт, 36% против 10% активного времени GPU на M5 Pro).
- **Linux:** `GtkGLArea` в `GtkOverlay` под прозрачным WebKitGTK ([Cathode, linux.rs](https://github.com/kaiserbh/cathode/blob/2466a4823fd0354e54d400b5c53a8b86712bff1a/src-tauri/src/playback/linux.rs)); один путь и для Wayland, и для X11. Вариант Rivulet — X11-дочернее окно плюс вырезание области под контролы через X Shape, только при XWayland. Главный риск Linux — WebKitGTK с проприетарным NVIDIA: прозрачность и DMA-BUF ломаются ([wry#1667](https://github.com/tauri-apps/wry/issues/1667), [tauri#14924](https://github.com/tauri-apps/tauri/issues/14924)).
- **Windows:** прозрачный WebView2 не может лежать поверх соседнего дочернего HWND ([airspace](https://github.com/lukr54/airspace/tree/9a3196b33d5f142660e8dfbcd3b0ae1ffa7e2a36)). Работают два варианта: отдельное top-level GL-окно **позади** прозрачного Tauri-окна ([Cathode, windows.rs](https://github.com/kaiserbh/cathode/blob/2466a4823fd0354e54d400b5c53a8b86712bff1a/src-tauri/src/playback/windows.rs)) либо дочернее окно с вырезанием области под контролы через `SetWindowRgn` ([Rivulet](https://github.com/baigcoder/rivulet/blob/c40a26ba1004b1c041dabe309d612a30bf68f6dc/src-tauri/src/player_windows.rs), [airspace](https://github.com/lukr54/airspace/tree/9a3196b33d5f142660e8dfbcd3b0ae1ffa7e2a36)).

**Запасной вариант — Electron 45** (45.8.2, Chromium 156.0.8078.159). У него есть экспериментальный [`sharedTexture`](https://www.electronjs.org/docs/latest/api/shared-texture): libmpv отдаёт кадры в общую GPU-текстуру, Chromium показывает их как `VideoFrame`, а HTML-контролы рисуются над видео обычным DOM без прозрачных окон и фокусных трюков. Живые примеры: [empv](https://github.com/linmi/empv/tree/1ffeb0f32ffc1bc937b8c73237e244db23bd222e), [electron-libmpv](https://github.com/REVENGE977/electron-libmpv/tree/5d54fe0d451c1ae1a64b583e284340cea0c58048), [electron-mpv-video](https://github.com/yscoder/electron-mpv-video/tree/4944079b4133715848ea3c3bdaf99742b8c68406), [IPTVnator](https://github.com/4gray/iptvnator/tree/884ebdbe4e96a91b8a5d0d39794af24aaf42ba25). Цена — размер дистрибутива (release-архивы Electron 45.8.2: 118,5 МиБ Linux x64, 151,3 МиБ Windows x64, 115,6 МиБ macOS arm64) и лишний слой Node между Kiln и Rust-ядром.

**Wails и Electrobun для первой версии не брать.** Wails зрелый и умеет то, чего нет у Tauri (отмена вызова через `cancel()` и `context.Context`, встроенный подписанный updater), но его основной процесс на Go: Rust-ядро станет CGO-библиотекой или отдельным процессом, а mpv-пример [Shadfin](https://github.com/Shadfin/desktop/tree/cb9fa5d2c3efd7af143787ddd4d92e662d46a4a6) работает только на Windows. Electrobun молод (2.0.8), но популярен и активно развивается: на 2026-12-22 около 13,2 тыс. звёзд, последний push 2026-12-21; при этом код пишет в основном один автор (3209 коммитов у YoavCodes против 24 у следующего участника, GitHub API contributors), живых примеров встраивания mpv не найдено, а метаданные обновлений проверяются только SHA-256, без подписи.

**Что решать прототипом, а не документом:** прозрачность и композитинг на macOS под нагрузкой видео, WebKitGTK на NVIDIA/Wayland, z-order и фокус на Windows, HDR/Dolby Vision, поведение геймпада. В этой задаче прототипов нет.

## Сводная таблица

Числа в таблице измеряют разное; это не сравнение «яблок с яблоками». Подробности и ссылки — в разделах ниже.

| Оболочка (версия) | Ядро Rust и вызовы | Webview: Windows / macOS / Linux | Плеер: живой пример | Размер / память в простое | Обновления | Зрелость и лицензия |
| --- | --- | --- | --- | --- | --- | --- |
| **Tauri 2** 2.13.1 | В том же процессе; `#[tauri::command]` + `invoke`; async, `Result`, `Channel`; отмены нет | WebView2 / WKWebView / WebKitGTK 4.1 | Cathode (три ОС), Rivulet (три ОС), airspace (Windows), tauri-plugin-libmpv | «до 600 КБ» для минимума (заявка Tauri); память НП | Подписанный JSON-фид, GitHub Releases, AppImage/NSIS/MSI/tar.gz | 2.x стабилен, 3.0 alpha; Apache-2.0 OR MIT; Tauri Programme |
| **Electrobun** 2.0.8 | Главный процесс можно писать на Rust; типизированный RPC с таймаутом; отмены нет | WebView2 / WKWebView / WebKitGTK 4.1; CEF опционально | Живых примеров mpv не найдено | «около мегабайта» hello world (заявка); память НП | Статический JSON + SHA-256, без подписи; GitHub Releases как хост | 2.0.8, 2.0.9-beta; MIT; Blackboard, один основной автор |
| **Electron** 45.8.2 | Node-процесс; Rust через N-API, utilityProcess или sidecar; `ipcRenderer.invoke`; отмены нет | Chromium 156 везде | empv, electron-libmpv, electron-mpv-video, IPTVnator | 115,6–151,3 МиБ zip-архив рантайма; память НП | autoUpdater / electron-updater, GitHub Releases; подпись приложения | 45.8.2; MIT; OpenJS Foundation |
| **Wails** 3.x | Go-процесс; Rust через CGO или sidecar; сгенерированные TS-биндинги, `cancel()` и `context.Context` | WebView2 / WKWebView / WebKitGTK 6.0 (GTK4), legacy 4.1 | Shadfin (Windows, два окна) | ~15 МБ / ~10 МБ (заявка документации Wails) | Встроенный updater с GitHub-провайдером и публичным ключом; подпись и notarization | v3.1.0; MIT; 2 мейнтейнера |
| **wry** 0.58.2 | Rust-библиотека без готовой оболочки | WebView2 / WKWebView / WebKitGTK 4.1 | Нет готовой оболочки | НП | Строить самому | 0.58.2; Apache-2.0/MIT; часть Tauri |

## 1. Tauri 2

### 1.1. Ядро на Rust и механизм вызовов

У Tauri многопроцессная модель: ядро на Rust владеет окнами, меню, состоянием и маршрутизацией IPC, а отрисовку делает системный webview ([process model](https://v2.tauri.app/concept/process-model/)). Ядро Plasma можно скомпилировать в тот же бинарник и вызывать напрямую, без FFI между языками; внешний сервис нужен только если ядро должно жить отдельно.

Мост ближе всех к контракту Kiln:

- `invoke<T>(cmd, args?, options?): Promise<T>`; `options` содержит только заголовки, сигнала отмены нет ([JS API](https://v2.tauri.app/reference/javascript/api/namespacecore/#invoke)).
- Команда Rust объявляется `#[tauri::command]`; асинхронная выполняется в async-runtime, а не на главном потоке. Аргументы и результат сериализуются `serde`, ошибка возвращается `Result<T, E>` и отклоняет promise ([calling Rust](https://v2.tauri.app/develop/calling-rust/)).
- Для потока данных из Rust есть `tauri::ipc::Channel<T>`; события (`emit`/`listen`) асинхронны, не типизированы и не возвращают значение.
- Права команд ограничиваются capability/ACL, то есть у контракта есть явный список разрешённых вызовов.

Для Kiln это означает: форма вызова совпадает, но отмену, прогресс и ошибки с кодами нужно закладывать в сам контракт (например, `operationId` + отдельная команда `cancel`, поток через `Channel`). Это работа в контракте ядра, а не в оболочке.

### 1.2. Webview по ОС и последствия для Solid/DOM

| ОС | Движок | Что это значит |
| --- | --- | --- |
| Windows | WebView2 (Chromium, обновляется вместе с Edge/Windows) | Предсказуемый современный Chromium; на Windows 7+ установщик Tauri обеспечивает наличие runtime |
| macOS | WKWebView (системный WebKit) | Версия привязана к ОС; Tauri заявляет macOS 10.15+. Старые macOS не получают обновлений WebKit ([webview versions](https://v2.tauri.app/reference/webview-versions/)) |
| Linux | WebKitGTK 4.1 из дистрибутива, поверх GTK3 | Самое расходящееся окружение: версия зависит от дистрибутива. Таблица Tauri приводит, например, Ubuntu 22.04 с WebKitGTK 2.36 (эквивалент Safari 16, TP 140); в issue wry на 2026 год фигурирует 2.50.4 |

Solid/DOM сам по себе не требует экзотики, но WebKitGTK меняет не JavaScript-возможности, а поведение композитора, WebGL, прозрачности, медиа и Gamepad API. Документация Tauri по [графическим проблемам Linux](https://v2.tauri.app/develop/debug/linux-graphics/) перечисляет белый экран, мерцание, падение при resize и сообщения `AcceleratedSurfaceDMABuf was unable to construct a complete framebuffer` / `Error 71 ... Wayland`; причина — DMA-BUF renderer WebKitGTK и драйвер NVIDIA. Обходные пути (`WEBKIT_DISABLE_DMABUF_RENDERER=1`, `WEBKIT_DISABLE_COMPOSITING_MODE=1`, `__NV_DISABLE_EXPLICIT_SYNC=1`) снижают аппаратное ускорение и должны проверяться на нашей сцене. WebGL2 может молча уйти на программный растеризатор, а строка renderer маскируется под `Apple GPU` ([там же](https://v2.tauri.app/develop/debug/linux-graphics/)).

Отдельно: WebKitGTK не включает кодеки для встроенного видео. Rivulet описывает, что трейлер в YouTube-embed не играет без системных `gst-plugins-good` и `gst-libav`; для видео в mpv это не важно, но любой HTML-контент (трейлеры, реклама, превью) зависит от GStreamer дистрибутива.

### 1.3. Нативный плеер

`--wid` в mpv документирован только для X11, win32 и Android; на macOS и Wayland нужен render API или иной путь. Живые проекты на Tauri:

| Проект (коммит) | ОС | Как встроено |
| --- | --- | --- |
| [Cathode](https://github.com/kaiserbh/cathode/tree/2466a4823fd0354e54d400b5c53a8b86712bff1a) (GPLv3) | Windows, macOS, Linux (Wayland и X11) | libmpv напрямую, `vo=libmpv`, render API. Linux: `GtkGLArea` в `GtkOverlay` под прозрачным WebKitGTK. macOS: `NSOpenGLView` под прозрачным `WKWebView`. Windows: отдельное top-level GL-окно позади прозрачного Tauri-окна ([linux.rs](https://github.com/kaiserbh/cathode/blob/2466a4823fd0354e54d400b5c53a8b86712bff1a/src-tauri/src/playback/linux.rs), [macos.rs](https://github.com/kaiserbh/cathode/blob/2466a4823fd0354e54d400b5c53a8b86712bff1a/src-tauri/src/playback/macos.rs), [windows.rs](https://github.com/kaiserbh/cathode/blob/2466a4823fd0354e54d400b5c53a8b86712bff1a/src-tauri/src/playback/windows.rs)) |
| [Rivulet](https://github.com/baigcoder/rivulet/tree/c40a26ba1004b1c041dabe309d612a30bf68f6dc) (MIT) | Windows, macOS, Linux (X11/XWayland) | mpv-процесс через `--wid` в дочернее окно; вырезание контролов X Shape (Linux) / `SetWindowRgn` (Windows); macOS — libmpv в `NSOpenGLView` под `WKWebView` ([player.rs](https://github.com/baigcoder/rivulet/blob/c40a26ba1004b1c041dabe309d612a30bf68f6dc/src-tauri/src/player.rs), [player_windows.rs](https://github.com/baigcoder/rivulet/blob/c40a26ba1004b1c041dabe309d612a30bf68f6dc/src-tauri/src/player_windows.rs), [player_render_mac.rs](https://github.com/baigcoder/rivulet/blob/c40a26ba1004b1c041dabe309d612a30bf68f6dc/src-tauri/src/player_render_mac.rs)) |
| [airspace](https://github.com/lukr54/airspace/tree/9a3196b33d5f142660e8dfbcd3b0ae1ffa7e2a36) (MIT/Apache-2.0) | Windows | Плагин Tauri 2: дочернее окно на всю клиентскую область, дырки под HTML-контролы через `SetWindowRgn`; пример с mpv. Замерено на Tauri 2.11.5, wry 0.55.1, WebView2 150.0.4078.99 |
| [tauri-plugin-libmpv](https://github.com/nini22P/tauri-plugin-libmpv/tree/5da4e044c276245dcfd8a279310e5106394a0679) (MPL-2.0) | Все три | Плагин libmpv через обёртку `libmpv-wrapper`; на Windows тянет готовый libmpv, на macOS/Linux нужен системный |
| [tauri-video-plugin](https://github.com/get-air/tauri-video-plugin/tree/6baf19ff74bfe5278838f05d9eaa4af55ecc4d05) (MIT/Apache-2.0) | Windows, Linux, Android; macOS нет | GStreamer по умолчанию, mpv на Linux; на Windows кадры идут D3D11-текстурой через WebView2 TextureStream в настоящий `<video>` |

Известные проблемы, подтверждённые источниками:

- **Windows:** прозрачный WebView2 над соседним дочерним HWND не композитится; прозрачные пиксели показывают то, что за всем top-level окном, а не соседа ([airspace](https://github.com/lukr54/airspace/tree/9a3196b33d5f142660e8dfbcd3b0ae1ffa7e2a36)). Отсюда два рабочих шаблона: отдельное окно позади или вырезание области.
- **macOS:** прозрачность включается приватным API; с ним путь в Mac App Store рискован. Прозрачное окно непрерывно перекомпоновывается: ~8-кратная мощность GPU против непрозрачного варианта ([tauri#15471](https://github.com/tauri-apps/tauri/issues/15471)). Разделение «fullscreen API» и «transparent API» обсуждалось и было закрыто через wry#1779 ([tauri#15487](https://github.com/tauri-apps/tauri/issues/15487)), но Cathode на Tauri 2 всё ещё включает feature `macos-private-api`.
- **macOS, OpenGL:** Apple объявила OpenGL устаревшим, но libmpv render API даёт OpenGL, D3D11 (только Windows) или software; Metal-пути нет ([render.h](https://github.com/mpv-player/mpv/blob/af4a2cd74959d5f734f3d772dae7362c661cf740/include/mpv/render.h), [Rivulet, player_render_mac.rs](https://github.com/baigcoder/rivulet/blob/c40a26ba1004b1c041dabe309d612a30bf68f6dc/src-tauri/src/player_render_mac.rs)).
- **HiDPI:** координаты окна и вырезаемых областей нужно переводить в физические пиксели; ошибка `devicePixelRatio` даёт смещение на масштабе ≠ 100% ([airspace](https://github.com/lukr54/airspace/tree/9a3196b33d5f142660e8dfbcd3b0ae1ffa7e2a36); Cathode использует `convertSizeToBacking` на macOS).
- **Полный экран:** always-on-top окно проигрывает эксклюзивному полному экрану ([airspace](https://github.com/lukr54/airspace/tree/9a3196b33d5f142660e8dfbcd3b0ae1ffa7e2a36)); на Windows нужен borderless-windowed.
- **Linux/Wayland:** `--wid` не работает; Rivulet требует XWayland и выставляет `GDK_BACKEND=x11`/убирает `WAYLAND_DISPLAY`, Cathode идёт через GTK overlay и заявляет Wayland. Прозрачность WebKitGTK на NVIDIA ломается ([wry#1667](https://github.com/tauri-apps/wry/issues/1667)).
- **Мерцание/z-fighting:** общий риск двух независимых поверхностей, если не синхронизировать порядок отрисовки; Wails-проект Shadfin описывает это как причину перейти на два окна ([Shadfin](https://github.com/Shadfin/desktop/tree/cb9fa5d2c3efd7af143787ddd4d92e662d46a4a6)).

### 1.4. Размер дистрибутива и память

- Tauri заявляет, что приложение может быть «as small as 600 KB», потому что webview не входит в поставку ([tauri.app](https://v2.tauri.app/)). Это минимальный пример без фронтенда; наш размер НП.
- Документация AppImage предупреждает, что размер растёт с 2–6 МБ до 70+ МБ, а `bundleMediaFramework` добавляет GStreamer для медиа ([AppImage](https://v2.tauri.app/distribute/appimage/)).
- Память в простое: официальных чисел нет → **НП**. Складывать размер бинарника и память процесса webview нельзя.

### 1.5. Сборка и выпуск

- **macOS:** подпись и notarization описаны в [документации Tauri](https://v2.tauri.app/distribute/sign/macos/): нужен Apple Developer аккаунт, сертификат Developer ID Application, переменные `APPLE_*`; DMG собирается `tauri build --bundles dmg`. Документация прямо требует Apple-устройство для подписи (условия Apple), поэтому подпись macOS нельзя целиком сделать на Linux-CI.
- **Windows:** NSIS и MSI, Authenticode-подпись отдельной страницей документации ([Windows signing](https://v2.tauri.app/distribute/sign/windows/)); **Linux:** deb, rpm, AppImage.
- **Автообновление:** плагин `updater` требует подписи артефактов (minisign), поддерживает статический JSON и GitHub Releases как endpoint. Артефакты: `.app.tar.gz` (macOS), MSI/NSIS (Windows), AppImage (Linux) ([updater](https://v2.tauri.app/plugin/updater/)). Deb/rpm через системный пакетный менеджер, а не плагином.
- Это лучшее совпадение с нашим планом выпуска через GitHub Releases и подписанный фид: схема Tauri уже такая (JSON-манифест + отдельная подпись каждого артефакта).

### 1.6. Зрелость

- Версия: `tauri` 2.13.1 в crates.io; параллельно публикуется 3.0.0-alpha.7 ([crates.io](https://crates.io/crates/tauri)).
- Активность: репозиторий [tauri-apps/tauri](https://github.com/tauri-apps/tauri) на HEAD `5dc4023afbcad80424eac9f69a3c09ed11915901`; около 1300 открытых issues и 208 pull requests на странице репозитория (2026-12-22).
- Основные авторы: Tauri Working Group при Tauri Programme (Commons Conservancy); точное число меняется и в документации не зафиксировано → **НП**. Управление: [governance](https://v2.tauri.app/about/governance/).
- Лицензия: Apache-2.0 OR MIT ([crates.io](https://crates.io/crates/tauri)).

### 1.7. Клавиатура, геймпад, пульт

- Клавиатура и пульт: webview получает обычные `keydown`/`keyup`; D-pad, OK и Back нужно превращать в пространственную навигацию в Kiln. Для глобальных горячих клавиш есть плагин `global-shortcut`.
- Геймпад: Web Gamepad API есть в WebView2 и WKWebView, но **не в WebKitGTK** (по документации `tauri-plugin-gamepad-haptics`). В списке официальных плагинов Tauri геймпада нет; сторонний [`tauri-plugin-gamepad`](https://github.com/DeveloperMindset-com/tauri-plugin-gamepad) даёт полифилл на `gilrs` для основных ОС.
- Для режима «диван» это означает: минимум для первого выпуска — пульт/D-pad как клавиатура; геймпад — через полифилл с проверкой на каждом webview.

## 2. Electrobun

### 2.1. Ядро Rust и механизм вызовов

Electrobun 2.x разделяет CLI Hutch, основной процесс и нативный core на Zig/ObjC/C++. Главный процесс можно писать на TypeScript (Bun или экспериментальный Cottontail), Zig, Rust, Go или Odin; Rust поддержан с закреплённым toolchain 1.99.1 ([compatibility](https://docs.electrobun.dev/electrobun/guides/compatability)). Значит, ядро Plasma теоретически может быть главным процессом, без отдельного sidecar.

Мост — типизированный RPC по схеме с двумя сторонами (`bun`/`webview`), запросами и сообщениями. `rpc.request.add(params, { maxRequestTime })` возвращает типизированный ответ; таймаут задаётся на RPC или на отдельный запрос, `Infinity` его отключает ([Electroview](https://docs.electrobun.dev/electrobun/apis/browser/electroview-class)). Это ближе к `invoke`, чем у Electron: схема общая для обеих сторон и проверяется компилятором. Отмены в публичном API не описано; обработка ошибок и коды в документации RPC не описаны → **НП**.

Транспорт по умолчанию — WebSocket на `127.0.0.1` с токеном и шифрованием; в 2.0.8 можно включить нативный мост `runtime.rpcTransport: "native"` ([Electroview](https://docs.electrobun.dev/electrobun/apis/browser/electroview-class)).

### 2.2. Webview по ОС и последствия для Solid/DOM

По умолчанию системные webview: WKWebView (macOS 14+), WebView2 (Windows), WebKitGTK 4.1 (Linux). При желании встраивается CEF с закреплённым Chromium. На Linux даже с CEF нужны GTK 3, WebKitGTK 4.1, Ayatana AppIndicator и librsvg ([compatibility](https://docs.electrobun.dev/electrobun/guides/compatability)).

Для Solid/DOM картина та же, что у Tauri на macOS/Linux, с двумя отличиями: macOS 14+ отсекает старые WebKit, а опция CEF даёт единый Chromium ценой размера. WebKitGTK-риски (DMA-BUF, прозрачность, Gamepad) остаются.

### 2.3. Нативный плеер

**Живых проектов с mpv на Electrobun на 2026-12-22 не найдено** ни в документации, ни поиском по GitHub. Это не значит «нельзя»: API даёт прозрачные окна (`transparent`, `passthrough`), прозрачные view (`startTransparent`), нативные указатели (`win.ptr`, `view.ptr`) как escape hatch и нативные GPU-поверхности `<electrobun-wgpu>`; main process может быть на Rust ([BrowserWindow](https://docs.electrobun.dev/electrobun/apis/browser-window), [BrowserView](https://docs.electrobun.dev/electrobun/apis/browser-view), [architecture](https://docs.electrobun.dev/electrobun/guides/architecture/overview)). Прямого примера, где Rust-процесс рисует libmpv в эти поверхности, нет.

Но это недоказанный путь: нет примера, нет известных проблем и нет проверки, что порядок нативных view/окон на всех трёх ОС даст видео под HTML. Для медиаплеера это главный риск.

### 2.4. Размер дистрибутива и память

- Сайт заявляет «about a megabyte» для hello world на системном webview ([electrobun.dev](https://electrobun.dev/electrobun)); с CEF или WGPU размер будет другим, конкретное число НП.
- Память в простое: опубликованных чисел не найдено → **НП**.

### 2.5. Сборка и выпуск

- Артефакты: DMG (macOS), Setup ZIP (Windows), self-extracting `.tar.gz` (Linux); обновления — `update.json` + `.tar.zst` + патчи ([bundling](https://docs.electrobun.dev/electrobun/guides/bundling-and-distribution)).
- Подпись и notarization macOS встроены в Hutch; подпись Windows экспериментальная ([code signing](https://docs.electrobun.dev/electrobun/guides/code-signing)).
- Обновления можно хостить на GitHub Releases (`release.baseUrl` = `.../releases/latest/download`) или любом статическом HTTPS-хосте ([updates](https://docs.electrobun.dev/electrobun/guides/updates)).
- **Важно для нашего требования подписанного фида:** Electrobun проверяет SHA-256 архива, но прямо пишет, что это не подпись метаданных: «The checksum sidecar's tar digest checks the exact payload; it is not a signature of the release metadata. Serve updates over HTTPS and sign distributed applications...» ([updates](https://docs.electrobun.dev/electrobun/guides/updates)). Свою подпись фида придётся добавить.

### 2.6. Зрелость

- Версия: 2.0.8 (npm, stable), идут 2.0.9-beta теги ([npm](https://www.npmjs.com/package/electrobun)).
- Репозиторий: [blackboardsh/electrobun](https://github.com/blackboardsh/electrobun) HEAD `072a602521b076280b6e9ecd9c8c4eabc7e33a95`; активная разработка, 2.x с крупной переработкой ядра на Zig.
- Основные авторы: один публично указанный основной автор — Yoav (YoavCodes), проект компании Blackboard ([homepage](https://electrobun.dev/electrobun)); полный список команды не публикуется → **НП**.
- Лицензия: MIT ([LICENSE на коммите](https://github.com/blackboardsh/electrobun/blob/072a602521b076280b6e9ecd9c8c4eabc7e33a95/LICENSE)).

### 2.7. Клавиатура, геймпад, пульт

Системный webview даёт обычные клавиатурные события; отдельных документированных API геймпада или TV-пульта не найдено → **НП**. На Linux действует ограничение WebKitGTK из §1.7. Экспериментальный Electrobun UI и WGPU-поверхности в расчёт зрелости лучше не брать.

## 3. Electron

### 3.1. Ядро Rust и механизм вызовов

Основной процесс — Node.js, renderer — Chromium ([process model](https://www.electronjs.org/docs/latest/tutorial/process-model)). Rust-ядро можно подключить тремя способами: N-API addon (например, `napi-rs`), utilityProcess/sidecar или обычный дочерний процесс с JSON-RPC по loopback. Первый даёт прямой вызов в процессе, но требует сборки под каждый ABI Electron; второй/третий проще для независимого Rust-ядра.

Мост: `ipcRenderer.invoke(channel, ...args)` → `ipcMain.handle` возвращает promise; для потоков есть `MessagePort`, для типов — `contextBridge` и preload ([IPC](https://www.electronjs.org/docs/latest/tutorial/ipc)). Отмены у `invoke` нет, как и у Tauri; типизация ручная, если не генерировать её из общего контракта. Это дальше от Kiln, чем Tauri, но контракт можно повторить в preload.

### 3.2. Webview по ОС и последствия для Solid/DOM

Electron 45.8.2 несёт Chromium 156.0.8078.159 и Node 24.24.0 ([release](https://releases.electronjs.org/release/v45.8.2)). Один движок на Windows, macOS и Linux: Solid/DOM получает одинаковые CSS, WebGL, медиа и Gamepad API, без WebKitGTK. Цена — размер и обязательное обновление всего Chromium вместе с приложением.

### 3.3. Нативный плеер

| Проект (коммит) | ОС | Как встроено |
| --- | --- | --- |
| [empv](https://github.com/linmi/empv/tree/1ffeb0f32ffc1bc937b8c73237e244db23bd222e) (pre-1.0) | macOS, Windows, Linux | Rust/N-API addon. macOS: `vo=libmpv` в IOSurface → `CALayer` под или над web contents. Windows/Linux: дочернее окно mpv `--wid` **над** web contents. Нативный Wayland не поддержан, Linux требует X11/XWayland |
| [electron-libmpv](https://github.com/REVENGE977/electron-libmpv/tree/5d54fe0d451c1ae1a64b583e284340cea0c58048) | Windows, Linux, macOS 11+ | libmpv render → общие GPU-текстуры → `sharedTexture` API Electron; HDR RGBA16F заявлен, Linux через helper-процесс с DMA-BUF |
| [electron-mpv-video](https://github.com/yscoder/electron-mpv-video/tree/4944079b4133715848ea3c3bdaf99742b8c68406) | macOS arm64, Windows x64 (Linux нет) | libmpv → shared texture/WebGPU `VideoFrame`, либо software-режимы WebGL/Canvas2D; требует Electron 40+ для shared texture |
| [IPTVnator](https://github.com/4gray/iptvnator/tree/884ebdbe4e96a91b8a5d0d39794af24aaf42ba25) | macOS, Windows, Linux | macOS: render API в `NSOpenGLView`, потому что `wid` дал чёрное видео. Windows: дочерний HWND + `wid`. Linux: X11/XWayland дочернее окно + отдельный процесс `mpv --wid`; нативный Wayland не реализован ([документ на 2e3a486](https://github.com/4gray/iptvnator/blob/2e3a486ece803a7c177f2570f8a4caf5ce9011ef/docs/architecture/embedded-mpv-native.md)) |

Экспериментальный [`sharedTexture`](https://www.electronjs.org/docs/latest/api/shared-texture) (Electron 40+) — самый чистый путь для оверлея: видео приходит в renderer как `VideoFrame` и участвует в композиции Chromium, поэтому HTML-контролы, тултипы, анимации и масштабирование работают без прозрачных окон. Ограничения: API помечен Experimental; нужен libmpv, собранный под ABI; проекты выше в основном pre-1.0.

Известные проблемы:

- macOS `wid` даёт чёрную поверхность; нужен render API ([IPTVnator](https://github.com/4gray/iptvnator/blob/2e3a486ece803a7c177f2570f8a4caf5ce9011ef/docs/architecture/embedded-mpv-native.md)).
- Linux: нативный Wayland не поддержан в empv и IPTVnator; используется X11/Xwayland ([empv](https://github.com/linmi/empv/tree/1ffeb0f32ffc1bc937b8c73237e244db23bd222e), [IPTVnator](https://github.com/4gray/iptvnator/blob/2e3a486ece803a7c177f2570f8a4caf5ce9011ef/docs/architecture/embedded-mpv-native.md)).
- Конфликт символов libmpv с `libffmpeg`/аллокатором Electron на Linux решают отдельным helper-процессом ([IPTVnator](https://github.com/4gray/iptvnator/blob/2e3a486ece803a7c177f2570f8a4caf5ce9011ef/docs/architecture/embedded-mpv-native.md), [electron-libmpv](https://github.com/REVENGE977/electron-libmpv/tree/5d54fe0d451c1ae1a64b583e284340cea0c58048)).
- Встраивание чужих нативных окон в Electron исторически ограничено ([electron#10547](https://github.com/electron/electron/issues/10547)).

### 3.4. Размер дистрибутива и память

- Размер: zip-архивы рантайма Electron 45.8.2 с GitHub Releases — 124 257 934 байт (118,5 МиБ) linux-x64, 158 598 101 байт (151,3 МиБ) win32-x64, 121 176 633 байта (115,6 МиБ) darwin-arm64. Это рантайм, а не установленное приложение с нашими ассетами и mpv; установленный размер будет больше ([releases](https://github.com/electron/electron/releases/tag/v45.8.2)).
- Память в простое: официальных опубликованных чисел нет → **НП**. Таблица Wails ниже приводит ~100 МБ+ для Electron, но это заявление Wails без методики.

### 3.5. Сборка и выпуск

- Упаковка: Electron Forge или electron-builder; установщики NSIS/MSI, DMG, AppImage/deb/rpm.
- Подпись/notarization: Apple Developer ID + `@electron/notarize` (или встроенные шаги electron-builder); Windows Authenticode.
- Автообновление: встроенный `autoUpdater` (Squirrel) или `electron-updater`; GitHub Releases поддерживается через `update-electron-app`/update.electronjs.org или провайдер electron-builder ([autoUpdater](https://www.electronjs.org/docs/latest/api/auto-updater)). Подлинность опирается на подпись приложения, отдельного подписанного фида как у Tauri нет.

### 3.6. Зрелость

- Версия 45.8.2 от 2026-12-18 ([release](https://releases.electronjs.org/release/v45.8.2)).
- Репозиторий [electron/electron](https://github.com/electron/electron) HEAD `54b8578b4db6f629df14f2ee884235863ef710c8`; огромный проект с регулярными мажорными релизами.
- Основные авторы: команда мейнтейнеров Electron в OpenJS Foundation; точный состав и число меняются → **НП** ([governance](https://github.com/electron/governance)).
- Лицензия: MIT ([npm](https://www.npmjs.com/package/electron)).

### 3.7. Клавиатура, геймпад, пульт

Chromium даёт Gamepad API и обычные клавиатурные события; глобальные горячие клавиши — `globalShortcut`. Это лучшая из четырёх оболочек поддержка геймпада «из коробки». Пульт/D-pad всё равно требует пространственной навигации в Kiln.

## 4. Wails

### 4.1. Ядро Rust и механизм вызовов

Основной процесс и бэкенд — Go; webview системный ([architecture](https://github.com/wailsapp/wails/blob/85b6a71c97b753d536720da4909ab5d3ec536ef4/docs/mpress/content/concepts/architecture.md)). Rust-ядро можно подключить как CGO-библиотеку (static/shared) или как отдельный процесс. Это дополнительный языковой шов по сравнению с Tauri.

Мост:

- Генерируются типизированные TS/JS-биндинги из Go-сервисов; вызов возвращает `Promise<T> & { cancel(): void }`, а Go-метод может принимать `context.Context` ([binding system](https://github.com/wailsapp/wails/blob/85b6a71c97b753d536720da4909ab5d3ec536ef4/docs/mpress/content/contributing/binding-system.md), [bridge §Cancellation](https://github.com/wailsapp/wails/blob/85b6a71c97b753d536720da4909ab5d3ec536ef4/docs/mpress/content/concepts/bridge.md)).
- Это единственная из четырёх оболочек с отменой в сгенерированном вызове «из коробки»; по форме Kiln это даже ближе к желаемому контракту, чем Tauri.
- Ошибки: Go-метод возвращает `(value, error)`; как именно ошибка приходит в JS, проверять в реализации → **НП**.
- События: единая система Go ↔ JavaScript; также есть `app.Event` в Manager API ([manager API](https://v3.wails.io/concepts/manager-api)).

### 4.2. Webview по ОС и последствия для Solid/DOM

Windows WebView2, macOS WKWebView, Linux по умолчанию GTK4 + WebKitGTK 6.0; для старых дистрибутивов есть legacy-путь GTK3/WebKitGTK 4.1, который по документации планируют удалить в v3.1 ([Linux packaging](https://github.com/wailsapp/wails/blob/85b6a71c97b753d536720da4909ab5d3ec536ef4/docs/mpress/content/guides/build/linux.md)). Для Solid/DOM это лучше, чем GTK3-путь Tauri, но WebKitGTK остаётся WebKitGTK: те же риски DMA-BUF/прозрачности/геймпада. Wails AppImage пакует WebKit и helper-процессы ([там же](https://github.com/wailsapp/wails/blob/85b6a71c97b753d536720da4909ab5d3ec536ef4/docs/mpress/content/guides/build/linux.md)).

### 4.3. Нативный плеер

- [Shadfin/desktop](https://github.com/Shadfin/desktop/tree/cb9fa5d2c3efd7af143787ddd4d92e662d46a4a6) — живой пример Wails + mpv. Архитектура: два окна, родительское с плеером и дочернее с webview, чтобы оконный менеджер решал z-order. Автор прямо описывает z-fighting и падение webview до частоты видео при синхронизации кадров; **сейчас только Windows**, macOS «теоретически», Linux сложнее из-за X11/Wayland.
- Wails v3 умеет несколько окон и даёт `window.NativeWindow()` для доступа к нативному дескриптору окна ([changelog](https://github.com/wailsapp/wails/blob/85b6a71c97b753d536720da4909ab5d3ec536ef4/docs/mpress/content/changelog.md)); значит, встраивание возможно, но кросс-платформенного примера с libmpv не найдено.
- На macOS прозрачный webview требует приватного API и сборки с тегом `private_mac_apis`; без него webview остаётся непрозрачным даже при прозрачном фоне окна ([frameless](https://github.com/wailsapp/wails/blob/85b6a71c97b753d536720da4909ab5d3ec536ef4/docs/mpress/content/features/windows/frameless.md)). Это тот же барьер, что у Tauri, но явно документированный.

### 4.4. Размер дистрибутива и память

Документация Wails приводит таблицу: bundle ~15 МБ, память ~10 МБ, старт <0,5 с против Electron ~150 МБ, ~100 МБ+ и 2–3 с ([architecture](https://github.com/wailsapp/wails/blob/85b6a71c97b753d536720da4909ab5d3ec536ef4/docs/mpress/content/concepts/architecture.md)). Это заявление производителя без методики измерения; независимо не проверено. Для пустого приложения оно может быть верным, но с WebKitGTK-процессами и mpv цифра «в простое» будет другой → **НП**.

### 4.5. Сборка и выпуск

- Встроенный updater v3: провайдеры GitHub Releases, keygen.sh, Sparkle AppCast, собственный протокол Wails; проверка по публичному ключу, атомарная замена, откат, UI по умолчанию ([updater](https://github.com/wailsapp/wails/blob/85b6a71c97b753d536720da4909ab5d3ec536ef4/docs/mpress/content/guides/updater.md)).
- Подпись и notarization: встроенные задачи CLI для macOS/Windows/Linux (PGP для deb/rpm) ([signing](https://github.com/wailsapp/wails/blob/85b6a71c97b753d536720da4909ab5d3ec536ef4/docs/mpress/content/guides/build/signing.md)).
- Установщики: AppImage, DEB, RPM, Arch; macOS `.app`/DMG; Windows NSIS (по умолчанию) и MSIX ([Windows packaging](https://github.com/wailsapp/wails/blob/85b6a71c97b753d536720da4909ab5d3ec536ef4/docs/mpress/content/guides/build/windows.md)).
- Совместимость с GitHub Releases и подписанным фидом: высокая, но формат фида свой (Wails Update Manifest), не наш.

### 4.6. Зрелость

- Версия: README объявляет v3.0.0 стабильной; в репозитории есть тег v3.1.0 и заметка о выпуске v3.1 ([releases](https://github.com/wailsapp/wails/releases)). Состав v3.1 в этой задаче не проверялся.
- Репозиторий [wailsapp/wails](https://github.com/wailsapp/wails) HEAD `85b6a71c97b753d536720da4909ab5d3ec536ef4`; активная разработка, регулярные релизы.
- Основные авторы: 2 мейнтейнера по [credits](https://v3.wails.io/credits) — Lea Anthony (владелец и ведущий разработчик) и Atterpac; плюс сообщество.
- Лицензия: MIT ([LICENSE](https://github.com/wailsapp/wails/blob/85b6a71c97b753d536720da4909ab5d3ec536ef4/LICENSE)).

### 4.7. Клавиатура, геймпад, пульт

- Глобальные привязки клавиш: `app.KeyBinding` ([manager API](https://v3.wails.io/concepts/manager-api)); обычные события приходят в webview.
- Геймпад: в репозитории есть пример Web API, включая Gamepad ([web-apis](https://github.com/wailsapp/wails/tree/85b6a71c97b753d536720da4909ab5d3ec536ef4/v3/examples/web-apis)); на Linux ограничение WebKitGTK.
- Пульт: клавиатурные события + пространственная навигация Kiln.

## 5. Другие оболочки

**wry/tao (Rust, 0.58.2).** Это низкоуровневая библиотека, на которой стоит Tauri: системные webview (WebView2/WKWebView/WebKitGTK), окна и обработка событий ([wry](https://github.com/tauri-apps/wry), HEAD `53c99f5dfa3ba5227f73ca2f45290a9c27db439d`). Готовой оболочки нет: IPC, updater, упаковку и права нужно писать самому. Имеет смысл только если оконная модель Tauri помешает композитингу видео; тогда мы контролируем порядок окон и нативных view напрямую. Лицензия Apache-2.0/MIT, память и размер НП.

**Оболочки со встроенным Chromium (CEF, NW.js).** Дают единый движок, как Electron, но тянут тот же размер и требуют своей интеграции; Electrobun уже умеет опциональный CEF, Electron несёт Chromium по умолчанию. Отдельно в первый выпуск не нужны.

## 6. Альтернативы libmpv для встраивания

| Вариант | Лицензия | Что даёт для наших требований | Встраивание и риск |
| --- | --- | --- | --- |
| **libmpv** (mpv 0.42.0, HEAD `af4a2cd74959d5f734f3d772dae7362c661cf740`) | mpv целиком GPLv2+ по умолчанию; libmpv можно собрать LGPLv2.1+ с `-Dgpl=false`, но при этом отключаются некоторые возможности, включая Linux X11 VO ([Copyright](https://github.com/mpv-player/mpv/blob/af4a2cd74959d5f734f3d772dae7362c661cf740/Copyright)) | Полный набор через FFmpeg: MKV, HEVC, AV1, HDR-метаданные, AC3/E-AC3/DTS/TrueHD, SRT/ASS/PGS, выбор дорожек, HTTP Range. Лучшее покрытие для медиаплеера | `--wid` только X11/win32/Android; render API (OpenGL, D3D11 на Windows, software) встраивается в своё окно/текстуру ([render.h](https://github.com/mpv-player/mpv/blob/af4a2cd74959d5f734f3d772dae7362c661cf740/include/mpv/render.h)). Уже проверен в Cathode/Rivulet/empv/IPTVnator. Главный риск — прозрачность и композитинг, а не кодеки |
| **libVLC** | libVLC под LGPL, VLC-приложение GPLv2+; условия по компонентам различаются ([VideoLAN legal](https://www.videolan.org/legal.html)) | Широкие кодеки и контейнеры, субтитры, дорожки; HDR и PGS проверять отдельно. Rivulet использует libVLC на Android TV | Встраивание в чужое окно через `libvlc_media_player_set_*`; на Linux Wayland/X11 и оверлей требуют проверки. Опыта с нашей GL-поверхностью в целевых оболочках не найдено → **НП** |
| **FFmpeg + свой рендер** | LGPL2.1+ ядро; GPL2+ при `--enable-gpl` ([FFmpeg legal](https://ffmpeg.org/legal.html)) | Максимальный контроль, но надо самому сделать синхронизацию A/V, рендер, HDR-тонмаппинг, ASS/PGS-субтитры, выбор дорожек и hwdec на каждой ОС | Долгая разработка; оправдано только если libmpv отвергнут по лицензии или архитектуре |
| **GStreamer** | LGPL; лицензии плагинов разные ([legal FAQ](https://gstreamer.freedesktop.org/documentation/frequently-asked-questions/legal.html)) | Гибкий pipeline, аппаратное декодирование плагинами, субтитры и оверлеи; HDR и Dolby-кодеки зависят от набора плагинов | Поставка плагинов на Windows/macOS/Linux — отдельная работа; встраивание в GL-поверхность возможно, но проверять каждую ОС → **НП** |

Короткий вывод: для наших кодеков, субтитров и выбора дорожек libmpv — самый прямой путь; VLC — резерв, GStreamer и свой рендер на FFmpeg — дорогие варианты без явного выигрыша.

## 7. Что это значит для Kiln

- Контракт `invoke` ложится на Tauri почти один в один; отмена и коды ошибок должны быть частью контракта команд ядра, а не оболочки.
- Webview на десктопе исполняет только Solid/DOM-часть Kiln; видео не должно идти через JS-мост. Плеер остаётся нативной поверхностью под/над webview, а Kiln рисует контролы.
- Если Kiln понадобится полностью предсказуемый DOM-движок на всех трёх ОС, это аргумент за Electron или за CEF, а не за смену UI-фреймворка.
- Пространственная навигация, фокус и обработка пульта остаются в Kiln; оболочка даёт только клавиатурные события, окна и геймпад-полифилл (если есть).

## Не проверено

- Память в простое для Tauri, Electron и Electrobun; независимой проверки заявленных ~10 МБ у Wails нет.
- Размер нашего приложения (не hello world) во всех оболочках; размер установленного Electron и Tauri AppImage с нашими ассетами и mpv.
- Реальное воспроизведение MKV/HEVC/AV1, HDR/Dolby Vision, AC3/E-AC3/DTS/TrueHD, ASS/PGS и HTTP Range на десктопе через libmpv: кодеки заявлены mpv/FFmpeg, но на наших сборках не проверялись.
- Встраивание mpv в Electrobun: живых примеров не найдено, схема возможна только по API.
- Прозрачность и композитинг на macOS под нагрузкой видео; цена непрерывного рекомпозита на нашей сцене.
- WebKitGTK на целевых дистрибутивах: версия, NVIDIA, Wayland, прозрачность, WebGL и Gamepad.
- Windows: z-order, фокус, Alt-Tab и полноэкранный режим при двух top-level окнах.
- Геймпады и ТВ-пульты: фактическое поведение на каждом webview; поддержка Gamepad API в WebKitGTK ограничена.
- Подпись, notarization и автообновление: описаны по документации, ни одна из них не запускалась.
- HDR на десктопе и аппаратное декодирование конкретных GPU.
