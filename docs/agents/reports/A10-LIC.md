# A10-LIC: экран лицензий полный и проверяемый

> **Дата:** 2026-12-15
> **Ветка:** `a10-lic-licenses-screen`
> **Основание:** [RELEASE-INVENTORY.md](RELEASE-INVENTORY.md)

## Что сделано

1. **Генерация списка и текстов лицензий из `releaseRuntimeClasspath`** ([`gradle/licenses.gradle.kts`](../../../gradle/licenses.gradle.kts), [`app-tv/build.gradle.kts`](../../../app-tv/build.gradle.kts), [`OpenSourceLicenses.kt`](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/OpenSourceLicenses.kt)):
   - Зарегистрирована кэшируемая задача Gradle `generateLicenseNotices` (без сетевых запросов во время сборки, совместима с Configuration Cache и `--offline`).
   - Для каждого `ModuleComponentIdentifier` в `releaseRuntimeClasspath` извлекаются метаданные из локального `.pom` (включая `<parent>` POM), встроенные `LICENSE*` / `NOTICE*` / `COPYING*` из `.jar` / `.aar` (`classes.jar`), локальные файлы `app-tv/src/main/assets/licenses/` (`ipaddress-5.6.2.txt`, `zxing-3.5.3.txt`), а также проверенный список дополнений для известных артефактов без `<licenses>` в POM (`guava`, `failureaccess`, `listenablefuture`, `slf4j-api`, `slf4j-nop`, `zxing`).
   - Сгенерированы `licenses/manifest.json` и `licenses/generated/*.txt` (включены в `assets` всех вариантов сборки).
   - `OpenSourceLicenses.kt` переведён с ручного списка из 6 позиций на асинхронную загрузку `licenses/manifest.json` (`parseLicenseManifest`).

2. **Уведомления `nuvio-engine`, native-библиотек и веб-приложения телефона**:
   - `nuvio-engine` (`plasma-media/nuvio-engine`, версия из `gradle/engine.properties`): из `classes.jar!/META-INF/` разрешённого AAR извлекаются `NUVIO_ENGINE_LICENSE.txt`, `NUVIO_ENGINE_THIRD_PARTY_NOTICES.md`, `LIBTORRENT_LICENSE.txt`, `OPENSSL_LICENSE.txt`, `BOOST_LICENSE_1_0.txt`, `TRY_SIGNAL_LICENSE.txt`.
   - Native-библиотеки (`third_party/`): `io.put:media3-ffmpeg-decoder` (`NOTICE`, `LICENSE`, `FFMPEG-LICENSE.md`, `COPYING.LGPLv2.1`), `io.github.anilbeesetti:nextlib-media3ext` (`LICENSE`, `FFmpeg-LGPL-3.0`, `dav1d-LICENSE`), `playback-compat:lib-decoder-av1` (`LICENSE`, `cpu-features-LICENSE`, `dav1d-LICENSE`, `hdr-LICENSE`, `libdovi-LICENSE`).
   - Веб-приложение телефона (`remote-web/package.json`, только `dependencies`, без `devDependencies`): `solid-js` и `@solidjs/web` (MIT).
   - Шрифт `Inter` (`SIL OFL 1.1`, `res/raw/license_inter.txt`).
   - Итого в `licenses/manifest.json`: **145** записей (142 артефакта `releaseRuntimeClasspath` + `Inter` + 2 prod-зависимости `remote-web`).

3. **Проверка полноты и сбой при неизвестном артефакте** ([`OpenSourceLicensesTest.kt`](../../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/settings/OpenSourceLicensesTest.kt)):
   - `generateLicenseNotices` падает с `GradleException`, если у `ModuleComponentIdentifier` в `releaseRuntimeClasspath` нет метаданных лицензии или если в `releaseRuntimeClasspath` появляется неучтённый локальный файл-артефакт.
   - `OpenSourceLicensesTest` проверяет отказ от ручного списка, наличие `nuvio-engine` (форк + GPL + `THIRD_PARTY_NOTICES`), native-библиотек, prod-зависимостей `remote-web` (и отсутствие `devDependencies`), а также 100% покрытие всех 142 ID из `build/generated/licenses/release-classpath-ids.txt` в `manifest.json` и существование всех файлов ассетов.

## Что проверено и чем

- `./gradlew :app-tv:testDebugUnitTest --tests '*OpenSourceLicensesTest*' --offline` — **exit 0** (5s, Configuration Cache).
- `./gradlew test :app-tv:assembleDebug :app-tv:assembleRelease :app-tv:lintDebug` — **exit 0** (1m 22s, Configuration Cache reused).
  - Примечание: в первом полном прогоне гейта под параллельной нагрузкой R8/lint упал несвязанный тайминговый тест `SwitchWatcherTest > a post-login timeout closes recovery from a worker authorization pause` (1161 tests, 1 failed); при повторном прогоне всего гейта все тесты, debug/release сборки и `lintDebug` прошли с exit 0.

## Что НЕ проверено

- Визуальная отрисовка экрана `OpenSourceLicenses` на эмуляторе `tv34` и физическом ТВ (прокрутка списка из 145 позиций на ТВ-пульте) — эмулятор не запускался по условиям задачи; читаемость с дивана → A02, не проверено.

## Версии инструментов/зависимостей

- Gradle `9.9.1`, AGP `9.5.1`, Kotlin `2.4.21`, `kotlinx.serialization` `1.13.0`
- `nuvio-engine-android` `0.1.8-plasma.1`, `nextlib-media3ext` `1.11.1-0.18.0`, `lib-decoder-av1` `1.11.1`, `media3-ffmpeg-decoder` `1.11.1+1`
- `remote-web`: `solid-js` `2.0.4`, `@solidjs/web` `2.0.4`

## Изменённые файлы

- [`gradle/licenses.gradle.kts`](../../../gradle/licenses.gradle.kts)
- [`app-tv/build.gradle.kts`](../../../app-tv/build.gradle.kts)
- [`app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/OpenSourceLicenses.kt`](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/OpenSourceLicenses.kt)
- [`app-tv/src/test/kotlin/app/plasmatv/tv/ui/settings/OpenSourceLicensesTest.kt`](../../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/settings/OpenSourceLicensesTest.kt)
- [`docs/agents/reports/A10-LIC.md`](A10-LIC.md)

## Правки по REV-A10-LIC (2026-12-15)

1. **Воспроизводимые npm-уведомления**: `generateLicenseNotices` зависит от `installRemoteWeb` и объявляет `remote-web/pnpm-lock.yaml` и файлы `LICENSE*`/`package.json` в `remote-web/node_modules/.pnpm` как входы задачи; удалён fallback на сокращённый `MIT_TEMPLATE` (отсутствие файла лицензии в `node_modules` останавливает сборку).
2. **Полные тексты лицензий без обрезки**: добавлен [`exoplayerhdrutils-0.3.0.txt`](../../../app-tv/src/main/assets/licenses/exoplayerhdrutils-0.3.0.txt) (копия `third_party/playback-compat/hdr-LICENSE` с copyright автора) для `com.suyashbelekar:exoplayerhdrutils:0.3.0`; из `gradle/licenses.gradle.kts` удалены сокращённые шаблоны MIT/BSD/Unlicense/ISC.
3. **Пробелы на экране**: в `nextlib-media3ext` добавлены все 7 уведомлений из `nextlib-media3ext.aar!/assets/native-dependencies/` (`expat`, `fontconfig`, `freetype`, `fribidi`, `harfbuzz`, `libass`, `libunibreak`); в `remote-web` разрешается транзитивное замыкание runtime-зависимостей из `pnpm-lock.yaml` (`solid-js`, `@solidjs/web`, `@solidjs/signals`, `csstype`, `seroval`, `seroval-plugins`), без `devDependencies`. Итого в `manifest.json`: **149** записей.
4. **Тест полноты и мутация M3**: генерация `release-classpath-ids.txt` вынесена в независимую задачу `exportReleaseClasspathIds`; `app-tv/build.gradle.kts` объявляет `manifest.json` и `release-classpath-ids.txt` входами задач `Test`; `OpenSourceLicensesTest` дополнительно проверяет `androidx.media3:media3-container`. Мутация M3 (одновременное удаление `androidx.media3:media3-container:1.11.1` из обоих файлов при `-x generateLicenseNotices -x exportReleaseClasspathIds`) инвалидирует тест и завершается с exit 1.
5. **P2**: согласована метка `playback-compat` для `cpu-features` (`Apache-2.0` вместо `BSD-2-Clause`). P2 по `LazyColumn` / фокусу на холодном входе (`OpenSourceLicenses.kt` / `Panels.kt`) не выполнялся (требует изменений общего `OptionSheet` и замеров на эмуляторе).

### Проверки после правок

- `./gradlew test :app-tv:assembleDebug :app-tv:assembleRelease :app-tv:lintDebug --offline` — **exit 0** (1m 27s, 341 tasks).
- Повторный прогон `./gradlew :app-tv:generateLicenseNotices --offline --no-build-cache --rerun-tasks` — **exit 0** (11s), SHA-256 `manifest.json` побайтно совпал: `390082665da4a143f04a34086bcb96346ebd09bb540b3af08a7c18b234bf4279` (149 записей).
- Мутация M3 (`-x :app-tv:generateLicenseNotices -x :app-tv:exportReleaseClasspathIds`) — **exit 1** (2s, тест не `UP-TO-DATE`, убита).
