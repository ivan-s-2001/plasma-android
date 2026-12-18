# W10 — ревью 5ccb598: no-video, изоляция пробы и закрытие Response на IO

Дата: 2026-12-01. Объект: коммит `5ccb5986b054295be7a6c29579504117fb2278c9`, родитель `840de39`. Проверены полный дифф, окружающий код playback/A45, `RemoteBridgeProbe`, общий `HttpCalls.execute` и его потребители, предыдущее ревью [W7](W7-http-cancel.md), а также [отчёт автора](../../checks/2026-12-01-A57-fixprobe.md). Исходный код не изменялся; добавлен только этот отчёт.

**Вердикт: мержить.** Блокирующих, существенных и низких находок нет. Исправление `HttpCalls` сохраняет порядок отмены из `70eab48`, закрывает и выданный, и ещё не доставленный `Response` вне главного потока без нового окна утечки. Проверка no-video относится только к `STATE_READY` и актуальному `currentTracks`; очистка торрент-сессии остаётся на прежнем пути A45. Проба изолирована по ID профиля и уникальному ключу airing-кеша, прежние проверки не ослаблены.

## Проверки по заданию

| Пункт | Результат |
| --- | --- |
| Гонка отмены `HttpCalls` | Регрессии не найдено. Внешний `context` по-прежнему захватывается до `withContext` (`HttpCalls.kt:37`), оба `context.ensureActive()` сохранены (`:48`, `:57`). `cancelHook` по-прежнему запускается `UNDISPATCHED` и вызывает `call.cancel()`; внешний job переходит в cancelling раньше своих детей, поэтому прерванное чтение не подменяется обычным `IOException`. Собственный timeout OkHttp при активном внешнем job по-прежнему пробрасывается как исходная I/O-ошибка. Детерминированный тест A37 прошёл повторно. |
| Закрытие вне main и отсутствие утечек | `executeAsync`, `response.use`, потребитель и обычный `close` теперь находятся в одном `withContext(ioDispatcher)` (`:44–61`). В OkHttp 5.5.1 недоставленный ответ закрывается через `continuation.resume(response) { … closeQuietly() }`: при отмене до выполнения dispatched continuation этот callback выполняется на диспетчере continuation, теперь IO. Если отмена выиграла до `onResponse`, `Response` ещё не существует; при гонке его закрывает callback OkHttp, после выдачи — `use`, включая exceptional exit. Новый тест событийно удерживает доставку и подтверждает `close` на `network-io`, второй тест покрывает непрочитанное тело после обычного возврата. |
| Поведение без отмены | Сигнатура, результат и место выполнения `block` не изменились; обычные ошибки сохраняют тип и пробрасываются тем же путём. Предусмотренные отличия — ожидание заголовков запускается из IO-контекста и закрытие тела больше не возвращается на caller/main. Потребители общей обёртки не требуют изменений. |
| Проверка дорожек после READY | До `STATE_READY` пустой/аудио-набор не считается ошибкой. На READY используется актуальный `p.currentTracks`, а не более ранний снимок из `onTracksChanged`; достаточно наличия любой video-группы, независимо от selected/supported. Для текущего progressive-file playback дорожки известны к готовности, поэтому видео, обнаруженное после BUFFERING или предыдущего track callback, не отклоняется. Неподдерживаемая видеодорожка по-прежнему идёт по пути ошибки декодера, а не «нет видео». |
| Ошибка no-video и A45 | `release(saveProgress = false)` освобождает только player/readers; владение торрентом остаётся у selection до выхода. «Назад»/«Вернуться» используют прежний `PlaybackSession.close` → `selection.exitPlayback` → `releaseAfter`; `close` идемпотентен. Запрет `save` до первого кадра исключает ложную запись прогресса и подпись «Позиция сохранена». Проба ждёт и ровно один DROP, и очистку active playback. |
| Изоляция и сила RemoteBridgeProbe | Созданный профиль находится по разнице набора ID, а активный профиль специально сохраняет имя «Проба», поэтому исходная коллизия имён остаётся под постоянной проверкой. Внешний профиль пробы удаляется в `finally` после восстановления исходного. Airing изолируется уникальным `seriesKey` (отдельный ключ persistent store, не отдельный экземпляр кеша); данные прошлых запусков не читаются. В `releases` заменён только media key, assertions сохранены. Успешные video-сценарии получили H.264/AAC fixture вместо WAV, а отдельный `audioOnly` проверяет настоящий WAV и добавляет, не заменяет проверки. |

## Находки

Нет.

## Запущенные проверки

Окружение: OpenJDK 21.0.13.1, Gradle 9.9.1, Kotlin 2.4.21, kotlinx.coroutines 1.11.0, Media3 1.11.1, OkHttp 5.5.1. Время +05:00. `./gradlew --stop` не выполнялся.

| Команда / проверка | Результат |
| --- | --- |
| `./gradlew :app-tv:testDebugUnitTest --tests '*HttpApkTransportTest*' --tests '*HttpResponseThreadTest*' --tests '*MissingVideoTest*' --rerun`, 04:43:48–04:43:57 | exit 0, `BUILD SUCCESSFUL in 8s`, тестовая задача выполнена; 8 тестов, 0 failures/errors/skipped |
| `./gradlew test`, 04:44:14–04:44:15 | exit 0, `BUILD SUCCESSFUL in 1s`; `:app-tv:testDebugUnitTest` из cache, остальное up-to-date; затем задачи дополнительно перезапущены ниже |
| `./gradlew test --rerun`, 04:44:23–04:44:28 | exit 0, `BUILD SUCCESSFUL in 5s`; 11 тестовых задач модулей выполнены, `:app-tv:testDebugUnitTest` оставался up-to-date после focused-прогона |
| `./gradlew :app-tv:testDebugUnitTest --rerun`, 04:44:35–04:44:39 | exit 0, `BUILD SUCCESSFUL in 3s`, полный app-тестовый набор выполнен |
| JUnit XML после перезапусков | 129 файлов: 786 тестов, 0 failures, 0 errors, 4 skipped; `HttpApkTransportTest` 5, `HttpResponseThreadTest` 2, `MissingVideoTest` 1 |
| `ffprobe -v error -show_entries stream=index,codec_type,codec_name -of csv=p=0 app-tv/src/androidTest/assets/bridge-video.mkv` | exit 0: `h264,video` и `aac,audio`; fixture действительно пригоден для успешных video-сценариев |
| `git diff --check 5ccb598^ 5ccb598` | exit 0 |
| `python3 docs/agents/check-links.py docs/agents/reviews/W10-fixprobe.md` | exit 0 |

Эмулятор, `RemoteBridgeProbe`, live network, API 28 и физический Google TV, 4K HDR в этом ревью не запускались; три прогона tv34 приняты как evidence автора, а не как самостоятельная проверка. Добавление видеодорожки уже после первого READY отдельно не моделировалось — текущий сценарий использует progressive-файл, а не динамический live source. HDR/DV/AFR и аппаратное декодирование → A02, не проверено. Существующие untracked `node_modules/`, `package.json`, `pnpm-lock.yaml` не затронуты.
