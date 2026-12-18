# AUTOPICK-BALANCE — новая модель автовыбора раздачи (часть 1: правила)

> **Дата:** 2026-12-16
> **Ветка:** `autopick-impl`
> **Основание:** решение владельца 2026-12-16 ([11-decisions.md](../11-decisions.md)), [исследование](../research/autopick-balance-2026-12.md), [DS 8.10](../design/18-design-system.md#810-смотреть--автовыбор-раздачи)

## Что сделано

1. **Модель автовыбора (`AutoPick.kt`):**
   - Добавлен опциональный `AutoPickContext(runtimeMinutes, seasonEpisodeCounts, measuredSpeedMbps, episode)` в `AutoPick.choose` и `AutoPick.rankForSelection` с сохранением чистых функций и обратной совместимости вызовов.
   - Реализованы признаки §6.2: `B_total` (из `videoBitrateBps × 1.15` или `sizeBytes / duration`), `seederGroup` (`HIGH ≥ 80`, `NORMAL 20..79`, `LOW < 20`), `S_eff` с учётом перегрузки слабого роя и вклада пиров, `V_eff` (при `HIGH` рой не ограничивает канал пользователя `V_user`; по умолчанию `DEFAULT_USER_SPEED_MBPS = 60.0` до реализации замеров в части 2), `playable` (`B_total ≤ V_eff / K_margin`), `hdrTier` (`DV=3 > HDR10+=2 > HDR10=1 > SDR=0`), `bitrateBand`, `K_codec` (`AV1=1.65`, `HEVC=1.45`, `H.264=1.00`). Все числовые параметры вынесены в именованные константы с комментариями-ссылками на разделы исследования.
   - Порядок ранжирования по решению владельца 2026-12-16: разрешение (при «Любое») → озвучка → **HDR-ступень** (откидывается вниз до `-1`, только если `B_total > V_eff` без запаса `K_margin`; между `V_eff / K_margin` и `V_eff` приоритет сохраняется) → `playable` → зона битрейта (`OVER_CEILING` приравнивается к `OPTIMAL`, если `playable == true`, то есть `V_eff` позволяет ремукс с запасом) → группа сидов → битрейт внутри группы (больший `B_eff` при `playable`, меньшее `B_total / V_eff` иначе) → сиды → пиры.
   - Неполные паки сериала (диапазон серий в названии не содержит `context.episode`) исключаются из `AutoPick.choose`, но остаются ниже в `AutoPick.rankForSelection`.
   - При `minSeeders == 0` раздачи с `seeders = null` не отбрасываются и попадают в `LOW` с `S_eff = 1.0` (§6.5).
2. **Разбор диапазона серий (`TitleAttributes.kt`):**
   - В существующий `TitleAttributeParser` добавлены `EpisodeRange(season, episodes)` и `episodeRange(title)` для форматов `1-10 серии`, `02x01-06`, `S01E01-E09`, `[02x01 из 10]`, `[1-9 из 9]`, `Серии: 1-6`, одиночных серий `S02E05` / `02x01` / `3 серия` без ложных срабатываний на сезоны (`1-5 сезоны`), годы, разрешения (`1920x1080`), соотношения сторон (`16x9`, `4x3`) и кодеки (`x265`).
3. **Нормализатор Jackett/JacRed (`JackettResultNormalizer.kt`):**
   - Чтение видеобитрейта из `ffprobe` дополнено `tags.BPS` и `tags.BPS-*` (например, `BPS-eng`) после `bit_rate` и до фолбэка из заголовка (§9.2 п.2).
4. **Вызовы `AutoPick` в `app-tv`:**
   - `WatchPick.kt`, `SourcesScreen.kt` (`ReleaseResults`) и `PlaybackLibrary.kt` (`rankReleases`) передают `AutoPickContext` из `MediaDetails` (`runtimeMinutes`, `seasonEpisodeCounts`, `episode`, `measuredSpeedMbps = null`).
5. **Документация:**
   - Точечно обновлён абзац «Правила подбора» в [18-design-system.md](../design/18-design-system.md#810-смотреть--автовыбор-раздачи) без настройки «Скорость интернета».

## Таблица примеров (§7 исследования): старый выбор → новый выбор

| Сценарий | Старый выбор (мин. размер) | Новый выбор (`AUTOPICK-BALANCE`) | Причина изменения |
| --- | --- | --- | --- |
| **Одиссея (2026), 4K, DV-ТВ, 60 Мбит/с** | 6,01 ГиБ AV1 SDR (5,0 Мбит/с, 38 сидов) | **36,07 ГиБ HEVC DV+HDR10+ (29,9 Мбит/с, 225 сидов)** | `hdrTier = DV`, `playable = true`, `OPTIMAL`, `HIGH`; 86,36 ГиБ DV Remux (71,6 > 60) откинут на #7. |
| **Одиссея (2026), 4K, HDR10-ТВ, 60 Мбит/с** | 6,01 ГиБ AV1 SDR (5,0 Мбит/с, 38 сидов) | **38,44 ГиБ HEVC HDR IMAX (31,9 Мбит/с, 270 сидов)** | Без поддержки DV на ТВ бонус DV не начисляется; в `HDR10` побеждает больший безопасный битрейт. |
| **Одиссея (2026), 4K, DV-ТВ, 25 Мбит/с** | 6,01 ГиБ AV1 SDR (5,0 Мбит/с, 38 сидов) | **11,58 ГиБ HEVC HDR (9,6 Мбит/с, 32 сида)** | 36,07 ГиБ DV (29,9 > 25) откинут вниз; среди `HDR10` побеждает `playable = true`. |
| **Одиссея (2026), 4K, DV-ТВ, 150 Мбит/с** | 6,01 ГиБ AV1 SDR (5,0 Мбит/с, 38 сидов) | **86,36 ГиБ HEVC DV+HDR10+ Remux (71,6 Мбит/с, 648 сидов)** | При `V_eff = 150` (`V_eff / 1,5 = 100 ≥ 71,6`) ремукс `playable = true`, `OVER_CEILING` не понижается относительно `OPTIMAL`. |
| **Разделение S1, 1080p, 60 Мбит/с** | 10,78 ГиБ HEVC (3,4 Мбит/с, 7 сидов) | **53,23 ГиБ H.264 BDRip (16,1–17,3 Мбит/с, 84 сида)** | `OPTIMAL` + `HIGH` выше `UNDER_FLOOR` и выше 99,62 ГиБ Remux (`NORMAL`, 39 сидов). |
| **Разделение S1, 1080p, 25 Мбит/с** *(без ffprobe)* | 10,78 ГиБ HEVC (3,4 Мбит/с, 7 сидов) | **35,53 ГиБ H.264 WEB-DL (11,5 Мбит/с, 286 сидов)** | При `V_eff / 1,5 = 16,67` BDRip (17,3) становится `!playable`, выбирается плавный WEB-DL. |
| **Китайский квартал (1974), 1080p, мало сидов** | 7,95 ГиБ BDRip (8,7 Мбит/с, 7 сидов) | **17,29 ГиБ BDRip (19,0 Мбит/с, 24 сида, rutracker)** | Единственная `playable = true` раздача в группе `NORMAL`. |
| **Неполный пак `[02x01 из 10]` при запросе S2E5** | Мог выбираться по `seasons = {2}` | **Исключён из `AutoPick.choose`**, выбран полный `[1-10 из 10]` | Диапазон серий не содержит 5-ю серию; в `rankForSelection` остаётся ниже. |

## Что проверено (2026-12-16)

Все проверки — юнит-тесты JVM и Android Lint (Gradle в переднем плане):

| Проверка | Команда | Код выхода | Время | Результат |
| --- | --- | --- | --- | --- |
| Юнит-тесты `core:model` и нормализатора | `./gradlew :core:model:test :providers:torrent-search:jackett:test --console=plain` | `0` | `4,8s` | Прошли все тесты, включая 3 фикстуры §7, правила владельца 1–4, парсер диапазонов и `tags.BPS*`. |
| Полный прогон по заданию + lint | `./gradlew :core:model:test :providers:torrent-search:jackett:test :app-tv:testDebugUnitTest :app-tv:lintDebug --console=plain` | `0` | `3m 7s` | `BUILD SUCCESSFUL`, все юнит-тесты `app-tv` и `lintDebug` прошли. |
| Мутационная проверка 3 ключевых условий (`AutoPick.kt`) | Временная подмена (1) `fitsWithoutMargin → playable` для HDR, (2) `effectiveBand → rawBand` для ремукса, (3) отключение `matchesEpisode`; запуск `:core:model:test --tests '*AutoPickTest'` + возврат | `1` на каждой мутации, `0` после возврата | `< 5s` | Каждая мутация уронила целевой тест (`owner rule 1`, `owner rule 2`, `owner rule 4`). |

## Что НЕ проверено

- Эмулятор `tv34` не запускался (изменения чистой логики ранжирования и передачи контекста; UI экранов и настроек не менялся).
- Физический ТВ / реальное воспроизведение 4K DV и ремуксов на потолке RAM → **A02, не проверено**.
- Замеры фактической скорости `measuredSpeedMbps` и их хранение/синхронизация (часть 2, отдельная задача; сейчас передаётся `null` → 60 Мбит/с).

## Версии инструментов и зависимостей

- JDK: OpenJDK `21.0.13.1` (2026-11-17)
- Gradle: `9.9.1`
- Kotlin: `2.4.21`
- AGP: `9.5.1`

## Риски и оставшиеся вопросы

- Пороги и оценки `V_swarm(S, P)`, границ групп (`20 / 80`) и `K_margin` (`1,5 / 1,8`) взяты из исследования §2–§3 как расчётные и подлежат калибровке после части 2 (замеры скорости) и прогона A02.
- Для многосезонных паков (`candidate.seasons.size > 1`) бессезонный диапазон серий в заголовке (например, `1-18 серии`) не отфильтровывает конкретную серию (чтобы не отсеивать полные паки нескольких сезонов), но используется для оценки числа серий `N_ep`.

## Изменённые файлы

- [core/model/src/main/kotlin/app/plasmatv/core/model/source/AutoPick.kt](../../core/model/src/main/kotlin/app/plasmatv/core/model/source/AutoPick.kt)
- [core/model/src/main/kotlin/app/plasmatv/core/model/source/TitleAttributes.kt](../../core/model/src/main/kotlin/app/plasmatv/core/model/source/TitleAttributes.kt)
- [providers/torrent-search/jackett/src/main/kotlin/app/plasmatv/providers/torrentsearch/jackett/JackettResultNormalizer.kt](../../providers/torrent-search/jackett/src/main/kotlin/app/plasmatv/providers/torrentsearch/jackett/JackettResultNormalizer.kt)
- [app-tv/src/main/kotlin/app/plasmatv/tv/ui/details/WatchPick.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/details/WatchPick.kt)
- [app-tv/src/main/kotlin/app/plasmatv/tv/ui/sources/SourcesScreen.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/sources/SourcesScreen.kt)
- [app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackLibrary.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackLibrary.kt)
- [docs/design/18-design-system.md](../design/18-design-system.md)
- [core/model/src/test/kotlin/app/plasmatv/core/model/source/AutoPickTest.kt](../../core/model/src/test/kotlin/app/plasmatv/core/model/source/AutoPickTest.kt)
- [core/model/src/test/kotlin/app/plasmatv/core/model/source/TitleAttributeParserTest.kt](../../core/model/src/test/kotlin/app/plasmatv/core/model/source/TitleAttributeParserTest.kt)
- [providers/torrent-search/jackett/src/test/kotlin/app/plasmatv/providers/torrentsearch/jackett/JackettResultNormalizerTest.kt](../../providers/torrent-search/jackett/src/test/kotlin/app/plasmatv/providers/torrentsearch/jackett/JackettResultNormalizerTest.kt)
- [docs/reviews/AUTOPICK-BALANCE.md](AUTOPICK-BALANCE.md)
