# UI-прототип nsh (задача 207)

Plasma TV UI-прототип на рантайме **nsh** (github.com/longbridge/nsh) по общему
контракту [CONTRACT.md](../CONTRACT.md): те же экраны, фикстура, поведение и
лог-маркеры, что у Compose- и веб-прототипов.

**Статус прогонов:** только смоук-тест на эмуляторе `tv36x64` (синтетическая
фикстура, CONTRACT §2: синтетика — только для смоука, не для измерений).
Аппаратный ТВ не трогался (правило задачи: физический ТВ — координатор).

## Закреплённые версии и происхождение артефактов

Закреплено **nsh v0.10.0** — ровно как у справочного образца NTV (см. раздел ниже);
владелец задачи закрепил v0.10.0 (указание координатора, 2026-12-20). v0.10.1
скачивался и тестировался первым (те же SHA-256 в таблице ниже помечены), затем
заменён на v0.10.0.

| Артефакт | Версия | URL | SHA-256 |
| --- | --- | --- | --- |
| nsh CLI (linux x86_64) | v0.10.0 | `https://github.com/longbridge/nsh/releases/download/v0.10.0/nsh-linux-x86_64.tar.gz` | `e3cf02629ba3efc781f76a60a29b7a85d89c5fba700dc868f346136f987e7f01` |
| nsh Android-рантайм (встраивание) | v0.10.0 | `https://github.com/longbridge/nsh/releases/download/v0.10.0/nsh-embed-android.zip` | `d9d15c5fa2893718b47f308d44467ffa748c3b20a48a2e730219576ea9372db8` |
| nsh CLI (linux x86_64) | v0.10.1 (первичный, заменён) | `…/v0.10.1/nsh-linux-x86_64.tar.gz` | `2db39dbf996459f477d34d7ab95e730ec4af1902965fd0b6cb9ea34bc1a18ed6` |
| nsh Android-рантайм | v0.10.1 (первичный, заменён) | `…/v0.10.1/nsh-embed-android.zip` | `0ca6a19943dd2a2bbde5deb31962554875a0c6e41e157e8a350dc4931d68b888` |

Оба файла v0.10.0 скачаны в `local/tools/nsh/v0.10.0/` (вне git), SHA-256 сверены с
`.sha256` из релиза (совпали). Rust/NDK для сборки не понадобились: рантайм — готовый
AAR, бандл собирается CLI `nsh build` (QuickJS-байткод).
`nsh component add android` (CLI v0.10.0) выполнен как справка — «Installed android
(1.8s)»; оболочка прототипа берёт AAR из релиз-архива выше (SHA-256 сверен), не из
установки компонента.

Сборочные инструменты: JDK 21.0.13, AGP 9.5.1 (корневой
`gradle/libs.versions.toml`), compileSdk 36, build-tools 36.0.0/37.0.0,
ANDROID_HOME с platforms android-36/37.0.

## Справочный образец NTV (Ackites/NTV, Apache-2.0)

Код из NTV в прототип не копировался — только справочное чтение (лицензия
Apache-2.0, уведомление сохранять не требуется при отсутствии заимствования).
Commit: `39cf212e38d694334ecda345b4e0a0d9a2396cc7` (2026-12-17, v1.3.0).

| Что | Файл NTV | Что оттуда взято |
| --- | --- | --- |
| Версия nsh | `README.md:12,21`, `docs/development.md:9` | nsh 0.10.0 ровно — закреп прототипа |
| Установка CLI / рантайма | `README.md:71-72`, `docs/development.md:24,26` | `nsh component add android` — Android-рантайм; установка через `curl|sh` у NTV не использовалась (релиз-архив + SHA-256) |
| ABI сборки | `tools/lib/java.mjs:11` | `["arm64-v8a", "armeabi-v7a", "x86_64"]` — у прототипа `armeabi-v7a` + `x86_64` (эмулятор); arm64 не нужен для смоука |
| TV Mode | `store/tv-mode.ts`, `tests/tv.test.tsx` | Настройка «auto/on/off», device-local (не синхронизируется); у прототипа TV-режим не настраивается — `LEANBACK_LAUNCHER` в манифесте |
| Фокус-кольцо на TV | `ui/surface.tsx:161` (`focusRingClass`, `focus-visible:` классы) | CSS-классы фокуса, не `focusVisibleStyle` nsh; у прототипа фокус-кольцо через `focusVisibleStyle` + программный фокус (см. отклонение 10) |
| Видео | `components/player`, `ext/ntv-player` (libmpv AAR) | NTV играет видео нативным mpv-рантаймом, не nsh `<Video>` — их путь не воспроизводит ограничение nsh MediaPlayer (см. ниже) |

## Ограничение видео nsh на эмуляторе (не баг прототипа)

nsh `<Video>` (MediaPlayer/NuPlayer) на `tv36x64` не создаёт видеодкодер:
`hwservicemanager: Cannot find entry android.hardware.media.omx@1.0::IOmx/default
in either framework or device VINTF manifest` → `OMX service is not available` →
`NuPlayer: onSetVideoSurface: no video decoder` → `MediaPlayerNative: error
(1, -2147483648)`. Воспроизведено на v0.10.0 и v0.10.1, после перезагрузки
эмулятора. Тот же фикстура-видео (libx264 1080p, `fixture/gen.py`) декодируется
на том же эмуляторе Flutter-прототипом
(`results/2026-12-18-tv36x64-flutter-smoke/impeller-player.png`) — ограничение
пути nsh MediaPlayer / медиа-стека образа, не код прототипа.
Сопутствующий шум: `W/MediaPlayer: Error setting data source via ContentResolver`
(`NshView.setMediaSource:1683` → `setDataSource(context, Uri.parse(httpUri))`) —
не фатален (NuPlayer продолжает), но зафиксирован здесь.
Следствие: в смоук-прогоне фаза плеера — `READY player` не появился
(measure.py `notAvailable.player`); код выхода прогона при этом 0.

## Почему встроенная оболочка, а не `nsh package --target android`

Стенд `measure/measure.py` требует два условия, которые автономный nsh-пакет
не выполняет:

1. **Тег `UIPROTO`.** nsh пишет JS-логи в logcat с жёстко зашитым тегом `"nsh"`
   (`crates/nsh-platform-android/src/logger.rs`). Стенд фильтрует `UIPROTO:I`.
2. **Экстра `--es baseUrl`.** Автономный `AppActivity` читает экстры запуска только
   с префиксом `nsh.env.*` и только в debuggable-сборке
   (`crates/nsh-platform-android/java/com/longbridge/nsh/AppActivity.java`);
   `measure.py` передаёт обычный `--es baseUrl`.

Решение: Gradle-оболочка (образец — `experiments/ui-proto/web/android/`):
`NshView` на весь экран + мост через host-канал:

- `MainActivity.kt`: `intent.getStringExtra("baseUrl")` → `NshView.setParams` →
  `host.params.baseUrl` в TSX (`src/bridge.ts`);
- `NshView.handle("proto.log", …)` → `Log.i("UIPROTO", msg)` — маркеры
  CONTRACT §4 идут из TSX через `host.post("proto.log", …)`;
- `NshView.setContentCulling(false)` — см. отклонение 2 ниже;
- `capabilities` в `nsh.json`: `network.hosts: ["*"]` (baseUrl меняется: эмулятор
  `10.0.2.2`, LAN-адрес ТВ), `host: ["proto.log"]`.

## Сборка

```sh
# 1. Типоконтроль (нужен .nsh/ — сгенерирован `nsh init`, в git не хранится):
cd experiments/ui-proto/nsh
<mпуть к nsh>/bin/nsh check

# 2. Бандл в ассеты оболочки:
<mпуть к nsh>/bin/nsh build . --release --out android/src/main/assets/nsh

# 3. APK (корневой обёртка, standalone-проект вне корневого settings):
./gradlew -p experiments/ui-proto/nsh/android assembleDebug
./gradlew -p experiments/ui-proto/nsh/android assembleRelease   # ТВ-релиз, armeabi-v7a
./gradlew -p experiments/ui-proto/nsh/android assembleRelease -Pproto.abi=x86_64  # смоук-вариант

# 4. Фикстура + сервер:
cd experiments/ui-proto && python3 fixture/gen.py && python3 fixture/serve.py

# 5. Прогон стенда (эмулятор):
python3 measure/measure.py --serial emulator-XXXX \
    --package app.plasmatv.proto.nsh \
    --activity app.plasmatv.proto.nsh/.MainActivity \
    --base-url http://10.0.2.2:8765/ \
    --runs 1 --warm-runs 1 --out results/<дата>-<avd>-nsh-smoke
```

ABI: дефолт сборки — `armeabi-v7a` (ТВ владельца, задача 207: «только
armeabi-v7a достаточно для ТВ»); смоук на эмуляторе `tv36x64` передаёт
`-Pproto.abi=x86_64` (вариант той же release-сборки). 32-битный x86 nsh не
поддерживает — `tv34` (x86) для nsh непригоден, поэтому смоук на `tv36x64`.

## Release-сборка (для честного сравнения на ТВ)

Debug-сборка — 95 МБ, `application-debuggable`. Release-сборка (задача 207,
2026-12-20): профиль `release`, без `application-debuggable`, подпись
debug-кейystore `~/.android/debug.keystore` через `signingConfigs.debug`
(пароль нигде не печатается и не записывается; проверка — `apksigner verify
--print-certs` → `CN=Android Debug`).

| Вариант | APK | Размер | SHA-256 |
| --- | --- | --- | --- |
| ТВ (`armeabi-v7a`, дефолт) | `android/build/outputs/apk/release/ui-proto-nsh-release.apk` | 40 015 268 байт (≈38 МБ) | `351b3d650a1c3f44ed6029b45829e77031e5c7b133b0d28f89f79ae5cc8d9757` |
| Смоук (`x86_64`, `-Pproto.abi`) | тот же путь (пересборка) | 61 907 495 байт (≈59 МБ) | `4d67000edf071a40a400673c3e7059e7b07b3d391c6a9dc42540158392002898` |

Подтверждения (`aapt2 dump badging`, build-tools 37.0.0): в выводе TV-варианта
нет строки `application-debuggable`; `native-code: 'armeabi-v7a'` (единственная
ABI). `unzip -l` → `lib/armeabi-v7a/libnsh.so` — единственная нативная библиотека;
`readelf -S` → 0 секций `.symtab`/`.debug_*` (стрипнутый release-артефакт).

Rust-профиль: прототип не компилирует Rust — рантайм берётся из GitHub Release
nsh v0.10.0 (`nsh-embed-android.zip`, SHA-256 выше), тот же класс артефактов,
что пинит NTV (`ext/ntv-player` — их libmpv AAR из релиза). JS-бандл —
`nsh build --release` (QuickJS-байткод). Оптимизация/стримп нативного кода —
свойства релиз-артефакта nsh, не прототипа.

## Отклонения от контракта (все — физика nsh или ограничения стенда)

1. **Видео (CONTRACT §3.3).** Контракт требует Media3 ExoPlayer на `SurfaceView`.
   nsh `<Video>` на Android — MediaPlayer на TextureView
   (`crates/nsh-platform-android/java/com/longbridge/nsh/VideoBox.java`,
   `nsh/index.d.ts:1165`). Оверлей рисует сам nsh-рантайм поверх видео — это
   допустимая часть контракта («WebView или Flutter-слой поверх видео»).
2. **Виртуализация (CONTRACT §3.1).** «Карточки вне видимой зоны + один экран
   вперёд не материализуются». nsh-куттинг (`setContentCulling`) выгружает вью с
   фокуса-маршрутизацией не работает: маршрутизация D-pad применяет фокус
   программно (`ref.focus()` + `ref.reveal()`, `App.tsx`) и требует живых ссылок
   на любую колонку (скролл-сценарий: 39× RIGHT). Решение: `setContentCulling(false)`
   — все 320 карточек смонтированы как лёгкие View; **изображения** грузятся
   только в окне «видимые + 0.5 экрана сзади + 1.5 вперёд» (та же формула, что у
   веб-прототипа, `Home.tsx`). Декодирование и отрисовка картинок — основная
   нагрузка — окно-гейт соблюдён; вью-дерево не куттится.
3. **Готовность плеера.** `READY player` логируется на `onLoad` видео (первый
   кадр готов, `Player.tsx`), веб-прототип — после рендера оверлея. Семантика
   ближе к контракту («плеер готов»), отметка для сравнения.
4. **Логотип рельса.** Текстовый глиф «P» (`Home.tsx`): в фикстуре нет SVG-ассета
   логотипа, веб-прототип рисует его инлайн-SVG из макета.
5. **Тинт иконок.** Иконки рельса/плеера — SVG фикстуры (`fixture/out/icons/`);
   смена цвета штриха при фокусе (веб: `stroke`-переменные) nsh-изображению
   недоступна — фокус показан белым фоном + scale.
6. **Шрифт.** Системный шрифт, не Inter макета (nsh `registerFont` возможен,
   не выполнялся — вне смоук-объёма).
7. **Анимация рельса.** `transitionProperty: "all"` 200 мс на ширину рельса —
   анимируемость ширина-перехода nsh на эмуляторе не подтверждена (визуальный
   гейт — статичный скриншот).
8. **Тонкая реактивность (архитектура).** nsh исполняет тело компонента один
   раз; JSX-выражения и атрибуты — реактивные привязки, читающие сигналы
   напрямую (головные тесты m14/m17/m19/m20: снимок в локальную переменную не
   обновляется). Все экраны читают сигналы в JSX без промежуточных снимков;
   `loadedCards` — зеркало-сигнал (`loadedCardsSig`).
9. **Скелетон-дедлок.** «Изображение после загрузки» (треугольник по сигналу
   загрузки) — дедлок: `onLoad` не придёт, пока `Image` не смонтирован.
   Исправлено: `Image` монтируется всегда (в окне виртуализации), скелетон —
   поверх до загрузки (`Home.tsx`).
10. **Фокус-кольцо при программном фокусе.** `focusVisibleStyle`-обводка не
    видна на карточках после `ref.focus()` (фокус-видимость nsh — модальность
    клавиатуры; программный фокус её не ставит). Фокус-маркеры CONTRACT §4 идут
    через `onFocusIn`, не через обводку; обводка проверена только на клавиатурном
    фокусе (не подтверждено на эмуляторе).
11. **`reveal` на не-раскрашенном вью.** `ref.reveal()` предупреждает «view N is
    not laid out» сразу после смены окна/экрана; фокус подтверждается циклом
    повторных `focus()` до `onFocusIn` (`App.focusCard`), обводка/прокрутка —
    побочный эффект, предупреждение косметическое.

## Головные тесты (nsh/test)

```sh
cd experiments/ui-proto/nsh
<путь к nsh>/bin/nsh test App.test.tsx
```

`App.test.tsx` покрывает без сети и без эмулятора: рендер главной из стаб-фикстуры
(`open`'s `network`), первичный FOCUS-маркер, D-pad (Tab + ArrowRight → FOCUS r0i1,
герой-текст обновился), Enter → детали (READY details), Back → главная
(BACK home), ошибка загрузки фикстуры. Ограничение headless-движка: сырые клавиши
доставляются только на ключевой фокус (`nsh-testing/src/headless/keyboard.rs`:
`key_focus()` + `accepts_key_focus`), поэтому тест ставит его через `tab`;
`platform: "linux"` — иначе `delivers_raw_input()`/`tabs_to_views()` не срабатывают.
Маркеры проверяются через `host.post("proto.log")` → `app.host.posts()`.
Клавиатурный путь на Android (KeyDispatch.java + `captureKeys="all"`) проверяет
`measure.py` на эмуляторе.

## TV-фокус: ограничения nsh (конкретные файлы/классы)

- `KeyDispatch.java` (nsh Android): `captureKeys`-правила перехватывают клавиши
  до нативных дефолтов; системные клавиши (Back) никогда не перехватываются —
  Back идёт через `BackHandler.on("press")` (`nsh/mobile`).
- `ArrowEntry.java`: стрелка при фокусе на руте переносит фокус на «первую
  остановку на экране» — в прототипе первый фокус ставится программно (`r0i0`).
- `ViewRef.focus()` (`nsh/types.d.ts:1767`): документирован для вью, которые
  принимают нажатия; карточки/кнопки/иконки имеют `onPress` — фокус документирован.
  **Прогресс-бар плеера** — `focusable: true` без `onPress`: программный фокус
  на нём не подтверждён (смоук-прогон: seek по Left/Right при фокусе бара —
  проверять по логам).
- `AppActivity.java` (автономный путь): экстры `nsh.env.*` только в debuggable —
  причина выбора оболочка-варианта (см. выше).
- `logger.rs`: тег `"nsh"` зашит — причина моста `proto.log` → `UIPROTO`.

## Результаты

Смоук-прогон (debug-сборка): [../results/2026-12-20-tv36x64-nsh-smoke/](../results/2026-12-20-tv36x64-nsh-smoke/)
(отчёт — [docs/research/NSH-PROTO.md](../../../../docs/research/NSH-PROTO.md)).
Смоук-прогон (release-сборка, x86_64-вариант):
[../results/2026-12-20-tv36x64-nsh-release-smoke/](../results/2026-12-20-tv36x64-nsh-release-smoke/)
— exit 0, 2м0,9с; числа рядом с debug — в отчёте.
APK — в `android/build/outputs/apk/{debug,release}/` (вне git, см. .gitignore).