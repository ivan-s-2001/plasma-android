# COMPAT-RESYNC-PORT — перенос точечного патча ресинхронизации MKV/AVI (TorrStream v1.1.43)

> **Дата:** 2026-12-15
> **Ветка:** `compat-resync`
> **Связанные:** [журнал происхождения](../16-reference-torrstream.md), [решения](../11-decisions.md), [совместимость плеера](../../third_party/playback-compat/README.md)

## Что сделано

Перенесён точечный патч ресинхронизации из [cash94/TorrStream-Android](https://github.com/cash94/TorrStream-Android) v1.1.43 (commit `b82283e91bd650401466d95b62709b6e280d0057`, GPL-3.0) в уже адаптированные файлы Plasma TV. Правки касаются только трёх экстракторов совместимости плеера; плеер/`PlaybackController`/TV и файлы с заголовком `b7019a9a` не затрагивались.

1. **MKV — `MatroskaResyncExtractor.kt`** (`app-tv/src/main/kotlin/app/plasmatv/tv/playback/`):
   - Размер элемента больше 2 ГБ (`IndexOutOfBoundsException` в `DefaultEbmlReader`: `(int)` отбрасывает старшие биты, длина становится отрицательной и роняет `System.arraycopy`) больше не восстанавливается на том же вводе. Новый метод `reopenToResync` откладывает ошибку (`pendingError`) и возвращает `RESULT_SEEK` на текущей позиции ввода — плеер переоткрывает поток, а поиск следующего кластера идёт уже на новом вводе (иначе `DefaultExtractorInput` с «прибавленной» отрицательной длиной буфера подсмотра падает снова — 13 отчётов 1.1.42).
   - `seek()` сбрасывает `pendingError`, чтобы внешняя перемотка не звала отложенную ошибку зря.
   - Заголовок файла → commit `b82283e9`; документный комментарий дополнен ссылкой на `reopenToResync`.

2. **AVI — `RobustAviExtractor.java`** (`app-tv/src/main/java/app/plasmatv/tv/playback/avi/`):
   - Размеры больше 2 ГБ трактуются беззнаково: новый `unsigned(int)` обёрнут в `STATE_FINDING_MOVI_HEADER` (`pendingReposition`/`moviEnd`) и `STATE_FINDING_IDX1_HEADER` (`boxSize`).
   - Новый `isPlausibleChunk(chunkType, size, position)`: четыре печатных символа (0x20–0x7E), размер неотрицателен и чанк не выходит за `movi`; данные дорожки — ещё и не больше `MAX_SAMPLE_SIZE` (16 МБ).
   - В `readMoviChunks` вместо прежнего броска «Invalid AVI media chunk size» — ветка: при индексе (`hasIndex()`) вызов `resync(input)`; без индекса и при `size < 0` — `ParserException "Damaged AVI chunk header at …"`; иначе незнакомый чанк пропускается по своему размеру (как раньше).
   - Новый `resync(input)`: поиск следующего чанка известной дорожки по чётным позициям в окнах `RESYNC_WINDOW` (64 КБ) не дальше `RESYNC_MAX_SCAN` (64 МБ); на найденном чанке вход пропускается, всем `ChunkReader` выставляется позиция (`seekToPosition`), возвращается `RESULT_CONTINUE`. Если чанка нет — `RESULT_END_OF_INPUT` (хвост < 8 байт) либо `ParserException "No AVI chunk after damaged data at …"`.
   - Новый `hasIndex()`: все `ChunkReader` имеют индекс и дорожек больше нуля.
   - На `FOURCC_JUNK` добавлен `input.resetPeekPosition()` (иначе следующий чанк читался со сдвига подсмотра).
   - Константы `MAX_SAMPLE_SIZE`, `RESYNC_WINDOW`, `RESYNC_MAX_SCAN`; заголовок → commit `b82283e9`; документный комментарий дополнен пунктом про беззнаковые размеры и ресинхронизацию.

3. **AVI — `ChunkReader.java`** (`app-tv/src/main/java/app/plasmatv/tv/playback/avi/`):
   - Новый публичный `hasIndex()` (`indexChunkCount > 0`) — основание для решения `resync` звать только с индексом.
   - Заголовок файла → commit `b82283e9`.

4. **Происхождение — `third_party/playback-compat/README.md`**:
   - Добавлен раздел «Адаптированные исходники (GPL-3.0)»: база интеграции v1.1.41 (`b7019a9a…`), точечный патч ресинхронизации v1.1.43 (`b82283e9…`), AVI-экстрактор на Media3 1.11.1 (Apache-2.0). Существующий раздел «Нативные компоненты» и примечания сохранены.

5. **Юнит-тесты** (синтетические байты, без реальных сервисов):
   - `MatroskaResyncExtractorTest.kt` (4 теста): управляемый делегат воспроизводит сбой «обычного» разборщика. Проверено: `IndexOutOfBoundsException` → `RESULT_SEEK` на текущей позиции; переоткрытие продолжает чтение со следующего кластера (сэмпл выдаётся, END_OF_INPUT достигнут); `seek()` сбрасывает отложенную ошибку (после `seek()` чтение не требует переоткрытия, делегат вызван); `ParserException` восстанавливается поиском кластера на том же вводе.
   - `RobustAviExtractorTest.kt` (3 теста): минимальный синтетический AVI (RIFF/AVI + hdrl с avih-флагом `AVIF_HASINDEX` и strl-видеодорожкой XVID + movi с чанками `00dc` + idx1). Проверено: целой AVI выдаёт по одному сэмплу на чанк; мусорный заголовок чанка с размером > 2 ГБ (`0xC0000000`) → ресинхронизация и продолжение (потеря не больше одного чанка); позиция ввода не становится отрицательной.
   - В обоих классах `@BeforeClass`: `ParsableByteArray.setShouldEnforceLimitOnLegacyMethods(false)` (иначе детект JUnit включает строгие границы и падает на не-замоканном `android.os.Build.FINGERPRINT`) и `Log.setLogLevel(LOG_LEVEL_OFF)` (иначе `Log.w` в `resync` зовёт не-замоканый `android.util.Log`).

## Что проверено и чем

- **Юнит-тесты и lint (`2026-12-15`):**
  - Команда: `./gradlew :app-tv:testDebugUnitTest --tests '*Matroska*' --tests '*Avi*' :app-tv:lintDebug`
  - Результат: `BUILD SUCCESSFUL in 1m 34s`, код выхода `0`, время `95 s`.
  - `MatroskaResyncExtractorTest`: 4 теста, 0 провалов, 0 ошибок.
  - `RobustAviExtractorTest`: 3 теста, 0 провалов, 0 ошибок.
  - `:app-tv:lintDebug`: отчёты записаны (`lint-results-debug.html`, `lint-results-debug.sarif`), без ошибок.
- **Сборка тестов** (`compileDebugUnitTestKotlin`) прошла без ошибок; компиляция основных файлов — без изменений (UP-TO-DATE в прогоне).

## Что НЕ проверено

- Физический ТВ и эмулятор `tv34`: задача — перенос кода экстракторов с юнит-тестами; аппаратная приёмка и прогон на устройстве не выполнялись (→ A02, не проверено). HDR/DV/AFR и декодирование на Google TV, 4K HDR не подтверждены.
- Реальные битые файлы из раздач (TorrServer MatriX «Барри», «Дальнобойщики» и т. п.): поведение проверено на синтетических байтах, а не на живых испорченных потоках.
- Живой перебор серверов и сетевое воспроизведение: не затрагивались.

## Версии инструментов/зависимостей

- JDK 21.0.13.1, Gradle 9.9.1, Kotlin 2.4.21, Android Gradle Plugin (проект), Media3 1.11.1 (`gradle/libs.versions.toml`).
- Источник патча: TorrStream v1.1.43, commit `b82283e91bd650401466d95b62709b6e280d0057` (GPL-3.0).

## Риски и оставшиеся вопросы

- Рисков не выявлено: правки точечные, в границах трёх экстракторов совместимости; публичные контракты (`MatroskaResyncExtractor`, `RobustAviExtractor`) сохранены, добавлен только новый публичный метод `ChunkReader.hasIndex()` (внутренний класс `:app-tv`).
- `resync` зовётся только при наличии индекса (`hasIndex()`); без индекса поведение прежнее (незнакомый чанк пропускается по размеру, при `size < 0` — ошибка). Это согласовано с патчем: номер чанка и время берутся из idx1 по найденной позиции.
- Тесты отключают принуждение к лимитам `ParsableByteArray` и логирование Media3 только в юнит-окружении; на устройстве поведение не меняется.

## Изменённые файлы

- `app-tv/src/main/kotlin/app/plasmatv/tv/playback/MatroskaResyncExtractor.kt`
- `app-tv/src/main/java/app/plasmatv/tv/playback/avi/RobustAviExtractor.java`
- `app-tv/src/main/java/app/plasmatv/tv/playback/avi/ChunkReader.java`
- `third_party/playback-compat/README.md`
- `app-tv/src/test/kotlin/app/plasmatv/tv/playback/MatroskaResyncExtractorTest.kt` (новый)
- `app-tv/src/test/kotlin/app/plasmatv/tv/playback/avi/RobustAviExtractorTest.kt` (новый)
- `docs/reviews/COMPAT-RESYNC-PORT.md` (этот отчёт)