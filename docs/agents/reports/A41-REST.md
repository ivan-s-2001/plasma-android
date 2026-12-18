# A41-REST — остаток UI по дизайн-системе (пункты 1–3)

Дата: 2026-12-14 (UTC). Ветка `contributor/q-a41` от `6f16b451`. Основание: строка A41
[дорожной карты](../../10-roadmap.md) и остаток по [ДС 8.2, 8.7](../../design/18-design-system.md) и макетам
[details-series.html](../../design/design/screens/details-series.html), [player-preparing.html](../../design/design/screens/player-preparing.html).
Плитка «Все» не делалась — решение владельца 2026-12-14. На поведение сначала красный тест, затем реализация;
коммит на каждый пункт.

## Что сделано

| Пункт | Что | Коммит |
| --- | --- | --- |
| 1 · кадры серий по ДС 8.2 | номер серии и «Просмотрено» уже были в `EpisodeCard` (`541af0e3`, `bc980ce1`) и совпали с макетом; фактический дефицит — приглушение artwork-фолбэка: кадр серии без still рисует artwork сериала приглушённым (`episodeFrame` в `EpisodeLabels.kt`, alpha 0.4 — как строка файлов 8.9) | `67032f8f` |
| 2 · логотип TMDB названия | `images` в `append_to_response` деталей; локализованный логотип по языку каталога (`iso_639_1` == префикс `config.language`, самый голосованный, размер w500) в `MediaDetails.titleLogoUrl`; заголовок карточки (высота `PlasmaSize.TitleLogo` 48 dp, widthIn 520 dp) и заставка подготовки рисуют логотип, при отсутствии — текст (displayL / капсом +14%); брендовый логотип «О приложении» не трогался (A41-TMDB) | `218d214c` |
| 3 · заставка подготовки без перекрытия | колонка заставки стоит над зоной подсказки (`PlasmaSize.PrepareBottom` 52 dp), зона застоя (warning + кнопка) резервируется с первого кадра (`PlasmaSize.PrepareStall` 74 dp, `PrepareLineHeights`): кнопка «К раздачам» не перекрывает подсказку, строки не смещаются при застое; `PrepareTop` удалён как неиспользуемый; ДС 8.7 дополнена точечно | `c0cbaf07`, `eca12fa1` |

`eca12fa1` —follow-up: резервы высоты заставки вынесены в токены `:ui:design` (`PrepareLineHeights`),
геометрические хелперы переехали в тест (вне `:ui:design` литералы запрещены, A59-P6);
`remote-web/src/tokens.css` перегенерирован сборкой (`--PrepareTop` → `--PrepareBottom`, `--PrepareStall`, `--TitleLogo`).

Тесты: `EpisodeFrameTest` (red → green), `TmdbCatalogProviderTest` (+2: локализованный логотип с максимумом
голосов и его отсутствие; два существующих теста обновлены под новый `append_to_response`),
`PrepareLayoutTest` (red → green: геометрия 540 dp — колонка и зона застоя над подсказкой).

## Проверки

| Команда или сценарий | Результат |
| --- | --- |
| `./gradlew :app-tv:testDebugUnitTest --tests "*EpisodeFrameTest*"`, 2026-12-14 | Красный: `BUILD FAILED`, `compileDebugUnitTestKotlin`: Unresolved reference 'episodeFrame'. После реализации — зелёный, выход 0 |
| `./gradlew :providers:catalog:tmdb:test --tests "*TmdbCatalogProviderTest*"`, 2026-12-14 | Красный: `BUILD FAILED in 630ms`, Unresolved reference 'titleLogoUrl'. После реализации — зелёный, выход 0; два существующих теста упали на старом `append_to_response` и обновлены по контракту |
| `./gradlew :app-tv:testDebugUnitTest --tests "*PrepareLayoutTest*"`, 2026-12-14 | Красный: Unresolved reference 'PrepareBottom'/'prepareColumnHeight'/'prepareColumnTop'. После реализации — зелёный, выход 0 |
| Гейт 1: `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin`, 2026-12-14 | Выход 1 за 2 мин 53 с. 1089 тестов, 1 падение: `DesignTokensCheckTest` — литералы `104.dp`/`0.dp` в `PlayerPreparing.kt` (A59-P6) |
| Гейт 2, та же команда, 20:31:40 | Выход 1 за 1 мин 11 с. Те же 3 литерала `0.dp` (`fold`/`coerceAtLeast`) |
| Гейт 3, та же команда, 20:34:07 | **Выход 0 за 1 мин 1 с, `BUILD SUCCESSFUL`** — JVM-тесты, APK, lint (0 ошибок), `compileDebugAndroidTestKotlin` |
| `pnpm --dir remote-web test`, 20:34:18 | Выход 0 за 11,09 с: 26 файлов, 368 тестов; `tokens.css` совпадает с Kotlin-токенами побайтово |
| Эмулятор tv34 `emulator-5632` (`-avd tv34 -port 5632 -no-window -no-snapshot`, 1920×1080 @320 dpi = 960×540 dp), 20:34:52–20:37:05 | Установлен debug APK гейта 3. Скриншоты: карточка сериала с локализованным логотипом TMDB «Игра Престолов» вместо текста ([A41-REST-details-logo.png](A41-REST-details-logo.png)); ряд серий — бейджи номера и галочка «просмотрено» ([A41-REST-episodes.png](A41-REST-episodes.png)); заставка с логотипом ([A41-REST-splash-logo.png](A41-REST-splash-logo.png)); застой зафиксирован на снимке 20:37:05 (через ~75 с после запуска заставки): warning «Мало сидов — попробовать следующую раздачу» и кнопки «Следующая раздача»/«Показать все раздачи» в зарезервированной зоне **над** подсказкой, без перекрытия ([A41-REST-splash-stall.png](A41-REST-splash-stall.png)). В конце `adb -s emulator-5632 emu kill`, `adb devices` пуст |

## Не проверено

- Приглушение artwork-фолбэка на эмуляторе: у всех кадров проверенного сериала есть still; поведение подтверждено только юнит-тестом `EpisodeFrameTest`.
- Ветвь застоя без `nextSource` («К раздачам»): на эмуляторе воспроизведёлся вариант с следующей раздачей; одиночная ветвь подтверждена кодом и тестом геометрии, визуально не показана.
- Аппаратный прогон Google TV, 4K HDR (HDR/DV/AFR, читаемость с дивана) — этап R1.HW, «→ A02, не проверено».
- Реальные облачные провайдеры и TorrServer не заданы; застой воспроизведён без внешнего TorrServer (буфер не рос).

## Риски и оставшиеся вопросы

- `append_to_response` деталей теперь всегда содержит `images` — один дополнительный блок в ответе TMDB; без логотипов у языка поле пусто, фолбэк текстовый.
- Отклонение от макета player-preparing.html: колонка bottom-anchored (не top 300 px) — точечная правка ДС 8.7 зафиксирована; на 540 dp макетный top не помещает зарезервированные строки.

## Инструменты

Gradle 9.9.1, JDK 21.0.13.1, AGP 9.5.1, Kotlin 2.4.21, Android SDK 37.0, coil 3.6.3, pnpm 12.5.1 / Node 24.15.0 (кеш проекта), vitest 5.1.2; эмулятор tv34 Android TV, 960×540 dp.

## Изменённые файлы

- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/details/DetailsScreen.kt`, `EpisodeLabels.kt`; тест `app-tv/src/test/kotlin/app/plasmatv/tv/ui/details/EpisodeFrameTest.kt`
- `core/model/src/main/kotlin/app/plasmatv/core/model/media/Media.kt`
- `providers/catalog/tmdb/src/main/kotlin/app/plasmatv/providers/catalog/tmdb/TmdbCatalogProvider.kt`, `TmdbDto.kt`; тест `TmdbCatalogProviderTest.kt`
- `ui/design/src/main/kotlin/app/plasmatv/design/Tokens.kt` (`TitleLogo`, `PrepareBottom`, `PrepareStall`, `PrepareLineHeights`; `PrepareTop` удалён)
- `app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlayerPreparing.kt`, `PlaybackController.kt`, `PlaybackScreen.kt`, `PlaybackSession.kt`; `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sources/SourcesScreen.kt`; тест `app-tv/src/test/kotlin/app/plasmatv/tv/playback/PrepareLayoutTest.kt`
- `docs/design/18-design-system.md` (8.7, точечно), `remote-web/src/tokens.css` (перегенерация)
- Отчёт и скриншоты: `docs/agents/reports/A41-REST.md`, `A41-REST-details-logo.png`, `A41-REST-episodes.png`, `A41-REST-splash-logo.png`, `A41-REST-splash-stall.png`