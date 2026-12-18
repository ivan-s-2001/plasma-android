# RELEASE-INVENTORY: лицензии и статусы к выпуску

> **Дата:** 2026-12-15
> **Ветка:** текущая копия от `main`
> **Область:** инвентаризация лицензий сторонних компонентов, экрана лицензий в приложении и фактических статусов задач A37, A39, A40.

---

## 1. Лицензии сторонних компонентов

### 1.1. Зависимости сборки APK (`releaseRuntimeClasspath`)

По выводу `./gradlew :app-tv:dependencies --configuration releaseRuntimeClasspath` (exit 0) в релизном classpath разрешено **230** уникальных внешних артефактов (с учётом транзитивных зависимостей), описанных в `gradle/libs.versions.toml` и `build.gradle.kts` модулей.

| Группа / компонент | Версия | Лицензия (по POM / манифесту) | Требования | Риск совместимости (GPLv3 разрешена) |
| --- | --- | --- | --- | --- |
| AndroidX (`core-ktx`, `activity-compose`, `compose-*`, `tv-material`, `media3-*`, `lifecycle-*`, `navigation3-*`, `datastore-*`, `room-*`, `material-icons-core`) | `coreKtx 1.19.1`, `activityCompose 1.13.0`, `composeBom 2026.09.00`, `tvMaterial 1.1.0`, `media3 1.11.1`, `lifecycle 2.11.0`, `navigation3 1.2.1`, `datastore 1.3.0`, `room 2.8.5`, `materialIconsCore 1.7.8` | Apache-2.0 | Сохранение copyright и текста Apache-2.0 / NOTICE | Низкий (совместима с GPLv3) |
| `androidx.datastore:datastore-preferences-external-protobuf` | `1.3.0` | BSD-3-Clause | Сохранение copyright и текста BSD-3-Clause | Низкий (совместима с GPLv3) |
| JetBrains Kotlin / `kotlinx-coroutines-core` / `kotlinx-serialization-json` | `kotlin 2.4.21`, `coroutines 1.11.0`, `serialization 1.13.0` | Apache-2.0 | Сохранение copyright и текста Apache-2.0 | Низкий |
| Ktor (`ktor-server-cio`, `ktor-server-websockets`) | `3.6.2` | Apache-2.0 | Сохранение copyright и текста Apache-2.0 | Низкий |
| OkHttp (`okhttp`, `okhttp-coroutines`, `okhttp-tls`) | `5.5.1` | Apache-2.0 | Сохранение copyright и текста Apache-2.0 | Низкий |
| Coil (`coil-compose`, `coil-network-okhttp`) | `3.6.3` | Apache-2.0 | Сохранение copyright и текста Apache-2.0 | Низкий |
| `com.github.seancfoley:ipaddress` | `5.6.2` | Apache-2.0 | Сохранение текста лицензии (`app-tv/src/main/assets/licenses/ipaddress-5.6.2.txt` уже в ассетах) | Низкий |
| `com.google.zxing:core` | `3.5.3` | Apache-2.0 (в POM лицензия не указана, текст в `app-tv/src/main/assets/licenses/zxing-3.5.3.txt`) | Сохранение текста Apache-2.0 | Низкий |
| `com.google.guava:guava` / `failureaccess` | `33.3.1-android` / `1.0.2` | Apache-2.0 (в POM лицензия не указана) | Сохранение текста Apache-2.0 | Низкий |
| `org.slf4j:slf4j-api` / `slf4j-nop` | `2.0.20` / `2.0.17` | MIT (в POM лицензия не указана) | Сохранение copyright и текста MIT | Низкий |
| `com.suyashbelekar:exoplayerhdrutils` | `0.3.0` | MIT | Сохранение copyright и текста MIT | Низкий |
| Заимствования из Just+ Player (`DeferredOpenDataSource.kt:26`, `MkvCuesLink.kt:33`) | — | Unlicense | Ограничений нет | Низкий |

### 1.2. AAR встроенного торрент-движка (`gradle/engine.properties`)

- **Компонент:** `nuvio-engine-android-0.1.8-plasma.1.aar` (форк `plasma-media/nuvio-engine`, тег `v0.1.8-plasma.1`, SHA-256 `09f38c28060c1f4ca798c680144cfcefcb3833635377a4d21ec993ce73f27c1e`).
- **Состав native-библиотек** (по `engine/embedded/README.md:44-52`): NDK 29.0.14206865, `libtorrent 2.0.16`, `OpenSSL 3.5.10`, `Boost`, `try_signal`.
- **Лицензии и требования:** `NUVIO_ENGINE_LICENSE.txt` и `NUVIO_ENGINE_THIRD_PARTY_NOTICES.md` (вложены в релиз движка: `libtorrent` — BSD-3-Clause, `OpenSSL` — Apache-2.0, `Boost` — BSL-1.0). Требуется включение текстов лицензий и `THIRD_PARTY_NOTICES` в экран лицензий APK.
- **Риск совместимости:** низкий (совместимы с GPLv3).

### 1.3. Native-библиотеки воспроизведения (`third_party/`)

| Компонент | Версия | Лицензия | Требования | Риск совместимости |
| --- | --- | --- | --- | --- |
| `io.put:media3-ffmpeg-decoder` (`third_party/media3-ffmpeg-decoder/`) | `1.11.1+1` | Apache-2.0 + FFmpeg **LGPLv2.1** (`COPYING.LGPLv2.1`, `FFMPEG-LICENSE.md`, `NOTICE`) | Атрибуция, NOTICE, **предоставление исходников/инструкций пересборки FFmpeg** по LGPLv2.1 | Средний: требует публикации исходников/скриптов сборки FFmpeg при релизе |
| `io.github.anilbeesetti:nextlib-media3ext` (`third_party/nextlib-media3ext/`) | `1.11.1-0.18.0` | **GPL-3.0** (`LICENSE`), FFmpeg 9.0.1 **LGPL-3.0** (`FFmpeg-LGPL-3.0`), `dav1d` BSD-2-Clause (`dav1d-LICENSE`) | **GPL-3.0** (открытие исходников приложения при распространении), сохранение `FFmpeg-LGPL-3.0` и `dav1d-LICENSE` | **Высокий организационно / допустим по `docs/11-decisions.md`**: GPLv3 разрешена решением владельца от 2026-11-16, но к релизу обязательна публикация исходников APK |
| `playback-compat` (`third_party/playback-compat/`, `lib-decoder-av1-1.11.1.aar`) | `1.11.1` / TorrStream v1.1.41 | **GPL-3.0** (`LICENSE`), `cpu-features` (BSD-2-Clause), `dav1d` (BSD-2-Clause), `hdr` (MIT/BSD), `libdovi` (MIT) | GPL-3.0 (исходники) + сохранение всех 5 файлов лицензий | Допустим по `docs/11-decisions.md` при открытии исходников |

### 1.4. Веб-приложение телефона (`remote-web/`)

По `remote-web/package.json` и `remote-web/pnpm-lock.yaml` (только prod-зависимости, `devDependencies` в бандл `assets/remote/` не входят):

| Пакет | Версия | Лицензия | Требования | Риск |
| --- | --- | --- | --- | --- |
| `solid-js` | `2.0.4` | MIT | Сохранение copyright и текста MIT | Низкий |
| `@solidjs/web` | `2.0.4` | MIT | Сохранение copyright и текста MIT | Низкий |

### 1.5. Шрифты и ассеты (`ui/design`, `docs/design/brand`)

- **Шрифт `Inter`** (`ui/design/src/main/res/font/inter_{regular,medium,semibold,bold}.ttf`): лицензия **SIL OFL 1.1** (`ui/design/src/main/res/raw/license_inter.txt`). Требование: не продавать шрифт отдельно, сохранять текст OFL 1.1. Риск: низкий.
- **Бренд-ассеты** (`docs/design/brand/`): собственные иконки/баннеры Plasma TV (`ic_plasma_mark*`, `ic_launcher*`, `tv_banner.png`). Словесный знак использует Inter Display Bold (SIL OFL 1.1), переведённый в кривые (`docs/design/brand/README.md:11`).
- **Атрибуция TMDB**: логотип `tmdb_logo_primary_short` и строка `R.string.tmdb_attribution` отображаются в `AboutSection.kt` (проверено `TmdbAttributionTest.kt:54-58`).

---

## 2. Что уже есть в приложении для показа лицензий и чего не хватает

### Что уже есть
- В `AboutSection.kt:101,107` есть пункт «Уведомления / Лицензии» (`R.string.about_notices`), открывающий `OpenSourceLicenses` (`app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/OpenSourceLicenses.kt:45`).
- В `OpenSourceLicenses.kt:27-42` выводятся 6 позиций:
  1. `Inter` (`res/raw/license_inter.txt`)
  2. `AndroidX Media3 · Compose` (`media3-ffmpeg-decoder/LICENSE`)
  3. `ZXing` (`zxing-3.5.3.txt`)
  4. `media3-ffmpeg-decoder` (`NOTICE`, `LICENSE`, `FFMPEG-LICENSE.md`, `COPYING.LGPLv2.1`)
  5. `nextlib-media3ext` (`LICENSE`, `FFmpeg-LGPL-3.0`, `dav1d-LICENSE`)
  6. `playback-compat` (`LICENSE`, `cpu-features-LICENSE`, `dav1d-LICENSE`, `hdr-LICENSE`, `libdovi-LICENSE`)

### Чего не хватает к выпуску
1. **`ipaddress-5.6.2.txt`** уже лежит в `app-tv/src/main/assets/licenses/ipaddress-5.6.2.txt`, но **не добавлен** в список `licenses` в `OpenSourceLicenses.kt:27-42`.
2. **`nuvio-engine`** (`NUVIO_ENGINE_LICENSE.txt`, `NUVIO_ENGINE_THIRD_PARTY_NOTICES.md` — `libtorrent`, `OpenSSL`, `Boost`, `try_signal`) отсутствует в `assets/licenses/` и `OpenSourceLicenses.kt`.
3. **Остальные runtime-зависимости** с отдельными лицензиями или обязательным NOTICE: `datastore-preferences-external-protobuf` (BSD-3-Clause), `slf4j-api`/`slf4j-nop` (MIT), `exoplayerhdrutils` (MIT), `solid-js` / `@solidjs/web` (MIT, бандл `assets/remote/`), а также Apache-2.0 библиотеки (`Ktor`, `OkHttp`, `Coil`, `Room`, `Guava`, `Kotlin`/`kotlinx`, `Navigation3`) и `Just+ Player` (Unlicense).
4. **Организационное требование GPL-3.0 / LGPL**: публикация исходников приложения (из-за `nextlib-media3ext` и `playback-compat` под GPL-3.0) и инструкций/исходников FFmpeg (`media3-ffmpeg-decoder` LGPLv2.1).

---

## 3. Статусы задач A37, A39, A40 по факту кода

### A37 — Проверка, загрузка и установка обновления APK
- **Строка в `docs/10-roadmap.md:131`:** статус `сделано` (аппаратно → A02).
- **Реализовано в коде:**
  - `app-tv/src/main/AndroidManifest.xml:5` — разрешение `REQUEST_INSTALL_PACKAGES`.
  - `app-tv/src/main/kotlin/app/plasmatv/tv/data/update/UpdateRepository.kt:79,290` — проверка обновлений, загрузка APK, сохранение статуса.
  - `app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt:117` — инициализация `UpdateRepository`.
  - `app-tv/src/main/kotlin/app/plasmatv/tv/ui/update/HomeUpdate.kt:58,66,94` — диалог предложения обновления на Главной и в «О приложении», блокировка заставки при загрузке.
- **Чего нет / не проверено:** по `docs/10-roadmap.md:247` установка настоящего APK и настоящий GitHub-релиз не проверялись на физическом ТВ (перенесено в A02).

### A39 — Заставка и OLED-защита при паузе
- **Строка в `docs/10-roadmap.md:134`:** статус `сделано` (аппаратно → A02).
- **Реализовано в коде:**
  - `app-tv/src/main/kotlin/app/plasmatv/tv/ui/components/ScreensaverHooks.kt:8-27` — `ScreensaverArt`, `LocalScreensaverArt`, `ReportScreensaverArt`, `BlockScreensaver`.
  - `app-tv/src/main/kotlin/app/plasmatv/tv/ui/PlasmaShell.kt:133,141,243-245` — оверлей `Screensaver(screensaverArt.url)`, перехват клавиши пробуждения.
  - `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/InterfaceSection.kt:44,71-79` — настройка таймаута `SCREENSAVER_MINUTES` (`ScreensaverTiming.TIMEOUT_CHOICES`).
  - `app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackScreen.kt:260-275` — `BlockScreensaver()` во время воспроизведения и OLED-затемнение после `ScreensaverTiming.OLED_PAUSE_MS` на паузе с пробуждением по нажатию без действия.
- **Чего нет / не проверено:** аппаратная проверка на реальном ТВ и OLED-панели (перенесено в A02).

### A40 — Голосовой ввод и deep links
- **Строка в `docs/10-roadmap.md:135`:** статус `сделано` (аппаратно → A02; глобальный поиск Google TV требует Q13).
- **Реализовано в коде:**
  - `app-tv/src/main/AndroidManifest.xml:9,21,96` — `RECORD_AUDIO`, `<queries>` для сервиса распознавания речи, intent-filter для `plasma://title/tmdb:movie:<id>` и `plasma://title/tmdb:tv:<id>`.
  - `app-tv/src/main/kotlin/app/plasmatv/tv/MainActivity.kt:26` — обработка входящих `plasma://` ссылок.
  - `app-tv/src/main/kotlin/app/plasmatv/tv/ui/navigation/Navigator.kt:46` — навигация по `plasma://title/…` поверх Главной.
  - `app-tv/src/main/kotlin/app/plasmatv/tv/ui/catalog/VoiceSession.kt:29,50` и `VoiceInput.kt:21-41,79-111` — `SpeechRecognizer`, `RecognizerIntent.ACTION_RECOGNIZE_SPEECH`, запрос `RECORD_AUDIO` по нажатию.
  - `app-tv/src/main/kotlin/app/plasmatv/tv/ui/catalog/SearchScreen.kt:69` — интеграция `rememberVoiceSession` в поиск.
- **Чего нет / не проверено:**
  - Глобальный поиск Google TV (`SearchableInfo` / `ContentProvider`) не реализован и заблокирован открытым вопросом **Q13** (`docs/10-roadmap.md:298`).
  - Реальный микрофон на физическом ТВ не проверялся (перенесено в A02).
